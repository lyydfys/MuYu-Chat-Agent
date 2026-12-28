package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentError
import com.muyuchat.core.agent.contract.AgentErrorCategory
import com.muyuchat.core.agent.contract.AgentErrorCodes
import com.muyuchat.core.agent.contract.AgentPauseReason
import com.muyuchat.core.agent.contract.AgentProtocolMode
import com.muyuchat.core.agent.contract.AgentRetryability
import com.muyuchat.core.agent.runtime.AgentDecodeResult
import com.muyuchat.core.agent.runtime.AgentTranscriptEntry
import com.muyuchat.core.agent.runtime.context.AgentContextAssembler
import com.muyuchat.core.agent.runtime.context.AgentContextAssemblyRequest
import com.muyuchat.core.agent.runtime.context.AgentContextAssemblyResult
import com.muyuchat.core.agent.runtime.context.ContextPlanSnapshot
import com.muyuchat.core.agent.runtime.protocol.AgentPromptedTranscriptSerializer
import com.muyuchat.core.agent.runtime.protocol.PromptedV1Decoder
import com.muyuchat.core.agent.runtime.protocol.StrictAgentJsonCodec
import com.muyuchat.core.agent.runtime.testing.AgentTestFixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tests for [AgentRecoveryStrategy] (all 9 causes) and optional observer hooks. */
class AgentRecoveryStrategyAndHooksTest {

    @Test
    fun `recovery strategy maps all nine failure causes to actionable plans`() {
        val causes = AgentFailureCause.entries
        assertEquals(9, causes.size)
        for (cause in causes) {
            val plan = AgentRecoveryStrategy.planFor(cause)
            assertEquals(cause, plan.cause)
            assertTrue("$cause message must be non-blank", plan.userMessage.isNotBlank())
            assertTrue("$cause must expose at least one safe action", plan.safeActions.isNotEmpty())
        }
        assertFalse(AgentRecoveryStrategy.planFor(AgentFailureCause.CONTEXT_OVERFLOW).retryable)
        assertFalse(AgentRecoveryStrategy.planFor(AgentFailureCause.SYSTEM_PERMISSION_CHANGED).retryable)
        assertTrue(AgentRecoveryStrategy.planFor(AgentFailureCause.TOOL_EXCEPTION, possibleSideEffects = true).verifyExternalStateBeforeRetry)
        assertFalse(AgentRecoveryStrategy.planFor(AgentFailureCause.TOOL_EXCEPTION, possibleSideEffects = true).retryable)
        assertFalse(AgentRecoveryStrategy.planFor(AgentFailureCause.TOOL_EXCEPTION, possibleSideEffects = false).verifyExternalStateBeforeRetry)
        assertTrue(AgentRecoveryStrategy.planFor(AgentFailureCause.TOOL_EXCEPTION, possibleSideEffects = false).retryable)
        assertTrue(AgentRecoveryStrategy.planFor(AgentFailureCause.APP_LAUNCH_FAILURE).verifyExternalStateBeforeRetry)
        assertTrue(AgentRecoveryStrategy.planFor(AgentFailureCause.VIRTUAL_SCREEN_INVALID).verifyExternalStateBeforeRetry)
        assertTrue(AgentRecoveryStrategy.planFor(AgentFailureCause.NETWORK_ERROR, possibleSideEffects = true).verifyExternalStateBeforeRetry)
        assertTrue(AgentRecoveryStrategy.planFor(AgentFailureCause.FGS_UNAVAILABLE).safeActions.contains(AgentRecoveryAction.RETURN_TO_FOREGROUND))
        assertTrue(AgentRecoveryStrategy.planFor(AgentFailureCause.MODEL_RESOURCE_BUSY).safeActions.contains(AgentRecoveryAction.WAIT_FOR_RESOURCE))
    }

