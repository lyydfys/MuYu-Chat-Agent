package com.muyuchat.mca.video.codec

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Muxes a 16-bit PCM WAV file (encoded to AAC-LC via MediaCodec) into an existing H.264 MP4.
 *
 * Strictly opt-in for MiniMax-H3 runs so Wan 2.2 keeps its video-only MP4 pipeline untouched.
 */
object VideoAudioMuxer {

    private const val TIMEOUT_US = 10_000L
    private const val STALL_MS = 30_000L
    private const val AAC_BITRATE = 128_000

    data class WavHeader(
        val sampleRate: Int,
        val channels: Int,
        val dataOffset: Long,
        val dataSize: Long,
    )

    fun parsePcm16Wav(wavFile: File): WavHeader? {
        if (!wavFile.isFile || wavFile.length() < 44L) return null
        return runCatching {
            FileInputStream(wavFile).use { input ->
                val header = ByteArray(12)
                if (input.read(header) != 12) return null
                if (String(header, 0, 4, Charsets.US_ASCII) != "RIFF" ||
                    String(header, 8, 4, Charsets.US_ASCII) != "WAVE"
                ) return null
                var sampleRate = 0
                var channels = 0
                var bits = 0
                var audioFormat = 0
                var pos = 12L
                val chunkHdr = ByteArray(8)
                while (pos + 8L <= wavFile.length()) {
                    if (input.read(chunkHdr) != 8) return null
                    val id = String(chunkHdr, 0, 4, Charsets.US_ASCII)
                    val sz = ByteBuffer.wrap(chunkHdr, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
                    pos += 8L
                    when (id) {
                        "fmt " -> {
                            val fmt = ByteArray(sz.toInt().coerceAtLeast(16))
                            if (input.read(fmt, 0, sz.toInt()) != sz.toInt()) return null
                            val bb = ByteBuffer.wrap(fmt).order(ByteOrder.LITTLE_ENDIAN)
                            audioFormat = bb.getShort(0).toInt() and 0xFFFF
                            channels = bb.getShort(2).toInt() and 0xFFFF
                            sampleRate = bb.getInt(4)
                            bits = bb.getShort(14).toInt() and 0xFFFF
                            pos += sz
                        }
                        "data" -> {
                            if (audioFormat != 1 || bits != 16 || sampleRate <= 0 || channels !in 1..2) return null
                            val avail = (wavFile.length() - pos).coerceAtLeast(0L)
                            return WavHeader(sampleRate, channels, pos, minOf(sz, avail))
                        }
                        else -> {
                            var remaining = sz
                            while (remaining > 0) {
                                val skipped = input.skip(remaining)
                                if (skipped <= 0) return null
                                remaining -= skipped
                            }
                            pos += sz
                        }
                    }
                }
                null
            }
        }.getOrNull()
    }

    /**
     * Remuxes [videoOnlyMp4] + [wavFile] into [outputMp4]. Returns true on verified success.
     */
    fun muxH264WithWavToAac(
        videoOnlyMp4: File,
        wavFile: File,
        outputMp4: File,
        maxDurationUs: Long,
        isCancelled: () -> Boolean = { false },
    ): Boolean {
        val wav = parsePcm16Wav(wavFile) ?: return false
        if (!videoOnlyMp4.isFile || videoOnlyMp4.length() <= 0L) return false
        outputMp4.parentFile?.mkdirs()
        if (outputMp4.exists()) outputMp4.delete()

        var extractor: MediaExtractor? = null
        var muxer: MediaMuxer? = null
        var aacCodec: MediaCodec? = null
        var muxerStarted = false
        try {
            extractor = MediaExtractor().apply { setDataSource(videoOnlyMp4.absolutePath) }
            val vTrack = (0 until extractor.trackCount).firstOrNull { i ->
                extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: return false
            val vFormat = extractor.getTrackFormat(vTrack)
            extractor.selectTrack(vTrack)

            val aacFormat = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC,
                wav.sampleRate,
                wav.channels,
            ).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, AAC_BITRATE)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
            }
            aacCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                configure(aacFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                start()
            }

            muxer = MediaMuxer(outputMp4.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val muxVideoTrack = muxer.addTrack(vFormat)
            var muxAudioTrack = -1
            val pendingAudio = ArrayList<Pair<ByteArray, MediaCodec.BufferInfo>>()
            val bytesPerFrame = wav.channels * 2
            val maxPcmBytes = if (maxDurationUs > 0L) {
                val maxFrames = (maxDurationUs * wav.sampleRate.toLong()) / 1_000_000L
                minOf(wav.dataSize, maxFrames * bytesPerFrame)
            } else {
                wav.dataSize
            }

            // 1. Encode WAV PCM16 → AAC samples first so MediaMuxer receives both tracks before start().
            val outInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var bytesRead = 0L
            var pcmFramesSent = 0L
            var lastProgress = System.currentTimeMillis()
            val pcmBuf = ByteArray(4096 * bytesPerFrame)

            FileInputStream(wavFile).use { fis ->
                var skippedTotal = 0L
                while (skippedTotal < wav.dataOffset) {
                    val s = fis.skip(wav.dataOffset - skippedTotal)
                    if (s <= 0) return false
                    skippedTotal += s
                }
                while (!outputDone) {
                    if (isCancelled()) return false
                    if (System.currentTimeMillis() - lastProgress > STALL_MS) return false
                    if (!inputDone) {
                        val inIdx = aacCodec.dequeueInputBuffer(TIMEOUT_US)
                        if (inIdx >= 0) {
                            val inBuf = aacCodec.getInputBuffer(inIdx) ?: return false
                            inBuf.clear()
                            val remaining = maxPcmBytes - bytesRead
                            if (remaining <= 0L) {
                                val ptsUs = pcmFramesSent * 1_000_000L / wav.sampleRate
                                aacCodec.queueInputBuffer(inIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                val toRead = minOf(inBuf.remaining().toLong(), pcmBuf.size.toLong(), remaining).toInt()
                                val aligned = (toRead / bytesPerFrame) * bytesPerFrame
                                val n = if (aligned > 0) fis.read(pcmBuf, 0, aligned) else -1
                                if (n <= 0) {
                                    val ptsUs = pcmFramesSent * 1_000_000L / wav.sampleRate
                                    aacCodec.queueInputBuffer(inIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inputDone = true
                                } else {
                                    val ptsUs = pcmFramesSent * 1_000_000L / wav.sampleRate
                                    inBuf.put(pcmBuf, 0, n)
                                    aacCodec.queueInputBuffer(inIdx, 0, n, ptsUs, 0)
                                    bytesRead += n
                                    pcmFramesSent += (n / bytesPerFrame)
                                    lastProgress = System.currentTimeMillis()
                                }
                            }
                        }
                    }
                    while (true) {
                        val outIdx = aacCodec.dequeueOutputBuffer(outInfo, 0)
                        when {
                            outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                if (muxAudioTrack == -1) {
                                    muxAudioTrack = muxer.addTrack(aacCodec.outputFormat)
                                }
                            }
                            outIdx >= 0 -> {
                                val buf = aacCodec.getOutputBuffer(outIdx)
                                if (buf != null && outInfo.size > 0 &&
                                    outInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
                                ) {
                                    val copy = ByteArray(outInfo.size)
                                    buf.position(outInfo.offset)
                                    buf.limit(outInfo.offset + outInfo.size)
                                    buf.get(copy)
                                    val infoCopy = MediaCodec.BufferInfo().apply {
                                        set(0, copy.size, outInfo.presentationTimeUs, outInfo.flags)
                                    }
                                    pendingAudio += copy to infoCopy
                                    lastProgress = System.currentTimeMillis()
                                }
                                aacCodec.releaseOutputBuffer(outIdx, false)
                                if (outInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                            }
                            else -> break
                        }
                    }
                }
            }
            if (muxAudioTrack == -1 || pendingAudio.isEmpty()) return false

            // 2. Start muxer and write both tracks cleanly.
            muxer.start()
            muxerStarted = true
            val vBuf = ByteBuffer.allocateDirect(512 * 1024)
            val vInfo = MediaCodec.BufferInfo()
            while (true) {
                if (isCancelled()) return false
                val sampleSize = extractor.readSampleData(vBuf, 0)
                if (sampleSize < 0) break
                vInfo.set(0, sampleSize, extractor.sampleTime, extractor.muxerFlags())
                muxer.writeSampleData(muxVideoTrack, vBuf, vInfo)
                if (!extractor.advance()) break
            }
            for ((bytes, info) in pendingAudio) {
                muxer.writeSampleData(muxAudioTrack, ByteBuffer.wrap(bytes), info)
            }
            muxer.stop()
            muxer.release()
            muxer = null
            muxerStarted = false
            return outputMp4.isFile && outputMp4.length() > 0L
        } catch (_: Throwable) {
            runCatching { outputMp4.delete() }
            return false
        } finally {
            runCatching { aacCodec?.stop() }
            runCatching { aacCodec?.release() }
            runCatching { if (muxerStarted) muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { extractor?.release() }
        }
    }
}
