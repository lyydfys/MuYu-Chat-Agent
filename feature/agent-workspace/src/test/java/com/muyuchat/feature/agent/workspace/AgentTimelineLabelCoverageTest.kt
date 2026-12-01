package com.muyuchat.feature.agent.workspace

import com.muyuchat.feature.agent.workspace.ui.agentTimelineLabelRes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 时间线标签 token ⇄ 资源 的完整性。
 *
 * ## 背景
 *
 * `AgentTimelineProjection` 是纯 Kotlin 投影层，没有 `Context`，所以标签过去只能硬编码中文，
 * 英文界面显示中文。2026-11-13 起投影层产出 token（`activity_model_started` 等），
 * 由 `agentTimelineLabelRes` 映射到 `values/values-en` 的资源。
 *
 * 这条测试钉的是**两侧不会漂移**：投影层新加一个事件类型、或资源里改了名字，
 * 都会让某个 token 失去映射，英文界面就退回显示中文标题。
 *
 * ## 为什么断言"未知 token 返回 0"
 *
 * `0` 是**回退信号**：调用方据此使用投影层仍带的中文 `title`。若这里兜底成一个"其他活动"，
 * 一个拼写错误的 token 会静默显示成错误但看着合理的文字，比显示原文更难查。
 */
class AgentTimelineLabelCoverageTest {

    /** 投影层会产出的全部 token（与 `AgentTimelineProjection` 的两个 token 函数一一对应）。 */
    private val activityTokens = listOf(
        "activity_model_started", "activity_model_settled", "activity_protocol_error",
        "activity_question_asked", "activity_question_answered", "activity_artifact_committed",
        "activity_budget_paused", "activity_run_interrupted", "activity_run_superseded",
        "activity_run_terminal", "activity_other"
    )

    private val toolTokens = listOf(
        "tool_proposed", "tool_approval_requested", "tool_approval_resolved",
        "tool_started", "tool_result", "tool_other"
    )

    private val detailTokens = listOf(
        "detail_model_started", "detail_model_settled", "detail_protocol_error",
        "detail_tool_proposed", "detail_tool_approval_requested",
        "detail_tool_approval_resolved", "detail_tool_started", "detail_tool_result",
        "detail_question_asked", "detail_question_answered", "detail_artifact_committed",
        "detail_budget_paused", "detail_run_interrupted", "detail_run_superseded",
        "detail_run_terminal"
    )

    @Test
    fun `every projected token resolves to a string resource`() {
        (activityTokens + toolTokens + detailTokens + listOf("kind_other")).forEach { token ->
            assertTrue(
                "token '$token' has no string resource; the UI would fall back to the Chinese title",
                agentTimelineLabelRes(token) != 0
            )
        }
    }

    @Test
    fun `an unknown token signals a fallback instead of inventing a label`() {
        assertEquals(0, agentTimelineLabelRes("activity_something_new"))
        assertEquals(0, agentTimelineLabelRes(null))
        assertEquals(0, agentTimelineLabelRes(""))
    }

    @Test
    fun `the projection emits tokens for every event type it recognises`() {
        // 投影层的两个 token 函数的全部分支都必须在上面列表中，否则新事件类型会退回中文。
        val source = source(
            "feature/agent-workspace/src/main/java/com/muyuchat/feature/agent/workspace/" +
                "AgentTimelineProjection.kt"
        )
        val emitted = Regex("\"((?:activity|tool)_[a-z_]+)\"").findAll(source)
            .map { it.groupValues[1] }
            .toSet()
        val declared = (activityTokens + toolTokens).toSet()
        assertEquals(
            "projection emits tokens that no resource maps: ${emitted - declared}",
            emptySet<String>(),
            emitted - declared
        )
    }

    private fun source(relativePath: String): String =
        java.io.File(projectRoot(), relativePath).readText(Charsets.UTF_8)

    private fun projectRoot(): java.io.File {
        var directory: java.io.File? =
            java.io.File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        while (directory != null) {
            if (java.io.File(directory, "settings.gradle.kts").isFile) return directory
            directory = directory.parentFile
        }
        error("project root not found from ${System.getProperty("user.dir")}")
    }
}
