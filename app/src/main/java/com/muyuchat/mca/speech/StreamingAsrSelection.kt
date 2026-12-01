package com.muyuchat.mca.speech

import com.muyuchat.core.modelstore.SpeechModelCatalog
import com.muyuchat.core.modelstore.SpeechModelEntry
import com.muyuchat.core.modelstore.SpeechModelKind
import com.muyuchat.core.modelstore.SpeechModelLanguageScope

/**
 * 装了多个流式条目、但这次没有一条可用时的**唯一**分类。
 *
 * 只有“真的一整条都没有”和“装了但语种不接受”两种会展示给用户；第三种（文件齐全但
 * 运行时布局不认识）在代码里并入 [NOT_INSTALLED]，因为它对用户同样是“这个流式模型
 * 现在还不可用”。分类由 [StreamingAsrSelection.decide] 产出，语音端口与设置页投影共用，
 * 不允许在 UI 层另写一套“为什么没有 partial”的判断。
 */
internal enum class StreamingAsrFallback {
    /** 盘上没有任何完整的流式 ASR 条目（用户没下过，或下载/解包没完成）。 */
    NOT_INSTALLED,

    /** 至少有一个完整的流式条目，但它的语种范围不接受当前语言偏好。 */
    LANGUAGE_MISMATCH
}

/** 本次按住说话在流式路径上的判定结果：要么选中一条，要么说明为什么没有。 */
internal sealed interface StreamingAsrDecision {
    data class Selected(val entry: SpeechModelEntry) : StreamingAsrDecision
    data class Fallback(val reason: StreamingAsrFallback) : StreamingAsrDecision
}

/**
 * 「这次该用哪条流式模型」的**单一份**选择规则。
 *
 * 生产调用者有两处，必须同源：
 * 1. [StreamingAsrRuntime]：按住说话时决定是否真的走流式、以及走哪条；
 * 2. [OfflineSpeechStatus]：设置页“正在使用”的生效引擎投影。
 *
 * ## 优先级（任务 SP-STREAM-EN 的显式规则）
 *
 * 候选先按 [SpeechLanguage.acceptsScope] 过滤（语言判据仍然只有那一份），再排序：
 *
 * 1. **具名语言下，精确匹配的条目优先**：`en` 偏好时 [SpeechModelLanguageScope.ENGLISH_ONLY]
 *    排在 [SpeechModelLanguageScope.MULTILINGUAL] 前面；`zh` 偏好时 `CHINESE_ONLY` 同理。
 *    这样装了中文与英文两条流式模型时，`en` 选英文、`zh` 选中文，不会因为清单顺序而
 *    把英文音频交给中文模型（或反过来）。
 * 2. **`auto` 不猜语种，固定选体积最小的已可用条目**：清单顺序在 `auto` 下没有语义，
 *    选“体积最小”是一个可复现、可解释的规则（同等体积时按 [SpeechModelCatalog.entries]
 *    顺序稳定排序），也让“只装了一条流式模型”的既有行为保持完全不变。
 * 3. 同一优先级内仍按体积从小到大；体积未知（[SpeechModelEntry.SIZE_UNKNOWN]）排在最后。
 *
 * **这不是设备白名单**：`isUsable` 只回答“文件是否齐、布局是否认识”，不按机型/芯片放行。
 *
 * @param isInstalled 条目在盘上是否完整（用于把“未装”和“语言不匹配”分开）。
 * @param isUsable 条目这次是否真的能产出流式计划（安装完整 + 语种接受 + 运行时认识布局）。
 */
internal object StreamingAsrSelection {

    fun decide(
        language: SpeechLanguage,
        entries: List<SpeechModelEntry> = SpeechModelCatalog.entries,
        isInstalled: (SpeechModelEntry) -> Boolean,
        isUsable: (SpeechModelEntry) -> Boolean
    ): StreamingAsrDecision {
        val streaming = entries.filter { it.streaming && it.kind == SpeechModelKind.ASR }

        val usable = streaming.filter { entry ->
            language.acceptsScope(entry.languageScope) && isUsable(entry)
        }
        if (usable.isNotEmpty()) {
            return StreamingAsrDecision.Selected(ranked(language, usable).first())
        }

        val installed = streaming.filter(isInstalled)
        val reason = when {
            // 一条都没装：不管是 auto 还是 en，都只能如实说“流式模型未安装”。
            installed.isEmpty() -> StreamingAsrFallback.NOT_INSTALLED
            // 装了、语种也接受，但运行时布局不认（例如未来新增了未登记的解码结构）：
            // 对用户仍然是“这条流式模型还不可用”，归入未安装，而不是谎称语言不匹配。
            installed.any { language.acceptsScope(it.languageScope) } ->
                StreamingAsrFallback.NOT_INSTALLED
            // 装了流式模型，但没有一条接受当前具名语言（例如只有中文流式 + en 偏好）。
            else -> StreamingAsrFallback.LANGUAGE_MISMATCH
        }
        return StreamingAsrDecision.Fallback(reason)
    }

    private fun ranked(
        language: SpeechLanguage,
        candidates: List<SpeechModelEntry>
    ): List<SpeechModelEntry> =
        candidates.sortedWith(
            compareBy<SpeechModelEntry> { specificity(language, it.languageScope) }
                .thenBy { sizeOrWorst(it) }
        )

    /** 数字越小越优先：0 = 该具名语言的专用模型，1 = 多语种/其它。`auto` 一律 0。 */
    private fun specificity(
        language: SpeechLanguage,
        scope: SpeechModelLanguageScope
    ): Int = when (language) {
        SpeechLanguage.AUTO -> 0
        SpeechLanguage.CHINESE ->
            if (scope == SpeechModelLanguageScope.CHINESE_ONLY) 0 else 1
        SpeechLanguage.ENGLISH ->
            if (scope == SpeechModelLanguageScope.ENGLISH_ONLY) 0 else 1
        SpeechLanguage.JAPANESE,
        SpeechLanguage.KOREAN,
        SpeechLanguage.CANTONESE -> 1
    }

    private fun sizeOrWorst(entry: SpeechModelEntry): Long =
        entry.sizeBytes.takeIf { it != SpeechModelEntry.SIZE_UNKNOWN && it > 0L } ?: Long.MAX_VALUE
}

/**
 * 把 [StreamingAsrFallback] 映射成用户能看到的一句话。
 *
 * **文案由 `:app` 传入**：这个对象只做“哪种原因配哪句文案”的机械选择，句子本身是
 * `strings_app_speech_models.xml` 里的资源，由宿主在组合层解析后传给语音端口。
 * `null` 表示本次流式可用（或根本没走到能展示提示的路径），必须返回空串 —— 空串不会
 * 在输入区渲染任何占位文案，避免“未装任何模型时也冒出一句误导性提示”。
 */
internal object StreamingFallbackHint {

    fun text(
        reason: StreamingAsrFallback?,
        notInstalledText: String,
        languageMismatchText: String
    ): String = when (reason) {
        StreamingAsrFallback.NOT_INSTALLED -> notInstalledText
        StreamingAsrFallback.LANGUAGE_MISMATCH -> languageMismatchText
        null -> ""
    }
}
