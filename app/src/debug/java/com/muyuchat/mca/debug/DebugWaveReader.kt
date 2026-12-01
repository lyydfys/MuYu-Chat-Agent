package com.muyuchat.mca.debug

/**
 * Debug-only 16-bit PCM mono WAV reader for the speech probes.
 *
 * 只服务固定资产 `asr/zh.wav`（16 kHz / mono / 16-bit）：自己解 RIFF 找 `data` 块，
 * 不借 sherpa 示例里的 WaveReader（那个类不在 AAR 的 classes.jar 里）。
 * 遇到别的格式直接报错而不是猜。
 */
internal object DebugWaveReader {

    fun readSamples(bytes: ByteArray): FloatArray {
        require(bytes.size > 44) { "wav too small" }
        val channels = (bytes[22].toInt() and 0xFF) or ((bytes[23].toInt() and 0xFF) shl 8)
        require(channels == 1) { "only mono is supported, got channels=$channels" }
        val bitsPerSample = (bytes[34].toInt() and 0xFF) or ((bytes[35].toInt() and 0xFF) shl 8)
        require(bitsPerSample == 16) { "only 16-bit PCM is supported, got bits=$bitsPerSample" }

        var offset = 12
        while (offset + 8 <= bytes.size) {
            val id = String(bytes, offset, 4, Charsets.US_ASCII)
            val size = (bytes[offset + 4].toInt() and 0xFF) or
                ((bytes[offset + 5].toInt() and 0xFF) shl 8) or
                ((bytes[offset + 6].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 7].toInt() and 0xFF) shl 24)
            if (id == "data") {
                val start = offset + 8
                val end = minOf(bytes.size, start + size)
                val count = (end - start) / 2
                return FloatArray(count) { index ->
                    val lo = bytes[start + index * 2].toInt() and 0xFF
                    val hi = bytes[start + index * 2 + 1].toInt()
                    ((hi shl 8) or lo) / 32768.0f
                }
            }
            offset += 8 + size + (size and 1)
        }
        error("no data chunk found")
    }
}
