package com.muyuchat.core.dsh.a11y.android

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 用户接管信号的**接线**：采集了，但不改变行为。
 *
 * 判定逻辑本身已可测（见 `AgentUserTakeoverSignalTest`），但让它**触发暂停**会改变 agent
 * 的默认行为，那是产品决策。所以这一轮只做两件事：采集、可查询。
 */
class AgentUserTakeoverWiringTest {

    @Test
    fun `content changes are recorded without invalidating the tree`() {
        val controller = source(CONTROLLER)
        assertTrue(
            "content changes must feed the signal",
            controller.contains("AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {")
        )
        assertTrue("the recorder must be called", controller.contains("recordContentChanged()"))
        val branch = controller
            .substringAfter("AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {")
            .substringBefore("}")
        assertFalse(
            "content changes must not invalidate the tree cache",
            branch.contains("invalidateTree()")
        )
    }

    @Test
    fun `our own action resets the streak`() {
        val controller = source(CONTROLLER)
        assertTrue(
            "execute() must stamp our own action time",
            controller.contains("ownActionAtMillis = android.os.SystemClock.uptimeMillis()")
        )
        assertTrue("our own action must clear the streak", controller.contains("userChangeStreak = 0"))
    }

    @Test
    fun `takeover may only refuse screen-changing actions, never pause the run`() {
        // 2026-11-30 的产品决策：用户自己操作屏幕时，**拒绝改屏动作**并把理由交回模型，
        // 而不是暂停/取消 run（暂停会让用户看到"Agent 莫名其妙停了"）。
        // 这条测试守的就是这个边界：允许拒绝，不允许暂停。
        val screen = source(SCREEN_PORT)
        assertTrue(
            "the screen port must gate screen-changing actions on takeover",
            screen.contains("if (action.changesScreen() && userTakeoverActive())")
        )
        listOf("pause(", "cancel(", "suspend(").forEach { marker ->
            assertFalse(
                "takeover must not pause the agent run: $marker",
                screen.contains(marker)
            )
        }
        // 只读动作必须永远放行：看屏幕不和用户抢操作。
        assertTrue(
            "read-only actions must stay ungated",
            screen.contains("AgentScreenAction.ReadScreen ->") &&
                screen.contains("AgentScreenAction.ReadScreenshot ->")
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
        const val CONTROLLER =
            "core/dsh-a11y/src/main/java/com/muyuchat/core/dsh/a11y/android/DshA11yController.kt"
        const val SCREEN_PORT =
            "app/src/main/java/com/muyuchat/mca/agent/tools/AndroidAgentScreenPort.kt"
    }
}
