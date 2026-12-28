package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentBudget
import com.muyuchat.core.agent.contract.AgentCommandResult
import com.muyuchat.core.agent.contract.AgentDataClass
import com.muyuchat.core.agent.contract.AgentDisplayStatus
import com.muyuchat.core.agent.contract.AgentErrorCodes
import com.muyuchat.core.agent.contract.AgentEventTypes
import com.muyuchat.core.agent.contract.AgentGoalVerdict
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
import com.muyuchat.core.agent.contract.AgentToolContext
import com.muyuchat.core.agent.contract.AgentToolDescriptor
import com.muyuchat.core.agent.contract.AgentToolExecutor
import com.muyuchat.core.agent.contract.AgentToolResult
import com.muyuchat.core.agent.contract.AgentToolResultStatus
import com.muyuchat.core.agent.contract.AgentToolSideEffect
import com.muyuchat.core.agent.contract.CreateAgentTask
import com.muyuchat.core.agent.contract.CreateRunTransition
import com.muyuchat.core.agent.contract.CreateTaskTransition
import com.muyuchat.core.agent.contract.FrozenToolCommand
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
import com.muyuchat.core.agent.runtime.testing.QueueModelPort
import com.muyuchat.core.agent.runtime.testing.RecordingFrozenCommandHook
import com.muyuchat.core.agent.runtime.validation.AgentV1ToolSpecs
import com.muyuchat.core.agent.runtime.validation.SupportedToolSchemaValidator
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression suite for Agent 3.0 L3 goal-completion gating (ISS-V3-11), monotonic `goalVersion`
 * tracking (ISS-V3-02), post-pre-dispatch tool invocation charging (ISS-V3-09), racing-claim
 * unconfirmed-offer rollback, and deferred-final active-time persistence (ISS-V3-10).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AgentV3L3GoalGateTest {

    private val validator = SupportedToolSchemaValidator()
    private val codec = StrictAgentJsonCodec()
    private val clock = ManualAgentMonotonicClock(WALL_NOW)
    private val ids = SequentialAgentIdGenerator("gate")
    private val readDescriptor =
        AgentV1ToolSpecs.descriptor(AgentV1ToolSpecs.WORKSPACE_READ_TEXT, validator)

    @Test
    fun escalatedL2ToL3PlainFinalWithoutNewToolResultIsRejectedAsNeedsReview() = runTest {
        val (journal, task, run) = setupLoopRun("esc-unverified", goal = "打开电源节省模式")
        val handoffEntries = listOf(
            AgentTranscriptEntry.AssistantEnvelope("""{"step":0}"""),
            AgentTranscriptEntry.ToolResult(
                invocationId = "inv-l2-0",
                callHash = "h-0",
                toolKey = "device.screen",
                result = AgentJsonValue.Obj(
                    listOf("status" to AgentJsonValue.Str("SUCCEEDED"), "ok" to AgentJsonValue.Bool(true))
                )
            )
        )
        val loop = buildLoop(
            journal = journal,
            port = QueueModelPort(
                mutableListOf(AgentModelResult.Success(AgentTestFixtures.finalEnvelope("电源节省模式已打开。")))
            ),
            catalog = FakeToolCatalog(emptyMap()),
            outcomeHook = { ctx ->
                val updatedRun = ctx.emitEvent(ctx.run, "route.direct_l2", "escalate", "inv-l2-0")
                AgentDirectExecutionOutcome.EscalateToModel(
                    AgentExecutionHandoff(
                        run = updatedRun,
                        spent = ctx.spent.copy(toolInvocations = 1),
                        entries = handoffEntries,
                        nextStepIndex = 1,
                        reason = "missing_goal_evidence:enabled"
                    )
                )
            }
        )

        val result = loop.execute(run, task, null, AgentModelProgressSink { })
        assertFalse("escalated bare Final must not succeed: $result", result is AgentLoopResult.Completed)
        val review = result as AgentLoopResult.NeedsReview
        assertEquals(AgentErrorCodes.INTERNAL_INVARIANT, review.error.code)
        assertTrue(review.error.safeMessage.contains("missing_goal_evidence:enabled"))
    }

    @Test
    fun escalatedL2ToL3WithNewSucceededToolResultCanCompleteWhenNoCustomVerifier() = runTest {
        val (journal, task, run) = setupLoopRun("esc-tool-ok", goal = "查看文件并汇报")
        val readExec = object : AgentToolExecutor {
            override val descriptor: AgentToolDescriptor = readDescriptor
            override suspend fun execute(command: FrozenToolCommand, context: AgentToolContext): AgentToolResult =
                AgentRuntimeFixtures.successResult("verified-value")
        }
        var turn = 0
        val port = scriptedPort {
            if (turn++ == 0) {
                AgentModelResult.Success(
                    AgentTestFixtures.toolEnvelope(readDescriptor.toolKey, """{"path":"inputs/a.txt"}""")
                )
            } else {
                AgentModelResult.Success(AgentTestFixtures.finalEnvelope("已核实。"))
            }
        }
        val loop = buildLoop(
            journal = journal,
            port = port,
            catalog = FakeToolCatalog(mapOf(readDescriptor.toolKey to readExec)),
            outcomeHook = { ctx ->
                val updatedRun = ctx.emitEvent(ctx.run, "route.direct_l2", "escalate", "inv-l2-1")
                AgentDirectExecutionOutcome.EscalateToModel(
                    AgentExecutionHandoff(
                        run = updatedRun,
                        spent = ctx.spent.copy(toolInvocations = 1),
                        entries = emptyList(),
                        nextStepIndex = 0,
                        reason = "missing_goal_evidence:value"
                    )
                )
            }
        )

        val raw = loop.execute(run, task, null, AgentModelProgressSink { })
        assertTrue("expected Completed, got $raw", raw is AgentLoopResult.Completed)
        val result = raw as AgentLoopResult.Completed
        assertEquals("已核实。", result.finalText)
    }

    @Test
    fun freshL3RunWithInjectedFinalGoalVerifierEnforcesAllVerdicts() = runTest {
        // UNVERIFIED -> NeedsReview
        run {
            val (journal, task, run) = setupLoopRun("v-unverified")
            val loop = buildLoop(
                journal = journal,
                port = QueueModelPort(mutableListOf(AgentModelResult.Success(AgentTestFixtures.finalEnvelope("ok")))),
                catalog = FakeToolCatalog(emptyMap()),
                finalGoalVerifier = AgentFinalGoalVerifier {
                    AgentGoalVerdict(
                        verdict = AgentGoalVerdictKind.UNVERIFIED,
                        satisfiedFields = emptyList(),
                        missingFields = listOf("enabled"),
                        evidenceIds = emptyList(),
                        reason = "missing_goal_evidence:enabled",
                        nextAllowed = "report_partial"
                    )
                }
            )
            val result = loop.execute(run, task, null, AgentModelProgressSink { })
            assertTrue(result is AgentLoopResult.NeedsReview)
        }

        // VERIFIED -> Completed
        run {
            val (journal, task, run) = setupLoopRun("v-verified")
            val loop = buildLoop(
                journal = journal,
                port = QueueModelPort(mutableListOf(AgentModelResult.Success(AgentTestFixtures.finalEnvelope("verified")))),
                catalog = FakeToolCatalog(emptyMap()),
                finalGoalVerifier = AgentFinalGoalVerifier {
                    AgentGoalVerdict(
                        verdict = AgentGoalVerdictKind.VERIFIED,
                        satisfiedFields = listOf("enabled"),
                        missingFields = emptyList(),
                        evidenceIds = listOf("ev-1"),
                        reason = "all_required_fields_verified",
                        nextAllowed = "commit_success"
                    )
                }
            )
            val result = loop.execute(run, task, null, AgentModelProgressSink { }) as AgentLoopResult.Completed
            assertEquals("verified", result.finalText)
        }

        // NEEDS_REVIEW -> NeedsReview
        run {
            val (journal, task, run) = setupLoopRun("v-review")
            val loop = buildLoop(
                journal = journal,
                port = QueueModelPort(mutableListOf(AgentModelResult.Success(AgentTestFixtures.finalEnvelope("done")))),
                catalog = FakeToolCatalog(emptyMap()),
                finalGoalVerifier = AgentFinalGoalVerifier {
                    AgentGoalVerdict(
                        verdict = AgentGoalVerdictKind.NEEDS_REVIEW,
                        satisfiedFields = emptyList(),
                        missingFields = listOf("enabled"),
                        evidenceIds = emptyList(),
                        reason = "unknown_side_effect",
                        nextAllowed = "verify_receipt_or_user_review"
                    )
                }
            )
            val result = loop.execute(run, task, null, AgentModelProgressSink { }) as AgentLoopResult.NeedsReview
            assertEquals(AgentErrorCodes.TOOL_RESULT_UNKNOWN, result.error.code)
        }

        // ASK -> WaitingUser
        run {
            val (journal, task, run) = setupLoopRun("v-ask")
            val loop = buildLoop(
                journal = journal,
                port = QueueModelPort(mutableListOf(AgentModelResult.Success(AgentTestFixtures.finalEnvelope("done")))),
                catalog = FakeToolCatalog(emptyMap()),
                finalGoalVerifier = AgentFinalGoalVerifier {
                    AgentGoalVerdict(
                        verdict = AgentGoalVerdictKind.ASK,
                        satisfiedFields = emptyList(),
                        missingFields = listOf("app_name"),
                        evidenceIds = emptyList(),
                        reason = "materially_ambiguous",
                        nextAllowed = "ask_user"
                    )
                }
            )
            val result = loop.execute(run, task, null, AgentModelProgressSink { }) as AgentLoopResult.WaitingUser
            assertTrue(result.questionText.contains("materially_ambiguous"))
        }

        // STOPPED -> Cancelled
        run {
            val (journal, task, run) = setupLoopRun("v-stop")
            val loop = buildLoop(
                journal = journal,
                port = QueueModelPort(mutableListOf(AgentModelResult.Success(AgentTestFixtures.finalEnvelope("done")))),
                catalog = FakeToolCatalog(emptyMap()),
                finalGoalVerifier = AgentFinalGoalVerifier {
                    AgentGoalVerdict(
                        verdict = AgentGoalVerdictKind.STOPPED,
                        satisfiedFields = emptyList(),
                        missingFields = emptyList(),
                        evidenceIds = emptyList(),
                        reason = "cancelled",
                        nextAllowed = "none"
                    )
                }
            )
            assertTrue(loop.execute(run, task, null, AgentModelProgressSink { }) is AgentLoopResult.Cancelled)
        }

        // OBSERVE -> bounded repair once with GOAL_EVIDENCE_MISSING, then NeedsReview when exhausted
        run {
            val (journal, task, run) = setupLoopRun(
                "v-observe-repair",
                budget = AgentBudget(protocolRepairs = 1)
            )
            var turn = 0
            val loop = buildLoop(
                journal = journal,
                port = scriptedPort {
                    turn += 1
                    AgentModelResult.Success(AgentTestFixtures.finalEnvelope("claim-$turn"))
                },
                catalog = FakeToolCatalog(emptyMap()),
                finalGoalVerifier = AgentFinalGoalVerifier {
                    AgentGoalVerdict(
                        verdict = AgentGoalVerdictKind.OBSERVE,
                        satisfiedFields = emptyList(),
                        missingFields = listOf("font_size"),
                        evidenceIds = emptyList(),
                        reason = "missing_fields_observable:font_size",
                        nextAllowed = "observe_current_page"
                    )
                }
            )
            val result = loop.execute(run, task, null, AgentModelProgressSink { }) as AgentLoopResult.NeedsReview
            assertEquals(2, turn)
            val errorEntry = result.transcript.entries
                .filterIsInstance<AgentTranscriptEntry.ProtocolError>()
                .single()
            assertEquals(GOAL_EVIDENCE_MISSING_ERROR_CODE, errorEntry.errorCode)
            assertTrue(errorEntry.schemaHintJson.contains("font_size"))
        }

        // Throwing verifier fails closed -> NeedsReview
        run {
            val (journal, task, run) = setupLoopRun("v-throw")
            val loop = buildLoop(
                journal = journal,
                port = QueueModelPort(mutableListOf(AgentModelResult.Success(AgentTestFixtures.finalEnvelope("done")))),
                catalog = FakeToolCatalog(emptyMap()),
                finalGoalVerifier = AgentFinalGoalVerifier { error("boom") }
            )
            assertTrue(loop.execute(run, task, null, AgentModelProgressSink { }) is AgentLoopResult.NeedsReview)
        }
    }

    @Test
    fun pureConversationalQaWithoutVerifierOrHandoffStillCompletes() = runTest {
        val (journal, task, run) = setupLoopRun("qa-plain", goal = "解释什么是递归")
        val loop = buildLoop(
            journal = journal,
            port = QueueModelPort(mutableListOf(AgentModelResult.Success(AgentTestFixtures.finalEnvelope("递归是函数调用自身。")))),
            catalog = FakeToolCatalog(emptyMap()),
            finalGoalVerifier = null
        )

        val result = loop.execute(run, task, null, AgentModelProgressSink { }) as AgentLoopResult.Completed
        assertEquals("递归是函数调用自身。", result.finalText)
    }

    @Test
    fun protocolFallbackCompletionIsSkippedWhenHandoffPresentOrVerifierRejects() = runTest {
        // Case A: handoff present -> prose fallback skipped
        run {
            val (journal, task, run) = setupLoopRun("fb-handoff", budget = AgentBudget(protocolRepairs = 0))
            val loop = buildLoop(
                journal = journal,
                port = QueueModelPort(mutableListOf(AgentModelResult.Success("电源节省模式已打开。"))),
                catalog = FakeToolCatalog(emptyMap()),
                outcomeHook = { ctx ->
                    val updatedRun = ctx.emitEvent(ctx.run, "route.direct_l2", "esc", "inv-fb-0")
                    AgentDirectExecutionOutcome.EscalateToModel(
                        AgentExecutionHandoff(
                            run = updatedRun,
                            spent = ctx.spent,
                            entries = emptyList(),
                            nextStepIndex = 0,
                            reason = "missing_goal_evidence:enabled"
                        )
                    )
                }
            )
            val result = loop.execute(run, task, null, AgentModelProgressSink { }) as AgentLoopResult.Paused
            assertEquals(AgentPauseReason.MODEL_PROTOCOL_ERROR, result.reason)
        }

        // Case B: verifier rejects -> prose fallback skipped
        run {
            val (journal, task, run) = setupLoopRun("fb-verifier", budget = AgentBudget(protocolRepairs = 0))
            val loop = buildLoop(
                journal = journal,
                port = QueueModelPort(mutableListOf(AgentModelResult.Success("系统字体大小为 16pt。"))),
                catalog = FakeToolCatalog(emptyMap()),
                finalGoalVerifier = AgentFinalGoalVerifier {
                    AgentGoalVerdict(
                        verdict = AgentGoalVerdictKind.UNVERIFIED,
                        satisfiedFields = emptyList(),
                        missingFields = listOf("font_size"),
                        evidenceIds = emptyList(),
                        reason = "missing_goal_evidence:font_size",
                        nextAllowed = "observe_current_page"
                    )
                }
            )
            val result = loop.execute(run, task, null, AgentModelProgressSink { }) as AgentLoopResult.Paused
            assertEquals(AgentPauseReason.MODEL_PROTOCOL_ERROR, result.reason)
        }

        // Case C: no handoff and verifier returns VERIFIED -> prose fallback allowed
        run {
            val (journal, task, run) = setupLoopRun("fb-ok", budget = AgentBudget(protocolRepairs = 0))
            val loop = buildLoop(
                journal = journal,
                port = QueueModelPort(mutableListOf(AgentModelResult.Success("普通问答回复"))),
                catalog = FakeToolCatalog(emptyMap()),
                finalGoalVerifier = AgentFinalGoalVerifier {
                    AgentGoalVerdict(
                        verdict = AgentGoalVerdictKind.VERIFIED,
                        satisfiedFields = listOf("answer"),
                        missingFields = emptyList(),
                        evidenceIds = listOf("ev-qa"),
                        reason = "all_required_fields_verified",
                        nextAllowed = "commit_success"
                    )
                }
            )
            val result = loop.execute(run, task, null, AgentModelProgressSink { }) as AgentLoopResult.Completed
            assertEquals("普通问答回复", result.finalText)
        }
    }

    @Test
    fun goalVersionIncrementsMonotonicallyOnClaimedSteeringAndThreadsIntoVerifier() = runTest {
        val queues = AgentInterjectionQueues(ids = ids, wallClockMillis = { clock.nowMillis() })
        val runId = "run-gv-unit"
        assertEquals(1, queues.goalVersion(runId))

        queues.offerEntryWithId(runId, "gv-cmd-1", "改成只开深色模式", 10L)
        assertEquals("offering alone must not bump goalVersion", 1, queues.goalVersion(runId))

        val claimed1 = queues.claimAtBarrier(runId, "req-1", 11L)
        assertEquals(1, claimed1.size)
        assertEquals(2, queues.goalVersion(runId))

        // Idempotent replay + rollback + re-claim of same item stay monotonic at 2.
        queues.claimAtBarrier(runId, "req-1", 12L)
        assertEquals(2, queues.goalVersion(runId))
        queues.releaseUnapplied(runId, "req-1")
        assertEquals(2, queues.goalVersion(runId))
        queues.claimAtBarrier(runId, "req-2", 13L)
        assertEquals(2, queues.goalVersion(runId))

        // Second distinct claimed steering interjection bumps to 3.
        queues.offerEntryWithId(runId, "gv-cmd-2", "同时检查电量", 14L)
        queues.claimAtBarrier(runId, "req-3", 15L)
        assertEquals(3, queues.goalVersion(runId))

        // End-to-end threading through AgentPromptedLoopCoordinator into AgentFinalGoalCheckInput.
        val (journal, task, run) = setupLoopRun("gv-loop", goal = "list items")
        val modelEntered = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val observedVersions = mutableListOf<Int>()
        var attempts = 0
        val port = object : AgentModelPort {
            override suspend fun infer(
                request: AgentModelRequest,
                progress: AgentModelProgressSink
            ): AgentModelResult {
                attempts += 1
                return if (attempts == 1) {
                    modelEntered.complete(Unit)
                    releaseFirst.await()
                    AgentModelResult.Success(AgentTestFixtures.finalEnvelope("stale"))
                } else {
                    AgentModelResult.Success(AgentTestFixtures.finalEnvelope("updated"))
                }
            }

            override suspend fun requestStop(attempt: AgentModelAttemptRef): AgentStopDispatch =
                AgentStopDispatch(accepted = false)
        }
        val loop = buildLoop(
            journal = journal,
            port = port,
            catalog = FakeToolCatalog(emptyMap()),
            queues = queues,
            finalGoalVerifier = AgentFinalGoalVerifier { input ->
                observedVersions += input.goalVersion
                null
            }
        )
        val job = async { loop.execute(run, task, null, AgentModelProgressSink { }) }
        modelEntered.await()
        queues.offerEntryWithId(run.runId, "gv-loop-cmd", "改成只列两项", 20L)
        releaseFirst.complete(Unit)
        val completed = job.await() as AgentLoopResult.Completed
        assertEquals("updated", completed.finalText)
        assertEquals(listOf(2), observedVersions)
    }

    @Test
    fun preDispatchBlockedSingleToolCallDoesNotChargeToolInvocations() = runTest {
        val (journal, task, run) = setupLoopRun(
            "charge-after-gate",
            budget = AgentBudget(toolInvocations = 2)
        )
        val screenDescriptor = screenToolDescriptor()
        val calls = AtomicInteger(0)
        val screenExec = object : AgentToolExecutor {
            override val descriptor: AgentToolDescriptor = screenDescriptor
            override suspend fun execute(command: FrozenToolCommand, context: AgentToolContext): AgentToolResult {
                return when (calls.incrementAndGet()) {
                    1 -> AgentToolResult(
                        status = AgentToolResultStatus.SUCCEEDED,
                        summary = "stale",
                        dataJson = """{"guiOutcome":"STALE_SCREEN","pageSignature":"p1"}"""
                    )
                    else -> AgentToolResult(
                        status = AgentToolResultStatus.SUCCEEDED,
                        summary = "fresh",
                        dataJson = """{"guiOutcome":"SATISFIED","pageSignature":"p2"}"""
                    )
                }
            }
        }
        var turn = 0
        val port = scriptedPort {
            when (++turn) {
                1 -> AgentModelResult.Success(
                    AgentTestFixtures.toolEnvelope(screenDescriptor.toolKey, """{"action":"see","target":"home"}""")
                )
                2 -> AgentModelResult.Success(
                    // Blocked by GUI_STALE_SCREEN_BLOCKED before dispatch; must NOT consume budget.
                    AgentTestFixtures.toolEnvelope(screenDescriptor.toolKey, """{"action":"tap","target":"btn"}""")
                )
                3 -> AgentModelResult.Success(
                    AgentTestFixtures.toolEnvelope(screenDescriptor.toolKey, """{"action":"see","target":"home"}""")
                )
                else -> AgentModelResult.Success(AgentTestFixtures.finalEnvelope("budget-ok"))
            }
        }
        val loop = buildLoop(
            journal = journal,
            port = port,
            catalog = FakeToolCatalog(mapOf(screenDescriptor.toolKey to screenExec))
        )

        val raw = loop.execute(run, task, null, AgentModelProgressSink { })
        assertTrue("expected Completed, got $raw", raw is AgentLoopResult.Completed)
        val result = raw as AgentLoopResult.Completed
        assertEquals("budget-ok", result.finalText)
        assertEquals(2, calls.get())
        assertEquals(2, result.run.spentBudget.toolInvocations)
    }

    @Test
    fun rollbackUnconfirmedOfferRemovesRacingClaimWithoutDisturbingConfirmedSibling() {
        val delegate = InMemoryAgentInterjectionPersistence()
        val runId = "run-rb"
        lateinit var queues: AgentInterjectionQueues
        val racingPersistence = object : AgentInterjectionPersistence by delegate {
            override fun saveChecked(record: PersistedInterjectionRecord): Boolean {
                if (record.commandId == "cmd-bad") {
                    // Simulate barrier claim racing between in-memory offer and failed DB write.
                    queues.claimAtBarrier(runId, "req-race", 20L)
                    return false
                }
                return delegate.saveChecked(record)
            }
        }
        queues = AgentInterjectionQueues(
            ids = ids,
            persistence = racingPersistence,
            wallClockMillis = { clock.nowMillis() }
        )

        val confirmed = queues.offerEntryWithMetadata(runId, "cmd-ok", "confirmed-msg", 10L)
            as AgentInterjectionEnqueue.Accepted
        val failed = queues.offerEntryWithMetadata(runId, "cmd-bad", "ghost-msg", 11L)
            as AgentInterjectionEnqueue.Rejected
        assertEquals(AgentInterjectionRejectionReason.PERSISTENCE_FAILED, failed.reason)

        // Only confirmed sibling remains claimed; ghost is gone and ack clears hasUnapplied().
        assertTrue(queues.hasUnapplied(runId))
        val acked = queues.acknowledgeIncluded(runId, "req-race", listOf(confirmed.id, "any-ghost"))
        assertEquals(listOf(confirmed.id), acked.map { it.id })
        assertFalse(queues.hasUnapplied(runId))

        // Sole unconfirmed item claimed before persistence failure must clear the empty batch key.
        val soloRun = "run-rb-solo"
        lateinit var soloRef: AgentInterjectionQueues
        soloRef = AgentInterjectionQueues(
            ids = ids,
            persistence = object : AgentInterjectionPersistence by InMemoryAgentInterjectionPersistence() {
                override fun saveChecked(record: PersistedInterjectionRecord): Boolean {
                    soloRef.claimAtBarrier(soloRun, "req-solo", 30L)
                    return false
                }
            },
            wallClockMillis = { clock.nowMillis() }
        )
        val soloFailed = soloRef.offerEntryWithMetadata(soloRun, "cmd-solo", "solo-ghost", 25L)
            as AgentInterjectionEnqueue.Rejected
        assertEquals(AgentInterjectionRejectionReason.PERSISTENCE_FAILED, soloFailed.reason)
        assertFalse(soloRef.hasUnapplied(soloRun))
    }

    @Test
    fun completeRunDeferredFinalPreservesActiveTimeAndSpentDelta() = runTest {
        val journal = InMemoryAgentJournal()
        val localIds = SequentialAgentIdGenerator("def")
        val queues = AgentInterjectionQueues(ids = localIds, wallClockMillis = { clock.nowMillis() })
        val bindings = mutableMapOf<String, AgentModelBinding>()
        var calls = 0
        var seenSpentOnSecondRun: com.muyuchat.core.agent.contract.AgentSpentBudget? = null
        var goalVersionOnSecondRun = 0
        lateinit var owner: AgentRunOwner

        owner = AgentRunOwner(
            journal = journal,
            ledger = journal,
            taskReader = journal,
            questionReader = journal,
            approvalReader = journal,
            toolLedger = journal,
            toolAuthorization = JournalToolAuthorization(journal),
            specProvider = FixedRunSpecProvider(bindingsByTask = bindings),
            executor = AgentRunExecutor { run, _, _, _ ->
                calls += 1
                if (calls == 1) {
                    clock.advanceMillis(500L)
                    assertTrue(owner.enqueueInterjection(run.runId, "wait change"))
                    AgentLoopResult.Completed(
                        run = run.copy(spentBudget = run.spentBudget.copy(modelAttempts = 1)),
                        transcript = AgentLoopTranscript(
                            entries = listOf(AgentTranscriptEntry.AssistantEnvelope("first")),
                            nextStepIndex = 1,
                            repairsUsed = 0
                        ),
                        finalText = "first",
                        artifactIds = emptyList()
                    )
                } else {
                    seenSpentOnSecondRun = run.spentBudget
                    val claimed = queues.claimAtBarrier(run.runId, "req-def-2", clock.nowMillis())
                    goalVersionOnSecondRun = queues.goalVersion(run.runId)
                    queues.acknowledgeIncluded(run.runId, "req-def-2", claimed.map { it.id })
                    clock.advanceMillis(300L)
                    AgentLoopResult.Completed(
                        run = run.copy(spentBudget = run.spentBudget.copy(modelAttempts = 2)),
                        transcript = AgentLoopTranscript(
                            entries = listOf(AgentTranscriptEntry.AssistantEnvelope("second")),
                            nextStepIndex = 2,
                            repairsUsed = 0
                        ),
                        finalText = "second",
                        artifactIds = emptyList()
                    )
                }
            },
            processor = AgentCommandProcessor(backgroundScope),
            clock = clock,
            wallClockMillis = { clock.nowMillis() },
            ids = localIds,
            scope = backgroundScope,
            stopSettlementSource = AgentRunStopSettlementSource { rId, rEpoch ->
                AgentStopSettlementReceipt(rId, rEpoch, AgentRunStopSettlement.Released("done"))
            },
            interjectionQueues = queues
        )

        val binding = AgentRuntimeFixtures.binding()
        owner.createTask(CreateAgentTask(localIds.nextId("cmd"), "deferred", "deferred", binding, AgentRunPolicy(), AgentBudget()))
        val task = journal.allTasks().last()
        bindings[task.taskId] = binding
        val runId = (owner.startRun(StartAgentRun(localIds.nextId("cmd"), task.taskId, task.revision)) as AgentCommandResult.Accepted).runId!!
        runCurrent()

        assertEquals(2, calls)
        assertEquals(1, seenSpentOnSecondRun?.modelAttempts)
        assertEquals(500L, seenSpentOnSecondRun?.runActiveTimeMillis)
        assertEquals(2, goalVersionOnSecondRun)
        val finished = journal.readRun(runId)!!.run
        assertEquals(AgentRunState.SUCCEEDED, finished.state)
        assertEquals(2, finished.spentBudget.modelAttempts)
        assertEquals(800L, finished.spentBudget.runActiveTimeMillis)
    }

    // ---- helpers ----

    private fun screenToolDescriptor(): AgentToolDescriptor {
        val rawSchema =
            """{"type":"object","additionalProperties":false,"properties":{"action":{"type":"string"},"target":{"type":"string"}},"required":["action"]}"""
        val compiled = validator.validateToolSchema(rawSchema) as AgentSchemaValidation.Supported
        return AgentToolDescriptor(
            toolKey = "device.screen",
            version = "1.0.0",
            displayName = "Screen",
            description = "Inspect or interact with the screen.",
            schemaJson = compiled.canonicalSchemaJson,
            schemaHash = compiled.schemaHash,
            sideEffect = AgentToolSideEffect.EXTERNAL_SIDE_EFFECT,
            dataClass = AgentDataClass.PRIVATE
        )
    }

    private fun scriptedPort(block: (AgentModelRequest) -> AgentModelResult): AgentModelPort =
        object : AgentModelPort {
            override suspend fun infer(
                request: AgentModelRequest,
                progress: AgentModelProgressSink
            ): AgentModelResult = block(request)

            override suspend fun requestStop(attempt: AgentModelAttemptRef): AgentStopDispatch =
                AgentStopDispatch(accepted = false)
        }

    private suspend fun setupLoopRun(
        tag: String,
        goal: String = "verify goal",
        budget: AgentBudget = AgentBudget()
    ): Triple<InMemoryAgentJournal, AgentTask, AgentRun> {
        val journal = InMemoryAgentJournal()
        val task = AgentRuntimeFixtures.task(taskId = "task-$tag", goal = goal)
        journal.commit(CreateTaskTransition("$tag-task", task))
        val run = AgentRuntimeFixtures.run(
            runId = "run-$tag",
            taskId = task.taskId,
            state = AgentRunState.RUNNING,
            budget = budget
        )
        journal.commit(CreateRunTransition("$tag-run", run, task.revision, AgentDisplayStatus.RUNNING))
        return Triple(journal, task, run)
    }

    private fun buildLoop(
        journal: InMemoryAgentJournal,
        port: AgentModelPort,
        catalog: FakeToolCatalog,
        queues: AgentInterjectionQueues = AgentInterjectionQueues(ids = ids, wallClockMillis = { clock.nowMillis() }),
        outcomeHook: (suspend (AgentDirectExecutionContext) -> AgentDirectExecutionOutcome)? = null,
        finalGoalVerifier: AgentFinalGoalVerifier? = null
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
        commandHook = RecordingFrozenCommandHook(
            ledger = journal,
            clockMillis = WALL_NOW,
            factory = { req ->
                AgentFrozenCommandDecision.ReadyToExecute(
                    AgentRuntimeFixtures.frozenCommand(req).copy(expiresAtMillis = WALL_NOW + 600_000L)
                )
            }
        ),
        artifactVerifier = FakeArtifactVerifier(),
        ids = ids,
        clock = clock,
        wallClockMillis = { clock.nowMillis() },
        interjectionQueues = queues,
        directExecutionOutcomeHook = outcomeHook,
        finalGoalVerifier = finalGoalVerifier
    )

    private companion object {
        const val WALL_NOW = 1_794_000_000_000L
    }
}
