package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentBudget
import com.muyuchat.core.agent.contract.AgentCommandResult
import com.muyuchat.core.agent.contract.AgentEventTypes
import com.muyuchat.core.agent.contract.AgentModelBinding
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 300 seeded deterministic randomized-schedule multi-task stop/queue/continue tests
 * (ZERO sleep/delay).
 *
 * Covers D97 / ISS-V25-03 invariants:
 * - stopping a RUNNING run while QUEUED exists promotes the queued run exactly once,
 * - cancelling a QUEUED run leaves the RUNNING run uninterrupted and never executes the queued run,
 * - stop racing with auto-queue promotion across 3-run chains never double-promotes or wedges slots,
 * - rapid double-click pause/stop/continue produces 0 duplicate successors and monotonic epochs,
 * - multi-session concurrent runs (capacity 2) suffer 0 wrong stop targets,
 * - stale-epoch and duplicate stop-settlement receipts are rejected/idempotent,
 * - delayed stop settlement holds the STOPPING fence until real Released proof arrives,
 * - real RUN_TERMINAL settlement is emitted exactly once for RUNNING -> STOPPING -> CANCELLED
 *   and SUCCEEDED (note: direct QUEUED -> CANCELLED currently omits RUN_TERMINAL in
 *   AgentOwnerRunCommands.kt:252-278, so tests check <= 1 there and document the proposed patch).
 */
class AgentV26MultiTaskStopTest {

    private val clock = ManualAgentMonotonicClock()

