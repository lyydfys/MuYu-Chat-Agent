package com.muyuchat.mca.video.worker

import com.muyuchat.core.video.contract.VideoLocalEngine
import com.muyuchat.core.video.contract.VideoNodeValue
import com.muyuchat.core.video.contract.VideoResolvedParams
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The decode-quality switch must change exactly two payload fields and nothing else: TAE stays the
 * default (byte-compatible), and full VAE asks the engine for spatial tiling at latent tile 16 —
 * the only setting that actually splits a 480x832 latent (60x104) into more than one tile.
 */
class VideoNativePayloadTilingTest {

    private fun params() = VideoResolvedParams(
        width = 480,
        height = 832,
        frames = 5,
        fps = 24,
        steps = 4,
        sampler = "euler",
        guidance = VideoNodeValue.DecimalValue(60, 1),
        flowShift = VideoNodeValue.DecimalValue(30, 1),
        seed = 42,
        promptSha256 = "0".repeat(64),
        negativePromptSha256 = null,
        imageRef = null,
        engine = VideoLocalEngine.SDCPP_EXTERNAL,
    )

    // Mirrors the adapter: the TAE head is only staged/sent for the TAE profile.
    private fun build(fullVae: Boolean): JSONObject =
        videoNativeRequestPayload(
            runDir = "/tmp/run",
            stagingRoot = "/tmp",
            modelRoot = "/tmp/models",
            modelFingerprint = "fp",
            ditPath = "/tmp/dit.gguf",
            encoderPath = "/tmp/te.gguf",
            vaePath = "/tmp/vae.safetensors",
            taePath = if (fullVae) "" else "/tmp/tae.safetensors",
            prompt = "a cat",
            negativePrompt = "",
            imagePath = "",
            params = params(),
            fullVaeDecode = fullVae,
        )

    @Test
    fun `default payload keeps the TAE head and sends no tiling`() {
        val json = build(fullVae = false)
        assertEquals("tae", json.getString("vaeProfile"))
        assertFalse(json.has("tiling"))
        assertTrue(json.has("taePath"))
    }

    @Test
    fun `full vae asks for spatial tiling with latent tile 16`() {
        val json = build(fullVae = true)
        assertEquals("default", json.getString("vaeProfile"))
        val tiling = json.getJSONObject("tiling")
        assertTrue(tiling.getBoolean("spatial"))
        assertTrue(tiling.getBoolean("temporal"))
        assertEquals(16, tiling.getInt("tileSize"))
        assertEquals(1, tiling.getInt("tileFrames"))
        assertFalse("the TAE head is not sent when decoding with the full VAE", json.has("taePath"))
    }

    @Test
    fun `optimal cpu thread heuristic stays bounded across core counts`() {
        assertEquals(1, optimalVideoCpuThreads(0))
        assertEquals(2, optimalVideoCpuThreads(2))
        assertEquals(4, optimalVideoCpuThreads(4))
        assertEquals(5, optimalVideoCpuThreads(6))
        assertEquals(6, optimalVideoCpuThreads(8))
        assertEquals(6, optimalVideoCpuThreads(16))
    }

    @Test
    fun `htp skeleton dir is attached only when a real skeleton library is present`() {
        val basePayload = "{\"engine\":\"sdcpp_external\"}"
        val emptyDir = java.nio.file.Files.createTempDirectory("mca-htp-empty").toFile()
        val skelDir = java.nio.file.Files.createTempDirectory("mca-htp-skel").toFile()
        try {
            assertEquals(basePayload, enrichExternalPayloadWithHtpSkelDir(basePayload, null))
            assertEquals(basePayload, enrichExternalPayloadWithHtpSkelDir(basePayload, emptyDir.absolutePath))
            java.io.File(skelDir, "libggml-htp-mca-v79.so").writeBytes(byteArrayOf(0))
            val enriched = JSONObject(enrichExternalPayloadWithHtpSkelDir(basePayload, skelDir.absolutePath))
            assertEquals(skelDir.absolutePath, enriched.getString("htpSkelDir"))
            val already = "{\"engine\":\"sdcpp_external\",\"htpSkelDir\":\"/custom\"}"
            val preserved = JSONObject(enrichExternalPayloadWithHtpSkelDir(already, skelDir.absolutePath))
            assertEquals("/custom", preserved.getString("htpSkelDir"))
        } finally {
            emptyDir.deleteRecursively()
            skelDir.deleteRecursively()
        }
    }

