package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentBudget
import com.muyuchat.core.agent.contract.AgentDataClass
import com.muyuchat.core.agent.contract.AgentDisplayStatus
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
import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.core.agent.contract.AgentStopDispatch
import com.muyuchat.core.agent.contract.AgentTask
import com.muyuchat.core.agent.contract.AgentToolContext
import com.muyuchat.core.agent.contract.AgentToolDescriptor
import com.muyuchat.core.agent.contract.AgentToolExecutor
import com.muyuchat.core.agent.contract.AgentToolResult
import com.muyuchat.core.agent.contract.AgentToolResultStatus
import com.muyuchat.core.agent.contract.AgentToolSideEffect
import com.muyuchat.core.agent.contract.AgentTurnFinish
import com.muyuchat.core.agent.contract.AgentTurnProtocol
import com.muyuchat.core.agent.contract.AgentTurnToolCall
import com.muyuchat.core.agent.contract.CreateRunTransition
import com.muyuchat.core.agent.contract.CreateTaskTransition
import com.muyuchat.core.agent.contract.FrozenToolCommand
import com.muyuchat.core.agent.runtime.AgentJsonValue
import com.muyuchat.core.agent.runtime.AgentTranscriptEntry
import com.muyuchat.core.agent.runtime.context.AgentContextAssembler
import com.muyuchat.core.agent.runtime.journal.InMemoryAgentJournal
import com.muyuchat.core.agent.runtime.protocol.AgentHashes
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
import com.muyuchat.core.agent.runtime.testing.RecordingFrozenCommandHook
import com.muyuchat.core.agent.runtime.validation.AgentV1ToolSpecs
import com.muyuchat.core.agent.runtime.validation.SupportedToolSchemaValidator
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic v2.2 loop-guard tests:
 * - interjection arriving between `prepareToolCall` and `execute` (`INTERJECTED_BEFORE_DISPATCH`)
 * - active GUI outcome control (`UNKNOWN_SIDE_EFFECT`, `TAKEOVER_REQUIRED`, `NO_PROGRESS`,
 *   `LOOP_DETECTED`, `STALE_SCREEN`, `SATISFIED`) across serial and batch paths.
 */
class AgentV22LoopGuardsTest {

    private val codec = StrictAgentJsonCodec()
    private val validator = SupportedToolSchemaValidator()
    private val clock = ManualAgentMonotonicClock()
    private val ids = SequentialAgentIdGenerator("guard")
    private val readDescriptor = AgentV1ToolSpecs.descriptor(AgentV1ToolSpecs.WORKSPACE_READ_TEXT, validator)
    private val screenDescriptor = screenToolDescriptor()

    @Test
    fun interjectionBetweenPrepareAndExecuteSettlesNotExecutedAndDrainsNextStep() = runTest {
        val (journal, task, run) = setupLoop()
        val queues = AgentInterjectionQueues(wallClockMillis = { 10L })
        val execCalls = AtomicInteger(0)
        val executor = object : AgentToolExecutor {
            override val descriptor: AgentToolDescriptor = readDescriptor
            override suspend fun execute(command: FrozenToolCommand, context: AgentToolContext): AgentToolResult {
                execCalls.incrementAndGet()
                return AgentRuntimeFixtures.successResult("should-not-run")
            }
        }
        var injected = false
        val hook = RecordingFrozenCommandHook(ledger = journal) { req ->
            if (!injected) {
                injected = true
                queues.offerEntryWithMetadata(run.runId, "cmd-mid-prep", "别读了直接回复", 20L, taskId = task.taskId)
            }
            AgentFrozenCommandDecision.ReadyToExecute(AgentRuntimeFixtures.frozenCommand(req))
        }
        var modelCalls = 0
        val port = scriptedPort { request ->
            modelCalls += 1
            if (modelCalls == 1) {
                AgentModelResult.Success(AgentTestFixtures.toolEnvelope(readDescriptor.toolKey, """{"path":"inputs/a.txt"}"""))
            } else {
                assertTrue(request.messages.any { it.content.contains("INTERJECTED_BEFORE_DISPATCH") })
                assertTrue(request.messages.any { it.content.contains("别读了直接回复") })
                AgentModelResult.Success(AgentTestFixtures.finalEnvelope("interjected-ok"))
            }
        }
        val loop = coordinator(journal, port, FakeToolCatalog(mapOf(readDescriptor.toolKey to executor)), queues, hook)
        val result = loop.execute(run, task, null, AgentModelProgressSink { }) as AgentLoopResult.Completed

        assertEquals("interjected-ok", result.finalText)
        assertEquals(0, execCalls.get())
        val toolResult = result.transcript.entries.filterIsInstance<AgentTranscriptEntry.ToolResult>().single()
        val fields = (toolResult.result as AgentJsonValue.Obj).fields.toMap()
        assertEquals(AgentToolResultStatus.NOT_EXECUTED.name, (fields["status"] as AgentJsonValue.Str).value)
        assertEquals(INTERJECTED_BEFORE_DISPATCH_ERROR_CODE, (fields["errorCode"] as AgentJsonValue.Str).value)
        assertTrue(
            journal.allEvents(run.runId).any {
                it.type == AgentEventTypes.TOOL_RESULT &&
                    it.summary.orEmpty().contains(INTERJECTED_BEFORE_DISPATCH_ERROR_CODE)
            }
        )
    }