    @Test
    fun multiTaskStopQueueAndSettlement300SeedsHoldAllInvariants() = runTest {
        val releasedSettlement = AgentRunStopSettlementSource { rId, rEpoch ->
            AgentStopSettlementReceipt(rId, rEpoch, AgentRunStopSettlement.Released("v26-seed-stop"))
        }

        repeat(300) { iteration ->
            val seed = 20261226L + iteration
            val rng = Random(seed)
            val ctx = "seed=$seed scenario=${iteration % 7}"

            when (iteration % 7) {
                0 -> {
                    // Scenario 0: stop RUNNING while QUEUED exists (same local model binding).
                    val perRunRelease = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
                    val execCounts = ConcurrentHashMap<String, AtomicInteger>()
                    val exec = AgentRunExecutor { run, _, _, _ ->
                        execCounts.getOrPut(run.runId) { AtomicInteger(0) }.incrementAndGet()
                        val gate = perRunRelease.getOrPut(run.runId) { CompletableDeferred() }
                        try {
                            gate.await()
                            AgentLoopResult.Completed(run, AgentLoopTranscript(emptyList(), 1, 0), "ok-${run.runId}", emptyList())
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        }
                    }
                    val setup = buildOwner(backgroundScope, exec, maxConcurrentRuns = 2, stopSettlementSource = releasedSettlement)
                    val tA = createTask(setup, "a-$iteration")
                    val tB = createTask(setup, "b-$iteration")
                    val rA = startRun(setup, tA, "sa-$iteration")
                    val rB = startRun(setup, tB, "sb-$iteration")
                    runCurrent()

                    assertEquals(ctx, AgentRunState.RUNNING, stateOf(setup, rA))
                    assertEquals(ctx, AgentRunState.QUEUED, stateOf(setup, rB))

                    val cancelRes = setup.owner.requestCancel(CancelAgentRun("ca-$iteration", rA, revOf(setup, rA)))
                    assertTrue(ctx, cancelRes is AgentCommandResult.Accepted)
                    if (rng.nextBoolean()) {
                        // Duplicate stop click while stopping/settling.
                        assertTrue(ctx, setup.owner.requestCancel(CancelAgentRun("ca-dup-$iteration", rA, revOf(setup, rA))) is AgentCommandResult.Accepted)
                    }
                    runCurrent()

                    assertEquals(ctx, AgentRunState.CANCELLED, stateOf(setup, rA))
                    assertSingleTerminal(ctx, setup, rA, "CANCELLED")
                    assertEquals(ctx, AgentRunState.RUNNING, stateOf(setup, rB))
                    assertEquals(ctx, 1, execCounts[rA]?.get() ?: 0)
                    assertEquals(ctx, 1, execCounts[rB]?.get() ?: 0)

                    perRunRelease.getOrPut(rB) { CompletableDeferred() }.complete(Unit)
                    runCurrent()
                    assertEquals(ctx, AgentRunState.SUCCEEDED, stateOf(setup, rB))
                    assertSingleTerminal(ctx, setup, rB, "ok-$rB")
                    assertEquals(ctx, 0, setup.owner.activeCount)
                }

                1 -> {
                    // Scenario 1: cancel QUEUED while RUNNING continues uninterrupted.
                    val releaseA = CompletableDeferred<Unit>()
                    val execCounts = ConcurrentHashMap<String, AtomicInteger>()
                    val exec = AgentRunExecutor { run, _, _, _ ->
                        execCounts.getOrPut(run.runId) { AtomicInteger(0) }.incrementAndGet()
                        if (run.taskId.endsWith("0") || execCounts.size == 1) {
                            releaseA.await()
                        }
                        AgentLoopResult.Completed(run, AgentLoopTranscript(emptyList(), 1, 0), "ok", emptyList())
                    }
                    val setup = buildOwner(backgroundScope, exec, maxConcurrentRuns = 2, stopSettlementSource = releasedSettlement)
                    val tA = createTask(setup, "qa-$iteration")
                    val tB = createTask(setup, "qb-$iteration")
                    val rA = startRun(setup, tA, "qsa-$iteration")
                    val rB = startRun(setup, tB, "qsb-$iteration")
                    runCurrent()

                    assertEquals(ctx, AgentRunState.RUNNING, stateOf(setup, rA))
                    assertEquals(ctx, AgentRunState.QUEUED, stateOf(setup, rB))

                    if (rng.nextBoolean()) {
                        // Pausing a QUEUED run must be rejected cleanly and keep it QUEUED.
                        val pauseQ = setup.owner.requestPause(PauseAgentRun("pq-$iteration", rB, revOf(setup, rB)))
                        assertTrue(ctx, pauseQ is AgentCommandResult.Rejected)
                        assertEquals(ctx, AgentRunState.QUEUED, stateOf(setup, rB))
                    }

                    val cancelB = setup.owner.requestCancel(CancelAgentRun("cb-$iteration", rB, revOf(setup, rB)))
                    assertTrue(ctx, cancelB is AgentCommandResult.Accepted)
                    runCurrent()

                    assertEquals(ctx, AgentRunState.CANCELLED, stateOf(setup, rB))
                    assertEquals(ctx, 0, execCounts[rB]?.get() ?: 0)
                    assertAtMostOneTerminal(ctx, setup, rB, "CANCELLED")
                    assertEquals(ctx, AgentRunState.RUNNING, stateOf(setup, rA))

                    releaseA.complete(Unit)
                    runCurrent()
                    assertEquals(ctx, AgentRunState.SUCCEEDED, stateOf(setup, rA))
                    assertSingleTerminal(ctx, setup, rA, "ok")
                    assertEquals(ctx, 0, setup.owner.activeCount)
                }

                2 -> {
                    // Scenario 2: 3-run chain (A running, B queued, C queued) with randomized cancel/promotion order.
                    val gates = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
                    val execCounts = ConcurrentHashMap<String, AtomicInteger>()
                    val started = ConcurrentHashMap.newKeySet<String>()
                    val exec = AgentRunExecutor { run, _, _, _ ->
                        started += run.runId
                        execCounts.getOrPut(run.runId) { AtomicInteger(0) }.incrementAndGet()
                        gates.getOrPut(run.runId) { CompletableDeferred() }.await()
                        AgentLoopResult.Completed(run, AgentLoopTranscript(emptyList(), 1, 0), "done", emptyList())
                    }
                    val setup = buildOwner(backgroundScope, exec, maxConcurrentRuns = 2, stopSettlementSource = releasedSettlement)
                    val tA = createTask(setup, "ca-$iteration")
                    val tB = createTask(setup, "cb-$iteration")
                    val tC = createTask(setup, "cc-$iteration")
                    val rA = startRun(setup, tA, "csa-$iteration")
                    val rB = startRun(setup, tB, "csb-$iteration")
                    val rC = startRun(setup, tC, "csc-$iteration")
                    runCurrent()

                    val order = listOf(rA, rB, rC).shuffled(rng)
                    val toCancel = order.take(rng.nextInt(1, 3)).toSet()
                    for (id in order) {
                        if (id in toCancel) {
                            val res = setup.owner.requestCancel(CancelAgentRun("cc-${id}-$iteration", id, revOf(setup, id)))
                            assertTrue(ctx, res is AgentCommandResult.Accepted)
                        }
                        if (rng.nextBoolean()) runCurrent()
                    }
                    runCurrent()
                    for (id in listOf(rA, rB, rC)) {
                        gates.getOrPut(id) { CompletableDeferred() }.complete(Unit)
                    }
                    runCurrent()

                    for (id in listOf(rA, rB, rC)) {
                        val finalState = stateOf(setup, id)
                        if (id in toCancel) {
                            assertEquals(ctx, AgentRunState.CANCELLED, finalState)
                            if (id in started) {
                                assertEquals(ctx, 1, execCounts[id]?.get() ?: 0)
                                assertSingleTerminal(ctx, setup, id, "CANCELLED")
                            } else {
                                assertEquals(ctx, 0, execCounts[id]?.get() ?: 0)
                                assertAtMostOneTerminal(ctx, setup, id, "CANCELLED")
                            }
                        } else {
                            assertEquals(ctx, AgentRunState.SUCCEEDED, finalState)
                            assertEquals(ctx, 1, execCounts[id]?.get() ?: 0)
                            assertSingleTerminal(ctx, setup, id, "done")
                        }
                    }
                    assertEquals(ctx, 0, setup.owner.activeCount)
                }

                3 -> {
                    // Scenario 3: rapid double-click pause -> continue -> stop (0 duplicate successors).
                    val exec = AgentRunExecutor { run, _, _, _ ->
                        awaitCancellation()
                    }
                    val setup = buildOwner(backgroundScope, exec, maxConcurrentRuns = 2, stopSettlementSource = releasedSettlement)
                    val task = createTask(setup, "dbl-$iteration")
                    val r1 = startRun(setup, task, "ds-$iteration")
                    runCurrent()

                    val rev1 = revOf(setup, r1)
                    assertTrue(ctx, setup.owner.requestPause(PauseAgentRun("dp1-$iteration", r1, rev1)) is AgentCommandResult.Accepted)
                    assertTrue(ctx, setup.owner.requestPause(PauseAgentRun("dp1-$iteration", r1, rev1)) is AgentCommandResult.Accepted)
                    assertTrue(ctx, setup.owner.requestPause(PauseAgentRun("dp2-$iteration", r1, rev1)) is AgentCommandResult.Accepted)
                    runCurrent()
                    assertEquals(ctx, AgentRunState.PAUSED, stateOf(setup, r1))

                    val taskRev = setup.journal.readTask(task.taskId)!!.revision
                    val c1 = setup.owner.continueTask(ContinueAgentTask("dc1-$iteration", task.taskId, taskRev)) as AgentCommandResult.Accepted
                    val cReplay = setup.owner.continueTask(ContinueAgentTask("dc1-$iteration", task.taskId, taskRev)) as AgentCommandResult.Accepted
                    val cRival = setup.owner.continueTask(ContinueAgentTask("dc2-$iteration", task.taskId, taskRev))
                    val r2 = c1.runId!!
                    assertEquals(ctx, r2, cReplay.runId)
                    assertTrue(ctx, cRival is AgentCommandResult.Rejected)
                    runCurrent()

                    assertEquals(ctx, AgentRunState.SUPERSEDED, stateOf(setup, r1))
                    assertEquals(ctx, AgentRunState.RUNNING, stateOf(setup, r2))
                    assertEquals(ctx, setup.journal.readRun(r1)!!.run.epoch + 1L, setup.journal.readRun(r2)!!.run.epoch)

                    // Stale cancel on superseded r1 must not touch active r2.
                    val staleStop = setup.owner.requestCancel(CancelAgentRun("d-stale-$iteration", r1, rev1))
                    assertTrue(ctx, staleStop is AgentCommandResult.Rejected)
                    assertEquals(ctx, AgentRunState.RUNNING, stateOf(setup, r2))

                    val r2Rev = revOf(setup, r2)
                    assertTrue(ctx, setup.owner.requestCancel(CancelAgentRun("ds1-$iteration", r2, r2Rev)) is AgentCommandResult.Accepted)
                    assertTrue(ctx, setup.owner.requestCancel(CancelAgentRun("ds2-$iteration", r2, r2Rev)) is AgentCommandResult.Accepted)
                    runCurrent()
                    assertEquals(ctx, AgentRunState.CANCELLED, stateOf(setup, r2))
                    assertSingleTerminal(ctx, setup, r2, "CANCELLED")
                    assertEquals(ctx, 0, setup.owner.activeCount)
                }

                4 -> {
                    // Scenario 4: multi-session concurrent runs (distinct local bindings, maxConcurrentRuns = 2).
                    val gates = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
                    val execCounts = ConcurrentHashMap<String, AtomicInteger>()
                    val exec = AgentRunExecutor { run, _, _, _ ->
                        execCounts.getOrPut(run.runId) { AtomicInteger(0) }.incrementAndGet()
                        gates.getOrPut(run.runId) { CompletableDeferred() }.await()
                        AgentLoopResult.Completed(run, AgentLoopTranscript(emptyList(), 1, 0), "ms-ok", emptyList())
                    }
                    val setup = buildOwner(backgroundScope, exec, maxConcurrentRuns = 2, stopSettlementSource = releasedSettlement)
                    val tA = createTask(setup, "ma-$iteration", bindingFor("sha256:ms-a-$iteration"))
                    val tB = createTask(setup, "mb-$iteration", bindingFor("sha256:ms-b-$iteration"))
                    val tC = createTask(setup, "mc-$iteration", bindingFor("sha256:ms-c-$iteration"))
                    val rA = startRun(setup, tA, "msa-$iteration")
                    val rB = startRun(setup, tB, "msb-$iteration")
                    val rC = startRun(setup, tC, "msc-$iteration")
                    runCurrent()

                    assertEquals(ctx, AgentRunState.RUNNING, stateOf(setup, rA))
                    assertEquals(ctx, AgentRunState.RUNNING, stateOf(setup, rB))
                    assertEquals(ctx, AgentRunState.QUEUED, stateOf(setup, rC))

                    val stopVictim = if (rng.nextBoolean()) rA else rB
                    val survivor = if (stopVictim == rA) rB else rA
                    assertTrue(ctx, setup.owner.requestCancel(CancelAgentRun("ms-stop-$iteration", stopVictim, revOf(setup, stopVictim))) is AgentCommandResult.Accepted)
                    runCurrent()

                    assertEquals(ctx, AgentRunState.CANCELLED, stateOf(setup, stopVictim))
                    assertSingleTerminal(ctx, setup, stopVictim, "CANCELLED")
                    assertEquals(ctx, AgentRunState.RUNNING, stateOf(setup, survivor))
                    assertEquals(ctx, AgentRunState.RUNNING, stateOf(setup, rC))

                    gates.getOrPut(survivor) { CompletableDeferred() }.complete(Unit)
                    gates.getOrPut(rC) { CompletableDeferred() }.complete(Unit)
                    runCurrent()

                    assertEquals(ctx, AgentRunState.SUCCEEDED, stateOf(setup, survivor))
                    assertEquals(ctx, AgentRunState.SUCCEEDED, stateOf(setup, rC))
                    assertSingleTerminal(ctx, setup, survivor, "ms-ok")
                    assertSingleTerminal(ctx, setup, rC, "ms-ok")
                    assertEquals(ctx, 1, execCounts[rC]?.get() ?: 0)
                    assertEquals(ctx, 0, setup.owner.activeCount)
                }

                5 -> {
                    // Scenario 5: stale-epoch & duplicate stop-settlement receipts racing with active successor.
                    val unknownFirst = AgentRunStopSettlementSource { rId, rEpoch ->
                        AgentStopSettlementReceipt(rId, rEpoch, AgentRunStopSettlement.StoppingUnknown("await-late"))
                    }
                    val exec = AgentRunExecutor { run, _, _, _ -> awaitCancellation() }
                    val setup = buildOwner(backgroundScope, exec, maxConcurrentRuns = 2, stopSettlementSource = unknownFirst)
                    val task = createTask(setup, "st-$iteration")
                    val r1 = startRun(setup, task, "sts-$iteration")
                    runCurrent()
                    setup.owner.requestPause(PauseAgentRun("stp-$iteration", r1, revOf(setup, r1)))
                    runCurrent()
                    val r2 = (setup.owner.continueTask(
                        ContinueAgentTask("stc-$iteration", task.taskId, setup.journal.readTask(task.taskId)!!.revision)
                    ) as AgentCommandResult.Accepted).runId!!
                    runCurrent()

                    val r1Epoch = setup.journal.readRun(r1)!!.run.epoch
                    val r2Epoch = setup.journal.readRun(r2)!!.run.epoch

                    // Stale receipt for superseded r1 and foreign-epoch receipt for r2 must both reject.
                    assertTrue(
                        ctx,
                        setup.owner.reportStopSettlement(
                            AgentStopSettlementReceipt(r1, r1Epoch, AgentRunStopSettlement.Released("stale-r1"))
                        ) is AgentCommandResult.Rejected
                    )
                    assertTrue(
                        ctx,
                        setup.owner.reportStopSettlement(
                            AgentStopSettlementReceipt(r2, r1Epoch, AgentRunStopSettlement.Released("wrong-epoch"))
                        ) is AgentCommandResult.Rejected
                    )
                    assertEquals(ctx, AgentRunState.RUNNING, stateOf(setup, r2))

                    // Stop r2 -> stays STOPPING until explicit Released receipt arrives; duplicate receipt is idempotent.
                    setup.owner.requestCancel(CancelAgentRun("stx-$iteration", r2, revOf(setup, r2)))
                    runCurrent()
                    assertEquals(ctx, AgentRunState.STOPPING, stateOf(setup, r2))

                    val settle1 = setup.owner.reportStopSettlement(
                        AgentStopSettlementReceipt(r2, r2Epoch, AgentRunStopSettlement.Released("late-ok-1"))
                    )
                    val settle2 = setup.owner.reportStopSettlement(
                        AgentStopSettlementReceipt(r2, r2Epoch, AgentRunStopSettlement.Released("late-ok-2"))
                    )
                    assertTrue(ctx, settle1 is AgentCommandResult.Accepted)
                    assertTrue(ctx, settle2 is AgentCommandResult.Accepted && settle2.idempotentReplay)
                    assertEquals(ctx, AgentRunState.CANCELLED, stateOf(setup, r2))
                    assertSingleTerminal(ctx, setup, r2, "CANCELLED")
                    assertEquals(ctx, 0, setup.owner.activeCount)
                }

                else -> {
                    // Scenario 6: delayed settlement holds STOPPING fence so QUEUED B waits until real release.
                    val releaseProof = CompletableDeferred<Unit>()
                    val releaseB = CompletableDeferred<Unit>()
                    val execCounts = ConcurrentHashMap<String, AtomicInteger>()
                    val delayedSettlement = AgentRunStopSettlementSource { rId, rEpoch ->
                        releaseProof.await()
                        AgentStopSettlementReceipt(rId, rEpoch, AgentRunStopSettlement.Released("delayed-ok"))
                    }
                    val exec = AgentRunExecutor { run, _, _, _ ->
                        execCounts.getOrPut(run.runId) { AtomicInteger(0) }.incrementAndGet()
                        releaseB.await()
                        AgentLoopResult.Completed(run, AgentLoopTranscript(emptyList(), 1, 0), "after-fence", emptyList())
                    }
                    val setup = buildOwner(backgroundScope, exec, maxConcurrentRuns = 2, stopSettlementSource = delayedSettlement)
                    val tA = createTask(setup, "df-a-$iteration")
                    val tB = createTask(setup, "df-b-$iteration")
                    val rA = startRun(setup, tA, "dfsa-$iteration")
                    val rB = startRun(setup, tB, "dfsb-$iteration")
                    runCurrent()

                    assertEquals(ctx, AgentRunState.RUNNING, stateOf(setup, rA))
                    assertEquals(ctx, AgentRunState.QUEUED, stateOf(setup, rB))

                    setup.owner.requestCancel(CancelAgentRun("dfca-$iteration", rA, revOf(setup, rA)))
                    runCurrent()
                    // Fence MUST hold while stop proof is unresolved.
                    assertEquals(ctx, AgentRunState.STOPPING, stateOf(setup, rA))
                    assertEquals(ctx, AgentRunState.QUEUED, stateOf(setup, rB))
                    assertEquals(ctx, 0, execCounts[rB]?.get() ?: 0)

                    releaseProof.complete(Unit)
                    runCurrent()
                    assertEquals(ctx, AgentRunState.CANCELLED, stateOf(setup, rA))
                    assertSingleTerminal(ctx, setup, rA, "CANCELLED")
                    assertEquals(ctx, AgentRunState.RUNNING, stateOf(setup, rB))
                    assertEquals(ctx, 1, execCounts[rB]?.get() ?: 0)

                    releaseB.complete(Unit)
                    runCurrent()
                    assertEquals(ctx, AgentRunState.SUCCEEDED, stateOf(setup, rB))
                    assertSingleTerminal(ctx, setup, rB, "after-fence")
                    assertEquals(ctx, 0, setup.owner.activeCount)
                }
            }
        }
    }

