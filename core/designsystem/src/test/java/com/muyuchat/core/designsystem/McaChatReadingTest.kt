package com.muyuchat.core.designsystem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 朗读偏好的契约。
 *
 * 这里钉两件用户能感知的事：**默认不自动朗读**（旧行为），以及**脏值不会让引擎收到非法语速**
 * （0 或 99 会让 TTS 无声或吞字）。
 */
class McaChatReadingTest {

    @Test
    fun `the default is manual read aloud only, as every earlier build behaved`() {
        val default = McaChatReading.Default
        assertFalse(default.autoReadAloud)
        assertEquals(1.0f, default.normalizedSpeechRate, 0f)
        assertTrue(default.isDefault)
    }

    @Test
    fun `speech rate is clamped into the range engines accept`() {
        assertEquals(
            McaChatReading.MIN_SPEECH_RATE,
            McaChatReading.clampSpeechRate(0.1f),
            0.0001f
        )
        assertEquals(
            McaChatReading.MAX_SPEECH_RATE,
            McaChatReading.clampSpeechRate(9f),
            0.0001f
        )
        assertEquals(1.2f, McaChatReading.clampSpeechRate(1.2f), 0.0001f)
    }

    @Test
    fun `non finite speech rate falls back to the engine default`() {
        assertEquals(1.0f, McaChatReading.clampSpeechRate(Float.NaN), 0f)
        assertEquals(1.0f, McaChatReading.clampSpeechRate(Float.POSITIVE_INFINITY), 0f)
    }

    @Test
    fun `only an explicit true enables automatic reading`() {
        assertTrue(McaChatReading.fromWire("true", null).autoReadAloud)
        assertTrue(McaChatReading.fromWire("TRUE", null).autoReadAloud)
        // 旧版本没有这个键，或偏好文件被手改坏：一律当作关闭，不能突然开始出声。
        assertFalse(McaChatReading.fromWire(null, null).autoReadAloud)
        assertFalse(McaChatReading.fromWire("", null).autoReadAloud)
        assertFalse(McaChatReading.fromWire("1", null).autoReadAloud)
        assertFalse(McaChatReading.fromWire("yes", null).autoReadAloud)
    }

    @Test
    fun `a corrupt rate does not turn the switch back off`() {
        val restored = McaChatReading.fromWire("true", "fast")
        assertTrue(restored.autoReadAloud)
        assertEquals(1.0f, restored.normalizedSpeechRate, 0f)
    }

    @Test
    fun `the rate wire format is stable and round trips`() {
        assertEquals("1.0", McaChatReading.formatSpeechRate(1.0f))
        assertEquals("1.2", McaChatReading.formatSpeechRate(1.2f))
        assertEquals(
            1.2f,
            McaChatReading.fromWire(null, McaChatReading.formatSpeechRate(1.2f)).normalizedSpeechRate,
            0.0001f
        )
    }
}
