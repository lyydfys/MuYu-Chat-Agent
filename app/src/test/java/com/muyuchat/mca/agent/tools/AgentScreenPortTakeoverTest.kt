package com.muyuchat.mca.agent.tools

import com.muyuchat.core.dsh.a11y.policy.A11yCommand
import com.muyuchat.core.dsh.a11y.policy.A11yOutcome
import com.muyuchat.core.dsh.a11y.policy.A11yRejection
import com.muyuchat.core.dsh.a11y.policy.A11yTreeSnapshot
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 用户正在操作屏幕时，Agent 的**改屏动作**被拒绝（只读动作不受影响）。
 *
 * ## 为什么选择"拒绝"而不是"暂停 run"
 *
 * 暂停会让用户看到"Agent 莫名其妙停了"——那是新的抱怨来源。拒绝一次动作只是把
 * "现在不能动手"告诉模型，模型可以等待、改用只读动作或提问。**决定权留在上层**，
 * 而不是让一层启发式直接改变 run 状态。
 */
class AgentScreenPortTakeoverTest {

    private class CountingEngine : AgentScreenEngine {
        var commands = mutableListOf<A11yCommand>()
        override suspend fun execute(command: A11yCommand): A11yOutcome {
            commands += command
            return when (command) {
                A11yCommand.Dump -> A11yOutcome.Dump(
                    A11yTreeSnapshot(
                        generation = 1L, packageName = "com.example", windowId = 1,
                        nodes = emptyList(), truncated = false,
                        textTruncated = false, redactedCount = 0
                    )
                )
                else -> A11yOutcome.Rejected(A11yRejection.invalid("not scripted"))
            }
        }
    }

    private fun port(takeover: Boolean) = AndroidAgentScreenPort(
        engineProvider = { CountingEngine() },
        snapshotParser = { "WLAN (tap)" },
        encodeImage = { "data:image/jpeg;base64,AA==" },
        readScreenshot = { byteArrayOf(1, 2, 3) },
        userTakeoverActive = { takeover }
    )

    @Test
    fun `read is never blocked by the user operating the screen`() {
        // 看屏幕不会和用户抢操作；而且读屏正是模型判断"现在能不能动手"的依据。
        val outcome = runBlocking { port(takeover = true).act(AgentScreenAction.ReadScreen) }
        assertTrue(outcome is AgentScreenOutcome.Observed)
    }

    @Test
    fun `a screen-changing action is refused while the user operates`() {
        val outcome = runBlocking { port(takeover = true).act(AgentScreenAction.GlobalBack) }
        assertTrue("a tap-like action must be refused", outcome is AgentScreenOutcome.Failed)
        val reason = (outcome as AgentScreenOutcome.Failed).reason
        assertTrue(
            "the model must be told why, in stable English",
            reason.contains("using the phone") && reason.contains("Wait for them")
        )
    }

    @Test
    fun `without takeover the same action proceeds`() {
        // 对照组：没有用户操作时，行为与修复前完全一致（这里引擎拒绝，所以是 Failed，
        // 但拒绝原因是引擎的，不是接管拦截的）。
        val outcome = runBlocking { port(takeover = false).act(AgentScreenAction.GlobalBack) }
        val reason = (outcome as AgentScreenOutcome.Failed).reason
        assertFalse(
            "the takeover refusal must not fire when nobody is operating",
            reason.contains("using the phone")
        )
    }

    @Test
    fun `explicit launchApp proceeds even while takeover heuristic is active`() {
        val outcome = runBlocking { port(takeover = true).act(AgentScreenAction.LaunchApp("settings")) }
        val reason = (outcome as AgentScreenOutcome.Failed).reason
        assertFalse(
            "user-requested LaunchApp must not be blocked by typing content-change takeover heuristic",
            reason.contains("using the phone")
        )
    }

    @Test
    fun `the refusal is English so the model gets a stable payload`() {
        // 与 AgentScreenPortPayloadLanguageTest 同一口径：喂给模型的文本不本地化。
        val outcome = runBlocking { port(takeover = true).act(AgentScreenAction.GlobalHome) }
        val reason = (outcome as AgentScreenOutcome.Failed).reason
        assertFalse(
            "model-facing text must not contain CJK",
            reason.any { it in '\u4e00'..'\u9fff' }
        )
        assertEquals(true, reason.isNotBlank())
    }
}
