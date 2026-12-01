package com.muyuchat.feature.chat

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 展开轨迹后，返回键应当**收起轨迹**，而不是退出页面。
 *
 * ## 真机来源（2026-11-13）
 *
 * 展开 `run-f5d8` 的轨迹后按返回：`ChatScreen` 的 `BackHandler` 只接管抽屉
 * （`enabled = historyBackEnabled && drawer open`），所以 back 落到 Activity 上。
 * 回到前台后界面是一片空白——进程活着、无 `FATAL EXCEPTION`、但 `uiautomator`
 * 连续三次拿不到任何 text 节点，只能 force-stop 重启恢复（§7.20）。
 *
 * ## 为什么 `enabled = expanded` 是硬要求
 *
 * 不展开时不注册，才不会抢走"返回退出/回列表"的正常手势。
 * 一个无条件注册的 BackHandler 会让用户**永远无法用返回键离开聊天页**，
 * 那是比"白屏"更严重的回归。
 */
class AgentTraceBubbleBackTest {

    private fun bubble(): String = File(
        projectRoot(),
        "feature/chat/src/main/java/com/muyuchat/feature/chat/AgentTraceBubble.kt"
    ).readText(Charsets.UTF_8)

    @Test
    fun `back collapses the trace instead of leaving the page`() {
        val source = bubble()
        assertTrue(
            "the bubble must own back while expanded",
            source.contains("BackHandler(enabled = expanded) {")
        )
        assertTrue(
            "back must collapse, not navigate",
            source.contains("expanded = false")
        )
    }

    @Test
    fun `back is never registered unconditionally`() {
        val source = bubble()
        assertFalse(
            "an unconditional BackHandler would trap the user in the chat page",
            source.contains("BackHandler {\n")
        )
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
