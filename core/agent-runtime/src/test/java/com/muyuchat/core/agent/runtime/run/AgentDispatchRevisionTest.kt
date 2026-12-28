package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentBudget
import com.muyuchat.core.agent.contract.AgentCommandResult
import com.muyuchat.core.agent.contract.AgentDisplayStatus
import com.muyuchat.core.agent.contract.AgentErrorCodes
import com.muyuchat.core.agent.contract.AgentEventTypes
import com.muyuchat.core.agent.contract.AgentJournal
import com.muyuchat.core.agent.contract.AgentModelAttemptRef
import com.muyuchat.core.agent.contract.AgentModelPort
import com.muyuchat.core.agent.contract.AgentModelProgressSink
import com.muyuchat.core.agent.contract.AgentModelRequest
import com.muyuchat.core.agent.contract.AgentModelResult
import com.muyuchat.core.agent.contract.AgentModelTurn
import com.muyuchat.core.agent.contract.AgentProtocolMode
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentRunPolicy
import com.muyuchat.core.agent.contract.AgentRunSnapshot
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
import com.muyuchat.core.agent.contract.CancelAgentRun
import com.muyuchat.core.agent.contract.CreateAgentTask
import com.muyuchat.core.agent.contract.CreateRunTransition
import com.muyuchat.core.agent.contract.CreateTaskTransition
import com.muyuchat.core.agent.contract.FrozenToolCommand
import com.muyuchat.core.agent.contract.StartAgentRun
import com.muyuchat.core.agent.contract.ToolInvocationStatus
import com.muyuchat.core.agent.runtime.context.AgentContextAssembler
import com.muyuchat.core.agent.runtime.journal.AgentToolInvocationLedger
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
import com.muyuchat.core.agent.runtime.testing.QueueModelPort
import com.muyuchat.core.agent.runtime.testing.RecordingFrozenCommandHook
import com.muyuchat.core.agent.runtime.validation.AgentV1ToolSpecs
import com.muyuchat.core.agent.runtime.validation.SupportedToolSchemaValidator
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies revision classification, benign forward advance vs regression blocking, epoch/state/
 * interjection enforcement, single-call and batch safety, recovery duplicate side-effect blocking,
 * and monotonic single-terminal journal semantics.
 */
class AgentDispatchRevisionTest {

    private val codec = StrictAgentJsonCodec()
    private val validator = SupportedToolSchemaValidator()
    private val clock = ManualAgentMonotonicClock()
    private val ids = SequentialAgentIdGenerator("rev")

    @Test
    fun exactRevisionAllowedAndClassifiedAsExact() = runTest {
        val recorded = mutableListOf<Triple<UnifiedRevisionCheckStatus, Long, Long>>()
        val guard = AgentUnifiedDispatchGuard(
            interjectionQueues = AgentInterjectionQueues(wallClockMillis = { 10L }),
            guiGuard = AgentLoopGuiGuard(codec),
            codec = codec,
            onRevisionCheck = { _, status, liveRev, expRev ->
                recorded += Triple(status, liveRev, expRev)
            }
        )
        val live = runningRun(revision = 5L, epoch = 2L)
        assertEquals(UnifiedRevisionCheckStatus.EXACT, guard.classifyRevision(5L, 5L))
        assertTrue(guard.isRevisionValid(live, expectedRevision = 5L))

        val decision = guard.checkPreDispatch(requestFor(live, expectedRevision = 5L, expectedEpoch = 2L)) { live }
        assertEquals(UnifiedPreDispatchDecision.Allow, decision)
        assertEquals(listOf(Triple(UnifiedRevisionCheckStatus.EXACT, 5L, 5L)), recorded)
    }

