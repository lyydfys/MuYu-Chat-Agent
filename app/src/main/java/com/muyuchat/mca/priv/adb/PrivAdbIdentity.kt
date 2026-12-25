package com.muyuchat.mca.priv.adb

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPrivateCrtKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAPublicKeySpec
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager
import org.bouncycastle.crypto.params.AsymmetricKeyParameter
import org.bouncycastle.crypto.util.PrivateKeyFactory
import org.bouncycastle.tls.Certificate as BcCertificate
import org.bouncycastle.tls.crypto.impl.bc.BcTlsCertificate
import org.bouncycastle.tls.crypto.impl.bc.BcTlsCrypto

/**
 * 机内无线调试（ADB over Wi-Fi）持久化 RSA-2048 身份与自签 X.509 证书。
 *
 * 同一套 RSA-2048 密钥同时服务于两条链路：
 * 1. 配对阶段（`_adb-tls-pairing._tcp`）：在 `PeerInfo` 中注册 AOSP 524 字节 `RSAPublicKey`；
 * 2. 连接阶段（`_adb-tls-connect._tcp`）：在 `STLS` 升级后的 TLS 1.3 握手中出示对应的 X.509 证书，
 *    `adbd` 校验该证书公钥与已配对的 `adb_keys` 一致即放行。
 */
