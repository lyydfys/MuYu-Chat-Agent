package com.muyuchat.mca.video.codec

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import com.muyuchat.core.video.contract.VideoErrorCode
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer

/**
 * RGB frame spool → H.264 MP4 (proposal §8.3). V1 writes no audio track and no B frames.
 *
 * The encoder never re-runs the model: frames come from the attempt's own spool produced by the
 * fused native call. Timestamps are checked 64-bit `frameIndex * 1_000_000 / fps` starting at 0;
 * generation frame count and container duration stay separate facts. EOS drain, codec release and
 * part-file cleanup are bounded, so a stalled encoder fails the attempt instead of hanging forever.
 *
 * This class is Android-platform code; pure frame parsing/colour conversion helpers are kept
 * internal for JVM tests without a device.
 */
class VideoMp4Encoder(private val isCancelled: () -> Boolean = { false }) {

    sealed class Result {
        data class Encoded(
            val sizeBytes: Long,
            val durationUs: Long,
            val sampleCount: Int,
            val codecName: String,
            val colorFormat: Int,
        ) : Result()

        data object Cancelled : Result()

        data class Failed(val code: VideoErrorCode, val detail: String) : Result()
    }

    /**
     * Push API: [open] once, [submit] per frame as it is decoded, [close] to finish.
     *
     * The consumer that drives this runs on the thread inside the native generator, so submitting a
     * frame blocks that thread until the codec takes it — the generator cannot outrun the encoder
     * and no frame ever touches the disk.
     */
    fun open(
        width: Int,
        height: Int,
        fps: Int,
        output: File,
        preferHevc: Boolean = false,
    ): Result? {
        if (width <= 0 || height <= 0 || width % 2 != 0 || height % 2 != 0) {
            return Result.Failed(VideoErrorCode.ENCODER_UNAVAILABLE, "编码尺寸必须是正偶数")
        }
        if (fps <= 0) return Result.Failed(VideoErrorCode.ENCODER_UNAVAILABLE, "帧率必须为正整数")
        output.parentFile?.mkdirs()
        if (output.exists() && !output.delete()) {
            return Result.Failed(VideoErrorCode.ENCODER_UNAVAILABLE, "无法清理旧的暂存编码文件")
        }
        val hevcSelected = if (preferHevc) selectEncoder(width, height, MediaFormat.MIMETYPE_VIDEO_HEVC) else null
        val useHevc = hevcSelected != null
        val mime = if (useHevc) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
        val bitrate = computeTargetBitrate(width, height, fps, hevc = useHevc)
        val baseFormat = MediaFormat.createVideoFormat(mime, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val selected = hevcSelected ?: selectEncoder(width, height, MediaFormat.MIMETYPE_VIDEO_AVC)
        val created = if (selected != null) {
            runCatching { MediaCodec.createByCodecName(selected) }
                .getOrElse { return Result.Failed(VideoErrorCode.ENCODER_UNAVAILABLE, "无法创建视频编码器 $" + "{selected}") }
        } else {
            runCatching { MediaCodec.createEncoderByType(mime) }
                .getOrElse { return Result.Failed(VideoErrorCode.ENCODER_UNAVAILABLE, "设备没有支持 $" + "{width}x$height 的视频编码器") }
        }
        val configured = if (useHevc) {
            configureWithProfile(
                created,
                baseFormat,
                MediaCodecInfo.CodecProfileLevel.HEVCProfileMain,
                MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel41,
            ) || configurePlain(created, baseFormat)
        } else {
            configureWithProfile(
                created,
                baseFormat,
                MediaCodecInfo.CodecProfileLevel.AVCProfileHigh,
                MediaCodecInfo.CodecProfileLevel.AVCLevel41,
            ) || configurePlain(created, baseFormat) || configureWithProfile(
                created,
                baseFormat,
                MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline,
                MediaCodecInfo.CodecProfileLevel.AVCLevel41,
            )
        }
        if (!configured) {
            created.release()
            return Result.Failed(VideoErrorCode.ENCODER_UNAVAILABLE, "编码器 $" + "{created.name} 拒绝 YUV420 输入配置")
        }
        return try {
            created.start()
            codec = created
            muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            this.width = width
            this.height = height
            this.fps = fps
            this.output = output
            yuv = YuvFrameBuffer(width, height)
            lastProgressAt = System.currentTimeMillis()
            null
        } catch (error: Exception) {
            runCatching { created.stop() }
            runCatching { created.release() }
            Result.Failed(
                VideoErrorCode.ENCODER_UNAVAILABLE,
                "编码器启动失败：" + (error.message ?: error.javaClass.simpleName),
            )
        }
    }

    /** Queues one packed RGB frame. Returns false when the attempt must stop. */
    fun submit(rgb: ByteArray): Boolean {
        val codec = codec ?: return false
        val yuv = yuv ?: return false
        if (failure != null) return false
        if (isCancelled()) {
            failure = Result.Cancelled
            return false
        }
        if (rgb.size != width * height * 3) {
            failure = Result.Failed(VideoErrorCode.MEDIA_VERIFY_FAILED, "帧尺寸与请求不符（$" + "{rgb.size} 字节）")
            return false
        }
        val deadline = System.currentTimeMillis() + ENCODER_STALL_TIMEOUT_MS
        while (true) {
            if (isCancelled()) {
                failure = Result.Cancelled
                return false
            }
            val inIndex = codec.dequeueInputBuffer(INPUT_TIMEOUT_US)
            if (inIndex >= 0) {
                yuv.fillFromRgb(rgb)
                val input = codec.getInputImage(inIndex)
                    ?: run {
                        failure = Result.Failed(
                            VideoErrorCode.ENCODER_UNAVAILABLE,
                            "编码器不支持 YUV420 Image 输入（不能伪造编码通过）",
                        )
                        return false
                    }
                yuv.copyInto(input)
                val ptsUs = frameIndex.toLong() * 1_000_000L / fps
                codec.queueInputBuffer(inIndex, 0, yuv.inputSize, ptsUs, 0)
                lastPtsUs = ptsUs
                frameIndex += 1
                lastProgressAt = System.currentTimeMillis()
                drain()
                return failure == null
            }
            drain()
            if (failure != null) return false
            if (System.currentTimeMillis() - lastProgressAt > ENCODER_STALL_TIMEOUT_MS ||
                System.currentTimeMillis() > deadline
            ) {
                failure = Result.Failed(VideoErrorCode.ENCODER_UNAVAILABLE, "编码器长时间没有推进（输入停滞）")
                return false
            }
        }
    }

    /** Signals end of stream, drains the codec and finalises the container. */
    fun close(): Result {
        val codec = codec ?: return failure ?: Result.Failed(VideoErrorCode.ENCODER_UNAVAILABLE, "编码器未启动")
        val muxer = muxer ?: return Result.Failed(VideoErrorCode.ENCODER_UNAVAILABLE, "封装器未创建")
        failure?.let { return it }
        try {
            val deadline = System.currentTimeMillis() + ENCODER_STALL_TIMEOUT_MS
            while (!inputDone) {
                if (isCancelled()) return Result.Cancelled
                if (System.currentTimeMillis() > deadline) {
                    return Result.Failed(VideoErrorCode.ENCODER_UNAVAILABLE, "编码器长时间没有推进（EOS 停滞）")
                }
                val inIndex = codec.dequeueInputBuffer(INPUT_TIMEOUT_US)
                if (inIndex >= 0) {
                    codec.queueInputBuffer(
                        inIndex,
                        0,
                        0,
                        lastPtsUs + 1_000_000L / fps,
                        MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                    )
                    inputDone = true
                }
                drain()
            }
            val drainDeadline = System.currentTimeMillis() + ENCODER_STALL_TIMEOUT_MS
            while (!outputDone) {
                if (isCancelled()) return Result.Cancelled
                if (System.currentTimeMillis() > drainDeadline) {
                    return Result.Failed(VideoErrorCode.ENCODER_UNAVAILABLE, "编码器长时间没有推进（输出停滞）")
                }
                drain()
            }
            if (!muxerStarted || sampleCount == 0) {
                return Result.Failed(VideoErrorCode.MEDIA_VERIFY_FAILED, "编码器没有产出任何视频采样")
            }
            this.muxer = null
            muxer.stop()
            muxer.release()
            val file = output!!
            // A one-sample clip has no sample delta of its own, so MediaMuxer leaves every duration
            // at 0 and players see a zero-length file. Repair the metadata instead of duplicating
            // the frame, which would change the frame count the caller asked for.
            if (sampleCount == 1) Mp4DurationRepair.repairSingleSampleDuration(file, fps.toLong())
            FileOutputStream(file, true).use { it.fd.sync() }
            if (file.length() <= 0) {
                return Result.Failed(VideoErrorCode.MEDIA_VERIFY_FAILED, "编码输出为空文件")
            }
            return Result.Encoded(
                sizeBytes = file.length(),
                durationUs = lastPtsUs + 1_000_000L / fps,
                sampleCount = sampleCount,
                codecName = codec.name,
                colorFormat = yuv?.colorFormat ?: 0,
            )
        } catch (cancelled: InterruptedException) {
            Thread.currentThread().interrupt()
            return Result.Cancelled
        } catch (error: Exception) {
            android.util.Log.e("VideoMp4Encoder", "close failed", error)
            return Result.Failed(
                VideoErrorCode.ENCODER_UNAVAILABLE,
                "编码失败[close]：" + (error.message ?: error.javaClass.simpleName),
            )
        } finally {
            release()
        }
    }

    /** Releases codec and muxer without producing a result (used on cancel/failure paths). */
    fun abort() {
        release()
    }

    private fun release() {
        codec?.let {
            runCatching { it.stop() }
            runCatching { it.release() }
        }
        codec = null
        muxer?.let { muxer ->
            if (muxerStarted) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
        muxer = null
        muxerStarted = false
        val file = output
        if (file != null && file.exists() && sampleCount == 0) file.delete()
    }

    private fun drain() {
        val codec = codec ?: return
        val muxer = muxer ?: return
        while (true) {
            val outIndex = codec.dequeueOutputBuffer(info, 0)
            when {
                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    if (!muxerStarted) {
                        trackIndex = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    }
                }

                outIndex >= 0 -> {
                    val buffer: ByteBuffer? = codec.getOutputBuffer(outIndex)
                    if (buffer != null && info.size > 0 &&
                        info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 &&
                        muxerStarted
                    ) {
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        muxer.writeSampleData(trackIndex, buffer, info)
                        sampleCount += 1
                        lastProgressAt = System.currentTimeMillis()
                    }
                    codec.releaseOutputBuffer(outIndex, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                }

                else -> return
            }
        }
    }

    private var failure: Result? = null
    private var width = 0
    private var height = 0
    private var fps = 0
    private var codec: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var muxerStarted = false
    private var trackIndex = -1
    private var yuv: YuvFrameBuffer? = null
    private var output: File? = null
    private val info = MediaCodec.BufferInfo()
    private var frameIndex = 0
    private var sampleCount = 0
    private var lastPtsUs = 0L
    private var inputDone = false
    private var outputDone = false
    private var lastProgressAt = 0L

    /**
     * File-driven path kept for the built-in engine, which still spools PPM frames. Reads one frame
     * at a time, submits it and deletes it, so both paths share the same push core.
     */
    fun encode(
        frameDir: File,
        frameNames: List<String>,
        width: Int,
        height: Int,
        fps: Int,
        output: File,
        preferHevc: Boolean = false,
        frameTransform: ((ByteArray) -> Unit)? = null,
    ): Result {
        if (frameNames.isEmpty()) return Result.Failed(VideoErrorCode.ENCODER_UNAVAILABLE, "没有可编码的视频帧")
        open(width, height, fps, output, preferHevc = preferHevc)?.let { return it }
        val rgb = ByteArray(width * height * 3)
        try {
            for (name in frameNames) {
                if (isCancelled()) return Result.Cancelled
                val read = readPpm(frameDir, name, rgb, width, height)
                    ?: return Result.Failed(VideoErrorCode.MEDIA_VERIFY_FAILED, "帧文件损坏或尺寸不符：$name")
                frameTransform?.invoke(read)
                if (!submit(read)) return failure ?: Result.Failed(VideoErrorCode.ENCODER_UNAVAILABLE, "编码失败")
                frameDir.resolve(name).delete()
            }
        } finally {
            if (failure != null) abort()
        }
        return close()
    }

    /** PPM P6 reader shared by encoder and JVM tests. Returns null on any structural mismatch. */
    internal fun readPpm(frameDir: File, name: String, target: ByteArray, width: Int, height: Int): ByteArray? {
        val file = File(frameDir, name)
        if (!file.isFile) return null
        BufferedInputStream(FileInputStream(file)).use { input ->
            if (readToken(input) != "P6") return null
            val fileWidth = readToken(input)?.toIntOrNull() ?: return null
            val fileHeight = readToken(input)?.toIntOrNull() ?: return null
            val maxValue = readToken(input)?.toIntOrNull() ?: return null
            if (fileWidth != width || fileHeight != height || maxValue != 255) return null
            var offset = 0
            while (offset < target.size) {
                val read = input.read(target, offset, target.size - offset)
                if (read <= 0) return null
                offset += read
            }
            if (input.read() != -1) return null
            return target
        }
    }

    private fun readToken(input: BufferedInputStream): String? {
        var value = -1
        while (true) {
            value = input.read()
            if (value < 0) return null
            if (value == '#'.code) {
                while (value >= 0 && value != '\n'.code) value = input.read()
                continue
            }
            if (!value.toChar().isWhitespace()) break
        }
        val builder = StringBuilder()
        while (value >= 0 && !value.toChar().isWhitespace()) {
            builder.append(value.toChar())
            value = input.read()
        }
        return if (builder.isEmpty()) null else builder.toString()
    }

    private fun configureWithProfile(
        codec: MediaCodec,
        baseFormat: MediaFormat,
        profile: Int,
        level: Int,
    ): Boolean = runCatching {
        codec.reset()
        val copy = MediaFormat(baseFormat)
        copy.setInteger(MediaFormat.KEY_PROFILE, profile)
        copy.setInteger(MediaFormat.KEY_LEVEL, level)
        codec.configure(copy, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
    }.isSuccess

    private fun configurePlain(codec: MediaCodec, baseFormat: MediaFormat): Boolean = runCatching {
        codec.reset()
        codec.configure(baseFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
    }.isSuccess

    /** Prefer an encoder that advertises the exact size and flexible YUV input for [mimeType]. */
    private fun selectEncoder(
        width: Int,
        height: Int,
        mimeType: String = MediaFormat.MIMETYPE_VIDEO_AVC,
    ): String? =
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull { info ->
            info.isEncoder && info.supportedTypes.any { it.equals(mimeType, true) } &&
                runCatching {
                    val capabilities = info.getCapabilitiesForType(mimeType)
                    capabilities.colorFormats.contains(
                        MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible,
                    ) && capabilities.videoCapabilities?.isSizeSupported(width, height) == true
                }.getOrDefault(false)
        }?.name

    companion object {
        private const val INPUT_TIMEOUT_US = 10_000L
        private const val OUTPUT_TIMEOUT_US = 10_000L
        private const val ENCODER_STALL_TIMEOUT_MS = 60_000L

        internal const val H264_BITS_PER_PIXEL = 0.28
        internal const val H264_MIN_BITRATE_BPS = 3_500_000
        internal const val H264_MAX_BITRATE_BPS = 28_000_000

        internal const val HEVC_BITS_PER_PIXEL = 0.20
        internal const val HEVC_MIN_BITRATE_BPS = 2_500_000
        internal const val HEVC_MAX_BITRATE_BPS = 22_000_000

        /**
         * Computes target bitrate for H.264 High Profile or HEVC Main Profile.
         * Uses a higher floor (3.5 Mbps H.264 / 2.5 Mbps HEVC) so 480p-960p AI video stays free of
         * dark-scene banding and motion macroblocking.
         */
        internal fun computeTargetBitrate(
            width: Int,
            height: Int,
            fps: Int,
            hevc: Boolean = false,
        ): Int {
            val pixelsPerSec = width.coerceAtLeast(1).toLong() * height.coerceAtLeast(1) * fps.coerceAtLeast(1)
            return if (hevc) {
                (pixelsPerSec * HEVC_BITS_PER_PIXEL).toLong()
                    .coerceIn(HEVC_MIN_BITRATE_BPS.toLong(), HEVC_MAX_BITRATE_BPS.toLong())
                    .toInt()
            } else {
                (pixelsPerSec * H264_BITS_PER_PIXEL).toLong()
                    .coerceIn(H264_MIN_BITRATE_BPS.toLong(), H264_MAX_BITRATE_BPS.toLong())
                    .toInt()
            }
        }
    }
}

/**
 * I420 buffer with explicit stride handling. The conversion is limited-range BT.601, matching the
 * encoder's default colour space; the exact codec colour format is recorded in the run result.
 */
internal class YuvFrameBuffer(val width: Int, val height: Int) {
    val y = ByteArray(width * height)
    val u = ByteArray(((width + 1) / 2) * ((height + 1) / 2))
    val v = ByteArray(u.size)
    val inputSize: Int = y.size + u.size + v.size
    var colorFormat: Int = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible

    fun fillFromRgb(rgb: ByteArray) {
        val rowStrideBytes = width * 3
        var yIndex = 0
        var base = 0
        val totalPixels = width * height
        while (yIndex < totalPixels) {
            val r = rgb[base].toInt() and 0xff
            val g = rgb[base + 1].toInt() and 0xff
            val b = rgb[base + 2].toInt() and 0xff
            y[yIndex++] = clamp(((66 * r + 129 * g + 25 * b + 128) shr 8) + 16)
            base += 3
        }
        var chromaIndex = 0
        val evenWidth = width and 1.inv()
        var row = 0
        while (row < height) {
            val row0Start = row * rowStrideBytes
            val hasRow1 = row + 1 < height
            val row1Start = row0Start + rowStrideBytes
            var col = 0
            if (hasRow1) {
                while (col < evenWidth) {
                    val p00 = row0Start + col * 3
                    val p01 = p00 + 3
                    val p10 = row1Start + col * 3
                    val p11 = p10 + 3
                    val r = ((rgb[p00].toInt() and 0xff) + (rgb[p01].toInt() and 0xff) +
                        (rgb[p10].toInt() and 0xff) + (rgb[p11].toInt() and 0xff)) shr 2
                    val g = ((rgb[p00 + 1].toInt() and 0xff) + (rgb[p01 + 1].toInt() and 0xff) +
                        (rgb[p10 + 1].toInt() and 0xff) + (rgb[p11 + 1].toInt() and 0xff)) shr 2
                    val b = ((rgb[p00 + 2].toInt() and 0xff) + (rgb[p01 + 2].toInt() and 0xff) +
                        (rgb[p10 + 2].toInt() and 0xff) + (rgb[p11 + 2].toInt() and 0xff)) shr 2
                    u[chromaIndex] = clamp(((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128)
                    v[chromaIndex] = clamp(((112 * r - 94 * g - 18 * b + 128) shr 8) + 128)
                    chromaIndex += 1
                    col += 2
                }
            }
            while (col < width) {
                var r = 0
                var g = 0
                var b = 0
                var samples = 0
                for (dy in 0 until 2) {
                    val yRow = row + dy
                    if (yRow >= height) continue
                    for (dx in 0 until 2) {
                        val xCol = col + dx
                        if (xCol >= width) continue
                        val p = yRow * rowStrideBytes + xCol * 3
                        r += rgb[p].toInt() and 0xff
                        g += rgb[p + 1].toInt() and 0xff
                        b += rgb[p + 2].toInt() and 0xff
                        samples += 1
                    }
                }
                r /= samples
                g /= samples
                b /= samples
                u[chromaIndex] = clamp(((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128)
                v[chromaIndex] = clamp(((112 * r - 94 * g - 18 * b + 128) shr 8) + 128)
                chromaIndex += 1
                col += 2
            }
            row += 2
        }
    }

    fun copyInto(image: android.media.Image) {
        val planes = image.planes
        if (planes.size < 3) throw IllegalStateException("YUV Image did not expose three planes")
        copyPlane(planes[0], y, width, height)
        val chromaWidth = (width + 1) / 2
        val chromaHeight = (height + 1) / 2
        copyPlane(planes[1], u, chromaWidth, chromaHeight)
        copyPlane(planes[2], v, chromaWidth, chromaHeight)
    }

    private fun copyPlane(plane: android.media.Image.Plane, data: ByteArray, planeWidth: Int, planeHeight: Int) {
        val buffer: ByteBuffer = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        if (pixelStride == 1) {
            val totalBytes = planeWidth * planeHeight
            if (rowStride == planeWidth && totalBytes <= data.size && totalBytes <= buffer.capacity()) {
                buffer.position(0)
                buffer.put(data, 0, totalBytes)
                return
            }
            var source = 0
            for (row in 0 until planeHeight) {
                val copyLen = minOf(planeWidth, data.size - source)
                if (copyLen <= 0) break
                buffer.position(row * rowStride)
                buffer.put(data, source, copyLen)
                source += planeWidth
            }
            return
        }
        var source = 0
        for (row in 0 until planeHeight) {
            val rowStart = row * rowStride
            for (col in 0 until planeWidth) {
                if (source < data.size) buffer.put(rowStart + col * pixelStride, data[source++])
            }
        }
    }

    private fun clamp(value: Int): Byte = value.coerceIn(0, 255).toByte()
}
