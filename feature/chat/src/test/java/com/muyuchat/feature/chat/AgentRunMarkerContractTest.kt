package com.muyuchat.feature.chat

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `agent-run:` 这个去重标记的**写入端与渲染端必须一致**。
 *
 * ## 这个标记是什么
 *
 * 持久层复用了 `reasoningContent` 列来存放 `agent-run:<runId>`（一次仅为内部标记而做的
 * schema 迁移不划算）。它有两个用途：
 *
 * 1. **去重**：同一 run 报告两次只产生一个气泡；
 * 2. **渲染时必须跳过**：它不是推理内容。
 *
 * ## 为什么要有这条测试
 *
 * 两侧各写一份字符串常量，一改一漏就会出现两种故障：
 *
 * - 渲染端前缀写错 → 用户会看到 `agent-run:run-xxxx` 被当成"模型的思考过程"显示出来；
 * - 写入端前缀写错 → 去重失效，同一 run 写出**两个气泡**。
 *
 * 这两种都不会崩、不会报错，只在界面上悄悄出错。
 */
class AgentRunMarkerContractTest {

    @Test
    fun `the writer and the renderer agree on the marker prefix`() {
        val writer = source(
            "app/src/main/java/com/muyuchat/mca/agent/projection/RoomAgentTurnSummarySink.kt"
        )
        val renderer = source(
            "feature/chat/src/main/java/com/muyuchat/feature/chat/ChatBubbleMessageBlocks.kt"
        )
        assertTrue(
            "the writer must define agent-run: as its marker prefix",
            writer.contains("RUN_MARKER_PREFIX = \"agent-run:\"")
        )
        assertTrue(
            "the renderer must name the same prefix",
            renderer.contains("AGENT_RUN_MARKER: String = \"agent-run:\"")
        )
        assertTrue(
            "the renderer must skip the marker instead of showing it as reasoning",
            renderer.contains("!it.startsWith(AGENT_RUN_MARKER)")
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
}