    @Test
    fun unknownSideEffectImmediatelyReturnsNeedsReview() = runTest {
        val (journal, task, run) = setupLoop()
        var execCalls = 0
        val executor = screenExecutor {
            execCalls += 1
            AgentToolResult(
                status = AgentToolResultStatus.SUCCEEDED,
                summary = "tap effect unknown",
                dataJson = """{"guiOutcome":"UNKNOWN_SIDE_EFFECT","pageSignature":"pay-v1"}"""
            )
        }
        var modelCalls = 0
        val port = scriptedPort {
            modelCalls += 1
            AgentModelResult.Success(
                AgentTestFixtures.toolEnvelope(screenDescriptor.toolKey, """{"action":"tap","target":"pay"}""")
            )
        }
        val loop = coordinator(journal, port, FakeToolCatalog(mapOf(screenDescriptor.toolKey to executor)))
        val result = loop.execute(run, task, null, AgentModelProgressSink { })

        assertTrue(result is AgentLoopResult.NeedsReview)
        assertEquals(1, execCalls)
        assertEquals("must not hand UNKNOWN_SIDE_EFFECT back to model", 1, modelCalls)
    }

    @Test
    fun takeoverRequiredImmediatelyPausesForUserRequested() = runTest {
        val (journal, task, run) = setupLoop()
        val executor = screenExecutor {
            AgentToolResult(
                status = AgentToolResultStatus.SUCCEEDED,
                summary = "需要输入验证码",
                dataJson = """{"guiOutcome":"TAKEOVER_REQUIRED","pageSignature":"captcha"}"""
            )
        }
        var modelCalls = 0
        val port = scriptedPort {
            modelCalls += 1
            AgentModelResult.Success(
                AgentTestFixtures.toolEnvelope(screenDescriptor.toolKey, """{"action":"tap","target":"login"}""")
            )
        }
        val loop = coordinator(journal, port, FakeToolCatalog(mapOf(screenDescriptor.toolKey to executor)))
        val result = loop.execute(run, task, null, AgentModelProgressSink { }) as AgentLoopResult.Paused

        assertEquals(AgentPauseReason.USER_REQUESTED, result.reason)
        assertEquals("需要输入验证码", result.error?.safeMessage)
        assertEquals(1, modelCalls)
    }

    @Test
    fun noProgressAndLoopDetectedBlockExactRepeatOnSamePageAndAllowAfterSatisfiedOrNewPage() = runTest {
        val (journal, task, run) = setupLoop()
        val outcomes = ArrayDeque(
            listOf(
                """{"guiOutcome":"NO_PROGRESS","pageSignature":"home-1"}""",
                """{"guiOutcome":"SATISFIED","pageSignature":"home-2"}""",
                """{"guiOutcome":"LOOP_DETECTED","pageSignature":"home-2"}""",
                """{"guiOutcome":"SATISFIED","pageSignature":"home-3"}"""
            )
        )
        val execCalls = AtomicInteger(0)
        val executor = screenExecutor {
            execCalls.incrementAndGet()
            AgentToolResult(AgentToolResultStatus.SUCCEEDED, "ok", dataJson = outcomes.removeFirst())
        }
        var modelCalls = 0
        val port = scriptedPort { request ->
            modelCalls += 1
            when (modelCalls) {
                1 -> AgentModelResult.Success(
                    AgentTestFixtures.toolEnvelope(screenDescriptor.toolKey, """{"action":"tap","target":"btn"}""")
                )
                2 -> AgentModelResult.Success(
                    // Reordered keys: canonical args match step 1 on home-1 -> must block!
                    AgentTestFixtures.toolEnvelope(screenDescriptor.toolKey, """{"target":"btn","action":"tap"}""")
                )
                3 -> {
                    assertTrue(request.messages.any { it.content.contains(GUI_REPEAT_BLOCKED_ERROR_CODE) })
                    AgentModelResult.Success(
                        AgentTestFixtures.toolEnvelope(screenDescriptor.toolKey, """{"action":"see","target":"home"}""")
                    )
                }
                4 -> AgentModelResult.Success(
                    // Page moved to home-2 -> same tap is now allowed (returns LOOP_DETECTED).
                    AgentTestFixtures.toolEnvelope(screenDescriptor.toolKey, """{"action":"tap","target":"btn"}""")
                )
                5 -> AgentModelResult.Success(
                    // Blocked again on home-2!
                    AgentTestFixtures.toolEnvelope(screenDescriptor.toolKey, """{"action":"tap","target":"btn"}""")
                )
                else -> AgentModelResult.Success(AgentTestFixtures.finalEnvelope("guard-done"))
            }
        }
        val loop = coordinator(journal, port, FakeToolCatalog(mapOf(screenDescriptor.toolKey to executor)))
        val rawResult = loop.execute(run, task, null, AgentModelProgressSink { })
        assertTrue("Expected Completed but got: $rawResult", rawResult is AgentLoopResult.Completed)
        val result = rawResult as AgentLoopResult.Completed

        assertEquals("guard-done", result.finalText)
        assertEquals(3, execCalls.get())
        val blockedCount = result.transcript.entries
            .filterIsInstance<AgentTranscriptEntry.ToolResult>()
            .count { entry ->
                val map = (entry.result as AgentJsonValue.Obj).fields.toMap()
                (map["errorCode"] as? AgentJsonValue.Str)?.value == GUI_REPEAT_BLOCKED_ERROR_CODE
            }
        assertEquals(2, blockedCount)
    }

