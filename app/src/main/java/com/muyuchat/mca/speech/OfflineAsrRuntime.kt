package com.muyuchat.mca.speech

import com.k2fsa.sherpa.onnx.OfflineQwen3AsrModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.OfflineZipformerCtcModelConfig
import com.k2fsa.sherpa.onnx.QnnConfig
import com.muyuchat.core.modelstore.SpeechAsrTier
import com.muyuchat.core.modelstore.SpeechModelCatalog
import com.muyuchat.core.modelstore.SpeechModelEntry
import com.muyuchat.core.modelstore.SpeechModelStorage
import com.muyuchat.core.modelstore.SpeechRuntimeTransport
import java.io.File

/**
 * 当前随包 sherpa-onnx 运行时**真正能执行**的推理通道。
 *
 * SP-QNN-3 起，`vendor/sherpa-onnx` 的 arm64 三件套已换成按
 * `SHERPA_ONNX_ENABLE_QNN=ON`（且 `SHERPA_ONNX_ENABLE_TTS=ON`、JNI 导出 139 个）自建的库，
 * 因此 [SpeechRuntimeTransport.QUALCOMM_NPU] **不再是编译期能力缺失**。但它也不是
 * “设备是某款芯片就放行”：判据只有两个真实条件——
 *
 * 1. 该条目自己的文件齐了（由 [OfflineAsrLaunchPlan] 单独再查一次）；
 * 2. [QnnSpeechRuntime.isUsable]：`libQnnHtp.so` / `libQnnSystem.so` 真的在盘上，且随包的
 *    `libsherpa-onnx-jni.so` 真的编入了 QNN 后端（字节扫描见 [SherpaQnnNativeProbe]）。
 *
 * 任一条件不满足就返回 false，按键路径如实回落系统语音；[QnnSpeechRuntime] 为 null
 * （没传后端 / 后端不可用）时 NPU 通道一律不可启动。
 */
internal object OfflineAsrRuntimeCapability {

    fun canLaunch(
        transport: SpeechRuntimeTransport,
        qnn: QnnSpeechRuntime? = null
    ): Boolean = when (transport) {
        SpeechRuntimeTransport.CPU -> true
        SpeechRuntimeTransport.QUALCOMM_NPU -> qnn != null && qnn.isUsable
    }
}

/**
 * 一次离线识别需要的参数。只有“文件真的在盘上、且本模块知道怎么配”的模型才会产出它。
 *
 * 类型按模型家族分开：SenseVoice 是“单 onnx + tokens.txt”，Qwen3-ASR 是
 * “conv_frontend/encoder/decoder 三段 onnx + tokenizer 目录”，两者的配置项不一样，
 * 用一个通用参数袋会把“哪条字段属于哪个模型”藏起来。
 *
 * 放在 `:app` 而不是 `core:modelstore`：这是运行时选择，不是清单数据；pure 部分（
 * [OfflineAsrLaunchPlan]）不碰 native，可被单测直接覆盖。
 */
internal sealed interface OfflineAsrPlan {

    /** 清单里的条目 id；用于日志与测试定位，不参与配置构造。 */
    val entryId: String

    val threads: Int

    /** 真机验证过的 SenseVoice 路径（当前唯一有端到端识别证据的配置）。 */
    data class SenseVoice(
        val modelPath: String,
        val tokensPath: String,
        /**
         * SenseVoice 交给 sherpa 的 `language` 参数，由用户的语言偏好决定
         * （[SpeechLanguage.senseVoiceLanguageCode]）：`auto` / `zh` / `en` / `ja` / `ko` / `yue`。
         *
         * 默认 `auto`：没选过语言的用户不该被硬当成中文，否则原本能识别的英文语音会退化。
         * 随包 native 的报错文案逐字列出了可用值（auto, zh, en, ja, ko, yue）。
         */
        val language: String,
        val useInverseTextNormalization: Boolean,
        override val threads: Int
    ) : OfflineAsrPlan {
        override val entryId: String = SpeechModelCatalog.SENSE_VOICE_ID
    }

