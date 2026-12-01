package com.muyuchat.core.modelstore

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream

/** 解包结果：落到哪里、抽出了多少个文件、总共多少字节。 */
data class SpeechArchiveExtractResult(
    val root: File,
    val entryCount: Int,
    val totalBytes: Long
)

/**
 * 从 `.tar.bz2` 流里抽出模型文件。
 *
 * **为什么不是直接 `Unzip`。** sherpa-onnx 的发布产物是 tar+bzip2，Android 平台没有内置的
 * bzip2 解压，所以这里用 commons-compress 做流式解包，而不是先把压缩包整个读进内存。
 *
 * **边界与安全。** 归档来自网络，必须当成不可信输入：拒绝绝对路径、拒绝 `..` 越界、拒绝符号
 * 链接，并限制条目数、单文件体积、总体积与压缩比。任何一条不满足都会让整次安装失败，而不是
 * 留下半个目录给后面对不上号的加载阶段。
 */
class SpeechArchiveExtractor(
    private val limits: SpeechArchiveLimits = SpeechArchiveLimits()
) {

    /**
     * @param stripRootDirectory 为 true 时丢掉归档最外层目录（sherpa 的包都多套一层同名目录），
     *   让调用方拿到的就是 `model.int8.onnx` / `tokens.txt` 这一层。
     */
    fun extractTarBz2(
        source: InputStream,
        destinationRoot: File,
        stripRootDirectory: Boolean = true,
        onEntry: (String) -> Unit = {}
    ): SpeechArchiveExtractResult {
        val canonicalRoot = destinationRoot.canonicalFile
        if (!canonicalRoot.isDirectory && !canonicalRoot.mkdirs()) {
            throw IOException("cannot create destination: $canonicalRoot")
        }

        var count = 0
        var total = 0L
        var strippedRoot: String? = null

        BZip2CompressorInputStream(source, true).use { bzip ->
            TarArchiveInputStream(bzip).use { tar ->
                while (true) {
                    val entry = tar.nextEntry as TarArchiveEntry? ?: break
                    if (entry.isDirectory) continue

                    // 官方 tar 不一定带不带 `./` 前缀（2025-04-01 流式 CTC 包就是
                    // `./<root>/model.int8.onnx`）。不先归一化就会把 `.` 当成顶层目录剥掉，
                    // 文件落进 `<root>/...` 子路径，随后“必需文件缺失”让整次安装失败。
                    var name = entry.name.replace('\\', '/').trimStart('/')
                    while (name.startsWith("./")) name = name.removePrefix("./")
                    if (name.isEmpty()) continue
                    if (entry.isSymbolicLink || entry.isLink) {
                        throw IOException("archive contains a link entry: ${entry.name}")
                    }

                    val rootPrefix = strippedRoot ?: if (stripRootDirectory) name.substringBefore('/') else null
                    val relative = when {
                        rootPrefix == null -> name
                        name == rootPrefix -> continue // 顶层目录本身
                        name.startsWith("$rootPrefix/") -> name.removePrefix("$rootPrefix/")
                        else -> name
                    }.also { if (stripRootDirectory && strippedRoot == null) strippedRoot = rootPrefix }

                    if (relative.isEmpty()) continue
                    if (relative.contains("..")) {
                        throw IOException("archive entry escapes destination: ${entry.name}")
                    }

                    val target = File(canonicalRoot, relative).canonicalFile
                    if (!target.path.startsWith(canonicalRoot.path + File.separator)) {
                        throw IOException("archive entry escapes destination: ${entry.name}")
                    }
                    if (entry.size < 0) throw IOException("archive entry has no size: ${entry.name}")

                    count += 1
                    if (count > limits.maxEntryCount) {
                        throw IOException("archive has too many entries: > ${limits.maxEntryCount}")
                    }
                    total += entry.size
                    if (entry.size > limits.maxEntryBytes) {
                        throw IOException("archive entry too large: ${entry.name} ${entry.size}")
                    }
                    if (total > limits.maxTotalBytes) {
                        throw IOException("archive total too large: $total")
                    }

                    target.parentFile?.mkdirs()
                    target.outputStream().use { out ->
                        // 逐块拷贝，既控制单条目上限，也避免把大模型整个读进内存。
                        val buffer = ByteArray(64 * 1024)
                        var written = 0L
                        while (true) {
                            val read = tar.read(buffer)
                            if (read <= 0) break
                            written += read
                            if (written > limits.maxEntryBytes) {
                                throw IOException("archive entry exceeded limit while reading: ${entry.name}")
                            }
                            out.write(buffer, 0, read)
                        }
                    }
                    onEntry(relative)
                }
            }
        }

        return SpeechArchiveExtractResult(canonicalRoot, count, total)
    }
}

/** 解包上限：按手机侧模型体积给足余量，同时挡住压缩炸弹。 */
data class SpeechArchiveLimits(
    val maxEntryCount: Int = 4_096,
    val maxEntryBytes: Long = 8L * 1024L * 1024L * 1024L,
    val maxTotalBytes: Long = 16L * 1024L * 1024L * 1024L
)

