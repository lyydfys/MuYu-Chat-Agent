package com.muyuchat.mca.speech

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 语速映射的边界契约测试。
 *
 * 现行可听语义是：0.5–2.0 直接作为 sherpa `generate(speed)` 参数（以及系统 TTS 的倍率），
 * 不改采样率；非有限值按 1.0；越界钳制。这个切片只把它抽成纯函数，**不改变任何可听行为**，
 * 所以这里逐值断言原实现的等价结果，防止“整理时顺手改语义”。
 */
class OfflineTtsSpeedTest {

    @Test
    fun theBoundaryRatesPassThroughUnchanged() {
        assertEquals(0.5f, OfflineTtsSpeed.normalize(0.5f), 0.0f)
        assertEquals(1.0f, OfflineTtsSpeed.normalize(1.0f), 0.0f)
        assertEquals(2.0f, OfflineTtsSpeed.normalize(2.0f), 0.0f)
    }

    @Test
    fun ratesBelowTheMinimumAreClampedToTheMinimum() {
        assertEquals(0.5f, OfflineTtsSpeed.normalize(0.49f), 0.0f)
        assertEquals(0.5f, OfflineTtsSpeed.normalize(0.1f), 0.0f)
        assertEquals(0.5f, OfflineTtsSpeed.normalize(0.0f), 0.0f)
        assertEquals(0.5f, OfflineTtsSpeed.normalize(-1.0f), 0.0f)
    }

    @Test
    fun ratesAboveTheMaximumAreClampedToTheMaximum() {
        assertEquals(2.0f, OfflineTtsSpeed.normalize(2.01f), 0.0f)
        assertEquals(2.0f, OfflineTtsSpeed.normalize(10.0f), 0.0f)
        assertEquals(2.0f, OfflineTtsSpeed.normalize(Float.MAX_VALUE), 0.0f)
    }

    @Test
    fun insideTheRangeRatesAreNotSnappedOrRounded() {
        listOf(0.75f, 1.25f, 1.5f, 1.75f, 1.99f).forEach { rate ->
            assertEquals("区间内必须原样下发，不做吸附/四舍五入", rate, OfflineTtsSpeed.normalize(rate), 0.0f)
        }
    }

    @Test
    fun nonFiniteRatesFallBackToTheDefault() {
        // 原实现就是“NaN/±Inf 一律 1.0”，不是把 -Inf 钳到 0.5；抽函数不得改变这一点。
        assertEquals(1.0f, OfflineTtsSpeed.normalize(Float.NaN), 0.0f)
        assertEquals(1.0f, OfflineTtsSpeed.normalize(Float.POSITIVE_INFINITY), 0.0f)
        assertEquals(1.0f, OfflineTtsSpeed.normalize(Float.NEGATIVE_INFINITY), 0.0f)
        assertEquals(OfflineTtsSpeed.DEFAULT, OfflineTtsSpeed.normalize(Float.NaN), 0.0f)
    }

    @Test
    fun theSherpaParameterUsesExactlyTheSameRule() {
        val samples = listOf(0.1f, 0.5f, 1.0f, 1.5f, 2.0f, 3.0f, Float.NaN)
        samples.forEach { rate ->
            assertEquals(
                "sherpa speed 与系统 TTS 倍率必须共用同一条规则",
                OfflineTtsSpeed.normalize(rate),
                OfflineTtsSpeed.toSherpaSpeed(rate),
                0.0f
            )
        }
    }

    @Test
    fun theConstantsMatchTheProductRange() {
        assertEquals(0.5f, OfflineTtsSpeed.MIN, 0.0f)
        assertEquals(2.0f, OfflineTtsSpeed.MAX, 0.0f)
        assertEquals(1.0f, OfflineTtsSpeed.DEFAULT, 0.0f)
    }
}
