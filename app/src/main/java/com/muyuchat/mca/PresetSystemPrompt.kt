package com.muyuchat.mca

import com.muyuchat.core.engine.GenerationParams

/**
 * Tavern `use_sysprompt = false` means the character-card system prompt is not sent for this
 * request. Preset system text and world-book entries still travel through their own slots.
 */
internal fun GenerationParams.withPresetSystemPromptEnabled(enabled: Boolean): GenerationParams =
    if (enabled) this else copy(systemPrompt = "")
