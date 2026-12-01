package com.muyuchat.mca.agent.projection

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 轨迹投影**不得把 wire 值泄漏到界面**。
 *
 * ## 背景：连续三轮发现的同类缺陷
 *
 * | 轮次 | 泄漏了什么 | 用户看到 |
 * | --- | --- | --- |
 * | R106 | 步骤标题没有种类兜底 | `model.attempt_started` |
 * | R112 | 去重标记被当成推理 | `agent-run:run-xxxx` |
 * | R113 | 摘要为空时塞入 `(event.type)` | `(model.attempt_settled)` |
 *
 * 三次都不会崩、不会报错，只在界面上出现一串内部标识。
 *
 * ## 这条测试钉什么
 *
 * 1. 摘要为空时**留空**，交给渲染层用已本地化的「第 N 步…」兜底；
 * 2. 任何形如 `(event.type)` 的兜底赋值都不得再出现。
 */
class AgentTraceNoWireLeakTest {

    @Test
    fun `an empty summary is left empty instead of filled with the wire type`() {
        val loader = source(TRACE_LOADER)
        assertTrue(
            "an empty summary must stay empty",
            loader.contains("summary = event.summary?.takeIf { it.isNotBlank() }.orEmpty(),")
        )
        assertFalse(
            "the wire type must never be substituted into the summary",
            loader.contains("?: \"(\${event.type})\"")
        )
    }

    @Test
    fun `the renderer has a localized fallback for a step without a summary`() {
        // 摘要留空后，步骤行的正文必须由资源文案兜底，否则会出现空行。
        val text = source(STATUS_TEXT)
        assertTrue(
            "a blank status must not force the summary to be non-empty",
            text.contains("step.stepStatus.isBlank() -> step.summary")
        )
        assertTrue(
            "the plain line resource must still be reachable",
            text.contains("agent_step_line_plain")
        )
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
        const val TRACE_LOADER =
            "app/src/main/java/com/muyuchat/mca/agent/projection/RoomAgentTraceLoader.kt"
        const val STATUS_TEXT =
            "feature/chat/src/main/java/com/muyuchat/feature/chat/AgentRunStatusText.kt"
    }
}
