package com.muyuchat.mca.agent.tools

import com.muyuchat.core.agent.contract.AgentBudget
import com.muyuchat.core.agent.contract.AgentDataClass
import com.muyuchat.core.agent.contract.AgentDisplayStatus
import com.muyuchat.core.agent.contract.AgentModelBinding
import com.muyuchat.core.agent.contract.AgentPauseReason
import com.muyuchat.core.agent.contract.AgentProtocolMode
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentRunPolicy
import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.core.agent.contract.AgentSpentBudget
import com.muyuchat.core.agent.contract.AgentTask
import com.muyuchat.core.agent.contract.AgentTaskLifecycle
import com.muyuchat.core.agent.contract.AgentToolCatalog
import com.muyuchat.core.agent.contract.AgentToolContext
import com.muyuchat.core.agent.contract.AgentToolDescriptor
import com.muyuchat.core.agent.contract.AgentToolExecutor
import com.muyuchat.core.agent.contract.AgentToolResult
import com.muyuchat.core.agent.contract.AgentToolResultStatus
import com.muyuchat.core.agent.contract.AgentToolSideEffect
import com.muyuchat.core.agent.contract.FrozenToolCommand
import com.muyuchat.core.agent.contract.ToolInvocation
import com.muyuchat.core.agent.contract.ToolInvocationStatus
import com.muyuchat.core.agent.runtime.journal.AgentFrozenInvocation
import com.muyuchat.core.agent.runtime.journal.AgentToolInvocationLedger
import com.muyuchat.core.agent.runtime.journal.AgentToolInvocationRecord
import com.muyuchat.core.agent.runtime.journal.AgentToolInvocationUpdate
import com.muyuchat.core.agent.runtime.journal.AgentToolProposal
import com.muyuchat.core.agent.runtime.journal.AgentToolScope
import com.muyuchat.core.agent.runtime.journal.canStartExecution
import com.muyuchat.core.agent.runtime.protocol.StrictAgentJsonCodec
import com.muyuchat.core.agent.runtime.run.AgentBudgetPolicy
import com.muyuchat.core.agent.runtime.run.AgentFrozenCommandDecision
import com.muyuchat.core.agent.runtime.run.AgentFrozenCommandHook
import com.muyuchat.core.agent.runtime.run.AgentIdGenerator
import com.muyuchat.core.agent.runtime.run.AgentInterjectionQueues
import com.muyuchat.core.agent.runtime.run.AgentLoopGuiGuard
import com.muyuchat.core.agent.runtime.run.AgentMonotonicClock
import com.muyuchat.core.agent.runtime.run.AgentRunEventSink
import com.muyuchat.core.agent.runtime.run.AgentToolAuthorizationBasis
import com.muyuchat.core.agent.runtime.run.AgentUnifiedDispatchGuard
import com.muyuchat.core.agent.runtime.run.GUI_CONTROL_DIRECTIVE_EVENT_TYPE
import com.muyuchat.core.agent.runtime.run.GUI_DUPLICATE_SIDE_EFFECT_BLOCKED_ERROR_CODE
import com.muyuchat.core.agent.runtime.run.INTERJECTED_BEFORE_DISPATCH_ERROR_CODE
import com.muyuchat.core.agent.runtime.AgentSchemaValidation
import com.muyuchat.core.agent.runtime.validation.SupportedToolSchemaValidator
import com.muyuchat.mca.agent.workflow.WorkflowExecutionErrorCodes
import com.muyuchat.mca.agent.workflow.WorkflowToolCall
import com.muyuchat.mca.agent.workflow.WorkflowToolOutcome
import com.muyuchat.mca.agent.workflow.WorkflowToolReceiptStore
import com.muyuchat.mca.agent.workflow.WorkflowToolScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Verifies v2.4 P0-5: [PipelineWorkflowToolGateway] enforces the shared [AgentUnifiedDispatchGuard]
 * for interjections, epoch checks, duplicate side effects, virtual-screen task hosting, and GUI
 * directives instead of bypassing the guard or passing `readRun = { null }`.
 */
class PipelineWorkflowToolGatewayGuardTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val codec = StrictAgentJsonCodec()
    private val clock = AgentMonotonicClock { 1_000_000L }
    private var idSeq = 0
    private val ids = AgentIdGenerator { p -> "$p-${++idSeq}" }

    private val baseRun = AgentRun(
        runId = "wf-run-1",
        taskId = "wf-task-1",
        runOrdinal = 1,
        state = AgentRunState.RUNNING,
        reason = AgentPauseReason.NONE,
        epoch = 2L,
        modelBinding = AgentModelBinding(
            providerId = "workflow",
            modelId = "workflow",
            runtime = "none",
            assetFingerprint = "workflow",
            protocolMode = AgentProtocolMode.NONE,
            modelDisplayName = "Workflow"
        ),
        policy = AgentRunPolicy(),
        budget = AgentBudget(),
        spentBudget = AgentSpentBudget(),
        revision = 3L,
        lastSequence = 3L,
        createdAtMillis = 1L,
        updatedAtMillis = 1L
    )

    private val baseTask = AgentTask(
        taskId = "wf-task-1",
        workspaceId = "ws-1",
        goal = "run workflow step",
        lifecycle = AgentTaskLifecycle.ACTIVE,
        createdAtMillis = 1L,
        updatedAtMillis = 1L,
        displayStatus = AgentDisplayStatus.RUNNING,
        lastRunId = "wf-run-1",
        revision = 1L
    )

    @Test
    fun pendingInterjectionBlocksWorkflowToolBeforePrepare() = runBlocking {
        val queues = AgentInterjectionQueues(wallClockMillis = { 10L })
        queues.enqueue(baseRun.runId, "stop and change plan", atMillis = 10L)
        val guard = AgentUnifiedDispatchGuard(queues, AgentLoopGuiGuard(codec), codec)
        val exec = ScriptedExecutor(writeDescriptor())
        val gw = buildGateway(exec, guard)

        val out = gw.invoke(toolCall("n1", "device.tap", """{"x":10}"""))
        assertTrue(out is WorkflowToolOutcome.Failed)
        assertEquals(INTERJECTED_BEFORE_DISPATCH_ERROR_CODE, (out as WorkflowToolOutcome.Failed).errorCode)
        assertEquals(0, exec.calls)
    }

    @Test
    fun mismatchedEpochBlocksWorkflowTool() = runBlocking {
        val guard = AgentUnifiedDispatchGuard(AgentInterjectionQueues(wallClockMillis = { 10L }), AgentLoopGuiGuard(codec), codec)
        // Seed the pre-dispatch screen signature ("sig-A") just like a real read -> tap sequence.
        guard.recordPostDispatch(
            runId = baseRun.runId,
            toolKey = "device.screen",
            normalizedArgumentsJson = """{"action":"read"}""",
            result = AgentToolResult(
                status = AgentToolResultStatus.SUCCEEDED,
                summary = "observed",
                dataJson = """{"guiOutcome":"SATISFIED","pageSignature":"sig-A"}"""
            ),
            sideEffecting = false
        )
        val exec = ScriptedExecutor(writeDescriptor())
        val liveWithNewEpoch = baseRun.copy(epoch = 9L)
        val gw = buildGateway(exec, guard, readRun = { liveWithNewEpoch })

        val out = gw.invoke(toolCall("n1", "device.tap", """{"x":10}"""))
        assertTrue(out is WorkflowToolOutcome.Failed)
        assertEquals(0, exec.calls)
    }

    @Test
    fun duplicateSideEffectOnSamePageSignatureIsBlocked() = runBlocking {
        val guard = AgentUnifiedDispatchGuard(AgentInterjectionQueues(wallClockMillis = { 10L }), AgentLoopGuiGuard(codec), codec)
        // Seed the pre-dispatch screen signature ("sig-A") just like a real read -> tap sequence.
        guard.recordPostDispatch(
            runId = baseRun.runId,
            toolKey = "device.screen",
            normalizedArgumentsJson = """{"action":"read"}""",
            result = AgentToolResult(
                status = AgentToolResultStatus.SUCCEEDED,
                summary = "observed",
                dataJson = """{"guiOutcome":"SATISFIED","pageSignature":"sig-A"}"""
            ),
            sideEffecting = false
        )
        val exec = ScriptedExecutor(
            descriptor = writeDescriptor(),
            nextResult = {
                AgentToolResult(
                    status = AgentToolResultStatus.SUCCEEDED,
                    summary = "tapped",
                    dataJson = """{"guiOutcome":"SATISFIED","pageSignature":"sig-A"}"""
                )
            }
        )
        val gw = buildGateway(exec, guard)

        val first = gw.invoke(toolCall("n1", "device.tap", """{"x":10}"""))
        assertTrue("expected Succeeded but got $first", first is WorkflowToolOutcome.Succeeded)
        val second = gw.invoke(toolCall("n2", "device.tap", """{"x":10}"""))
        assertTrue("expected Failed but got $second", second is WorkflowToolOutcome.Failed)
        assertEquals(GUI_DUPLICATE_SIDE_EFFECT_BLOCKED_ERROR_CODE, (second as WorkflowToolOutcome.Failed).errorCode)
        assertEquals(1, exec.calls)
    }

    @Test
    fun hostsTasksFalseFailsInsteadOfFakeSuccess() = runBlocking {
        val guard = AgentUnifiedDispatchGuard(AgentInterjectionQueues(wallClockMillis = { 10L }), AgentLoopGuiGuard(codec), codec)
        // Seed the pre-dispatch screen signature ("sig-A") just like a real read -> tap sequence.
        guard.recordPostDispatch(
            runId = baseRun.runId,
            toolKey = "device.screen",
            normalizedArgumentsJson = """{"action":"read"}""",
            result = AgentToolResult(
                status = AgentToolResultStatus.SUCCEEDED,
                summary = "observed",
                dataJson = """{"guiOutcome":"SATISFIED","pageSignature":"sig-A"}"""
            ),
            sideEffecting = false
        )
        val exec = ScriptedExecutor(
            descriptor = writeDescriptor("device.virtual_screen"),
            nextResult = {
                AgentToolResult(
                    status = AgentToolResultStatus.SUCCEEDED,
                    summary = "launched",
                    dataJson = """{"hostsTasks":false,"packageName":"com.android.settings"}"""
                )
            }
        )
        val events = RecordingSink(baseRun)
        val gw = buildGateway(exec, guard, events = events)

        val out = gw.invoke(toolCall("n1", "device.virtual_screen", """{"x":1}"""))
        assertTrue("expected Failed but got $out", out is WorkflowToolOutcome.Failed)
        assertTrue("out=$out events=${events.types}", events.types.contains(GUI_CONTROL_DIRECTIVE_EVENT_TYPE))
    }

    @Test
    fun unknownSideEffectAndTakeoverFailClosed() = runBlocking {
        val guard = AgentUnifiedDispatchGuard(AgentInterjectionQueues(wallClockMillis = { 10L }), AgentLoopGuiGuard(codec), codec)
        val unknownExec = ScriptedExecutor(
            descriptor = writeDescriptor(),
            nextResult = {
                AgentToolResult(
                    status = AgentToolResultStatus.SUCCEEDED,
                    summary = "unclear",
                    dataJson = """{"guiOutcome":"UNKNOWN_SIDE_EFFECT"}"""
                )
            }
        )
        val unknownOut = buildGateway(unknownExec, guard).invoke(toolCall("n1", "device.tap", """{"x":1}"""))
        assertTrue("expected Failed but got $unknownOut", unknownOut is WorkflowToolOutcome.Failed)
        assertEquals("unknownOut=$unknownOut", WorkflowExecutionErrorCodes.TOOL_UNKNOWN, (unknownOut as WorkflowToolOutcome.Failed).errorCode)

        val takeoverExec = ScriptedExecutor(
            descriptor = writeDescriptor(),
            nextResult = {
                AgentToolResult(
                    status = AgentToolResultStatus.SUCCEEDED,
                    summary = "need login",
                    dataJson = """{"guiOutcome":"TAKEOVER_REQUIRED"}"""
                )
            }
        )
        val takeoverOut = buildGateway(takeoverExec, guard).invoke(toolCall("n2", "device.tap", """{"x":2}"""))
        assertTrue(takeoverOut is WorkflowToolOutcome.Failed)
    }

    private fun writeDescriptor(toolKey: String = "device.tap"): AgentToolDescriptor {
        val rawSchema = """{"additionalProperties":false,"properties":{"x":{"type":"integer"}},"required":["x"],"type":"object"}"""
        val compiled = SupportedToolSchemaValidator(codec).validateToolSchema(rawSchema) as AgentSchemaValidation.Supported
        return AgentToolDescriptor(
            toolKey = toolKey,
            version = "1",
            displayName = "Test Write Tool",
            description = "Test write tool",
            schemaJson = compiled.canonicalSchemaJson,
            schemaHash = compiled.schemaHash,
            sideEffect = AgentToolSideEffect.EXTERNAL_SIDE_EFFECT,
            dataClass = AgentDataClass.PRIVATE
        )
    }

    private fun toolCall(nodeId: String, toolKey: String, argsJson: String) = WorkflowToolCall(
        runId = baseRun.runId,
        frameKey = "main",
        nodeId = nodeId,
        toolKey = toolKey,
        argumentsJson = argsJson,
        scope = WorkflowToolScope("wf-task-1", "ws-1")
    )

    private fun buildGateway(
        exec: ScriptedExecutor,
        guard: AgentUnifiedDispatchGuard,
        events: RecordingSink = RecordingSink(baseRun),
        readRun: (suspend (String) -> AgentRun?)? = null
    ): PipelineWorkflowToolGateway {
        val ledger = InMemLedger()
        val catalog = object : AgentToolCatalog {
            override fun find(toolKey: String): AgentToolExecutor? =
                exec.takeIf { toolKey == exec.descriptor.toolKey }

            override fun snapshot(): List<AgentToolDescriptor> = listOf(exec.descriptor)
        }
        val hook = AgentFrozenCommandHook { req ->
            val command = FrozenToolCommand(
                invocationId = req.invocationId,
                runId = req.run.runId,
                stepId = req.stepId,
                callOrdinal = req.callOrdinal,
                toolKey = req.descriptor.toolKey,
                toolVersion = req.descriptor.version,
                schemaHash = req.descriptor.schemaHash,
                normalizedArgumentsJson = req.normalizedArgumentsJson,
                argumentsHash = req.argumentsHash,
                resourceFingerprint = "res-${req.descriptor.toolKey}",
                runEpoch = req.run.epoch,
                policyVersion = req.run.policy.policyVersion,
                expiresAtMillis = 9_999_999L
            )
            ledger.recordFrozen(
                AgentFrozenInvocation(
                    command = command,
                    descriptor = req.descriptor,
                    scope = AgentToolScope(
                        taskRoot = "wf-task-1",
                        logicalPaths = emptyList(),
                        expectedOldHash = null,
                        networkDestinations = emptyList(),
                        typedPreconditionJson = "{}"
                    ),
                    recordedAtMillis = 1_000_000L
                )
            )
            AgentFrozenCommandDecision.ReadyToExecute(command, AgentToolAuthorizationBasis.POLICY_ALLOW)
        }
        return PipelineWorkflowToolGateway(
            run = baseRun,
            task = baseTask,
            state = WorkflowToolRunState(baseRun),
            catalog = catalog,
            toolLedger = ledger,
            commandHook = hook,
            budgetPolicy = AgentBudgetPolicy(clock),
            ids = ids,
            clock = clock,
            receipts = WorkflowToolReceiptStore(folder.newFolder()),
            events = events,
            resume = null,
            codec = codec,
            dispatchGuard = guard,
            readRun = readRun ?: { events.latestRun }
        )
    }

    private class ScriptedExecutor(
        override val descriptor: AgentToolDescriptor,
        private val nextResult: () -> AgentToolResult = {
            AgentToolResult(AgentToolResultStatus.SUCCEEDED, "ok", "{}")
        }
    ) : AgentToolExecutor {
        var calls = 0
        override suspend fun execute(command: FrozenToolCommand, context: AgentToolContext): AgentToolResult {
            calls += 1
            return nextResult()
        }
    }

    private class RecordingSink(var latestRun: AgentRun? = null) : AgentRunEventSink {
        val types = mutableListOf<String>()
        override suspend fun append(run: AgentRun, type: String, summary: String?, causationId: String?): AgentRun {
            types += type
            val next = run.copy(revision = run.revision + 1, lastSequence = run.lastSequence + 1)
            latestRun = next
            return next
        }
    }

    private class InMemLedger : AgentToolInvocationLedger {
        private val rows = LinkedHashMap<String, ToolInvocation>()
        private val frozen = HashMap<String, AgentFrozenInvocation>()

        override suspend fun recordProposed(proposal: AgentToolProposal): AgentToolInvocationRecord {
            val row = ToolInvocation(
                invocationId = proposal.invocationId,
                runId = proposal.runId,
                stepId = proposal.stepId,
                callOrdinal = proposal.callOrdinal,
                toolKey = proposal.toolKey,
                toolVersion = proposal.toolVersion,
                schemaHash = proposal.schemaHash,
                frozenArgumentsRef = null,
                argumentsHash = proposal.argumentsHash,
                resourceFingerprint = "pending",
                status = ToolInvocationStatus.PROPOSED,
                idempotencyKey = proposal.idempotencyKey,
                resultRef = null,
                createdAtMillis = proposal.proposedAtMillis,
                updatedAtMillis = proposal.proposedAtMillis
            )
            rows[row.invocationId] = row
            return AgentToolInvocationRecord.Recorded(row)
        }

        override suspend fun recordFrozen(frozen: AgentFrozenInvocation): AgentToolInvocationRecord {
            val cur = rows[frozen.command.invocationId] ?: return AgentToolInvocationRecord.Rejected("MISSING", "missing")
            this.frozen[cur.invocationId] = frozen
            val next = cur.copy(
                status = ToolInvocationStatus.VALIDATED,
                argumentsHash = frozen.command.argumentsHash,
                resourceFingerprint = frozen.command.resourceFingerprint
            )
            rows[cur.invocationId] = next
            return AgentToolInvocationRecord.Recorded(next)
        }

        override suspend fun markWaitingApproval(invocationId: String, atMillis: Long): AgentToolInvocationUpdate =
            AgentToolInvocationUpdate.Updated

        override suspend fun markApproved(invocationId: String, atMillis: Long): AgentToolInvocationUpdate =
            AgentToolInvocationUpdate.Updated

        override suspend fun markRunning(invocationId: String, atMillis: Long): AgentToolInvocationUpdate {
            val cur = rows[invocationId] ?: return AgentToolInvocationUpdate.Rejected("MISSING", "missing")
            if (!cur.status.canStartExecution()) return AgentToolInvocationUpdate.Rejected("BAD_STATE", "bad")
            rows[invocationId] = cur.copy(status = ToolInvocationStatus.RUNNING)
            return AgentToolInvocationUpdate.Updated
        }

        override suspend fun markTerminal(
            invocationId: String,
            status: ToolInvocationStatus,
            possibleSideEffects: Boolean,
            resultRef: String?,
            atMillis: Long
        ): AgentToolInvocationUpdate {
            val cur = rows[invocationId] ?: return AgentToolInvocationUpdate.Rejected("MISSING", "missing")
            rows[invocationId] = cur.copy(status = status, resultRef = resultRef)
            return AgentToolInvocationUpdate.Updated
        }

        override suspend fun readInvocation(invocationId: String): ToolInvocation? = rows[invocationId]
        override suspend fun readFrozenInvocation(invocationId: String): AgentFrozenInvocation? = frozen[invocationId]
    }
}
