package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentBudget
import com.muyuchat.core.agent.contract.AgentCommandResult
import com.muyuchat.core.agent.contract.AgentEventTypes
import com.muyuchat.core.agent.contract.AgentModelAttemptRef
import com.muyuchat.core.agent.contract.AgentModelPort
import com.muyuchat.core.agent.contract.AgentModelProgressSink
import com.muyuchat.core.agent.contract.AgentModelRequest
import com.muyuchat.core.agent.contract.AgentModelResult
import com.muyuchat.core.agent.contract.AgentDataClass
import com.muyuchat.core.agent.contract.AgentPauseReason
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentRunPolicy
import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.core.agent.contract.AgentSpentBudget
import com.muyuchat.core.agent.contract.AgentStopDispatch
import com.muyuchat.core.agent.contract.AgentTask
import com.muyuchat.core.agent.contract.AgentToolDescriptor
import com.muyuchat.core.agent.contract.AgentToolExecutor
import com.muyuchat.core.agent.contract.AgentToolResult
import com.muyuchat.core.agent.contract.AgentToolResultStatus
import com.muyuchat.core.agent.contract.AgentToolSideEffect
import com.muyuchat.core.agent.contract.CancelAgentRun
import com.muyuchat.core.agent.contract.CreateAgentTask
import com.muyuchat.core.agent.contract.PauseAgentRun
import com.muyuchat.core.agent.contract.StartAgentRun
import com.muyuchat.core.agent.runtime.AgentJsonValue
import com.muyuchat.core.agent.runtime.AgentSchemaValidation
import com.muyuchat.core.agent.runtime.AgentTranscriptEntry
import com.muyuchat.core.agent.runtime.context.AgentContextAssembler
import com.muyuchat.core.agent.runtime.journal.InMemoryAgentJournal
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
import com.muyuchat.core.agent.runtime.validation.SupportedToolSchemaValidator
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies v2.4 P0-1 (`L1/L2 -> L3` typed [AgentExecutionHandoff] continuity), P0-5
 * (`expectedEpoch` guard check), and P0-7 ([AgentToolSelector] seam + protocol-error expansion).
 */
class AgentExecutionHandoffTest {

    private val codec = StrictAgentJsonCodec()
    private val validator = SupportedToolSchemaValidator()
    private val clock = ManualAgentMonotonicClock()
    private val ids = SequentialAgentIdGenerator("h")

    @Test
    fun l2ThreeStepsEscalatePreservesRevisionSequenceBudgetAndEntries() = runTest {
        val observedRequests = mutableListOf<AgentModelRequest>()
        val setup = buildSetup(
            scope = backgroundScope,
            infer = { req ->
                observedRequests += req
                AgentModelResult.Success(AgentTestFixtures.finalEnvelope("ranked-top-3"))
            },
            outcomeHook = { ctx ->
                var run = ctx.run
                var spent = ctx.spent
                val entries = mutableListOf<AgentTranscriptEntry>()
                repeat(3) { idx ->
                    val invId = "inv-l2-$idx"
                    run = ctx.emitEvent(run, "route.direct_l2", "step=$idx", invId)
                    spent = spent.copy(toolInvocations = spent.toolInvocations + 1)
                    entries += AgentTranscriptEntry.AssistantEnvelope("{\"step\":$idx}")
                    entries += AgentTranscriptEntry.ToolResult(
                        invocationId = invId,
                        callHash = "hash-$idx",
                        toolKey = "device.screen",
                        result = AgentJsonValue.Obj(
                            listOf("status" to AgentJsonValue.Str("SUCCEEDED"), "step" to AgentJsonValue.Num("$idx"))
                        )
                    )
                }
                AgentDirectExecutionOutcome.EscalateToModel(
                    AgentExecutionHandoff(
                        run = run,
                        spent = spent,
                        entries = entries,
                        nextStepIndex = 3,
                        reason = "target_not_found_after_scroll",
                        verifiedSubGoalIds = listOf("open_settings", "open_battery"),
                        executedStepSummaries = listOf("opened settings", "tapped battery", "scrolled")
                    )
                )
            }
        )

        val finished = runOneTask(setup, "find top 3 battery apps")
        assertEquals(AgentRunState.NEEDS_REVIEW, finished.state)
        assertEquals(1, observedRequests.size)
        assertEquals(3, observedRequests.single().attempt.stepIndex)
        assertEquals(3, finished.spentBudget.toolInvocations)
        assertEquals(1, finished.spentBudget.modelAttempts)
        val joinedMessages = observedRequests.single().messages.joinToString("\n") { it.content }
        assertTrue(joinedMessages.contains("inv-l2-0"))
        assertTrue(joinedMessages.contains("inv-l2-2"))

        val events = setup.journal.readEvents(finished.runId, 0L, 50).events
        val seqs = events.map { it.sequence }
        assertEquals(seqs.sorted().distinct(), seqs)
    }

    @Test
    fun l2ScreenChangeEscalationCarriesLatestObservationToModel() = runTest {
        var captured = ""
        val setup = buildSetup(
            scope = backgroundScope,
            infer = { req ->
                captured = req.messages.joinToString("\n") { it.content }
                AgentModelResult.Success(AgentTestFixtures.finalEnvelope("saw-new-page"))
            },
            outcomeHook = { ctx ->
                val run = ctx.emitEvent(ctx.run, "route.direct_l2", "screen_changed", "inv-sc-1")
                AgentDirectExecutionOutcome.EscalateToModel(
                    AgentExecutionHandoff(
                        run = run,
                        spent = ctx.spent.copy(toolInvocations = 1),
                        entries = pairedEntry("inv-sc-1", "device.screen", "{\"page\":\"battery_detail\"}"),
                        nextStepIndex = 1,
                        reason = "screen_changed",
                        lastObservationJson = "{\"page\":\"battery_detail\"}"
                    )
                )
            }
        )

        val finished = runOneTask(setup, "check battery")
        assertEquals(AgentRunState.SUCCEEDED, finished.state)
        assertTrue(captured.contains("battery_detail"))
    }

