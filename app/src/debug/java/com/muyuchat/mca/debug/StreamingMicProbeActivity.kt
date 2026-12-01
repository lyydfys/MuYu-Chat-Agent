package com.muyuchat.mca.debug

import android.app.Activity
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Bundle
import android.util.Log
import com.muyuchat.mca.speech.SPEECH_MODELS_DIR
import com.muyuchat.mca.speech.StreamingAsrRuntime
import com.muyuchat.mca.speech.StreamingVoiceSession
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Debug-only probe: the **real microphone path** of the streaming session, end to end.
 *
 * 录音 → 200 ms 分块 → `acceptWaveform` → partial → 松手收尾全部交给生产类
 * [StreamingVoiceSession]，判定走 [StreamingAsrRuntime.planForThisPress]。为了让 adb 会话里有
 * 一条确定的声源，探针先把 debug assets 的 `asr/zh.wav` 用扬声器放出来，再录回麦克风——
 * 经过真实声学回环，因此结果依赖设备音量与腔体。做不到可听清时日志会给出失败项，绝不伪造。
 *
 * 这是“真实麦克风 + 生产流式会话”的证据；它不依赖屏幕解锁或 UI 点击，但不能替代
 * “真机解锁后按住说话”的交互验收（后者在设备锁屏时记为 NOT_RUN）。
 *
 * 用法：
 * ```
 * adb shell am start -n com.muyuchat.mca/.debug.StreamingMicProbeActivity
 * adb logcat -d -s MCA-STREAM-MIC-PROBE:I
 * ```
 */
class StreamingMicProbeActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Log.i(TAG, "start")
        thread(name = "streaming-mic-probe") {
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
        // 与生产端口同一个语言偏好键：en 时中文专用流式模型不参与判定。
        val languageStore = com.muyuchat.mca.speech.SpeechLanguageStore(this)
        val runtime = StreamingAsrRuntime(root, language = languageStore::read)
        val plan = runtime.planForThisPress()
        Log.i(TAG, "stage=language ${languageStore.read().wireName}")
        if (plan == null) {
            Log.i(TAG, "stage=plan NONE (production port would keep offline/system path); mic path NOT_RUN")
            return
        }
        Log.i(TAG, "stage=plan OK entry=${plan.entryId} model=${plan.modelPath} threads=${plan.threads}")

        val playable = assets.open(WAVE_ASSET).use { DebugWaveReader.readSamples(it.readBytes()) }
            .copyOf(minOf(PLAY_SAMPLES, SAMPLE_RATE * 3))
        Log.i(TAG, "stage=source asset=$WAVE_ASSET play_samples=${playable.size}")

        val finished = CountDownLatch(1)
        var transcript: String? = null
        var notice: String? = null
        var lastPartial = ""
        var partialCount = 0
        val session = StreamingVoiceSession(
            plan = plan,
            onPartial = { text ->
                lastPartial = text
                partialCount += 1
                Log.i(TAG, "stage=partial n=$partialCount text=[$text]")
            },
            onTranscript = { text ->
                transcript = text
                Log.i(TAG, "stage=transcript chars=${text.length} text=[$text]")
            },
            onFailure = { failure ->
                notice = failure.toString()
                Log.i(TAG, "stage=failure notice=$failure")
            },
            onFinished = {
                Log.i(TAG, "stage=finished partialCount=$partialCount lastPartial=[$lastPartial]")
                finished.countDown()
            }
        )

        val playback = thread(name = "streaming-mic-probe-playback") { playThroughSpeaker(playable) }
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
                "failure=${notice ?: "<none>"} partials=$partialCount"
        )
        if (!completed) Log.e(TAG, "stage=timeout session did not finish in 45 s")
    }

    /**
     * 用扬声器播放 16-bit 单声道 PCM。
     *
     * 先把媒体音量推到最大：探针需要真实可听的声源，静音设备上回环必然失败，
     * 那会把“麦克风/识别坏了”和“设备静音”混成同一个结果。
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
        Log.i(
            TAG,
            "stage=volume max=${audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)} " +
                "current=${audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC)}"
        )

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
            Thread.sleep(400)
        } finally {
            runCatching { track.stop() }
            runCatching { track.release() }
        }
    }

    private companion object {
        const val TAG = "MCA-STREAM-MIC-PROBE"
        const val WAVE_ASSET = "asr/zh.wav"
        const val SAMPLE_RATE = 16_000
        const val PLAY_SAMPLES = SAMPLE_RATE * 3
        const val PLAYBACK_GAIN = 2.5f
    }
}
