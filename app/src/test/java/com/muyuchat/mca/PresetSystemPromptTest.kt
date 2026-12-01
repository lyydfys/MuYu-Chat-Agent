package com.muyuchat.mca

import com.muyuchat.core.engine.GenerationParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class PresetSystemPromptTest {

    @Test
    fun disabledSyspromptRemovesOnlyTheCardPrompt() {
        val params = GenerationParams(systemPrompt = "角色卡")

        assertEquals("", params.withPresetSystemPromptEnabled(false).systemPrompt)
    }

    @Test
    fun enabledSyspromptKeepsTheOriginalParams() {
        val params = GenerationParams(systemPrompt = "角色卡")

        assertSame(params, params.withPresetSystemPromptEnabled(true))
    }
}
