package com.muyuchat.mca.speech

import com.muyuchat.core.modelstore.SpeechAsrTier
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 档位持久化的兼容性契约。
 *
 * 守的是**升级路径**：老版本没写过这个键、写过未知值、或写成枚举名而不是 wireName 时，
 * 都不能抛异常，也不能把用户的档位静默清成默认值以外的东西。
 */
class SpeechTierPreferenceTest {

    @Test
    fun aMissingKeyFallsBackToTheDefaultTier() {
        assertEquals(SpeechAsrTier.FAST, SpeechTierPreference.fromWire(null))
        assertEquals(SpeechAsrTier.FAST, SpeechTierPreference.fromWire(""))
        assertEquals(SpeechAsrTier.FAST, SpeechTierPreference.fromWire("   "))
    }

    @Test
    fun aStoredWireNameRoundTrips() {
        SpeechAsrTier.entries.forEach { tier ->
            val wire = SpeechTierPreference.toWire(tier)
            assertEquals(tier, SpeechTierPreference.fromWire(wire))
        }
    }

    @Test
    fun anUnknownValueNeverThrowsAndFallsBackToTheDefault() {
        assertEquals(SpeechAsrTier.FAST, SpeechTierPreference.fromWire("balanced"))
        assertEquals(SpeechAsrTier.FAST, SpeechTierPreference.fromWire("ACCURATE"))
    }

    @Test
    fun theWireNamesStayStableAcrossReleases() {
        // 这两个字符串是持久化契约：改名会让老用户的档位被静默重置。
        assertEquals("fast", SpeechTierPreference.toWire(SpeechAsrTier.FAST))
        assertEquals("accurate", SpeechTierPreference.toWire(SpeechAsrTier.ACCURATE))
        assertEquals("speech_asr_tier", SpeechTierPreference.KEY)
    }
}
