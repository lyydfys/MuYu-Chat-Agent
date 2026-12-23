package com.muyuchat.core.video.contract

import kotlinx.coroutines.flow.Flow

/**
 * Process-owned acquisition port for the optional RIFE frame-interpolation ONNX weights.
 *
 * Kept separate from [VideoModelAssetPort] so adding/updating the optional 9.8 MB interpolator
 * never alters the required Wan2.2 model fingerprint of existing drafts or runs.
 */
enum class VideoRifeAssetPhase {
    UNKNOWN,
    MISSING,
    DOWNLOADING,
    VERIFYING,
    READY,
    FAILED,
}

data class VideoRifeAssetState(
    val phase: VideoRifeAssetPhase = VideoRifeAssetPhase.UNKNOWN,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val message: String? = null,
) {
    val ready: Boolean get() = phase == VideoRifeAssetPhase.READY
    val active: Boolean
        get() = phase == VideoRifeAssetPhase.DOWNLOADING || phase == VideoRifeAssetPhase.VERIFYING
}

interface VideoRifeAssetPort {
    fun observe(): Flow<VideoRifeAssetState>
    fun refresh()
    fun download()
}