    @Test
    fun l2NonFatalFailureEscalationContinuesCleanlyInModelLoop() = runTest {
        var captured = ""
        val setup = buildSetup(
            scope = backgroundScope,
            infer = { req ->
                captured = req.messages.joinToString("\n") { it.content }
                AgentModelResult.Success(AgentTestFixtures.finalEnvelope("recovered"))
            },
            outcomeHook = { ctx ->
                val run = ctx.emitEvent(ctx.run, "route.direct_l2", "non_fatal_fail", "inv-nf-1")
                AgentDirectExecutionOutcome.EscalateToModel(
                    AgentExecutionHandoff(
                        run = run,
                        spent = ctx.spent.copy(toolInvocations = 1),
                        entries = pairedEntry("inv-nf-1", "device.screen", "{\"status\":\"FAILED\",\"errorCode\":\"TIMEOUT\"}"),
                        nextStepIndex = 1,
                        reason = "non_fatal_tool_failure"
                    )
                )
            }
        )

        val finished = runOneTask(setup, "check settings")
        assertEquals(AgentRunState.SUCCEEDED, finished.state)
        assertTrue(captured.contains("TIMEOUT"))
    }

    @Test
    fun interjectionDuringL2IsClaimedBeforeFirstModelCallAfterEscalation() = runTest {
        var captured = ""
        val queues = AgentInterjectionQueues(wallClockMillis = { 10L })
        val setup = buildSetup(
            scope = backgroundScope,
            queues = queues,
            infer = { req ->
                captured = req.messages.joinToString("\n") { it.content }
                AgentModelResult.Success(AgentTestFixtures.finalEnvelope("only-top-1"))
            },
            outcomeHook = { ctx ->
                val run = ctx.emitEvent(ctx.run, "route.direct_l2", "interjected", "inv-ij-1")
                queues.enqueue(run.runId, "只要第一名", atMillis = 15L)
                AgentDirectExecutionOutcome.EscalateToModel(
                    AgentExecutionHandoff(
                        run = run,
                        spent = ctx.spent.copy(toolInvocations = 1),
                        entries = pairedEntry("inv-ij-1", "device.screen", "{\"status\":\"SUCCEEDED\"}"),
                        nextStepIndex = 1,
                        reason = "interjected"
                    )
                )
            }
        )

        val finished = runOneTask(setup, "top 3 battery")
        assertEquals(AgentRunState.SUCCEEDED, finished.state)
        assertTrue(captured.contains("只要第一名"))
        assertTrue(captured.contains("inv-ij-1"))
    }

    @Test
    fun l1UnverifiedOutcomeEscalatesWithoutFakeCompletion() = runTest {
        var modelCalls = 0
        val setup = buildSetup(
            scope = backgroundScope,
            infer = {
                modelCalls += 1
                AgentModelResult.Success(AgentTestFixtures.finalEnvelope("verified-by-model"))
            },
            outcomeHook = { ctx ->
                val run = ctx.emitEvent(ctx.run, "route.direct_l1", "unverified", "inv-l1-1")
                AgentDirectExecutionOutcome.EscalateToModel(
                    AgentExecutionHandoff(
                        run = run,
                        spent = ctx.spent.copy(toolInvocations = 1),
                        entries = pairedEntry("inv-l1-1", "device.screen", "{\"verificationStatus\":\"PARTIALLY_VERIFIED\"}"),
                        nextStepIndex = 1,
                        reason = "l1_not_verified"
                    )
                )
            }
        )

        val finished = runOneTask(setup, "open app")
        assertEquals(AgentRunState.NEEDS_REVIEW, finished.state)
        assertEquals(1, modelCalls)
        assertEquals(1, finished.spentBudget.toolInvocations)
    }

    @Test
    fun l1AndL2SideEffectAlreadyExecutedIsBlockedWhenModelTriesToRepeat() = runTest {
        val execCalls = AtomicInteger(0)
        val descriptor = descriptorFor(
            toolKey = "device.tap",
            displayName = "Tap",
            description = "Tap",
            schemaJson = """{"additionalProperties":false,"properties":{"x":{"type":"integer"}},"required":["x"],"type":"object"}""",
            sideEffect = AgentToolSideEffect.EXTERNAL_SIDE_EFFECT
        )
        val toolExec = object : AgentToolExecutor {
            override val descriptor: AgentToolDescriptor = descriptor
            override suspend fun execute(
                command: com.muyuchat.core.agent.contract.FrozenToolCommand,
                context: com.muyuchat.core.agent.contract.AgentToolContext
            ): AgentToolResult {
                execCalls.incrementAndGet()
                return AgentToolResult(AgentToolResultStatus.SUCCEEDED, "tapped", "{\"guiOutcome\":\"SATISFIED\",\"pageSignature\":\"sig-1\"}")
            }
        }
        val modelTurn = AtomicInteger(0)
        val setup = buildSetup(
            scope = backgroundScope,
            catalog = FakeToolCatalog(mapOf(descriptor.toolKey to toolExec)),
            infer = {
                if (modelTurn.getAndIncrement() == 0) {
                    AgentModelResult.Success(
                        """{"protocol":"mca.agent.v1","kind":"tool","call":{"name":"device.tap","arguments":{"x":10}}}"""
                    )
                } else {
                    AgentModelResult.Success(AgentTestFixtures.finalEnvelope("did-not-repeat"))
                }
            },
            outcomeHook = { ctx ->
                val run = ctx.emitEvent(ctx.run, "route.direct_l2", "tapped", "inv-se-1")
                // Record the side effect in the shared dispatchGuard just like AgentDirectExecutionRunner does.
                ctx.dispatchGuard.recordPostDispatch(
                    runId = run.runId,
                    toolKey = "device.tap",
                    normalizedArgumentsJson = """{"x":10}""",
                    result = AgentToolResult(
                        AgentToolResultStatus.SUCCEEDED,
                        "tapped",
                        """{"guiOutcome":"SATISFIED","pageSignature":"sig-1"}"""
                    ),
                    sideEffecting = true,
                    preDispatchPageSignature = "sig-1"
                )
                AgentDirectExecutionOutcome.EscalateToModel(
                    AgentExecutionHandoff(
                        run = run,
                        spent = ctx.spent.copy(toolInvocations = 1),
                        entries = pairedEntry("inv-se-1", "device.tap", """{"status":"SUCCEEDED","guiOutcome":"SATISFIED"}"""),
                        nextStepIndex = 1,
                        reason = "escalate_after_side_effect",
                        hadSideEffects = true
                    )
                )
            }
        )

        val finished = runOneTask(setup, "tap and summarize")
        assertEquals(AgentRunState.NEEDS_REVIEW, finished.state)
        assertEquals("duplicate side-effecting tool must be blocked before dispatch", 0, execCalls.get())
        val events = setup.journal.readEvents(finished.runId, 0L, 50).events
        assertTrue(events.any { it.summary?.contains(GUI_DUPLICATE_SIDE_EFFECT_BLOCKED_ERROR_CODE) == true })
    }