    @Test
    fun staleScreenBlocksMutatingCallsUntilFreshObserveClearsFlag() = runTest {
        val (journal, task, run) = setupLoop()
        val screenCalls = AtomicInteger(0)
        val screenExec = screenExecutor {
            val n = screenCalls.incrementAndGet()
            when (n) {
                1 -> AgentToolResult(AgentToolResultStatus.SUCCEEDED, "stale", dataJson = """{"guiOutcome":"STALE_SCREEN"}""")
                2 -> AgentToolResult(AgentToolResultStatus.SUCCEEDED, "fresh see")
                else -> AgentToolResult(AgentToolResultStatus.SUCCEEDED, "tap ok", dataJson = """{"guiOutcome":"SATISFIED"}""")
            }
        }
        val workspaceExec = object : AgentToolExecutor {
            override val descriptor: AgentToolDescriptor = readDescriptor
            override suspend fun execute(command: FrozenToolCommand, context: AgentToolContext): AgentToolResult =
                AgentRuntimeFixtures.successResult("file text")
        }
        var modelCalls = 0
        val port = scriptedPort {
            modelCalls += 1
            when (modelCalls) {
                1 -> AgentModelResult.Success(AgentTestFixtures.toolEnvelope(screenDescriptor.toolKey, """{"action":"tap","target":"a"}"""))
                2 -> AgentModelResult.Success(AgentTestFixtures.toolEnvelope(readDescriptor.toolKey, """{"path":"inputs/a.txt"}"""))
                3 -> AgentModelResult.Success(AgentTestFixtures.toolEnvelope(screenDescriptor.toolKey, """{"action":"input","target":"box"}"""))
                4 -> AgentModelResult.Success(AgentTestFixtures.toolEnvelope(screenDescriptor.toolKey, """{"action":"see","target":"screen"}"""))
                5 -> AgentModelResult.Success(AgentTestFixtures.toolEnvelope(screenDescriptor.toolKey, """{"action":"tap","target":"b"}"""))
                else -> AgentModelResult.Success(AgentTestFixtures.finalEnvelope("stale-recovered"))
            }
        }
        val loop = coordinator(
            journal,
            port,
            FakeToolCatalog(mapOf(screenDescriptor.toolKey to screenExec, readDescriptor.toolKey to workspaceExec))
        )
        val result = loop.execute(run, task, null, AgentModelProgressSink { }) as AgentLoopResult.Completed

        assertEquals("stale-recovered", result.finalText)
        assertEquals(3, screenCalls.get())
        val staleBlocked = result.transcript.entries
            .filterIsInstance<AgentTranscriptEntry.ToolResult>()
            .count { entry ->
                val map = (entry.result as AgentJsonValue.Obj).fields.toMap()
                (map["errorCode"] as? AgentJsonValue.Str)?.value == GUI_STALE_SCREEN_BLOCKED_ERROR_CODE
            }
        assertEquals("workspace.read_text must not clear stale screen flag", 1, staleBlocked)
    }

