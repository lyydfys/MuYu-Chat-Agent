package com.muyuchat.feature.dsh.workspace.device

import java.net.ServerSocket
import java.security.SecureRandom
import java.util.Vector
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.bouncycastle.tls.Certificate
import org.bouncycastle.tls.CertificateRequest
import org.bouncycastle.tls.DefaultTlsServer
import org.bouncycastle.tls.HashAlgorithm
import org.bouncycastle.tls.ProtocolVersion
import org.bouncycastle.tls.SignatureAlgorithm
import org.bouncycastle.tls.SignatureAndHashAlgorithm
import org.bouncycastle.tls.TlsCredentialedSigner
import org.bouncycastle.tls.TlsServerProtocol
import org.bouncycastle.tls.crypto.TlsCryptoParameters
import org.bouncycastle.tls.crypto.impl.bc.BcDefaultTlsCredentialedSigner
import org.bouncycastle.tls.crypto.impl.bc.BcTlsCrypto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Verifies Android 11+ wireless debugging `STLS` upgrade in [SocketAdbTransport]:
 * plain CNXN -> server replies STLS -> client echoes STLS -> TLS 1.3 mutual-cert RSA-PSS handshake
 * using [AdbIdentity]'s persistent RSA-2048 certificate -> CNXN -> shell command over TLS.
 */
class AdbStlsLoopbackTest {

    @get:Rule
    val temp: TemporaryFolder = TemporaryFolder()

    @Test
    fun `socket transport upgrades to TLS 1_3 on STLS and executes shell`() = runBlocking {
        val keyFile = temp.newFile("adbkey.pkcs8")
        val clientIdentity = AdbIdentity.loadOrCreate(keyFile)
        val serverIdentity = AdbPairingSelfSignedCertificate.generate()
        var sawClientCert = false
        var serverError: Throwable? = null

        val serverSocket = ServerSocket(0)
        val executor = Executors.newSingleThreadExecutor()
        try {
            val future = executor.submit {
                try {
                    serverSocket.accept().use { sock ->
                        val rawIn = sock.getInputStream()
                        val rawOut = sock.getOutputStream()
                        val cnxn = AdbPacketCodec.readPacket(rawIn) as AdbPacketRead.Ok
                        assertEquals(AdbCommand.CNXN, cnxn.header.command)

                        rawOut.write((AdbPacketCodec.encode(AdbCommand.STLS, AdbProtocol.STLS_VERSION, 0) as AdbPacketWrite.Ok).bytes)
                        rawOut.flush()
                        val stls = AdbPacketCodec.readPacket(rawIn) as AdbPacketRead.Ok
                        assertEquals(AdbCommand.STLS, stls.header.command)

                        val protocol = TlsServerProtocol(rawIn, rawOut)
                        val crypto = BcTlsCrypto(SecureRandom())
                        val server = object : DefaultTlsServer(crypto) {
                            override fun getProtocolVersions(): Array<ProtocolVersion> =
                                arrayOf(ProtocolVersion.TLSv13)

                            override fun getCertificateRequest(): CertificateRequest =
                                CertificateRequest(
                                    byteArrayOf(),
                                    Vector<Any>(
                                        listOf(
                                            SignatureAndHashAlgorithm.rsa_pss_rsae_sha256
                                        )
                                    ),
                                    null,
                                    null
                                )

                            override fun notifyClientCertificate(clientCertificate: Certificate?) {
                                sawClientCert = clientCertificate != null && !clientCertificate.isEmpty
                            }

                            override fun getCredentials(): TlsCredentialedSigner =
                                BcDefaultTlsCredentialedSigner(
                                    TlsCryptoParameters(context),
                                    crypto,
                                    serverIdentity.privateKeyParameter(),
                                    serverIdentity.toBcCertificate(crypto),
                                    SignatureAndHashAlgorithm(
                                        HashAlgorithm.sha256,
                                        SignatureAlgorithm.ecdsa
                                    )
                                )
                        }
                        protocol.accept(server)

                        val tlsIn = protocol.inputStream
                        val tlsOut = protocol.outputStream
                        val banner = "device::ro.product.name=test\u0000".toByteArray(Charsets.UTF_8)
                        tlsOut.write(
                            (AdbPacketCodec.encode(
                                AdbCommand.CNXN,
                                AdbProtocol.VERSION_SKIP_CHECKSUM,
                                4096,
                                banner,
                                skipChecksum = true
                            ) as AdbPacketWrite.Ok).bytes
                        )
                        tlsOut.flush()

                        val open = AdbPacketCodec.readPacket(tlsIn, skipChecksum = true) as AdbPacketRead.Ok
                        assertEquals(AdbCommand.OPEN, open.header.command)
                        val local = open.header.arg0
                        tlsOut.write((AdbPacketCodec.encode(AdbCommand.OKAY, 9, local, skipChecksum = true) as AdbPacketWrite.Ok).bytes)
                        tlsOut.write((AdbPacketCodec.encode(AdbCommand.WRTE, 9, local, "ok\n".toByteArray(), skipChecksum = true) as AdbPacketWrite.Ok).bytes)
                        tlsOut.flush()
                        val ack = AdbPacketCodec.readPacket(tlsIn, skipChecksum = true) as AdbPacketRead.Ok
                        assertEquals(AdbCommand.OKAY, ack.header.command)
                        tlsOut.write((AdbPacketCodec.encode(AdbCommand.CLSE, 9, local, skipChecksum = true) as AdbPacketWrite.Ok).bytes)
                        tlsOut.flush()
                        protocol.close()
                    }
                } catch (t: Throwable) {
                    serverError = t
                }
            }

            val transport = SocketAdbTransport(identity = { clientIdentity })
            try {
                assertTrue(transport.connect(DshAdbEndpoint("127.0.0.1", serverSocket.localPort)))
                val res = transport.shell("echo ok")
                future.get(5, TimeUnit.SECONDS)
                serverError?.let { throw AssertionError("STLS server failed: $it", it) }
                assertTrue("server must receive RSA-2048 client cert", sawClientCert)
                assertEquals(0, res.exitCode)
                assertEquals("ok\n", res.stdout)
                assertNotNull(clientIdentity.toTlsCertificateDer())
            } finally {
                transport.close()
            }
        } finally {
            serverSocket.close()
            executor.shutdownNow()
        }
    }
}
