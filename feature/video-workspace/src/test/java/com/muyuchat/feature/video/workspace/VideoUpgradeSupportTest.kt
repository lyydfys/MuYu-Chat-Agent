package com.muyuchat.feature.video.workspace

import com.muyuchat.core.video.contract.VideoLoraFamily
import com.muyuchat.feature.video.workspace.lora.VideoCustomLoraStore
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoUpgradeSupportTest {

    private fun fakeSafetensors(headerJson: String): ByteArray {
        val h = headerJson.toByteArray(Charsets.UTF_8)
        return ByteBuffer.allocate(8 + h.size + 16).order(ByteOrder.LITTLE_ENDIAN).putLong(h.size.toLong()).put(h).array()
    }

    @Test
    fun `custom lora store imports deduplicates updates and deletes cleanly`() {
        val dir = Files.createTempDirectory("mca_lora_test").toFile()
        try {
            val store = VideoCustomLoraStore(dir)
            val bytes = fakeSafetensors("""{"double_blocks.0.adaln_proj.lora_A.weight":{"dtype":"BF16","shape":[8,8],"data_offsets":[0,8]}}""")
            val first = store.importFromStream("MyDance.safetensors", { ByteArrayInputStream(bytes) }, bytes.size.toLong())
            assertTrue(first is VideoCustomLoraStore.ImportResult.Imported)
            val imported = (first as VideoCustomLoraStore.ImportResult.Imported)
            assertFalse(imported.deduplicated)
            assertEquals(VideoLoraFamily.MINIMAX_H3, imported.entry.family)

            val dup = store.importFromStream("MyDanceCopy.safetensors", { ByteArrayInputStream(bytes) }, bytes.size.toLong())
            assertTrue((dup as VideoCustomLoraStore.ImportResult.Imported).deduplicated)

            assertTrue(store.updateCustomMetadata(imported.entry.id, triggerWords = "kpop dance"))
            assertEquals("kpop dance", store.listCustom().single().triggerWords)

            assertTrue(store.deleteCustomLora(imported.entry.id))
            assertTrue(store.listCustom().isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `H3 ETA estimator aligns with measured SM8550 anchors`() {
        val eta22 = MiniMaxH3EtaEstimator.estimateSeconds(
            width = 384,
            height = 576,
            frames = 22,
            ditMode = "flash_14b_q6k",
            recipe = "turbo_4step_r64",
            vaeMode = "stock_36l",
            vaeBackend = "htp",
            upscaleMode = "off",
            faceRestoreEnabled = false,
            rifeFactor = 1,
            isImageToVideo = true,
        )
        // Measured on device: 8,286 s (~138 min)
        assertTrue("expected ~8286s, got $eta22", eta22 in 7_500..9_200)

        val eta5 = MiniMaxH3EtaEstimator.estimateSeconds(
            width = 320,
            height = 480,
            frames = 5,
            ditMode = "flash_14b_q6k",
            recipe = "turbo_4step_r64",
            vaeMode = "stock_36l",
            vaeBackend = "htp",
            upscaleMode = "off",
            faceRestoreEnabled = false,
            rifeFactor = 1,
            isImageToVideo = true,
        )
        assertTrue("5f should be much faster than 22f ($eta5 vs $eta22)", eta5 < eta22 / 2)
        assertEquals(384 to 576, MiniMaxH3EtaEstimator.closestH3Resolution(1024, 1536))
        assertEquals(576 to 384, MiniMaxH3EtaEstimator.closestH3Resolution(1536, 1024))
        assertEquals(640 to 352, MiniMaxH3EtaEstimator.closestH3Resolution(1920, 1080))
        assertEquals(VideoAspectRatioPreset.PORTRAIT_9_16, MiniMaxH3EtaEstimator.closestWanAspect(1024, 1536))
        assertEquals(VideoAspectRatioPreset.LANDSCAPE_16_9, MiniMaxH3EtaEstimator.closestWanAspect(1920, 1080))
        assertEquals(6, SimpleVideoSceneTemplates.ALL.size)
    }
}
