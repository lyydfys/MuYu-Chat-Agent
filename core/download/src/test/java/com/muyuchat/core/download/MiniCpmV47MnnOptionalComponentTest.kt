package com.muyuchat.core.download

import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniCpmV47MnnOptionalComponentTest {
    private val model = DEFAULT_RECOMMENDED_MODELS.single { it.id == "minicpm_v47_1b_mnn" }

    @Test
    fun optionalLlmJsonIsNotRequiredAndMissingFileIsOmitted() {
        val bundle = requireNotNull(model.mnnModelBundle)
        val optional = bundle.components.single { it.fileName == "llm.mnn.json" }
        assertFalse(optional.required)
        assertEquals(MnnModelBundleComponentRole.OPTIONAL, optional.role)
        assertTrue(bundle.requiredComponents.none { it.fileName == "llm.mnn.json" })
        assertTrue(
            listOf("visual.mnn", "visual.mnn.weight", "embeddings_bf16.bin", "llm.mnn", "llm.mnn.weight")
                .all { name -> bundle.requiredComponents.any { it.fileName == name } }
        )

        val files = recommendedMnnBundleFilesVia(
            port = FakeMnnPort(bundle, includeOptional = false),
            model = model
        )
        assertEquals(bundle.requiredComponents.size, files.size)
        assertTrue(files.none { it.name == "llm.mnn.json" })
        assertTrue(files.all { it.downloadUrl.startsWith("https://example.test/") })
    }

    @Test
    fun missingRequiredVisualComponentStillFails() {
        val error = assertThrows(IllegalStateException::class.java) {
            recommendedMnnBundleFilesVia(
                port = FakeMnnPort(
                    bundle = requireNotNull(model.mnnModelBundle),
                    includeOptional = true,
                    omit = setOf("visual.mnn")
                ),
                model = model
            )
        }
        assertTrue(error.message.orEmpty().contains("visual.mnn"))
    }

    private class FakeMnnPort(
        private val bundle: MnnModelBundleSpec,
        includeOptional: Boolean,
        private val omit: Set<String> = emptySet()
    ) : ModelScopeRecommendedCatalogPort {
        override val client: OkHttpClient = OkHttpClient()
        override val huggingFaceEndpoints: List<String> = emptyList()
        private val files: List<RemoteModelFile> = bundle.components
            .filter { includeOptional || it.required }
            .filterNot { it.fileName in omit }
            .map { component ->
                RemoteModelFile(
                    repoId = bundle.repoId,
                    revision = bundle.revision,
                    path = component.fileName,
                    name = component.fileName,
                    downloadUrl = "https://example.test/${component.fileName}",
                    provider = bundle.provider,
                    mnnBundleRole = component.role,
                    relativePath = component.relativePath
                )
            }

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
        ): List<RemoteModelFile> = emptyList()

        override fun pinnedQairtImageReleaseAssetIntegrity(
            modelId: String,
            resolvedName: String,
            recommendedName: String
        ): Pair<Long?, String?> = null to null
    }
}
