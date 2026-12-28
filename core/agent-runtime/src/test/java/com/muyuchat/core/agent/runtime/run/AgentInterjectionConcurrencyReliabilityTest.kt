package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentBudget
import com.muyuchat.core.agent.contract.AgentCommandResult
import com.muyuchat.core.agent.contract.AgentDisplayStatus
import com.muyuchat.core.agent.contract.AgentErrorCodes
import com.muyuchat.core.agent.contract.AgentEventTypes
import com.muyuchat.core.agent.contract.AgentModelAttemptRef
import com.muyuchat.core.agent.contract.AgentModelPort
import com.muyuchat.core.agent.contract.AgentModelProgressSink
import com.muyuchat.core.agent.contract.AgentModelRequest
import com.muyuchat.core.agent.contract.AgentModelResult
import com.muyuchat.core.agent.contract.AgentModelTurn
import com.muyuchat.core.agent.contract.AgentPauseReason
import com.muyuchat.core.agent.contract.AgentProtocolMode
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentRunPolicy
import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.core.agent.contract.AgentStopDispatch
import com.muyuchat.core.agent.contract.AgentTask
import com.muyuchat.core.agent.contract.AgentToolContext
import com.muyuchat.core.agent.contract.AgentToolDescriptor
import com.muyuchat.core.agent.contract.AgentToolExecutor
import com.muyuchat.core.agent.contract.AgentToolResult
import com.muyuchat.core.agent.contract.AgentToolResultStatus
import com.muyuchat.core.agent.contract.AgentTurnFinish
import com.muyuchat.core.agent.contract.AgentTurnProtocol
import com.muyuchat.core.agent.contract.AgentTurnToolCall
import com.muyuchat.core.agent.contract.ContinueAgentTask
import com.muyuchat.core.agent.contract.CreateAgentTask
import com.muyuchat.core.agent.contract.CreateRunTransition
import com.muyuchat.core.agent.contract.CreateTaskTransition
import com.muyuchat.core.agent.contract.FrozenToolCommand
import com.muyuchat.core.agent.contract.StartAgentRun
import com.muyuchat.core.agent.runtime.AgentJsonParseResult
import com.muyuchat.core.agent.runtime.AgentJsonValue
import com.muyuchat.core.agent.runtime.AgentTranscriptEntry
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
import com.muyuchat.core.agent.runtime.validation.AgentV1ToolSpecs
import com.muyuchat.core.agent.runtime.validation.SupportedToolSchemaValidator
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic concurrency, tombstone, steering, persistence recovery, epoch isolation, mid-batch
 * interjection, and double-tap continue tests for MCA Agent 2.1 task control & reliability.
 */
class AgentInterjectionConcurrencyReliabilityTest {

    private val validator = SupportedToolSchemaValidator()
    private val codec = StrictAgentJsonCodec()
    private val clock = ManualAgentMonotonicClock()
    private val ids = SequentialAgentIdGenerator("rel")
    private val descriptor = AgentV1ToolSpecs.descriptor(AgentV1ToolSpecs.WORKSPACE_READ_TEXT, validator)

