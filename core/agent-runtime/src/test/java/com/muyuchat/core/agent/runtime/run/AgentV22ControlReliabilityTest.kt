package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentBudget
import com.muyuchat.core.agent.contract.AgentCommandResult
import com.muyuchat.core.agent.contract.AgentDisplayStatus
import com.muyuchat.core.agent.contract.AgentErrorCodes
import com.muyuchat.core.agent.contract.AgentModelAttemptRef
import com.muyuchat.core.agent.contract.AgentModelBinding
import com.muyuchat.core.agent.contract.AgentModelPort
import com.muyuchat.core.agent.contract.AgentModelProgressSink
import com.muyuchat.core.agent.contract.AgentModelRequest
import com.muyuchat.core.agent.contract.AgentModelResult
import com.muyuchat.core.agent.contract.AgentPauseReason
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentRunPolicy
import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.core.agent.contract.AgentStopDispatch
import com.muyuchat.core.agent.contract.AgentTask
import com.muyuchat.core.agent.contract.CancelAgentRun
import com.muyuchat.core.agent.contract.ContinueAgentTask
import com.muyuchat.core.agent.contract.CreateAgentTask
import com.muyuchat.core.agent.contract.CreateRunTransition
import com.muyuchat.core.agent.contract.CreateTaskTransition
import com.muyuchat.core.agent.contract.PauseAgentRun
import com.muyuchat.core.agent.contract.StartAgentRun
import com.muyuchat.core.agent.runtime.AgentSystemPromptBuilder
import com.muyuchat.core.agent.runtime.context.AgentContextAssembler
import com.muyuchat.core.agent.runtime.journal.InMemoryAgentJournal
import com.muyuchat.core.agent.runtime.protocol.AgentNativeTranscriptSerializer
import com.muyuchat.core.agent.runtime.protocol.AgentPromptedSystemPromptBuilder
import com.muyuchat.core.agent.runtime.protocol.AgentPromptedTranscriptSerializer
import com.muyuchat.core.agent.runtime.protocol.PromptedV1Decoder
import com.muyuchat.core.agent.runtime.protocol.PromptedV1TurnDecoder
import com.muyuchat.core.agent.runtime.protocol.StrictAgentJsonCodec
import com.muyuchat.core.agent.runtime.testing.AgentRuntimeFixtures
import com.muyuchat.core.agent.runtime.testing.AgentTestFixtures
import com.muyuchat.core.agent.runtime.testing.FakeArtifactVerifier
import com.muyuchat.core.agent.runtime.testing.FakeToolCatalog
import com.muyuchat.core.agent.runtime.testing.FixedRunSpecProvider
import com.muyuchat.core.agent.runtime.testing.JournalToolAuthorization
import com.muyuchat.core.agent.runtime.testing.RecordingFrozenCommandHook
import com.muyuchat.core.agent.runtime.testing.ScriptedRunExecutor
import com.muyuchat.core.agent.runtime.validation.SupportedToolSchemaValidator
import java.io.IOException
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic v2.2 tests covering exact steering targets, applied callback, all 8 concurrency
 * scenarios, durable persistence failure/monotonicity/single-consume recovery, and L0/L1 direct
 * execution hook through [AgentRunOwner].
 */
class AgentV22ControlReliabilityTest {

    private val codec = StrictAgentJsonCodec()
    private val validator = SupportedToolSchemaValidator()
    private val clock = ManualAgentMonotonicClock()
    private val ids = SequentialAgentIdGenerator("v22")

