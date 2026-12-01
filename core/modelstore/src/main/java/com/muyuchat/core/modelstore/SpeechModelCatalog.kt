package com.muyuchat.core.modelstore

import kotlin.math.roundToLong

/**
 * 离线语音模型清单（ASR / TTS）。
 *
 * **为什么是数据而不是状态。** 这里只声明“有哪些模型、多大、什么许可、跑在哪条通道”，
 * 不持有安装状态、不发起下载、不接触设备信息。安装状态由宿主投影成 UI 状态，下载走
 * 既有的 `core:download` 通道 —— 与本模块的其他清单（MNN / GGUF / LiteRT）同一分工。
 *
 * **为什么没有设备白名单字段。** 项目硬锁要求：任何 arm64 设备都能下载与加载，禁止按
 * 机型/芯片放行。唯一的例外是 [SpeechRuntimeTransport.QUALCOMM_NPU] 条目：那是**运行时
 * 能力**而不是设备型号，缺少该能力时宿主回退到 [SpeechRuntimeTransport.CPU]，功能仍然可用。
 */
enum class SpeechModelKind { ASR, TTS }

/** 模型在哪条推理通道上跑。CPU 是所有设备都能用的通用路径。 */
enum class SpeechRuntimeTransport { CPU, QUALCOMM_NPU }

/**
 * 一个 ASR 条目**训练语种的覆盖范围**（TTS 条目不使用）。
 *
 * 这不是下载/放行门槛：任何 arm64 设备都能安装任何条目。它只回答一个运行时问题——
 * 用户选定的识别语言能不能交给这个模型。只支持中文的模型被要求识别 English 时，
 * 输出只会是垃圾，所以判据必须在**选定模型之前**把语言与模型能力对上，
 * 而不是识别之后再清洗（见 `SpeechLanguage.acceptsScope`）。
 *
 * **为什么是逐语种枚举而不是 `multilingual: Boolean`。** 双语/多语种能力不能靠布尔
 * 位表达：LibriSpeech 训出来的英文模型并不认识中文，反过来中文 CTC 也不认识英文；
 * 把它们都写成“多语种”会让 `en` 偏好选到中文模型（或反之），这正是要修的体验缺口。
 */
enum class SpeechModelLanguageScope {
    /** 多语种，或模型能自行判定语种（SenseVoice zh/en/ja/ko/yue、Qwen3-ASR 30+ 语言）。 */
    MULTILINGUAL,

    /** 只在中文上训练（zipformer-CTC 的 `zh` 产物，含流式与 QNN 两种打包）。 */
    CHINESE_ONLY,

    /**
     * 只在英文上训练（LibriSpeech 系产物，例如 `streaming-zipformer-en-20M`）。
     *
     * 这是**单独的枚举值**而不是把英文包写成 [MULTILINGUAL]：英文专用模型并不认识中文，
     * 写成多语种会在 `zh` 偏好下被选成生效引擎，然后在中文语音上输出音近垃圾。
     */
    ENGLISH_ONLY
}

/**
 * 一个流式 ASR 条目的解码器结构；运行时按它构造 sherpa-onnx 的 `OnlineModelConfig`。
 *
 * 两种结构读的文件完全不同，所以“流式”不能等同于“`model.int8.onnx` + `tokens.txt`”：
 * 把转写器（transducer）的三段文件塞进 CTC 布局会永远判为未安装，反之亦然。
 */
enum class StreamingAsrArchitecture {
    /** 单文件 Zipformer2 CTC（`model.int8.onnx`）+ `tokens.txt`。 */
    ZIPFORMER2_CTC,

    /** Zipformer 转写器：`encoder` + `decoder` + `joiner` 三段 + `tokens.txt`。 */
    ZIPFORMER_TRANSDUCER
}

/**
 * 语音输入的两档策略：体积小、速度快 vs 精度高、体积大。
 *
 * 两档是**同一份清单**上的两条视图，不是两套实现：用户在设置里选档位，
 * 换的只是“默认加载哪个模型”。
 */
