package com.muyuchat.mca.agent.live

import com.muyuchat.core.agent.runtime.run.AgentInterjectionQueue
import com.muyuchat.core.agent.runtime.run.AgentInterjectionQueues
import com.muyuchat.mca.agent.live.AgentLiveController.Steering
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class AgentLiveSteeringTest {
    private val live = AgentLiveController
    private val queues = AgentInterjectionQueues.global
    private val id = "live-test"

    @After fun cleanup() {
        live.publishVirtualScreenClosed(id)
        live.publishVirtualScreenClosed("next")
        live.clearRun(null)
        queues.clear(id)
        queues.clear("next")
    }

    @Test fun missingOrDifferentChatCannotSteer() {
        live.registerCancelHandler(id) {}
        assertEquals(Steering.OTHER_CHAT, live.steerChat(null, "hello", false))
        live.registerCancelHandler(id, "chat") {}
        assertEquals(Steering.OTHER_CHAT, live.steerChat("other", "hello", false))
        assertEquals(Steering.ATTACHMENT, live.steerChat("chat", "hello", true))
        assertEquals(Steering.INVALID, live.steerChat("chat", "x".repeat(2001), false))
        assertTrue(queues.pending(id).isEmpty())
    }

    @Test fun queueRetainsAcceptedMessagesAndRejectsOverflow() {
        live.registerCancelHandler(id, "chat") {}
        val expected = List(AgentInterjectionQueue.MAX_ENTRIES) { "private-$it" }
        expected.forEach { assertEquals(Steering.ACCEPTED, live.steerChat("chat", it, false)) }
        assertFalse(live.state.value.statusText.contains("private"))
        assertEquals(Steering.FULL, live.steerChat("chat", "overflow", false))
        live.submitVoiceSteering("overflow", id)
        assertEquals(expected, queues.pending(id))
    }

    @Test fun delayedSendCannotBecomeANewTaskOrReachAReplacementRun() {
        live.registerCancelHandler(id, "chat") {}
        val pinned = live.runForChat("chat")
        live.clearRun(id)
        assertEquals(Steering.CHANGED, live.steerChat("chat", "late", false, pinned))
        live.registerCancelHandler("next", "chat") {}
        assertEquals(Steering.CHANGED, live.steerChat("chat", "late", false, pinned))
        assertEquals(Steering.CHANGED, live.steerChat("chat", "late", false, null))
        assertTrue(queues.pending("next").isEmpty())
    }

    @Test fun stopAndSwitchRejectLateVoiceCallbacks() {
        live.registerCancelHandler(id, "chat") {}
        live.emergencyStop()
        assertEquals(Steering.STOPPING, live.steerChat("chat", "ignored", false))
        live.registerCancelHandler("next", "other") {}
        live.submitVoiceSteering("late", id)
        assertTrue(queues.pending("next").isEmpty())
        live.submitVoiceSteering("current", "next")
        assertEquals(listOf("current"), queues.pending("next"))
    }

    @Test fun reusedDisplayNeverInheritsFrameOrAcceptsLatePreview() {
        live.registerCancelHandler(id, "chat") {}
        live.publishVirtualScreenOpened(id, 42, 720, 1280, null)
        live.publishVirtualScreenFrame(id, byteArrayOf(1))
        assertTrue(live.expandVirtualScreen(id))
        live.registerCancelHandler("next", "other") {}
        assertFalse(live.expandVirtualScreen(id))
        live.publishVirtualScreenOpened("next", 42, 720, 1280, null)
        live.publishVirtualScreenFrame(id, byteArrayOf(2))
        live.publishVirtualScreenClosed(id)
        assertEquals("next", live.state.value.virtualScreen?.sessionKey)
        assertNull(live.state.value.virtualScreen?.latestFrameJpeg)
    }
}
