package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentBudget
import com.muyuchat.core.agent.contract.AgentDataClass
import com.muyuchat.core.agent.contract.AgentDisplayStatus
import com.muyuchat.core.agent.contract.AgentModelAttemptRef
import com.muyuchat.core.agent.contract.AgentModelBinding
import com.muyuchat.core.agent.contract.AgentModelPort
import com.muyuchat.core.agent.contract.AgentModelProgressSink
import com.muyuchat.core.agent.contract.AgentModelRequest
import com.muyuchat.core.agent.contract.AgentModelResult
import com.muyuchat.core.agent.contract.AgentPauseReason
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.core.agent.contract.AgentStopDispatch
import com.muyuchat.core.agent.contract.AgentTask
import com.muyuchat.core.agent.contract.AgentToolContext
import com.muyuchat.core.agent.contract.AgentToolDescriptor
import com.muyuchat.core.agent.contract.AgentToolExecutor
import com.muyuchat.core.agent.contract.AgentToolResult
import com.muyuchat.core.agent.contract.AgentToolResultStatus
import com.muyuchat.core.agent.contract.AgentToolSideEffect
import com.muyuchat.core.agent.contract.CreateRunTransition
import com.muyuchat.core.agent.contract.CreateTaskTransition
import com.muyuchat.core.agent.contract.FrozenToolCommand
import com.muyuchat.core.agent.runtime.AgentJsonValue
import com.muyuchat.core.agent.runtime.AgentSchemaValidation
import com.muyuchat.core.agent.runtime.AgentTranscriptEntry
import com.muyuchat.core.agent.runtime.context.AgentContextAssembler
import com.muyuchat.core.agent.runtime.journal.InMemoryAgentJournal
import com.muyuchat.core.agent.runtime.protocol.AgentNativeTranscriptSerializer
import com.muyuchat.core.agent.runtime.protocol.AgentPromptedSystemPromptBuilder
import com.muyuchat.core.agent.runtime.protocol.AgentPromptedTranscriptSerializer
import com.muyuchat.core.agent.runtime.protocol.PromptedV1Decoder
import com.muyuchat.core.agent.runtime.protocol.PromptedV1TurnDecoder
import com.muyuchat.core.agent.runtime.protocol.StrictAgentJsonCodec
import com.muyuchat.core.agent.runtime.testing.AgentTestFixtures
import com.muyuchat.core.agent.runtime.testing.FakeArtifactVerifier
import com.muyuchat.core.agent.runtime.testing.FakeToolCatalog
import com.muyuchat.core.agent.runtime.testing.FixedRunSpecProvider
import com.muyuchat.core.agent.runtime.testing.JournalToolAuthorization
import com.muyuchat.core.agent.runtime.testing.RecordingFrozenCommandHook
import com.muyuchat.core.agent.runtime.testing.ScriptedRunExecutor
import com.muyuchat.core.agent.runtime.validation.SupportedToolSchemaValidator
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic V2.3 tests (ZERO sleep/delay):
 * - unified dispatch guard across L1/L3 conditions,
 * - three-tier verification semantics for flat and nested `data.*` envelopes,
 * - all 9 `GuiControlDirective` outcomes and escalation paths,
 * - classified interjection cold-start recovery and idempotent restore.
 */
class AgentV23UnifiedBoundaryAndRecoveryTest {

    private val codec = StrictAgentJsonCodec()
    private val validator = SupportedToolSchemaValidator()
    private val clock = ManualAgentMonotonicClock()
    private val ids = SequentialAgentIdGenerator("v23")
    private val screenDescriptor = buildScreenDescriptor()

