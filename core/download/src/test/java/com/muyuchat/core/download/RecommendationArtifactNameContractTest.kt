package com.muyuchat.core.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Artifact-name contract for catalog cards that used to carry a filename the
 * upstream publisher never shipped. Every name asserted here was read from the
 * production resolution source at the pinned revision:
 *
 * - LiteRT-LM cards read the repository file list (ModelScope `repo/files`,
 *   `Recursive=true`);
 * - GenieX QAIRT cards read the publisher's `release_assets.json` and the
 *   `geniex_qairt` w4a16 asset it publishes for the declared Snapdragon family;
 * - the MediaTek card reads its remote bundle descriptor and file listing.
 *
 * A fabricated name is worse than a blank one: `selectRecommendedModelFile`
 * refuses to substitute another LiteRT-LM variant, so a card naming a missing
 * file can never download. These assertions keep that failure visible in CI
 * instead of only on a device.
 */
class RecommendationArtifactNameContractTest {
    @Test
    fun gemmaGpuMtpRecommendationsKeepAllFivePublishedSizesAndExactFileNames() {
        for ((id, size) in mapOf(
            "e2b" to "E2B",
            "e4b" to "E4B",
            "12b" to "12B",
            "26b_a4b" to "26B-A4B",
            "31b" to "31B"
        )) {
            val entry = model("gemma4_${id}_litertlm_gpu")
            assertEquals("gemma-4-$size-it-gpu.litertlm", entry.recommendedFileName)
            assertEquals(RecommendedChatRuntime.LITERT_LM, entry.chatRuntime)
            assertEquals(RecommendedComputeBackend.GPU, entry.computeBackend)
            assertEquals(RecommendedModelDownloadPolicy.ALL_DEVICES, entry.downloadPolicy)
            assertTrue(entry.downloadable && entry.visibleInRecommendations)
            assertTrue(entry.tags.contains("MTP"))
            assertTrue(entry.revision.matches(Regex("[0-9a-f]{40}")))
        }
    }

    private fun model(id: String) = DEFAULT_RECOMMENDED_MODELS.single { it.id == id }

    @Test
    fun litertNpuCardNamesThePublishedQualcommContainer() {
        val npu = model("gemma4_e2b_litertlm_npu")

        assertEquals("gemma-4-E2B-it_Qualcomm_QCS8275.litertlm", npu.recommendedFileName)
        assertTrue(npu.downloadable)
        // The publisher ships one Qualcomm NPU container (a QCS8275 compile
        // target) and no SM8750-named file, so the card must stop claiming one.
        assertFalse(npu.description.contains("面向骁龙 8 Elite（SM8750）"))
        assertFalse(npu.tags.any { it.contains("SM8750") })
        // Chipset codes stay advisory ranking hints, never an admission gate.
        assertEquals(setOf("SM8750", "SM8750P"), npu.supportedChipsetCodes)
        assertTrue(npu.downloadEligibilityFor("MT6989").canDownload)
        assertTrue(npu.downloadEligibilityFor("", deviceIsSnapdragon = false).canDownload)
    }

    @Test
    fun unpublishableNpuCardsStayBlankWithAConcreteReason() {
        listOf("gemma4_e4b_litertlm_npu", "gemma4_12b_litertlm_npu").forEach { id ->
            val npu = model(id)

            assertEquals("$id must not name an artifact the publisher does not ship", "", npu.recommendedFileName)
            assertFalse(npu.downloadable)
            assertTrue(npu.downloadBlockReason.orEmpty().contains("没有可确认"))
            assertTrue(npu.downloadBlockReason.orEmpty().contains("Qualcomm"))
            // Absence of the artifact is the only reason to block this card; it
            // is not a device-admission rule.
            assertFalse(npu.downloadEligibilityFor("SM8850", deviceIsSnapdragon = true).canDownload)
        }
    }

    @Test
    fun qairtChatCardsNameAPublishedGenieXW4a16Asset() {
        listOf(
            "qwen3_vl_4b_qairt_w4a16" to
                "qwen3_vl_4b_instruct-geniex_qairt-w4a16-qualcomm_snapdragon_8_elite.zip",
            "qwen3_06b_qairt_w4a16" to
                "qwen3_0_6b-geniex_qairt-w4a16-qualcomm_snapdragon_8_elite.zip",
            "qwen3_4b_2507_qairt_w4a16" to
                "qwen3_4b_instruct_2507-geniex_qairt-w4a16-qualcomm_snapdragon_8_elite.zip",
            "qwen3_8b_qairt_w4a16" to "qwen3_8b-geniex_qairt-w4a16-qualcomm_snapdragon_8_elite.zip",
            "qwen25_vl_7b_qairt_w4a16" to
                "qwen2_5_vl_7b_instruct-geniex_qairt-w4a16-qualcomm_snapdragon_8_elite.zip"
        ).forEach { (id, expected) ->
            val chat = model(id)

            assertEquals(RecommendedChatRuntime.GENIEX_QAIRT, chat.chatRuntime)
            assertEquals(ModelRepositoryProvider.MODELSCOPE, chat.provider)
            assertEquals("Qualcomm-AI-Hub", chat.repoId.substringBefore('/'))
            assertEquals(40, chat.revision.length)
            assertEquals(expected, chat.recommendedFileName)
            // Every recorded name is a real publisher asset name for this
            // precision/runtime, never a shortened label.
            assertTrue(chat.recommendedFileName.contains("-geniex_qairt-w4a16-qualcomm_"))
            assertTrue(chat.recommendedFileName.endsWith(".zip"))
            assertTrue(chat.downloadable)
        }
    }

