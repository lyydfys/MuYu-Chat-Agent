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
}