    @Test
    fun benignRevisionAdvanceAllowedWhenIdentityEpochAndRunningMatch() = runTest {
        val recorded = mutableListOf<UnifiedRevisionCheckStatus>()
        val guard = AgentUnifiedDispatchGuard(
            interjectionQueues = AgentInterjectionQueues(wallClockMillis = { 10L }),
            guiGuard = AgentLoopGuiGuard(codec),
            codec = codec,
            onRevisionCheck = { _, status, _, _ -> recorded += status }
        )
        val live = runningRun(revision = 8L, epoch = 3L)
        assertEquals(UnifiedRevisionCheckStatus.BENIGN_ADVANCE, guard.classifyRevision(8L, 5L))
        assertTrue(guard.isRevisionValid(live, expectedRevision = 5L, allowBenignRevisionAdvance = true))
        assertFalse(guard.isRevisionValid(live, expectedRevision = 5L, allowBenignRevisionAdvance = false))

        val allowed = guard.checkPreDispatch(
            requestFor(live, expectedRevision = 5L, expectedEpoch = 3L, allowBenignRevisionAdvance = true)
        ) { live }
        assertEquals(UnifiedPreDispatchDecision.Allow, allowed)

        val blocked = guard.checkPreDispatch(
            requestFor(live, expectedRevision = 5L, expectedEpoch = 3L, allowBenignRevisionAdvance = false)
        ) { live }
        assertTrue(blocked is UnifiedPreDispatchDecision.Block)
        assertEquals(
            UnifiedDispatchBlockReason.RUN_STALE_REVISION,
            (blocked as UnifiedPreDispatchDecision.Block).reason
        )
        assertEquals(
            listOf(UnifiedRevisionCheckStatus.BENIGN_ADVANCE, UnifiedRevisionCheckStatus.BENIGN_ADVANCE),
            recorded
        )
    }

    @Test
    fun revisionRegressionBlockedWithRunStaleRevisionAndTelemetry() = runTest {
        val recorded = mutableListOf<UnifiedRevisionCheckStatus>()
        val guard = AgentUnifiedDispatchGuard(
            interjectionQueues = AgentInterjectionQueues(wallClockMillis = { 10L }),
            guiGuard = AgentLoopGuiGuard(codec),
            codec = codec,
            onRevisionCheck = { _, status, _, _ -> recorded += status }
        )
        val live = runningRun(revision = 4L, epoch = 2L)
        assertEquals(UnifiedRevisionCheckStatus.REGRESSED_BLOCK, guard.classifyRevision(4L, 5L))
        assertFalse(guard.isRevisionValid(live, expectedRevision = 5L, allowBenignRevisionAdvance = true))

        val blocked = guard.checkPreDispatch(
            requestFor(live, expectedRevision = 5L, expectedEpoch = 2L, allowBenignRevisionAdvance = true)
        ) { live }
        assertTrue(blocked is UnifiedPreDispatchDecision.Block)
        blocked as UnifiedPreDispatchDecision.Block
        assertEquals(UnifiedDispatchBlockReason.RUN_STALE_REVISION, blocked.reason)
        assertEquals(AgentErrorCodes.COMMAND_REVISION_CONFLICT, blocked.errorCode)
        assertEquals(listOf(UnifiedRevisionCheckStatus.REGRESSED_BLOCK), recorded)
    }

    @Test
    fun mismatchedEpochAlwaysBlockedEvenOnBenignRevisionAdvance() = runTest {
        val guard = AgentUnifiedDispatchGuard(
            interjectionQueues = AgentInterjectionQueues(wallClockMillis = { 10L }),
            guiGuard = AgentLoopGuiGuard(codec),
            codec = codec
        )
        val live = runningRun(revision = 9L, epoch = 4L)
        val blocked = guard.checkPreDispatch(
            requestFor(live, expectedRevision = 5L, expectedEpoch = 3L, allowBenignRevisionAdvance = true)
        ) { live }
        assertTrue(blocked is UnifiedPreDispatchDecision.Block)
        assertEquals(
            UnifiedDispatchBlockReason.RUN_IDENTITY_MISMATCH,
            (blocked as UnifiedPreDispatchDecision.Block).reason
        )
    }

