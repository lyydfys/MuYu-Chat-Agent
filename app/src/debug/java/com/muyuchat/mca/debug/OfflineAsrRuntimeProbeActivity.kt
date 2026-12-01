package com.muyuchat.mca.debug

import android.app.Activity
import android.os.Bundle
import android.util.Log
import com.muyuchat.mca.speech.OfflineAsrDecoder
import com.muyuchat.mca.speech.OfflineAsrPlan
import com.muyuchat.mca.speech.OfflineAsrRuntime
import com.muyuchat.mca.speech.QnnSpeechRuntime
import com.muyuchat.mca.speech.SPEECH_MODELS_DIR
import com.muyuchat.mca.speech.SpeechLanguagePreference
import com.muyuchat.mca.speech.SpeechLanguageStore
import com.muyuchat.mca.speech.SpeechTierStore
import com.muyuchat.mca.speech.StreamingAsrRuntime
import com.muyuchat.mca.speech.recommendedQnnHtpArch
import java.io.File
import kotlin.concurrent.thread

/**
 * Debug-only probe: drives the **production** offline ASR entry points with a fixed audio file.
 *
 * 这条探针不复制任何识别逻辑：判定走 [OfflineAsrRuntime.planForThisPress]（与“按住说话”完全同一函数），
 * 解码走 [OfflineAsrDecoder.decode]（与 [com.muyuchat.mca.speech.OfflineVoiceSession] 完全同一函数）。
 * 它只是把“麦克风录音”换成 debug assets 里的官方示例 `asr/zh.wav`，从而在没有录音能力/无法注入
 * 语音的 adb 会话里也能拿到生产路径的真实文本。
 *
 * 音频：16 kHz / 单声道 / 16-bit PCM，与生产路径 [OfflineAsrDecoder.SAMPLE_RATE] 一致。
 *
 * 用法：
 * ```
 * adb shell am start -n com.muyuchat.mca/.debug.OfflineAsrRuntimeProbeActivity
 * adb logcat -d -s MCA-ASR-RUNTIME:I
 * ```
 *
 * SP-MULTILANG：可带 `-e language auto|zh|en|ja|ko|yue` 先通过**生产写入口** [SpeechLanguageStore] 落盘
 * 再走生产判据；不带时读当前偏好。探针还会用生产函数 [StreamingAsrRuntime.planForThisPress]
 * 打出一条 `stage=streaming-judgement`，据此可证明 `language=en` 时中文专用流式模型被排除、
 * 生产端口回落整段离线（不需要 UI 点击）。
 *
 * 无 MAIN/LAUNCHER，仅显式组件可达。
 */
class OfflineAsrRuntimeProbeActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 可选 extra：先走生产写入口落盘，再按生产判据读回。未知值由偏好层归一化成 auto。
        intent?.getStringExtra(EXTRA_LANGUAGE)?.let { raw ->
            val normalized = SpeechLanguagePreference.fromWire(raw)
            SpeechLanguageStore(this).write(normalized)
            Log.i(TAG, "stage=language-pref extra=[$raw] normalized=${normalized.wireName}")
        }
        Log.i(TAG, "start")
        thread(name = "offline-asr-runtime-probe") {
            runCatching { recognize() }.fold(
                onSuccess = { Log.i(TAG, "done") },
                onFailure = { error ->
                    Log.e(TAG, "stage=abort ${error.javaClass.simpleName}: ${error.message}")
                }
            )
            runOnUiThread { finish() }
        }
    }

    private fun recognize() {
        // 与 rememberMcaVoiceInputUiState() 构造的运行时完全相同：私有目录 + 偏好档位 + QNN 后端。
        val root = File(filesDir, SPEECH_MODELS_DIR)
        val tierStore = SpeechTierStore(this)
        val languageStore = SpeechLanguageStore(this)
        val language = languageStore.read()
        val preferredHtpArch = recommendedQnnHtpArch()
        val qnn = QnnSpeechRuntime.detect(this, preferredHtpArch)
        val runtime = OfflineAsrRuntime(
            root = root,
            tier = tierStore::read,
            qnn = qnn,
            preferredHtpArch = preferredHtpArch,
            language = languageStore::read
        )

        Log.i(TAG, "stage=runtime root=${root.absolutePath} tier=${tierStore.read()} " +
            "language=${language.wireName} hasUsableModel=${runtime.hasUsableModel()}")
        Log.i(TAG, "stage=qnn ${qnn?.describe() ?: "none (no libQnnHtp/libQnnSystem under nativeLibraryDir)"}")
        Log.i(TAG, "stage=qnn recommendedHtpArch=$preferredHtpArch (排序推荐，不是放行条件)")

        // 与生产端口完全相同的第一步判定：语言不匹配的流式模型必须在这里被排除。
        val streamingRuntime = StreamingAsrRuntime(root, language = languageStore::read)
        val streamingPlan = runCatching { streamingRuntime.planForThisPress() }.getOrNull()
        Log.i(TAG, "stage=streaming-judgement language=${language.wireName} " +
            "plan=${streamingPlan?.entryId ?: "NONE"} " +
            "reason=${if (streamingPlan == null) "absent_incomplete_or_language_excluded" else "ready"}")

        val plan = runtime.planForThisPress()
        if (plan == null) {
            // 生产语义：判定为空就不识别，端口会原样回落系统识别。这里明确打出来，便于区分
            // “模型没装/没装全/语言不匹配”与“识别本身失败”。
            Log.i(TAG, "stage=plan NONE (no supported installed model for language=${language.wireName}; " +
                "production would fall back to " +
                "${if (streamingPlan != null) "streaming" else "system"})")
            return
        }
        Log.i(TAG, "stage=path offline entry=${plan.entryId} language=${language.wireName} " +
            "streaming=${streamingPlan?.entryId ?: "NONE"} (production order: streaming > offline > system)")
        when (plan) {
            is OfflineAsrPlan.SenseVoice -> Log.i(
                TAG,
                "stage=plan OK entry=sensevoice model=${plan.modelPath} tokens=${plan.tokensPath} " +
                    "lang=${plan.language} itn=${plan.useInverseTextNormalization} threads=${plan.threads}"
            )
            is OfflineAsrPlan.Qwen3Asr -> Log.i(
                TAG,
                "stage=plan OK entry=qwen3 conv=${plan.convFrontendPath} encoder=${plan.encoderPath} " +
                    "decoder=${plan.decoderPath} tokenizer=${plan.tokenizerDir} threads=${plan.threads} " +
                    // 如实标注：官方配置与 native 都没有 language 字段，偏好不会传给它。
                    "languageHint=none(auto-detect, preference=${language.wireName})"
            )
            is OfflineAsrPlan.QnnZipformerCtc -> Log.i(
                TAG,
                "stage=plan OK entry=qnn id=${plan.entryId} context=${plan.contextBinaryPath} " +
                    "backend=${plan.backendLibPath} system=${plan.systemLibPath} " +
                    "tokens=${plan.tokensPath} htpPerfMode=${plan.htpPerfMode} threads=${plan.threads}"
            )
        }

        val samples = assets.open(WAVE_ASSET).use { readWaveSamples(it.readBytes()) }
        val waveMs = samples.size * 1000L / OfflineAsrDecoder.SAMPLE_RATE
        Log.i(TAG, "stage=wave asset=$WAVE_ASSET samples=${samples.size} wave_ms=$waveMs")

        val startedAt = System.nanoTime()
        val text = OfflineAsrDecoder.decode(plan, samples)
        val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000
        Log.i(TAG, "stage=decode OK ms=$elapsedMs chars=${text.length} text=$text")
        if (waveMs > 0) {
            Log.i(TAG, "stage=rtf=${"%.3f".format(elapsedMs.toDouble() / waveMs.toDouble())} (decode_ms=$elapsedMs / wave_ms=$waveMs)")
        }

        // 诊断：同一段音频、同一生产解码函数，只把 ITN 关掉再解一次。
        // 两次文本相同 ⇒ ITN 开关在当前运行时没有实际作用（报告里要如实写，不据此改生产代码）；
        // 两次不同 ⇒ ITN 生效，生产文本就是模型给出的 ITN 结果。
        if (plan is OfflineAsrPlan.SenseVoice) {
            val withoutItn = text
            val itnStart = System.nanoTime()
            val textWithoutItn = OfflineAsrDecoder.decode(
                plan.copy(useInverseTextNormalization = false),
                samples
            )
            Log.i(
                TAG,
                "stage=itn-diagnostic itn=true -> [$withoutItn] / itn=false -> [$textWithoutItn] " +
                    "same=${withoutItn == textWithoutItn} ms=${(System.nanoTime() - itnStart) / 1_000_000}"
            )
        } else {
            Log.i(TAG, "stage=itn-diagnostic skipped: entry=${plan.entryId} 没有 ITN 开关")
        }
    }

    /**
     * 16-bit PCM 单声道 wav → 归一化浮点样本（[OfflineAsrDecoder] 期望的输入）。
     *
     * 自己解 RIFF，不借 sherpa 示例包里的 WaveReader（那个类不在 AAR 的 classes.jar 里）。
     * 只支持本探针的固定资产：mono / 16-bit；遇到别的格式直接报错而不是猜。
     */
    private fun readWaveSamples(bytes: ByteArray): FloatArray {
        require(bytes.size > 44) { "wav too small" }
        val channels = (bytes[22].toInt() and 0xFF) or ((bytes[23].toInt() and 0xFF) shl 8)
        require(channels == 1) { "only mono is supported, got channels=$channels" }
        val bitsPerSample = (bytes[34].toInt() and 0xFF) or ((bytes[35].toInt() and 0xFF) shl 8)
        require(bitsPerSample == 16) { "only 16-bit PCM is supported, got bits=$bitsPerSample" }

        // 找 `data` 块而不是假设它紧跟 44 字节头：真实 wav 常带 LIST/fact 等附加块。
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
        const val TAG = "MCA-ASR-RUNTIME"
        const val WAVE_ASSET = "asr/zh.wav"

        /** `-e language auto|zh|en|ja|ko|yue`：先通过生产偏好写入口落盘，再按生产判据识别。 */
        const val EXTRA_LANGUAGE = "language"
    }
}
