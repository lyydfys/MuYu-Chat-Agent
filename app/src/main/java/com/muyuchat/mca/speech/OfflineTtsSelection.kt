package com.muyuchat.mca.speech

import com.muyuchat.core.modelstore.SpeechModelCatalog
import com.muyuchat.core.modelstore.SpeechModelEntry
import com.muyuchat.core.modelstore.SpeechModelKind
import com.muyuchat.core.modelstore.SpeechModelStorage
import java.io.File

/**
 * 「当前该用哪个离线朗读模型」的**唯一决策点**，判据与 `OfflineAsrSelection` 同构。
 *
 * 1. 模型目录完整：`model.onnx` / `voices.bin` / `tokens.txt` 存在且非空（是否“算已安装”由调用方
 *    传入，生产实现是 [SpeechModelStorage.isInstalled] 或 `SpeechModelInstaller::installedResult`）；
 * 2. 该条目有**本模块验证过**的 sherpa 配置（[verifiedIds]，目前只有 Kokoro）；
 * 3. 配置需要的辅助输入（`dict`、`lexicon`）也必须真的在盘上——`espeak-ng-data` 与 `lang`
 *    在 sherpa-onnx v2.0.3 已被忽略（语言由 lexicon 决定，见验证文档 §14），不再作为判据；
 *    把不存在的路径交给 native 配置不是“猜”，是拿进程去赌；
 * 4. 任何异常、未验证条目、残缺目录一律返回 `null`，调用方**原样**回落系统 TTS。
 *
 * 全程不检查机型/芯片：唯一判据是“文件在不在、配置验没验过”。
 *
 * 与 ASR 的差异：ASR 的“档位”是用户偏好，所以选择分两步（先档位、再回退）；
 * TTS 目前只有一个模型，没有档位，因此「选择」=「唯一已验证条目是否真的可用」。
 * 结构仍保持两步（[OfflineTtsSelection.decide] + [OfflineTtsLaunchPlan.planFor]），
 * 这样以后新增 TTS 条目时，未验证条目不会因为“文件存在”就被当成可用。
 */
object OfflineTtsSelection {

    /**
     * 有已验证 sherpa 配置的模型 id。
     *
     * 新条目必须先在真机验证过 `model / voices / tokens / dataDir / dictDir / lexicon / lang`
     * 这组路径语义，再放进这个集合；不在集合里的条目一律回落系统 TTS，绝不猜配置。
     */
    internal val verifiedIds: Set<String> = setOf(SpeechModelCatalog.KOKORO_TTS_ID)

    /** 选择结果；[entry] 为 null 表示回落系统 TTS（未安装、目录残缺或条目未验证）。 */
    data class Decision(
        val entry: SpeechModelEntry?,
        /** 盘上存在的 TTS 条目（供设置页说明“还装了哪些”）；与 [entry] 不同，它不代表可用。 */
        val installedTts: List<SpeechModelEntry>
    ) {
        val usesOffline: Boolean get() = entry != null
    }

    /**
     * 在 [entries] 中挑出“已安装 **且** 配置已验证”的 TTS 条目。
     *
     * @param installed 由调用方判定（生产实现读磁盘）；这一层不碰文件系统，保持可测。
     * @param entries 默认是内置清单；单测用它可以注入“未验证条目”，证明不会被误选。
     */
    fun decide(
        installed: (SpeechModelEntry) -> Boolean,
        entries: List<SpeechModelEntry> = SpeechModelCatalog.entries
    ): Decision {
        val ttsEntries = entries.filter { it.kind == SpeechModelKind.TTS }
        val installedTts = ttsEntries.filter(installed)
        val verified = installedTts.firstOrNull { it.id in verifiedIds }
        return Decision(entry = verified, installedTts = installedTts)
    }
}

/**
 * 一次离线朗读需要的参数。只有“文件真的在盘上、且本模块知道怎么配”的模型才会产出它。
 *
 * **语言不由参数开关决定。** sherpa-onnx v2.0.3 起 `--kokoro-lang` 与 `--kokoro-data-dir`
 * 已被忽略（官方警告原文见 `docs/verification/offline-speech-phase-2-2026-11-27.md` §14）：
 * 语言由传进去的 lexicon 文件决定，本模型同时给 `lexicon-us-en.txt` 与 `lexicon-zh.txt`，
 * 因此中文/英文都可用。计划里不再携带 `lang` / `espeak-ng-data` 路径，避免后来者以为
 * 改这两个值能切换语言。
 *
 * 放在 `:app` 而不是 `core:modelstore`：这是运行时选择，不是清单数据；纯函数部分可被单测
 * 直接覆盖，真正碰 native 的只有 `OfflineTtsSpeaker`。
 */
internal data class OfflineTtsPlan(
    val modelPath: String,
    val voicesPath: String,
    val tokensPath: String,
    val dictDirPath: String,
    /** 决定语言的唯一输入：中文 `lexicon-zh.txt` + 英文 `lexicon-us-en.txt`。 */
    val lexiconPaths: List<String>,
    /**
     * 音色 id（sherpa `generate` 的 `sid`）。由宿主配置，生产默认 [KokoroVoices.DEFAULT_SPEAKER_ID]，
     * 越界/无效值在 [OfflineTtsLaunchPlan.planFor] 里统一归一化，绝不把无效 id 交给 native。
     */
    val speakerId: Int,
    val threads: Int
) {
    /**
     * 除音色外的加载参数是否完全一致。
     *
     * **为什么需要它**：`sid` 只是 `generate()` 的参数，与 native 引擎的加载无关。用户切音色
     * 后，`OfflineTtsSpeaker` 若按整份 plan 相等去判定“配置变了”，会释放并重新加载几百 MB 的
     * 权重——切一次音色等一次加载，且与“下一次朗读生效”的要求相反。这里把“需要重载的输入”
     * 与“每次生成才用的输入（speakerId）”分开。
     */
    fun hasSameNativeConfig(other: OfflineTtsPlan): Boolean =
        modelPath == other.modelPath &&
            voicesPath == other.voicesPath &&
            tokensPath == other.tokensPath &&
            dictDirPath == other.dictDirPath &&
            lexiconPaths == other.lexiconPaths &&
            threads == other.threads
}

