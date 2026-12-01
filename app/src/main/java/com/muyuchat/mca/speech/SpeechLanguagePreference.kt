package com.muyuchat.mca.speech

import com.muyuchat.core.modelstore.SpeechModelLanguageScope

/**
 * 语音**输入**（ASR）的语言偏好。
 *
 * 列出的取值逐字对应 SenseVoice 官方接受的语言码：`auto` / `zh` / `en` / `ja` / `ko` / `yue`
 * （随包 native 的报错文案逐字说明了这组值，见 2026-11-28 的落盘核对）。Qwen3-ASR 自行判定
 * 语种、没有提示入口，因此它只把偏好当作“用户想要的语种”，不会读这个值。
 *
 * - [AUTO]：交给模型自己判定（SenseVoice 的 `auto`；Qwen3 本来就是自动判定）；
 * - [CHINESE]：`zh`；
 * - [ENGLISH]：`en`；
 * - [JAPANESE]：`ja`；
 * - [KOREAN]：`ko`；
 * - [CANTONESE]：`yue`。
 *
 * ## 编码锁死
 *
 * 持久化只写 [wireName]（`auto` / `zh` / `en` / `ja` / `ko` / `yue`）。它同时是：
 * 1. SharedPreferences 里的值（键见 [SpeechLanguagePreference.KEY]）；
 * 2. 设置页 chip 的稳定 id（设置模块不解析、只回传）。
 *
 * 与 sherpa 参数分开命名（[senseVoiceLanguageCode]）是为了防止以后改持久化取值时，
 * 悄悄改掉真正传给模型的语言码。
 */
enum class SpeechLanguage(val wireName: String) {

    /** 模型自动判定语种（默认）。 */
    AUTO("auto"),

    /** 中文。 */
    CHINESE("zh"),

    /** English。 */
    ENGLISH("en"),

    /** 日本語。 */
    JAPANESE("ja"),

    /** 한국어。 */
    KOREAN("ko"),

    /** 粵語。 */
    CANTONESE("yue");

    /**
     * 该偏好能不能交给语种范围是 [scope] 的模型识别。
     *
     * 唯一规则：**单一语种模型只接受 `auto` 和它自己的那个具名语言**。`auto` 是让模型
     * 自己判定，单语种模型在 `auto` 下识别它训练过的语言没问题；而任何其他具名外语偏好
     * 都必须把该模型排除，否则会把不匹配的音频交给它并输出垃圾。
     *
     * - 中文专用：只接受 `auto` / `zh`，`en`、`ja`、`ko`、`yue` 一律排除；
     * - 英文专用：只接受 `auto` / `en`，`zh`、`ja`、`ko`、`yue` 一律排除。
     *
     * 这是纯判据，放在这里而不是散落在选择代码里：流式选择、整段选择与设置页投影必须
     * 用同一条规则，否则会出现“界面说没用中文模型、按键却用了”的分裂。
     */
    fun acceptsScope(scope: SpeechModelLanguageScope): Boolean =
        when (scope) {
            // 只有“自动让模型判定”和“显式同语种”不冲突；其他具名外语一律排除。
            SpeechModelLanguageScope.CHINESE_ONLY -> this == AUTO || this == CHINESE
            SpeechModelLanguageScope.ENGLISH_ONLY -> this == AUTO || this == ENGLISH
            SpeechModelLanguageScope.MULTILINGUAL -> true
        }

    /** SHERPA 离线识别里 SenseVoice 的 `language` 参数取值（`auto` 即自动判定）。 */
    fun senseVoiceLanguageCode(): String = wireName
}

/**
 * 语言偏好与偏好文件的编码契约。
 *
 * 容错语义（与 `SpeechTierPreference` / `SpeechVoicePreference` 同构）：
 * - 缺键（老版本从未写过）、空串、纯空白、未知值（`fr`、`zh-CN`、枚举名 `ENGLISH`）→ 回落
 *   [default]（`auto`）；
 * - 大小写与首尾空白做归一化（`EN` → `en`），落盘时仍写规范值；
 * - **绝不抛异常**：升级后的第一次启动不能因为一个坏偏好起不来。
 */
object SpeechLanguagePreference {

    /** 与档位/音色同一个偏好文件（`mca_speech`），见 `SpeechLanguageStore`。 */
    const val KEY: String = "speech_asr_language"

    /**
     * 默认语言：`auto`。
     *
     * 默认必须是自动判定而不是 `zh`：老用户从未选过语言，硬写 `zh` 会把原本能识别的
     * 英文/日文语音变成中文模型的输出；`auto` 也让“没选过”与“选了自动”语义一致。
     */
    val default: SpeechLanguage = SpeechLanguage.AUTO

    fun fromWire(raw: String?): SpeechLanguage {
        val value = raw?.trim()?.lowercase().orEmpty()
        if (value.isEmpty()) return default
        return SpeechLanguage.entries.firstOrNull { it.wireName == value } ?: default
    }

    /** 落盘编码：只写规范 wireName，未知语言先归一化成默认值。 */
    fun toWire(language: SpeechLanguage): String = language.wireName
}
