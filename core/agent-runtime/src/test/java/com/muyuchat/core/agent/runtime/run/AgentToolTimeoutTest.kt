package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentErrorCodes
import com.muyuchat.core.agent.contract.AgentToolCatalog
import com.muyuchat.core.agent.contract.AgentToolContext
import com.muyuchat.core.agent.contract.AgentToolDescriptor
import com.muyuchat.core.agent.contract.AgentToolExecutor
import com.muyuchat.core.agent.contract.AgentToolResult
import com.muyuchat.core.agent.contract.AgentToolResultStatus
import com.muyuchat.core.agent.contract.FrozenToolCommand
import com.muyuchat.core.agent.runtime.journal.InMemoryAgentJournal
import com.muyuchat.core.agent.runtime.testing.AgentRuntimeFixtures
import com.muyuchat.core.agent.runtime.testing.RecordingToolExecutor
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The tool deadline applied in [AgentToolExecutionPipeline.invoke].
 *
 * On a real device a `device.screen` call into the accessibility engine suspended forever. Because
 * `invoke` only converted *throws* into outcomes, the pipeline stayed inside `tool.started` with no
 * `tool.result`, the run kept its `RUNNING` state and the journal stopped advancing. Three separate
 * runs froze that way and each one read to the user as "the app is stuck".
 *
 * `AgentBudget.toolTimeoutMillis` already existed and was persisted, but nothing ever applied it.
 * These tests pin the behaviour so the field cannot silently stay decoration.
 */
class AgentToolTimeoutTest {

    /** Never answers, which is what a wedged binder call looks like from inside the pipeline. */
    private class HangingExecutor(override val descriptor: AgentToolDescriptor) : AgentToolExecutor {
        var invoked = false

        override suspend fun execute(
            command: FrozenToolCommand,
            context: AgentToolContext
        ): AgentToolResult {
            invoked = true
            delay(Long.MAX_VALUE)
            return AgentRuntimeFixtures.successResult()
        }
    }

    private fun pipeline(journal: InMemoryAgentJournal) = AgentToolExecutionPipeline(
        toolLedger = journal,
        clock = { 1_500L },
        // `invoke` never consults the catalog; `begin` does. An empty one keeps this test focused
        // on the deadline rather than on admission, which other suites already cover.
        catalog = object : AgentToolCatalog {
            override fun find(toolKey: String): AgentToolExecutor? = null
            override fun snapshot(): List<AgentToolDescriptor> = emptyList()
        }
    )

    private fun started(executor: AgentToolExecutor) = AgentToolExecutionPipeline.Begin.Started(
        run = AgentRuntimeFixtures.run(),
        command = AgentRuntimeFixtures.frozenCommandFor(),
        executor = executor,
        context = AgentToolContext(
            taskId = AgentRuntimeFixtures.TASK_ID,
            workspaceId = "workspace-1",
            runId = AgentRuntimeFixtures.RUN_ID,
            stepIndex = 0,
            runEpoch = 1L,
            policyVersion = 1L,
            workspaceReadGranted = true
        )
    )

    @Test(timeout = 20_000)
    fun `a tool that never answers becomes a timeout outcome instead of hanging forever`() =
        runBlocking {
            val executor = HangingExecutor(AgentRuntimeFixtures.toolDescriptors().first())
            val result = pipeline(InMemoryAgentJournal())
                .invoke(started(executor), timeoutMillis = 250L)

            assertTrue("the executor must actually have been entered", executor.invoked)
            assertEquals(AgentToolResultStatus.UNKNOWN, result.status)
            assertEquals(AgentErrorCodes.TOOL_TIMEOUT, result.errorCode)
            // The tool ran and did not answer, so it may have touched the phone: never claim safety.
            assertTrue(result.possibleSideEffects)
        }

    @Test(timeout = 20_000)
    fun `a tool that answers in time is unaffected by the bound`() = runBlocking {
        val descriptor = AgentRuntimeFixtures.toolDescriptors().first()
        val executor = RecordingToolExecutor(descriptor)
        val result = pipeline(InMemoryAgentJournal())
            .invoke(started(executor), timeoutMillis = 5_000L)

        assertEquals(1, executor.executeCount)
        assertEquals(AgentToolResultStatus.SUCCEEDED, result.status)
        assertFalse(result.possibleSideEffects)
    }
    /**
     * 快速完成的工具必须**快速返回**，不能被计时器陪跑整个超时时长。
     *
     * ## 为什么这条测试比"结果正确"更要紧
     *
     * 2026-11-12 真机上每个工具都耗时 30073~30082ms，状态却是 SUCCEEDED：`select` 在工具完成时
     * 立刻返回，但 `coroutineScope` 还要等那个仍在 `delay(30_000)` 的 timer 子协程结束。
     * 既有用例只断言"状态正确"，所以它对这个缺陷完全无感——工具确实成功了，只是慢了三十秒。
     *
     * 因此这里断的是**耗时**：超时给到 30 秒，工具瞬间返回，那么整个 `invoke` 必须在远小于
     * 30 秒内完成。用 2 秒作为上限，既远离 flaky（真机修复后实测是毫秒级），又足以抓住
     * "陪跑 30 秒"这种数量级的错误。
     */
    @Test(timeout = 20_000)
    fun `a fast tool returns fast instead of waiting out the timeout`() = runBlocking {
        val descriptor = AgentRuntimeFixtures.toolDescriptors().first()
        val executor = RecordingToolExecutor(descriptor)
        val boundMillis = 30_000L

        // 用墙钟直接量：`measureTimeMillis` 在这个模块的协程上下文里不可用，而这里要的
        // 正是"真实经过的时间"，不需要协程语义。
        val beganNanos = System.nanoTime()
        val result = pipeline(InMemoryAgentJournal())
            .invoke(started(executor), timeoutMillis = boundMillis)
        val elapsed = (System.nanoTime() - beganNanos) / 1_000_000L
        assertEquals(AgentToolResultStatus.SUCCEEDED, result.status)

        assertTrue(
            "a tool that answered immediately must not wait out the ${boundMillis}ms bound; " +
                "measured ${elapsed}ms",
            elapsed < 2_000L
        )
    }
}