    @Test
    fun steeringInterruptTargetCarriesExactIdentityAndIsolatesLateAttemptInterrupt() = runTest {
        val queues = AgentInterjectionQueues(wallClockMillis = { 100L })
        val attemptRegistry = AgentActiveAttemptRegistry()
        val capturedTargets = Collections.synchronizedList(mutableListOf<SteeringInterruptTarget>())
        val legacyCalls = AtomicInteger(0)
        val setup = buildOwner(
            scope = backgroundScope,
            executor = ScriptedRunExecutor(),
            queues = queues,
            attemptRegistry = attemptRegistry,
            interruptActiveModelAttempt = {
                legacyCalls.incrementAndGet()
                true
            },
            interruptActiveModelAttemptTarget = { target ->
                capturedTargets.add(target)
                true
            }
        )
        setup.owner.admitExecution(
            ActiveExecution(runId = "run-steer", epoch = 3L, job = null, revision = 4L, taskId = "task-exact")
        )
        attemptRegistry.start(
            AgentAttemptIdentity(runId = "run-steer", epoch = 3L, stepIndex = 0, attemptOrdinal = 1, attemptId = "att-1")
        )

        val accepted = setup.owner.offerInterjection(
            runId = "run-steer",
            commandId = "cmd-steer-exact",
            text = "改为简洁总结"
        ) as AgentInterjectionEnqueue.Accepted
        assertEquals("task-exact", accepted.taskId)
        assertEquals(1, capturedTargets.size)
        assertEquals(
            SteeringInterruptTarget(
                taskId = "task-exact",
                runId = "run-steer",
                epoch = 3L,
                attemptId = "att-1"
            ),
            capturedTargets.single()
        )
        assertEquals("target callback must completely supersede legacy callback", 0, legacyCalls.get())

        // Attempt 2 starts; a late steering cancel for attempt 1 must never match attempt 2.
        attemptRegistry.start(
            AgentAttemptIdentity(runId = "run-steer", epoch = 3L, stepIndex = 1, attemptOrdinal = 2, attemptId = "att-2")
        )
        assertTrue(queues.hasSteeringInterrupt("run-steer", "att-1"))
        assertFalse(queues.hasSteeringInterrupt("run-steer", "att-2"))
        assertFalse(queues.consumeSteeringInterrupt("run-steer", "att-2"))
        assertTrue(queues.consumeSteeringInterrupt("run-steer", "att-1"))
    }

    @Test
    fun onInterjectionsAppliedFiresOutsideLocksAfterModelSuccess() = runTest {
        val (journal, task, run) = setupLoop()
        val queues = AgentInterjectionQueues(wallClockMillis = { 10L })
        val appliedEvents = mutableListOf<Triple<String, List<String>, String>>()
        queues.offerEntryWithMetadata(
            runId = run.runId,
            commandId = "cmd-applied-1",
            text = "补充说明",
            atMillis = 1L,
            taskId = task.taskId
        )
        val port = object : AgentModelPort {
            override suspend fun infer(
                request: AgentModelRequest,
                progress: AgentModelProgressSink
            ): AgentModelResult {
                assertTrue(request.messages.any { it.content.contains("补充说明") })
                assertTrue("callback must not fire before model succeeds", appliedEvents.isEmpty())
                return AgentModelResult.Success(AgentTestFixtures.finalEnvelope("done"))
            }

            override suspend fun requestStop(attempt: AgentModelAttemptRef): AgentStopDispatch =
                AgentStopDispatch(accepted = false)
        }
        val loop = coordinator(
            journal = journal,
            port = port,
            queues = queues,
            onInterjectionsApplied = { runId, commandIds, detail ->
                // Must be safe to re-enter queue reads without deadlock (outside all locks).
                assertEquals(0, queues.pendingCount(runId))
                appliedEvents += Triple(runId, commandIds, detail)
            }
        )
        val result = loop.execute(run, task, null, AgentModelProgressSink { })
        assertTrue(result is AgentLoopResult.Completed)
        assertEquals(1, appliedEvents.size)
        assertEquals(run.runId, appliedEvents.single().first)
        assertEquals(listOf("cmd-applied-1"), appliedEvents.single().second)
    }

    /** Concurrency 1: double pause is idempotent across same and distinct commandIds. */
    @Test
    fun concurrency1_doublePauseIsIdempotent() = runTest {
        val setup = buildOwner(backgroundScope, ScriptedRunExecutor().apply { suspendForever = true })
        val task = createTask(setup)
        val started = setup.owner.startRun(StartAgentRun(setup.ids.nextId("cmd"), task.taskId, task.revision))
            as AgentCommandResult.Accepted
        val runId = started.runId!!
        runCurrent()
        val rev = setup.journal.readRun(runId)!!.run.revision

        val p1 = setup.owner.requestPause(PauseAgentRun("pause-a", runId, rev))
        val p1Replay = setup.owner.requestPause(PauseAgentRun("pause-a", runId, rev))
        val p2 = setup.owner.requestPause(PauseAgentRun("pause-b", runId, rev))
        runCurrent()

        assertTrue(p1 is AgentCommandResult.Accepted)
        assertTrue(p1Replay is AgentCommandResult.Accepted)
        assertTrue(p2 is AgentCommandResult.Accepted)
        assertEquals(AgentRunState.PAUSED, setup.journal.readRun(runId)!!.run.state)
    }

