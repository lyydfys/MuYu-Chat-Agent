package com.muyuchat.core.dsh.runtime.payload

import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DshComponentTest {
    private val body = "payload".toByteArray()
    private val sha = MessageDigest.getInstance("SHA-256").digest(body).joinToString("") { "%02x".format(it) }
    private val host = DshPayloadManifest(
        1, "test", "dsh/payload.zip", body.size.toLong(), sha, "libdshnode.so", 8, sha,
        "kernel.js", "runtime/lib", 1, listOf(DshPayloadCriticalFile("kernel.js", 7, sha)),
        DshPayloadSourceInfo(null, null, null), emptyList()
    )

    private fun packageBytes(api: Int = 1): ByteArray {
        val meta = JSONObject().put("format", "MCA-DSH-1").put("revision", 1).put("channel", "preview")
            .put("hostApi", api).put("manifest", JSONObject(host.toJson())).toString().toByteArray()
        val signer = Signature.getInstance("SHA256withRSA")
        signer.initSign(keys.private)
        signer.update(meta)
        return ByteBuffer.allocate(4).putInt(meta.size).array() + meta + signer.sign() + body
    }

    private fun read(bytes: ByteArray, expected: DshPayloadManifest = host) =
        DshComponent.read(ByteArrayInputStream(bytes), keys.public.encoded, expected)

    @Test fun acceptsSignedPackageAndRejectsPartialOrModifiedPayload() {
        val data = packageBytes()
        val item = read(data)
        assertEquals(item.bytes, data.size.toLong())
        val file = File.createTempFile("dsh", ".mcadsh")
        try {
            file.writeBytes(data)
            item.verify(file)
            file.writeBytes(data.dropLast(1).toByteArray())
            assertTrue(runCatching { item.verify(file) }.isFailure)
            data[data.lastIndex] = 0
            file.writeBytes(data)
            assertTrue(runCatching { item.verify(file) }.isFailure)
        } finally {
            file.delete()
        }
    }

    @Test fun rejectsForgedHeadersBadSizesAndIncompatibleHosts() {
        val data = packageBytes()
        assertTrue(runCatching { read(data, host.copy(nodeSha256 = "f".repeat(64))) }.isFailure)
        assertTrue(runCatching { read(packageBytes(api = 2)) }.isFailure)
        data[12] = 0
        assertTrue(runCatching { read(data) }.isFailure)
        assertTrue(runCatching { read(byteArrayOf(127, 0, 0, 0)) }.isFailure)
    }

    companion object {
        private val keys by lazy { KeyPairGenerator.getInstance("RSA").apply { initialize(3072) }.generateKeyPair() }
    }
}
