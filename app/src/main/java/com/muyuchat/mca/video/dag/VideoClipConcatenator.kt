package com.muyuchat.mca.video.dag

import com.muyuchat.mca.video.codec.muxerFlags
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

/**
 * Lossless multi-clip MP4 concatenator using Android [MediaExtractor] + [MediaMuxer].
 *
 * Designed for the ComfyUI-grade Hybrid DAG `CLIP_CONCAT` node so multiple local or cloud-generated
 * video shots can be stitched seamlessly into a single MP4 with monotonic presentation timestamps.
 */
object VideoClipConcatenator {

    data class ConcatResult(
        val outputFile: File,
        val clipCount: Int,
        val totalDurationUs: Long,
        val hasAudio: Boolean,
    )

    fun concatenate(
        clipFiles: List<File>,
        outputFile: File,
    ): ConcatResult {
        require(clipFiles.isNotEmpty()) { "clipFiles must not be empty" }
        clipFiles.forEach { file ->
            require(file.isFile && file.length() > 0L) { "Missing or empty clip: ${file.absolutePath}" }
        }
        outputFile.parentFile?.mkdirs()
        if (clipFiles.size == 1) {
            clipFiles.first().copyTo(outputFile, overwrite = true)
            val probeDuration = readVideoDurationUs(clipFiles.first())
            return ConcatResult(
                outputFile = outputFile,
                clipCount = 1,
                totalDurationUs = probeDuration,
                hasAudio = hasAudioTrack(clipFiles.first()),
            )
        }

        val muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var outVideoTrack = -1
        var outAudioTrack = -1
        var muxerStarted = false
        var videoOffsetUs = 0L
        var audioOffsetUs = 0L
        val buffer = ByteBuffer.allocateDirect(1024 * 1024)
        val bufferInfo = MediaCodec.BufferInfo()

        try {
            // Probe first clip to configure output tracks
            val firstExtractor = MediaExtractor()
            try {
                firstExtractor.setDataSource(clipFiles.first().absolutePath)
                val vIdx = findTrackIndex(firstExtractor, "video/")
                require(vIdx >= 0) { "First clip has no video track: ${clipFiles.first().name}" }
                outVideoTrack = muxer.addTrack(firstExtractor.getTrackFormat(vIdx))
                val aIdx = findTrackIndex(firstExtractor, "audio/")
                if (aIdx >= 0) {
                    outAudioTrack = muxer.addTrack(firstExtractor.getTrackFormat(aIdx))
                }
                muxer.start()
                muxerStarted = true
            } finally {
                firstExtractor.release()
            }

            for (clip in clipFiles) {
                val clipVideoDuration = copyTrackSamples(
                    clip = clip,
                    mimePrefix = "video/",
                    muxer = muxer,
                    outTrackIndex = outVideoTrack,
                    ptsOffsetUs = videoOffsetUs,
                    buffer = buffer,
                    bufferInfo = bufferInfo,
                )
                if (outAudioTrack >= 0) {
                    val clipAudioDuration = copyTrackSamples(
                        clip = clip,
                        mimePrefix = "audio/",
                        muxer = muxer,
                        outTrackIndex = outAudioTrack,
                        ptsOffsetUs = audioOffsetUs,
                        buffer = buffer,
                        bufferInfo = bufferInfo,
                    )
                    audioOffsetUs += maxOf(clipAudioDuration, clipVideoDuration)
                }
                videoOffsetUs += clipVideoDuration
            }
        } finally {
            if (muxerStarted) {
                runCatching { muxer.stop() }
            }
            runCatching { muxer.release() }
        }

        return ConcatResult(
            outputFile = outputFile,
            clipCount = clipFiles.size,
            totalDurationUs = videoOffsetUs,
            hasAudio = outAudioTrack >= 0,
        )
    }

    private fun copyTrackSamples(
        clip: File,
        mimePrefix: String,
        muxer: MediaMuxer,
        outTrackIndex: Int,
        ptsOffsetUs: Long,
        buffer: ByteBuffer,
        bufferInfo: MediaCodec.BufferInfo,
    ): Long {
        val extractor = MediaExtractor()
        var firstPtsUs = -1L
        var lastPtsUs = 0L
        var lastDeltaUs = 33_333L
        try {
            extractor.setDataSource(clip.absolutePath)
            val trackIdx = findTrackIndex(extractor, mimePrefix)
            if (trackIdx < 0) return 0L
            extractor.selectTrack(trackIdx)
            while (true) {
                buffer.clear()
                val sampleSize = extractor.readSampleData(buffer, 0)
                if (sampleSize < 0) break
                val rawPts = extractor.sampleTime.coerceAtLeast(0L)
                if (firstPtsUs < 0L) firstPtsUs = rawPts
                val relativePts = (rawPts - firstPtsUs).coerceAtLeast(0L)
                if (relativePts > lastPtsUs) {
                    lastDeltaUs = (relativePts - lastPtsUs).coerceIn(1_000L, 200_000L)
                }
                lastPtsUs = relativePts
                bufferInfo.offset = 0
                bufferInfo.size = sampleSize
                bufferInfo.presentationTimeUs = ptsOffsetUs + relativePts
                bufferInfo.flags = extractor.muxerFlags()
                muxer.writeSampleData(outTrackIndex, buffer, bufferInfo)
                extractor.advance()
            }
            return if (firstPtsUs >= 0L) lastPtsUs + lastDeltaUs else 0L
        } finally {
            extractor.release()
        }
    }

    private fun findTrackIndex(extractor: MediaExtractor, mimePrefix: String): Int {
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
            if (mime.startsWith(mimePrefix)) return i
        }
        return -1
    }

    private fun readVideoDurationUs(file: File): Long {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            val idx = findTrackIndex(extractor, "video/")
            if (idx >= 0) extractor.getTrackFormat(idx).getLong(MediaFormat.KEY_DURATION) else 0L
        } catch (_: Throwable) {
            0L
        } finally {
            extractor.release()
        }
    }

    private fun hasAudioTrack(file: File): Boolean {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            findTrackIndex(extractor, "audio/") >= 0
        } catch (_: Throwable) {
            false
        } finally {
            extractor.release()
        }
    }
}
