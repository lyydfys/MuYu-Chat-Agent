package com.muyuchat.mca

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Static wiring contract for the Agent settings admin adapters.
 *
 * It pins that the activity passes the real tool-package/memory adapters and the host document
 * picker into `AgentWorkspaceRoute`, and that the view model exposes those adapters over the app
 * stores, so the feature ports no longer silently fall back to `Unavailable`. Runtime behavior
 * (Room query, file index read, SAF picker, Compose rendering) still needs a build/device run and is
 * not claimed here.
 */
class AgentSettingsAdminWiringContractTest {

    @Test
    fun `settings tab passes the real tool package and memory adapters`() {
        // 设置面已从 MainActivity 抽成独立文件（MainActivity 卡在 800 行预算上，EX-001）：
        // 真实生产调用点是 McaAgentSettingsTab，断言跟着生产者走，而不是钉在旧文件位置上。
        val call = agentWorkspaceRouteCall(SETTINGS_TAB)

        assertTrue(call.contains("toolPackageAdmin = viewModel.agentWorkspacePorts.toolPackageAdmin"))
        assertTrue(call.contains("memoryAdmin = viewModel.agentWorkspacePorts.memoryAdmin"))
    }

    @Test
    fun `the tool package preview uses the host document picker`() {
        // 同一个调用点：设置页也要 host 的 SAF picker，否则工具包预览的"导入"点了没反应。
        val call = agentWorkspaceRouteCall(SETTINGS_TAB)

        assertTrue(call.contains("documentLauncher = rememberAgentDocumentLauncher()"))
    }

    @Test
    fun `settings tab passes the real recipe schedule adapter`() {
        val call = agentWorkspaceRouteCall(SETTINGS_TAB)

        assertTrue(call.contains("workflowSchedule = viewModel.agentWorkspacePorts.workflowSchedule"))

        val ports = source("app/src/main/java/com/muyuchat/mca/MainViewModelAgentPorts.kt")
        assertTrue(ports.contains("host.workflowScheduleAdminService()"))

        // The adapter is built over the one schedule writer and freezes the loaded model.
        val assembly = source("app/src/main/java/com/muyuchat/mca/composition/AgentHostAssembly.kt")
        assertTrue(assembly.contains("fun workflowScheduleAdminService(): AgentWorkflowScheduleService"))
        assertTrue(assembly.contains("schedules = workflowScheduleService()"))
        assertTrue(assembly.contains("activeBinding = { activeLocalModelBinding() }"))
    }

    @Test
    fun `main view model exposes adapters over the app-owned stores`() {
        val viewModel = source("app/src/main/java/com/muyuchat/mca/MainViewModelAgentPorts.kt")

        assertTrue(viewModel.contains("val memoryAdmin by lazy"))
        assertTrue(viewModel.contains("AgentMemoryAdminService.create(application)"))
        assertTrue(viewModel.contains("val toolPackageAdmin by lazy"))
        assertTrue(
            viewModel.contains(
                "AgentToolPackageAdminService.create(application, host.toolPackageLifecycle())"
            )
        )
    }

    private fun source(relativePath: String): String =
        File(projectRoot(), relativePath).readText(Charsets.UTF_8)

    /**
     * 取一次 `AgentWorkspaceRoute(...)` 调用的实参文本。
     *
     * 不能用 `substringBefore(")")`：路由调用的某个实参自己带括号（`remember(...)` 之类），
     * 那样会在第一个右括号处截断，断言于是检查到半行文本。这里按括号配平走到调用结束，
     * 同时也避开字符串里的括号。
     */
    private fun agentWorkspaceRouteCall(relativePath: String): String {
        val text = source(relativePath)
        val start = text.indexOf("AgentWorkspaceRoute(")
        check(start >= 0) { "AgentWorkspaceRoute call not found in $relativePath" }
        var depth = 0
        var index = start + "AgentWorkspaceRoute".length
        while (index < text.length) {
            when (text[index]) {
                '(' -> depth++
                ')' -> {
                    depth--
                    if (depth == 0) return text.substring(start, index + 1)
                }
            }
            index++
        }
        error("unterminated AgentWorkspaceRoute call in $relativePath")
    }

    private fun projectRoot(): File {
        var directory: File? = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        while (directory != null) {
            if (File(directory, "settings.gradle.kts").isFile) return directory
            directory = directory.parentFile
        }
        error("project root not found from ${System.getProperty("user.dir")}")
    }

    private companion object {
        /** 生产环境的 Agent 设置面调用点（MainActivity 只做 Route 装配，这个页面自成一文件）。 */
        const val SETTINGS_TAB = "app/src/main/java/com/muyuchat/mca/McaAgentSettingsTab.kt"
    }
}
