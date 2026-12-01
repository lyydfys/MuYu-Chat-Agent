package com.muyuchat.feature.chat

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 任务状态文案的两条边界契约。
 *
 * 背景：`RoomAgentTaskLoader` 曾经在数据层直接拼 14 个中文字面量，是全仓 i18n 迁移里唯一
 * 无法跟随的角落（它是 suspend 查询层，没有也不该拿 Context）。改动把翻译移到渲染层，
 * 于是有两条必须钉住的事实：
 *
 * 1. **数据层不再产出用户可见文案**——否则"仅数据层搬运 token"只是口号；
 * 2. **渲染层覆盖全部状态**——否则新状态会悄悄掉进 else 分支显示英文 token。
 *
 * 这是静态源码契约（不是渲染证明）：它保证结构，不保证视觉。
 */
class AgentTaskStatusLocalizationContractTest {

    @Test
    fun `the loader hands over wire tokens instead of Chinese copy`() {
        val loader = source(LOADER)
        // 数据层不得再出现这些曾经硬编码的文案。
        listOf("进行中", "等待你授权", "已暂停", "已完成", "已中断").forEach { copy ->
            assertFalse("task loader must not carry user-facing copy '$copy'", loader.contains("\"$copy\""))
        }
        assertTrue(
            "the loader must forward the contract token",
            loader.contains("statusToken = task.displayStatus.name")
        )
    }

    @Test
    fun `every contract status has a resource mapping`() {
        val listPage = source(LIST_PAGE)
        // 与 core:agent-contract 的 AgentDisplayStatus 全量对齐：少一个就会掉进 else 显示英文 token。
        val tokens = listOf(
            "IDLE", "QUEUED", "RUNNING", "WAITING_RESOURCE", "WAITING_APPROVAL", "WAITING_USER",
            "PAUSING", "STOPPING", "PAUSED", "NEEDS_REVIEW", "SUCCEEDED", "FAILED", "CANCELLED",
            "INTERRUPTED"
        )
        tokens.forEach { token ->
            assertTrue(
                "status token $token needs a resource mapping",
                listPage.contains("\"$token\" -> stringResource(R.string.agent_task_status_")
            )
        }
        // 未知 token 原样显示（诊断优先），不要折叠成「未知」。
        assertTrue("unknown tokens must stay diagnosable", listPage.contains("else -> token"))
    }

    @Test
    fun `both locales declare the same status keys`() {
        val zh = stringKeys(source(STATUS_RES_ZH))
        val en = stringKeys(source(STATUS_RES_EN))
        assertEquals("zh/en status keys must match exactly", zh, en)
        assertEquals("all 14 contract statuses stay translated", 14, zh.size)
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
        const val LOADER = "app/src/main/java/com/muyuchat/mca/agent/projection/RoomAgentTaskLoader.kt"
        const val LIST_PAGE = "feature/chat/src/main/java/com/muyuchat/feature/chat/ChatAgentTaskListPage.kt"
        const val STATUS_RES_ZH = "feature/chat/src/main/res/values/strings_agent_task_status.xml"
        const val STATUS_RES_EN = "feature/chat/src/main/res/values-en/strings_agent_task_status.xml"
    }
}