    @Test
    fun unifiedDispatchGuardBlocksStaleRevisionPausedSessionInterjectionAndDuplicateSideEffects() = runTest {
        val queues = AgentInterjectionQueues(wallClockMillis = { 10L })
        val guiGuard = AgentLoopGuiGuard(codec)
        val guard = AgentUnifiedDispatchGuard(queues, guiGuard, codec)
        val baseRun = AgentTestFixtures.run(taskId = "task-1", state = AgentRunState.RUNNING).copy(revision = 5L)

        fun req(
            rev: Long = 5L,
            args: String = """{"action":"tap","target":"pay"}""",
            sideEffecting: Boolean = true,
            chatSessionId: String? = null,
            expectedSessionId: String? = null
        ) = UnifiedPreDispatchRequest(
            runId = baseRun.runId,
            taskId = baseRun.taskId,
            expectedRevision = rev,
            toolKey = screenDescriptor.toolKey,
            normalizedArgumentsJson = args,
            sideEffecting = sideEffecting,
            chatSessionId = chatSessionId,
            expectedRunChatSessionId = expectedSessionId
        )

        val sessionMismatch = guard.checkPreDispatch(req(chatSessionId = "s2", expectedSessionId = "s1")) { baseRun }
        assertEquals(UnifiedDispatchBlockReason.RUN_IDENTITY_MISMATCH, (sessionMismatch as UnifiedPreDispatchDecision.Block).reason)

        val staleRev = guard.checkPreDispatch(req(rev = 6L)) { baseRun }
        assertEquals(UnifiedDispatchBlockReason.RUN_STALE_REVISION, (staleRev as UnifiedPreDispatchDecision.Block).reason)

        val paused = guard.checkPreDispatch(req()) { baseRun.copy(state = AgentRunState.PAUSED) }
        assertEquals(UnifiedDispatchBlockReason.RUN_NOT_DISPATCHABLE, (paused as UnifiedPreDispatchDecision.Block).reason)

        queues.offerEntryWithMetadata(baseRun.runId, "cmd-ij", "stop tap", 12L, taskId = baseRun.taskId)
        val interjected = guard.checkPreDispatch(req()) { baseRun }
        assertEquals(UnifiedDispatchBlockReason.INTERJECTED_BEFORE_DISPATCH, (interjected as UnifiedPreDispatchDecision.Block).reason)
        queues.drain(baseRun.runId)

        assertEquals(UnifiedPreDispatchDecision.Allow, guard.checkPreDispatch(req()) { baseRun })
        val post = guard.recordPostDispatch(
            runId = baseRun.runId,
            toolKey = screenDescriptor.toolKey,
            normalizedArgumentsJson = """{"action":"tap","target":"pay"}""",
            result = AgentToolResult(
                status = AgentToolResultStatus.SUCCEEDED,
                summary = "ok",
                dataJson = envelopeData("""{"guiOutcome":"SATISFIED","pageSignature":"pay-v1"}""")
            ),
            sideEffecting = true,
            preDispatchPageSignature = null
        )
        assertEquals(AgentTaskVerificationStatus.VERIFIED, post.verificationReport.status)

        assertEquals(UnifiedPreDispatchDecision.Allow, guard.checkPreDispatch(req()) { baseRun })
        guard.recordPostDispatch(
            runId = baseRun.runId,
            toolKey = screenDescriptor.toolKey,
            normalizedArgumentsJson = """{"target":"pay","action":"tap"}""",
            result = AgentToolResult(
                status = AgentToolResultStatus.SUCCEEDED,
                summary = "ok",
                dataJson = envelopeData("""{"guiOutcome":"SATISFIED","pageSignature":"pay-v1"}""")
            ),
            sideEffecting = true
        )
        val dup = guard.checkPreDispatch(req(args = """{"target":"pay","action":"tap"}""")) { baseRun }
        assertEquals(UnifiedDispatchBlockReason.DUPLICATE_SIDE_EFFECT, (dup as UnifiedPreDispatchDecision.Block).reason)

        guard.recordPostDispatch(
            runId = baseRun.runId,
            toolKey = screenDescriptor.toolKey,
            normalizedArgumentsJson = """{"action":"tap","target":"other"}""",
            result = AgentToolResult(
                status = AgentToolResultStatus.SUCCEEDED,
                summary = "stale",
                dataJson = envelopeData("""{"guiOutcome":"STALE_SCREEN","pageSignature":"pay-v2"}""")
            ),
            sideEffecting = true
        )
        val staleScreen = guard.checkPreDispatch(req(args = """{"action":"input","target":"code"}""")) { baseRun }
        assertEquals(UnifiedDispatchBlockReason.GUI_STALE_SCREEN_BLOCKED, (staleScreen as UnifiedPreDispatchDecision.Block).reason)
    }