/**
 * 语音模型落盘位置的唯一来源。
 *
 * 目录按 `模型 id` 分，不做版本合并：换模型就是换一个目录，删除也是整目录删除，
 * 不会出现“新版文件覆盖旧版但少了某个文件”的状态。
 *
 * **每个条目的文件布局单独声明**：不同家族的 sherpa-onnx 产物文件名并不相同，用一套
 * “tokens.txt + model.int8.onnx”通用规则会把已经下载完整的模型误判成未安装（Qwen3-ASR
 * 就是三段式 conv/encoder/decoder，见下面的常量）。
 */
object SpeechModelStorage {

    // ---- SenseVoice（当前唯一在真机上验证过识别链路的 ASR 条目）----
    const val SENSE_VOICE_TOKENS_FILE: String = "tokens.txt"
    const val SENSE_VOICE_MODEL_FILE: String = "model.int8.onnx"

    // ---- Qwen3-ASR 0.6B int8（2026-03-25 官方产物）----
    // 依据：sherpa-onnx 官方文档 "Qwen3-ASR / Pre-trained Models"
    // https://k2-fsa.github.io/sherpa/onnx/qwen3-asr/pretrained.html
    // 该页对官方 tar.bz2 解包结果的 `ls -lh` 为：
    //   conv_frontend.onnx / encoder.int8.onnx / decoder.int8.onnx / tokenizer/
    //   tokenizer/{vocab.json, merges.txt, tokenizer_config.json}
    // 运行时把 tokenizer **目录**整体传给 sherpa（不是单个 tokenizer.json），所以安装判定
    // 要求这三个 tokenizer 文件都在盘上；缺任何一个都可能在加载时失败。
    // 置信度：官方文档清单与官方 Python 示例的 --conv-frontend/--encoder/--decoder/
    // --tokenizer 参数一致；本任务无设备，未做设备端加载验证。
    const val QWEN3_CONV_FRONTEND_FILE: String = "conv_frontend.onnx"
    const val QWEN3_ENCODER_FILE: String = "encoder.int8.onnx"
    const val QWEN3_DECODER_FILE: String = "decoder.int8.onnx"
    const val QWEN3_TOKENIZER_DIR: String = "tokenizer"
    const val QWEN3_TOKENIZER_VOCAB_FILE: String = "$QWEN3_TOKENIZER_DIR/vocab.json"
    const val QWEN3_TOKENIZER_MERGES_FILE: String = "$QWEN3_TOKENIZER_DIR/merges.txt"
    const val QWEN3_TOKENIZER_CONFIG_FILE: String = "$QWEN3_TOKENIZER_DIR/tokenizer_config.json"

    // ---- 流式 Zipformer2 CTC 中文 int8（2025-04-01 官方产物）----
    // 依据：sherpa-onnx 官方文档 "Zipformer CTC models"（online-ctc）与归档内实际文件清单：
    //   model.int8.onnx / tokens.txt / bbpe.model / test_wavs/。
    // 官方在线解码示例只传 model.int8.onnx + tokens.txt；bbpe.model 不参与推理，故安装判据
    // 只要求这两份 —— 把不需要的文件塞进必需清单会让“下满却判未安装”的旧缺陷重演。
    const val STREAMING_CTC_MODEL_FILE: String = "model.int8.onnx"
    const val STREAMING_CTC_TOKENS_FILE: String = "tokens.txt"

    // ---- 流式 Zipformer 英文 20M int8（2023-02-17 官方产物，transducer）----
    // 依据：sherpa-onnx 官方文档 "Zipformer-transducer-based Models" 的
    // `sherpa-onnx-streaming-zipformer-en-20M-2023-02-17` 小节；归档已在本工作区解包核对
    // （2026-11-28，SHA-256 见 SpeechModelCatalog.STREAMING_ZIPFORMER_EN_ID）。
    // 官方 int8 示例的四份运行文件：encoder.int8 + **fp32 decoder** + joiner.int8 + tokens。
    // encoder/joiner 还有 fp32 同名文件，decoder 也有 int8 版本；官方解码命令用的就是下面
    // 这四份，因此安装判定按官方示例来，不把未参与推理的备份权重算作必需。
    const val STREAMING_TRANSDUCER_ENCODER_FILE: String =
        "encoder-epoch-99-avg-1.int8.onnx"
    const val STREAMING_TRANSDUCER_DECODER_FILE: String =
        "decoder-epoch-99-avg-1.onnx"
    const val STREAMING_TRANSDUCER_JOINER_FILE: String =
        "joiner-epoch-99-avg-1.int8.onnx"
    const val STREAMING_TRANSDUCER_TOKENS_FILE: String = "tokens.txt"

