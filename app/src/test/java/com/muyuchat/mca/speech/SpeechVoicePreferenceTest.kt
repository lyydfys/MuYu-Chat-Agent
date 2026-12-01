package com.muyuchat.mca.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 音色持久化的容错契约。
 *
 * 守的是**升级路径**：老版本没写过这个键、写成非数字、写成越界值时，都不能抛异常，
 * 更不能静默落到 sid 0 —— 0 是 `af_maple`（美式英语女声），旧实现固定用它，
 * 于是中文回复被英文音色读出来。容错路径如果也落到 0，等于把那个 bug 换个入口复活。
 */
class SpeechVoicePreferenceTest {

    @Test
    fun aMissingEmptyOrBlankKeyFallsBackToTheChineseDefault() {
        assertEquals(SpeechVoicePreference.DEFAULT_SPEAKER_ID, SpeechVoicePreference.fromWire(null))
        assertEquals(SpeechVoicePreference.DEFAULT_SPEAKER_ID, SpeechVoicePreference.fromWire(""))
        assertEquals(SpeechVoicePreference.DEFAULT_SPEAKER_ID, SpeechVoicePreference.fromWire("   "))
    }

    @Test
    fun aStoredSpeakerIdRoundTrips() {
        listOf(3, 10, 57, 58, 102).forEach { sid ->
            assertEquals(sid, SpeechVoicePreference.fromWire(SpeechVoicePreference.toWire(sid)))
        }
    }

    @Test
    fun junkNeverThrowsAndNeverLandsOnTheEnglishVoice() {
        // 0 是英文女声：容错路径必须避开它，否则中文回复会被英文音色读出来。
        listOf("abc", "zf_001", "3.5", "-1", "103", "999999", "2147483648").forEach { raw ->
            val parsed = SpeechVoicePreference.fromWire(raw)
            assertEquals("坏值 $raw 必须回落默认", SpeechVoicePreference.DEFAULT_SPEAKER_ID, parsed)
            assertTrue("绝不能静默落到 sid 0（英文音色）", parsed != 0)
        }
    }

    @Test
    fun writingAnOutOfRangeIdNormalizesInsteadOfStoringJunk() {
        assertEquals("3", SpeechVoicePreference.toWire(-5))
        assertEquals("3", SpeechVoicePreference.toWire(103))
        assertEquals("3", SpeechVoicePreference.toWire(Int.MAX_VALUE))
    }

    @Test
    fun theDefaultIsTheOfficialChineseFemaleVoice() {
        // sid 3 = zf_001；改这个数字等于换默认声音，必须是有意为之。
        assertEquals(3, SpeechVoicePreference.DEFAULT_SPEAKER_ID)
        assertEquals("3", SpeechVoicePreference.toWire(SpeechVoicePreference.DEFAULT_SPEAKER_ID))
    }

    @Test
    fun theKeyNameIsAPersistenceContract() {
        // 改名会让老用户已选的音色被静默重置成默认。
        assertEquals("speech_tts_voice", SpeechVoicePreference.KEY)
    }
}
