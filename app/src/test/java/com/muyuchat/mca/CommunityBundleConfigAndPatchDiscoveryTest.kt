package com.muyuchat.mca

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CommunityBundleConfigAndPatchDiscoveryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun parsesCommunityBundleConfigJsonWithKarrasAndDefaults() {
        val dir = tempFolder.newFolder("qnn_sdxl_bundle")
        File(dir, "config.json").writeText(
            """
            {
              "default_prompt": "masterpiece, best quality",
              "default_negative_prompt": "lowres, bad anatomy",
              "default_steps": 28,
              "default_cfg": 6.5,
              "default_scheduler": "euler_a_karras"
            }
            """.trimIndent()
        )

        val parsed = readCommunityBundleConfigDefaults(bundleRoot = dir, artifactDirectory = dir)
        assertNotNull(parsed)
        assertEquals("masterpiece, best quality", parsed!!.defaultPrompt)
        assertEquals("lowres, bad anatomy", parsed.defaultNegativePrompt)
        assertEquals(28, parsed.defaultSteps)
        assertEquals(6.5, parsed.defaultCfg!!, 1e-6)
        assertEquals(ImageSchedulerAlgorithm.EULER_A, parsed.defaultScheduler)
        assertTrue(parsed.useKarrasSigmas)
    }

    @Test
    fun scansResolutionAndTokenChunkPatchFilesDistinctly() {
        val sd15Dir = tempFolder.newFolder("sd15_patches")
        File(sd15Dir, "512x768.patch").writeBytes(byteArrayOf(1, 2, 3, 4))
        File(sd15Dir, "768.patch").writeBytes(byteArrayOf(5, 6, 7, 8))
        File(sd15Dir, "154.patch").writeBytes(byteArrayOf(9, 10))

        val sd15Inv = scanCommunityQnnPatchInventory(
            bundleRoot = sd15Dir,
            artifactDirectory = sd15Dir,
            family = LocalImageModelFamily.SD15
        )
        assertEquals("512x768.patch", sd15Inv.patchForResolution(512, 768))
        assertEquals("768.patch", sd15Inv.patchForResolution(768, 768))
        assertEquals("154.patch", sd15Inv.patchForTokenCount(120))
        assertNull(sd15Inv.patchForTokenCount(77))
        assertEquals(154, sd15Inv.maxSupportedTokens)

        val sdxlDir = tempFolder.newFolder("sdxl_patches")
        File(sdxlDir, "154.patch").writeBytes(byteArrayOf(1, 2))
        File(sdxlDir, "231.patch").writeBytes(byteArrayOf(3, 4))
        val sdxlInv = scanCommunityQnnPatchInventory(
            bundleRoot = sdxlDir,
            artifactDirectory = sdxlDir,
            family = LocalImageModelFamily.SDXL
        )
        assertEquals(231, sdxlInv.maxSupportedTokens)
        assertEquals("154.patch", sdxlInv.patchForTokenCount(140))
        assertEquals("231.patch", sdxlInv.patchForTokenCount(200))
    }

    @Test
    fun detectsSplitDitQnnAnimaBundleTopology() {
        val animaDir = tempFolder.newFolder("anima_qnn_bundle")
        File(animaDir, "clip.bin").writeBytes(byteArrayOf(1))
        File(animaDir, "unet_part1.bin").writeBytes(byteArrayOf(2))
        File(animaDir, "unet_part2.bin").writeBytes(byteArrayOf(3))
        File(animaDir, "vae_decoder.bin").writeBytes(byteArrayOf(4))
        assertTrue(isQnnSplitDitAnimaDirectory(animaDir))

        val sdxlDir = tempFolder.newFolder("sdxl_bundle")
        File(sdxlDir, "unet.bin").writeBytes(byteArrayOf(1))
        File(sdxlDir, "vae_decoder.bin").writeBytes(byteArrayOf(2))
        assertFalse(isQnnSplitDitAnimaDirectory(sdxlDir))
    }

    @Test
    fun computesCenteredAspectPadGeometryForFixed1024Canvas() {
        assertNull(LocalImageQnnAspectPadAdapter.computeGeometryOrNull(1_024, 1_024, 1_024))
        assertNull(LocalImageQnnAspectPadAdapter.computeGeometryOrNull(1_024, 700, 1_024))
        val portrait = LocalImageQnnAspectPadAdapter.computeGeometryOrNull(1_024, 768, 1_024)
        assertNotNull(portrait)
        assertEquals(768, portrait!!.targetWidth)
        assertEquals(1_024, portrait.targetHeight)
        assertEquals(128, portrait.offsetX)
        assertEquals(0, portrait.offsetY)

        val landscape = LocalImageQnnAspectPadAdapter.computeGeometryOrNull(1_024, 1_024, 576)
        assertNotNull(landscape)
        assertEquals(0, landscape!!.offsetX)
        assertEquals(224, landscape.offsetY)
    }

    @Test
    fun communityQnnUpscalerDescriptorsProvideAdvisoryRankingWithoutBlockingUnknownChipsets() {
        val elite = communityQnnUpscalerDescriptorsForSoc("SM8750P")
        assertTrue(elite.size >= 2)
        assertTrue(elite.all { it.socSuffix == "8gen4" && it.fileName.endsWith("_8gen4.bin") })
        assertTrue(elite.all { d -> d.mirrorUrls.all { it.endsWith("/upscaler_8gen4.bin") } })

        val gen3 = communityQnnUpscalerDescriptorsForSoc("SM8650")
        assertTrue(gen3.size >= 2)
        assertTrue(gen3.all { it.socSuffix == "8gen3" && it.fileName.endsWith("_8gen3.bin") })
        assertTrue(gen3.all { d -> d.mirrorUrls.all { it.endsWith("/upscaler_8gen3.bin") } })

        val unknown = communityQnnUpscalerDescriptorsForSoc("UnknownVendorSoC-9999")
        assertTrue(unknown.size >= 2)
        assertTrue(unknown.all { it.socSuffix == "min" && it.mirrorUrls.isNotEmpty() })
        assertTrue(unknown.all { d -> d.mirrorUrls.all { it.endsWith("/upscaler_min.bin") } })
    }

    @Test
    fun parsesLocalDreamModelInfoAndDiffusersSchedulerFallback() {
        val dir = tempFolder.newFolder("local_dream_lcm_bundle")
        File(dir, "model_info.json").writeText(
            """
            {
              "prompt": "a cute pig",
              "negative_prompt": "blurry",
              "num_inference_steps": 6,
              "guidance_scale": 1.5
            }
            """.trimIndent()
        )
        val schedulerDir = File(dir, "scheduler").apply { mkdirs() }
        File(schedulerDir, "scheduler_config.json").writeText(
            """
            {
              "_class_name": "LCMScheduler",
              "use_karras_sigmas": false
            }
            """.trimIndent()
        )

        val parsed = readCommunityBundleConfigDefaults(bundleRoot = dir, artifactDirectory = dir)
        assertNotNull(parsed)
        assertEquals("a cute pig", parsed!!.defaultPrompt)
        assertEquals("blurry", parsed.defaultNegativePrompt)
        assertEquals(6, parsed.defaultSteps)
        assertEquals(1.5, parsed.defaultCfg!!, 1e-6)
        assertEquals(ImageSchedulerAlgorithm.LCM, parsed.defaultScheduler)
        assertFalse(parsed.useKarrasSigmas)
    }

    @Test
    fun infersCommunityFamiliesAndQnnRuntimeWithoutClipPrefix() {
        assertEquals(LocalImageModelFamily.SD15, LocalImageModelFamily.infer("dreamshaper-7-lcm-f16.gguf"))
        assertEquals(LocalImageModelFamily.SD15, LocalImageModelFamily.infer("absolutereality_v181.safetensors"))
        assertEquals(LocalImageModelFamily.SDXL, LocalImageModelFamily.infer("cyberrealisticxl_v5.safetensors"))

        val qnnDir = tempFolder.newFolder("qnn_text_encoder_bundle")
        val unetFile = File(qnnDir, "unet.bin").apply { writeBytes(byteArrayOf(1)) }
        File(qnnDir, "text_encoder.bin").writeBytes(byteArrayOf(2))
        File(qnnDir, "vae_decoder.bin").writeBytes(byteArrayOf(3))
        assertEquals(LocalImageRuntime.QNN_HTP, inferLocalImageRuntimeForBundle(qnnDir, unetFile))
    }

    @Test
    fun discoversLocalDreamSingleClipMnnQnnSd15BundleWithLcmNameHints() {
        val bundleDir = tempFolder.newFolder("qnn_single_clip_sd15")
        File(bundleDir, "clip.mnn").writeBytes(byteArrayOf(1))
        File(bundleDir, "unet.bin").writeBytes(byteArrayOf(2))
        File(bundleDir, "vae_decoder.bin").writeBytes(byteArrayOf(3))
        File(bundleDir, "tokenizer.json").writeText("{}")
        File(bundleDir, "token_emb.bin").writeBytes(byteArrayOf(4))
        File(bundleDir, "pos_emb.bin").writeBytes(byteArrayOf(5))

        val capability = discoverLocalImageExecutionCapabilities(
            root = bundleDir,
            runtime = LocalImageRuntime.QNN_HTP,
            family = LocalImageModelFamily.CUSTOM,
            nameHints = "dreamshaper-7-lcm-qnn"
        )
        assertNotNull(capability)
        assertEquals(LocalImageModelFamily.SD15, capability!!.family)
        assertEquals(ImageWorkerStrategy.SHARED_UNET_VAE, capability.graph!!.workerStrategy)
        assertEquals(ImageSchedulerAlgorithm.LCM, capability.scheduler!!.algorithm)
        assertEquals(6, capability.defaults!!.steps)
        assertEquals(1.5, capability.defaults!!.cfgScale, 1e-6)
        assertTrue(capability.defaults!!.useCfg)
    }

    @Test
    fun genericSdcppFallbackAppliesDistilledDefaultsForExternalLcmLightningTurboAndHyperCheckpoints() {
        val lcmResolution = ImageExecutionProfileResolver.resolve(
            ImageExecutionProfileResolverInput(
                modelFingerprint = "f".repeat(64),
                runtime = LocalImageRuntime.STABLE_DIFFUSION_CPP,
                family = LocalImageModelFamily.infer("dreamshaper-7-lcm-f16.gguf"),
                recommendationEvidence = ImageRecommendationEvidence(
                    artifactPaths = listOf("/models/dreamshaper-7-lcm-f16.gguf")
                )
            )
        )
        assertEquals(ImageProfileSource.GENERIC_FALLBACK, lcmResolution.profile.provenance.primarySource)
        assertEquals(LocalImageModelFamily.SD15, lcmResolution.profile.family)
        assertEquals(ImageSchedulerAlgorithm.LCM, lcmResolution.profile.scheduler.algorithm)
        assertEquals(6, lcmResolution.profile.defaults.steps)
        assertEquals(1.5, lcmResolution.profile.defaults.cfgScale, 1e-6)
        assertTrue(lcmResolution.profile.defaults.useCfg)

        val turboResolution = ImageExecutionProfileResolver.resolve(
            ImageExecutionProfileResolverInput(
                modelFingerprint = "e".repeat(64),
                runtime = LocalImageRuntime.STABLE_DIFFUSION_CPP,
                family = LocalImageModelFamily.SDXL,
                recommendationEvidence = ImageRecommendationEvidence(
                    artifactPaths = listOf("/models/sdxl-turbo-q4_k_m.gguf")
                )
            )
        )
        assertEquals(4, turboResolution.profile.defaults.steps)
        assertEquals(1.0, turboResolution.profile.defaults.cfgScale, 1e-6)
        assertFalse(turboResolution.profile.defaults.useCfg)

        val lightningResolution = ImageExecutionProfileResolver.resolve(
            ImageExecutionProfileResolverInput(
                modelFingerprint = "d".repeat(64),
                runtime = LocalImageRuntime.STABLE_DIFFUSION_CPP,
                family = LocalImageModelFamily.SDXL,
                recommendationEvidence = ImageRecommendationEvidence(
                    artifactPaths = listOf("/models/realvisxl-v4-lightning.safetensors")
                )
            )
        )
        assertEquals(4, lightningResolution.profile.defaults.steps)
        assertEquals(1.5, lightningResolution.profile.defaults.cfgScale, 1e-6)
        assertTrue(lightningResolution.profile.defaults.useCfg)
    }
}
