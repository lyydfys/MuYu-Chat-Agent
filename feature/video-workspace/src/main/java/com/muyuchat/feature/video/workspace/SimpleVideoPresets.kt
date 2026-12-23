package com.muyuchat.feature.video.workspace

import com.muyuchat.core.video.contract.WAN_GEOMETRY_MULTIPLE
import com.muyuchat.core.video.contract.isWanAlignedFrameCount
import java.util.Locale

/**
 * Curated one-tap presets for the simplified ("one-sentence") video creation mode.
 *
 * Every preset maps strictly onto real Wan2.2 TI2V-5B contract values (multiples of 32 for width /
 * height, `4k+1` for frame count, and the real `sdcpp_external` + TAEHV / full Wan VAE flags).
 * Advanced mode continues to expose arbitrary values through the node editor.
 */
enum class VideoResolutionTier(
    val shortSide: Long,
) {
    /** Fast composition preview (~2.16x fewer pixels than 480p; all dimensions stay multiples of 32). */
    DRAFT_320P(shortSide = 320L),

    /** Standard mobile tier validated end-to-end on Wan 2.2 TI2V-5B. */
    STANDARD_480P(shortSide = 480L),
    ;

    fun dimensionsFor(aspect: VideoAspectRatioPreset): Pair<Long, Long> = when (this) {
        STANDARD_480P -> aspect.width to aspect.height
        DRAFT_320P -> when (aspect) {
            VideoAspectRatioPreset.PORTRAIT_9_16 -> 320L to 576L
            VideoAspectRatioPreset.LANDSCAPE_16_9 -> 576L to 320L
            VideoAspectRatioPreset.SQUARE_1_1 -> 320L to 320L
        }
    }

    companion object {
        fun matching(width: Long?, height: Long?): VideoResolutionTier? {
            if (width == null || height == null) return null
            val minSide = minOf(width, height)
            return entries.firstOrNull { it.shortSide == minSide }
        }
    }
}

enum class VideoAspectRatioPreset(
    val width: Long,
    val height: Long,
) {
    PORTRAIT_9_16(width = 480L, height = 832L),
    LANDSCAPE_16_9(width = 832L, height = 480L),
    SQUARE_1_1(width = 480L, height = 480L),
    ;

    init {
        require(width % WAN_GEOMETRY_MULTIPLE == 0L && height % WAN_GEOMETRY_MULTIPLE == 0L) {
            "Aspect ratio dimensions must be multiples of $WAN_GEOMETRY_MULTIPLE"
        }
    }

    companion object {
        fun matching(width: Long?, height: Long?): VideoAspectRatioPreset? = when {
            width == null || height == null -> null
            width == height -> SQUARE_1_1
            width < height -> PORTRAIT_9_16
            else -> LANDSCAPE_16_9
        }
    }
}

enum class VideoDurationPreset(
    val frames: Long,
) {
    QUICK_PREVIEW(frames = 5L),
    SHORT_CLIP(frames = 17L),
    STANDARD(frames = 33L),
    EXTENDED(frames = 49L),
    LONG(frames = 81L),
    ;

    init {
        require(isWanAlignedFrameCount(frames)) {
            "Duration preset frames must be Wan-aligned (4k+1)"
        }
    }

    fun secondsAt(fps: Long): Double =
        if (fps <= 0L) 0.0 else frames.toDouble() / fps.toDouble()

    fun formattedSecondsAt(fps: Long): String =
        String.format(Locale.US, "%.1f", secondsAt(fps))

    companion object {
        fun matching(frames: Long?): VideoDurationPreset? =
            entries.firstOrNull { it.frames == frames }
    }
}

enum class VideoQualitySpeedPreset(
    val externalEngineEnabled: Boolean,
    val fullVaeDecode: Boolean,
    val steps: Long,
) {
    /** Recommended mobile path: external HTP engine + 4-step Turbo + TAEHV fast streaming decode. */
    FAST_TURBO(externalEngineEnabled = true, fullVaeDecode = false, steps = 4L),

    /**
     * Balanced quality path measured on SM8550 (`480x832x5` same-seed A/B): 6-step Turbo + TAEHV
     * eliminated dark-scene vertical streaking (`Gx/Gy 1.57 -> 0.96`), raised sharpness +39%
     * (`LapVar 363 -> 504`), and added only ~51s total (`196s -> 247s`).
     */
    BALANCED_TURBO_6(externalEngineEnabled = true, fullVaeDecode = false, steps = 6L),

    /** Higher-detail decode: external HTP engine + 6-step Turbo + spatially tiled full Wan VAE. */
    QUALITY_FULL_VAE(externalEngineEnabled = true, fullVaeDecode = true, steps = 6L),
    ;

    companion object {
        fun matching(
            externalEngineEnabled: Boolean,
            fullVaeDecode: Boolean,
            steps: Long = 4L,
        ): VideoQualitySpeedPreset? = when {
            !externalEngineEnabled -> null
            fullVaeDecode -> QUALITY_FULL_VAE
            steps >= 6L -> BALANCED_TURBO_6
            else -> FAST_TURBO
        }
    }
}

enum class VideoInterpolationPreset(
    val factor: Int,
) {
    OFF(factor = 1),
    X2(factor = 2),
    X3(factor = 3),
    ;

    fun outputFrames(sourceFrames: Long): Long =
        if (sourceFrames <= 1L || factor <= 1) sourceFrames else (sourceFrames - 1L) * factor.toLong() + 1L

    companion object {
        fun matching(factor: Int): VideoInterpolationPreset =
            entries.firstOrNull { it.factor == factor } ?: OFF
    }
}

/**
 * Curated sampler presets exposed in Simplified mode for the external Wan2.2 Turbo engine.
 * Built-in MCA runs remain pinned to `euler` at submit time so the fallback stays valid.
 */
enum class VideoSamplerPreset(
    val samplerId: String,
) {
    /** Recommended photorealistic preset for 4-6 step Wan2.2 Turbo (measured sharpest & cleanest). */
    LCM(samplerId = "lcm"),

    /** Stronger motion / higher-contrast alternative (may clip on very dark neon scenes). */
    DPM_PP_2M(samplerId = "dpm++2m"),

    /** Classic compatibility sampler (default in the built-in MCA fallback engine). */
    EULER(samplerId = "euler"),
    ;

    companion object {
        fun matching(samplerId: String?): VideoSamplerPreset? =
            entries.firstOrNull { it.samplerId.equals(samplerId?.trim(), ignoreCase = true) }
    }
}
