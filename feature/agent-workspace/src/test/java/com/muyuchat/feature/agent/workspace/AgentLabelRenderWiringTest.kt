package com.muyuchat.feature.agent.workspace

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 渲染层必须**真的**用 token 翻译，而不是直接贴中文 label。
 *
 * ## 为什么这条值得单独钉
 *
 * 2026-11-13 的迁移是渐进的：纯 Kotlin 层既产出 `token`（给翻译用），又保留中文 `label`
 * （给未迁移的调用方兜底）。这种"双轨"有一个天然风险——**改了一半没人发现**：
 * token 产出、资源也建好了，但渲染处仍在读 `label`，于是英文界面照旧显示中文，
 * 而所有单元测试都是绿的。
 *
 * 这类缺陷不报错、不崩溃、没有回归测试会红。所以只能用源码契约把它钉住：
 * 这几个已知的、用户直接看见的位置，必须是翻译后的值。
 *
 * ## 这条测试不做什么
 *
 * 它不做通用扫描（那会把大量合法使用误报）。它只覆盖**已经迁移过**的具体位置；
 * 每迁移一处，就往下加一条断言。
 */
class AgentLabelRenderWiringTest {

    @Test
    fun `the task detail screen renders translated status`() {
        val screen = source(TASK_DETAIL_SCREEN)
        assertFalse(
            "TrajectoryHeader must not render the raw Chinese statusLabel",
            screen.contains("text = detail.statusLabel,")
        )
        assertTrue(
            "the detail status must go through agentWorkspaceStatusLabel",
            screen.contains("agentWorkspaceStatusLabel(detail.status, detail.statusLabel, detail.archived)")
        )
    }

    @Test
    fun `the timeline row renders translated tool state`() {
        val row = source(TIMELINE_ROW_ITEM)
        assertFalse(
            "the row must not put the raw Chinese tool-state label into meta",
            row.contains("row.toolState?.label\n")
        )
        assertTrue(
            "the tool state must go through agentToolStateLabel",
            row.contains("agentToolStateLabel(state, state.label)")
        )
    }

    @Test
    fun `the timeline row title goes through the token path`() {
        val row = source(TIMELINE_ROW_ITEM)
        assertTrue(
            "the row title must prefer the translated token",
            row.contains("agentTimelineRowTitle(row)")
        )
        assertFalse(
            "the row must not render the raw title directly",
            row.contains("text = row.title,")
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
        const val TASK_DETAIL_SCREEN =
            "feature/agent-workspace/src/main/java/com/muyuchat/feature/agent/workspace/ui/" +
                "AgentTaskDetailScreen.kt"
        const val TIMELINE_ROW_ITEM =
            "feature/agent-workspace/src/main/java/com/muyuchat/feature/agent/workspace/ui/" +
                "AgentTimelineRowItem.kt"
    }

    @Test
    fun `tool source labels are translated at every place that shows them`() {
        // 三处用户能看到来源：审批卡、审批单、时间线行。
        listOf(
            "feature/agent-workspace/src/main/java/com/muyuchat/feature/agent/workspace/ui/AgentApprovalCard.kt",
            "feature/agent-workspace/src/main/java/com/muyuchat/feature/agent/workspace/ui/AgentApprovalSheet.kt",
            "feature/agent-workspace/src/main/java/com/muyuchat/feature/agent/workspace/ui/AgentTimelineRowItem.kt"
        ).forEach { path ->
            val source = source(path)
            assertFalse(
                "${path.substringAfterLast('/')} must not pass the raw Chinese source label",
                source.contains("approval.source.label)") || source.contains("row.source?.label,")
            )
            assertTrue(
                "${path.substringAfterLast('/')} must translate the tool source",
                source.contains("agentToolSourceLabel(")
            )
        }
    }

    @Test
    fun `the run label is assembled from structured facts, not the Chinese string`() {
        val screen = source(TASK_DETAIL_SCREEN)
        assertTrue(
            "the detail screen must prefer AgentRunLabelFacts",
            screen.contains("agentRunLabelText(it, detail.runLabel)")
        )
        // 允许 facts 缺失时退回 runLabel，但不能**只**用 runLabel。
        assertTrue(
            "the raw runLabel must only remain as a fallback",
            screen.contains("?: detail.runLabel")
        )
    }

    @Test
    fun `every exported label function has a real renderer`() {
        // 2026-11-13 踩过：`agentRelativeTimeText` 建好了却没人调用——
        // 资源存在、测试全绿，界面照样显示中文。这类"建了没接"只能靠源码扫描发现。
        val uiDir = java.io.File(
            projectRoot(),
            "feature/agent-workspace/src/main/java/com/muyuchat/feature/agent/workspace"
        )
        val exported = listOf(
            "agentRelativeTimeText",
            "agentMemoryNoticeText",
            "agentAdminNoticeText",
            "agentAdminErrorText",
            "agentStatusDetailText",
            "agentToolSourceLabel",
            "agentToolStateLabel",
            "agentTimelineRowTitle",
            "agentWorkflowScheduleSummary",
            "agentToolPackageStatusLabel"
        )
        // 定义它们自己的文件不算"有调用方"。
        val selfFile = java.io.File(
            projectRoot(),
            "feature/agent-workspace/src/main/java/com/muyuchat/feature/agent/workspace/ui/" +
                "AgentWorkspaceLabelText.kt"
        ).readText(Charsets.UTF_8)

        val callers = uiDir.walk()
            .filter { it.isFile && it.extension == "kt" }
            .filter { it.name != "AgentWorkspaceLabelText.kt" }
            .map { it.readText(Charsets.UTF_8) }
            .toList()

        exported.forEach { fn ->
            // 允许在定义文件内部自用（如 agentRunLabelText 调用 agentDurationText）。
            val usedInternally = Regex("$fn\\(").findAll(selfFile).count() > 1
            val usedExternally = callers.any { it.contains("$fn(") }
            assertTrue(
                "$fn has a resource mapping but no renderer",
                usedInternally || usedExternally
            )
        }
    }
}
