package com.muyuchat.core.video.contract

/**
 * Pure contract result for one-tap video prompt expansion backed by MCA's existing chat LLM.
 *
 * Unavailability is always explicit ([Unavailable]) — never fabricated with canned templates.
 */
sealed interface VideoPromptExpandResult {
    data class Expanded(
        val prompt: String,
        val providerLabel: String = "",
    ) : VideoPromptExpandResult

    data class Unavailable(val reason: String) : VideoPromptExpandResult

    data class Failed(val reason: String) : VideoPromptExpandResult
}

/**
 * Optional capability port that reuses MCA's configured/loaded chat LLM to expand a brief user
 * prompt into a single-shot video prompt with camera movement, lighting, and subject motion.
 */
fun interface VideoPromptExpanderPort {
    suspend fun expand(rawPrompt: String): VideoPromptExpandResult
}
