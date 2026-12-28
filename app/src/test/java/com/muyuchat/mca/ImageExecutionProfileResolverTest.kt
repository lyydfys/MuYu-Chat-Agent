package com.muyuchat.mca

import com.muyuchat.core.download.ImageEngineBundleComponentRole
import com.muyuchat.core.download.ModelScopeClient
import com.muyuchat.core.download.ModelScopeRecommendedKind
import com.muyuchat.core.download.RecommendedImageDefaults
import java.io.File
import java.nio.file.Files
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageExecutionProfileResolverTest {
    private val pinnedMigratableQnnIds = linkedSetOf(
        "cyberrealistic_sd15_qnn228",
        "realisticvisionhyper_sd15_qnn228",
        "dreamshaper_sd15_qnn228",
        "meinamix_sd15_qnn228",
        "qualcomm_sd15_gen5_qnn",
        "qualcomm_sd21_gen5_qnn",
        "qualcomm_controlnet_canny_gen5_qnn",
        "sdxl_base_qnn228",
        "realismsdxl_dmd2_alt_qnn228",
        "animagine_xl_v4_qnn228",
        "cyberrealisticxl_qnn228",
        "sd_turbo_512_experimental"
    )

    @Test
    fun `all recommendation ids resolve to their target profiles`() {
        val expected = linkedMapOf(
            "cyberrealistic_sd15_qnn228" to "community.sd15.qnn228",
            "realisticvisionhyper_sd15_qnn228" to "community.sd15.hyper.qnn228",
            "dreamshaper_sd15_qnn228" to "community.sd15.legacy-fp32.qnn228",
            "meinamix_sd15_qnn228" to "community.sd15.legacy-fp32.qnn228",
            "anythingv5_qnn228" to "community.sd15.qnn228",
            "qteamix_qnn228" to "community.sd15.qnn228",
            "absolutereality_qnn228" to "community.sd15.qnn228",
            "cuteyukimix_qnn228" to "community.sd15.qnn228",
            "chilloutmix_qnn228" to "community.sd15.qnn228",
            "sdxl_base_qnn228" to "community.sdxl.base.qnn228",
            "realismsdxl_dmd2_alt_qnn228" to "community.sdxl.dmd2-alt.qnn228",
            "animagine_xl_v4_qnn228" to "community.sdxl.base.qnn228",
            "cyberrealisticxl_qnn228" to "community.sdxl.base.qnn228",
            "cyberrealisticxl_dmd2_qnn228" to "community.sdxl.dmd2-lcm.qnn228",
            "illustrious_v16_qnn228" to "community.sdxl.base.qnn228",
            "illustrious_v16_dmd2_qnn228" to "community.sdxl.dmd2-lcm.qnn228",
            "qualcomm_sd15_gen5_qnn" to "qualcomm.sd15.gen5.qnn245",
            "qualcomm_sd21_gen5_qnn" to "qualcomm.sd21.gen5.qnn245",
            "qualcomm_controlnet_canny_gen5_qnn" to "qualcomm.controlnet-canny.gen5.qnn245",
            "sd15_mnn_512_quality" to "mnn.sd15.official.512",
            "anythingv5_mnn" to "mnn.sd15.community.512",
            "qteamix_mnn" to "mnn.sd15.community.512",
            "absolutereality_mnn" to "mnn.sd15.community.512",
            "cuteyukimix_mnn" to "mnn.sd15.community.512",
            "chilloutmix_mnn" to "mnn.sd15.community.512",
            "mnn_sana_edit_v2" to "mnn.sana-edit.v2",
            "sd_turbo_512_experimental" to "sdcpp.sd-turbo",
            "z_image_turbo_q4" to "sdcpp.z-image-turbo",
            "z_image_turbo_fp8" to "sdcpp.z-image-turbo-fp8",
            "flux2_klein_4b_q4" to "sdcpp.flux2-klein",
            "flux2_klein_9b_q4" to "sdcpp.flux2-klein-9b",
            "flux3_klein" to "sdcpp.flux3-klein",
            "krea2_turbo" to "sdcpp.krea2-turbo",
            "qwen_image_2512_q2" to "sdcpp.qwen-image",
            "qwen_image_21_q4_k_m" to "sdcpp.qwen-image-2.1",
            "qwen_image_21_turbo" to "sdcpp.qwen-image-2.1-turbo",
            "qwen_image_21_fp8" to "sdcpp.qwen-image-2.1-fp8",
            "qwen_image_21_mnn_opencl" to "mnn.qwen-image-2.1.opencl",
            "qwen_image_21_dmd2_2step_q4" to "qi21.qwen-image-2.1.dmd2.q4",
            "qwen_image_21_dmd2_2step_q8" to "qi21.qwen-image-2.1.dmd2.q8",
            "longcat_image_q4" to "sdcpp.longcat-image",
            "ernie_image_turbo_q3" to "sdcpp.ernie-image-turbo",
            "ernie_image_q3" to "sdcpp.ernie-image",
            "hidream_o1_image_q4" to "sdcpp.hidream-o1-image",
            "ovis_image_7b_q4" to "sdcpp.ovis-image-7b",
            "chroma1_hd_q4" to "sdcpp.chroma1-hd",
            "chroma1_radiance_q4" to "sdcpp.chroma1-radiance",
            "z_image_base_q4" to "sdcpp.z-image-base",
            "qwen_image_edit_2511_q2" to "sdcpp.qwen-image-edit-2511",
            "flux1_schnell_q4" to "sdcpp.flux1-schnell",
            "flux1_dev_q4" to "sdcpp.flux1-dev",
            "flux1_krea_dev_q4" to "sdcpp.flux1-krea-dev",
            "flux1_kontext_dev_q4" to "sdcpp.flux1-kontext-dev",
            "sd35_medium_q4" to "sdcpp.sd35-medium",
            "sd35_large_turbo_q4" to "sdcpp.sd35-large-turbo",
            "anima_preview_q4" to "sdcpp.anima-preview"
        )

        assertEquals(expected.keys, ImageExecutionProfileResolver.builtInTargets.map { it.recommendationId }.toSet())
        expected.forEach { (recommendationId, profileId) ->
            val resolution = resolve(recommendationId = recommendationId)
            assertEquals(profileId, resolution.profile.profileId)
            assertEquals(FINGERPRINT, resolution.profile.modelFingerprint)
            assertEquals(ImageProfileSource.BUILT_IN, resolution.profile.provenance.primarySource)
            assertTrue(resolution.validation.valid)
            assertFalse(resolution.deviceAdmissionRestricted)
        }
    }

    @Test
    fun `all catalog profiles match runtime and legacy execution contracts`() {
        val models = ModelScopeClient().recommendedModels()
            .filter { it.kind == ModelScopeRecommendedKind.IMAGE }
            .filter { it.imageEngineBundle != null }

        assertEquals(56, models.size)
        models.forEach { model ->
            val catalogProfile = requireNotNull(
                materializeDownloadedImageExecutionProfile(
                    bundle = requireNotNull(model.imageEngineBundle),
                    modelFingerprint = FINGERPRINT
                )
            )
            val fallbackProfile = resolve(model.id).profile
            val legacyProfile = requireNotNull(
                ImageExecutionProfileResolver.legacyBuiltInProfileForCompatibility(
                    recommendationId = model.id,
                    modelFingerprint = FINGERPRINT
                )
            )

            assertEquals(
                "${model.id} runtime resolution drifted from its catalog profile",
                catalogProfile.copy(provenance = fallbackProfile.provenance),
                fallbackProfile
            )
            // Legacy templates predate install-time component pins. They must retain the same
            // executable semantics without claiming hashes that were not observed in the old
            // package, while the catalog materialization above remains fully pin-bound.
            assertTrue(legacyProfile.tokenizer.assets.isEmpty())
            assertEquals(
                "${model.id} legacy compatibility template drifted from its catalog profile",
                catalogProfile.copy(
                    provenance = legacyProfile.provenance,
                    tokenizer = catalogProfile.tokenizer.copy(assets = emptyList()),
                    // Legacy profiles intentionally keep their historical ten-step
                    // validation floor.  Install-time catalog profiles expose the
                    // four-step semantic smoke floor used by current QNN packages.
                    scheduler = catalogProfile.scheduler.copy(
                        minSteps = legacyProfile.scheduler.minSteps
                    )
                ),
                legacyProfile
            )
        }
    }

    @Test
    fun `every fixed recommended image profile fixes capabilities to its configured default size`() {
        val dynamicRecommendedIds = setOf(
            "qwen_image_21_mnn_opencl",
            "qwen_image_21_dmd2_2step_q4",
            "qwen_image_21_dmd2_2step_q8",
            "qwen_image_21_q4_k_m",
            "qwen_image_21_turbo",
            "qwen_image_21_fp8",
            "anima_preview_q4",
            "sd_turbo_512_experimental",
            "z_image_turbo_q4",
            "z_image_turbo_fp8",
            "flux2_klein_4b_q4",
            "flux2_klein_9b_q4",
            "flux3_klein",
            "krea2_turbo",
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
            "sd35_large_turbo_q4"
        )
        ModelScopeClient().recommendedModels()
            .filter { it.kind == ModelScopeRecommendedKind.IMAGE }
            .filter { it.imageEngineBundle != null }
            .filterNot { it.id in dynamicRecommendedIds }
            .forEach { model ->
                val profile = resolve(model.id).profile
                assertEquals("${model.id} fixed width", profile.defaults.width, profile.capabilities.minWidth)
                assertEquals("${model.id} fixed width max", profile.defaults.width, profile.capabilities.maxWidth)
                assertEquals("${model.id} fixed height", profile.defaults.height, profile.capabilities.minHeight)
                assertEquals("${model.id} fixed height max", profile.defaults.height, profile.capabilities.maxHeight)
            }
    }

    @Test
    fun `every stable diffusion cpp recommended profile unlocks dynamic multi aspect ratio bounds`() {
        val sdcppIds = listOf(
            "sd_turbo_512_experimental",
            "z_image_turbo_q4",
            "z_image_turbo_fp8",
            "flux2_klein_4b_q4",
            "flux2_klein_9b_q4",
            "flux3_klein",
            "krea2_turbo",
            "qwen_image_2512_q2",
            "longcat_image_q4",
            "anima_preview_q4",
            "qwen_image_21_q4_k_m",
            "qwen_image_21_turbo",
            "qwen_image_21_fp8",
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
            "sd35_large_turbo_q4"
        )
        sdcppIds.forEach { id ->
            val defaultProfile = resolve(id).profile
            val expectedMax = if (id == "anima_preview_q4") 1_024 else 1_536
            assertEquals("$id minWidth", 256, defaultProfile.capabilities.minWidth)
            assertEquals("$id maxWidth", expectedMax, defaultProfile.capabilities.maxWidth)
            assertEquals("$id minHeight", 256, defaultProfile.capabilities.minHeight)
            assertEquals("$id maxHeight", expectedMax, defaultProfile.capabilities.maxHeight)
            val expectedMultiple = if (id in setOf("qwen_image_21_q4_k_m", "qwen_image_21_turbo", "qwen_image_21_fp8")) 32 else 64
            assertEquals("$id widthMultiple", expectedMultiple, defaultProfile.capabilities.widthMultiple)
            assertEquals("$id heightMultiple", expectedMultiple, defaultProfile.capabilities.heightMultiple)

            val portrait = ImageExecutionProfileResolver.resolve(
                input(
                    recommendationId = id,
                    userOverrides = ImageGenerationOverrides(width = 768, height = 1_024)
                )
            )
            assertTrue("$id portrait resolution should be valid", portrait.validation.valid)
            assertEquals(768, portrait.profile.defaults.width)
            assertEquals(1_024, portrait.profile.defaults.height)
            assertEquals(
                listOf(1, portrait.profile.latent.channels, 1_024 / portrait.profile.latent.downsampleFactor, 768 / portrait.profile.latent.downsampleFactor),
                portrait.profile.latent.initialShape
            )
            if (portrait.profile.vae.outputLayout in setOf(ImageTensorLayout.NCHW, ImageTensorLayout.BCHW)) {
                assertEquals(listOf(1, 3, 1_024, 768), portrait.profile.vae.outputShape)
            }
        }
    }

    @Test
    fun `qwen image profile exposes bounded dynamic capability range`() {
        val profile = resolve("qwen_image_21_mnn_opencl").profile
        assertEquals(256, profile.capabilities.minWidth)
        assertEquals(672, profile.capabilities.maxWidth)
        assertEquals(256, profile.capabilities.minHeight)
        assertEquals(672, profile.capabilities.maxHeight)
        assertEquals(32, profile.capabilities.widthMultiple)
        assertEquals(32, profile.capabilities.heightMultiple)
    }

    @Test
    fun `all catalog primary fingerprints recover their exact profile despite a stale card id`() {
        val models = ModelScopeClient().recommendedModels()
            .filter { it.kind == ModelScopeRecommendedKind.IMAGE }
            .filter { it.imageEngineBundle != null }

        assertEquals(56, models.size)
        models.forEach { model ->
            val bundle = requireNotNull(model.imageEngineBundle)
            val primary = bundle.requiredComponents.first {
                it.role == ImageEngineBundleComponentRole.DIFFUSION
            }
            val staleId = models.first { it.id != model.id }.id
            val resolution = ImageExecutionProfileResolver.resolve(
                input(
                    recommendationId = staleId,
                    fingerprint = requireNotNull(primary.sha256),
                    family = LocalImageModelFamily.CUSTOM,
                    recommendationEvidence = ImageRecommendationEvidence(
                        sourceRepositories = listOf(model.repoId),
                        artifactPaths = listOf(model.recommendedFileName)
                    )
                )
            )

            assertEquals(model.id, resolution.profile.provenance.recommendationId)
            assertEquals(bundle.executionProfile!!.profileId, resolution.profile.profileId)
        }
    }

    @Test
    fun `historical alias source repository and bundle artifacts recover exact profiles`() {
        val historicalAlias = ImageExecutionProfileResolver.resolve(
            input(recommendationId = "cyberrealistic-sd15-qnn228-8gen2")
        )
        assertEquals("community.sd15.qnn228", historicalAlias.profile.profileId)
        assertEquals(
            "cyberrealistic_sd15_qnn228",
            historicalAlias.profile.provenance.recommendationId
        )

        val sourceOnly = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = null,
                recommendationEvidence = ImageRecommendationEvidence(
                    sourceRepositories = listOf(
                        "hugging_face:Mr-J-369/RealisticVisionHyper-SD1.5-qnn2.28"
                    )
                )
            )
        )
        assertEquals("community.sd15.hyper.qnn228", sourceOnly.profile.profileId)

        val bundlePathOnly = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = null,
                recommendationEvidence = ImageRecommendationEvidence(
                    artifactPaths = listOf(
                        "/image_models/bundle-dreamshaper_sd15_qnn228/DreamShaperV8-qnn2.28-min.zip"
                    )
                )
            )
        )
        assertEquals("community.sd15.legacy-fp32.qnn228", bundlePathOnly.profile.profileId)

        val mirrorSource = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = null,
                recommendationEvidence = ImageRecommendationEvidence(
                    sourceRepositories = listOf(
                        "modelscope:lyydfys/MCA-QNN2.28-SD-Image-Models"
                    ),
                    artifactPaths = listOf("CyberRealistic_qnn2.28_8gen2.zip")
                )
            )
        )
        assertEquals("community.sd15.qnn228", mirrorSource.profile.profileId)
        assertEquals(
            "cyberrealistic_sd15_qnn228",
            mirrorSource.profile.provenance.recommendationId
        )

        val mirrorDreamShaper = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = null,
                recommendationEvidence = ImageRecommendationEvidence(
                    sourceRepositories = listOf(
                        "modelscope:lyydfys/MCA-QNN2.28-SD-Image-Models"
                    ),
                    artifactPaths = listOf("DreamShaperV8_qnn2.28_min.zip")
                )
            )
        )
        assertEquals("community.sd15.legacy-fp32.qnn228", mirrorDreamShaper.profile.profileId)
        assertEquals(7, mirrorDreamShaper.profile.profileRevision)

        assertFalse(shouldAttachCommunityQnnResolutionPatch(mirrorDreamShaper.profile))
        assertFalse(
            shouldAttachCommunityQnnResolutionPatch(
                resolve("meinamix_sd15_qnn228").profile
            )
        )
        assertTrue(
            shouldAttachCommunityQnnResolutionPatch(
                resolve("anythingv5_qnn228").profile
            )
        )
    }

    @Test
    fun `exact fingerprint outranks conflicting request and source while ambiguous repository needs artifact evidence`() {
        val conflictingRequest = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = "cyberrealistic_sd15_qnn228",
                fingerprint = "3f067a1b943cf162f2b8f8588f6cf5824bd5b4c7d1d88d87164b9ca123616549"
            )
        )
        assertEquals("sdcpp.sd-turbo", conflictingRequest.profile.profileId)
        assertEquals(
            "sd_turbo_512_experimental",
            conflictingRequest.profile.provenance.recommendationId
        )

        val fingerprintMatch = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = null,
                fingerprint = "3f067a1b943cf162f2b8f8588f6cf5824bd5b4c7d1d88d87164b9ca123616549",
                runtime = LocalImageRuntime.STABLE_DIFFUSION_CPP,
                family = LocalImageModelFamily.CUSTOM,
                recommendationEvidence = ImageRecommendationEvidence(
                    sourceRepositories = listOf("Mr-J-369/CyberRealistic_Final-SD1.5-qnn2.28")
                )
            )
        )
        assertEquals("sdcpp.sd-turbo", fingerprintMatch.profile.profileId)

        val ambiguousSource = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = null,
                family = LocalImageModelFamily.SDXL,
                recommendationEvidence = ImageRecommendationEvidence(
                    sourceRepositories = listOf("hugging_face:xororz/sdxl-qnn")
                )
            )
        )
        assertEquals(ImageProfileSource.GENERIC_FALLBACK, ambiguousSource.profile.provenance.primarySource)

        val disambiguated = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = null,
                family = LocalImageModelFamily.SDXL,
                recommendationEvidence = ImageRecommendationEvidence(
                    sourceRepositories = listOf("hugging_face:xororz/sdxl-qnn"),
                    artifactPaths = listOf("cyber_realistic_v10_qnn2.28_8gen3.zip")
                )
            )
        )
        assertEquals("community.sdxl.base.qnn228", disambiguated.profile.profileId)
        assertEquals("cyberrealisticxl_qnn228", disambiguated.profile.provenance.recommendationId)
    }

    @Test
    fun `exact repository and artifact evidence outrank stale aliases while conflicts use generic fallback`() {
        val models = ModelScopeClient().recommendedModels()
            .filter { it.kind == ModelScopeRecommendedKind.IMAGE }
        listOf(
            "qualcomm_sd21_gen5_qnn",
            "qualcomm_controlnet_canny_gen5_qnn"
        ).forEach { actualId ->
            val actual = models.single { it.id == actualId }
            val resolved = ImageExecutionProfileResolver.resolve(
                input(
                    recommendationId = "qualcomm_sd15_gen5_qnn",
                    fingerprint = OTHER_FINGERPRINT,
                    family = LocalImageModelFamily.CUSTOM,
                    recommendationEvidence = ImageRecommendationEvidence(
                        sourceRepositories = listOf(actual.repoId),
                        artifactPaths = listOf(actual.recommendedFileName)
                    )
                )
            )

            assertEquals(actualId, resolved.profile.provenance.recommendationId)
            assertEquals(actual.imageEngineBundle!!.executionProfile!!.profileId, resolved.profile.profileId)
        }

        val sd21 = models.single { it.id == "qualcomm_sd21_gen5_qnn" }
        val control = models.single { it.id == "qualcomm_controlnet_canny_gen5_qnn" }
        val conflict = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = "qualcomm_sd15_gen5_qnn",
                fingerprint = OTHER_FINGERPRINT,
                family = LocalImageModelFamily.SD15,
                recommendationEvidence = ImageRecommendationEvidence(
                    sourceRepositories = listOf(sd21.repoId),
                    artifactPaths = listOf(control.recommendedFileName)
                )
            )
        )

        assertEquals(ImageProfileSource.GENERIC_FALLBACK, conflict.profile.provenance.primarySource)
        assertNull(conflict.profile.provenance.recommendationId)
        assertNull(conflict.profile.provenance.recommendationRevision)
    }

    @Test
    fun `local model source restores recommendation profile even when imported family is custom`() {
        val root = Files.createTempDirectory("image-profile-source-identity").toFile()
        try {
            val modelContents = "sd-turbo-fixture"
            val modelFile = root.resolve("sd_turbo.safetensors")
            modelFile.writeText(modelContents)
            val model = LocalImageModelRecord(
                displayName = "Stable Diffusion Turbo",
                path = modelFile.absolutePath,
                fileName = "sd_turbo.safetensors",
                sizeBytes = modelFile.length(),
                sha256 = modelContents.sha256TestFingerprint(),
                runtime = LocalImageRuntime.STABLE_DIFFUSION_CPP,
                family = LocalImageModelFamily.CUSTOM,
                source = "modelscope:AI-ModelScope/sd-turbo",
                bundleRoot = root.absolutePath
            )
            val resolution = resolveLocalImageExecutionProfile(
                model = model,
                options = LocalImageGenerationOptions(),
                bundleRoot = root
            )

            assertEquals("sdcpp.sd-turbo", resolution.profile.profileId)
            assertEquals(LocalImageModelFamily.SD_TURBO, resolution.profile.family)
            assertEquals(ImageProfileSource.BUILT_IN, resolution.profile.provenance.primarySource)
            assertFalse(resolution.deviceAdmissionRestricted)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `pinned image packages retain their actual conditioning storage contracts`() {
        val cyber = resolve("cyberrealistic_sd15_qnn228").profile
        assertEquals(ImageEmbeddingDiskDataType.FP16, cyber.conditioning.diskDataType)
        assertEquals(ImageEmbeddingConversionStrategy.NONE, cyber.conditioning.conversionStrategy)

        listOf(
            "realisticvisionhyper_sd15_qnn228"
        ).forEach { id ->
            val profile = resolve(id).profile
            assertEquals(ImageEmbeddingDiskDataType.FP16, profile.conditioning.diskDataType)
            assertEquals(ImageEmbeddingConversionStrategy.NONE, profile.conditioning.conversionStrategy)
        }
        listOf(
            "dreamshaper_sd15_qnn228",
            "meinamix_sd15_qnn228"
        ).forEach { id ->
            val profile = resolve(id).profile
            assertEquals(ImageEmbeddingDiskDataType.FP32, profile.conditioning.diskDataType)
            assertEquals(
                ImageEmbeddingConversionStrategy.FP32_TO_FP16_STREAMING,
                profile.conditioning.conversionStrategy
            )
        }
        val expectedQnnSd15ProfileRevisions = mapOf(
            "cyberrealistic_sd15_qnn228" to 5,
            "realisticvisionhyper_sd15_qnn228" to 6,
            "dreamshaper_sd15_qnn228" to 7,
            "meinamix_sd15_qnn228" to 5
        )
        listOf(
            "cyberrealistic_sd15_qnn228",
            "realisticvisionhyper_sd15_qnn228",
            "dreamshaper_sd15_qnn228",
            "meinamix_sd15_qnn228"
        ).forEach { id ->
            val profile = resolve(id).profile
            assertEquals(
                "$id execution-profile revision drifted",
                expectedQnnSd15ProfileRevisions.getValue(id),
                profile.profileRevision
            )
            assertEquals("clip_v2.mnn", profile.graph.textEncoder?.relativePath)
            assertEquals(ImageWorkerStrategy.SHARED_UNET_VAE, profile.graph.workerStrategy)
            assertTrue(profile.hasExecutableSharedQnnUltraFixTopology())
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

        listOf(
            "sdxl_base_qnn228",
            "realismsdxl_dmd2_alt_qnn228",
            "animagine_xl_v4_qnn228",
            "cyberrealisticxl_qnn228"
        ).forEach { id ->
            val profile = resolve(id).profile
            assertEquals(ImageEmbeddingDiskDataType.FP16, profile.conditioning.diskDataType)
            assertTrue(profile.conditioning.dualEncoder)
            assertEquals(ImageClipPadRule.EOS, profile.tokenizer.clip1PadRule)
            assertEquals(ImageClipPadRule.ZERO, profile.tokenizer.clip2PadRule)
        }

        val gen5 = resolve("qualcomm_sd15_gen5_qnn").profile
        assertEquals(ImageEmbeddingDiskDataType.GRAPH_INTERNAL, gen5.conditioning.diskDataType)
        assertEquals(ImageTokenizerBackend.TOKENIZERS_CPP, gen5.tokenizer.backend)

        val mnn = resolve("sd15_mnn_512_quality").profile
        assertEquals(ImageEmbeddingDiskDataType.GRAPH_INTERNAL, mnn.conditioning.diskDataType)
        assertEquals(ImageTokenizerBackend.MNN_MTOK, mnn.tokenizer.backend)

        val sana = resolve("mnn_sana_edit_v2").profile
        assertEquals(ImageEmbeddingDiskDataType.GRAPH_INTERNAL, sana.conditioning.diskDataType)
        assertEquals(ImageTokenizerBackend.MNN_MTOK, sana.tokenizer.backend)
        assertEquals(LocalImageRuntime.MNN_DIFFUSION, sana.runtime)
    }

    @Test
    fun `community sd15 qnn and mnn profiles pin leading dpmpp 2m`() {
        listOf(
            "cyberrealistic_sd15_qnn228",
            "realisticvisionhyper_sd15_qnn228",
            "meinamix_sd15_qnn228",
            "sd15_mnn_512_quality"
        ).forEach { id ->
            val scheduler = resolve(id).profile.scheduler
            assertEquals(ImageSchedulerAlgorithm.DPMPP_2M, scheduler.algorithm)
            assertEquals(ImageTimestepSpacing.LEADING, scheduler.timestepSpacing)
            assertEquals(2, scheduler.order)
        }
    }

    @Test
    fun `MNN SD15 token count follows active CFG branches while Sana stays per branch`() {
        val cfg = resolve("sd15_mnn_512_quality")
        assertTrue(cfg.profile.defaults.useCfg)
        assertEquals(154, cfg.layers.resolved.tokenCount)

        val noCfg = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = "sd15_mnn_512_quality",
                userOverrides = ImageGenerationOverrides(useCfg = false)
            )
        )
        assertFalse(noCfg.profile.defaults.useCfg)
        assertEquals(77, noCfg.layers.resolved.tokenCount)

        val sana = resolve("mnn_sana_edit_v2")
        assertTrue(sana.profile.defaults.useCfg)
        assertEquals(256, sana.layers.resolved.tokenCount)
    }

    @Test
    fun `community sdxl pins trailing without changing dmd2 or gen5 schedulers`() {
        val sdxl = resolve("sdxl_base_qnn228").profile.scheduler
        assertEquals(ImageSchedulerAlgorithm.DPMPP_2M, sdxl.algorithm)
        assertEquals(ImageTimestepSpacing.TRAILING, sdxl.timestepSpacing)
        assertEquals(2, sdxl.order)
        assertNull(resolve("sdxl_base_qnn228").profile.graph.htpArch)

        val dmd2 = resolve("realismsdxl_dmd2_alt_qnn228").profile.scheduler
        assertEquals(ImageSchedulerAlgorithm.DPMPP_2M, dmd2.algorithm)
        assertEquals(ImageTimestepSpacing.LINSPACE, dmd2.timestepSpacing)
        assertEquals(2, dmd2.order)

        listOf(
            "sdxl_base_qnn228",
            "realismsdxl_dmd2_alt_qnn228",
            "animagine_xl_v4_qnn228",
            "cyberrealisticxl_qnn228"
        ).forEach { id ->
            assertEquals(
                setOf(
                    ImageSchedulerAlgorithm.DPMPP_2M,
                    ImageSchedulerAlgorithm.DPMPP_2M_SDE,
                    ImageSchedulerAlgorithm.EULER
                ),
                resolve(id).profile.capabilities.supportedSchedulers
            )
            assertFalse(
                ImageSchedulerAlgorithm.LCM in
                    resolve(id).profile.capabilities.supportedSchedulers
            )
        }

        val gen5 = resolve("qualcomm_sd15_gen5_qnn").profile.scheduler
        assertEquals(ImageSchedulerAlgorithm.EULER, gen5.algorithm)
        assertEquals(ImageTimestepSpacing.LINSPACE, gen5.timestepSpacing)
        assertEquals(1, gen5.stepsOffset)
        assertTrue(gen5.skipPrkSteps)
        assertTrue(gen5.scaleModelInput)
        assertEquals(1, gen5.minSteps)
        assertEquals(100, gen5.maxSteps)

        val gen5Sd21 = resolve("qualcomm_sd21_gen5_qnn").profile.scheduler
        assertEquals(ImageSchedulerAlgorithm.DDIM, gen5Sd21.algorithm)
        assertEquals(ImagePredictionType.V_PREDICTION, gen5Sd21.predictionType)
        assertEquals(ImageTimestepSpacing.LEADING, gen5Sd21.timestepSpacing)
        assertEquals(1, gen5Sd21.stepsOffset)
        assertTrue(gen5Sd21.skipPrkSteps)
        assertEquals(1, gen5Sd21.minSteps)
        assertEquals(100, gen5Sd21.maxSteps)
    }

    @Test
    fun `DMD2 and Turbo builtins expose their exact family and variant`() {
        val dmd2 = resolve("realismsdxl_dmd2_alt_qnn228")
        assertEquals(LocalImageModelFamily.SDXL, dmd2.profile.family)
        assertEquals(ImageModelVariant.DMD2_ALT, dmd2.profile.variant)
        assertFalse(dmd2.profile.defaults.useCfg)
        assertEquals(4, dmd2.layers.resolved.unetExecutionCount)
        assertEquals(77, dmd2.layers.resolved.tokenCount)
        assertEquals(listOf(ImageProfileSource.BUILT_IN), dmd2.sourceChain)

        val turbo = resolve("sd_turbo_512_experimental")
        assertEquals(LocalImageModelFamily.SD_TURBO, turbo.profile.family)
        assertEquals(ImageModelVariant.SD_TURBO, turbo.profile.variant)
        assertEquals(1.0, turbo.profile.defaults.cfgScale, 0.0)
        assertFalse(turbo.profile.defaults.useCfg)
        assertEquals(77, turbo.layers.resolved.tokenCount)
        assertEquals(listOf(ImageProfileSource.BUILT_IN), turbo.sourceChain)

        val zImageTurbo = resolve("z_image_turbo_q4")
        assertEquals(LocalImageModelFamily.Z_IMAGE, zImageTurbo.profile.family)
        assertEquals(ImageModelVariant.Z_IMAGE_TURBO, zImageTurbo.profile.variant)
        assertEquals(8, zImageTurbo.profile.defaults.steps)
        assertEquals(8, zImageTurbo.layers.resolved.unetExecutionCount)
        assertEquals(1.0, zImageTurbo.profile.defaults.cfgScale, 0.0)
        assertFalse(zImageTurbo.profile.defaults.useCfg)
        assertEquals(512, zImageTurbo.layers.resolved.tokenCount)
        assertEquals(listOf(ImageProfileSource.BUILT_IN), zImageTurbo.sourceChain)
    }

    @Test
    fun `recommended CFG models expose concise family defaults and model tuned controls`() {
        val expectedNegativePrompts = mapOf(
            "cyberrealistic_sd15_qnn228" to RecommendedImageDefaults.PHOTO_NEGATIVE_PROMPT,
            "realisticvisionhyper_sd15_qnn228" to RecommendedImageDefaults.PHOTO_NEGATIVE_PROMPT,
            "dreamshaper_sd15_qnn228" to RecommendedImageDefaults.SD15_NEGATIVE_PROMPT,
            "meinamix_sd15_qnn228" to RecommendedImageDefaults.ANIME_NEGATIVE_PROMPT,
            "sdxl_base_qnn228" to RecommendedImageDefaults.SDXL_NEGATIVE_PROMPT,
            "animagine_xl_v4_qnn228" to RecommendedImageDefaults.ANIMAGINE_XL_NEGATIVE_PROMPT,
            "cyberrealisticxl_qnn228" to RecommendedImageDefaults.CYBERREALISTIC_XL_NEGATIVE_PROMPT,
            "qualcomm_sd15_gen5_qnn" to RecommendedImageDefaults.SD15_NEGATIVE_PROMPT,
            "qualcomm_sd21_gen5_qnn" to RecommendedImageDefaults.SD15_NEGATIVE_PROMPT,
            "qualcomm_controlnet_canny_gen5_qnn" to RecommendedImageDefaults.SD15_NEGATIVE_PROMPT,
            "sd15_mnn_512_quality" to RecommendedImageDefaults.SD15_NEGATIVE_PROMPT,
            "mnn_sana_edit_v2" to RecommendedImageDefaults.EDIT_NEGATIVE_PROMPT,
            "qwen_image_2512_q2" to RecommendedImageDefaults.QWEN_IMAGE_2512_NEGATIVE_PROMPT,
            "longcat_image_q4" to RecommendedImageDefaults.LONGCAT_IMAGE_NEGATIVE_PROMPT,
            "anima_preview_q4" to ""
        )

        expectedNegativePrompts.forEach { (id, expected) ->
            val profile = resolve(id).profile
            assertTrue("$id must expose its executable negative branch", profile.capabilities.supportsNegativePrompt)
            assertTrue("$id must tokenize negative and positive prompts separately", profile.tokenizer.separateNegativePrompt)
            assertEquals(id, expected, profile.defaults.defaultNegativePrompt)
        }

        val animagine = resolve("animagine_xl_v4_qnn228").profile.defaults
        assertEquals(RecommendedImageDefaults.ANIMAGINE_XL_STEPS, animagine.steps)
        assertEquals(RecommendedImageDefaults.ANIMAGINE_XL_CFG, animagine.cfgScale, 0.0)

        val cyberXl = resolve("cyberrealisticxl_qnn228").profile.defaults
        assertEquals(RecommendedImageDefaults.CYBERREALISTIC_XL_STEPS, cyberXl.steps)
        assertEquals(RecommendedImageDefaults.CYBERREALISTIC_XL_CFG, cyberXl.cfgScale, 0.0)
    }

    @Test
    fun `conditional only recommendations never expose or accept a negative prompt branch`() {
        listOf(
            "realismsdxl_dmd2_alt_qnn228",
            "sd_turbo_512_experimental",
            "z_image_turbo_q4",
            "z_image_turbo_fp8",
            "flux2_klein_4b_q4"
        ).forEach { id ->
            val profile = resolve(id).profile
            assertFalse("$id must remain conditional-only", profile.defaults.useCfg)
            assertFalse("$id must not advertise negative prompts", profile.capabilities.supportsNegativePrompt)
            assertFalse("$id must not allocate a negative token branch", profile.tokenizer.separateNegativePrompt)
            assertNull("$id must not inject a default negative prompt", profile.defaults.defaultNegativePrompt)
        }
        listOf(
            "sd_turbo_512_experimental",
            "z_image_turbo_q4",
            "z_image_turbo_fp8",
            "flux2_klein_4b_q4"
        ).forEach { id ->
            assertEquals(
                "$id must retain one active tokenizer branch of parsing capacity",
                if (id == "sd_turbo_512_experimental") 77 else 512,
                resolve(id).layers.resolved.tokenCount
            )
        }

        val unsupported = expectResolutionFailure {
            ImageExecutionProfileResolver.resolve(
                input(
                    recommendationId = "sd_turbo_512_experimental",
                    runtime = LocalImageRuntime.STABLE_DIFFUSION_CPP,
                    family = LocalImageModelFamily.SD_TURBO,
                    userOverrides = ImageGenerationOverrides(
                        negativePrompt = "blur",
                        negativePromptSpecified = true
                    )
                )
            )
        }
        assertTrue(unsupported.validation.issues.any { it.code == "NEGATIVE_PROMPT_UNSUPPORTED" })

        val explicitlyEmpty = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = "sd_turbo_512_experimental",
                runtime = LocalImageRuntime.STABLE_DIFFUSION_CPP,
                family = LocalImageModelFamily.SD_TURBO,
                userOverrides = ImageGenerationOverrides(
                    negativePrompt = "",
                    negativePromptSpecified = true
                )
            )
        )
        assertEquals("", explicitlyEmpty.profile.defaults.defaultNegativePrompt)

        listOf(
            LocalImageModelFamily.SD_TURBO,
            LocalImageModelFamily.Z_IMAGE,
            LocalImageModelFamily.FLUX
        ).forEach { family ->
            val generic = ImageExecutionProfileResolver.resolve(
                input(
                    recommendationId = null,
                    runtime = LocalImageRuntime.STABLE_DIFFUSION_CPP,
                    family = family
                )
            ).profile
            assertFalse("$family generic fallback must remain conditional-only", generic.defaults.useCfg)
            assertFalse(generic.capabilities.supportsNegativePrompt)
            assertFalse(generic.tokenizer.separateNegativePrompt)
        }
    }

    @Test
    fun `generic flow-family fallbacks keep native workflow step counts`() {
        val expectedSteps = mapOf(
            LocalImageModelFamily.Z_IMAGE to 8,
            LocalImageModelFamily.QWEN_IMAGE to 40,
            LocalImageModelFamily.LONGCAT_IMAGE to 20
        )

        expectedSteps.forEach { (family, steps) ->
            val profile = ImageExecutionProfileResolver.resolve(
                input(
                    recommendationId = null,
                    runtime = LocalImageRuntime.STABLE_DIFFUSION_CPP,
                    family = family
                )
            ).profile
            assertEquals("$family generic step count", steps, profile.defaults.steps)
            assertEquals(ImageSchedulerAlgorithm.FLOW_MATCH, profile.scheduler.algorithm)
        }
    }

    @Test
    fun `manifest profile wins over sidecar builtin and capability discovery`() {
        val builtIn = resolve("qualcomm_sd15_gen5_qnn").profile
        val manifest = builtIn.copy(
            profileId = "package.manifest.profile",
            profileRevision = 7,
            provenance = ImageProfileProvenance(ImageProfileSource.MANIFEST, listOf(ImageProfileSource.MANIFEST))
        )
        val resolution = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = "qualcomm_sd15_gen5_qnn",
                manifestProfile = manifest,
                sidecar = ImageProfileSidecar(profileId = "package.sidecar.profile"),
                capabilityDiscovery = ImageCapabilityDiscovery(variant = ImageModelVariant.HYPER)
            )
        )

        assertEquals("package.manifest.profile", resolution.profile.profileId)
        assertEquals(7, resolution.profile.profileRevision)
        assertEquals(ImageProfileSource.MANIFEST, resolution.fieldSources.getValue("profileId"))
        assertEquals(listOf(ImageProfileSource.MANIFEST), resolution.sourceChain)
    }

    @Test
    fun `sidecar fields override builtin while builtin beats capability discovery`() {
        val original = resolve("cyberrealistic_sd15_qnn228").profile
        val sidecarScheduler = original.scheduler.copy(
            algorithm = ImageSchedulerAlgorithm.EULER,
            defaultSteps = 24
        )
        val sidecarDefaults = original.defaults.copy(steps = 24)
        val resolution = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = "cyberrealistic_sd15_qnn228",
                sidecar = ImageProfileSidecar(
                    profileId = "package.scheduler.sidecar",
                    scheduler = sidecarScheduler,
                    defaults = sidecarDefaults
                ),
                capabilityDiscovery = ImageCapabilityDiscovery(variant = ImageModelVariant.HYPER)
            )
        )

        assertEquals("package.scheduler.sidecar", resolution.profile.profileId)
        assertEquals(ImageSchedulerAlgorithm.EULER, resolution.profile.scheduler.algorithm)
        assertEquals(ImageModelVariant.STANDARD, resolution.profile.variant)
        assertEquals(ImageProfileSource.SIDECAR, resolution.fieldSources.getValue("scheduler"))
        assertEquals(ImageProfileSource.BUILT_IN, resolution.fieldSources.getValue("variant"))
        assertEquals(
            listOf(ImageProfileSource.SIDECAR, ImageProfileSource.BUILT_IN),
            resolution.sourceChain
        )
    }

    @Test
    fun `sidecar behavior overrides builtin behavior and resizes tensor shapes`() {
        val resolution = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = "sd_turbo_512_experimental",
                sidecar = ImageProfileSidecar(
                    behavior = ImagePackageBehaviorConfig(
                        family = LocalImageModelFamily.SDXL,
                        variant = ImageModelVariant.DMD2_ALT,
                        defaultPrompt = "sidecar prompt",
                        steps = 6,
                        cfgScale = 2.5,
                        scheduler = ImageSchedulerAlgorithm.DPMPP_2M,
                        width = 768,
                        height = 512,
                        useCfg = true
                    )
                )
            )
        )

        assertEquals(LocalImageModelFamily.SDXL, resolution.profile.family)
        assertEquals(ImageModelVariant.DMD2_ALT, resolution.profile.variant)
        assertEquals(ImageSchedulerAlgorithm.DPMPP_2M, resolution.profile.scheduler.algorithm)
        assertEquals(6, resolution.profile.scheduler.defaultSteps)
        assertFalse(resolution.profile.scheduler.scaleModelInput)
        assertEquals(2, resolution.profile.scheduler.order)
        assertFalse(resolution.profile.scheduler.skipPrkSteps)
        assertEquals(6, resolution.profile.defaults.steps)
        assertEquals(2.5, resolution.profile.defaults.cfgScale, 0.0)
        assertTrue(resolution.profile.defaults.useCfg)
        assertEquals(768, resolution.profile.defaults.width)
        assertEquals(512, resolution.profile.defaults.height)
        assertEquals(listOf(1, 4, 64, 96), resolution.profile.latent.initialShape)
        assertEquals(listOf(1, 4, 64, 96), resolution.profile.vae.inputShape)
        assertEquals(listOf(1, 3, 512, 768), resolution.profile.vae.outputShape)

        listOf(
            "family",
            "variant",
            "scheduler.algorithm",
            "scheduler.defaultSteps",
            "defaults.defaultPrompt",
            "defaults.steps",
            "defaults.cfgScale",
            "defaults.width",
            "defaults.height",
            "defaults.useCfg",
            "latent.initialShape",
            "vae.inputShape",
            "vae.outputShape"
        ).forEach { field ->
            assertEquals(field, ImageProfileSource.SIDECAR, resolution.fieldSources.getValue(field))
        }
        assertEquals(ImageProfileSource.BUILT_IN, resolution.fieldSources.getValue("profileId"))
        assertEquals(
            listOf(ImageProfileSource.SIDECAR, ImageProfileSource.BUILT_IN),
            resolution.sourceChain
        )
        assertEquals(resolution.sourceChain, resolution.profile.provenance.sources)
    }

    @Test
    fun `cfg zero package behavior remains an explicit unconditional cfg branch`() {
        val resolution = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = "sd_turbo_512_experimental",
                sidecar = ImageProfileSidecar(
                    behavior = ImagePackageBehaviorConfig(cfgScale = 0.0)
                )
            )
        )

        assertEquals(0.0, resolution.profile.defaults.cfgScale, 0.0)
        assertTrue(resolution.profile.defaults.useCfg)
        assertEquals(
            resolution.layers.resolved.timetableCount * 2,
            resolution.layers.resolved.unetExecutionCount
        )
    }

    @Test
    fun `manifest behavior overrides sidecar behavior field by field`() {
        val resolution = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = "sd_turbo_512_experimental",
                manifestBehavior = ImagePackageBehaviorConfig(
                    family = LocalImageModelFamily.SD_TURBO,
                    variant = ImageModelVariant.SD_TURBO,
                    defaultPrompt = "manifest prompt",
                    steps = 4,
                    cfgScale = 1.0,
                    scheduler = ImageSchedulerAlgorithm.EULER_A,
                    width = 768,
                    height = 576,
                    useCfg = false
                ),
                sidecar = ImageProfileSidecar(
                    behavior = ImagePackageBehaviorConfig(
                        family = LocalImageModelFamily.SDXL,
                        variant = ImageModelVariant.DMD2_ALT,
                        defaultPrompt = "sidecar prompt",
                        defaultNegativePrompt = "sidecar negative",
                        steps = 7,
                        cfgScale = 3.0,
                        scheduler = ImageSchedulerAlgorithm.DPMPP_2M,
                        width = 640,
                        height = 512,
                        useCfg = true
                    )
                )
            )
        )

        assertEquals(LocalImageModelFamily.SD_TURBO, resolution.profile.family)
        assertEquals(ImageModelVariant.SD_TURBO, resolution.profile.variant)
        assertEquals(ImageSchedulerAlgorithm.EULER_A, resolution.profile.scheduler.algorithm)
        assertEquals(4, resolution.profile.defaults.steps)
        assertEquals(1.0, resolution.profile.defaults.cfgScale, 0.0)
        assertFalse(resolution.profile.defaults.useCfg)
        assertEquals("manifest prompt", resolution.profile.defaults.defaultPrompt)
        assertEquals("sidecar negative", resolution.profile.defaults.defaultNegativePrompt)
        assertEquals(768, resolution.profile.defaults.width)
        assertEquals(576, resolution.profile.defaults.height)
        assertEquals(listOf(1, 4, 72, 96), resolution.profile.latent.initialShape)
        assertEquals(listOf(1, 4, 72, 96), resolution.profile.vae.inputShape)
        assertEquals(listOf(1, 3, 576, 768), resolution.profile.vae.outputShape)

        listOf(
            "family",
            "variant",
            "scheduler.algorithm",
            "scheduler.defaultSteps",
            "defaults.defaultPrompt",
            "defaults.steps",
            "defaults.cfgScale",
            "defaults.width",
            "defaults.height",
            "defaults.useCfg",
            "latent.initialShape",
            "vae.inputShape",
            "vae.outputShape"
        ).forEach { field ->
            assertEquals(field, ImageProfileSource.MANIFEST, resolution.fieldSources.getValue(field))
        }
        assertEquals(
            ImageProfileSource.SIDECAR,
            resolution.fieldSources.getValue("defaults.defaultNegativePrompt")
        )
        assertEquals(
            listOf(
                ImageProfileSource.MANIFEST,
                ImageProfileSource.SIDECAR,
                ImageProfileSource.BUILT_IN
            ),
            resolution.sourceChain
        )
        assertEquals(ImageProfileSource.MANIFEST, resolution.profile.provenance.primarySource)
        assertEquals(resolution.sourceChain, resolution.profile.provenance.sources)
    }

    @Test
    fun `user overrides are highest priority and resize package tensor shapes`() {
        val resolution = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = "sd_turbo_512_experimental",
                manifestBehavior = ImagePackageBehaviorConfig(
                    steps = 5,
                    cfgScale = 1.0,
                    scheduler = ImageSchedulerAlgorithm.EULER_A,
                    width = 768,
                    height = 576,
                    useCfg = false
                ),
                sidecar = ImageProfileSidecar(
                    behavior = ImagePackageBehaviorConfig(
                        steps = 7,
                        cfgScale = 3.0,
                        scheduler = ImageSchedulerAlgorithm.DPMPP_2M,
                        width = 640,
                        height = 512,
                        useCfg = true
                    )
                ),
                userOverrides = ImageGenerationOverrides(
                    scheduler = ImageSchedulerAlgorithm.DPMPP_2M,
                    steps = 3,
                    cfgScale = 2.0,
                    useCfg = true,
                    width = 896,
                    height = 640,
                    seed = 2_026_071_701L
                )
            )
        )

        assertEquals(ImageSchedulerAlgorithm.DPMPP_2M, resolution.profile.scheduler.algorithm)
        assertEquals(3, resolution.profile.defaults.steps)
        assertEquals(2.0, resolution.profile.defaults.cfgScale, 0.0)
        assertTrue(resolution.profile.defaults.useCfg)
        assertEquals(896, resolution.profile.defaults.width)
        assertEquals(640, resolution.profile.defaults.height)
        assertEquals(2_026_071_701L, resolution.profile.defaults.seed)
        assertEquals(listOf(1, 4, 80, 112), resolution.profile.latent.initialShape)
        assertEquals(listOf(1, 4, 80, 112), resolution.profile.vae.inputShape)
        assertEquals(listOf(1, 3, 640, 896), resolution.profile.vae.outputShape)

        listOf(
            "scheduler",
            "defaults.steps",
            "defaults.cfgScale",
            "defaults.useCfg",
            "defaults.width",
            "defaults.height",
            "defaults.seed",
            "latent.initialShape",
            "vae.inputShape",
            "vae.outputShape"
        ).forEach { field ->
            assertEquals(field, ImageProfileSource.USER_OVERRIDE, resolution.fieldSources.getValue(field))
        }
        assertEquals(
            listOf(
                ImageProfileSource.USER_OVERRIDE,
                ImageProfileSource.MANIFEST,
                ImageProfileSource.SIDECAR,
                ImageProfileSource.BUILT_IN
            ),
            resolution.sourceChain
        )
        assertEquals(ImageProfileSource.USER_OVERRIDE, resolution.profile.provenance.primarySource)
        assertEquals(resolution.sourceChain, resolution.profile.provenance.sources)
        assertEquals(896, resolution.layers.resolved.width)
        assertEquals(640, resolution.layers.resolved.height)
    }

    @Test
    fun `capability discovery wins over generic fallback when no exact recommendation exists`() {
        val resolution = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = null,
                runtime = LocalImageRuntime.STABLE_DIFFUSION_CPP,
                family = LocalImageModelFamily.CUSTOM,
                capabilityDiscovery = ImageCapabilityDiscovery(
                    family = LocalImageModelFamily.FLUX,
                    variant = ImageModelVariant.FLUX2_KLEIN
                )
            )
        )

        assertEquals(ImageModelVariant.FLUX2_KLEIN, resolution.profile.variant)
        assertEquals(LocalImageModelFamily.FLUX, resolution.profile.family)
        assertEquals(ImageSchedulerAlgorithm.FLOW_MATCH, resolution.profile.scheduler.algorithm)
        assertEquals(ImagePredictionType.FLOW, resolution.profile.scheduler.predictionType)
        assertEquals(4, resolution.profile.defaults.steps)
        assertEquals(1.0, resolution.profile.defaults.cfgScale, 0.0)
        assertEquals(1024, resolution.profile.defaults.width)
        assertEquals(setOf(ImageSchedulerAlgorithm.FLOW_MATCH), resolution.profile.capabilities.supportedSchedulers)
        assertTrue(resolution.profile.tokenizer.supportsPromptWeighting)
        assertTrue(resolution.profile.capabilities.supportsPromptWeighting)
        assertTrue(resolution.layers.resolved.promptWeightingSupported)
        assertEquals(ImageProfileSource.CAPABILITY_DISCOVERY, resolution.profile.provenance.primarySource)
        assertEquals(listOf(ImageProfileSource.CAPABILITY_DISCOVERY), resolution.sourceChain)
    }

    @Test
    fun `capability discovery cannot re-enable prompt weighting after an explicit disable`() {
        val generic = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = null,
                runtime = LocalImageRuntime.STABLE_DIFFUSION_CPP,
                family = LocalImageModelFamily.CUSTOM
            )
        ).profile
        val resolution = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = null,
                runtime = LocalImageRuntime.STABLE_DIFFUSION_CPP,
                family = LocalImageModelFamily.CUSTOM,
                capabilityDiscovery = ImageCapabilityDiscovery(
                    tokenizer = generic.tokenizer.copy(supportsPromptWeighting = true),
                    capabilities = generic.capabilities.copy(supportsPromptWeighting = false)
                )
            )
        )

        assertTrue(resolution.profile.tokenizer.supportsPromptWeighting)
        assertFalse(resolution.profile.capabilities.supportsPromptWeighting)
        assertFalse(resolution.layers.resolved.promptWeightingSupported)
    }

    @Test
    fun `unknown device and unknown model retain generic compatible run path`() {
        val resolution = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = null,
                runtime = LocalImageRuntime.CUSTOM,
                family = LocalImageModelFamily.CUSTOM,
                deviceHints = ImageDeviceExecutionHints(
                    localProfileKnown = false,
                    preferredWorkerStrategy = ImageWorkerStrategy.DEDICATED_WORKER,
                    preferredThreads = 3
                )
            )
        )

        assertEquals(ImageModelVariant.GENERIC_COMPATIBLE, resolution.profile.variant)
        assertEquals(ImageProfileSource.GENERIC_FALLBACK, resolution.profile.provenance.primarySource)
        assertFalse(resolution.deviceAdmissionRestricted)
        assertTrue(resolution.validation.valid)
        assertTrue(resolution.warnings.single().contains("native load"))
    }

    @Test
    fun `built in capability claims expose only implemented sampler and weighting paths`() {
        val stable = resolve("sd_turbo_512_experimental").profile
        assertEquals(
            setOf(
                ImageSchedulerAlgorithm.EULER_A,
                ImageSchedulerAlgorithm.EULER,
                ImageSchedulerAlgorithm.DPMPP_2M,
                ImageSchedulerAlgorithm.DPMPP_2M_SDE
            ),
            stable.capabilities.supportedSchedulers
        )
        assertFalse(ImageSchedulerAlgorithm.PNDM_PLMS in stable.capabilities.supportedSchedulers)
        assertTrue(stable.capabilities.supportsPromptWeighting)
        assertTrue(stable.tokenizer.supportsPromptWeighting)
        assertTrue(stable.capabilities.supportsClipSkip)
        assertTrue(stable.capabilities.supportsVaeTiling)
        assertTrue(stable.capabilities.supportsLivePreview)
        assertTrue(stable.capabilities.supportsLora)
        assertTrue(stable.tokenizer.supportsTextualInversion)
        assertTrue(stable.capabilities.supportsTextualInversion)
        assertEquals(8, stable.capabilities.maxBatchCount)
        assertTrue(stable.capabilities.supportsUltraFix)
        assertEquals(128, stable.capabilities.ultraFixMinWidth)
        assertEquals(8_192, stable.capabilities.ultraFixMaxWidth)
        assertEquals(64, stable.capabilities.ultraFixWidthMultiple)

        val communityQnn = resolve("cyberrealistic_sd15_qnn228").profile
        assertEquals(ImageTokenizerBackend.TOKENIZERS_CPP, communityQnn.tokenizer.backend)
        assertTrue(communityQnn.tokenizer.supportsPromptWeighting)
        assertTrue(communityQnn.capabilities.supportsPromptWeighting)
        assertTrue(communityQnn.tokenizer.supportsTextualInversion)
        assertTrue(communityQnn.capabilities.supportsTextualInversion)
        assertFalse(communityQnn.capabilities.supportsClipSkip)
        assertFalse(communityQnn.capabilities.supportsVaeTiling)
        assertTrue(communityQnn.capabilities.supportsUltraFix)
        assertTrue(communityQnn.hasExecutableSharedQnnUltraFixTopology())
        assertTrue(communityQnn.capabilities.supportsLivePreview)
        assertFalse(communityQnn.capabilities.supportsLora)
        assertEquals(1, communityQnn.capabilities.maxBatchCount)

        val splitQnnTextualInversion = resolve("sdxl_base_qnn228").profile
        assertTrue(splitQnnTextualInversion.hasHostWritableClipTextualInversionTopology())
        assertTrue(splitQnnTextualInversion.hasExecutableSplitSdxlQnnUltraFixTopology())
        assertTrue(splitQnnTextualInversion.capabilities.supportsUltraFix)
        assertEquals(1_024, splitQnnTextualInversion.capabilities.ultraFixRequiredTileSize)
        assertEquals(1_024, splitQnnTextualInversion.capabilities.ultraFixMinWidth)
        assertEquals(2_048, splitQnnTextualInversion.capabilities.ultraFixMaxWidth)

        val controlProfile = communityQnn.copy(
            task = ImageTask.CONTROL_IMAGE,
            capabilities = communityQnn.capabilities.copy(requiresControlImage = true)
        ).withTopologyDerivedQnnUltraFixCapability()
        assertFalse(controlProfile.capabilities.supportsUltraFix)
        assertFalse(controlProfile.hasExecutableQnnUltraFixTopology())
        val communityMnn = communityQnn.copy(
            runtime = LocalImageRuntime.MNN_DIFFUSION,
            graph = communityQnn.graph.copy(
                textEncoder = ImageGraphArtifactContract("clip_v2.mnn"),
                unet = ImageGraphArtifactContract("unet.mnn"),
                vae = ImageGraphArtifactContract("vae_decoder.mnn"),
                workerStrategy = ImageWorkerStrategy.IN_PROCESS
            ),
            tokenizer = communityQnn.tokenizer.copy(supportsTextualInversion = false),
            capabilities = communityQnn.capabilities.copy(supportsTextualInversion = false)
        ).withTopologyDerivedTextualInversionCapability()
        assertTrue(communityMnn.tokenizer.supportsTextualInversion)
        assertTrue(communityMnn.capabilities.supportsTextualInversion)
        assertTrue(communityMnn.hasHostWritableClipTextualInversionTopology())

        val officialMnn = resolve("sd15_mnn_512_quality").profile
        assertEquals(ImageTokenizerBackend.MNN_MTOK, officialMnn.tokenizer.backend)
        assertFalse(officialMnn.tokenizer.supportsPromptWeighting)
        assertFalse(officialMnn.capabilities.supportsPromptWeighting)
        assertFalse(officialMnn.capabilities.supportsClipSkip)
        assertFalse(officialMnn.capabilities.supportsVaeTiling)
        assertFalse(officialMnn.capabilities.supportsLivePreview)
        assertFalse(officialMnn.capabilities.supportsLora)
        assertEquals(1, officialMnn.capabilities.maxBatchCount)
        assertFalse(officialMnn.hasHostWritableClipTextualInversionTopology())
        listOf(
            resolve("qualcomm_sd15_gen5_qnn"),
            resolve("qualcomm_sd21_gen5_qnn"),
            resolve("qualcomm_controlnet_canny_gen5_qnn")
        ).forEach { resolution ->
            assertEquals(ImageTokenizerBackend.TOKENIZERS_CPP, resolution.profile.tokenizer.backend)
            assertFalse(resolution.profile.tokenizer.supportsPromptWeighting)
            assertFalse(resolution.profile.capabilities.supportsPromptWeighting)
            assertFalse(resolution.profile.tokenizer.supportsTextualInversion)
            assertFalse(resolution.profile.capabilities.supportsTextualInversion)
            assertFalse(resolution.profile.capabilities.supportsClipSkip)
            assertFalse(resolution.profile.capabilities.supportsVaeTiling)
            assertFalse(resolution.profile.capabilities.supportsUltraFix)
            assertFalse(resolution.profile.hasExecutableSharedQnnUltraFixTopology())
            assertTrue(resolution.profile.capabilities.supportsLivePreview)
            assertEquals(3, resolution.profile.profileRevision)
            assertFalse(resolution.profile.capabilities.supportsLora)
            assertEquals(1, resolution.profile.capabilities.maxBatchCount)
            assertFalse(resolution.layers.resolved.promptWeightingSupported)
            assertEquals(154, resolution.layers.resolved.tokenCount)
            assertEquals(
                ImageWorkerStrategy.SHARED_TEXT_UNET_VAE,
                resolution.profile.graph.workerStrategy
            )
        }
        val sana = resolve("mnn_sana_edit_v2").profile
        assertFalse(sana.tokenizer.supportsPromptWeighting)
        assertFalse(sana.capabilities.supportsPromptWeighting)
        assertFalse(sana.tokenizer.supportsTextualInversion)
        assertFalse(sana.capabilities.supportsTextualInversion)
        assertFalse(sana.capabilities.supportsClipSkip)
        assertFalse(sana.capabilities.supportsVaeTiling)
        assertFalse(sana.capabilities.supportsLivePreview)
        assertFalse(sana.capabilities.supportsLora)
        assertEquals(1, sana.capabilities.maxBatchCount)

        listOf(
            "sdxl_base_qnn228",
            "realismsdxl_dmd2_alt_qnn228",
            "animagine_xl_v4_qnn228",
            "cyberrealisticxl_qnn228"
        ).forEach { id ->
            val splitQnn = resolve(id).profile
            assertEquals(7, splitQnn.profileRevision)
            assertEquals(ImageWorkerStrategy.SPLIT_UNET_VAE, splitQnn.graph.workerStrategy)
            assertTrue(splitQnn.tokenizer.supportsTextualInversion)
            assertTrue(splitQnn.capabilities.supportsTextualInversion)
            assertFalse(splitQnn.capabilities.supportsLivePreview)
            assertFalse(splitQnn.hasSharedQnnVaePreviewTopology())
            assertFalse(splitQnn.hasSplitQnnSdxlProjectionPreviewTopology())
            assertTrue(splitQnn.hasExecutableSplitSdxlQnnUltraFixTopology())
            assertTrue(splitQnn.capabilities.supportsUltraFix)
            assertEquals(1_024, splitQnn.capabilities.ultraFixMinWidth)
            assertEquals(2_048, splitQnn.capabilities.ultraFixMaxWidth)
            assertEquals(1_024, splitQnn.capabilities.ultraFixRequiredTileSize)
        }

        val flowStable = resolve("z_image_turbo_q4").profile
        assertTrue(flowStable.tokenizer.supportsPromptWeighting)
        assertTrue(flowStable.capabilities.supportsPromptWeighting)
        assertFalse(flowStable.capabilities.supportsClipSkip)
        assertTrue(flowStable.capabilities.supportsVaeTiling)
        assertTrue(flowStable.capabilities.supportsLivePreview)
        assertTrue(flowStable.capabilities.supportsLora)
        assertEquals(8, flowStable.capabilities.maxBatchCount)

        val genericStable = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = null,
                runtime = LocalImageRuntime.STABLE_DIFFUSION_CPP,
                family = LocalImageModelFamily.CUSTOM
            )
        ).profile
        assertFalse(ImageSchedulerAlgorithm.PNDM_PLMS in genericStable.capabilities.supportedSchedulers)
        assertEquals(
            setOf(
                ImageSchedulerAlgorithm.EULER,
                ImageSchedulerAlgorithm.EULER_A,
                ImageSchedulerAlgorithm.DDIM,
                ImageSchedulerAlgorithm.DPMPP_2M,
                ImageSchedulerAlgorithm.DPMPP_2M_SDE,
                ImageSchedulerAlgorithm.LCM,
                ImageSchedulerAlgorithm.FLOW_MATCH
            ),
            genericStable.capabilities.supportedSchedulers
        )
        assertTrue(genericStable.tokenizer.supportsPromptWeighting)
        assertTrue(genericStable.capabilities.supportsPromptWeighting)
        val genericMnn = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = null,
                runtime = LocalImageRuntime.MNN_DIFFUSION,
                family = LocalImageModelFamily.CUSTOM
            )
        ).profile
        assertFalse(genericMnn.tokenizer.supportsPromptWeighting)
        assertFalse(genericMnn.capabilities.supportsPromptWeighting)
    }

    @Test
    fun `ultrafix alone can select the extended topology aligned size contract`() {
        val turbo4k = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = "sd_turbo_512_experimental",
                runtime = LocalImageRuntime.STABLE_DIFFUSION_CPP,
                family = LocalImageModelFamily.SD_TURBO,
                userOverrides = ImageGenerationOverrides(
                    width = 4_096,
                    height = 4_096,
                    useUltraFixDimensionContract = true
                )
            )
        )
        assertEquals(4_096, turbo4k.profile.defaults.width)
        assertEquals(4_096, turbo4k.profile.defaults.height)
        assertEquals(64, turbo4k.profile.capabilities.widthMultiple)
        assertEquals(ImageProfileSource.USER_OVERRIDE, turbo4k.profile.provenance.primarySource)

        val regularFailure = expectResolutionFailure {
            ImageExecutionProfileResolver.resolve(
                input(
                    recommendationId = "sd_turbo_512_experimental",
                    runtime = LocalImageRuntime.STABLE_DIFFUSION_CPP,
                    family = LocalImageModelFamily.SD_TURBO,
                    userOverrides = ImageGenerationOverrides(width = 4_096, height = 4_096)
                )
            )
        }
        assertTrue(regularFailure.validation.issues.any { it.field == "defaults" })

        val sdxlAligned = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = null,
                runtime = LocalImageRuntime.STABLE_DIFFUSION_CPP,
                family = LocalImageModelFamily.SDXL,
                userOverrides = ImageGenerationOverrides(
                    width = 4_096,
                    height = 4_064,
                    useUltraFixDimensionContract = true
                )
            )
        )
        assertEquals(32, sdxlAligned.profile.capabilities.widthMultiple)
        assertEquals(4_064, sdxlAligned.profile.defaults.height)

        val sdxlMisaligned = expectResolutionFailure {
            ImageExecutionProfileResolver.resolve(
                input(
                    recommendationId = null,
                    runtime = LocalImageRuntime.STABLE_DIFFUSION_CPP,
                    family = LocalImageModelFamily.SDXL,
                    userOverrides = ImageGenerationOverrides(
                        width = 4_096,
                        height = 4_080,
                        useUltraFixDimensionContract = true
                    )
                )
            )
        }
        assertTrue(sdxlMisaligned.validation.issues.any { it.field == "defaults" })
    }

    @Test
    fun `qnn ultrafix changes target canvas without rewriting fixed graph tensors`() {
        val profile = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = "cyberrealistic_sd15_qnn228",
                runtime = LocalImageRuntime.QNN_HTP,
                family = LocalImageModelFamily.SD15,
                userOverrides = ImageGenerationOverrides(
                    width = 1_024,
                    height = 1_536,
                    useUltraFixDimensionContract = true
                )
            )
        ).profile

        assertEquals(1_024, profile.defaults.width)
        assertEquals(1_536, profile.defaults.height)
        assertEquals(listOf(1, 4, 64, 64), profile.latent.initialShape)
        assertEquals(listOf(1, 4, 64, 64), profile.vae.inputShape)
        assertEquals(listOf(1, 3, 512, 512), profile.vae.outputShape)
        assertEquals(512, profile.capabilities.ultraFixRequiredTileSize)
    }

    @Test
    fun `generic stable CLIP topology admits textual inversion without device gating`() {
        val stable = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = null,
                runtime = LocalImageRuntime.STABLE_DIFFUSION_CPP,
                family = LocalImageModelFamily.SD15
            )
        )
        assertFalse(stable.deviceAdmissionRestricted)
        assertTrue(stable.profile.tokenizer.supportsTextualInversion)
        assertTrue(stable.profile.capabilities.supportsTextualInversion)

        val mnn = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = null,
                runtime = LocalImageRuntime.MNN_DIFFUSION,
                family = LocalImageModelFamily.SD15
            )
        )
        assertFalse(mnn.profile.tokenizer.supportsTextualInversion)
        assertFalse(mnn.profile.capabilities.supportsTextualInversion)
    }

    @Test
    fun `modern stable diffusion builtins retain model-specific flow defaults`() {
        val qwen21 = resolve("qwen_image_21_q4_k_m").profile
        assertEquals(ImageModelVariant.QWEN_IMAGE_21, qwen21.variant)
        assertEquals(LocalImageRuntime.STABLE_DIFFUSION_CPP, qwen21.runtime)
        assertEquals(20, qwen21.defaults.steps)
        assertEquals(6.0, qwen21.defaults.cfgScale, 0.0)
        assertEquals(64, qwen21.latent.channels)
        assertEquals(16, qwen21.latent.downsampleFactor)
        assertEquals(32, qwen21.capabilities.widthMultiple)
        assertEquals(256, qwen21.capabilities.minWidth)
        assertEquals(1536, qwen21.capabilities.maxWidth)
        assertTrue(qwen21.capabilities.supportsNegativePrompt)
        assertTrue(qwen21.capabilities.supportsLora)
        assertFalse(qwen21.capabilities.supportsLivePreview)
        assertEquals(-1.0, defaultStableDiffusionFlowShiftFor(qwen21), 0.0)
        assertEquals(480 to 320, resolveStableDiffusionDimensions(512, 512, 480, 320, 32))
        assertInvalid { resolveStableDiffusionDimensions(512, 512, 480, 320) }

        val flux = resolve("flux2_klein_4b_q4").profile
        assertEquals(4, flux.defaults.steps)
        assertEquals(1.0, flux.defaults.cfgScale, 0.0)
        assertEquals(setOf(ImageSchedulerAlgorithm.FLOW_MATCH), flux.capabilities.supportedSchedulers)

        val qwen = resolve("qwen_image_2512_q2").profile
        assertEquals(40, qwen.defaults.steps)
        assertEquals(2.5, qwen.defaults.cfgScale, 0.0)
        assertEquals(setOf(ImageSchedulerAlgorithm.FLOW_MATCH), qwen.capabilities.supportedSchedulers)

        val longCat = resolve("longcat_image_q4").profile
        assertEquals(20, longCat.defaults.steps)
        assertEquals(5.0, longCat.defaults.cfgScale, 0.0)
        assertEquals(setOf(ImageSchedulerAlgorithm.FLOW_MATCH), longCat.capabilities.supportedSchedulers)
    }

    @Test
    fun `MNN quality profile deterministically requires direct runner`() {
        val profile = resolve("sd15_mnn_512_quality").profile
        assertEquals(ImageWorkerStrategy.IN_PROCESS, profile.graph.workerStrategy)
        assertEquals("direct", resolveMnnDiffusionProfileRunner(profile, null))
        assertEquals("direct", resolveMnnDiffusionProfileRunner(profile, "direct"))
        assertInvalid { resolveMnnDiffusionProfileRunner(profile, "module") }
    }

    @Test
    fun `explicit user values are final and explicit blank negative prompt is preserved`() {
        val resolution = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = "cyberrealistic_sd15_qnn228",
                userOverrides = ImageGenerationOverrides(
                    expectedProfileId = "community.sd15.qnn228",
                    expectedProfileRevision = 5,
                    scheduler = ImageSchedulerAlgorithm.EULER,
                    predictionType = ImagePredictionType.EPSILON,
                    steps = 22,
                    cfgScale = 6.25,
                    useCfg = true,
                    width = 512,
                    height = 512,
                    seed = 2_026_071_700L,
                    negativePrompt = "",
                    negativePromptSpecified = true
                )
            )
        )

        assertEquals(ImageSchedulerAlgorithm.EULER, resolution.profile.scheduler.algorithm)
        assertTrue(resolution.profile.scheduler.scaleModelInput)
        assertEquals(1, resolution.profile.scheduler.order)
        assertFalse(resolution.profile.scheduler.skipPrkSteps)
        assertFalse(resolution.profile.scheduler.lowerOrderFinal)
        assertEquals(22, resolution.profile.scheduler.defaultSteps)
        assertEquals(22, resolution.profile.defaults.steps)
        assertEquals(6.25, resolution.profile.defaults.cfgScale, 0.0)
        assertEquals(2_026_071_700L, resolution.profile.defaults.seed)
        assertEquals("", resolution.profile.defaults.defaultNegativePrompt)
        assertEquals(ImageProfileSource.USER_OVERRIDE, resolution.fieldSources.getValue("defaults.steps"))
        assertEquals(
            listOf(ImageProfileSource.USER_OVERRIDE, ImageProfileSource.BUILT_IN),
            resolution.sourceChain
        )
        assertEquals(22, resolution.layers.resolved.steps)
        val nativeParams = ImageExecutionProfileNativeContract.toNativeParamsJson(resolution)
        assertEquals("EULER", nativeParams.getString("scheduler"))
        assertEquals("euler", nativeParams.getString("sampleMethod"))
        assertTrue(nativeParams.getBoolean("scaleModelInput"))
        assertEquals(22, nativeParams.getInt("expectedTimetableCount"))
        assertEquals(44, nativeParams.getInt("expectedUnetExecutionCount"))
    }

    @Test
    fun `profile is bound to exact model fingerprint and mismatch is rejected`() {
        val first = resolve("qualcomm_sd15_gen5_qnn").profile
        val second = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = "qualcomm_sd15_gen5_qnn",
                fingerprint = OTHER_FINGERPRINT
            )
        ).profile
        assertNotEquals(first.bindingFingerprint, second.bindingFingerprint)

        val mismatchedManifest = first.copy(modelFingerprint = OTHER_FINGERPRINT)
        val exception = expectResolutionFailure {
            ImageExecutionProfileResolver.resolve(
                input(
                    recommendationId = null,
                    manifestProfile = mismatchedManifest
                )
            )
        }
        assertTrue(exception.validation.issues.any { it.code == "MODEL_FINGERPRINT_MISMATCH" })
    }

    @Test
    fun `older pinned manifests migrate only to their exact catalog contract`() {
        val models = ModelScopeClient().recommendedModels()
            .filter { model -> model.id in pinnedMigratableQnnIds }
        assertEquals(pinnedMigratableQnnIds, models.mapTo(linkedSetOf()) { it.id })

        models.forEach { model ->
            val bundle = requireNotNull(model.imageEngineBundle)
            val fingerprint = model.id.sha256TestFingerprint()
            val current = requireNotNull(
                materializeDownloadedImageExecutionProfile(bundle, fingerprint)
            )
            val persisted = current.copy(
                profileRevision = current.profileRevision - 1,
                capabilities = if (current.graph.workerStrategy == ImageWorkerStrategy.SPLIT_UNET_VAE) {
                    current.capabilities.copy(
                        supportedSchedulers = current.capabilities.supportedSchedulers +
                            ImageSchedulerAlgorithm.LCM
                    )
                } else {
                    current.capabilities.copy(supportsLivePreview = false)
                },
                graph = current.graph.copy(
                    schedulerSidecar = "scheduler/scheduler_config.json",
                    tokenizerSidecar = "tokenizer/tokenizer_config.json",
                    configSidecars = emptyList()
                )
            )

            val resolved = ImageExecutionProfileResolver.resolve(
                input(
                    recommendationId = model.id,
                    fingerprint = fingerprint,
                    manifestProfile = persisted,
                    recommendationEvidence = pinnedRecommendationEvidence(model.id)
                )
            ).profile

            assertEquals(
                "${model.id} did not migrate to the current catalog revision",
                current.profileRevision,
                resolved.profileRevision
            )
            assertEquals(current.capabilities, resolved.capabilities)
            assertEquals(
                "${model.id} did not migrate to the complete catalog contract",
                current.copy(provenance = resolved.provenance),
                resolved
            )
            assertEquals(ImageProfileSource.MANIFEST, resolved.provenance.primarySource)
        }
    }

    @Test
    fun `Qwen Image 2_1 declares its packed native VAE shape and tokenizer asset separately`() {
        val recommendation = ModelScopeClient().recommendedModels()
            .single { it.id == "qwen_image_21_mnn_opencl" }
        val profile = resolve(recommendationId = recommendation.id).profile

        assertEquals(listOf(1, 64, 32, 32), profile.vae.inputShape)
        assertNull(profile.graph.tokenizerSidecar)
        assertTrue(profile.tokenizer.assets.any { asset ->
            asset.relativePath == "text_encoder/tokenizer.txt"
        })
        assertEquals(2, profile.scheduler.minSteps)
        assertEquals(20, profile.scheduler.defaultSteps)
        assertEquals(2, profile.profileRevision)
    }

    @Test
    fun `Qwen Image 2_1 migrates only its exact pinned direct Hugging Face bundle`() {
        val model = ModelScopeClient().recommendedModels()
            .single { it.id == "qwen_image_21_mnn_opencl" }
        val bundle = requireNotNull(model.imageEngineBundle)
        val primary = bundle.requiredComponents.single { component ->
            component.role == ImageEngineBundleComponentRole.DIFFUSION &&
                component.fileName.equals("dit.mnn", ignoreCase = true)
        }
        val fingerprint = requireNotNull(primary.sha256)
        val legacyVaeFingerprint = requireNotNull(
            bundle.requiredComponents.single { component ->
                component.role == ImageEngineBundleComponentRole.VAE &&
                    component.fileName.equals("vae_decoder.mnn", ignoreCase = true)
            }.sha256
        )
        assertEquals(
            "2525485bba44d4d8176d05522fa7e8b4b1080c9e7b7df18dfde7d58e667ff055",
            legacyVaeFingerprint
        )
        val current = requireNotNull(materializeDownloadedImageExecutionProfile(bundle, fingerprint))
        val old = current.copy(
            profileRevision = 1,
            // Real device manifest evidence: the old installer stored the VAE SHA as the profile
            // fingerprint even though the local model record's primary file is dit.mnn.
            modelFingerprint = legacyVaeFingerprint,
            scheduler = current.scheduler.copy(minSteps = 1)
        )
        val evidence = qwenDirectFileRecommendationEvidence(model.id)

        fun resolveOld(
            persisted: ImageExecutionProfile = old,
            evidenceOverride: ImageRecommendationEvidence = evidence,
            requestedFingerprint: String = fingerprint,
            requestedId: String? = model.id,
            requestedRevision: String? = model.revision
        ) = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = requestedId,
                fingerprint = requestedFingerprint,
                runtime = LocalImageRuntime.MNN_DIFFUSION,
                family = LocalImageModelFamily.QWEN_IMAGE,
                manifestProfile = persisted,
                recommendationEvidence = evidenceOverride
            ).copy(recommendationRevision = requestedRevision)
        ).profile

        fun assertNotMigrated(result: Result<ImageExecutionProfile>) {
            val actual = result.getOrNull()
            if (actual != null) {
                assertEquals(1, actual.profileRevision)
                assertEquals(1, actual.scheduler.minSteps)
            } else {
                val failure = result.exceptionOrNull()
                assertTrue(failure is ImageProfileResolutionException)
                assertTrue((failure as ImageProfileResolutionException).validation.issues.any { issue ->
                    issue.code == "MODEL_FINGERPRINT_MISMATCH"
                })
            }
        }

        val migrated = resolveOld()
        assertEquals(2, migrated.profileRevision)
        assertEquals(2, migrated.scheduler.minSteps)
        assertEquals(current.profileId, migrated.profileId)
        assertEquals(LocalImageRuntime.MNN_DIFFUSION, migrated.runtime)
        assertEquals(LocalImageModelFamily.QWEN_IMAGE, migrated.family)
        assertEquals(ImageTask.TEXT_TO_IMAGE, migrated.task)
        assertEquals(model.id, migrated.provenance.recommendationId)
        assertEquals(model.revision, migrated.provenance.recommendationRevision)

        // Manifest readiness resolves before the large DIFFUSION graph is hashed, so this
        // code path receives the persisted profile fingerprint. The exact known VAE fingerprint
        // is accepted only when it agrees with both the old manifest and the pinned VAE entry;
        // actual generation later rebinds the profile to the verified DIFFUSION SHA above.
        val readinessMigrated = resolveOld(requestedFingerprint = legacyVaeFingerprint)
        assertEquals(2, readinessMigrated.profileRevision)
        assertEquals(2, readinessMigrated.scheduler.minSteps)
        assertEquals(legacyVaeFingerprint, readinessMigrated.modelFingerprint)

        val missingRevisionMetadata = resolveOld(requestedRevision = null)
        assertEquals(2, missingRevisionMetadata.profileRevision)
        assertEquals(2, missingRevisionMetadata.scheduler.minSteps)

        val wrongFingerprint = runCatching { resolveOld(
            persisted = old.copy(modelFingerprint = OTHER_FINGERPRINT),
            requestedFingerprint = OTHER_FINGERPRINT
        ) }
        assertNotMigrated(wrongFingerprint)

        val wrongRepository = runCatching { resolveOld(
            evidenceOverride = evidence.copy(sourceRepositories = listOf("attacker/unrelated-repo"))
        ) }
        assertNotMigrated(wrongRepository)

        val wrongSourcePath = runCatching { resolveOld(
            evidenceOverride = evidence.copy(
                artifactPaths = evidence.artifactPaths.map { path ->
                    if (path == primary.fileName) "mirror/dit-repacked.mnn" else path
                }
            )
        ) }
        assertNotMigrated(wrongSourcePath)

        val wrongProvenance = runCatching { resolveOld(
            persisted = old.copy(
                provenance = old.provenance.copy(recommendationId = "qwen_image_2512_q2")
            )
        ) }
        assertNotMigrated(wrongProvenance)

        val wrongRequestRevision = runCatching {
            resolveOld(requestedRevision = "different-pinned-revision")
        }
        assertNotMigrated(wrongRequestRevision)

        val wrongPersistedRevision = runCatching { resolveOld(
            persisted = old.copy(
                provenance = old.provenance.copy(recommendationRevision = "different-pinned-revision")
            )
        ) }
        assertNotMigrated(wrongPersistedRevision)

        val archiveSource = runCatching { resolveOld(
            evidenceOverride = evidence.copy(
                artifactPaths = evidence.artifactPaths.map { path ->
                    if (path == primary.fileName) "${primary.fileName}!/dit.mnn" else path
                }
            )
        ) }
        assertNotMigrated(archiveSource)
    }

    @Test
    fun `Qwen Image 2_1 migrates a complete bundle fingerprint only with matching component evidence`() {
        val model = ModelScopeClient().recommendedModels()
            .single { it.id == "qwen_image_21_mnn_opencl" }
        val bundle = requireNotNull(model.imageEngineBundle)
        val primary = bundle.requiredComponents.single { component ->
            component.role == ImageEngineBundleComponentRole.DIFFUSION &&
                component.fileName.equals("dit.mnn", ignoreCase = true)
        }
        val primaryFingerprint = requireNotNull(primary.sha256)
        val current = requireNotNull(materializeDownloadedImageExecutionProfile(bundle, primaryFingerprint))
        val persisted = current.copy(
            profileRevision = 1,
            modelFingerprint = primaryFingerprint,
            scheduler = current.scheduler.copy(minSteps = 1)
        )
        val completeFingerprint = "ab".repeat(32)
        val evidence = bundle.requiredComponents.map { component ->
            ImageBundleComponentEvidence(
                relativePath = component.relativePath,
                role = component.role.name,
                sha256 = component.sha256!!,
                sizeBytes = component.expectedSizeBytes!!
            )
        }
        val directEvidence = qwenDirectFileRecommendationEvidence(model.id)
        fun assertNotMigratedComplete(result: Result<ImageExecutionProfileResolution>) {
            val actual = result.getOrNull()?.profile
            if (actual != null) {
                assertEquals(1, actual.profileRevision)
                assertEquals(1, actual.scheduler.minSteps)
            } else {
                val failure = result.exceptionOrNull()
                assertTrue(failure is ImageProfileResolutionException)
                assertTrue((failure as ImageProfileResolutionException).validation.issues.any { issue ->
                    issue.code == "MODEL_FINGERPRINT_MISMATCH"
                })
            }
        }

        val migrated = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = model.id,
                fingerprint = completeFingerprint,
                runtime = LocalImageRuntime.MNN_DIFFUSION,
                family = LocalImageModelFamily.QWEN_IMAGE,
                manifestProfile = persisted,
                recommendationEvidence = directEvidence
            ).copy(
                // A complete bundle migration is still pinned to the catalog revision. The
                // shared test input defaults to a synthetic revision for generic profiles;
                // use the real Qwen revision here so this test exercises component evidence
                // rather than failing the independent revision guard.
                recommendationRevision = model.revision,
                modelFingerprintScope = ImageModelFingerprintScope.COMPLETE_BUNDLE,
                bundleComponentEvidence = evidence
            )
        ).profile

        assertEquals(2, migrated.profileRevision)
        assertEquals(completeFingerprint, migrated.modelFingerprint)
        assertEquals(model.id, migrated.provenance.recommendationId)

        val missingComponent = evidence.dropLast(1)
        val missingResult = runCatching {
            ImageExecutionProfileResolver.resolve(
                input(
                    recommendationId = model.id,
                    fingerprint = completeFingerprint,
                    runtime = LocalImageRuntime.MNN_DIFFUSION,
                    family = LocalImageModelFamily.QWEN_IMAGE,
                    manifestProfile = persisted,
                    recommendationEvidence = directEvidence
                ).copy(
                    recommendationRevision = model.revision,
                    modelFingerprintScope = ImageModelFingerprintScope.COMPLETE_BUNDLE,
                    bundleComponentEvidence = missingComponent
                )
            )
        }
        assertNotMigratedComplete(missingResult)

        val wrongComponentSha = evidence.mapIndexed { index, component ->
            if (index == 0) component.copy(sha256 = "00".repeat(32)) else component
        }
        val wrongShaResult = runCatching {
            ImageExecutionProfileResolver.resolve(
                input(
                    recommendationId = model.id,
                    fingerprint = completeFingerprint,
                    runtime = LocalImageRuntime.MNN_DIFFUSION,
                    family = LocalImageModelFamily.QWEN_IMAGE,
                    manifestProfile = persisted,
                    recommendationEvidence = directEvidence
                ).copy(
                    recommendationRevision = model.revision,
                    modelFingerprintScope = ImageModelFingerprintScope.COMPLETE_BUNDLE,
                    bundleComponentEvidence = wrongComponentSha
                )
            )
        }
        assertNotMigratedComplete(wrongShaResult)
    }

    @Test
    fun `Qwen Image 2_1 rejects one-step sigma schedule before native execution`() {
        val failure = runCatching {
            ImageExecutionProfileResolver.resolve(
                input(
                    recommendationId = "qwen_image_21_mnn_opencl",
                    runtime = LocalImageRuntime.MNN_DIFFUSION,
                    family = LocalImageModelFamily.QWEN_IMAGE,
                    userOverrides = ImageGenerationOverrides(steps = 1)
                )
            )
        }.exceptionOrNull()

        assertTrue(failure is ImageProfileResolutionException)
        assertTrue((failure as ImageProfileResolutionException).validation.issues.any { issue ->
            issue.code == "GENERATION_DEFAULTS_INVALID" && issue.field == "defaults"
        })
    }

    @Test
    fun `Gen5 v2 pinned manifests migrate graph names while unrelated imports keep their own contract`() {
        val prefixes = mapOf(
            "qualcomm_sd15_gen5_qnn" to "stable_diffusion_v1_5",
            "qualcomm_sd21_gen5_qnn" to "stable_diffusion_v2_1",
            "qualcomm_controlnet_canny_gen5_qnn" to "controlnet_canny"
        )
        prefixes.forEach { (id, prefix) ->
            val model = ModelScopeClient().recommendedModels().single { it.id == id }
            val bundle = requireNotNull(model.imageEngineBundle)
            val current = requireNotNull(materializeDownloadedImageExecutionProfile(bundle, FINGERPRINT))
            fun ImageGraphArtifactContract?.oldGraph() = this?.copy(graphName = "model")
            val old = current.copy(profileRevision = 2, graph = current.graph.copy(
                textEncoder = current.graph.textEncoder.oldGraph(),
                unet = current.graph.unet.oldGraph(),
                vae = current.graph.vae.oldGraph(),
                controlNet = current.graph.controlNet.oldGraph()
            ))
            val evidence = pinnedRecommendationEvidence(id)
            val repaired = ImageExecutionProfileResolver.resolve(input(
                recommendationId = id, manifestProfile = old, recommendationEvidence = evidence
            )).profile
            assertEquals(3, repaired.profileRevision)
            assertEquals("${prefix}_text_encoder", repaired.graph.textEncoder!!.graphName)
            assertEquals("${prefix}_unet", repaired.graph.unet!!.graphName)
            assertEquals("${prefix}_vae", repaired.graph.vae!!.graphName)
            if (id.contains("controlnet")) assertEquals("controlnet_canny_controlnet", repaired.graph.controlNet!!.graphName)

            // An undeclared source must not opt an unrelated import into a catalog migration.
            val unrelated = ImageExecutionProfileResolver.resolve(input(
                recommendationId = id, manifestProfile = old,
                recommendationEvidence = evidence.copy(sourceRepositories = evidence.sourceRepositories + "someone/unrelated")
            )).profile
            assertEquals(2, unrelated.profileRevision)
            assertEquals("model", unrelated.graph.textEncoder!!.graphName)
        }
    }

    @Test
    fun `pinned manifest migration rejects changed fingerprints missing source proof and conflicts`() {
        val model = ModelScopeClient().recommendedModels()
            .single { it.id == "cyberrealistic_sd15_qnn228" }
        val bundle = requireNotNull(model.imageEngineBundle)
        val installedFingerprint = model.id.sha256TestFingerprint()
        val current = requireNotNull(
            materializeDownloadedImageExecutionProfile(bundle, installedFingerprint)
        )
        val oldGraph = current.graph.copy(
            schedulerSidecar = "scheduler/scheduler_config.json",
            tokenizerSidecar = "tokenizer/tokenizer_config.json",
            configSidecars = emptyList()
        )

        val fingerprintFailure = expectResolutionFailure {
            ImageExecutionProfileResolver.resolve(
                input(
                    recommendationId = model.id,
                    fingerprint = OTHER_FINGERPRINT,
                    manifestProfile = current.copy(profileRevision = 1, graph = oldGraph),
                    recommendationEvidence = pinnedRecommendationEvidence(model.id)
                )
            )
        }
        assertTrue(fingerprintFailure.validation.issues.any {
            it.code == "MODEL_FINGERPRINT_MISMATCH"
        })

        val missingSourceProof = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = model.id,
                fingerprint = installedFingerprint,
                manifestProfile = current.copy(profileRevision = 1, graph = oldGraph)
            )
        ).profile
        assertEquals(1, missingSourceProof.profileRevision)
        assertEquals("scheduler/scheduler_config.json", missingSourceProof.graph.schedulerSidecar)

        val aliasOnlySourceProof = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = model.id,
                fingerprint = installedFingerprint,
                manifestProfile = current.copy(profileRevision = 1, graph = oldGraph),
                recommendationEvidence = ImageRecommendationEvidence(
                    aliases = listOf(model.id),
                    sourceRepositories = listOf(model.repoId),
                    artifactPaths = listOf(
                        model.id,
                        requireNotNull(model.imageEngineBundle).id,
                        "local/bundle-${model.id}/unet.bin"
                    )
                )
            )
        ).profile
        assertEquals(1, aliasOnlySourceProof.profileRevision)
        assertEquals("scheduler/scheduler_config.json", aliasOnlySourceProof.graph.schedulerSidecar)

        val persistedAliasIdentity = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = model.id,
                fingerprint = installedFingerprint,
                manifestProfile = current.copy(
                    profileRevision = 1,
                    provenance = current.provenance.copy(
                        recommendationId = "cyberrealistic-sd15-qnn228-8gen2"
                    ),
                    graph = oldGraph
                ),
                recommendationEvidence = pinnedRecommendationEvidence(model.id)
            )
        ).profile
        assertEquals(1, persistedAliasIdentity.profileRevision)
        assertEquals("scheduler/scheduler_config.json", persistedAliasIdentity.graph.schedulerSidecar)

        val requestedBundleAlias = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = "${model.id}_bundle",
                fingerprint = installedFingerprint,
                manifestProfile = current.copy(profileRevision = 1, graph = oldGraph),
                recommendationEvidence = pinnedRecommendationEvidence(model.id)
            )
        ).profile
        assertEquals(1, requestedBundleAlias.profileRevision)
        assertEquals("scheduler/scheduler_config.json", requestedBundleAlias.graph.schedulerSidecar)

        val pinnedEvidence = pinnedRecommendationEvidence(model.id)
        val archiveBasenameOnly = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = model.id,
                fingerprint = installedFingerprint,
                manifestProfile = current.copy(profileRevision = 1, graph = oldGraph),
                recommendationEvidence = pinnedEvidence.copy(
                    artifactPaths = pinnedEvidence.artifactPaths.map { path ->
                        if ("!/" in path) "mirror/$path" else path
                    }
                )
            )
        ).profile
        assertEquals(1, archiveBasenameOnly.profileRevision)
        assertEquals("scheduler/scheduler_config.json", archiveBasenameOnly.graph.schedulerSidecar)

        val mixedRepositoryEvidence = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = model.id,
                fingerprint = installedFingerprint,
                manifestProfile = current.copy(profileRevision = 1, graph = oldGraph),
                recommendationEvidence = pinnedEvidence.copy(
                    sourceRepositories = pinnedEvidence.sourceRepositories + "attacker/unrelated-package"
                )
            )
        ).profile
        assertEquals(1, mixedRepositoryEvidence.profileRevision)
        assertEquals("scheduler/scheduler_config.json", mixedRepositoryEvidence.graph.schedulerSidecar)

        val conflictingIdentity = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = model.id,
                fingerprint = installedFingerprint,
                manifestProfile = current.copy(
                    profileRevision = 1,
                    provenance = current.provenance.copy(
                        recommendationId = "dreamshaper_sd15_qnn228"
                    ),
                    graph = oldGraph
                ),
                recommendationEvidence = pinnedRecommendationEvidence(model.id)
            )
        ).profile
        assertEquals(1, conflictingIdentity.profileRevision)
        assertEquals("scheduler/scheduler_config.json", conflictingIdentity.graph.schedulerSidecar)

        val conflictingProfileId = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = model.id,
                fingerprint = installedFingerprint,
                manifestProfile = current.copy(
                    profileId = "community.sd15.other.qnn228",
                    profileRevision = 1,
                    graph = oldGraph
                ),
                recommendationEvidence = pinnedRecommendationEvidence(model.id)
            )
        ).profile
        assertEquals(1, conflictingProfileId.profileRevision)
        assertEquals("community.sd15.other.qnn228", conflictingProfileId.profileId)
    }

    @Test
    fun `unsafe graph path and unsupported scheduler fail final validation`() {
        val base = resolve("qualcomm_sd15_gen5_qnn").profile
        val unsafe = base.copy(
            graph = base.graph.copy(unet = base.graph.unet!!.copy(relativePath = "../unet.bin"))
        )
        val unsafeReport = ImageExecutionProfileValidator.validate(unsafe, FINGERPRINT)
        assertTrue(unsafeReport.issues.any { it.code == "PROFILE_PATH_INVALID" })

        val unsupported = base.copy(
            scheduler = base.scheduler.copy(algorithm = ImageSchedulerAlgorithm.DDIM)
        )
        val unsupportedReport = ImageExecutionProfileValidator.validate(unsupported, FINGERPRINT)
        assertTrue(unsupportedReport.issues.any { it.code == "SCHEDULER_UNSUPPORTED" })

        val impossiblePromptWeighting = base.copy(
            tokenizer = base.tokenizer.copy(supportsPromptWeighting = false),
            capabilities = base.capabilities.copy(supportsPromptWeighting = true)
        )
        val weightingReport = ImageExecutionProfileValidator.validate(
            impossiblePromptWeighting,
            FINGERPRINT
        )
        assertTrue(weightingReport.issues.any {
            it.code == "CAPABILITY_CONTRACT_INVALID" && it.field == "supportsPromptWeighting"
        })

        val splitQnn = resolve("sdxl_base_qnn228").profile
        val unsupportedSplitPreview = splitQnn.copy(
            capabilities = splitQnn.capabilities.copy(supportsLivePreview = true)
        )
        val splitPreviewReport = ImageExecutionProfileValidator.validate(
            unsupportedSplitPreview,
            FINGERPRINT
        )
        assertTrue(splitPreviewReport.issues.any {
            it.code == "CAPABILITY_CONTRACT_INVALID" &&
                it.field == "capabilities.supportsLivePreview"
        })
    }

    @Test
    fun `requested resolved and native effective layers require exact execution match`() {
        val resolution = resolve("qualcomm_sd21_gen5_qnn")
        val missingNative = ImageExecutionContractValidator.validate(resolution.layers)
        assertEquals(EXECUTION_CONTRACT_MISMATCH, missingNative.errorCode)
        assertEquals("nativeEffective", missingNative.mismatches.single().field)

        val native = resolution.layers.resolved.toNativeEffective()
        val valid = ImageExecutionContractValidator.validate(
            resolution.layers.copy(nativeEffective = native)
        )
        assertTrue(valid.valid)
        assertNull(valid.errorCode)

        val mismatch = ImageExecutionContractValidator.validate(
            resolution.layers.copy(
                nativeEffective = native.copy(
                    scheduler = ImageSchedulerAlgorithm.EULER,
                    predictionType = ImagePredictionType.EPSILON,
                    fallback = true
                )
            )
        )
        assertFalse(mismatch.valid)
        assertEquals(EXECUTION_CONTRACT_MISMATCH, mismatch.errorCode)
        assertEquals(setOf("scheduler", "predictionType", "fallback"), mismatch.mismatches.map { it.field }.toSet())
    }

    @Test
    fun `pndm contract exposes repeated timetable and branch execution counts`() {
        val resolution = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = null,
                runtime = LocalImageRuntime.QNN_HTP,
                family = LocalImageModelFamily.CUSTOM
            )
        )

        assertEquals(ImageSchedulerAlgorithm.PNDM_PLMS, resolution.layers.resolved.scheduler)
        assertEquals(21, resolution.layers.resolved.timetableCount)
        assertEquals(42, resolution.layers.resolved.unetExecutionCount)
    }

    @Test
    fun `pndm override accounts for the full prk warmup timetable`() {
        val resolution = ImageExecutionProfileResolver.resolve(
            input(
                recommendationId = "cyberrealistic_sd15_qnn228",
                userOverrides = ImageGenerationOverrides(
                    scheduler = ImageSchedulerAlgorithm.PNDM_PLMS
                )
            )
        )

        assertFalse(resolution.profile.capabilities.supportsUltraFix)
        assertFalse(resolution.profile.scheduler.skipPrkSteps)
        assertEquals(29, resolution.layers.resolved.timetableCount)
        assertEquals(58, resolution.layers.resolved.unetExecutionCount)
    }

    @Test
    fun `qnn sd15 keeps quality floor for ordinary short step requests`() {
        val failure = expectResolutionFailure {
            ImageExecutionProfileResolver.resolve(
                input(
                    recommendationId = "cyberrealistic_sd15_qnn228",
                    userOverrides = ImageGenerationOverrides(steps = 4)
                )
            )
        }
        assertTrue(failure.validation.issues.any { it.code == "SCHEDULER_CONTRACT_INVALID" })
        assertTrue(failure.validation.issues.any { it.code == "GENERATION_DEFAULTS_INVALID" })
    }

    @Test
    fun `qnn sd15 accepts short semantic smoke step counts only with marker`() {
        val resolution = try {
            ImageExecutionProfileResolver.resolve(
                input(
                    recommendationId = "cyberrealistic_sd15_qnn228",
                    userOverrides = ImageGenerationOverrides(
                        scheduler = ImageSchedulerAlgorithm.PNDM_PLMS,
                        steps = 4,
                        allowLowStepSmoke = true
                    )
                )
            )
        } catch (error: ImageProfileResolutionException) {
            throw AssertionError(
                error.validation.issues.joinToString(),
                error
            )
        }

        assertEquals(4, resolution.profile.scheduler.defaultSteps)
        assertEquals(4, resolution.profile.scheduler.minSteps)
        assertEquals(4, resolution.profile.defaults.steps)
        assertEquals(13, resolution.layers.resolved.timetableCount)
        assertEquals(26, resolution.layers.resolved.unetExecutionCount)
    }

    @Test
    fun `ultrafix sampler override returns a structured unsupported execution issue`() {
        val failure = expectResolutionFailure {
            ImageExecutionProfileResolver.resolve(
                input(
                    recommendationId = "cyberrealistic_sd15_qnn228",
                    userOverrides = ImageGenerationOverrides(
                        scheduler = ImageSchedulerAlgorithm.PNDM_PLMS,
                        width = 1_024,
                        height = 1_024,
                        useUltraFixDimensionContract = true
                    )
                )
            )
        }

        assertEquals(
            "ULTRAFIX_EXECUTION_UNSUPPORTED",
            failure.validation.issues.single().code
        )
        assertEquals(
            "capabilities.supportsUltraFix",
            failure.validation.issues.single().field
        )
    }

    @Test
    fun `task profiles declare concrete input capabilities`() {
        val control = resolve("qualcomm_controlnet_canny_gen5_qnn").profile
        assertEquals(ImageTask.CONTROL_IMAGE, control.task)
        assertTrue(control.capabilities.requiresControlImage)
        assertTrue(control.graph.controlNet != null)

        val edit = resolve("mnn_sana_edit_v2").profile
        assertEquals(ImageTask.IMAGE_EDIT, edit.task)
        assertTrue(edit.capabilities.requiresInputImage)
        assertFalse(edit.capabilities.supportsMask)
        assertEquals(listOf(1, 256), edit.conditioning.textEncoderInputShape)
        assertEquals(listOf(listOf(1, 256, 1)), edit.conditioning.textEncoderOutputShapes)
        assertTrue(edit.tokenizer.separateNegativePrompt)
        assertEquals(256, resolve("mnn_sana_edit_v2").layers.resolved.tokenCount)
        assertEquals(10, edit.defaults.steps)
        assertEquals(2, edit.scheduler.minSteps)
        assertEquals(50, edit.scheduler.maxSteps)
    }

    @Test
    fun `qnn non-default canvas override reconciles ultrafix capability with resized tensor contract`() {
        val sd15Root = java.nio.file.Files.createTempDirectory("qnn-sd15-patch-test").toFile()
        val sdxlRoot = java.nio.file.Files.createTempDirectory("qnn-sdxl-pad-test").toFile()
        try {
            listOf(
                "clip_v2.mnn",
                "tokenizer.json",
                "pos_emb.bin",
                "unet.bin",
                "vae_decoder.bin",
                "vae_encoder.bin",
                "512x768.patch"
            ).forEach { File(sd15Root, it).writeBytes(ByteArray(32)) }
            File(sd15Root, "token_emb.bin").writeBytes(ByteArray(64))
            val sd15Discovery = requireNotNull(
                discoverLocalImageExecutionCapabilities(
                    root = sd15Root,
                    runtime = LocalImageRuntime.QNN_HTP,
                    family = LocalImageModelFamily.SD15
                )
            )
            val sd15Patched = ImageExecutionProfileResolver.resolve(
                input(
                    recommendationId = null,
                    capabilityDiscovery = sd15Discovery,
                    userOverrides = ImageGenerationOverrides(
                        width = 512,
                        height = 768
                    )
                )
            )
            assertEquals(listOf(1, 4, 96, 64), sd15Patched.profile.latent.initialShape)
            assertEquals(listOf(1, 3, 768, 512), sd15Patched.profile.vae.outputShape)
            assertFalse(sd15Patched.profile.capabilities.supportsUltraFix)
            assertTrue(sd15Patched.validation.valid)

            listOf(
                "clip.mnn",
                "clip_2.mnn",
                "clip_2.mnn.weight",
                "tokenizer.json",
                "token_emb.bin",
                "token_emb_2.bin",
                "pos_emb.bin",
                "pos_emb_2.bin",
                "unet.bin",
                "vae_decoder.bin",
                "vae_encoder.bin"
            ).forEach { File(sdxlRoot, it).writeBytes(ByteArray(32)) }
            val sdxlDiscovery = requireNotNull(
                discoverLocalImageExecutionCapabilities(
                    root = sdxlRoot,
                    runtime = LocalImageRuntime.QNN_HTP,
                    family = LocalImageModelFamily.SDXL
                )
            )
            val sdxlAspectPad = ImageExecutionProfileResolver.resolve(
                input(
                    recommendationId = null,
                    family = LocalImageModelFamily.SDXL,
                    capabilityDiscovery = sdxlDiscovery,
                    userOverrides = ImageGenerationOverrides(
                        width = 768,
                        height = 1_024
                    )
                )
            )
            assertEquals(listOf(1, 4, 128, 96), sdxlAspectPad.profile.latent.initialShape)
            assertEquals(listOf(1, 3, 1_024, 768), sdxlAspectPad.profile.vae.outputShape)
            assertFalse(sdxlAspectPad.profile.capabilities.supportsUltraFix)
            assertTrue(sdxlAspectPad.validation.valid)
        } finally {
            sd15Root.deleteRecursively()
            sdxlRoot.deleteRecursively()
        }
    }

    private fun resolve(recommendationId: String): ImageExecutionProfileResolution =
        ImageExecutionProfileResolver.resolve(input(recommendationId = recommendationId))

    private fun input(
        recommendationId: String?,
        fingerprint: String = FINGERPRINT,
        runtime: LocalImageRuntime = LocalImageRuntime.QNN_HTP,
        family: LocalImageModelFamily = LocalImageModelFamily.SD15,
        manifestProfile: ImageExecutionProfile? = null,
        manifestBehavior: ImagePackageBehaviorConfig? = null,
        sidecar: ImageProfileSidecar? = null,
        capabilityDiscovery: ImageCapabilityDiscovery? = null,
        recommendationEvidence: ImageRecommendationEvidence = ImageRecommendationEvidence(),
        userOverrides: ImageGenerationOverrides = ImageGenerationOverrides(),
        deviceHints: ImageDeviceExecutionHints = ImageDeviceExecutionHints(localProfileKnown = true)
    ) = ImageExecutionProfileResolverInput(
        modelFingerprint = fingerprint,
        runtime = runtime,
        family = family,
        recommendationId = recommendationId,
        recommendationRevision = "test-revision",
        manifestProfile = manifestProfile,
        manifestBehavior = manifestBehavior,
        sidecar = sidecar,
        capabilityDiscovery = capabilityDiscovery,
        recommendationEvidence = recommendationEvidence,
        userOverrides = userOverrides,
        deviceHints = deviceHints
    )

    private fun pinnedRecommendationEvidence(recommendationId: String): ImageRecommendationEvidence {
        val model = ModelScopeClient().recommendedModels().single { it.id == recommendationId }
        val bundle = requireNotNull(model.imageEngineBundle)
        val primary = bundle.requiredComponents.single { component ->
            component.role == ImageEngineBundleComponentRole.DIFFUSION
        }
        val bundleRoot = File("bundle-${model.id}")
        val record = LocalImageModelRecord(
            displayName = model.title,
            path = File(bundleRoot, "unet.bin").path,
            fileName = "unet.bin",
            sizeBytes = 1L,
            sha256 = model.id.sha256TestFingerprint(),
            runtime = LocalImageRuntime.QNN_HTP,
            family = LocalImageModelFamily.SD15,
            bundleRoot = bundleRoot.path
        )
        val manifest = JSONObject()
            .put("recommendationId", model.id)
            .put("id", bundle.id)
            .put(
                "components",
                JSONArray().put(
                    JSONObject()
                        .put("role", "DIFFUSION")
                        .put("sourceRepo", primary.repoId)
                        .put("sourcePath", "${primary.fileName}!/unet.bin")
                        .put("path", "unet.bin")
                )
            )
        return localImageRecommendationEvidence(record, bundleRoot, manifest)
    }

    private fun qwenDirectFileRecommendationEvidence(recommendationId: String): ImageRecommendationEvidence {
        val model = ModelScopeClient().recommendedModels().single { it.id == recommendationId }
        val bundle = requireNotNull(model.imageEngineBundle)
        return ImageRecommendationEvidence(
            aliases = listOf(model.id, bundle.id),
            sourceRepositories = listOf(model.repoId),
            // The installed Qwen manifest records every sourcePath directly. There is no archive
            // delimiter here; the exact SHA-256 pins the primary file to the immutable revision.
            artifactPaths = bundle.requiredComponents.map { component -> component.fileName }
        )
    }

    private fun String.sha256TestFingerprint(): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }

    private fun expectResolutionFailure(block: () -> Unit): ImageProfileResolutionException {
        return try {
            block()
            throw AssertionError("Expected profile resolution to fail.")
        } catch (error: ImageProfileResolutionException) {
            error
        }
    }

    private fun ImageResolvedExecution.toNativeEffective() = ImageNativeEffectiveExecution(
        profileId = profileId,
        profileRevision = profileRevision,
        modelFingerprint = modelFingerprint,
        runtime = runtime,
        scheduler = scheduler,
        predictionType = predictionType,
        steps = steps,
        timetableCount = timetableCount,
        unetExecutionCount = unetExecutionCount,
        cfgScale = cfgScale,
        useCfg = useCfg,
        unconditionalBranch = unconditionalBranch,
        tokenizerBackend = tokenizerBackend,
        tokenCount = tokenCount,
        promptWeightingSupported = promptWeightingSupported,
        promptWeightingApplied = false,
        positiveWeightedTokenCount = 0,
        negativeWeightedTokenCount = 0,
        promptWeightFingerprint = "c".repeat(64),
        embeddingDiskDataType = embeddingDiskDataType,
        vaeScalingLocation = vaeScalingLocation,
        vaeScalingFactor = vaeScalingFactor,
        width = width,
        height = height,
        seed = seed,
        graphName = graphName,
        fallback = fallback
    )

    private companion object {
        val FINGERPRINT: String = "a".repeat(64)
        val OTHER_FINGERPRINT: String = "b".repeat(64)
    }

    private fun assertInvalid(block: () -> Unit) {
        try {
            block()
            throw AssertionError("Expected invalid execution selection.")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }
    }
}