    /** Concurrency 2: pause followed by stop settles cleanly to CANCELLED/STOPPING. */
    @Test
    fun concurrency2_pauseThenStopSettlesCleanly() = runTest {
        val settlement = AgentRunStopSettlementSource { rId, rEpoch ->
            AgentStopSettlementReceipt(rId, rEpoch, AgentRunStopSettlement.Released("test-stop"))
        }
        val setup = buildOwner(
            scope = backgroundScope,
            executor = ScriptedRunExecutor().apply { suspendForever = true },
            stopSettlementSource = settlement
        )
        val task = createTask(setup)
        val started = setup.owner.startRun(StartAgentRun(setup.ids.nextId("cmd"), task.taskId, task.revision))
            as AgentCommandResult.Accepted
        val runId = started.runId!!
        runCurrent()
        val runningRev = setup.journal.readRun(runId)!!.run.revision

        assertTrue(setup.owner.requestPause(PauseAgentRun("cmd-p", runId, runningRev)) is AgentCommandResult.Accepted)
        runCurrent()
        val paused = setup.journal.readRun(runId)!!.run
        assertEquals(AgentRunState.PAUSED, paused.state)

        val cancelled = setup.owner.requestCancel(CancelAgentRun("cmd-c", runId, paused.revision))
        runCurrent()
        assertTrue(cancelled is AgentCommandResult.Accepted)
        assertEquals(AgentRunState.CANCELLED, setup.journal.readRun(runId)!!.run.state)
    }

    /** Concurrency 3: double continue creates at most one successor run. */
    @Test
    fun concurrency3_doubleContinueCreatesOneSuccessorRun() = runTest {
        val executor = ScriptedRunExecutor()
        executor.enqueue(AgentRuntimeFixtures.paused(AgentRuntimeFixtures.run(), AgentPauseReason.USER_REQUESTED))
        val setup = buildOwner(backgroundScope, executor)
        val task = createTask(setup)
        val started = setup.owner.startRun(StartAgentRun(setup.ids.nextId("cmd"), task.taskId, task.revision))
            as AgentCommandResult.Accepted
        runCurrent()
        assertEquals(AgentRunState.PAUSED, setup.journal.readRun(started.runId!!)!!.run.state)
        val taskRev = setup.journal.readTask(task.taskId)!!.revision

        val first = setup.owner.continueTask(ContinueAgentTask("cont-1", task.taskId, taskRev))
            as AgentCommandResult.Accepted
        val replay = setup.owner.continueTask(ContinueAgentTask("cont-1", task.taskId, taskRev))
            as AgentCommandResult.Accepted
        val rival = setup.owner.continueTask(ContinueAgentTask("cont-2", task.taskId, taskRev))
            as AgentCommandResult.Rejected

        assertFalse(first.idempotentReplay)
        assertTrue(replay.idempotentReplay)
        assertEquals(first.runId, replay.runId)
        assertEquals(AgentErrorCodes.COMMAND_REVISION_CONFLICT, rival.error.code)
        assertEquals(2L, setup.journal.readRun(first.runId!!)!!.run.runOrdinal)
    }

    /** Concurrency 4: two concurrent sessions stop independently without cross-cancelling. */
    @Test
    fun concurrency4_twoSessionsStopIndependently() = runTest {
        val runAEntered = CompletableDeferred<Unit>()
        val runBEntered = CompletableDeferred<Unit>()
        val releaseB = CompletableDeferred<Unit>()
        var taskAId = ""
        val executor = AgentRunExecutor { run, _, _, _ ->
            if (run.taskId == taskAId) {
                runAEntered.complete(Unit)
                CompletableDeferred<Unit>().await()
                AgentLoopResult.Cancelled(run, AgentLoopTranscript(emptyList(), 0, 0))
            } else {
                runBEntered.complete(Unit)
                releaseB.await()
                AgentLoopResult.Completed(run, AgentLoopTranscript(emptyList(), 1, 0), "b-ok", emptyList())
            }
        }
        val settlement = AgentRunStopSettlementSource { rId, rEpoch ->
            AgentStopSettlementReceipt(rId, rEpoch, AgentRunStopSettlement.Released("test-stop"))
        }
        val setup = buildOwner(backgroundScope, executor, maxConcurrentRuns = 2, stopSettlementSource = settlement)
        val taskA = createTask(setup, "session A", binding = AgentRuntimeFixtures.binding().copy(assetFingerprint = "sha256:sess-a"))
        val taskB = createTask(setup, "session B", binding = AgentRuntimeFixtures.binding().copy(assetFingerprint = "sha256:sess-b"))
        taskAId = taskA.taskId
        val startA = setup.owner.startRun(StartAgentRun(setup.ids.nextId("cmd"), taskA.taskId, taskA.revision))
            as AgentCommandResult.Accepted
        val runAId = startA.runId!!
        runCurrent()
        val startB = setup.owner.startRun(StartAgentRun(setup.ids.nextId("cmd"), taskB.taskId, taskB.revision))
            as AgentCommandResult.Accepted
        val runBId = startB.runId!!
        runCurrent()
        runAEntered.await()
        runBEntered.await()

        val revA = setup.journal.readRun(runAId)!!.run.revision
        assertTrue(setup.owner.requestCancel(CancelAgentRun("stop-a", runAId, revA)) is AgentCommandResult.Accepted)
        runCurrent()
        assertEquals(AgentRunState.CANCELLED, setup.journal.readRun(runAId)!!.run.state)
        assertEquals(AgentRunState.RUNNING, setup.journal.readRun(runBId)!!.run.state)

        releaseB.complete(Unit)
        runCurrent()
        assertEquals(AgentRunState.SUCCEEDED, setup.journal.readRun(runBId)!!.run.state)
    }

