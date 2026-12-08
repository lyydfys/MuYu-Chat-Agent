package com.muyuchat.mca

import java.io.File
import java.io.RandomAccessFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CommunityImageBundleAutoTopologyTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fingerprint = "b".repeat(64)

    @Test
    fun `unpinned community pony sdxl qnn bundle auto-detects dual-clip split topology without manifest`() {
        val root = tempFolder.newFolder("pony-diffusion-v6-xl-qnn")
        writeStubFile(root, "clip.mnn", 16)
        writeStubFile(root, "clip_2.mnn", 16)
        writeStubFile(root, "clip_2.mnn.weight", 16)
        writeStubFile(root, "tokenizer.json", 32)
        writeExactSizeFile(root, "token_emb.bin", 75_890_688L)
        writeStubFile(root, "token_emb_2.bin", 16)
        writeStubFile(root, "pos_emb.bin", 16)
        writeStubFile(root, "pos_emb_2.bin", 16)
        writeStubFile(root, "unet.bin", 64)
        writeStubFile(root, "vae_decoder.bin", 64)
        writeStubFile(root, "vae_encoder.bin", 64)

        assertEquals(
            LocalImageModelFamily.SDXL,
            inferLocalImageFamilyFromBundleTopology(root, "unrecognized-folder-name")
        )
        assertEquals(LocalImageModelFamily.SDXL, LocalImageModelFamily.infer(root.name))

        val discovery = discoverLocalImageExecutionCapabilities(
            root = root,
            runtime = LocalImageRuntime.QNN_HTP,
            family = LocalImageModelFamily.CUSTOM
        )
        assertNotNull(discovery)
        val resolution = ImageExecutionProfileResolver.resolve(
            ImageExecutionProfileResolverInput(
                modelFingerprint = fingerprint,
                runtime = LocalImageRuntime.QNN_HTP,
                family = LocalImageModelFamily.CUSTOM,
                recommendationId = null,
                capabilityDiscovery = discovery
            )
        )
        assertTrue(resolution.validation.issues.toString(), resolution.validation.valid)
        val profile = resolution.profile
        assertEquals(LocalImageModelFamily.SDXL, profile.family)
        assertEquals(ImageModelVariant.SDXL_BASE, profile.variant)
        assertEquals(1_024, profile.defaults.width)
        assertEquals(1_024, profile.defaults.height)
        assertEquals(0, profile.tokenizer.padId)
        assertEquals(ImageClipPadRule.ZERO, profile.tokenizer.clip2PadRule)
        assertEquals(ImageWorkerStrategy.SPLIT_UNET_VAE, profile.graph.workerStrategy)
        assertTrue(profile.graph.configSidecars.contains("clip_2.mnn.weight"))
        assertTrue(profile.capabilities.supportsPromptWeighting)
        assertTrue(profile.capabilities.supportsTextualInversion)
        assertTrue(profile.hasExecutableQnnImg2ImgTopology())
        assertTrue(profile.capabilities.supportsUltraFix)
        assertFalse(profile.capabilities.supportsLivePreview)
    }

    @Test
    fun `unpinned community sd15 qnn bundle unlocks shared vae live preview and img2img`() {
        val root = tempFolder.newFolder("chilloutmix-ni-qnn228")
        writeStubFile(root, "clip_v2.mnn", 16)
        writeStubFile(root, "tokenizer.json", 32)
        writeExactSizeFile(root, "token_emb.bin", 75_890_688L)
        writeStubFile(root, "pos_emb.bin", 16)
        writeStubFile(root, "unet.bin", 64)
        writeStubFile(root, "vae_decoder.bin", 64)
        writeStubFile(root, "vae_encoder.bin", 64)

        assertEquals(LocalImageModelFamily.SD15, LocalImageModelFamily.infer(root.name))

        val discovery = discoverLocalImageExecutionCapabilities(
            root = root,
            runtime = LocalImageRuntime.QNN_HTP,
            family = LocalImageModelFamily.CUSTOM
        )
        assertNotNull(discovery)
        val resolution = ImageExecutionProfileResolver.resolve(
            ImageExecutionProfileResolverInput(
                modelFingerprint = fingerprint,
                runtime = LocalImageRuntime.QNN_HTP,
                family = LocalImageModelFamily.CUSTOM,
                recommendationId = null,
                capabilityDiscovery = discovery
            )
        )
        assertTrue(resolution.validation.issues.toString(), resolution.validation.valid)
        val profile = resolution.profile
        assertEquals(LocalImageModelFamily.SD15, profile.family)
        assertEquals(512, profile.defaults.width)
        assertEquals(512, profile.defaults.height)
        assertEquals(49_407, profile.tokenizer.padId)
        assertEquals(ImageWorkerStrategy.SHARED_UNET_VAE, profile.graph.workerStrategy)
        assertTrue(profile.hasSharedQnnVaePreviewTopology())
        assertTrue(profile.capabilities.supportsLivePreview)
        assertTrue(profile.hasExecutableQnnImg2ImgTopology())
        assertTrue(profile.capabilities.supportsUltraFix)
        assertTrue(profile.capabilities.supportsPromptWeighting)
        assertTrue(profile.capabilities.supportsTextualInversion)
    }

    @Test
    fun `unpinned community dmd2 sdxl qnn bundle infers 4-step cfg 1 distilled schedule`() {
        val root = tempFolder.newFolder("illustrious-dmd2-4step-qnn")
        writeStubFile(root, "clip.mnn", 16)
        writeStubFile(root, "clip_2.mnn", 16)
        writeStubFile(root, "clip_2.mnn.weight", 16)
        writeStubFile(root, "tokenizer.json", 32)
        writeExactSizeFile(root, "token_emb.bin", 75_890_688L)
        writeStubFile(root, "token_emb_2.bin", 16)
        writeStubFile(root, "pos_emb.bin", 16)
        writeStubFile(root, "pos_emb_2.bin", 16)
        writeStubFile(root, "unet.bin", 64)
        writeStubFile(root, "vae_decoder.bin", 64)

        val discovery = discoverLocalImageExecutionCapabilities(
            root = root,
            runtime = LocalImageRuntime.QNN_HTP,
            family = LocalImageModelFamily.CUSTOM
        )
        val resolution = ImageExecutionProfileResolver.resolve(
            ImageExecutionProfileResolverInput(
                modelFingerprint = fingerprint,
                runtime = LocalImageRuntime.QNN_HTP,
                family = LocalImageModelFamily.CUSTOM,
                recommendationId = null,
                capabilityDiscovery = discovery
            )
        )
        assertTrue(resolution.validation.issues.toString(), resolution.validation.valid)
        val profile = resolution.profile
        assertEquals(LocalImageModelFamily.SDXL, profile.family)
        assertEquals(ImageModelVariant.DMD2_ALT, profile.variant)
        assertEquals(4, profile.defaults.steps)
        assertEquals(1.0, profile.defaults.cfgScale, 0.0)
        assertFalse(profile.defaults.useCfg)
        assertFalse(profile.capabilities.supportsNegativePrompt)
    }

    @Test
    fun `unpinned mnn sd15 bundle resolves graph-internal conditioning and mnn_mtok`() {
        val root = tempFolder.newFolder("custom-anime-mnn-sd15")
        writeStubFile(root, "text_encoder.mnn", 16)
        writeStubFile(root, "unet.mnn", 64)
        writeStubFile(root, "vae_decoder.mnn", 64)

        val discovery = discoverLocalImageExecutionCapabilities(
            root = root,
            runtime = LocalImageRuntime.MNN_DIFFUSION,
            family = LocalImageModelFamily.CUSTOM
        )
        val resolution = ImageExecutionProfileResolver.resolve(
            ImageExecutionProfileResolverInput(
                modelFingerprint = fingerprint,
                runtime = LocalImageRuntime.MNN_DIFFUSION,
                family = LocalImageModelFamily.CUSTOM,
                recommendationId = null,
                capabilityDiscovery = discovery
            )
        )
        assertTrue(resolution.validation.issues.toString(), resolution.validation.valid)
        val profile = resolution.profile
        assertEquals(LocalImageRuntime.MNN_DIFFUSION, profile.runtime)
        assertEquals(LocalImageModelFamily.SD15, profile.family)
        assertEquals(ImageTokenizerBackend.MNN_MTOK, profile.tokenizer.backend)
        assertEquals(512, profile.defaults.width)
        assertEquals(ImageSchedulerAlgorithm.DPMPP_2M, profile.scheduler.algorithm)
    }

    private fun writeStubFile(root: File, relativePath: String, bytes: Int) {
        val target = File(root, relativePath)
        target.parentFile?.mkdirs()
        target.writeBytes(ByteArray(bytes) { index -> (index % 127 + 1).toByte() })
    }

    private fun writeExactSizeFile(root: File, relativePath: String, sizeBytes: Long) {
        val target = File(root, relativePath)
        target.parentFile?.mkdirs()
        RandomAccessFile(target, "rw").use { raf ->
            raf.setLength(sizeBytes)
        }
    }
}