    /** 1. Final submission vs concurrent interjection: winning interjection defers SUCCEEDED. */
    @Test
    fun `final submission defers terminal commit when interjection arrives before commit`() = runTest {
        val persistence = InMemoryAgentInterjectionPersistence()
        val queues = AgentInterjectionQueues(persistence = persistence, wallClockMillis = { 100L })
        val unsettledReports = mutableListOf<InterjectionTerminalClosure>()
        val firstRunEntered = CompletableDeferred<Unit>()
        val releaseFirstFinal = CompletableDeferred<Unit>()
        val resumes = mutableListOf<AgentLoopResume?>()
        var execCount = 0
        var capturedInterjectionId = ""
        val executor = AgentRunExecutor { run, _, resume, _ ->
            execCount += 1
            resumes += resume
            if (execCount == 1) {
                firstRunEntered.complete(Unit)
                releaseFirstFinal.await()
                AgentLoopResult.Completed(
                    run = run,
                    transcript = AgentLoopTranscript(
                        entries = listOf(AgentTranscriptEntry.AssistantEnvelope(AgentTestFixtures.finalEnvelope("stale"))),
                        nextStepIndex = 1,
                        repairsUsed = 0
                    ),
                    finalText = "stale",
                    artifactIds = emptyList()
                )
            } else {
                val claimed = queues.claimAtBarrier(run.runId, "req-2", 200L)
                assertEquals(listOf(capturedInterjectionId), claimed.map { it.id })
                queues.acknowledgeIncluded(run.runId, "req-2", claimed.map { it.id })
                AgentLoopResult.Completed(
                    run = run,
                    transcript = AgentLoopTranscript(emptyList(), 2, 0),
                    finalText = "updated",
                    artifactIds = emptyList()
                )
            }
        }
        val setup = buildOwner(
            scope = backgroundScope,
            executor = executor,
            queues = queues,
            persistence = persistence,
            onUnsettled = { _, closure -> unsettledReports += closure }
        )
        val task = createTask(setup)
        val started = setup.owner.startRun(StartAgentRun(setup.ids.nextId("cmd"), task.taskId, task.revision))
            as AgentCommandResult.Accepted
        val runId = started.runId!!
        runCurrent()
        firstRunEntered.await()

        val accepted = setup.owner.offerInterjection(
            runId = runId,
            commandId = "cmd-win-final",
            text = "补充一段结论",
            chatSessionId = "chat-1",
            taskId = task.taskId,
            expectedRunRevision = setup.journal.readRun(runId)!!.run.revision
        ) as AgentInterjectionEnqueue.Accepted
        capturedInterjectionId = accepted.id
        assertEquals(InterjectionStatus.QUEUED, accepted.status)
        assertEquals("chat-1", accepted.chatSessionId)
        assertEquals(task.taskId, accepted.taskId)

        releaseFirstFinal.complete(Unit)
        runCurrent()

        // Winning interjection deferred Final, stripped unpaired envelope, consumed, then succeeded.
        assertEquals(2, execCount)
        assertTrue(resumes.last()!!.transcript.entries.isEmpty())
        assertTrue(unsettledReports.isEmpty())
        assertTrue(queues.isClosed(runId))
        assertEquals(InterjectionStatus.INCLUDED, persistence.findById(accepted.id)?.status)
        assertEquals(AgentRunState.SUCCEEDED, setup.journal.readRun(runId)!!.run.state)

        // Late offer after terminal commit is rejected cleanly as RUN_TERMINAL.
        val late = setup.owner.offerInterjection(runId, "cmd-after-final", "too late")
            as AgentInterjectionEnqueue.Rejected
        assertEquals(AgentInterjectionRejectionReason.RUN_TERMINAL, late.reason)
    }

