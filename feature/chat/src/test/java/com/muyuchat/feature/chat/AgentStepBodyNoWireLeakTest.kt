package com.muyuchat.feature.chat

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 轨迹气泡的**两处**渲染都必须走同一套事件类型分流。
 *
 * ## 真机来源（2026-11-13）
 *
 * 展开轨迹后看到的原文：
 *
 * ```
 * 思考中 / attemptOrdinal=1 step=0        ← wire 值
 * 思考中 / terminal=SUCCEEDED             ← wire 值
 * 处理中 / PROTOCOL_INVALID_JSON           ← wire 值
 * ```
 *
 * R179 只改了 `agentStepLineText`（运行卡那条路径），而展开的轨迹走
 * `AgentTraceBubble` 里的 `text = step.summary`——**第二个渲染点没改，于是 wire 值照样显示**。
 * "改了一处漏另一处"是这个文件历史反复出现的问题，所以要钉住两处都调用共享函数。
 */
class AgentStepBodyNoWireLeakTest {

    private fun bubble(): String = File(
        projectRoot(),
        "feature/chat/src/main/java/com/muyuchat/feature/chat/AgentTraceBubble.kt"
    ).readText(Charsets.UTF_8)

    private fun statusText(): String = File(
        projectRoot(),
        "feature/chat/src/main/java/com/muyuchat/feature/chat/AgentRunStatusText.kt"
    ).readText(Charsets.UTF_8)

    @Test
    fun `the expanded timeline renders through the shared body function`() {
        val source = bubble()
        assertTrue(
            "the timeline row must use the shared body text",
            source.contains("text = agentStepBodyText(step)")
        )
        assertFalse(
            "the timeline must not render the raw summary directly",
            source.contains("text = step.summary,")
        )
    }

    @Test
    fun `model attempt events and protocol events get typed copy`() {
        val source = statusText()
        assertTrue(
            "model.attempt_started must not show attemptOrdinal",
            source.contains("step.type == \"model.attempt_started\" -> stringResource(R.string.agent_step_line_model_started)")
        )
        assertTrue(
            "model.attempt_settled must not show terminal=",
            source.contains("step.type == \"model.attempt_settled\" -> stringResource(R.string.agent_step_line_model_settled)")
        )
        assertTrue(
            "any protocol.* event must be rewritten",
            source.contains("step.type.startsWith(\"protocol.\") -> stringResource(R.string.agent_step_line_protocol_error)")
        )
    }

    @Test
    fun `the new keys exist in both locales`() {
        for (name in listOf("agent_step_line_model_started", "agent_step_line_model_settled")) {
            for (res in listOf("values", "values-en")) {
                val text = File(
                    projectRoot(),
                    "feature/chat/src/main/res/$res/strings_agent_step_line.xml"
                ).readText(Charsets.UTF_8)
                assertTrue("$name must exist in $res", text.contains("name=\"$name\""))
            }
        }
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
