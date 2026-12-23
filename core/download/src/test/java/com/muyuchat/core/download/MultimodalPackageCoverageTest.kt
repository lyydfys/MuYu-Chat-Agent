package com.muyuchat.core.download

import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Round-3 multimodal package coverage: same-repository mmproj for GenieX
 * llama.cpp cards, official/community GGUF vision bundles, and the sharded
 * Qwen4 projector attachment.
 */
class MultimodalPackageCoverageTest {
    private val models = DEFAULT_RECOMMENDED_MODELS.associateBy { it.id }

    @Test
    fun genieXLlamaCppCardsCarrySameRepositoryProjectorBundles() {
        val expected = mapOf(
            "qwen35_2b_q4_0_geniex" to Pair("Qwen3.5-2B-Q4_0.gguf", "mmproj-F16.gguf"),
            "qwen35_4b_q4_0_geniex" to Pair("Qwen3.5-4B-Q4_0.gguf", "mmproj-F16.gguf"),
            "qwen35_9b_q4_0_geniex" to Pair("Qwen3.5-9B-Q4_0.gguf", "mmproj-F16.gguf"),
            "gemma4_e2b_qat_q4_0_geniex" to Pair("gemma-4-E2B_q4_0-it.gguf", "gemma-4-E2B-it-mmproj.gguf"),
            "gemma4_e4b_qat_q4_0_geniex" to Pair("gemma-4-E4B_q4_0-it.gguf", "gemma-4-E4B-it-mmproj.gguf"),
            "gemma4_26b_a4b_qat_q4_0_geniex" to Pair("gemma-4-26B_q4_0-it.gguf", "gemma-4-26B-it-mmproj.gguf"),
            "ministral_3_3b_q4_0_geniex" to Pair("Ministral-3-3B-Instruct-2512-Q4_0.gguf", "mmproj-F16.gguf")
        )
        expected.forEach { (id, files) ->
            val model = requireNotNull(models[id]) { id }
            val bundle = requireNotNull(model.visionModelBundle) { "$id must carry a vision bundle" }
            assertEquals(RecommendedChatRuntime.GENIEX_LLAMA_CPP, model.chatRuntime)
            assertEquals(VisionModelBundleRuntime.GGUF_MMPROJ, bundle.runtime)
            assertTrue(bundle.downloadProjectorByDefault)
            assertEquals(listOf(VisionModelBundleComponentRole.MAIN_MODEL, VisionModelBundleComponentRole.PROJECTOR),
                bundle.components.map { it.role })
            assertEquals(files.first, bundle.components.single { it.role == VisionModelBundleComponentRole.MAIN_MODEL }.fileName)
            assertEquals(files.second, bundle.components.single { it.role == VisionModelBundleComponentRole.PROJECTOR }.fileName)
            val main = bundle.components.single { it.role == VisionModelBundleComponentRole.MAIN_MODEL }
            assertEquals(model.repoId, main.repoId)
            assertEquals(model.revision, main.revision)
            assertTrue(model.tags.contains("图文聊天"))
            assertTrue(model.tags.contains("mmproj"))
            assertTrue(model.description.contains("mmproj"))
            assertTrue(model.description.contains("尚未"))
        }
    }

    @Test
    fun newAndUpgradedGgufCardsHaveMainPlusProjectorBundles() {
        val expected = mapOf(
            "gemma4_e2b_qat_q4_0_gguf" to "gemma-4-E2B-it-mmproj.gguf",
            "gemma4_e4b_qat_q4_0_gguf" to "gemma-4-E4B-it-mmproj.gguf",
            "qwen35_08b_abliterated_gguf" to "Huihui-Qwen3.5-0.8B-abliterated.mmproj-f16.gguf",
            "qwen35_4b_abliterated_gguf" to "Huihui-Qwen3.5-4B-abliterated.mmproj-f16.gguf",
            "qwen35_9b_abliterated_gguf" to "Huihui-Qwen3.5-9B-abliterated.mmproj-f16.gguf",
            "gemma4_e2b_uncensored_gguf" to "mmproj-model-bf16.gguf",
            "gemma4_e4b_uncensored_gguf" to "mmproj-model-bf16.gguf",
            "nemotron_35_bolt_e4b_q4_k_m_gguf" to "Nemotron-3.5-Bolt-E4B-mmproj-BF16.gguf"
        )
        expected.forEach { (id, projector) ->
            val model = requireNotNull(models[id]) { id }
            val bundle = requireNotNull(model.visionModelBundle) { "$id must carry a vision bundle" }
            assertEquals(RecommendedChatRuntime.GGUF, model.chatRuntime)
            assertEquals(projector, bundle.components.single { it.role == VisionModelBundleComponentRole.PROJECTOR }.fileName)
            val main = bundle.components.single { it.role == VisionModelBundleComponentRole.MAIN_MODEL }
            val projectorComponent = bundle.components.single { it.role == VisionModelBundleComponentRole.PROJECTOR }
            assertEquals(model.repoId, main.repoId)
            assertEquals(model.revision, main.revision)
            assertEquals(model.repoId, projectorComponent.repoId)
            assertEquals(model.revision, projectorComponent.revision)
            assertTrue(projectorComponent.provider == model.provider)
            assertTrue(model.tags.contains("图文聊天"))
            assertTrue(model.tags.contains("mmproj"))
        }
        assertEquals("huihui-ai/Huihui-gemma-4-E2B-it-qat-q4_0-unquantized-abliterated-GGUF", models.getValue("gemma4_e2b_uncensored_gguf").repoId)
        assertEquals("huihui-ai/Huihui-gemma-4-E4B-it-qat-q4_0-unquantized-abliterated-GGUF", models.getValue("gemma4_e4b_uncensored_gguf").repoId)
    }

