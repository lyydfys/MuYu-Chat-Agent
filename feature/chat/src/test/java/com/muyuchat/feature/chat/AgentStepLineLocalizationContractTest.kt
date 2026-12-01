package com.muyuchat.feature.chat

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 运行卡步骤副行的边界（第四处"数据层不产文案"）。
 *
 * 除了 token 化本身，本轮还修复了一个真实回归：旧实现用 `title == summary` 判断要不要拼
 * `"标题 · summary"`；当数据层不再产出副行文案时 summary 恒空，折叠态就会出现 `"标题 · "`
 * 这种悬空分隔符。所以这里既钉 token 化，也钉"永不产生空行/悬空分隔符"。
 */
class AgentStepLineLocalizationContractTest {

    @Test
    fun `the live run loader carries step status instead of a rendered line`() {
        val loader = source(LOADER)
        // 数据层不得再拼"第 N 步…"；它只搬 status token。
        listOf("第 ", "步已完成", "步进行中", "步失败", "步已取消").forEach { fragment ->
            assertFalse("loader must not build step lines ('$fragment')", loader.contains("\"$fragment\""))
        }
        assertTrue("loader must forward the step status token", loader.contains("stepStatus = step.status.name"))
    }

    @Test
    fun `the headline never leaves a dangling separator`() {
        val card = source(CARD)
        // 标题为空时只显示副行；否则拼成"标题 · 副行"。旧实现用 title == summary 判断，
        // summary 恒空后会产出"标题 · "这种悬空分隔符——这条断言就是防它回来。
        assertTrue(
            "headline must fall back to the body when no title exists",
            card.contains("if (head.isBlank()) body else")
        )
        assertTrue(
            "an empty body must fall back to the wire type, never to an empty row",
            card.contains("agentStepLineText(step).ifBlank { step.type }")
        )
    }

    @Test
    fun `every step status token has a line`() {
        val card = source(TEXT)
        listOf("SUCCEEDED", "RUNNING", "FAILED", "CANCELLED").forEach { token ->
            assertTrue("step status $token needs a copy line", card.contains("\"$token\""))
        }
        // 未知状态仍要说"第 N 步"，而不是留空
        assertTrue("unknown status must still name the step", card.contains("agent_step_line_plain"))
    }

    @Test
    fun `both locales declare the same step line keys`() {
        val zh = stringKeys(source(RES_ZH))
        assertEquals(stringKeys(source(RES_EN)), zh)
        // 原意是"每个步骤状态都必须有译文"，而不是"文件里只能有 5 条"。
        // 2026-11-13 新增了两条**事件类型专属**的正文（run.terminal / protocol.error），
        // 用来取代原始 event.summary（真机见过 ```jsonjson" 这类残片）。
        // 所以改成"必须覆盖五种状态 + 中英成对"，同时钉住新增的两条也在。
        val stateKeys = setOf(
            "agent_step_line_succeeded",
            "agent_step_line_running",
            "agent_step_line_failed",
            "agent_step_line_cancelled",
            "agent_step_line_plain"
        )
        assertTrue(
            "every step-line state must stay translated, missing=${stateKeys - zh}",
            zh.containsAll(stateKeys)
        )
        assertTrue(
            "the event-typed lines must stay translated",
            zh.containsAll(setOf("agent_step_line_run_terminal", "agent_step_line_protocol_error"))
        )
    }

    private fun stringKeys(xml: String): Set<String> =
        Regex("""<string name="([a-z_]+)">""").findAll(xml).map { it.groupValues[1] }.toSet()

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
        const val LOADER = "app/src/main/java/com/muyuchat/mca/agent/projection/RoomAgentLiveRunLoader.kt"
                /** 排版与折叠态在卡片里。 */
        const val CARD = "feature/chat/src/main/java/com/muyuchat/feature/chat/AgentLiveRunCard.kt"
        /** 步骤副行的译文 R16 起在独立文件。 */
        const val TEXT = "feature/chat/src/main/java/com/muyuchat/feature/chat/AgentRunStatusText.kt"
        const val RES_ZH = "feature/chat/src/main/res/values/strings_agent_step_line.xml"
        const val RES_EN = "feature/chat/src/main/res/values-en/strings_agent_step_line.xml"
    }
}