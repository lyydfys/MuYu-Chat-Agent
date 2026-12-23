package com.muyuchat.core.download

import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #10 is a text-only MNN card after its legacy MNN 3.5.0 visual graph was found
 * unloadable; #11 keeps its published visual tower and now requires it, so a
 * missing visual file fails resolution instead of silently installing a
 * text-only folder under a vision card.
 */
class MnnVisionSemanticsTest {
    private val legacy = DEFAULT_RECOMMENDED_MODELS.single { it.id == "qwen35_08b_uncensored_mnn" }
    private val vision = DEFAULT_RECOMMENDED_MODELS.single { it.id == "qwen35_2b_q4" }

    @Test
    fun legacyUncensoredCardDownloadsOnlyTextComponents() {
        val bundle = requireNotNull(legacy.mnnModelBundle)

        assertEquals(MnnModelBundleInstallProfile.TEXT_ONLY, bundle.installProfile)
        assertFalse(bundle.components.any { it.fileName.startsWith("visual.") || it.fileName.startsWith("embeddings_") })
        val names = bundle.components.map { it.fileName }
        assertTrue(names.containsAll(listOf("config.json", "llm.mnn", "llm.mnn.weight", "tokenizer.mtok", "llm.mnn.json")))
        assertTrue(bundle.requiredComponents.none { it.fileName.startsWith("visual.") })
        assertFalse(legacy.tags.contains("图文聊天"))
    }

    @Test
    fun qwen35_2bKeepsPublishedTokenizerAndRequiresTheVisualTower() {
        val bundle = requireNotNull(vision.mnnModelBundle)

        assertEquals(MnnModelBundleInstallProfile.STANDARD, bundle.installProfile)
        assertEquals("tokenizer.txt", bundle.components.single { it.role == MnnModelBundleComponentRole.TOKENIZER }.fileName)
        assertFalse(bundle.components.any { it.fileName.startsWith("embeddings_") })
        listOf("visual.mnn", "visual.mnn.weight").forEach { name ->
            val component = bundle.components.single { it.fileName == name }
            assertTrue("$name must be a required component", component.required)
        }
        assertTrue(vision.tags.contains("图文聊天"))
    }

    @Test
    fun missingVisualComponentFailsResolutionForQwen35_2b() {
        val bundle = requireNotNull(vision.mnnModelBundle)
        val withoutVisual = sourceFiles(bundle).filterNot { it.path.startsWith("visual.") }

        val error = runCatching {
            recommendedMnnBundleFilesVia(fakePort(withoutVisual), vision)
        }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error!!.message.orEmpty().contains("visual.mnn"))
    }

    private fun sourceFiles(bundle: MnnModelBundleSpec): List<RemoteModelFile> =
        bundle.components.map { component ->
            RemoteModelFile(
                repoId = bundle.repoId,
                revision = bundle.revision,
                path = component.fileName,
                name = component.fileName,
                sizeBytes = 1L,
                sha256 = null,
                downloadUrl = "https://example.test/${component.fileName}",
                provider = bundle.provider,
                mnnBundleRole = component.role,
                relativePath = component.relativePath
            )
        }

    private fun fakePort(files: List<RemoteModelFile>): ModelScopeRecommendedCatalogPort =
        object : ModelScopeRecommendedCatalogPort {
            override val client: OkHttpClient = OkHttpClient()
            override val huggingFaceEndpoints: List<String> = listOf("https://huggingface.co")

            override fun listModelFiles(
                input: String,
                revision: String,
                provider: ModelRepositoryProvider,
                extensions: Set<String>
            ): List<RemoteModelFile> = files

            override fun listGgufFiles(
                input: String,
                revision: String,
                provider: ModelRepositoryProvider
            ): List<RemoteModelFile> = files

            override fun pinnedQairtImageReleaseAssetIntegrity(
                modelId: String,
                resolvedName: String,
                recommendedName: String
            ): Pair<Long?, String?> = null to null
        }
}
