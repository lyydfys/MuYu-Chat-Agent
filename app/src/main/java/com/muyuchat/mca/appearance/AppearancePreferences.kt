package com.muyuchat.mca.appearance

import android.content.Context
import com.muyuchat.core.designsystem.McaAccentPreset
import com.muyuchat.core.designsystem.McaChatReading
import com.muyuchat.core.designsystem.appearance.McaChatTextAppearance

/**
 * Persisted appearance preference: which colour mode the app paints in.
 *
 * This is deliberately a *separate* store from `mca_chat_appearance`
 * ([com.muyuchat.mca.GlobalChatAppearanceStore], which owns the chat background image). Mixing a
 * window-level mode into the per-conversation background record would mean every future migration of
 * one touches the other, and the background record is written on a different cadence (per user edit of
 * an image) than the theme toggle.
 *
 * Storage is a tiny key/value port so the codec is testable without Android; the production adapter is
 * SharedPreferences. Values are validated on read *and* write: a hand-edited preference can never put
 * the app into a mode this build does not implement.
 */
internal enum class AppearanceThemeMode(val wireName: String) {
    /** Follow the system dark/light setting. The default, and what every build did before this page existed. */
    SYSTEM("system"),

    /** Always paint the light scheme, even when the system is dark. */
    LIGHT("light"),

    /** Always paint the dark scheme, even when the system is light. */
    DARK("dark"),

    /** Optional Soft-Light Glass mode; adapts its pearl/obsidian glass palette to system day/night. */
    SOFT_GLASS("soft_glass");

    companion object {
        /**
         * Parses a stored value, falling back to [SYSTEM] for anything unrecognised.
         *
         * Failing open to [SYSTEM] is what keeps a corrupted preference from locking a user into a
         * scheme they cannot see well: [SYSTEM] is the behaviour of every prior build.
         */
        fun fromWire(raw: String?): AppearanceThemeMode {
            val text = raw?.trim().orEmpty()
            if (text.isEmpty()) return SYSTEM
            return values().firstOrNull { it.wireName.equals(text, ignoreCase = true) } ?: SYSTEM
        }
    }
}

/** Minimal key/value seam over SharedPreferences. */
internal interface AppearancePreferenceStore {
    fun read(key: String): String?
    fun write(key: String, value: String?)
}

/**
 * The real store. [name] is fixed to [PREFERENCES_NAME] by the factory below so no caller can
 * accidentally point an appearance read at another file.
 */
internal class SharedPreferencesAppearanceStore(
    context: Context,
    name: String = PREFERENCES_NAME
) : AppearancePreferenceStore {
    private val preferences =
        context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE)

    override fun read(key: String): String? = preferences.getString(key, null)

    override fun write(key: String, value: String?) {
        preferences.edit().apply {
            if (value == null) remove(key) else putString(key, value)
        }.apply()
    }

    internal companion object {
        /** Kept apart from `mca_chat_appearance`; see the type KDoc. */
        const val PREFERENCES_NAME: String = "mca_appearance"
    }
}

/** Reads and writes the appearance preference over an [AppearancePreferenceStore]. */
internal class AppearancePreferences(private val store: AppearancePreferenceStore) {

    fun loadThemeMode(): AppearanceThemeMode =
        AppearanceThemeMode.fromWire(store.read(KEY_THEME_MODE))

    fun saveThemeMode(mode: AppearanceThemeMode) {
        // Only this key is written: a future second appearance preference must not be cleared by a
        // theme change, which is why the store is never rewritten wholesale.
        store.write(KEY_THEME_MODE, mode.wireName)
    }

    /**
     * 聊天正文外观（字号倍数 + 正文颜色）。
     *
     * 与主题模式共用同一个偏好文件，但各写各的键：改字号不会清掉颜色，改主题也不会。
     * 解析失败逐字段回落（见 `McaChatTextAppearance.fromWire`），所以一个坏值只影响它自己。
     */
    fun loadChatTextAppearance(): McaChatTextAppearance = McaChatTextAppearance.fromWire(
        scaleWire = store.read(KEY_CHAT_TEXT_SCALE),
        colorWire = store.read(KEY_CHAT_TEXT_COLOR)
    )

    fun saveChatTextAppearance(appearance: McaChatTextAppearance) {
        store.write(KEY_CHAT_TEXT_SCALE, appearance.scaleWire())
        // 没有自定义颜色时**删除**这个键，而不是写空串：空串和"从未设置"在读路径上等价，
        // 但删掉能让偏好文件在用户回到默认后不留残留。
        store.write(KEY_CHAT_TEXT_COLOR, appearance.textColorArgb?.let { appearance.colorWire() })
    }

    /** 朗读偏好（自动朗读 + 语速）。与正文外观共用文件，各写各的键。 */
    fun loadChatReading(): McaChatReading = McaChatReading.fromWire(
        autoWire = store.read(KEY_CHAT_AUTO_READ_ALOUD),
        rateWire = store.read(KEY_CHAT_SPEECH_RATE)
    )

    fun saveChatReading(reading: McaChatReading) {
        store.write(KEY_CHAT_AUTO_READ_ALOUD, if (reading.autoReadAloud) "true" else "false")
        store.write(KEY_CHAT_SPEECH_RATE, McaChatReading.formatSpeechRate(reading.speechRate))
    }

    fun loadAccentPreset(): McaAccentPreset =
        McaAccentPreset.fromWire(store.read(KEY_ACCENT_PRESET))

    fun saveAccentPreset(preset: McaAccentPreset) {
        store.write(
            KEY_ACCENT_PRESET,
            if (preset == McaAccentPreset.DEFAULT) null else preset.wireName
        )
    }

    internal companion object {
        const val KEY_THEME_MODE: String = "appearance_theme_mode"

        /** 自动朗读开关，线格式 `true`/`false`。 */
        const val KEY_CHAT_AUTO_READ_ALOUD: String = "appearance_chat_auto_read_aloud"

        /** 朗读语速，线格式如 `1.1`。 */
        const val KEY_CHAT_SPEECH_RATE: String = "appearance_chat_speech_rate"

        /** 正文倍数，线格式如 `1.05`。 */
        const val KEY_CHAT_TEXT_SCALE: String = "appearance_chat_text_scale"

        /** 正文颜色，线格式 `#AARRGGBB`；缺省表示跟随主题。 */
        const val KEY_CHAT_TEXT_COLOR: String = "appearance_chat_text_color"

        /** 可选强调色预设，线格式见 `McaAccentPreset.wireName`；缺省表示默认蓝。 */
        const val KEY_ACCENT_PRESET: String = "appearance_accent_preset"
    }
}
