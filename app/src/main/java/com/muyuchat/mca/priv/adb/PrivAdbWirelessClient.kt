package com.muyuchat.mca.priv.adb

import android.util.Log
import com.muyuchat.feature.dsh.workspace.device.Spake2Curve25519
import com.muyuchat.feature.dsh.workspace.device.Spake2Curve25519Role
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLSocket
import org.bouncycastle.tls.CertificateRequest
import org.bouncycastle.tls.DefaultTlsClient
import org.bouncycastle.tls.ProtocolVersion
import org.bouncycastle.tls.TlsAuthentication
import org.bouncycastle.tls.TlsClientProtocol
import org.bouncycastle.tls.TlsCredentials
import org.bouncycastle.tls.TlsServerCertificate
import org.bouncycastle.tls.crypto.TlsCryptoParameters
import org.bouncycastle.tls.crypto.impl.bc.BcDefaultTlsCredentialedSigner
import org.bouncycastle.tls.crypto.impl.bc.BcTlsCrypto

/**
 * 机内无线调试（Android 11+ ADB over Wi-Fi）客户端：
 * 1. **配对**：TLS 1.3 + `exportKeyingMaterial("adb-label\0", 64)` + Curve25519 SPAKE2 +
 *    HKDF-SHA256 派生的 AES-128-GCM + 8192 字节 AOSP `PeerInfo` 交换；
 * 2. **连接并启动**：ADB `CNXN` → `STLS`（TLS 1.3 双向 RSA 证书鉴权，兼容明文 `AUTH`）→
 *    `OPEN("shell:sh <start.sh>\0")` 拉起内置特权服务端 `PrivServer`；
 * 3. **Root 兜底**：设备具备 `su` 时直接执行 `su -c sh <start.sh>`。
 */
internal object PrivAdbWirelessClient {

    private const val TAG = "MCA-PRIV-ADB"

    // AOSP pairing_connection.cpp / aes_128_gcm.cpp 精确常量
    private const val EXPORTED_KEY_LABEL = "adb-label\u0000"
    private const val EXPORTED_KEY_SIZE = 64
    private const val HKDF_INFO = "adb pairing_auth aes-128-gcm key"
    private const val PAIRING_HEADER_SIZE = 6
    private const val PAIRING_VERSION: Byte = 1
    private const val PACKET_TYPE_SPAKE2_MSG: Byte = 0
    private const val PACKET_TYPE_PEER_INFO: Byte = 1
    private const val PEER_INFO_SIZE = 8192
    private const val PEER_INFO_TYPE_ADB_RSA_PUB_KEY: Byte = 0
    private const val MAX_PAIRING_PAYLOAD = 16_384

    // ADB 协议常量（小端 4 字节魔数）
    private const val A_CNXN = 0x4e584e43 // "CNXN"
    private const val A_AUTH = 0x48545541 // "AUTH"
    private const val A_STLS = 0x534c5453 // "STLS"
    private const val A_OPEN = 0x4e45504f // "OPEN"
    private const val A_OKAY = 0x59414b4f // "OKAY"
    private const val A_CLSE = 0x45534c43 // "CLSE"
    private const val A_WRTE = 0x45545257 // "WRTE"

    private const val A_VERSION = 0x01000001
    private const val A_MAXDATA = 1024 * 1024
    private const val STLS_VERSION = 0x01000000
    private const val AUTH_TOKEN = 1
    private const val AUTH_SIGNATURE = 2
    private const val AUTH_RSAPUBLICKEY = 3

    private const val CONNECT_TIMEOUT_MS = 5_000
    private const val PAIRING_READ_TIMEOUT_MS = 15_000
    private const val SHELL_READ_TIMEOUT_MS = 6_000

    sealed interface PairResult {
        data object Success : PairResult
        data class Failure(val reason: String) : PairResult
    }

    sealed interface ShellResult {
        data class Success(val stdout: String) : ShellResult
        data class Failure(val reason: String) : ShellResult
    }