    @Test
    fun continuousJournalEventsAcrossL2AndL3StayMonotonic() = runTest {
        val setup = buildSetup(
            scope = backgroundScope,
            infer = { AgentModelResult.Success(AgentTestFixtures.finalEnvelope("ok")) },
            outcomeHook = { ctx ->
                var r = ctx.run
                repeat(4) { i ->
                    r = ctx.emitEvent(r, "route.direct_l2", "ev-$i", "inv-ev-$i")
                }
                AgentDirectExecutionOutcome.EscalateToModel(
                    AgentExecutionHandoff(
                        run = r,
                        spent = ctx.spent,
                        entries = emptyList(),
                        nextStepIndex = 4,
                        reason = "continue_after_events"
                    )
                )
            }
        )

        val finished = runOneTask(setup, "continuous journal")
        assertEquals(AgentRunState.SUCCEEDED, finished.state)
        val events = setup.journal.readEvents(finished.runId, 0L, 50).events
        val started = events.firstOrNull { it.type == AgentEventTypes.MODEL_ATTEMPT_STARTED }
        assertTrue(started != null && started.sequence > 4L)
        assertEquals(events.map { it.sequence }.sorted().distinct(), events.map { it.sequence })
    }

    @Test
    fun pauseDuringHandoffSettlesWithoutOverwritingRun() = runTest {
        val enteredModel = CompletableDeferred<Unit>()
        val modelGate = CompletableDeferred<Unit>()
        val setup = buildSetup(
            scope = backgroundScope,
            infer = {
                enteredModel.complete(Unit)
                modelGate.await()
                AgentModelResult.Cancelled()
            },
            outcomeHook = { ctx ->
                val r = ctx.emitEvent(ctx.run, "route.direct_l2", "before-pause", "inv-p-1")
                AgentDirectExecutionOutcome.EscalateToModel(
                    AgentExecutionHandoff(
                        run = r,
                        spent = ctx.spent.copy(toolInvocations = 1),
                        entries = pairedEntry("inv-p-1", "device.screen", "{\"ok\":true}"),
                        nextStepIndex = 1,
                        reason = "handoff_pause"
                    )
                )
            }
        )
        val runId = startOneTask(setup, "pause mid handoff")
        runCurrent()
        enteredModel.await()
        val live = setup.journal.readRun(runId)!!.run
        val pauseAck = setup.owner.requestPause(
            PauseAgentRun(ids.nextId("cmd"), runId, live.revision)
        )
        assertTrue(pauseAck is AgentCommandResult.Accepted)
        modelGate.complete(Unit)
        runCurrent()
        val after = setup.journal.readRun(runId)!!.run
        assertTrue(after.state == AgentRunState.PAUSED || after.state == AgentRunState.CANCELLED)
    }

    @Test
    fun cancelDuringHandoffPreventsDuplicateTerminalWrite() = runTest {
        val enteredModel = CompletableDeferred<Unit>()
        val modelGate = CompletableDeferred<Unit>()
        val setup = buildSetup(
            scope = backgroundScope,
            infer = {
                enteredModel.complete(Unit)
                modelGate.await()
                AgentModelResult.Cancelled()
            },
            outcomeHook = { ctx ->
                val r = ctx.emitEvent(ctx.run, "route.direct_l2", "before-cancel", "inv-c-1")
                AgentDirectExecutionOutcome.EscalateToModel(
                    AgentExecutionHandoff(
                        run = r,
                        spent = ctx.spent.copy(toolInvocations = 1),
                        entries = pairedEntry("inv-c-1", "device.screen", "{\"ok\":true}"),
                        nextStepIndex = 1,
                        reason = "handoff_cancel"
                    )
                )
            }
        )
        val runId = startOneTask(setup, "cancel mid handoff")
        runCurrent()
        enteredModel.await()
        val live = setup.journal.readRun(runId)!!.run
        val cancelAck = setup.owner.requestCancel(
            CancelAgentRun(ids.nextId("cmd"), runId, live.revision)
        )
        assertTrue(cancelAck is AgentCommandResult.Accepted)
        modelGate.complete(Unit)
        runCurrent()
        val after = setup.journal.readRun(runId)!!.run
        assertTrue(after.state == AgentRunState.CANCELLED || after.state == AgentRunState.STOPPING)
    }

    @Test
    fun unifiedDispatchGuardRejectsMismatchedEpoch() = runTest {
        val queues = AgentInterjectionQueues(wallClockMillis = { 1L })
        val guard = AgentUnifiedDispatchGuard(queues, AgentLoopGuiGuard(codec), codec)
        val live = AgentRun(
            runId = "run-ep",
            taskId = "task-ep",
            runOrdinal = 1,
            state = AgentRunState.RUNNING,
            reason = com.muyuchat.core.agent.contract.AgentPauseReason.NONE,
            epoch = 2L,
            modelBinding = AgentRuntimeFixtures.binding(),
            policy = AgentRunPolicy(),
            budget = AgentBudget(),
            spentBudget = AgentSpentBudget(),
            revision = 5L,
            lastSequence = 5L,
            createdAtMillis = 1L,
            updatedAtMillis = 1L
        )
        val blocked = guard.checkPreDispatch(
            UnifiedPreDispatchRequest(
                runId = live.runId,
                taskId = live.taskId,
                expectedRevision = 5L,
                toolKey = "device.screen",
                normalizedArgumentsJson = "{}",
                expectedEpoch = 1L
            ),
            readRun = { live }
        )
        assertTrue(blocked is UnifiedPreDispatchDecision.Block)
        assertEquals(
            UnifiedDispatchBlockReason.RUN_IDENTITY_MISMATCH,
            (blocked as UnifiedPreDispatchDecision.Block).reason
        )
    }

