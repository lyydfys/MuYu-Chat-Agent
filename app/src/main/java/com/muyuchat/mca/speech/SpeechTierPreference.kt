package com.muyuchat.mca.speech

import com.muyuchat.core.modelstore.SpeechAsrTier

/**
 * 语音输入档位在偏好里的持久化编码。
 *
 * 单独抽出来而不是直接 `SharedPreferences.putString(tier.name)`：存量数据里可能存在
 * 旧值、空值或未知字符串，直接 `valueOf` 会在升级后的第一次启动抛异常。这里的选择是
 * **未知值回落默认档**，因为档位只是个口味偏好，不值得让应用起不来。
 */
object SpeechTierPreference {

    const val KEY: String = "speech_asr_tier"

    /** 默认档：体积小、速度快，也是绝大多数设备上都装得起的那一档。 */
    val default: SpeechAsrTier = SpeechAsrTier.FAST

    fun fromWire(raw: String?): SpeechAsrTier {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return default
        return SpeechAsrTier.entries.firstOrNull { it.wireName == value } ?: default
    }

    fun toWire(tier: SpeechAsrTier): String = tier.wireName
}
