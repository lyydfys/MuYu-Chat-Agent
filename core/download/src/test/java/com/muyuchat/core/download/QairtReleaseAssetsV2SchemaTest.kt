package com.muyuchat.core.download

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class QairtReleaseAssetsV2SchemaTest {
    private val elite = "qualcomm-snapdragon-8-elite"
    private val eliteGalaxy = "$elite-for-galaxy"
    private val gen5 = "qualcomm-snapdragon-8-elite-gen5"
    private val gen5Galaxy = "$gen5-for-galaxy"
    private val qcs = "qualcomm-qcs8275"

    private fun asset(
        precision: String,
        runtime: String,
        chipset: String,
        name: String
    ): String = """
        {"precision":"$precision","runtime":"$runtime","chipset":"$chipset",
         "download_url":"https://example.test/$name.zip","tool_versions":{"qairt":"2.51.0"}}
    """.trimIndent()

    private fun release(vararg assets: String): JSONObject = JSONObject(
        """
        {"aihm_version":"0.70.0","model_id":"fixture","assets":[${assets.joinToString(",")}]}
        """.trimIndent()
    )

    @Test
    fun newSchemaSelectsRequestedMobileAliasAndIgnoresOtherPrecisionsAndRuntimes() {
        val published = release(
            asset("PRECISION_Q4_0", "RUNTIME_GENIEX_QAIRT", eliteGalaxy, "q4-elite"),
            asset("PRECISION_W4A16", "RUNTIME_GENIE", eliteGalaxy, "genie-elite"),
            asset("PRECISION_W4A16", "RUNTIME_GENIEX_LLAMACPP", eliteGalaxy, "llamacpp-elite"),
            asset("PRECISION_W4A16", "RUNTIME_GENIEX_QAIRT", qcs, "qcs"),
            asset("PRECISION_W4A16", "RUNTIME_GENIEX_QAIRT", eliteGalaxy, "qairt-elite-galaxy")
        )

        val selected = published.selectGenieXQairtAsset(listOf(elite))

        assertEquals(eliteGalaxy, selected.chipset)
        assertEquals("https://example.test/qairt-elite-galaxy.zip", selected.downloadUrl)
    }

    @Test
    fun newSchemaSelectsGen5VendorVariantForGen5Preference() {
        val published = release(
            asset("PRECISION_W4A16", "RUNTIME_GENIEX_QAIRT", eliteGalaxy, "elite"),
            asset("PRECISION_W4A16", "RUNTIME_GENIEX_QAIRT", gen5Galaxy, "gen5")
        )

        val selected = published.selectGenieXQairtAsset(listOf(gen5, elite))

        assertEquals(gen5Galaxy, selected.chipset)
        assertEquals("https://example.test/gen5.zip", selected.downloadUrl)
    }

    @Test
    fun newSchemaUnknownAndEmptyPreferencesUseDeterministicPublishedFallback() {
        val published = release(
            asset("PRECISION_W4A16", "RUNTIME_GENIEX_QAIRT", eliteGalaxy, "elite"),
            asset("PRECISION_W4A16", "RUNTIME_GENIEX_QAIRT", qcs, "qcs")
        )

        assertEquals(qcs, published.selectGenieXQairtAsset(listOf("unknown-chipset")).chipset)
        assertEquals(qcs, published.selectGenieXQairtAsset(emptyList()).chipset)
    }

    @Test
    fun legacySchemaStillWorksAndNewSchemaWinsWhenBothExist() {
        val legacy = JSONObject(
            """
            {"precisions":{"w4a16":{"chipset_assets":{
              "qualcomm-qcs8275":{"geniex_qairt":{"download_url":"https://example.test/legacy-qcs.zip"}},
              "$eliteGalaxy":{"geniex_qairt":{"download_url":"https://example.test/legacy-elite.zip"}}
            }}}}
            """.trimIndent()
        )
        assertEquals("https://example.test/legacy-elite.zip", legacy.selectGenieXQairtAsset(listOf(elite)).downloadUrl)

        legacy.put(
            "assets",
            org.json.JSONArray(
                """[${asset("PRECISION_W4A16", "RUNTIME_GENIEX_QAIRT", eliteGalaxy, "v2-elite")}]"""
            )
        )
        assertEquals("https://example.test/v2-elite.zip", legacy.selectGenieXQairtAsset(listOf(elite)).downloadUrl)
    }

    @Test
    fun newSchemaWithNoSelectableQairtAssetFailsWithExplicitReason() {
        val published = release(
            asset("PRECISION_Q4_0", "RUNTIME_GENIEX_QAIRT", eliteGalaxy, "q4-only")
        )
        val error = assertThrows(IllegalStateException::class.java) {
            published.selectGenieXQairtAsset(listOf(elite))
        }
        assertTrue(error.message.orEmpty().contains("assets 没有可下载的 GenieX QAIRT w4a16 芯片包"))
    }
}
