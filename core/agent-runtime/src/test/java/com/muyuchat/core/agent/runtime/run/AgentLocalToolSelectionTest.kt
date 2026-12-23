package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.runtime.AgentTranscriptEntry
import com.muyuchat.core.agent.runtime.testing.AgentRuntimeFixtures
import org.junit.Assert.*
import org.junit.Test

class AgentLocalToolSelectionTest {
    private val local = AgentRuntimeFixtures.binding()
    private val catalog = (1..12).map {
        AgentRuntimeFixtures.toolDescriptors().first().copy(toolKey = "other.tool$it")
    } + AgentRuntimeFixtures.toolDescriptors().first().copy(toolKey = "device.screen")

    @Test fun focusLocalOnlyAndRestoreOnRepair() {
        val shortlist = selectAgentTools(local, "截图", emptyList(), catalog)
        assertEquals("device.screen", shortlist.first().toolKey)
        assertEquals(8, shortlist.size)
        val repair = AgentTranscriptEntry.ProtocolError("bad", "{}")
        assertEquals(catalog, selectAgentTools(local, "截图", listOf(repair), catalog))
        assertEquals(catalog, selectAgentTools(local, "你好", emptyList(), catalog))
        assertEquals(catalog, selectAgentTools(local.copy(providerId = "cloud"), "截图", emptyList(), catalog))
    }
}
