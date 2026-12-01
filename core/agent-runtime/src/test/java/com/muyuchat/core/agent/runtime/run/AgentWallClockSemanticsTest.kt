package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentCommandResult
import com.muyuchat.core.agent.runtime.testing.AgentOwnerHarness
import com.muyuchat.core.agent.runtime.testing.ScriptedRunExecutor
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 落库时间戳必须来自**墙钟**，不是单调钟。
 *
 * ## 为什么单独立一组
 *
 * 其它用例的夹具让墙钟与单调钟取同一个值（`wallClockMillis = { clock.nowMillis() }`），
 * 于是「写错时钟」在那些用例里**看不出来**。这组用两个明显不同的值：
 * 单调钟从 0 开始走，墙钟给一个 2026 年的时间点。任何落库字段拿错了时钟，
 * 断言立刻失败。
 *
 * 缺陷背景见 `docs/verification/DEFECT_AGENT_DUAL_CLOCK_2026-11-12.md`：
 * 真机上出现过 `createdAt` 是墙钟、`updatedAt` 是单调钟，同一行两列相差 41 年，
 * 界面因此只能把「用时」整段隐藏。
 */
class AgentWallClockSemanticsTest {

    /** 2026-11-16 左右的一个墙钟毫秒值。 */
    private val wallClock = 1_794_800_000_000L

    @Test
    fun `a persisted run carries wall clock timestamps in both columns`() = runTest {
        val executor = ScriptedRunExecutor()
        val harness = AgentOwnerHarness(
            scope = backgroundScope,
            executor = executor,
            wallClockMillis = { wallClock }
        )
        val task = harness.createTask("时间语义")
        val started = harness.start(task) as AgentCommandResult.Accepted
        runCurrent()

        val run = harness.run(started.runId!!)!!
        assertEquals("createdAt 必须是墙钟", wallClock, run.createdAtMillis)
        assertEquals("updatedAt 必须是墙钟", wallClock, run.updatedAtMillis)
        // 真正的判据：两列必须可以互相比较。混用两套时钟时这个差会是几十年的量级。
        assertTrue(
            "updatedAt 与 createdAt 必须可比，实际相差 ${run.updatedAtMillis - run.createdAtMillis}ms",
            run.updatedAtMillis - run.createdAtMillis in 0..60_000L
        )
    }

    @Test
    fun `a persisted task carries wall clock timestamps in both columns`() = runTest {
        val harness = AgentOwnerHarness(
            scope = backgroundScope,
            executor = ScriptedRunExecutor(),
            wallClockMillis = { wallClock }
        )
        val task = harness.createTask("任务时间语义")
        assertEquals(wallClock, task.createdAtMillis)
        assertEquals(wallClock, task.updatedAtMillis)
    }
}
