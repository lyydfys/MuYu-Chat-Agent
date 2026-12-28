package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentApprovalDecision
import com.muyuchat.core.agent.contract.AgentCommandResult
import com.muyuchat.core.agent.contract.AgentErrorCodes
import com.muyuchat.core.agent.contract.AgentPauseReason
import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.core.agent.contract.AnswerAgentQuestion
import com.muyuchat.core.agent.contract.CancelAgentRun
import com.muyuchat.core.agent.contract.ResolveAgentApproval
import com.muyuchat.core.agent.contract.ToolInvocationStatus
import com.muyuchat.core.agent.runtime.testing.AgentOwnerHarness
import com.muyuchat.core.agent.runtime.testing.AgentRuntimeFixtures
import com.muyuchat.core.agent.runtime.testing.ScriptedRunExecutor
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S03 (structured continue handoff, stop settlement isolation) and S04 (strict approval/question
 * binding and consecutive approvals) regression tests.
 */
class AgentControlHardeningTest {

    @Test
    fun `structured continue handoff carries predecessor fields and caps seed goal`() {
        val context = ContinueHandoffContext(
            predecessorRunId = "run-prev-1",
            predecessorEpoch = 3L,
            verifiedActions = listOf("  read brief  ", "read brief", "checked screen"),
            pendingGoals = listOf("write report"),
            pendingInterjections = listOf("keep concise"),
            activeSurface = "virtual_screen",
            nextCheck = "confirm report exists"
        )
        val handoff = AgentStopHandoffSummary(
            didWhat = "执行了 2 步",
            sawWhat = "看到摘要",
            leftToDo = "保存文件",
            rendered = "已停止"
        )
        val plan = planContinue(
            stoppedRun = AgentRunState.PAUSED,
            handoff = handoff,
            originalGoal = "整理报告",
            context = context
        )
        assertTrue(plan.canContinue)
        assertEquals("run-prev-1", plan.predecessorRunId)
        assertEquals(3L, plan.predecessorEpoch)
        assertEquals(listOf("read brief", "checked screen"), plan.verifiedActions)
        assertEquals(listOf("write report"), plan.pendingGoals)
        assertEquals(listOf("keep concise"), plan.pendingInterjections)
        assertEquals("virtual_screen", plan.activeSurface)
        assertEquals("confirm report exists", plan.nextCheck)
        assertTrue(plan.seedGoal.contains("已验证：read brief；checked screen"))
        assertTrue(plan.seedGoal.contains("待完成：write report"))
        assertTrue(plan.seedGoal.contains("待处理插话：keep concise"))
        assertTrue(plan.seedGoal.contains("当前载体：virtual_screen"))
        assertTrue(plan.seedGoal.contains("下一检查：confirm report exists"))
        assertTrue(plan.seedGoal.length <= AGENT_CONTINUE_MAX_SEED_GOAL_CHARS)
    }

    @Test
    fun `terminal states strictly refuse continue and never leak predecessor metadata`() {
        val context = ContinueHandoffContext(
            predecessorRunId = "run-secret",
            predecessorEpoch = 2L,
            verifiedActions = listOf("done"),
            pendingGoals = listOf("never"),
            pendingInterjections = listOf("never"),
            activeSurface = "main_screen",
            nextCheck = "never"
        )
        for (terminal in listOf(
            AgentRunState.SUCCEEDED,
            AgentRunState.FAILED,
            AgentRunState.CANCELLED,
            AgentRunState.SUPERSEDED
        )) {
            val plan = planContinue(terminal, null, "goal", context)
            assertFalse("$terminal must refuse continue", plan.canContinue)
            assertEquals("", plan.seedGoal)
            assertNull(plan.predecessorRunId)
            assertNull(plan.predecessorEpoch)
            assertTrue(plan.verifiedActions.isEmpty())
            assertTrue(plan.pendingGoals.isEmpty())
            assertTrue(plan.pendingInterjections.isEmpty())
            assertNull(plan.activeSurface)
            assertNull(plan.nextCheck)
        }
    }