    /** 探测本机是否存在可执行 `su` 二进制。 */
    fun hasSuBinary(): Boolean {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/su/bin/su",
            "/data/adb/ksu/bin/su",
            "/data/adb/magisk/su"
        )
        return candidates.any { java.io.File(it).canExecute() }
    }

    /** Root 设备一键静默启动 `start.sh`。 */
    fun tryStartViaRoot(scriptPath: String): Boolean = runCatching {
        val process = ProcessBuilder("su", "-c", "sh $scriptPath")
            .redirectErrorStream(true)
            .start()
        val finished = process.waitFor(5, TimeUnit.SECONDS)
        if (!finished) {
            process.destroyForcibly()
            false
        } else {
            process.exitValue() == 0
        }
    }.getOrDefault(false)

    /**
     * 与本机 Android 11+ 无线调试配对端口执行 SPAKE2 + PeerInfo 交换。
     * 必须在后台 IO 线程调用。
     */
    fun pair(
        host: String,
        port: Int,
        pairingCode: String,
        identity: PrivAdbIdentity
    ): PairResult {
        val code = pairingCode.trim()
        if (code.length != 6 || !code.all { it in '0'..'9' }) {
            return PairResult.Failure("配对码必须是 6 位数字")
        }
        if (port !in 1..65_535) {
            return PairResult.Failure("配对端口无效：$port")
        }

        val socket = Socket()
        var tlsProtocol: TlsClientProtocol? = null
        return try {
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            socket.soTimeout = PAIRING_READ_TIMEOUT_MS

            val random = SecureRandom()
            val crypto = BcTlsCrypto(random)
            val tlsClient = PairingTlsClient(crypto, identity)
            tlsProtocol = TlsClientProtocol(socket.getInputStream(), socket.getOutputStream())
            tlsProtocol.connect(tlsClient)

            val exporter = tlsClient.exportedKeyMaterial
                ?: return PairResult.Failure("TLS 密钥导出失败")
            val input = tlsProtocol.inputStream
            val output = tlsProtocol.outputStream

            // 1. Curve25519 SPAKE2 交换
            val password = code.toByteArray(Charsets.UTF_8) + exporter
            val alice = Spake2Curve25519.startForAdb(Spake2Curve25519Role.ALICE, password, random)
            writePairingPacket(output, PACKET_TYPE_SPAKE2_MSG, alice.share)

            val (serverMsgType, serverShare) = readPairingPacket(input)
            if (serverMsgType != PACKET_TYPE_SPAKE2_MSG || serverShare.size != Spake2Curve25519.SHARE_SIZE) {
                return PairResult.Failure("设备返回的 SPAKE2 数据无效")
            }
            val keyMaterial = alice.keyMaterial(serverShare)
                ?: return PairResult.Failure("SPAKE2 密钥协商失败，请核对 6 位配对码")

            // 2. HKDF-SHA256 派生 AES-128-GCM 密钥
            val aesKey = hkdfSha256(
                ikm = keyMaterial,
                salt = ByteArray(0),
                info = HKDF_INFO.toByteArray(Charsets.UTF_8),
                length = 16
            )

            // 3. 构造并加密 8192 字节 AOSP PeerInfo
            val peerInfoPlain = ByteArray(PEER_INFO_SIZE)
            peerInfoPlain[0] = PEER_INFO_TYPE_ADB_RSA_PUB_KEY
            val pubKeyBytes = identity.adbPublicKeyPayload()
            val copyLen = minOf(pubKeyBytes.size, PEER_INFO_SIZE - 1)
            System.arraycopy(pubKeyBytes, 0, peerInfoPlain, 1, copyLen)

            val encryptedPeerInfo = aesGcmEncrypt(aesKey, sequenceNonce(0L), peerInfoPlain)
            writePairingPacket(output, PACKET_TYPE_PEER_INFO, encryptedPeerInfo)

            // 4. 读取并验签设备返回的 PeerInfo
            val (peerReplyType, encryptedServerPeer) = readPairingPacket(input)
            if (peerReplyType != PACKET_TYPE_PEER_INFO) {
                return PairResult.Failure("配对码错误或设备拒绝配对")
            }
            val decryptedServerPeer = aesGcmDecrypt(aesKey, sequenceNonce(0L), encryptedServerPeer)
                ?: return PairResult.Failure("配对码错误（PeerInfo 验签失败）")

            Log.i(TAG, "Wireless ADB pairing succeeded (peerInfo=${decryptedServerPeer.size}B)")
            PairResult.Success
        } catch (e: Throwable) {
            Log.w(TAG, "Wireless ADB pairing failed: ${e.javaClass.simpleName}: ${e.message}")
            PairResult.Failure(e.message ?: e.javaClass.simpleName)
        } finally {
            runCatching { tlsProtocol?.close() }
            runCatching { socket.close() }
        }
    }

    /**
     * 连接本机无线调试连接端口（`_adb-tls-connect._tcp`），完成 `STLS` TLS 1.3 鉴权并执行 shell 命令。
     * 必须在后台 IO 线程调用。
     */
    fun connectAndRunShell(
        host: String,
        port: Int,
        command: String,
        identity: PrivAdbIdentity
    ): ShellResult {
        if (port !in 1..65_535) {
            return ShellResult.Failure("连接端口无效：$port")
        }
        val plainSocket = Socket()
        var sslSocket: SSLSocket? = null
        return try {
            plainSocket.tcpNoDelay = true
            plainSocket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            plainSocket.soTimeout = SHELL_READ_TIMEOUT_MS

            var input: InputStream = plainSocket.getInputStream()
            var output: OutputStream = plainSocket.getOutputStream()

            // 1. 发送 CNXN
            writeAdbMessage(
                output,
                A_CNXN,
                A_VERSION,
                A_MAXDATA,
                "host::\u0000".toByteArray(Charsets.UTF_8)
            )

            // 2. 处理 STLS（Android 11+ 无线调试）或 AUTH（明文 TCP ADB）
            var connected = false
            var signedOnce = false
            while (!connected) {
                val msg = readAdbMessage(input)
                when (msg.command) {
                    A_CNXN -> connected = true
                    A_STLS -> {
                        writeAdbMessage(output, A_STLS, STLS_VERSION, 0, ByteArray(0))
                        val upgraded = identity.createStlsSocketFactory()
                            .createSocket(plainSocket, host, port, true) as SSLSocket
                        upgraded.soTimeout = SHELL_READ_TIMEOUT_MS
                        upgraded.startHandshake()
                        sslSocket = upgraded
                        input = upgraded.inputStream
                        output = upgraded.outputStream
                    }
                    A_AUTH -> {
                        if (msg.arg0 != AUTH_TOKEN) {
                            return ShellResult.Failure("ADB 认证类型不支持：${msg.arg0}")
                        }
                        if (!signedOnce) {
                            signedOnce = true
                            writeAdbMessage(output, A_AUTH, AUTH_SIGNATURE, 0, identity.signToken(msg.payload))
                        } else {
                            writeAdbMessage(output, A_AUTH, AUTH_RSAPUBLICKEY, 0, identity.adbPublicKeyPayload())
                            return ShellResult.Failure("本机尚未信任此公钥，请先完成配对")
                        }
                    }
                    else -> return ShellResult.Failure("握手收到意外指令：0x${msg.command.toString(16)}")
                }
            }

            // 3. OPEN shell:<command>
            val localId = 1
            writeAdbMessage(output, A_OPEN, localId, 0, "shell:$command\u0000".toByteArray(Charsets.UTF_8))

            val sink = ByteArrayOutputStream()
            var remoteId = 0
            val deadline = System.currentTimeMillis() + SHELL_READ_TIMEOUT_MS
            while (System.currentTimeMillis() < deadline) {
                val msg = runCatching { readAdbMessage(input) }.getOrNull() ?: break
                when (msg.command) {
                    A_OKAY -> if (msg.arg1 == localId) remoteId = msg.arg0
                    A_WRTE -> if (msg.arg1 == localId) {
                        if (remoteId == 0) remoteId = msg.arg0
                        sink.write(msg.payload)
                        writeAdbMessage(output, A_OKAY, localId, remoteId, ByteArray(0))
                    }
                    A_CLSE -> if (msg.arg1 == localId) break
                }
            }

            ShellResult.Success(sink.toString(Charsets.UTF_8.name()))
        } catch (e: Throwable) {
            Log.w(TAG, "Wireless ADB connect/shell failed: ${e.javaClass.simpleName}: ${e.message}")
            ShellResult.Failure(e.message ?: e.javaClass.simpleName)
        } finally {
            runCatching { sslSocket?.close() }
            runCatching { plainSocket.close() }
        }
    }

    // ---- Pairing TLS Client ----

    private class PairingTlsClient(
        private val bcCrypto: BcTlsCrypto,
        private val identity: PrivAdbIdentity
    ) : DefaultTlsClient(bcCrypto) {

        var exportedKeyMaterial: ByteArray? = null
            private set

        override fun getProtocolVersions(): Array<ProtocolVersion> = arrayOf(ProtocolVersion.TLSv13)

        override fun getAuthentication(): TlsAuthentication = object : TlsAuthentication {
            override fun notifyServerCertificate(serverCertificate: TlsServerCertificate?) = Unit

            override fun getClientCredentials(certificateRequest: CertificateRequest?): TlsCredentials? {
                if (certificateRequest == null) return null
                return BcDefaultTlsCredentialedSigner(
                    TlsCryptoParameters(context),
                    bcCrypto,
                    identity.bcPrivateKeyParameter(),
                    identity.toBcCertificate(bcCrypto),
                    null
                )
            }
        }

        override fun notifyHandshakeComplete() {
            super.notifyHandshakeComplete()
            exportedKeyMaterial = context.exportKeyingMaterial(EXPORTED_KEY_LABEL, null, EXPORTED_KEY_SIZE)
        }
    }

    // ---- Pairing Framing & Crypto Helpers ----

    private fun writePairingPacket(output: OutputStream, type: Byte, payload: ByteArray) {
        val header = ByteBuffer.allocate(PAIRING_HEADER_SIZE)
            .order(ByteOrder.BIG_ENDIAN)
            .put(PAIRING_VERSION)
            .put(type)
            .putInt(payload.size)
            .array()
        output.write(header)
        output.write(payload)
        output.flush()
    }

    private fun readPairingPacket(input: InputStream): Pair<Byte, ByteArray> {
        val header = readExactly(input, PAIRING_HEADER_SIZE)
        val buf = ByteBuffer.wrap(header).order(ByteOrder.BIG_ENDIAN)
        val version = buf.get()
        val type = buf.get()
        val size = buf.int
        if (version != PAIRING_VERSION || size <= 0 || size > MAX_PAIRING_PAYLOAD) {
            throw IllegalStateException("无效的配对包头 (v=$version, size=$size)")
        }
        return type to readExactly(input, size)
    }

    /** RFC 5869 HKDF-SHA256，与 BoringSSL `HKDF(..., EVP_sha256(), ...)` 字节一致。 */
    private fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        val effectiveSalt = if (salt.isEmpty()) ByteArray(32) else salt
        val prk = hmacSha256(effectiveSalt, ikm)
        val result = ByteArrayOutputStream()
        var previous = ByteArray(0)
        var counter = 1
        while (result.size() < length) {
            val macInput = ByteArrayOutputStream()
            macInput.write(previous)
            macInput.write(info)
            macInput.write(counter)
            previous = hmacSha256(prk, macInput.toByteArray())
            result.write(previous)
            counter++
        }
        return result.toByteArray().copyOf(length)
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    /** AOSP `Aes128Gcm` 12 字节 nonce：前 8 字节为小端 uint64 序列号，后 4 字节为 0。 */
    private fun sequenceNonce(seq: Long): ByteArray = ByteBuffer.allocate(12)
        .order(ByteOrder.LITTLE_ENDIAN)
        .putLong(seq)
        .putInt(0)
        .array()

    private fun aesGcmEncrypt(key: ByteArray, nonce: ByteArray, plaintext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        return cipher.doFinal(plaintext)
    }

    private fun aesGcmDecrypt(key: ByteArray, nonce: ByteArray, ciphertext: ByteArray): ByteArray? = runCatching {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        cipher.doFinal(ciphertext)
    }.getOrNull()

    // ---- ADB Wire Framing ----

    private data class AdbMessage(
        val command: Int,
        val arg0: Int,
        val arg1: Int,
        val payload: ByteArray
    )

    private fun writeAdbMessage(
        output: OutputStream,
        command: Int,
        arg0: Int,
        arg1: Int,
        payload: ByteArray
    ) {
        var checksum = 0
        for (b in payload) checksum += (b.toInt() and 0xFF)
        val header = ByteBuffer.allocate(24)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(command)
            .putInt(arg0)
            .putInt(arg1)
            .putInt(payload.size)
            .putInt(checksum)
            .putInt(command xor -1)
            .array()
        output.write(header)
        if (payload.isNotEmpty()) output.write(payload)
        output.flush()
    }

    private fun readAdbMessage(input: InputStream): AdbMessage {
        val header = readExactly(input, 24)
        val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val command = buf.int
        val arg0 = buf.int
        val arg1 = buf.int
        val dataLength = buf.int
        buf.int // checksum
        val magic = buf.int
        if (magic != (command xor -1) || dataLength < 0 || dataLength > A_MAXDATA) {
            throw IllegalStateException("无效的 ADB 帧头")
        }
        val payload = if (dataLength > 0) readExactly(input, dataLength) else ByteArray(0)
        return AdbMessage(command, arg0, arg1, payload)
    }

    private fun readExactly(input: InputStream, length: Int): ByteArray {
        val buffer = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(buffer, offset, length - offset)
            if (read < 0) throw EOFException("连接提前关闭 ($offset/$length)")
            offset += read
        }
        return buffer
    }
}
