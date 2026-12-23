package com.muyuchat.core.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogPolicyConsistencyTest {
    private val models = DEFAULT_RECOMMENDED_MODELS
    private val visible = models.filter { it.visibleInRecommendations }

    @Test
    fun unavailableGemma4NpuPlaceholdersAreNotShownInRecommendations() {
        listOf("gemma4_e4b_litertlm_npu", "gemma4_12b_litertlm_npu").forEach { id ->
            val model = models.single { it.id == id }
            assertEquals(RecommendedModelStatus.PENDING_INTEGRATION, model.status)
            assertFalse(model.downloadable)
            assertTrue(model.downloadBlockReason.orEmpty().contains("没有可确认"))
            assertFalse("$id must be hidden until a same-model Qualcomm container exists", model.visibleInRecommendations)
            assertFalse(visible.any { it.id == id })
        }
        assertTrue(visible.single { it.id == "gemma4_e2b_litertlm_npu" }.downloadable)
        assertTrue(visible.none { it.status == RecommendedModelStatus.PENDING_INTEGRATION })
    }

    @Test
    fun blankPendingLiteRtVariantNameNeverFallsBackToAnotherContainer() {
        val pending = models.single { it.id == "gemma4_12b_litertlm_npu" }
        val unrelated = RemoteModelFile(
            repoId = pending.repoId,
            revision = pending.revision,
            path = "gemma-4-12B-it.litertlm",
            name = "gemma-4-12B-it.litertlm",
            sizeBytes = 6_500_000_000L,
            downloadUrl = "https://example.invalid/gemma-4-12B-it.litertlm",
            provider = pending.provider
        )

        val error = runCatching { selectRecommendedModelFile(pending, listOf(unrelated)) }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error!!.message.orEmpty().contains("未发布所选 LiteRT-LM 特化文件"))
        assertTrue(error.message.orEmpty().contains("未回退"))
    }

    @Test
    fun nanbeigeComparisonCardIsExplicitlyExperimentalAndStillDownloadable() {
        val comparison = models.single { it.id == "nanbeige43_3b_geniex" }
        assertEquals(RecommendedModelStatus.EXPERIMENTAL, comparison.status)
        assertTrue(comparison.visibleInRecommendations)
        assertTrue(comparison.downloadable)
        assertTrue(comparison.description.contains("仅用于官方通道对照"))
        assertTrue(comparison.tags.contains("实验"))
        assertTrue(visible.none { it.status == RecommendedModelStatus.NOT_RECOMMENDED })
    }

    @Test
    fun qairtChatCardsResolveFromPinnedOfficialModelScopePublisherRepositories() {
        val expected = mapOf(
            "qwen3_vl_4b_qairt_w4a16" to "Qualcomm-AI-Hub/Qwen3-VL-4B-Instruct",
            "qwen3_06b_qairt_w4a16" to "Qualcomm-AI-Hub/Qwen3-0.6B",
            "qwen3_4b_2507_qairt_w4a16" to "Qualcomm-AI-Hub/Qwen3-4B-Instruct-2507",
            "qwen3_8b_qairt_w4a16" to "Qualcomm-AI-Hub/Qwen3-8B",
            "qwen25_vl_7b_qairt_w4a16" to "Qualcomm-AI-Hub/Qwen2.5-VL-7B-Instruct"
        )
        expected.forEach { (id, repoId) ->
            val model = models.single { it.id == id }
            assertEquals(ModelRepositoryProvider.MODELSCOPE, model.provider)
            assertEquals(repoId, model.repoId)
            assertTrue("$id revision must be immutable", Regex("[0-9a-f]{40}").matches(model.revision))
            assertEquals(RecommendedChatRuntime.GENIEX_QAIRT, model.chatRuntime)
            assertEquals(RecommendedModelStatus.EXPERIMENTAL, model.status)
            assertTrue(model.recommendedFileName.endsWith("-qualcomm_snapdragon_8_elite.zip"))
            assertFalse(model.description.contains("2.51"))
        }
    }
}
