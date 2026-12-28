package com.muyuchat.feature.dsh.workspace.device

import java.net.ServerSocket
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.bouncycastle.tls.CertificateRequest
import org.bouncycastle.tls.DefaultTlsServer
import org.bouncycastle.tls.ProtocolVersion
import org.bouncycastle.tls.TlsCredentialedSigner
import org.bouncycastle.tls.TlsServerProtocol
import java.util.Vector
import org.bouncycastle.tls.crypto.TlsCryptoParameters
import org.bouncycastle.tls.crypto.impl.bc.BcDefaultTlsCredentialedSigner
import org.bouncycastle.tls.crypto.impl.bc.BcTlsCrypto
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Verifies real BouncyCastle TLS 1.3 handshake + client cert auth + `exportKeyingMaterial("adb-label\0", null, 64)`
 * across an actual loopback socket — catches runtime bctls exceptions before shipping to a phone.
 */
class AdbPairingTlsLoopbackTest {

    @Test
    fun `tls 1_3 loopback handshake exports identical 64-byte adb-label material`() {
        val random = SecureRandom()
        val serverIdentity = AdbPairingSelfSignedCertificate.generate()
        var serverExporter: ByteArray? = null
        var serverError: Throwable? = null
        val serverSocket = ServerSocket(0)
        val executor = Executors.newSingleThreadExecutor()
        try {
            val future = executor.submit {
                try {
                    serverSocket.accept().use { sock ->
                        val protocol = TlsServerProtocol(sock.getInputStream(), sock.getOutputStream())
                        val crypto = BcTlsCrypto(random)
                        val server = object : DefaultTlsServer(crypto) {
                            override fun getProtocolVersions(): Array<ProtocolVersion> =
                                arrayOf(ProtocolVersion.TLSv13)

                            override fun getCertificateRequest(): CertificateRequest =
                                CertificateRequest(
                                    byteArrayOf(),
                                    Vector<Any>(
                                        listOf(
                                            org.bouncycastle.tls.SignatureAndHashAlgorithm(
                                                org.bouncycastle.tls.HashAlgorithm.sha256,
                                                org.bouncycastle.tls.SignatureAlgorithm.ecdsa
                                            )
                                        )
                                    ),
                                    null,
                                    null
                                )

                            override fun notifyClientCertificate(clientCertificate: org.bouncycastle.tls.Certificate?) = Unit

                            override fun getCredentials(): TlsCredentialedSigner =
                                BcDefaultTlsCredentialedSigner(
                                    TlsCryptoParameters(context),
                                    crypto,
                                    serverIdentity.privateKeyParameter(),
                                    serverIdentity.toBcCertificate(crypto),
                                    org.bouncycastle.tls.SignatureAndHashAlgorithm(
                                        org.bouncycastle.tls.HashAlgorithm.sha256,
                                        org.bouncycastle.tls.SignatureAlgorithm.ecdsa
                                    )
                                )

                            override fun notifyHandshakeComplete() {
                                super.notifyHandshakeComplete()
                                serverExporter = context.exportKeyingMaterial(
                                    AdbPairingTls.ADB_EXPORTED_KEY_LABEL,
                                    null,
                                    AdbPairingController.EXPORTER_BYTES
                                )
                            }
                        }
                        protocol.accept(server)
                    }
                        } catch (t: Throwable) {
                    t.printStackTrace()
                    serverError = t
                }
            }

            try {
                AdbPairingTls().connect("127.0.0.1", serverSocket.localPort, 5_000L).use { ch ->
                    assertEquals(AdbPairingController.EXPORTER_BYTES, ch.exporterMaterial.size)
                    future.get(5, TimeUnit.SECONDS)
                    serverError?.let { throw it }
                    assertArrayEquals(serverExporter, ch.exporterMaterial)
                }
            } catch (t: Throwable) {
                runCatching { future.get(2, TimeUnit.SECONDS) }
                serverError?.let { throw AssertionError("Server failed: $it", it) }
                throw t
            }
        } finally {
            serverSocket.close()
            executor.shutdownNow()
        }
    }
}