    /**
     * Qwen3-ASR 的三段式配置（官方 2026-03-25 产物布局，见 [SpeechModelStorage] 的说明）。
     *
     * 2026-11-27 第 11 轮已在真机 98a37aa7 端到端跑通（三次重复文本逐字一致，
     * RTF 0.528–0.581，见 `docs/verification` §16）；配置仍按官方文档字段构造。
     *
     * **语种提示：没有入口，如实记录。** 官方 Kotlin 配置 `OfflineQwen3AsrModelConfig` 只有
     * convFrontend / encoder / decoder / tokenizer / hotwords 与解码参数；随包 arm64 native
     * 也只有 `--qwen3-asr-conv-frontend`、`-encoder`、`-decoder`、`-tokenizer`、
     * `-max-total-len`、`-max-new-tokens`、`-temperature`、`-top-p` 这组开关
     * （2026-11-28 对 `vendor/sherpa-onnx/sherpa-onnx-classes.jar` 与
     * `vendor/sherpa-onnx/arm64-v8a/libsherpa-onnx-jni.so` 逐项核对）：没有 language 字段，
     * 也没有语言学提示开关。Qwen3-ASR 自行判定语种，**用户偏好不会传给它**；设置页投影据实
     * 显示“自动判定（该模型没有语言提示入口）”，不伪造“English 已生效”。
     */
    data class Qwen3Asr(
        val convFrontendPath: String,
        val encoderPath: String,
        val decoderPath: String,
        /** 官方产物里的 tokenizer 目录；运行时把目录整体传给 sherpa，不是单个文件。 */
        val tokenizerDir: String,
        override val threads: Int
    ) : OfflineAsrPlan {
        override val entryId: String = SpeechModelCatalog.QWEN3_ASR_ID
    }

    /**
     * QNN/HTP 的 zipformer-ctc：官方预编译的 **context binary**（不是 onnx）。
     *
     * 字段与官方 `OfflineZipformerCtcModelConfig` + `QnnConfig` 一一对应：
     * `model` 留空，`qnnConfig.contextBinary` 指向 `model.bin`，`backendLib` 指向
     * `libQnnHtp.so`，`systemLib` 指向 `libQnnSystem.so`，并把 `provider` 设为 `"qnn"`。
     *
     * [entryId] 必须是条目自己的 id：同一份模型的 SM8750 / SM8850 是两个条目，
     * 用常量会把日志与测试指向错的变体。
     */
    data class QnnZipformerCtc(
        override val entryId: String,
        val contextBinaryPath: String,
        val tokensPath: String,
        val backendLibPath: String,
        val systemLibPath: String,
        val htpPerfMode: Boolean,
        override val threads: Int
    ) : OfflineAsrPlan
}

/**
 * 「这次该不该用离线引擎」的判定：**决定失败就回落系统路径，绝不猜**。
 *
 * 返回 null 的三种情况：
 * 1. `OfflineAsrSelection` 说没有可用模型（含“装了 NPU 变体但本机没有可用的 QNN 后端”，
 *    见 [OfflineAsrRuntimeCapability]）；
 * 2. 选了模型，但盘上按该条目布局检查不完整/为空（半装的模型交给 native 就是无声 abort）；
 * 3. 选了模型，但该条目需要的运行时后端/配置不在当前构建范围
 *    （QNN zipformer 需要“native 编入 QNN + 运行库齐全 + context binary 齐全”三者同时成立；
 *    任一条不满足就显式回落系统，而不是交给 native 去 `SHERPA_ONNX_EXIT(-1)`）。
 *
 * Qwen3-ASR 的配置按官方文档构造（`OfflineQwen3AsrModelConfig` + tokenizer 目录），
 * 已在第 11 轮真机跑通（见 `docs/verification` §16）；本注释不改变该配置的字段语义。
 */
internal object OfflineAsrLaunchPlan {

