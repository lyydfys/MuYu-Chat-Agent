package com.muyuchat.mca.speech

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * “云端刚失败 → 下一次按键跳过云端”的时间窗。
 *
 * 这一条不是为了省一次请求，而是为了让回落链的**最后一级（系统识别）**真的能被触达：
 * 松手后的会话已经结束，同一次按键不可能重新开麦；如果下次按键立刻又打同一个坏端点，
 * 用户会一直卡在云端失败上，系统识别永远轮不到。
 */
class CloudSpeechCooldownTest {

    @Test
    fun `从未失败时不冷却`() {
        assertFalse(CloudSpeechCooldown.isCoolingDown(nowMs = 1_000L, failedAtMs = null))
    }

    @Test
    fun `刚失败后处于冷却窗口`() {
        assertTrue(CloudSpeechCooldown.isCoolingDown(nowMs = 10_000L, failedAtMs = 10_000L))
        assertTrue(
            CloudSpeechCooldown.isCoolingDown(
                nowMs = 10_000L + CloudSpeechCooldown.DURATION_MS - 1,
                failedAtMs = 10_000L
            )
        )
    }

    @Test
    fun `窗口结束后云端重新参与`() {
        assertFalse(
            CloudSpeechCooldown.isCoolingDown(
                nowMs = 10_000L + CloudSpeechCooldown.DURATION_MS,
                failedAtMs = 10_000L
            )
        )
    }

    @Test
    fun `失败时间来自未来时按冷却处理`() {
        // 时钟被改（或读数倒退）时不能立刻重打坏端点，也不能永久跳过：按冷却处理即可。
        assertTrue(CloudSpeechCooldown.isCoolingDown(nowMs = 5_000L, failedAtMs = 9_000L))
    }
}