    @Test
    fun taskVerificationEvaluatorRejectsFakeSuccessForFlatAndNestedEnvelopes() {
        fun eval(
            toolKey: String = "device.virtual_screen",
            status: AgentToolResultStatus = AgentToolResultStatus.SUCCEEDED,
            dataJson: String?,
            expected: String? = null,
            requireForeground: Boolean = false
        ) = AgentTaskVerificationEvaluator.evaluateToolOutcome(toolKey, AgentToolResult(status, "msg", dataJson = dataJson), expected, requireForeground, codec)

        assertEquals(AgentTaskVerificationStatus.UNSATISFIED, eval(dataJson = envelopeData("""{"hostsTasks":false,"guiOutcome":"SATISFIED"}""")).status)
        assertEquals("virtual_screen_cannot_host_tasks", eval(dataJson = envelopeData("""{"hostsTasks":false}""")).reasonCode)
        assertEquals(AgentTaskVerificationStatus.UNSATISFIED, eval(dataJson = """{"guiOutcome":"UNSATISFIED"}""").status)
        assertEquals(AgentTaskVerificationStatus.NEEDS_USER, eval(dataJson = envelopeData("""{"guiOutcome":"TARGET_AMBIGUOUS"}""")).status)
        assertEquals(AgentTaskVerificationStatus.NEEDS_USER, eval(dataJson = envelopeData("""{"guiOutcome":"TAKEOVER_REQUIRED"}""")).status)
        assertEquals(AgentTaskVerificationStatus.UNKNOWN_SIDE_EFFECT, eval(dataJson = envelopeData("""{"guiOutcome":"UNKNOWN_SIDE_EFFECT"}""")).status)
        assertEquals(AgentTaskVerificationStatus.UNSATISFIED, eval(dataJson = envelopeData("""{"guiOutcome":"STALE_SCREEN"}""")).status)
        assertEquals(AgentTaskVerificationStatus.UNSATISFIED, eval(dataJson = """{"guiOutcome":"NO_PROGRESS"}""").status)
        assertEquals(AgentTaskVerificationStatus.UNSATISFIED, eval(dataJson = envelopeData("""{"guiOutcome":"LOOP_DETECTED"}""")).status)
        assertEquals(AgentTaskVerificationStatus.PARTIALLY_VERIFIED, eval(dataJson = envelopeData("""{"guiOutcome":"REPLAN_REQUIRED"}""")).status)
        assertEquals(AgentTaskVerificationStatus.PARTIALLY_VERIFIED, eval(dataJson = envelopeData("""{"requiresObservation":true}""")).status)
        assertEquals(AgentTaskVerificationStatus.PARTIALLY_VERIFIED, eval(dataJson = envelopeData("""{"displayId":2}"""), expected = "virtual_screen_opened").status)
        assertEquals(AgentTaskVerificationStatus.PARTIALLY_VERIFIED, eval(toolKey = "device.screen", dataJson = envelopeData("""{"text":"home"}"""), expected = "target_app_foreground").status)
        assertEquals(AgentTaskVerificationStatus.UNKNOWN_SIDE_EFFECT, eval(status = AgentToolResultStatus.UNKNOWN, dataJson = null).status)
        assertEquals(AgentTaskVerificationStatus.FAILED, eval(status = AgentToolResultStatus.FAILED, dataJson = envelopeData("""{"guiOutcome":"SATISFIED"}""")).status)
        assertEquals(AgentTaskVerificationStatus.VERIFIED, eval(dataJson = envelopeData("""{"guiOutcome":"SATISFIED","pageSignature":"p1","hostsTasks":true,"evidenceIndices":[1,2]}"""), expected = "virtual_screen_opened").status)
    }