    /** SenseVoice 的模型与词表文件名，与 [SpeechModelStorage] 的布局必须一致（单测守着）。 */
    const val MODEL_FILE: String = SpeechModelStorage.SENSE_VOICE_MODEL_FILE
    const val TOKENS_FILE: String = SpeechModelStorage.SENSE_VOICE_TOKENS_FILE

    /** 与 SenseVoice 真机验证时一致：2 线程。 */
    private const val THREADS: Int = 2

    /** `OfflineModelConfig.provider` 上 QNN 通道的取值（sherpa 官方字符串，大小写敏感）。 */
    const val QNN_PROVIDER: String = "qnn"

    fun planFor(
        decision: OfflineAsrSelection.Decision,
        root: File,
        qnn: QnnSpeechRuntime? = null,
        /**
         * 用户的语言偏好；只影响 SenseVoice 的 `language` 参数。选择阶段
         * （[OfflineAsrSelection]）已经按同一条规则把中文专用模型排除在
         * `en`/`ja`/`ko`/`yue` 偏好之外，这里再做一次“条目是否接受该语言”的兜底，
         * 避免调用方绕过选择直接构造 plan。
         */
        language: SpeechLanguage = SpeechLanguage.AUTO
    ): OfflineAsrPlan? {
        val entry = decision.entry ?: return null
        if (!language.acceptsScope(entry.languageScope)) return null
        return when {
            entry.transport == SpeechRuntimeTransport.QUALCOMM_NPU -> qnnPlan(entry, root, qnn)
            entry.id == SpeechModelCatalog.SENSE_VOICE_ID -> senseVoicePlan(entry, root, language)
            entry.id == SpeechModelCatalog.QWEN3_ASR_ID -> qwen3Plan(entry, root)
            else -> null
        }
    }

    /**
     * QNN 条目的 launch plan：**文件齐全 + 后端可用**才产出，二者缺一返回 null。
     *
     * 这里不做机型/芯片判断，也不因为“架构可能不匹配”就预先拒绝：与条目预编译架构不一致
     * 的 context binary 仍会交给 native，由真实的 HTP prepare/execute 结果决定（失败时
     * 探针/logcat 会保留原生原文）。选择阶段只把匹配架构的变体排到前面（推荐，不是门槛）。
     */
    private fun qnnPlan(
        entry: SpeechModelEntry,
        root: File,
        qnn: QnnSpeechRuntime?
    ): OfflineAsrPlan.QnnZipformerCtc? {
        if (qnn == null || !qnn.isUsable) return null

        val directory = SpeechModelStorage.modelDir(root, entry)
        val required = SpeechModelStorage.requiredFilesFor(entry)
        if (!required.containsAll(
                listOf(
                    SpeechModelStorage.QNN_CONTEXT_BINARY_FILE,
                    SpeechModelStorage.QNN_TOKENS_FILE
                )
            )
        ) {
            return null
        }
        if (!filesComplete(directory, required)) return null

        return OfflineAsrPlan.QnnZipformerCtc(
            entryId = entry.id,
            contextBinaryPath = File(directory, SpeechModelStorage.QNN_CONTEXT_BINARY_FILE).absolutePath,
            tokensPath = File(directory, SpeechModelStorage.QNN_TOKENS_FILE).absolutePath,
            backendLibPath = qnn.backendLibPath,
            systemLibPath = qnn.systemLibPath,
            htpPerfMode = true,
            threads = THREADS
        )
    }

    private fun senseVoicePlan(
        entry: SpeechModelEntry,
        root: File,
        language: SpeechLanguage
    ): OfflineAsrPlan.SenseVoice? {
        val directory = SpeechModelStorage.modelDir(root, entry)
        val required = SpeechModelStorage.requiredFilesFor(entry)
        if (!required.containsAll(listOf(MODEL_FILE, TOKENS_FILE))) return null
        if (!filesComplete(directory, required)) return null

        return OfflineAsrPlan.SenseVoice(
            modelPath = File(directory, MODEL_FILE).absolutePath,
            tokensPath = File(directory, TOKENS_FILE).absolutePath,
            // 偏好 → sherpa 语言码：auto 让模型自行判定 zh/en/ja/ko/yue，不把中文硬当成默认。
            language = language.senseVoiceLanguageCode(),
            useInverseTextNormalization = true,
            threads = THREADS
        )
    }

