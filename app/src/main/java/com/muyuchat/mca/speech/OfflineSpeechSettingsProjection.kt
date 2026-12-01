package com.muyuchat.mca.speech

import com.muyuchat.core.modelstore.SpeechAsrTier
import com.muyuchat.core.modelstore.SpeechModelCatalog
import com.muyuchat.core.modelstore.SpeechModelEntry
import com.muyuchat.feature.settings.SettingsSpeechLanguageOptionUiState
import com.muyuchat.feature.settings.SettingsSpeechModelRowState
import com.muyuchat.feature.settings.SettingsSpeechModelsUiState
import com.muyuchat.feature.settings.SettingsSpeechTierOptionUiState
import com.muyuchat.feature.settings.SettingsSpeechVoiceGroupUiState
import com.muyuchat.feature.settings.SettingsSpeechVoiceOptionUiState

/**
 * 把 [OfflineSpeechStatus] 投影成设置页要渲染的行。
 *
 * 放在 `:app` 而不是 `feature:settings`：行里的体积文案、引擎描述、告警语都要用到
 * 真实的设备状态与产品口径，这些属于宿主；设置模块只拿结果排版。
 *
 * 三条不能违反的规则：
 * 1. 未安装的行显示**清单体积**（让用户知道要下多大），已安装的行显示**磁盘真实体积**；
 * 2. 一个都没装时 [SettingsSpeechModelsUiState.activeEngineText] 必须是“系统语音”，
 *    不能让界面暗示离线已就绪；
 * 3. 档位未生效时要给出可见告警，而不是静默用别的模型。
 *
 * 2026-11-27 SP-QNN-3：QNN/NPU 条目可以下载、安装并显示“已安装”。当前工作区的 sherpa-onnx
 * 已按 `SHERPA_ONNX_ENABLE_QNN=ON` 自建，NPU 条目在“文件齐全 + 后端可用”时**真的**成为生效
 * 引擎；若本机没有可用后端（运行库缺失，或安装包的 native 未编入 QNN），这里必须把原因投影
 * 成可见文案，避免用户装了 265 MB 的 QNN 包却只看到“没生效”而无解释。
 */
object OfflineSpeechSettingsProjection {