    /** Concurrency 5: delayed stop from an old run never affects a newer run. */
    @Test
    fun concurrency5_delayedStopFromOldRunCannotStopNewRun() = runTest {
        val executor = ScriptedRunExecutor()
        executor.enqueue(AgentRuntimeFixtures.paused(AgentRuntimeFixtures.run(), AgentPauseReason.USER_REQUESTED))
        val setup = buildOwner(backgroundScope, executor)
        val task = createTask(setup)
        val oldStart = setup.owner.startRun(StartAgentRun(setup.ids.nextId("cmd"), task.taskId, task.revision))
            as AgentCommandResult.Accepted
        val oldRunId = oldStart.runId!!
        runCurrent()
        val oldRev = setup.journal.readRun(oldRunId)!!.run.revision

        executor.suspendForever = true
        val taskRev = setup.journal.readTask(task.taskId)!!.revision
        val newStart = setup.owner.continueTask(ContinueAgentTask("cont-new", task.taskId, taskRev))
            as AgentCommandResult.Accepted
        val newRunId = newStart.runId!!
        runCurrent()

        val delayedStopOld = setup.owner.requestCancel(CancelAgentRun("stop-old", oldRunId, oldRev))
        // Once continueTask supersedes oldRun, a delayed stop using oldRev is either idempotently
        // accepted or cleanly rejected as stale/invalid — either way newRun must remain RUNNING.
        val oldStopSafe = delayedStopOld is AgentCommandResult.Accepted ||
            (delayedStopOld is AgentCommandResult.Rejected &&
                delayedStopOld.error.code in setOf(
                    AgentErrorCodes.COMMAND_REVISION_CONFLICT,
                    AgentErrorCodes.COMMAND_INVALID_STATE
                ))
        assertTrue("Unexpected delayedStopOld result: $delayedStopOld", oldStopSafe)
        assertEquals(AgentRunState.RUNNING, setup.journal.readRun(newRunId)!!.run.state)
    }

    /** Concurrency 6: voice steering/callback across session switch is strictly epoch/run gated. */
    @Test
    fun concurrency6_voiceCallbackOnSessionSwitchIsRejected() = runTest {
        val queues = AgentInterjectionQueues(wallClockMillis = { 10L })
        val attemptRegistry = AgentActiveAttemptRegistry()
        val targets = mutableListOf<SteeringInterruptTarget>()
        val setup = buildOwner(
            scope = backgroundScope,
            executor = ScriptedRunExecutor(),
            queues = queues,
            attemptRegistry = attemptRegistry,
            interruptActiveModelAttemptTarget = {
                targets += it
                true
            }
        )
        setup.owner.admitExecution(ActiveExecution("run-s2", epoch = 2L, job = null, revision = 1L, taskId = "task-s2"))
        attemptRegistry.start(AgentAttemptIdentity("run-s2", epoch = 2L, stepIndex = 0, attemptOrdinal = 1, attemptId = "att-s2"))

        // Old voice session (run-s1 or stale epoch on run-s2) is rejected cleanly.
        assertFalse(setup.owner.requestSteeringInterrupt("run-s1", expectedEpoch = 1L))
        assertFalse(setup.owner.requestSteeringInterrupt("run-s2", expectedEpoch = 1L))
        assertTrue(
            setup.owner.acceptAttemptCallback(
                AgentAttemptResultCallback(
                    AgentAttemptIdentity("run-s2", epoch = 1L, stepIndex = 0, attemptOrdinal = 1, attemptId = "att-s1"),
                    AgentModelResult.Success("stale")
                )
            ) is AgentAttemptCallbackDecision.Stale
        )
        assertTrue(targets.isEmpty())

        assertTrue(setup.owner.requestSteeringInterrupt("run-s2", expectedEpoch = 2L))
        assertEquals(SteeringInterruptTarget("task-s2", "run-s2", 2L, "att-s2"), targets.single())
    }