    @Test
    fun injectedToolSelectorRunsAndSeesProtocolErrorFlag() = runTest {
        val calls = mutableListOf<AgentToolSelectionRequest>()
        val toolA = descriptorFor("device.screen", "Screen", "Screen", """{"additionalProperties":false,"properties":{},"type":"object"}""", AgentToolSideEffect.READ_ONLY)
        val toolB = descriptorFor("workspace.read", "Read", "Read", """{"additionalProperties":false,"properties":{},"type":"object"}""", AgentToolSideEffect.READ_ONLY)
        var turn = 0
        val setup = buildSetup(
            scope = backgroundScope,
            catalog = FakeToolCatalog(
                mapOf(
                    toolA.toolKey to noopExecutor(toolA),
                    toolB.toolKey to noopExecutor(toolB)
                )
            ),
            infer = {
                if (turn++ == 0) AgentModelResult.Success("not-valid-json")
                else AgentModelResult.Success(AgentTestFixtures.finalEnvelope("done"))
            },
            toolSelector = AgentToolSelector { req ->
                calls += req
                if (req.protocolErrorOccurred) req.catalog else listOf(toolA)
            }
        )
        val finished = runOneTask(setup, "inspect screen")
        assertEquals(AgentRunState.SUCCEEDED, finished.state)
        assertEquals(2, calls.size)
        assertFalse(calls[0].protocolErrorOccurred)
        assertTrue(calls[1].protocolErrorOccurred)
    }

    @Test
    fun l1ToolExecutedVerificationFailedShowsHandoffSummaryInDynamicSystemPromptSuffix() = runTest {
        val observed = mutableListOf<AgentModelRequest>()
        val tool = descriptorFor(
            toolKey = "device.screen",
            displayName = "Screen",
            description = "Screen",
            schemaJson = """{"additionalProperties":false,"properties":{},"type":"object"}""",
            sideEffect = AgentToolSideEffect.READ_ONLY
        )
        val setup = buildSetup(
            scope = backgroundScope,
            catalog = FakeToolCatalog(mapOf(tool.toolKey to noopExecutor(tool))),
            infer = { req ->
                observed += req
                AgentModelResult.Success(AgentTestFixtures.finalEnvelope("verified-by-l3"))
            },
            outcomeHook = { ctx ->
                val run = ctx.emitEvent(ctx.run, "route.direct_l1", "l1_verify_failed", "inv-l1-vf")
                AgentDirectExecutionOutcome.EscalateToModel(
                    AgentExecutionHandoff(
                        run = run,
                        spent = ctx.spent.copy(toolInvocations = 1),
                        entries = pairedEntry("inv-l1-vf", "device.screen", """{"foreground":"launcher"}"""),
                        nextStepIndex = 1,
                        reason = "verification_failed",
                        verifiedSubGoalIds = listOf("launch_intent"),
                        executedStepSummaries = listOf("launched settings intent"),
                        lastObservationJson = """{"foreground":"launcher"}""",
                        hadSideEffects = false,
                        chatId = "chat-1",
                        pendingInterjections = listOf("token=secret123 check battery"),
                        failureReason = "foreground_app_mismatch",
                        remainingModelAttempts = 9,
                        remainingToolCalls = 19
                    )
                )
            }
        )

        val finished = runOneTask(setup, "open settings")
        assertEquals(AgentRunState.NEEDS_REVIEW, finished.state)
        val prompt = observed.single().systemPrompt
        val handoffIdx = prompt.indexOf("[EXECUTION_HANDOFF]")
        assertTrue("handoff summary must be appended as dynamic suffix, prompt=$prompt", handoffIdx > 0)
        assertTrue(prompt.contains("reason=verification_failed"))
        assertTrue(prompt.contains("failureReason=foreground_app_mismatch"))
        assertTrue(prompt.contains("verifiedSubGoals (DO NOT REPLAY): launch_intent"))
        assertTrue(prompt.contains("executedSteps: 1. launched settings intent"))
        assertTrue(prompt.contains("remainingBudget: modelAttempts=9, toolCalls=19"))
        assertTrue(prompt.contains("""lastObservation: {"foreground":"launcher"}"""))
        assertTrue(prompt.contains("pendingInterjections: count=1"))
        assertTrue(prompt.contains("[REDACTED]"))
        assertFalse(prompt.contains("secret123"))
        assertFalse(
            "no side-effect warning expected when hadSideEffects=false and evidence is empty",
            prompt.contains("WARNING: hadSideEffects=")
        )
    }

