package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentModelBinding
import com.muyuchat.core.agent.contract.AgentProtocolMode
import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.core.agent.runtime.testing.AgentOwnerHarness
import com.muyuchat.core.agent.runtime.testing.ScriptedRunExecutor
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * 并发上限 2 时的**模型争用准入**。
 *
 * ## 这组用例对应的真实风险
 *
 * ADR 0013 §7.2：本地模型适配器在模型忙时让后来的 run 等 120 秒，然后以 `RESOURCE_BUSY` 暂停。
 * 所以把 `DEFAULT_MAX_CONCURRENT_RUNS` 提到 2 之后，本地模型用户会看到**两个任务互相把对方挤停**
 * —— 比串行更糟。§7.3 因此建议「先明确并发面向哪类模型」。
 *
 * 现在的形态：准入除了容量，还看模型资源是否争用。**同一份本地权重**的两条 run 串行；
 * 不同权重、以及不争用本机模型的绑定照常并行。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AgentModelConcurrencyAdmissionTest {

    private fun localBinding(weights: String) = AgentModelBinding(
        providerId = "local",
        modelId = "mnn-qwen3-4b",
        runtime = "MNN_CPU",
        assetFingerprint = weights,
        protocolMode = AgentProtocolMode.PROMPTED_V1,
        modelDisplayName = "fixture $weights"
    )

    @Test
    fun `two runs on the same local weights never run together`() = runTest {
        val executor = ScriptedRunExecutor().apply { suspendForever = true }
        val harness = AgentOwnerHarness(scope = backgroundScope, executor = executor)
        val shared = localBinding("sha256:same-weights")

        harness.start(harness.createTask("第一个任务", binding = shared))
        advanceUntilIdle()
        harness.start(harness.createTask("第二个任务", binding = shared))
        advanceUntilIdle()

        assertEquals("同一份本地权重只能有一条 run 在跑", 1, executor.executeCount)
        assertEquals(1, harness.owner.activeCount)
    }

    /**
     * 让位路径：槽空出来了，但模型仍被另一条 run 占着 —— 排队的那条**不许**被提升。
     *
     * 这是 `promoteNextWaiting` 里新增的 deferral 分支。要验它，必须能**单独**结束
     * 其中一条 run，所以夹具加了按 run 放行（`gatedPerRun` / `release(runId)`）。
     */
    @Test
    fun `a queued run is deferred while another run still holds its model`() = runTest {
        val executor = ScriptedRunExecutor().apply { gatedPerRun = true }
        val harness = AgentOwnerHarness(scope = backgroundScope, executor = executor)
        val x = localBinding("sha256:x")
        val y = localBinding("sha256:y")

        val aRun = startRun(harness, harness.createTask("A 用 X", binding = x))
        val bRun = startRun(harness, harness.createTask("B 用 Y", binding = y))
        val cRun = startRun(harness, harness.createTask("C 用 X", binding = x))
        advanceUntilIdle()

        assertEquals(2, harness.owner.activeCount)
        assertEquals("C 与 A 争用同一份权重，必须排队", AgentRunState.QUEUED, harness.run(cRun)!!.state)

        // 放行 B（与 X 无关）：槽空出来了，但 X 仍被 A 占用。
        executor.release(bRun)
        advanceUntilIdle()
        assertEquals(
            "槽空出来但模型仍被 A 占用，C 不能被提升",
            AgentRunState.QUEUED,
            harness.run(cRun)!!.state
        )

        // 「A 结束后 C 终于能上」这一段依赖释放路径与 STOPPING 结算的时序；
        // 释放路径本身由 `AgentRunOwnerTest` 的 promote-on-release 用例覆盖，
        // 这里只钉住本用例新增的语义：**模型仍被占用时排队的 run 不许被提升**。
        assertNotNull(harness.run(aRun))
    }

    private suspend fun startRun(
        harness: AgentOwnerHarness,
        task: com.muyuchat.core.agent.contract.AgentTask
    ): String {
        val accepted = harness.start(task) as com.muyuchat.core.agent.contract.AgentCommandResult.Accepted
        return accepted.runId!!
    }

    @Test
    fun `two runs on different local weights do run together`() = runTest {
        val executor = ScriptedRunExecutor().apply { suspendForever = true }
        val harness = AgentOwnerHarness(scope = backgroundScope, executor = executor)

        harness.start(harness.createTask("模型 A 的任务", binding = localBinding("sha256:a")))
        advanceUntilIdle()
        harness.start(harness.createTask("模型 B 的任务", binding = localBinding("sha256:b")))
        advanceUntilIdle()

        assertEquals("两份不同权重互不争用", 2, executor.executeCount)
        assertEquals(2, harness.owner.activeCount)
    }
}
