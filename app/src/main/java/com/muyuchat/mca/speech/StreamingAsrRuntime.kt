package com.muyuchat.mca.speech

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OnlineZipformer2CtcModelConfig
import com.muyuchat.core.modelstore.SpeechModelEntry
import com.muyuchat.core.modelstore.SpeechModelKind
import com.muyuchat.core.modelstore.SpeechModelStorage
import com.muyuchat.core.modelstore.StreamingAsrArchitecture
import java.io.File

/**
 * 一次流式识别需要的参数。只有「条目本身是流式 + 该条目自己的文件布局齐全」才产出它。
 *
 * 两种解码结构（CTC / transducer）读的文件不同，所以 plan 同时带上
 * [architecture] 与对应的绝对路径；native 只由 [StreamingAsrRecognizer.create]
 * 在会话 worker 线程上接触一次。
 */
internal data class StreamingAsrPlan(
    /** 清单条目 id；用于日志定位，不参与配置构造。 */
    val entryId: String,
    /** 该条目用哪种 sherpa-onnx 在线模型配置。 */
    val architecture: StreamingAsrArchitecture,
    /** CTC 布局的 `model.int8.onnx` 绝对路径；transducer 布局为空串。 */
    val modelPath: String = "",
    /** transducer 布局的 encoder 绝对路径；CTC 布局为空串。 */
    val encoderPath: String = "",
    /** transducer 布局的 decoder 绝对路径；CTC 布局为空串。 */
    val decoderPath: String = "",
    /** transducer 布局的 joiner 绝对路径；CTC 布局为空串。 */
    val joinerPath: String = "",
    val tokensPath: String,
    val threads: Int
)

/** 按住说话时对“这次走不走流式、走哪条”的一次性判定。 */
internal data class StreamingAsrPressDecision(
    /** 非 null = 这次真的走流式；null = 端口回落整段离线/系统识别。 */
    val plan: StreamingAsrPlan?,
    /** 没有 plan 时为什么；[StreamingAsrFallback] 的语义见同文件的选择器。 */
    val fallback: StreamingAsrFallback? = null
)

/**
 * 「按住说话这次该不该走流式」的判定：**文件齐全 + 语种匹配 + 运行时认识该布局，不按机型/芯片放行**。
 *
 * 返回 null 的情况：
 * 1. 清单里没有流式条目 / 没有安装（用户没下过流式模型）；
 * 2. 条目的语种范围不接受当前语言偏好（[SpeechLanguage.acceptsScope]）：中文专用在
 *    `en`/`ja`/`ko`/`yue` 下排除，英文专用在 `zh`/`ja`/`ko`/`yue` 下排除——把不匹配的
 *    音频交给模型只会输出垃圾；
 * 3. 目录存在但必需文件缺失或为 0 字节（半装包交给 native 就是无声 abort）；
 * 4. 条目的必需文件布局与运行时读取的文件名不一致（这里显式再查一次，防止将来只改存储层）。
 *
 * 返回 null 时端口**原样**走现有整段离线识别或系统识别，因此「未安装流式模型」或
 * 「语言不匹配」时的行为都与加流式之前的回落路径一致；具体原因由
 * [StreamingAsrRuntime.decideForThisPress] 用同一份选择规则给出。
 */
internal object StreamingAsrLaunchPlan {

    /** CTC 布局的文件名；与 [SpeechModelStorage] 的布局必须一致（单测守着）。 */
    const val MODEL_FILE: String = SpeechModelStorage.STREAMING_CTC_MODEL_FILE
    const val TOKENS_FILE: String = SpeechModelStorage.STREAMING_CTC_TOKENS_FILE

    /** Transducer 布局的文件名；同样由 [SpeechModelStorage] 单点声明，单测守着两边一致。 */
    const val TRANSDUCER_ENCODER_FILE: String =
        SpeechModelStorage.STREAMING_TRANSDUCER_ENCODER_FILE
    const val TRANSDUCER_DECODER_FILE: String =
        SpeechModelStorage.STREAMING_TRANSDUCER_DECODER_FILE
    const val TRANSDUCER_JOINER_FILE: String =
        SpeechModelStorage.STREAMING_TRANSDUCER_JOINER_FILE
    const val TRANSDUCER_TOKENS_FILE: String =
        SpeechModelStorage.STREAMING_TRANSDUCER_TOKENS_FILE

