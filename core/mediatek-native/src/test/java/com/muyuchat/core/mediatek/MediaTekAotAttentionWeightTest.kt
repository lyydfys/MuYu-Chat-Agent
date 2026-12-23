package com.muyuchat.core.mediatek

import org.junit.Assert.assertEquals
import org.junit.Test

class MediaTekAotAttentionWeightTest {
    @Test
    fun parsePromptAttentionMatchesSdCppWeightingRules() {
        val segments = MediaTekAotTokenizer.parsePromptAttention(
            "a (((house:1.3)) [on] a (hill:0.5), sun, (((sky))).",
        )
        val expected = listOf(
            "a " to 1.0f,
            "house" to (1.3f * 1.1f * 1.1f),
            " " to 1.1f,
            "on" to (1.1f / 1.1f),
            " a " to 1.1f,
            "hill" to (1.1f * 0.5f),
            ", sun, " to 1.1f,
            "sky" to (1.1f * 1.1f * 1.1f * 1.1f),
            "." to 1.1f,
        )
        assertEquals(expected.size, segments.size)
        for (index in expected.indices) {
            assertEquals(expected[index].first, segments[index].first)
            assertEquals(expected[index].second, segments[index].second, 1e-4f)
        }
    }

    @Test
    fun parsePromptAttentionPreservesEscapedParensAndNormalText() {
        assertEquals(
            listOf("plain prompt" to 1.0f),
            MediaTekAotTokenizer.parsePromptAttention("plain prompt"),
        )
        assertEquals(
            listOf("(literal)" to 1.0f),
            MediaTekAotTokenizer.parsePromptAttention("""\(literal\)"""),
        )
    }
}
