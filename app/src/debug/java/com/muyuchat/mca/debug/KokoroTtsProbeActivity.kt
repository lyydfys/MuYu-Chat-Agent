package com.muyuchat.mca.debug

import android.app.Activity
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Bundle
import android.util.Log
import com.k2fsa.sherpa.onnx.GeneratedAudio
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.muyuchat.core.modelstore.SpeechModelCatalog
import com.muyuchat.core.modelstore.SpeechModelStorage
import java.io.File
import kotlin.concurrent.thread

/**
 * Debug-only probe: load the **Kokoro multi-lang v1.1** TTS model with sherpa-onnx, synthesize
 * Chinese text into a real wav file (via [GeneratedAudio.save]), then play it through AudioTrack.
 *
 * 这个探针是 Kokoro 接线的第一步证据：模型确实能加载、确实能出音频、文件确实在盘上。
 * 它不做生产接线（`ChatTtsSpeaker` 仍只用系统 TTS，未装 Kokoro 时行为不变）。
 *
 * 模型注入（MIUI 上 `/Android/data` 与 adb 视图不一致，只能走 run-as）：
 * ```
 * adb push build/kokoro/kokoro-multi-lang-v1_1 /data/local/tmp/
 * adb shell "run-as com.muyuchat.mca sh -c 'mkdir -p files/speech-models && cp -r /data/local/tmp/kokoro-multi-lang-v1_1 files/speech-models/'"
 * ```
 *
 * 用法：
 * ```
 * adb shell am start -n com.muyuchat.mca/.debug.KokoroTtsProbeActivity \
 *   --es text "你好，世界" --es lang zh
 * adb logcat -d -s MCA-KOKORO:I
 * ```
 */
class KokoroTtsProbeActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Log.i(TAG, "start")
        thread(name = "kokoro-tts-probe") {
            runCatching { synthesize() }.fold(
                onSuccess = { Log.i(TAG, "done") },
                onFailure = { error ->
                    Log.e(TAG, "stage=abort ${error.javaClass.simpleName}: ${error.message}")
                }
            )
            runOnUiThread { finish() }
        }
    }

    private fun synthesize() {
        val root = File(filesDir, "speech-models")
        val modelDir = SpeechModelStorage.modelDir(root, SpeechModelCatalog.kokoroTts)
        val required = SpeechModelStorage.requiredFilesFor(SpeechModelCatalog.kokoroTts)
        Log.i(TAG, "stage=dir path=${modelDir.absolutePath}")
        for (name in required) {
            val file = File(modelDir, name)
            Log.i(TAG, "stage=file name=$name exists=${file.isFile} bytes=${file.length()}")
        }
        if (!SpeechModelStorage.isInstalled(root, SpeechModelCatalog.kokoroTts, required)) {
            // 生产语义：没装 Kokoro 就继续用系统 TTS。这里明确区分“没模型”和“模型坏”。
            Log.i(TAG, "stage=not-installed (production would use system TTS); synthesis NOT_RUN")
            return
        }

        val text = intent.getStringExtra("text")?.takeIf { it.isNotBlank() } ?: DEFAULT_TEXT
        Log.i(TAG, "stage=text chars=${text.length} text=$text (语言由 lexicon 决定，v2.0.3 忽略 lang/data-dir)")

        val kokoro = OfflineTtsKokoroModelConfig(
            model = File(modelDir, "model.onnx").absolutePath,
            voices = File(modelDir, "voices.bin").absolutePath,
            tokens = File(modelDir, "tokens.txt").absolutePath,
            // 不传 dataDir / lang：sherpa-onnx v2.0.3 已忽略这两个参数（见验证文档 §14），
            // 语言由 lexicon（中/英）决定。继续传只会让日志出现弃用警告。
            // 中文分词与注音：multi-lang 包自带 jieba 词典与中英 lexicon；不传 dict/lexicon，
            // 纯中文会退化或直接读取失败。
            dictDir = File(modelDir, "dict").absolutePath,
            lexicon = listOf("lexicon-us-en.txt", "lexicon-zh.txt")
                .map { File(modelDir, it).absolutePath }
                .joinToString(",")
        )
        val config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                kokoro = kokoro,
                numThreads = 2,
                debug = true,
                provider = "cpu"
            )
        )

        val loadStartedAt = System.nanoTime()
        // 关键：**不传 AssetManager**，与 ASR 相同——传 assets 会把文件路径当资产打开。
        val tts = OfflineTts(assetManager = null, config = config)
        val loadMs = (System.nanoTime() - loadStartedAt) / 1_000_000
        Log.i(
            TAG,
            "stage=load OK ms=$loadMs sampleRate=${tts.sampleRate()} speakers=${tts.numSpeakers()} lang=${tts.lang()}"
        )

        try {
            val startedAt = System.nanoTime()
            val audio: GeneratedAudio = tts.generate(text, SPEAKER_ID, 1.0f)
            val synthMs = (System.nanoTime() - startedAt) / 1_000_000
            val durationMs = audio.samples.size * 1000L / audio.sampleRate
            Log.i(
                TAG,
                "stage=synth OK ms=$synthMs samples=${audio.samples.size} " +
                    "sample_rate=${audio.sampleRate} audio_ms=$durationMs rtf=" +
                    "%.3f".format(synthMs.toDouble() / durationMs.toDouble())
            )

            val out = File(filesDir, OUT_NAME)
            val saved = audio.save(out.absolutePath)
            Log.i(
                TAG,
                "stage=file path=${out.absolutePath} saved=$saved bytes=${if (out.isFile) out.length() else -1}"
            )
            if (!saved || !out.isFile || out.length() <= 0) {
                Log.e(TAG, "stage=file FAILED wav was not written")
                return
            }
            play(audio)
        } finally {
            runCatching { tts.release() }
        }
    }

    /** 把合成结果通过扬声器放出来；探针没法“听”，只证明 AudioTrack 走通且写满了样本。 */
    private fun play(audio: GeneratedAudio) {
        val shorts = ShortArray(audio.samples.size) { index ->
            (audio.samples[index].coerceIn(-1.0f, 1.0f) * 32767.0f).toInt().toShort()
        }
        val minBuffer = AudioTrack.getMinBufferSize(
            audio.sampleRate,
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
                        .setSampleRate(audio.sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuffer * 2, 4096))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.getOrElse { error ->
            Log.e(TAG, "stage=playback unavailable ${error.javaClass.simpleName}: ${error.message}")
            return
        }
        try {
            track.play()
            val startedAt = System.nanoTime()
            val written = track.write(shorts, 0, shorts.size)
            Log.i(
                TAG,
                "stage=playback written=$written/${shorts.size} samples " +
                    "ms=${(System.nanoTime() - startedAt) / 1_000_000} state=${track.state}"
            )
            Thread.sleep(600)
        } finally {
            runCatching { track.stop() }
            runCatching { track.release() }
        }
    }

    private companion object {
        const val TAG = "MCA-KOKORO"
        const val DEFAULT_TEXT = "你好，世界。这是 MCA 的离线语音合成测试。"
        const val OUT_NAME = "kokoro-tts-probe.wav"
        const val SPEAKER_ID = 0
    }
}
