package com.muyuchat.feature.chat

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 内联问答/审批的接线契约。
 *
 * ## 为什么值得单独一条
 *
 * 这一整条链曾经**从未接通**：`ChatScreenActions` 定义了 `agentInteractionLoader` 与两个命令，
 * `ChatViewModel` 也转发了，但 `ChatScreen` 既不取用也不往下传，`ChatMessageListSection` 连参数
 * 都没有——于是气泡里的审批卡片**根本不显示**，即使显示按钮也没有回调，run 永远停在
 * `WAITING_USER` / `WAITING_APPROVAL`。
 *
 * 而审批是写文件、执行命令、联网之前的**唯一一次性确认**。这条链断掉不是"少个装饰"，
 * 是安全交互缺失。所以用静态契约把它钉住：任何一环被 "顺手" 删掉都会红。
 */
class AgentInlineInteractionWiringContractTest {

    @Test
    fun `the screen hands both commands and the loader down to the list`() {
        val screen = source(SCREEN)
        assertTrue(
            "ChatScreen must read the answer command",
            screen.contains("val onAnswerAgentQuestion = actions.conversation.onAnswerAgentQuestion")
        )
        assertTrue(
            "ChatScreen must read the approval command",
            screen.contains("val onResolveAgentApproval = actions.conversation.onResolveAgentApproval")
        )
        assertTrue(
            "ChatScreen must read the interaction loader",
            screen.contains("val agentInteractionLoader = actions.conversation.agentInteractionLoader")
        )
        assertTrue(
            "ChatScreen must pass the loader to the list",
            screen.contains("agentInteractionLoader = agentInteractionLoader")
        )
    }

    /**
     * `ChatViewModel.buildScreenActions()` 把动作包**逐字段重建**，漏一个就是静默退回空实现。
     *
     * 这条是真机上撞出来的（R369）：加了 `onPauseAgentRun` / `onContinueAgentRun`，卡片按钮也渲染了，
     * 点下去文案会变（本地状态），但命令永远到不了 owner —— 因为重建时没转发这两个字段。
     * 同一处代码上方早有注释警告过这个坑，注释拦不住，测试才拦得住。
     */
    @Test
    fun `the rebuilt action bundle forwards every agent run control`() {
        val viewModel = source(VIEW_MODEL)
        listOf("onStopAgentRun", "onPauseAgentRun", "onContinueAgentRun").forEach { name ->
            assertTrue(
                "ChatViewModel must forward $name, otherwise the card's button silently does nothing",
                viewModel.contains("$name = capabilities.conversation.$name")
            )
        }
    }

    @Test
    fun `the live card is wired to those controls`() {
        val overlay = source(OVERLAY)
        val compact = overlay.filterNot { it.isWhitespace() }
        listOf("Pause", "Continue", "Stop").forEach { action ->
            assertTrue(
                "the overlay must route $action only to the displayed run",
                compact.contains(
                    "on$action={resolveStrictDisplayedActionRunId(displayedRunId,run.runId)" +
                        "?.let(conversation.on${action}AgentRun)}"
                )
            )
        }
    }

    @Test
    fun `the list loads interaction per turn and passes it into the bubble`() {
        val list = source(LIST)
        assertTrue(
            "the list must accept the interaction loader",
            list.contains("agentInteractionLoader: ChatAgentInteractionLoader")
        )
        assertTrue(
            "interaction must actually be loaded for the rendered turn",
            list.contains("agentInteractionLoader.load(agentTrace.turnId)")
        )
        assertTrue(
            "the loaded value must reach the bubble",
            list.contains("interaction = interaction")
        )
        assertTrue(
            "the answer command must reach the bubble",
            list.contains("onAnswerQuestion = onAnswerAgentQuestion")
        )
        assertTrue(
            "the approval command must reach the bubble",
            list.contains("onResolveApproval = onResolveAgentApproval")
        )
    }

    @Test
    fun `the bubble still owns the only approval decision surface`() {
        val bubble = source(BUBBLE)
        // 承认按钮只由气泡承载（一次性 allow-once / deny），不得出现常驻授权入口。
        assertTrue("answer path exists", bubble.contains("onAnswerQuestion("))
        assertTrue("approval path exists", bubble.contains("onResolveApproval("))
        listOf("ALLOW_ALWAYS", "始终允许", "自动允许").forEach { forbidden ->
            assertFalse("no persistent approval may exist in the bubble", bubble.contains(forbidden))
        }
    }

    private fun source(relativePath: String): String =
        File(projectRoot(), relativePath).readText(Charsets.UTF_8)

    private fun projectRoot(): File {
        var directory: File? = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        while (directory != null) {
            if (File(directory, "settings.gradle.kts").isFile) return directory
            directory = directory.parentFile
        }
        error("project root not found from ${System.getProperty("user.dir")}")
    }

    private companion object {
        const val VIEW_MODEL = "feature/chat/src/main/java/com/muyuchat/feature/chat/ChatViewModel.kt"
        const val OVERLAY = "feature/chat/src/main/java/com/muyuchat/feature/chat/ChatAgentLiveRunOverlay.kt"
        const val SCREEN = "feature/chat/src/main/java/com/muyuchat/feature/chat/ChatScreen.kt"
        const val LIST = "feature/chat/src/main/java/com/muyuchat/feature/chat/ChatMessageListSection.kt"
        const val BUBBLE = "feature/chat/src/main/java/com/muyuchat/feature/chat/AgentTraceBubble.kt"
    }
}