    @Test
    fun l2ThreeStepsThenStepFourFailedPreservesExactRevisionSpentStepIndexAndSummaryInModelRequest() = runTest {
        val observed = mutableListOf<AgentModelRequest>()
        var postL2Run: AgentRun? = null
        val setup = buildSetup(
            scope = backgroundScope,
            infer = { req ->
                observed += req
                AgentModelResult.Success(AgentTestFixtures.finalEnvelope("finished-from-l2"))
            },
            outcomeHook = { ctx ->
                var run = ctx.run
                var spent = ctx.spent
                val entries = mutableListOf<AgentTranscriptEntry>()
                repeat(3) { idx ->
                    val invId = "inv-ok-$idx"
                    run = ctx.emitEvent(run, "route.direct_l2", "ok=$idx", invId)
                    spent = spent.copy(toolInvocations = spent.toolInvocations + 1)
                    entries += pairedEntry(invId, "device.screen", """{"step":$idx,"status":"SUCCEEDED"}""")
                }
                val failInv = "inv-fail-3"
                run = ctx.emitEvent(run, "route.direct_l2", "fail=3", failInv)
                spent = spent.copy(toolInvocations = spent.toolInvocations + 1)
                entries += pairedEntry(failInv, "device.screen", """{"step":3,"status":"FAILED","errorCode":"ELEMENT_MISSING"}""")
                postL2Run = run
                AgentDirectExecutionOutcome.EscalateToModel(
                    AgentExecutionHandoff(
                        run = run,
                        spent = spent,
                        entries = entries,
                        nextStepIndex = 4,
                        reason = "step4_failed",
                        verifiedSubGoalIds = listOf("s1", "s2", "s3"),
                        executedStepSummaries = listOf("step 1 ok", "step 2 ok", "step 3 ok", "step 4 failed"),
                        lastObservationJson = """{"step":3,"errorCode":"ELEMENT_MISSING"}""",
                        failureReason = "step4_element_missing"
                    )
                )
            }
        )

        val finished = runOneTask(setup, "complete 4 step flow")
        assertEquals(AgentRunState.SUCCEEDED, finished.state)
        val req = observed.single()
        val handoffRun = requireNotNull(postL2Run)
        assertEquals(4, req.attempt.stepIndex)
        assertEquals(4, finished.spentBudget.toolInvocations)
        assertEquals(1, finished.spentBudget.modelAttempts)
        assertTrue(req.systemPrompt.contains("[EXECUTION_HANDOFF]"))
        assertTrue(req.systemPrompt.contains("verifiedSubGoals (DO NOT REPLAY): s1, s2, s3"))
        assertTrue(req.systemPrompt.contains("failureReason=step4_element_missing"))
        assertTrue(req.systemPrompt.contains("ELEMENT_MISSING"))
        val events = setup.journal.readEvents(finished.runId, 0L, 50).events
        val modelStarted = events.first { it.type == AgentEventTypes.MODEL_ATTEMPT_STARTED }
        assertEquals(handoffRun.lastSequence + 1L, modelStarted.sequence)
        val seqs = events.map { it.sequence }
        assertEquals(seqs.sorted().distinct(), seqs)
        assertEquals(1, events.count { it.type == AgentEventTypes.RUN_TERMINAL })
    }

    @Test
    fun handoffWithHadSideEffectsEmitsExplicitNoReplayWarningInModelRequest() = runTest {
        var capturedPrompt = ""
        val setup = buildSetup(
            scope = backgroundScope,
            infer = { req ->
                capturedPrompt = req.systemPrompt
                AgentModelResult.Success(AgentTestFixtures.finalEnvelope("no-replay"))
            },
            outcomeHook = { ctx ->
                val run = ctx.emitEvent(ctx.run, "route.direct_l2", "side_effect", "inv-se-warn")
                AgentDirectExecutionOutcome.EscalateToModel(
                    AgentExecutionHandoff(
                        run = run,
                        spent = ctx.spent.copy(toolInvocations = 1),
                        entries = pairedEntry("inv-se-warn", "device.tap", """{"status":"UNKNOWN"}"""),
                        nextStepIndex = 1,
                        reason = "unknown_effect",
                        hadSideEffects = true,
                        sideEffectEvidence = listOf("device.tap:pay_button:applied", "apiKey=sk-abc123")
                    )
                )
            }
        )

        val finished = runOneTask(setup, "submit order")
        assertEquals(AgentRunState.NEEDS_REVIEW, finished.state)
        assertTrue(
            capturedPrompt.contains("WARNING: hadSideEffects=true; NEVER repeat mutating actions with unknown or already-applied outcome.")
        )
        assertTrue(capturedPrompt.contains("sideEffectEvidence: device.tap:pay_button:applied"))
        assertTrue(capturedPrompt.contains("[REDACTED]"))
        assertFalse(capturedPrompt.contains("sk-abc123"))
    }

    @Test
    fun staticSystemPromptPrefixStaysByteIdenticalAcrossTurnsWithHandoffAndToolDiscloser() = runTest {
        val toolA = com.muyuchat.core.agent.runtime.validation.AgentV1ToolSpecs.descriptor(
            com.muyuchat.core.agent.runtime.validation.AgentV1ToolSpecs.WORKSPACE_LIST,
            validator
        )
        val toolB = descriptorFor(
            toolKey = "workspace.read",
            displayName = "Read",
            description = "Read file",
            schemaJson = """{"additionalProperties":false,"properties":{"path":{"type":"string"}},"required":["path"],"type":"object"}""",
            sideEffect = AgentToolSideEffect.READ_ONLY
        )
        val failingList = object : AgentToolExecutor {
            override val descriptor: AgentToolDescriptor = toolA
            override suspend fun execute(
                command: com.muyuchat.core.agent.contract.FrozenToolCommand,
                context: com.muyuchat.core.agent.contract.AgentToolContext
            ): AgentToolResult = AgentToolResult(
                status = AgentToolResultStatus.FAILED,
                summary = "unknown argument for workspace.read",
                errorCode = "INVALID_ARGUMENTS"
            )
        }
        val discloserCalls = mutableListOf<AgentToolSelectionRequest>()
        val observedPrompts = mutableListOf<String>()
        var turn = 0
        val setup = buildSetup(
            scope = backgroundScope,
            catalog = FakeToolCatalog(mapOf(toolA.toolKey to failingList, toolB.toolKey to noopExecutor(toolB))),
            infer = { req ->
                observedPrompts += req.systemPrompt
                when (turn++) {
                    0 -> AgentModelResult.Success(
                        """{"protocol":"mca.agent.v1","kind":"tool","call":{"name":"workspace.list","arguments":{"path":"inputs/"}}}"""
                    )
                    1 -> AgentModelResult.Success(
                        """{"protocol":"mca.agent.v1","kind":"tool","call":{"name":"workspace.list","arguments":{"path":"inputs/sub/"}}}"""
                    )
                    2 -> AgentModelResult.Success("malformed-output")
                    else -> AgentModelResult.Success(AgentTestFixtures.finalEnvelope("done"))
                }
            },
            outcomeHook = { ctx ->
                val run = ctx.emitEvent(ctx.run, "route.direct_l1", "seed", "inv-kv-seed")
                AgentDirectExecutionOutcome.EscalateToModel(
                    AgentExecutionHandoff(
                        run = run,
                        spent = ctx.spent.copy(toolInvocations = 1),
                        entries = pairedEntry("inv-kv-seed", "workspace.list", """{"status":"SUCCEEDED"}"""),
                        nextStepIndex = 1,
                        reason = "escalate_kv",
                        verifiedSubGoalIds = listOf("init_dir")
                    )
                )
            },
            toolDiscloser = AgentToolDiscloser { req ->
                discloserCalls += req
                AgentToolDisclosure(
                    expandedDescriptors = listOf(toolA),
                    compactStubSection = "[TIER2_STUBS]\n- workspace.read: Read file",
                    stubToolKeys = setOf(toolB.toolKey)
                )
            }
        )

        val finished = runOneTask(setup, "inspect workspace")
        assertEquals(AgentRunState.SUCCEEDED, finished.state)
        assertEquals(4, observedPrompts.size)
        val prefixes = observedPrompts.map { it.substringBefore("\n\n[TIER2_STUBS]") }
        assertTrue("static prefix must remain byte-identical across all turns", prefixes.distinct().size == 1)
        for (prompt in observedPrompts) {
            val stubsIdx = prompt.indexOf("[TIER2_STUBS]")
            val handoffIdx = prompt.indexOf("[EXECUTION_HANDOFF]")
            assertTrue("compact stubs must follow static prefix", stubsIdx > 0)
            assertTrue("handoff dynamic suffix must follow compact stubs", handoffIdx > stubsIdx)
        }
        assertFalse(discloserCalls[0].toolErrorOccurred)
        assertTrue(discloserCalls[1].toolErrorOccurred)
        assertTrue(discloserCalls[1].requestedExpandTools.contains("workspace.read"))
        assertTrue(discloserCalls[2].repeatedFailureTools.contains("workspace.list"))
        assertTrue(discloserCalls[3].protocolErrorOccurred)
        assertTrue(discloserCalls[3].forceExpandAll)
    }

