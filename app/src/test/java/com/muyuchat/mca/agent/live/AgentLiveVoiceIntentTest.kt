package com.muyuchat.mca.agent.live

import com.muyuchat.mca.overlay.live.VirtualScreenBinding
import com.muyuchat.mca.overlay.live.shouldAcceptVirtualScreenAction
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentLiveVoiceIntentTest {

    @Test
    fun urgentStopCommandsAreRecognized() {
        val commands = listOf(
            "停止",
            "停止任务",
            "停下",
            "停下来",
            "停！",
            "紧急停止",
            "请停止任务",
            "快停下，别点了",
            "别点了",
            "不要再点了",
            "取消任务",
            "终止任务",
            "stop",
            "Stop!",
            "stop the task now",
            "emergency stop",
            "abort",
            "cancel task",
            "stop clicking",
            "don't tap"
        )
        commands.forEach { phrase ->
            assertTrue("expected emergency stop for: $phrase", classifyEmergencyStopIntent(phrase))
        }
    }

    @Test
    fun negatedQuotedHoldAndIncidentalMentionsNeverTriggerEmergencyStop() {
        val nonCommands = listOf(
            "",
            "   ",
            "不要停止",
            "别停止",
            "别停了，继续",
            "不要停下来",
            "停一下等我看看",
            "停一下",
            "暂停一下",
            "他说“停止”",
            "点击停止按钮",
            "屏幕上的停止按钮",
            "怎么停止任务？",
            "停车场",
            "不停地往下滑",
            "别点发送",
            "不要点删除",
            "don't stop",
            "do not stop, keep going",
            "he said \"stop\"",
            "bus stop",
            "non-stop scrolling",
            "stopword",
            "stop?"
        )
        nonCommands.forEach { phrase ->
            assertFalse("must NOT emergency stop for: $phrase", classifyEmergencyStopIntent(phrase))
        }
    }

    @Test
    fun pinnedVoiceTargetRequiresMatchingRunIdAndChatId() {
        val pinned = PinnedVoiceTarget(runId = "run-1", chatId = "chat-1")
        assertTrue(matchesPinnedVoiceTarget(pinned, PinnedVoiceTarget("run-1", "chat-1")))
        assertFalse(matchesPinnedVoiceTarget(pinned, PinnedVoiceTarget("run-2", "chat-1")))
        assertFalse(matchesPinnedVoiceTarget(pinned, PinnedVoiceTarget("run-1", "chat-2")))
        assertFalse(matchesPinnedVoiceTarget(pinned, PinnedVoiceTarget("run-1", null)))
        assertFalse(matchesPinnedVoiceTarget(PinnedVoiceTarget(null, "chat-1"), PinnedVoiceTarget(null, "chat-1")))
        assertFalse(matchesPinnedVoiceTarget(PinnedVoiceTarget("  ", "chat-1"), PinnedVoiceTarget("  ", "chat-1")))
    }

    @Test
    fun virtualScreenActionsRejectStaleSessionOrReusedDisplay() {
        val rendered = VirtualScreenBinding(sessionKey = "run-a", displayId = 42)
        assertTrue(shouldAcceptVirtualScreenAction(rendered, VirtualScreenBinding("run-a", 42)))
        assertFalse(shouldAcceptVirtualScreenAction(rendered, VirtualScreenBinding("run-b", 42)))
        assertFalse(shouldAcceptVirtualScreenAction(rendered, VirtualScreenBinding("run-a", 43)))
        assertFalse(shouldAcceptVirtualScreenAction(rendered, null))
        assertFalse(shouldAcceptVirtualScreenAction(null, rendered))
        assertFalse(shouldAcceptVirtualScreenAction(VirtualScreenBinding("", 42), VirtualScreenBinding("", 42)))
        assertFalse(shouldAcceptVirtualScreenAction(VirtualScreenBinding("run-a", 0), VirtualScreenBinding("run-a", 0)))
    }
}