    @Test
    fun allNineGuiControlDirectivesEnforcedAcrossGuardAndToolCallHandling() = runTest {
        val guard = AgentLoopGuiGuard(codec)
        val args = """{"action":"tap","target":"ok"}"""
        fun outcome(name: String, sig: String = "p1") = AgentToolResult(
            AgentToolResultStatus.SUCCEEDED,
            name,
            dataJson = envelopeData("""{"guiOutcome":"$name","pageSignature":"$sig"}""")
        )

        assertEquals(GuiOutcomeKind.SATISFIED, parseGuiOutcome(outcome("SATISFIED").dataJson, codec)?.outcome)
        assertEquals(GuiControlDirective.NONE, guard.recordOutcome("r1", "device.screen", args, outcome("SATISFIED")))
        assertEquals(GuiControlDirective.UNSATISFIED_RETRY_REQUIRED, guard.recordOutcome("r1", "device.screen", args, outcome("UNSATISFIED")))
        assertEquals(GuiControlDirective.REPLAN_REQUIRED, guard.recordOutcome("r1", "device.screen", args, outcome("UNSATISFIED")))
        assertEquals(GuiControlDirective.PAUSE_TAKEOVER, guard.recordOutcome("r1", "device.screen", args, outcome("UNSATISFIED")))
        assertEquals(GuiControlDirective.NEEDS_USER_DISAMBIGUATION, guard.recordOutcome("r1", "device.screen", args, outcome("TARGET_AMBIGUOUS", "p2")))
        assertEquals(GuiControlDirective.REPLAN_REQUIRED, guard.recordOutcome("r1", "device.screen", args, outcome("REPLAN_REQUIRED", "p2")))
        assertEquals(GuiControlDirective.REPLAN_REQUIRED, guard.recordOutcome("r1", "device.screen", args, outcome("NO_PROGRESS", "p3")))
        assertEquals(GuiControlDirective.REPLAN_REQUIRED, guard.recordOutcome("r1", "device.screen", args, outcome("LOOP_DETECTED", "p4")))
        assertEquals(GuiControlDirective.REPLAN_REQUIRED, guard.recordOutcome("r1", "device.screen", args, outcome("STALE_SCREEN", "p5")))
        assertEquals(GuiControlDirective.NEEDS_REVIEW, guard.recordOutcome("r1", "device.screen", args, outcome("UNKNOWN_SIDE_EFFECT", "p6")))
        assertEquals(GuiControlDirective.PAUSE_TAKEOVER, guard.recordOutcome("r1", "device.screen", args, outcome("TAKEOVER_REQUIRED", "p7")))

        val (j1, t1, r1) = setupLoop()
        val ambigExec = screenExec { outcome("TARGET_AMBIGUOUS", "ambig-1") }
        val ambigPort = scriptedPort {
            AgentModelResult.Success(AgentTestFixtures.toolEnvelope(screenDescriptor.toolKey, args))
        }
        val paused = coordinator(j1, ambigPort, FakeToolCatalog(mapOf(screenDescriptor.toolKey to ambigExec)))
            .execute(r1, t1, null, AgentModelProgressSink { }) as AgentLoopResult.Paused
        assertEquals(AgentPauseReason.USER_REQUESTED, paused.reason)
        assertEquals(GuiOutcomeKind.TARGET_AMBIGUOUS.name, paused.error?.causeRef)

        val (j2, t2, r2) = setupLoop()
        var turn = 0
        val replanExec = screenExec { outcome("REPLAN_REQUIRED", "rp-1") }
        val replanPort = scriptedPort {
            turn += 1
            if (turn == 1) AgentModelResult.Success(AgentTestFixtures.toolEnvelope(screenDescriptor.toolKey, args))
            else AgentModelResult.Success(AgentTestFixtures.finalEnvelope("replanned"))
        }
        val completed = coordinator(j2, replanPort, FakeToolCatalog(mapOf(screenDescriptor.toolKey to replanExec)))
            .execute(r2, t2, null, AgentModelProgressSink { }) as AgentLoopResult.Completed
        assertEquals("replanned", completed.finalText)
        assertTrue(j2.allEvents(r2.runId).any { it.type == GUI_CONTROL_DIRECTIVE_EVENT_TYPE && it.summary.orEmpty().contains("REPLAN_REQUIRED") })
        val obs = (completed.transcript.entries.filterIsInstance<AgentTranscriptEntry.ToolResult>().single().result as AgentJsonValue.Obj).fields.toMap()
        assertEquals(GuiControlDirective.REPLAN_REQUIRED.name, (obs["guiDirective"] as AgentJsonValue.Str).value)
    }