    @Test
    fun handoffWithInterjectionPopulatesDiscloserInterjectionClaimedAndDeliversOnce() = runTest {
        val queues = AgentInterjectionQueues(wallClockMillis = { 10L })
        val discloserCalls = mutableListOf<AgentToolSelectionRequest>()
        val observed = mutableListOf<AgentModelRequest>()
        val setup = buildSetup(
            scope = backgroundScope,
            queues = queues,
            infer = { req ->
                observed += req
                AgentModelResult.Success(AgentTestFixtures.finalEnvelope("only-top-1"))
            },
            outcomeHook = { ctx ->
                val run = ctx.emitEvent(ctx.run, "route.direct_l2", "interjected", "inv-ij-disc")
                queues.enqueue(run.runId, "只要第一名", atMillis = 15L)
                AgentDirectExecutionOutcome.EscalateToModel(
                    AgentExecutionHandoff(
                        run = run,
                        spent = ctx.spent.copy(toolInvocations = 1),
                        entries = pairedEntry("inv-ij-disc", "device.screen", """{"status":"SUCCEEDED"}"""),
                        nextStepIndex = 1,
                        reason = "interjected"
                    )
                )
            },
            toolDiscloser = AgentToolDiscloser { req ->
                discloserCalls += req
                AgentToolDisclosure(expandedDescriptors = req.catalog)
            }
        )

        val finished = runOneTask(setup, "top 3 battery")
        assertEquals(AgentRunState.SUCCEEDED, finished.state)
        assertTrue(discloserCalls.single().interjectionClaimed)
        val req = observed.single()
        assertTrue(req.systemPrompt.contains("[EXECUTION_HANDOFF]"))
        val joined = req.messages.joinToString("\n") { it.content }
        assertEquals(1, Regex("只要第一名").findAll(joined).count())
    }

    @Test
    fun handoffWithExhaustedBudgetPausesWithoutModelCallOrBudgetReset() = runTest {
        var modelCalls = 0
        val setup = buildSetup(
            scope = backgroundScope,
            budgetOverride = AgentBudget().copy(modelAttempts = 2),
            infer = {
                modelCalls += 1
                AgentModelResult.Success(AgentTestFixtures.finalEnvelope("should-not-run"))
            },
            outcomeHook = { ctx ->
                val run = ctx.emitEvent(ctx.run, "route.direct_l2", "budget_spent", "inv-bud")
                AgentDirectExecutionOutcome.EscalateToModel(
                    AgentExecutionHandoff(
                        run = run,
                        spent = ctx.spent.copy(modelAttempts = 2, toolInvocations = 3),
                        entries = pairedEntry("inv-bud", "device.screen", """{"status":"SUCCEEDED"}"""),
                        nextStepIndex = 3,
                        reason = "budget_exhausted"
                    )
                )
            }
        )

        val finished = runOneTask(setup, "exhaust budget", budget = AgentBudget().copy(modelAttempts = 2))
        assertEquals(AgentRunState.PAUSED, finished.state)
        assertEquals(AgentPauseReason.BUDGET_LIMIT, finished.reason)
        assertEquals(0, modelCalls)
        assertEquals(2, finished.spentBudget.modelAttempts)
        assertEquals(3, finished.spentBudget.toolInvocations)
    }

