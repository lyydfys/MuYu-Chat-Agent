package com.muyuchat.feature.settings.update

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The archive check is the last line before the system installer runs an APK, so these tests concentrate on what must be refused: a wrong digest,
 * a wrong size, an oversized body, and a stream that dies halfway. In every refusal the partial file must be gone - a half-written APK left on
 * disk is the one failure mode that could reach the installer through some other path later.
 */
class McaUpdateArchiveTest {

    private val directory: File = Files.createTempDirectory("mca-update-test").toFile()
    private val payload = "MCA update payload".toByteArray()

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @After
    fun clean() {
        directory.deleteRecursively()
    }

    @Test
    fun `a matching archive is accepted and written whole`() {
        val target = File(directory, "update.apk")
        val result = McaUpdateArchive.copyAndVerify(
            ByteArrayInputStream(payload), target, sha256(payload), payload.size.toLong()
        )

        assertTrue(result.isSuccess)
        assertEquals(payload.size.toLong(), result.getOrThrow().bytes)
        assertTrue(target.exists())
        assertEquals(payload.size.toLong(), target.length())
    }

    @Test
    fun `a wrong digest is refused and the partial file removed`() {
        val target = File(directory, "update.apk")
        val result = McaUpdateArchive.copyAndVerify(
            ByteArrayInputStream(payload), target, "0".repeat(64), null
        )

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is McaUpdateArchive.Refused)
        val failure = (result.exceptionOrNull() as McaUpdateArchive.Refused).failure
        assertTrue(failure is McaUpdateArchive.Failure.DigestMismatch)
        assertTrue("partial file must not survive", !target.exists())
    }

    @Test
    fun `a size mismatch is refused before the digest is considered`() {
        val target = File(directory, "update.apk")
        val result = McaUpdateArchive.copyAndVerify(
            ByteArrayInputStream(payload), target, sha256(payload), payload.size + 1L
        )

        val failure = (result.exceptionOrNull() as McaUpdateArchive.Refused).failure
        assertTrue(failure is McaUpdateArchive.Failure.SizeMismatch)
        assertTrue(!target.exists())
    }

    @Test
    fun `a body larger than the ceiling is refused promptly`() {
        val target = File(directory, "update.apk")
        val result = McaUpdateArchive.copyAndVerify(
            ByteArrayInputStream(ByteArray(200_000)), target, sha256(payload), null, maxBytes = 64 * 1024
        )

        val failure = (result.exceptionOrNull() as McaUpdateArchive.Refused).failure
        assertTrue(failure is McaUpdateArchive.Failure.TooLarge)
        assertTrue(!target.exists())
    }

    @Test
    fun `a stream that fails midway leaves nothing behind`() {
        val target = File(directory, "update.apk")
        val broken = object : InputStream() {
            private var served = false
            override fun read(): Int {
                if (served) throw IOException("connection reset")
                served = true
                return 'x'.code
            }
        }

        val result = McaUpdateArchive.copyAndVerify(broken, target, sha256(payload), null)

        assertTrue(result.isFailure)
        assertTrue((result.exceptionOrNull() as McaUpdateArchive.Refused).failure is McaUpdateArchive.Failure.Io)
        assertTrue(!target.exists())
    }

    @Test
    fun `plain http is refused before any socket is opened`() {
        val manifest = McaUpdateManifest(120, "1.2.0", "http://example.com/a.apk", "a".repeat(64), null)
        val result = McaUpdateArchive.download("http://example.com/a.apk", File(directory, "a.apk"), manifest)

        assertTrue(result.isFailure)
        val failure = (result.exceptionOrNull() as McaUpdateArchive.Refused).failure
        assertTrue(failure is McaUpdateArchive.Failure.Io)
    }
}
