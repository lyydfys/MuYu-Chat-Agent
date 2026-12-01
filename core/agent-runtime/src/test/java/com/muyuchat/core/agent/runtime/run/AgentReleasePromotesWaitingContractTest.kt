package com.muyuchat.core.agent.runtime.run

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 释放执行槽之后必须触发「填下一个等待的 run」。
 *
 * ## 为什么值得一条源码契约测试
 *
 * 并发上限 > 1 之后，`releaseExecution` 只是把槽空出来；真正让排队 run 跑起来的是紧随其后的
 * `promoteNextWaiting()`。漏掉一次，就会出现「槽空着、队列里还有 run、却谁都不动」——
 * 这种卡死不会抛异常，功能测试也很难稳定复现（取决于释放时序）。
 *
 * 我是在排查一条时序不稳的用例时手工核对过这个不变量的（3 个释放点都跟了 promotion）。
 * 手工核对会过期，所以把它钉成测试。
 */
class AgentReleasePromotesWaitingContractTest {

    @Test
    fun `every execution-release call site is followed by a promotion`() {
        val source = File(
            "src/main/java/com/muyuchat/core/agent/runtime/run/AgentOwnerExecution.kt"
        ).takeIf { it.isFile }
            ?: File(
                "core/agent-runtime/src/main/java/com/muyuchat/core/agent/runtime/run/" +
                    "AgentOwnerExecution.kt"
            )

        assertTrue("找不到 AgentOwnerExecution.kt：${source.absolutePath}", source.isFile)
        val lines = source.readLines().map { it.trim() }

        // `releaseExecution(` 的**定义**在 AgentRunOwner.kt，这里只找调用点。
        val callSites = lines.withIndex().filter { (_, line) ->
            line.startsWith("releaseExecution(") || line.contains(" releaseExecution(")
        }

        assertTrue("一个 releaseExecution 调用点都没找到，测试本身失效了", callSites.isNotEmpty())

        val offenders = callSites.mapNotNull { (index, line) ->
            val window = lines.drop(index + 1).take(PROMOTION_WINDOW_LINES)
            if (window.any { it.startsWith("promoteNextWaiting()") }) null else "L${index + 1}: $line"
        }

        assertEquals(
            "这些释放点后面没有 promoteNextWaiting()，排队中的 run 会被永久搁置：$offenders",
            emptyList<String>(),
            offenders
        )
    }

    private companion object {
        /** 释放点到 promotion 之间允许的间隔（中间可能还有几行清理代码）。 */
        const val PROMOTION_WINDOW_LINES = 8
    }
}