enum class SpeechAsrTier(val wireName: String) {
    /** SenseVoice 一档：228 MB 级，中英日韩粤，速度最快。 */
    FAST("fast"),

    /** Qwen3-ASR 一档：937 MB 级，30+ 语言 + 19 种中文方言，精度最高。 */
    ACCURATE("accurate")
}

/**
 * 一个可下载的语音模型。
 *
 * 体积有**两个口径，不能混用**：
 * - [sizeBytes] 是解包后在磁盘上的占用，设置页“未安装”行显示的就是它（例如 SenseVoice 的
 *   “228 MB”）；
 * - [archiveBytes] 是官方下载归档（tar.bz2）的字节数，只有它能用来校验“下载是否完整”。
 *
 * 以 SenseVoice 为例：解包后 228 MB（239,075,328 B），官方 tar.bz2 只有 165,783,878 B。
 * 拿 [sizeBytes] 校验下载字节会让每一次真实下载都在“体积不符”处失败——这正是两个字段
 * 必须分开的原因。
 *
 * @param sizeBytes 解包后占用体积；未知时为 [SIZE_UNKNOWN]（例如按需编译的 NPU 变体），
 *   UI 必须能显示“体积未知”而不是假装是 0。
 * @param archiveBytes 下载归档体积；未知时为 [SIZE_UNKNOWN]。安装器优先用它校验下载字节，
 *   未知时回落到服务端 `Content-Length`，两者都没有就**跳过**校验——绝不能用解包体积冒充。
 */
data class SpeechModelEntry(
    val id: String,
    val kind: SpeechModelKind,
    /** 面向用户的中文名，带版本与量化信息，便于在设置里区分同名不同代的文件。 */
    val displayName: String,
    val sizeBytes: Long,
    val archiveBytes: Long = SIZE_UNKNOWN,
    /** 下载地址；与其它模型清单一样指向官方发布产物，不镜像、不代理。 */
    val downloadUrl: String,
    val licenseId: String,
    /** 该条目支持的输入档位；TTS 条目为空。 */
    val asrTier: SpeechAsrTier? = null,
    /**
     * 是否是**流式**（按住期间持续输出 partial）ASR 条目。
     *
     * 与 [asrTier] 正交：档位描述「松手后整段离线识别默认用哪个模型」，流式模型不进档位、
     * 也不参与 `OfflineAsrSelection`；按住说话时由 `StreamingAsrRuntime` 单独判定。未安装流式
     * 模型时，整段离线识别/系统识别的选择与加流式之前完全一致。
     */
    val streaming: Boolean = false,
    /**
     * 流式条目的解码器结构；非流式条目为 null。
     *
     * 与 [streaming] 成对：只说“流式”还不够，运行时必须知道读 `model.int8.onnx`（CTC）
     * 还是 `encoder/decoder/joiner` 三段（transducer），否则会把已装齐的包判成不可用。
     */
    val streamingArchitecture: StreamingAsrArchitecture? = null,
    val transport: SpeechRuntimeTransport = SpeechRuntimeTransport.CPU,
    /**
     * 该 NPU 条目预编译对应的 HTP 架构（如 79 = V79 / SM8750，81 = V81 / SM8850）。
     *
     * **只做推荐排序，不是放行条件。** 宿主在多个变体都装到盘上时，可以按设备检测到的
     * 期望 HTP 架构把它排到前面；架构未知或与条目不一致时**不得**拒绝，仍然让真实的
     * native 加载/执行决定成功或失败。
     */
    val qnnHtpArch: Int? = null,
    /** 能力标签，用于设置页说明与后续能力探测（如方言、情感、多音色）。 */
    val capabilities: List<String> = emptyList(),
    /**
     * 该条目的语种覆盖范围。默认按多语种处理；**只在单一语种上训练的模型必须显式标注**
     * [SpeechModelLanguageScope.CHINESE_ONLY] / [SpeechModelLanguageScope.ENGLISH_ONLY]，
     * 否则具名外语偏好（`en`/`ja`/`ko`/`yue`）或中文偏好会把它选成生效引擎。
     *
     * 与 [qnnHtpArch] 一样是条目自身的真实属性，不是设备白名单：它参与“这次该用哪个模型”
     * 的过滤，不参与“能不能下载/安装”。
     */
    val languageScope: SpeechModelLanguageScope = SpeechModelLanguageScope.MULTILINGUAL
) {
    val isAsr: Boolean get() = kind == SpeechModelKind.ASR
    val isTts: Boolean get() = kind == SpeechModelKind.TTS

    companion object {
        const val SIZE_UNKNOWN: Long = -1L
    }
}

