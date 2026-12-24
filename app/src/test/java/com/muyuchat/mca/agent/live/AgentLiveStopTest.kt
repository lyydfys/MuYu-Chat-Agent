package com.muyuchat.mca.agent.live

import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class AgentLiveStopTest {
    private val live = AgentLiveController

    @After fun cleanup() = live.clearRun(null)

    @Test fun stopNeedsConfirmationAndCannotClearAnotherRun() {
        var count = 0
        live.registerCancelHandler("a") { count++ }
        live.emergencyStop()
        live.emergencyStop()
        assertEquals(1, count)
        assertTrue(live.state.value.isRunning)
        live.stopUnconfirmed("a")
        live.emergencyStop()
        assertEquals(2, count)
        live.registerCancelHandler("b") {}
        live.clearRun("a")
        assertEquals("b", live.state.value.activeRunId)
        live.clearRun("b")
        assertFalse(live.state.value.isRunning)
    }
}