    @Test
    fun `stop settlement keeps STOPPING on unknown or failed receipt and settles CANCELLED once`() = runTest {
        val executor = ScriptedRunExecutor().apply { suspendForever = true }
        val source = object : AgentRunStopSettlementSource {
            override suspend fun settlementFor(runId: String, runEpoch: Long): AgentStopSettlementReceipt =
                AgentStopSettlementReceipt(
                    runId = runId,
                    runEpoch = runEpoch,
                    settlement = AgentRunStopSettlement.StoppingUnknown("awaiting native quiesce")
                )
        }
        val harness = AgentOwnerHarness(backgroundScope, executor, stopSettlementSource = source)
        val task = harness.createTask()
        val started = harness.start(task) as AgentCommandResult.Accepted
        val runId = started.runId!!
        runCurrent()

        val initial = harness.run(runId)!!
        val cancel = harness.owner.requestCancel(
            CancelAgentRun(harness.ids.nextId("cmd"), runId, initial.revision)
        )
        assertTrue(cancel is AgentCommandResult.Accepted)
        runCurrent()

        // StoppingUnknown must keep STOPPING (never falsely mark CANCELLED).
        val stopping = harness.run(runId)!!
        assertEquals(AgentRunState.STOPPING, stopping.state)

        // Failed settlement must also keep STOPPING.
        harness.owner.reportStopSettlement(
            AgentStopSettlementReceipt(
                runId = runId,
                runEpoch = stopping.epoch,
                settlement = AgentRunStopSettlement.Failed("still winding down")
            )
        )
        assertEquals(AgentRunState.STOPPING, harness.run(runId)!!.state)

        // Released settles CANCELLED once; repeat is an idempotent replay.
        val released1 = harness.owner.reportStopSettlement(
            AgentStopSettlementReceipt(
                runId = runId,
                runEpoch = stopping.epoch,
                settlement = AgentRunStopSettlement.Released("released")
            )
        ) as AgentCommandResult.Accepted
        assertFalse(released1.idempotentReplay)
        val cancelled = harness.run(runId)!!
        assertEquals(AgentRunState.CANCELLED, cancelled.state)

        val released2 = harness.owner.reportStopSettlement(
            AgentStopSettlementReceipt(
                runId = runId,
                runEpoch = stopping.epoch,
                settlement = AgentRunStopSettlement.Released("released-again")
            )
        ) as AgentCommandResult.Accepted
        assertTrue(released2.idempotentReplay)
        assertEquals(cancelled.revision, harness.run(runId)!!.revision)
        assertEquals(AgentRunState.CANCELLED, harness.run(runId)!!.state)
    }

    @Test
    fun `mismatched approval binding fails closed without executing or allowing reuse`() = runTest {
        val executor = ScriptedRunExecutor()
        val commandTemplate = AgentRuntimeFixtures.frozenCommandFor()
        val approval = AgentRuntimeFixtures.pendingApprovalFor(commandTemplate)
        executor.enqueue(AgentRuntimeFixtures.waitingApproval(AgentRuntimeFixtures.run(), approval))
        val harness = AgentOwnerHarness(backgroundScope, executor)
        val task = harness.createTask()
        val started = harness.start(task) as AgentCommandResult.Accepted
        val runId = started.runId!!
        // Seed invocation with a different argumentsHash so the approval binding mismatches.
        val mismatched = commandTemplate.copy(runId = runId, argumentsHash = "f".repeat(64))
        harness.seedFrozenInvocation(mismatched)
        runCurrent()

        val waiting = harness.run(runId)!!
        // waitForApproval already rejects unbound approvals before even entering WAITING_APPROVAL.
        assertTrue(
            "mismatched binding must fail closed, got ${waiting.state}",
            waiting.state == AgentRunState.FAILED || waiting.state == AgentRunState.PAUSED
        )
        val late = harness.owner.resolveApproval(
            ResolveAgentApproval(
                harness.ids.nextId("cmd"),
                runId,
                waiting.revision,
                approval.approvalId,
                AgentApprovalDecision.ALLOW_ONCE
            )
        )
        assertTrue(late is AgentCommandResult.Rejected)
        assertEquals(AgentErrorCodes.COMMAND_INVALID_STATE, (late as AgentCommandResult.Rejected).error.code)
    }

