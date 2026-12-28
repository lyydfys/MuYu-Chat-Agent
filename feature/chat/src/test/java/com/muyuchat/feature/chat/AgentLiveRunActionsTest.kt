package com.muyuchat.feature.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「接管」按钮的可见性规则。
 *
 * 背景：Agent 有一类动作永远不该自己做（输密码、收验证码、扫码付款）。以前聊天里只有「停止」，
 * 用户被要求"你自己去操作"时只能杀掉整轮、丢掉已完成的步骤。现在给了暂停/继续一对入口 ——
 * 这组用例把"什么时候该给哪个"钉住，避免以后为了某个状态把两个按钮同时放出来。
 */
class AgentLiveRunActionsTest {
    @Test
    fun pendingTransitionsDoNotOfferAnotherPauseOrPrematureResume() {
        for (token in listOf("PAUSING", "STOPPING")) {
            val actions = agentLiveRunActions(token, running = true)
            assertFalse(actions.showPause)
            assertFalse(actions.showContinue)
        }
    }


    @Test
    fun `a running run offers pause and not continue`() {
        val actions = agentLiveRunActions(statusToken = "RUNNING", running = true)

        assertTrue("运行中才该给「暂停」", actions.showPause)
        assertFalse("还没暂停，不该给「继续」", actions.showContinue)
    }

    @Test
    fun `a paused run offers continue and not pause`() {
        val actions = agentLiveRunActions(statusToken = AGENT_RUN_STATUS_PAUSED, running = false)

        assertTrue("已暂停，该给「继续」", actions.showContinue)
        assertFalse("已经在暂停态，再点暂停没有意义", actions.showPause)
    }

    @Test
    fun `a stopping run offers neither`() {
        val actions = agentLiveRunActions(statusToken = "STOPPING", running = false)

        // 停止中的 run 再暂停/继续只会被 owner 拒绝，不如不给按钮 ——
        // 点了没反应比没有按钮更糟。
        assertFalse(actions.showPause)
        assertFalse(actions.showContinue)
    }

    @Test
    fun `the two controls are always mutually exclusive`() {
        val tokens = listOf(
            "QUEUED", "RUNNING", "WAITING_APPROVAL", "WAITING_USER", "PAUSING",
            AGENT_RUN_STATUS_PAUSED, "STOPPING", "SUCCEEDED", "FAILED"
        )
        for (token in tokens) {
            for (running in listOf(true, false)) {
                val actions = agentLiveRunActions(token, running)
                assertFalse(
                    "同一时刻只该有一个控制权入口：token=$token running=$running actions=$actions",
                    actions.showPause && actions.showContinue
                )
            }
        }
    }

    @Test
    fun `a paused run never shows the pause dot`() {
        // running=false 是"暂停"的一半条件：脉冲点也跟着停，否则暂停看起来还在干活。
        assertFalse(agentLiveRunActions(AGENT_RUN_STATUS_PAUSED, running = false).showPause)
        assertFalse(agentLiveRunActions(AGENT_RUN_STATUS_PAUSED, running = true).showPause)
    }

    @Test
    fun `recoverable failed or paused runs surface recover action and mismatch flag`() {
        assertTrue(isRecoverableReason("reason:RESOURCE_BUSY"))
        assertTrue(isRecoverableReason("reason:INTERRUPTED"))
        assertTrue(isRecoverableReason("reason:FOREGROUND_SERVICE_UNAVAILABLE"))
        assertFalse(isRecoverableReason("reason:BUDGET_LIMIT"))
        assertFalse(isRecoverableReason(""))

        val recoverable = agentLiveRunActions(
            statusToken = "FAILED",
            running = false,
            reasonLabel = "reason:INTERRUPTED",
            hasSurfaceMismatch = true
        )
        assertTrue(recoverable.showRecover)
        assertTrue(recoverable.showSurfaceMismatchActions)
        assertFalse(recoverable.showStop)

        val unrecoverable = agentLiveRunActions(
            statusToken = "FAILED",
            running = false,
            reasonLabel = "reason:BUDGET_LIMIT",
            hasSurfaceMismatch = false
        )
        assertFalse(unrecoverable.showRecover)
        assertFalse(unrecoverable.showSurfaceMismatchActions)
    }

