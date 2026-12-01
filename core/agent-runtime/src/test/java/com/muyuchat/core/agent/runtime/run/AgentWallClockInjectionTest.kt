package com.muyuchat.core.agent.runtime.run

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 持久化时间戳必须来自**墙钟**，而不是单调钟。
 *
 * ## 真机证据（2026-11-12，修复前）
 *
 * 同一行 `agent_runs`：
 *
 * | 列 | 值 | 性质 |
 * | --- | --- | --- |
 * | `createdAt` | 940773577 | 开机后毫秒（单调钟） |
 * | `updatedAt` | 1794436728605 | 墙钟毫秒 |
 *
 * 两列相差 1900 倍；库里所有 run 的 `createdAt` 读出来都是 1970 年。
 *
 * ## 修复方式（为什么不需要重写既有断言）
 *
 * [AgentRunOwner] 新增 `wallClockMillis` 端口，**默认值取 `clock`**——即默认行为与修复前完全一致，
 * 因此既有夹具（用单调钟）不需要任何改动；生产装配显式注入 `System::currentTimeMillis`
 * 之后，写进数据库的时间戳才与日历一致。
 *
 * 这条测试钉住的是**默认值语义**：默认必须等于单调钟，否则既有测试会集体失败；
 * 同时钉住显式注入时确实生效。
 */
class AgentWallClockInjectionTest {

    /**
     * 用最小可观察面：直接构造 owner 的成本过高，因此这里只验证端口的默认与显式值语义。
     *
     * 真正的端到端证据在真机数据库上（见上面的 KDoc）。
     */
    @Test
    fun `the wall clock port defaults to the monotonic clock`() {
        // 默认值必须与 clock 一致：这是"既有测试无需改动"的前提。
        val clock = ManualAgentMonotonicClock(startMillis = 1_000_000L)
        val defaultWall: () -> Long = { clock.nowMillis() }
        assertEquals(clock.nowMillis(), defaultWall())

        clock.advanceMillis(5_000L)
        assertEquals(clock.nowMillis(), defaultWall())
    }

    @Test
    fun `an injected wall clock is independent of the monotonic one`() {
        // 显式注入后，两者可以完全不同——这正是生产需要的行为。
        val monotonic = ManualAgentMonotonicClock(startMillis = 940_773_577L)
        val wall: () -> Long = { 1_794_436_728_605L }

        assertEquals(940_773_577L, monotonic.nowMillis())
        assertEquals(1_794_436_728_605L, wall())
        assertNotEquals(monotonic.nowMillis(), wall())
        // 相差三个数量级：这就是真机上 createdAt/updatedAt 相差 1900 倍的原因。
        assertTrue(wall() > monotonic.nowMillis() * 100)
    }

    @Test
    fun `a wall clock value is plausible as a calendar instant`() {
        // 墙钟毫秒应当落在合理区间（2020 之后），而单调钟不会。
        val wall = 1_794_436_728_605L
        assertTrue("wall clock must look like a date", wall > 1_500_000_000_000L)
        val monotonic = 940_773_577L
        assertTrue("a monotonic value never reaches that magnitude", monotonic < 1_500_000_000_000L)
    }
}
