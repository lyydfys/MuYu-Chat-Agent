package com.muyuchat.feature.agent.workspace

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 全界面扫描：哪些地方可能把内部标识直接渲染给用户。
 *
 * ## 为什么需要一次系统扫描
 *
 * 连续几轮（R106 / R112 / R113）都是"逐个碰运气"发现的同类缺陷。这次把扫描结果固定下来，
 * 让"还剩哪些可疑点"变成一个可复核的清单，而不是靠记忆。
 *
 * ## 扫描口径
 *
 * 只查**直接作为文本输出**的位置（`text = ….type / .code / .token / .key`）。
 * 不查投影层，因为那里产出的是数据；泄漏发生在渲染。
 */
class AgentWireLeakSweepTest {

    @Test
    fun `the status chip renders a translated label, not the raw fallback`() {
        // 这个组件目前没有调用方（死代码），但仍按同一口径处理：
        // 谁将来用它，语言应当已经是对的。
        val components = source(COMPONENTS)
        assertTrue(
            "the status chip must go through the token path",
            components.contains("agentWorkspaceStatusLabel(status, statusLabel(status))")
        )
    }

    @Test
    fun `a host-provided status label is left to the host`() {
        // MCP 行的 statusLabel 来自端口（宿主提供的文案），页面不该替它猜：
        // 强行翻译会覆盖宿主已经本地化过的文本。
        val mcp = source(MCP_SCREEN)
        assertTrue(
            "the MCP row must keep rendering the host-provided label",
            mcp.contains("text = server.statusLabel,")
        )
    }

    @Test
    fun `the memory error banner keeps the code visible on purpose`() {
        // 错误码留在横幅下方是**刻意的诊断信息**：用户报告问题时能直接说出码。
        // 这条断言存在的意义是：防止后来的人把它当成"泄漏"删掉。
        val screen = source(MEMORY_SCREEN)
        assertTrue(
            "the error code is intentional diagnostics and must stay visible",
            screen.contains("text = error.code,")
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
        const val COMPONENTS =
            "feature/agent-workspace/src/main/java/com/muyuchat/feature/agent/workspace/ui/" +
                "AgentWorkspaceComponents.kt"
        const val MCP_SCREEN =
            "feature/agent-workspace/src/main/java/com/muyuchat/feature/agent/workspace/ui/" +
                "AgentMcpScreen.kt"
        const val MEMORY_SCREEN =
            "feature/agent-workspace/src/main/java/com/muyuchat/feature/agent/workspace/memory/" +
                "MemoryManagementScreen.kt"
    }
}
