package com.muyuchat.core.download

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Chat QAIRT cards now resolve from Qualcomm's official ModelScope publisher
 * repositories, pinned to an immutable revision and carrying the QAIRT 2.45
 * asset set that the shipped runtime targets. The path must not silently fall
 * back to Hugging Face when the ModelScope listing or metadata is unavailable.
 */
class QairtModelScopeSourceTest {
    private val qwen3_8b = DEFAULT_RECOMMENDED_MODELS.single { it.id == "qwen3_8b_qairt_w4a16" }

    @Test
    fun chatQairtResolvesPinnedModelScopeMetadataWithoutHuggingFace() {
        val requested = mutableListOf<Request>()
        var listedInput: String? = null
        var listedProvider: ModelRepositoryProvider? = null
        var listedExtensions: Set<String>? = null
        val metadataUrl =
            "https://www.modelscope.cn/models/Qualcomm-AI-Hub/Qwen3-8B/resolve/${qwen3_8b.revision}/release_assets.json"
        val releaseAssets = """
            {
              "version": "0.62.1",
              "precisions": {
                "w4a16": {
                  "chipset_assets": {
                    "qualcomm-qcs8275": {
                      "geniex_qairt": {
                        "download_url": "https://china-qaihub-public-assets.s3.cn-northwest-1.amazonaws.com.cn/qai-hub-models/models/qwen3_8b/releases/v0.62.1/qwen3_8b-geniex_qairt-w4a16-qualcomm_qcs8275.zip"
                      }
                    },
                    "qualcomm-snapdragon-8-elite": {
                      "geniex_qairt": {
                        "download_url": "https://china-qaihub-public-assets.s3.cn-northwest-1.amazonaws.com.cn/qai-hub-models/models/qwen3_8b/releases/v0.62.1/qwen3_8b-geniex_qairt-w4a16-qualcomm_snapdragon_8_elite.zip",
                        "tool_versions": {"qairt": "2.45.0.260326154327"}
                      }
                    }
                  }
                }
              }
            }
        """.trimIndent()
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                requested += chain.request()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(releaseAssets.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val port = object : ModelScopeRecommendedCatalogPort {
            override val client: OkHttpClient = http
            override val huggingFaceEndpoints: List<String> = listOf("https://hf-mirror.com")

            override fun listModelFiles(
                input: String,
                revision: String,
                provider: ModelRepositoryProvider,
                extensions: Set<String>
            ): List<RemoteModelFile> {
                listedInput = input
                listedProvider = provider
                listedExtensions = extensions
                return listOf(
                    RemoteModelFile(
                        repoId = qwen3_8b.repoId,
                        revision = qwen3_8b.revision,
                        path = "release_assets.json",
                        name = "release_assets.json",
                        sizeBytes = 3589,
                        sha256 = null,
                        downloadUrl = metadataUrl,
                        provider = ModelRepositoryProvider.MODELSCOPE
                    )
                )
            }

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

        val resolved = recommendedQairtChatFileVia(
            port = port,
            model = qwen3_8b,
            preferredChipsets = listOf("qualcomm-snapdragon-8-elite", "qualcomm-snapdragon-8-elite-gen5")
        )

        assertEquals(ModelRepositoryProvider.MODELSCOPE, qwen3_8b.provider)
        assertEquals(qwen3_8b.repoId, listedInput)
        assertEquals(ModelRepositoryProvider.MODELSCOPE, listedProvider)
        assertEquals(setOf("json"), listedExtensions)
        assertEquals(listOf(metadataUrl), requested.map { it.url.toString() })
        assertTrue(requested.none { it.url.host.contains("huggingface") || it.url.host.contains("hf-mirror") })
        assertEquals(ModelRepositoryProvider.MODELSCOPE, resolved.provider)
        assertEquals(qwen3_8b.repoId, resolved.repoId)
        assertEquals(qwen3_8b.revision, resolved.revision)
        assertEquals("qwen3_8b-geniex_qairt-w4a16-qualcomm_snapdragon_8_elite.zip", resolved.name)
        assertEquals(qwen3_8b.recommendedFileName, resolved.name)
        assertTrue(resolved.downloadUrl.startsWith("https://china-qaihub-public-assets.s3.cn-northwest-1.amazonaws.com.cn/"))
        assertFalse(resolved.downloadUrl.contains("for_galaxy"))
    }
}
