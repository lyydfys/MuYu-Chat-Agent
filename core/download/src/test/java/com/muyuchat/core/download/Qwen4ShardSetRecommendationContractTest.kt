package com.muyuchat.core.download

import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Qwen4 35B card is a normal recommendation, not a pruned-experiment card,
 * and its publisher artifact is a two-shard GGUF set. Downloading only the
 * primary shard would install a file llama.cpp cannot open, so the card's shard
 * list and the resolver's order/size contract are asserted here.
 */
class Qwen4ShardSetRecommendationContractTest {
    private val card = DEFAULT_RECOMMENDED_MODELS.single { it.id == "qwen4_35b_a3b_ud_iq1_s" }

    @Test
    fun ordinaryQualityCardPinsTheWholeTwoShardSet() {
        assertEquals("unsloth/Qwen4-35B-A3B-GGUF", card.repoId)
        assertEquals("3260a77d6f04ad2a5b227b1915b6a1d148140fad", card.revision)
        assertEquals(ModelRepositoryProvider.HUGGING_FACE, card.provider)
        assertEquals(RecommendedChatRuntime.GGUF, card.chatRuntime)
        assertEquals(RecommendedComputeBackend.CPU, card.computeBackend)
        assertEquals(ModelScopeRecommendedGroup.QUALITY_CHAT, card.group)
        assertEquals(RecommendedModelSection.CPU_CHAT, card.section)
        assertEquals(RecommendedModelStatus.EXPERIMENTAL, card.status)
        assertEquals(RecommendedModelDownloadPolicy.ALL_DEVICES, card.downloadPolicy)
        assertTrue(card.visibleInRecommendations && card.downloadable)
        assertEquals(16, card.minRamGb)

        assertEquals(2, card.ggufShards.size)
        assertEquals(
            listOf(
                "UD-IQ1_S/Qwen4-35B-A3B-UD-IQ1_S-00001-of-00002.gguf",
                "UD-IQ1_S/Qwen4-35B-A3B-UD-IQ1_S-00002-of-00002.gguf"
            ),
            card.ggufShards.map { it.fileName }
        )
        assertEquals(
            card.ggufShards.first().fileName.substringAfterLast('/'),
            card.recommendedFileName.substringAfterLast('/')
        )
        assertEquals(9_752_076_384L, card.ggufShards[0].expectedSizeBytes)
        assertEquals(11_520_258_240L, card.ggufShards[1].expectedSizeBytes)
        assertEquals(21_272_334_624L, card.ggufShards.sumOf { requireNotNull(it.expectedSizeBytes) })
        assertEquals(
            "4356054864a5999aabbf931e13198f0c05bc3e9a65f95ab625caa412a2ce25ee",
            card.ggufShards[0].sha256
        )
        assertEquals(
            "419b93856e79a6f2338160d98d3b6b75042c57786af92c3010405b7b808dc4b4",
            card.ggufShards[1].sha256
        )
    }

    @Test
    fun smallerShardSetRanksAheadOfTheHeavierSameClassCardAtTheSameDeviceTier() {
        val lighterNineB = DEFAULT_RECOMMENDED_MODELS.single { it.id == "qwen35_9b_uncensored_mnn" }
        val heavierThirtyFiveB = DEFAULT_RECOMMENDED_MODELS.single { it.id == "qwen35_35b_a3b_iq2_xxs" }

        assertTrue(card.priority > lighterNineB.priority)
        assertTrue(card.priority < heavierThirtyFiveB.priority)
    }

    @Test
    fun resolutionKeepsCatalogOrderAndThePublisherSizeContract() {
        val projector = requireNotNull(card.ggufShardProjector)
        val publisherFiles = card.ggufShards.reversed().map { shard ->
            remoteFile(
                path = shard.fileName,
                sizeBytes = shard.expectedSizeBytes,
                sha256 = shard.sha256
            )
        } + remoteFile(
            path = projector.fileName,
            sizeBytes = projector.expectedSizeBytes,
            sha256 = projector.sha256,
            repoId = projector.repoId,
            revision = projector.revision
        )

        val resolved = recommendedGgufShardFilesVia(
            port = fakePort(publisherFiles),
            model = card
        )

        assertEquals(
            card.ggufShards.map { it.fileName.substringAfterLast('/') } + projector.fileName,
            resolved.map { it.name }
        )
        assertEquals(
            card.ggufShards.map { it.fileName.substringAfterLast('/') } + projector.fileName,
            resolved.map { it.relativePath }
        )
        assertEquals(listOf(9_752_076_384L, 11_520_258_240L, 899_283_200L), resolved.map { it.sizeBytes })
        assertEquals(VisionModelBundleComponentRole.PROJECTOR, resolved.last().visionBundleRole)
    }

    @Test
    fun missingOrResizedShardFailsInsteadOfInstallingAPartialSet() {
        val missing = runCatching {
            recommendedGgufShardFilesVia(
                port = fakePort(listOf(remoteFile(card.ggufShards.first().fileName, 9_752_076_384L))),
                model = card
            )
        }.exceptionOrNull()
        assertTrue(missing!!.message.orEmpty().contains("推荐分片缺失"))

        val resized = runCatching {
            recommendedGgufShardFilesVia(
                port = fakePort(
                    card.ggufShards.map { shard ->
                        remoteFile(shard.fileName, (shard.expectedSizeBytes ?: 0L) - 1L)
                    }
                ),
                model = card
            )
        }.exceptionOrNull()
        assertTrue(resized!!.message.orEmpty().contains("推荐分片大小不匹配"))
    }

    private fun remoteFile(
        path: String,
        sizeBytes: Long?,
        sha256: String? = null,
        repoId: String = card.repoId,
        revision: String = card.revision
    ): RemoteModelFile =
        RemoteModelFile(
            repoId = repoId,
            revision = revision,
            path = path,
            name = path.substringAfterLast('/'),
            sizeBytes = sizeBytes,
            sha256 = sha256,
            downloadUrl = "https://huggingface.co/$repoId/resolve/$revision/$path?download=true",
            provider = ModelRepositoryProvider.HUGGING_FACE
        )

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