    @Test
    fun interjectionRecoveryClassifierAndRestoreAreCompleteAndIdempotent() = runTest {
        val expected = mapOf(
            AgentRunState.RUNNING to InterjectionRecoveryDisposition.RESTORE_TO_QUEUE,
            AgentRunState.QUEUED to InterjectionRecoveryDisposition.RESTORE_TO_QUEUE,
            AgentRunState.INTERRUPTED to InterjectionRecoveryDisposition.RESTORE_TO_QUEUE,
            AgentRunState.PAUSED to InterjectionRecoveryDisposition.KEEP_FOR_PAUSED,
            AgentRunState.WAITING_APPROVAL to InterjectionRecoveryDisposition.KEEP_FOR_APPROVAL,
            AgentRunState.WAITING_USER to InterjectionRecoveryDisposition.KEEP_FOR_USER_ANSWER,
            AgentRunState.SUCCEEDED to InterjectionRecoveryDisposition.SURFACE_TO_CHAT_UNAPPLIED,
            AgentRunState.CANCELLED to InterjectionRecoveryDisposition.CANCELLED_DISPOSITION,
            AgentRunState.FAILED to InterjectionRecoveryDisposition.HOLD_FOR_REVIEW,
            AgentRunState.NEEDS_REVIEW to InterjectionRecoveryDisposition.HOLD_FOR_REVIEW,
            AgentRunState.STOPPING to InterjectionRecoveryDisposition.HOLD_FOR_REVIEW,
            AgentRunState.PAUSING to InterjectionRecoveryDisposition.HOLD_FOR_REVIEW,
            AgentRunState.WAITING_RESOURCE to InterjectionRecoveryDisposition.HOLD_FOR_REVIEW,
            AgentRunState.SUPERSEDED to InterjectionRecoveryDisposition.HOLD_FOR_REVIEW,
            null to InterjectionRecoveryDisposition.HOLD_FOR_REVIEW
        )
        expected.forEach { (state, disposition) ->
            assertEquals("state=$state", disposition, AgentInterjectionRecoveryClassifier.classify(state, "QUEUED"))
            assertEquals("state=$state CLAIMED", disposition, AgentInterjectionRecoveryClassifier.classify(state, "CLAIMED"))
            assertEquals(InterjectionRecoveryDisposition.HOLD_FOR_REVIEW, AgentInterjectionRecoveryClassifier.classify(state, "INCLUDED"))
        }
        assertEquals(InterjectionRecoveryDisposition.RESTORE_TO_QUEUE, AgentInterjectionRecoveryClassifier.classifyByStateName("STARTING", "QUEUED"))

        val store = InMemoryAgentInterjectionPersistence()
        val queues = AgentInterjectionQueues(persistence = store, wallClockMillis = { 50L })
        val journal = InMemoryAgentJournal()
        val owner = AgentRunOwner(
            journal = journal, ledger = journal, taskReader = journal,
            questionReader = journal, approvalReader = journal, toolLedger = journal,
            toolAuthorization = JournalToolAuthorization(journal),
            specProvider = FixedRunSpecProvider(bindingsByTask = mutableMapOf<String, AgentModelBinding>()),
            executor = ScriptedRunExecutor(), processor = AgentCommandProcessor(backgroundScope),
            clock = clock, wallClockMillis = { clock.nowMillis() }, ids = ids,
            scope = backgroundScope, interjectionQueues = queues, interjectionPersistence = store
        )
        fun rec(id: String, cmd: String, runId: String, status: InterjectionStatus, ts: Long) = PersistedInterjectionRecord(
            commandId = cmd, interjectionId = id, version = 1L, runId = runId,
            text = "msg-$id", status = status, createdAtMillis = ts, updatedAtMillis = ts
        )
        val rPaused = rec("ij-p", "cmd-p", "run-paused", InterjectionStatus.QUEUED, 1L)
        val rLive1 = rec("ij-l1", "cmd-l1", "run-live", InterjectionStatus.CLAIMED, 2L)
        val rLive2 = rec("ij-l2", "cmd-l2", "run-live", InterjectionStatus.QUEUED, 3L)
        val rLiveDupCmd = rec("ij-l3", "cmd-l1", "run-live", InterjectionStatus.QUEUED, 4L)
        val rDone = rec("ij-d", "cmd-d", "run-done", InterjectionStatus.QUEUED, 5L)
        listOf(rPaused, rLive1, rLive2, rDone).forEach { assertTrue(store.saveChecked(it)) }

        assertEquals(0, owner.applyRecoveryDisposition("run-paused", AgentRunState.PAUSED, listOf(rPaused)))
        assertEquals(InterjectionStatus.QUEUED, store.findById("ij-p")?.status)
        assertEquals(2, owner.applyRecoveryDisposition("run-live", AgentRunState.RUNNING, listOf(rLive1, rLive2, rLiveDupCmd)))
        assertEquals(0, owner.applyRecoveryDisposition("run-live", AgentRunState.RUNNING, listOf(rLive1, rLive2, rLiveDupCmd)))
        assertEquals(listOf("msg-ij-l1", "msg-ij-l2"), owner.pendingInterjections("run-live"))
        assertEquals(InterjectionStatus.QUEUED, store.findById("ij-l1")?.status)
        assertEquals(1, owner.applyRecoveryDisposition("run-done", AgentRunState.SUCCEEDED, listOf(rDone)))
        assertEquals(InterjectionStatus.REJECTED, store.findById("ij-d")?.status)
    }