    /**
     * Qwen3 的布局必须和 [SpeechModelStorage.requiredFilesFor] 完全一致；这里再显式列出一次，
     * 是为了防止将来有人只改存储层、忘了运行时读取的两个 tokenizer 文件。
     */
    private fun qwen3Plan(
        entry: SpeechModelEntry,
        root: File
    ): OfflineAsrPlan.Qwen3Asr? {
        val directory = SpeechModelStorage.modelDir(root, entry)
        val required = SpeechModelStorage.requiredFilesFor(entry)
        val mustContain = listOf(
            SpeechModelStorage.QWEN3_CONV_FRONTEND_FILE,
            SpeechModelStorage.QWEN3_ENCODER_FILE,
            SpeechModelStorage.QWEN3_DECODER_FILE,
            SpeechModelStorage.QWEN3_TOKENIZER_VOCAB_FILE,
            SpeechModelStorage.QWEN3_TOKENIZER_MERGES_FILE,
            SpeechModelStorage.QWEN3_TOKENIZER_CONFIG_FILE
        )
        if (!required.containsAll(mustContain)) return null
        if (!filesComplete(directory, required)) return null

        return OfflineAsrPlan.Qwen3Asr(
            convFrontendPath = File(directory, SpeechModelStorage.QWEN3_CONV_FRONTEND_FILE).absolutePath,
            encoderPath = File(directory, SpeechModelStorage.QWEN3_ENCODER_FILE).absolutePath,
            decoderPath = File(directory, SpeechModelStorage.QWEN3_DECODER_FILE).absolutePath,
            tokenizerDir = File(directory, SpeechModelStorage.QWEN3_TOKENIZER_DIR).absolutePath,
            threads = THREADS
        )
    }

    private fun filesComplete(directory: File, required: List<String>): Boolean =
        required.all { name -> File(directory, name).let { it.isFile && it.length() > 0L } }
}

/**
 * 语音端口用的运行时入口：每次按下重新读档位与磁盘，因此“刚装好就能用、删掉立刻回落”。
 *
 * 不缓存 recognizer：native 实例持有数百 MB 权重，缓存它需要一个明确的生命周期 owner，
 * 而端口本身没有销毁回调。一次会话创建/释放一次，内存随会话归还。
 *
 * @param qnn 本机 QNN/HTP 后端（[QnnSpeechRuntime.detect]）；null 表示没有可用后端，
 *   NPU 条目会被如实排除，CPU 路径完全不受影响。
 */
internal class OfflineAsrRuntime(
    private val root: File,
    private val tier: () -> SpeechAsrTier,
    private val qnn: QnnSpeechRuntime? = null,
    /**
     * 设备期望的 HTP 架构（[recommendedQnnHtpArch]）；只用于把已安装的 NPU 变体排到前面，
     * 不构成放行/拒绝条件。
     */
    private val preferredHtpArch: Int? = null,
    /**
     * 每次按下重新读语言偏好（与档位同一个做法）：设置页刚改完，下一次按键就生效，
     * 不需要重建运行时。默认 `auto` 让未接线的宿主/探针保持既有行为。
     */
    private val language: () -> SpeechLanguage = { SpeechLanguage.AUTO }
) {

    /** 本次按键是否该走离线识别；null 表示原样回落系统 [android.speech.SpeechRecognizer]。 */
    fun planForThisPress(): OfflineAsrPlan? {
        // 用 [OfflineAsrSelection] 的磁盘重载：安装判据与「该条目自己的文件布局」同源，
        // 不再各自维护一套文件名。
        val preferredLanguage = language()
        val decision = OfflineAsrSelection.decide(
            tier = tier(),
            root = root,
            qnn = qnn,
            preferredHtpArch = preferredHtpArch,
            language = preferredLanguage
        )
        return OfflineAsrLaunchPlan.planFor(decision, root, qnn, preferredLanguage)
    }

    /** 供 UI 判断“这台机器现在有没有可用的离线模型”，与按键时的判定同源。 */
    fun hasUsableModel(): Boolean = planForThisPress() != null
}

