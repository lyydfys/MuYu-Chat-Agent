package com.muyuchat.core.video.contract

import kotlinx.coroutines.flow.StateFlow

/**
 * One-shot handoff payload carrying an image and optional prompt from the local image-generation
 * flow into the video workspace's image-to-video (I2V) mode.
 */
data class VideoI2vHandoff(
    val imageReference: String,
    val prompt: String = "",
    val createdAtMs: Long = 0L,
)

/**
 * Process-scoped one-shot handoff port between image generation UI and `:feature:video-workspace`.
 *
 * Callers observe [pending] and atomically claim it via [consume] so rotation or re-entering the
 * video workspace never replays an already-consumed handoff over subsequent user edits.
 */
interface VideoI2vHandoffPort {
    val pending: StateFlow<VideoI2vHandoff?>

    /** Atomically returns and clears the pending handoff, or null if none is staged. */
    fun consume(): VideoI2vHandoff?
}
