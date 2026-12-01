package com.muyuchat.mca.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 音色偏好读写入口的行为契约。
 *
 * 与语言/档位 store 同构：读时把坏值**就地修成规范值**（否则每次启动都重复解析同一份坏数据），
 * 缺键时**不写**（全新安装不该产生一条“用户选过”的假记录），写时只写规范编码。
 *
 * 特别守一条：坏值必须落到 sid 3（`zf_001` 中文女声），**不是 sid 0**（`af_maple` 英文女声）。
 */
class SpeechVoiceStoreTest {

    /** 内存版键值缝；不依赖 Android，也不需要 Robolectric。 */
    private class FakePreferences : SpeechVoicePreferenceStore {
        val values = mutableMapOf<String, String?>()
        var writes = 0

        override fun read(key: String): String? = values[key]

        override fun write(key: String, value: String?) {
            values[key] = value
            writes += 1
        }
    }

    @Test
    fun aMissingKeyReadsAsTheChineseDefaultAndIsNotWrittenBack() {
        val preferences = FakePreferences()

        val speakerId = SpeechVoiceStore(preferences).read()

        assertEquals(SpeechVoicePreference.DEFAULT_SPEAKER_ID, speakerId)
        assertEquals("全新安装不该写回任何偏好", 0, preferences.writes)
        assertNull(preferences.values[SpeechVoicePreference.KEY])
    }

    @Test
    fun badValuesAreNormalisedInPlaceAndNeverBecomeTheEnglishVoice() {
        // 老版本/手改文件可能留下非数字、越界或负数；读时必须修成默认，且不能是 0（英文女声）。
        listOf("abc", "zf_001", "-1", "103", "9999", "3.5").forEach { raw ->
            val preferences = FakePreferences()
            preferences.values[SpeechVoicePreference.KEY] = raw

            val speakerId = SpeechVoiceStore(preferences).read()

            assertEquals("坏值 $raw 必须回落默认", SpeechVoicePreference.DEFAULT_SPEAKER_ID, speakerId)
            assertEquals("坏值 $raw 必须就地修成规范值", "3", preferences.values[SpeechVoicePreference.KEY])
            assertEquals("只写一次修复，不重复写", 1, preferences.writes)
        }
    }

    @Test
    fun aValidStoredIdIsReadWithoutRewriting() {
        val preferences = FakePreferences()
        preferences.values[SpeechVoicePreference.KEY] = "58"

        val speakerId = SpeechVoiceStore(preferences).read()

        assertEquals("已选音色不能被改回默认", 58, speakerId)
        assertEquals("规范值不该触发写回", 0, preferences.writes)
    }

    @Test
    fun writesAreNormalisedBeforeHittingThePreferenceFile() {
        val preferences = FakePreferences()

        SpeechVoiceStore(preferences).write(102)
        assertEquals("102", preferences.values[SpeechVoicePreference.KEY])

        SpeechVoiceStore(preferences).write(Int.MAX_VALUE)
        assertEquals("越界值落盘前归一化为默认", "3", preferences.values[SpeechVoicePreference.KEY])
    }

    @Test
    fun aRoundTripThroughTheStoreKeepsTheChosenVoice() {
        val preferences = FakePreferences()
        val store = SpeechVoiceStore(preferences)

        listOf(10, 57, 58).forEach { sid ->
            store.write(sid)
            assertEquals(sid, store.read())
        }
    }
}
