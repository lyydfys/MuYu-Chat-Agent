package com.muyuchat.mca.agent.tools

import com.muyuchat.mca.agent.security.AgentArgumentNormalization
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies freeze-time normalization of `device.screen` scroll arguments including nested
 * `targetBounds`, `regionHint`, `containerIndex`, and `hints`, matching `AgentScreenTool`'s schema.
 */
class AgentScreenArgumentNormalizerTest {

    private val normalizer = AgentScreenArgumentNormalizer()

    @Test
    fun scrollAcceptsRegionHintContainerIndexTargetBoundsAndHints() {
        val raw = """{"action":"scroll","forward":true,"regionHint":"MAIN_CONTENT","containerIndex":1,"hints":["耗电","电池"],"targetBounds":{"x":874,"y":391,"w":1242,"h":2809}}"""
        val res = normalizer.normalize(AgentScreenTool.DESCRIPTOR, raw)
        assertTrue(res is AgentArgumentNormalization.Normalized)
        val json = (res as AgentArgumentNormalization.Normalized).normalizedArgumentsJson
        assertTrue(json.contains(""""regionHint":"main_content""""))
        assertTrue(json.contains(""""containerIndex":1"""))
        assertTrue(json.contains(""""hints":["耗电","电池"]"""))
        assertTrue(json.contains(""""targetBounds":{"h":2809,"w":1242,"x":874,"y":391}"""))
    }

    @Test
    fun scrollRejectsInvalidTargetBoundsAndExcessHints() {
        val missingH = """{"action":"scroll","targetBounds":{"x":0,"y":0,"w":10}}"""
        assertTrue(normalizer.normalize(AgentScreenTool.DESCRIPTOR, missingH) is AgentArgumentNormalization.Rejected)

        val zeroW = """{"action":"scroll","targetBounds":{"x":0,"y":0,"w":0,"h":10}}"""
        assertTrue(normalizer.normalize(AgentScreenTool.DESCRIPTOR, zeroW) is AgentArgumentNormalization.Rejected)

        val tooManyHints = (1..13).joinToString(",") { "\"h$it\"" }
        val overHints = """{"action":"scroll","hints":[$tooManyHints]}"""
        assertTrue(normalizer.normalize(AgentScreenTool.DESCRIPTOR, overHints) is AgentArgumentNormalization.Rejected)
    }

    @Test
    fun nonScrollRejectsScrollTargetingFields() {
        val tapWithRegion = """{"action":"tap","text":"OK","regionHint":"main_content"}"""
        val res = normalizer.normalize(AgentScreenTool.DESCRIPTOR, tapWithRegion)
        assertTrue(res is AgentArgumentNormalization.Rejected)
    }

    @Test
    fun deepNestedObjectIsRejectedByStrictParser() {
        val deep = """{"action":"scroll","targetBounds":{"x":{"y":1},"y":0,"w":10,"h":10}}"""
        val res = normalizer.normalize(AgentScreenTool.DESCRIPTOR, deep)
        assertTrue(res is AgentArgumentNormalization.Rejected)
        assertEquals(false, res is AgentArgumentNormalization.Normalized)
    }
}
