package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentBudget
import com.muyuchat.core.agent.contract.AgentCommandResult
import com.muyuchat.core.agent.contract.AgentModelBinding
import com.muyuchat.core.agent.contract.AgentPauseReason
import com.muyuchat.core.agent.contract.AgentRunPolicy
import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.core.agent.contract.AgentTask
import com.muyuchat.core.agent.contract.CancelAgentRun
import com.muyuchat.core.agent.contract.ContinueAgentTask
import com.muyuchat.core.agent.contract.CreateAgentTask
import com.muyuchat.core.agent.contract.PauseAgentRun
import com.muyuchat.core.agent.contract.StartAgentRun
import com.muyuchat.core.agent.runtime.journal.InMemoryAgentJournal
import com.muyuchat.core.agent.runtime.testing.AgentRuntimeFixtures
import com.muyuchat.core.agent.runtime.testing.FixedRunSpecProvider
import com.muyuchat.core.agent.runtime.testing.JournalToolAuthorization
import com.muyuchat.core.agent.runtime.testing.ScriptedRunExecutor
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 120 seeded deterministic randomized-schedule concurrency iterations (ZERO sleep/delay).
 *
 * Covers: double pause + double continue, pause vs stop, two sessions independent stop,
 * stale attempt stop vs new attempt, interjection/claim vs queue close, and cold-start double
 * recovery idempotency.
 */
class AgentV23RandomizedConcurrencyTest {

    private val clock = ManualAgentMonotonicClock()