    /** Concurrency 7: closing old run terminal queue racing new run start never taints new run. */
    @Test
    fun concurrency7_oldRunTerminalCloseDoesNotAffectNewRun() {
        val queues = AgentInterjectionQueues(wallClockMillis = { 100L })
        queues.offerEntryWithMetadata("run-old", "cmd-old", "old msg", 1L, taskId = "task-shared")
        val newAccepted = queues.offerEntryWithMetadata("run-new", "cmd-new", "new msg", 2L, taskId = "task-shared")
            as AgentInterjectionEnqueue.Accepted
        val closure = queues.closeAndClear("run-old")
        assertEquals(1, closure.rejectedEntries.size)
        assertTrue(queues.isClosed("run-old"))
        assertFalse(queues.isClosed("run-new"))
        assertEquals(1, queues.pendingCount("run-new"))
        assertEquals(InterjectionStatus.QUEUED, queues.statusOf("run-new", newAccepted.id))
    }

    /** Concurrency 8: focus isolation prevents interjection or slot cross-talk across concurrent runs. */
    @Test
    fun concurrency8_focusIsolationPreventsCrossTalk() = runTest {
        val queues = AgentInterjectionQueues(wallClockMillis = { 50L })
        val setup = buildOwner(
            scope = backgroundScope,
            executor = ScriptedRunExecutor().apply { suspendForever = true },
            queues = queues,
            maxConcurrentRuns = 2
        )
        val taskA = createTask(setup, "focus A", binding = AgentRuntimeFixtures.binding().copy(assetFingerprint = "sha256:focus-a"))
        val taskB = createTask(setup, "focus B", binding = AgentRuntimeFixtures.binding().copy(assetFingerprint = "sha256:focus-b"))
        val runA = (setup.owner.startRun(StartAgentRun(setup.ids.nextId("cmd"), taskA.taskId, taskA.revision))
            as AgentCommandResult.Accepted).runId!!
        runCurrent()
        val runB = (setup.owner.startRun(StartAgentRun(setup.ids.nextId("cmd"), taskB.taskId, taskB.revision))
            as AgentCommandResult.Accepted).runId!!
        runCurrent()

        val ijA = setup.owner.offerInterjection(runA, "cmd-fa", "只给A", taskId = taskA.taskId)
            as AgentInterjectionEnqueue.Accepted
        val ijB = setup.owner.offerInterjection(runB, "cmd-fb", "只给B", taskId = taskB.taskId)
            as AgentInterjectionEnqueue.Accepted

        assertEquals(listOf("只给A"), setup.owner.pendingInterjections(runA))
        assertEquals(listOf("只给B"), setup.owner.pendingInterjections(runB))
        assertEquals(InterjectionStatus.QUEUED, setup.owner.interjectionStatus(runA, ijA.id))
        assertNull(setup.owner.interjectionStatus(runA, ijB.id))
        assertEquals(InterjectionStatus.QUEUED, setup.owner.interjectionStatus(runB, ijB.id))
    }

