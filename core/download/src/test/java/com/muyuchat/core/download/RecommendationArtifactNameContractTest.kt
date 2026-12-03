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
                "qwen3_vl_4b_instruct-geniex_qairt-w4a16-qualcomm_snapdragon_8_elite_for_galaxy.zip",
            "qwen3_06b_qairt_w4a16" to
                "qwen3_0_6b-geniex_qairt-w4a16-qualcomm_snapdragon_8_elite_for_galaxy.zip",
            "qwen3_4b_2507_qairt_w4a16" to
                "qwen3_4b_instruct_2507-geniex_qairt-w4a16-qualcomm_snapdragon_8_elite_for_galaxy.zip",
            "qwen3_8b_qairt_w4a16" to "qwen3_8b-geniex_qairt-w4a16-qualcomm_qcs8275.zip",
            "qwen25_vl_7b_qairt_w4a16" to
                "qwen2_5_vl_7b_instruct-geniex_qairt-w4a16-qualcomm_snapdragon_8_elite_for_galaxy.zip"
        ).forEach { (id, expected) ->
            val chat = model(id)

            assertEquals(RecommendedChatRuntime.GENIEX_QAIRT, chat.chatRuntime)
            assertEquals(expected, chat.recommendedFileName)
            // Every recorded name is a real publisher asset name for this
            // precision/runtime, never a shortened label.
            assertTrue(chat.recommendedFileName.contains("-geniex_qairt-w4a16-qualcomm_"))
            assertTrue(chat.recommendedFileName.endsWith(".zip"))
            assertTrue(chat.downloadable)
        }
    }

    @Test
    fun gatedUpstreamCardsCarryTheTokenRequirementTheyCannotSatisfy() {
        listOf(
            "cyberrealistic_sd15_qnn228",
            "realisticvisionhyper_sd15_qnn228",
            "dreamshaper_sd15_qnn228",
            "meinamix_sd15_qnn228",
            "realismsdxl_dmd2_alt_qnn228"
        ).forEach { id ->
            val gated = model(id)

            assertEquals(ModelRepositoryProvider.HUGGING_FACE, gated.provider)
            assertTrue("$id must advertise the provider token requirement", gated.tags.contains("需要 HF Token"))
            assertTrue(gated.description.contains("HTTP 401"))
            assertTrue(gated.description.contains("Hugging Face"))
            // The filename stays pinned because the publisher's anonymous
            // listing is unreadable; the user-visible notice is the honest
            // alternative to guessing a replacement name.
            assertTrue(gated.recommendedFileName.isNotBlank())
            // A token requirement is an upstream-access fact, not a device
            // admission rule: the download action stays available.
            assertTrue(gated.downloadEligibilityFor("MT6989").canDownload)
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
