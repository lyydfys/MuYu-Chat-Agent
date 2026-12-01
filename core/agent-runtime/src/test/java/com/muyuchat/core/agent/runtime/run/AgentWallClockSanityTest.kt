package com.muyuchat.core.agent.runtime.run

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 墙钟量级守卫：把"漏注入导致静默降级成单调钟"变成可观测事实。
 *
 * ## 真机背景（2026-11-12 与 2026-11-13 两次）
 *
 * 同一行 `agent_runs` 里 `createdAt = 899181375`（开机毫秒）与
 * `updatedAt = 1794518401840`（墙钟）相差约 57 年，而**单元测试全绿**——
 * 因为测试夹具本来就注入单调钟。这个缺陷两次都是靠读真机数据库倒推发现的。
 *
 * 守卫的做法是"报告而不清洗"：改写值会让"本来是什么"永久消失且打翻夹具断言；
 * 报告则能在真机 logcat 里直接定位到漏注入的路径。
 */
class AgentWallClockSanityTest {

    private val reported = mutableListOf<String>()

    /**
     * 只看**可疑值报告**，排除首次调用探针。
     *
     * 探针是 R216 加的：它**无条件**报一次（目的是在"值看起来正常但库里仍是单调钟"时也能留下痕迹）。
     * 而下面这些用例验证的是"可疑值会不会被报告"这件事本身，所以必须把探针那条滤掉，
     * 否则每个用例都会多出一条与断言无关的记录。
     */
    private val warnings: List<String> get() = reported.filterNot { it.contains("first call") }

    @After
    fun tearDown() {
        AgentWallClockSanity.clearSink()
    }

    @Test
    fun `a monotonic up-time value is reported`() {
        AgentWallClockSanity.installSink { reported += it }
        // 真机实测值：开机后约 10.4 天。
        AgentWallClockSanity.check(899_181_375L)
        assertEquals(1, warnings.size)
        assertTrue("the report must name the value", warnings.single().contains("899181375"))
        assertTrue("the report must call it monotonic", warnings.single().contains("monotonic"))
    }

    @Test
    fun `a real wall-clock value is silent`() {
        AgentWallClockSanity.installSink { reported += it }
        AgentWallClockSanity.check(1_794_518_401_840L)
        assertTrue("a plausible wall clock must not warn", warnings.isEmpty())
    }

    @Test
    fun `check returns the value so it can be used inline`() {
        AgentWallClockSanity.installSink { reported += it }
        assertEquals(1_794_518_401_840L, AgentWallClockSanity.check(1_794_518_401_840L))
        assertEquals(899_181_375L, AgentWallClockSanity.check(899_181_375L))
    }

    @Test
    fun `the default sink is silent and never throws`() {
        AgentWallClockSanity.clearSink()
        // 没有 sink 时既不能抛，也不能崩：一次可疑时间戳不该让整条 run 失败。
        assertEquals(899_181_375L, AgentWallClockSanity.check(899_181_375L))
        assertTrue(reported.isEmpty())
    }

    @Test
    fun `zero and negative values are not reported as monotonic`() {
        // 0 与负数是"未设置/未知"，不是单调钟；不该刷警告。
        AgentWallClockSanity.installSink { reported += it }
        AgentWallClockSanity.check(0L)
        AgentWallClockSanity.check(-1L)
        assertTrue(warnings.isEmpty())
    }

    @Test
    fun `the report names the calling frame`() {
        // 根因排查需要"谁传了单调钟"，而不只是"有个值不对"。
        AgentWallClockSanity.installSink { reported += it }
        AgentWallClockSanity.check(899_181_375L)
        // 现在会有两条：一条首次探针、一条可疑值报告。取后者。
        val message = reported.last { it.contains("looks monotonic") }
        assertTrue(
            "the report must include a stack frame from this test: $message",
            message.contains("via ") && message.contains("AgentWallClockSanityTest")
        )
    }

    @Test
    fun `a plausible wall clock never pays for a stack capture`() {
        // 正常路径是热路径，抓栈必须只在可疑分支发生。
        AgentWallClockSanity.installSink { reported += it }
        AgentWallClockSanity.check(1_794_518_401_840L)
        assertTrue("no report means no capture", warnings.isEmpty())
    }

    @Test
    fun `the first call is always reported once, even when the value looks fine`() {
        // 探针的价值就在这里：它不依赖"值可疑"这个前提。
        // R215 真机库里 createdAt 是单调钟、而 MCA-CLOCK 零输出——正是需要这条探针的时刻。
        AgentWallClockSanity.clearSink()
        AgentWallClockSanity.installSink { reported += it }
        AgentWallClockSanity.check(1_794_518_401_840L) // 墙钟，本该"静默"
        assertTrue(
            "the first call must be reported even for a plausible wall clock: $reported",
            reported.any { it.contains("first call") && it.contains("kind=wall") }
        )
    }

    @Test
    fun `the first-call probe is reported only once`() {
        AgentWallClockSanity.clearSink()
        AgentWallClockSanity.installSink { reported += it }
        AgentWallClockSanity.check(1_794_518_401_840L)
        AgentWallClockSanity.check(1_794_518_401_900L)
        AgentWallClockSanity.check(1_794_518_401_950L)
        assertEquals("the probe must not spam", 1, reported.count { it.contains("first call") })
    }

    @Test
    fun `a monotonic first call is labelled as such`() {
        AgentWallClockSanity.clearSink()
        AgentWallClockSanity.installSink { reported += it }
        AgentWallClockSanity.check(909_958_701L) // R215 真机实测值
        assertTrue(
            "the probe must label a monotonic value: $reported",
            reported.any { it.contains("first call") && it.contains("909958701") && it.contains("monotonic") }
        )
    }
}
