package com.muyuchat.mca.agent.live

import com.muyuchat.core.agent.runtime.run.AgentInterjectionEnqueue
import com.muyuchat.core.agent.runtime.run.AgentInterjectionQueue
import com.muyuchat.core.agent.runtime.run.AgentInterjectionQueues
import com.muyuchat.mca.agent.live.AgentLiveController.Steering
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AgentLiveSteeringTest {
    private val live = AgentLiveController
    private val localQueues = AgentInterjectionQueues()
    private val id = "live-test"

    @Before fun installGateway() {
        live.setSteeringGateway { runId, _, commandId, text ->
            val entry = localQueues.offerEntryWithId(runId, commandId, text, 1_000L)
                ?: return@setSteeringGateway Steering.FULL
            if (entry is AgentInterjectionEnqueue.Rejected) Steering.INVALID else Steering.ACCEPTED
        }
    }

    @After fun cleanup() {
        live.setSteeringGateway(null)
        live.publishVirtualScreenClosed(id)
        live.publishVirtualScreenClosed("next")
        live.clearRun(null)
        localQueues.clear(id)
        localQueues.clear("next")
        AgentInterjectionQueues.global.clear(id)
        AgentInterjectionQueues.global.clear("next")
    }

    @Test fun steeringNeverTouchesGlobalQueue() {
        live.registerCancelHandler(id, "chat") {}
        assertEquals(Steering.ACCEPTED, live.steerChat("chat", "check battery", false, id, "cmd-1"))
        assertEquals(listOf("check battery"), localQueues.pending(id))
        assertTrue(AgentInterjectionQueues.global.pending(id).isEmpty())
        assertEquals(SteeringReceiptStatus.QUEUED, live.state.value.steeringReceipt?.status)
    }

    @Test fun unavailableWithoutRegisteredGateway() {
        live.setSteeringGateway(null)
        live.registerCancelHandler(id, "chat") {}
        assertEquals(Steering.UNAVAILABLE, live.steerChat("chat", "hello", false))
        assertEquals(SteeringReceiptStatus.REJECTED, live.state.value.steeringReceipt?.status)
        live.submitVoiceSteering("hello voice", id)
        assertEquals("实时插话通道暂不可用", live.state.value.statusText)
    }

    @Test fun missingOrDifferentChatCannotSteer() {
        live.registerCancelHandler(id) {}
        assertEquals(Steering.OTHER_CHAT, live.steerChat(null, "hello", false))
        live.registerCancelHandler(id, "chat") {}
        assertEquals(Steering.OTHER_CHAT, live.steerChat("other", "hello", false))
        assertEquals(Steering.ATTACHMENT, live.steerChat("chat", "hello", true))
        assertEquals(Steering.INVALID, live.steerChat("chat", "x".repeat(2001), false))
        assertTrue(localQueues.pending(id).isEmpty())
    }

    @Test fun queueRetainsAcceptedMessagesAndRejectsOverflow() {
        live.registerCancelHandler(id, "chat") {}
        val expected = List(AgentInterjectionQueue.MAX_ENTRIES) { "private-$it" }
        expected.forEach { assertEquals(Steering.ACCEPTED, live.steerChat("chat", it, false)) }
        assertFalse(live.state.value.statusText.contains("private"))
        assertEquals(Steering.FULL, live.steerChat("chat", "overflow", false))
        live.submitVoiceSteering("overflow", id)
        assertEquals(expected, localQueues.pending(id))
    }

    @Test fun delayedSendCannotBecomeANewTaskOrReachAReplacementRun() {
        live.registerCancelHandler(id, "chat") {}
        val pinned = live.runForChat("chat")
        live.clearRun(id)
        assertEquals(Steering.CHANGED, live.steerChat("chat", "late", false, pinned))
        live.registerCancelHandler("next", "chat") {}
        assertEquals(Steering.CHANGED, live.steerChat("chat", "late", false, pinned))
        assertEquals(Steering.CHANGED, live.steerChat("chat", "late", false, null))
        assertTrue(localQueues.pending("next").isEmpty())
    }

    @Test fun stopAndSwitchRejectLateVoiceCallbacks() {
        live.registerCancelHandler(id, "chat") {}
        live.emergencyStop()
        assertEquals(Steering.STOPPING, live.steerChat("chat", "ignored", false))
        live.registerCancelHandler("next", "other") {}
        live.submitVoiceSteering("late", id)
        assertTrue(localQueues.pending("next").isEmpty())
        live.submitVoiceSteering("current", "next")
        assertEquals(listOf("current"), localQueues.pending("next"))
    }

    @Test fun explicitFocusLocksAgainstBackgroundRegistrationsAndExposesSummaries() {
        live.registerCancelHandler("run-a", "chat-a", surfaceLabel = "virtual_screen") {}
        assertTrue(live.focusRun("run-a"))
        live.registerCancelHandler("run-b", "chat-b", surfaceLabel = "main_screen") {}

        assertEquals("run-a", live.state.value.activeRunId)
        val summaries = live.registeredRuns()
        assertEquals(2, summaries.size)
        assertTrue(summaries.first { it.runId == "run-a" }.isFocused)
        assertFalse(summaries.first { it.runId == "run-b" }.isFocused)
        assertEquals("virtual_screen", summaries.first { it.runId == "run-a" }.surfaceLabel)
        assertEquals("main_screen", summaries.first { it.runId == "run-b" }.surfaceLabel)

        live.notifyAgentAction("run-b", "正在读取设置")
        assertEquals("run-a", live.state.value.activeRunId)
        assertEquals("正在读取设置", live.registeredRuns().first { it.runId == "run-b" }.statusText)

        assertTrue(live.focusRun("run-b"))
        assertEquals("run-b", live.state.value.activeRunId)
        assertEquals("main_screen", live.state.value.activeSurfaceLabel)
        assertEquals("正在读取设置", live.state.value.statusText)
        assertNull(live.state.value.activeHighlight)
    }

    @Test fun reportSteeringOutcomeUpdatesReceiptState() {
        live.registerCancelHandler(id, "chat") {}
        val expected = listOf(
            SteeringReceiptStatus.SUBMITTING,
            SteeringReceiptStatus.ACCEPTED,
            SteeringReceiptStatus.QUEUED,
            SteeringReceiptStatus.CLAIMED,
            SteeringReceiptStatus.INCLUDED,
            SteeringReceiptStatus.APPLIED,
            SteeringReceiptStatus.WITHDRAWN,
            SteeringReceiptStatus.REJECTED,
            SteeringReceiptStatus.INEFFECTIVE
        )
        assertEquals(9, SteeringReceiptStatus.values().size)
        expected.forEachIndexed { index, status ->
            val cmdId = "cmd-$index"
            live.reportSteeringOutcome(id, cmdId, status, "detail-$index")
            assertEquals(status, live.state.value.steeringReceipt?.status)
            assertEquals(cmdId, live.state.value.steeringReceipt?.commandId)
        }
    }

    @Test fun surfaceMismatchIsScopedByRunId() {
        live.registerCancelHandler("run-a", "chat-a", surfaceLabel = "virtual_screen") {}
        assertTrue(live.focusRun("run-a"))
        live.registerCancelHandler("run-b", "chat-b", surfaceLabel = "virtual_screen") {}

        val promptB = SurfaceMismatchPrompt("run-b", "virtual_screen", "vscreen offline", true)
        live.publishSurfaceMismatch(promptB)
        assertNull("background mismatch must not hijack focused run", live.state.value.surfaceMismatch)

        val promptA = SurfaceMismatchPrompt("run-a", "virtual_screen", "run-a offline", true)
        live.publishSurfaceMismatch(promptA)
        assertEquals(promptA, live.state.value.surfaceMismatch)

        // Clearing a different runId must not clear run-a's prompt.
        live.clearSurfaceMismatch("other-run")
        assertEquals(promptA, live.state.value.surfaceMismatch)

        live.clearSurfaceMismatch("run-a")
        assertNull(live.state.value.surfaceMismatch)

        // Focusing run-b exposes its stored mismatch prompt until cleared or run-b ends.
        assertTrue(live.focusRun("run-b"))
        assertEquals(promptB, live.state.value.surfaceMismatch)
        live.clearRun("run-b")
        assertNull(live.state.value.surfaceMismatch)
        live.clearRun("run-a")
    }

    @Test fun clearRunPreservesSurfaceMismatchWhenRequestedForPausedRun() {
        val prompt = SurfaceMismatchPrompt(
            runId = "run-paused-vs",
            requestedSurface = "virtual_screen",
            reason = "DISPLAY_CREATE_FAILED",
            canOfferMainScreenSwitch = true
        )
        live.registerCancelHandler("run-paused-vs", "chat-vs", surfaceLabel = "virtual_screen") {}
        assertTrue(live.focusRun("run-paused-vs"))
        live.publishSurfaceMismatch(prompt)
        live.clearRun("run-paused-vs", preserveSurfaceMismatch = true)
        assertFalse(live.state.value.isRunning)
        assertEquals(prompt, live.state.value.surfaceMismatch)
        live.clearRun("run-paused-vs")
        assertNull(live.state.value.surfaceMismatch)
    }

    @Test fun updateTaskContextIsScopedToRunAndClearedOnRunEnd() {
        live.registerCancelHandler("run-1", "chat-1", surfaceLabel = "main_screen") {}
        assertTrue(live.focusRun("run-1"))
        live.updateTaskContext(
            runId = "run-1",
            taskGoal = "检查耗电排行",
            activeApp = "com.android.settings",
            currentSubTask = "进入电池页面",
            waitingReason = ""
        )
        assertEquals("检查耗电排行", live.state.value.taskGoal)
        assertEquals("com.android.settings", live.state.value.activeApp)
        assertEquals("进入电池页面", live.state.value.currentSubTask)

        live.registerCancelHandler("run-2", "chat-2", surfaceLabel = "virtual_screen") {}
        live.updateTaskContext(runId = "run-2", taskGoal = "整理文件", activeApp = "workspace")
        assertEquals("检查耗电排行", live.state.value.taskGoal)

        assertTrue(live.focusRun("run-2"))
        assertEquals("整理文件", live.state.value.taskGoal)
        assertEquals("workspace", live.state.value.activeApp)

        live.clearRun("run-2")
        live.clearRun("run-1")
        assertEquals("", live.state.value.taskGoal)
        assertEquals("", live.state.value.activeApp)
        assertEquals("", live.state.value.currentSubTask)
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