    @Test
    fun handoffWithWaitingApprovalParksAndPreservesHandoffState() = runTest {
        val journal = InMemoryAgentJournal()
        val tool = descriptorFor(
            toolKey = "device.tap",
            displayName = "Tap",
            description = "Tap",
            schemaJson = """{"additionalProperties":false,"properties":{"x":{"type":"integer"}},"required":["x"],"type":"object"}""",
            sideEffect = AgentToolSideEffect.EXTERNAL_SIDE_EFFECT
        )
        val execCalls = AtomicInteger(0)
        val exec = object : AgentToolExecutor {
            override val descriptor: AgentToolDescriptor = tool
            override suspend fun execute(
                command: com.muyuchat.core.agent.contract.FrozenToolCommand,
                context: com.muyuchat.core.agent.contract.AgentToolContext
            ): AgentToolResult {
                execCalls.incrementAndGet()
                return AgentToolResult(AgentToolResultStatus.SUCCEEDED, "tapped", "{}")
            }
        }
        val hook = RecordingFrozenCommandHook(ledger = journal) { request ->
            val command = AgentRuntimeFixtures.frozenCommand(request)
            AgentFrozenCommandDecision.WaitingApproval(command, AgentRuntimeFixtures.pendingApprovalFor(command))
        }
        var capturedPrompt = ""
        val setup = buildSetup(
            scope = backgroundScope,
            journalOverride = journal,
            catalog = FakeToolCatalog(mapOf(tool.toolKey to exec)),
            commandHook = hook,
            infer = { req ->
                capturedPrompt = req.systemPrompt
                AgentModelResult.Success(
                    """{"protocol":"mca.agent.v1","kind":"tool","call":{"name":"device.tap","arguments":{"x":42}}}"""
                )
            },
            outcomeHook = { ctx ->
                val run = ctx.emitEvent(ctx.run, "route.direct_l2", "before_approval", "inv-ap-0")
                AgentDirectExecutionOutcome.EscalateToModel(
                    AgentExecutionHandoff(
                        run = run,
                        spent = ctx.spent.copy(toolInvocations = 1),
                        entries = pairedEntry("inv-ap-0", "device.screen", """{"status":"SUCCEEDED"}"""),
                        nextStepIndex = 1,
                        reason = "needs_confirmation",
                        verifiedSubGoalIds = listOf("open_dialog")
                    )
                )
            }
        )

        val finished = runOneTask(setup, "confirm action")
        assertEquals(AgentRunState.WAITING_APPROVAL, finished.state)
        assertEquals(0, execCalls.get())
        assertEquals(1, finished.spentBudget.toolInvocations)
        assertEquals(1, finished.spentBudget.modelAttempts)
        assertTrue(capturedPrompt.contains("[EXECUTION_HANDOFF]"))
        assertTrue(capturedPrompt.contains("verifiedSubGoals (DO NOT REPLAY): open_dialog"))
    }

    @Test
    fun handoffSharedDispatchGuardBlocksDuplicateSideEffectAcrossCoordinatorsMidRun() = runTest {
        val queues = AgentInterjectionQueues(wallClockMillis = { 10L })
        val sharedGuard = AgentUnifiedDispatchGuard(queues, AgentLoopGuiGuard(codec), codec)
        val enteredModel = CompletableDeferred<String>()
        val releaseModel = CompletableDeferred<Unit>()
        var taskId = ""
        var runRevision = 0L
        var runEpoch = 0L
        val setup = buildSetup(
            scope = backgroundScope,
            queues = queues,
            sharedDispatchGuard = sharedGuard,
            infer = { req ->
                enteredModel.complete(req.attempt.runId)
                releaseModel.await()
                AgentModelResult.Success(AgentTestFixtures.finalEnvelope("done"))
            },
            outcomeHook = { ctx ->
                taskId = ctx.task.taskId
                val run = ctx.emitEvent(ctx.run, "route.direct_l2", "side_effect", "inv-mid-se")
                runRevision = run.revision
                runEpoch = run.epoch
                ctx.dispatchGuard.recordPostDispatch(
                    runId = run.runId,
                    toolKey = "device.tap",
                    normalizedArgumentsJson = """{"x":10}""",
                    result = AgentToolResult(
                        AgentToolResultStatus.SUCCEEDED,
                        "tapped",
                        """{"guiOutcome":"SATISFIED","pageSignature":"sig-rec"}"""
                    ),
                    sideEffecting = true,
                    preDispatchPageSignature = "sig-rec"
                )
                AgentDirectExecutionOutcome.EscalateToModel(
                    AgentExecutionHandoff(
                        run = run,
                        spent = ctx.spent.copy(toolInvocations = 1),
                        entries = pairedEntry("inv-mid-se", "device.tap", """{"status":"SUCCEEDED"}"""),
                        nextStepIndex = 1,
                        reason = "escalate_shared_guard",
                        hadSideEffects = true
                    )
                )
            }
        )

        val runId = startOneTask(setup, "tap once")
        runCurrent()
        assertEquals(runId, enteredModel.await())
        val liveRun = setup.journal.readRun(runId)!!.run
        val blocked = sharedGuard.checkPreDispatch(
            UnifiedPreDispatchRequest(
                runId = runId,
                taskId = taskId,
                expectedRevision = runRevision,
                toolKey = "device.tap",
                normalizedArgumentsJson = """{"x":10}""",
                sideEffecting = true,
                expectedEpoch = runEpoch
            ),
            readRun = { liveRun }
        )
        assertTrue(blocked is UnifiedPreDispatchDecision.Block)
        assertEquals(
            UnifiedDispatchBlockReason.DUPLICATE_SIDE_EFFECT,
            (blocked as UnifiedPreDispatchDecision.Block).reason
        )
        releaseModel.complete(Unit)
        runCurrent()
        assertEquals(AgentRunState.NEEDS_REVIEW, setup.journal.readRun(runId)!!.run.state)
    }

    @Test
    fun formatVerifiedSummaryForModelRespectsMaxCharsAndRedactsSecrets() {
        val baseRun = AgentRuntimeFixtures.run(state = AgentRunState.RUNNING)
        val handoff = AgentExecutionHandoff(
            run = baseRun,
            spent = AgentSpentBudget(modelAttempts = 1, toolInvocations = 2),
            entries = emptyList(),
            nextStepIndex = 2,
            reason = "escalation\nreason",
            verifiedSubGoalIds = listOf("g1", "g2"),
            executedStepSummaries = listOf("Authorization: Bearer supersecret999"),
            lastObservationJson = """{"password":"pw123","detail":"${"x".repeat(800)}"}""",
            hadSideEffects = true,
            pendingInterjections = listOf("api_key=key999 wait")
        )
        assertEquals("", handoff.formatVerifiedSummaryForModel(maxChars = 0))
        val compact = handoff.formatVerifiedSummaryForModel(maxChars = 140)
        assertTrue(compact.length <= 140)
        assertTrue(compact.endsWith("…"))

        val full = handoff.formatVerifiedSummaryForModel(maxChars = 1800)
        assertTrue(full.length <= 1800)
        assertFalse(full.contains("supersecret999"))
        assertFalse(full.contains("pw123"))
        assertFalse(full.contains("key999"))
        assertTrue(full.contains("[REDACTED]"))
        assertNotNull(full)
    }