    /** 与 SenseVoice/流式 zipformer 真机验证一致的 2 线程。 */
    private const val THREADS: Int = 2

    fun planFor(
        entry: SpeechModelEntry,
        root: File,
        language: SpeechLanguage = SpeechLanguage.AUTO
    ): StreamingAsrPlan? {
        if (!entry.streaming || entry.kind != SpeechModelKind.ASR) return null
        // 语言先行：即使文件齐全，语种不接受的偏好也绝不把音频交给该模型。
        if (!language.acceptsScope(entry.languageScope)) return null

        // 没有声明解码结构的“流式”条目无法构造 config；宁可回落，也不能猜一种结构。
        val architecture = entry.streamingArchitecture ?: return null
        val required = SpeechModelStorage.requiredFilesFor(entry)
        val requiredFiles = when (architecture) {
            StreamingAsrArchitecture.ZIPFORMER2_CTC ->
                listOf(MODEL_FILE, TOKENS_FILE)
            StreamingAsrArchitecture.ZIPFORMER_TRANSDUCER ->
                listOf(
                    TRANSDUCER_ENCODER_FILE,
                    TRANSDUCER_DECODER_FILE,
                    TRANSDUCER_JOINER_FILE,
                    TRANSDUCER_TOKENS_FILE
                )
        }
        if (!required.containsAll(requiredFiles)) return null

        val directory = SpeechModelStorage.modelDir(root, entry)
        if (!required.all { name -> File(directory, name).let { it.isFile && it.length() > 0L } }) {
            return null
        }

        return when (architecture) {
            StreamingAsrArchitecture.ZIPFORMER2_CTC -> StreamingAsrPlan(
                entryId = entry.id,
                architecture = architecture,
                modelPath = File(directory, MODEL_FILE).absolutePath,
                tokensPath = File(directory, TOKENS_FILE).absolutePath,
                threads = THREADS
            )
            StreamingAsrArchitecture.ZIPFORMER_TRANSDUCER -> StreamingAsrPlan(
                entryId = entry.id,
                architecture = architecture,
                encoderPath = File(directory, TRANSDUCER_ENCODER_FILE).absolutePath,
                decoderPath = File(directory, TRANSDUCER_DECODER_FILE).absolutePath,
                joinerPath = File(directory, TRANSDUCER_JOINER_FILE).absolutePath,
                tokensPath = File(directory, TRANSDUCER_TOKENS_FILE).absolutePath,
                threads = THREADS
            )
        }
    }
}

/**
 * 语音端口用的流式运行时：**每次按下重新读磁盘**，刚装好下一次按键就能用，删掉立刻回落。
 *
 * 不缓存 recognizer：native 实例持有模型权重，缓存它需要一个明确的销毁 owner，而端口没有
 * 销毁回调。一次会话创建/释放一次，内存随会话归还（与 [OfflineAsrRuntime] 的取舍一致）。
 */
internal class StreamingAsrRuntime(
    private val root: File,
    /**
     * 每次按下重新读语言偏好：设置页改完，下一次按键立刻按新语言判定。
     * 默认 `auto` 让未接线的宿主/探针保持既有行为。
     */
    private val language: () -> SpeechLanguage = { SpeechLanguage.AUTO }
) {

    /**
     * 本次按键的完整判定：选中哪条（含启动计划）或为什么没有可用流式模型。
     *
     * 选择规则只来自 [StreamingAsrSelection]；这里只补上“文件齐不齐”和“能不能产出 plan”
     * 两个真实运行时条件，不另写语言/优先级判断。
     */
    fun decideForThisPress(): StreamingAsrPressDecision {
        val preferredLanguage = language()
        val decision = StreamingAsrSelection.decide(
            language = preferredLanguage,
            isInstalled = { entry -> SpeechModelStorage.isEntryComplete(root, entry) },
            isUsable = { entry ->
                StreamingAsrLaunchPlan.planFor(entry, root, preferredLanguage) != null
            }
        )
        return when (decision) {
            is StreamingAsrDecision.Selected -> StreamingAsrPressDecision(
                plan = StreamingAsrLaunchPlan.planFor(
                    decision.entry,
                    root,
                    preferredLanguage
                )
            )
            is StreamingAsrDecision.Fallback ->
                StreamingAsrPressDecision(plan = null, fallback = decision.reason)
        }
    }

    /** 本次按键是否该走流式；null 表示回落现有整段离线识别/系统识别。 */
    fun planForThisPress(): StreamingAsrPlan? = decideForThisPress().plan

    /** 供 UI 判断「这台机器现在有没有可用的流式模型」，与按键时的判定同源。 */
    fun hasUsableModel(): Boolean = planForThisPress() != null
}

