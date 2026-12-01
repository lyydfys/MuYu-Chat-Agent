package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentCommandResult
import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.core.agent.runtime.testing.AgentOwnerHarness
import com.muyuchat.core.agent.runtime.testing.ScriptedRunExecutor
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 多 run 并发的**行为**（不是纯判定，而是真的让 owner 跑起来）。
 *
 * 这组断言是「第二个任务不开始」这个用户可见问题的回归防线：
 * 上限为 1 时第二条必须排队（保持既有契约），上限为 2 时两条必须真的同时在跑。
 */
class AgentRunConcurrencyTest {

    /**
     * 一份**本地**模型绑定，权重指纹由参数指定。
     *
     * 并发的两个用例需要两条 run 不争用同一份本地权重。用两份不同权重而不是云端绑定：
     * 默认 `AgentRunPolicy.networkPolicy = LOCAL_ONLY`，云端绑定在这个策略下不是合法组合。
     */
    private fun localBinding(weights: String) = com.muyuchat.core.agent.contract.AgentModelBinding(
        providerId = "local",
        modelId = "mnn-qwen3-4b",
        runtime = "MNN_CPU",
        assetFingerprint = weights,
        protocolMode = com.muyuchat.core.agent.contract.AgentProtocolMode.PROMPTED_V1,
        modelDisplayName = "fixture " + weights
    )


    @Test
    fun `two runs execute at the same time when the limit is two`() = runTest {
        val executor = ScriptedRunExecutor().apply { suspendForever = true }
        val harness = AgentOwnerHarness(
            scope = backgroundScope,
            executor = executor,
            maxConcurrentRuns = 2
        )
        val firstTask = harness.createTask("并发任务一", binding = localBinding("sha256:a"))
        val secondTask = harness.createTask("并发任务二", binding = localBinding("sha256:b"))

        val firstRunId = (harness.start(firstTask) as AgentCommandResult.Accepted).runId!!
        runCurrent()
        val secondRunId = (harness.start(secondTask) as AgentCommandResult.Accepted).runId!!
        runCurrent()

        // 两条都进了 executor，且 owner 同时持有两个执行槽。
        assertEquals(2, executor.executeCount)
        assertEquals(2, harness.owner.activeCount)
        assertEquals(AgentRunState.RUNNING, harness.run(firstRunId)!!.state)
        assertEquals(AgentRunState.RUNNING, harness.run(secondRunId)!!.state)
    }

    @Test
    fun `the second run keeps waiting when the limit is one`() = runTest {
        val executor = ScriptedRunExecutor().apply { suspendForever = true }
        // 显式收紧到 1：默认值已放开到 2，这条用例保护的是"收紧之后仍然只跑一条"。
        val harness = AgentOwnerHarness(
            scope = backgroundScope,
            executor = executor,
            maxConcurrentRuns = 1
        )
        val firstTask = harness.createTask("先跑的任务")
        val secondTask = harness.createTask("排队的任务")

        val firstRunId = (harness.start(firstTask) as AgentCommandResult.Accepted).runId!!
        runCurrent()
        val secondRunId = (harness.start(secondTask) as AgentCommandResult.Accepted).runId!!
        runCurrent()

        // 单槽契约：只有一条在跑，另一条还在队列里等。
        assertEquals(1, executor.executeCount)
        assertEquals(1, harness.owner.activeCount)
        assertEquals(AgentRunState.RUNNING, harness.run(firstRunId)!!.state)
        assertEquals(AgentRunState.QUEUED, harness.run(secondRunId)!!.state)
    }

    @Test
    fun `the default policy runs two runs together`() = runTest {
        // 这条锁住"默认放开"这件事本身：ADR 0013 方案 B 的默认值，改动需要在这里显式承认。
        val executor = ScriptedRunExecutor().apply { suspendForever = true }
        val harness = AgentOwnerHarness(scope = backgroundScope, executor = executor)
        val firstTask = harness.createTask("默认并发一", binding = localBinding("sha256:a"))
        val secondTask = harness.createTask("默认并发二", binding = localBinding("sha256:b"))

        harness.start(firstTask)
        runCurrent()
        harness.start(secondTask)
        runCurrent()

        assertEquals(
            "默认并发上限应为 2（ADR 0013 方案 B）",
            2,
            harness.owner.maxConcurrentRuns
        )
        assertEquals(2, executor.executeCount)
        assertEquals(2, harness.owner.activeCount)
    }

    @Test
    fun `cancelling one of two concurrent runs leaves the other running`() = runTest {
        val executor = ScriptedRunExecutor().apply { suspendForever = true }
        val harness = AgentOwnerHarness(
            scope = backgroundScope,
            executor = executor,
            maxConcurrentRuns = 2
        )
        val firstTask = harness.createTask("会被取消的任务", binding = localBinding("sha256:a"))
        val secondTask = harness.createTask("要继续跑的任务", binding = localBinding("sha256:b"))

        val firstRunId = (harness.start(firstTask) as AgentCommandResult.Accepted).runId!!
        runCurrent()
        val secondRunId = (harness.start(secondTask) as AgentCommandResult.Accepted).runId!!
        runCurrent()
        assertEquals(2, harness.owner.activeCount)

        val runningFirst = harness.run(firstRunId)!!
        harness.owner.requestCancel(
            com.muyuchat.core.agent.contract.CancelAgentRun(
                commandId = harness.ids.nextId("cmd"),
                runId = firstRunId,
                expectedRunRevision = runningFirst.revision
            )
        )
        runCurrent()

        // 取消其中一条不能波及另一条：这正是并发最容易被写错的地方。
        assertEquals(AgentRunState.RUNNING, harness.run(secondRunId)!!.state)
        assertEquals(1, harness.owner.activeCount)
    }
}