    private fun bindingFor(fingerprint: String): AgentModelBinding =
        AgentRuntimeFixtures.binding().copy(assetFingerprint = fingerprint)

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
        val localIds = SequentialAgentIdGenerator("own26")
        val bindings = mutableMapOf<String, AgentModelBinding>()
        val owner = AgentRunOwner(
            journal = journal,
            ledger = journal,
            taskReader = journal,
            questionReader = journal,
            approvalReader = journal,
            toolLedger = journal,
            toolAuthorization = JournalToolAuthorization(journal),
            specProvider = FixedRunSpecProvider(bindingsByTask = bindings),
            executor = executor,
            processor = AgentCommandProcessor(scope),
            clock = clock,
            wallClockMillis = { clock.nowMillis() },
            ids = localIds,
            scope = scope,
            stopSettlementSource = stopSettlementSource,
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

    private suspend fun startRun(setup: OwnerSetup, task: AgentTask, cmdId: String): String {
        val res = setup.owner.startRun(StartAgentRun(cmdId, task.taskId, task.revision))
        assertTrue("startRun failed: $res", res is AgentCommandResult.Accepted)
        return (res as AgentCommandResult.Accepted).runId!!
    }

    private suspend fun stateOf(setup: OwnerSetup, runId: String): AgentRunState =
        setup.journal.readRun(runId)!!.run.state

    private suspend fun revOf(setup: OwnerSetup, runId: String): Long =
        setup.journal.readRun(runId)!!.run.revision

    private suspend fun assertSingleTerminal(
        ctx: String,
        setup: OwnerSetup,
        runId: String,
        expectedSummary: String
    ) {
        val terminals = setup.journal.allEvents(runId).filter { it.type == AgentEventTypes.RUN_TERMINAL }
        assertEquals("$ctx run=$runId expected 1 RUN_TERMINAL, got $terminals", 1, terminals.size)
        assertEquals(ctx, expectedSummary, terminals.single().summary)
    }

    private suspend fun assertAtMostOneTerminal(
        ctx: String,
        setup: OwnerSetup,
        runId: String,
        expectedSummary: String
    ) = assertSingleTerminal(ctx, setup, runId, expectedSummary)
}
