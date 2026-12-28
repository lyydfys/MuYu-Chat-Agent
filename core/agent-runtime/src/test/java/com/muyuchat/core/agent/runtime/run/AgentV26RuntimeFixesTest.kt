package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentBudget
import com.muyuchat.core.agent.contract.AgentCommandResult
import com.muyuchat.core.agent.contract.AgentEventTypes
import com.muyuchat.core.agent.contract.AgentPauseReason
import com.muyuchat.core.agent.contract.AgentRunPolicy
import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.core.agent.contract.AgentSpentBudget
import com.muyuchat.core.agent.contract.ContinueAgentTask
import com.muyuchat.core.agent.contract.CreateAgentTask
import com.muyuchat.core.agent.contract.StartAgentRun
import com.muyuchat.core.agent.runtime.journal.InMemoryAgentJournal
import com.muyuchat.core.agent.runtime.testing.AgentRuntimeFixtures
import com.muyuchat.core.agent.runtime.testing.FixedRunSpecProvider
import com.muyuchat.core.agent.runtime.testing.JournalToolAuthorization
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Focused regression tests covering ISS-V26-03, ISS-V26-04, ISS-V26-13, ISS-V26-18, ISS-V26-19. */
@OptIn(ExperimentalCoroutinesApi::class)
class AgentV26RuntimeFixesTest {

    @Test
    fun eventWriterPersistsSpentBudgetAtomically_issV26_03() = runTest {
        val journal = InMemoryAgentJournal()
        val ids = SequentialAgentIdGenerator()
        val clock = ManualAgentMonotonicClock()
        val binding = AgentRuntimeFixtures.binding()
        val bindings = mutableMapOf<String, com.muyuchat.core.agent.contract.AgentModelBinding>()
        val owner = AgentRunOwner(
            journal = journal,
            taskReader = journal,
            ledger = journal,
            questionReader = journal,
            approvalReader = journal,
            toolLedger = journal,
            toolAuthorization = JournalToolAuthorization(journal),
            specProvider = FixedRunSpecProvider(bindingsByTask = bindings),
            executor = AgentRunExecutor { run, _, _, _ ->
                AgentLoopResult.Completed(run, AgentLoopTranscript(emptyList(), 0, 0), "done", emptyList())
            },
            processor = AgentCommandProcessor(backgroundScope),
            clock = clock,
            wallClockMillis = { clock.nowMillis() },
            ids = ids,
            scope = backgroundScope
        )
        owner.createTask(CreateAgentTask("c1", "goal", "goal", binding, AgentRunPolicy(), AgentBudget()))
        val task = journal.allTasks().last()
        bindings[task.taskId] = binding
        val runId = (owner.startRun(StartAgentRun("s1", task.taskId, task.revision)) as AgentCommandResult.Accepted).runId!!
        runCurrent()

        val snap = journal.readRun(runId)!!.run
        val writer = AgentRunEventWriter(journal, clock, ids)
        val charged = snap.spentBudget.copy(
            modelAttempts = 1,
            generatedTokens = 25,
            modelWallTimeMillis = 6152L
        )
        writer.append(snap.copy(spentBudget = charged), AgentEventTypes.MODEL_ATTEMPT_SETTLED, "ok", null)

        val after = journal.readRun(runId)!!.run
        assertEquals(1, after.spentBudget.modelAttempts)
        assertEquals(25, after.spentBudget.generatedTokens)
        assertEquals(6152L, after.spentBudget.modelWallTimeMillis)
    }

    @Test
    fun continueTaskCarriesSpentBudgetAndPausedInterjections_issV26_18_19() = runTest {
        val journal = InMemoryAgentJournal()
        val ids = SequentialAgentIdGenerator()
        val clock = ManualAgentMonotonicClock()
        val persistence = InMemoryAgentInterjectionPersistence()
        val queues = AgentInterjectionQueues(ids)
        val binding = AgentRuntimeFixtures.binding()
        val bindings = mutableMapOf<String, com.muyuchat.core.agent.contract.AgentModelBinding>()
        val gate = CompletableDeferred<Unit>()
        var callIndex = 0
        var seenOnSuccessor: List<String> = emptyList()
        var successorSpentAtStart: AgentSpentBudget? = null
        val owner = AgentRunOwner(
            journal = journal,
            taskReader = journal,
            ledger = journal,
            questionReader = journal,
            approvalReader = journal,
            toolLedger = journal,
            toolAuthorization = JournalToolAuthorization(journal),
            specProvider = FixedRunSpecProvider(bindingsByTask = bindings),
            interjectionQueues = queues,
            interjectionPersistence = persistence,
            executor = AgentRunExecutor { run, _, _, _ ->
                callIndex += 1
                if (callIndex == 1) {
                    val spent = AgentSpentBudget(
                        modelAttempts = 1,
                        generatedTokens = 22,
                        modelWallTimeMillis = 5000L
                    )
                    gate.await()
                    clock.advanceMillis(550L)
                    AgentLoopResult.Paused(
                        run = run.copy(spentBudget = spent),
                        transcript = AgentLoopTranscript(emptyList(), 1, 0),
                        reason = AgentPauseReason.UNKNOWN,
                        error = null
                    )
                } else {
                    successorSpentAtStart = run.spentBudget
                    seenOnSuccessor = queues.drain(run.runId)
                    AgentLoopResult.Completed(run, AgentLoopTranscript(emptyList(), 1, 0), "ok", emptyList())
                }
            },
            processor = AgentCommandProcessor(backgroundScope),
            clock = clock,
            wallClockMillis = { clock.nowMillis() },
            ids = ids,
            scope = backgroundScope
        )
        owner.createTask(CreateAgentTask("c1", "goal", "goal", binding, AgentRunPolicy(), AgentBudget()))
        val task = journal.allTasks().last()
        bindings[task.taskId] = binding
        val run1 = (owner.startRun(StartAgentRun("s1", task.taskId, task.revision)) as AgentCommandResult.Accepted).runId!!
        runCurrent()
        gate.complete(Unit)
        runCurrent()

        val paused = journal.readRun(run1)!!.run
        assertEquals(AgentRunState.PAUSED, paused.state)
        assertEquals(AgentPauseReason.UNKNOWN, paused.reason)
        assertEquals(1, paused.spentBudget.modelAttempts)
        assertTrue(paused.spentBudget.runActiveTimeMillis > 0L)

        // Simulate user adding an instruction while paused (ISS-V26-18).
        persistence.saveChecked(
            PersistedInterjectionRecord(
                commandId = "cmd-paused-1",
                interjectionId = "paused-1",
                version = 1L,
                chatSessionId = "chat-1",
                taskId = task.taskId,
                runId = run1,
                revision = paused.revision,
                text = "keep answer short",
                status = InterjectionStatus.QUEUED,
                createdAtMillis = 700L,
                updatedAtMillis = 700L
            )
        )
        val taskRev = journal.readTask(task.taskId)!!.revision
        val cont = owner.continueTask(ContinueAgentTask("cont-1", task.taskId, taskRev))
        assertTrue(cont is AgentCommandResult.Accepted)
        runCurrent()

        assertEquals(1, successorSpentAtStart?.modelAttempts)
        assertEquals(22, successorSpentAtStart?.generatedTokens)
        assertEquals(listOf("keep answer short"), seenOnSuccessor)
    }
}
