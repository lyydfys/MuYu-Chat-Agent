package com.muyuchat.mca.appearance

import com.muyuchat.core.designsystem.McaChatReading
import com.muyuchat.core.designsystem.appearance.McaChatTextAppearance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 正文外观与朗读偏好的**持久化**契约。
 *
 * 这些键和主题模式共用一个偏好文件，所以最需要防的回归是"改一项把另一项清掉"：
 * 主题切换、字号调整、颜色清空、语速调整各自只写自己的键。
 */
class AppearanceChatTextPreferencesTest {

    @Test
    fun `chat text appearance round trips through the store`() {
        val store = MemoryAppearanceStore()
        val preferences = AppearancePreferences(store)

        preferences.saveChatTextAppearance(
            McaChatTextAppearance(scale = 1.25f, textColorArgb = 0xFF10456B.toInt())
        )

        val loaded = preferences.loadChatTextAppearance()
        assertEquals(1.25f, loaded.normalizedScale, 0.0001f)
        assertEquals(0xFF10456B.toInt(), loaded.textColorArgb)
    }

    @Test
    fun `clearing the colour removes the key instead of storing an empty string`() {
        val store = MemoryAppearanceStore()
        val preferences = AppearancePreferences(store)
        preferences.saveChatTextAppearance(McaChatTextAppearance(textColorArgb = 0xFF00FF00.toInt()))
        assertTrue(store.values.containsKey(AppearancePreferences.KEY_CHAT_TEXT_COLOR))

        preferences.saveChatTextAppearance(McaChatTextAppearance(scale = 1.1f))

        assertFalse(
            "用户回到默认颜色后不应留下残留键",
            store.values.containsKey(AppearancePreferences.KEY_CHAT_TEXT_COLOR)
        )
        // 字号仍然保存着：清颜色不该顺手清字号。
        assertEquals(1.1f, preferences.loadChatTextAppearance().normalizedScale, 0.0001f)
    }

    @Test
    fun `theme mode writes do not disturb the chat text keys`() {
        val store = MemoryAppearanceStore()
        val preferences = AppearancePreferences(store)
        preferences.saveChatTextAppearance(McaChatTextAppearance(scale = 1.3f))

        preferences.saveThemeMode(AppearanceThemeMode.DARK)

        assertEquals(1.3f, preferences.loadChatTextAppearance().normalizedScale, 0.0001f)
        assertEquals(AppearanceThemeMode.DARK, preferences.loadThemeMode())
    }

    @Test
    fun `chat text writes do not disturb the theme mode`() {
        val store = MemoryAppearanceStore()
        val preferences = AppearancePreferences(store)
        preferences.saveThemeMode(AppearanceThemeMode.LIGHT)

        preferences.saveChatTextAppearance(McaChatTextAppearance(scale = 0.9f))

        assertEquals(AppearanceThemeMode.LIGHT, preferences.loadThemeMode())
    }

    @Test
    fun `reading preferences round trip and default to manual`() {
        val store = MemoryAppearanceStore()
        val preferences = AppearancePreferences(store)

        // 从未写入时等于旧行为。
        assertTrue(preferences.loadChatReading().isDefault)

        preferences.saveChatReading(McaChatReading(autoReadAloud = true, speechRate = 1.4f))
        val loaded = preferences.loadChatReading()
        assertTrue(loaded.autoReadAloud)
        assertEquals(1.4f, loaded.normalizedSpeechRate, 0.0001f)

        preferences.saveChatReading(McaChatReading(autoReadAloud = false))
        assertFalse(preferences.loadChatReading().autoReadAloud)
    }

    @Test
    fun `a hand edited preference file cannot inject an out of range rate`() {
        val store = MemoryAppearanceStore()
        store.values[AppearancePreferences.KEY_CHAT_SPEECH_RATE] = "42"
        store.values[AppearancePreferences.KEY_CHAT_TEXT_SCALE] = "-3"

        val preferences = AppearancePreferences(store)

        assertEquals(
            McaChatReading.MAX_SPEECH_RATE,
            preferences.loadChatReading().normalizedSpeechRate,
            0.0001f
        )
        assertEquals(
            McaChatTextAppearance.MIN_SCALE,
            preferences.loadChatTextAppearance().normalizedScale,
            0.0001f
        )
        assertNull(preferences.loadChatTextAppearance().textColorArgb)
    }
}
