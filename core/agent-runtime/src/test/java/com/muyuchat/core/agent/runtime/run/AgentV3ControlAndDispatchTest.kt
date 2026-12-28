package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentBudget
import com.muyuchat.core.agent.contract.AgentCommandResult
import com.muyuchat.core.agent.contract.AgentDisplayStatus
import com.muyuchat.core.agent.contract.AgentErrorCodes
import com.muyuchat.core.agent.contract.AgentEventTypes
import com.muyuchat.core.agent.contract.AgentEvidenceSourceKind
import com.muyuchat.core.agent.contract.AgentGoalEvidence
import com.muyuchat.core.agent.contract.AgentGoalKind
import com.muyuchat.core.agent.contract.AgentGoalSpec
import com.muyuchat.core.agent.contract.AgentGoalVerdictKind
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
import com.muyuchat.core.agent.contract.AgentToolResult
import com.muyuchat.core.agent.contract.AgentToolResultStatus
import com.muyuchat.core.agent.contract.CancelAgentRun
import com.muyuchat.core.agent.contract.ContinueAgentTask
import com.muyuchat.core.agent.contract.CreateAgentTask
import com.muyuchat.core.agent.contract.CreateRunTransition
import com.muyuchat.core.agent.contract.CreateTaskTransition
import com.muyuchat.core.agent.contract.EditUserInterjection
import com.muyuchat.core.agent.contract.FrozenToolCommand
import com.muyuchat.core.agent.contract.PauseAgentRun
import com.muyuchat.core.agent.contract.RetractUserInterjection
import com.muyuchat.core.agent.contract.StartAgentRun
import com.muyuchat.core.agent.contract.ToolInvocationStatus
import com.muyuchat.core.agent.contract.UpdateRunTransition
import com.muyuchat.core.agent.runtime.AgentJsonValue
import com.muyuchat.core.agent.runtime.AgentTranscriptEntry
import com.muyuchat.core.agent.runtime.context.AgentContextAssembler
import com.muyuchat.core.agent.runtime.journal.AgentFrozenInvocation
import com.muyuchat.core.agent.runtime.journal.AgentToolInvocationRecord
import com.muyuchat.core.agent.runtime.journal.AgentToolProposal
import com.muyuchat.core.agent.runtime.journal.AgentToolScope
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
import com.muyuchat.core.agent.runtime.testing.QueueModelPort
import com.muyuchat.core.agent.runtime.testing.RecordingFrozenCommandHook
import com.muyuchat.core.agent.runtime.testing.RecordingToolExecutor
import com.muyuchat.core.agent.runtime.validation.AgentV1ToolSpecs
import com.muyuchat.core.agent.runtime.validation.SupportedToolSchemaValidator
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic Agent 3.0 R04/R05 control, steering, unified dispatch, and recovery tests.
 *
 * Covers cases.csv M17, M18, M19, M20, M21, M22, M23, and M40 with zero sleeps or timing races.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AgentV3ControlAndDispatchTest {

    private val validator = SupportedToolSchemaValidator()
    private val codec = StrictAgentJsonCodec()
    private val clock = ManualAgentMonotonicClock(WALL_NOW)
    private val ids = SequentialAgentIdGenerator("v3")
    private val readDescriptor =
        AgentV1ToolSpecs.descriptor(AgentV1ToolSpecs.WORKSPACE_READ_TEXT, validator)

    // ---- M17: manual takeover blocks delayed model writes ----

    @Test
    fun m17_manualTakeoverBlocksDelayedModelToolWrite() = runTest {
        val (journal, task, run) = setupLoopRun("m17")
        val queues = AgentInterjectionQueues(ids = ids, wallClockMillis = { clock.nowMillis() })
        val guard = AgentUnifiedDispatchGuard(queues, AgentLoopGuiGuard(codec), codec)
        val executor = RecordingToolExecutor(readDescriptor)
        val modelEntered = CompletableDeferred<Unit>()
        val releaseDelayedWrite = CompletableDeferred<Unit>()

        val port = object : AgentModelPort {
            override suspend fun infer(
                request: AgentModelRequest,
                progress: AgentModelProgressSink
            ): AgentModelResult {
                modelEntered.complete(Unit)
                releaseDelayedWrite.await()
                return AgentModelResult.Success(AgentTestFixtures.toolEnvelope())
            }

            override suspend fun requestStop(attempt: AgentModelAttemptRef): AgentStopDispatch =
                AgentStopDispatch(accepted = false)
        }

        val loop = buildLoop(
            journal = journal,
            port = port,
            catalog = FakeToolCatalog(mapOf(readDescriptor.toolKey to executor)),
            queues = queues,
            dispatchGuard = guard
        )

        val job = async { loop.execute(run, task, null, AgentModelProgressSink { }) }
        modelEntered.await()

        // User takes over manually (RUNNING -> PAUSING -> PAUSED) using the latest live revision
        // because MODEL_ATTEMPT_STARTED already incremented the journal revision.
        val live = journal.readRun(run.runId)!!.run
        val pausing = live.copy(
            state = AgentRunState.PAUSING,
            reason = AgentPauseReason.USER_REQUESTED,
            revision = live.revision + 1L,
            updatedAtMillis = clock.nowMillis()
        )
        journal.commit(UpdateRunTransition("m17-pausing", pausing, AgentDisplayStatus.PAUSING, live.revision))
        val guardOnPausing = guard.checkPreDispatch(
            UnifiedPreDispatchRequest(
                runId = run.runId,
                taskId = task.taskId,
                expectedRevision = pausing.revision,
                toolKey = "device.screen",
                normalizedArgumentsJson = """{"action":"tap","text":"Submit"}""",
                sideEffecting = true,
                expectedEpoch = run.epoch
            )
        ) { journal.readRun(it)?.run }
        assertEquals(
            UnifiedDispatchBlockReason.RUN_NOT_DISPATCHABLE,
            (guardOnPausing as UnifiedPreDispatchDecision.Block).reason
        )

        val paused = pausing.copy(
            state = AgentRunState.PAUSED,
            revision = pausing.revision + 1L,
            updatedAtMillis = clock.nowMillis()
        )
        journal.commit(UpdateRunTransition("m17-paused", paused, AgentDisplayStatus.PAUSED, pausing.revision))

        releaseDelayedWrite.complete(Unit)
        val result = job.await()
        assertFalse("delayed model write must not complete after manual takeover", result is AgentLoopResult.Completed)
        assertEquals(0, executor.executeCount)
        assertEquals(AgentRunState.PAUSED, journal.readRun(run.runId)!!.run.state)
    }

    // ---- M18: resource/page change during approval requires fresh observation ----

    @Test
    fun m18_stalePageOrChangedResourceDuringApprovalBlocksMutatingDispatch() = runTest {
        val queues = AgentInterjectionQueues(ids = ids, wallClockMillis = { clock.nowMillis() })
        val guard = AgentUnifiedDispatchGuard(queues, AgentLoopGuiGuard(codec), codec)
        val live = AgentRuntimeFixtures.run(taskId = "task-m18", state = AgentRunState.RUNNING)
            .copy(revision = 5L, epoch = 2L)
        val writeArgs = """{"action":"input","text":"updated"}"""

        // File/page changed while waiting for human approval -> STALE_SCREEN recorded.
        val post = guard.recordPostDispatch(
            runId = live.runId,
            toolKey = "device.screen",
            normalizedArgumentsJson = """{"action":"read"}""",
            result = AgentToolResult(
                status = AgentToolResultStatus.SUCCEEDED,
                summary = "page changed during approval",
                dataJson = """{"schemaVersion":1,"ok":true,"data":{"guiOutcome":"STALE_SCREEN","pageSignature":"page-v2"}}"""
            ),
            sideEffecting = false
        )
        assertTrue(post.requiresFreshObserve)

        val blocked = guard.checkPreDispatch(
            UnifiedPreDispatchRequest(
                runId = live.runId,
                taskId = live.taskId,
                expectedRevision = live.revision,
                toolKey = "device.screen",
                normalizedArgumentsJson = writeArgs,
                sideEffecting = true,
                expectedEpoch = live.epoch
            )
        ) { live }
        assertTrue(blocked is UnifiedPreDispatchDecision.Block)
        assertEquals(
            UnifiedDispatchBlockReason.GUI_STALE_SCREEN_BLOCKED,
            (blocked as UnifiedPreDispatchDecision.Block).reason
        )

        // Read-only re-observation remains allowed and clears stale state once SATISFIED.
        val observeDecision = guard.checkPreDispatch(
            UnifiedPreDispatchRequest(
                runId = live.runId,
                taskId = live.taskId,
                expectedRevision = live.revision,
                toolKey = "device.screen",
                normalizedArgumentsJson = """{"action":"read"}""",
                sideEffecting = false,
                expectedEpoch = live.epoch
            )
        ) { live }
        assertEquals(UnifiedPreDispatchDecision.Allow, observeDecision)
    }

    // ---- M19: dispatched but receipt lost -> reconcile/unknown, never replay ----

    @Test
    fun m19_dispatchedInvocationWithLostReceiptReturnsUnknownWithoutReplay() = runTest {
        val (journal, task, run) = setupLoopRun("m19")
        val queues = AgentInterjectionQueues(ids = ids, wallClockMillis = { clock.nowMillis() })
        val guard = AgentUnifiedDispatchGuard(queues, AgentLoopGuiGuard(codec), codec)
        val executor = RecordingToolExecutor(readDescriptor)
        val port = QueueModelPort(
            mutableListOf(AgentModelResult.Success(AgentTestFixtures.finalEnvelope("reviewed-unknown")))
        )
        val loop = buildLoop(
            journal = journal,
            port = port,
            catalog = FakeToolCatalog(mapOf(readDescriptor.toolKey to executor)),
            queues = queues,
            dispatchGuard = guard
        )

        val command = frozenCommand(run, invocationId = "inv-m19")
        recordValidatedAndMarkRunning(journal, task, run, command)

        val result = loop.execute(
            run = run,
            task = task,
            resume = AgentLoopResume(
                transcript = AgentLoopTranscript(
                    entries = listOf(AgentTranscriptEntry.AssistantEnvelope(AgentTestFixtures.toolEnvelope())),
                    nextStepIndex = 1,
                    repairsUsed = 0
                ),
                toolDecision = AgentResumeToolDecision.Authorized(
                    authorization = AuthorizedToolCommand(
                        command = command,
                        approvalId = "appr-m19",
                        basis = AgentToolAuthorizationBasis.APPROVED_ONCE
                    ),
                    callHash = CALL_HASH
                )
            ),
            progress = AgentModelProgressSink { }
        )

        // Must never replay an already-dispatched invocation or downgrade RUNNING to NOT_EXECUTED.
        assertEquals(0, executor.executeCount)
        assertEquals(ToolInvocationStatus.RUNNING, journal.readInvocation(command.invocationId)!!.status)
        val obs = result.transcript.entries
            .filterIsInstance<AgentTranscriptEntry.ToolResult>()
            .first()
        assertEquals(AgentToolResultStatus.UNKNOWN.name, stringField(obs.result, "status"))
        assertEquals(true, boolField(obs.result, "possibleSideEffects"))
    }

    // ---- M20: queued interjection edit vs withdraw competition ----

    @Test
    fun m20_concurrentEditAndWithdrawYieldSingleCoherentOutcomeAndReceipt() = runTest {
        val queues = AgentInterjectionQueues(ids = ids, wallClockMillis = { clock.nowMillis() })
        val setup = buildOwner(
            scope = backgroundScope,
            executor = AgentRunExecutor { run, _, _, _ ->
                CompletableDeferred<AgentLoopResult>().await()
            },
            queues = queues
        )
        val task = createTask(setup, "m20-goal")
        val runId = startRun(setup, task, "m20-start")
        runCurrent()
        val revision = revOf(setup, runId)

        val offered = setup.owner.offerInterjection(runId, "cmd-m20-offer", "original")
            as AgentInterjectionEnqueue.Accepted
        val gate = CompletableDeferred<Unit>()
        val editDeferred = async {
            gate.await()
            setup.owner.editInterjection(
                EditUserInterjection("cmd-m20-edit", runId, revision, offered.id, "edited")
            )
        }
        val withdrawDeferred = async {
            gate.await()
            setup.owner.retractInterjection(
                RetractUserInterjection("cmd-m20-retract", runId, revision, offered.id)
            )
        }
        gate.complete(Unit)
        runCurrent()

        val editRes = editDeferred.await()
        val withdrawRes = withdrawDeferred.await()

        // Withdraw always succeeds (either before or after edit); if withdraw ran first, edit must
        // report INTERJECTION_ALREADY_WITHDRAWN instead of resurrecting the entry.
        assertTrue("withdraw must settle accepted: $withdrawRes", withdrawRes is AgentCommandResult.Accepted)
        if (editRes is AgentCommandResult.Rejected) {
            assertEquals(AgentErrorCodes.INTERJECTION_ALREADY_WITHDRAWN, editRes.error.code)
        } else {
            assertTrue(editRes is AgentCommandResult.Accepted)
        }
        assertEquals(InterjectionStatus.WITHDRAWN, queues.statusOf(runId, offered.id))
        assertTrue(setup.owner.pendingInterjections(runId).isEmpty())

        // Once claimed at a barrier, both edit and withdraw must reject without altering claimed data.
        val offered2 = setup.owner.offerInterjection(runId, "cmd-m20-offer-2", "keep-me")
            as AgentInterjectionEnqueue.Accepted
        val claimed = queues.claimAtBarrier(runId, "req-m20", clock.nowMillis())
        assertEquals(listOf(offered2.id), claimed.map { it.id })
        val editClaimed = setup.owner.editInterjection(
            EditUserInterjection("cmd-m20-edit-claimed", runId, revision, offered2.id, "overwrite")
        )
        val retractClaimed = setup.owner.retractInterjection(
            RetractUserInterjection("cmd-m20-retract-claimed", runId, revision, offered2.id)
        )
        assertEquals(
            AgentErrorCodes.INTERJECTION_ALREADY_DELIVERED,
            (editClaimed as AgentCommandResult.Rejected).error.code
        )
        assertEquals(
            AgentErrorCodes.INTERJECTION_ALREADY_DELIVERED,
            (retractClaimed as AgentCommandResult.Rejected).error.code
        )
        assertEquals(InterjectionStatus.CLAIMED, queues.statusOf(runId, offered2.id))
    }

    // ---- M21: 8 items -> 2 items steering invalidates stale candidate and old goalVersion ----

    @Test
    fun m21_steeringEightItemsToTwoDiscardsStaleFinalAndOutputsOnlyTwo() = runTest {
        val (journal, task, run) = setupLoopRun("m21", goal = "list 8 items")
        val queues = AgentInterjectionQueues(ids = ids, wallClockMillis = { clock.nowMillis() })
        val modelEntered = CompletableDeferred<Unit>()
        val releaseEightItemCandidate = CompletableDeferred<Unit>()
        var attempts = 0

        val port = object : AgentModelPort {
            override suspend fun infer(
                request: AgentModelRequest,
                progress: AgentModelProgressSink
            ): AgentModelResult {
                attempts += 1
                return if (attempts == 1) {
                    modelEntered.complete(Unit)
                    releaseEightItemCandidate.await()
                    AgentModelResult.Success(AgentTestFixtures.finalEnvelope("1,2,3,4,5,6,7,8"))
                } else {
                    assertTrue(request.messages.any { it.content.contains("改成只列两项") })
                    AgentModelResult.Success(AgentTestFixtures.finalEnvelope("1,2"))
                }
            }

            override suspend fun requestStop(attempt: AgentModelAttemptRef): AgentStopDispatch =
                AgentStopDispatch(accepted = false)
        }

        val loop = buildLoop(
            journal = journal,
            port = port,
            catalog = FakeToolCatalog(emptyMap()),
            queues = queues
        )
        val running = async { loop.execute(run, task, null, AgentModelProgressSink { }) }
        modelEntered.await()

        val steer = queues.offerEntryWithId(run.runId, "cmd-m21", "改成只列两项", 10L)
            as AgentInterjectionEnqueue.Accepted
        releaseEightItemCandidate.complete(Unit)

        val result = running.await() as AgentLoopResult.Completed
        assertEquals("1,2", result.finalText)
        assertEquals(2, attempts)
        assertEquals(InterjectionStatus.INCLUDED, queues.statusOf(run.runId, steer.id))

        // Goal-version judge also rejects stale v1 evidence and blocks commit while steer is pending.
        val v2Goal = AgentGoalSpec(
            goalVersion = 2,
            kind = AgentGoalKind.LIST,
            subject = "items.summary",
            requiredFields = listOf("item_1", "item_2")
        )
        val staleV1Evidence = listOf(
            AgentGoalEvidence("e1", 1, "items.summary", "item_1", "a", AgentEvidenceSourceKind.TOOL_RESULT, "t1", 1L),
            AgentGoalEvidence("e2", 1, "items.summary", "item_2", "b", AgentEvidenceSourceKind.TOOL_RESULT, "t2", 2L)
        )
        val staleVerdict = AgentGoalCompletionJudge.evaluate(
            AgentGoalJudgeInput(goal = v2Goal, evidence = staleV1Evidence)
        )
        assertFalse(staleVerdict.canClaimCompleted)
        assertEquals(listOf("item_1", "item_2"), staleVerdict.missingFields)

        val freshV2Evidence = staleV1Evidence.map { it.copy(goalVersion = 2) }
        val pendingSteerVerdict = AgentGoalCompletionJudge.evaluate(
            AgentGoalJudgeInput(goal = v2Goal, evidence = freshV2Evidence, pendingSteer = true)
        )
        assertEquals(AgentGoalVerdictKind.REPLAN, pendingSteerVerdict.verdict)
        assertFalse(pendingSteerVerdict.canClaimCompleted)
    }

    // ---- M22: cancel queued run leaves running run unaffected ----

    @Test
    fun m22_cancellingQueuedRunLeavesRunningRunUninterrupted() = runTest {
        val releaseA = CompletableDeferred<Unit>()
        val execCounts = ConcurrentHashMap<String, AtomicInteger>()
        val setup = buildOwner(
            scope = backgroundScope,
            executor = AgentRunExecutor { run, _, _, _ ->
                execCounts.getOrPut(run.runId) { AtomicInteger(0) }.incrementAndGet()
                releaseA.await()
                AgentLoopResult.Completed(run, AgentLoopTranscript(emptyList(), 1, 0), "a-done", emptyList())
            }
        )
        val tA = createTask(setup, "m22-a")
        val tB = createTask(setup, "m22-b")
        val rA = startRun(setup, tA, "m22-sa")
        val rB = startRun(setup, tB, "m22-sb")
        runCurrent()

        assertEquals(AgentRunState.RUNNING, stateOf(setup, rA))
        assertEquals(AgentRunState.QUEUED, stateOf(setup, rB))

        val cancelB = setup.owner.requestCancel(CancelAgentRun("m22-cb", rB, revOf(setup, rB)))
        assertTrue(cancelB is AgentCommandResult.Accepted)
        runCurrent()

        assertEquals(AgentRunState.CANCELLED, stateOf(setup, rB))
        assertEquals(0, execCounts[rB]?.get() ?: 0)
        assertEquals(AgentRunState.RUNNING, stateOf(setup, rA))

        releaseA.complete(Unit)
        runCurrent()
        assertEquals(AgentRunState.SUCCEEDED, stateOf(setup, rA))
        assertEquals(1, execCounts[rA]?.get() ?: 0)
        assertEquals(0, setup.owner.activeCount)
    }

    // ---- M23: stop + queue promotion race + repeated stop never cancels successor ----

    @Test
    fun m23_stopAndRepeatedStaleCancelNeverCancelPromotedSuccessor() = runTest {
        val releaseB = CompletableDeferred<Unit>()
        val gates = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
        val execCounts = ConcurrentHashMap<String, AtomicInteger>()
        val setup = buildOwner(
            scope = backgroundScope,
            executor = AgentRunExecutor { run, _, _, _ ->
                execCounts.getOrPut(run.runId) { AtomicInteger(0) }.incrementAndGet()
                gates.getOrPut(run.runId) { CompletableDeferred() }.await()
                AgentLoopResult.Completed(run, AgentLoopTranscript(emptyList(), 1, 0), "ok-${run.runId}", emptyList())
            }
        )
        val tA = createTask(setup, "m23-a")
        val tB = createTask(setup, "m23-b")
        val tC = createTask(setup, "m23-c")
        val rA = startRun(setup, tA, "m23-sa")
        val rB = startRun(setup, tB, "m23-sb")
        val rC = startRun(setup, tC, "m23-sc")
        runCurrent()

        val staleRevA = revOf(setup, rA)
        val epochA = setup.journal.readRun(rA)!!.run.epoch

        // Stop A and cancel B while A winds down -> C must be promoted cleanly exactly once.
        assertTrue(setup.owner.requestCancel(CancelAgentRun("m23-ca", rA, staleRevA)) is AgentCommandResult.Accepted)
        assertTrue(setup.owner.requestCancel(CancelAgentRun("m23-cb", rB, revOf(setup, rB))) is AgentCommandResult.Accepted)
        runCurrent()

        assertEquals(AgentRunState.CANCELLED, stateOf(setup, rA))
        assertEquals(AgentRunState.CANCELLED, stateOf(setup, rB))
        assertEquals(AgentRunState.RUNNING, stateOf(setup, rC))
        assertEquals(0, execCounts[rB]?.get() ?: 0)
        assertEquals(1, execCounts[rC]?.get() ?: 0)

        // Repeated stale cancel targeting already-CANCELLED rA is an idempotent no-op for rA,
        // and foreign-epoch settlement targeting rC must be rejected; both leave rC running.
        val lateCancel = setup.owner.requestCancel(CancelAgentRun("m23-ca-late", rA, staleRevA))
        assertTrue(lateCancel is AgentCommandResult.Accepted && lateCancel.runId == rA)
        assertEquals(AgentRunState.CANCELLED, stateOf(setup, rA))
        assertTrue(
            setup.owner.reportStopSettlement(
                AgentStopSettlementReceipt(rC, epochA + 1L, AgentRunStopSettlement.Released("foreign-epoch"))
            ) is AgentCommandResult.Rejected
        )
        assertEquals(AgentRunState.RUNNING, stateOf(setup, rC))

        gates.getOrPut(rC) { releaseB }.complete(Unit)
        runCurrent()
        assertEquals(AgentRunState.SUCCEEDED, stateOf(setup, rC))
        assertEquals(1, execCounts[rC]?.get() ?: 0)
        assertEquals(
            1,
            setup.journal.allEvents(rC).count { it.type == AgentEventTypes.RUN_TERMINAL }
        )
        assertEquals(0, setup.owner.activeCount)
    }

    // ---- M40: persisted interjection recovery & hydration never duplicates or fabricates ----

    @Test
    fun m40_carriedInterjectionPreservesIdentitySoAckPreventsDuplicateReplayAcrossContinue() = runTest {
        val persistence = InMemoryAgentInterjectionPersistence()
        val queues = AgentInterjectionQueues(
            ids = ids,
            persistence = persistence,
            wallClockMillis = { clock.nowMillis() }
        )
        val pauseRun2 = CompletableDeferred<Unit>()
        var calls = 0
        val seenByRun = LinkedHashMap<String, List<String>>()

        val setup = buildOwner(
            scope = backgroundScope,
            executor = AgentRunExecutor { run, _, _, _ ->
                calls += 1
                when (calls) {
                    1 -> AgentLoopResult.Paused(
                        run = run,
                        transcript = AgentLoopTranscript(emptyList(), 1, 0),
                        reason = AgentPauseReason.USER_REQUESTED,
                        error = null
                    )
                    2 -> {
                        val claimed = queues.claimAtBarrier(run.runId, "req-r2", clock.nowMillis())
                        seenByRun[run.runId] = claimed.map { it.text }
                        queues.acknowledgeIncluded(run.runId, "req-r2", claimed.map { it.id })
                        pauseRun2.await()
                        AgentLoopResult.Paused(
                            run = run,
                            transcript = AgentLoopTranscript(emptyList(), 2, 0),
                            reason = AgentPauseReason.USER_REQUESTED,
                            error = null
                        )
                    }
                    else -> {
                        val claimed = queues.claimAtBarrier(run.runId, "req-r3", clock.nowMillis())
                        seenByRun[run.runId] = claimed.map { it.text }
                        AgentLoopResult.Completed(run, AgentLoopTranscript(emptyList(), 3, 0), "done", emptyList())
                    }
                }
            },
            queues = queues,
            persistence = persistence
        )
        val task = createTask(setup, "m40-goal")
        val r1 = startRun(setup, task, "m40-s1")
        runCurrent()
        assertEquals(AgentRunState.PAUSED, stateOf(setup, r1))

        // Persist an old-style unapplied record on paused run r1.
        persistence.saveChecked(
            PersistedInterjectionRecord(
                commandId = "old-cmd-1",
                interjectionId = "old-ij-1",
                version = 1L,
                chatSessionId = "chat-m40",
                taskId = task.taskId,
                runId = r1,
                revision = revOf(setup, r1),
                text = "apply once only",
                status = InterjectionStatus.QUEUED,
                createdAtMillis = 100L,
                updatedAtMillis = 100L
            )
        )

        val r2 = (setup.owner.continueTask(
            ContinueAgentTask("m40-cont-2", task.taskId, setup.journal.readTask(task.taskId)!!.revision)
        ) as AgentCommandResult.Accepted).runId!!
        runCurrent()
        assertEquals(listOf("apply once only"), seenByRun[r2])
        // Durable row for r2 must now be INCLUDED, so no phantom QUEUED row remains.
        assertTrue(
            "expected no unapplied rows left after ack on r2, got ${persistence.listUnappliedForRun(r2)}",
            persistence.listUnappliedForRun(r2).isEmpty()
        )

        pauseRun2.complete(Unit)
        runCurrent()
        assertEquals(AgentRunState.PAUSED, stateOf(setup, r2))

        val r3 = (setup.owner.continueTask(
            ContinueAgentTask("m40-cont-3", task.taskId, setup.journal.readTask(task.taskId)!!.revision)
        ) as AgentCommandResult.Accepted).runId!!
        runCurrent()
        assertEquals(AgentRunState.SUCCEEDED, stateOf(setup, r3))
        assertTrue("already-applied interjection must not replay on r3", seenByRun[r3].orEmpty().isEmpty())

        // Cold-start disposition: PAUSED/WAITING_* stay untouched; INTERRUPTED restores; SUCCEEDED surfaces once.
        val legacyRec = PersistedInterjectionRecord(
            commandId = "leg-cmd",
            interjectionId = "leg-ij",
            version = 1L,
            taskId = task.taskId,
            runId = "legacy-run",
            text = "resume me",
            status = InterjectionStatus.CLAIMED,
            createdAtMillis = 50L,
            updatedAtMillis = 50L
        )
        assertEquals(
            InterjectionRecoveryDisposition.KEEP_FOR_PAUSED,
            AgentInterjectionRecoveryClassifier.classify(AgentRunState.PAUSED, legacyRec.status)
        )
        assertEquals(
            InterjectionRecoveryDisposition.KEEP_FOR_APPROVAL,
            AgentInterjectionRecoveryClassifier.classify(AgentRunState.WAITING_APPROVAL, legacyRec.status)
        )
        assertEquals(
            InterjectionRecoveryDisposition.KEEP_FOR_USER_ANSWER,
            AgentInterjectionRecoveryClassifier.classify(AgentRunState.WAITING_USER, legacyRec.status)
        )
        assertEquals(
            InterjectionRecoveryDisposition.RESTORE_TO_QUEUE,
            AgentInterjectionRecoveryClassifier.classify(AgentRunState.INTERRUPTED, legacyRec.status)
        )
        assertEquals(
            InterjectionRecoveryDisposition.SURFACE_TO_CHAT_UNAPPLIED,
            AgentInterjectionRecoveryClassifier.classify(AgentRunState.SUCCEEDED, legacyRec.status)
        )
    }

    // ---- helpers ----

    private data class LoopSetup(
        val journal: InMemoryAgentJournal,
        val task: AgentTask,
        val run: AgentRun
    )

    private suspend fun setupLoopRun(
        tag: String,
        goal: String = "read brief"
    ): LoopSetup {
        val journal = InMemoryAgentJournal()
        val task = AgentRuntimeFixtures.task(taskId = "task-$tag", goal = goal)
        journal.commit(CreateTaskTransition("$tag-task", task))
        val run = AgentRuntimeFixtures.run(runId = "run-$tag", taskId = task.taskId, state = AgentRunState.RUNNING)
        journal.commit(
            CreateRunTransition(
                commandId = "$tag-run",
                run = run,
                taskRevision = task.revision,
                taskDisplay = AgentDisplayStatus.RUNNING
            )
        )
        return LoopSetup(journal, task, run)
    }

    private fun buildLoop(
        journal: InMemoryAgentJournal,
        port: AgentModelPort,
        catalog: FakeToolCatalog,
        queues: AgentInterjectionQueues,
        dispatchGuard: AgentUnifiedDispatchGuard? = null
    ): AgentPromptedLoopCoordinator = AgentPromptedLoopCoordinator(
        decoderFactory = { keys -> PromptedV1TurnDecoder(PromptedV1Decoder({ keys }, codec)) },
        serializer = AgentPromptedTranscriptSerializer(codec),
        systemPromptBuilder = AgentPromptedSystemPromptBuilder(),
        catalogProvider = AgentRunToolCatalogProvider { _, _ -> catalog },
        schemaValidator = validator,
        journal = journal,
        toolLedger = journal,
        modelPort = port,
        budgetPolicy = AgentBudgetPolicy(clock),
        contextAssembler = AgentContextAssembler(AgentPromptedTranscriptSerializer(codec), codec = codec),
        commandHook = RecordingFrozenCommandHook(),
        artifactVerifier = FakeArtifactVerifier(),
        ids = ids,
        clock = clock,
        wallClockMillis = { clock.nowMillis() },
        interjectionQueues = queues,
        sharedDispatchGuard = dispatchGuard
    )

    private fun frozenCommand(run: AgentRun, invocationId: String): FrozenToolCommand = FrozenToolCommand(
        invocationId = invocationId,
        runId = run.runId,
        stepId = "step-$invocationId",
        callOrdinal = 0,
        toolKey = readDescriptor.toolKey,
        toolVersion = readDescriptor.version,
        schemaHash = readDescriptor.schemaHash,
        normalizedArgumentsJson = """{"limit":4096,"offset":0,"path":"inputs/brief.txt"}""",
        argumentsHash = "a".repeat(64),
        resourceFingerprint = "v3-resource-fingerprint",
        runEpoch = run.epoch,
        policyVersion = run.policy.policyVersion,
        expiresAtMillis = WALL_NOW + 8_000_000L
    )

    private suspend fun recordValidatedAndMarkRunning(
        journal: InMemoryAgentJournal,
        task: AgentTask,
        run: AgentRun,
        command: FrozenToolCommand
    ) {
        val proposed = journal.recordProposed(
            AgentToolProposal(
                invocationId = command.invocationId,
                runId = run.runId,
                taskId = task.taskId,
                stepId = command.stepId,
                stepIndex = 0,
                callOrdinal = command.callOrdinal,
                toolKey = readDescriptor.toolKey,
                toolVersion = readDescriptor.version,
                schemaHash = readDescriptor.schemaHash,
                argumentsHash = command.argumentsHash,
                proposedAtMillis = WALL_NOW - 10_000L
            )
        )
        assertTrue(proposed is AgentToolInvocationRecord.Recorded)
        val frozen = journal.recordFrozen(
            AgentFrozenInvocation(
                command = command,
                descriptor = readDescriptor,
                scope = AgentToolScope(
                    taskRoot = "${task.workspaceId}/tasks/${task.taskId}",
                    logicalPaths = listOf("inputs/brief.txt"),
                    expectedOldHash = null,
                    networkDestinations = emptyList()
                ),
                recordedAtMillis = WALL_NOW - 9_000L
            )
        )
        assertTrue(frozen is AgentToolInvocationRecord.Recorded)
        journal.markRunning(command.invocationId, WALL_NOW - 8_000L)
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
        queues: AgentInterjectionQueues = AgentInterjectionQueues(ids, wallClockMillis = { clock.nowMillis() }),
        persistence: AgentInterjectionPersistence? = null
    ): OwnerSetup {
        val journal = InMemoryAgentJournal()
        val localIds = SequentialAgentIdGenerator("ownv3")
        val bindings = mutableMapOf<String, AgentModelBinding>()
        val releasedSettlement = AgentRunStopSettlementSource { rId, rEpoch ->
            AgentStopSettlementReceipt(rId, rEpoch, AgentRunStopSettlement.Released("v3-stop"))
        }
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
            stopSettlementSource = releasedSettlement,
            interjectionQueues = queues,
            interjectionPersistence = persistence
        )
        return OwnerSetup(owner, journal, localIds, bindings)
    }

    private suspend fun createTask(setup: OwnerSetup, goal: String): AgentTask {
        val binding = AgentRuntimeFixtures.binding()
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

    private fun stringField(value: AgentJsonValue, field: String): String? =
        ((value as? AgentJsonValue.Obj)?.fields?.toMap()?.get(field) as? AgentJsonValue.Str)?.value

    private fun boolField(value: AgentJsonValue, field: String): Boolean? =
        ((value as? AgentJsonValue.Obj)?.fields?.toMap()?.get(field) as? AgentJsonValue.Bool)?.value

    private companion object {
        const val CALL_HASH = "dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd"
        const val WALL_NOW = 1_794_000_000_000L
    }
}
