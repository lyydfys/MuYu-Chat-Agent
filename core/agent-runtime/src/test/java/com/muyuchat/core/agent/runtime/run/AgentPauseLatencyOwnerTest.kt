package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentCommandResult
import com.muyuchat.core.agent.contract.AgentModelProgressSink
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.core.agent.contract.AgentTask
import com.muyuchat.core.agent.contract.PauseAgentRun
import com.muyuchat.core.agent.runtime.testing.AgentOwnerHarness
import com.muyuchat.core.agent.runtime.testing.AgentRuntimeFixtures
import com.muyuchat.core.agent.runtime.testing.ScriptedRunExecutor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies owner-side pause timing (`T0/T1/T2/T7/T8`), origin labels (awaiting approval vs
 * running vs non-cancellable native step), and late-join recovery out of PAUSING.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AgentPauseLatencyOwnerTest {

    private val timingLines = mutableListOf<String>()

    @After
    fun tearDown() {
        AgentPauseTimingLog.clearSink()
        timingLines.clear()
    }

    @Test
    fun awaitingApprovalPauseSettlesImmediatelyWithTimingAndDistinctOrigin() = runTest {
        AgentPauseTimingLog.installSink { timingLines += it }
        val executor = ScriptedRunExecutor()
        val commandTemplate = AgentRuntimeFixtures.frozenCommandFor(invocationId = "inv-pause-1")
        val approval = AgentRuntimeFixtures.pendingApprovalFor(commandTemplate, approvalId = "apr-pause-1")
        executor.enqueue(AgentRuntimeFixtures.waitingApproval(AgentRuntimeFixtures.run(), approval))

        val harness = AgentOwnerHarness(scope = backgroundScope, executor = executor)
        val task = harness.createTask()
        val started = harness.start(task) as AgentCommandResult.Accepted
        val runId = started.runId!!
        harness.seedFrozenInvocation(commandTemplate.copy(runId = runId), stepIndex = 1)
        runCurrent()

        val waiting = harness.run(runId)!!
        assertEquals(AgentRunState.WAITING_APPROVAL, waiting.state)

        val accepted = harness.owner.requestPause(
            PauseAgentRun(harness.ids.nextId("cmd"), runId, waiting.revision)
        )
        assertTrue(accepted is AgentCommandResult.Accepted)
        runCurrent()

        assertEquals(AgentRunState.PAUSED, harness.run(runId)!!.state)
        assertTrue(timingLines.any { it.contains("phase=T0") && it.contains("origin=awaiting_approval") })
        assertTrue(timingLines.any { it.contains("phase=T1") && it.contains("state=PAUSING") })
        assertTrue(timingLines.any { it.contains("phase=T2") && it.contains("hasJob=false") })
        assertTrue(timingLines.any { it.contains("phase=T7") && it.contains("joined=true") && it.contains("mode=no_job") })
        assertTrue(timingLines.any { it.contains("phase=T8") && it.contains("state=PAUSED") })
    }

    @Test
    fun awaitingUserPauseEmitsAwaitingUserOriginAndSettlesImmediately() = runTest {
        AgentPauseTimingLog.installSink { timingLines += it }
        val executor = ScriptedRunExecutor()
        executor.enqueue(
            AgentLoopResult.WaitingUser(
                run = AgentRuntimeFixtures.run(),
                transcript = AgentLoopTranscript(emptyList(), 1, 0),
                questionText = "继续吗？",
                options = listOf("继续", "暂停")
            )
        )
        val harness = AgentOwnerHarness(scope = backgroundScope, executor = executor)
        val task = harness.createTask()
        val started = harness.start(task) as AgentCommandResult.Accepted
        val runId = started.runId!!
        runCurrent()

        val waiting = harness.run(runId)!!
        assertEquals(AgentRunState.WAITING_USER, waiting.state)

        val accepted = harness.owner.requestPause(
            PauseAgentRun(harness.ids.nextId("cmd"), runId, waiting.revision)
        )
        assertTrue(accepted is AgentCommandResult.Accepted)
        runCurrent()

        assertEquals(AgentRunState.PAUSED, harness.run(runId)!!.state)
        assertTrue(timingLines.any { it.contains("phase=T0") && it.contains("origin=awaiting_user") })
        assertTrue(timingLines.any { it.contains("phase=T8") && it.contains("state=PAUSED") })
    }

    @Test
    fun nonCancellableStepStaysPausingAfterJoinTimeoutAndSettlesOnLateExit() = runTest {
        AgentPauseTimingLog.installSink { timingLines += it }
        val executor = NonCancellableStepExecutor()
        val harness = AgentOwnerHarness(
            scope = backgroundScope,
            executor = executor,
            stopJoinTimeoutMillis = 100L
        )
        val task = harness.createTask()
        val started = harness.start(task) as AgentCommandResult.Accepted
        val runId = started.runId!!
        runCurrent()
        val running = harness.run(runId)!!
        assertEquals(AgentRunState.RUNNING, running.state)

        val pause = harness.owner.requestPause(
            PauseAgentRun(harness.ids.nextId("cmd"), runId, running.revision)
        )
        assertTrue(pause is AgentCommandResult.Accepted)
        advanceTimeBy(110L)
        runCurrent()

        // Must NEVER settle PAUSED while the job is still alive.
        assertEquals(AgentRunState.PAUSING, harness.run(runId)!!.state)
        assertTrue(
            "expected non_cancellable_native_step T7 timeout, got: $timingLines",
            timingLines.any { it.contains("phase=T7") && it.contains("joined=false") && it.contains("non_cancellable_native_step") }
        )

        // When the native step finally returns inside the late window, PAUSED settles cleanly.
        executor.release.complete(Unit)
        runCurrent()

        assertEquals(AgentRunState.PAUSED, harness.run(runId)!!.state)
        assertTrue(timingLines.any { it.contains("phase=T7") && it.contains("joined=true") && it.contains("late=true") })
        assertTrue(timingLines.any { it.contains("phase=T8") && it.contains("state=PAUSED") })
    }

    private class NonCancellableStepExecutor : ScriptedRunExecutor() {
        val release = CompletableDeferred<Unit>()
        override suspend fun execute(
            run: AgentRun,
            task: AgentTask,
            resume: AgentLoopResume?,
            progress: AgentModelProgressSink
        ): AgentLoopResult {
            withContext(NonCancellable) { release.await() }
            return AgentRuntimeFixtures.completed(run)
        }
    }
}