    @Test
    fun persistenceWriteFailureRefusesEnqueueAndLeavesNoGhostOrInterrupt() = runTest {
        val failingFalse = object : AgentInterjectionPersistence {
            override fun save(record: PersistedInterjectionRecord) = Unit
            override fun saveChecked(record: PersistedInterjectionRecord): Boolean = false
            override fun findById(interjectionId: String): PersistedInterjectionRecord? = null
            override fun listUnappliedForRun(runId: String): List<PersistedInterjectionRecord> = emptyList()
            override fun listUnappliedForTask(taskId: String): List<PersistedInterjectionRecord> = emptyList()
        }
        val throwingStore = object : AgentInterjectionPersistence {
            override fun save(record: PersistedInterjectionRecord) {
                throw IOException("disk full")
            }
            override fun findById(interjectionId: String): PersistedInterjectionRecord? = null
            override fun listUnappliedForRun(runId: String): List<PersistedInterjectionRecord> = emptyList()
            override fun listUnappliedForTask(taskId: String): List<PersistedInterjectionRecord> = emptyList()
        }

        val interrupts = AtomicInteger(0)
        val queuesFalse = AgentInterjectionQueues(persistence = failingFalse, wallClockMillis = { 10L })
        val attemptRegistry = AgentActiveAttemptRegistry()
        val ownerFalse = buildOwner(
            scope = backgroundScope,
            executor = ScriptedRunExecutor(),
            queues = queuesFalse,
            persistence = failingFalse,
            attemptRegistry = attemptRegistry,
            interruptActiveModelAttemptTarget = {
                interrupts.incrementAndGet()
                true
            }
        )
        ownerFalse.owner.admitExecution(ActiveExecution("run-pf", 1L, null, revision = 1L, taskId = "task-pf"))
        attemptRegistry.start(AgentAttemptIdentity("run-pf", 1L, 0, 1, "att-pf"))

        val rejected = ownerFalse.owner.offerInterjection("run-pf", "cmd-pf", "never confirmed")
            as AgentInterjectionEnqueue.Rejected
        assertEquals(AgentInterjectionRejectionReason.PERSISTENCE_FAILED, rejected.reason)
        assertEquals(0, queuesFalse.pendingCount("run-pf"))
        assertEquals(0, interrupts.get())
        assertFalse(queuesFalse.hasSteeringInterrupt("run-pf", "att-pf"))

        // Queue direct call with throwing store also rolls back cleanly.
        val queuesThrow = AgentInterjectionQueues(persistence = throwingStore, wallClockMillis = { 10L })
        val directRejected = queuesThrow.offerEntryWithMetadata("run-pt", "cmd-pt", "boom", 1L)
            as AgentInterjectionEnqueue.Rejected
        assertEquals(AgentInterjectionRejectionReason.PERSISTENCE_FAILED, directRejected.reason)
        assertEquals(0, queuesThrow.pendingCount("run-pt"))
    }

    @Test
    fun monotonicStatusPreventsRegressionAndRecoveryMarksSurfacedOnce() = runTest {
        assertFalse(canAdvanceStatus(InterjectionStatus.INCLUDED, InterjectionStatus.QUEUED))
        assertFalse(canAdvanceStatus(InterjectionStatus.INCLUDED, InterjectionStatus.CLAIMED))
        assertFalse(canAdvanceStatus(InterjectionStatus.WITHDRAWN, InterjectionStatus.QUEUED))
        assertFalse(canAdvanceStatus(InterjectionStatus.REJECTED, InterjectionStatus.CLAIMED))
        assertTrue(canAdvanceStatus(InterjectionStatus.CLAIMED, InterjectionStatus.QUEUED))
        assertTrue(canAdvanceStatus(InterjectionStatus.QUEUED, InterjectionStatus.INCLUDED))

        val store = InMemoryAgentInterjectionPersistence()
        val included = PersistedInterjectionRecord(
            commandId = "cmd-1",
            interjectionId = "ij-1",
            version = 1L,
            runId = "run-r",
            text = "done",
            status = InterjectionStatus.INCLUDED,
            createdAtMillis = 1L,
            updatedAtMillis = 2L
        )
        assertTrue(store.saveChecked(included))
        assertFalse(store.saveChecked(included.copy(status = InterjectionStatus.QUEUED)))
        store.save(included.copy(status = InterjectionStatus.CLAIMED))
        assertEquals(InterjectionStatus.INCLUDED, store.findById("ij-1")?.status)

        val queued = included.copy(commandId = "cmd-2", interjectionId = "ij-2", status = InterjectionStatus.QUEUED)
        assertTrue(store.saveChecked(queued))
        val owner = buildOwner(backgroundScope, ScriptedRunExecutor(), persistence = store)
        val firstRecovery = owner.owner.recoverUnappliedInterjections("run-r")
        assertEquals(listOf("ij-2"), firstRecovery.map { it.interjectionId })
        assertEquals(1, owner.owner.markRecoveredSurfaced("run-r", firstRecovery.map { it.interjectionId }))
        assertEquals(0, owner.owner.markRecoveredSurfaced("run-r", listOf("ij-2")))
        assertTrue(owner.owner.recoverUnappliedInterjections("run-r").isEmpty())
        assertEquals(InterjectionStatus.REJECTED, store.findById("ij-2")?.status)
    }