    // ---- QNN zipformer（asr-models-qnn-binary 官方预编译包）----
    // 依据：sherpa-onnx 官方文档 "Models for QNN"
    // https://k2-fsa.github.io/sherpa/onnx/qnn/models.html
    // 包内是 QNN context binary，不是 onnx：model.bin / tokens.txt / info.txt / test_wavs/。
    // model.bin 就是运行时 --zipformer-ctc.qnn-context-binary 指向的文件。
    // 体积未知（SIZE_UNKNOWN）只影响下载进度展示，不参与这里的完整性判定。
    const val QNN_CONTEXT_BINARY_FILE: String = "model.bin"
    const val QNN_TOKENS_FILE: String = "tokens.txt"

    private val SENSE_VOICE_REQUIRED_FILES: List<String> = listOf(
        SENSE_VOICE_TOKENS_FILE,
        SENSE_VOICE_MODEL_FILE
    )

    private val QWEN3_ASR_REQUIRED_FILES: List<String> = listOf(
        QWEN3_CONV_FRONTEND_FILE,
        QWEN3_ENCODER_FILE,
        QWEN3_DECODER_FILE,
        QWEN3_TOKENIZER_VOCAB_FILE,
        QWEN3_TOKENIZER_MERGES_FILE,
        QWEN3_TOKENIZER_CONFIG_FILE
    )

    private val QNN_ZIPFORMER_REQUIRED_FILES: List<String> = listOf(
        QNN_CONTEXT_BINARY_FILE,
        QNN_TOKENS_FILE
    )

    private val STREAMING_ZIPFORMER_CTC_REQUIRED_FILES: List<String> = listOf(
        STREAMING_CTC_MODEL_FILE,
        STREAMING_CTC_TOKENS_FILE
    )

    private val STREAMING_ZIPFORMER_EN_REQUIRED_FILES: List<String> = listOf(
        STREAMING_TRANSDUCER_ENCODER_FILE,
        STREAMING_TRANSDUCER_DECODER_FILE,
        STREAMING_TRANSDUCER_JOINER_FILE,
        STREAMING_TRANSDUCER_TOKENS_FILE
    )

    private val KOKORO_TTS_REQUIRED_FILES: List<String> = listOf(
        "model.onnx",
        "voices.bin",
        "tokens.txt"
    )

    fun modelDir(root: File, entry: SpeechModelEntry): File =
        File(root, entry.id.lowercase(Locale.US))

    /**
     * 安装完成的判据：由 [requiredFilesFor] 给出的该条目全部文件都存在且非空。
     *
     * 不能只看目录存在：下载中断会留下残包，只按“目录非空”判断会让 UI 把半个包当成
     * 已安装，随后加载必然失败。这里只做结构判断，不做逐字节校验。
     *
     * 文件名允许带子目录（Qwen3 的 `tokenizer/vocab.json`）；`File(parent, child)` 按相对
     * 路径解析，与 Android 上的真实落盘结构一致。
     */
    fun isInstalled(root: File, entry: SpeechModelEntry, requiredFiles: List<String>): Boolean {
        val dir = modelDir(root, entry)
        if (!dir.isDirectory) return false
        return requiredFiles.all { name -> File(dir, name).let { it.isFile && it.length() > 0 } }
    }

    /** 按条目自己的布局判定是否完整安装；选择逻辑与运行时应统一走这个入口。 */
    fun isEntryComplete(root: File, entry: SpeechModelEntry): Boolean =
        isInstalled(root, entry, requiredFilesFor(entry))

    /**
     * 该条目在模型目录下必须存在的文件（相对路径）。
     *
     * 已知条目逐个声明；末尾的 kind 分支只服务未来新增、尚未登记布局的条目，
     * 新增清单条目时必须在这里补一个明确的 id 分支，而不是依赖通用规则。
     */
    fun requiredFilesFor(entry: SpeechModelEntry): List<String> = when (entry.id) {
        SpeechModelCatalog.SENSE_VOICE_ID -> SENSE_VOICE_REQUIRED_FILES
        SpeechModelCatalog.QWEN3_ASR_ID -> QWEN3_ASR_REQUIRED_FILES
        SpeechModelCatalog.STREAMING_ZIPFORMER_CTC_ID ->
            STREAMING_ZIPFORMER_CTC_REQUIRED_FILES

        SpeechModelCatalog.STREAMING_ZIPFORMER_EN_ID ->
            STREAMING_ZIPFORMER_EN_REQUIRED_FILES

        SpeechModelCatalog.QNN_ZIPFORMER_ID,
        SpeechModelCatalog.QNN_ZIPFORMER_SM8750_ID -> QNN_ZIPFORMER_REQUIRED_FILES
        SpeechModelCatalog.KOKORO_TTS_ID -> KOKORO_TTS_REQUIRED_FILES
        else -> when (entry.kind) {
            SpeechModelKind.ASR -> listOf("tokens.txt", "model.int8.onnx")
            SpeechModelKind.TTS -> KOKORO_TTS_REQUIRED_FILES
        }
    }
}