    @Test
    fun randomizedScheduleConcurrency120IterationsHoldAllInvariants() = runTest {
        val rng = Random(20261225L)
        val settlement = AgentRunStopSettlementSource { rId, rEpoch ->
            AgentStopSettlementReceipt(rId, rEpoch, AgentRunStopSettlement.Released("rand-stop"))
        }
        repeat(120) { iteration ->
            when (iteration % 6) {
                0 -> {
                    val exec = ScriptedRunExecutor().apply { suspendForever = true }
                    val setup = buildOwner(backgroundScope, exec, stopSettlementSource = settlement)
                    val task = createTask(setup, "t-$iteration")
                    val runId = (setup.owner.startRun(StartAgentRun("s-$iteration", task.taskId, task.revision)) as AgentCommandResult.Accepted).runId!!
                    runCurrent()
                    val rev = setup.journal.readRun(runId)!!.run.revision
                    assertTrue(setup.owner.requestPause(PauseAgentRun("p1-$iteration", runId, rev)) is AgentCommandResult.Accepted)
                    assertTrue(setup.owner.requestPause(PauseAgentRun("p2-$iteration", runId, rev)) is AgentCommandResult.Accepted)
                    runCurrent()
                    assertEquals(AgentRunState.PAUSED, setup.journal.readRun(runId)!!.run.state)
                    val tRev = setup.journal.readTask(task.taskId)!!.revision
                    val c1 = setup.owner.continueTask(ContinueAgentTask("c1-$iteration", task.taskId, tRev)) as AgentCommandResult.Accepted
                    val cReplay = setup.owner.continueTask(ContinueAgentTask("c1-$iteration", task.taskId, tRev)) as AgentCommandResult.Accepted
                    val cRival = setup.owner.continueTask(ContinueAgentTask("c2-$iteration", task.taskId, tRev))
                    assertEquals(c1.runId, cReplay.runId)
                    assertTrue(cRival is AgentCommandResult.Rejected)
                }
                1 -> {
                    val exec = ScriptedRunExecutor().apply { suspendForever = true }
                    val setup = buildOwner(backgroundScope, exec, stopSettlementSource = settlement)
                    val task = createTask(setup, "ps-$iteration")
                    val runId = (setup.owner.startRun(StartAgentRun("ps-s-$iteration", task.taskId, task.revision)) as AgentCommandResult.Accepted).runId!!
                    runCurrent()
                    val rev = setup.journal.readRun(runId)!!.run.revision
                    if (rng.nextBoolean()) {
                        setup.owner.requestPause(PauseAgentRun("ps-p-$iteration", runId, rev))
                        runCurrent()
                        setup.owner.requestCancel(CancelAgentRun("ps-c-$iteration", runId, setup.journal.readRun(runId)!!.run.revision))
                    } else {
                        setup.owner.requestCancel(CancelAgentRun("ps-c-$iteration", runId, rev))
                        runCurrent()
                        setup.owner.requestPause(PauseAgentRun("ps-p-$iteration", runId, rev))
                    }
                    runCurrent()
                    assertEquals(AgentRunState.CANCELLED, setup.journal.readRun(runId)!!.run.state)
                }
                2 -> {
                    val releaseB = CompletableDeferred<Unit>()
                    var taskAId = ""
                    val exec = AgentRunExecutor { run, _, _, _ ->
                        if (run.taskId == taskAId) {
                            CompletableDeferred<Unit>().await()
                            AgentLoopResult.Cancelled(run, AgentLoopTranscript(emptyList(), 0, 0))
                        } else {
                            releaseB.await()
                            AgentLoopResult.Completed(run, AgentLoopTranscript(emptyList(), 1, 0), "b-ok", emptyList())
                        }
                    }
                    val setup = buildOwner(backgroundScope, exec, maxConcurrentRuns = 2, stopSettlementSource = settlement)
                    val tA = createTask(setup, "a-$iteration", AgentRuntimeFixtures.binding().copy(assetFingerprint = "sha256:a-$iteration"))
                    val tB = createTask(setup, "b-$iteration", AgentRuntimeFixtures.binding().copy(assetFingerprint = "sha256:b-$iteration"))
                    taskAId = tA.taskId
                    val rA = (setup.owner.startRun(StartAgentRun("sa-$iteration", tA.taskId, tA.revision)) as AgentCommandResult.Accepted).runId!!
                    val rB = (setup.owner.startRun(StartAgentRun("sb-$iteration", tB.taskId, tB.revision)) as AgentCommandResult.Accepted).runId!!
                    runCurrent()
                    if (rng.nextBoolean()) {
                        setup.owner.requestCancel(CancelAgentRun("ca-$iteration", rA, setup.journal.readRun(rA)!!.run.revision))
                        runCurrent()
                        assertEquals(AgentRunState.RUNNING, setup.journal.readRun(rB)!!.run.state)
                        releaseB.complete(Unit)
                    } else {
                        releaseB.complete(Unit)
                        runCurrent()
                        setup.owner.requestCancel(CancelAgentRun("ca-$iteration", rA, setup.journal.readRun(rA)!!.run.revision))
                    }
                    runCurrent()
                    assertEquals(AgentRunState.CANCELLED, setup.journal.readRun(rA)!!.run.state)
                    assertEquals(AgentRunState.SUCCEEDED, setup.journal.readRun(rB)!!.run.state)
                }
                3 -> {
                    val exec = ScriptedRunExecutor()
                    exec.enqueue(AgentRuntimeFixtures.paused(AgentRuntimeFixtures.run(), AgentPauseReason.USER_REQUESTED))
                    val setup = buildOwner(backgroundScope, exec, stopSettlementSource = settlement)
                    val task = createTask(setup, "sa-$iteration")
                    val oldId = (setup.owner.startRun(StartAgentRun("os-$iteration", task.taskId, task.revision)) as AgentCommandResult.Accepted).runId!!
                    runCurrent()
                    val oldRev = setup.journal.readRun(oldId)!!.run.revision
                    exec.suspendForever = true
                    val newId = (setup.owner.continueTask(ContinueAgentTask("nc-$iteration", task.taskId, setup.journal.readTask(task.taskId)!!.revision)) as AgentCommandResult.Accepted).runId!!
                    runCurrent()
                    setup.owner.requestCancel(CancelAgentRun("old-stop-$iteration", oldId, oldRev))
                    runCurrent()
                    assertEquals(AgentRunState.RUNNING, setup.journal.readRun(newId)!!.run.state)
                }
                4 -> {
                    val queues = AgentInterjectionQueues(wallClockMillis = { 1L })
                    val runId = "run-ij-$iteration"
                    val closeAt = rng.nextInt(0, 4)
                    val claimAt = rng.nextInt(0, 4)
                    var accepted = 0
                    var rejectedTerminal = 0
                    var rejectedEntries = 0
                    for (step in 0 until 4) {
                        if (step == claimAt) queues.claimAtBarrier(runId, "req-$iteration-$step", step.toLong())
                        if (step == closeAt) rejectedEntries += queues.closeAndClear(runId).rejectedEntries.size
                        when (val res = queues.offerEntryWithMetadata(runId, "cmd-$iteration-$step", "m$step", step.toLong())) {
                            is AgentInterjectionEnqueue.Accepted -> accepted += 1
                            is AgentInterjectionEnqueue.Rejected ->
                                if (res.reason == AgentInterjectionRejectionReason.RUN_TERMINAL) rejectedTerminal += 1
                            null -> Unit
                        }
                    }
                    if (!queues.isClosed(runId)) rejectedEntries += queues.closeAndClear(runId).rejectedEntries.size
                    assertEquals(accepted, rejectedEntries)
                    assertEquals(4, accepted + rejectedTerminal)
                }
                else -> {
                    val store = InMemoryAgentInterjectionPersistence()
                    val queues = AgentInterjectionQueues(persistence = store, wallClockMillis = { 10L })
                    val rId = "run-rec-$iteration"
                    val count = rng.nextInt(1, 5)
                    val recs = (0 until count).map { i ->
                        PersistedInterjectionRecord(
                            "rc-$iteration-$i", "ij-$iteration-$i", 1L, runId = rId, text = "t$i",
                            status = if (i % 2 == 0) InterjectionStatus.CLAIMED else InterjectionStatus.QUEUED,
                            createdAtMillis = i.toLong(), updatedAtMillis = i.toLong()
                        ).also { store.saveChecked(it) }
                    }
                    assertEquals(count, queues.restoreRecoveredToQueue(rId, recs))
                    assertEquals(0, queues.restoreRecoveredToQueue(rId, recs))
                    assertEquals(count, queues.pendingCount(rId))
                }
            }
        }
    }