    @Test
    fun qwen4SplitCardsResolveAndPinTheirProjector() {
        val ud = requireNotNull(models["qwen4_35b_a3b_ud_iq1_s"])
        assertTrue(ud.ggufShards.size == 2)
        val projector = requireNotNull(ud.ggufShardProjector)
        assertEquals("unsloth/Qwen4-35B-A3B-GGUF", projector.repoId)
        assertEquals("mmproj-F16.gguf", projector.fileName)
        assertEquals(899_283_200L, projector.expectedSizeBytes)
        assertEquals("3805de49141d2695d7d399ec67766b9f9d9b5f7b00050c1f3e78b3793be77ac6", projector.sha256)

        val files = listOf(
            remote(ud.repoId, ud.revision, ud.ggufShards[0].fileName, 9_752_076_384L),
            remote(ud.repoId, ud.revision, ud.ggufShards[1].fileName, 11_520_258_240L),
            remote(
                projector.repoId, projector.revision, "mmproj-F16.gguf", 899_283_200L,
                sha256 = "3805de49141d2695d7d399ec67766b9f9d9b5f7b00050c1f3e78b3793be77ac6"
            )
        )
        val port = fakePort(mapOf(
            ud.repoId to files.filter { it.repoId == ud.repoId },
            projector.repoId to files.filter { it.repoId == projector.repoId }
        ))
        val resolved = recommendedGgufShardFilesVia(port, ud)

        assertEquals(3, resolved.size)
        assertEquals(listOf(ud.ggufShards[0].fileName, ud.ggufShards[1].fileName, "mmproj-F16.gguf"), resolved.map { it.path })
        assertEquals(VisionModelBundleComponentRole.PROJECTOR, resolved.last().visionBundleRole)
        assertEquals("mmproj-F16.gguf", resolved.last().relativePath)
        assertEquals(899_283_200L, resolved.last().sizeBytes)

        val hex = requireNotNull(models["qwen4_35b_a3b_hexq2k_dflash2"])
        val hexProjector = requireNotNull(hex.ggufShardProjector)
        assertEquals("unsloth/Qwen4-35B-A3B-GGUF", hexProjector.repoId)
        assertEquals("mmproj-F16.gguf", hexProjector.fileName)
        assertNotNull(hex.dflash2Draft)
    }

    private fun remote(repo: String, rev: String, path: String, size: Long, sha256: String? = null): RemoteModelFile =
        RemoteModelFile(
            repoId = repo,
            revision = rev,
            path = path,
            name = path.substringAfterLast('/'),
            sizeBytes = size,
            sha256 = sha256,
            downloadUrl = "https://example.invalid/$path",
            provider = ModelRepositoryProvider.HUGGING_FACE
        )

    private fun fakePort(byRepo: Map<String, List<RemoteModelFile>>): ModelScopeRecommendedCatalogPort =
        object : ModelScopeRecommendedCatalogPort {
            override val client: OkHttpClient = OkHttpClient()
            override val huggingFaceEndpoints: List<String> = listOf("https://huggingface.co")

            override fun listModelFiles(
                input: String,
                revision: String,
                provider: ModelRepositoryProvider,
                extensions: Set<String>
            ): List<RemoteModelFile> = byRepo[input].orEmpty()

            override fun listGgufFiles(
                input: String,
                revision: String,
                provider: ModelRepositoryProvider
            ): List<RemoteModelFile> = byRepo[input].orEmpty()

            override fun pinnedQairtImageReleaseAssetIntegrity(
                modelId: String,
                resolvedName: String,
                recommendedName: String
            ): Pair<Long?, String?> = null to null
        }
}