/**
 * 把 16 kHz / 单声道 / 16-bit PCM（已转成归一化 FloatArray）喂给 sherpa-onnx **在线**识别器。
 *
 * **必须用 `OnlineRecognizer(config = config)`**：Kotlin 构造函数在 `assetManager == null` 时走
 * native 的 `newFromFile`；传 `AssetManager` 会走 `newFromAsset`，把文件路径当 asset 打开，
 * 模型读不到时 native 直接 abort —— 进程无声消失，没有 Java FATAL，也没有 tombstone
 * （与 `OfflineAsrDecoder` 同一条真机教训）。
 *
 * 两种解码结构按 [StreamingAsrPlan.architecture] 分支：
 * - CTC：`OnlineZipformer2CtcModelConfig.model` 指向 `model.int8.onnx`，与官方在线 CTC 示例一致；
 * - transducer：`OnlineTransducerModelConfig` 指向 encoder/decoder/joiner 三段，与官方
 *   `streaming-zipformer-en-20M` 的 int8 示例一致（`modelType = "zipformer"` 取自同一份
 *   官方 Kotlin 示例，`decodingMethod` 为 `greedy_search`）。
 *
 * 本工作区无 adb 设备，transducer 分支**没有**跑过真实 native 解码；文件清单/SHA/加载
 * 未验证项见 `SpeechModelCatalog.STREAMING_ZIPFORMER_EN_ID` 的注释。
 */
internal object StreamingAsrRecognizer {

    const val SAMPLE_RATE: Int = VoiceCapture.SAMPLE_RATE

    /** 一次 accept 的音频长度（200 ms）；与 [VoiceCapture.CHUNK_SAMPLES] 同源。 */
    const val CHUNK_SAMPLES: Int = VoiceCapture.CHUNK_SAMPLES

    fun create(plan: StreamingAsrPlan): OnlineRecognizer {
        val modelConfig = when (plan.architecture) {
            StreamingAsrArchitecture.ZIPFORMER2_CTC -> OnlineModelConfig(
                zipformer2Ctc = OnlineZipformer2CtcModelConfig(model = plan.modelPath),
                tokens = plan.tokensPath,
                numThreads = plan.threads
            )
            StreamingAsrArchitecture.ZIPFORMER_TRANSDUCER -> OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = plan.encoderPath,
                    decoder = plan.decoderPath,
                    joiner = plan.joinerPath
                ),
                tokens = plan.tokensPath,
                numThreads = plan.threads,
                // 官方 Kotlin 示例（OnlineRecognizer.kt 的 en-20M 分支）就是 "zipformer"。
                modelType = "zipformer"
            )
        }
        val config = OnlineRecognizerConfig().copy(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
            modelConfig = modelConfig,
            // 按住说话是一整个话段：endpoint 若在说话中途重置流，用户会看到 partial 被清空。
            // 松手由 `inputFinished()` 明确收尾，不依赖 endpoint 判定。
            enableEndpoint = false,
            decodingMethod = "greedy_search"
        )
        // 只传 config，不传 AssetManager；这条是硬约束，改回 assets 会让进程无声退出。
        return OnlineRecognizer(config = config)
    }

    /** 把 recognizer 里所有已就绪的帧解完；调用方每接受一块音频后都要 drain。 */
    fun drain(recognizer: OnlineRecognizer, stream: com.k2fsa.sherpa.onnx.OnlineStream) {
        while (recognizer.isReady(stream)) recognizer.decode(stream)
    }
}