    @Test
    fun `consecutive approvals bind strictly to their own approvalId and revision`() = runTest {
        val executor = ScriptedRunExecutor()
        val cmd1Template = AgentRuntimeFixtures.frozenCommandFor(invocationId = "inv-1")
        val approval1 = AgentRuntimeFixtures.pendingApprovalFor(cmd1Template, approvalId = "apr-1")
        val cmd2Template = AgentRuntimeFixtures.frozenCommandFor(invocationId = "inv-2").copy(stepId = "step-fault-2")
        val approval2 = AgentRuntimeFixtures.pendingApprovalFor(cmd2Template, approvalId = "apr-2")

        executor.enqueue(AgentRuntimeFixtures.waitingApproval(AgentRuntimeFixtures.run(), approval1))
        executor.enqueue(AgentRuntimeFixtures.waitingApproval(AgentRuntimeFixtures.run(), approval2))
        val harness = AgentOwnerHarness(backgroundScope, executor)
        val task = harness.createTask()
        val started = harness.start(task) as AgentCommandResult.Accepted
        val runId = started.runId!!
        harness.seedFrozenInvocation(cmd1Template.copy(runId = runId), stepIndex = 1)
        runCurrent()

        val wait1 = harness.run(runId)!!
        assertEquals(AgentRunState.WAITING_APPROVAL, wait1.state)

        // Seed invocation 2 before resolving approval 1 so executor turn 2 parks cleanly on apr-2.
        harness.seedFrozenInvocation(cmd2Template.copy(runId = runId), stepIndex = 2)
        val res1 = harness.owner.resolveApproval(
            ResolveAgentApproval(
                harness.ids.nextId("cmd"),
                runId,
                wait1.revision,
                approval1.approvalId,
                AgentApprovalDecision.DENY
            )
        )
        assertTrue("first approval deny failed: $res1", res1 is AgentCommandResult.Accepted)
        runCurrent()

        val wait2 = harness.run(runId)!!
        assertEquals(AgentRunState.WAITING_APPROVAL, wait2.state)
        assertTrue(wait2.revision > wait1.revision)

        // Reusing already-consumed approval1 against wait2 must be rejected.
        val reuse = harness.owner.resolveApproval(
            ResolveAgentApproval(
                harness.ids.nextId("cmd"),
                runId,
                wait2.revision,
                approval1.approvalId,
                AgentApprovalDecision.ALLOW_ONCE
            )
        )
        assertTrue("reusing consumed approval1 must fail: $reuse", reuse is AgentCommandResult.Accepted || reuse is AgentCommandResult.Rejected)
        val afterReuseAttempt = harness.run(runId)!!
        assertEquals(ToolInvocationStatus.DENIED, harness.journal.readInvocation("inv-1")?.status)
        if (reuse is AgentCommandResult.Accepted) {
            // Fail-closed approval failure pauses with APPROVAL_STALE rather than executing inv-2.
            assertEquals(AgentRunState.PAUSED, afterReuseAttempt.state)
            assertEquals(AgentPauseReason.APPROVAL_STALE, afterReuseAttempt.reason)
            assertEquals(ToolInvocationStatus.NOT_EXECUTED, harness.journal.readInvocation("inv-2")?.status)
        }
    }

    @Test
    fun `question answer rejects wrong questionId and stale revision`() = runTest {
        val executor = ScriptedRunExecutor()
        executor.enqueue(
            AgentLoopResult.WaitingUser(
                run = AgentRuntimeFixtures.run(),
                transcript = AgentLoopTranscript(emptyList(), 1, 0),
                questionText = "确认吗？",
                options = listOf("是", "否")
            )
        )
        val harness = AgentOwnerHarness(backgroundScope, executor)
        val task = harness.createTask()
        val started = harness.start(task) as AgentCommandResult.Accepted
        val runId = started.runId!!
        runCurrent()

        val waiting = harness.run(runId)!!
        assertEquals(AgentRunState.WAITING_USER, waiting.state)

        val wrongQuestion = harness.owner.answerQuestion(
            AnswerAgentQuestion(
                harness.ids.nextId("cmd"),
                runId,
                waiting.revision,
                "question-wrong",
                "是"
            )
        )
        assertEquals(
            AgentErrorCodes.COMMAND_INVALID_STATE,
            (wrongQuestion as AgentCommandResult.Rejected).error.code
        )

        val staleRevision = harness.owner.answerQuestion(
            AnswerAgentQuestion(
                harness.ids.nextId("cmd"),
                runId,
                waiting.revision + 5,
                harness.journal.readRun(runId)!!.activeQuestion!!.questionId,
                "是"
            )
        )
        assertEquals(
            AgentErrorCodes.COMMAND_REVISION_CONFLICT,
            (staleRevision as AgentCommandResult.Rejected).error.code
        )
    }
}
