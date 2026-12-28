package com.muyuchat.feature.chat

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.muyuchat.core.chat.agent.surface.ChatAgentApprovalUi
import com.muyuchat.core.chat.agent.surface.ChatAgentInteractionUi
import com.muyuchat.core.chat.agent.surface.ChatAgentLiveRunUi
import com.muyuchat.core.chat.agent.surface.ChatAgentStepUi
import com.muyuchat.core.designsystem.McaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 运行卡的交互测试：**真的渲染、真的点击、真的断言回调**。
 *
 * ## 为什么需要它（而不是继续用 `adb input tap`）
 *
 * 2026-11-14 连续几轮的真机验证里，合成点击的命中率很不稳定：
 * 运行卡的「详情」点得动、「停止」怎么都点不动、审批的「允许一次」有时能点有时不能，
 * 系统权限对话框的「确定」也点不动。同一台设备、同一屏、同一时刻，结果不一致 ——
 * 这让人无法判断"到底是产品有问题，还是验证工具的问题"。
 *
 * Compose 的 `createComposeRule` 用测试时钟驱动输入分发，不受真实触摸时序影响，
 * 于是：**能点 = 组件的可点性正确；不能点 = 组件真的有问题**，不再有第三解释。
 *
 * 这两条测试覆盖了运行卡上两类控件：
 * - 「详情」：表头的纯文本动作（曾被怀疑因每秒重组而点不动）；
 * - 「允许一次」：审批卡里的动作，是真机上最容易卡住用户的那一步。
 */
@RunWith(AndroidJUnit4::class)
class AgentLiveRunCardTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun string(id: Int): String =
        InstrumentationRegistry.getInstrumentation().targetContext.getString(id)

    private fun run(
        awaitingApproval: Boolean = true
    ) = ChatAgentLiveRunUi(
        runId = "run-test",
        statusToken = if (awaitingApproval) "WAITING_APPROVAL" else "RUNNING",
        awaitingUser = awaitingApproval,
        stepCount = 2,
        recentSteps = listOf(
            ChatAgentStepUi(
                sequence = 1,
                type = "tool.result",
                summary = "读取文件",
                atMillis = 1_700_000_000_000L
            )
        ),
        running = !awaitingApproval
    )

    @Test
    fun theDetailsToggleExpandsTheCard() {
        composeRule.setContent {
            McaTheme {
                AgentLiveRunCard(run = run())
            }
        }

        val showDetails = string(R.string.agent_live_run_card_show_details)
        val hideDetails = string(R.string.agent_live_run_card_hide_details)

        composeRule.onNodeWithText(showDetails).assertIsDisplayed()
        composeRule.onNodeWithText(showDetails).performClick()
        composeRule.onNodeWithText(hideDetails).assertIsDisplayed()
    }

    @Test
    fun allowingOnceForwardsTheRunRevisionAndTheApprovalId() {
        var decided: Triple<String, Long, String>? = null
        var allowed: Boolean? = null

        composeRule.setContent {
            McaTheme {
                AgentLiveRunCard(
                    run = run(),
                    interaction = ChatAgentInteractionUi(
                        runId = "run-test",
                        expectedRunRevision = 7L,
                        approval = ChatAgentApprovalUi(
                            approvalId = "approval-test",
                            actionLabel = "读取或操作屏幕",
                            toolLabel = "device.screen",
                            targets = listOf(),
                            actionable = true,
                            overwrites = false
                        )
                    ),
                    onResolveApproval = { runId, revision, approvalId, allow ->
                        decided = Triple(runId, revision, approvalId)
                        allowed = allow
                    }
                )
            }
        }

        val allowOnce = string(R.string.agent_trace_bubble_approval_allow_once)
        composeRule.onNodeWithText(allowOnce).assertIsDisplayed()
        composeRule.onNodeWithText(allowOnce).performClick()

        // 乐观并发命令靠这三样落地：run 身份、用户看到的 revision、以及要批的那条审批。
        // revision 若与界面显示的不一致，owner 会直接拒绝 —— 所以它必须原样透传。
        assertNotNull("点击必须真正触发回调", decided)
        assertEquals("run-test", decided?.first)
        assertEquals(7L, decided?.second)
        assertEquals("approval-test", decided?.third)
        assertTrue("「允许一次」必须传 allow=true", allowed == true)
    }

    @Test
    fun queuedInterjectionEditAndWithdrawForwardExactIdentityAndHideWhenClaimed() {
        var edited: List<Any>? = null
        var retracted: Triple<String, Long, String>? = null
        val entries = listOf(
            com.muyuchat.core.chat.agent.surface.ChatAgentQueuedInterjectionUi(
                interjectionId = "ij-q1",
                text = "old instruction",
                version = 1L,
                statusToken = "QUEUED"
            ),
            com.muyuchat.core.chat.agent.surface.ChatAgentQueuedInterjectionUi(
                interjectionId = "ij-c2",
                text = "in-flight instruction",
                version = 1L,
                statusToken = "CLAIMED"
            )
        )
        composeRule.setContent {
            McaTheme {
                AgentLiveRunCard(
                    run = run(awaitingApproval = false).copy(
                        expectedRunRevision = 9L,
                        queuedInterjections = entries
                    ),
                    onEditQueuedInterjection = { runId, rev, ijId, text, done ->
                        edited = listOf(runId, rev, ijId, text)
                        done(null)
                    },
                    onRetractQueuedInterjection = { runId, rev, ijId, done ->
                        retracted = Triple(runId, rev, ijId)
                        done(null)
                    }
                )
            }
        }
        composeRule.onNodeWithText("old instruction").assertIsDisplayed()
        composeRule.onNodeWithText("in-flight instruction").assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.agent_live_run_card_steering_claimed)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.agent_live_run_card_queued_edit)).performClick()
        composeRule.onNodeWithText(string(R.string.agent_live_run_card_queued_save)).performClick()
        assertEquals(listOf("run-test", 9L, "ij-q1", "old instruction"), edited)
        composeRule.onNodeWithText(string(R.string.agent_live_run_card_queued_retract)).performClick()
        assertEquals(Triple("run-test", 9L, "ij-q1"), retracted)
    }
}
