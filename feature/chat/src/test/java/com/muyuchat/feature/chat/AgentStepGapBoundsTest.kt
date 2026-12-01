package com.muyuchat.feature.chat

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 步间耗时必须有**可信上界**，否则历史脏时间戳会把荒谬的数字摊在用户眼前。
 *
 * ## 真机来源（2026-11-13）
 *
 * 展开 `run-f5d8` 的轨迹后，某一步的耗时显示成：
 *
 * ```
 * 498227小时33分20秒
 * ```
 *
 * 约 57 年。原因不是算错，而是那条 run 的 `createdAt` 是**早期单调钟写入的**
 * （写入侧已在 2026-11-12 修掉，但该行历史数据还在）。读取端只判了 `gap > 0`，
 * 于是这个数字照常显示。
 *
 * ## 为什么用"不显示"而不是"显示为一个占位"
 *
 * 与本项目 `AgentRunElapsed` 的处理一致：**未知就是为空**，不编造"约 X"。一个空的
 * 耗时位置读起来是"这一步没有可信耗时"，而 `498227小时` 读起来是"软件坏了"。
 */
class AgentStepGapBoundsTest {

    private fun source(): String = File(
        projectRoot(),
        "feature/chat/src/main/java/com/muyuchat/feature/chat/AgentRunStatusText.kt"
    ).readText(Charsets.UTF_8)

    @Test
    fun `the gap is bounded and an absurd value is dropped`() {
        val text = source()
        assertTrue(
            "the gap must be bounded above",
            text.contains("it <= MAX_STEP_GAP_MILLIS")
        )
        assertTrue(
            "the ceiling must be 24 hours, same as the elapsed projection",
            text.contains("internal const val MAX_STEP_GAP_MILLIS: Long = 24L * 60L * 60L * 1000L")
        )
        assertTrue(
            "a non-positive gap must still be dropped",
            text.contains("it > 0L &&")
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