    @Test
    fun nonRunningStateAlwaysBlockedEvenOnBenignRevisionAdvance() = runTest {
        val guard = AgentUnifiedDispatchGuard(
            interjectionQueues = AgentInterjectionQueues(wallClockMillis = { 10L }),
            guiGuard = AgentLoopGuiGuard(codec),
            codec = codec
        )
        val nonRunningStates = listOf(
            AgentRunState.PAUSED,
            AgentRunState.STOPPING,
            AgentRunState.PAUSING,
            AgentRunState.CANCELLED,
            AgentRunState.FAILED,
            AgentRunState.WAITING_APPROVAL,
            AgentRunState.WAITING_USER,
            AgentRunState.NEEDS_REVIEW
        )
        for (state in nonRunningStates) {
            val live = runningRun(revision = 10L, epoch = 2L).copy(state = state)
            val blocked = guard.checkPreDispatch(
                requestFor(live, expectedRevision = 5L, expectedEpoch = 2L)
            ) { live }
            assertTrue("expected state=$state to block", blocked is UnifiedPreDispatchDecision.Block)
            assertEquals(
                "state=$state",
                UnifiedDispatchBlockReason.RUN_NOT_DISPATCHABLE,
                (blocked as UnifiedPreDispatchDecision.Block).reason
            )
        }
    }

    @Test
    fun pendingInterjectionAlwaysBlockedEvenOnBenignRevisionAdvance() = runTest {
        val queues = AgentInterjectionQueues(wallClockMillis = { 10L })
        val guard = AgentUnifiedDispatchGuard(queues, AgentLoopGuiGuard(codec), codec)
        val live = runningRun(revision = 9L, epoch = 2L)
        queues.enqueue(live.runId, "stop now", atMillis = 12L)
        val blocked = guard.checkPreDispatch(
            requestFor(live, expectedRevision = 5L, expectedEpoch = 2L)
        ) { live }
        assertTrue(blocked is UnifiedPreDispatchDecision.Block)
        assertEquals(
            UnifiedDispatchBlockReason.INTERJECTED_BEFORE_DISPATCH,
            (blocked as UnifiedPreDispatchDecision.Block).reason
        )
    }

    @Test
    fun toolCallHandlingBenignAdvanceDispatchesAndRegressedRevisionPausesCleanly() = runTest {
        val descriptor = readDescriptor()
        // Case A: benign revision advance still allows execution when epoch & RUNNING match.
        val execCallsA = AtomicInteger(0)
        val (baseA, taskA, runA) = setupLoopRun()
        val journalA = TransformReadRunJournal(baseA) { live ->
            live.copy(revision = live.revision + 2L)
        }
        val portA = QueueModelPort(
            mutableListOf(
                AgentModelResult.Success(
                    """{"protocol":"mca.agent.v1","kind":"tool","call":{"name":"${descriptor.toolKey}","arguments":{"path":"inputs/a.txt"}}}"""
                ),
                AgentModelResult.Success(AgentTestFixtures.finalEnvelope("ok-after-benign-advance"))
            )
        )
        val resultA = coordinator(
            journal = journalA,
            ledger = baseA,
            port = portA,
            executor = countingExecutor(descriptor, execCallsA)
        ).execute(runA, taskA, null) { }
        assertTrue("expected Completed, got $resultA", resultA is AgentLoopResult.Completed)
        assertEquals(1, execCallsA.get())

        // Case B: journal regression blocks BEFORE executor and closes ledger row without crashing.
        val execCallsB = AtomicInteger(0)
        val (baseB, taskB, runB) = setupLoopRun()
        val journalB = TransformReadRunJournal(baseB) { live ->
            live.copy(revision = (live.revision - 1L).coerceAtLeast(0L))
        }
        val portB = QueueModelPort(
            mutableListOf(
                AgentModelResult.Success(
                    """{"protocol":"mca.agent.v1","kind":"tool","call":{"name":"${descriptor.toolKey}","arguments":{"path":"inputs/a.txt"}}}"""
                )
            )
        )
        val resultB = coordinator(
            journal = journalB,
            ledger = baseB,
            port = portB,
            executor = countingExecutor(descriptor, execCallsB)
        ).execute(runB, taskB, null) { }
        assertTrue("expected Paused, got $resultB", resultB is AgentLoopResult.Paused)
        assertEquals(AgentErrorCodes.COMMAND_REVISION_CONFLICT, (resultB as AgentLoopResult.Paused).error?.code)
        assertEquals(0, execCallsB.get())
        val invocationsB = baseB.readRun(runB.runId)!!.steps
            .mapNotNull { it.invocationId }
            .mapNotNull { baseB.readInvocation(it) }
        assertEquals(1, invocationsB.size)
        assertEquals(ToolInvocationStatus.NOT_EXECUTED, invocationsB.single().status)
        assertTrue(
            "regressed run must not receive a spurious TOOL_RESULT event",
            baseB.allEvents(runB.runId).none { it.type == AgentEventTypes.TOOL_RESULT }
        )
    }

