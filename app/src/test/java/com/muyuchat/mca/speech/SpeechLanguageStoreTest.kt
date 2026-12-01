package com.muyuchat.mca.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 语言偏好读写入口的行为契约。
 *
 * 与音色/档位的 store 同构：读时把坏值就地修成规范值（否则每次启动都重复解析同一份坏数据），
 * 缺键时**不写**（全新安装不该产生一条“用户选过”的假记录），写时只写规范编码。
 */
class SpeechLanguageStoreTest {

    /** 内存版键值缝；不依赖 Android，也不需要 Robolectric。 */
    private class FakePreferences : SpeechLanguagePreferenceStore {
        val values = mutableMapOf<String, String?>()
        var writes = 0

        override fun read(key: String): String? = values[key]

        override fun write(key: String, value: String?) {
            values[key] = value
            writes += 1
        }
    }

    @Test
    fun aMissingKeyReadsAsAutoAndIsNotWrittenBack() {
        val preferences = FakePreferences()

        val language = SpeechLanguageStore(preferences).read()

        assertEquals(SpeechLanguage.AUTO, language)
        assertEquals("全新安装不该写回任何偏好", 0, preferences.writes)
        assertNull(preferences.values[SpeechLanguagePreference.KEY])
    }

    @Test
    fun badValuesAreNormalisedInPlace() {
        // 老版本/手改文件可能留下枚举名、大小写异常或未知语言；读时必须修成规范值。
        listOf("EN", " English ", "zh-CN", "INVALID", "中文").forEach { raw ->
            val preferences = FakePreferences()
            preferences.values[SpeechLanguagePreference.KEY] = raw

            val language = SpeechLanguageStore(preferences).read()

            val expected = SpeechLanguage.ENGLISH.takeIf { raw.trim().lowercase() == "en" } ?: SpeechLanguage.AUTO
            assertEquals("坏值 [$raw] 的回落", expected, language)
            assertEquals("坏值必须就地修成规范编码", SpeechLanguagePreference.toWire(expected), preferences.values[SpeechLanguagePreference.KEY])
            assertTrue("坏值应当触发一次写回", preferences.writes >= 1)
        }
    }

    @Test
    fun canonicalValuesAreReadWithoutRewrite() {
        SpeechLanguage.entries.forEach { language ->
            val preferences = FakePreferences()
            preferences.values[SpeechLanguagePreference.KEY] = language.wireName

            assertEquals(language, SpeechLanguageStore(preferences).read())
            assertEquals("规范值不应该触发写回", 0, preferences.writes)
        }
    }

    @Test
    fun writingAlwaysStoresTheCanonicalWireName() {
        SpeechLanguage.entries.forEach { language ->
            val preferences = FakePreferences()
            SpeechLanguageStore(preferences).write(language)
            assertEquals(language.wireName, preferences.values[SpeechLanguagePreference.KEY])
        }
    }

    @Test
    fun theStoreWritesOnlyTheLanguageKey() {
        val preferences = FakePreferences()
        SpeechLanguageStore(preferences).write(SpeechLanguage.ENGLISH)

        assertEquals(setOf("speech_asr_language"), preferences.values.keys)
        assertFalse(
            "语言入口不得顺手改档位/音色",
            preferences.values.containsKey("speech_asr_tier") ||
                preferences.values.containsKey("speech_tts_voice")
        )
    }
}
