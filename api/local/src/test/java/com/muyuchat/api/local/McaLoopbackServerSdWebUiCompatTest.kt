package com.muyuchat.api.local

import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class McaLoopbackServerSdWebUiCompatTest {

    @Test
    fun sdWebUiEndpointsRequireAuthAndListInstalledImageModelsAndSamplers() {
        val owner = Any()
        LocalApiRuntime.claimOwner(owner) {}
        LocalApiRuntime.modelsJsonProvider = {
            JSONObject()
                .put(
                    "data",
                    JSONArray()
                        .put(
                            JSONObject()
                                .put("id", "chat-llm-1")
                                .put("displayName", "Qwen 3 4B")
                                .put("type", "chat")
                        )
                        .put(
                            JSONObject()
                                .put("id", "qnn-sdxl-1")
                                .put("displayName", "Illustrious XL QNN")
                                .put("type", "image_generation")
                                .put("sha256", "a".repeat(64))
                        )
                )
                .toString()
        }
        LocalApiRuntime.publishBindings()

        val port = freePort()
        val server = McaLoopbackServer(port = port, bindHost = "127.0.0.1", apiKey = "peer-secret")
        server.start()
        try {
            val unauth = rawHttp(
                port,
                "GET /sdapi/v1/sd-models HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n"
            )
            assertTrue("Expected 401 for unauthenticated /sdapi/v1/sd-models, got: $unauth", unauth.startsWith("HTTP/1.1 401"))

            val modelsResp = rawHttp(
                port,
                "GET /sdapi/v1/sd-models HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: Bearer peer-secret\r\n\r\n"
            )
            assertTrue(modelsResp.startsWith("HTTP/1.1 200 OK"))
            val models = JSONArray(modelsResp.substringAfter("\r\n\r\n"))
            assertEquals(1, models.length())
            assertEquals("qnn-sdxl-1", models.getJSONObject(0).getString("model_name"))
            assertTrue(models.getJSONObject(0).getString("title").contains("Illustrious XL QNN"))

            val samplersResp = rawHttp(
                port,
                "GET /sdapi/v1/samplers HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: Bearer peer-secret\r\n\r\n"
            )
            assertTrue(samplersResp.startsWith("HTTP/1.1 200 OK"))
            val samplers = JSONArray(samplersResp.substringAfter("\r\n\r\n"))
            assertTrue(samplers.length() >= 5)

            val optionsResp = rawHttp(
                port,
                "GET /sdapi/v1/options HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: Bearer peer-secret\r\n\r\n"
            )
            assertTrue(optionsResp.startsWith("HTTP/1.1 200 OK"))
            val optionsJson = JSONObject(optionsResp.substringAfter("\r\n\r\n"))
            assertTrue(optionsJson.getBoolean("mca_peer_host"))
        } finally {
            server.shutdown()
            LocalApiRuntime.releaseOwner(owner)
        }
    }

    @Test
    fun sdWebUiTxt2ImgRoutesThroughAuthoritativeImageProviderAndReturnsWebUiPayload() {
        val owner = Any()
        val capturedRequestBody = AtomicReference<String>()
        LocalApiRuntime.claimOwner(owner) {}
        LocalApiRuntime.imageGenerationProvider = { requestId, body ->
            capturedRequestBody.set(body)
            buildValidImageProviderResponse(requestId = requestId, requestBody = body, modelId = "qnn-sdxl-1")
        }
        LocalApiRuntime.publishBindings()

        val port = freePort()
        val server = McaLoopbackServer(port = port, bindHost = "127.0.0.1", apiKey = "peer-secret")
        server.start()
        try {
            val webUiBody = JSONObject()
                .put("prompt", "a glowing lantern over a quiet river")
                .put("negative_prompt", "blurry")
                .put("width", 512)
                .put("height", 512)
                .put("steps", 20)
                .put("cfg_scale", 7.0)
                .put("sampler_name", "DPM++ 2M Karras")
                .put("seed", 20260717)
                .put("batch_size", 1)
                .put(
                    "override_settings",
                    JSONObject().put("sd_model_checkpoint", "qnn-sdxl-1")
                )
                .toString()

            val response = rawHttp(
                port,
                buildString {
                    append("POST /sdapi/v1/txt2img HTTP/1.1\r\n")
                    append("Host: 127.0.0.1\r\n")
                    append("Authorization: Bearer peer-secret\r\n")
                    append("Content-Type: application/json\r\n")
                    append("Content-Length: ${webUiBody.toByteArray(Charsets.UTF_8).size}\r\n\r\n")
                    append(webUiBody)
                }
            )
            assertTrue("Expected 200 OK, got: $response", response.startsWith("HTTP/1.1 200 OK"))
            val bodyJson = JSONObject(response.substringAfter("\r\n\r\n"))
            val images = bodyJson.getJSONArray("images")
            assertEquals(1, images.length())
            assertEquals("iVBORw0KGgo=", images.getString(0))
            val info = JSONObject(bodyJson.getString("info"))
            assertEquals("a glowing lantern over a quiet river", info.getString("prompt"))
            assertEquals(20260717L, info.getLong("seed"))

            val dispatched = JSONObject(capturedRequestBody.get())
            assertEquals("dpmpp_2m", dispatched.getString("sampler"))
            assertEquals("512x512", dispatched.getString("size"))
            assertEquals("qnn-sdxl-1", dispatched.getString("model"))
        } finally {
            server.shutdown()
            LocalApiRuntime.releaseOwner(owner)
        }
    }

    @Test
    fun mapsWebUiSamplerAliasesAndRawBase64InputsCleanly() {
        assertEquals("euler_a", mapSdWebUiSamplerToMca("Euler a"))
        assertEquals("dpmpp_2m", mapSdWebUiSamplerToMca("DPM++ 2M Karras"))
        assertEquals("lcm", mapSdWebUiSamplerToMca("LCM"))
        assertEquals("flow_match", mapSdWebUiSamplerToMca("Flow Match Euler"))
        assertEquals("data:image/png;base64,iVBORw0KGgo=", normalizeSdWebUiImageDataUrl("iVBORw0KGgo="))
        assertEquals("data:image/jpeg;base64,/9j/4AAQ", normalizeSdWebUiImageDataUrl("/9j/4AAQ"))
        assertEquals("data:image", normalizeSdWebUiImageDataUrl("data:image"))
    }

    @Test
    fun servesSdWebUiProgressUpscalersAndDefaultModelNameInInfo() {
        val owner = Any()
        LocalApiRuntime.claimOwner(owner) {}
        LocalApiRuntime.modelsJsonProvider = {
            JSONObject()
                .put(
                    "data",
                    JSONArray().put(
                        JSONObject()
                            .put("id", "qnn-sdxl-1")
                            .put("object", "model")
                            .put("mca_kind", "local_image")
                    )
                )
                .toString()
        }
        LocalApiRuntime.imageUpscalersJsonProvider = {
            JSONArray().put(
                JSONObject()
                    .put("id", "ups-1")
                    .put("name", "RealESRGAN_x4plus_anime_6B")
                    .put("selected", true)
            ).toString()
        }
        LocalApiRuntime.imageProgressSnapshotJsonProvider = {
            JSONObject()
                .put("phase", "sampling")
                .put("step", 5)
                .put("total_steps", 20)
                .put("preview_data_url", "data:image/png;base64,iVBORw0KGgo=")
                .toString()
        }
        LocalApiRuntime.imageGenerationProvider = { requestId, body ->
            buildValidImageProviderResponse(requestId, body, "qnn-sdxl-1")
        }
        val port = freePort()
        val server = McaLoopbackServer(port = port, apiKey = "peer-secret")
        server.start()
        try {
            val progressResp = rawHttp(
                port,
                "GET /sdapi/v1/progress HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: Bearer peer-secret\r\n\r\n"
            )
            assertTrue("Expected 200 OK, got: $progressResp", progressResp.startsWith("HTTP/1.1 200 OK"))
            val progressJson = JSONObject(progressResp.substringAfter("\r\n\r\n"))
            assertEquals(0.25, progressJson.getDouble("progress"), 0.001)
            assertEquals(5, progressJson.getJSONObject("state").getInt("sampling_step"))
            assertEquals(20, progressJson.getJSONObject("state").getInt("sampling_steps"))
            assertEquals("iVBORw0KGgo=", progressJson.getString("current_image"))

            val upscalersResp = rawHttp(
                port,
                "GET /sdapi/v1/upscalers HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: Bearer peer-secret\r\n\r\n"
            )
            assertTrue("Expected 200 OK, got: $upscalersResp", upscalersResp.startsWith("HTTP/1.1 200 OK"))
            val upscalers = JSONArray(upscalersResp.substringAfter("\r\n\r\n"))
            assertEquals(1, upscalers.length())
            assertEquals("RealESRGAN_x4plus_anime_6B", upscalers.getJSONObject(0).getString("name"))

            val txtBody = JSONObject()
                .put("prompt", "lantern over river")
                .put("steps", 20)
                .toString()
            val txtResp = rawHttp(
                port,
                buildString {
                    append("POST /sdapi/v1/txt2img HTTP/1.1\r\n")
                    append("Host: 127.0.0.1\r\n")
                    append("Authorization: Bearer peer-secret\r\n")
                    append("Content-Type: application/json\r\n")
                    append("Content-Length: ${txtBody.toByteArray(Charsets.UTF_8).size}\r\n\r\n")
                    append(txtBody)
                }
            )
            assertTrue("Expected 200 OK, got: $txtResp", txtResp.startsWith("HTTP/1.1 200 OK"))
            val info = JSONObject(JSONObject(txtResp.substringAfter("\r\n\r\n")).getString("info"))
            assertEquals("qnn-sdxl-1", info.getString("sd_model_name"))
        } finally {
            server.shutdown()
            LocalApiRuntime.releaseOwner(owner)
        }
    }

    private fun buildValidImageProviderResponse(
        requestId: String,
        requestBody: String,
        modelId: String
    ): String {
        val req = ImageGenerationApiContract.parseRequest(requestBody)
        val promptSha256 = imagePromptExecutionSha256(req.prompt, req.negativePrompt.orEmpty())
        val pngBytes = Base64.getDecoder().decode("iVBORw0KGgo=")
        val pngSha = MessageDigest.getInstance("SHA-256")
            .digest(pngBytes)
            .joinToString("") { b -> "%02x".format(b.toInt() and 0xff) }
        val data = JSONArray().put(
            JSONObject()
                .put("index", 0)
                .put("b64_json", "iVBORw0KGgo=")
                .put("mime_type", "image/png")
                .put("width", 512)
                .put("height", 512)
                .put("seed", 20260717)
        )
        val nativeEffective = JSONObject()
            .put("profileId", "profile.image.v1")
            .put("profileRevision", 3)
            .put("modelFingerprint", "sha256:abc")
            .put("runtime", "QNN_HTP")
            .put("taskMode", req.taskMode.wireName)
            .put("scheduler", req.sampler ?: "dpmpp_2m")
            .put("predictionType", "epsilon")
            .put("steps", req.steps ?: 20)
            .put("timetableCount", req.steps ?: 20)
            .put("unetExecutionCount", (req.steps ?: 20) * 2)
            .put("cfgScale", req.cfgScale ?: 7.0)
            .put("useCfg", true)
            .put("unconditionalBranch", true)
            .put("tokenizerBackend", "TOKENIZERS_CPP")
            .put("tokenCount", 154)
            .put("promptWeightingSupported", false)
            .put("promptWeightingApplied", false)
            .put("positiveWeightedTokenCount", 0)
            .put("negativeWeightedTokenCount", 0)
            .put("promptWeightFingerprint", "9b353b1ac542678089ce3d12ee96ddd6ba3b0252ec0675cdf0540e6aa6b1860e")
            .put("nativePromptExecutionSha256", promptSha256)
            .put("nativePromptBindingStage", "conditioning_consumed")
            .put("embeddingDiskDataType", "GRAPH_INTERNAL")
            .put("vaeScalingLocation", "GRAPH_INTERNAL")
            .put("vaeScalingFactor", 0.18215)
            .put("width", 512)
            .put("height", 512)
            .put("seed", 20260717)
            .put("batchCount", 1)
            .put("graphName", "model")
            .put("fallback", false)
        val execution = JSONObject(nativeEffective.toString())
            .put("nativeEffective", nativeEffective)
            .put("backend", "qnn_htp")
            .put("nativeGenerationSequence", 44L)
            .put("workerPid", 4321)
            .put("nativeExecution", true)
            .put("npuActive", true)
            .put("qnnGraphExecution", true)
            .put("outputBytes", pngBytes.size.toLong())
            .put("imageProfileBindingFingerprint", "a".repeat(64))
            .put("promptLanguageBindingFingerprint", "c".repeat(64))
            .put("textEncoderLanguageCapability", "ENGLISH_DOMINANT")
            .put("promptExecutionSha256", promptSha256)
            .put("nativePromptExecutionSha256", promptSha256)
            .put("nativePromptBindingStage", "conditioning_consumed")
            .put(
                "responseOutputEvidence",
                JSONArray().put(
                    JSONObject()
                        .put("index", 0)
                        .put("mimeType", "image/png")
                        .put("sizeBytes", pngBytes.size)
                        .put("sha256", pngSha)
                )
            )
        val promptProcessing = JSONObject()
            .put("version", 4)
            .put("originalPrompt", req.prompt)
            .put("effectivePrompt", req.prompt)
            .put("originalNegativePrompt", req.negativePrompt ?: JSONObject.NULL)
            .put("effectiveNegativePrompt", req.negativePrompt.orEmpty())
            .put("negativePromptSource", if (req.negativePrompt == null) "EMPTY" else "USER")
            .put("method", "DIRECT")
            .put("imageProfileBindingFingerprint", "a".repeat(64))
            .put("promptLanguageBindingFingerprint", "c".repeat(64))
        return JSONObject()
            .put("created", 1730000000L)
            .put("request_id", requestId)
            .put("model", req.model ?: modelId)
            .put("prompt_processing", promptProcessing)
            .put("execution", execution)
            .put("data", data)
            .toString()
    }

    private fun rawHttp(port: Int, request: String): String {
        Socket("127.0.0.1", port).use { socket ->
            socket.getOutputStream().write(request.toByteArray(Charsets.UTF_8))
            socket.getOutputStream().flush()
            socket.shutdownOutput()
            return socket.getInputStream().readBytes().toString(Charsets.UTF_8)
        }
    }

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }
}