/**
 * 把 16 kHz / 单声道 / 16-bit PCM（已经转成归一化 FloatArray）交给 sherpa-onnx。
 *
 * **必须用 `OfflineRecognizer(config = config)`**：Kotlin 构造函数在 `assetManager == null` 时走
 * native 的 `newFromFile`；传 `AssetManager` 会走 `newFromAsset`，把文件路径当 asset 打开，
 * 模型读不到时 native 直接 abort —— 进程无声消失，没有 Java FATAL，也没有 tombstone
 * （2026-11-27 真机踩过，见 docs/plan/offline-speech-models-2026-11-26.md 第 5 轮）。
 *
 * Qwen3-ASR 的 `OfflineQwen3AsrModelConfig` 字段名与官方文档/示例一致：
 * convFrontend / encoder / decoder / tokenizer。默认解码参数（maxTotalLen=512、
 * maxNewTokens=512、temperature=1e-6、topP=0.8、seed=42）沿用 AAR 里的默认值，没有
 * 自造参数；该配置已于 2026-11-27 第 11 轮真机跑通（见 `docs/verification` §16）。
 */
internal object OfflineAsrDecoder {

    const val SAMPLE_RATE: Int = 16_000

    fun decode(plan: OfflineAsrPlan, samples: FloatArray): String {
        val config = OfflineRecognizerConfig().let { base ->
            val modelConfig = when (plan) {
                is OfflineAsrPlan.SenseVoice -> base.modelConfig.copy(
                    senseVoice = OfflineSenseVoiceModelConfig(
                        model = plan.modelPath,
                        language = plan.language,
                        useInverseTextNormalization = plan.useInverseTextNormalization
                    ),
                    tokens = plan.tokensPath,
                    numThreads = plan.threads
                )
                is OfflineAsrPlan.Qwen3Asr -> base.modelConfig.copy(
                    qwen3Asr = OfflineQwen3AsrModelConfig(
                        convFrontend = plan.convFrontendPath,
                        encoder = plan.encoderPath,
                        decoder = plan.decoderPath,
                        tokenizer = plan.tokenizerDir
                    ),
                    // Qwen3 的 tokenizer 走 qwen3Asr.tokenizer 目录，通用 tokens 字段留空。
                    tokens = "",
                    numThreads = plan.threads
                )
                is OfflineAsrPlan.QnnZipformerCtc -> base.modelConfig.copy(
                    // 官方字段：provider=qnn + zipformerCtc.qnnConfig（model 留空，
                    // 由 contextBinary 决定加载哪份 context）。四个字段全部是绝对路径。
                    provider = OfflineAsrLaunchPlan.QNN_PROVIDER,
                    zipformerCtc = OfflineZipformerCtcModelConfig(
                        model = "",
                        qnnConfig = QnnConfig(
                            backendLib = plan.backendLibPath,
                            contextBinary = plan.contextBinaryPath,
                            systemLib = plan.systemLibPath,
                            htpPerfMode = plan.htpPerfMode
                        )
                    ),
                    tokens = plan.tokensPath,
                    numThreads = plan.threads
                )
            }
            base.copy(modelConfig = modelConfig)
        }
        // 只传 config，不传 AssetManager；这条是硬约束，改回 assets 会让进程无声退出。
        val recognizer = OfflineRecognizer(config = config)
        try {
            val stream = recognizer.createStream()
            try {
                stream.acceptWaveform(samples, SAMPLE_RATE)
                recognizer.decode(stream)
                return recognizer.getResult(stream).text.trim()
            } finally {
                stream.release()
            }
        } finally {
            recognizer.release()
        }
    }
}
