package com.muyuchat.api.local

import com.muyuchat.core.engine.ChatRequest
import com.muyuchat.core.engine.GenerationParams
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McaLoopbackServerImageUpscalePeerTest {

    @Test
    fun peerAndUpscaleRoutesRequireBearerAuth() {
        val owner = Any()
        LocalApiRuntime.claimOwner(owner) {}
        try {
            listOf(
                "GET /v1/mca/peer/models",
                "POST /v1/mca/peer/select",
                "GET /v1/mca/peer/status",
                "POST /v1/mca/peer/stop",
                "POST /v1/images/upscale",
                "POST /upscale"
            ).forEach { target ->
                // A fresh server gives each route its own auth-failure budget; reusing one server
                // for six unauthenticated calls would legitimately trip the shared throttle on the
                // sixth attempt and hide whether that route itself requires a Bearer token.
                val port = freePort()
                val server = McaLoopbackServer(port = port, apiKey = "peer-secret")
                server.start()
                val (method, path) = target.split(" ")
                val body = if (method == "POST") "{}" else ""
                try {
                    val response = rawHttp(port, httpRequest(method, path, apiKey = null, body = body))
                    assertTrue(
                        "Expected 401 Unauthorized for $target, got: $response",
                        response.startsWith("HTTP/1.1 401 Unauthorized")
                    )
                } finally {
                    server.shutdown()
                }
            }
        } finally {
            LocalApiRuntime.releaseOwner(owner)
        }
    }

    @Test
    fun upscaleRoutesValidatePayloadEnforceBusyAndReturnProviderOutput() {
        val owner = Any()
        LocalApiRuntime.claimOwner(owner) {}
        val capturedRequest = AtomicReference("")
        LocalApiRuntime.modelsJsonProvider = { JSONObject().put("data", JSONArray()).toString() }
        LocalApiRuntime.imageUpscaleProvider = { _, body ->
            capturedRequest.set(body)
            JSONObject()
                .put(
                    "data",
                    JSONArray().put(
                        JSONObject()
                            .put("b64_json", "iVBORw0KGgo=")
                            .put("mime_type", "image/png")
                            .put("scale", 2)
                    )
                )
                .toString()
        }
        val port = freePort()
        val server = McaLoopbackServer(port = port, apiKey = "peer-secret")
        server.start()
        try {
            val missingImage = rawHttp(
                port,
                httpRequest("POST", "/v1/images/upscale", "peer-secret", """{"scale":2}""")
            )
            assertTrue(missingImage.startsWith("HTTP/1.1 400 Bad Request"))
            assertEquals("invalid_input_image", errorCode(missingImage))

            val badScale = rawHttp(
                port,
                httpRequest(
                    "POST",
                    "/upscale",
                    "peer-secret",
                    """{"image":"iVBORw0KGgo=","scale":5}"""
                )
            )
            assertTrue(badScale.startsWith("HTTP/1.1 400 Bad Request"))
            assertEquals("unsupported_scale", errorCode(badScale))

            val malformedDataUrl = rawHttp(
                port,
                httpRequest(
                    "POST",
                    "/upscale",
                    "peer-secret",
                    """{"image":"data:image","scale":2}"""
                )
            )
            assertTrue("Expected 400 Bad Request, got: $malformedDataUrl", malformedDataUrl.startsWith("HTTP/1.1 400 Bad Request"))
            assertEquals("invalid_input_image", errorCode(malformedDataUrl))

            LocalApiRuntime.controlPlane = object : LocalApiControlPlane {
                override fun busyState(): LocalApiBusyState = LocalApiBusyState(
                    busy = true,
                    code = "image_generation_busy",
                    message = "Worker is busy."
                )

                override fun preflight(request: LocalApiPreflightRequest): LocalApiPreflightResult =
                    LocalApiPreflightResult.Ready
            }
            val busy = rawHttp(
                port,
                httpRequest(
                    "POST",
                    "/v1/images/upscale",
                    "peer-secret",
                    """{"image":"iVBORw0KGgo=","scale":2}"""
                )
            )
            assertTrue(busy.startsWith("HTTP/1.1 409 Conflict"))
            assertEquals("image_generation_busy", errorCode(busy))

            LocalApiRuntime.controlPlane = null
            val ok = rawHttp(
                port,
                httpRequest(
                    "POST",
                    "/upscale",
                    "peer-secret",
                    """{"image":"iVBORw0KGgo=","scale":4,"upscaler":"RealESRGAN_x4plus"}"""
                )
            )
            assertTrue("Expected 200 OK, got: $ok", ok.startsWith("HTTP/1.1 200 OK"))
            assertTrue(ok.contains("X-MCA-Request-Id:", ignoreCase = true))
            val dispatched = JSONObject(capturedRequest.get())
            assertEquals("data:image/png;base64,iVBORw0KGgo=", dispatched.getString("image"))
            assertEquals(4, dispatched.getInt("scale"))
            assertEquals("RealESRGAN_x4plus", dispatched.getString("upscaler"))
        } finally {
            server.shutdown()
            LocalApiRuntime.releaseOwner(owner)
        }
    }

    @Test
    fun peerModelsSelectStatusAndSdWebUiDefaultCheckpointWorkEndToEnd() {
        val owner = Any()
        LocalApiRuntime.claimOwner(owner) {}
        val capturedModel = AtomicReference("")
        LocalApiRuntime.modelsJsonProvider = {
            JSONObject().put(
                "data",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("id", "image:cyberrealistic_sd15_qnn228")
                            .put("internal_id", "cyberrealistic_sd15_qnn228")
                            .put("task", "text_to_image")
                            .put("capabilities", JSONObject().put("image_generation", true))
                    )
                    .put(
                        JSONObject()
                            .put("id", "image:flux2_klein_4b_q4")
                            .put("internal_id", "flux2_klein_4b_q4")
                            .put("task", "text_to_image")
                            .put("capabilities", JSONObject().put("image_generation", true))
                    )
            ).toString()
        }
        LocalApiRuntime.imageGenerationProvider = { requestId, body ->
            val req = ImageGenerationApiContract.parseRequest(body)
            capturedModel.set(req.model.orEmpty())
            val promptProcessing = JSONObject()
                .put("version", 4)
                .put("originalPrompt", req.prompt)
                .put("effectivePrompt", req.prompt)
                .put("originalNegativePrompt", JSONObject.NULL)
                .put("effectiveNegativePrompt", "")
                .put("negativePromptSource", "EMPTY")
                .put("method", "DIRECT")
                .put("imageProfileBindingFingerprint", "a".repeat(64))
                .put("promptLanguageBindingFingerprint", "c".repeat(64))
            JSONObject()
                .put("created", 1_776_000_000L)
                .put("request_id", requestId)
                .put("model", req.model.orEmpty())
                .put("prompt_processing", promptProcessing)
                .put(
                    "data",
                    JSONArray().put(
                        JSONObject()
                            .put("index", 0)
                            .put("b64_json", "iVBORw0KGgo=")
                            .put("mime_type", "image/png")
                            .put("width", 512)
                            .put("height", 512)
                            .put("seed", 42L)
                    )
                )
                .put("execution", strictExecution(req.prompt, req.model.orEmpty()))
                .toString()
        }
        val port = freePort()
        val server = McaLoopbackServer(port = port, apiKey = "peer-secret")
        server.start()
        try {
            val selectMissing = rawHttp(
                port,
                httpRequest("POST", "/v1/mca/peer/select", "peer-secret", """{"model":"image:nonexistent"}""")
            )
            assertTrue(selectMissing.startsWith("HTTP/1.1 404 Not Found"))

            val selectOk = rawHttp(
                port,
                httpRequest("POST", "/v1/mca/peer/select", "peer-secret", """{"model":"image:flux2_klein_4b_q4"}""")
            )
            assertTrue(selectOk.startsWith("HTTP/1.1 200 OK"))
            assertEquals("image:flux2_klein_4b_q4", responseJson(selectOk).getString("selected_model"))

            val modelsResp = responseJson(
                rawHttp(port, httpRequest("GET", "/v1/mca/peer/models", "peer-secret"))
            )
            val data = modelsResp.getJSONArray("data")
            assertEquals(2, data.length())
            assertFalse(data.getJSONObject(0).getBoolean("selected"))
            assertTrue(data.getJSONObject(1).getBoolean("selected"))

            val txt2imgResp = rawHttp(
                port,
                httpRequest("POST", "/sdapi/v1/txt2img", "peer-secret", """{"prompt":"mountain sunrise","steps":4}""")
            )
            assertTrue("Expected 200 OK, got: $txt2imgResp", txt2imgResp.startsWith("HTTP/1.1 200 OK"))
            assertEquals("image:flux2_klein_4b_q4", capturedModel.get())

            val clearSelect = responseJson(
                rawHttp(port, httpRequest("POST", "/v1/mca/peer/select", "peer-secret", """{"model":""}"""))
            )
            assertTrue(clearSelect.isNull("selected_model"))
        } finally {
            server.shutdown()
            LocalApiRuntime.releaseOwner(owner)
        }
    }

    @Test
    fun peerStopCancelsInFlightRequestWithoutClosingFutureAdmission() {
        val owner = Any()
        LocalApiRuntime.claimOwner(owner) {}
        val started = CountDownLatch(1)
        val unblockFirst = CompletableDeferred<Unit>()
        var invocation = 0
        LocalApiRuntime.imageUpscaleProvider = { _, _ ->
            invocation += 1
            if (invocation == 1) {
                started.countDown()
                unblockFirst.await()
            }
            JSONObject()
                .put("data", JSONArray().put(JSONObject().put("b64_json", "iVBORw0KGgo=")))
                .toString()
        }
        val port = freePort()
        val server = McaLoopbackServer(port = port, apiKey = "peer-secret")
        server.start()
        try {
            val firstResponse = AtomicReference("")
            val worker = Thread {
                firstResponse.set(
                    rawHttp(
                        port,
                        httpRequest("POST", "/upscale", "peer-secret", """{"image":"iVBORw0KGgo=","scale":2}""")
                    )
                )
            }
            worker.start()
            assertTrue("First upscale request did not start in time", started.await(5, TimeUnit.SECONDS))

            val status = responseJson(rawHttp(port, httpRequest("GET", "/v1/mca/peer/status", "peer-secret")))
            assertEquals(1, status.getInt("active_image_requests"))

            val stopResp = responseJson(rawHttp(port, httpRequest("POST", "/v1/mca/peer/stop", "peer-secret", "{}")))
            assertEquals(1, stopResp.getInt("cancelled_image_requests"))

            worker.join(5_000L)
            assertTrue(
                "Expected first request to return 409 Conflict after stop, got: ${firstResponse.get()}",
                firstResponse.get().startsWith("HTTP/1.1 409 Conflict")
            )

            val secondOk = rawHttp(
                port,
                httpRequest("POST", "/upscale", "peer-secret", """{"image":"iVBORw0KGgo=","scale":2}""")
            )
            assertTrue("Expected admission to stay open after peer stop, got: $secondOk", secondOk.startsWith("HTTP/1.1 200 OK"))
        } finally {
            unblockFirst.complete(Unit)
            server.shutdown()
            LocalApiRuntime.releaseOwner(owner)
        }
    }

    private fun strictExecution(prompt: String, modelId: String): JSONObject {
        val pngBytes = Base64.getDecoder().decode("iVBORw0KGgo=")
        val pngSha = MessageDigest.getInstance("SHA-256")
            .digest(pngBytes)
            .joinToString("") { b -> "%02x".format(b.toInt() and 0xff) }
        val native = JSONObject()
            .put("profileId", "profile.image.v1")
            .put("profileRevision", 3)
            .put("modelFingerprint", "sha256:abc")
            .put("runtime", "STABLE_DIFFUSION_CPP")
            .put("taskMode", "text_to_image")
            .put("scheduler", "flow_match")
            .put("predictionType", "flow")
            .put("steps", 4)
            .put("timetableCount", 4)
            .put("unetExecutionCount", 4)
            .put("cfgScale", 1.0)
            .put("useCfg", false)
            .put("unconditionalBranch", false)
            .put("tokenizerBackend", "SDCPP_NATIVE")
            .put("tokenCount", 12)
            .put("promptWeightingSupported", false)
            .put("promptWeightingApplied", false)
            .put("positiveWeightedTokenCount", 0)
            .put("negativeWeightedTokenCount", 0)
            .put("promptWeightFingerprint", "9b353b1ac542678089ce3d12ee96ddd6ba3b0252ec0675cdf0540e6aa6b1860e")
            .put("nativePromptExecutionSha256", imagePromptExecutionSha256(prompt, ""))
            .put("nativePromptBindingStage", "conditioning_consumed")
            .put("embeddingDiskDataType", "RUNTIME_NATIVE")
            .put("vaeScalingLocation", "RUNTIME_NATIVE")
            .put("vaeScalingFactor", 1.0)
            .put("width", 512)
            .put("height", 512)
            .put("seed", 42L)
            .put("graphName", "runtime-native")
            .put("fallback", false)
            .put("batchCount", 1)
            .put("outputCount", 1)
            .put("n", 1)
            .put("samplingPassCount", 1)
            .put("totalUnetExecutionCount", 4)
            .put("modelId", modelId)
        return JSONObject(native.toString())
            .put("nativeEffective", native)
            .put("nativeExecution", true)
            .put("taskMode", "text_to_image")
            .put("backend", "native")
            .put("nativeGenerationSequence", 1L)
            .put("workerPid", 1234)
            .put("batchCount", 1)
            .put("fallback", false)
            .put("npuActive", false)
            .put("qnnGraphExecution", false)
            .put("outputBytes", 8L)
            .put("imageProfileBindingFingerprint", "a".repeat(64))
            .put("promptLanguageBindingFingerprint", "c".repeat(64))
            .put("textEncoderLanguageCapability", "ENGLISH_DOMINANT")
            .put("promptExecutionSha256", imagePromptExecutionSha256(prompt, ""))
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
            .put("actualSamplingPassCount", 1)
            .put("actualSamplingStepCount", 4)
            .put("actualDiffusionModelComputeCount", 4)
    }

    private fun httpRequest(method: String, path: String, apiKey: String?, body: String = ""): String =
        buildString {
            append("$method $path HTTP/1.1\r\n")
            append("Host: 127.0.0.1\r\n")
            if (!apiKey.isNullOrBlank()) {
                append("Authorization: Bearer $apiKey\r\n")
            }
            if (method == "POST") {
                append("Content-Type: application/json\r\n")
                append("Content-Length: ${body.toByteArray(Charsets.UTF_8).size}\r\n")
            }
            append("\r\n")
            append(body)
        }

    private fun rawHttp(port: Int, request: String): String {
        Socket("127.0.0.1", port).use { socket ->
            socket.getOutputStream().write(request.toByteArray(Charsets.UTF_8))
            socket.getOutputStream().flush()
            socket.shutdownOutput()
            return socket.getInputStream().readBytes().toString(Charsets.UTF_8)
        }
    }

    private fun responseJson(response: String): JSONObject =
        JSONObject(response.substringAfter("\r\n\r\n"))

    private fun errorCode(response: String): String =
        responseJson(response).getJSONObject("error").getString("code")

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }
}