    private data class OwnerSetup(
        val owner: AgentRunOwner,
        val journal: InMemoryAgentJournal,
        val ids: SequentialAgentIdGenerator,
        val bindingsByTask: MutableMap<String, AgentModelBinding>
    )

    private fun buildOwner(
        scope: CoroutineScope,
        executor: AgentRunExecutor,
        maxConcurrentRuns: Int = DEFAULT_MAX_CONCURRENT_RUNS,
        stopSettlementSource: AgentRunStopSettlementSource? = null
    ): OwnerSetup {
        val journal = InMemoryAgentJournal()
        val localIds = SequentialAgentIdGenerator("own23r")
        val bindings = mutableMapOf<String, AgentModelBinding>()
        val owner = AgentRunOwner(
            journal = journal, ledger = journal, taskReader = journal,
            questionReader = journal, approvalReader = journal, toolLedger = journal,
            toolAuthorization = JournalToolAuthorization(journal),
            specProvider = FixedRunSpecProvider(bindingsByTask = bindings),
            executor = executor, processor = AgentCommandProcessor(scope),
            clock = clock, wallClockMillis = { clock.nowMillis() }, ids = localIds,
            scope = scope, stopSettlementSource = stopSettlementSource,
            maxConcurrentRuns = maxConcurrentRuns
        )
        return OwnerSetup(owner, journal, localIds, bindings)
    }

    private suspend fun createTask(
        setup: OwnerSetup,
        goal: String,
        binding: AgentModelBinding = AgentRuntimeFixtures.binding()
    ): AgentTask {
        val res = setup.owner.createTask(
            CreateAgentTask(setup.ids.nextId("cmd"), goal, goal, binding, AgentRunPolicy(), AgentBudget())
        )
        assertTrue(res is AgentCommandResult.Accepted)
        val task = setup.journal.allTasks().last()
        setup.bindingsByTask[task.taskId] = binding
        return task
    }
}
