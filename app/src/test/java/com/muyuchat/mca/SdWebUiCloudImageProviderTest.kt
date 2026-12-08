package com.muyuchat.mca

import java.util.Base64
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SdWebUiCloudImageProviderTest {
    private val png = byteArrayOf(
        0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a,
        0, 0, 0, 13, 0x49, 0x48, 0x44, 0x52,
        0, 0, 0, 1, 0, 0, 0, 1
    )

    @Test
    fun sdWebUiAllowsBlankCheckpointAndBlankApiKey() {
        val config = CloudApiConfig(
            enabled = true,
            baseUrl = "http://192.168.1.100:7860",
            apiKey = "",
            imageApiFormat = CloudImageApiFormat.SD_WEBUI,
            imageModel = "",
            imageEndpointPath = "images/generations"
        ).normalizedForImageRequest()

        assertTrue(config.imageConfigured)
        assertEquals("sdapi/v1/txt2img", config.imageEndpointPath)

        val record = CloudModelRecord(
            kind = CloudModelKind.IMAGE,
            apiFormat = CloudApiFormat.OPENAI_COMPATIBLE,
            providerName = CloudImageApiFormat.SD_WEBUI.label,
            displayName = "LAN Forge",
            baseUrl = "http://192.168.1.100:7860",
            apiKey = "",
            modelName = "",
            imageApiFormat = CloudImageApiFormat.SD_WEBUI
        )
        assertTrue(record.configured)
        assertEquals(CloudImageApiFormat.SD_WEBUI, CloudImageApiFormat.from("a1111"))
        assertEquals(CloudImageApiFormat.SD_WEBUI, CloudImageApiFormat.from("Forge"))
    }

    @Test
    fun sdWebUiModelsCatalogBuildsSdModelsUrlAndParsesRootArray() {
        val baseConfig = CloudApiConfig(
            enabled = true,
            baseUrl = "http://192.168.1.100:7860",
            imageApiFormat = CloudImageApiFormat.SD_WEBUI
        )
        assertEquals(
            "http://192.168.1.100:7860/sdapi/v1/sd-models",
            cloudImageModelsUrl(baseConfig)
        )
        assertEquals(
            "http://192.168.1.100:7860/sdapi/v1/sd-models",
            cloudImageModelsUrl(baseConfig.copy(baseUrl = "http://192.168.1.100:7860/sdapi/v1"))
        )

        val payload = """
            [
              {"title": "ponyDiffusionV6XL.safetensors [abc123]", "model_name": "ponyDiffusionV6XL"},
              {"title": "illustriousXL_v01.safetensors [def456]", "model_name": ""},
              {"title": "ponyDiffusionV6XL.safetensors [abc123]", "model_name": "ponyDiffusionV6XL"}
            ]
        """.trimIndent()
        assertEquals(
            listOf("ponyDiffusionV6XL", "illustriousXL_v01.safetensors [def456]"),
            parseCloudImageModelsResponse(payload)
        )
    }

    @Test
    fun sdWebUiRequestSerializesParametersAndDecodesRawAndDataUriImages() = runBlocking {
        val capturedBodies = mutableListOf<JSONObject>()
        val capturedUrls = mutableListOf<String>()
        val capturedAuthHeaders = mutableListOf<String?>()
        val encoded = Base64.getEncoder().encodeToString(png)

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                capturedUrls += request.url.toString()
                capturedAuthHeaders += request.header("Authorization")
                val buffer = Buffer()
                request.body?.writeTo(buffer)
                capturedBodies += JSONObject(buffer.readUtf8())
                val responseJson = JSONObject()
                    .put(
                        "images",
                        JSONArray()
                            .put(encoded)
                            .put("data:image/png;base64,$encoded")
                    )
                    .put(
                        "info",
                        JSONObject().put("prompt", "cyberpunk skyline, masterpiece").toString()
                    )
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(responseJson.toString().toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val provider = CloudImageProvider(client)
        val config = CloudApiConfig(
            enabled = true,
            baseUrl = "http://192.168.1.100:7860",
            apiKey = "",
            imageApiFormat = CloudImageApiFormat.SD_WEBUI,
            imageModel = "",
            imageSize = "512x768"
        )
        val caps = provider.capabilities(config)
        assertEquals(8, caps.maxNativeCount)
        assertTrue(caps.supportsNegativePrompt)

        val batch = provider.generateBatch(
            config = config,
            imageRequest = CloudImageRequest(
                positivePrompt = "cyberpunk skyline",
                negativePrompt = "lowres, blurry",
                count = 2,
                size = "832x1216",
                steps = 28,
                cfgScale = 6.5,
                seed = 12345L,
                sampler = "dpm++2m"
            )
        )

        assertEquals(1, batch.providerRequestCount)
        assertEquals(2, batch.outputs.size)
        assertTrue(batch.outputs.all { it.mimeType == "image/png" && it.bytes.contentEquals(png) })
        assertEquals("cyberpunk skyline, masterpiece", batch.outputs.first().revisedPrompt)
        assertEquals("http://192.168.1.100:7860/sdapi/v1/txt2img", capturedUrls.single())
        assertNull(capturedAuthHeaders.single())

        val body = capturedBodies.single()
        assertEquals("cyberpunk skyline", body.getString("prompt"))
        assertEquals("lowres, blurry", body.getString("negative_prompt"))
        assertEquals(2, body.getInt("batch_size"))
        assertEquals(832, body.getInt("width"))
        assertEquals(1216, body.getInt("height"))
        assertEquals(28, body.getInt("steps"))
        assertEquals(6.5, body.getDouble("cfg_scale"), 0.001)
        assertEquals(12345L, body.getLong("seed"))
        assertEquals("DPM++ 2M", body.getString("sampler_name"))
        assertFalse(body.has("override_settings"))

        // Explicit checkpoint override when imageModel is specified
        provider.generateBatch(
            config = config.copy(imageModel = "illustriousXL_v01.safetensors", apiKey = "lan-token"),
            imageRequest = CloudImageRequest(positivePrompt = "portrait", count = 2)
        )
        assertEquals("Bearer lan-token", capturedAuthHeaders.last())
        assertEquals(
            "illustriousXL_v01.safetensors",
            capturedBodies.last().getJSONObject("override_settings").getString("sd_model_checkpoint")
        )
        assertTrue(capturedBodies.last().getBoolean("override_settings_restore_afterwards"))
    }

    @Test
    fun sdWebUiImg2ImgInpaintAndClipSkipSerializeProtocolFields() = runBlocking {
        val capturedBodies = mutableListOf<JSONObject>()
        val capturedUrls = mutableListOf<String>()
        val encoded = Base64.getEncoder().encodeToString(png)
        val maskBytes = byteArrayOf(
            0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a,
            0, 0, 0, 13, 0x49, 0x48, 0x44, 0x52,
            0, 0, 0, 2, 0, 0, 0, 2
        )

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                capturedUrls += request.url.toString()
                val buffer = Buffer()
                request.body?.writeTo(buffer)
                capturedBodies += JSONObject(buffer.readUtf8())
                val responseJson = JSONObject()
                    .put("images", JSONArray().put(encoded))
                    .put("info", JSONObject().put("prompt", "refined portrait").toString())
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(responseJson.toString().toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val provider = CloudImageProvider(client)
        val config = CloudApiConfig(
            enabled = true,
            baseUrl = "http://192.168.1.100:7860",
            imageApiFormat = CloudImageApiFormat.SD_WEBUI,
            imageModel = "ponyDiffusionV6XL.safetensors",
            imageSize = "832x1216"
        )
        val caps = provider.capabilities(config)
        assertTrue(caps.supportsClipSkip)
        assertEquals(
            setOf(LocalImageTaskMode.TEXT_TO_IMAGE, LocalImageTaskMode.IMG2IMG, LocalImageTaskMode.INPAINT),
            caps.supportedTaskModes
        )

        // 1. Img2Img with CLIP Skip + checkpoint override
        provider.generateBatch(
            config = config,
            imageRequest = CloudImageRequest(
                positivePrompt = "watercolor style",
                negativePrompt = "blurry",
                count = 1,
                size = "768x1024",
                steps = 22,
                cfgScale = 6.0,
                seed = 777L,
                sampler = "euler_a",
                taskMode = LocalImageTaskMode.IMG2IMG,
                initImageBytes = png,
                denoisingStrength = 0.62,
                clipSkip = 2
            )
        )
        assertEquals("http://192.168.1.100:7860/sdapi/v1/img2img", capturedUrls.last())
        val img2imgBody = capturedBodies.last()
        assertEquals(Base64.getEncoder().encodeToString(png), img2imgBody.getJSONArray("init_images").getString(0))
        assertEquals(0.62, img2imgBody.getDouble("denoising_strength"), 0.001)
        assertEquals(1, img2imgBody.getInt("resize_mode"))
        assertEquals("Euler a", img2imgBody.getString("sampler_name"))
        assertFalse(img2imgBody.has("mask"))
        val override1 = img2imgBody.getJSONObject("override_settings")
        assertEquals("ponyDiffusionV6XL.safetensors", override1.getString("sd_model_checkpoint"))
        assertEquals(2, override1.getInt("CLIP_stop_at_last_layers"))
        assertTrue(img2imgBody.getBoolean("override_settings_restore_afterwards"))

        // 2. Mask Inpaint with blank checkpoint and CLIP Skip only
        provider.generateBatch(
            config = config.copy(imageModel = ""),
            imageRequest = CloudImageRequest(
                positivePrompt = "red scarf",
                count = 1,
                size = "1024x1024",
                taskMode = LocalImageTaskMode.INPAINT,
                initImageBytes = png,
                maskImageBytes = maskBytes,
                denoisingStrength = 0.78,
                clipSkip = 3
            )
        )
        assertEquals("http://192.168.1.100:7860/sdapi/v1/img2img", capturedUrls.last())
        val inpaintBody = capturedBodies.last()
        assertEquals(Base64.getEncoder().encodeToString(png), inpaintBody.getJSONArray("init_images").getString(0))
        assertEquals(Base64.getEncoder().encodeToString(maskBytes), inpaintBody.getString("mask"))
        assertEquals(1, inpaintBody.getInt("inpainting_fill"))
        assertTrue(inpaintBody.getBoolean("inpaint_full_res"))
        assertEquals(32, inpaintBody.getInt("inpaint_full_res_padding"))
        assertEquals(0, inpaintBody.getInt("inpainting_mask_invert"))
        val override2 = inpaintBody.getJSONObject("override_settings")
        assertFalse(override2.has("sd_model_checkpoint"))
        assertEquals(3, override2.getInt("CLIP_stop_at_last_layers"))
        assertTrue(inpaintBody.getBoolean("override_settings_restore_afterwards"))
    }

    @Test
    fun sdWebUiValidatesMissingInputsAndDimensionSnapping() = runBlocking {
        val provider = CloudImageProvider(OkHttpClient())
        val sdWebUiConfig = CloudApiConfig(
            enabled = true,
            baseUrl = "http://192.168.1.100:7860",
            imageApiFormat = CloudImageApiFormat.SD_WEBUI
        )
        val openAiConfig = CloudApiConfig(
            enabled = true,
            baseUrl = "https://api.example.invalid/v1",
            apiKey = "sk-test",
            imageApiFormat = CloudImageApiFormat.OPENAI_IMAGES,
            imageModel = "gpt-image-1"
        )

        assertTrue(
            runCatching {
                provider.generateBatch(
                    config = sdWebUiConfig,
                    imageRequest = CloudImageRequest(
                        positivePrompt = "test",
                        taskMode = LocalImageTaskMode.IMG2IMG,
                        initImageBytes = null
                    )
                )
            }.isFailure
        )
        assertTrue(
            runCatching {
                provider.generateBatch(
                    config = sdWebUiConfig,
                    imageRequest = CloudImageRequest(
                        positivePrompt = "test",
                        taskMode = LocalImageTaskMode.INPAINT,
                        initImageBytes = png,
                        maskImageBytes = null
                    )
                )
            }.isFailure
        )
        assertTrue(
            runCatching {
                provider.generateBatch(
                    config = openAiConfig,
                    imageRequest = CloudImageRequest(
                        positivePrompt = "test",
                        taskMode = LocalImageTaskMode.IMG2IMG,
                        initImageBytes = png
                    )
                )
            }.isFailure
        )

        assertEquals(768 to 1024, parseSdWebUiChoiceDimensions("768x1024"))
        assertEquals(1024 to 576, parseSdWebUiChoiceDimensions("16:9"))
        assertEquals(512 to 512, parseSdWebUiChoiceDimensions("invalid"))
        assertEquals(256 to 2048, parseSdWebUiChoiceDimensions("100x4096"))
        assertEquals(512 to 768, parseSdWebUiChoiceDimensions("515x770"))
    }
}