    /** 2. Queue close (closeAndClear) vs concurrent interjection: tombstone blocks resurrection. */
    @Test
    fun `closeAndClear tombstone prevents resurrection and accounts for every offer`() {
        val persistence = InMemoryAgentInterjectionPersistence()
        val closures = Collections.synchronizedList(mutableListOf<UnsettledInterjectionSnapshot>())
        val queues = AgentInterjectionQueues(
            persistence = persistence,
            wallClockMillis = { 500L },
            onUnsettledClosure = { _, closure -> closures.addAll(closure.rejectedEntries) }
        )
        val runId = "run-tombstone-race"
        val acceptedIds = Collections.synchronizedSet(mutableSetOf<String>())
        val rejectedCount = AtomicInteger(0)
        val fullCount = AtomicInteger(0)
        val pool = Executors.newFixedThreadPool(8)
        val gate = CountDownLatch(1)
        try {
            val futures = (0 until 40).map { i ->
                pool.submit {
                    gate.await()
                    val res = queues.offerEntryWithMetadata(
                        runId = runId,
                        commandId = "cmd-$i",
                        text = "msg-$i",
                        atMillis = i.toLong(),
                        chatSessionId = "s-1",
                        taskId = "t-1",
                        revision = 1L
                    )
                    when (res) {
                        is AgentInterjectionEnqueue.Accepted -> acceptedIds.add(res.id)
                        is AgentInterjectionEnqueue.Rejected -> {
                            assertEquals(AgentInterjectionRejectionReason.RUN_TERMINAL, res.reason)
                            rejectedCount.incrementAndGet()
                        }
                        null -> fullCount.incrementAndGet()
                    }
                }
            }
            val closer = pool.submit<InterjectionTerminalClosure> {
                gate.await()
                queues.closeAndClear(runId)
            }
            gate.countDown()
            futures.forEach { it.get(5, TimeUnit.SECONDS) }
            val closure = closer.get(5, TimeUnit.SECONDS)

            // Every accepted entry must appear in the terminal closure (ZERO silent loss).
            assertEquals(acceptedIds, closure.rejectedEntries.map { it.id }.toSet())
            assertEquals(acceptedIds.size + rejectedCount.get() + fullCount.get(), 40)
            assertEquals(0, queues.trackedRunCount())
            assertTrue(queues.isClosed(runId))

            // Late offers and queueFor must NEVER resurrect an open queue.
            val late = queues.offerEntryWithMetadata(runId, "cmd-late", "too late", 99L)
                as AgentInterjectionEnqueue.Rejected
            assertEquals(AgentInterjectionRejectionReason.RUN_TERMINAL, late.reason)
            assertTrue(queues.queueFor(runId).isClosedForTerminal())
            assertEquals(0, queues.trackedRunCount())

            // Every unsettled entry was persisted as REJECTED with RUN_TERMINAL.
            acceptedIds.forEach { id ->
                val persisted = persistence.findById(id)
                assertNotNull(persisted)
                assertEquals(InterjectionStatus.REJECTED, persisted!!.status)
                assertEquals(AgentInterjectionRejectionReason.RUN_TERMINAL, persisted.rejectionReason)
            }
            if (acceptedIds.isNotEmpty()) {
                assertEquals(acceptedIds, closures.map { it.id }.toSet())
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `closed tombstone registry stays bounded at MAX_TOMBSTONES`() {
        val queues = AgentInterjectionQueues(wallClockMillis = { 1L })
        repeat(AgentInterjectionQueues.MAX_TOMBSTONES + 120) { i ->
            queues.closeAndClear("closed-$i")
        }
        assertEquals(AgentInterjectionQueues.MAX_TOMBSTONES, queues.closedTombstoneCount())
        assertEquals(0, queues.trackedRunCount())
    }

    /** 3. Concurrent interjection vs edit preserves monotonic versions without losing mutations. */
    @Test
    fun `concurrent offer and edit serialize cleanly`() {
        val queues = AgentInterjectionQueues(wallClockMillis = { 10L })
        val runId = "run-edit-race"
        val initial = queues.offerEntryWithMetadata(runId, "cmd-base", "v0", 1L, "chat", "task", 1L)
            as AgentInterjectionEnqueue.Accepted
        val pool = Executors.newFixedThreadPool(6)
        val gate = CountDownLatch(1)
        val editedCount = AtomicInteger(0)
        try {
            val editTasks = (1..16).map { i ->
                pool.submit {
                    gate.await()
                    val res = queues.edit(runId, initial.id, "v-$i")
                    if (res is AgentInterjectionMutation.Edited) editedCount.incrementAndGet()
                }
            }
            val offerTasks = (1..8).map { i ->
                pool.submit {
                    gate.await()
                    queues.offerEntryWithMetadata(runId, "cmd-extra-$i", "extra-$i", i.toLong())
                }
            }
            gate.countDown()
            editTasks.forEach { it.get(5, TimeUnit.SECONDS) }
            offerTasks.forEach { it.get(5, TimeUnit.SECONDS) }

            assertEquals(16, editedCount.get())
            val state = queues.queueFor(runId).entryStateOf(initial.id)!!
            assertTrue(state.version >= 2L)
            assertEquals(InterjectionStatus.QUEUED, state.status)
            assertTrue(queues.pendingCount(runId) <= AgentInterjectionQueue.MAX_ENTRIES)
        } finally {
            pool.shutdownNow()
            queues.closeAndClear(runId)
        }
    }

    /** 4. Concurrent interjection vs withdraw stays idempotent and never resurrects withdrawn id. */
    @Test
    fun `concurrent offer and withdraw never resurrect withdrawn entries`() {
        val queues = AgentInterjectionQueues(wallClockMillis = { 20L })
        val runId = "run-withdraw-race"
        val initial = queues.offerEntryWithMetadata(runId, "cmd-w", "cancel me", 1L)
            as AgentInterjectionEnqueue.Accepted
        val pool = Executors.newFixedThreadPool(6)
        val gate = CountDownLatch(1)
        try {
            val withdraws = (1..10).map {
                pool.submit<AgentInterjectionMutation> {
                    gate.await()
                    queues.withdraw(runId, initial.id)
                }
            }
            val offers = (1..6).map { i ->
                pool.submit {
                    gate.await()
                    queues.offerEntryWithMetadata(runId, "cmd-o-$i", "new-$i", i.toLong())
                }
            }
            gate.countDown()
            val withdrawResults = withdraws.map { it.get(5, TimeUnit.SECONDS) }
            offers.forEach { it.get(5, TimeUnit.SECONDS) }

            assertTrue(withdrawResults.all { it is AgentInterjectionMutation.Withdrawn })
            assertEquals(InterjectionStatus.WITHDRAWN, queues.statusOf(runId, initial.id))
            assertTrue(queues.pendingEntries(runId).none { it.id == initial.id })
        } finally {
            pool.shutdownNow()
            queues.closeAndClear(runId)
        }
    }

    /** 5. Duplicate submission during steering inference interrupt preempts attempt at most once. */
    @Test
    fun `duplicate steering submissions interrupt active attempt once and keep confirmed context`() = runTest {
        val (journal, task, run) = setupLoop()
        val persistence = InMemoryAgentInterjectionPersistence()
        val queues = AgentInterjectionQueues(persistence = persistence, wallClockMillis = { 50L })
        val attemptRegistry = AgentActiveAttemptRegistry()
        val executor = CountingSimpleExecutor(descriptor)
        val interruptCount = AtomicInteger(0)
        val secondAttemptEntered = CompletableDeferred<Unit>()
        val secondAttemptCancelled = CompletableDeferred<Unit>()
        var modelCalls = 0

        val port = object : AgentModelPort {
            override suspend fun infer(
                request: AgentModelRequest,
                progress: AgentModelProgressSink
            ): AgentModelResult {
                modelCalls += 1
                return when (modelCalls) {
                    1 -> AgentModelResult.Success(AgentTestFixtures.toolEnvelope())
                    2 -> {
                        secondAttemptEntered.complete(Unit)
                        secondAttemptCancelled.await()
                        AgentModelResult.Cancelled(error = null)
                    }
                    else -> {
                        assertTrue(request.messages.any { it.content.contains("改成表格输出") })
                        assertTrue(request.messages.any { it.content.contains("tool_result") })
                        AgentModelResult.Success(AgentTestFixtures.finalEnvelope("table-done"))
                    }
                }
            }

            override suspend fun requestStop(attempt: AgentModelAttemptRef): AgentStopDispatch =
                AgentStopDispatch(accepted = false)
        }

        val loop = coordinator(
            journal = journal,
            port = port,
            catalog = FakeToolCatalog(mapOf(descriptor.toolKey to executor)),
            queues = queues,
            attemptRegistry = attemptRegistry,
            interruptActiveModelAttempt = {
                interruptCount.incrementAndGet()
                secondAttemptCancelled.complete(Unit)
                true
            }
        )

        val deferred = async { loop.execute(run, task, null, AgentModelProgressSink { }) }
        secondAttemptEntered.await()

        val ownerSetup = buildOwner(
            scope = backgroundScope,
            executor = ScriptedRunExecutor(),
            queues = queues,
            persistence = persistence,
            attemptRegistry = attemptRegistry,
            interruptActiveModelAttempt = {
                interruptCount.incrementAndGet()
                secondAttemptCancelled.complete(Unit)
                true
            }
        )
        ownerSetup.owner.admitExecution(ActiveExecution(run.runId, run.epoch, null, revision = run.revision))
        val first = ownerSetup.owner.offerInterjection(run.runId, "cmd-steer-1", "改成表格输出", "c1", task.taskId, run.revision)
            as AgentInterjectionEnqueue.Accepted
        val dup = ownerSetup.owner.offerInterjection(run.runId, "cmd-steer-1", "  改成表格输出  ", "c1", task.taskId, run.revision)
            as AgentInterjectionEnqueue.Accepted

        assertEquals(first, dup)
        assertEquals("duplicate commandId must not repeatedly preempt", 1, interruptCount.get())

        val result = deferred.await() as AgentLoopResult.Completed
        assertEquals("table-done", result.finalText)
        assertEquals("confirmed tool must not be re-executed", 1, executor.executeCount)
        assertEquals(3, modelCalls)
        assertEquals(InterjectionStatus.INCLUDED, queues.statusOf(run.runId, first.id))
    }

    /** 6. Confirmed interjection before simulated process death is recovered after restart. */
    @Test
    fun `confirmed interjection survives simulated process death via persistence recovery`() = runTest {
        val sharedPersistence = InMemoryAgentInterjectionPersistence()
        val process1Queues = AgentInterjectionQueues(persistence = sharedPersistence, wallClockMillis = { 1_000L })
        val process1 = buildOwner(
            scope = backgroundScope,
            executor = ScriptedRunExecutor().apply { suspendForever = true },
            queues = process1Queues,
            persistence = sharedPersistence
        )
        val task = createTask(process1)
        val started = process1.owner.startRun(StartAgentRun(process1.ids.nextId("cmd"), task.taskId, task.revision))
            as AgentCommandResult.Accepted
        val runId = started.runId!!
        runCurrent()

        val accepted = process1.owner.offerInterjection(
            runId = runId,
            commandId = "cmd-persist-1",
            text = "重启后别忘掉这句话",
            chatSessionId = "chat-recovery",
            taskId = task.taskId,
            expectedRunRevision = 2L
        ) as AgentInterjectionEnqueue.Accepted
        val receipt = accepted.toReceipt(runId)
        assertEquals("cmd-persist-1", receipt.commandId)
        assertEquals("chat-recovery", receipt.chatSessionId)
        assertEquals(task.taskId, receipt.taskId)

        // Simulate fresh process with brand-new empty in-memory queue registry + same durable store.
        val process2Queues = AgentInterjectionQueues(persistence = sharedPersistence, wallClockMillis = { 2_000L })
        val process2 = buildOwner(
            scope = backgroundScope,
            executor = ScriptedRunExecutor(),
            queues = process2Queues,
            persistence = sharedPersistence
        )
        val byRun = process2.owner.recoverUnappliedInterjections(runId)
        val byTask = process2.owner.unappliedInterjectionsForTask(task.taskId)
        assertEquals(1, byRun.size)
        assertEquals(byRun, byTask)
        assertEquals("重启后别忘掉这句话", byRun.single().text)
        assertEquals(InterjectionStatus.QUEUED, byRun.single().status)
        assertEquals("cmd-persist-1", byRun.single().commandId)
        assertEquals("chat-recovery", byRun.single().chatSessionId)
        assertEquals(2L, byRun.single().revision)
    }

    /** 7. Late callback / steering from old run/epoch is isolated from successor run. */
    @Test
    fun `late callback and steering from old epoch are rejected against new run`() = runTest {
        val queues = AgentInterjectionQueues(wallClockMillis = { 10L })
        val attemptRegistry = AgentActiveAttemptRegistry()
        val interrupts = AtomicInteger(0)
        val setup = buildOwner(
            scope = backgroundScope,
            executor = ScriptedRunExecutor(),
            queues = queues,
            attemptRegistry = attemptRegistry,
            interruptActiveModelAttempt = {
                interrupts.incrementAndGet()
                true
            }
        )
        setup.owner.admitExecution(ActiveExecution("run-new", epoch = 2L, job = null, revision = 1L))
        attemptRegistry.start(AgentAttemptIdentity("run-new", epoch = 2L, stepIndex = 0, attemptOrdinal = 1, attemptId = "att-2"))

        // Old epoch steering must be rejected without touching the new attempt.
        assertFalse(setup.owner.requestSteeringInterrupt("run-new", expectedEpoch = 1L))
        assertFalse(setup.owner.requestSteeringInterrupt("run-old", expectedEpoch = 1L))
        assertEquals(0, interrupts.get())

        val staleCallback = setup.owner.acceptAttemptCallback(
            AgentAttemptResultCallback(
                identity = AgentAttemptIdentity("run-new", epoch = 1L, stepIndex = 0, attemptOrdinal = 1, attemptId = "att-1"),
                result = AgentModelResult.Success("late")
            )
        )
        assertTrue(staleCallback is AgentAttemptCallbackDecision.Stale)

        // Matching run + epoch succeeds.
        assertTrue(setup.owner.requestSteeringInterrupt("run-new", expectedEpoch = 2L))
        assertEquals(1, interrupts.get())
    }

    /** 8. Mid-batch interjection keeps dispatched call intact, stops tail call, and replans. */
    @Test
    fun `mid-batch interjection stops un-dispatched calls without repeating dispatched ones`() = runTest {
        val (journal, task, run) = setupLoop(protocolMode = AgentProtocolMode.NATIVE)
        val queues = AgentInterjectionQueues(wallClockMillis = { 100L })
        val executedPaths = Collections.synchronizedList(mutableListOf<String>())
        val callOneInFlight = CompletableDeferred<Unit>()
        val releaseFirstWave = CompletableDeferred<Unit>()
        val executor = object : AgentToolExecutor {
            override val descriptor: AgentToolDescriptor = this@AgentInterjectionConcurrencyReliabilityTest.descriptor
            override suspend fun execute(command: FrozenToolCommand, context: AgentToolContext): AgentToolResult {
                val parsed = codec.parse(command.normalizedArgumentsJson) as AgentJsonParseResult.Parsed
                val path = ((parsed.value as AgentJsonValue.Obj).fields.toMap()["path"] as AgentJsonValue.Str).value
                executedPaths.add(path)
                if (path == "inputs/1") {
                    callOneInFlight.complete(Unit)
                    // Enqueue while call-4 is still waiting on Semaphore(3).
                    queues.offerEntryWithId(run.runId, "cmd-mid-batch", "别读第4个了", 10L)
                    releaseFirstWave.await()
                }
                return AgentRuntimeFixtures.successResult(summary = "read $path")
            }
        }
        var modelCalls = 0
        val port = object : AgentModelPort {
            override suspend fun infer(request: AgentModelRequest, progress: AgentModelProgressSink): AgentModelResult {
                modelCalls += 1
                return if (modelCalls == 1) {
                    AgentModelResult.Success(
                        visibleText = "",
                        turn = AgentModelTurn(
                            protocol = AgentTurnProtocol.NATIVE,
                            finish = AgentTurnFinish.TOOL_CALL,
                            calls = (1..4).map { idx ->
                                AgentTurnToolCall("call-$idx", AgentV1ToolSpecs.WORKSPACE_READ_TEXT, """{"path":"inputs/$idx"}""")
                            },
                            terminalProof = "responses:completed"
                        )
                    )
                } else {
                    assertTrue(request.messages.any { it.content.contains("别读第4个了") })
                    AgentModelResult.Success(AgentTestFixtures.finalEnvelope("replanned-after-batch"))
                }
            }

            override suspend fun requestStop(attempt: AgentModelAttemptRef): AgentStopDispatch =
                AgentStopDispatch(accepted = false)
        }
        val loop = coordinator(journal, port, FakeToolCatalog(mapOf(descriptor.toolKey to executor)), queues)
        val deferred = async { loop.execute(run, task, null, AgentModelProgressSink { }) }
        callOneInFlight.await()
        releaseFirstWave.complete(Unit)

        val result = deferred.await() as AgentLoopResult.Completed
        assertEquals("replanned-after-batch", result.finalText)
        assertEquals("call-1 must run exactly once", 1, executedPaths.count { it == "inputs/1" })
        assertFalse("call-4 waiting behind semaphore must not execute", "inputs/4" in executedPaths)
        val fourthResult = result.transcript.entries
            .filterIsInstance<AgentTranscriptEntry.ToolResult>()
            .single { it.providerCallId == "call-4" }
        val payload = ((fourthResult.result as AgentJsonValue.Obj).fields.toMap()["result"] as AgentJsonValue.Obj).fields.toMap()
        assertEquals(AgentToolResultStatus.NOT_EXECUTED.name, (payload["status"] as AgentJsonValue.Str).value)
        assertEquals(BATCH_INTERJECTED_ERROR_CODE, (payload["errorCode"] as AgentJsonValue.Str).value)
    }

    /** 9. Double-tap continue creates at most one successor run (same and distinct commandIds). */
    @Test
    fun `double-tap continue is idempotent and creates at most one successor run`() = runTest {
        val executor = ScriptedRunExecutor()
        executor.enqueue(AgentRuntimeFixtures.paused(AgentRuntimeFixtures.run(), AgentPauseReason.USER_REQUESTED))
        val setup = buildOwner(backgroundScope, executor, AgentInterjectionQueues())
        val task = createTask(setup)
        val startRes = setup.owner.startRun(StartAgentRun(setup.ids.nextId("cmd"), task.taskId, task.revision))
            as AgentCommandResult.Accepted
        runCurrent()
        val pausedRun = setup.journal.readRun(startRes.runId!!)!!.run
        assertEquals(AgentRunState.PAUSED, pausedRun.state)
        val taskRev = setup.journal.readTask(task.taskId)!!.revision

        val cmdA = ContinueAgentTask("cmd-continue-a", task.taskId, taskRev)
        val cmdB = ContinueAgentTask("cmd-continue-b", task.taskId, taskRev)
        val r1 = setup.owner.continueTask(cmdA) as AgentCommandResult.Accepted
        val r1Replay = setup.owner.continueTask(cmdA) as AgentCommandResult.Accepted
        val r2 = setup.owner.continueTask(cmdB) as AgentCommandResult.Rejected

        assertFalse(r1.idempotentReplay)
        assertTrue(r1Replay.idempotentReplay)
        assertEquals(r1.runId, r1Replay.runId)
        assertEquals(AgentErrorCodes.COMMAND_REVISION_CONFLICT, r2.error.code)
        assertEquals(2L, setup.journal.readRun(r1.runId!!)!!.run.runOrdinal)
    }

    private data class OwnerSetup(
        val owner: AgentRunOwner,
        val journal: InMemoryAgentJournal,
        val ids: SequentialAgentIdGenerator
    )

    private fun buildOwner(
        scope: kotlinx.coroutines.CoroutineScope,
        executor: AgentRunExecutor,
        queues: AgentInterjectionQueues,
        persistence: AgentInterjectionPersistence? = null,
        attemptRegistry: AgentActiveAttemptRegistry = AgentActiveAttemptRegistry(),
        interruptActiveModelAttempt: ((String) -> Boolean)? = null,
        onUnsettled: ((String, InterjectionTerminalClosure) -> Unit)? = null
    ): OwnerSetup {
        val journal = InMemoryAgentJournal()
        val localIds = SequentialAgentIdGenerator("own")
        val owner = AgentRunOwner(
            journal = journal,
            ledger = journal,
            taskReader = journal,
            questionReader = journal,
            approvalReader = journal,
            toolLedger = journal,
            toolAuthorization = JournalToolAuthorization(journal),
            specProvider = FixedRunSpecProvider(),
            executor = executor,
            processor = AgentCommandProcessor(scope),
            clock = clock,
            wallClockMillis = { clock.nowMillis() },
            ids = localIds,
            scope = scope,
            attemptRegistry = attemptRegistry,
            interjectionQueues = queues,
            interjectionPersistence = persistence,
            interruptActiveModelAttempt = interruptActiveModelAttempt,
            onUnsettledInterjections = onUnsettled
        )
        return OwnerSetup(owner, journal, localIds)
    }

    private suspend fun createTask(setup: OwnerSetup): AgentTask {
        val res = setup.owner.createTask(
            CreateAgentTask(
                commandId = setup.ids.nextId("cmd"),
                goal = "finish task",
                displayTitle = "task",
                modelBinding = AgentRuntimeFixtures.binding(),
                policy = AgentRunPolicy(),
                budget = AgentBudget()
            )
        )
        check(res is AgentCommandResult.Accepted)
        return setup.journal.allTasks().last()
    }

    private class CountingSimpleExecutor(override val descriptor: AgentToolDescriptor) : AgentToolExecutor {
        var executeCount = 0
        override suspend fun execute(command: FrozenToolCommand, context: AgentToolContext): AgentToolResult {
            executeCount += 1
            return AgentRuntimeFixtures.successResult(summary = "ok")
        }
    }

    private fun coordinator(
        journal: InMemoryAgentJournal,
        port: AgentModelPort,
        catalog: FakeToolCatalog,
        queues: AgentInterjectionQueues,
        attemptRegistry: AgentActiveAttemptRegistry = AgentActiveAttemptRegistry(),
        interruptActiveModelAttempt: ((String) -> Boolean)? = null
    ): AgentPromptedLoopCoordinator = AgentPromptedLoopCoordinator(
        decoderFactory = { keys -> PromptedV1TurnDecoder(PromptedV1Decoder({ keys }, codec)) },
        serializer = AgentPromptedTranscriptSerializer(codec),
        systemPromptBuilder = AgentPromptedSystemPromptBuilder(),
        catalogProvider = { _, _ -> catalog },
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
        attemptRegistry = attemptRegistry,
        interjectionQueues = queues,
        interruptActiveModelAttempt = interruptActiveModelAttempt
    )

    private suspend fun setupLoop(
        protocolMode: AgentProtocolMode = AgentProtocolMode.PROMPTED_V1
    ): Triple<InMemoryAgentJournal, AgentTask, AgentRun> {
        val journal = InMemoryAgentJournal()
        val task = AgentTestFixtures.task().copy(goal = "finish task")
        journal.commit(CreateTaskTransition(ids.nextId("cmd"), task))
        val run = AgentTestFixtures.run(taskId = task.taskId, state = AgentRunState.RUNNING).copy(
            modelBinding = AgentTestFixtures.binding().copy(protocolMode = protocolMode),
            budget = AgentBudget()
        )
        journal.commit(CreateRunTransition(ids.nextId("cmd"), run, task.revision, AgentDisplayStatus.RUNNING))
        return Triple(journal, task, run)
    }
}