    fun project(
        status: OfflineSpeechStatus,
        copy: Copy,
        busyModelId: String? = null,
        /** 下载进度百分比（0..100）；null 表示未知/不适用，卡片只显示“下载中”。 */
        busyProgressPercent: Int? = null,
        /**
         * 档位控件的两个标签（由 `:app` 的 `R.string` 解析后传入）。
         *
         * null = 宿主没接档位入口，卡片不出现控件，与接线前的界面一致。选中态不读标签，
         * 由 [OfflineSpeechStatus.selectedTier] 投影，避免“文案被当作判断依据”。
         */
        tierLabels: TierLabels? = null,
        /** 本机 QNN/HTP 后端；null 表示没有可用后端。 */
        qnn: QnnSpeechRuntime? = null,
        /**
         * 音色选择区的标签（由 `:app` 的 `R.string` 解析后传入）。
         *
         * null = 宿主没接音色入口，卡片不出现音色区；与档位参数同一模式，设置模块只画控件、
         * 不新增中文文案（因此 `settings-surface.golden.txt` 不因本功能改动）。
         */
        voiceLabels: VoiceLabels? = null,
        /** 当前持久化的音色（sherpa `sid`）；无效值回落官方默认 `zf_001`（sid 3）。 */
        selectedVoiceId: Int = KokoroVoices.DEFAULT_SPEAKER_ID,
        /** 试听按钮是否可用（生产为 true；没有朗读端口的宿主隐藏按钮，避免死按钮）。 */
        voicePreviewEnabled: Boolean = false,
        /**
         * 识别语言选择区的标签（由 `:app` 的 `R.string` 解析后传入）。
         *
         * null = 宿主没接语言入口，卡片不出现语言区（与接线前一致）。设置模块只画 chip、
         * 不新增中文字面量，`settings-surface.golden.txt` 因此不因本功能改动。
         */
        languageLabels: LanguageLabels? = null
    ): SettingsSpeechModelsUiState {
        val rows = (status.asrRows + status.ttsRows).map { row ->
            val installedBytes = row.bytes
            val sizeText = when {
                row.installed && installedBytes > 0 ->
                    copy.installedPrefix + " " +
                        (SpeechModelCatalog.formatSize(installedBytes) ?: copy.unknownSize)
                else -> SpeechModelCatalog.formatSize(row.entry.sizeBytes)
                    ?: copy.unknownSize
            }
            SettingsSpeechModelRowState(
                id = row.entry.id,
                title = row.entry.displayName,
                sizeText = sizeText,
                installed = row.installed
            )
        }

        // 按住说话优先用流式模型（端口顺序：流式 → 整段离线 → 系统），所以“正在使用”要先说它；
        // 没有流式模型时下面的文案与接线前逐字一致。
        val streamingAsr = status.activeStreamingAsr
        val activeEngine = when {
            streamingAsr != null && status.activeTts != null ->
                copy.offlineBothPrefix + " " + streamingAsr.displayName + " / " +
                    status.activeTts.displayName
            streamingAsr != null ->
                copy.offlineAsrPrefix + " " + streamingAsr.displayName
            status.activeAsr != null && status.activeTts != null ->
                copy.offlineBothPrefix + " " + status.activeAsr.displayName + " / " + status.activeTts.displayName
            status.activeAsr != null -> copy.offlineAsrPrefix + " " + status.activeAsr.displayName
            status.activeTts != null -> copy.offlineTtsPrefix + " " + status.activeTts.displayName
            else -> copy.systemEngine
        }

        val warning = buildList {
            // 流式模型接管按住路径时，整段识别的档位回退不再“正在使用”——再报“当前使用 X”
            // 会与上面点名流式模型的生效引擎文案自相矛盾；这里不再制造这条噪音。
            if (status.activeStreamingAsr == null &&
                !status.asrTierExactMatch &&
                status.activeAsr != null
            ) {
                add(copy.tierFallbackWarning + " " + status.activeAsr.displayName)
            }
            // NPU/QNN 行“已安装但当前运行时无法启动”：只陈述“本机没有可用 QNN 后端”这个事实，
            // 不按机型/芯片拒绝，也不把已安装的 QNN 模型谎报成生效引擎。
            val npuInstalledButNotLaunchable = status.asrRows.any { row ->
                row.installed &&
                    !OfflineAsrRuntimeCapability.canLaunch(row.entry.transport, qnn)
            }
            if (npuInstalledButNotLaunchable) add(copy.npuUnavailableNote)
        }.joinToString(separator = "\n").takeIf { it.isNotBlank() }

        val tierOptions = tierLabels?.let { labels ->
            listOf(
                SettingsSpeechTierOptionUiState(
                    id = SpeechAsrTier.FAST.wireName,
                    label = labels.fast,
                    selected = status.selectedTier == SpeechAsrTier.FAST
                ),
                SettingsSpeechTierOptionUiState(
                    id = SpeechAsrTier.ACCURATE.wireName,
                    label = labels.accurate,
                    selected = status.selectedTier == SpeechAsrTier.ACCURATE
                )
            )
        } ?: emptyList()

        // 音色区只在 Kokoro **已安装**时出现：没装模型却让用户选音色，等于承诺一个用不上的能力。
        // 已装但配置不完整时仍出现（模型行如实显示已安装），朗读会在运行时回落系统 TTS。
        val resolvedVoiceId = KokoroVoices.resolve(selectedVoiceId)
        val kokoroInstalled = status.ttsRows.any { row ->
            row.installed && row.entry.id == SpeechModelCatalog.KOKORO_TTS_ID
        }
        val voiceGroups = if (voiceLabels != null && kokoroInstalled) {
            voiceGroupsOf(voiceLabels, resolvedVoiceId)
        } else {
            emptyList()
        }
        val voiceVisible = voiceGroups.isNotEmpty()
        val selectedVoiceName = KokoroVoices.name(resolvedVoiceId)
        val selectedVoiceGroup = KokoroVoices.groupOf(resolvedVoiceId)
        val currentVoiceText = if (voiceVisible && voiceLabels != null &&
            selectedVoiceName != null && selectedVoiceGroup != null
        ) {
            voiceLabels.currentFormat.format(
                groupLabel(selectedVoiceGroup, voiceLabels),
                selectedVoiceName
            )
        } else {
            ""
        }

        // 语言区与音色区同一条可见性规则：没有安装任何离线模型时不出现。
        // 一个都没装时语音输入本来就跟随系统，让用户选一个当前不可能生效的语言等于空承诺。
        val languageOptions = if (languageLabels != null && status.hasAnyOfflineModel) {
            languageOptionsOf(languageLabels, status.selectedLanguage)
        } else {
            emptyList()
        }
        val languageVisible = languageOptions.isNotEmpty()
        val currentLanguageText = if (languageVisible && languageLabels != null) {
            currentLanguageTextOf(status, languageLabels)
        } else {
            ""
        }

        return SettingsSpeechModelsUiState(
            rows = rows,
            activeEngineText = activeEngine,
            tierWarningText = warning,
            busyModelId = busyModelId,
            busyProgressPercent = busyProgressPercent,
            selectedTier = status.selectedTier.wireName,
            tierOptions = tierOptions,
            languageTitle = if (languageVisible) languageLabels?.title.orEmpty() else "",
            selectedLanguage = status.selectedLanguage.wireName,
            languageOptions = languageOptions,
            currentLanguageText = currentLanguageText,
            voiceTitle = if (voiceVisible) voiceLabels?.title.orEmpty() else "",
            currentVoiceText = currentVoiceText,
            voicePreviewLabel = if (voiceVisible && voicePreviewEnabled) {
                voiceLabels?.preview.orEmpty()
            } else {
                ""
            },
            voicePreviewEnabled = voiceVisible && voicePreviewEnabled,
            voiceGroups = voiceGroups
        )
    }