internal class PrivAdbIdentity private constructor(
    val keyPair: KeyPair,
    val certificateDer: ByteArray
) {
    private val rsaPublic: RSAPublicKey = keyPair.public as RSAPublicKey

    val x509Certificate: X509Certificate by lazy {
        CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(certificateDer)) as X509Certificate
    }

    /** BouncyCastle 证书封装（用于 `bctls` 配对握手）。 */
    fun toBcCertificate(crypto: BcTlsCrypto): BcCertificate =
        BcCertificate(arrayOf(BcTlsCertificate(crypto, certificateDer)))

    /** BouncyCastle 私钥参数（用于 `bctls` 客户端 CertificateVerify 签名）。 */
    fun bcPrivateKeyParameter(): AsymmetricKeyParameter =
        PrivateKeyFactory.createKey(keyPair.private.encoded)

    /** 构造用于 Android 11+ 无线调试 `STLS` 升级的 TLS 1.3 `SSLSocketFactory`。 */
    fun createStlsSocketFactory(): SSLSocketFactory {
        val keyManager = object : X509ExtendedKeyManager() {
            override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String> =
                arrayOf(KEY_ALIAS)

            override fun chooseClientAlias(
                keyType: Array<out String>?,
                issuers: Array<out Principal>?,
                socket: Socket?
            ): String = KEY_ALIAS

            override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null

            override fun chooseServerAlias(
                keyType: String?,
                issuers: Array<out Principal>?,
                socket: Socket?
            ): String? = null

            override fun getCertificateChain(alias: String?): Array<X509Certificate>? =
                if (alias == KEY_ALIAS) arrayOf(x509Certificate) else null

            override fun getPrivateKey(alias: String?): PrivateKey? =
                if (alias == KEY_ALIAS) keyPair.private else null
        }
        val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        })
        val sslContext = SSLContext.getInstance("TLSv1.3")
        sslContext.init(arrayOf(keyManager), trustAll, SecureRandom())
        return sslContext.socketFactory
    }

    /** 明文 ADB 握手（TCP 5555 兜底）使用的 RSA PKCS#1 v1.5 + SHA-1 签名。 */
    fun signToken(token: ByteArray): ByteArray = runCatching {
        val signature = Signature.getInstance("SHA1withRSA")
        signature.initSign(keyPair.private)
        signature.update(token)
        signature.sign()
    }.getOrDefault(ByteArray(0))

    /**
     * AOSP 标准 524 字节 `RSAPublicKey` 线格式（全小端）：
     * - `uint32_t len` = 64（2048 bit / 32 bit = 64 个 uint32 字）
     * - `uint32_t n0inv` = `-1 / n[0] mod 2^32`
     * - `uint32_t n[64]`（256 字节小端模数）
     * - `uint32_t rr[64]`（256 字节小端 `R^2 mod n`，`R = 2^2048`）
     * - `uint32_t exponent` = 65537（4 字节小端）
     */
    fun adbPublicKeyWireFormat(): ByteArray {
        val modulus = rsaPublic.modulus
        val exponent = rsaPublic.publicExponent.toInt()
        val keyBytes = 256 // 2048-bit
        val keyWords = keyBytes / 4 // 64
        val out = ByteArray(4 + 4 + keyBytes + keyBytes + 4)
        writeIntLe(out, 0, keyWords)
        writeIntLe(out, 4, n0inv(modulus))
        copyLittleEndian(out, 8, modulus, keyBytes)
        val r = BigInteger.ONE.shiftLeft(keyBytes * 8)
        val rr = r.multiply(r).mod(modulus)
        copyLittleEndian(out, 8 + keyBytes, rr, keyBytes)
        writeIntLe(out, 8 + keyBytes + keyBytes, exponent)
        return out
    }

    /** 配对 `PeerInfo.data` 与 `adb_keys` 使用的公钥文本：`<base64> mca@android\0`。 */
    fun adbPublicKeyPayload(): ByteArray {
        val b64 = Base64.getEncoder().encodeToString(adbPublicKeyWireFormat())
        return "$b64 $KEY_LABEL\u0000".toByteArray(Charsets.UTF_8)
    }

    companion object {
        private const val KEY_ALIAS = "mca-adb-wireless"
        private const val KEY_LABEL = "mca@android"
        private const val KEY_SIZE_BITS = 2048
        private const val KEY_FILE_NAME = "adb_key.pkcs8"
        private const val CERT_FILE_NAME = "adb_cert.der"
        private const val SHA256_WITH_RSA_OID = "1.2.840.113549.1.1.11"
        private val LOAD_LOCK = Any()

        fun loadOrCreate(storageDir: File): PrivAdbIdentity = synchronized(LOAD_LOCK) {
            storageDir.mkdirs()
            val keyFile = File(storageDir, KEY_FILE_NAME)
            val certFile = File(storageDir, CERT_FILE_NAME)

            val existingKeyPair = readExistingKeyPair(keyFile)
            if (existingKeyPair != null) {
                val certBytes = if (certFile.isFile && certFile.length() > 0L) {
                    runCatching { certFile.readBytes() }.getOrNull()
                } else {
                    null
                }
                val validCert = certBytes?.takeIf {
                    runCatching {
                        CertificateFactory.getInstance("X.509")
                            .generateCertificate(ByteArrayInputStream(it))
                    }.isSuccess
                } ?: encodeSelfSignedRsaCert(existingKeyPair).also {
                    persistPrivate(certFile, it)
                }
                return PrivAdbIdentity(existingKeyPair, validCert)
            }

            val generated = KeyPairGenerator.getInstance("RSA")
                .apply { initialize(KEY_SIZE_BITS) }
                .generateKeyPair()
            val certDer = encodeSelfSignedRsaCert(generated)
            persistPrivate(keyFile, generated.private.encoded)
            persistPrivate(certFile, certDer)
            PrivAdbIdentity(generated, certDer)
        }

        private fun readExistingKeyPair(keyFile: File): KeyPair? = runCatching {
            if (!keyFile.isFile || keyFile.length() == 0L) return null
            val privateKey = KeyFactory.getInstance("RSA")
                .generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes())) as? RSAPrivateCrtKey
                ?: return null
            val publicKey = KeyFactory.getInstance("RSA")
                .generatePublic(RSAPublicKeySpec(privateKey.modulus, privateKey.publicExponent))
            KeyPair(publicKey, privateKey)
        }.getOrNull()

        private fun persistPrivate(file: File, bytes: ByteArray) {
            runCatching {
                file.parentFile?.mkdirs()
                file.writeBytes(bytes)
                file.setReadable(false, false)
                file.setReadable(true, true)
                file.setWritable(false, false)
                file.setWritable(true, true)
            }
        }

        private fun n0inv(modulus: BigInteger): Int {
            val twoPow32 = BigInteger.ONE.shiftLeft(32)
            val n0 = modulus.mod(twoPow32)
            val inv = n0.modInverse(twoPow32)
            return twoPow32.subtract(inv).toLong().toInt()
        }

        private fun writeIntLe(target: ByteArray, offset: Int, value: Int) {
            target[offset] = (value and 0xFF).toByte()
            target[offset + 1] = ((value ushr 8) and 0xFF).toByte()
            target[offset + 2] = ((value ushr 16) and 0xFF).toByte()
            target[offset + 3] = ((value ushr 24) and 0xFF).toByte()
        }

        private fun copyLittleEndian(target: ByteArray, offset: Int, value: BigInteger, size: Int) {
            val be = value.toByteArray()
            val first = if (be.size > 1 && be[0] == 0.toByte()) 1 else 0
            val len = minOf(be.size - first, size)
            for (i in 0 until len) {
                target[offset + i] = be[be.size - 1 - i]
            }
        }

        /** 手写最小 DER 编码器生成 X.509 v3 RSA-2048 自签证书（无需额外引入 bcpkix）。 */
        private fun encodeSelfSignedRsaCert(keyPair: KeyPair): ByteArray {
            val now = Date()
            val notBefore = utcTime(Date(now.time - 86_400_000L))
            val notAfter = utcTime(Date(now.time + 3_650L * 86_400_000L))
            val name = der(0x30, listOf(
                der(0x31, listOf(
                    der(0x30, listOf(
                        derOid("2.5.4.3"),
                        der(0x0C, KEY_ALIAS.toByteArray(Charsets.UTF_8))
                    ))
                )),
                der(0x31, listOf(
                    der(0x30, listOf(
                        derOid("2.5.4.10"),
                        der(0x0C, "MCA".toByteArray(Charsets.UTF_8))
                    ))
                ))
            ))
            val sigAlg = der(0x30, listOf(derOid(SHA256_WITH_RSA_OID), byteArrayOf(0x05, 0x00)))
            val spki = keyPair.public.encoded
            val serial = BigInteger(64, SecureRandom()).abs().add(BigInteger.ONE)

            val tbs = der(0x30, listOf(
                der(0xA0, listOf(derInteger(BigInteger.valueOf(2)))), // v3
                derInteger(serial),
                sigAlg,
                name,
                der(0x30, listOf(der(0x17, notBefore), der(0x17, notAfter))),
                name,
                spki
            ))

            val signer = Signature.getInstance("SHA256withRSA")
            signer.initSign(keyPair.private)
            signer.update(tbs)
            val sigBytes = signer.sign()
            val sigBits = der(0x03, byteArrayOf(0) + sigBytes)
            return der(0x30, listOf(tbs, sigAlg, sigBits))
        }

        private fun utcTime(date: Date): ByteArray {
            val fmt = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US)
            fmt.timeZone = TimeZone.getTimeZone("UTC")
            return fmt.format(date).toByteArray(Charsets.US_ASCII)
        }

        private fun der(tag: Int, content: ByteArray): ByteArray =
            byteArrayOf(tag.toByte()) + derLength(content.size) + content

        private fun der(tag: Int, parts: List<ByteArray>): ByteArray {
            val out = ByteArrayOutputStream()
            parts.forEach { out.write(it) }
            return der(tag, out.toByteArray())
        }

        private fun derLength(length: Int): ByteArray = when {
            length < 0x80 -> byteArrayOf(length.toByte())
            else -> {
                val bytes = mutableListOf<Byte>()
                var rem = length
                while (rem > 0) {
                    bytes.add(0, (rem and 0xFF).toByte())
                    rem = rem ushr 8
                }
                byteArrayOf((0x80 or bytes.size).toByte()) + bytes.toByteArray()
            }
        }

        private fun derInteger(value: BigInteger): ByteArray {
            val raw = value.toByteArray()
            return der(0x02, raw)
        }

        private fun derOid(oid: String): ByteArray {
            val parts = oid.split('.').map { it.toInt() }
            val out = ByteArrayOutputStream()
            out.write(parts[0] * 40 + parts[1])
            for (i in 2 until parts.size) {
                var arc = parts[i]
                val stack = mutableListOf<Byte>()
                stack.add((arc and 0x7F).toByte())
                arc = arc ushr 7
                while (arc > 0) {
                    stack.add(0, ((arc and 0x7F) or 0x80).toByte())
                    arc = arc ushr 7
                }
                stack.forEach { out.write(it.toInt()) }
            }
            return der(0x06, out.toByteArray())
        }
    }
}
