package com.muyuchat.feature.video.workspace

import com.muyuchat.core.video.contract.WAN_GEOMETRY_MULTIPLE
import com.muyuchat.core.video.contract.isWanAlignedFrameCount

/**
 * Curated two-stage "local draft -> remote ComfyUI HD refine" presets.
 *
 * Applying a preset upgrades resolution, frame count, and sampling steps for a remote GPU host
 * while keeping the user's prompt, negative prompt, aspect orientation, and local I2V first frame
 * intact. All dimensions stay multiples of 32 and frame counts remain `4k+1` Wan-aligned.
 */
enum class RemoteVideoRefinePreset(
    val id: String,
    val portraitWidth: Long,
    val portraitHeight: Long,
    val landscapeWidth: Long,
    val landscapeHeight: Long,
    val squareSize: Long,
    val frames: Long,
    val steps: Long,
    val sampler: String,
    val guidanceUnscaled: Long,
    val flowShiftUnscaled: Long,
) {
    REMOTE_720P_REFINE(
        id = "remote_720p_refine",
        portraitWidth = 736L,
        portraitHeight = 1280L,
        landscapeWidth = 1280L,
        landscapeHeight = 736L,
        squareSize = 768L,
        frames = 49L,
        steps = 20L,
        sampler = "euler",
        guidanceUnscaled = 50L,
        flowShiftUnscaled = 50L,
    ),
    REMOTE_1080P_CINEMA(
        id = "remote_1080p_cinema",
        portraitWidth = 1088L,
        portraitHeight = 1920L,
        landscapeWidth = 1920L,
        landscapeHeight = 1088L,
        squareSize = 1024L,
        frames = 33L,
        steps = 24L,
        sampler = "euler",
        guidanceUnscaled = 55L,
        flowShiftUnscaled = 50L,
    );

    init {
        require(portraitWidth % WAN_GEOMETRY_MULTIPLE == 0L && portraitHeight % WAN_GEOMETRY_MULTIPLE == 0L)
        require(landscapeWidth % WAN_GEOMETRY_MULTIPLE == 0L && landscapeHeight % WAN_GEOMETRY_MULTIPLE == 0L)
        require(squareSize % WAN_GEOMETRY_MULTIPLE == 0L)
        require(isWanAlignedFrameCount(frames))
    }

    /** Preserves the user's current portrait / landscape / square orientation when scaling up. */
    fun dimensionsForCurrent(currentWidth: Long?, currentHeight: Long?): Pair<Long, Long> = when {
        currentWidth == null || currentHeight == null -> portraitWidth to portraitHeight
        currentWidth == currentHeight -> squareSize to squareSize
        currentWidth > currentHeight -> landscapeWidth to landscapeHeight
        else -> portraitWidth to portraitHeight
    }
}
