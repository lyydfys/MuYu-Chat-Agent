package com.muyuchat.core.download

import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONArray
import org.json.JSONObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelScopeClientTest {
    private val client = ModelScopeClient()

    @Test fun selectedLiteRtE4bSuffixMustMatchTheActualArtifact() {
        val gpuModel = client.recommendedModels().single { it.id == "gemma4_e4b_litertlm_gpu" }
        val gpu = RemoteModelFile(gpuModel.repoId, gpuModel.revision, gpuModel.recommendedFileName,
            gpuModel.recommendedFileName, 100, downloadUrl = "https://example.invalid/gpu")
        val cpu = gpu.copy(path = "gemma-4-E4B-it-cpu.litertlm", name = "gemma-4-E4B-it-cpu.litertlm")

        assertEquals(gpu, selectRecommendedModelFile(gpuModel, listOf(cpu, gpu)))
        val error = runCatching { selectRecommendedModelFile(gpuModel, listOf(cpu)) }.exceptionOrNull()
        assertNotNull(error)
        assertTrue(error!!.message.orEmpty().contains(gpuModel.recommendedFileName))
        assertTrue(error.message.orEmpty().contains("未替换"))
    }

    @Test
    fun gen5ContextsKeepPublisherGraphNamesForEveryStage() {
        val expected = mapOf(
            "qualcomm_sd15_gen5_qnn" to "stable_diffusion_v1_5",
            "qualcomm_sd21_gen5_qnn" to "stable_diffusion_v2_1",
            "qualcomm_controlnet_canny_gen5_qnn" to "controlnet_canny"
        )
        expected.forEach { (id, prefix) ->
            val profile = client.recommendedModels().single { it.id == id }.imageEngineBundle!!.executionProfile!!
            assertEquals(3, profile.profileRevision)
            assertEquals("${prefix}_text_encoder", profile.graph.graphNames[profile.graph.textEncoder])
            assertEquals("${prefix}_unet", profile.graph.graphNames[profile.graph.unet])
            assertEquals("${prefix}_vae", profile.graph.graphNames[profile.graph.vae])
            if (profile.graph.controlNet != null) {
                assertEquals("${prefix}_controlnet", profile.graph.graphNames[profile.graph.controlNet])
            }
        }
        client.recommendedModels().filter { it.id !in expected }.mapNotNull { it.imageEngineBundle }.forEach {
            assertTrue("${it.id} keeps its existing graph selection", it.executionProfile!!.graph.graphNames.isEmpty())
        }
    }

    @Test
    fun imageCatalogRequiresEveryLooseGraphAndSidecarInItsDownloadPlan() {
        client.recommendedModels().mapNotNull { it.imageEngineBundle }.forEach { bundle ->
            val graph = bundle.executionProfile!!.graph
            val requiredPaths = listOfNotNull(graph.textEncoder, graph.unet, graph.vae, graph.vaeEncoder,
                graph.controlNet, graph.schedulerSidecar, graph.tokenizerSidecar) + graph.configSidecars
            val components = bundle.requiredComponents
            val loosePaths = components.filterNot { it.fileName.endsWith(".zip", true) }.map { it.relativePath }.toSet()
            val archives = components.filter { it.fileName.endsWith(".zip", true) }
            if (archives.isEmpty()) {
                assertTrue("${bundle.id}: ${requiredPaths.filterNot(loosePaths::contains)}", loosePaths.containsAll(requiredPaths))
            } else {
                assertTrue(archives.all { it.expectedSizeBytes != null && it.sha256?.matches(Regex("[0-9a-f]{64}")) == true })
                // Native-text QNN archives contain graphs only; tokenizer and scheduler ship separately.
                if (graph.workerStrategy == ImageEngineWorkerStrategy.SHARED_TEXT_UNET_VAE) {
                    assertTrue(loosePaths.containsAll(listOfNotNull(graph.schedulerSidecar, graph.tokenizerSidecar)))
                    assertTrue("tokenizer/tokenizer.json" in loosePaths)
                }
            }
            assertEquals("${bundle.id}: duplicate install targets", components.size, components.map { it.relativePath }.distinct().size)
        }
    }

    private val conditionalOnlyImageIds = setOf(
        "realismsdxl_dmd2_alt_qnn228",
        "cyberrealisticxl_dmd2_qnn228",
        "illustrious_v16_dmd2_qnn228",
        "sd_turbo_512_experimental",
        "z_image_turbo_q4",
        "z_image_turbo_fp8",
        "flux2_klein_4b_q4",
        "flux2_klein_9b_q4",
        "flux3_klein",
        "krea2_turbo",
        "qwen_image_21_turbo",
        "qwen_image_21_mnn_opencl",
        "qwen_image_21_dmd2_2step_q4",
        "qwen_image_21_dmd2_2step_q8",
        "ernie_image_turbo_q3",
        "flux1_schnell_q4",
        "flux1_dev_q4",
        "flux1_krea_dev_q4",
        "flux1_kontext_dev_q4",
        "sd35_large_turbo_q4"
    )

    @Test
    fun ignoresGitBlobSha1WhenAComponentRequiresSha256() {
        assertNull(normalizedRemoteSha256OrNull("82d05b0e688d7ea94675678646c427907419346e"))
        assertEquals(
            "699cce92eb7c122e2eb7dfdea78e6187fda76a5ed4a8e42319b85610e620e091",
            normalizedRemoteSha256OrNull(
                "699cce92eb7c122e2eb7dfdea78e6187fda76a5ed4a8e42319b85610e620e091"
            )
        )
    }

    @Test
    fun stableDiffusionCppCfgBranchTreatsOnlyScaleOneAsConditionalOnly() {
        assertTrue(stableDiffusionCppUsesCfg(0.0))
        assertFalse(stableDiffusionCppUsesCfg(1.0))
        assertTrue(stableDiffusionCppUsesCfg(1.0 + 1e-9))
        assertFalse(stableDiffusionCppUsesCfg(1.0 + 1e-13))
        assertTrue(stableDiffusionCppUsesCfg(7.0))
    }

    @Test
    fun parsesPlainRepoId() {
        assertEquals(
            "lmstudio-community/Qwen3.5-0.8B-GGUF",
            client.parseRepoId("lmstudio-community/Qwen3.5-0.8B-GGUF")
        )
    }

    @Test
    fun stripsSummarySuffixFromModelPageUrl() {
        assertEquals(
            "lmstudio-community/Qwen3.5-0.8B-GGUF",
            client.parseRepoId("https://www.modelscope.cn/models/lmstudio-community/Qwen3.5-0.8B-GGUF/summary")
        )
    }

    @Test
    fun stripsFilesSuffixFromModelPageUrl() {
        assertEquals(
            "lmstudio-community/Qwen3.5-0.8B-GGUF",
            client.parseRepoId("https://modelscope.cn/models/lmstudio-community/Qwen3.5-0.8B-GGUF/files")
        )
    }

    @Test
    fun stripsResolvePathFromDownloadUrl() {
        assertEquals(
            "lmstudio-community/Qwen3.5-0.8B-GGUF",
            client.parseRepoId("https://www.modelscope.cn/models/lmstudio-community/Qwen3.5-0.8B-GGUF/resolve/master/model.gguf")
        )
    }

    @Test
    fun stripsExtraSegmentsFromManualInput() {
        assertEquals(
            "lmstudio-community/Qwen3.5-0.8B-GGUF",
            client.parseRepoId("lmstudio-community/Qwen3.5-0.8B-GGUF/summary")
        )
    }

    @Test
    fun parsesHuggingFaceMirrorRepoUrls() {
        assertEquals(
            "qualcomm/Qwen3-8B",
            client.parseRepoId("https://hf-mirror.com/qualcomm/Qwen3-8B/tree/main")
        )
        assertEquals(
            "qualcomm/Qwen3-4B-Instruct-2507",
            client.parseRepoId("https://hf.co/qualcomm/Qwen3-4B-Instruct-2507/resolve/main/release_assets.json")
        )
    }

    @Test
    fun decodesEncodedRepoIdFromModelPageUrl() {
        assertEquals(
            "owner name/模型 GGUF",
            client.parseRepoId("https://modelscope.cn/models/owner%20name/%E6%A8%A1%E5%9E%8B%20GGUF/files")
        )
    }

    @Test
    fun includesDefaultRecommendedModels() {
        val recommendations = client.recommendedModels()

        assertEquals(138, recommendations.size)
        assertEquals(ModelScopeRecommendedGroup.LIGHT_CHAT, recommendations[0].group)
        val qwen35ExperimentalMnn = recommendations.first { it.id == "qwen35_08b_uncensored_mnn" }
        assertEquals(RecommendedChatRuntime.MNN, qwen35ExperimentalMnn.chatRuntime)
        assertEquals(ModelRepositoryProvider.HUGGING_FACE, qwen35ExperimentalMnn.provider)
        assertEquals(RecommendedModelStatus.EXPERIMENTAL, qwen35ExperimentalMnn.status)
        assertEquals("config.json", qwen35ExperimentalMnn.recommendedFileName)
        assertNotNull(qwen35ExperimentalMnn.mnnModelBundle)
        val gemmaE2bGpu = recommendations.first { it.id == "gemma4_e2b_litertlm_gpu" }
        assertEquals(RecommendedChatRuntime.LITERT_LM, gemmaE2bGpu.chatRuntime)
        assertEquals(RecommendedComputeBackend.GPU, gemmaE2bGpu.computeBackend)
        assertEquals("lyydfys/MCA-Gemma-4-E2B-GPU-MTP", gemmaE2bGpu.repoId)
        assertEquals(ModelRepositoryProvider.MODELSCOPE, gemmaE2bGpu.provider)
        assertEquals("5b68b79ac9744c1eed5a60270b3b443f484eaf39", gemmaE2bGpu.revision)
        assertTrue(gemmaE2bGpu.tags.contains("MTP"))
        assertEquals(RecommendedModelStatus.EXPERIMENTAL, gemmaE2bGpu.status)
        assertEquals("gemma-4-E2B-it-gpu.litertlm", gemmaE2bGpu.recommendedFileName)
        val gemmaE2bCpu = recommendations.first { it.id == "gemma4_e2b_litertlm_cpu" }
        assertTrue(gemmaE2bCpu.description.contains("不能识别图片"))
        assertTrue(gemmaE2bCpu.tags.contains("纯文本"))
        assertEquals(
            "https://www.modelscope.cn/models/lyydfys/MCA-Gemma-4-E2B-GPU-MTP/summary",
            gemmaE2bGpu.modelPageUrl
        )
        val gemmaE4bGpu = recommendations.first { it.id == "gemma4_e4b_litertlm_gpu" }
        assertEquals(RecommendedComputeBackend.GPU, gemmaE4bGpu.computeBackend)
        assertEquals("lyydfys/MCA-Gemma-4-E4B-GPU-MTP", gemmaE4bGpu.repoId)
        assertEquals(ModelRepositoryProvider.MODELSCOPE, gemmaE4bGpu.provider)
        assertEquals("525e50e0995a168c49178f965964945fba7db61d", gemmaE4bGpu.revision)
        assertTrue(gemmaE4bGpu.tags.contains("MTP"))
        assertEquals("gemma-4-E4B-it-gpu.litertlm", gemmaE4bGpu.recommendedFileName)
        assertFalse(gemmaE4bGpu.tags.contains("Abliterated"))
        val gemmaE2bNpu = recommendations.first { it.id == "gemma4_e2b_litertlm_npu" }
        assertEquals(RecommendedComputeBackend.NPU, gemmaE2bNpu.computeBackend)
        assertEquals(ModelRepositoryProvider.MODELSCOPE, gemmaE2bNpu.provider)
        assertEquals("gemma-4-E2B-it_Qualcomm_QCS8275.litertlm", gemmaE2bNpu.recommendedFileName)
        assertEquals(setOf("SM8750", "SM8750P"), gemmaE2bNpu.supportedChipsetCodes)
        assertTrue(gemmaE2bNpu.downloadable)
        val gemma12bNpu = recommendations.first { it.id == "gemma4_12b_litertlm_npu" }
        assertEquals(ModelRepositoryProvider.MODELSCOPE, gemma12bNpu.provider)
        assertEquals(RecommendedChatRuntime.LITERT_LM, gemma12bNpu.chatRuntime)
        assertEquals(RecommendedComputeBackend.NPU, gemma12bNpu.computeBackend)
        assertEquals("", gemma12bNpu.recommendedFileName)
        assertFalse(gemma12bNpu.downloadable)
        assertTrue(gemma12bNpu.downloadBlockReason.orEmpty().contains("没有可确认"))
        listOf("gemma4_12b_litertlm_cpu", "gemma4_12b_litertlm_npu")
            .forEach { id -> assertEquals("master", recommendations.first { it.id == id }.revision) }
        val gemma12bGpu = recommendations.first { it.id == "gemma4_12b_litertlm_gpu" }
        assertEquals(RecommendedComputeBackend.GPU, gemma12bGpu.computeBackend)
        assertEquals("lyydfys/MCA-Gemma-4-12B-GPU-MTP", gemma12bGpu.repoId)
        assertEquals(ModelRepositoryProvider.MODELSCOPE, gemma12bGpu.provider)
        assertEquals("7944e438807818be572fdff497fb23f29469d305", gemma12bGpu.revision)
        assertTrue(gemma12bGpu.tags.contains("MTP"))
        assertEquals("gemma-4-12B-it-gpu.litertlm", gemma12bGpu.recommendedFileName)
        val gemmaE4bNpu = recommendations.first { it.id == "gemma4_e4b_litertlm_npu" }
        assertEquals(RecommendedComputeBackend.NPU, gemmaE4bNpu.computeBackend)
        assertEquals("qualcomm/Gemma-4-E4B-it", gemmaE4bNpu.repoId)
        assertEquals("https://hf-mirror.com/qualcomm/Gemma-4-E4B-it", gemmaE4bNpu.modelPageUrl)
        assertEquals("", gemmaE4bNpu.recommendedFileName)
        assertFalse(gemmaE4bNpu.downloadable)
        assertTrue(gemmaE4bNpu.downloadBlockReason.orEmpty().contains("没有可确认"))
        val qairtVisionChat = recommendations.first { it.id == "qwen3_vl_4b_qairt_w4a16" }
        assertEquals(RecommendedChatRuntime.GENIEX_QAIRT, qairtVisionChat.chatRuntime)
        assertEquals(ModelRepositoryProvider.MODELSCOPE, qairtVisionChat.provider)
        assertEquals(ModelScopeRecommendedGroup.MAIN_CHAT, qairtVisionChat.group)
        assertEquals("Qualcomm-AI-Hub/Qwen3-VL-4B-Instruct", qairtVisionChat.repoId)
        assertEquals("f4bbf7528aaeb6bb021fb919ca4eee9c31fc0aa6", qairtVisionChat.revision)
        assertEquals(0, qairtVisionChat.priority)
        // The official ModelScope publisher repository pins the QAIRT 2.45
        // release, but the card still needs real-device acceptance after the
        // source/version change.
        assertEquals(RecommendedModelStatus.EXPERIMENTAL, qairtVisionChat.status)
        assertEquals(setOf("SM8750", "SM8750P", "SM8850", "SM8850P"), qairtVisionChat.supportedChipsetCodes)
        assertTrue(qairtVisionChat.tags.contains("QAIRT"))
        val qairtChat = recommendations.first { it.id == "qwen3_4b_2507_qairt_w4a16" }
        assertEquals(RecommendedChatRuntime.GENIEX_QAIRT, qairtChat.chatRuntime)
        assertEquals(ModelRepositoryProvider.MODELSCOPE, qairtChat.provider)
        assertEquals(ModelScopeRecommendedGroup.MAIN_CHAT, qairtChat.group)
        assertEquals("Qualcomm-AI-Hub/Qwen3-4B-Instruct-2507", qairtChat.repoId)
        assertEquals("4a7c5020fc3e279f4bf3bb79bded90c53ba22ad2", qairtChat.revision)
        assertTrue(qairtChat.tags.contains("QAIRT"))
        val qairtQualityChat = recommendations.first { it.id == "qwen3_8b_qairt_w4a16" }
        assertEquals(RecommendedChatRuntime.GENIEX_QAIRT, qairtQualityChat.chatRuntime)
        assertEquals(ModelRepositoryProvider.MODELSCOPE, qairtQualityChat.provider)
        assertEquals(ModelScopeRecommendedGroup.QUALITY_CHAT, qairtQualityChat.group)
        assertEquals("Qualcomm-AI-Hub/Qwen3-8B", qairtQualityChat.repoId)
        assertEquals("3c989c61694bd9e4bd7db917eed52155da715000", qairtQualityChat.revision)
        assertEquals(2, qairtQualityChat.priority)
        assertTrue(qairtQualityChat.tags.contains("QAIRT"))
        val qairtHighMemoryVisionChat = recommendations.first { it.id == "qwen25_vl_7b_qairt_w4a16" }
        assertEquals(RecommendedChatRuntime.GENIEX_QAIRT, qairtHighMemoryVisionChat.chatRuntime)
        assertEquals(ModelRepositoryProvider.MODELSCOPE, qairtHighMemoryVisionChat.provider)
        assertEquals("Qualcomm-AI-Hub/Qwen2.5-VL-7B-Instruct", qairtHighMemoryVisionChat.repoId)
        assertEquals("d8d3fad5d55e3b660e39b489512c8beb5cd348ec", qairtHighMemoryVisionChat.revision)
        assertEquals(3, qairtHighMemoryVisionChat.priority)
        assertEquals(RecommendedModelStatus.EXPERIMENTAL, qairtHighMemoryVisionChat.status)

        val qairtRecommendations = recommendations.filter { it.chatRuntime == RecommendedChatRuntime.GENIEX_QAIRT }
        assertEquals(
            listOf(
                "qwen3_vl_4b_qairt_w4a16",
                "qwen3_4b_2507_qairt_w4a16",
                "qwen3_06b_qairt_w4a16",
                "qwen3_8b_qairt_w4a16",
                "qwen25_vl_7b_qairt_w4a16"
            ),
            qairtRecommendations.sortedBy { it.priority }.map { it.id }
        )
        assertTrue(qairtRecommendations.all { it.provider == ModelRepositoryProvider.MODELSCOPE })
        assertTrue(qairtRecommendations.all { it.repoId.startsWith("Qualcomm-AI-Hub/") })
        assertTrue(qairtRecommendations.all {
            it.supportedChipsetCodes == setOf("SM8750", "SM8750P", "SM8850", "SM8850P")
        })
        assertFalse(qairtRecommendations.any { it.repoId.contains("Qwen3.5") })
        assertFalse(qairtRecommendations.any { it.repoId.contains("Gemma") })
        val qwen35FourB = recommendations.first { it.id == "qwen35_4b_uncensored_mnn" }
        assertEquals("darkmaniac7/Qwen3.5-4B-uncensored-MNN", qwen35FourB.repoId)
        assertEquals("config.json", qwen35FourB.recommendedFileName)
        assertEquals(RecommendedChatRuntime.MNN, qwen35FourB.chatRuntime)
        assertNotNull(qwen35FourB.mnnModelBundle)
        assertEquals(RecommendedChatRuntime.MNN, qwen35ExperimentalMnn.chatRuntime)
        val qwen35TwoB = recommendations.first { it.id == "qwen35_2b_q4" }
        assertEquals("MNN/Qwen3.5-2B-MNN", qwen35TwoB.repoId)
        assertEquals("config.json", qwen35TwoB.recommendedFileName)
        assertEquals(RecommendedChatRuntime.MNN, qwen35TwoB.chatRuntime)
        assertEquals(ModelScopeRecommendedGroup.LIGHT_CHAT, qwen35TwoB.group)
        assertEquals(1, qwen35TwoB.priority)
        assertEquals(6, qwen35TwoB.minRamGb)
        assertEquals(RecommendedModelStatus.EXPERIMENTAL, qwen35TwoB.status)
        assertNotNull(qwen35TwoB.mnnModelBundle)
        assertTrue(qwen35TwoB.mnnModelBundle!!.components.any { it.fileName == "visual.mnn" })
        assertTrue(qwen35TwoB.mnnModelBundle!!.components.any { it.fileName == "visual.mnn.weight" })
        assertEquals(
            RecommendedChatRuntime.MNN,
            recommendations.first { it.id == "qwen35_9b_uncensored_mnn" }.chatRuntime
        )
        assertEquals(RecommendedChatRuntime.MNN, recommendations.first { it.id == "gemma4_e2b_iq4" }.chatRuntime)
        assertEquals(RecommendedChatRuntime.MNN, recommendations.first { it.id == "gemma4_e4b_iq4" }.chatRuntime)
        val qwen36Mtp = recommendations.first { it.id == "qwen35_35b_a3b_iq2_xxs" }
        assertEquals(RecommendedChatRuntime.GGUF, qwen36Mtp.chatRuntime)
        assertTrue(qwen36Mtp.visibleInRecommendations)
        assertEquals(RecommendedModelDownloadPolicy.ALL_DEVICES, qwen36Mtp.downloadPolicy)
        assertEquals(RecommendedChatRuntime.GGUF, recommendations.first { it.id == "google_gemma4_26b_a4b_iq2_xxs" }.chatRuntime)
        assertEquals("MNN/gemma-4-E2B-it-MNN", recommendations.first { it.id == "gemma4_e2b_iq4" }.repoId)
        assertEquals("MNN/gemma-4-E4B-it-MNN", recommendations.first { it.id == "gemma4_e4b_iq4" }.repoId)
        assertEquals("mudler/Qwen3.6-35B-A3B-Claude-4.7-Opus-Reasoning-Distilled-APEX-MTP-GGUF", qwen36Mtp.repoId)
        assertEquals("cc768c55deb10d6d08727cf66b856e9950ef0720", qwen36Mtp.revision)
        assertEquals("bartowski/google_gemma-4-26B-A4B-it-GGUF", recommendations.first { it.id == "google_gemma4_26b_a4b_iq2_xxs" }.repoId)
        assertEquals(
            ModelRepositoryProvider.HUGGING_FACE,
            recommendations.first { it.id == "google_gemma4_26b_a4b_iq2_xxs" }.provider
        )
        assertEquals(RecommendedChatRuntime.GGUF, recommendations.first { it.id == "minicpm_v46_q4" }.chatRuntime)
        assertEquals(RecommendedChatRuntime.GGUF, recommendations.first { it.id == "bitcpm4_cann_1b_tq2" }.chatRuntime)
        assertEquals(RecommendedChatRuntime.GGUF, recommendations.first { it.id == "bitcpm4_cann_3b_tq2" }.chatRuntime)
        assertEquals(RecommendedChatRuntime.GGUF, recommendations.first { it.id == "bitcpm4_cann_8b_tq2" }.chatRuntime)
        assertEquals(RecommendedChatRuntime.GGUF, recommendations.first { it.id == "glm47_flash_tq1" }.chatRuntime)
        assertTrue(recommendations.any { it.group == ModelScopeRecommendedGroup.LOCAL_IMAGE && it.downloadable })
        assertEquals(
            setOf(
                "gemma4_e4b_litertlm_npu",
                "gemma4_12b_litertlm_npu"
            ),
            recommendations.filterNot { it.downloadable }.map { it.id }.toSet()
        )
        assertEquals("qwen-image-2512-Q2_K.gguf", recommendations.first { it.id == "qwen_image_2512_q2" }.recommendedFileName)
        assertEquals("unet.mnn", recommendations.first { it.id == "sd15_mnn_512_quality" }.recommendedFileName)
        assertEquals("sd_turbo.safetensors", recommendations.first { it.id == "sd_turbo_512_experimental" }.recommendedFileName)
        assertEquals("GLM-4.7-Flash-UD-TQ1_0.gguf", recommendations.first { it.id == "glm47_flash_tq1" }.recommendedFileName)
        assertEquals("google_gemma-4-26B-A4B-it-IQ2_XXS.gguf", recommendations.first { it.id == "google_gemma4_26b_a4b_iq2_xxs" }.recommendedFileName)
        assertFalse(
            recommendations.first { it.id == "google_gemma4_26b_a4b_iq2_xxs" }
                .visionModelBundle!!
                .downloadProjectorByDefault
        )
        assertNotNull(
            recommendations.first { it.id == "gemma4_e2b_iq4" }
                .mnnModelBundle!!
                .components
                .firstOrNull { it.role == MnnModelBundleComponentRole.TOKENIZER && it.fileName == "tokenizer.mtok" }
        )
        recommendations.filter { it.chatRuntime == RecommendedChatRuntime.MNN }.forEach { model ->
            val bundle = model.mnnModelBundle!!
            assertFalse("${model.id} must not track a floating MNN branch", model.revision.equals("master", ignoreCase = true))
            assertEquals(model.revision, bundle.revision)
            assertNotNull(
                bundle.requiredComponents
                    .firstOrNull { it.role == MnnModelBundleComponentRole.LLM_CONFIG && it.fileName == "llm_config.json" }
            )
        }
        assertTrue(
            recommendations.filter { it.kind != ModelScopeRecommendedKind.IMAGE }.all {
                it.provider in setOf(ModelRepositoryProvider.MODELSCOPE, ModelRepositoryProvider.HUGGING_FACE)
            }
        )
        assertTrue(recommendations.any { it.provider == ModelRepositoryProvider.HUGGING_FACE && it.imageEngineBundle?.accelerator == ImageEngineAccelerator.QNN_HTP })
        assertEquals(ModelScopeRecommendedKind.IMAGE, recommendations.last().kind)
        assertTrue(recommendations.any { it.repoId == "Qualcomm-AI-Hub/Qwen2.5-VL-7B-Instruct" })
        val visionRecommendation = recommendations.first { it.id == "qwen35_2b_abliterated_gguf" }
        assertEquals(ModelScopeRecommendedKind.CHAT, visionRecommendation.kind)
        assertEquals(ModelScopeRecommendedGroup.LIGHT_CHAT, visionRecommendation.group)
        assertNotNull(visionRecommendation.visionModelBundle)
        assertEquals(2, visionRecommendation.visionModelBundle!!.requiredComponents.size)
        assertEquals(VisionModelBundleRuntime.GGUF_MMPROJ, visionRecommendation.visionModelBundle!!.runtime)
        assertEquals(VisionModelAccelerator.CPU, visionRecommendation.visionModelBundle!!.accelerator)
        assertEquals(ImageEngineMinDeviceTier.ANY, visionRecommendation.visionModelBundle!!.minDeviceTier)
        assertTrue(visionRecommendation.visionModelBundle!!.requiresSmokeTest)
        assertEquals(448, visionRecommendation.visionModelBundle!!.smokeSpec.imageWidth)
        assertEquals(448, visionRecommendation.visionModelBundle!!.smokeSpec.imageHeight)
        assertEquals("GGUF + mmproj · CPU", visionRecommendation.visionModelBundle!!.runtimeSummary)
        assertNotNull(
            visionRecommendation.visionModelBundle
                .components
                .firstOrNull {
                    it.role == VisionModelBundleComponentRole.MAIN_MODEL &&
                        it.fileName == "Huihui-Qwen3.5-2B-abliterated.Q4_K_M.gguf"
                }
        )
        assertNotNull(
            visionRecommendation.visionModelBundle
                .components
                .firstOrNull {
                    it.role == VisionModelBundleComponentRole.PROJECTOR &&
                        it.fileName == "Huihui-Qwen3.5-2B-abliterated.mmproj-f16.gguf"
                }
        )
        assertTrue(recommendations.none { it.id == "fastvlm_05b_sm8750_litert_qnn" })
        assertTrue(recommendations.none { it.kind == ModelScopeRecommendedKind.VISION })
        val imageRecommendations = recommendations.filter { it.kind == ModelScopeRecommendedKind.IMAGE }
        val executableImageRecommendations = imageRecommendations.filter { it.imageEngineBundle != null }
        assertTrue(imageRecommendations.all { it.visibleInRecommendations })
        assertTrue(executableImageRecommendations.all { it.downloadable })
        assertTrue(executableImageRecommendations.none { it.status == RecommendedModelStatus.PENDING_INTEGRATION })
        assertTrue(executableImageRecommendations.none { "待接入" in it.description })
        assertTrue(executableImageRecommendations.all { it.imageEngineBundle!!.requiredComponents.isNotEmpty() })
        assertTrue(executableImageRecommendations.all { it.localImageEngineTier != null })
        assertTrue(executableImageRecommendations.all { it.imageEngineBundle!!.requiresSmokeTest })
        assertTrue(executableImageRecommendations.all { it.imageEngineBundle!!.smokeSpec.width >= 384 })
        assertTrue(executableImageRecommendations.all { it.imageEngineBundle!!.smokeSpec.height >= 384 })
        assertTrue(executableImageRecommendations.all { it.imageEngineBundle!!.smokeSpec.steps >= 1 })
        assertTrue(executableImageRecommendations.all { it.imageEngineBundle!!.accelerator in ImageEngineAccelerator.entries })
        assertTrue(executableImageRecommendations.all { it.imageEngineBundle!!.runtime in ImageEngineBundleRuntime.entries })
        val plannedMediaTekImage = imageRecommendations.single { it.id == "mediatek_anima_npu_np9" }
        assertEquals(RecommendedModelStatus.EXPERIMENTAL, plannedMediaTekImage.status)
        assertTrue(plannedMediaTekImage.downloadable)
        assertFalse(plannedMediaTekImage.manualImportRequired)
        assertNull(plannedMediaTekImage.imageEngineBundle)
        assertEquals("lyydfys/anima-npug-dla-mt6993-nc", plannedMediaTekImage.repoId)
        val remoteBundle = requireNotNull(plannedMediaTekImage.remoteImageBundle)
        assertEquals(setOf("fixed", "dynamic"), remoteBundle.variants.map { it.id }.toSet())
        assertEquals("dynamic", remoteBundle.defaultVariantId)
        val cyberRealisticQnn = recommendations.first { it.id == "cyberrealistic_sd15_qnn228" }
        assertEquals(ModelRepositoryProvider.MODELSCOPE, cyberRealisticQnn.provider)
        assertEquals("CyberRealistic_qnn2.28_8gen2.zip", cyberRealisticQnn.recommendedFileName)
        assertEquals(LocalImageEngineTier.QUICK, cyberRealisticQnn.localImageEngineTier)
        assertEquals(ImageEngineBundleRuntime.QNN_HTP, cyberRealisticQnn.imageEngineBundle!!.runtime)
        assertEquals(ImageEngineAccelerator.QNN_HTP, cyberRealisticQnn.imageEngineBundle!!.accelerator)
        assertEquals("骁龙 NPU", ImageEngineBundleRuntime.QNN_HTP.label)
        assertEquals("骁龙 NPU", ImageEngineAccelerator.QNN_HTP.label)
        assertEquals(ImageEngineMinDeviceTier.SNAPDRAGON_8_GEN2, cyberRealisticQnn.imageEngineBundle!!.minDeviceTier)
        assertTrue(cyberRealisticQnn.imageEngineBundle!!.requiresQnnRuntime)
        val qnn228Sd15Profiles = listOf(
            "cyberrealistic_sd15_qnn228",
            "realisticvisionhyper_sd15_qnn228",
            "dreamshaper_sd15_qnn228",
            "meinamix_sd15_qnn228"
        ).associateWith { id ->
            requireNotNull(recommendations.first { it.id == id }.imageEngineBundle?.executionProfile)
        }
        val expectedQnn228Sd15ProfileRevisions = mapOf(
            "cyberrealistic_sd15_qnn228" to 5,
            "realisticvisionhyper_sd15_qnn228" to 6,
            "dreamshaper_sd15_qnn228" to 7,
            "meinamix_sd15_qnn228" to 5
        )
        qnn228Sd15Profiles.forEach { (id, profile) ->
            assertEquals(
                "$id execution-profile revision drifted",
                expectedQnn228Sd15ProfileRevisions.getValue(id),
                profile.profileRevision
            )
            assertEquals("clip_v2.mnn", profile.graph.textEncoder)
            assertEquals(ImageEngineWorkerStrategy.SHARED_UNET_VAE, profile.graph.workerStrategy)
            assertTrue(profile.tokenizer.supportsTextualInversion)
            assertTrue(profile.capabilities.supportsTextualInversion)
            assertTrue(profile.capabilities.supportsLivePreview)
            assertFalse(profile.capabilities.supportsVaeTiling)
            assertTrue(profile.capabilities.supportsUltraFix)
            assertEquals(512, profile.capabilities.ultraFixMinWidth)
            assertEquals(2_048, profile.capabilities.ultraFixMaxWidth)
            assertEquals(64, profile.capabilities.ultraFixWidthMultiple)
            assertEquals(512, profile.capabilities.ultraFixRequiredTileSize)
            assertNull(profile.graph.schedulerSidecar)
            assertNull(profile.graph.tokenizerSidecar)
            assertEquals(
                listOf("tokenizer.json", "token_emb.bin", "pos_emb.bin"),
                profile.graph.configSidecars
            )
        }
        val sharedGen5Profiles = listOf(
            "qualcomm_sd15_gen5_qnn",
            "qualcomm_sd21_gen5_qnn",
            "qualcomm_controlnet_canny_gen5_qnn"
        ).map { id ->
            requireNotNull(recommendations.first { it.id == id }.imageEngineBundle?.executionProfile)
        }
        sharedGen5Profiles.forEach { profile ->
            assertEquals(3, profile.profileRevision)
            assertEquals(ImageEngineWorkerStrategy.SHARED_TEXT_UNET_VAE, profile.graph.workerStrategy)
            assertFalse(profile.tokenizer.supportsTextualInversion)
            assertFalse(profile.capabilities.supportsTextualInversion)
            assertTrue(profile.capabilities.supportsLivePreview)
            assertFalse(profile.capabilities.supportsUltraFix)
        }
        listOf(
            "sdxl_base_qnn228",
            "realismsdxl_dmd2_alt_qnn228",
            "animagine_xl_v4_qnn228",
            "cyberrealisticxl_qnn228"
        ).forEach { id ->
            val profile = requireNotNull(
                recommendations.first { it.id == id }.imageEngineBundle?.executionProfile
            )
            assertEquals(7, profile.profileRevision)
            assertEquals(ImageEngineWorkerStrategy.SPLIT_UNET_VAE, profile.graph.workerStrategy)
            assertTrue(profile.tokenizer.supportsTextualInversion)
            assertTrue(profile.capabilities.supportsTextualInversion)
            assertFalse(profile.capabilities.supportsLivePreview)
            assertTrue(profile.capabilities.supportsUltraFix)
            assertEquals(1_024, profile.capabilities.ultraFixRequiredTileSize)
        }
        listOf(
            "cyberrealistic_sd15_qnn228",
            "realisticvisionhyper_sd15_qnn228"
        ).forEach { id ->
            val conditioning = qnn228Sd15Profiles.getValue(id).conditioning
            assertEquals(ImageEngineEmbeddingDataType.FP16, conditioning.diskDataType)
            assertEquals(ImageEngineEmbeddingConversionStrategy.NONE, conditioning.conversionStrategy)
        }
        listOf(
            "dreamshaper_sd15_qnn228",
            "meinamix_sd15_qnn228"
        ).forEach { id ->
            val conditioning = qnn228Sd15Profiles.getValue(id).conditioning
            assertEquals(ImageEngineEmbeddingDataType.FP32, conditioning.diskDataType)
            assertEquals(
                ImageEngineEmbeddingConversionStrategy.FP32_TO_FP16_STREAMING,
                conditioning.conversionStrategy
            )
        }
        listOf(
            "realisticvisionhyper_sd15_qnn228",
            "dreamshaper_sd15_qnn228"
        ).forEach { id ->
            val profile = recommendations.first { it.id == id }.imageEngineBundle!!.requiredRuntimeProfile
            assertNotNull(profile)
            assertEquals("2.28", profile!!.qnnSdk)
            assertEquals(68, profile.htpArch)
            assertFalse(profile.completeBundleRuntime)
        }
        val cyberProfile = cyberRealisticQnn.imageEngineBundle!!.requiredRuntimeProfile
        assertNotNull(cyberProfile)
        assertEquals("2.28", cyberProfile!!.qnnSdk)
        assertEquals(73, cyberProfile.htpArch)
        assertFalse(cyberProfile.completeBundleRuntime)
        val meinaProfile = recommendations.first { it.id == "meinamix_sd15_qnn228" }
            .imageEngineBundle!!
            .requiredRuntimeProfile
        assertNotNull(meinaProfile)
        assertEquals("2.28", meinaProfile!!.qnnSdk)
        assertEquals(73, meinaProfile.htpArch)
        assertFalse(meinaProfile.completeBundleRuntime)
        assertEquals(3, cyberRealisticQnn.imageEngineBundle!!.qnnSmokeSpecs.size)
        assertEquals("unet.bin", cyberRealisticQnn.imageEngineBundle!!.qnnSmokeSpecs.first().contextBinary)
        val cyberEncoder = cyberRealisticQnn.imageEngineBundle!!.qnnSmokeSpecs.single {
            it.contextBinary == "vae_encoder.bin"
        }
        assertEquals(41_438_176L, cyberEncoder.expectedContextSizeBytes)
        assertEquals(
            "18e3c15d0a5ee3a66a5831ee7201e3bbb90ce5aedc71a396db3042ff0871de97",
            cyberEncoder.expectedContextSha256
        )
        assertEquals(listOf(1, 3, 512, 512), cyberEncoder.inputs.single().shape)
        assertEquals(setOf("mean", "std"), cyberEncoder.outputs.map { it.name }.toSet())
        assertNotNull(
            cyberRealisticQnn.imageEngineBundle!!
                .components
                .firstOrNull { it.role == ImageEngineBundleComponentRole.DIFFUSION && it.fileName.endsWith(".zip") }
        )
        assertEquals(
            ImageEngineBundleRuntime.QNN_HTP,
            recommendations.first { it.id == "realisticvisionhyper_sd15_qnn228" }.imageEngineBundle!!.runtime
        )
        assertEquals(
            ImageEngineMinDeviceTier.SNAPDRAGON_8_GEN3,
            recommendations.first { it.id == "cyberrealisticxl_qnn228" }.imageEngineBundle!!.minDeviceTier
        )
        val cyberRealisticXlQnn = recommendations.first { it.id == "cyberrealisticxl_qnn228" }
        assertEquals(RecommendedModelStatus.EXPERIMENTAL, cyberRealisticXlQnn.status)
        assertTrue(cyberRealisticXlQnn.downloadable)
        assertNull(cyberRealisticXlQnn.downloadBlockReason)
        assertTrue(cyberRealisticXlQnn.description.contains("1024×1024"))
        assertEquals(3, cyberRealisticXlQnn.imageEngineBundle!!.qnnSmokeSpecs.size)
        assertEquals("unet.bin", cyberRealisticXlQnn.imageEngineBundle!!.qnnSmokeSpecs.first().contextBinary)
        assertEquals(5, cyberRealisticXlQnn.imageEngineBundle!!.qnnSmokeSpecs.first().inputs.size)
        assertNotNull(
            cyberRealisticXlQnn.imageEngineBundle!!
                .qnnSmokeSpecs
                .first()
                .inputs
                .firstOrNull { it.name == "time_ids" && it.shape == listOf(1, 6) }
        )
        assertEquals(
            ImageEngineBundleRuntime.MNN_DIFFUSION,
            recommendations.first { it.id == "sd15_mnn_512_quality" }.imageEngineBundle!!.runtime
        )
        assertEquals(
            ImageEngineAccelerator.CPU,
            recommendations.first { it.id == "sd15_mnn_512_quality" }.imageEngineBundle!!.accelerator
        )
        assertEquals(
            ImageEngineBundleRuntime.STABLE_DIFFUSION_CPP,
            recommendations.first { it.id == "flux2_klein_4b_q4" }.imageEngineBundle!!.runtime
        )
        val sdTurbo = recommendations.single { it.id == "sd_turbo_512_experimental" }
        val sdTurboBundle = requireNotNull(sdTurbo.imageEngineBundle)
        assertEquals("Stable Diffusion Turbo · 512×512", sdTurbo.title)
        assertEquals(RecommendedModelStatus.EXPERIMENTAL, sdTurbo.status)
        assertTrue(sdTurbo.downloadable)
        assertNull(sdTurbo.downloadBlockReason)
        assertEquals(ModelRepositoryProvider.MODELSCOPE, sdTurbo.provider)
        assertEquals(ImageEngineBundleRuntime.STABLE_DIFFUSION_CPP, sdTurboBundle.runtime)
        assertEquals(ImageEngineAccelerator.CPU, sdTurboBundle.accelerator)
        assertEquals(ImageEngineMinDeviceTier.ANY, sdTurboBundle.minDeviceTier)
        assertEquals("SD_TURBO", sdTurboBundle.modelFamily)
        assertEquals(512, sdTurboBundle.smokeSpec.width)
        assertEquals(512, sdTurboBundle.smokeSpec.height)
        assertEquals(4, sdTurboBundle.smokeSpec.steps)
        val sdTurboProfile = requireNotNull(sdTurboBundle.executionProfile)
        assertEquals(2, sdTurboProfile.profileRevision)
        assertTrue(sdTurboProfile.tokenizer.supportsTextualInversion)
        assertTrue(sdTurboProfile.capabilities.supportsTextualInversion)
        assertTrue(sdTurboProfile.capabilities.supportsUltraFix)
        assertEquals(128, sdTurboProfile.capabilities.ultraFixMinWidth)
        assertEquals(8_192, sdTurboProfile.capabilities.ultraFixMaxWidth)
        assertEquals(64, sdTurboProfile.capabilities.ultraFixWidthMultiple)
        assertTrue(sdTurbo.description.contains("4 步"))
        assertTrue(sdTurbo.description.contains("CFG 1.0"))
        assertEquals(1, sdTurboBundle.requiredComponents.size)
        val sdTurboCheckpoint = sdTurboBundle.requiredComponents.single()
        assertEquals(ImageEngineBundleComponentRole.DIFFUSION, sdTurboCheckpoint.role)
        assertEquals("AI-ModelScope/sd-turbo", sdTurboCheckpoint.repoId)
        assertEquals("dc8a205ed5961a45a1b99c2913a194e616bd284b", sdTurbo.revision)
        assertEquals(sdTurbo.revision, sdTurboCheckpoint.revision)
        assertEquals("sd_turbo.safetensors", sdTurboCheckpoint.fileName)
        assertEquals("sd_turbo.safetensors", sdTurboCheckpoint.relativePath)
        assertEquals(5_214_561_328L, sdTurboCheckpoint.expectedSizeBytes)
        assertEquals("3f067a1b943cf162f2b8f8588f6cf5824bd5b4c7d1d88d87164b9ca123616549", sdTurboCheckpoint.sha256)
        assertFalse(recommendations.any { it.id.contains("sd_turbo_384", ignoreCase = true) })
        assertEquals(LocalImageEngineTier.HEAVY_EXPERIMENTAL, recommendations.first { it.id == "sd15_mnn_512_quality" }.localImageEngineTier)
        assertEquals("Stable Diffusion 1.5 · MNN 512×512", recommendations.first { it.id == "sd15_mnn_512_quality" }.title)
        assertEquals(RecommendedModelStatus.EXPERIMENTAL, recommendations.first { it.id == "sd15_mnn_512_quality" }.status)
        assertTrue(recommendations.first { it.id == "sd15_mnn_512_quality" }.downloadable)
        assertEquals(20, recommendations.first { it.id == "sd15_mnn_512_quality" }.imageEngineBundle!!.smokeSpec.steps)
        assertTrue(recommendations.first { it.id == "sd15_mnn_512_quality" }.description.contains("CPU/OpenCL GPU"))
        assertTrue(recommendations.first { it.id == "sd15_mnn_512_quality" }.description.contains("不支持图生图和局部重绘"))
        assertNull(recommendations.first { it.id == "sd15_mnn_512_quality" }.downloadBlockReason)
        assertEquals(LocalImageEngineTier.COMPACT_QUALITY, recommendations.first { it.id == "flux2_klein_4b_q4" }.localImageEngineTier)
        assertEquals(LocalImageEngineTier.LARGE_QUALITY, recommendations.first { it.id == "z_image_turbo_q4" }.localImageEngineTier)
        assertEquals(LocalImageEngineTier.HEAVY_EXPERIMENTAL, recommendations.first { it.id == "qwen_image_2512_q2" }.localImageEngineTier)
        assertEquals(LocalImageEngineTier.HEAVY_EXPERIMENTAL, recommendations.first { it.id == "longcat_image_q4" }.localImageEngineTier)
        listOf("qwen_image_2512_q2", "longcat_image_q4").forEach { id ->
            val roles = requireNotNull(recommendations.first { it.id == id }.imageEngineBundle)
                .requiredComponents.map { it.role }.toSet()
            assertTrue(roles.containsAll(setOf(
                ImageEngineBundleComponentRole.DIFFUSION,
                ImageEngineBundleComponentRole.VAE,
                ImageEngineBundleComponentRole.TEXT_ENCODER
            )))
        }
        assertNotNull(
            recommendations.first { it.id == "sd15_mnn_512_quality" }
                .imageEngineBundle!!
                .components
                .firstOrNull { it.role == ImageEngineBundleComponentRole.DIFFUSION && it.fileName == "unet.mnn" }
        )
        assertNotNull(
            recommendations.first { it.id == "sd15_mnn_512_quality" }
                .imageEngineBundle!!
                .components
                .firstOrNull { it.role == ImageEngineBundleComponentRole.TOKENIZER && it.fileName == "vocab.json" }
        )
        assertNotNull(
            recommendations.first { it.id == "flux2_klein_4b_q4" }
                .imageEngineBundle!!
                .components
                .firstOrNull { it.role == ImageEngineBundleComponentRole.TEXT_ENCODER && it.fileName == "Qwen3-4B-Q4_K_M.gguf" }
        )
        assertNotNull(
            recommendations.first { it.id == "qwen_image_2512_q2" }
                .imageEngineBundle!!
                .components
                .firstOrNull { it.role == ImageEngineBundleComponentRole.VAE && it.fileName.endsWith("qwen_image_vae.safetensors") }
        )
    }

    @Test
    fun gemma12bLiteRtRecommendationsQueryTheModelScopeMasterRevision() {
        val requestedUrls = mutableListOf<String>()
        val body = """
            {"Code":200,"Data":{"Files":[
              {"Path":"gemma-4-12B-it.litertlm","Size":6547589312,
               "Sha256":"74fc29a10c20eb5b3ced6c389471a7994a0ffd657255b2a1c764262fb9054aef"}
            ]}}
        """.trimIndent()
        val networkClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                requestedUrls += request.url.toString()
                // The catalog card now declares a mirror, so its tree is probed first. This
                // fixture has no mirror, and a 404 miss must keep the provider resolution.
                val status = if (request.url.toString().contains(
                        "/api/models/lyydfys/mca-gemma4_12b_litertlm_cpu/tree/"
                    )
                ) 404 else 200
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(status)
                    .message(if (status == 200) "OK" else "Not Found")
                    .body(
                        (if (status == 200) body else "")
                            .toResponseBody("application/json".toMediaType())
                    )
                    .build()
            }
            .build()
        val resolvingClient = ModelScopeClient(
            client = networkClient,
            endpoints = listOf("https://modelscope.test")
        )
        val recommendation = resolvingClient.recommendedModels()
            .single { it.id == "gemma4_12b_litertlm_cpu" }

        val files = resolvingClient.listRecommendedFiles(recommendation)

        assertEquals(1, files.size)
        assertEquals("gemma-4-12B-it.litertlm", files.single().name)
        assertEquals(6_547_589_312L, files.single().sizeBytes)
        assertEquals(
            "74fc29a10c20eb5b3ced6c389471a7994a0ffd657255b2a1c764262fb9054aef",
            files.single().sha256
        )
        // The mirror is probed through both Hugging Face front doors (both 404) and the provider
        // listing is still the recorded resolution.
        val mirrorProbes = requestedUrls.filter { "lyydfys/mca-gemma4_12b_litertlm_cpu/tree/" in it }
        assertEquals(2, mirrorProbes.size)
        assertTrue(mirrorProbes.all { "hf-mirror.com" in it || "huggingface.co" in it })
        val providerListings = requestedUrls.filter { it.startsWith("https://modelscope.test/") }
        assertEquals(1, providerListings.size)
        assertTrue(providerListings.single().contains("Revision=master"))
        assertEquals(3, requestedUrls.size)
        assertTrue(files.single().downloadUrl.startsWith("https://modelscope.test/"))
    }

    @Test
    fun internalImageAcceptanceStateStaysSeparateFromDownloadAccessAndDescriptions() {
        val recommendations = client.userFacingRecommendedModels().associateBy { it.id }
        val evidenceLimitedIds = setOf(
            "cyberrealisticxl_qnn228",
            "qualcomm_sd15_gen5_qnn",
            "qualcomm_sd21_gen5_qnn",
            "qualcomm_controlnet_canny_gen5_qnn",
            "sd_turbo_512_experimental",
            "mnn_sana_edit_v2"
        )

        evidenceLimitedIds.forEach { id ->
            val model = requireNotNull(recommendations[id])
            assertEquals("$id must not claim verified status", RecommendedModelStatus.EXPERIMENTAL, model.status)
            assertTrue("$id remains visible", model.visibleInRecommendations)
            assertTrue("$id remains downloadable", model.downloadable)
            assertNull("$id has no download block reason", model.downloadBlockReason)
            assertTrue(
                "$id remains downloadable without device-profile admission",
                model.downloadEligibilityFor("", deviceIsSnapdragon = false).canDownload
            )
        }

        evidenceLimitedIds.forEach { id ->
            val description = requireNotNull(recommendations[id]).description
            assertTrue(description.isNotBlank())
            listOf("实验", "验收", "验证", "工程状态", "native", "smoke", "生产").forEach { marker ->
                assertFalse("$id exposes internal state: $marker", description.contains(marker))
            }
        }
    }

    @Test
    fun recommendedMeinaMixAndFlux2PackagesPinSourceIntegrity() {
        val recommendations = client.recommendedModels()

        val meinaMix = recommendations.single { it.id == "meinamix_sd15_qnn228" }
        val meinaArchive = requireNotNull(meinaMix.imageEngineBundle)
            .requiredComponents
            .single { it.role == ImageEngineBundleComponentRole.DIFFUSION }
        assertEquals("9e9b40eda42a74f9d99735c149ad4a74cdf5fe32", meinaMix.revision)
        assertEquals(meinaMix.revision, meinaArchive.revision)
        assertEquals(1_031_765_133L, meinaArchive.expectedSizeBytes)
        assertEquals(
            "90463ac0db6eb7424bb6c7a048c811bde2996b2321eaf58b64d02d626c333098",
            meinaArchive.sha256
        )

        val fluxComponents = requireNotNull(
            recommendations.single { it.id == "flux2_klein_4b_q4" }.imageEngineBundle
        ).requiredComponents.associateBy { it.role }
        val expectedFluxComponents = mapOf(
            ImageEngineBundleComponentRole.DIFFUSION to Pair(
                2_460_378_560L,
                "d1023499ef3f2f82ff7c50e6778495195c1b6cc34835741778868428111f9ff4"
            ),
            ImageEngineBundleComponentRole.VAE to Pair(
                336_211_292L,
                "868fe7b343cc8f3a19dbcfcafbc3d5f888802be3f89bd81b65b3621a066ce8f3"
            ),
            ImageEngineBundleComponentRole.TEXT_ENCODER to Pair(
                2_497_281_312L,
                "f6f851777709861056efcdad3af01da38b31223a3ba26e61a4f8bf3a2195813a"
            )
        )
        assertEquals(expectedFluxComponents.keys, fluxComponents.keys)
        expectedFluxComponents.forEach { (role, expected) ->
            assertEquals(expected.first, fluxComponents.getValue(role).expectedSizeBytes)
            assertEquals(expected.second, fluxComponents.getValue(role).sha256)
        }
    }

    @Test
    fun advertisedChatCapabilitiesExposeVerifiedAndExperimentalStates() {
        val userFacingChat = client.userFacingRecommendedModels()
            .filter { it.kind == ModelScopeRecommendedKind.CHAT }

        assertEquals(79, userFacingChat.size)
        val cpuChat = userFacingChat.filter {
            it.computeBackend != RecommendedComputeBackend.NPU &&
                it.chatRuntime != RecommendedChatRuntime.GENIEX_QAIRT
        }
        val npuChat = userFacingChat.filter {
            it.computeBackend == RecommendedComputeBackend.NPU ||
                it.chatRuntime == RecommendedChatRuntime.GENIEX_QAIRT
        }
        assertEquals(59, cpuChat.size)
        assertEquals(20, npuChat.size)
        assertTrue(cpuChat.all { it.status == RecommendedModelStatus.EXPERIMENTAL })
        assertEquals(setOf(RecommendedModelStatus.EXPERIMENTAL), npuChat.map { it.status }.toSet())
        assertTrue(userFacingChat.all { it.downloadable })
        assertTrue(userFacingChat.none { it.status == RecommendedModelStatus.NOT_RECOMMENDED })
        assertTrue(userFacingChat.none { it.status == RecommendedModelStatus.PENDING_INTEGRATION })
        assertTrue(
            userFacingChat.all { model ->
                val matchingChipset = model.supportedChipsetCodes.firstOrNull().orEmpty()
                model.downloadable && model.downloadEligibilityFor(matchingChipset).canDownload
            }
        )
    }

    @Test
    fun chipsetPoliciesRemainAdvisoryAndNeverBlockUserDownload() {
        val npuModels = client.userFacingRecommendedModels().filter { model ->
            model.supportedChipsetCodes.isNotEmpty() ||
                model.downloadPolicy == RecommendedModelDownloadPolicy.ANY_SNAPDRAGON
        }

        assertTrue(npuModels.isNotEmpty())
        npuModels.filter { it.downloadable }.forEach { model ->
            listOf("SM8550", "SM8750", "SM8850", "MT6989", "").forEach { chipset ->
                val eligibility = model.downloadEligibilityFor(
                    deviceChipsetCode = chipset,
                    deviceIsSnapdragon = chipset.startsWith("SM")
                )
                assertTrue("${model.id} must stay downloadable on '$chipset'", eligibility.canDownload)
                assertNull(eligibility.blockedReason)
            }
        }
        npuModels.filterNot { it.downloadable }.forEach { model ->
            assertTrue(model.id in setOf("gemma4_e4b_litertlm_npu", "gemma4_12b_litertlm_npu"))
            assertTrue(model.downloadBlockReason.orEmpty().contains("没有可确认"))
        }
    }

    @Test
    fun everyImageRecommendationPinsTheEffectiveExecutionContract() {
        val models = client.recommendedModels()
            .filter { it.kind == ModelScopeRecommendedKind.IMAGE && it.imageEngineBundle != null }
        val expected = expectedImageProfiles()

        assertEquals(expected.keys, models.map { it.id }.toSet())
        models.forEach { model ->
            val bundle = requireNotNull(model.imageEngineBundle)
            val profile = requireNotNull(bundle.executionProfile)
            val contract = expected.getValue(model.id)

            assertEquals(model.id, bundle.recommendationId)
            assertEquals(contract.profileId, profile.profileId)
            assertEquals(contract.family, profile.family)
            assertEquals(contract.variant, profile.variant)
            assertEquals(contract.task, profile.task)
            assertEquals(contract.task, bundle.task)
            assertEquals(contract.scheduler, profile.scheduler.algorithm)
            assertEquals(contract.steps, profile.scheduler.defaultSteps)
            assertEquals(contract.steps, profile.defaults.steps)
            assertEquals(contract.cfgScale, profile.defaults.cfgScale, 0.0)
            assertEquals(contract.useCfg, profile.defaults.useCfg)
            assertEquals(contract.width, profile.defaults.width)
            assertEquals(contract.height, profile.defaults.height)
            assertEquals(contract.tokenizer, profile.tokenizer.backend)
            assertEquals(contract.tokenizerMaxLength, profile.tokenizer.maxLength)
            assertEquals(contract.clip1PadRule, profile.tokenizer.clip1PadRule)
            assertEquals(contract.clip2PadRule, profile.tokenizer.clip2PadRule)
            assertEquals(contract.vaeScalingLocation, profile.vae.scalingLocation)
            assertEquals(contract.vaeScalingFactor, profile.vae.scalingFactor, 0.0)
            assertEquals(profile.family.name, bundle.modelFamily)
            assertEquals(profile.defaults.width, bundle.smokeSpec.width)
            assertEquals(profile.defaults.height, bundle.smokeSpec.height)
            assertEquals(profile.defaults.steps, bundle.smokeSpec.steps)
            assertNull("${model.id} must not invent a catalog prompt", profile.defaults.defaultPrompt)
            assertEquals(
                "${model.id} must pin its catalog negative-prompt behavior",
                expectedNegativePrompt(model.id),
                profile.defaults.defaultNegativePrompt
            )
            val conditionalOnly = model.id in conditionalOnlyImageIds
            assertEquals(
                "${model.id} negative-prompt capability drifted",
                !conditionalOnly,
                profile.capabilities.supportsNegativePrompt
            )
            assertEquals(
                "${model.id} negative token branch drifted",
                !conditionalOnly,
                profile.tokenizer.separateNegativePrompt
            )
            assertTrue(profile.scheduler.algorithm in profile.capabilities.supportedSchedulers)
            if (model.visibleInRecommendations && model.downloadable) {
                listOf("", "UNKNOWN", "MT6989").forEach { chipset ->
                    val access = model.downloadEligibilityFor(chipset, deviceIsSnapdragon = false)
                    assertTrue("${model.id} must stay open on unknown device '$chipset'", access.canDownload)
                    assertNull(access.blockedReason)
                }
            }
        }

        val hyper = models.single { it.id == "realisticvisionhyper_sd15_qnn228" }
            .imageEngineBundle!!
            .executionProfile!!
        assertEquals(8, hyper.defaults.steps)
        assertEquals(2.0, hyper.defaults.cfgScale, 0.0)

        listOf(
            "sdxl_base_qnn228",
            "realismsdxl_dmd2_alt_qnn228",
            "animagine_xl_v4_qnn228",
            "cyberrealisticxl_qnn228"
        ).forEach { id ->
            val bundle = models.single { it.id == id }.imageEngineBundle!!
            val scheduler = bundle.executionProfile!!.scheduler
            assertEquals(ImageEngineSchedulerAlgorithm.DPMPP_2M, scheduler.algorithm)
            assertEquals(2, scheduler.order)
            assertEquals(7, bundle.executionProfile!!.profileRevision)
            assertEquals(
                setOf(
                    ImageEngineSchedulerAlgorithm.DPMPP_2M,
                    ImageEngineSchedulerAlgorithm.DPMPP_2M_SDE,
                    ImageEngineSchedulerAlgorithm.EULER
                ),
                bundle.executionProfile!!.capabilities.supportedSchedulers
            )
            assertFalse(
                ImageEngineSchedulerAlgorithm.LCM in
                    bundle.executionProfile!!.capabilities.supportedSchedulers
            )
            assertNull(bundle.executionProfile!!.graph.htpArch)
            assertEquals("2.28", bundle.requiredRuntimeProfile?.qnnSdk)
            assertEquals(75, bundle.requiredRuntimeProfile?.htpArch)
            // Only the mirrored 8gen3 archive bundles a full multi-arch runtime;
            // the other SDXL archives remain on the APK/OEM runtime path.
            assertEquals(
                id == "realismsdxl_dmd2_alt_qnn228",
                requireNotNull(bundle.requiredRuntimeProfile).completeBundleRuntime
            )
        }

        conditionalOnlyImageIds.forEach { id ->
            val profile = models.single { it.id == id }.imageEngineBundle!!.executionProfile!!
            val defaults = profile.defaults
            assertEquals(1.0, defaults.cfgScale, 0.0)
            assertFalse(defaults.useCfg)
            assertFalse(profile.capabilities.supportsNegativePrompt)
            assertFalse(profile.tokenizer.separateNegativePrompt)
            assertNull(defaults.defaultNegativePrompt)
        }

        val sd15Gen5 = models.single { it.id == "qualcomm_sd15_gen5_qnn" }
            .imageEngineBundle!!
            .executionProfile!!
        assertEquals(1, sd15Gen5.scheduler.stepsOffset)
        assertEquals(1, sd15Gen5.scheduler.minSteps)
        assertEquals(100, sd15Gen5.scheduler.maxSteps)
        assertTrue(sd15Gen5.scheduler.skipPrkSteps)
        assertFalse(sd15Gen5.tokenizer.supportsPromptWeighting)
        assertFalse(sd15Gen5.capabilities.supportsPromptWeighting)

        listOf("qualcomm_sd21_gen5_qnn", "qualcomm_controlnet_canny_gen5_qnn").forEach { id ->
            val profile = models.single { it.id == id }.imageEngineBundle!!.executionProfile!!
            assertFalse(profile.tokenizer.supportsPromptWeighting)
            assertFalse(profile.capabilities.supportsPromptWeighting)
        }
        assertTrue(sd15Gen5.scheduler.scaleModelInput)

        val sd21Gen5 = models.single { it.id == "qualcomm_sd21_gen5_qnn" }
            .imageEngineBundle!!
            .executionProfile!!
        assertEquals(ImageEnginePredictionType.V_PREDICTION, sd21Gen5.scheduler.predictionType)
        assertEquals(1, sd21Gen5.scheduler.stepsOffset)
        assertEquals(1, sd21Gen5.scheduler.minSteps)
        assertEquals(100, sd21Gen5.scheduler.maxSteps)
        assertTrue(sd21Gen5.scheduler.skipPrkSteps)
        assertEquals(ImageEngineClipPadRule.ZERO, sd21Gen5.tokenizer.clip1PadRule)

        val control = models.single { it.id == "qualcomm_controlnet_canny_gen5_qnn" }
            .imageEngineBundle!!
            .executionProfile!!
        assertTrue(control.capabilities.requiresControlImage)
        assertEquals("controlnet.bin", control.graph.controlNet)

        listOf(
            "z_image_turbo_q4",
            "flux2_klein_4b_q4",
            "flux2_klein_9b_q4",
            "flux3_klein",
            "krea2_turbo",
            "qwen_image_21_turbo",
            "qwen_image_21_fp8",
            "qwen_image_21_q4_k_m",
            "qwen_image_2512_q2",
            "longcat_image_q4"
        ).forEach { id ->
            val profile = models.single { it.id == id }.imageEngineBundle!!.executionProfile!!
            assertEquals(
                "$id must not advertise diffusion-only samplers for a flow checkpoint",
                setOf(ImageEngineSchedulerAlgorithm.FLOW_MATCH),
                profile.capabilities.supportedSchedulers
            )
        }

        val splitStableDiffusionCppIds = setOf(
            "z_image_turbo_q4",
            "flux2_klein_4b_q4",
            "flux2_klein_9b_q4",
            "flux3_klein",
            "krea2_turbo",
            "qwen_image_21_turbo",
            "qwen_image_21_fp8",
            "qwen_image_21_q4_k_m",
            "qwen_image_2512_q2",
            "longcat_image_q4",
            "anima_preview_q4"
        )
        splitStableDiffusionCppIds.forEach { id ->
            val bundle = requireNotNull(models.single { it.id == id }.imageEngineBundle)
            assertEquals(
                "$id must download its complete split runtime package",
                setOf(
                    ImageEngineBundleComponentRole.DIFFUSION,
                    ImageEngineBundleComponentRole.VAE,
                    ImageEngineBundleComponentRole.TEXT_ENCODER
                ),
                bundle.requiredComponents.mapTo(linkedSetOf()) { it.role }
            )
        }
        models.filter { it.imageEngineBundle?.runtime == ImageEngineBundleRuntime.STABLE_DIFFUSION_CPP }
            .forEach { model ->
                val profile = requireNotNull(model.imageEngineBundle?.executionProfile)
                val supportsPromptWeighting = model.id !in setOf(
                    "qwen_image_21_q4_k_m",
                    "qwen_image_21_turbo",
                    "qwen_image_21_fp8",
                    "anima_preview_q4"
                )
                assertEquals("${model.id} native conditioner token weights", supportsPromptWeighting, profile.tokenizer.supportsPromptWeighting)
                assertEquals("${model.id} native prompt weighting", supportsPromptWeighting, profile.capabilities.supportsPromptWeighting)
                assertEquals(ImageEngineTask.TEXT_TO_IMAGE, profile.task)
                assertFalse(profile.capabilities.requiresControlImage)
                assertFalse(profile.capabilities.requiresInputImage)
                assertFalse(profile.capabilities.supportsMask)
            }

        val sana = models.single { it.id == "mnn_sana_edit_v2" }
            .imageEngineBundle!!
            .executionProfile!!
        assertEquals(256, sana.tokenizer.maxLength)
        assertTrue(sana.tokenizer.separateNegativePrompt)
        assertEquals(listOf(1, 256), sana.conditioning.textEncoderInputShape)
        assertEquals(listOf(listOf(1, 256, 1)), sana.conditioning.textEncoderOutputShapes)
        assertEquals("vae_encoder.mnn", sana.graph.vaeEncoder)
        assertTrue(sana.capabilities.requiresInputImage)
        assertFalse(sana.capabilities.supportsMask)
        assertEquals(10, sana.scheduler.defaultSteps)
        assertEquals(2, sana.scheduler.minSteps)
        assertEquals(50, sana.scheduler.maxSteps)

        listOf(
            "cyberrealistic_sd15_qnn228",
            "realisticvisionhyper_sd15_qnn228",
            "dreamshaper_sd15_qnn228",
            "meinamix_sd15_qnn228",
            "sdxl_base_qnn228",
            "realismsdxl_dmd2_alt_qnn228",
            "animagine_xl_v4_qnn228",
            "cyberrealisticxl_qnn228"
        ).forEach { id ->
            assertEquals(
                "vae_encoder.bin",
                models.single { it.id == id }.imageEngineBundle!!.executionProfile!!.graph.vaeEncoder
            )
        }
    }

    @Test
    fun mnnSd15PackageIsPinnedAndDoesNotAdvertiseAMissingVaeEncoder() {
        val model = client.recommendedModels().single { it.id == "sd15_mnn_512_quality" }
        val bundle = requireNotNull(model.imageEngineBundle)
        val repositoryComponents = bundle.components.filter {
            it.repoId == "MNN/stable-diffusion-v1-5-mnn-opencl"
        }

        assertEquals("346de5fcde406781a34368140419ac3f62440916", model.revision)
        assertTrue(repositoryComponents.isNotEmpty())
        assertTrue(repositoryComponents.all { it.revision == model.revision })
        assertTrue(bundle.requiredComponents.all { it.expectedSizeBytes != null })
        assertTrue(bundle.requiredComponents.all { it.sha256?.matches(Regex("[0-9a-f]{64}")) == true })
        assertTrue(bundle.components.none { it.fileName.startsWith("vae_encoder.") })
        assertNull(bundle.executionProfile!!.graph.vaeEncoder)
        assertFalse(bundle.executionProfile!!.capabilities.requiresInputImage)
        assertFalse(bundle.executionProfile!!.capabilities.supportsMask)
    }

    @Test
    fun everyUserFacingImageBundlePinsAllRequiredComponentBytes() {
        client.userFacingRecommendedModels()
            .filter { it.kind == ModelScopeRecommendedKind.IMAGE && it.imageEngineBundle != null }
            .forEach { model ->
                val bundle = requireNotNull(model.imageEngineBundle) { model.id }
                bundle.requiredComponents.forEach { component ->
                    assertTrue(
                        "${model.id}/${component.fileName} is missing a fixed positive size",
                        component.expectedSizeBytes?.let { it > 0L } == true
                    )
                    assertTrue(
                        "${model.id}/${component.fileName} is missing fixed SHA-256",
                        component.sha256?.matches(Regex("[0-9a-f]{64}")) == true
                    )
                }
            }
    }

    @Test
    fun imageCatalogContractsRejectMissingExecutableComponentsAndPrimaryIdentityDrift() {
        val models = client.recommendedModels().filter { it.kind == ModelScopeRecommendedKind.IMAGE }

        val split = models.single { it.id == "flux2_klein_4b_q4" }.imageEngineBundle!!
        val splitFailure = runCatching {
            split.copy(
                components = split.components.filterNot {
                    it.role == ImageEngineBundleComponentRole.VAE
                }
            )
        }.exceptionOrNull()
        assertTrue(splitFailure is IllegalArgumentException)

        val sana = models.single { it.id == "mnn_sana_edit_v2" }.imageEngineBundle!!
        val sanaFailure = runCatching {
            sana.copy(
                components = sana.components.filterNot {
                    it.role == ImageEngineBundleComponentRole.VAE_ENCODER
                }
            )
        }.exceptionOrNull()
        assertTrue(sanaFailure is IllegalArgumentException)

        val mnn = models.single { it.id == "sd15_mnn_512_quality" }.imageEngineBundle!!
        val mnnFailure = runCatching {
            mnn.copy(
                components = mnn.components.filterNot {
                    it.relativePath == "unet.mnn"
                }
            )
        }.exceptionOrNull()
        assertTrue(mnnFailure is IllegalArgumentException)

        val control = models.single { it.id == "qualcomm_controlnet_canny_gen5_qnn" }
        val controlBundle = control.imageEngineBundle!!
        val controlProfile = controlBundle.executionProfile!!
        val controlFailure = runCatching {
            controlBundle.copy(
                executionProfile = controlProfile.copy(
                    graph = controlProfile.graph.copy(textEncoder = null)
                )
            )
        }.exceptionOrNull()
        assertTrue(controlFailure is IllegalArgumentException)

        val primaryIdentityFailure = runCatching {
            control.copy(recommendedFileName = "different-context.zip")
        }.exceptionOrNull()
        assertTrue(primaryIdentityFailure is IllegalArgumentException)
    }

    @Test
    fun sdxlRecommendationsUse1024UnetEncoderAndTiled512VaeGraphContracts() {
        val sdxlIds = setOf(
            "sdxl_base_qnn228",
            "realismsdxl_dmd2_alt_qnn228",
            "animagine_xl_v4_qnn228",
            "cyberrealisticxl_qnn228"
        )
        val models = client.userFacingRecommendedModels().filter { it.id in sdxlIds }

        assertEquals(sdxlIds, models.map { it.id }.toSet())
        models.forEach { model ->
            val bundle = requireNotNull(model.imageEngineBundle)
            val unet = bundle.qnnSmokeSpecs.single { it.contextBinary == "unet.bin" }
            val vae = bundle.qnnSmokeSpecs.single { it.contextBinary == "vae_decoder.bin" }
            val encoder = bundle.qnnSmokeSpecs.single { it.contextBinary == "vae_encoder.bin" }
            assertEquals(1024, unet.width)
            assertEquals(1024, unet.height)
            assertEquals(listOf(1, 4, 128, 128), unet.inputs.single { it.name == "sample" }.shape)
            assertTrue(unet.inputs.filterNot { it.name == "timestamp" }.all { it.dataType == "float32" })
            assertEquals(listOf(1, 4, 128, 128), unet.outputs.single().shape)
            assertEquals("float32", unet.outputs.single().dataType)
            assertEquals(512, vae.width)
            assertEquals(512, vae.height)
            assertEquals(listOf(1, 4, 64, 64), vae.inputs.single().shape)
            assertEquals("float32", vae.inputs.single().dataType)
            assertEquals(listOf(1, 3, 512, 512), vae.outputs.single().shape)
            assertEquals("float32", vae.outputs.single().dataType)
            assertEquals(1024, encoder.width)
            assertEquals(1024, encoder.height)
            assertEquals(listOf(1, 3, 1024, 1024), encoder.inputs.single().shape)
            assertEquals("float32", encoder.inputs.single().dataType)
            assertEquals(setOf("mean", "std"), encoder.outputs.map { it.name }.toSet())
            assertTrue(encoder.outputs.all {
                it.dataType == "float32" && it.shape == listOf(1, 4, 128, 128)
            })
            val profile = requireNotNull(bundle.executionProfile)
            assertEquals(7, profile.profileRevision)
            assertNull(profile.graph.schedulerSidecar)
            assertNull(profile.graph.tokenizerSidecar)
            assertEquals(
                listOf(
                    "clip_2.mnn",
                    "clip_2.mnn.weight",
                    "tokenizer.json",
                    "token_emb.bin",
                    "token_emb_2.bin",
                    "pos_emb.bin",
                    "pos_emb_2.bin"
                ),
                profile.graph.configSidecars
            )
        }

        val cyber = models.single { it.id == "cyberrealisticxl_qnn228" }
        assertEquals("xororz/sdxl-qnn", cyber.repoId)
        assertEquals("cyber_realistic_v10_qnn2.28_8gen3.zip", cyber.recommendedFileName)
        assertTrue(cyber.downloadEligibilityFor("", deviceIsSnapdragon = false).canDownload)
    }

    @Test
    fun sd15QnnRecommendationsPinDistinctVaeEncoderIdentities() {
        val expected = mapOf(
            "cyberrealistic_sd15_qnn228" to (41_438_176L to "18e3c15d0a5ee3a66a5831ee7201e3bbb90ce5aedc71a396db3042ff0871de97"),
            "realisticvisionhyper_sd15_qnn228" to (58_866_672L to "daea7ad9561c6eee914d832a3a5317f6298a19944450bd99fc2a6da9a77c1469"),
            "dreamshaper_sd15_qnn228" to (58_809_328L to "2d42203ed412be2669d3665e873450591de540170a32c0672329044b9e97985f"),
            "meinamix_sd15_qnn228" to (41_438_176L to "f4835b45e2e937569b63b191e48b3a31f38ed0810b1e0c9ee7d4ff8442db02df"),
            "anythingv5_qnn228" to (58_862_576L to "423592eec6591f5a5b36942bad2ddadff4913090b1d5fc01e4fa0eb7da355001"),
            "qteamix_qnn228" to (58_870_768L to "02068217ebd78a4b5180ad289a374e6c1a66d996f36fef85c31c8a936786bcfe"),
            "absolutereality_qnn228" to (58_866_672L to "de8bb60225d97c1a81b4194590a625874f89a94066cd49c9d4abcaf0482e0713"),
            "cuteyukimix_qnn228" to (58_862_576L to "85f69617a14796f6de42dbf424e6bc2376c3de36564fe8e6e59ea8b6b98a9987"),
            "chilloutmix_qnn228" to (58_866_672L to "2fa2cf3367262b93011b8c38599a5df8be1559a6d579f537029cc505f469ec99")
        )

        expected.forEach { (id, identity) ->
            val encoder = client.userFacingRecommendedModels()
                .single { it.id == id }
                .imageEngineBundle!!
                .qnnSmokeSpecs
                .single { it.contextBinary == "vae_encoder.bin" }
            assertEquals(identity.first, encoder.expectedContextSizeBytes)
            assertEquals(identity.second, encoder.expectedContextSha256)
            assertEquals(listOf(1, 3, 512, 512), encoder.inputs.single().shape)
            assertEquals(
                setOf("mean", "std"),
                encoder.outputs.map { it.name }.toSet()
            )
        }
    }

    @Test
    fun userFacingRecommendationsMatchApprovedFiveSectionCatalog() {
        val allRecommendations = client.recommendedModels()
        val recommendations = client.userFacingRecommendedModels()

        assertEquals(136, recommendations.size)
        assertTrue(recommendations.all { it.visibleInRecommendations })

        val cpuChat = recommendations.filter {
            it.kind == ModelScopeRecommendedKind.CHAT &&
                it.computeBackend != RecommendedComputeBackend.NPU &&
                it.chatRuntime != RecommendedChatRuntime.GENIEX_QAIRT &&
                it.visionModelBundle?.accelerator != VisionModelAccelerator.QNN_HTP
        }
        val npuChat = recommendations.filter {
            it.kind == ModelScopeRecommendedKind.CHAT &&
                (it.computeBackend == RecommendedComputeBackend.NPU ||
                    it.chatRuntime == RecommendedChatRuntime.GENIEX_QAIRT ||
                    it.visionModelBundle?.accelerator == VisionModelAccelerator.QNN_HTP)
        }
        val cpuImage = recommendations.filter { it.section == RecommendedModelSection.CPU_IMAGE }
        val gpuImage = recommendations.filter { it.section == RecommendedModelSection.GPU_IMAGE }
        val npuImage = recommendations.filter { it.section == RecommendedModelSection.NPU_IMAGE }

        assertEquals(59, cpuChat.size)
        assertEquals(20, npuChat.size)
        assertEquals(34, cpuImage.size)
        assertEquals(3, gpuImage.size)
        assertEquals(20, npuImage.size)

        fun cpuChatIds(group: ModelScopeRecommendedGroup): List<String> = cpuChat
            .filter { it.group == group }
            .sortedBy { it.priority }
            .map { it.id }

        assertEquals(
            listOf(
                "qwen35_08b_mnn36",
                "qwen35_2b_q4",
                "qwen35_2b_abliterated_gguf",
                "minicpm5_1b_gguf",
                "qwen35_08b_abliterated_gguf",
                "gemma4_e2b_iq4",
                "gemma4_e2b_uncensored_gguf",
                "bitcpm4_cann_3b_tq2",
                "minicpm5_1b_mnn",
                "lfm3_17b_q4_k_m_gguf",
                "nemotron_35_bolt_e2b_q4_k_m_gguf",
                "bitcpm4_cann_1b_tq2",
                "gemma4_e2b_litertlm_cpu",
                "gemma4_e2b_litertlm_gpu",
                "qwen35_08b_uncensored_mnn"
            ),
            cpuChatIds(ModelScopeRecommendedGroup.LIGHT_CHAT)
        )
        assertEquals(
            listOf(
                "qwen35_4b_uncensored_mnn",
                "qwen35_4b_abliterated_gguf",
                "bitcpm4_cann_8b_tq2",
                "minicpm_v46_q4",
                "qwen35_4b_mnn",
                "minicpm5_2b_mnn",
                "minicpm5_2b_gguf",
                "minicpm_v47_1b_gguf",
                "gemma4_e4b_iq4",
                "minicpm_v47_1b_mnn",
                "nemotron_35_bolt_e4b_q4_k_m_gguf",
                "gemma4_e4b_uncensored_gguf",
                "gemma4_e2b_qat_q4_0_gguf",
                "gemma4_e4b_qat_q4_0_gguf",
                "gemma4_e4b_litertlm_cpu",
                "gemma4_e4b_litertlm_gpu"
            ),
            cpuChatIds(ModelScopeRecommendedGroup.MAIN_CHAT)
        )
        assertEquals(
            listOf(
                "qwen35_9b_uncensored_mnn",
                "qwen35_9b_abliterated_gguf",
                "qwen4_35b_a3b_hexq2k_dflash2",
                "minicpm5_15b_a2_5b_k4",
                "qwen4_35b_a3b_ud_iq1_s",
                "qwen35_9b_mnn",
                "gemma4_12b_qat_q4_0_gguf",
                "glm47_flash_tq1",
                "qwen35_35b_a3b_iq2_xxs",
                "google_gemma4_26b_a4b_iq2_xxs",
                "gemma4_26b_a4b_mnn",
                "ling30_tiny_q4_k_m_gguf",
                "minicpm5_15b_q3_gud_lco",
                "gemma4_26b_a4b_qat_q4_0_gguf",
                "qwen38_27b_ud_iq2_xxs",
                "inkling_2_mini_iq2_xxs",
                "muse_glimmer_15_30b_iq2_xxs",
                "nanbeige43_33b_q3_k_m_gguf",
                "lfm25_24b_a2b_q4_k_m_gguf",
                "bonsai_25_27b_q2_0",
                "gemma4_31b_qat_q4_0_gguf",
                "minicpm_v47_35b_a3b_iq3_m",
                "gemma4_26b_a4b_abliterated_gguf",
                "loyal_6gb",
                "gemma4_12b_litertlm_cpu",
                "gemma4_12b_litertlm_gpu",
                "gemma4_26b_a4b_litertlm_gpu",
                "gemma4_31b_litertlm_gpu"
            ),
            cpuChatIds(ModelScopeRecommendedGroup.QUALITY_CHAT)
        )
        assertEquals(
            listOf(
                "nanbeige43_3b_q4_k_m_dflash2",
                "qwen3_vl_4b_qairt_w4a16",
                "nanbeige43_3b_iq4_nl_dflash2",
                "qwen3_4b_2507_qairt_w4a16",
                "ling30_tiny_qnn",
                "qwen35_2b_q4_0_geniex",
                "minicpm5_lco_hybrid",
                "minicpm5_lco_npu_dspark",
                "qwen35_4b_q4_0_geniex",
                "nanbeige43_3b_litertlm_htp",
                "qwen3_06b_qairt_w4a16",
                "gemma4_e2b_qat_q4_0_geniex",
                "qwen3_8b_qairt_w4a16",
                "qwen35_9b_q4_0_geniex",
                "nanbeige43_3b_geniex",
                "ministral_3_3b_q4_0_geniex",
                "qwen25_vl_7b_qairt_w4a16",
                "gemma4_e4b_qat_q4_0_geniex",
                "gemma4_26b_a4b_qat_q4_0_geniex",
                "gemma4_e2b_litertlm_npu"
            ),
            npuChat.sortedBy { it.priority }.map { it.id }
        )

        assertEquals(
            setOf(
                "sd15_mnn_512_quality",
                "anythingv5_mnn",
                "qteamix_mnn",
                "absolutereality_mnn",
                "cuteyukimix_mnn",
                "chilloutmix_mnn",
                "sd_turbo_512_experimental",
                "mnn_sana_edit_v2",
                "flux2_klein_4b_q4",
                "flux2_klein_9b_q4",
                "flux3_klein",
                "krea2_turbo",
                "qwen_image_21_turbo",
                "qwen_image_21_fp8",
                "z_image_turbo_q4",
                "z_image_turbo_fp8",
                "qwen_image_21_q4_k_m",
                "qwen_image_2512_q2",
                "longcat_image_q4",
                "ernie_image_turbo_q3",
                "ernie_image_q3",
                "hidream_o1_image_q4",
                "ovis_image_7b_q4",
                "chroma1_hd_q4",
                "chroma1_radiance_q4",
                "z_image_base_q4",
                "qwen_image_edit_2511_q2",
                "flux1_schnell_q4",
                "flux1_dev_q4",
                "flux1_krea_dev_q4",
                "flux1_kontext_dev_q4",
                "sd35_medium_q4",
                "sd35_large_turbo_q4",
                "anima_preview_q4"
            ),
            cpuImage.map { it.id }.toSet()
        )
        assertEquals(
            setOf(
                "qwen_image_21_mnn_opencl",
                "qwen_image_21_dmd2_2step_q4",
                "qwen_image_21_dmd2_2step_q8"
            ),
            gpuImage.map { it.id }.toSet()
        )
        assertEquals(
            setOf(
                "cyberrealistic_sd15_qnn228",
                "realisticvisionhyper_sd15_qnn228",
                "dreamshaper_sd15_qnn228",
                "meinamix_sd15_qnn228",
                "anythingv5_qnn228",
                "qteamix_qnn228",
                "absolutereality_qnn228",
                "cuteyukimix_qnn228",
                "chilloutmix_qnn228",
                "sdxl_base_qnn228",
                "realismsdxl_dmd2_alt_qnn228",
                "animagine_xl_v4_qnn228",
                "cyberrealisticxl_qnn228",
                "cyberrealisticxl_dmd2_qnn228",
                "illustrious_v16_qnn228",
                "illustrious_v16_dmd2_qnn228",
                "qualcomm_sd15_gen5_qnn",
                "qualcomm_sd21_gen5_qnn",
                "qualcomm_controlnet_canny_gen5_qnn",
                "mediatek_anima_npu_np9"
            ),
            npuImage.map { it.id }.toSet()
        )

        val hiddenIds = allRecommendations.filterNot { it.visibleInRecommendations }.map { it.id }.toSet()
        assertEquals(setOf("gemma4_e4b_litertlm_npu", "gemma4_12b_litertlm_npu"), hiddenIds)
        // The nine cards that used to be withheld are part of the visible catalog now.
        assertEquals(
            setOf(
                "bitcpm4_cann_1b_tq2",
                "bitcpm4_cann_3b_tq2",
                "bitcpm4_cann_8b_tq2",
                "gemma4_e2b_iq4",
                "gemma4_e4b_iq4",
                "glm47_flash_tq1",
                "google_gemma4_26b_a4b_iq2_xxs",
                "minicpm_v46_q4",
                "qwen35_2b_q4"
            ),
            recommendations.map { it.id }.filter { it in setOf(
                "bitcpm4_cann_1b_tq2",
                "bitcpm4_cann_3b_tq2",
                "bitcpm4_cann_8b_tq2",
                "gemma4_e2b_iq4",
                "gemma4_e4b_iq4",
                "glm47_flash_tq1",
                "google_gemma4_26b_a4b_iq2_xxs",
                "minicpm_v46_q4",
                "qwen35_2b_q4"
            ) }.toSet()
        )
        assertTrue(
            allRecommendations.none { it.id in setOf(
                "qwen3_vl_4b_abliterated_gguf",
                "qwen3_4b_2507_abliterated_gguf",
                "minicpm_v46_abliterated_gguf",
                "qwen3_8b_abliterated_gguf",
                "qwen25_vl_7b_abliterated_gguf",
                "qwen36_35b_a3b_abliterated_mnn"
            ) }
        )
        assertTrue(recommendations.none { it.id in hiddenIds })
        assertTrue(allRecommendations.none { it.id == "sd15_mnn_384_fast" })

        assertTrue(
            recommendations.all {
                it.downloadable || it.id == "mediatek_anima_npu_np9"
            }
        )
        val meinaMix = recommendations.single { it.id == "meinamix_sd15_qnn228" }
        assertEquals(RecommendedModelStatus.EXPERIMENTAL, meinaMix.status)
        assertTrue(meinaMix.visibleInRecommendations)
        assertTrue(meinaMix.downloadEligibilityFor("", deviceIsSnapdragon = false).canDownload)
        assertNull(meinaMix.downloadBlockReason)

        val gen5ImageIds = setOf(
            "qualcomm_sd15_gen5_qnn",
            "qualcomm_sd21_gen5_qnn",
            "qualcomm_controlnet_canny_gen5_qnn"
        )
        val gen5Images = npuImage.filter { it.id in gen5ImageIds }
        assertEquals(3, gen5Images.size)
        assertTrue(gen5Images.all { it.status == RecommendedModelStatus.EXPERIMENTAL })
        assertTrue(gen5Images.all { it.downloadable })
        assertTrue(gen5Images.all { it.supportedChipsetCodes == setOf("SM8850", "SM8850P") })
        val expectedGen5Archives = mapOf(
            "qualcomm_sd15_gen5_qnn" to Pair(
                711_934_104L,
                "3716ba4c32d6dcf1af93857d22889e1e95f9c3e4c62983fff2d2a743eeff644e"
            ),
            "qualcomm_sd21_gen5_qnn" to Pair(
                874_955_354L,
                "3fc5fc8df77e4952776020d932ee5934ec432b397a456515ae7f8ed2af004ae8"
            ),
            "qualcomm_controlnet_canny_gen5_qnn" to Pair(
                950_517_794L,
                "582b4dee61584cdd2e0f96bdbaff19a6bf919af365c4a7f258ed260be5e1262d"
            )
        )
        gen5Images.forEach { model ->
            assertTrue(model.downloadEligibilityFor("", deviceIsSnapdragon = false).canDownload)
            val bundle = requireNotNull(model.imageEngineBundle)
            val archive = bundle.components.single {
                it.role == ImageEngineBundleComponentRole.DIFFUSION && it.fileName.endsWith(".zip")
            }
            assertEquals(model.revision, archive.revision)
            assertEquals(expectedGen5Archives.getValue(model.id).first, archive.expectedSizeBytes)
            assertEquals(expectedGen5Archives.getValue(model.id).second, archive.sha256)
            val tokenizerJson = bundle.components.single {
                it.relativePath == "tokenizer/tokenizer.json"
            }
            assertEquals(ImageEngineBundleComponentRole.TOKENIZER, tokenizerJson.role)
            assertEquals("openai/clip-vit-large-patch14", tokenizerJson.repoId)
            assertEquals("32bd64288804d66eefd0ccbe215aa642df71cc41", tokenizerJson.revision)
            assertEquals(2_224_003L, tokenizerJson.expectedSizeBytes)
            assertEquals(
                "a83e0809aa4c3af7208b2df632a7a69668c6d48775b3c3fe4e1b1199d1f8b8f4",
                tokenizerJson.sha256
            )
            assertTrue(bundle.components.any { it.relativePath == "scheduler/scheduler_config.json" })
            assertTrue(bundle.components.any { it.relativePath == "tokenizer/tokenizer_config.json" })
            assertEquals(
                expectedGen5Archives.getValue(model.id),
                client.pinnedQairtImageReleaseAssetIntegrity(
                    modelId = model.id,
                    resolvedName = model.recommendedFileName,
                    recommendedName = model.recommendedFileName
                )
            )
        }
        assertEquals(
            Pair(null, null),
            client.pinnedQairtImageReleaseAssetIntegrity(
                modelId = "qualcomm_sd15_gen5_qnn",
                resolvedName = "different-chipset.zip",
                recommendedName = gen5Images.single {
                    it.id == "qualcomm_sd15_gen5_qnn"
                }.recommendedFileName
            )
        )
        assertEquals(
            listOf(
                "qualcomm_sd15_gen5_qnn",
                "qualcomm_sd21_gen5_qnn",
                "qualcomm_controlnet_canny_gen5_qnn"
            ),
            gen5Images.sortedBy { it.priority }.map { it.id }
        )

        val genericSd15NpuImages = npuImage.filter {
            it.imageEngineBundle?.requiredRuntimeProfile?.htpArch == 68
        }
        assertEquals(
            listOf(
                "realisticvisionhyper_sd15_qnn228",
                "anythingv5_qnn228",
                "dreamshaper_sd15_qnn228",
                "qteamix_qnn228",
                "absolutereality_qnn228",
                "cuteyukimix_qnn228",
                "chilloutmix_qnn228"
            ),
            genericSd15NpuImages.sortedBy { it.priority }.map { it.id }
        )
        assertTrue(genericSd15NpuImages.all { it.recommendedFileName.contains("min", ignoreCase = true) })
        assertTrue(genericSd15NpuImages.all { it.downloadPolicy == RecommendedModelDownloadPolicy.ANY_SNAPDRAGON })
        // The two public 8gen2 archives carry 8gen2/HTPv73 contracts, not the
        // generic min HTPv68 baseline.
        val gen2Sd15NpuImages = npuImage.filter {
            it.imageEngineBundle?.requiredRuntimeProfile?.htpArch == 73 &&
                it.kind == ModelScopeRecommendedKind.IMAGE
        }
        assertEquals(
            setOf("cyberrealistic_sd15_qnn228", "meinamix_sd15_qnn228"),
            gen2Sd15NpuImages.map { it.id }.toSet()
        )
        assertTrue(
            gen2Sd15NpuImages.all {
                it.imageEngineBundle?.minDeviceTier == ImageEngineMinDeviceTier.SNAPDRAGON_8_GEN2
            }
        )
    }

    @Test
    fun sanaEditV2ExposesExactModelScopePackageContract() {
        val recommendation = client.recommendedModels().single { it.id == "mnn_sana_edit_v2" }
        val bundle = requireNotNull(recommendation.imageEngineBundle)
        val components = bundle.components

        assertEquals("MNN/MNN-Sana-Edit-V2", recommendation.repoId)
        assertEquals("50adc28b4682161542f893c624048adf6dd027ca", recommendation.revision)
        assertEquals(ModelRepositoryProvider.MODELSCOPE, recommendation.provider)
        assertEquals("transformer.mnn", recommendation.recommendedFileName)
        assertTrue(recommendation.downloadable)
        assertNull(recommendation.downloadBlockReason)
        assertEquals(ImageEngineTask.IMAGE_EDIT, bundle.task)
        assertEquals(ImageEngineBundleRuntime.MNN_DIFFUSION, bundle.runtime)
        assertEquals(ImageEngineAccelerator.CPU, bundle.accelerator)
        assertEquals(512, bundle.smokeSpec.width)
        assertEquals(512, bundle.smokeSpec.height)
        assertEquals(10, bundle.smokeSpec.steps)
        assertEquals("", bundle.smokeSpec.prompt)
        assertEquals(17, components.size)
        assertTrue(components.all { it.repoId == recommendation.repoId })
        assertTrue(components.all { it.revision == recommendation.revision })
        assertTrue(components.all { it.provider == ModelRepositoryProvider.MODELSCOPE })
        assertTrue(components.all { it.required })
        assertEquals(components.map { it.fileName }, components.map { it.relativePath })

        val expectedComponents = listOf(
            "CONFIG|config.json|810|9471a0ffd2ac3afb78d70ec8b9d4fdc4696fcdd905ba2a25f1806c3529bf00f2",
            "CONFIG|llm/config.json|210|c4bd25dbbc950feffccc3b154d634fdfbce96fbed453dd738bda4abfc763b73a",
            "CONFIG|llm/llm_config.json|4638|2e45095efda4d17853d8b565f7f354210d3f14f97ac24b24a87a5ab771f5980a",
            "TEXT_ENCODER|llm/llm.mnn|504504|a3e32dc50e8988e78d416031023345048f4b6cf152db021da6ee1de921d45096",
            "TEXT_ENCODER|llm/llm.mnn.weight|373018866|79db6ac8267ec6a7c9172a363112fa613c0cf17d6f46121d947a75c987ccf49a",
            "TOKENIZER|llm/tokenizer.txt|3193562|80e75c6cbf70c75fdd51ac1cd53505ac127dcb0e21ebe4d19751fa772e2868bd",
            "CONDITIONING|llm/meta_queries.mnn|1048824|5e80d4e591af78cca31b6e4cf4ee4ead410e9d2f64ee34c73cf5b633def16e0c",
            "CONDITIONING|connector.mnn|99096|d72239e1c2626cfb8f349b9d6b8c9d85f1cd9def0063d3ea23695aa6b2ef48fd",
            "CONDITIONING|connector.mnn.weight|76268760|7128351d2de561932741f7f874b116ea3b4e5979296d8adf41472a93fcb889cd",
            "CONDITIONING|projector.mnn|2416|6236a92633bab8ee33416b2f84ec41b934885be652aea7f0412a057de817d4c0",
            "CONDITIONING|projector.mnn.weight|2387206|34b5afdb0c3b1fc815cdee7f3ed293e8d8f1f377328e5785cad2bd1768a843c3",
            "DIFFUSION|transformer.mnn|1454264|092dd75e8b8c12694ffe43476addcbde07fe7227774a1a40b19420f87b217386",
            "DIFFUSION|transformer.mnn.weight|884435680|b3bab45fbabc8dabd05840b52ea3cd9bd3e54dd990e153ff6fbecd8b6c17f331",
            "VAE|vae_decoder.mnn|751784|9fbe51979b27339b7685cf88f1010a0ff3ab7ff1a7d873fba321eea94b762911",
            "VAE|vae_decoder.mnn.weight|162011594|a6ef7a13ba9af29754adf9b97651cb29a7eaee20b716c16dbe079f500d5eddae",
            "VAE_ENCODER|vae_encoder.mnn|761568|06da21081f8ee98792bd1838990068e7284351157cafbfa8793282b611eacb24",
            "VAE_ENCODER|vae_encoder.mnn.weight|155787522|b44ac00f4683697add9578ef4c0f561fb5753fe24a3f4525e7f492028409d05e"
        )
        assertEquals(
            expectedComponents,
            components.map { "${it.role.name}|${it.fileName}|${it.expectedSizeBytes}|${it.sha256}" }
        )
        assertEquals(1_661_731_304L, components.sumOf { requireNotNull(it.expectedSizeBytes) })
        assertTrue(components.all { requireNotNull(it.sha256).matches(Regex("[0-9a-f]{64}")) })
    }

    @Test
    fun existingImageBundlesKeepLegacyBasenameInstallPaths() {
        val recommendations = client.recommendedModels()
        val qwenVae = recommendations
            .single { it.id == "qwen_image_2512_q2" }
            .imageEngineBundle!!
            .components
            .single { it.role == ImageEngineBundleComponentRole.VAE }

        assertEquals("split_files/vae/qwen_image_vae.safetensors", qwenVae.fileName)
        assertEquals("qwen_image_vae.safetensors", qwenVae.relativePath)
    }

    @Test
    fun qwenImage21GgufPinsCompleteModelScopeBundleAndRemainsAnExperimentalCpuOption() {
        val recommendation = client.recommendedModels().single { it.id == "qwen_image_21_q4_k_m" }
        val bundle = requireNotNull(recommendation.imageEngineBundle)

        assertEquals("unsloth/Qwen-Image-2.1-GGUF", recommendation.repoId)
        assertEquals("master", recommendation.revision)
        assertEquals(ModelRepositoryProvider.MODELSCOPE, recommendation.provider)
        assertEquals("qwen-image-2.1-Q4_K_M.gguf", recommendation.recommendedFileName)
        assertEquals(RecommendedModelSection.CPU_IMAGE, recommendation.section)
        assertEquals(RecommendedModelStatus.EXPERIMENTAL, recommendation.status)
        assertEquals(RecommendedModelDownloadPolicy.ALL_DEVICES, recommendation.downloadPolicy)
        assertTrue(recommendation.visibleInRecommendations)
        assertTrue(recommendation.downloadable)
        assertNull(recommendation.downloadBlockReason)
        assertTrue(recommendation.supportedChipsetCodes.isEmpty())
        assertEquals(ImageEngineBundleRuntime.STABLE_DIFFUSION_CPP, bundle.runtime)
        assertEquals(ImageEngineAccelerator.CPU, bundle.accelerator)
        assertEquals(ImageEngineMinDeviceTier.ANY, bundle.minDeviceTier)
        assertEquals(ImageEngineTask.TEXT_TO_IMAGE, bundle.task)
        assertTrue(bundle.requiresSmokeTest)
        assertEquals(3, bundle.requiredComponents.size)
        assertEquals(bundle.components.filter { it.downloadByDefault }, bundle.requiredComponents)
        assertTrue(bundle.components.all { it.provider == ModelRepositoryProvider.MODELSCOPE && it.revision == "master" })
        assertEquals(
            listOf(
                "DIFFUSION|unsloth/Qwen-Image-2.1-GGUF|qwen-image-2.1-Q4_K_M.gguf|4199565024|631d532e7ca71e8d90a87c71d3699761a812039d22e3370e87498d87754660fe",
                "TEXT_ENCODER|unsloth/Qwen3-VL-8B-Instruct-GGUF|Qwen3-VL-8B-Instruct-UD-Q4_K_XL.gguf|5148699488|e3d1a6e87c5cb31e054f2c3bc0dd82ffde052f613de5eef3665b7bd33c9b703e",
                "VAE|unsloth/Qwen-Image-2.1-FP8|vae/qwen_image_2.1_vae_bf16.safetensors|675508656|71879ffd5321e6d10c3c87513e2b474b1252efa7f3dec2969214a9bf06a6dd5c"
            ),
            bundle.requiredComponents.map { "${it.role.name}|${it.repoId}|${it.fileName}|${it.expectedSizeBytes}|${it.sha256}" }
        )
        assertEquals(10_023_773_168L, bundle.requiredComponents.sumOf { requireNotNull(it.expectedSizeBytes) })
        val optionalMmproj = bundle.components.single { !it.downloadByDefault }
        assertEquals(ImageEngineBundleComponentRole.CONDITIONING, optionalMmproj.role)
        assertEquals("unsloth/Qwen3-VL-8B-Instruct-GGUF", optionalMmproj.repoId)
        assertEquals("mmproj-F16.gguf", optionalMmproj.fileName)
        assertEquals("llm_vision.gguf", optionalMmproj.relativePath)
        assertEquals(1_159_030_336L, optionalMmproj.expectedSizeBytes)
        assertEquals("d406d03ebabefdef86a2c86bf0c1b65f9e046f7a81c218f25de4931b46a07fc4", optionalMmproj.sha256)
        assertFalse(optionalMmproj.required)
        assertEquals(
            listOf("qwen-image-2.1-Q4_K_M.gguf", "Qwen3-VL-8B-Instruct-UD-Q4_K_XL.gguf", "qwen_image_2.1_vae_bf16.safetensors", "llm_vision.gguf"),
            bundle.components.map { it.relativePath }
        )
        assertTrue(recommendation.description.contains("Qwen Research License"))
        assertTrue(recommendation.description.contains("非商业"))
        assertTrue(recommendation.description.contains("下载大小不代表运行内存需求"))
        assertTrue(recommendation.description.contains("https://huggingface.co/Qwen/Qwen-Image-2.1/blob/main/LICENSE"))
        listOf("", "UNKNOWN", "MT6989", "SM8550").forEach { chipset ->
            val eligibility = recommendation.downloadEligibilityFor(chipset, deviceIsSnapdragon = false)
            assertTrue(eligibility.canDownload)
            assertNull(eligibility.blockedReason)
        }
        listOf("qwen_image_21_mnn_opencl", "qwen_image_2512_q2").forEach { otherId ->
            val other = client.recommendedModels().single { it.id == otherId }.imageEngineBundle!!
            assertNotEquals(other.id, bundle.id)
            assertNotEquals(other.executionProfile!!.profileId, bundle.executionProfile!!.profileId)
        }
    }

    @Test
    fun qwenImage21GgufDeclaresQwen3ConditioningAndNativeRgbaVaeWithoutUnsupportedExtensions() {
        val bundle = client.recommendedModels().single { it.id == "qwen_image_21_q4_k_m" }.imageEngineBundle!!
        val profile = requireNotNull(bundle.executionProfile)
        val capabilities = profile.capabilities

        assertEquals(3, profile.profileRevision)
        assertEquals(ImageEngineTokenizerBackend.SDCPP_NATIVE, profile.tokenizer.backend)
        assertNull(profile.tokenizer.bosId)
        assertNull(profile.tokenizer.eosId)
        assertNull(profile.tokenizer.padId)
        assertEquals(ImageEngineClipPadRule.MODEL_DECLARED, profile.tokenizer.clip1PadRule)
        assertEquals(512, profile.tokenizer.maxLength)
        assertEquals(listOf(1, 512), profile.conditioning.textEncoderInputShape)
        assertEquals(listOf(listOf(1, 512, 4_096)), profile.conditioning.textEncoderOutputShapes)
        assertEquals(listOf("negative", "positive"), profile.conditioning.concatenationOrder)
        assertEquals(ImageEngineEmbeddingDataType.RUNTIME_NATIVE, profile.conditioning.diskDataType)
        assertEquals(ImageEngineEmbeddingConversionStrategy.RUNTIME_NATIVE, profile.conditioning.conversionStrategy)
        assertEquals(listOf(1, 64, 32, 32), profile.vae.inputShape)
        assertEquals(listOf(1, 4, 512, 512), profile.vae.outputShape)
        assertEquals(ImageEngineTensorLayout.RUNTIME_NATIVE, profile.vae.inputLayout)
        assertEquals(ImageEngineTensorLayout.RUNTIME_NATIVE, profile.vae.outputLayout)
        assertEquals(ImageEnginePixelRange.RUNTIME_NATIVE, profile.vae.outputRange)
        assertEquals(ImageEngineChannelOrder.RUNTIME_NATIVE, profile.vae.channelOrder)
        assertEquals("Qwen3-VL-8B-Instruct-UD-Q4_K_XL.gguf", profile.graph.textEncoder)
        assertEquals("qwen-image-2.1-Q4_K_M.gguf", profile.graph.unet)
        assertEquals("qwen_image_2.1_vae_bf16.safetensors", profile.graph.vae)
        assertNull(profile.graph.vaeEncoder)
        assertEquals(256, capabilities.minWidth)
        assertEquals(1_536, capabilities.maxWidth)
        assertEquals(256, capabilities.minHeight)
        assertEquals(1_536, capabilities.maxHeight)
        assertEquals(32, capabilities.widthMultiple)
        assertEquals(32, capabilities.heightMultiple)
        assertTrue(capabilities.supportsNegativePrompt)
        assertTrue(capabilities.supportsVaeTiling)
        assertFalse(capabilities.supportsPromptWeighting)
        assertFalse(capabilities.supportsTextualInversion)
        assertTrue(capabilities.supportsLora)
        assertFalse(capabilities.supportsClipSkip)
        assertFalse(capabilities.supportsMask)
        assertFalse(capabilities.supportsUltraFix)
        assertFalse(capabilities.supportsLivePreview)
        assertEquals(1, capabilities.maxBatchCount)
    }

    @Test
    fun qwenImage21GgufDownloadPlanResolvesAllThreeRepositoriesWithOptionalMmproj() {
        val recommendation = client.recommendedModels().single { it.id == "qwen_image_21_q4_k_m" }
        val bundle = requireNotNull(recommendation.imageEngineBundle)
        val required = bundle.requiredComponents
        val requestedRepositories = mutableListOf<String>()
        val fakeClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                assertEquals("master", request.url.queryParameter("Revision"))
                val repoId = request.url.encodedPath.substringAfter("/api/v1/models/").substringBefore("/repo/files")
                requestedRepositories += repoId
                val repoComponents = bundle.components.filter { it.repoId == repoId }
                val body = JSONObject().put("Data", JSONObject().put("Files", JSONArray().apply {
                    repoComponents.forEach { component ->
                        put(JSONObject().put("Path", component.fileName)
                            .put("Size", component.expectedSizeBytes).put("Sha256", component.sha256))
                    }
                    put(JSONObject().put("Path", "vae_encoder.safetensors").put("Size", 100))
                })).toString()
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(body.toResponseBody("application/json".toMediaType())).build()
            }
            .build()

        val files = ModelScopeClient(client = fakeClient, endpoints = listOf("https://modelscope.invalid"))
            .recommendedImageBundleFiles(recommendation)

        assertEquals(required.map { it.repoId }, requestedRepositories)
        assertEquals(required.map { it.role }, files.map { it.bundleRole })
        assertEquals(required.map { it.fileName }, files.map { it.path })
        assertEquals(required.map { it.relativePath }, files.map { it.relativePath })
        assertEquals(required.map { it.expectedSizeBytes }, files.map { it.sizeBytes })
        assertEquals(required.map { it.sha256 }, files.map { it.sha256 })
        assertEquals(
            required.map { "https://modelscope.invalid/models/${it.repoId}/resolve/master/${it.fileName}" },
            files.map { it.downloadUrl }
        )
    }

    @Test
    fun qwenImage21MnnOpenClPinsCompleteTextToImageBundleAndStaysSeparateFrom2512() {
        val recommendation = client.recommendedModels().single { it.id == "qwen_image_21_mnn_opencl" }
        val bundle = requireNotNull(recommendation.imageEngineBundle)
        val components = bundle.components
        val required = bundle.requiredComponents

        assertEquals("evankuo/Qwen-Image-2.1-MNN", recommendation.repoId)
        assertEquals("ed6891ea7e1e855246f74e250c2c849defa009da", recommendation.revision)
        assertEquals(ModelRepositoryProvider.HUGGING_FACE, recommendation.provider)
        assertEquals("dit.mnn", recommendation.recommendedFileName)
        assertEquals(ImageEngineBundleRuntime.MNN_DIFFUSION, bundle.runtime)
        assertEquals(ImageEngineAccelerator.OPENCL_GPU, bundle.accelerator)
        assertNotEquals(ImageEngineAccelerator.QNN_HTP, bundle.accelerator)
        assertEquals("mnn.qwen-image-2.1.opencl", bundle.executionProfile!!.profileId)
        assertEquals(2, bundle.executionProfile!!.profileRevision)
        assertEquals(ImageEngineModelVariant.QWEN_IMAGE_21, bundle.executionProfile!!.variant)
        assertEquals(2, bundle.executionProfile!!.scheduler.minSteps)
        assertEquals(listOf(1, 64, 32, 32), bundle.executionProfile!!.vae.inputShape)
        assertNull(bundle.executionProfile!!.graph.tokenizerSidecar)
        assertTrue(
            required.any {
                it.role == ImageEngineBundleComponentRole.TOKENIZER &&
                    it.relativePath == "text_encoder/tokenizer.txt"
            }
        )
        assertTrue(recommendation.description.contains("Qwen Research License"))
        assertTrue(recommendation.description.contains("非商业"))
        assertTrue(recommendation.description.contains("骁龙 8 Gen 2 实机约需 10 分钟"))
        assertTrue(recommendation.description.contains("https://huggingface.co/Qwen/Qwen-Image-2.1/blob/main/LICENSE"))
        assertTrue(components.all { it.repoId == recommendation.repoId })
        assertTrue(components.all { it.revision == recommendation.revision })
        assertTrue(components.all { it.provider == ModelRepositoryProvider.HUGGING_FACE })
        assertTrue(components.all { requireNotNull(it.expectedSizeBytes) > 0L })
        assertTrue(components.all { requireNotNull(it.sha256).matches(Regex("^[0-9a-f]{64}$")) })
        assertEquals(required, components.filter { it.downloadByDefault })

        val expectedRequiredComponents = listOf(
            "DIFFUSION|dit.mnn|756880|06afa72d2e180a369de30dc534eafbfa6796bc505bdade22d9c89ff0fe68d721",
            "DIFFUSION|dit.mnn.weight|4472625758|9e74678793b4b8d30bd82e5bc01ce59dc498748ec273a7f95ad418d1c8114c6a",
            "TEXT_ENCODER|text_encoder/llm.mnn|591728|61f0fe3b5d0447518ae5b26ab19c0b8a7f07c51f598be5f52fa0aee7405972e3",
            "TEXT_ENCODER|text_encoder/llm.mnn.weight|4732532162|a52971cb29c0bef35ab336b370db00d676223e6d721b99e3bf0b9c70f2d9bcfe",
            "TEXT_ENCODER|text_encoder/embeddings_int4.bin|388956160|311cd44e48dcec950bcc5cffb465ae0e2fec8154247f2ff545b7fd1240960bf4",
            "TOKENIZER|text_encoder/tokenizer.txt|3193555|7119de4966cc6a8ae87d7f083e65b315282d06c3122fdd41ce783fdd2d3c1ca2",
            "CONFIG|text_encoder/te_config.json|253|d18d300491cde6e9c9cbb706297eb2cc8909f61838e2ff8f1ce5d8db9ee632f3",
            "CONFIG|text_encoder/te_llm_config.json|6426|6b80aeee77008118f39a7772ca3b2f28e168cef9b0124d95854285ea6890f00b",
            "CONFIG|text_encoder/llm_config.json|6436|ce8f3a6532832d37eff85cf45ddb24b4d21567d293cfc8c64a67fa0fdca93df9",
            "CONDITIONING|txt_in.mnn|3944|415d32f5757b3e6cb961827731f9af5e551ad2538881626f24f2530329f3d958",
            "CONDITIONING|txt_in.mnn.weight|35684876|9a531bbca04c40f5d6628d033d932faaa7016fa1203f0c3b8f8052cd5b76c2f2",
            "CONDITIONING|img_in.mnn|1144|e6c9689a573ab9cde743ff3a6abe44af6dba521a43e429320e980c45cda5d4de",
            "CONDITIONING|img_in.mnn.weight|524288|84ceb8c9ab500f646909606af4ff2a0e8d8deb2f14455f49b2f84e2e50201492",
            "VAE|vae_decoder.mnn|506595396|2525485bba44d4d8176d05522fa7e8b4b1080c9e7b7df18dfde7d58e667ff055"
        )
        assertEquals(
            expectedRequiredComponents,
            required.map { "${it.role.name}|${it.relativePath}|${it.expectedSizeBytes}|${it.sha256}" }
        )
        assertTrue(required.any { it.relativePath == "txt_in.mnn" })
        assertTrue(required.any { it.relativePath == "txt_in.mnn.weight" })
        assertTrue(required.any { it.relativePath == "img_in.mnn" })
        assertTrue(required.any { it.relativePath == "img_in.mnn.weight" })
        assertEquals(10_141_479_006L, required.sumOf { requireNotNull(it.expectedSizeBytes) })

        val editOnlyPaths = setOf(
            "vae_encoder.mnn",
            "text_encoder/visual.mnn",
            "text_encoder/visual.mnn.weight",
            "text_encoder/te_vl_config.json",
            "text_encoder/te_vl_llm_config.json"
        )
        assertEquals(editOnlyPaths, components.filterNot { it.downloadByDefault }.map { it.relativePath }.toSet())
        assertTrue(components.filterNot { it.downloadByDefault }.all { !it.required })

        val legacy2512 = client.recommendedModels().single { it.id == "qwen_image_2512_q2" }
        val legacy2512Bundle = requireNotNull(legacy2512.imageEngineBundle)
        assertNotEquals(legacy2512.id, recommendation.id)
        assertNotEquals(legacy2512.repoId, recommendation.repoId)
        assertNotEquals(legacy2512Bundle.id, bundle.id)
        assertNotEquals(legacy2512Bundle.executionProfile!!.profileId, bundle.executionProfile!!.profileId)
        assertNotEquals(legacy2512Bundle.executionProfile!!.variant, bundle.executionProfile!!.variant)
        assertEquals(ImageEngineBundleRuntime.STABLE_DIFFUSION_CPP, legacy2512Bundle.runtime)
        assertEquals(ImageEngineAccelerator.CPU, legacy2512Bundle.accelerator)
    }

    @Test
    fun qwenImage21DefaultDownloadPlanDoesNotFetchImageEditingAssets() {
        val recommendation = client.recommendedModels().single { it.id == "qwen_image_21_mnn_opencl" }
        val bundle = recommendation.imageEngineBundle!!
        val fakeClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val body = JSONArray().apply {
                    bundle.components.forEach { component ->
                        put(
                            JSONObject()
                                .put("path", component.fileName)
                                .put("size", component.expectedSizeBytes)
                                .put("sha256", component.sha256)
                        )
                    }
                }.toString().toResponseBody("application/json".toMediaType())
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body)
                    .build()
            }
            .build()

        val resolved = ModelScopeClient(client = fakeClient).recommendedImageBundleFiles(recommendation)

        assertEquals(
            bundle.requiredComponents.map { it.relativePath }.toSet(),
            resolved.map { it.relativePath }.toSet()
        )
        assertTrue(resolved.none { it.relativePath == "vae_encoder.mnn" })
        assertTrue(resolved.none { it.relativePath == "text_encoder/visual.mnn.weight" })
        assertTrue(resolved.all { it.sha256?.matches(Regex("^[0-9a-f]{64}$")) == true })
    }

    @Test
    fun sanaEditV2BundleResolutionIsNotStoppedByALegacyIntegrationGuard() {
        val requestCount = AtomicInteger()
        val networkClient = OkHttpClient.Builder()
            .addInterceptor {
                requestCount.incrementAndGet()
                throw AssertionError("Sana bundle resolution reached its repository lookup")
            }
            .build()
        val guardedClient = ModelScopeClient(client = networkClient, endpoints = listOf("https://modelscope.invalid"))
        val recommendation = guardedClient.recommendedModels().single { it.id == "mnn_sana_edit_v2" }
        val pinned = ModelScopeClient(client = networkClient).recommendedImageBundleFiles(recommendation)
        assertEquals(0, requestCount.get())
        assertEquals(
            requireNotNull(recommendation.imageEngineBundle).requiredComponents.map { it.relativePath }.toSet(),
            pinned.map { it.relativePath }.toSet()
        )
        assertTrue(pinned.all { it.downloadUrl.startsWith("https://modelscope.cn/models/lyydfys/") })

        val failure = runCatching {
            guardedClient.recommendedImageBundleFiles(recommendation)
        }.exceptionOrNull()

        assertTrue(requestCount.get() >= 1)
        assertTrue(failure != null)
    }

    @Test
    fun recommendationPagePrefersMnnOnlyWhenSameModelBundleExists() {
        val recommendations = client.userFacingRecommendedModels()
        val byId = recommendations.associateBy { it.id }
        val mnnChatIds = listOf(
            "qwen35_08b_uncensored_mnn",
            "qwen35_4b_uncensored_mnn",
            "qwen35_9b_uncensored_mnn"
        )
        val ggufFallbackIds = listOf(
            "qwen35_2b_abliterated_gguf",
            "gemma4_e2b_uncensored_gguf",
            "gemma4_e4b_uncensored_gguf",
            "qwen35_35b_a3b_iq2_xxs",
            "gemma4_26b_a4b_abliterated_gguf"
        )

        mnnChatIds.forEach { id ->
            val model = byId.getValue(id)
            assertEquals(RecommendedChatRuntime.MNN, model.chatRuntime)
            assertEquals("config.json", model.recommendedFileName)
            assertEquals(model.provider, requireNotNull(model.mnnModelBundle).provider)
        }
        ggufFallbackIds.forEach { id ->
            val model = byId.getValue(id)
            assertEquals(RecommendedChatRuntime.GGUF, model.chatRuntime)
            assertTrue(model.mnnModelBundle == null)
            assertTrue(model.recommendedFileName.endsWith(".gguf"))
        }
    }

    @Test
    fun recommendedChatModelsExposeMnnAsPrimaryAndGgufAsCompatibility() {
        val chatRecommendations = client.userFacingRecommendedModels()
            .filter { it.kind == ModelScopeRecommendedKind.CHAT }
        val mnnRecommendations = chatRecommendations.filter { it.chatRuntime == RecommendedChatRuntime.MNN }
        val ggufRecommendations = chatRecommendations.filter { it.chatRuntime == RecommendedChatRuntime.GGUF }

        assertTrue(mnnRecommendations.isNotEmpty())
        assertTrue(ggufRecommendations.isNotEmpty())
        mnnRecommendations.forEach { model ->
            assertEquals("config.json", model.recommendedFileName)
            assertTrue(model.quant.contains("MNN"))
            val bundle = requireNotNull(model.mnnModelBundle)
            val requiredComponents = bundle.requiredComponents
            assertEquals(model.provider, bundle.provider)
            assertTrue(model.tags.contains("MNN"))
            assertNotNull(requiredComponents.firstOrNull {
                it.role == MnnModelBundleComponentRole.CONFIG && it.fileName == "config.json"
            })
            assertNotNull(requiredComponents.firstOrNull {
                it.role == MnnModelBundleComponentRole.LLM_CONFIG && it.fileName == "llm_config.json"
            })
            assertNotNull(requiredComponents.firstOrNull {
                it.role == MnnModelBundleComponentRole.MODEL && it.fileName == "llm.mnn"
            })
            assertNotNull(requiredComponents.firstOrNull {
                it.role == MnnModelBundleComponentRole.WEIGHT && it.fileName == "llm.mnn.weight"
            })
            assertNotNull(requiredComponents.firstOrNull {
                it.role == MnnModelBundleComponentRole.TOKENIZER &&
                    (it.fileName == "tokenizer.txt" || it.fileName == "tokenizer.mtok")
            })
        }
        ggufRecommendations.forEach { model ->
            assertFalse(model.repoId.startsWith("MNN/"))
            assertTrue(model.mnnModelBundle == null)
            assertTrue(model.recommendedFileName.endsWith(".gguf"))
        }
    }

    @Test
    fun gemmaMnnBundlesRequireTheirPleEmbeddingSidecar() {
        val recommendations = client.recommendedModels()
        val expectedTextOnlyFiles = listOf(
            "config.json",
            "llm_config.json",
            "llm.mnn",
            "llm.mnn.weight",
            "llm.mnn.json",
            "tokenizer.mtok",
            "ple_embeddings_int4.bin"
        )

        listOf("gemma4_e2b_iq4", "gemma4_e4b_iq4").forEach { id ->
            val bundle = requireNotNull(recommendations.first { it.id == id }.mnnModelBundle)
            assertEquals(MnnModelBundleInstallProfile.TEXT_ONLY, bundle.installProfile)
            assertEquals(expectedTextOnlyFiles, bundle.components.map { it.fileName })
            assertTrue(bundle.components.all { it.required })
            assertTrue(bundle.components.none {
                it.fileName.startsWith("visual.") || it.fileName.startsWith("audio.")
            })
            val component = bundle.requiredComponents
                .firstOrNull { it.fileName == "ple_embeddings_int4.bin" }
            assertNotNull("$id must install Gemma 4 PLE embeddings", component)
            assertEquals(MnnModelBundleComponentRole.WEIGHT, component?.role)
        }
        assertNull(recommendations.first { it.id == "google_gemma4_26b_a4b_iq2_xxs" }.mnnModelBundle)
        assertNotNull(recommendations.first { it.id == "google_gemma4_26b_a4b_iq2_xxs" }.visionModelBundle)
    }

    @Test
    fun gemma4TwentySixBRecommendationResolvesMainModelAndProjectorFromHuggingFace() {
        val requestedUrls = mutableListOf<String>()
        val fileTree = """
            [
              {
                "type": "file",
                "path": "google_gemma-4-26B-A4B-it-IQ2_XXS.gguf",
                "size": 10800000000
              },
              {
                "type": "file",
                "path": "mmproj-google_gemma-4-26B-A4B-it-f16.gguf",
                "size": 900000000
              }
            ]
        """.trimIndent()
        val networkClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                requestedUrls += request.url.toString()
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(fileTree.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val resolvingClient = ModelScopeClient(
            client = networkClient,
            endpoints = listOf("https://modelscope.invalid"),
            huggingFaceEndpoints = listOf("https://hf-mirror.com", "https://huggingface.co")
        )
        val recommendation = resolvingClient.recommendedModels()
            .single { it.id == "google_gemma4_26b_a4b_iq2_xxs" }

        val files = resolvingClient.listRecommendedFiles(recommendation)
        val primaryDownload = resolvingClient.recommendedFile(recommendation)

        assertEquals(2, files.size)
        assertEquals("google_gemma-4-26B-A4B-it-IQ2_XXS.gguf", primaryDownload.name)
        assertEquals(VisionModelBundleComponentRole.MAIN_MODEL, primaryDownload.visionBundleRole)
        assertEquals(
            listOf(VisionModelBundleComponentRole.MAIN_MODEL, VisionModelBundleComponentRole.PROJECTOR),
            files.map { it.visionBundleRole }
        )
        assertTrue(files.all { it.provider == ModelRepositoryProvider.HUGGING_FACE })
        assertTrue(files.all { it.downloadUrl.startsWith("https://hf-mirror.com/bartowski/") })
        // Each resolution call probes the card's mirror (no LFS SHA-256 here, so it must be a
        // miss) and then lists the provider repository through the same Hugging Face front door.
        val providerTrees = requestedUrls.filter { "/api/models/bartowski/" in it }
        val mirrorProbes = requestedUrls.filter { "/api/models/lyydfys/" in it }
        assertEquals(2, providerTrees.size)
        assertTrue(providerTrees.all {
            it.startsWith(
                "https://hf-mirror.com/api/models/" +
                    "bartowski/google_gemma-4-26B-A4B-it-GGUF/tree/" +
                    "fabed3e586120477355eea23b92644540a79ce2f"
            )
        })
        assertEquals(2, mirrorProbes.size)
        assertTrue(mirrorProbes.all {
            it.startsWith(
                "https://hf-mirror.com/api/models/" +
                    "lyydfys/mca-google_gemma4_26b_a4b_iq2_xxs/tree/" +
                    "18b13e883f7e25398348dcfd5ac5d7a464c91fd2"
            )
        })
        assertEquals(4, requestedUrls.size)
        assertTrue(requestedUrls.none { "modelscope" in it })
    }

    @Test
    fun buildsModelPageUrlForRepoId() {
        assertEquals(
            "https://www.modelscope.cn/models/lmstudio-community/Qwen3.5-2B-GGUF/summary",
            modelScopeModelPageUrl("lmstudio-community/Qwen3.5-2B-GGUF")
        )
        assertEquals(
            "https://hf-mirror.com/qualcomm/Qwen3-8B",
            huggingFaceModelPageUrl("qualcomm/Qwen3-8B")
        )
    }

    @Test
    fun prefersChinaMirrorForHuggingFaceDownloads() {
        assertEquals(
            "https://hf-mirror.com/qualcomm/Qwen3-8B/resolve/main/release_assets.json",
            client.preferredHuggingFaceDownloadUrlForTest(
                "https://huggingface.co/qualcomm/Qwen3-8B/resolve/main/release_assets.json"
            )
        )
        assertEquals(
            "https://hf-mirror.com/qualcomm/Qwen3-8B/resolve/main/model.zip",
            client.preferredHuggingFaceDownloadUrlForTest(
                "https://hf.co/qualcomm/Qwen3-8B/resolve/main/model.zip"
            )
        )
        assertEquals(
            "https://qaihub-public-assets.s3.us-west-2.amazonaws.com/model.zip",
            client.preferredHuggingFaceDownloadUrlForTest(
                "https://qaihub-public-assets.s3.us-west-2.amazonaws.com/model.zip"
            )
        )
    }

    @Test
    fun qairtAssetSelectionPrefersExactAndFallsBackDeterministically() {
        val releaseAssets = """
            {
              "precisions": {
                "w4a16": {
                  "chipset_assets": {
                    "qualcomm-snapdragon-8-elite": {
                      "geniex_qairt": {"download_url": "https://huggingface.co/owner/model/elite.zip"}
                    },
                    "qualcomm-snapdragon-8-elite-gen5": {
                      "geniex_qairt": {"download_url": "https://huggingface.co/owner/model/gen5.zip"}
                    }
                  }
                }
              }
            }
        """.trimIndent()

        assertEquals(
            "qualcomm-snapdragon-8-elite",
            client.selectedQairtChipsetForTest(releaseAssets, listOf("qualcomm-snapdragon-8-elite"))
        )
        assertEquals(
            "qualcomm-snapdragon-8-elite-gen5",
            client.selectedQairtChipsetForTest(releaseAssets, listOf("qualcomm-snapdragon-8-elite-gen5"))
        )
        assertEquals(
            "qualcomm-snapdragon-8-elite",
            client.selectedQairtChipsetForTest(releaseAssets, emptyList())
        )
        assertEquals(
            "qualcomm-snapdragon-8-elite",
            client.selectedQairtChipsetForTest(releaseAssets, listOf("qualcomm-qcs9075"))
        )
    }

    @Test
    fun qnnImageAssetSelectionPrefersGenericExactMatchBeforeVendorVariant() {
        val releaseAssets = """
            {
              "precisions": {
                "w8a16": {
                  "chipset_assets": {
                    "qualcomm-snapdragon-8-elite": {
                      "qnn_context_binary": {"download_url": "https://example.com/elite-generic.zip"}
                    },
                    "qualcomm-snapdragon-8-elite-for-galaxy": {
                      "qnn_context_binary": {"download_url": "https://example.com/elite.zip"}
                    },
                    "qualcomm-snapdragon-8-elite-gen5": {
                      "qnn_context_binary": {"download_url": "https://example.com/gen5-generic.zip"}
                    },
                    "qualcomm-snapdragon-8-elite-gen5-for-galaxy": {
                      "qnn_context_binary": {"download_url": "https://example.com/gen5.zip"}
                    }
                  }
                }
              }
            }
        """.trimIndent()

        assertEquals(
            "qualcomm-snapdragon-8-elite-gen5",
            client.selectedQnnImageChipsetForTest(
                releaseAssets,
                listOf("qualcomm-snapdragon-8-elite-gen5")
            )
        )
        assertEquals(
            "qualcomm-snapdragon-8-elite",
            client.selectedQnnImageChipsetForTest(
                releaseAssets,
                listOf("qualcomm-snapdragon-8gen3")
            )
        )

        val galaxyOnly = """
            {
              "precisions": {
                "w8a16": {
                  "chipset_assets": {
                    "qualcomm-snapdragon-8-elite-gen5-for-galaxy": {
                      "qnn_context_binary": {"download_url": "https://example.com/gen5.zip"}
                    }
                  }
                }
              }
            }
        """.trimIndent()
        assertEquals(
            "qualcomm-snapdragon-8-elite-gen5-for-galaxy",
            client.selectedQnnImageChipsetForTest(
                galaxyOnly,
                listOf("qualcomm-snapdragon-8-elite-gen5")
            )
        )
    }

    @Test
    fun catalogQnnTargetNeverSilentlyFallsBackToAnotherChipsetArchive() {
        val releaseAssets = """
            {
              "precisions": {
                "w8a16": {
                  "chipset_assets": {
                    "qualcomm-snapdragon-8-elite": {
                      "qnn_context_binary": {"download_url": "https://example.com/elite.zip"}
                    },
                    "qualcomm-snapdragon-8-elite-gen5": {
                      "qnn_context_binary": {"download_url": "https://example.com/gen5-generic.zip"}
                    },
                    "qualcomm-snapdragon-8-elite-gen5-for-galaxy": {
                      "qnn_context_binary": {"download_url": "https://example.com/gen5.zip"}
                    }
                  }
                }
              }
            }
        """.trimIndent()

        assertEquals(
            "qualcomm-snapdragon-8-elite-gen5",
            client.selectedQnnImageChipsetForTest(
                releaseAssetsJson = releaseAssets,
                preferredChipsets = listOf("qualcomm-snapdragon-8-elite"),
                catalogTargetChipset = "qualcomm-snapdragon-8-elite-gen5"
            )
        )
        assertEquals(
            "qualcomm-snapdragon-8-elite-gen5-for-galaxy",
            client.selectedQnnImageChipsetForTest(
                releaseAssetsJson = releaseAssets,
                preferredChipsets = listOf("qualcomm-snapdragon-8-elite"),
                catalogTargetChipset = "qualcomm-snapdragon-8-elite-gen5-for-galaxy"
            )
        )

        val missingTarget = runCatching {
            client.selectedQnnImageChipsetForTest(
                releaseAssetsJson = releaseAssets.replace(
                    "qualcomm-snapdragon-8-elite-gen5-for-galaxy",
                    "qualcomm-snapdragon-8gen3"
                ),
                preferredChipsets = listOf("qualcomm-snapdragon-8-elite"),
                catalogTargetChipset = "qualcomm-snapdragon-8-elite-gen5-for-galaxy"
            )
        }.exceptionOrNull()
        assertTrue(missingTarget is IllegalStateException)
    }

    @Test
    fun huggingFaceRecommendationsOpenOnChinaMirror() {
        val hfRecommendations = client.recommendedModels()
            .filter { it.provider == ModelRepositoryProvider.HUGGING_FACE }

        assertTrue(hfRecommendations.isNotEmpty())
        assertTrue(hfRecommendations.all { it.modelPageUrl.startsWith("https://hf-mirror.com/") })
    }

    @Test
    fun userFacingRecommendationsUseFormalReleaseNames() {
        val recommendations = client.recommendedModels()
        val informalMarkers = listOf("实验", "观察版", "验证包", "验收")

        assertTrue(
            recommendations
                .all { model -> informalMarkers.none(model.title::contains) }
        )
        assertEquals("Qwen3-VL-4B-Instruct", recommendations.single { it.id == "qwen3_vl_4b_qairt_w4a16" }.title)
        assertEquals("Qwen3-4B-Instruct-2507", recommendations.single { it.id == "qwen3_4b_2507_qairt_w4a16" }.title)
        assertEquals("Qwen2.5-VL-7B-Instruct", recommendations.single { it.id == "qwen25_vl_7b_qairt_w4a16" }.title)
        assertEquals(
            "Qualcomm Stable Diffusion 1.5 · 骁龙 8 Elite Gen 5",
            recommendations.single { it.id == "qualcomm_sd15_gen5_qnn" }.title
        )
    }

    @Test
    fun huggingFaceFileListDownloadsPreferChinaMirror() {
        val files = client.parseGgufFilesForTest(
            repoId = "owner/model",
            revision = "main",
            endpoint = "https://huggingface.co",
            provider = ModelRepositoryProvider.HUGGING_FACE,
            body = """
                [
                  {
                    "path": "model.gguf",
                    "download_url": "https://huggingface.co/owner/model/resolve/main/model.gguf"
                  },
                  {
                    "path": "adapter.gguf",
                    "url": "https://hf.co/owner/model/resolve/main/adapter.gguf"
                  },
                  {
                    "path": "nested/generated.gguf",
                    "size": 123
                  }
                ]
            """.trimIndent()
        )

        assertEquals(
            listOf(
                "https://hf-mirror.com/owner/model/resolve/main/model.gguf",
                "https://hf-mirror.com/owner/model/resolve/main/adapter.gguf",
                "https://hf-mirror.com/owner/model/resolve/main/nested/generated.gguf?download=true"
            ),
            files.map { it.downloadUrl }
        )
    }

    @Test
    fun classifiesAuxiliaryGgufFiles() {
        assertTrue(remote("Qwen3.5-4B-Q4_K_M.gguf").isChatModelCandidate())
        val liteRtLm = remote("Gemma3-1B-IT.litertlm")
        assertEquals(RemoteModelFileKind.LITERT_LM_MODEL, liteRtLm.fileKind())
        assertTrue(liteRtLm.isChatModelCandidate())
        assertTrue(liteRtLm.isLiteRtLmModelCandidate())
        assertEquals("LiteRT-LM 聊天模型", liteRtLm.kindLabel())
        assertEquals(RemoteModelFileKind.IMAGE_MODEL, remote("z_image_turbo-Q4_K.gguf").fileKind())
        assertEquals(RemoteModelFileKind.IMAGE_MODEL, remote("qwen-image-Q4_K_M.gguf").fileKind())
        assertEquals(RemoteModelFileKind.IMAGE_MODEL, remote("LongCat-Image-Q4_0.gguf").fileKind())
        assertEquals(RemoteModelFileKind.IMAGE_MODEL, remote("GLM-Image-Q4_0.gguf").fileKind())
        assertEquals(RemoteModelFileKind.PROJECTOR, remote("mmproj-Qwen3.5-4B-BF16.gguf").fileKind())
        assertEquals(
            RemoteModelFileKind.PROJECTOR,
            remote("visual-adapter.gguf")
                .copy(visionBundleRole = VisionModelBundleComponentRole.PROJECTOR)
                .fileKind()
        )
        assertEquals(
            RemoteModelFileKind.VISION_MODEL,
            remote("FastVLM-0.5B.qualcomm.sm8750.litertlm")
                .copy(visionBundleRole = VisionModelBundleComponentRole.MAIN_MODEL)
                .fileKind()
        )
        assertEquals(RemoteModelFileKind.IMATRIX, remote("imatrix_unsloth.gguf").fileKind())
        assertEquals(RemoteModelFileKind.SPECULATIVE, remote("mtp-Qwen3.6-35B-A3B-Q4_0.gguf").fileKind())
        assertEquals(RemoteModelFileKind.SPLIT_PART, remote("Qwen3.6-27B-BF16-00001-of-00002.gguf").fileKind())
        assertEquals(
            RemoteModelFileKind.MNN_COMPONENT,
            remote("llm.mnn.weight")
                .copy(mnnBundleRole = MnnModelBundleComponentRole.WEIGHT)
                .fileKind()
        )
        assertEquals(
            RemoteModelFileKind.MNN_COMPONENT,
            remote("config.json")
                .copy(bundleRole = ImageEngineBundleComponentRole.CONFIG)
                .fileKind()
        )
        assertEquals(
            RemoteModelFileKind.MNN_COMPONENT,
            remote("connector.mnn")
                .copy(bundleRole = ImageEngineBundleComponentRole.CONDITIONING)
                .fileKind()
        )
    }

    @Test
    fun parsesOnlyLiteRtLmFilesForDedicatedListing() {
        val files = client.parseLiteRtLmFilesForTest(
            repoId = "litert-community/Gemma3-1B-IT",
            revision = "main",
            endpoint = "https://huggingface.co",
            body = """
                [
                  {"path":"README.md","size":10},
                  {"path":"Gemma3-1B-IT.litertlm","size":1234},
                  {"path":"Gemma3-1B-IT.gguf","size":5678}
                ]
            """.trimIndent()
        )

        assertEquals(listOf("Gemma3-1B-IT.litertlm"), files.map { it.name })
        assertEquals(
            "https://hf-mirror.com/litert-community/Gemma3-1B-IT/resolve/main/Gemma3-1B-IT.litertlm?download=true",
            files.single().downloadUrl
        )
        assertEquals(RemoteModelFileKind.LITERT_LM_MODEL, files.single().fileKind())
    }

    @Test
    fun genericEngineListingIncludesLiteRtLmContainersAlongsideGguf() {
        val networkClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        """
                            [
                              {"path":"model.gguf","size":100},
                              {"path":"model.litertlm","size":200}
                            ]
                        """.trimIndent().toResponseBody("application/json".toMediaType())
                    )
                    .build()
            }
            .build()
        val resolvingClient = ModelScopeClient(
            client = networkClient,
            endpoints = listOf("https://modelscope.invalid")
        )

        val files = resolvingClient.listEngineFiles("owner/model")

        assertEquals(listOf("model.gguf", "model.litertlm"), files.map { it.name })
        assertTrue(files.last().isLiteRtLmModelCandidate())
    }

    @Test
    fun parsesNestedGgufFileListShapes() {
        val files = client.parseGgufFilesForTest(
            repoId = "owner/model",
            revision = "main",
            endpoint = "https://modelscope.cn",
            body = """
                {
                  "Data": {
                    "Files": [
                      {"Path": "README.md", "Size": 10},
                      {"Path": "sub/Qwen3.5-4B-Q4_K_M.gguf", "Size": 2707000000, "Sha256": "abc"},
                      {"Name": "mmproj-Qwen3.5.gguf", "DownloadUrl": "https://cdn.example/mmproj.gguf"}
                    ]
                  }
                }
            """.trimIndent()
        )

        assertEquals(2, files.size)
        assertEquals("sub/Qwen3.5-4B-Q4_K_M.gguf", files[0].path)
        // A provider's generic `Sha256` field must not be treated as a
        // content SHA-256 unless it is a complete 64-hex digest.
        assertNull(files[0].sha256)
        assertEquals("https://modelscope.cn/models/owner/model/resolve/main/sub/Qwen3.5-4B-Q4_K_M.gguf", files[0].downloadUrl)
        assertEquals("https://cdn.example/mmproj.gguf", files[1].downloadUrl)
    }

    @Test
    fun ignoresHuggingFaceGitBlobOidButKeepsLfsSha256() {
        val files = client.parseGgufFilesForTest(
            repoId = "owner/model",
            revision = "7ad2802",
            endpoint = "https://huggingface.co",
            provider = ModelRepositoryProvider.HUGGING_FACE,
            body = """
                [
                  {"path":"config.gguf","size":3,"oid":"7804343c721fe70d73b17609dd04a93b6ddde622"},
                  {"path":"weights.gguf","size":3,"lfs":{"oid":"699cce92eb7c122e2eb7dfdea78e6187fda76a5ed4a8e42319b85610e620e091"}}
                ]
            """.trimIndent()
        )

        assertNull(files.first { it.name == "config.gguf" }.sha256)
        assertEquals(
            "699cce92eb7c122e2eb7dfdea78e6187fda76a5ed4a8e42319b85610e620e091",
            files.first { it.name == "weights.gguf" }.sha256
        )
    }

    @Test
    fun parsesAlternateSearchResponseShapes() {
        val result = client.parseModelSearchResultForTest(
            query = "qwen gguf",
            body = """
                {
                  "Data": {
                    "Items": [
                      {
                        "model_id": "owner/Qwen3.5-4B-GGUF",
                        "model_name": "Qwen3.5 4B",
                        "download_count": 12,
                        "like_count": 3,
                        "License": "apache-2.0",
                        "Tags": [{"name": "gguf"}, {"name": "q4"}]
                      }
                    ],
                    "page_number": 2,
                    "page_size": 20,
                    "total_count": 99
                  }
                }
            """.trimIndent()
        )

        assertEquals(1, result.models.size)
        assertEquals("owner/Qwen3.5-4B-GGUF", result.models.single().id)
        assertEquals("Qwen3.5 4B", result.models.single().displayName)
        assertEquals(12, result.models.single().downloads)
        assertEquals(listOf("gguf", "q4"), result.models.single().tags)
    }

    @Test
    fun parsesLowercaseSearchResponseShape() {
        val result = client.parseModelSearchResultForTest(
            query = "gemma gguf",
            body = """
                {
                  "data": {
                    "models": [
                      {
                        "id": "google/gemma-4-E2B-it-GGUF",
                        "displayName": "Gemma 4 E2B GGUF",
                        "downloads": 1200,
                        "likes": 88,
                        "license": "gemma",
                        "tasks": ["text-generation"],
                        "tags": ["gguf", "q4_k_m"]
                      }
                    ]
                  }
                }
            """.trimIndent()
        )

        assertEquals("google/gemma-4-E2B-it-GGUF", result.models.single().id)
        assertEquals("Gemma 4 E2B GGUF", result.models.single().displayName)
        assertEquals(1200, result.models.single().downloads)
        assertEquals(listOf("text-generation"), result.models.single().tasks)
    }

    private data class ExpectedImageProfile(
        val profileId: String,
        val family: ImageEngineModelFamily,
        val variant: ImageEngineModelVariant,
        val steps: Int,
        val cfgScale: Double,
        val useCfg: Boolean,
        val scheduler: ImageEngineSchedulerAlgorithm,
        val width: Int,
        val height: Int,
        val tokenizer: ImageEngineTokenizerBackend,
        val vaeScalingLocation: ImageEngineVaeScalingLocation,
        val vaeScalingFactor: Double,
        val task: ImageEngineTask = ImageEngineTask.TEXT_TO_IMAGE,
        val tokenizerMaxLength: Int = 77,
        val clip1PadRule: ImageEngineClipPadRule = ImageEngineClipPadRule.EOS,
        val clip2PadRule: ImageEngineClipPadRule? = null
    )

    private fun expectedImageProfiles(): Map<String, ExpectedImageProfile> = mapOf(
        "cyberrealistic_sd15_qnn228" to ExpectedImageProfile(
            "community.sd15.qnn228", ImageEngineModelFamily.SD15, ImageEngineModelVariant.STANDARD,
            20, 7.0, true, ImageEngineSchedulerAlgorithm.DPMPP_2M, 512, 512,
            ImageEngineTokenizerBackend.TOKENIZERS_CPP, ImageEngineVaeScalingLocation.HOST_BEFORE_GRAPH, 0.18215
        ),
        "realisticvisionhyper_sd15_qnn228" to ExpectedImageProfile(
            "community.sd15.hyper.qnn228", ImageEngineModelFamily.SD15, ImageEngineModelVariant.HYPER,
            8, 2.0, true, ImageEngineSchedulerAlgorithm.DPMPP_2M, 512, 512,
            ImageEngineTokenizerBackend.TOKENIZERS_CPP, ImageEngineVaeScalingLocation.HOST_BEFORE_GRAPH, 0.18215
        ),
        "dreamshaper_sd15_qnn228" to ExpectedImageProfile(
            "community.sd15.legacy-fp32.qnn228", ImageEngineModelFamily.SD15, ImageEngineModelVariant.LEGACY_FP32,
            20, 7.0, true, ImageEngineSchedulerAlgorithm.DPMPP_2M, 512, 512,
            ImageEngineTokenizerBackend.TOKENIZERS_CPP, ImageEngineVaeScalingLocation.HOST_BEFORE_GRAPH, 0.18215
        ),
        "meinamix_sd15_qnn228" to ExpectedImageProfile(
            "community.sd15.legacy-fp32.qnn228", ImageEngineModelFamily.SD15, ImageEngineModelVariant.LEGACY_FP32,
            20, 7.0, true, ImageEngineSchedulerAlgorithm.DPMPP_2M, 512, 512,
            ImageEngineTokenizerBackend.TOKENIZERS_CPP, ImageEngineVaeScalingLocation.HOST_BEFORE_GRAPH, 0.18215
        ),
        "anythingv5_qnn228" to ExpectedImageProfile(
            "community.sd15.qnn228", ImageEngineModelFamily.SD15, ImageEngineModelVariant.STANDARD,
            20, 7.0, true, ImageEngineSchedulerAlgorithm.DPMPP_2M, 512, 512,
            ImageEngineTokenizerBackend.TOKENIZERS_CPP, ImageEngineVaeScalingLocation.HOST_BEFORE_GRAPH, 0.18215
        ),
        "qteamix_qnn228" to ExpectedImageProfile(
            "community.sd15.qnn228", ImageEngineModelFamily.SD15, ImageEngineModelVariant.STANDARD,
            20, 7.0, true, ImageEngineSchedulerAlgorithm.DPMPP_2M, 512, 512,
            ImageEngineTokenizerBackend.TOKENIZERS_CPP, ImageEngineVaeScalingLocation.HOST_BEFORE_GRAPH, 0.18215
        ),
        "absolutereality_qnn228" to ExpectedImageProfile(
            "community.sd15.qnn228", ImageEngineModelFamily.SD15, ImageEngineModelVariant.STANDARD,
            20, 7.0, true, ImageEngineSchedulerAlgorithm.DPMPP_2M, 512, 512,
            ImageEngineTokenizerBackend.TOKENIZERS_CPP, ImageEngineVaeScalingLocation.HOST_BEFORE_GRAPH, 0.18215
        ),
        "cuteyukimix_qnn228" to ExpectedImageProfile(
            "community.sd15.qnn228", ImageEngineModelFamily.SD15, ImageEngineModelVariant.STANDARD,
            20, 7.0, true, ImageEngineSchedulerAlgorithm.DPMPP_2M, 512, 512,
            ImageEngineTokenizerBackend.TOKENIZERS_CPP, ImageEngineVaeScalingLocation.HOST_BEFORE_GRAPH, 0.18215
        ),
        "chilloutmix_qnn228" to ExpectedImageProfile(
            "community.sd15.qnn228", ImageEngineModelFamily.SD15, ImageEngineModelVariant.STANDARD,
            20, 7.0, true, ImageEngineSchedulerAlgorithm.DPMPP_2M, 512, 512,
            ImageEngineTokenizerBackend.TOKENIZERS_CPP, ImageEngineVaeScalingLocation.HOST_BEFORE_GRAPH, 0.18215
        ),
        "sdxl_base_qnn228" to ExpectedImageProfile(
            "community.sdxl.base.qnn228", ImageEngineModelFamily.SDXL, ImageEngineModelVariant.SDXL_BASE,
            30, 7.0, true, ImageEngineSchedulerAlgorithm.DPMPP_2M, 1024, 1024,
            ImageEngineTokenizerBackend.TOKENIZERS_CPP, ImageEngineVaeScalingLocation.HOST_BEFORE_GRAPH, 0.13025,
            clip2PadRule = ImageEngineClipPadRule.ZERO
        ),
        "realismsdxl_dmd2_alt_qnn228" to ExpectedImageProfile(
            "community.sdxl.dmd2-alt.qnn228", ImageEngineModelFamily.SDXL, ImageEngineModelVariant.DMD2_ALT,
            4, 1.0, false, ImageEngineSchedulerAlgorithm.DPMPP_2M, 1024, 1024,
            ImageEngineTokenizerBackend.TOKENIZERS_CPP, ImageEngineVaeScalingLocation.HOST_BEFORE_GRAPH, 0.13025,
            clip2PadRule = ImageEngineClipPadRule.ZERO
        ),
        "animagine_xl_v4_qnn228" to ExpectedImageProfile(
            "community.sdxl.base.qnn228", ImageEngineModelFamily.SDXL, ImageEngineModelVariant.SDXL_BASE,
            RecommendedImageDefaults.ANIMAGINE_XL_STEPS, RecommendedImageDefaults.ANIMAGINE_XL_CFG,
            true, ImageEngineSchedulerAlgorithm.DPMPP_2M, 1024, 1024,
            ImageEngineTokenizerBackend.TOKENIZERS_CPP, ImageEngineVaeScalingLocation.HOST_BEFORE_GRAPH, 0.13025,
            clip2PadRule = ImageEngineClipPadRule.ZERO
        ),
        "cyberrealisticxl_qnn228" to ExpectedImageProfile(
            "community.sdxl.base.qnn228", ImageEngineModelFamily.SDXL, ImageEngineModelVariant.SDXL_BASE,
            RecommendedImageDefaults.CYBERREALISTIC_XL_STEPS, RecommendedImageDefaults.CYBERREALISTIC_XL_CFG,
            true, ImageEngineSchedulerAlgorithm.DPMPP_2M, 1024, 1024,
            ImageEngineTokenizerBackend.TOKENIZERS_CPP, ImageEngineVaeScalingLocation.HOST_BEFORE_GRAPH, 0.13025,
            clip2PadRule = ImageEngineClipPadRule.ZERO
        ),
        "cyberrealisticxl_dmd2_qnn228" to ExpectedImageProfile(
            "community.sdxl.dmd2-lcm.qnn228", ImageEngineModelFamily.SDXL, ImageEngineModelVariant.DMD2_ALT,
            8, 1.0, false, ImageEngineSchedulerAlgorithm.LCM, 1024, 1024,
            ImageEngineTokenizerBackend.TOKENIZERS_CPP, ImageEngineVaeScalingLocation.HOST_BEFORE_GRAPH, 0.13025,
            clip2PadRule = ImageEngineClipPadRule.ZERO
        ),
        "illustrious_v16_qnn228" to ExpectedImageProfile(
            "community.sdxl.base.qnn228", ImageEngineModelFamily.SDXL, ImageEngineModelVariant.SDXL_BASE,
            30, 7.0, true, ImageEngineSchedulerAlgorithm.DPMPP_2M, 1024, 1024,
            ImageEngineTokenizerBackend.TOKENIZERS_CPP, ImageEngineVaeScalingLocation.HOST_BEFORE_GRAPH, 0.13025,
            clip2PadRule = ImageEngineClipPadRule.ZERO
        ),
        "illustrious_v16_dmd2_qnn228" to ExpectedImageProfile(
            "community.sdxl.dmd2-lcm.qnn228", ImageEngineModelFamily.SDXL, ImageEngineModelVariant.DMD2_ALT,
            8, 1.0, false, ImageEngineSchedulerAlgorithm.LCM, 1024, 1024,
            ImageEngineTokenizerBackend.TOKENIZERS_CPP, ImageEngineVaeScalingLocation.HOST_BEFORE_GRAPH, 0.13025,
            clip2PadRule = ImageEngineClipPadRule.ZERO
        ),
        "qualcomm_sd15_gen5_qnn" to ExpectedImageProfile(
            "qualcomm.sd15.gen5.qnn245", ImageEngineModelFamily.SD15, ImageEngineModelVariant.STANDARD,
            20, 7.5, true, ImageEngineSchedulerAlgorithm.EULER, 512, 512,
            ImageEngineTokenizerBackend.TOKENIZERS_CPP, ImageEngineVaeScalingLocation.GRAPH_INTERNAL, 0.18215
        ),
        "qualcomm_sd21_gen5_qnn" to ExpectedImageProfile(
            "qualcomm.sd21.gen5.qnn245", ImageEngineModelFamily.SD21, ImageEngineModelVariant.SD21,
            20, 7.5, true, ImageEngineSchedulerAlgorithm.DDIM, 512, 512,
            ImageEngineTokenizerBackend.TOKENIZERS_CPP, ImageEngineVaeScalingLocation.GRAPH_INTERNAL, 0.18215,
            clip1PadRule = ImageEngineClipPadRule.ZERO
        ),
        "qualcomm_controlnet_canny_gen5_qnn" to ExpectedImageProfile(
            "qualcomm.controlnet-canny.gen5.qnn245", ImageEngineModelFamily.SD15,
            ImageEngineModelVariant.CONTROLNET_CANNY, 20, 7.5, true, ImageEngineSchedulerAlgorithm.EULER,
            512, 512, ImageEngineTokenizerBackend.TOKENIZERS_CPP,
            ImageEngineVaeScalingLocation.GRAPH_INTERNAL, 0.18215,
            task = ImageEngineTask.CONTROL_IMAGE
        ),
        "sd15_mnn_512_quality" to ExpectedImageProfile(
            "mnn.sd15.official.512", ImageEngineModelFamily.SD15, ImageEngineModelVariant.STANDARD,
            20, 7.0, true, ImageEngineSchedulerAlgorithm.DPMPP_2M, 512, 512,
            ImageEngineTokenizerBackend.MNN_MTOK, ImageEngineVaeScalingLocation.HOST_BEFORE_GRAPH, 0.18215,
            clip1PadRule = ImageEngineClipPadRule.EOS
        ),
        "anythingv5_mnn" to ExpectedImageProfile(
            "mnn.sd15.community.512", ImageEngineModelFamily.SD15, ImageEngineModelVariant.STANDARD,
            20, 7.0, true, ImageEngineSchedulerAlgorithm.DPMPP_2M, 512, 512,
            ImageEngineTokenizerBackend.TOKENIZERS_CPP, ImageEngineVaeScalingLocation.HOST_BEFORE_GRAPH, 0.18215
        ),
        "qteamix_mnn" to ExpectedImageProfile(
            "mnn.sd15.community.512", ImageEngineModelFamily.SD15, ImageEngineModelVariant.STANDARD,
            20, 7.0, true, ImageEngineSchedulerAlgorithm.DPMPP_2M, 512, 512,
            ImageEngineTokenizerBackend.TOKENIZERS_CPP, ImageEngineVaeScalingLocation.HOST_BEFORE_GRAPH, 0.18215
        ),
        "absolutereality_mnn" to ExpectedImageProfile(
            "mnn.sd15.community.512", ImageEngineModelFamily.SD15, ImageEngineModelVariant.STANDARD,
            20, 7.0, true, ImageEngineSchedulerAlgorithm.DPMPP_2M, 512, 512,
            ImageEngineTokenizerBackend.TOKENIZERS_CPP, ImageEngineVaeScalingLocation.HOST_BEFORE_GRAPH, 0.18215
        ),
        "cuteyukimix_mnn" to ExpectedImageProfile(
            "mnn.sd15.community.512", ImageEngineModelFamily.SD15, ImageEngineModelVariant.STANDARD,
            20, 7.0, true, ImageEngineSchedulerAlgorithm.DPMPP_2M, 512, 512,
            ImageEngineTokenizerBackend.TOKENIZERS_CPP, ImageEngineVaeScalingLocation.HOST_BEFORE_GRAPH, 0.18215
        ),
        "chilloutmix_mnn" to ExpectedImageProfile(
            "mnn.sd15.community.512", ImageEngineModelFamily.SD15, ImageEngineModelVariant.STANDARD,
            20, 7.0, true, ImageEngineSchedulerAlgorithm.DPMPP_2M, 512, 512,
            ImageEngineTokenizerBackend.TOKENIZERS_CPP, ImageEngineVaeScalingLocation.HOST_BEFORE_GRAPH, 0.18215
        ),
        "mnn_sana_edit_v2" to ExpectedImageProfile(
            "mnn.sana-edit.v2", ImageEngineModelFamily.SANA, ImageEngineModelVariant.SANA_EDIT,
            10, 4.5, true, ImageEngineSchedulerAlgorithm.FLOW_MATCH, 512, 512,
            ImageEngineTokenizerBackend.MNN_MTOK, ImageEngineVaeScalingLocation.RUNTIME_NATIVE, 1.0,
            task = ImageEngineTask.IMAGE_EDIT,
            tokenizerMaxLength = 256,
            clip1PadRule = ImageEngineClipPadRule.MODEL_DECLARED
        ),
        "sd_turbo_512_experimental" to ExpectedImageProfile(
            "sdcpp.sd-turbo", ImageEngineModelFamily.SD_TURBO, ImageEngineModelVariant.SD_TURBO,
            4, 1.0, false, ImageEngineSchedulerAlgorithm.EULER_A, 512, 512,
            ImageEngineTokenizerBackend.SDCPP_NATIVE, ImageEngineVaeScalingLocation.RUNTIME_NATIVE, 1.0
        ),
        "z_image_turbo_q4" to ExpectedImageProfile(
            "sdcpp.z-image-turbo", ImageEngineModelFamily.Z_IMAGE, ImageEngineModelVariant.Z_IMAGE_TURBO,
            8, 1.0, false, ImageEngineSchedulerAlgorithm.FLOW_MATCH, 512, 512,
            ImageEngineTokenizerBackend.SDCPP_NATIVE, ImageEngineVaeScalingLocation.RUNTIME_NATIVE, 1.0,
            tokenizerMaxLength = 512
        ),
        "z_image_turbo_fp8" to ExpectedImageProfile(
            "sdcpp.z-image-turbo-fp8", ImageEngineModelFamily.Z_IMAGE, ImageEngineModelVariant.Z_IMAGE_TURBO,
            8, 1.0, false, ImageEngineSchedulerAlgorithm.FLOW_MATCH, 1024, 1024,
            ImageEngineTokenizerBackend.SDCPP_NATIVE, ImageEngineVaeScalingLocation.RUNTIME_NATIVE, 1.0,
            tokenizerMaxLength = 512
        ),
        "flux2_klein_4b_q4" to ExpectedImageProfile(
            "sdcpp.flux2-klein", ImageEngineModelFamily.FLUX, ImageEngineModelVariant.FLUX2_KLEIN,
            4, 1.0, false, ImageEngineSchedulerAlgorithm.FLOW_MATCH, 1024, 1024,
            ImageEngineTokenizerBackend.SDCPP_NATIVE, ImageEngineVaeScalingLocation.RUNTIME_NATIVE, 1.0,
            tokenizerMaxLength = 512
        ),
        "flux2_klein_9b_q4" to ExpectedImageProfile(
            "sdcpp.flux2-klein-9b", ImageEngineModelFamily.FLUX, ImageEngineModelVariant.FLUX2_KLEIN,
            4, 1.0, false, ImageEngineSchedulerAlgorithm.FLOW_MATCH, 1024, 1024,
            ImageEngineTokenizerBackend.SDCPP_NATIVE, ImageEngineVaeScalingLocation.RUNTIME_NATIVE, 1.0,
            tokenizerMaxLength = 512
        ),
        "flux3_klein" to ExpectedImageProfile(
            "sdcpp.flux3-klein", ImageEngineModelFamily.FLUX, ImageEngineModelVariant.FLUX3_KLEIN,
            4, 1.0, false, ImageEngineSchedulerAlgorithm.FLOW_MATCH, 1024, 1024,
            ImageEngineTokenizerBackend.SDCPP_NATIVE, ImageEngineVaeScalingLocation.RUNTIME_NATIVE, 1.0,
            tokenizerMaxLength = 512
        ),
        "krea2_turbo" to ExpectedImageProfile(
            "sdcpp.krea2-turbo", ImageEngineModelFamily.FLUX, ImageEngineModelVariant.KREA_2,
            4, 1.0, false, ImageEngineSchedulerAlgorithm.FLOW_MATCH, 1024, 1024,
            ImageEngineTokenizerBackend.SDCPP_NATIVE, ImageEngineVaeScalingLocation.RUNTIME_NATIVE, 1.0,
            tokenizerMaxLength = 512
        ),
        "qwen_image_21_turbo" to ExpectedImageProfile(
            "sdcpp.qwen-image-2.1-turbo", ImageEngineModelFamily.QWEN_IMAGE, ImageEngineModelVariant.QWEN_IMAGE_21,
            8, 1.0, false, ImageEngineSchedulerAlgorithm.FLOW_MATCH, 1024, 1024,
            ImageEngineTokenizerBackend.SDCPP_NATIVE, ImageEngineVaeScalingLocation.RUNTIME_NATIVE, 1.0,
            tokenizerMaxLength = 512,
            clip1PadRule = ImageEngineClipPadRule.MODEL_DECLARED
        ),
        "qwen_image_21_fp8" to ExpectedImageProfile(
            "sdcpp.qwen-image-2.1-fp8", ImageEngineModelFamily.QWEN_IMAGE, ImageEngineModelVariant.QWEN_IMAGE_21,
            20, 4.0, true, ImageEngineSchedulerAlgorithm.FLOW_MATCH, 1024, 1024,
            ImageEngineTokenizerBackend.SDCPP_NATIVE, ImageEngineVaeScalingLocation.RUNTIME_NATIVE, 1.0,
            tokenizerMaxLength = 512,
            clip1PadRule = ImageEngineClipPadRule.MODEL_DECLARED
        ),
        "qwen_image_21_dmd2_2step_q4" to ExpectedImageProfile(
            "qi21.qwen-image-2.1.dmd2.q4", ImageEngineModelFamily.QWEN_IMAGE, ImageEngineModelVariant.QWEN_IMAGE_21,
            2, 1.0, false, ImageEngineSchedulerAlgorithm.FLOW_MATCH, 512, 512,
            ImageEngineTokenizerBackend.MNN_QWEN_IMAGE, ImageEngineVaeScalingLocation.RUNTIME_NATIVE, 1.0,
            tokenizerMaxLength = 512,
            clip1PadRule = ImageEngineClipPadRule.MODEL_DECLARED
        ),
        "qwen_image_21_dmd2_2step_q8" to ExpectedImageProfile(
            "qi21.qwen-image-2.1.dmd2.q8", ImageEngineModelFamily.QWEN_IMAGE, ImageEngineModelVariant.QWEN_IMAGE_21,
            2, 1.0, false, ImageEngineSchedulerAlgorithm.FLOW_MATCH, 512, 512,
            ImageEngineTokenizerBackend.MNN_QWEN_IMAGE, ImageEngineVaeScalingLocation.RUNTIME_NATIVE, 1.0,
            tokenizerMaxLength = 512,
            clip1PadRule = ImageEngineClipPadRule.MODEL_DECLARED
        ),
        "qwen_image_21_mnn_opencl" to ExpectedImageProfile(
            "mnn.qwen-image-2.1.opencl", ImageEngineModelFamily.QWEN_IMAGE, ImageEngineModelVariant.QWEN_IMAGE_21,
            20, 1.0, false, ImageEngineSchedulerAlgorithm.FLOW_MATCH, 512, 512,
            ImageEngineTokenizerBackend.MNN_QWEN_IMAGE, ImageEngineVaeScalingLocation.RUNTIME_NATIVE, 1.0,
            tokenizerMaxLength = 512,
            clip1PadRule = ImageEngineClipPadRule.MODEL_DECLARED
        ),
        "qwen_image_21_q4_k_m" to ExpectedImageProfile(
            "sdcpp.qwen-image-2.1", ImageEngineModelFamily.QWEN_IMAGE, ImageEngineModelVariant.QWEN_IMAGE_21,
            20, 6.0, true, ImageEngineSchedulerAlgorithm.FLOW_MATCH, 512, 512,
            ImageEngineTokenizerBackend.SDCPP_NATIVE, ImageEngineVaeScalingLocation.RUNTIME_NATIVE, 1.0,
            tokenizerMaxLength = 512,
            clip1PadRule = ImageEngineClipPadRule.MODEL_DECLARED
        ),
        "qwen_image_2512_q2" to ExpectedImageProfile(
            "sdcpp.qwen-image", ImageEngineModelFamily.QWEN_IMAGE, ImageEngineModelVariant.QWEN_IMAGE,
            40, 2.5, true, ImageEngineSchedulerAlgorithm.FLOW_MATCH, 1024, 1024,
            ImageEngineTokenizerBackend.SDCPP_NATIVE, ImageEngineVaeScalingLocation.RUNTIME_NATIVE, 1.0,
            tokenizerMaxLength = 512
        ),
        "longcat_image_q4" to ExpectedImageProfile(
            "sdcpp.longcat-image", ImageEngineModelFamily.LONGCAT_IMAGE, ImageEngineModelVariant.LONGCAT_IMAGE,
            20, 5.0, true, ImageEngineSchedulerAlgorithm.FLOW_MATCH, 1024, 1024,
            ImageEngineTokenizerBackend.SDCPP_NATIVE, ImageEngineVaeScalingLocation.RUNTIME_NATIVE, 1.0,
            tokenizerMaxLength = 512
        ),
        "ernie_image_turbo_q3" to ExpectedImageProfile(
            "sdcpp.ernie-image-turbo", ImageEngineModelFamily.ERNIE_IMAGE, ImageEngineModelVariant.ERNIE_IMAGE_TURBO,
            8, 1.0, false, ImageEngineSchedulerAlgorithm.FLOW_MATCH, 1024, 1024,
            ImageEngineTokenizerBackend.SDCPP_NATIVE, ImageEngineVaeScalingLocation.RUNTIME_NATIVE, 1.0,
            tokenizerMaxLength = 512
        ),
        "ernie_image_q3" to ExpectedImageProfile(
            "sdcpp.ernie-image", ImageEngineModelFamily.ERNIE_IMAGE, ImageEngineModelVariant.ERNIE_IMAGE,
            28, 5.0, true, ImageEngineSchedulerAlgorithm.FLOW_MATCH, 1024, 1024,
            ImageEngineTokenizerBackend.SDCPP_NATIVE, ImageEngineVaeScalingLocation.RUNTIME_NATIVE, 1.0,
            tokenizerMaxLength = 512
        ),
        "hidream_o1_image_q4" to ExpectedImageProfile(
            "sdcpp.hidream-o1-image", ImageEngineModelFamily.HIDREAM_O1, ImageEngineModelVariant.HIDREAM_O1,
            50, 5.0, true, ImageEngineSchedulerAlgorithm.FLOW_MATCH, 1024, 1024,
            ImageEngineTokenizerBackend.SDCPP_NATIVE, ImageEngineVaeScalingLocation.RUNTIME_NATIVE, 1.0,
            tokenizerMaxLength = 512
        ),
        "ovis_image_7b_q4" to ExpectedImageProfile(
            "sdcpp.ovis-image-7b", ImageEngineModelFamily.OVIS_IMAGE, ImageEngineModelVariant.OVIS_IMAGE,
            20, 5.0, true, ImageEngineSchedulerAlgorithm.FLOW_MATCH, 1024, 1024,
            ImageEngineTokenizerBackend.SDCPP_NATIVE, ImageEngineVaeScalingLocation.RUNTIME_NATIVE, 1.0,
            tokenizerMaxLength = 512
        ),
        "chroma1_hd_q4" to ExpectedImageProfile(
            "sdcpp.chroma1-hd", ImageEngineModelFamily.CHROMA, ImageEngineModelVariant.CHROMA1_HD,
            28, 4.0, true, ImageEngineSchedulerAlgorithm.FLOW_MATCH, 1024, 1024,
            ImageEngineTokenizerBackend.SDCPP_NATIVE, ImageEngineVaeScalingLocation.RUNTIME_NATIVE, 1.0,
            tokenizerMaxLength = 512
        ),
        "chroma1_radiance_q4" to ExpectedImageProfile(
            "sdcpp.chroma1-radiance", ImageEngineModelFamily.CHROMA, ImageEngineModelVariant.CHROMA1_RADIANCE,
            28, 4.0, true, ImageEngineSchedulerAlgorithm.FLOW_MATCH, 1024, 1024,
            ImageEngineTokenizerBackend.SDCPP_NATIVE, ImageEngineVaeScalingLocation.RUNTIME_NATIVE, 1.0,
            tokenizerMaxLength = 512
        ),
        "z_image_base_q4" to ExpectedImageProfile(
            "sdcpp.z-image-base", ImageEngineModelFamily.Z_IMAGE, ImageEngineModelVariant.Z_IMAGE_BASE,
            30, 4.0, true, ImageEngineSchedulerAlgorithm.FLOW_MATCH, 1024, 1024,
            ImageEngineTokenizerBackend.SDCPP_NATIVE, ImageEngineVaeScalingLocation.RUNTIME_NATIVE, 1.0,
            tokenizerMaxLength = 512
        ),
        "qwen_image_edit_2511_q2" to ExpectedImageProfile(
            "sdcpp.qwen-image-edit-2511", ImageEngineModelFamily.QWEN_IMAGE, ImageEngineModelVariant.QWEN_IMAGE_EDIT,
            20, 2.5, true, ImageEngineSchedulerAlgorithm.FLOW_MATCH, 1024, 1024,
            ImageEngineTokenizerBackend.SDCPP_NATIVE, ImageEngineVaeScalingLocation.RUNTIME_NATIVE, 1.0,
            tokenizerMaxLength = 512
        ),
        "flux1_schnell_q4" to ExpectedImageProfile(
            "sdcpp.flux1-schnell", ImageEngineModelFamily.FLUX, ImageEngineModelVariant.FLUX1_SCHNELL,
            4, 1.0, false, ImageEngineSchedulerAlgorithm.FLOW_MATCH, 1024, 1024,
            ImageEngineTokenizerBackend.SDCPP_NATIVE, ImageEngineVaeScalingLocation.RUNTIME_NATIVE, 1.0,
            tokenizerMaxLength = 512
        ),
        "flux1_dev_q4" to ExpectedImageProfile(
            "sdcpp.flux1-dev", ImageEngineModelFamily.FLUX, ImageEngineModelVariant.FLUX1_DEV,
            20, 1.0, false, ImageEngineSchedulerAlgorithm.FLOW_MATCH, 1024, 1024,
            ImageEngineTokenizerBackend.SDCPP_NATIVE, ImageEngineVaeScalingLocation.RUNTIME_NATIVE, 1.0,
            tokenizerMaxLength = 512
        ),
        "flux1_krea_dev_q4" to ExpectedImageProfile(
            "sdcpp.flux1-krea-dev", ImageEngineModelFamily.FLUX, ImageEngineModelVariant.FLUX1_KREA,
            28, 1.0, false, ImageEngineSchedulerAlgorithm.FLOW_MATCH, 1024, 1024,
            ImageEngineTokenizerBackend.SDCPP_NATIVE, ImageEngineVaeScalingLocation.RUNTIME_NATIVE, 1.0,
            tokenizerMaxLength = 512
        ),
        "flux1_kontext_dev_q4" to ExpectedImageProfile(
            "sdcpp.flux1-kontext-dev", ImageEngineModelFamily.FLUX, ImageEngineModelVariant.FLUX1_KONTEXT,
            20, 1.0, false, ImageEngineSchedulerAlgorithm.FLOW_MATCH, 1024, 1024,
            ImageEngineTokenizerBackend.SDCPP_NATIVE, ImageEngineVaeScalingLocation.RUNTIME_NATIVE, 1.0,
            tokenizerMaxLength = 512
        ),
        "sd35_medium_q4" to ExpectedImageProfile(
            "sdcpp.sd35-medium", ImageEngineModelFamily.SD3, ImageEngineModelVariant.SD35_MEDIUM,
            28, 4.5, true, ImageEngineSchedulerAlgorithm.FLOW_MATCH, 1024, 1024,
            ImageEngineTokenizerBackend.SDCPP_NATIVE, ImageEngineVaeScalingLocation.RUNTIME_NATIVE, 1.0,
            tokenizerMaxLength = 512
        ),
        "sd35_large_turbo_q4" to ExpectedImageProfile(
            "sdcpp.sd35-large-turbo", ImageEngineModelFamily.SD3, ImageEngineModelVariant.SD35_LARGE_TURBO,
            4, 1.0, false, ImageEngineSchedulerAlgorithm.FLOW_MATCH, 1024, 1024,
            ImageEngineTokenizerBackend.SDCPP_NATIVE, ImageEngineVaeScalingLocation.RUNTIME_NATIVE, 1.0,
            tokenizerMaxLength = 512
        ),
        "anima_preview_q4" to ExpectedImageProfile(
            "sdcpp.anima-preview", ImageEngineModelFamily.ANIMA, ImageEngineModelVariant.ANIMA_PREVIEW,
            8, 6.0, true, ImageEngineSchedulerAlgorithm.EULER, 512, 512,
            ImageEngineTokenizerBackend.SDCPP_NATIVE, ImageEngineVaeScalingLocation.RUNTIME_NATIVE, 1.0,
            tokenizerMaxLength = 512,
            clip1PadRule = ImageEngineClipPadRule.MODEL_DECLARED
        )
    )

    private fun expectedNegativePrompt(id: String): String? = when (id) {
        "cyberrealistic_sd15_qnn228",
        "realisticvisionhyper_sd15_qnn228",
        "absolutereality_qnn228",
        "chilloutmix_qnn228",
        "absolutereality_mnn",
        "chilloutmix_mnn" -> RecommendedImageDefaults.PHOTO_NEGATIVE_PROMPT
        "dreamshaper_sd15_qnn228",
        "qualcomm_sd15_gen5_qnn",
        "qualcomm_sd21_gen5_qnn",
        "qualcomm_controlnet_canny_gen5_qnn",
        "sd15_mnn_512_quality" -> RecommendedImageDefaults.SD15_NEGATIVE_PROMPT
        "meinamix_sd15_qnn228",
        "anythingv5_qnn228",
        "qteamix_qnn228",
        "cuteyukimix_qnn228",
        "anythingv5_mnn",
        "qteamix_mnn",
        "cuteyukimix_mnn" -> RecommendedImageDefaults.ANIME_NEGATIVE_PROMPT
        "animagine_xl_v4_qnn228",
        "illustrious_v16_qnn228" -> RecommendedImageDefaults.ANIMAGINE_XL_NEGATIVE_PROMPT
        "sdxl_base_qnn228" -> RecommendedImageDefaults.SDXL_NEGATIVE_PROMPT
        "cyberrealisticxl_qnn228" -> RecommendedImageDefaults.CYBERREALISTIC_XL_NEGATIVE_PROMPT
        "mnn_sana_edit_v2" -> RecommendedImageDefaults.EDIT_NEGATIVE_PROMPT
        "qwen_image_21_q4_k_m",
        "qwen_image_21_fp8" -> ""
        "qwen_image_2512_q2",
        "qwen_image_edit_2511_q2" -> RecommendedImageDefaults.QWEN_IMAGE_2512_NEGATIVE_PROMPT
        "longcat_image_q4" -> RecommendedImageDefaults.LONGCAT_IMAGE_NEGATIVE_PROMPT
        "ernie_image_q3",
        "hidream_o1_image_q4",
        "ovis_image_7b_q4",
        "chroma1_hd_q4",
        "chroma1_radiance_q4",
        "z_image_base_q4",
        "anima_preview_q4" -> ""
        "sd35_medium_q4" -> RecommendedImageDefaults.SDXL_NEGATIVE_PROMPT
        in conditionalOnlyImageIds -> null
        else -> error("Missing expected image negative-prompt contract for $id")
    }

    private fun remote(name: String): RemoteModelFile = RemoteModelFile(
        repoId = "owner/model",
        revision = "master",
        path = name,
        name = name,
        downloadUrl = "https://example.com/$name"
    )
}
