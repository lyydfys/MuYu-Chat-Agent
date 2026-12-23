package com.muyuchat.mca.video.codec

import com.muyuchat.core.sdnative.NativeRifeInterpolator
import java.io.File

/**
 * Pure frame-pair interpolation contract and streaming wrapper between decoded frames and
 * [VideoMp4Encoder].
 *
 * When a verified RIFE ONNX model (`rife422lite_fp16.onnx`) is present under the video model root
 * and the user enables smooth interpolation (`2x` or `3x`), every consecutive pair `(f_i, f_{i+1})`
 * emits `f_i` followed by `(factor - 1)` synthesized intermediate frames at `t = k / factor`.
 * On any failure (missing model, unavailable ORT library, inference error) the wrapper fails
 * honestly instead of silently substituting linear frame blending.
 */
object VideoFrameInterpolationMath {
    const val MODEL_RELATIVE_PATH: String = "interpolator/rife422lite_fp16.onnx"
    const val MODEL_EXPECTED_BYTES: Long = 9_834_707L
    const val MODEL_SHA256: String = "db2448dcad2d99f538691dccd1b95ddbd7a12c9ef87e94bfaabf1c73083b16f5"
    const val MODEL_SOURCE_URL: String =
        "https://huggingface.co/square-zero-labs/rife-onnx/resolve/3e37ca8a1cece12c13111d66533f11d569d231a7/rife422lite_fp16.onnx"

    fun normalizeFactor(requested: Int): Int = when (requested) {
        2 -> 2
        3 -> 3
        else -> 1
    }

    /** Total output frames produced from [sourceFrames] with multiplier [factor] (`1`, `2`, or `3`). */
    fun outputFrameCount(sourceFrames: Int, factor: Int): Int {
        if (sourceFrames <= 0) return 0
        val f = normalizeFactor(factor)
        return if (f <= 1 || sourceFrames == 1) sourceFrames else (sourceFrames - 1) * f + 1
    }

    /** Timesteps `(0, 1)` emitted between each adjacent pair for multiplier [factor]. */
    fun pairTimesteps(factor: Int): List<Float> = when (normalizeFactor(factor)) {
        2 -> listOf(0.5f)
        3 -> listOf(1.0f / 3.0f, 2.0f / 3.0f)
        else -> emptyList()
    }

    fun modelFileUnder(modelRoot: File): File = File(modelRoot, MODEL_RELATIVE_PATH)

    fun isModelAvailable(modelRoot: File): Boolean {
        val file = modelFileUnder(modelRoot)
        return file.isFile && file.length() == MODEL_EXPECTED_BYTES
    }
}

interface FramePairSynthesizer : AutoCloseable {
    fun synthesize(
        frame0: ByteArray,
        frame1: ByteArray,
        width: Int,
        height: Int,
        timestep: Float,
        outRgb: ByteArray,
    ): Boolean

    /** Optional cache-aware overload reusing converted CHW buffers across consecutive frame IDs. */
    fun synthesizeCached(
        frame0: ByteArray,
        frame1: ByteArray,
        width: Int,
        height: Int,
        timestep: Float,
        outRgb: ByteArray,
        frame0Id: Long,
        frame1Id: Long,
    ): Boolean = synthesize(frame0, frame1, width, height, timestep, outRgb)
}

class RifeOrtFrameSynthesizer private constructor(
    private val native: NativeRifeInterpolator,
) : FramePairSynthesizer {
    override fun synthesize(
        frame0: ByteArray,
        frame1: ByteArray,
        width: Int,
        height: Int,
        timestep: Float,
        outRgb: ByteArray,
    ): Boolean = native.interpolate(frame0, frame1, width, height, timestep, outRgb)

    override fun synthesizeCached(
        frame0: ByteArray,
        frame1: ByteArray,
        width: Int,
        height: Int,
        timestep: Float,
        outRgb: ByteArray,
        frame0Id: Long,
        frame1Id: Long,
    ): Boolean = native.interpolateCached(frame0, frame1, width, height, timestep, outRgb, frame0Id, frame1Id)

    override fun close() {
        native.close()
    }

    companion object {
        fun open(modelFile: File, threads: Int = 4): RifeOrtFrameSynthesizer? {
            if (!modelFile.isFile) return null
            val native = NativeRifeInterpolator.open(modelFile.absolutePath, threads) ?: return null
            return RifeOrtFrameSynthesizer(native)
        }
    }
}

/**
 * Stateful streaming adapter that accepts decoded RGB frames sequentially and emits original +
 * RIFE-synthesized intermediate frames directly into [emitFrame]. Holds at most two RGB buffers
 * (`~2.4 MB` at `480x832`) plus one reusable output buffer.
 */
class StreamingFrameInterpolator(
    private val width: Int,
    private val height: Int,
    factor: Int,
    private val synthesizer: FramePairSynthesizer,
    private val isCancelled: () -> Boolean = { false },
    private val emitFrame: (ByteArray) -> Boolean,
) : AutoCloseable {
    private val effectiveFactor = VideoFrameInterpolationMath.normalizeFactor(factor)
    private val timesteps = VideoFrameInterpolationMath.pairTimesteps(effectiveFactor)
    private val frameBytes = width * height * 3
    private var previousFrame: ByteArray? = null
    private var nextSourceFrameId: Long = 0L
    private val synthBuffer = ByteArray(frameBytes)
    var emittedFrames: Int = 0
        private set
    var synthesisFailed: Boolean = false
        private set

    fun push(rgb: ByteArray): Boolean {
        if (isCancelled() || rgb.size != frameBytes) return false
        val currentId = nextSourceFrameId++
        val prev = previousFrame
        if (prev != null && timesteps.isNotEmpty()) {
            val prevId = currentId - 1L
            for (t in timesteps) {
                if (isCancelled()) return false
                if (!synthesizer.synthesizeCached(prev, rgb, width, height, t, synthBuffer, prevId, currentId)) {
                    synthesisFailed = true
                    return false
                }
                if (!emitFrame(synthBuffer)) return false
                emittedFrames += 1
            }
        }
        if (!emitFrame(rgb)) return false
        emittedFrames += 1
        if (timesteps.isNotEmpty()) {
            val copy = prev ?: ByteArray(frameBytes)
            System.arraycopy(rgb, 0, copy, 0, frameBytes)
            previousFrame = copy
        }
        return true
    }

    override fun close() {
        previousFrame = null
        synthesizer.close()
    }
}
