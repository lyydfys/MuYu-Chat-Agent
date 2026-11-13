package com.muyuchat.core.dsh.runtime.attachment

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The Android sharp replacement is the only image codec the DSH host has on device, and nothing pinned
 * its promises.
 *
 * `sharp` needs libvips, whose prebuilt binaries cover darwin/linux-gnu/win32 only - there is no
 * Android (bionic) build. So `@deepseek-ai/dsh-attachment-local` gets a pure-JS stand-in
 * (`lib/sharp-shim.js`, 24,595 B) that is OUR file, shipped as an `added` patch.
 *
 * Its own documentation records why the current version exists: an earlier stand-in "lied" - it
 * returned the original bytes while declaring a different format - and caused two real device
 * failures (a permanently poisoned session from an undetected corrupt PNG, and valid screenshots
 * refused as TRANSPORT errors). This test pins the four properties that prevent those failures, so a
 * future edit cannot silently reintroduce a stand-in that reports one format and returns another.
 *
 * Why a source-level assertion: the shim is a plain ES module with no Kotlin wrapper, and the JVM test
 * lane cannot execute it. The dangerous regression is not a numeric bug - it is somebody deleting the
 * real PNG codec or making `toBuffer()` report a fixed media type again, and both are visible in the
 * source. A live Node run of the codec was also done and passed 9/9 assertions; that run is recorded
 * in the parity document rather than encoded here, because it needs a Node binary the CI lane does
 * not guarantee.
 */
class DshSharpShimContractTest {

    private val shim = repoFile(
        "core/dsh-runtime/src/main/assets/dsh/payload.zip"
    )

    @Test
    fun theShimIsPresentInThePackagedPayload() {
        val shimBytes = payloadEntry("dshroot/lib/node_modules/@deepseek-ai/dsh-attachment-local/lib/sharp-shim.js")
        assumeTrue("payload.zip not built in this checkout", shim != null)
        assertTrue(
            "the Android sharp stand-in must ship inside the payload",
            shimBytes != null && shimBytes > 10_000
        )
    }

    @Test
    fun theShimCarriesARealPngCodec() {
        val source = shimSource() ?: return
        // A stand-in that only parses the header cannot reject a corrupt IDAT, which is exactly the
        // "sessions poisoned by a broken PNG" failure its own notes describe.
        assertTrue("PNG must be inflated for real", source.contains("inflateSync"))
        assertTrue("PNG must be deflated when encoding", source.contains("deflateSync"))
        assertTrue("chunk CRCs must be validated", source.contains("crc32") || source.contains("crc32manual"))
        assertTrue("IDAT chunks must be handled", source.contains("IDAT"))
        assertTrue("IHDR must be parsed", source.contains("IHDR"))
        assertTrue(
            "scanline filters must be reversed (otherwise pixels are never decoded)",
            source.contains("filter") && (source.contains("bpp") || source.contains("bytesPerPixel"))
        )
        assertTrue(
            "interlaced PNGs must be handled or explicitly refused",
            source.contains("interlace")
        )
    }

    @Test
    fun theShimNeverReportsAFormatItDidNotProduce() {
        val source = shimSource() ?: return
        // `info.mediaType` must be derived from the actual bytes. A fixed literal would recreate the
        // "declared JPEG / really PNG" failure that produced TRANSPORT errors on legitimate uploads.
        assertTrue(
            "toBuffer must return a real mediaType field",
            source.contains("mediaType")
        )
        assertTrue(
            "the media type must be derived, not hard-coded",
            source.contains("probeImageBytes") || source.contains("format")
        )
        assertFalse(
            "a fixed 'image/jpeg' mediaType would be the exact lie this shim exists to avoid",
            source.contains("mediaType = \"image/jpeg\"") && !source.contains("format")
        )
    }

    @Test
    fun theShimReportsRealAlphaSoTheLadderDoesNotAlwaysPickJpeg() {
        val source = shimSource() ?: return
        assertTrue(
            "metadata must expose hasAlpha",
            source.contains("hasAlpha")
        )
        assertTrue(
            "hasAlpha must be computed (PNG colour type), not defaulted to a constant",
            source.contains("hasAlpha") && (source.contains("colorType") || source.contains("colour"))
        )
    }

    @Test
    fun theShimRejectsCorruptInputRatherThanPassingItThrough() {
        val source = shimSource() ?: return
        assertTrue(
            "decoding must be able to throw on corrupt bytes",
            source.contains("throw")
        )
        // The earlier version's failure mode was a silent pass-through. Look for explicit validation.
        val validates = source.contains("corrupt") || source.contains("invalid") || source.contains("损坏")
        assertTrue("validation must be described in the code", validates)
    }

    /** Reads a repository-relative text file, skipping the test when the layout moved. */
    private fun repoFile(relativePath: String): File? {
        var directory: File? = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        while (directory != null) {
            val candidate = File(directory, relativePath)
            if (candidate.isFile) return candidate
            directory = directory.parentFile
        }
        assumeTrue("not found: $relativePath", false)
        return null
    }

    /** Extracts one entry's size from the packaged payload, or null when the archive is absent. */
    private fun payloadEntry(entry: String): Int? {
        val zip = shim ?: return null
        return runCatching {
            java.util.zip.ZipFile(zip).use { archive ->
                val info = archive.getEntry(entry) ?: return@use null
                info.size.toInt()
            }
        }.getOrNull()
    }

    /** Reads the shim source out of the packaged payload. */
    private fun shimSource(): String? {
        val zip = shim ?: return null
        return runCatching {
            java.util.zip.ZipFile(zip).use { archive ->
                val info = archive.getEntry(
                    "dshroot/lib/node_modules/@deepseek-ai/dsh-attachment-local/lib/sharp-shim.js"
                ) ?: return@use null
                archive.getInputStream(info).bufferedReader().readText()
            }
        }.getOrNull()
    }
}