    @Test
    fun `action debounce gate blocks duplicate taps while in flight or within cooldown`() {
        val gate = AgentRunActionDebounceGate(debounceMillis = 600L)
        assertTrue(gate.tryAcquire(AgentPendingRunAction.PAUSE, inFlight = false, nowMillis = 1_000L))
        assertFalse(gate.tryAcquire(AgentPendingRunAction.PAUSE, inFlight = false, nowMillis = 1_200L))
        assertFalse(gate.tryAcquire(AgentPendingRunAction.PAUSE, inFlight = true, nowMillis = 2_000L))
        // Different control remains independent.
        assertTrue(gate.tryAcquire(AgentPendingRunAction.STOP, inFlight = false, nowMillis = 1_100L))
        assertTrue(gate.tryAcquire(AgentPendingRunAction.SWITCH_MAIN, inFlight = false, nowMillis = 1_150L))
        assertFalse(gate.tryAcquire(AgentPendingRunAction.SWITCH_MAIN, inFlight = false, nowMillis = 1_400L))
        assertTrue(gate.tryAcquire(AgentPendingRunAction.RETRY_VIRTUAL, inFlight = false, nowMillis = 1_150L))
        assertFalse(gate.tryAcquire(AgentPendingRunAction.RETRY_VIRTUAL, inFlight = false, nowMillis = 1_500L))
        // Allowed again after cooldown once not in flight.
        assertTrue(gate.tryAcquire(AgentPendingRunAction.PAUSE, inFlight = false, nowMillis = 1_700L))
        gate.reset(AgentPendingRunAction.PAUSE)
        assertTrue(gate.tryAcquire(AgentPendingRunAction.PAUSE, inFlight = false, nowMillis = 1_750L))
    }

    @Test
    fun `recover unapplied interjection button shows only for ineffective receipt with commandId and callback`() {
        val ineffective = ChatAgentSteeringReceipt(runId = "r1", status = "INEFFECTIVE", commandId = "cmd-9")
        val missingId = ChatAgentSteeringReceipt(runId = "r1", status = "INEFFECTIVE", commandId = "")
        val applied = ChatAgentSteeringReceipt(runId = "r1", status = "APPLIED", commandId = "cmd-9")
        assertTrue(shouldShowRecoverUnappliedInterjection(ineffective, hasCallback = true))
        assertFalse(shouldShowRecoverUnappliedInterjection(ineffective, hasCallback = false))
        assertFalse(shouldShowRecoverUnappliedInterjection(missingId, hasCallback = true))
        assertFalse(shouldShowRecoverUnappliedInterjection(applied, hasCallback = true))
        assertFalse(shouldShowRecoverUnappliedInterjection(null, hasCallback = true))
    }

    @Test
    fun `queued interjection edit and retract allowed only while QUEUED and validates input`() {
        assertTrue(canMutateQueuedInterjection("QUEUED"))
        assertFalse(canMutateQueuedInterjection("CLAIMED"))
        assertFalse(canMutateQueuedInterjection("INCLUDED"))
        assertFalse(canMutateQueuedInterjection("WITHDRAWN"))
        assertFalse(canMutateQueuedInterjection("REJECTED"))

        assertTrue(validateQueuedInterjectionEdit("   ") is QueuedInterjectionEditValidation.Blank)
        assertTrue(
            validateQueuedInterjectionEdit("x".repeat(MAX_QUEUED_INTERJECTION_CHARS + 1)) is
                QueuedInterjectionEditValidation.TooLong
        )
        val ok = validateQueuedInterjectionEdit("  stop and read battery  ")
        assertTrue(ok is QueuedInterjectionEditValidation.Valid)
        assertTrue((ok as QueuedInterjectionEditValidation.Valid).text == "stop and read battery")
    }
}