    @Test
    fun mirroredQnnCardsUsePublicModelScopeArchivesWithoutGatedTokenRequirement() {
        val expected = mapOf(
            "cyberrealistic_sd15_qnn228" to Triple(
                "CyberRealistic_qnn2.28_8gen2.zip",
                975_158_707L,
                "4d2348e191797911584f29eb3ac4e0c827e31802061a3be3ffe2650cb94aa1cd"
            ),
            "realisticvisionhyper_sd15_qnn228" to Triple(
                "RealisticVisionHyper_qnn2.28_min.zip",
                1_005_957_458L,
                "d297624b0fd25cc922a72fde2e7884e4b17e8ca9c7dd9e8a996a024c71407f23"
            ),
            "dreamshaper_sd15_qnn228" to Triple(
                "DreamShaperV8_qnn2.28_min.zip",
                1_154_529_244L,
                "0a2db50baaba8925fc68a7a087e61067b2d2eb1db92d69fa65030f50ff5d2990"
            ),
            "meinamix_sd15_qnn228" to Triple(
                "MeinaMixV12_qnn2.28_8gen2.zip",
                1_031_765_133L,
                "90463ac0db6eb7424bb6c7a048c811bde2996b2321eaf58b64d02d626c333098"
            ),
            "realismsdxl_dmd2_alt_qnn228" to Triple(
                "realismSDXLByStable_v80DMD2ALT_qnn2.28_8gen3.zip",
                3_620_292_439L,
                "f5cf3cc37639f2d3b194a8edadf7823525623df405d29d4c0f92fb6daf948bf8"
            )
        )
        expected.forEach { (id, archive) ->
            val mirrored = model(id)
            val component = requireNotNull(mirrored.imageEngineBundle)
                .requiredComponents
                .single { it.role == ImageEngineBundleComponentRole.DIFFUSION }

            assertEquals(ModelRepositoryProvider.MODELSCOPE, mirrored.provider)
            assertEquals("lyydfys/MCA-QNN2.28-SD-Image-Models", mirrored.repoId)
            assertEquals(mirrored.revision, component.revision)
            assertEquals("lyydfys/MCA-QNN2.28-SD-Image-Models", component.repoId)
            assertEquals(archive.first, mirrored.recommendedFileName)
            assertEquals(archive.first, component.fileName)
            assertEquals(archive.second, component.expectedSizeBytes)
            assertEquals(archive.third, component.sha256)
            assertFalse("$id still advertises a gated HF token requirement", mirrored.tags.contains("需要 HF Token"))
            assertTrue("$id must disclose its public mirror", mirrored.tags.contains("魔搭镜像"))
            assertTrue(mirrored.description.contains("魔搭公开镜像"))
            assertFalse(mirrored.description.contains("HTTP 401"))
            // Public mirror downloads do not use device admission gates.
            assertTrue(mirrored.downloadEligibilityFor("MT6989").canDownload)
            assertTrue(mirrored.downloadEligibilityFor("", deviceIsSnapdragon = false).canDownload)
            // Replacement archives are not yet device-accepted.
            assertEquals(RecommendedModelStatus.EXPERIMENTAL, mirrored.status)
        }
    }

    @Test
    fun mediaTekRemoteBundleKeepsItsPublishedContainerPathsAndPins() {
        val mediaTek = model("mediatek_anima_npu_np9")
        val remote = requireNotNull(mediaTek.remoteImageBundle)

        assertEquals("bundles/mca-mediatek-reference-v4-fixed.zip", mediaTek.recommendedFileName)
        assertEquals("9abfacd6606c044a786bdf85ea74b248b6744ea8", mediaTek.revision)
        // The descriptor and both containers were verified against the live
        // publisher listing at these pinned revisions.
        assertEquals(1_102L, remote.descriptorBytes)
        assertEquals("8bbe8b63ff538bc4a1f30d2390669a1ed8aa3d6a504a11d97cd4e5236b48e5c8", remote.descriptorSha256)
        assertEquals(
            listOf("fixed", "dynamic"),
            remote.variants.map { it.id }
        )
        assertEquals(listOf(1_830_262_377L, 3_292_929_429L), remote.variants.map { it.sizeBytes })
        remote.variants.forEach { variant ->
            assertEquals("bundles/mca-mediatek-reference-v4-${variant.id}.zip", variant.file)
            assertTrue(variant.url.endsWith("/resolve/54c1e5607e4b86b86f9603789f87a5a4347636ac/${variant.file}"))
        }
        assertEquals("dynamic", remote.defaultVariantId)
    }
}
