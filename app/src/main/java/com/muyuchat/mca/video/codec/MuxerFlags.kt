package com.muyuchat.mca.video.codec

import android.media.MediaCodec
import android.media.MediaExtractor

/** Extractor flags overlap codec flags numerically but have different meanings. */
internal fun MediaExtractor.muxerFlags(): Int {
    val flags = sampleFlags
    require(flags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED == 0) { "Cannot remux encrypted samples" }
    val key = if (flags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
    val partial = if (flags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME != 0) MediaCodec.BUFFER_FLAG_PARTIAL_FRAME else 0
    return key or partial
}
