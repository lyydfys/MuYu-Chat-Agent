package com.muyuchat.mca.speech

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log

/**
 * 「按住说话」两条会话（整段识别 / 流式识别）共用的录音平台配置。
 *
 * 只做一件事：把 16 kHz / 单声道 / 16-bit PCM 的 [AudioRecord] 建出来，并在读到的短样本
 * 转成归一化浮点。识别策略、线程归属与回调顺序仍由各自会话决定 —— 这段配置如果各写一份，
 * 迟早会出现“流式那路用了不同 buffer 大小/音源”这种只在真机上才发现的偏差。
 *
 * 权限在端口 `start()` 里检查并请求，走到这里一定已经授予；[SuppressLint] 只为让静态检查
 * 知道这一点（与整段会话原来的写法一致，行为不变）。
 */
internal object VoiceCapture {

    /** sherpa 的 SenseVoice 与流式 zipformer 都按 16 kHz 建模。 */
    const val SAMPLE_RATE: Int = OfflineAsrDecoder.SAMPLE_RATE

    /** 200 ms 一块：够短，松手后不会明显多录；流式会话也按这个粒度 accept/decode。 */
    const val CHUNK_SAMPLES: Int = 3_200

    private const val TAG = "MCA-VoiceCapture"
    private const val FALLBACK_BUFFER_BYTES = 16_384

    @SuppressLint("MissingPermission")
    fun createRecorder(): AudioRecord? {
        val minBufferBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val bufferBytes = if (minBufferBytes > 0) {
            maxOf(minBufferBytes * 2, CHUNK_SAMPLES * 2 * 2)
        } else {
            FALLBACK_BUFFER_BYTES
        }
        val created = try {
            AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .build()
                )
                .setBufferSizeInBytes(bufferBytes)
                .build()
        } catch (error: Exception) {
            Log.e(TAG, "AudioRecord build failed: ${error.javaClass.simpleName}: ${error.message}")
            return null
        }
        if (created.state != AudioRecord.STATE_INITIALIZED) {
            Log.e(TAG, "AudioRecord not initialized")
            runCatching { created.release() }
            return null
        }
        return created
    }

    /** 16-bit PCM → [-1, 1]；范围和符号都保留，不做 AGC 或归一化。 */
    fun toSamples(chunk: ShortArray, count: Int): FloatArray =
        FloatArray(count) { index -> chunk[index] / 32768.0f }
}