    /**
     * 语言 chip 的稳定 id 就是 `SpeechLanguage.wireName`（[SpeechLanguagePreference.toWire]）。
     *
     * 顺序固定为 自动 → 中文 → English → 日本語 → 한국어 → 粵語：与需求一致，也让界面在
     * 语言扩展时不至于把用户最常用的 `auto` 排到最后。被点中的 id 由宿主解析回枚举，
     * 本层不猜字符串含义；标签也由宿主传入，设置模块不加字面量。
     */
    private fun languageOptionsOf(
        labels: LanguageLabels,
        selected: SpeechLanguage
    ): List<SettingsSpeechLanguageOptionUiState> =
        LANGUAGE_CHIP_ORDER.map { language ->
            SettingsSpeechLanguageOptionUiState(
                id = language.wireName,
                label = languageLabel(language, labels),
                selected = selected == language
            )
        }

    /**
     * chip 展示顺序。用枚举本身而不是手写字符串，保证「界面上能选的语言」与
     * 「持久化/解码认识的 wireName」是同一份清单；新增语言时这里与 [languageLabel] 会同时
     * 被编译器要求补齐。
     */
    private val LANGUAGE_CHIP_ORDER: List<SpeechLanguage> = listOf(
        SpeechLanguage.AUTO,
        SpeechLanguage.CHINESE,
        SpeechLanguage.ENGLISH,
        SpeechLanguage.JAPANESE,
        SpeechLanguage.KOREAN,
        SpeechLanguage.CANTONESE
    )

    /** 语言偏好 → 宿主提供的可见标签（`auto`/中文/English/日本語/한국어/粵語）。 */
    private fun languageLabel(language: SpeechLanguage, labels: LanguageLabels): String =
        when (language) {
            SpeechLanguage.AUTO -> labels.auto
            SpeechLanguage.CHINESE -> labels.chinese
            SpeechLanguage.ENGLISH -> labels.english
            SpeechLanguage.JAPANESE -> labels.japanese
            SpeechLanguage.KOREAN -> labels.korean
            SpeechLanguage.CANTONESE -> labels.cantonese
        }

    /**
     * 卡片上“当前生效语言”的一句话。
     *
     * 三条不能违反的规则：
     * 1. **引擎顺序与 [activeEngineText] 一致**：按住说话先看流式模型，再看整段模型；
     *    语言文案不能点名一个引擎文本没提到的模型。
     * 2. **Qwen3-ASR 没有语言学提示入口**（配置与 native 均无 language 字段）：它永远自动
     *    判定语种。偏好是 zh/en/ja/ko/yue 时如实写“自动判定（该模型没有语言提示入口）”，
     *    不伪造“English 已生效”。
     * 3. 没有任何离线 ASR 引擎生效（含 en/ja/ko/yue 偏好把中文专用模型全部排除之后）→ 跟随系统，
     *    而不是显示一个离线模型不会遵守的偏好。
     */
    private fun currentLanguageTextOf(
        status: OfflineSpeechStatus,
        labels: LanguageLabels
    ): String {
        val engineEntry = status.activeStreamingAsr ?: status.activeAsr
            ?: return labels.currentFormat.format(labels.followSystem)
        if (engineEntry.id == SpeechModelCatalog.QWEN3_ASR_ID) {
            return labels.currentFormat.format(labels.autoDetected)
        }
        return labels.currentFormat.format(languageLabel(status.selectedLanguage, labels))
    }

