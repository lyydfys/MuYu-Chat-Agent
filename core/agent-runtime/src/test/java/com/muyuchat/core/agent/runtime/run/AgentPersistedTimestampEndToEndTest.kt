package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.runtime.testing.AgentOwnerHarness
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **真实写入路径**的端到端验证：任务/运行的时间戳是否用了墙钟。
 *
 * ## 为什么需要这一层
 *
 * [AgentWallClockInjectionTest] 只验证端口的取值语义；它不能证明"写入时真的用了墙钟"。
 * 这条测试走 `owner.createTask` → 真实 journal 写入 → 读回 `AgentTask.createdAtMillis`，
 * 因此能证明端到端行为，而不依赖真机。
 *
 * ## 真机为何没能做这一步
 *
 * 2026-11-13：真机上的云端模型声明 `supportsTools: false`，Agent 无法启动，
 * 因此无法在真机产生新 run 来观察时间戳（详见
 * `docs/verification/EVIDENCE_CLOCK_FIX_STATUS_2026-11-13.md`）。
 *
 * ## 默认值为什么也要测
 *
 * `wallClockMillis` 的默认值是单调钟——这是"既有 515 个测试无需改动"的前提。
 * 若有人把默认值改成墙钟，这里会立刻失败，提醒他"你要去改全量测试夹具了"。
 */
class AgentPersistedTimestampEndToEndTest {

    private val monotonicBase = 1_000_000L
    private val wallBase = 1_794_436_728_605L

    @Test
    fun `without injection the persisted timestamp stays on the monotonic clock`() = runTest {
        // 保护既有行为：默认不注入时，时间戳与单调钟一致（否则 515 个测试会集体失败）。
        val harness = AgentOwnerHarness(scope = backgroundScope)
        val task = harness.createTask()

        assertEquals(monotonicBase, task.createdAtMillis)
        assertEquals(monotonicBase, reReadCreatedAt(harness))
    }

    @Test
    fun `with injection the persisted timestamp uses the wall clock`() = runTest {
        // 生产行为：注入墙钟后，写进 journal 的时间戳必须是日历时间。
        val harness = AgentOwnerHarness(
            scope = backgroundScope,
            wallClockMillis = { wallBase }
        )
        val task = harness.createTask()

        assertEquals("task createdAt must be the wall clock", wallBase, task.createdAtMillis)
        // 它必须与单调钟明显不同（这正是修复前 1970 年问题的反面）。
        assertNotEquals(monotonicBase, task.createdAtMillis)
        assertTrue(
            "a persisted timestamp must look like a calendar instant",
            task.createdAtMillis > 1_500_000_000_000L
        )
    }

    /** 从 journal 重新读回任务的时间戳（交叉校验投影之外的真实存储值）。 */
    private suspend fun reReadCreatedAt(harness: AgentOwnerHarness): Long =
        harness.journal.allTasks().last().createdAtMillis
}
