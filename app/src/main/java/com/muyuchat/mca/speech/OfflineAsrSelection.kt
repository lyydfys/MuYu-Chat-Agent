package com.muyuchat.mca.speech

import com.muyuchat.core.modelstore.SpeechAsrTier
import com.muyuchat.core.modelstore.SpeechModelCatalog
import com.muyuchat.core.modelstore.SpeechModelEntry
import com.muyuchat.core.modelstore.SpeechModelKind
import com.muyuchat.core.modelstore.SpeechModelStorage
import com.muyuchat.core.modelstore.SpeechRuntimeTransport
import java.io.File

/**
 * 「当前该用哪个离线语音模型」的**唯一决策点**。
 *
 * 拆成纯函数是为了能离线覆盖：真机验证只能证明“某一次跑通”，
 * 而选择逻辑的边界（用户选高精度但只装了快速模型、只装了 NPU 变体、什么都没装）
 * 恰恰是回归里最容易坏、又最不容易在真机上碰到的部分。
 *
 * 规则按优先级排列：
 * 1. 用户选的档位对应的模型（在其档位内，可用时优先 NPU 变体——这是“推荐排序”，不是放行）；
 * 2. 任何**已安装且当前运行时真的能启动**的 ASR 模型（档位回退，而不是让功能直接消失）；
 * 3. 都没有 → `null`，调用方回落到系统引擎。
 *
 * “能启动”由 [OfflineAsrRuntimeCapability] 决定：CPU 恒可用；NPU 需要真实的
 * [QnnSpeechRuntime]（运行库在盘 + 随包 native 真的编入了 QNN）。这里**不看机型/芯片**；
 * [preferredHtpArch] 仅用于把预编译架构匹配的变体排前面（推荐），架构未知时按清单顺序，
 * 绝不因此拒绝某个变体——真实成败由 native 加载/执行给出。
 *
 * 2026-11-28 SP-MULTILANG：新增 [language]。`en`/`ja`/`ko`/`yue` 偏好下**中文专用条目
 * （含 QNN zipformer-ctc）**不进入候选（判据同 [SpeechLanguage.acceptsScope]）：否则用户明明
 * 选了外语，FAST 档的 `zipformer-ctc-zh` 仍会被选成生效引擎并把这些音频识别成垃圾。
 * 放行/排除只读条目自己的
 * [SpeechModelEntry.languageScope]，与机型、芯片、HTP 架构无关。
 */
object OfflineAsrSelection {

    data class Decision(
        /** 选中的模型；null 表示没装任何离线模型，应回落到系统引擎。 */
        val entry: SpeechModelEntry?,
        /** 是否精确命中了用户选的档位（false 表示发生了档位回退）。 */
        val exactTierMatch: Boolean,
        /** 可选的已安装 ASR 模型，供设置页展示“还装了哪些”。 */
        val installedAsr: List<SpeechModelEntry>
    ) {
        val usesOffline: Boolean get() = entry != null
    }

    /**
     * 生产路径用的重载：`已安装` 的判据统一走 [SpeechModelStorage.isEntryComplete]，
     * 即“该条目自己的文件布局是否齐全”。不要在调用方另写一套文件名规则 —— Qwen3-ASR
     * 是 conv/encoder/decoder 三段式，和 SenseVoice 不同。
     */
    fun decide(
        tier: SpeechAsrTier,
        root: File,
        qnn: QnnSpeechRuntime? = null,
        preferredHtpArch: Int? = null,
        language: SpeechLanguage = SpeechLanguage.AUTO
    ): Decision = decide(
        tier = tier,
        installed = { entry -> SpeechModelStorage.isEntryComplete(root, entry) },
        qnn = qnn,
        preferredHtpArch = preferredHtpArch,
        language = language
    )

    fun decide(
        tier: SpeechAsrTier,
        installed: (SpeechModelEntry) -> Boolean,
        qnn: QnnSpeechRuntime? = null,
        preferredHtpArch: Int? = null,
        language: SpeechLanguage = SpeechLanguage.AUTO
    ): Decision {
        // 流式条目**不参与**这次选择：它属于「按住期间的流式识别」另一条决策（`StreamingAsrRuntime`）。
        // 把它混进来会让“装了流式模型”改变松手后整段识别的默认模型，也就破坏了
        // 「未安装流式模型时行为完全等价于现状」这条硬约束。
        val asrEntries = SpeechModelCatalog.entries.filter {
            it.kind == SpeechModelKind.ASR && !it.streaming
        }
        val installedAsr = asrEntries.filter(installed)
        val launchable = installedAsr
            // 语种与“能不能启动”是两条独立门槛：先按语言偏好排除中文专用模型，
            // 再按运行时后端排除启动不了的条目。已安装状态仍保留在 installedAsr 供界面展示。
            .filter { entry -> language.acceptsScope(entry.languageScope) }
            .filter { entry -> OfflineAsrRuntimeCapability.canLaunch(entry.transport, qnn) }
            .sortedWith(ranking(preferredHtpArch))

        val tierModel = launchable.firstOrNull { it.asrTier == tier }
        if (tierModel != null) {
            return Decision(tierModel, exactTierMatch = true, installedAsr = installedAsr)
        }

        // 档位回退：装了别的、且当前运行时能启动的 ASR 就先把它用起来，而不是让语音入口失效。
        // NPU 变体只在“本机后端真的可用”时进入候选（见 OfflineAsrRuntimeCapability）；
        // 装齐了文件但没有后端的 NPU 条目仍然留在 installedAsr 里，供设置页如实展示。
        val fallback = launchable
            .firstOrNull()

        return Decision(fallback, exactTierMatch = false, installedAsr = installedAsr)
    }

    /**
     * 排序规则（只影响“先试哪个”，不影响“能不能试”）：
     * 1. 档位 FAST 先于 ACCURATE（回退时更小更快的那份先上）；
     * 2. 预编译架构与设备期望架构一致的变体优先；
     * 3. NPU 变体优先于 CPU 模型（用户显式装了 NPU 包时应当用它）；
     * 4. 其余按清单顺序（稳定、可解释）。
     */
    private fun ranking(preferredHtpArch: Int?): Comparator<SpeechModelEntry> =
        compareBy<SpeechModelEntry>(
            { if (it.asrTier == SpeechAsrTier.FAST) 0 else 1 },
            { if (preferredHtpArch != null && it.qnnHtpArch == preferredHtpArch) 0 else 1 },
            { if (it.transport == SpeechRuntimeTransport.QUALCOMM_NPU) 0 else 1 }
        )
}
