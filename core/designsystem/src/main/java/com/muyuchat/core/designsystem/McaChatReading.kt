package com.muyuchat.core.designsystem

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * 聊天朗读偏好：生成结束后是否自动朗读，以及朗读语速。
 *
 * ## 为什么和 [com.muyuchat.core.designsystem.appearance.McaChatTextAppearance] 分开放
 *
 * 两者都是"用户读起来舒不舒服"的偏好，但**渲染路径完全不同**：字号/颜色作用于 Compose 文本，
 * 朗读作用于系统 TTS 引擎。合成一个类型会让正文渲染点在每次语速变化时重组，也会让朗读宿主
 * 依赖排版细节。
 *
 * ## 默认值等于旧行为
 *
 * [Default] 是"不自动朗读 + 正常语速"，即本项目此前的行为（只有手动点「朗读回答」）。
 */
data class McaChatReading(
    /** `true` 时助手回复生成结束后自动朗读。 */
    val autoReadAloud: Boolean = false,
    /** TTS 语速倍数；1.0 是引擎默认。 */
    val speechRate: Float = DEFAULT_SPEECH_RATE
) {

    val normalizedSpeechRate: Float get() = clampSpeechRate(speechRate)

    val isDefault: Boolean
        get() = !autoReadAloud && normalizedSpeechRate == DEFAULT_SPEECH_RATE

    companion object {

        /** 低于 0.5 时中文逐字蹦出，听不清句子边界。 */
        const val MIN_SPEECH_RATE: Float = 0.5f

        /** 高于 2.0 时多数引擎会吞字。 */
        const val MAX_SPEECH_RATE: Float = 2.0f

        const val DEFAULT_SPEECH_RATE: Float = 1.0f

        /** 语速滑杆步进。 */
        const val SPEECH_RATE_STEP: Float = 0.1f

        val Default: McaChatReading = McaChatReading()

        /** 收敛到 `[MIN, MAX]` 并按步进量化；`NaN`/无穷大回落默认值。 */
        fun clampSpeechRate(raw: Float): Float {
            if (raw.isNaN() || raw.isInfinite()) return DEFAULT_SPEECH_RATE
            val bounded = raw.coerceIn(MIN_SPEECH_RATE, MAX_SPEECH_RATE)
            val steps = kotlin.math.round(bounded / SPEECH_RATE_STEP)
            return (steps * SPEECH_RATE_STEP).coerceIn(MIN_SPEECH_RATE, MAX_SPEECH_RATE)
        }

        fun fromWire(autoWire: String?, rateWire: String?): McaChatReading = McaChatReading(
            // 只认 `true`：旧版本、空值或脏值一律视为关闭，不会突然开始念。
            autoReadAloud = autoWire?.trim()?.equals("true", ignoreCase = true) == true,
            speechRate = clampSpeechRate(
                rateWire?.trim()?.toFloatOrNull() ?: DEFAULT_SPEECH_RATE
            )
        )

        /** 线格式：`1.1` 这样的定长两位小数，避免浮点尾巴进存储。 */
        fun formatSpeechRate(rate: Float): String =
            ((kotlin.math.round(clampSpeechRate(rate) * 10f) / 10f).toString())
    }
}

/** 当前生效的朗读偏好；默认值等于"不自动朗读"。 */
val LocalMcaChatReading = staticCompositionLocalOf { McaChatReading.Default }

/**
 * 写入端口：外观页把用户的选择交给宿主。
 *
 * 与 `LocalMcaChatTextAppearanceControl` 同一套理由：读每帧都要，写只在用户操作时发生，
 * 合成一个对象会让每个渲染点都拿到写权限。
 */
interface McaChatReadingControl {

    /** 打开/关闭自动朗读。 */
    fun setAutoReadAloud(enabled: Boolean)

    /** 设置语速；实现方负责归一。 */
    fun setSpeechRate(rate: Float)
}

val LocalMcaChatReadingControl = staticCompositionLocalOf<McaChatReadingControl?> { null }
/**
 * 本机语音引擎是否可用：`null` = 还没尝试过，`true` = 有可用的朗读路径
 * （系统引擎成功入队，或盘上有完整且已验证配置的离线朗读模型），`false` = 所有引擎都起不来。
 *
 * 与 [McaChatReading] 分开：那是用户偏好（会被持久化），这是运行时事实（每次启动都要重新探测）。
 * 合成一个类型会让"设置页读到上次运行的状态"变成可能。
 */
val LocalMcaSpeechEngineAvailable = staticCompositionLocalOf<Boolean?> { null }

/**
 * 设置页是否该显示"本机没有可用语音引擎"的常驻提示。
 *
 * 只认 `false`：`null`（还没试过）不能提示——否则每个新装用户在第一次朗读之前就会看到一条
 * 吓人的红字。
 */
fun speechEngineUnavailableVisible(available: Boolean?): Boolean = available == false