/**
 * Kokoro multi-lang v1.1 的 sherpa 配置与文件判定。
 *
 * 这套路径语义已在 x86_64 模拟器真机跑通（`KokoroTtsProbeActivity`，见
 * `docs/verification/offline-speech-phase-2-2026-11-27.md` §10.3）：
 * 24 kHz、103 音色、RTF≈0.97。**换配置（尤其是 `lexicon`/音色 id）必须重新出证据**。
 *
 * 语言不是配置参数：sherpa-onnx v2.0.3 已忽略 `--kokoro-lang` 与 `--kokoro-data-dir`
 * （官方警告见验证文档 §14），语言由 [LEXICON_FILES] 决定（中文 `lexicon-zh.txt` +
 * 英文 `lexicon-us-en.txt`，两者都在官方包里）。因此计划里不携带 `lang` / `espeak-ng-data`。
 *
 * 音色（`sid`）本身可配置：默认值 [KokoroVoices.DEFAULT_SPEAKER_ID]（官方映射里的中文女声
 * `zf_001`），依据与中文区间见 [KokoroVoices]。注意：历史探针只验证过 `sid=0` 能出声；
 * 默认音色改成 `zf_001` 后的中文听感**没有设备证据**（NOT_RUN），见验证文档。
 *
 * 返回 null 的每一种情况都必须回落系统 TTS，绝不能带着半套配置去初始化 native：
 * Kotlin 构造函数在 `assetManager == null` 时走 `newFromFile`，读不到文件时 native 会 abort
 * （进程无声消失，没有 Java FATAL），所以“先确认文件齐全”是硬约束而不是优化。
 */
internal object OfflineTtsLaunchPlan {

    /** 与 [SpeechModelStorage.requiredFilesFor] 的 TTS 分支必须一致（单测守着）。 */
    const val MODEL_FILE: String = "model.onnx"
    const val VOICES_FILE: String = "voices.bin"
    const val TOKENS_FILE: String = "tokens.txt"

    /**
     * 中文分词与中英词典；官方 multi-lang 包自带，手工半装目录可能缺。
     *
     * 注意 `espeak-ng-data` 已不再是配置输入：v2.0.3 的 `--kokoro-data-dir` 被忽略，
     * 语言由下面的 [LEXICON_FILES] 决定（见验证文档 §14 的官方警告）。
     */
    const val DICT_DIR: String = "dict"
    val LEXICON_FILES: List<String> = listOf("lexicon-us-en.txt", "lexicon-zh.txt")

    /** 默认音色：官方映射里的中文女声 `zf_001`；依据见 [KokoroVoices]。 */
    const val DEFAULT_SPEAKER_ID: Int = KokoroVoices.DEFAULT_SPEAKER_ID

    /** 与探针一致：2 线程。 */
    const val THREADS: Int = 2

    fun planFor(
        decision: OfflineTtsSelection.Decision,
        root: File,
        speakerId: Int = DEFAULT_SPEAKER_ID
    ): OfflineTtsPlan? = planFor(decision.entry, root, speakerId)

    /**
     * 单个条目是否真的可以交给 native（含配置输入齐全）。设置页状态与朗读运行时共用。
     *
     * @param entry null = 没有已安装模型；非 TTS / 未验证条目同样返回 null。
     * @param speakerId 宿主配置的音色；无效值统一归一化为 [DEFAULT_SPEAKER_ID]（见 [KokoroVoices.resolve]）。
     */
    fun planFor(
        entry: SpeechModelEntry?,
        root: File,
        speakerId: Int = DEFAULT_SPEAKER_ID
    ): OfflineTtsPlan? {
        if (entry == null) return null
        if (entry.kind != SpeechModelKind.TTS) return null
        if (entry.id !in OfflineTtsSelection.verifiedIds) return null

        val directory = SpeechModelStorage.modelDir(root, entry)
        val required = SpeechModelStorage.requiredFilesFor(entry)
        if (!required.containsAll(listOf(MODEL_FILE, VOICES_FILE, TOKENS_FILE))) return null
        if (required.any { !isNonEmptyFile(File(directory, it)) }) return null

        // 已验证配置的辅助输入：缺任何一项都说明这个目录不是官方产物，不能交给 native。
        // 注意不再检查 espeak-ng-data：sherpa-onnx v2.0.3 已忽略 --kokoro-data-dir，语言由
        // lexicon 决定（官方警告见验证文档 §14）。
        if (!File(directory, DICT_DIR).isDirectory) return null
        val lexicon = LEXICON_FILES.map { File(directory, it) }
        if (lexicon.any { !isNonEmptyFile(it) }) return null

        return OfflineTtsPlan(
            modelPath = File(directory, MODEL_FILE).absolutePath,
            voicesPath = File(directory, VOICES_FILE).absolutePath,
            tokensPath = File(directory, TOKENS_FILE).absolutePath,
            dictDirPath = File(directory, DICT_DIR).absolutePath,
            lexiconPaths = lexicon.map { it.absolutePath },
            speakerId = KokoroVoices.resolve(speakerId),
            threads = THREADS
        )
    }

    private fun isNonEmptyFile(file: File): Boolean = file.isFile && file.length() > 0L
}
