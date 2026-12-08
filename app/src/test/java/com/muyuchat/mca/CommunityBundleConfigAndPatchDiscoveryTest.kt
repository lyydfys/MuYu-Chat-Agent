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
}
