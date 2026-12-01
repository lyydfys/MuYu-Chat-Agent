package com.muyuchat.mca.agent

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Agent 持久化时间戳必须同源（墙钟），不得落单调钟。
 *
 * ## 为什么这条契约值得存在
 *
 * 2026-11-12 真机直读发现 `agent_steps` **226/226** 行 `endedAt < startedAt`：`startedAt` 由
 * ledger 的墙钟写入，而终态路径把运行时**单调钟**传来的 `atMillis` 直接塞进 `endedAt`。
 * 两个时钟落进同一行，差值恒为 −1.79e12 毫秒，界面上表现为"没有任何耗时信息"。
 *
 * 单调钟落库本身就是错的：进程重启后它归零，历史行立刻失去跨进程可比性。所以这条契约钉的是
 * **结构性规则**——终态时间戳只能取自数据层自己的墙钟，不能透传运行时的观察值。
 *
 * 这是静态检查，不验证 Room 行为：要真正验证需要一台带真实数据库的设备，而这条规则一旦被
 * 写回 `atMillis`，代码里那两个名字会同时出现，静态扫描就能抓住。
 */
class AgentStepTimestampClockContractTest {

    @Test
    fun `the terminal step timestamp comes from the ledger clock`() {
        val ledger = source(LEDGER)
        assertTrue(
            "the ledger must stamp endedAt with its own wall clock",
            ledger.contains("clock.nowMillis()")
        )
        // 关键：终态分支里不能再直接写 atMillis。它来自单调钟，落库即错。
        assertFalse(
            "endedAt must not be the caller's monotonic atMillis",
            ledger.contains(") {\n                    atMillis\n                } else {")
        )
    }

    @Test
    fun `the ledger declares a wall clock, not a monotonic one`() {
        val ledger = source(LEDGER)
        assertTrue(
            "the ledger must default to AgentClock.system() (wall clock)",
            ledger.contains("private val clock: AgentClock = AgentClock.system()")
        )
        // 只查**代码行**，不查注释：解释这个缺陷的注释里必然要提到 AgentMonotonicClock
        // （它正是根因）。第一版把整份文件当检查对象，于是被自己的说明文字判红。
        val codeOnly = ledger.lines()
            .filterNot { line ->
                val trimmed = line.trim()
                trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("/*")
            }
            .joinToString("\n")
        assertFalse(
            "a monotonic clock must never be injected into the persistence ledger",
            codeOnly.contains("AgentMonotonicClock")
        )
    }

    @Test
    fun `the defect is documented with its on-device evidence`() {
        // 时钟混写是有历史数据在场的缺陷；没有记录就等于下次会重犯。
        val doc = source(DOC)
        assertTrue(doc.contains("226/226"))
        assertTrue(doc.contains("endedAt < startedAt"))
        assertTrue(doc.contains("AgentMonotonicClock"))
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
        const val LEDGER = "app/src/main/java/com/muyuchat/mca/agent/data/RoomAgentToolInvocationLedger.kt"
        const val DOC = "docs/verification/DEFECT_AGENT_DUAL_CLOCK_2026-11-12.md"
    }
}