    /**
     * 官方音色按语言分组；只产出**非空**分组，避免界面上出现一个没有音色的空标题。
     *
     * 分组顺序按需求固定为中文女声 → 中文男声 → 英文女声 → 英文男声 → 其它。英文男声 / 其它
     * 在当前模型中为空（官方 `af`/`bf` 都是女声），保留位置是为了模型扩展时不用改 UI。
     */
    private fun voiceGroupsOf(
        labels: VoiceLabels,
        selectedVoiceId: Int
    ): List<SettingsSpeechVoiceGroupUiState> {
        val candidates = listOf(
            KokoroVoices.Group.CHINESE_FEMALE to KokoroVoices.CHINESE_FEMALE.toList(),
            KokoroVoices.Group.CHINESE_MALE to KokoroVoices.CHINESE_MALE.toList(),
            KokoroVoices.Group.ENGLISH_FEMALE to KokoroVoices.ENGLISH.toList(),
            KokoroVoices.Group.ENGLISH_MALE to emptyList(),
            KokoroVoices.Group.OTHER to emptyList()
        )
        return candidates.mapNotNull { (group, ids) ->
            if (ids.isEmpty()) return@mapNotNull null
            SettingsSpeechVoiceGroupUiState(
                label = groupLabel(group, labels),
                voices = ids.map { id ->
                    SettingsSpeechVoiceOptionUiState(
                        id = id.toString(),
                        // 官方 sid→name 对照（`zf_001` / `zm_009` …）；没有名字的合法 id 用数字兜底。
                        label = KokoroVoices.name(id) ?: id.toString(),
                        selected = id == selectedVoiceId
                    )
                }
            )
        }
    }

    private fun groupLabel(group: KokoroVoices.Group, labels: VoiceLabels): String =
        when (group) {
            KokoroVoices.Group.CHINESE_FEMALE -> labels.chineseFemale
            KokoroVoices.Group.CHINESE_MALE -> labels.chineseMale
            KokoroVoices.Group.ENGLISH_FEMALE -> labels.englishFemale
            KokoroVoices.Group.ENGLISH_MALE -> labels.englishMale
            KokoroVoices.Group.OTHER -> labels.other
        }

    /**
     * 识别语言选择区的文案；与 [TierLabels] 同理，全部由 `:app` 资源解析后传入。
     *
     * [currentFormat] 带一个占位符（语言标签或“跟随系统”/“自动判定”说明），由本层格式化后
     * 作为 [SettingsSpeechModelsUiState.currentLanguageText] 交给设置模块。
     */
    data class LanguageLabels(
        val title: String,
        val auto: String,
        val chinese: String,
        val english: String,
        val japanese: String,
        val korean: String,
        val cantonese: String,
        val currentFormat: String,
        val followSystem: String,
        /** Qwen3-ASR 没有语言提示入口时的如实说明，用于 [currentFormat] 的占位符。 */
        val autoDetected: String
    )

    /** 档位控件标签；由 `:app` 的资源解析后传入，设置模块不新增字面量。 */
    data class TierLabels(
        val fast: String,
        val accurate: String
    )

    /**
     * 音色选择区文案；与 [TierLabels] 同理，全部由 `:app` 资源解析后传入。
     *
     * [currentFormat] 是带两个占位符的整句（分组名 + 官方音色名，如「中文女声 zf_001」），
     * 由本层格式化后作为 [SettingsSpeechModelsUiState.currentVoiceText] 交给设置模块；
     * 设置模块只渲染结果，不拼文案。
     */
    data class VoiceLabels(
        val title: String,
        val currentFormat: String,
        val preview: String,
        val chineseFemale: String,
        val chineseMale: String,
        val englishFemale: String,
        val englishMale: String,
        val other: String
    )

    /**
     * 文案由宿主提供。
     *
     * 用数据类而不是散落的字符串常量，是为了让“漏了一个文案”变成编译期错误；这些都是
     * 用户会直接读到的句子，静默回落到空串会让界面出现空白行。
     */
    data class Copy(
        val systemEngine: String,
        val offlineAsrPrefix: String,
        val offlineTtsPrefix: String,
        val offlineBothPrefix: String,
        val installedPrefix: String,
        val tierFallbackWarning: String,
        /** 已安装 QNN/NPU 条目但当前安装包没有 QNN 后端时显示的如实说明。 */
        val npuUnavailableNote: String,
        val unknownSize: String,
        val cardTitle: String,
        val emptyHint: String,
        val downloadLabel: String,
        val deleteLabel: String,
        val busyLabel: String
    )

    /** 只有 TTS/ASR 之一可用时，另半边如实写成“系统”。 */
    fun engineDescription(entry: SpeechModelEntry?) = entry?.displayName
}