    @Test
    fun directExecutionHookCompletesWithZeroModelAttemptsThroughOwner() = runTest {
        val modelCalls = AtomicInteger(0)
        val promptBuilds = AtomicInteger(0)
        val hookCalls = AtomicInteger(0)
        val port = object : AgentModelPort {
            override suspend fun infer(
                request: AgentModelRequest,
                progress: AgentModelProgressSink
            ): AgentModelResult {
                modelCalls.incrementAndGet()
                return AgentModelResult.Success(AgentTestFixtures.finalEnvelope("model-fallback"))
            }

            override suspend fun requestStop(attempt: AgentModelAttemptRef): AgentStopDispatch =
                AgentStopDispatch(accepted = false)
        }
        val countingPromptBuilder = object : AgentSystemPromptBuilder {
            private val delegate = AgentPromptedSystemPromptBuilder()
            override fun build(
                tools: List<com.muyuchat.core.agent.contract.AgentToolDescriptor>,
                policyVersion: Long,
                budgetSummaryJson: String,
                protocolMode: com.muyuchat.core.agent.contract.AgentProtocolMode,
                operationKnowledge: String,
                userPreferences: String
            ): String {
                promptBuilds.incrementAndGet()
                return delegate.build(tools, policyVersion, budgetSummaryJson, protocolMode, operationKnowledge, userPreferences)
            }
        }
        val journal = InMemoryAgentJournal()
        val loop = AgentPromptedLoopCoordinator(
            decoderFactory = { keys -> PromptedV1TurnDecoder(PromptedV1Decoder({ keys }, codec)) },
            serializer = AgentPromptedTranscriptSerializer(codec),
            systemPromptBuilder = countingPromptBuilder,
            catalogProvider = { _, _ -> FakeToolCatalog(emptyMap()) },
            schemaValidator = validator,
            journal = journal,
            toolLedger = journal,
            modelPort = port,
            budgetPolicy = AgentBudgetPolicy(clock),
            contextAssembler = AgentContextAssembler(AgentPromptedTranscriptSerializer(codec), codec = codec),
            commandHook = RecordingFrozenCommandHook(ledger = journal),
            artifactVerifier = FakeArtifactVerifier(),
            ids = ids,
            clock = clock,
            directExecutionHook = { ctx ->
                hookCalls.incrementAndGet()
                AgentLoopResult.Completed(
                    run = ctx.run,
                    transcript = AgentLoopTranscript(emptyList(), 0, 0),
                    finalText = "l0-direct-done",
                    artifactIds = emptyList()
                )
            }
        )
        val owner = AgentRunOwner(
            journal = journal,
            ledger = journal,
            taskReader = journal,
            questionReader = journal,
            approvalReader = journal,
            toolLedger = journal,
            toolAuthorization = JournalToolAuthorization(journal),
            specProvider = FixedRunSpecProvider(),
            executor = loop,
            processor = AgentCommandProcessor(backgroundScope),
            clock = clock,
            wallClockMillis = { clock.nowMillis() },
            ids = ids,
            scope = backgroundScope
        )
        val created = owner.createTask(
            CreateAgentTask(
                commandId = ids.nextId("cmd"),
                goal = "open app directly",
                displayTitle = "direct",
                modelBinding = AgentRuntimeFixtures.binding(),
                policy = AgentRunPolicy(),
                budget = AgentBudget()
            )
        )
        assertTrue(created is AgentCommandResult.Accepted)
        val task = journal.allTasks().last()
        val start = owner.startRun(StartAgentRun(ids.nextId("cmd"), task.taskId, task.revision))
            as AgentCommandResult.Accepted
        runCurrent()

        val finished = journal.readRun(start.runId!!)!!.run
        assertEquals(AgentRunState.SUCCEEDED, finished.state)
        assertEquals(1, hookCalls.get())
        assertEquals(0, modelCalls.get())
        assertEquals(0, promptBuilds.get())
        assertEquals(0, finished.spentBudget.modelAttempts)

        // When resume != null, directExecutionHook must be skipped.
        val resumeResult = loop.execute(
            finished.copy(state = AgentRunState.RUNNING),
            task,
            AgentLoopResume(AgentLoopTranscript(emptyList(), 0, 0)),
            AgentModelProgressSink { }
        )
        assertTrue(resumeResult is AgentLoopResult.Completed)
        assertEquals(1, hookCalls.get())
        assertEquals(1, modelCalls.get())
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
        queues: AgentInterjectionQueues = AgentInterjectionQueues(),
        persistence: AgentInterjectionPersistence? = null,
        attemptRegistry: AgentActiveAttemptRegistry = AgentActiveAttemptRegistry(),
        maxConcurrentRuns: Int = DEFAULT_MAX_CONCURRENT_RUNS,
        stopSettlementSource: AgentRunStopSettlementSource? = null,
        interruptActiveModelAttempt: ((String) -> Boolean)? = null,
        interruptActiveModelAttemptTarget: ((SteeringInterruptTarget) -> Boolean)? = null
    ): OwnerSetup {
        val journal = InMemoryAgentJournal()
        val localIds = SequentialAgentIdGenerator("own")
        val bindingsByTask = mutableMapOf<String, AgentModelBinding>()
        val owner = AgentRunOwner(
            journal = journal,
            ledger = journal,
            taskReader = journal,
            questionReader = journal,
            approvalReader = journal,
            toolLedger = journal,
            toolAuthorization = JournalToolAuthorization(journal),
            specProvider = FixedRunSpecProvider(bindingsByTask = bindingsByTask),
            executor = executor,
            processor = AgentCommandProcessor(scope),
            clock = clock,
            wallClockMillis = { clock.nowMillis() },
            ids = localIds,
            scope = scope,
            attemptRegistry = attemptRegistry,
            stopSettlementSource = stopSettlementSource,
            maxConcurrentRuns = maxConcurrentRuns,
            interjectionQueues = queues,
            interjectionPersistence = persistence,
            interruptActiveModelAttempt = interruptActiveModelAttempt,
            interruptActiveModelAttemptTarget = interruptActiveModelAttemptTarget
        )
        return OwnerSetup(owner, journal, localIds, bindingsByTask)
    }

