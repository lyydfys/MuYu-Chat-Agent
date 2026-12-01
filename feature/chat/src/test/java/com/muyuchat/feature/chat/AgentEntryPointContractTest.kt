package com.muyuchat.feature.chat

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Agent 的入口必须**恰好在一处**可达——不在侧边栏，但必须在应用菜单里。
 *
 * ## 背景：一次真实的产品决定与一个真实风险
 *
 * 用户明确要求「最近任务 / Agent 配置 不需要出现在侧边栏」。那一轮把两个抽屉入口移走，
 * 改放到应用菜单。风险在于：**移走之后如果菜单接线没跟上，用户就彻底找不到 Agent 配置**，
 * 而这种"少了一个入口"的缺陷不会报错、不会崩，只会在某天有人问"Agent 设置在哪"时才暴露。
 *
 * 这条契约钉住三件事：
 * 1. 侧边栏**不得**重新出现这两项（那是已被否决的产品形态）；
 * 2. 应用菜单**必须**仍然渲染这两项；
 * 3. 菜单里的动作必须真的调用导航回调，而不是一个空 lambda。
 */
class AgentEntryPointContractTest {

    @Test
    fun `the drawer no longer offers agent tasks or agent settings`() {
        val drawerRows = source(DRAWER_ROWS)
        listOf("drawer.agent_tasks", "drawer.agent_settings").forEach { forbidden ->
            assertFalse(
                "the sidebar is not the place for $forbidden",
                drawerRows.contains(forbidden)
            )
        }
    }

    @Test
    fun `the app menu still renders every agent entry`() {
        val menu = source(MENU)
        listOf(
            "app_menu_screens_agent_tasks_title",
            "app_menu_screens_agent_config_title",
            "app_menu_screens_agent_tuning_title"
        ).forEach { key ->
            assertTrue("the app menu must still offer $key", menu.contains(key))
        }
    }

    @Test
    fun `every agent menu row really navigates instead of doing nothing`() {
        val menu = source(MENU)
        // 三个入口各自必须调用对应的导航回调；空 lambda 会让"点了没反应"重新出现。
        assertTrue("the tasks row must navigate", menu.contains("onOpenAgentTasks()"))
        assertTrue("the settings row must navigate", menu.contains("onOpenAgentSettings()"))
        assertTrue("the tuning row must navigate", menu.contains("onClick = onOpenAgent"))
    }

    @Test
    fun `a missing task-list loader hides the affordance instead of opening an empty page`() {
        // 与菜单无关，但同一条原则：没有 loader 就不该给入口。这里钉住屏幕侧的判定没有被简化掉。
        val screen = source(SCREEN)
        assertTrue(
            "the in-bubble list entry must stay conditional on a real loader",
            screen.contains("agentTaskListAvailable = agentTaskListEntry(")
        )
        assertTrue(
            "the conditional must actually be used",
            screen.contains("if (agentTaskListAvailable) openAgentTaskList else null")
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
        const val DRAWER_ROWS = "feature/chat/src/main/java/com/muyuchat/feature/chat/ChatHistoryDrawerRows.kt"
        const val MENU = "feature/chat/src/main/java/com/muyuchat/feature/chat/AppMenuScreens.kt"
        const val SCREEN = "feature/chat/src/main/java/com/muyuchat/feature/chat/ChatScreen.kt"
    }
}
