package com.muyuchat.mca.debug

import android.app.Activity
import android.os.Bundle
import android.speech.SpeechRecognizer
import android.util.Log
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineStream
import com.muyuchat.mca.speech.QnnSpeechRuntime
import com.muyuchat.mca.speech.OfflineAsrRuntime
import com.muyuchat.mca.speech.SPEECH_MODELS_DIR
import com.muyuchat.mca.speech.SpeechTierStore
import com.muyuchat.mca.speech.StreamingAsrRecognizer
import com.muyuchat.mca.speech.StreamingAsrRuntime
import com.muyuchat.core.modelstore.SpeechModelStorage
import com.muyuchat.mca.speech.StreamingAsrDecision
import com.muyuchat.mca.speech.StreamingAsrLaunchPlan
import com.muyuchat.mca.speech.StreamingAsrSelection
import com.muyuchat.mca.speech.SpeechLanguageStore
import com.muyuchat.mca.speech.StreamingPartialGate
import com.muyuchat.mca.speech.recommendedQnnHtpArch
import com.muyuchat.core.modelstore.SpeechModelCatalog
import java.io.File
import kotlin.concurrent.thread

/**
 * Debug-only probe: drives the **production** streaming ASR entry points with a fixed audio file.
 *
 * 判定走 [StreamingAsrRuntime.planForThisPress]（与“按住说话”同一函数），recognizer 走
 * [StreamingAsrRecognizer.create]（与 [com.muyuchat.mca.speech.StreamingVoiceSession] 同一配置），
 * 音频按 200 ms 分块依次 `acceptWaveform` → `decode` → `getResult`，并把每块的 partial 原文打进
 * logcat——这是“流式能力真的存在”的核心证据，不依赖屏幕解锁或 UI 点击。
 *
 * 如果流式模型没装：本探针会再跑一遍 [OfflineAsrRuntime.planForThisPress] 与
 * `SpeechRecognizer.isRecognitionAvailable`，把生产端口此时会走哪条路（整段离线 / 系统识别）
 * 如实打出来，作为「未安装流式模型完全等价于现状」的真机证据。
 *
 * 用法：
 * ```
 * adb shell am start -n com.muyuchat.mca/.debug.StreamingAsrRuntimeProbeActivity
 * adb logcat -d -s MCA-ASR-STREAM:I
 * ```
 * 无 MAIN/LAUNCHER，仅显式组件可达。
 */
class StreamingAsrRuntimeProbeActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Log.i(TAG, "start")
        thread(name = "streaming-asr-runtime-probe") {
            runCatching { runProbe() }.fold(
                onSuccess = { Log.i(TAG, "done") },
                onFailure = { error ->
                    Log.e(TAG, "stage=abort ${error.javaClass.simpleName}: ${error.message}")
                }
            )
            runOnUiThread { finish() }
        }
    }

    private fun runProbe() {
        val root = File(filesDir, SPEECH_MODELS_DIR)
        // 与生产端口同一个语言偏好键：en 时中文专用流式模型必须在选择阶段被排除。
        val languageStore = com.muyuchat.mca.speech.SpeechLanguageStore(this)
        val streaming = StreamingAsrRuntime(root, language = languageStore::read)
        Log.i(
            TAG,
            "stage=runtime root=${root.absolutePath} language=${languageStore.read().wireName} " +
                "hasUsableModel=${streaming.hasUsableModel()}"
        )

        val plan = streaming.planForThisPress()
        if (plan == null) {
            logFallback(root)
            return
        }
        Log.i(
            TAG,
            "stage=plan OK entry=${plan.entryId} model=${plan.modelPath} " +
                "tokens=${plan.tokensPath} threads=${plan.threads}"
        )

        val samples = assets.open(WAVE_ASSET).use { DebugWaveReader.readSamples(it.readBytes()) }
        val waveMs = samples.size * 1000L / StreamingAsrRecognizer.SAMPLE_RATE
        Log.i(TAG, "stage=wave asset=$WAVE_ASSET samples=${samples.size} wave_ms=$waveMs")

        var recognizer: OnlineRecognizer? = null
        var stream: OnlineStream? = null
        try {
            recognizer = StreamingAsrRecognizer.create(plan)
            stream = recognizer.createStream()

            var offset = 0
            var index = 0
            var lastPartial = ""
            var partialUpdates = 0
            var maxDecodeMs = 0L
            val wallStart = System.nanoTime()

            while (offset < samples.size) {
                val end = minOf(offset + StreamingAsrRecognizer.CHUNK_SAMPLES, samples.size)
                val piece = samples.copyOfRange(offset, end)
                stream.acceptWaveform(piece, StreamingAsrRecognizer.SAMPLE_RATE)

                val decodeStart = System.nanoTime()
                StreamingAsrRecognizer.drain(recognizer, stream)
                val raw = recognizer.getResult(stream).text
                val decodeMs = (System.nanoTime() - decodeStart) / 1_000_000
                maxDecodeMs = maxOf(maxDecodeMs, decodeMs)

                val accepted = StreamingPartialGate.next(lastPartial, raw)
                if (accepted != null) {
                    partialUpdates += 1
                    lastPartial = accepted
                }
                Log.i(
                    TAG,
                    "stage=partial chunk=$index audio_ms=${end * 1000L / StreamingAsrRecognizer.SAMPLE_RATE} " +
                        "decode_ms=$decodeMs changed=${accepted != null} " +
                        "text=[${accepted ?: raw}]"
                )
                offset = end
                index += 1
            }

            stream.inputFinished()
            StreamingAsrRecognizer.drain(recognizer, stream)
            val finalText = recognizer.getResult(stream).text.trim().ifBlank { lastPartial }
            val wallMs = (System.nanoTime() - wallStart) / 1_000_000
            Log.i(TAG, "stage=final chars=${finalText.length} text=[$finalText]")
            Log.i(
                TAG,
                "stage=summary chunks=$index partialUpdates=$partialUpdates " +
                    "wave_ms=$waveMs wall_ms=$wallMs max_decode_chunk_ms=$maxDecodeMs " +
                    "rtf=${"%.3f".format(wallMs.toDouble() / waveMs.toDouble())}"
            )
        } finally {
            runCatching { stream?.release() }
            runCatching { recognizer?.release() }
        }
    }

    /**
     * 流式模型没装时，把生产端口此刻会走的路打出来：
     * 整段离线可启动就用它（与加流式之前完全一致），否则回落系统识别。
     */
    private fun logFallback(root: File) {
        val tierStore = SpeechTierStore(this)
        val languageStore = com.muyuchat.mca.speech.SpeechLanguageStore(this)
        val preferredHtpArch = recommendedQnnHtpArch()
        val qnn = QnnSpeechRuntime.detect(this, preferredHtpArch)
        val offline = OfflineAsrRuntime(
            root = root,
            tier = tierStore::read,
            qnn = qnn,
            preferredHtpArch = preferredHtpArch,
            language = languageStore::read
        )
        val offlinePlan = runCatching { offline.planForThisPress() }.getOrNull()
        val platformAvailable = SpeechRecognizer.isRecognitionAvailable(this)
        // 不要写死“absent or incomplete”：流式没选中可能是**语言不匹配**（例如 en 时中文专用模型被排除），
        // 也可能是真的没装。混淆这两者会让人误判“模型丢了”，所以这里取生产判据的真实原因。
        val streamingReason = runCatching {
            val language = languageStore.read()
            val decision = StreamingAsrSelection.decide(
                language = language,
                isInstalled = { entry -> SpeechModelStorage.isEntryComplete(root, entry) },
                isUsable = { entry -> StreamingAsrLaunchPlan.planFor(entry, root, language) != null }
            )
            when (decision) {
                is StreamingAsrDecision.Selected -> "selected(${decision.entry.id})"
                is StreamingAsrDecision.Fallback -> decision.reason.name
            }
        }.getOrElse { "probe-error(${it.javaClass.simpleName})" }
        Log.i(
            TAG,
            "stage=plan NONE entry=${SpeechModelCatalog.STREAMING_ZIPFORMER_CTC_ID} " +
                "reason=$streamingReason language=${languageStore.read().wireName}"
        )
        Log.i(
            TAG,
            "stage=fallback tier=${tierStore.read()} offlinePlan=${offlinePlan?.entryId ?: "none"} " +
                "platformAvailable=$platformAvailable"
        )
        val path = when {
            offlinePlan != null -> "offline(entry=${offlinePlan.entryId})"
            platformAvailable -> "platform"
            else -> "unavailable"
        }
        Log.i(TAG, "stage=fallback-proof productionPortPath=$path")
    }

    private companion object {
        const val TAG = "MCA-ASR-STREAM"
        const val WAVE_ASSET = "asr/zh.wav"
    }
}