/**
 * 内置清单。
 *
 * [SpeechModelEntry.sizeBytes] 取自官方产物**解包后**的实际文件大小（见
 * `docs/plan/offline-speech-models-2026-11-26.md` 的调研记录），只用于展示与存储预算估算；
 * 下载字节的校验用 [SpeechModelEntry.archiveBytes]（归档大小），装齐与否仍由解包后的必需
 * 文件判定——不在清单里写死一个可能与官方更新漂移的 SHA-256。
 *
 * **archiveBytes 取值来源（2026-11-27 可复跑核对）：**
 * 1. GitHub Release 资产元数据
 *    （`https://api.github.com/repos/k2-fsa/sherpa-onnx/releases/tags/<tag>` 的
 *    `assets[].size`，tag 分别为 `asr-models` / `tts-models` / `asr-models-qnn-binary`）；
 * 2. 对 [SpeechModelEntry.downloadUrl] 做 HEAD（跟随 302 到 release-assets）读到的
 *    `Content-Length`；
 * 3. SenseVoice 另与本地已下载归档逐字节核对：165,783,878 B，SHA-256
 *    `7305F7905BFCF77FA0B39388A313F3DA35C68D971661A65475B56FB2162C8E63`
 *    （`build/sherpa-dl/sensevoice.tar.bz2`）。
 *
 * 清单内各资产的 (1) 与 (2) 一致（流式 CTC 条目另由本工作区下载并记录 SHA-256）。上游若
 * 替换同名资产，必须重跑核对并更新本表：下载会在
 * “体积不符”处失败是**故意**的——宁可报错，也不接受一个被悄悄替换、未经核对的归档。
 */
object SpeechModelCatalog {

    const val SENSE_VOICE_ID: String = "sense-voice-int8-2025-09-09"
    const val QWEN3_ASR_ID: String = "qwen3-asr-0.6b-int8-2026-03-25"

    /**
     * 流式 Zipformer2 CTC 中文 int8（官方 2025-04-01 产物）。
     *
     * 这是 sherpa-onnx 官方 release 里**体积最小**的中文流式 zipformer int8 包：
     * - 归档 `sherpa-onnx-streaming-zipformer-small-ctc-zh-int8-2025-04-01.tar.bz2`
     *   21,264,113 B（GitHub API 资产 size 与本工作区下载逐字节一致）；
     * - SHA-256 `B3B309F7CE4A737195FCC6963EA19B0653A7D3401580AF5AE0D3E284CBB71F0B`；
     * - 解包后目录合计 27,027,942 B（model.int8.onnx 26,342,340 + tokens.txt 13,366 +
     *   bbpe.model 255,180 + test_wavs 417,056）；
     * - 运行时布局只有 `model.int8.onnx` + `tokens.txt`（官方文档的在线 CTC 示例就用这两份；
     *   bbpe.model 是训练/热词侧资产，不参与本次解码）。
     */
    const val STREAMING_ZIPFORMER_CTC_ID: String =
        "streaming-zipformer-small-ctc-zh-int8-2025-04-01"

