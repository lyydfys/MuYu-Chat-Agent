package com.muyuchat.mca.safety

import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OpenNsfw2ModelInstallerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `installFromStream verifies exact byte count and sha256 before atomic commit`() {
        val payload = ByteArray(1024) { (it * 13).toByte() }
        val expectedSha = MessageDigest.getInstance("SHA-256")
            .digest(payload)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val target = File(tempFolder.newFolder("safety"), "open_nsfw2.mnn")

        val installed = OpenNsfw2ModelInstaller.installFromStream(
            source = ByteArrayInputStream(payload),
            targetFile = target,
            expectedSizeBytes = payload.size.toLong(),
            expectedSha256 = expectedSha
        )
        assertTrue(installed.isFile)
        assertEquals(payload.size.toLong(), installed.length())
        assertFalse(File(target.parentFile, "${target.name}.part").exists())
    }

    @Test
    fun `installFromStream rejects corrupted sha256 or wrong size and removes part file`() {
        val payload = "corrupt-nsfw-weights".toByteArray()
        val target = File(tempFolder.newFolder("safety_fail"), "open_nsfw2.mnn")

        try {
            OpenNsfw2ModelInstaller.installFromStream(
                source = ByteArrayInputStream(payload),
                targetFile = target,
                expectedSizeBytes = payload.size.toLong(),
                expectedSha256 = "f".repeat(64)
            )
            fail("Expected SHA-256 mismatch failure")
        } catch (_: IllegalArgumentException) {
            // expected
        }
        assertFalse(target.exists())
        assertFalse(File(target.parentFile, "${target.name}.part").exists())

        try {
            OpenNsfw2ModelInstaller.installFromStream(
                source = ByteArrayInputStream(payload),
                targetFile = target,
                expectedSizeBytes = payload.size.toLong() + 10L,
                expectedSha256 = "0".repeat(64)
            )
            fail("Expected size mismatch failure")
        } catch (_: IllegalArgumentException) {
            // expected
        }
        assertFalse(target.exists())
        assertFalse(File(target.parentFile, "${target.name}.part").exists())
    }
}