    private fun envelopeData(innerJson: String): String =
        """{"schemaVersion":1,"ok":true,"status":"SUCCEEDED","data":$innerJson}"""

    private fun buildScreenDescriptor(): AgentToolDescriptor {
        val raw = """{"type":"object","additionalProperties":false,"properties":{"action":{"type":"string"},"target":{"type":"string"}},"required":["action"]}"""
        val compiled = validator.validateToolSchema(raw) as AgentSchemaValidation.Supported
        return AgentToolDescriptor("device.screen", "1.0.0", "Screen", "Screen ops", compiled.canonicalSchemaJson, compiled.schemaHash, AgentToolSideEffect.EXTERNAL_SIDE_EFFECT, AgentDataClass.PRIVATE)
    }

    private fun screenExec(block: () -> AgentToolResult): AgentToolExecutor = object : AgentToolExecutor {
        override val descriptor: AgentToolDescriptor = screenDescriptor
        override suspend fun execute(command: FrozenToolCommand, context: AgentToolContext): AgentToolResult = block()
    }

    private fun scriptedPort(block: (AgentModelRequest) -> AgentModelResult): AgentModelPort = object : AgentModelPort {
        override suspend fun infer(request: AgentModelRequest, progress: AgentModelProgressSink): AgentModelResult = block(request)
        override suspend fun requestStop(attempt: AgentModelAttemptRef): AgentStopDispatch = AgentStopDispatch(accepted = false)
    }

    private fun coordinator(journal: InMemoryAgentJournal, port: AgentModelPort, catalog: FakeToolCatalog): AgentPromptedLoopCoordinator =
        AgentPromptedLoopCoordinator(
            decoderFactory = { keys -> PromptedV1TurnDecoder(PromptedV1Decoder({ keys }, codec)) },
            serializer = AgentPromptedTranscriptSerializer(codec),
            systemPromptBuilder = AgentPromptedSystemPromptBuilder(),
            catalogProvider = { _, _ -> catalog },
            schemaValidator = validator, journal = journal, toolLedger = journal, modelPort = port,
            budgetPolicy = AgentBudgetPolicy(clock),
            contextAssembler = AgentContextAssembler(AgentPromptedTranscriptSerializer(codec), nativeSerializer = AgentNativeTranscriptSerializer(codec), codec = codec),
            commandHook = RecordingFrozenCommandHook(ledger = journal),
            artifactVerifier = FakeArtifactVerifier(), ids = ids, clock = clock,
            interjectionQueues = AgentInterjectionQueues()
        )

    private suspend fun setupLoop(): Triple<InMemoryAgentJournal, AgentTask, AgentRun> {
        val journal = InMemoryAgentJournal()
        val task = AgentTestFixtures.task().copy(goal = "run v23 test")
        journal.commit(CreateTaskTransition(ids.nextId("cmd"), task))
        val run = AgentTestFixtures.run(taskId = task.taskId, state = AgentRunState.RUNNING).copy(modelBinding = AgentTestFixtures.binding(), budget = AgentBudget())
        journal.commit(CreateRunTransition(ids.nextId("cmd"), run, task.revision, AgentDisplayStatus.RUNNING))
        assertNotNull(journal.readRun(run.runId))
        return Triple(journal, task, run)
    }
}