    /**
     * 流式 Zipformer 英文 20M int8（官方 2023-02-17 产物，LibriSpeech 训练）。
     *
     * **为什么是这一条。** sherpa-onnx 官方 `asr-models` release 里没有英文专用的小型
     * **CTC** 流式包；英文/双语的 zipformer 流式产物都是 **transducer**（encoder/decoder/
     * joiner 三段）。在 <200 MB 的候选里，`-en-20M-2023-02-17` 是最小的英文专用一条：
     * - 归档 `sherpa-onnx-streaming-zipformer-en-20M-2023-02-17.tar.bz2`
     *   **127,887,156 B**（GitHub Release API 资产 size；本工作区已下载并逐字节核对）；
     * - SHA-256 归档
     *   **`9C559283E8498D3FE95913C79CA1CB454BB26281AC2B102B41306C7D752765D9`**
     *   （`build/tmp/sp-stream-en/en-20m.tar.bz2`，2026-11-28）；
     * - 解包目录合计 **136,398,588 B**（含官方 test_wavs 与 fp32/int8 两套 encoder/joiner）；
     * - 运行时按官方 int8 示例只读四份：`encoder-epoch-99-avg-1.int8.onnx`
     *   (42,845,182 B)、`decoder-epoch-99-avg-1.onnx` (2,092,272 B，官方示例用 fp32 解码器)、
     *   `joiner-epoch-99-avg-1.int8.onnx` (259,572 B)、`tokens.txt` (5,048 B)。
     *
     * **不确定之处（未验证，不得写成已通过）：** 本工作区没有 adb 设备，没有跑过
     * `OnlineRecognizer` 对这份产物的真实加载/解码；文件清单来自官方 release 归档与官方
     * 文档（`online-transducer/zipformer-transducer-models` 的该小节），`modelType` 取官方
     * Kotlin 示例的 `"zipformer"`。真机加载结果必须在有设备的会话里另行验证。
     */
    const val STREAMING_ZIPFORMER_EN_ID: String = "streaming-zipformer-en-20m-2023-02-17"
    const val KOKORO_TTS_ID: String = "kokoro-multi-lang-v1_1"
    const val QNN_ZIPFORMER_ID: String = "qnn-zipformer-ctc-zh-2025-12-22"
    /**
     * 同一份 2025-12-22 中文 5s zipformer-ctc 的 **SM8750（HTP V79）** 变体。
     *
     * 官方 `asr-models-qnn-binary` release 同时发布 SM8750 与 SM8850 两个预编译包；
     * context binary 与 HTP 架构强绑定（V81 的 binary 在 V79 设备上无法加载）。两个条目都
     * 可下载、可安装，宿主按“用户装了哪个 + 设备截图推荐的 HTP 架构”排序，**不以芯片放行/拒绝**。
     */
    const val QNN_ZIPFORMER_SM8750_ID: String = "qnn-zipformer-ctc-zh-2025-12-22-sm8750"


    private const val MB: Long = 1024L * 1024L

    // ---- 语音输入 --------------------------------------------------------------

    val senseVoice: SpeechModelEntry = SpeechModelEntry(
        id = SENSE_VOICE_ID,
        kind = SpeechModelKind.ASR,
        displayName = "SenseVoice int8（2025-09-09）",
        // 解包后占用（官方文档 ls -lh 合计 228 MB 级）：UI 未安装行的“228 MB”就是它。
        sizeBytes = 228 * MB,
        // 官方 tar.bz2 实际 165,783,878 B；与本地已下载归档逐字节一致（SHA-256 见上）。
        archiveBytes = 165_783_878L,
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/" +
            "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2025-09-09.tar.bz2",
        licenseId = "MIT",
        asrTier = SpeechAsrTier.FAST,
        capabilities = listOf("中英日韩粤", "情感/事件标签", "ITN 标点", "速度优先")
    )

