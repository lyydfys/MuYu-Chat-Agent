package com.muyuchat.mca.speech

import com.muyuchat.core.modelstore.SpeechAsrTier
import com.muyuchat.core.modelstore.SpeechModelCatalog
import com.muyuchat.core.modelstore.SpeechModelEntry
import com.muyuchat.core.modelstore.SpeechModelInstallResult
import com.muyuchat.core.modelstore.SpeechModelKind

/** 一个模型在设置页要显示的状态行。 */
data class SpeechModelRow(
    val entry: SpeechModelEntry,
    val installed: Boolean,
    val bytes: Long,
    val fileCount: Int
)

/**
 * 设置页「语音」区块的全部可见状态，以及当前真正生效的引擎。
 *
 * 这是**投影**而不是存储：模型目录里有什么，就显示什么；一个模型都没装时，
 * 两个引擎都回落到系统实现，界面必须如实说“正在用系统语音”，而不是假装离线可用。
 * 因此这一层不持有任何“开关”，也不做机型判断。
 */
data class OfflineSpeechStatus(
    val asrRows: List<SpeechModelRow>,
    val ttsRows: List<SpeechModelRow>,
    val selectedTier: SpeechAsrTier,
    /** 真正会被使用的 ASR 模型；null 表示回落系统引擎。 */
    val activeAsr: SpeechModelEntry?,
    val asrTierExactMatch: Boolean,
    /** 真正会被使用的 TTS 模型；null 表示回落系统 TTS（含“已装但配置不完整”）。 */
    val activeTts: SpeechModelEntry?,
    /**
     * 真正会被「按住说话」使用的**流式** ASR 条目；null 表示没有可用流式模型。
     *
     * 与 [activeAsr] 分开：流式模型不进档位选择，也不参与松手后的整段识别；但它在装齐时
     * 会优先接走按住路径，因此设置页“正在使用的引擎”必须能说它，不能还写“系统语音”。
     */
    val activeStreamingAsr: SpeechModelEntry? = null,
    /**
     * 本次投影使用的语言偏好。
     *
     * 放在状态里而不是给 `project` 再加一个参数：同一个偏好同时决定“选了哪个模型”与
     * “卡片显示哪个语言”，分成两份必然出现自相矛盾的快照。设置页只读它。
     */
    val selectedLanguage: SpeechLanguage = SpeechLanguage.AUTO
) {
    /** 整段离线识别或流式识别任一可用，语音输入就不算回落系统。 */
    val usesOfflineAsr: Boolean get() = activeAsr != null || activeStreamingAsr != null
    val usesOfflineTts: Boolean get() = activeTts != null
    val hasAnyOfflineModel: Boolean get() = asrRows.any { it.installed } || ttsRows.any { it.installed }

    companion object {
        /**
         * 不传 TTS 运行时判定时的重载：`ttsUsable` 退化为“已安装即可用”。
         *
         * 保留这个两参数形式是为了既有调用点（尾随 lambda 绑定 `installed`）不改变含义；
         * 生产宿主必须用下面的三参数版本传真实判定。
         */
        fun from(
            tier: SpeechAsrTier,
            installed: (SpeechModelEntry) -> SpeechModelInstallResult?
        ): OfflineSpeechStatus = from(tier = tier, installed = installed, ttsUsable = null)

        /**
         * @param installed 由宿主给出（真实实现是 `SpeechModelInstaller::installedResult`），
         *   以便这一层保持纯函数、可单测。
         * @param ttsUsable 已安装的 TTS 条目**是否真的可以交给 native**（目录完整 + 已验证配置）。
         *   null 时退化为“已安装即可用”，只用于尚未接运行时的宿主/测试；
         *   生产宿主必须传真实判定，否则界面会把“装了但配置不完整”谎报成离线朗读可用。
         * @param qnn 本机 QNN/HTP 后端（[QnnSpeechRuntime.detect]）；null 表示没有可用后端，
         *   NPU 条目不会被选成生效引擎（但已安装状态照旧投影，设置页要能解释原因）。
         * @param preferredHtpArch 设备期望的 HTP 架构，仅用于把匹配的 NPU 变体排前面。
         * @param streamingUsable 已安装的流式条目**是否真的可以交给 `OnlineRecognizer`**
         *   （目录完整 + 本模块认识该布局）。null 时退化为“已安装即可用”，生产宿主必须传真实判定。
         * @param language 用户的语言偏好。`en`/`ja`/`ko`/`yue` 时中文专用条目（流式 zipformer-ctc、
         *   QNN zipformer-ctc）既不会被选成 [activeAsr]，也不会被投影成 [activeStreamingAsr]——
         *   否则卡片会声称一个一按键就因为语言被排除的模型正在生效。
         */
        fun from(
            tier: SpeechAsrTier,
            installed: (SpeechModelEntry) -> SpeechModelInstallResult?,
            ttsUsable: ((SpeechModelEntry) -> Boolean)?,
            qnn: QnnSpeechRuntime? = null,
            preferredHtpArch: Int? = null,
            streamingUsable: ((SpeechModelEntry) -> Boolean)? = null,
            language: SpeechLanguage = SpeechLanguage.AUTO
        ): OfflineSpeechStatus {
            val asrEntries = SpeechModelCatalog.entries.filter { it.kind == SpeechModelKind.ASR }
            val ttsEntries = SpeechModelCatalog.entries.filter { it.kind == SpeechModelKind.TTS }

            val asrRows = asrEntries.map { entry ->
                val result = installed(entry)
                SpeechModelRow(entry, result != null, result?.bytes ?: 0L, result?.fileCount ?: 0)
            }
            val ttsRows = ttsEntries.map { entry ->
                val result = installed(entry)
                SpeechModelRow(entry, result != null, result?.bytes ?: 0L, result?.fileCount ?: 0)
            }

            val decision = OfflineAsrSelection.decide(
                tier = tier,
                installed = { entry -> installed(entry) != null },
                qnn = qnn,
                preferredHtpArch = preferredHtpArch,
                language = language
            )
            // 与朗读运行时同源：不确定“能不能真的加载”就不声称离线朗读，界面与实际能力一致。
            val activeTts = ttsEntries.firstOrNull { entry ->
                installed(entry) != null && (ttsUsable?.invoke(entry) ?: true)
            }
            // 流式条目单独投影：它接管按住路径，但不属于档位/整段识别选择。
            // 选择规则与按键路径共用 StreamingAsrSelection（语言精确匹配 > auto 体积最小 >
            // 其它），语言排除写在这里而不是只藏在 streamingUsable 回调里：退化路径
            // （streamingUsable == null，例如未接运行时的宿主）也必须与生产选择一致。
            val streamingDecision = StreamingAsrSelection.decide(
                language = language,
                isInstalled = { entry -> installed(entry) != null },
                isUsable = { entry ->
                    installed(entry) != null && (streamingUsable?.invoke(entry) ?: true)
                }
            )
            val activeStreaming = (streamingDecision as? StreamingAsrDecision.Selected)?.entry

            return OfflineSpeechStatus(
                asrRows = asrRows,
                ttsRows = ttsRows,
                selectedTier = tier,
                activeAsr = decision.entry,
                asrTierExactMatch = decision.exactTierMatch,
                activeTts = activeTts,
                activeStreamingAsr = activeStreaming,
                selectedLanguage = language
            )
        }
    }
}
