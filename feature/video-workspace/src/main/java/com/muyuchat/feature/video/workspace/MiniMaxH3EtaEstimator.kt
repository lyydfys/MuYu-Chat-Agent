package com.muyuchat.feature.video.workspace

import kotlin.math.pow

/**
 * Advisory MiniMax-H3 wall-clock ETA estimator calibrated directly against measured SM8550 runs:
 * - Flash 14B Q6_K · 320×480 · 5f · 6-step · HTP0 VAE: `2,919 s` (`48.6 min`)
 * - Flash 14B Q6_K · 384×576 · 22f · 6-step · HTP0 VAE: `8,286 s` (`138.1 min`)
 * - Flash 14B Q6_K · 384×640 · 22f · 6-step · HTP0 VAE: `11,156 s` (`185.9 min`)
 *
 * Advisory only — never used to hide or block execution on any device or chipset.
 */
object MiniMaxH3EtaEstimator {
    const val LONG_RUN_ADVISORY_SECONDS: Int = 30 * 60

    fun estimateSeconds(
        width: Int,
        height: Int,
        frames: Int,
        ditMode: String,
        recipe: String,
        vaeMode: String,
        vaeBackend: String,
        upscaleMode: String,
        faceRestoreEnabled: Boolean,
        rifeFactor: Int,
        isImageToVideo: Boolean,
    ): Int {
        val safeW = width.coerceAtLeast(192)
        val safeH = height.coerceAtLeast(192)
        val pixels = safeW.toDouble() * safeH.toDouble()
        val basePixels = 384.0 * 576.0 // 221,184 px
        // DiT attention scales super-linearly with pixel count (measured 384x576 -> 384x640 ~ +35%).
        val pixelScale = (pixels / basePixels).pow(1.35).coerceIn(0.2, 4.0)
        val latentT = (((frames - 5).coerceAtLeast(0) / 17) * 5) + 2
        val baseLatentT = 7.0 // 22 frames
        val temporalScale = (latentT.toDouble() / baseLatentT).coerceIn(0.28, 3.0)

        val isFlash = ditMode == "flash_14b" || ditMode == "flash_14b_q6k"
        val steps = when {
            isFlash && (recipe == "hyperflow_8step" || recipe == "turbo_8step_v12") -> 8.0
            isFlash -> 6.0
            recipe == "hyperflow_8step" || recipe == "turbo_8step_v12" -> 8.0
            else -> 4.0
        }
        val ditMultiplier = when (ditMode) {
            "flash_14b_q6k" -> 1.0
            "flash_14b" -> 0.88
            "q4_k" -> 1.85
            else -> 1.38
        }
        val baseSamplingSec = 7_300.0 * pixelScale * temporalScale * (steps / 6.0) * ditMultiplier
        val i2vaEncodeSec = if (isImageToVideo) 144.0 * (pixels / basePixels).coerceIn(0.3, 2.5) else 0.0
        val teSec = 140.0
        val baseDecodeSec = 706.0 * (pixels / basePixels) * temporalScale *
            (if (vaeMode == "lightvae_12l") 0.35 else 1.0) *
            (if (vaeBackend == "cpu") 2.48 else 1.0)
        val upscaleSec = when (upscaleMode) {
            "esrgan_2x" -> frames * 19.0 * (pixels / (288.0 * 480.0)).coerceIn(0.4, 3.0)
            "esrgan_4x" -> frames * 145.0 * (pixels / (288.0 * 480.0)).coerceIn(0.4, 3.0)
            else -> 0.0
        }
        val faceSec = if (faceRestoreEnabled) frames * 1.4 else 0.0
        val rifeSec = if (rifeFactor > 1) frames * (rifeFactor - 1) * 0.9 * (pixels / basePixels) else 0.0
        return (teSec + i2vaEncodeSec + baseSamplingSec + baseDecodeSec + upscaleSec + faceSec + rifeSec)
            .toInt()
            .coerceAtLeast(60)
    }

    fun formatDuration(seconds: Int): String {
        val totalMinutes = (seconds + 30) / 60
        return when {
            seconds < 90 -> "${seconds} 秒"
            totalMinutes < 60 -> "约 ${totalMinutes} 分钟"
            else -> {
                val h = totalMinutes / 60
                val m = totalMinutes % 60
                if (m == 0) "约 ${h} 小时" else "约 ${h} 小时 ${m} 分钟"
            }
        }
    }

    /** Picks the closest supported aspect-ratio preset for a picked input image. */
    fun closestH3Resolution(imgWidth: Int, imgHeight: Int): Pair<Int, Int> {
        if (imgWidth <= 0 || imgHeight <= 0) return 384 to 576
        val ratio = imgWidth.toDouble() / imgHeight.toDouble()
        val candidates = listOf(
            384 to 576, // 0.667
            384 to 640, // 0.600
            288 to 480, // 0.600
            576 to 384, // 1.500
            480 to 288, // 1.667
            640 to 352, // 1.818
        )
        return candidates.minByOrNull { (w, h) -> kotlin.math.abs((w.toDouble() / h.toDouble()) - ratio) }
            ?: (384 to 576)
    }

    fun closestWanAspect(imgWidth: Int, imgHeight: Int): VideoAspectRatioPreset {
        if (imgWidth <= 0 || imgHeight <= 0) return VideoAspectRatioPreset.PORTRAIT_9_16
        val ratio = imgWidth.toDouble() / imgHeight.toDouble()
        return when {
            ratio < 0.85 -> VideoAspectRatioPreset.PORTRAIT_9_16
            ratio > 1.18 -> VideoAspectRatioPreset.LANDSCAPE_16_9
            else -> VideoAspectRatioPreset.SQUARE_1_1
        }
    }
}