    val qwen3Asr: SpeechModelEntry = SpeechModelEntry(
        id = QWEN3_ASR_ID,
        kind = SpeechModelKind.ASR,
        displayName = "Qwen3-ASR-0.6B int8（2026-03-25）",
        // 官方 tar.bz2 解包后是三段式：conv_frontend.onnx 42 MB + encoder.int8.onnx 174 MB
        // + decoder.int8.onnx 721 MB，另加 tokenizer/{vocab.json, merges.txt, tokenizer_config.json}
        // 约 4 MB。937 MB 是调研记录里的模型主体合计值，用于下载前的空间提示。
        sizeBytes = 937 * MB,
        // 归档体积 878,702,423 B（GitHub API asr-models 资产 size；HEAD Content-Length 一致）。
        archiveBytes = 878_702_423L,
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/" +
            "sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25.tar.bz2",
        licenseId = "Apache-2.0",
        asrTier = SpeechAsrTier.ACCURATE,
        capabilities = listOf("30+ 语言", "19 种中文方言", "粤语", "说唱/歌词", "精度优先")
    )

    /**
     * 流式条目：按住说话期间可以持续输出 partial 文本的在线 CTC 模型。
     *
     * 体积/来源/SHA 见 [STREAMING_ZIPFORMER_CTC_ID] 的注释。它不占任何档位：装上它只会改变
     * 「按住说话」这条路径（流式识别）；松手后的整段识别默认模型仍是用户选择的档位模型。
     */
    val streamingZipformerCtc: SpeechModelEntry = SpeechModelEntry(
        id = STREAMING_ZIPFORMER_CTC_ID,
        kind = SpeechModelKind.ASR,
        displayName = "流式 Zipformer-small CTC 中文 int8（2025-04-01）",
        // 解包后目录合计（含官方 test_wavs 与 bbpe.model）；设置页未安装行显示的就是它。
        sizeBytes = 27_027_942L,
        // 官方 tar.bz2 实际 21,264,113 B：本工作区已下载并逐字节核对（SHA-256 见上）。
        archiveBytes = 21_264_113L,
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/" +
            "sherpa-onnx-streaming-zipformer-small-ctc-zh-int8-2025-04-01.tar.bz2",
        licenseId = "Apache-2.0",
        streaming = true,
        streamingArchitecture = StreamingAsrArchitecture.ZIPFORMER2_CTC,
        capabilities = listOf("按住实时 partial", "中文", "流式 Zipformer2 CTC", "体积最小"),
        // 官方产物名就是 `-zh-`：只在中文上训练。具名外语偏好（en/ja/ko/yue）下必须排除它
        // （见 StreamingAsrRuntime），否则按住说话会把外语音频喂给中文模型并输出垃圾。
        languageScope = SpeechModelLanguageScope.CHINESE_ONLY
    )

    /**
     * 流式英文条目：English 偏好下能真正输出 partial 的最小官方 int8 产物。
     *
     * 体积/来源/SHA/未验证项见 [STREAMING_ZIPFORMER_EN_ID] 的注释。与中文 CTC 条目一样
     * 不占档位：装不装它只影响「按住说话」，松手后的整段识别仍按用户选择的档位走。
     */
    val streamingZipformerEn: SpeechModelEntry = SpeechModelEntry(
        id = STREAMING_ZIPFORMER_EN_ID,
        kind = SpeechModelKind.ASR,
        displayName = "流式 Zipformer 英文 20M int8（2023-02-17）",
        // 官方 tar.bz2 解包后目录合计（含 test_wavs 与 fp32/int8 两套权重）。
        sizeBytes = 136_398_588L,
        // 官方 tar.bz2 实际 127,887,156 B；本工作区已下载并逐字节核对（SHA-256 见上）。
        archiveBytes = 127_887_156L,
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/" +
            "sherpa-onnx-streaming-zipformer-en-20M-2023-02-17.tar.bz2",
        licenseId = "Apache-2.0",
        streaming = true,
        // 官方产物是 encoder/decoder/joiner 三段转写器，不是单文件 CTC；运行时按
        // StreamingAsrArchitecture.ZIPFORMER_TRANSDUCER 构造 OnlineTransducerModelConfig。
        streamingArchitecture = StreamingAsrArchitecture.ZIPFORMER_TRANSDUCER,
        capabilities = listOf("按住实时 partial", "English", "流式 Zipformer 转写", "体积小"),
        // LibriSpeech 只含英文：与中文 CTC 条目对称，写 ENGLISH_ONLY 而不是 MULTILINGUAL。
        languageScope = SpeechModelLanguageScope.ENGLISH_ONLY
    )

