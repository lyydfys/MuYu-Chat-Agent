package com.muyuchat.feature.chat

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 轨迹气泡的左列也要说人话（第五处 token 化）。
 *
 * 运行卡早就用 `step.title` 说"读取文件"，而轨迹气泡一直显示 wire type（`tool.result`）——
 * 同一份数据两个面孔，展开看历史反而更难懂。这条契约钉住三件事：气泡用译者函数、
 * 拿不到键时回退 type（不编动作）、loader 通过 `causationId` 对上工具键。
 */
class AgentTraceStepTitleContractTest {

    @Test
    fun `the trace bubble renders a human title instead of the wire type`() {
        val bubble = source(BUBBLE)
        assertTrue(
            "the trace row must translate the step title",
            bubble.contains("agentStepTitleText(step.title, step.type)")
        )
        assertFalse(
            "the row must not render the raw wire type on its own",
            bubble.contains("text = step.type,")
        )
    }

    @Test
    fun `the trace loader resolves the tool key through the event causation`() {
        val loader = source(LOADER)
        assertTrue(
            "loader must look the tool key up by causation id",
            loader.contains("event.causationId")
        )
        assertTrue(
            "loader must fall back to an empty title when the key is unknown",
            loader.contains(".orEmpty()")
        )
    }

    @Test
    fun `the queries expose invocation-keyed tool keys`() {
        val queries = source(QUERIES)
        assertTrue(
            "queries must offer invocation-keyed keys for the trace surface",
            queries.contains("suspend fun invocationToolKeysByInvocation(runId: String)")
        )
        assertTrue(
            "the trace map is keyed by invocationId, not stepId",
            queries.contains(".associate { it.invocationId to it.toolKey }")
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
        const val BUBBLE = "feature/chat/src/main/java/com/muyuchat/feature/chat/AgentTraceBubble.kt"
        const val LOADER = "app/src/main/java/com/muyuchat/mca/agent/projection/RoomAgentTraceLoader.kt"
        const val QUERIES = "app/src/main/java/com/muyuchat/mca/agent/data/RoomAgentWorkspaceQueries.kt"
    }
}

/**
 * 任务结束后仍能看到"这轮花了多少"（第六处体验对齐）。
 *
 * 运行卡只在 run 活着时存在；一结算就消失，成本信息随之消失。Mika/IRIDIS 会在任务结束后
 * 留下一行汇总，用户也恰恰是**事后**才关心成本。这条契约钉住：轨迹类型搬三个数字、
 * loader 从 spentBudget 填充、气泡渲染该行、两处共用同一批文案与格式函数。
 */
class AgentTraceCostContractTest {

    @Test
    fun `the trace type carries the three post-run cost numbers`() {
        val surface = source(SURFACE)
        listOf(
            "val elapsedMillis: Long? = null",
            "val generatedTokens: Int? = null",
            "val modelRoundTrips: Int? = null",
            "val costEstimated: Boolean = false"
        ).forEach { field ->
            assertTrue("trace must carry '$field'", surface.contains(field))
        }
    }

    @Test
    fun `the trace loader fills cost from the run snapshot`() {
        val loader = source(LOADER)
        assertTrue("loader must read spentBudget", loader.contains("spentBudget"))
        assertTrue("elapsed prefers measured active time", loader.contains("runActiveTimeMillis"))
        // 0 不能被当作"测量到 0"，否则界面上会出现"0 个 token"这种伪精确。
        assertTrue("zero values must degrade to unknown", loader.contains("takeIf { it > 0 }"))
    }

    @Test
    fun `the bubble renders the cost line above the timeline`() {
        val bubble = source(BUBBLE)
        assertTrue("bubble must render the completed cost line", bubble.contains("completedCostLine(loaded)"))
        assertTrue(
            "an unknown cost must render nothing, not zeros",
            bubble.contains("if (costLine.isNotBlank())")
        )
    }

    @Test
    fun `both surfaces share one copy vocabulary`() {
        val text = source(TEXT)
        // 复用运行卡的既有键，而不是另造一套：同一次运行在两处必须读同一种口径。
        assertTrue(text.contains("R.string.agent_live_run_card_cost_tokens"))
        assertTrue(text.contains("R.string.agent_live_run_card_cost_elapsed"))
        assertTrue(text.contains("R.string.agent_live_run_card_cost_model_round_trips"))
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
        const val SURFACE =
            "core/chat-agent-surface/src/main/java/com/muyuchat/core/chat/agent/surface/ChatAgentTraceUi.kt"
        const val LOADER = "app/src/main/java/com/muyuchat/mca/agent/projection/RoomAgentTraceLoader.kt"
        const val BUBBLE = "feature/chat/src/main/java/com/muyuchat/feature/chat/AgentTraceBubble.kt"
        const val TEXT = "feature/chat/src/main/java/com/muyuchat/feature/chat/AgentRunStatusText.kt"
    }
}
