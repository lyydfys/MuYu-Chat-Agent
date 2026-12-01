package com.muyuchat.mca.speech

import android.content.Context

/**
 * 朗读音色偏好的键值接缝。
 *
 * 与 `AppearancePreferenceStore` 同一做法：把 Android 依赖收在适配器里，让编码/兜底逻辑
 * 可以只用 JVM 单测（本模块没有 Robolectric，见 `SpeechVoiceStoreTest`）。
 */
internal interface SpeechVoicePreferenceStore {
    fun read(key: String): String?
    fun write(key: String, value: String?)
}

/**
 * 生产适配器：沿用语音偏好的同一个文件 `mca_speech.xml`。
 *
 * 文件名是升级契约：换成新文件会让老用户的档位（`speech_asr_tier`）与音色一起被静默重置。
 * 不提供自定义文件名的入口，避免有人把音色读写指到别的偏好文件。
 */
internal class SharedPreferencesSpeechVoiceStore(
    context: Context
) : SpeechVoicePreferenceStore {

    private val preferences = context.applicationContext
        .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override fun read(key: String): String? = preferences.getString(key, null)

    override fun write(key: String, value: String?) {
        preferences.edit().apply {
            if (value == null) remove(key) else putString(key, value)
        }.apply()
    }

    internal companion object {
        /** 与 `SpeechTierStore.PREFS_NAME` 相同；改名会让老用户的偏好被静默重置。 */
        const val PREFERENCES_NAME: String = "mca_speech"
    }
}

/**
 * 朗读音色的**唯一读写入口**（键见 [SpeechVoicePreference.KEY]）。
 *
 * 与 `SpeechTierStore` 同构：
 * - 读：解析失败回落默认，并把坏值**就地修成规范值**，否则每次启动都会重复解析同一份坏数据；
 * - 缺键（全新安装）不写回，避免第一次启动就产生一个“用户选过”的假记录；
 * - 写：只写 `SpeechVoicePreference.toWire` 的结果，越界 id 落盘前归一化为默认中文女声。
 */
internal class SpeechVoiceStore(
    private val preferences: SpeechVoicePreferenceStore
) {

    constructor(context: Context) : this(SharedPreferencesSpeechVoiceStore(context))

    fun read(): Int {
        val raw = preferences.read(SpeechVoicePreference.KEY)
        val speakerId = SpeechVoicePreference.fromWire(raw)
        // 缺键是全新安装，不写；写进的坏值（空串、非数字、越界、带空格）就地规范成十进制字符串。
        if (raw != null && raw != SpeechVoicePreference.toWire(speakerId)) write(speakerId)
        return speakerId
    }

    fun write(speakerId: Int) {
        preferences.write(SpeechVoicePreference.KEY, SpeechVoicePreference.toWire(speakerId))
    }
}
