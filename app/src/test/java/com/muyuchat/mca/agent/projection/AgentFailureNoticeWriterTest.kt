package com.muyuchat.mca.agent.projection

import com.muyuchat.core.agent.contract.AgentEvent
import com.muyuchat.core.agent.contract.AgentEventTypes
import com.muyuchat.core.agent.contract.AgentPauseReason
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.core.engine.Role
import com.muyuchat.mca.agent.data.AgentTestFixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentFailureNoticeWriterTest {

    private fun run(
        state: AgentRunState,
        reason: AgentPauseReason = AgentPauseReason.NONE
    ): AgentRun = AgentTestFixtures.run(
        runId = "run-failure-1",
        state = state,
        reason = reason
    )

    private fun event(type: String, summary: String?): AgentEvent = AgentEvent(
        eventId = "evt-1",
        runId = "run-failure-1",
        sequence = 1L,
        type = type,
        createdAtMillis = 1_000L,
        summary = summary
    )

    @Test
    fun `failed run writes non-summarizable failure bubble with readable detail`() {
        val message = AgentFailureNoticeWriter.messageFor(
            run = run(AgentRunState.FAILED),
            events = listOf(event(AgentEventTypes.RUN_TERMINAL, "云端接口返回 401")),
            chatSessionId = "session-1",
            createdAtMillis = 2_000L
        )
        requireNotNull(message)
        assertEquals(Role.ASSISTANT, message.role)
        assertTrue(message.content.contains("Agent 任务未能完成"))
        assertTrue(message.content.contains("云端接口返回 401"))
        val trace = requireNotNull(message.agentTrace)
        assertEquals(AgentStopHandoffWriter.HANDOFF_KIND, trace.kind)
        assertFalse(trace.carriesContextSummary)
    }

    @Test
    fun `non-user zero-step pause surfaces mapped reason`() {
        val message = AgentFailureNoticeWriter.messageFor(
            run = run(AgentRunState.PAUSED, AgentPauseReason.MODEL_PROTOCOL_ERROR),
            events = emptyList(),
            chatSessionId = "session-1"
        )
        requireNotNull(message)
        assertTrue(message.content.contains("Agent 任务已暂停"))
        assertFalse(requireNotNull(message.agentTrace).carriesContextSummary)
    }

    @Test
    fun `cancelled and user-requested pause stay silent`() {
        assertNull(
            AgentFailureNoticeWriter.messageFor(
                run = run(AgentRunState.CANCELLED),
                events = emptyList(),
                chatSessionId = "session-1"
            )
        )
        assertNull(
            AgentFailureNoticeWriter.messageFor(
                run = run(AgentRunState.PAUSED, AgentPauseReason.USER_REQUESTED),
                events = emptyList(),
                chatSessionId = "session-1"
            )
        )
        assertNull(
            AgentFailureNoticeWriter.messageFor(
                run = run(AgentRunState.FAILED),
                events = emptyList(),
                chatSessionId = null
            )
        )
    }
}
