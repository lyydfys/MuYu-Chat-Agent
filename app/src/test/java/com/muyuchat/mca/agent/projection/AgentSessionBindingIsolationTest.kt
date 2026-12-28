package com.muyuchat.mca.agent.projection

import com.muyuchat.mca.LiveAgentRunSessionCache
import com.muyuchat.mca.agent.live.AgentLiveController
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S01 regression tests for multi-session binding isolation, late-terminal safety,
 * same-session selection priority, explicit focus pinning, and stop phrase negation.
 */
class AgentSessionBindingIsolationTest {

    @After
    fun cleanup() {
        LiveAgentRunSessionCache.clearForTests()
        AgentLiveController.clearRun(null)
    }

    @Test
    fun `session cache isolates A and B and blank keys never share`() {
        LiveAgentRunSessionCache.record("session-A", "run-A")
        assertEquals("run-A", LiveAgentRunSessionCache.get("session-A"))
        assertNull("session B must never see session A's run", LiveAgentRunSessionCache.get("session-B"))
        assertNull("blank session must never share", LiveAgentRunSessionCache.get(""))
        assertNull("null session must never share", LiveAgentRunSessionCache.get(null))

        LiveAgentRunSessionCache.record("", "run-orphan")
        assertNull(LiveAgentRunSessionCache.get(""))

        // Late settlement for run-A must not erase run-B or a newer run-A2.
        LiveAgentRunSessionCache.record("session-B", "run-B")
        assertFalse(LiveAgentRunSessionCache.forget("session-B", "run-A"))
        assertEquals("run-B", LiveAgentRunSessionCache.get("session-B"))

        LiveAgentRunSessionCache.record("session-A", "run-A2")
        assertFalse(LiveAgentRunSessionCache.forget("session-A", "run-A"))
        assertEquals("run-A2", LiveAgentRunSessionCache.get("session-A"))
        assertTrue(LiveAgentRunSessionCache.forget("session-A", "run-A2"))
        assertNull(LiveAgentRunSessionCache.get("session-A"))
    }

    @Test
    fun `fallback selection follows explicit then awaiting then running then resumable then queued`() {
        val bindings = mapOf(
            "t1" to "chat-1",
            "t2" to "chat-1",
            "t3" to "chat-1",
            "t4" to "chat-1"
        )
        val runs = listOf(
            AgentLiveRunFallback.NonTerminalRun("run-queued", "t4", 4000L, awaitingUser = false, priorityBucket = 3),
            AgentLiveRunFallback.NonTerminalRun("run-resumable", "t3", 3000L, awaitingUser = false, priorityBucket = 2),
            AgentLiveRunFallback.NonTerminalRun("run-running", "t2", 2000L, awaitingUser = false, priorityBucket = 1),
            AgentLiveRunFallback.NonTerminalRun("run-await", "t1", 1000L, awaitingUser = true, priorityBucket = 0)
        )
        assertEquals(
            "run-await",
            AgentLiveRunFallback.latestForSession(runs, bindings, "chat-1", nowMillis = 5000L)
        )
        assertEquals(
            "run-queued",
            AgentLiveRunFallback.latestForSession(
                runs, bindings, "chat-1", nowMillis = 5000L, preferredRunId = "run-queued"
            )
        )
        // Deterministic tie-breaker: newest updatedAtMillis, then runId ascending.
        val tied = listOf(
            AgentLiveRunFallback.NonTerminalRun("run-b", "t1", 2000L, awaitingUser = false, priorityBucket = 1),
            AgentLiveRunFallback.NonTerminalRun("run-a", "t2", 2000L, awaitingUser = false, priorityBucket = 1)
        )
        assertEquals(
            "run-a",
            AgentLiveRunFallback.latestForSession(tied, bindings, "chat-1", nowMillis = 3000L)
        )
    }

    @Test
    fun `explicitly focused task is not stolen by background task registration`() {
        var stopACalled = false
        var stopBCalled = false
        AgentLiveController.registerCancelHandler("run-A", "chat-A") { stopACalled = true }
        assertTrue(AgentLiveController.focusRun("run-A"))
        AgentLiveController.registerCancelHandler("run-B", "chat-B") { stopBCalled = true }

        assertEquals("run-A", AgentLiveController.state.value.activeRunId)
        assertEquals("run-A", AgentLiveController.runForChat("chat-A"))
        assertEquals("run-B", AgentLiveController.runForChat("chat-B"))
        assertEquals(setOf("run-A", "run-B"), AgentLiveController.registeredRunIds())

        AgentLiveController.emergencyStop("test")
        assertTrue(stopACalled)
        assertFalse(stopBCalled)

        // Clearing B must not disturb focused A.
        AgentLiveController.clearRun("run-B")
        assertEquals("run-A", AgentLiveController.state.value.activeRunId)
    }

    @Test
    fun `emergency stop classifier rejects negated and pause-only phrases`() {
        assertFalse(AgentLiveController.isEmergencyStopPhrase("不要停止"))
        assertFalse(AgentLiveController.isEmergencyStopPhrase("别停了，继续"))
        assertFalse(AgentLiveController.isEmergencyStopPhrase("停一下等我看看"))
        assertFalse(AgentLiveController.isEmergencyStopPhrase("don't stop"))
        assertTrue(AgentLiveController.isEmergencyStopPhrase("停止任务"))
        assertTrue(AgentLiveController.isEmergencyStopPhrase("停下"))
        assertTrue(AgentLiveController.isEmergencyStopPhrase("stop"))
    }
}