    @Test
    fun batchResultWithUnknownSideEffectOrTakeoverStopsImmediately() = runTest {
        val (journal1, task1, run1) = setupLoop(protocolMode = AgentProtocolMode.NATIVE)
        val unknownExec = object : AgentToolExecutor {
            override val descriptor: AgentToolDescriptor = readDescriptor
            override suspend fun execute(command: FrozenToolCommand, context: AgentToolContext): AgentToolResult =
                AgentToolResult(AgentToolResultStatus.SUCCEEDED, "ambiguous", dataJson = """{"guiOutcome":"UNKNOWN_SIDE_EFFECT"}""")
        }
        val batchPort1 = scriptedPort {
            AgentModelResult.Success(
                visibleText = "",
                turn = AgentModelTurn(
                    protocol = AgentTurnProtocol.NATIVE,
                    finish = AgentTurnFinish.TOOL_CALL,
                    calls = listOf(
                        AgentTurnToolCall("c1", readDescriptor.toolKey, """{"path":"inputs/1"}"""),
                        AgentTurnToolCall("c2", readDescriptor.toolKey, """{"path":"inputs/2"}""")
                    ),
                    terminalProof = "ok"
                )
            )
        }
        val loop1 = coordinator(journal1, batchPort1, FakeToolCatalog(mapOf(readDescriptor.toolKey to unknownExec)))
        assertTrue(loop1.execute(run1, task1, null, AgentModelProgressSink { }) is AgentLoopResult.NeedsReview)

        val (journal2, task2, run2) = setupLoop(protocolMode = AgentProtocolMode.NATIVE)
        val takeoverExec = object : AgentToolExecutor {
            override val descriptor: AgentToolDescriptor = readDescriptor
            override suspend fun execute(command: FrozenToolCommand, context: AgentToolContext): AgentToolResult =
                AgentToolResult(AgentToolResultStatus.SUCCEEDED, "take over now", dataJson = """{"guiOutcome":"TAKEOVER_REQUIRED"}""")
        }
        val loop2 = coordinator(journal2, batchPort1, FakeToolCatalog(mapOf(readDescriptor.toolKey to takeoverExec)))
        val paused = loop2.execute(run2, task2, null, AgentModelProgressSink { }) as AgentLoopResult.Paused
        assertEquals(AgentPauseReason.USER_REQUESTED, paused.reason)
    }

    private fun screenToolDescriptor(): AgentToolDescriptor {
        val rawSchema = """{"type":"object","additionalProperties":false,"properties":{"action":{"type":"string"},"target":{"type":"string"}},"required":["action"]}"""
        val compiled = validator.validateToolSchema(rawSchema)
            as com.muyuchat.core.agent.runtime.AgentSchemaValidation.Supported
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

    private fun screenExecutor(block: () -> AgentToolResult): AgentToolExecutor = object : AgentToolExecutor {
        override val descriptor: AgentToolDescriptor = screenDescriptor
        override suspend fun execute(command: FrozenToolCommand, context: AgentToolContext): AgentToolResult = block()
    }

    private fun scriptedPort(block: (AgentModelRequest) -> AgentModelResult): AgentModelPort = object : AgentModelPort {
        override suspend fun infer(
            request: AgentModelRequest,
            progress: AgentModelProgressSink
        ): AgentModelResult = block(request)

        override suspend fun requestStop(attempt: AgentModelAttemptRef): AgentStopDispatch =
            AgentStopDispatch(accepted = false)
    }

    private fun coordinator(
        journal: InMemoryAgentJournal,
        port: AgentModelPort,
        catalog: FakeToolCatalog,
        queues: AgentInterjectionQueues = AgentInterjectionQueues(),
        commandHook: RecordingFrozenCommandHook = RecordingFrozenCommandHook(ledger = journal)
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
        commandHook = commandHook,
        artifactVerifier = FakeArtifactVerifier(),
        ids = ids,
        clock = clock,
        interjectionQueues = queues
    )

    private suspend fun setupLoop(
        protocolMode: AgentProtocolMode = AgentProtocolMode.PROMPTED_V1
    ): Triple<InMemoryAgentJournal, AgentTask, AgentRun> {
        val journal = InMemoryAgentJournal()
        val task = AgentTestFixtures.task().copy(goal = "run gui task")
        journal.commit(CreateTaskTransition(ids.nextId("cmd"), task))
        val run = AgentTestFixtures.run(taskId = task.taskId, state = AgentRunState.RUNNING).copy(
            modelBinding = AgentTestFixtures.binding().copy(protocolMode = protocolMode),
            budget = AgentBudget()
        )
        journal.commit(CreateRunTransition(ids.nextId("cmd"), run, task.revision, AgentDisplayStatus.RUNNING))
        return Triple(journal, task, run)
    }
}
