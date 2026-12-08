package com.muyuchat.core.download

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommunityQnnRepoResolutionTest {

    @Test
    fun resolvesHuggingFaceUrlsPrefixesAndKnownCommunityOwners() {
        val client = ModelScopeClient()

        assertEquals(
            Triple("xororz/sdxl-qnn", "main", ModelRepositoryProvider.HUGGING_FACE),
            client.resolveEngineRepoTarget("https://hf-mirror.com/xororz/sdxl-qnn")
        )
        assertEquals(
            Triple("xororz/sd-qnn", "v2.28", ModelRepositoryProvider.HUGGING_FACE),
            client.resolveEngineRepoTarget("https://huggingface.co/xororz/sd-qnn/tree/v2.28")
        )
        assertEquals(
            Triple("xororz/sdxl-qnn", "main", ModelRepositoryProvider.HUGGING_FACE),
            client.resolveEngineRepoTarget("hf:xororz/sdxl-qnn")
        )
        assertEquals(
            Triple("YuuiKurata/animagineXL_qnn2.28", "main", ModelRepositoryProvider.HUGGING_FACE),
            client.resolveEngineRepoTarget("huggingface:YuuiKurata/animagineXL_qnn2.28")
        )
        assertEquals(
            Triple("xororz/sdxl-qnn", "main", ModelRepositoryProvider.HUGGING_FACE),
            client.resolveEngineRepoTarget("xororz/sdxl-qnn")
        )
        assertEquals(
            Triple("YuuiKurata/animagineXL_qnn2.28", "main", ModelRepositoryProvider.HUGGING_FACE),
            client.resolveEngineRepoTarget("YuuiKurata/animagineXL_qnn2.28")
        )
        assertEquals(
            Triple("Qwen/Qwen2.5-0.5B-Instruct", "master", ModelRepositoryProvider.MODELSCOPE),
            client.resolveEngineRepoTarget("Qwen/Qwen2.5-0.5B-Instruct")
        )
    }

    @Test
    fun listEngineFilesListsCommunityQnnZipsFromHuggingFaceMirror() {
        val capturedUrls = mutableListOf<String>()
        val treeJson = JSONArray()
            .put(
                JSONObject()
                    .put("type", "file")
                    .put("path", "PonyDiffusionV6XL_qnn2.28_8gen3.zip")
                    .put("size", 2_300_000_000L)
            )
            .put(
                JSONObject()
                    .put("type", "file")
                    .put("path", "IllustriousXL_v0.1_8elite.zip")
                    .put("size", 2_450_000_000L)
            )
            .put(
                JSONObject()
                    .put("type", "file")
                    .put("path", "README.md")
                    .put("size", 4096L)
            )

        val okHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                capturedUrls += request.url.toString()
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(treeJson.toString().toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val client = ModelScopeClient(
            client = okHttp,
            huggingFaceEndpoints = listOf("https://hf-mirror.test")
        )
        val files = client.listEngineFiles("https://hf-mirror.com/xororz/sdxl-qnn")

        assertEquals(
            listOf("https://hf-mirror.test/api/models/xororz/sdxl-qnn/tree/main?recursive=true"),
            capturedUrls
        )
        assertEquals(
            listOf("PonyDiffusionV6XL_qnn2.28_8gen3.zip", "IllustriousXL_v0.1_8elite.zip"),
            files.map { it.name }
        )
        assertTrue(files.all { it.provider == ModelRepositoryProvider.HUGGING_FACE })
        assertTrue(files.all { it.isImageModelCandidate() })
        assertTrue(files.all { it.fileKind() == RemoteModelFileKind.IMAGE_MODEL })
    }

    @Test
    fun classifiesCommunityImageZipsWithoutMisclassifyingChatQnnZips() {
        val imageCandidates = listOf(
            remoteZip("xororz/sdxl-qnn", "PonyDiffusionV6XL_qnn2.28_8gen3.zip"),
            remoteZip("xororz/sdxl-qnn", "IllustriousXL_v0.1_8elite.zip"),
            remoteZip("xororz/sdxl-qnn", "NoobAI-XL-Vpred-1.0_8gen2.zip"),
            remoteZip("xororz/sd-qnn", "ChilloutMix_Ni_Fix_8gen3.zip"),
            remoteZip("xororz/sd-qnn", "AnythingV5_min.zip"),
            remoteZip("xororz/sd-qnn", "Counterfeit-V3.0_8gen1.zip"),
            remoteZip("community/custom", "MyStylePack_qnn2.28_8gen3.zip")
        )
        imageCandidates.forEach { file ->
            assertTrue("Expected ${file.name} to be image candidate", file.isImageModelCandidate())
            assertEquals("Expected IMAGE_MODEL for ${file.name}", RemoteModelFileKind.IMAGE_MODEL, file.fileKind())
        }

        val chatQnnZips = listOf(
            remoteZip("qualcomm/qnn-chat", "Qwen3-0.6B-QNN2.28_8gen3.zip"),
            remoteZip("qualcomm/qnn-chat", "Llama-3.2-1B-QNN_8elite.zip"),
            remoteZip("qualcomm/qnn-chat", "DeepSeek-R1-Distill-QNN_8gen2.zip")
        )
        chatQnnZips.forEach { file ->
            assertFalse("Expected chat archive ${file.name} not to be misclassified as image", file.isImageModelCandidate())
        }
    }

    private fun remoteZip(repoId: String, name: String): RemoteModelFile = RemoteModelFile(
        repoId = repoId,
        revision = "main",
        path = name,
        name = name,
        sizeBytes = 1_500_000_000L,
        downloadUrl = "https://hf-mirror.com/$repoId/resolve/main/$name",
        provider = ModelRepositoryProvider.HUGGING_FACE
    )
}
