package com.muyuchat.mca

import com.muyuchat.core.download.ImageEngineBundleComponentRole
import com.muyuchat.core.download.ImageEngineBundleComponentSpec
import com.muyuchat.core.download.ModelRepositoryProvider
import com.muyuchat.core.download.ModelScopeClient
import com.muyuchat.feature.chat.ImageGenerationUiTaskMode
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QwenImage21Dmd2AndLightningTest {

    @Test
    fun streamingBackendWireRoundTripAndStreamingFlag() {
        assertEquals(QwenImage21Backend.OPENCL_STREAMING, QwenImage21Backend.fromWire("OPENCL_STREAMING", true))
        assertEquals(QwenImage21Backend.VULKAN_STREAMING, QwenImage21Backend.fromWire("vulkan_streaming", true))
        assertEquals(QwenImage21Backend.HTP_STREAMING, QwenImage21Backend.fromWire("htp_streaming", true))
        assertTrue(QwenImage21Backend.OPENCL_STREAMING.isStreaming)
        assertTrue(QwenImage21Backend.VULKAN_STREAMING.isStreaming)
        assertTrue(QwenImage21Backend.HTP_STREAMING.isStreaming)
        assertFalse(QwenImage21Backend.OPENCL.isStreaming)
        assertFalse(QwenImage21Backend.CPU.isStreaming)
        assertFalse(QwenImage21Backend.QNN.isStreaming)
    }

    @Test
    fun requestParsingSupportsDmd2StreamingFlagsAnd1080p() {
        val json = JSONObject()
            .put("requestId", "req-dmd2-1")
            .put("bundleRoot", "/tmp/bundle")
            .put("prompt", "A sunlit glass conservatory")
            .put("outputPath", "/tmp/out.png")
            .put("width", 1920)
            .put("height", 1088)
            .put("steps", 2)
            .put("seed", 7)
            .put("threads", 6)
            .put("useGpu", true)
            .put("backend", "VULKAN_STREAMING")
            .put("streamingDitQ8", true)
            .put("useTextEncoder4B", true)
            .put("tinyVae", true)
            .toString()

        val parsed = GenerateRequest.parse(json)
        assertEquals(QwenImage21Backend.VULKAN_STREAMING, parsed.backend)
        assertTrue(parsed.streamingDitQ8)
        assertTrue(parsed.useTextEncoder4B)
        assertTrue(parsed.tinyVae)
        assertEquals(1, parsed.modeCode)
        assertEquals(1920, parsed.width)
        assertEquals(1088, parsed.height)
        assertNull(parsed.teCacheDir)

        val withCache = JSONObject(json)
            .put("teCacheDir", "/data/user/0/com.muyuchat.mca/cache/qwen_image_21_te_cache")
            .toString()
        assertEquals(
            "/data/user/0/com.muyuchat.mca/cache/qwen_image_21_te_cache",
            GenerateRequest.parse(withCache).teCacheDir
        )
    }

    @Test
    fun streamingEvidenceProofAcceptsExactMatchAndRejectsFallback() {
        val valid = JSONObject()
            .put("runtime", "MNN_DIFFUSION")
            .put("nativeExecution", true)
            .put("fallback", false)
            .put("nativeGenerationSequence", 1L)
            .put("nativeGenerationCount", 1)
            .put("nativeRunCompleted", true)
            .put("backendExecutionConfirmedByNative", true)
            .put("backendExecutionProof", "qi21_native_streaming_engine_run")
            .put("effectiveBackend", "QI21_VULKAN_STREAMING")
            .put(
                "nativeEffective",
                JSONObject()
                    .put("runtime", "MNN_DIFFUSION")
                    .put("nativeExecution", true)
                    .put("fallback", false)
                    .put("nativeGenerationSequence", 1L)
                    .put("nativeRunCompleted", true)
                    .put("backendExecutionConfirmedByNative", true)
                    .put("effectiveBackend", "QI21_VULKAN_STREAMING")
            )

        verifyQwenNativeBackendExecutionEvidence(valid, "QI21_VULKAN_STREAMING")

        val htpValid = JSONObject(valid.toString())
            .put("effectiveBackend", "QI21_HTP_STREAMING")
            .put(
                "nativeEffective",
                JSONObject(valid.getJSONObject("nativeEffective").toString())
                    .put("effectiveBackend", "QI21_HTP_STREAMING")
            )
        verifyQwenNativeBackendExecutionEvidence(htpValid, "QI21_HTP_STREAMING")

        var htpMismatch = false
        try {
            verifyQwenNativeBackendExecutionEvidence(valid, "QI21_HTP_STREAMING")
        } catch (_: IllegalArgumentException) {
            htpMismatch = true
        }
        assertTrue("HTP backend proof must reject Vulkan effectiveBackend mismatch", htpMismatch)

        val wrongProof = JSONObject(valid.toString())
            .put("backendExecutionProof", "mnn_runtime_resolution_after_native_run")
        var failed = false
        try {
            verifyQwenNativeBackendExecutionEvidence(wrongProof, "QI21_VULKAN_STREAMING")
        } catch (_: IllegalArgumentException) {
            failed = true
        }
        assertTrue("Streaming backend must reject legacy MNN proof string", failed)

        val fallback = JSONObject(valid.toString()).put("fallback", true)
        failed = false
        try {
            verifyQwenNativeBackendExecutionEvidence(fallback, "QI21_VULKAN_STREAMING")
        } catch (_: IllegalArgumentException) {
            failed = true
        }
        assertTrue("Streaming backend must reject fallback=true", failed)
    }

    @Test
    fun executionEvidenceUsesDmd2SchemaForStreamingProfiles() {
        val sha = "a".repeat(64)
        val exec = JSONObject()
            .put("nativePromptExecutionSha256", sha)
            .put("nativePromptBindingStage", "conditioning_consumed")
            .put(
                "nativeEffective",
                JSONObject()
                    .put("nativePromptExecutionSha256", sha)
                    .put("nativePromptBindingStage", "conditioning_consumed")
            )

        val bound = bindQwenImage21ExecutionEvidence(
            execution = exec,
            profileId = "qi21.qwen-image-2.1.dmd2.q4",
            profileRevision = 1,
            modelFingerprint = "b".repeat(64),
            profileBindingFingerprint = "c".repeat(64),
            promptLanguageBindingFingerprint = "d".repeat(64),
            runtime = "MNN_DIFFUSION",
            width = 512,
            height = 512,
            steps = 2,
            seed = 42,
            outputBytes = 1234L,
            outputSha256 = "e".repeat(64)
        )
        assertEquals("qwen_image_21_dmd2_v1", bound.getString("executionSchema"))
        assertEquals("qwen_image_21_dmd2_v1", bound.getJSONObject("nativeEffective").getString("executionSchema"))
        assertEquals("text_to_image", bound.getString("taskMode"))
        assertEquals("text_to_image", bound.getJSONObject("nativeEffective").getString("taskMode"))

        val editBound = bindQwenImage21ExecutionEvidence(
            execution = JSONObject()
                .put("nativePromptExecutionSha256", sha)
                .put("nativePromptBindingStage", "conditioning_consumed")
                .put(
                    "nativeEffective",
                    JSONObject()
                        .put("nativePromptExecutionSha256", sha)
                        .put("nativePromptBindingStage", "conditioning_consumed")
                ),
            profileId = "qi21.qwen-image-2.1.dmd2.q4",
            profileRevision = 1,
            modelFingerprint = "b".repeat(64),
            profileBindingFingerprint = "c".repeat(64),
            promptLanguageBindingFingerprint = "d".repeat(64),
            runtime = "MNN_DIFFUSION",
            width = 512,
            height = 512,
            steps = 2,
            seed = 42,
            outputBytes = 1234L,
            outputSha256 = "e".repeat(64),
            taskMode = "edit"
        )
        assertEquals("edit", editBound.getString("taskMode"))
        assertEquals("edit", editBound.getJSONObject("nativeEffective").getString("taskMode"))

        var legacyEditRejected = false
        try {
            bindQwenImage21ExecutionEvidence(
                execution = JSONObject()
                    .put("nativePromptExecutionSha256", sha)
                    .put("nativePromptBindingStage", "conditioning_consumed")
                    .put(
                        "nativeEffective",
                        JSONObject()
                            .put("nativePromptExecutionSha256", sha)
                            .put("nativePromptBindingStage", "conditioning_consumed")
                    ),
                profileId = "mnn.qwen-image-2.1.opencl",
                profileRevision = 1,
                modelFingerprint = "b".repeat(64),
                profileBindingFingerprint = "c".repeat(64),
                promptLanguageBindingFingerprint = "d".repeat(64),
                runtime = "MNN_DIFFUSION",
                width = 512,
                height = 512,
                steps = 20,
                seed = 42,
                outputBytes = 1234L,
                outputSha256 = "e".repeat(64),
                taskMode = "edit"
            )
        } catch (_: IllegalArgumentException) {
            legacyEditRejected = true
        }
        assertTrue("Legacy MNN Qwen profile must reject edit execution evidence", legacyEditRejected)
    }

    @Test
    fun dmd2EditComponentsAndTaskModesExposeEditOnlyForStreamingProfiles() {
        val dir = Files.createTempDirectory("qi21-dmd2-edit-test").toFile()
        try {
            fun touch(rel: String) {
                val f = File(dir, rel)
                f.parentFile?.mkdirs()
                f.writeBytes(byteArrayOf(1, 2, 3, 4))
            }
            val missingInitial = LocalImageBundleContract.inspectQwenImage21Dmd2EditComponents(dir)
            assertEquals(LocalImageBundleContract.qwenImage21Dmd2EditComponentPaths, missingInitial)

            LocalImageBundleContract.qwenImage21Dmd2EditComponentPaths.forEach(::touch)
            assertTrue(LocalImageBundleContract.inspectQwenImage21Dmd2EditComponents(dir).isEmpty())

            // 4B encoder mode checks text_encoder_4b/* rather than text_encoder/*.
            val missing4b = LocalImageBundleContract.inspectQwenImage21Dmd2EditComponents(
                bundleRoot = dir,
                useTextEncoder4B = true
            )
            assertEquals(4, missing4b.size)
            LocalImageBundleContract.qwenImage21Dmd2EditComponentPaths4b.forEach(::touch)
            assertTrue(
                LocalImageBundleContract.inspectQwenImage21Dmd2EditComponents(
                    bundleRoot = dir,
                    useTextEncoder4B = true
                ).isEmpty()
            )
        } finally {
            dir.deleteRecursively()
        }

        val fp = "a".repeat(64)
        val q4Profile = qwenImage21Dmd2Profile("qi21.qwen-image-2.1.dmd2.q4", fp, "dit_dmd2_2step.qi21")
        val q8Profile = qwenImage21Dmd2Profile("qi21.qwen-image-2.1.dmd2.q8", fp, "dit_dmd2_2step_q8.qi21")
        val legacyProfile = qwenImage21MnnProfile("mnn.qwen-image-2.1.opencl", fp)
        val record = LocalImageModelRecord(
            id = "qwen_dmd2_test",
            displayName = "Qwen 2.1 DMD2 Q4",
            path = "/tmp/dit_dmd2_2step.qi21",
            fileName = "dit_dmd2_2step.qi21",
            sizeBytes = 1L,
            sha256 = fp,
            family = LocalImageModelFamily.QWEN_IMAGE,
            runtime = LocalImageRuntime.MNN_DIFFUSION,
            recommendationId = "qwen_image_21_dmd2_2step_q4"
        )
        assertTrue(q4Profile.profileId in QWEN_IMAGE_21_DMD2_PROFILE_IDS)
        assertTrue(q8Profile.profileId in QWEN_IMAGE_21_DMD2_PROFILE_IDS)
        assertFalse(legacyProfile.profileId in QWEN_IMAGE_21_DMD2_PROFILE_IDS)
        assertEquals(
            setOf(ImageGenerationUiTaskMode.TEXT_TO_IMAGE, ImageGenerationUiTaskMode.EDIT),
            record.taskModesFromResolvedProfileForUi(q4Profile)
        )
        assertEquals(
            setOf(ImageGenerationUiTaskMode.TEXT_TO_IMAGE, ImageGenerationUiTaskMode.EDIT),
            record.taskModesFromResolvedProfileForUi(q8Profile)
        )
        assertEquals(
            setOf(ImageGenerationUiTaskMode.TEXT_TO_IMAGE),
            record.taskModesFromResolvedProfileForUi(legacyProfile)
        )
    }

    @Test
    fun dmd2BundleContractSupportsQ4Q8And4bOr8bWithTinyOrFullVae() {
        val dir = Files.createTempDirectory("qi21-dmd2-test").toFile()
        try {
            fun touch(rel: String) {
                val f = File(dir, rel)
                f.parentFile?.mkdirs()
                f.writeBytes(byteArrayOf(1, 2, 3, 4))
            }
            touch("dit_dmd2_2step.qi21")
            touch("vae_decoder_tiny.mnn")
            LocalImageBundleContract.qwenImage21Dmd2TextEncoder4bPaths.forEach(::touch)

            val check4b = LocalImageBundleContract.inspectQwenImage21Dmd2Bundle(
                bundleRoot = dir,
                primaryFile = File(dir, "dit_dmd2_2step.qi21")
            )
            assertNull(check4b.readinessMessage())
            assertTrue(check4b.missingComponents.isEmpty())

            // Removing tiny VAE without full VAE reports vae_decoder_tiny.mnn missing.
            File(dir, "vae_decoder_tiny.mnn").delete()
            val checkMissingVae = LocalImageBundleContract.inspectQwenImage21Dmd2Bundle(
                bundleRoot = dir,
                primaryFile = File(dir, "dit_dmd2_2step.qi21")
            )
            assertTrue("vae_decoder_tiny.mnn" in checkMissingVae.missingComponents)

            // Fallback full VAE restores readiness.
            touch("vae_decoder.mnn")
            val checkFullVae = LocalImageBundleContract.inspectQwenImage21Dmd2Bundle(
                bundleRoot = dir,
                primaryFile = File(dir, "dit_dmd2_2step.qi21")
            )
            assertNull(checkFullVae.readinessMessage())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun catalogExposesDmd2Q4AndQ8BundlesWithTinyVae() {
        val models = ModelScopeClient().recommendedModels()
        val q4 = models.single { it.id == "qwen_image_21_dmd2_2step_q4" }
        val q8 = models.single { it.id == "qwen_image_21_dmd2_2step_q8" }
        assertEquals("qi21.qwen-image-2.1.dmd2.q4", q4.imageEngineBundle!!.executionProfile!!.profileId)
        assertEquals("qi21.qwen-image-2.1.dmd2.q8", q8.imageEngineBundle!!.executionProfile!!.profileId)
        assertTrue(q4.imageEngineBundle!!.components.any { it.fileName == "dit_dmd2_2step.qi21" && it.required })
        assertTrue(q8.imageEngineBundle!!.components.any { it.fileName == "dit_dmd2_2step_q8.qi21" && it.required })
        assertTrue(q4.imageEngineBundle!!.components.any { it.fileName == "vae_decoder_tiny.mnn" && it.required })
        assertTrue(q4.imageEngineBundle!!.components.all { !it.sha256.isNullOrBlank() })
        assertTrue(q8.imageEngineBundle!!.components.all { !it.sha256.isNullOrBlank() })
    }

    @Test
    fun lightX2vScheduleMatchesExact4StepContractsAndRejectsInvalidSettings() {
        val profile = qwenImage21GgufProfile("sdcpp.qwen-image-2.1", "f".repeat(64))
        val v1 = LightX2vQwenImage21Variant.V1_LIGHTNING_4STEP
        val v2 = LightX2vQwenImage21Variant.V2_RL_4STEP
        val loraV1 = LocalImagePreparedLora(
            id = "00000000-0000-4000-8000-000000000001",
            name = v1.displayName,
            path = "/tmp/v1.safetensors",
            sha256 = v1.expectedSha256,
            sizeBytes = v1.expectedSizeBytes,
            multiplier = 1.0
        )
        val loraV2 = loraV1.copy(
            id = "00000000-0000-4000-8000-000000000002",
            name = v2.displayName,
            sha256 = v2.expectedSha256,
            sizeBytes = v2.expectedSizeBytes
        )

        assertNotNull(QwenImage21LightningSchedule.selectedFor(profile, listOf(loraV1), 4))
        assertEquals(v1, QwenImage21LightningSchedule.selectedFor(profile, listOf(loraV1), 4))
        assertEquals(v2, QwenImage21LightningSchedule.selectedFor(profile, listOf(loraV2), 4))
        assertEquals("lightx2v_v1_4step", QwenImage21TurboSchedule.selectedDistilledScheduleFor(profile, listOf(loraV1), 4))
        assertEquals("lightx2v_v2_rl_4step", QwenImage21TurboSchedule.selectedDistilledScheduleFor(profile, listOf(loraV2), 4))
        assertEquals(v1, QwenImage21LightningSchedule.findVariantById("lightx2v_v1_4step"))
        assertEquals(v2, QwenImage21LightningSchedule.findVariantById("lightx2v_v2_rl_4step"))
        assertEquals("Qwen-Image-2.1-LightX2V-Lightning-v1-4step.safetensors", v1.storeDisplayName)
        assertTrue(v1.candidateUrls.first().startsWith("https://hf-mirror.com/"))
        assertTrue(v1.candidateUrls.last().startsWith("https://huggingface.co/"))
        assertNull(QwenImage21LightningSchedule.selectedFor(profile, listOf(loraV1), 6))
        assertNull(QwenImage21LightningSchedule.selectedFor(profile, listOf(loraV1.copy(multiplier = 0.8)), 4))
        assertTrue(v1.dynamicExpShift)
        assertEquals(listOf(1.0, 0.75, 0.5, 0.25), v1.rawSigmas)
        assertFalse(v2.dynamicExpShift)
        assertEquals(listOf(1.0, 0.95418, 0.89508, 0.704534), v2.rawSigmas)
        assertFalse(QwenImage21LightningSchedule.acceptsControls(LocalImageGenerationOptions(cfgScale = 2.5)))
        assertTrue(QwenImage21LightningSchedule.acceptsControls(LocalImageGenerationOptions(cfgScale = 1.0)))
    }

    @Test
    fun editPackDownloaderMatchesCatalogVerifiesSha256SkipsValidAndRejectsCorruptOr4b() = runBlocking {
        val specs = QwenImage21EditPackDownloader.optionalEditComponents()
        assertEquals(
            LocalImageBundleContract.qwenImage21Dmd2EditComponentPaths.toSet(),
            specs.map { it.relativePath }.toSet()
        )
        assertTrue(specs.all { !it.downloadByDefault && !it.sha256.isNullOrBlank() && (it.expectedSizeBytes ?: 0L) > 0L })

        val srcDir = Files.createTempDirectory("qi21-edit-src").toFile()
        val dstDir = Files.createTempDirectory("qi21-edit-dst").toFile()
        val dst4bDir = Files.createTempDirectory("qi21-edit-4b").toFile()
        val payload = "mock-edit-component".toByteArray()
        val badPayload = "corrupted-bytes-123".toByteArray()
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val serverThread = thread(isDaemon = true) {
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                sock.use { s ->
                    val line = s.getInputStream().bufferedReader().readLine().orEmpty()
                    val body = if (line.contains(" /bad ")) badPayload else payload
                    val out = s.getOutputStream()
                    out.write(
                        ("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n")
                            .toByteArray()
                    )
                    out.write(body)
                    out.flush()
                }
            }
        }
        val baseUrl = "http://127.0.0.1:${server.localPort}"
        try {
            val sha = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }

            File(dstDir, "text_encoder").mkdirs()
            File(dstDir, "text_encoder/llm.mnn.weight").writeBytes(byteArrayOf(1))

            val spec = ImageEngineBundleComponentSpec(
                role = ImageEngineBundleComponentRole.VAE_ENCODER,
                repoId = "evankuo/Qwen-Image-2.1-MNN",
                fileName = "vae_encoder_tiny.mnn",
                revision = "e2e6ef8cd6ab6cb12203b852042ba79f44920d75",
                provider = ModelRepositoryProvider.HUGGING_FACE,
                required = false,
                expectedSizeBytes = payload.size.toLong(),
                sha256 = sha,
                relativePath = "vae_encoder_tiny.mnn",
                downloadByDefault = false
            )

            // First download writes and verifies file.
            assertEquals(
                1,
                QwenImage21EditPackDownloader.downloadMissing(
                    bundleRoot = dstDir,
                    components = listOf(spec),
                    urlsFor = { listOf("$baseUrl/ok") }
                )
            )
            assertEquals(payload.toList(), File(dstDir, "vae_encoder_tiny.mnn").readBytes().toList())

            // Re-run skips already-valid file.
            assertEquals(
                0,
                QwenImage21EditPackDownloader.downloadMissing(
                    bundleRoot = dstDir,
                    components = listOf(spec),
                    urlsFor = { error("Should not re-download valid file") }
                )
            )

            // Fallback endpoint succeeds when primary endpoint fails (mirrors hf-mirror.com -> huggingface.co).
            File(dstDir, "vae_encoder_tiny.mnn").delete()
            assertEquals(
                1,
                QwenImage21EditPackDownloader.downloadMissing(
                    bundleRoot = dstDir,
                    components = listOf(spec),
                    urlsFor = { listOf("$baseUrl/bad", "$baseUrl/ok") }
                )
            )
            assertEquals(payload.toList(), File(dstDir, "vae_encoder_tiny.mnn").readBytes().toList())

            // Corrupt payload fails closed and cleans up temporary file.
            File(dstDir, "vae_encoder_tiny.mnn").delete()
            var corruptRejected = false
            try {
                QwenImage21EditPackDownloader.downloadMissing(
                    bundleRoot = dstDir,
                    components = listOf(spec),
                    urlsFor = { listOf("$baseUrl/bad") }
                )
            } catch (_: Exception) {
                corruptRejected = true
            }
            assertTrue("Corrupt edit component must be rejected", corruptRejected)
            assertFalse(File(dstDir, "vae_encoder_tiny.mnn").exists())
            assertFalse(File(dstDir, ".vae_encoder_tiny.mnn.download.tmp").exists())

            // 4B-only bundle refuses 8B edit pack.
            File(dst4bDir, "text_encoder_4b").mkdirs()
            File(dst4bDir, "text_encoder_4b/llm.mnn.weight").writeBytes(byteArrayOf(1))
            File(dst4bDir, "text_encoder_4b/proj_4b_to_8b.bin").writeBytes(byteArrayOf(1))
            var rejected4b = false
            try {
                QwenImage21EditPackDownloader.downloadMissing(
                    bundleRoot = dst4bDir,
                    components = listOf(spec),
                    urlsFor = { listOf("$baseUrl/ok") }
                )
            } catch (_: IllegalArgumentException) {
                rejected4b = true
            }
            assertTrue("4B-only bundle must reject 8B edit pack", rejected4b)
        } finally {
            server.close()
            serverThread.join(1_000L)
            srcDir.deleteRecursively()
            dstDir.deleteRecursively()
            dst4bDir.deleteRecursively()
        }
    }

    @Test
    fun qi21ExtensionIsRecognizedForManifestlessDiscoveryAndRuntimeInference() {
        assertTrue("qi21" in READINESS_MODEL_EXTENSIONS)
        assertTrue("dit_dmd2_2step.qi21".isPrimaryImageModelName())
        assertTrue("dit_dmd2_2step_q8.qi21".isPrimaryImageModelName())
        assertFalse("vae_decoder_tiny.qi21".isPrimaryImageModelName())
        val dir = Files.createTempDirectory("qi21-infer-test").toFile()
        try {
            val primary = File(dir, "dit_dmd2_2step.qi21").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            assertEquals(
                LocalImageRuntime.MNN_DIFFUSION,
                inferLocalImageRuntimeForBundle(dir, primary, discovery = true)
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun historyExecutionFacetsFormatDmd2BackendsPrecisionAndTeCache() {
        fun meta(exec: JSONObject) = ImageGenerationHistoryMetadata(
            backend = ImageBackend.LOCAL,
            modelId = "qwen_dmd2",
            modelName = "Qwen 2.1 DMD2 Q4",
            requestPrompt = "A studio portrait",
            options = LocalImageGenerationOptions(
                taskMode = LocalImageTaskMode.EDIT,
                width = 512,
                height = 512,
                steps = 2
            ),
            inputDraft = LocalImageInputDraft(taskMode = LocalImageTaskMode.EDIT),
            nativeExecutionJson = exec.toString()
        )

        val htp = meta(
            JSONObject()
                .put("runtime", "MNN_DIFFUSION")
                .put("effectiveBackend", "QI21_HTP_STREAMING")
                .put("ditPrecision", "fp16_hmx")
                .put("teCacheHit", true)
        ).executionFacets()
        assertEquals("MNN Diffusion", htp.runtimeLabel)
        assertEquals("Hexagon NPU · FP16 HMX · TE缓存命中", htp.deviceLabel)

        val vk = meta(
            JSONObject()
                .put("runtime", "MNN_DIFFUSION")
                .put(
                    "nativeEffective",
                    JSONObject()
                        .put("effectiveBackend", "QI21_VULKAN_STREAMING")
                        .put("ditPrecision", "q8_gpu")
                )
        ).executionFacets()
        assertEquals("Vulkan GPU · Q8", vk.deviceLabel)

        val cl = meta(
            JSONObject()
                .put("runtime", "MNN_DIFFUSION")
                .put("effectiveBackend", "QI21_OPENCL_STREAMING")
                .put("ditPrecision", "q4_gpu")
        ).executionFacets()
        assertEquals("OpenCL GPU · Q4", cl.deviceLabel)
    }
}