    @Test
    fun `external flash attention is enabled by default without overriding explicit setting`() {
        val basePayload = "{\"engine\":\"sdcpp_external\"}"
        val enabled = JSONObject(enrichExternalPayloadWithFlashAttn(basePayload))
        assertEquals(true, enabled.getBoolean("flashAttn"))
        val explicitOff = "{\"engine\":\"sdcpp_external\",\"flashAttn\":false}"
        val preserved = JSONObject(enrichExternalPayloadWithFlashAttn(explicitOff))
        assertEquals(false, preserved.getBoolean("flashAttn"))
    }

    @Test
    fun `umt5 cache dir is attached without overriding explicit setting`() {
        val basePayload = "{\"engine\":\"sdcpp_external\"}"
        assertEquals(basePayload, enrichExternalPayloadWithUmT5CacheDir(basePayload, null))
        assertEquals(basePayload, enrichExternalPayloadWithUmT5CacheDir(basePayload, ""))
        val enriched = JSONObject(enrichExternalPayloadWithUmT5CacheDir(basePayload, "/cache/umt5/enc-1234"))
        assertEquals("/cache/umt5/enc-1234", enriched.getString("umt5CacheDir"))
        val already = "{\"engine\":\"sdcpp_external\",\"umt5CacheDir\":\"/custom\"}"
        assertEquals("/custom", JSONObject(enrichExternalPayloadWithUmT5CacheDir(already, "/other")).getString("umt5CacheDir"))
    }

    @Test
    fun `params backend keeps only dit in cpu ram when memory allows and tae decode is active`() {
        assertEquals("disk", selectVideoParamsBackend(availMemBytes = 0L, fullVaeDecode = false))
        assertEquals("disk", selectVideoParamsBackend(availMemBytes = PER_MODULE_RAM_PARAMS_MIN_AVAIL_BYTES - 1L, fullVaeDecode = false))
        assertEquals(
            PER_MODULE_DIT_RAM_SPEC,
            selectVideoParamsBackend(availMemBytes = PER_MODULE_RAM_PARAMS_MIN_AVAIL_BYTES, fullVaeDecode = false),
        )
        assertEquals("disk", selectVideoParamsBackend(availMemBytes = 12_000L * 1024L * 1024L, fullVaeDecode = true))
        val payload = videoNativeRequestPayload(
            runDir = "/tmp/run",
            stagingRoot = "/tmp",
            modelRoot = "/tmp/models",
            modelFingerprint = "fp",
            ditPath = "/tmp/dit.gguf",
            encoderPath = "/tmp/te.gguf",
            vaePath = "/tmp/vae.safetensors",
            taePath = "/tmp/models/vae/taew2_2.safetensors",
            prompt = "a cat",
            negativePrompt = "",
            imagePath = "",
            params = params(),
            fullVaeDecode = false,
            paramsBackend = PER_MODULE_DIT_RAM_SPEC,
        )
        assertEquals(PER_MODULE_DIT_RAM_SPEC, payload.getString("paramsBackend"))
    }

    @Test
    fun `zero copy root containment accepts children and rejects siblings`() {
        val root = java.nio.file.Files.createTempDirectory("mca-root").toFile()
        val sibling = java.io.File(root.parentFile, root.name + "-evil")
        val inside = java.io.File(root, "loras/turbo.safetensors")
        val outside = java.io.File(sibling, "turbo.safetensors")
        try {
            inside.parentFile?.mkdirs()
            inside.writeBytes(byteArrayOf(1))
            sibling.mkdirs()
            outside.writeBytes(byteArrayOf(1))
            assertTrue(isPathInsideRoot(inside, root))
            assertFalse(isPathInsideRoot(outside, root))
            assertFalse(isPathInsideRoot(root, root))
        } finally {
            root.deleteRecursively()
            sibling.deleteRecursively()
        }
    }
}