    private suspend fun createTask(
        setup: OwnerSetup,
        goal: String = "finish",
        binding: AgentModelBinding = AgentRuntimeFixtures.binding()
    ): AgentTask {
        val res = setup.owner.createTask(
            CreateAgentTask(
                commandId = setup.ids.nextId("cmd"),
                goal = goal,
                displayTitle = goal,
                modelBinding = binding,
                policy = AgentRunPolicy(),
                budget = AgentBudget()
            )
        )
        check(res is AgentCommandResult.Accepted)
        val task = setup.journal.allTasks().last()
        setup.bindingsByTask[task.taskId] = binding
        return task
    }

    private fun coordinator(
        journal: InMemoryAgentJournal,
        port: AgentModelPort,
        queues: AgentInterjectionQueues,
        onInterjectionsApplied: ((String, List<String>, String) -> Unit)? = null
    ): AgentPromptedLoopCoordinator = AgentPromptedLoopCoordinator(
        decoderFactory = { keys -> PromptedV1TurnDecoder(PromptedV1Decoder({ keys }, codec)) },
        serializer = AgentPromptedTranscriptSerializer(codec),
        systemPromptBuilder = AgentPromptedSystemPromptBuilder(),
        catalogProvider = { _, _ -> FakeToolCatalog(emptyMap()) },
        schemaValidator = validator,
        journal = journal,
        toolLedger = journal,
        modelPort = port,
        budgetPolicy = AgentBudgetPolicy(clock),
        contextAssembler = AgentContextAssembler(
            AgentPromptedTranscriptSerializer(codec),
            nativeSerializer = AgentNativeTranscriptSerializer(codec),
            codec = codec
        ),
        commandHook = RecordingFrozenCommandHook(ledger = journal),
        artifactVerifier = FakeArtifactVerifier(),
        ids = ids,
        clock = clock,
        interjectionQueues = queues,
        onInterjectionsApplied = onInterjectionsApplied
    )

    private suspend fun setupLoop(): Triple<InMemoryAgentJournal, AgentTask, AgentRun> {
        val journal = InMemoryAgentJournal()
        val task = AgentTestFixtures.task().copy(goal = "finish task")
        journal.commit(CreateTaskTransition(ids.nextId("cmd"), task))
        val run = AgentTestFixtures.run(taskId = task.taskId, state = AgentRunState.RUNNING).copy(
            modelBinding = AgentTestFixtures.binding(),
            budget = AgentBudget()
        )
        journal.commit(CreateRunTransition(ids.nextId("cmd"), run, task.revision, AgentDisplayStatus.RUNNING))
        return Triple(journal, task, run)
    }
}
