package com.muyuchat.mca

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Agent 模式遇到图片输入时，**必须告诉用户这一轮不是 Agent 执行**。
 *
 * ## 为什么
 *
 * `ChatWorkflowCoordinator` 的准入条件是：
 *
 * ```kotlin
 * if (state.agentModeEnabled && preparedInput.imageAttachments.isEmpty()) { ... 走 Agent ... }
 * ```
 *
 * 带图片的一轮会**留在普通模型路径**（这是刻意的：图片不在 Agent 契约里，不该被静默丢弃）。
 * 但对用户来说，他明明开着 Agent 模式，却收到一句普通回答——**没有任何提示说明为什么**。
 *
 * 同一条函数里其他拒绝路径都给了反馈（例如"请先确认、取消或等待上一张角色请求的图片完成"），
 * 唯独这条降级是静默的。这条测试钉住"降级必须有提示"。
 */
class AgentModeImageDowngradeNoticeTest {

    private fun coordinator(): String = File(
        projectRoot(),
        "app/src/main/java/com/muyuchat/mca/ChatWorkflowCoordinator.kt"
    ).readText(Charsets.UTF_8)

    @Test
    fun `an image turn while agent mode is on explains that it stays a plain reply`() {
        val source = coordinator()
        assertTrue(
            "the downgrade must be announced",
            source.contains("preparedInput.imageAttachments.isNotEmpty()")
        )
        assertTrue(
            "the notice must say the turn is handled as a normal reply",
            source.contains("Agent 模式不支持图片输入")
        )
        assertTrue(
            "the notice must tell the user how to hand the turn to the agent",
            source.contains("去掉图片后重发")
        )
    }

    @Test
    fun `the agent path itself still requires an attachment-free turn`() {
        // 防回归：不能为了消除提示而放宽准入条件（那会让图片被静默丢弃）。
        val source = coordinator()
        assertTrue(
            "the agent admission condition must keep requiring no attachments",
            source.contains("if (state.agentModeEnabled && preparedInput.imageAttachments.isEmpty()) {")
        )
    }

    private fun projectRoot(): File {
        var directory: File? = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        while (directory != null) {
            if (File(directory, "settings.gradle.kts").isFile) return directory
            directory = directory.parentFile
        }
        error("project root not found from ${System.getProperty("user.dir")}")
    }
}
