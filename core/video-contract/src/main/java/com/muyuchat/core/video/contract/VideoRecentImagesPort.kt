package com.muyuchat.core.video.contract

/**
 * Lightweight read-only projection of a recently generated local image exposed to the video
 * workspace for quick image-to-video (I2V) first-frame selection.
 *
 * Pure contract: no Android types, no JSON dependencies, no direct storage coupling.
 */
data class VideoRecentImage(
    val id: String,
    val imageReference: String,
    val prompt: String = "",
    val createdAtMs: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
)

/**
 * Read-only port providing recently generated local images to `:feature:video-workspace`.
 *
 * Implementations live in `:app` and filter out deleted, unreadable, or blank-path entries
 * before returning them sorted newest-first.
 */
interface VideoRecentImagesPort {
    /** Returns up to [limit] readable recent generated images, newest first. */
    suspend fun listRecent(limit: Int = DEFAULT_LIMIT): List<VideoRecentImage>

    companion object {
        const val DEFAULT_LIMIT: Int = 20
    }
}