    @Test
    fun batchExecutionRegressedRevisionAndOldEpochBlockBeforeExecutorWithoutCorruptingJournal() = runTest {
        val descriptor = readDescriptor()
        val cases = listOf(
            "regression" to { live: AgentRun -> live.copy(revision = (live.revision - 1L).coerceAtLeast(0L)) },
            "old_epoch" to { live: AgentRun -> live.copy(epoch = live.epoch + 1L) }
        )
        val expectedCodes = mapOf(
            "regression" to AgentErrorCodes.COMMAND_REVISION_CONFLICT,
            "old_epoch" to AgentErrorCodes.INTERNAL_INVARIANT
        )
        for ((label, transform) in cases) {
            val execCalls = AtomicInteger(0)
            val (base, task, run) = setupLoopRun(protocolMode = AgentProtocolMode.NATIVE)
            val journal = TransformReadRunJournal(base, transform)
            val turn = AgentModelTurn(
                protocol = AgentTurnProtocol.NATIVE,
                finish = AgentTurnFinish.TOOL_CALL,
                calls = listOf(
                    AgentTurnToolCall("c1", descriptor.toolKey, """{"path":"inputs/1.txt"}"""),
                    AgentTurnToolCall("c2", descriptor.toolKey, """{"path":"inputs/2.txt"}""")
                ),
                terminalProof = "responses:completed"
            )
            val port = QueueModelPort(mutableListOf(AgentModelResult.Success(visibleText = "", turn = turn)))
            val result = coordinator(
                journal = journal,
                ledger = base,
                port = port,
                executor = countingExecutor(descriptor, execCalls)
            ).execute(run, task, null) { }
            assertTrue("$label: expected Paused, got $result", result is AgentLoopResult.Paused)
            assertEquals("$label: errorCode", expectedCodes[label], (result as AgentLoopResult.Paused).error?.code)
            assertEquals("$label: executor must never run", 0, execCalls.get())
            val seqs = base.allEvents(run.runId).map { it.sequence }
            assertEquals("$label: journal sequences must be monotonic", seqs.sorted().distinct(), seqs)
        }
    }

