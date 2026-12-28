package com.muyuchat.mca.agent

import com.muyuchat.core.agent.contract.AgentSpentBudget
import com.muyuchat.mca.agent.projection.AgentRunElapsed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "已耗时"只在该值可信时才显示。
 *
 * ## 这条测试对应一次真实的界面事故
 *
 * 2026-11-12 真机运行卡上出现 **`已耗时 498193小时23分38秒`**（约 41 年）。
 * 原因是 `updatedAtMillis - createdAtMillis` 把**墙钟**和**单调钟**相减：`createdAt` 约 8.7 亿
 * 毫秒（开机后经过的时间），`updatedAt` 约 1.79 万亿毫秒（2026 年）。
 *
 * 显示"41 年"比不显示更糟——它让人以为时间统计整个坏掉，从而怀疑其余所有数字。
 * 所以口径是：**算不出可信值就返回 null**，由卡片隐藏这一段。
 */
class AgentRunElapsedTest {

    private val spentNone = AgentSpentBudget()
    private val hour = 3_600_000L

    @Test
    fun `a wall clock against a monotonic start is rejected, not rendered as 41 years`() {
        // 真机那两行的量级：createdAt≈8.7e8（单调），updatedAt≈1.79e12（墙钟）。
        assertNull(
            "a cross-clock subtraction must never become a displayed duration",
            AgentRunElapsed.of(
                runCreatedAtMillis = 879_164_261L,
                runUpdatedAtMillis = 1_794_375_182_862L,
                spent = spentNone
            )
        )
    }

    @Test
    fun `a plausible span is accepted`() {
        assertEquals(90_000L, AgentRunElapsed.of(1_000_000L, 1_090_000L, spentNone))
        assertEquals(2L * hour, AgentRunElapsed.of(1_000_000L, 1_000_000L + 2L * hour, spentNone))
    }

    @Test
    fun `a span beyond a day is treated as untrustworthy`() {
        val justOver = AgentRunElapsed.MAX_PLAUSIBLE_SPAN_MILLIS + 1L
        assertNull(
            "even a very long real run is far short of a day; beyond it the clocks disagree",
            AgentRunElapsed.of(1_000_000L, 1_000_000L + justOver, spentNone)
        )
        assertEquals(
            "the bound itself is still accepted, so a genuine 24h run is not hidden",
            AgentRunElapsed.MAX_PLAUSIBLE_SPAN_MILLIS,
            AgentRunElapsed.of(1_000_000L, 1_000_000L + AgentRunElapsed.MAX_PLAUSIBLE_SPAN_MILLIS, spentNone)
        )
    }

    @Test
    fun `the measured active time always wins`() {
        // runActiveTimeMillis 是运行时实测值，语义最清楚（不含排队与等待用户），不需要可信性判断。
        assertEquals(
            42_000L,
            AgentRunElapsed.of(0L, 0L, AgentSpentBudget(runActiveTimeMillis = 42_000L))
        )
    }

    @Test
    fun `missing or backwards timestamps yield nothing`() {
        assertNull(AgentRunElapsed.of(0L, 1_000_000L, spentNone))
        assertNull(AgentRunElapsed.of(1_000_000L, 0L, spentNone))
        assertNull(AgentRunElapsed.of(2_000_000L, 1_000_000L, spentNone))
    }

    @Test
    fun `an identical pair yields nothing rather than a zero`() {
        // 0 会被渲染成"已耗时 0 秒"，那是把"未知"伪装成测量值。
        assertNull(AgentRunElapsed.of(1_000_000L, 1_000_000L, spentNone))
    }

    @Test
    fun `the plausible bound is far above the budget ceiling`() {
        assertTrue(
            "the bound must be much larger than the 15-minute active-time budget",
            AgentRunElapsed.MAX_PLAUSIBLE_SPAN_MILLIS > 900_000L * 10
        )
    }

    @Test
    fun `after the wall clock fix a real run reports its true duration`() {
        // 时钟修复（Round 97）之后，`createdAt` 与 `updatedAt` 都来自墙钟——
        // 这正是"已耗时"能够重新显示的前提。真机数据：6dc3c0ff 那次运行约 8.4 秒。
        val createdAt = 1_794_436_720_186L
        val updatedAt = 1_794_436_728_543L
        assertEquals(8_357L, AgentRunElapsed.of(createdAt, updatedAt, spentNone))
    }

    @Test
    fun `the pre-fix device row and the post-fix row differ by three orders of magnitude`() {
        // 对照：修复前同一行的 createdAt 是 8.7e8 量级（必须被拒），
        // 修复后是 1.79e12 量级（必须被接受）。这条把两个时代的数据钉在一起。
        val wallUpdate = 1_794_436_728_543L
        assertNull(
            "pre-fix row must stay rejected",
            AgentRunElapsed.of(940_773_577L, wallUpdate, spentNone)
        )
        assertEquals(
            "post-fix row must yield a plausible duration",
            8_357L,
            AgentRunElapsed.of(1_794_436_720_186L, wallUpdate, spentNone)
        )
    }

    @Test
    fun `live elapsed advances during active running and hides overnight restart span`() {
        val createdAt = 1_798_255_904_309L
        val updatedAt = createdAt + 400L
        assertEquals(
            29_000L,
            AgentRunElapsed.of(
                runCreatedAtMillis = createdAt,
                runUpdatedAtMillis = updatedAt,
                spent = spentNone,
                liveNowMillis = createdAt + 29_000L
            )
        )
        assertNull(
            AgentRunElapsed.of(
                runCreatedAtMillis = createdAt,
                runUpdatedAtMillis = createdAt + 9L * hour,
                spent = spentNone,
                interruptedByRestart = true
            )
        )
        assertEquals(
            12_000L,
            AgentRunElapsed.of(
                runCreatedAtMillis = createdAt,
                runUpdatedAtMillis = createdAt + 9L * hour,
                spent = AgentSpentBudget(runActiveTimeMillis = 12_000L),
                interruptedByRestart = true
            )
        )
    }
}
