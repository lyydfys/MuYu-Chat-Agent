package com.muyuchat.mca.agent.notify

import com.muyuchat.core.agent.contract.AgentRunState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「需要你」通知的纯逻辑测试：状态映射、去重收敛、陈旧点按、正文脱敏。
 *
 * 全部不依赖 Android：这四类问题在真机上分别表现为"该叫的时候没叫""重复弹很多条"
 * "点了旧通知把新任务停了""锁屏上泄漏了任务内容"，都只能靠纯函数逐条钉死。
 */
class AgentAttentionNotificationTest {

    private fun target(
        runId: String = "run-attention-1",
        epoch: Long = 7L,
        sessionId: String? = "chat-session-1"
    ): AgentAttentionTarget = AgentAttentionTarget(runId, epoch, sessionId)

    // ---------------------------------------------------------------- 状态映射

    @Test
    fun `only the two waiting states need the user`() {
        assertEquals(AgentAttentionKind.QUESTION, AgentAttentionPolicy.attentionFor(AgentRunState.WAITING_USER))
        assertEquals(
            AgentAttentionKind.APPROVAL,
            AgentAttentionPolicy.attentionFor(AgentRunState.WAITING_APPROVAL)
        )

        val notWaiting = listOf(
            AgentRunState.RUNNING,
            AgentRunState.QUEUED,
            AgentRunState.PAUSING,
            AgentRunState.STOPPING,
            AgentRunState.PAUSED,
            AgentRunState.NEEDS_REVIEW,
            AgentRunState.WAITING_RESOURCE,
            AgentRunState.SUCCEEDED,
            AgentRunState.FAILED,
            AgentRunState.CANCELLED,
            AgentRunState.SUPERSEDED,
            AgentRunState.INTERRUPTED
        )
        notWaiting.forEach { state ->
            assertNull("$state must not ping the user", AgentAttentionPolicy.attentionFor(state))
            assertTrue(AgentAttentionPolicy.mustWithdraw(state))
        }

        // 等待态本身不需要撤销（撤销只发生在离开等待态时）。
        assertFalse(AgentAttentionPolicy.mustWithdraw(AgentRunState.WAITING_USER))
        assertFalse(AgentAttentionPolicy.mustWithdraw(AgentRunState.WAITING_APPROVAL))
    }

    // ---------------------------------------------------------------- 去重与收敛

    @Test
    fun `the first waiting snapshot shows one card and the same run only refreshes it`() {
        val shown = AgentAttentionShown.of(target())
        val first = AgentAttentionPlanner.plan(
            shown = null,
            state = AgentRunState.WAITING_APPROVAL,
            target = target(),
            appForeground = false,
            currentSessionId = null
        )
        assertTrue(first is AgentAttentionAction.Show)

        val second = AgentAttentionPlanner.plan(
            shown = shown,
            state = AgentRunState.WAITING_USER,
            target = target(),
            appForeground = false,
            currentSessionId = null
        )
        // 同 run 同 epoch：只刷新，不再提示第二次。
        assertTrue(second is AgentAttentionAction.Refresh)
        assertEquals(AgentAttentionKind.QUESTION, (second as AgentAttentionAction.Refresh).kind)
    }

    @Test
    fun `a different run replaces the card while only one card is ever kept`() {
        val first = target(runId = "run-a", epoch = 3L)
        val second = target(runId = "run-b", epoch = 4L)
        val plan = AgentAttentionPlanner.plan(
            shown = AgentAttentionShown.of(first),
            state = AgentRunState.WAITING_USER,
            target = second,
            appForeground = false,
            currentSessionId = null
        )
        assertTrue(plan is AgentAttentionAction.Show)
        assertEquals("run-b", (plan as AgentAttentionAction.Show).target.runId)
    }

    @Test
    fun `leaving the waiting state withdraws the card`() {
        val shown = AgentAttentionShown.of(target())
        listOf(AgentRunState.RUNNING, AgentRunState.SUCCEEDED, AgentRunState.FAILED)
            .forEach { state ->
                assertEquals(
                    "$state must withdraw",
                    AgentAttentionAction.Clear,
                    AgentAttentionPlanner.plan(
                        shown = shown,
                        state = state,
                        target = target(),
                        appForeground = false,
                        currentSessionId = null
                    )
                )
            }
    }

    @Test
    fun `nothing is posted when there is no run and nothing to withdraw`() {
        assertEquals(
            AgentAttentionAction.None,
            AgentAttentionPlanner.plan(
                shown = null,
                state = null,
                target = null,
                appForeground = false,
                currentSessionId = null
            )
        )
        assertEquals(
            AgentAttentionAction.Clear,
            AgentAttentionPlanner.plan(
                shown = AgentAttentionShown.of(target()),
                state = null,
                target = null,
                appForeground = false,
                currentSessionId = null
            )
        )
    }

    // ---------------------------------------------------------------- 前台抑制

    @Test
    fun `a user already looking at that conversation is not pinged again`() {
        assertTrue(
            AgentAttentionPolicy.shouldSuppress(
                appForeground = true,
                currentSessionId = "chat-session-1",
                targetSessionId = "chat-session-1"
            )
        )
        // 前台但在别的会话：仍然要叫回来。
        assertFalse(
            AgentAttentionPolicy.shouldSuppress(
                appForeground = true,
                currentSessionId = "chat-session-2",
                targetSessionId = "chat-session-1"
            )
        )
        // 后台一定要叫。
        assertFalse(
            AgentAttentionPolicy.shouldSuppress(
                appForeground = false,
                currentSessionId = "chat-session-1",
                targetSessionId = "chat-session-1"
            )
        )
        // 会话未知（例如定时任务）不做抑制：宁可多叫，不可漏叫。
        assertFalse(
            AgentAttentionPolicy.shouldSuppress(
                appForeground = true,
                currentSessionId = "chat-session-1",
                targetSessionId = null
            )
        )
    }

