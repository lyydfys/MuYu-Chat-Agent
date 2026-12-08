package com.muyuchat.mca

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OfficialEsrganUpscalerDownloaderTest {
    @Test
    fun presetUriParsesBothRecommendedEsrganModelsAndIgnoresContentUris() {
        assertEquals(
            RecommendedEsrganUpscalerPreset.REALESRGAN_X4PLUS,
            OfficialEsrganUpscalerDownloader.fromPresetUriOrNull("mca-upscaler-preset://realesrgan-x4plus")
        )
        assertEquals(
            RecommendedEsrganUpscalerPreset.REALESRGAN_X4PLUS_ANIME_6B,
            OfficialEsrganUpscalerDownloader.fromPresetUriOrNull("mca-upscaler-preset://realesrgan-x4plus-anime-6b")
        )
        assertNull(
            OfficialEsrganUpscalerDownloader.fromPresetUriOrNull("content://com.android.providers/doc/1")
        )
        assertNull(
            OfficialEsrganUpscalerDownloader.fromPresetUriOrNull("mca-upscaler-preset://unknown")
        )
    }

    @Test
    fun mirrorFallbackMovesFromHfMirrorToHuggingFaceAndReportsProgress() {
        val requestedUrls = mutableListOf<String>()
        val progressEvents = mutableListOf<Pair<Long, Long?>>()
        val payload = byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4) + ByteArray(64) { 7 }

        val result = OfficialEsrganUpscalerDownloader.downloadInto(
            preset = RecommendedEsrganUpscalerPreset.REALESRGAN_X4PLUS,
            openConnection = { url ->
                requestedUrls += url
                if (url.contains("hf-mirror.com")) {
                    FakeHttpConnection(url, statusCode = 503, body = ByteArray(0))
                } else {
                    FakeHttpConnection(url, statusCode = 200, body = payload)
                }
            },
            commitStream = { fileNameHint, displayName, source, onBytes ->
                val bytes = source.readBytes()
                onBytes(bytes.size.toLong())
                Triple(fileNameHint, displayName, bytes.size)
            },
            onProgress = { downloaded, total ->
                progressEvents += downloaded to total
            }
        )

        assertEquals(2, requestedUrls.size)
        assertTrue(requestedUrls[0].startsWith("https://hf-mirror.com/"))
        assertTrue(requestedUrls[1].startsWith("https://huggingface.co/"))
        assertEquals("RealESRGAN_x4plus.pth", result.first)
        assertEquals("RealESRGAN_x4plus", result.second)
        assertEquals(payload.size, result.third)
        assertEquals(listOf(payload.size.toLong() to payload.size.toLong()), progressEvents)
    }

    @Test
    fun allMirrorsFailingThrowsActionableIoException() {
        val error = assertThrows(IOException::class.java) {
            OfficialEsrganUpscalerDownloader.downloadInto(
                preset = RecommendedEsrganUpscalerPreset.REALESRGAN_X4PLUS_ANIME_6B,
                openConnection = { url ->
                    FakeHttpConnection(url, statusCode = 502, body = ByteArray(0))
                },
                commitStream = { _, _, _, _ -> Unit }
            )
        }
        assertTrue(error.message.orEmpty().contains("RealESRGAN_x4plus_anime_6B"))
        assertTrue(error.message.orEmpty().contains("HTTP 502"))
    }

    @Test
    fun invalidStreamFromFirstMirrorFallsBackToSecondMirror() {
        val requestedUrls = mutableListOf<String>()
        val validZip = byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4) + ByteArray(32) { 1 }
        val htmlErrorPage = "<html>503</html>".toByteArray()

        val acceptedSize = OfficialEsrganUpscalerDownloader.downloadInto(
            preset = RecommendedEsrganUpscalerPreset.REALESRGAN_X4PLUS_ANIME_6B,
            openConnection = { url ->
                requestedUrls += url
                if (url.contains("hf-mirror.com")) {
                    FakeHttpConnection(url, statusCode = 200, body = htmlErrorPage)
                } else {
                    FakeHttpConnection(url, statusCode = 200, body = validZip)
                }
            },
            commitStream = { _, _, source, _ ->
                val bytes = source.readBytes()
                require(bytes.size >= 2 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) {
                    "PyTorch/ckpt 文件头无效"
                }
                bytes.size
            }
        )

        assertEquals(2, requestedUrls.size)
        assertEquals(validZip.size, acceptedSize)
    }

    private class FakeHttpConnection(
        url: String,
        private val statusCode: Int,
        private val body: ByteArray
    ) : HttpURLConnection(URL(url)) {
        override fun getResponseCode(): Int = statusCode
        override fun getContentLengthLong(): Long = body.size.toLong()
        override fun getInputStream(): InputStream = ByteArrayInputStream(body)
        override fun disconnect() = Unit
        override fun usingProxy(): Boolean = false
        override fun connect() = Unit
    }
}
