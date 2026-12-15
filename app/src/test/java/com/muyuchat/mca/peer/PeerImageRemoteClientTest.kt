package com.muyuchat.mca.peer

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.muyuchat.api.local.ImageGenerationApiContract
import com.muyuchat.api.local.ImageGenerationApiTaskMode
import com.muyuchat.api.local.LocalApiControlPlane
import com.muyuchat.api.local.LocalApiRuntime
import com.muyuchat.api.local.McaLoopbackServer
import com.muyuchat.api.local.imagePromptExecutionSha256
import com.muyuchat.mca.LocalImageGenerationOptions
import com.muyuchat.mca.LocalImageInputDraft
import com.muyuchat.mca.LocalImageModelRecord
import com.muyuchat.mca.LocalImageProgress
import com.muyuchat.mca.LocalImageRuntime
import com.muyuchat.mca.LocalImageTaskMode
import com.muyuchat.mca.LocalImageWorkerCancelledException
import com.muyuchat.mca.LocalImageWorkerClient
import com.muyuchat.mca.upscale
import com.muyuchat.mca.LocalImagePreparedUpscaler
import java.io.File
import java.lang.reflect.Proxy
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PeerImageRemoteClientTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakePeerContext(private val root: File) : ContextWrapper(null) {
        private val prefsFiles = linkedMapOf<String, MutableMap<String, Any?>>()
        val cacheDirInternal: File = File(root, "cache").apply { mkdirs() }

        override fun getApplicationContext(): Context = this

        override fun getCacheDir(): File = cacheDirInternal

        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            val map = prefsFiles.getOrPut(name) { linkedMapOf() }
            return Proxy.newProxyInstance(
                javaClass.classLoader,
                arrayOf(SharedPreferences::class.java)
            ) { _, method, args ->
                when (method.name) {
                    "getBoolean" -> map[args[0]] as? Boolean ?: (args[1] as Boolean)
                    "getString" -> map[args[0]] as? String ?: (args[1] as? String)
                    "contains" -> map.containsKey(args[0])
                    "edit" -> editor(map)
                    else -> null
                }
            } as SharedPreferences
        }

        private fun editor(map: MutableMap<String, Any?>): SharedPreferences.Editor =
            Proxy.newProxyInstance(
                javaClass.classLoader,
                arrayOf(SharedPreferences.Editor::class.java)
            ) { proxy, method, args ->
                when (method.name) {
                    "putBoolean" -> {
                        map[args[0] as String] = args[1] as Boolean
                        proxy
                    }
                    "putString" -> {
                        map[args[0] as String] = args[1] as String?
                        proxy
                    }
                    "remove" -> {
                        map.remove(args[0] as String)
                        proxy
                    }
                    "commit" -> true
                    "apply" -> Unit
                    else -> proxy
                }
            } as SharedPreferences.Editor
    }

    private lateinit var ownerToken: Any
    private lateinit var server: McaLoopbackServer
    private lateinit var clientContext: FakePeerContext
    private var serverPort: Int = 0

    // Minimal valid 1x1 transparent PNG payload
    private val sampleRgbaPngBytes: ByteArray = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="
    )

    @Before
    fun setUp() {
        PeerImageRemoteSession.resetForTest()
        clientContext = FakePeerContext(tempFolder.newFolder("peer-client"))
        ownerToken = Any()
        LocalApiRuntime.claimOwner(ownerToken) {}
        serverPort = ServerSocket(0).use { it.localPort }
        LocalApiRuntime.modelsJsonProvider = {
            JSONArray()
                .put(
                    JSONObject()
                        .put("id", "image:sd15_peer_test")
                        .put("internal_id", "sd15_peer_test")
                        .put("task", "text_to_image")
                        .put(
                            "capabilities",
                            JSONObject()
                                .put("image_generation", true)
                                .put("image_inpaint", true)
                        )
                )
                .toString()
        }
        LocalApiRuntime.imageUpscalersJsonProvider = {
            JSONArray()
                .put(
                    JSONObject()
                        .put("id", "realesrgan_4x")
                        .put("name", "RealESRGAN 4x")
                        .put("selected", true)
                )
                .toString()
        }
        server = McaLoopbackServer(port = serverPort, apiKey = "peer-secret-key")
        server.start()
    }

    @After
    fun tearDown() {
        PeerImageRemoteSession.resetForTest()
        server.shutdown()
        LocalApiRuntime.releaseOwner(ownerToken)
    }

    @Test
    fun `loopback end to end txt2img img2img upscale status polling and stop cancel`() = runBlocking {
        val capturedBodies = CopyOnWriteArrayList<String>()
        val activeJob = AtomicReference<CompletableDeferred<String>?>(null)
        val generationStarted = CountDownLatch(1)
        val previewBase64 = Base64.getEncoder().encodeToString(sampleRgbaPngBytes)
        val statusBusy = AtomicBoolean(false)

        LocalApiRuntime.imageProgressSnapshotJsonProvider = {
            if (statusBusy.get()) {
                JSONObject()
                    .put("phase", "sampling")
                    .put("step", 3)
                    .put("total_steps", 8)
                    .put("preview_data_url", "data:image/png;base64,$previewBase64")
                    .toString()
            } else {
                JSONObject()
                    .put("phase", "idle")
                    .put("step", 0)
                    .put("total_steps", 0)
                    .put("preview_data_url", JSONObject.NULL)
                    .toString()
            }
        }
        val pngSha = MessageDigest.getInstance("SHA-256")
            .digest(sampleRgbaPngBytes)
            .joinToString("") { b -> "%02x".format(b.toInt() and 0xff) }
        LocalApiRuntime.imageGenerationProvider = { requestId, body ->
            capturedBodies += body
            val req = ImageGenerationApiContract.parseRequest(body)
            val steps = req.steps ?: 4
            val width = req.width ?: 512
            val height = req.height ?: 512
            val seed = (req.seed ?: 42).toLong()
            val cfgScale = req.cfgScale ?: 1.0
            val useCfg = cfgScale > 1.0
            val taskModeWire = req.taskMode.wireName
            val effectiveNeg = req.negativePrompt ?: ""
            val promptHash = imagePromptExecutionSha256(req.prompt, effectiveNeg)
            val hasInput = req.inputImage != null
            val hasMask = req.maskImage != null
            val native = JSONObject()
                .put("profileId", "profile.image.v1")
                .put("profileRevision", 3)
                .put("modelFingerprint", "sha256:abc")
                .put("runtime", "STABLE_DIFFUSION_CPP")
                .put("taskMode", taskModeWire)
                .put("scheduler", "flow_match")
                .put("predictionType", "flow")
                .put("steps", steps)
                .put("timetableCount", steps)
                .put("unetExecutionCount", steps)
                .put("cfgScale", cfgScale)
                .put("useCfg", useCfg)
                .put("unconditionalBranch", useCfg)
                .put("tokenizerBackend", "SDCPP_NATIVE")
                .put("tokenCount", 12)
                .put("promptWeightingSupported", false)
                .put("promptWeightingApplied", false)
                .put("positiveWeightedTokenCount", 0)
                .put("negativeWeightedTokenCount", 0)
                .put("promptWeightFingerprint", "9b353b1ac542678089ce3d12ee96ddd6ba3b0252ec0675cdf0540e6aa6b1860e")
                .put("nativePromptExecutionSha256", promptHash)
                .put("nativePromptBindingStage", "conditioning_consumed")
                .put("embeddingDiskDataType", "RUNTIME_NATIVE")
                .put("vaeScalingLocation", "RUNTIME_NATIVE")
                .put("vaeScalingFactor", 1.0)
                .put("width", width)
                .put("height", height)
                .put("seed", seed)
                .put("graphName", "runtime-native")
                .put("fallback", false)
                .put("batchCount", 1)
                .put("outputCount", 1)
                .put("n", 1)
                .put("samplingPassCount", 1)
                .put("totalUnetExecutionCount", steps)
                .put("modelId", req.model ?: "sd15_peer_test")
                .put("inputImageExecutionCount", if (hasInput) 1 else 0)
                .put("maskImageExecutionCount", if (hasMask) 1 else 0)
                .put("controlImageExecutionCount", 0)
            if (hasInput) native.put("inputImageSha256", pngSha)
            if (hasMask) native.put("maskImageSha256", pngSha)
            if (req.taskMode != ImageGenerationApiTaskMode.TEXT_TO_IMAGE && req.strength != null) {
                native.put("strength", req.strength)
            }
            val execution = JSONObject(native.toString())
                .put("nativeEffective", native)
                .put("nativeExecution", true)
                .put("taskMode", taskModeWire)
                .put("backend", "native")
                .put("nativeGenerationSequence", 1L)
                .put("workerPid", 1234)
                .put("batchCount", 1)
                .put("fallback", false)
                .put("npuActive", false)
                .put("qnnGraphExecution", false)
                .put("outputBytes", sampleRgbaPngBytes.size.toLong())
                .put("imageProfileBindingFingerprint", "a".repeat(64))
                .put("promptLanguageBindingFingerprint", "c".repeat(64))
                .put("textEncoderLanguageCapability", "ENGLISH_DOMINANT")
                .put("promptExecutionSha256", promptHash)
                .put(
                    "responseOutputEvidence",
                    JSONArray().put(
                        JSONObject()
                            .put("index", 0)
                            .put("mimeType", "image/png")
                            .put("sizeBytes", sampleRgbaPngBytes.size)
                            .put("sha256", pngSha)
                    )
                )
                .put("actualSamplingPassCount", 1)
                .put("actualSamplingStepCount", steps)
                .put("actualDiffusionModelComputeCount", steps)
            if (req.taskMode != ImageGenerationApiTaskMode.TEXT_TO_IMAGE) {
                val imgIn = JSONObject()
                    .put("nativeExecution", true)
                    .put("taskMode", taskModeWire)
                    .put("batchCount", 1)
                    .put("inputImageExecutionCount", if (hasInput) 1 else 0)
                    .put("maskImageExecutionCount", if (hasMask) 1 else 0)
                    .put("controlImageExecutionCount", 0)
                if (hasInput) imgIn.put("inputImage", JSONObject().put("sha256", pngSha))
                if (hasMask) imgIn.put("maskImage", JSONObject().put("sha256", pngSha))
                req.strength?.let { imgIn.put("strength", it) }
                execution.put("imageInput", imgIn)
            }
            val promptProcessing = JSONObject()
                .put("version", 4)
                .put("originalPrompt", req.prompt)
                .put("effectivePrompt", req.prompt)
                .put("originalNegativePrompt", JSONObject.NULL)
                .put("effectiveNegativePrompt", effectiveNeg)
                .put("negativePromptSource", if (req.negativePrompt.isNullOrEmpty()) "EMPTY" else "USER")
                .put("method", "DIRECT")
                .put("imageProfileBindingFingerprint", "a".repeat(64))
                .put("promptLanguageBindingFingerprint", "c".repeat(64))
            JSONObject()
                .put("created", 1_776_000_000L)
                .put("request_id", requestId)
                .put("model", req.model ?: "sd15_peer_test")
                .put("prompt_processing", promptProcessing)
                .put(
                    "data",
                    JSONArray().put(
                        JSONObject()
                            .put("index", 0)
                            .put("b64_json", previewBase64)
                            .put("mime_type", "image/png")
                            .put("width", width)
                            .put("height", height)
                            .put("seed", seed)
                    )
                )
                .put("execution", execution)
                .toString()
        }
        LocalApiRuntime.imageUpscaleProvider = { _, body ->
            capturedBodies += body
            JSONObject()
                .put(
                    "data",
                    JSONArray().put(
                        JSONObject()
                            .put("index", 0)
                            .put("b64_json", previewBase64)
                            .put("mime_type", "image/png")
                            .put("scale", 2)
                            .put("upscaler", "RealESRGAN 4x")
                    )
                )
                .toString()
        }

        val config = PeerImageRemoteSession.activate(
            context = clientContext,
            baseUrl = "http://127.0.0.1:$serverPort",
            apiKey = "peer-secret-key",
            remoteModelId = "image:sd15_peer_test",
            remoteUpscalerId = "realesrgan_4x"
        )
        assertTrue(config.active)

        // Verify /v1/mca/peer/models includes additive upscalers array
        val peerModelsConn = (URL("http://127.0.0.1:$serverPort/v1/mca/peer/models").openConnection() as HttpURLConnection).apply {
            setRequestProperty("Authorization", "Bearer peer-secret-key")
        }
        val peerModelsJson = JSONObject(peerModelsConn.inputStream.bufferedReader().use { it.readText() })
        peerModelsConn.disconnect()
        assertEquals("realesrgan_4x", peerModelsJson.getJSONArray("upscalers").getJSONObject(0).getString("id"))

        val workerClient = LocalImageWorkerClient(clientContext)
        val dummyModel = LocalImageModelRecord(
            id = java.util.UUID.randomUUID().toString(),
            displayName = "Dummy",
            path = File(clientContext.cacheDirInternal, "dummy.gguf").absolutePath,
            fileName = "dummy.gguf",
            sizeBytes = 64L,
            sha256 = "0".repeat(64),
            runtime = LocalImageRuntime.STABLE_DIFFUSION_CPP
        )

        // 1. Remote txt2img through LocalImageWorkerClient
        val txtResult = workerClient.generate(
            model = dummyModel,
            prompt = "a luminous lantern",
            options = LocalImageGenerationOptions(width = 512, height = 512, steps = 8, seed = 42),
            inputDraft = LocalImageInputDraft(taskMode = LocalImageTaskMode.TEXT_TO_IMAGE),
            requestId = "peer-txt-1"
        )
        assertArrayEquals(sampleRgbaPngBytes, txtResult.bytes)
        assertTrue(JSONObject(txtResult.executionMetadataJson).optBoolean("remotePeerExecution"))

        // 2. Remote img2img with init image & mask forwarded cleanly
        val initFile = File(clientContext.cacheDirInternal, "src.png").apply { writeBytes(sampleRgbaPngBytes) }
        val maskFile = File(clientContext.cacheDirInternal, "mask.png").apply { writeBytes(sampleRgbaPngBytes) }
        val img2imgResult = workerClient.generate(
            model = dummyModel,
            prompt = "edit sky",
            options = LocalImageGenerationOptions(width = 512, height = 512, steps = 6, seed = 7),
            inputDraft = LocalImageInputDraft(
                taskMode = LocalImageTaskMode.INPAINT,
                inputImageReference = initFile.absolutePath,
                maskImageReference = maskFile.absolutePath,
                strength = 0.65
            ),
            requestId = "peer-img2img-1"
        )
        assertArrayEquals(sampleRgbaPngBytes, img2imgResult.bytes)

        // 3. Remote upscale through LocalImageWorkerClient.upscale
        val upscaled = workerClient.upscale(
            inputImageReference = initFile.absolutePath,
            upscaler = LocalImagePreparedUpscaler(
                id = java.util.UUID.randomUUID().toString(),
                name = "Dummy",
                path = initFile.absolutePath,
                sha256 = "0".repeat(64),
                sizeBytes = 64L
            ),
            targetScale = 2,
            requestId = "peer-upscale-1"
        )
        assertArrayEquals(sampleRgbaPngBytes, upscaled.bytes)
        assertTrue(capturedBodies.any { it.contains("\"scale\":2") && it.contains("\"upscaler\":\"realesrgan_4x\"") })

        // 4. Live status polling + client cancel forwarding -> /v1/mca/peer/stop
        statusBusy.set(false)
        val serverCancelled = CountDownLatch(1)
        LocalApiRuntime.imageGenerationProvider = { _, _ ->
            statusBusy.set(true)
            val wait = CompletableDeferred<String>()
            activeJob.set(wait)
            generationStarted.countDown()
            try {
                wait.await()
            } finally {
                statusBusy.set(false)
                serverCancelled.countDown()
            }
        }
        LocalApiRuntime.controlPlane = object : LocalApiControlPlane {
            override fun busyState() =
                com.muyuchat.api.local.LocalApiBusyState(busy = statusBusy.get(), code = "image_generation_busy")
        }

        val observedProgress = CopyOnWriteArrayList<LocalImageProgress>()
        supervisorScope {
            val deferred = async(Dispatchers.IO) {
                workerClient.generate(
                    model = dummyModel,
                    prompt = "slow job",
                    options = LocalImageGenerationOptions(width = 512, height = 512, steps = 8, seed = 99),
                    requestId = "peer-cancel-1",
                    onProgress = { observedProgress += it }
                )
            }
            assertTrue(generationStarted.await(5, TimeUnit.SECONDS))
            val deadline = System.currentTimeMillis() + 5_000L
            while (observedProgress.none { it.step == 3 && it.previewPath.isNotEmpty() } &&
                System.currentTimeMillis() < deadline
            ) {
                delay(50L)
            }
            assertTrue(
                "Expected polled step=3 & preview from /v1/mca/peer/status, saw=$observedProgress",
                observedProgress.any { it.step == 3 && it.steps == 8 && it.previewPath.isNotEmpty() }
            )

            assertTrue(workerClient.cancel("peer-cancel-1"))
            val cancelledOk = try {
                deferred.await()
                false
            } catch (_: LocalImageWorkerCancelledException) {
                true
            }
            assertTrue(cancelledOk)
            assertTrue(serverCancelled.await(5, TimeUnit.SECONDS))
        }
        workerClient.close()
        assertFalse(PeerImageRemoteSession.deactivate(clientContext).enabled)
    }
}
