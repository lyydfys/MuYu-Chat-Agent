package com.muyuchat.core.download

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MiniCPM5-15B-A2.5B K4 card contract: the device-validated MCA-calibrated
 * single file under the MCA namespace, no split shards, no draft companion,
 * downloadable on every device.
 */
class MiniCpm5RecommendationTest {
    @Test
    fun lcoVariantsUseIndependentFilesAndOnlyNpuFetchesTheDraft() {
        val cards = ModelScopeClient().userFacingRecommendedModels()
        val hybrid = cards.single { it.id == "minicpm5_lco_hybrid" }
        val npu = cards.single { it.id == "minicpm5_lco_npu_dspark" }
        assertTrue(hybrid.recommendedFileName != npu.recommendedFileName)
        assertTrue(hybrid.ggufShards.isEmpty())
        assertNull(hybrid.dflash2Draft)
        for (card in listOf(hybrid, npu)) {
            assertTrue(card.downloadEligibilityFor("unknown").canDownload)
            assertEquals(RecommendedModelSection.NPU_CHAT, card.section)
            assertTrue(card.revision.matches(Regex("[a-f0-9]{40}")))
            assertEquals(ModelRepositoryProvider.MODELSCOPE, card.provider)
        }
        val primary = npu.ggufShards.single()
        assertEquals(MINICPM5_LCO_SHA256, primary.sha256)
        assertEquals(MINICPM5_LCO_BYTES, primary.expectedSizeBytes)
        val names = listOf(npu.recommendedFileName, DFlash2DraftSpec.FILE_NAME)
        val body = JSONObject().put("Data", JSONObject().put("Files",
            JSONArray(names.reversed().map { JSONObject().put("Path", it) }))).toString()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals(npu.revision, request.url.queryParameter("Revision"))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build()
        val files = ModelScopeClient(http, listOf("https://www.modelscope.cn")).recommendedGgufShardFiles(npu)
        assertEquals(names, files.map { it.relativePath })
        assertEquals(7_280_238_528L, files.sumOf { requireNotNull(it.sizeBytes) })
        assertEquals(npu.dflash2Draft?.sha256, files.last().sha256)
    }

    private val model = ModelScopeClient().userFacingRecommendedModels()
        .single { it.id == "minicpm5_15b_a2_5b_k4" }
    private val k4 = "MiniCPM5-15B-A2.5B-K4.gguf"
    private val k4Size = 8_444_504_096L
    private val k4Sha = "b46d876082b92bc9c43c65743c110803566efca29b4cd8c136b5267bfdd58c30"
    private val bf16Sha = "46fafffe4cfa5349e07837399509bcf513628f97df231a13f6815ed9ffceb018"

    @Test
    fun cardBindsTheValidatedK4SingleFileRelease() {
        assertEquals("lyydfys/MCA-MiniCPM5-15B-A2.5B-K4", model.repoId)
        assertEquals("6943c3f02d9b8ffb96411a5389fd2db6faeddae8", model.revision)
        assertEquals(ModelRepositoryProvider.MODELSCOPE, model.provider)
        assertEquals(ModelScopeRecommendedGroup.QUALITY_CHAT, model.group)
        assertEquals(RecommendedModelSection.CPU_CHAT, model.section)
        assertEquals(RecommendedChatRuntime.GGUF, model.chatRuntime)
        assertEquals(RecommendedComputeBackend.CPU, model.computeBackend)
        assertEquals(RecommendedModelStatus.EXPERIMENTAL, model.status)
        assertEquals(RecommendedModelDownloadPolicy.ALL_DEVICES, model.downloadPolicy)
        assertTrue(model.visibleInRecommendations && model.downloadable)
        assertTrue(model.downloadEligibilityFor("unknown").canDownload)
        assertEquals(12, model.minRamGb)
        assertEquals(k4, model.recommendedFileName)
        assertEquals("K4", model.quant)
        assertTrue(model.ggufShards.isEmpty())
        assertNull(model.dflash2Draft)
        assertTrue(DEFAULT_RECOMMENDED_MODELS.contains(model))
    }

    @Test
    fun k4IsPickedEvenWhenTheRepositoryListsAnotherGgufFirst() {
        val files = listOf(
            entry("MiniCPM5-15B-A2.5B-BF16.gguf", 30_028_199_968L, bf16Sha),
            entry(k4, k4Size, k4Sha)
        )
        val client = client(files)
        val selected = client.recommendedFile(model)
        assertEquals(k4, selected.name)
        assertEquals(k4Size, selected.sizeBytes)
        assertEquals(k4Sha, selected.sha256)
        assertEquals(
            "https://www.modelscope.cn/models/${model.repoId}/resolve/${model.revision}/$k4",
            selected.downloadUrl
        )
        assertEquals(k4, client.listRecommendedFiles(model).first().name)
    }

    @Test
    fun missingK4FallsBackToTheQuantMatchInsteadOfAnotherGguf() {
        val files = listOf(
            entry("MiniCPM5-15B-A2.5B-BF16.gguf", 30_028_199_968L, bf16Sha),
            entry("MiniCPM5-15B-A2.5B-K4-00001.gguf", 1L, "1".repeat(64))
        )
        val selected = client(files).recommendedFile(model)
        assertTrue(selected.name.contains("K4"))
    }

    private fun entry(path: String, size: Long, sha: String) = JSONObject()
        .put("Path", path).put("Name", path).put("Size", size).put("Sha256", sha)

    private fun client(entries: List<JSONObject>): ModelScopeClient {
        val body = JSONObject().put("Data", JSONObject().put("Files", JSONArray(entries))).toString()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("/api/v1/models/${model.repoId}/repo/files", request.url.encodedPath)
            assertEquals(model.revision, request.url.queryParameter("Revision"))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build()
        return ModelScopeClient(http, listOf("https://www.modelscope.cn"))
    }
}
