package com.muyuchat.mca.agent

import com.muyuchat.mca.agent.projection.AgentRunStaleness
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 孤儿 run 的判定口径：仍标着 RUNNING、但已经没有写入者。
 *
 * ## 为什么需要这条判据
 *
 * 进程被杀死时不会有异常可捕获，也就没有任何 run 会写终态。2026-11-12 真机上存在一个
 * 最后事件停在 02:43 的 run，两小时后界面仍显示"正在执行"——因为旧判据只看状态字段：
 * `running = !awaitingUser`。用户看到的是"卡住"，而真相是"它早就不在了"。
 *
 * 判定必须保守：宁可继续显示在跑，也不要凭不可信的时间把正常 run 判死。
 */
class AgentRunStalenessTest {

    private val staleAfter = AgentRunStaleness.STALE_AFTER_MILLIS

    @Test
    fun `a long-silent running run is stale`() {
        val last = 1_000_000L
        // 真机那次是沉默两小时，这里用阈值 +1 毫秒的最小越界。
        assertTrue(
            AgentRunStaleness.isStale(
                active = true,
                lastActivityAtMillis = last,
                nowMillis = last + staleAfter + 1L
            )
        )
    }

    @Test
    fun `a run still inside the window is not stale`() {
        val last = 1_000_000L
        assertFalse(
            AgentRunStaleness.isStale(
                active = true,
                lastActivityAtMillis = last,
                nowMillis = last + staleAfter
            )
        )
        assertFalse(
            AgentRunStaleness.isStale(
                active = true,
                lastActivityAtMillis = last,
                nowMillis = last + 1_000L
            )
        )
    }

    @Test
    fun `an inactive run is never reported as stale`() {
        // 已经停了的 run 由 reasonLabel / statusToken 解释，不再需要"它可能已经死了"这个补充说明。
        assertFalse(
            AgentRunStaleness.isStale(
                active = false,
                lastActivityAtMillis = 1L,
                nowMillis = staleAfter * 10
            )
        )
    }

    @Test
    fun `unknown timestamps never produce a verdict`() {
        assertFalse(
            "a missing last-activity time cannot decide anything",
            AgentRunStaleness.isStale(active = true, lastActivityAtMillis = 0L, nowMillis = 5_000_000L)
        )
        assertFalse(
            "a missing now clock cannot decide anything",
            AgentRunStaleness.isStale(active = true, lastActivityAtMillis = 1_000L, nowMillis = 0L)
        )
    }

    @Test
    fun `a backwards clock is not trusted`() {
        // 跨进程恢复后的陈旧行可能出现 now < last；此时不做判断，而不是算出负数就判死。
        assertFalse(
            AgentRunStaleness.isStale(
                active = true,
                lastActivityAtMillis = 5_000_000L,
                nowMillis = 1_000_000L
            )
        )
    }

    @Test
    fun `the threshold is wide enough to outlast one tool timeout`() {
        // 工具超时是 30 秒；阈值必须显著大于它，否则一次正常的慢工具就会被误判成孤儿。
        assertTrue(
            "the staleness window must exceed the 30s tool timeout",
            staleAfter >= 90_000L
        )
    }
}