    @Test
    fun `suppressed while waiting posts nothing and clears a stale card`() {
        assertEquals(
            AgentAttentionAction.None,
            AgentAttentionPlanner.plan(
                shown = null,
                state = AgentRunState.WAITING_USER,
                target = target(),
                appForeground = true,
                currentSessionId = "chat-session-1"
            )
        )
        assertEquals(
            AgentAttentionAction.Clear,
            AgentAttentionPlanner.plan(
                shown = AgentAttentionShown.of(target()),
                state = AgentRunState.WAITING_APPROVAL,
                target = target(),
                appForeground = true,
                currentSessionId = "chat-session-1"
            )
        )
    }

    // ---------------------------------------------------------------- 陈旧点按

    @Test
    fun `an exact match can forward an action while anything else only opens the conversation`() {
        val active = target(epoch = 7L)
        assertEquals(
            AgentAttentionTapDecision.Forward(AgentAttentionRequest.STOP),
            AgentAttentionTapRouter.decide(target(epoch = 7L), active, AgentAttentionRequest.STOP)
        )
        assertEquals(
            AgentAttentionTapDecision.Forward(AgentAttentionRequest.APPROVE),
            AgentAttentionTapRouter.decide(target(epoch = 7L), active, AgentAttentionRequest.APPROVE)
        )

        // 同 run 但已经是新一次执行：旧通知的停/批必须被拒。
        val higherEpoch = AgentAttentionTapRouter.decide(
            target(epoch = 7L),
            target(epoch = 8L),
            AgentAttentionRequest.APPROVE
        )
        assertEquals(
            AgentAttentionTapDecision.OpenConversation(sessionId = "chat-session-1", stale = true),
            higherEpoch
        )

        // 完全不同的 run：同样只开会话。
        val otherRun = AgentAttentionTapRouter.decide(
            target(runId = "run-old", epoch = 3L),
            active,
            AgentAttentionRequest.STOP
        )
        assertEquals(
            AgentAttentionTapDecision.OpenConversation(sessionId = "chat-session-1", stale = true),
            otherRun
        )

        // 当前没有活动 run（任务已结束）：只开会话。
        val finished = AgentAttentionTapRouter.decide(
            target(runId = "run-old", epoch = 3L, sessionId = "chat-session-9"),
            null,
            AgentAttentionRequest.STOP
        )
        assertEquals(
            AgentAttentionTapDecision.OpenConversation(sessionId = "chat-session-9", stale = true),
            finished
        )
    }

    @Test
    fun `a plain open tap is never considered stale when the run still matches`() {
        assertEquals(
            AgentAttentionTapDecision.OpenConversation(sessionId = "chat-session-1", stale = false),
            AgentAttentionTapRouter.decide(
                target(),
                target(),
                AgentAttentionRequest.OPEN
            )
        )
    }

    // ---------------------------------------------------------------- 正文脱敏

    @Test
    fun `the notification body carries only generic copy plus a short run reference`() {
        val target = target(runId = "run-attention-abcdef", epoch = 12L)
        val copy = AgentAttentionContent.copy(AgentAttentionKind.APPROVAL, target)
        assertEquals("任务在等你的授权", copy.title)

        // 只允许出现短尾 + 次数；不得出现路径分隔符、工具名或模型内容特征。
        assertTrue(copy.text.contains("abcdef"))
        assertTrue(copy.text.contains("12"))
        assertFalse(copy.text.contains("run-attention-abcdef"))
        assertFalse(copy.text.contains("/"))
        assertFalse(copy.text.contains("\\"))
        assertFalse(copy.text.contains(":"))
        listOf("tools", "tool", "prompt", "token", "gguf", "model", "\n").forEach { banned ->
            assertFalse("body must not contain '$banned': ${copy.text}", copy.text.contains(banned))
        }
    }

    @Test
    fun `the copy stays bounded no matter how long the run id is`() {
        // Agent 契约把 id 限制在 128 字符内，取上限构造即可验证"只留短尾"。
        val longRunId = "r" + "x".repeat(119)
        val copy = AgentAttentionContent.copy(
            AgentAttentionKind.QUESTION,
            AgentAttentionTarget(longRunId, 2L, null)
        )
        assertEquals("任务在等你的答复", copy.title)
        assertTrue("body must stay short, was ${copy.text.length}", copy.text.length <= 64)
        assertFalse(copy.text.contains(longRunId))
    }

    // ---------------------------------------------------------------- 拒绝畸形身份

    @Test
    fun `a malformed identity is rejected instead of producing a clickable card`() {
        assertTrue(runCatching { AgentAttentionTarget("", 1L, null) }.isFailure)
        assertTrue(runCatching { AgentAttentionTarget("run-x", 0L, null) }.isFailure)
        assertTrue(runCatching { AgentAttentionTarget("run-x", -1L, null) }.isFailure)
        assertTrue(runCatching { AgentAttentionTarget("run-x", 1L, " ") }.isFailure)
    }
}
