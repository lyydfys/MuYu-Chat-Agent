package com.muyuchat.mca.video.codec

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Lightweight post-decode RGB24 frame enhancer targeting TAEHV decode artefacts:
 * 1. Temporal luminance deflicker: exponential moving average of per-frame mean luma with a
 *    tightly clamped gain `[0.94, 1.06]` so micro-flicker is damped without flattening real
 *    lighting changes or fades.
 * 2. Edge-aware unsharp mask: 3x3 box blur high-pass with a noise threshold so flat dark regions
 *    stay clean while edges (hair, eyes, fabric) recover crispness lost by TAEHV.
 *
 * Pure Kotlin with zero Android dependencies so it runs identically on device and in JVM tests.
 */
internal class VideoFramePostEnhancer(
    private val width: Int,
    private val height: Int,
    private val deflickerEnabled: Boolean = true,
    private val sharpenEnabled: Boolean = true,
    private val emaAlpha: Double = 0.28,
    private val minGain: Double = 0.94,
    private val maxGain: Double = 1.06,
    private val sharpenStrength: Float = 0.28f,
    private val sharpenThreshold: Int = 6,
) {
    private var smoothedLuma: Double? = null
    private var scratch: ByteArray? = null

    /** Enhances one packed RGB24 frame in place. Returns the applied luma gain (1.0 when unchanged). */
    fun processInPlace(rgb: ByteArray): Double {
        val expected = width * height * 3
        if (width <= 2 || height <= 2 || rgb.size != expected) return 1.0
        val appliedGain = if (deflickerEnabled) applyTemporalDeflicker(rgb) else 1.0
        if (sharpenEnabled && sharpenStrength > 0f) {
            applyAdaptiveUnsharpMask(rgb)
        }
        return appliedGain
    }

    fun reset() {
        smoothedLuma = null
    }

    private fun applyTemporalDeflicker(rgb: ByteArray): Double {
        val meanLuma = computeSampledMeanLuma(rgb)
        if (meanLuma < MIN_VALID_LUMA) return 1.0
        val previous = smoothedLuma
        if (previous == null) {
            smoothedLuma = meanLuma
            return 1.0
        }
        val target = previous * (1.0 - emaAlpha) + meanLuma * emaAlpha
        smoothedLuma = target
        val rawGain = target / meanLuma
        val gain = rawGain.coerceIn(minGain, maxGain)
        if (abs(gain - 1.0) < 0.002) return 1.0
        val scale = (gain * 256.0).roundToInt()
        for (i in rgb.indices) {
            val v = rgb[i].toInt() and 0xff
            rgb[i] = ((v * scale + 128) shr 8).coerceIn(0, 255).toByte()
        }
        return gain
    }

    private fun computeSampledMeanLuma(rgb: ByteArray): Double {
        val totalPixels = width * height
        val stride = if (totalPixels > 4096) 4 else 1
        var sum = 0.0
        var count = 0
        var p = 0
        while (p < totalPixels) {
            val base = p * 3
            val r = rgb[base].toInt() and 0xff
            val g = rgb[base + 1].toInt() and 0xff
            val b = rgb[base + 2].toInt() and 0xff
            sum += 0.299 * r + 0.587 * g + 0.114 * b
            count++
            p += stride
        }
        return if (count == 0) 0.0 else sum / count
    }

    private fun applyAdaptiveUnsharpMask(rgb: ByteArray) {
        val buf = scratch?.takeIf { it.size == rgb.size } ?: ByteArray(rgb.size).also { scratch = it }
        System.arraycopy(rgb, 0, buf, 0, rgb.size)
        val rowStride = width * 3
        val strengthFixed = (sharpenStrength * 256f).roundToInt()
        val threshold = sharpenThreshold.coerceAtLeast(0)

        for (y in 1 until height - 1) {
            val row = y * rowStride
            val rowUp = row - rowStride
            val rowDown = row + rowStride
            for (x in 1 until width - 1) {
                val base = row + x * 3
                val up = rowUp + x * 3
                val down = rowDown + x * 3
                for (c in 0 until 3) {
                    val center = buf[base + c].toInt() and 0xff
                    val sum = (buf[up - 3 + c].toInt() and 0xff) +
                        (buf[up + c].toInt() and 0xff) +
                        (buf[up + 3 + c].toInt() and 0xff) +
                        (buf[base - 3 + c].toInt() and 0xff) +
                        center +
                        (buf[base + 3 + c].toInt() and 0xff) +
                        (buf[down - 3 + c].toInt() and 0xff) +
                        (buf[down + c].toInt() and 0xff) +
                        (buf[down + 3 + c].toInt() and 0xff)
                    val blur = (sum + 4) / 9
                    val diff = center - blur
                    if (abs(diff) > threshold) {
                        val delta = (diff * strengthFixed) shr 8
                        rgb[base + c] = (center + delta).coerceIn(0, 255).toByte()
                    }
                }
            }
        }
    }

    private companion object {
        const val MIN_VALID_LUMA = 4.0
    }
}
