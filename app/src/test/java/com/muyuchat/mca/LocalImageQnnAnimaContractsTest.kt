package com.muyuchat.mca

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalImageQnnAnimaContractsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `parses nested prompt attention weights consistently`() {
        val segments = parseAnimaAttentionSegments("1girl, (solo:1.25), [blurry], \\(escape\\)")
        assertEquals("1girl, ", segments[0].first)
        assertEquals(1.0f, segments[0].second, 1e-4f)
        assertEquals("solo", segments[1].first)
        assertEquals(1.25f, segments[1].second, 1e-4f)
        assertEquals(", ", segments[2].first)
        assertEquals(1.0f, segments[2].second, 1e-4f)
        assertEquals("blurry", segments[3].first)
        assertEquals(1.0f / 1.1f, segments[3].second, 1e-4f)
        assertEquals(", (escape)", segments[4].first)
    }

    @Test
    fun `encodes dual Qwen3 and T5 token arrays into params and binary artifact`() {
        val outFile = File(tempFolder.root, "anima.cond.bin")
        val params = JSONObject()
        val raw = encodeQnnAnimaDualPromptPayload(
            prompt = "sunset (mountain:1.3)",
            negativePrompt = "lowres",
            useCfg = true,
            outputFile = outFile,
            params = params
        ) { text, qLen, tLen ->
            val qIds = MutableList(qLen) { 151_643 }
            val qMask = MutableList(qLen) { 0 }
            val tIds = MutableList(tLen) { 0 }
            val tMask = MutableList(tLen) { 0 }
            val tWeights = MutableList(tLen) { 0.0 }
            val tokenCount = text.trim().split(Regex("\\s+")).count { it.isNotEmpty() }
            for (i in 0 until tokenCount.coerceAtMost(qLen)) {
                qIds[i] = 100 + i
                qMask[i] = 1
                tIds[i] = 200 + i
                tMask[i] = 1
                tWeights[i] = if (text.contains("mountain")) 1.3 else 1.0
            }
            JSONObject()
                .put("ok", true)
                .put("qwenTokenIds", JSONArray(qIds))
                .put("qwenAttentionMask", JSONArray(qMask))
                .put("t5TokenIds", JSONArray(tIds))
                .put("t5TokenWeights", JSONArray(tWeights))
                .put("t5AttentionMask", JSONArray(tMask))
                .toString()
        }
        val json = JSONObject(raw)
        assertTrue(json.getBoolean("ok"))
        assertEquals("qnn_anima_dual_tokens_v1", json.getString("conditioningFormat"))
        assertTrue(json.getBoolean("promptWeightingApplied"))
        assertTrue(outFile.isFile && outFile.length() > 8L)
        assertEquals(512, params.getJSONArray("animaQwenIds").length())
        assertEquals(512, params.getJSONArray("animaQwenWeights").length())
        assertEquals(512, params.getJSONArray("animaT5Ids").length())
        assertEquals(512, params.getJSONArray("animaQwenIdsNeg").length())
        assertEquals(1.3, params.getJSONArray("animaQwenWeights").getDouble(1), 1e-4)
    }
}