    private fun pairedEntry(
        invocationId: String,
        toolKey: String,
        jsonResult: String
    ): List<AgentTranscriptEntry> = listOf(
        AgentTranscriptEntry.AssistantEnvelope("{\"l2\":\"$invocationId\"}"),
        AgentTranscriptEntry.ToolResult(
            invocationId = invocationId,
            callHash = "hash-$invocationId",
            toolKey = toolKey,
            result = AgentJsonValue.Obj(listOf("raw" to AgentJsonValue.Str(jsonResult)))
        )
    )

    private fun descriptorFor(
        toolKey: String,
        displayName: String,
        description: String,
        schemaJson: String,
        sideEffect: AgentToolSideEffect
    ): AgentToolDescriptor {
        val compiled = validator.validateToolSchema(schemaJson) as AgentSchemaValidation.Supported
        return AgentToolDescriptor(
            toolKey = toolKey,
            version = "1",
            displayName = displayName,
            description = description,
            schemaJson = compiled.canonicalSchemaJson,
            schemaHash = compiled.schemaHash,
            sideEffect = sideEffect,
            dataClass = AgentDataClass.PRIVATE
        )
    }

    private fun noopExecutor(descriptor: AgentToolDescriptor) = object : AgentToolExecutor {
        override val descriptor: AgentToolDescriptor = descriptor
        override suspend fun execute(
            command: com.muyuchat.core.agent.contract.FrozenToolCommand,
            context: com.muyuchat.core.agent.contract.AgentToolContext
        ): AgentToolResult = AgentToolResult(AgentToolResultStatus.SUCCEEDED, "ok", "{}")
    }

    private data class Setup(
        val owner: AgentRunOwner,
        val journal: InMemoryAgentJournal,
        val ids: SequentialAgentIdGenerator
    )

    private fun buildSetup(
        scope: CoroutineScope,
        queues: AgentInterjectionQueues = AgentInterjectionQueues(wallClockMillis = { 10L }),
        catalog: FakeToolCatalog = FakeToolCatalog(emptyMap()),
        infer: suspend (AgentModelRequest) -> AgentModelResult,
        outcomeHook: (suspend (AgentDirectExecutionContext) -> AgentDirectExecutionOutcome)? = null,
        toolSelector: AgentToolSelector? = null,
        toolDiscloser: AgentToolDiscloser? = null,
        sharedDispatchGuard: AgentUnifiedDispatchGuard? = null,
        commandHook: RecordingFrozenCommandHook? = null,
        journalOverride: InMemoryAgentJournal? = null,
        budgetOverride: AgentBudget? = null
    ): Setup {
        val journal = journalOverride ?: InMemoryAgentJournal()
        val port = object : AgentModelPort {
            override suspend fun infer(
                request: AgentModelRequest,
                progress: AgentModelProgressSink
            ): AgentModelResult = infer(request)

            override suspend fun requestStop(attempt: AgentModelAttemptRef): AgentStopDispatch =
                AgentStopDispatch(accepted = false)
        }
        val loop = AgentPromptedLoopCoordinator(
            decoderFactory = { keys -> PromptedV1TurnDecoder(PromptedV1Decoder({ keys }, codec)) },
            serializer = AgentPromptedTranscriptSerializer(codec),
            systemPromptBuilder = AgentPromptedSystemPromptBuilder(),
            catalogProvider = { _, _ -> catalog },
            schemaValidator = validator,
            journal = journal,
            toolLedger = journal,
            modelPort = port,
            budgetPolicy = AgentBudgetPolicy(clock),
            contextAssembler = AgentContextAssembler(AgentPromptedTranscriptSerializer(codec), codec = codec),
            commandHook = commandHook ?: RecordingFrozenCommandHook(ledger = journal),
            artifactVerifier = FakeArtifactVerifier(),
            ids = ids,
            clock = clock,
            interjectionQueues = queues,
            directExecutionOutcomeHook = outcomeHook,
            toolSelector = toolSelector,
            sharedDispatchGuard = sharedDispatchGuard,
            toolDiscloser = toolDiscloser
        )
        val owner = AgentRunOwner(
            journal = journal,
            ledger = journal,
            taskReader = journal,
            questionReader = journal,
            approvalReader = journal,
            toolLedger = journal,
            toolAuthorization = JournalToolAuthorization(journal),
            specProvider = budgetOverride?.let { b ->
                FixedRunSpecProvider(
                    spec = com.muyuchat.core.agent.runtime.run.AgentRunSpec(
                        modelBinding = AgentRuntimeFixtures.binding(),
                        policy = AgentRunPolicy(),
                        budget = b
                    )
                )
            } ?: FixedRunSpecProvider(),
            executor = loop,
            processor = AgentCommandProcessor(scope),
            clock = clock,
            wallClockMillis = { clock.nowMillis() },
            ids = ids,
            scope = scope,
            interjectionQueues = queues
        )
        return Setup(owner, journal, ids)
    }

    private suspend fun startOneTask(
        setup: Setup,
        goal: String,
        budget: AgentBudget = AgentBudget()
    ): String {
        val created = setup.owner.createTask(
            CreateAgentTask(
                commandId = setup.ids.nextId("cmd"),
                goal = goal,
                displayTitle = goal.take(20),
                modelBinding = AgentRuntimeFixtures.binding(),
                policy = AgentRunPolicy(),
                budget = budget
            )
        )
        assertTrue(created is AgentCommandResult.Accepted)
        val task = setup.journal.allTasks().last()
        val started = setup.owner.startRun(
            StartAgentRun(setup.ids.nextId("cmd"), task.taskId, task.revision)
        ) as AgentCommandResult.Accepted
        return started.runId!!
    }

    private suspend fun kotlinx.coroutines.test.TestScope.runOneTask(
        setup: Setup,
        goal: String,
        budget: AgentBudget = AgentBudget()
    ): AgentRun {
        val runId = startOneTask(setup, goal, budget)
        runCurrent()
        return setup.journal.readRun(runId)!!.run
    }
}