    /**
     * NPU 变体：同一个中文识别能力的 zipformer-ctc 模型，跑在骁龙 HTP 上。
     *
     * 官方产物是 QNN context binary 包（不是 onnx）：`model.bin` + `tokens.txt`
     * （见 https://k2-fsa.github.io/sherpa/onnx/qnn/models.html）。下载地址属于
     * `asr-models-qnn-binary` 这个 release tag，不是普通 `asr-models`。
     *
     * 体积未知（官方按芯片/时长预编译，产物随 SKU 变化），因此 [SpeechModelEntry.sizeBytes]
     * 是 [SpeechModelEntry.SIZE_UNKNOWN]。但当前 downloadUrl 指向**固定的** SM8850
     * 5-seconds 归档，其归档体积可核对，所以 [SpeechModelEntry.archiveBytes] 有真实值。
     *
     * **运行时可用性（2026-11-27 SP-QNN-3 自建，证据见 `docs/verification` §SP-QNN-3）：**
     * 本清单只声明“有这么一个官方产物、可以下载”；是否真的能跑由运行时判定
     * （native 是否编入 QNN 后端、随包 QNN 运行库是否齐全、context binary 能否被 HTP 接受）
     * 与真实 native 加载结果决定。当前工作区的 sherpa-onnx 已按
     * `SHERPA_ONNX_ENABLE_QNN=ON` 自建；NPU 条目在“文件齐全 + 后端可用”时才产出 launch plan，
     * 否则如实回落系统语音，并把原因投影到设置页。
     */
    val qnnZipformer: SpeechModelEntry = SpeechModelEntry(
        id = QNN_ZIPFORMER_ID,
        kind = SpeechModelKind.ASR,
        displayName = "Zipformer-CTC zh int8（NPU 加速 · SM8850/V81）",
        sizeBytes = SpeechModelEntry.SIZE_UNKNOWN,
        // 归档体积 265,804,999 B（GitHub API asr-models-qnn-binary 资产 size；HEAD 一致）。
        // 注意：这是**下载**体积；解包后的 model.bin 占用仍未知，故 sizeBytes 保持 SIZE_UNKNOWN。
        archiveBytes = 265_804_999L,
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models-qnn-binary/" +
            "sherpa-onnx-qnn-SM8850-binary-5-seconds-zipformer-ctc-zh-2025-12-22-int8.tar.bz2",
        licenseId = "Apache-2.0",
        asrTier = SpeechAsrTier.FAST,
        transport = SpeechRuntimeTransport.QUALCOMM_NPU,
        qnnHtpArch = 81,
        capabilities = listOf("HTP/NPU 加速", "SM8850/V81 预编译", "低功耗"),
        // 与流式条目同源：`zipformer-ctc-zh` 只在中文上训练，具名外语偏好（en/ja/ko/yue）下
        // 不参与整段识别选择。
        languageScope = SpeechModelLanguageScope.CHINESE_ONLY
    )

