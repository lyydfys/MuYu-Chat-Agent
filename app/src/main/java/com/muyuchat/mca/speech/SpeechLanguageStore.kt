package com.muyuchat.mca.speech

import android.content.Context

/**
 * 语言偏好的键值接缝。
 *
 * 与 `SpeechVoicePreferenceStore` 同一做法：把 Android 依赖收在适配器里，让编码/兜底逻辑
 * 可以只用 JVM 单测（本模块没有 Robolectric）。
 */
internal interface SpeechLanguagePreferenceStore {
    fun read(key: String): String?
    fun write(key: String, value: String?)
}

/**
 * 生产适配器：沿用语音偏好同一个文件 `mca_speech.xml`。
 *
 * 文件名是升级契约：换成新文件会让老用户的档位（`speech_asr_tier`）与音色一起被静默重置。
 * 不提供自定义文件名的入口，避免有人把语言读写指到别的偏好文件。
 */
internal class SharedPreferencesSpeechLanguageStore(
    context: Context
) : SpeechLanguagePreferenceStore {

    private val preferences = context.applicationContext
        .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override fun read(key: String): String? = preferences.getString(key, null)

    override fun write(key: String, value: String?) {
        preferences.edit().apply {
            if (value == null) remove(key) else putString(key, value)
        }.apply()
    }

    internal companion object {
        /** 与 `SpeechTierStore.PREFS_NAME` / `SharedPreferencesSpeechVoiceStore` 相同。 */
        const val PREFERENCES_NAME: String = "mca_speech"
    }
}

/**
 * ASR 语言偏好的**唯一读写入口**（键见 [SpeechLanguagePreference.KEY]）。
 *
 * 与 `SpeechTierStore` / `SpeechVoiceStore` 同构：
 * - 读：解析失败回落默认 `auto`，并把坏值**就地修成规范值**，否则每次启动都会重复解析同一份坏数据；
 * - 缺键（全新安装）不写回，避免第一次启动就产生一个“用户选过”的假记录；
 * - 写：只写 [SpeechLanguagePreference.toWire] 的结果，非法语言落盘前归一化为默认值。
 */
internal class SpeechLanguageStore(
    private val preferences: SpeechLanguagePreferenceStore
) {

    constructor(context: Context) : this(SharedPreferencesSpeechLanguageStore(context))

    fun read(): SpeechLanguage {
        val raw = preferences.read(SpeechLanguagePreference.KEY)
        val language = SpeechLanguagePreference.fromWire(raw)
        // 缺键是全新安装，不写；写进的坏值（大小写不一致、未知字符串、空白）就地规范成 wireName。
        if (raw != null && raw != SpeechLanguagePreference.toWire(language)) write(language)
        return language
    }

    fun write(language: SpeechLanguage) {
        preferences.write(SpeechLanguagePreference.KEY, SpeechLanguagePreference.toWire(language))
    }
}