    @Test
    fun journalMonotonicityAndSingleTerminalWriteThroughOwner() = runTest {
        val journal = InMemoryAgentJournal()
        val queues = AgentInterjectionQueues(wallClockMillis = { 10L })
        val entered = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val port = object : AgentModelPort {
            override suspend fun infer(
                request: AgentModelRequest,
                progress: AgentModelProgressSink
            ): AgentModelResult {
                entered.complete(Unit)
                gate.await()
                return AgentModelResult.Cancelled()
            }

            override suspend fun requestStop(attempt: AgentModelAttemptRef): AgentStopDispatch =
                AgentStopDispatch(accepted = false)
        }
        val loop = AgentPromptedLoopCoordinator(
            decoderFactory = { keys -> PromptedV1TurnDecoder(PromptedV1Decoder({ keys }, codec)) },
            serializer = AgentPromptedTranscriptSerializer(codec),
            systemPromptBuilder = AgentPromptedSystemPromptBuilder(),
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
            interjectionQueues = queues,
            directExecutionOutcomeHook = { ctx ->
                val r = ctx.emitEvent(ctx.run, "route.direct_l2", "step0", "inv-term-0")
                AgentDirectExecutionOutcome.EscalateToModel(
                    AgentExecutionHandoff(
                        run = r,
                        spent = ctx.spent.copy(toolInvocations = 1),
                        entries = emptyList(),
                        nextStepIndex = 1,
                        reason = "escalate_for_cancel"
                    )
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
            scope = backgroundScope,
            interjectionQueues = queues
        )
        val created = owner.createTask(
            CreateAgentTask(
                commandId = ids.nextId("cmd"),
                goal = "single terminal write",
                displayTitle = "single terminal",
                modelBinding = AgentRuntimeFixtures.binding(),
                policy = AgentRunPolicy(),
                budget = AgentBudget()
            )
        )
        assertTrue(created is AgentCommandResult.Accepted)
        val task = journal.allTasks().last()
        val started = owner.startRun(
            StartAgentRun(ids.nextId("cmd"), task.taskId, task.revision)
        ) as AgentCommandResult.Accepted
        val runId = started.runId!!
        runCurrent()
        entered.await()
        val live = journal.readRun(runId)!!.run
        assertTrue(owner.requestCancel(CancelAgentRun(ids.nextId("cmd"), runId, live.revision)) is AgentCommandResult.Accepted)
        gate.complete(Unit)
        runCurrent()
        val finalRun = journal.readRun(runId)!!.run
        assertEquals(AgentRunState.CANCELLED, finalRun.state)
        val events = journal.allEvents(runId)
        val seqs = events.map { it.sequence }
        assertEquals(seqs.sorted().distinct(), seqs)
        assertEquals(1, events.count { it.type == AgentEventTypes.RUN_TERMINAL })
    }

    @Test
    fun processRecoveryBlocksDuplicateSideEffectAndRejectsOldEpoch() = runTest {
        val guard = AgentUnifiedDispatchGuard(
            interjectionQueues = AgentInterjectionQueues(wallClockMillis = { 10L }),
            guiGuard = AgentLoopGuiGuard(codec),
            codec = codec
        )
        val live = runningRun(revision = 7L, epoch = 2L)
        guard.recordPostDispatch(
            runId = live.runId,
            toolKey = "device.tap",
            normalizedArgumentsJson = """{"x":10}""",
            result = AgentToolResult(
                status = AgentToolResultStatus.UNKNOWN,
                summary = "timed out mid-tap",
                dataJson = """{"pageSignature":"checkout"}""",
                possibleSideEffects = true
            ),
            sideEffecting = true,
            preDispatchPageSignature = "checkout"
        )
        val dup = guard.checkPreDispatch(
            requestFor(live, expectedRevision = 7L, expectedEpoch = 2L, toolKey = "device.tap", args = """{"x":10}""", sideEffecting = true)
        ) { live }
        assertEquals(UnifiedDispatchBlockReason.DUPLICATE_SIDE_EFFECT, (dup as UnifiedPreDispatchDecision.Block).reason)

        val oldEpoch = guard.checkPreDispatch(
            requestFor(live, expectedRevision = 7L, expectedEpoch = 1L, toolKey = "device.tap", args = """{"x":20}""", sideEffecting = true)
        ) { live }
        assertEquals(UnifiedDispatchBlockReason.RUN_IDENTITY_MISMATCH, (oldEpoch as UnifiedPreDispatchDecision.Block).reason)
    }

    @Test
    fun screenReadAndScrollNeverBlockedAsDuplicateSideEffect() = runTest {
        val guard = AgentUnifiedDispatchGuard(
            interjectionQueues = AgentInterjectionQueues(wallClockMillis = { 10L }),
            guiGuard = AgentLoopGuiGuard(codec),
            codec = codec
        )
        val live = runningRun(revision = 3L, epoch = 1L)
        for (args in listOf("""{"action":"read"}""", """{"action":"see"}""", """{"action":"scroll","forward":true}""")) {
            guard.recordPostDispatch(
                runId = live.runId,
                toolKey = "device.screen",
                normalizedArgumentsJson = args,
                result = AgentToolResult(AgentToolResultStatus.SUCCEEDED, "ok", "{}"),
                sideEffecting = true
            )
            val second = guard.checkPreDispatch(
                requestFor(live, expectedRevision = 3L, expectedEpoch = 1L, toolKey = "device.screen", args = args, sideEffecting = true)
            ) { live }
            assertEquals("action $args must stay repeatable", UnifiedPreDispatchDecision.Allow, second)
        }
    }

    @Test
    fun onRevisionCheckCancellationExceptionIsNeverSwallowed() = runTest {
        val guard = AgentUnifiedDispatchGuard(
            interjectionQueues = AgentInterjectionQueues(wallClockMillis = { 10L }),
            guiGuard = AgentLoopGuiGuard(codec),
            codec = codec,
            onRevisionCheck = { _, _, _, _ -> throw CancellationException("cancelled") }
        )
        val live = runningRun(revision = 5L, epoch = 1L)
        var propagated = false
        try {
            guard.checkPreDispatch(requestFor(live, expectedRevision = 5L, expectedEpoch = 1L)) { live }
        } catch (_: CancellationException) {
            propagated = true
        }
        assertTrue(propagated)
    }

    private fun runningRun(revision: Long, epoch: Long): AgentRun =
        AgentRuntimeFixtures.run(state = AgentRunState.RUNNING).copy(
            revision = revision,
            lastSequence = revision,
            epoch = epoch
        )

    private fun requestFor(
        live: AgentRun,
        expectedRevision: Long,
        expectedEpoch: Long?,
        toolKey: String = "device.screen",
        args: String = "{}",
        sideEffecting: Boolean = false,
        allowBenignRevisionAdvance: Boolean = true
    ): UnifiedPreDispatchRequest = UnifiedPreDispatchRequest(
        runId = live.runId,
        taskId = live.taskId,
        expectedRevision = expectedRevision,
        toolKey = toolKey,
        normalizedArgumentsJson = args,
        sideEffecting = sideEffecting,
        expectedEpoch = expectedEpoch,
        allowBenignRevisionAdvance = allowBenignRevisionAdvance
    )

    private fun readDescriptor(): AgentToolDescriptor =
        AgentV1ToolSpecs.descriptor(AgentV1ToolSpecs.WORKSPACE_READ_TEXT, validator)

    private fun countingExecutor(descriptor: AgentToolDescriptor, counter: AtomicInteger): AgentToolExecutor =
        object : AgentToolExecutor {
            override val descriptor: AgentToolDescriptor = descriptor
            override suspend fun execute(command: FrozenToolCommand, context: AgentToolContext): AgentToolResult {
                counter.incrementAndGet()
                return AgentRuntimeFixtures.successResult(summary = "read ok", dataJson = """{"content":"ok"}""")
            }
        }

    private suspend fun setupLoopRun(
        protocolMode: AgentProtocolMode = AgentProtocolMode.PROMPTED_V1
    ): Triple<InMemoryAgentJournal, AgentTask, AgentRun> {
        val journal = InMemoryAgentJournal()
        val task = AgentRuntimeFixtures.task()
        journal.commit(CreateTaskTransition(ids.nextId("cmd"), task))
        val run = AgentRuntimeFixtures.run(state = AgentRunState.RUNNING, budget = AgentBudget()).copy(
            modelBinding = AgentRuntimeFixtures.binding().copy(protocolMode = protocolMode)
        )
        journal.commit(CreateRunTransition(ids.nextId("cmd"), run, task.revision, AgentDisplayStatus.RUNNING))
        return Triple(journal, task, run)
    }

    private fun coordinator(
        journal: AgentJournal,
        ledger: AgentToolInvocationLedger,
        port: AgentModelPort,
        executor: AgentToolExecutor
    ): AgentPromptedLoopCoordinator = AgentPromptedLoopCoordinator(
        decoderFactory = { keys -> PromptedV1TurnDecoder(PromptedV1Decoder({ keys }, codec)) },
        serializer = AgentPromptedTranscriptSerializer(codec),
        systemPromptBuilder = AgentPromptedSystemPromptBuilder(),
        catalogProvider = { _, _ -> FakeToolCatalog(mapOf(executor.descriptor.toolKey to executor)) },
        schemaValidator = validator,
        journal = journal,
        toolLedger = ledger,
        modelPort = port,
        budgetPolicy = AgentBudgetPolicy(clock),
        contextAssembler = AgentContextAssembler(
            AgentPromptedTranscriptSerializer(codec),
            nativeSerializer = AgentNativeTranscriptSerializer(codec),
            codec = codec
        ),
        commandHook = RecordingFrozenCommandHook(ledger = ledger),
        artifactVerifier = FakeArtifactVerifier(),
        ids = ids,
        clock = clock
    )

    private class TransformReadRunJournal(
        private val delegate: InMemoryAgentJournal,
        private val transform: (AgentRun) -> AgentRun
    ) : AgentJournal by delegate {
        override suspend fun readRun(runId: String): AgentRunSnapshot? =
            delegate.readRun(runId)?.let { snapshot -> snapshot.copy(run = transform(snapshot.run)) }
    }
}