    /**
     * 同模型的 **SM8750（HTP V79）** 变体：真机 98a37aa7（SM8750P）可加载的就是这一份。
     *
     * 归档体积 265,006,848 B（GitHub API `asr-models-qnn-binary` 资产 size；本工作区已下载并
     * 逐字节核对）。它不占默认档位、也不构成任何机型白名单：任何设备都能下载/安装，能不能
     * 跑仍由真实加载与执行决定。
     */
    val qnnZipformerSm8750: SpeechModelEntry = SpeechModelEntry(
        id = QNN_ZIPFORMER_SM8750_ID,
        kind = SpeechModelKind.ASR,
        displayName = "Zipformer-CTC zh int8（NPU 加速 · SM8750/V79）",
        sizeBytes = SpeechModelEntry.SIZE_UNKNOWN,
        archiveBytes = 265_006_848L,
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models-qnn-binary/" +
            "sherpa-onnx-qnn-SM8750-binary-5-seconds-zipformer-ctc-zh-2025-12-22-int8.tar.bz2",
        licenseId = "Apache-2.0",
        asrTier = SpeechAsrTier.FAST,
        transport = SpeechRuntimeTransport.QUALCOMM_NPU,
        qnnHtpArch = 79,
        capabilities = listOf("HTP/NPU 加速", "SM8750/V79 预编译", "低功耗"),
        // 同 [qnnZipformer]：中文专用，具名外语偏好（en/ja/ko/yue）下不参与选择。
        languageScope = SpeechModelLanguageScope.CHINESE_ONLY
    )

    // ---- 语音输出 --------------------------------------------------------------

    val kokoroTts: SpeechModelEntry = SpeechModelEntry(
        id = KOKORO_TTS_ID,
        kind = SpeechModelKind.TTS,
        displayName = "Kokoro multi-lang v1.1（103 音色）",
        // model.onnx 310 MB + voices.bin 26 MB + 中英词典 14 MB + espeak-ng-data。
        sizeBytes = 360 * MB,
        // 归档体积 364,855,331 B（GitHub API tts-models 资产 size；HEAD Content-Length 一致）。
        archiveBytes = 364_855_331L,
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/" +
            "kokoro-multi-lang-v1_1.tar.bz2",
        licenseId = "Apache-2.0",
        capabilities = listOf("中英混读", "103 音色", "24 kHz")
    )

    /** 全部条目，顺序即设置页展示顺序：先输入后输出。 */
    val entries: List<SpeechModelEntry> = listOf(
        senseVoice,
        qwen3Asr,
        streamingZipformerCtc,
        streamingZipformerEn,
        qnnZipformer,
        qnnZipformerSm8750,
        kokoroTts
    )

    fun entryById(id: String): SpeechModelEntry? = entries.firstOrNull { it.id == id }

    /** 某一档对应的 CPU 模型；NPU 变体不进默认档位（它需要能力探测通过才可用）。 */
    fun entryForTier(tier: SpeechAsrTier): SpeechModelEntry? =
        entries.firstOrNull {
            it.isAsr && !it.streaming && it.asrTier == tier &&
                it.transport == SpeechRuntimeTransport.CPU
        }

    /** 某条通道上可用的条目；CPU 永远非空，NPU 在未支持时为 null。 */
    fun entriesForTransport(transport: SpeechRuntimeTransport): List<SpeechModelEntry> =
        entries.filter { it.transport == transport }

    /**
     * 把体积渲染成人类可读文本；未知体积返回 null，由 UI 自行决定怎么说明。
     *
     * 只在数值上做展示取整：≥100 MB 取整到整数，<100 MB 保留一位小数。单位字符串由调用方
     * 传入而不在这里查资源，保证这个清单保持纯 Kotlin（可被单测与设计系统同时引用）。
     */
    fun formatSize(sizeBytes: Long, unit: String = "MB"): String? {
        if (sizeBytes == SpeechModelEntry.SIZE_UNKNOWN || sizeBytes <= 0L) return null
        val mb = sizeBytes.toDouble() / MB.toDouble()
        return if (mb >= 100.0) {
            "${mb.roundToLong()} $unit"
        } else {
            val tenths = kotlin.math.round(mb * 10.0).toLong()
            val whole = tenths / 10
            val frac = tenths % 10
            if (frac == 0L) "$whole $unit" else "$whole.$frac $unit"
        }
    }
}