    @Test
    fun `recovery classifier identifies all nine failure modes from errors and hints`() {
        assertEquals(
            AgentFailureCause.MODEL_UNRESPONSIVE,
            AgentRecoveryStrategy.classify(error(AgentErrorCodes.BUDGET_TIME_LIMIT, AgentErrorCategory.RESOURCE, "model_wall_timeout"))
        )
        assertEquals(
            AgentFailureCause.CONTEXT_OVERFLOW,
            AgentRecoveryStrategy.classify(error(AgentErrorCodes.MODEL_CONTEXT_LIMIT, AgentErrorCategory.MODEL))
        )
        assertEquals(
            AgentFailureCause.TOOL_EXCEPTION,
            AgentRecoveryStrategy.classify(error(AgentErrorCodes.TOOL_RESULT_UNKNOWN, AgentErrorCategory.TOOL))
        )
        assertEquals(
            AgentFailureCause.SYSTEM_PERMISSION_CHANGED,
            AgentRecoveryStrategy.classify(error(AgentErrorCodes.PERMISSION_SCOPE_REVOKED, AgentErrorCategory.PERMISSION))
        )
        assertEquals(
            AgentFailureCause.FGS_UNAVAILABLE,
            AgentRecoveryStrategy.classify(null, pauseReason = AgentPauseReason.FOREGROUND_SERVICE_UNAVAILABLE)
        )
        assertEquals(
            AgentFailureCause.APP_LAUNCH_FAILURE,
            AgentRecoveryStrategy.classify(error(AgentErrorCodes.TOOL_FAILED, AgentErrorCategory.TOOL), detailHint = "launch failed: activity not found")
        )
        assertEquals(
            AgentFailureCause.VIRTUAL_SCREEN_INVALID,
            AgentRecoveryStrategy.classify(error(AgentErrorCodes.TOOL_FAILED, AgentErrorCategory.TOOL), detailHint = "virtual_screen display_invalid")
        )
        assertEquals(
            AgentFailureCause.NETWORK_ERROR,
            AgentRecoveryStrategy.classify(error(AgentErrorCodes.MODEL_TERMINAL_UNVERIFIED, AgentErrorCategory.MODEL), detailHint = "socket reset")
        )
        assertEquals(
            AgentFailureCause.MODEL_RESOURCE_BUSY,
            AgentRecoveryStrategy.classify(error(AgentErrorCodes.RESOURCE_BUSY, AgentErrorCategory.RESOURCE))
        )
    }

    @Test
    fun `planForError marks unknown tool results as requiring external verification`() {
        val plan = AgentRecoveryStrategy.planForError(
            error(AgentErrorCodes.TOOL_RESULT_UNKNOWN, AgentErrorCategory.TOOL, possibleSideEffects = false)
        )
        assertEquals(AgentFailureCause.TOOL_EXCEPTION, plan.cause)
        assertTrue(plan.verifyExternalStateBeforeRetry)
        assertFalse(plan.retryable)
    }

    @Test
    fun `context assembler observer emits ready and overflow snapshots without altering output`() {
        val codec = StrictAgentJsonCodec()
        val serializer = AgentPromptedTranscriptSerializer(codec)
        val observed = mutableListOf<ContextPlanSnapshot>()
        val baselineAssembler = AgentContextAssembler(serializer, codec = codec)
        val observedAssembler = AgentContextAssembler(serializer, codec = codec, planObserver = { observed += it })
        val throwingAssembler = AgentContextAssembler(serializer, codec = codec, planObserver = { error("observer boom") })

        val readyReq = AgentContextAssemblyRequest(
            systemPrompt = "SYSTEM",
            userGoal = "do work",
            entries = listOf(AgentTranscriptEntry.ProtocolError("PROTOCOL_UNKNOWN_FIELD", "{}")),
            contextWindowTokens = 8_192,
            reservedOutputTokens = 256
        )
        assertEquals(baselineAssembler.assemble(readyReq), observedAssembler.assemble(readyReq))
        assertEquals(baselineAssembler.assemble(readyReq), throwingAssembler.assemble(readyReq))
        assertEquals(1, observed.size)
        assertFalse(observed.single().overflow)
        assertEquals(AgentProtocolMode.PROMPTED_V1, observed.single().protocolMode)
        assertEquals(1, observed.single().entryCount)

        val overflowReq = readyReq.copy(contextWindowTokens = 10)
        val ovf = observedAssembler.assemble(overflowReq)
        assertTrue(ovf is AgentContextAssemblyResult.Overflow)
        assertEquals(2, observed.size)
        assertTrue(observed.last().overflow)
    }

    @Test
    fun `prompted decoder scanObserver observes accepted and rejected inputs without bypassing strictness`() {
        val codec = StrictAgentJsonCodec()
        val events = mutableListOf<Pair<String, Boolean>>()
        val baseline = PromptedV1Decoder({ setOf("workspace.read_text") }, codec)
        val observed = PromptedV1Decoder(
            availableToolKeys = { setOf("workspace.read_text") },
            codec = codec,
            scanObserver = { raw, accepted -> events += raw to accepted }
        )
        val throwing = PromptedV1Decoder(
            availableToolKeys = { setOf("workspace.read_text") },
            codec = codec,
            scanObserver = { _, _ -> error("scan boom") }
        )

        val valid = AgentTestFixtures.finalEnvelope("done")
        val invalid = "```json\n$valid\n```"

        assertEquals(baseline.decode(valid), observed.decode(valid))
        assertEquals(baseline.decode(invalid), observed.decode(invalid))
        assertEquals(baseline.decode(invalid), throwing.decode(invalid))
        assertTrue(observed.decode(invalid) is AgentDecodeResult.Rejected)
        assertEquals(listOf(valid to true, invalid to false, invalid to false), events)
    }

    private fun error(
        code: String,
        category: AgentErrorCategory,
        causeRef: String? = null,
        possibleSideEffects: Boolean = false
    ): AgentError = AgentError(
        code = code,
        category = category,
        retryability = AgentRetryability.AFTER_USER_ACTION,
        safeMessage = "failure",
        correlationId = "test",
        causeRef = causeRef,
        possibleSideEffects = possibleSideEffects
    )
}
