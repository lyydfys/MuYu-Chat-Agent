package com.muyuchat.mca.debug

import android.app.Activity
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Bundle
import android.util.Log
import com.muyuchat.mca.speech.OfflineAsrPlan
import com.muyuchat.mca.speech.OfflineAsrRuntime
import com.muyuchat.mca.speech.OfflineVoiceSession
import com.muyuchat.mca.speech.QnnSpeechRuntime
import com.muyuchat.mca.speech.SPEECH_MODELS_DIR
import com.muyuchat.mca.speech.SpeechTierStore
import com.muyuchat.mca.speech.recommendedQnnHtpArch
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Debug-only probe: the **real microphone path** end to end.
 *
 * 录音与识别都交给生产类 [OfflineVoiceSession]（AudioRecord → [com.muyuchat.mca.speech.OfflineAsrDecoder]），
 * 判定同样走 [OfflineAsrRuntime.planForThisPress]。为了让 adb 会话里有一条确定的声源，
 * 探针先把 debug assets 的 `asr/zh.wav` 用扬声器放出来，再录回麦克风——这不是投放音频到麦克风
 * （普通 adb 做不到），而是经过真实声学回环，因此识别结果依赖设备音量与腔体。做不到可听清时
 * 日志会给出失败项，绝不伪造结果。
 *
 * 用法：
 * ```
 * adb shell am start -n com.muyuchat.mca/.debug.OfflineMicProbeActivity
 * adb logcat -d -s MCA-MIC-PROBE:I
 * ```
 */
class OfflineMicProbeActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Log.i(TAG, "start")
        thread(name = "offline-mic-probe") {
            runCatching { recordAndRecognize() }.fold(
                onSuccess = { Log.i(TAG, "done") },
                onFailure = { error ->
                    Log.e(TAG, "stage=abort ${error.javaClass.simpleName}: ${error.message}")
                }
            )
            runOnUiThread { finish() }
        }
    }

    private fun recordAndRecognize() {
        val root = File(filesDir, SPEECH_MODELS_DIR)
        val runtime = OfflineAsrRuntime(
            root = root,
            tier = SpeechTierStore(this)::read,
            qnn = QnnSpeechRuntime.detect(this, recommendedQnnHtpArch()),
            preferredHtpArch = recommendedQnnHtpArch(),
            // 与生产端口同一个偏好键；en 时中文专用模型会被排除。
            language = com.muyuchat.mca.speech.SpeechLanguageStore(this)::read
        )
        val plan = runtime.planForThisPress()
        if (plan == null) {
            Log.i(TAG, "stage=plan NONE (production port would fall back to system ASR); mic path NOT_RUN")
            return
        }
        val planSummary = when (plan) {
            is OfflineAsrPlan.SenseVoice -> "entry=sensevoice model=${plan.modelPath}"
            is OfflineAsrPlan.Qwen3Asr -> "entry=qwen3 encoder=${plan.encoderPath} tokenizer=${plan.tokenizerDir}"
            is OfflineAsrPlan.QnnZipformerCtc ->
                "entry=qnn id=${plan.entryId} context=${plan.contextBinaryPath} backend=${plan.backendLibPath}"
        }
        Log.i(TAG, "stage=plan OK $planSummary")

        val playable = assets.open(WAVE_ASSET).use { readWaveSamples(it.readBytes()) }
            .copyOf(minOf(PLAY_SAMPLES, SAMPLE_RATE * 3))
        Log.i(TAG, "stage=source asset=$WAVE_ASSET play_samples=${playable.size}")

        val finished = CountDownLatch(1)
        var transcript: String? = null
        var notice: String? = null
        val session = OfflineVoiceSession(
            plan = plan,
            onTranscript = { text ->
                transcript = text
                Log.i(TAG, "stage=transcript chars=${text.length} text=$text")
            },
            onFailure = { failure ->
                notice = failure.toString()
                Log.i(TAG, "stage=failure notice=$failure")
            },
            onFinished = {
                Log.i(TAG, "stage=finished")
                finished.countDown()
            }
        )

        val playback = thread(name = "offline-mic-probe-playback") { playThroughSpeaker(playable) }
        // 给扬声器一点起振时间再开麦克风，避免把播放起始的“咔哒”录进去。
        Thread.sleep(300)
        session.start()
        val recordStartedAt = System.nanoTime()
        Thread.sleep(3_200L)
        session.requestStop()
        Log.i(
            TAG,
            "stage=stop requested after_ms=${(System.nanoTime() - recordStartedAt) / 1_000_000}"
        )

        val completed = finished.await(45, TimeUnit.SECONDS)
        playback.join(5_000)
        Log.i(
            TAG,
            "stage=session completed=$completed transcript=${transcript ?: "<none>"} " +
                "failure=${notice ?: "<none>"}"
        )
        if (!completed) Log.e(TAG, "stage=timeout session did not finish in 45 s")
    }

    /**
     * 用扬声器播放 16-bit 单声道 PCM。
     *
     * 先把媒体音量推到最大：探针需要真实可听的声源，静音设备上回环必然失败，
     * 那会把“麦克风路径坏了”和“设备静音”混成同一个结果。没有 MODIFY_AUDIO_SETTINGS
     * 权限时这是普通权限调用，失败只记日志，不中断。
     */
    private fun playThroughSpeaker(samples: FloatArray) {
        val audioManager = getSystemService(AudioManager::class.java)
        runCatching {
            audioManager?.setStreamVolume(
                AudioManager.STREAM_MUSIC,
                audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
                0
            )
        }.onFailure { Log.w(TAG, "setStreamVolume failed: ${it.javaClass.simpleName}: ${it.message}") }
        Log.i(TAG, "stage=volume max=${audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)} current=${audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC)}")

        val shorts = ShortArray(samples.size) { index ->
            val scaled = (samples[index] * PLAYBACK_GAIN).coerceIn(-1.0f, 1.0f)
            (scaled * 32767.0f).toInt().toShort()
        }
        val minBuffer = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuffer * 2, 4096))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.getOrElse { error ->
            Log.e(TAG, "stage=playback unavailable: ${error.javaClass.simpleName}: ${error.message}")
            return
        }
        try {
            track.play()
            val startedAt = System.nanoTime()
            val written = track.write(shorts, 0, shorts.size)
            Log.i(
                TAG,
                "stage=playback written=$written samples ms=${(System.nanoTime() - startedAt) / 1_000_000}"
            )
            // 等缓冲区放完，否则 release() 会截断最后一个音节。
            Thread.sleep(400)
        } finally {
            runCatching { track.stop() }
            runCatching { track.release() }
        }
    }

    /** 16-bit PCM 单声道 wav → 归一化浮点样本（只支持资产里的固定格式）。 */
    private fun readWaveSamples(bytes: ByteArray): FloatArray {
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

    private companion object {
        const val TAG = "MCA-MIC-PROBE"
        const val WAVE_ASSET = "asr/zh.wav"
        const val SAMPLE_RATE = 16_000
        const val PLAY_SAMPLES = SAMPLE_RATE * 3
        const val PLAYBACK_GAIN = 2.5f
    }
}
