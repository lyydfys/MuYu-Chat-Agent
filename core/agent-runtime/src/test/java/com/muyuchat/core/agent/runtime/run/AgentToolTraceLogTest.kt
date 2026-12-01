package com.muyuchat.core.agent.runtime.run

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 工具执行探针：把"工具没返回"与"结果没写回"分开。
 *
 * ## 真机背景（2026-11-13）
 *
 * 有一个 run 停在 `tool.started` 达 **15 分钟**、`state` 仍是 `RUNNING`，
 * 而 logcat 里**没有任何工具错误** —— 从用户视角就是"一直在跑"。
 * 当时无法判定是"执行器卡住"还是"结果没写回"，因为工具执行阶段**没有日志**。
 *
 * 这条探针在开始/结束各打一行：**只有 begin 没有 end 就是悬挂**。
 */
class AgentToolTraceLogTest {

    private val lines = mutableListOf<String>()

    @After
    fun tearDown() {
        AgentToolTraceLog.clearSink()
    }

    @Test
    fun `begin and end carry the invocation id`() {
        AgentToolTraceLog.installSink { lines += it }
        AgentToolTraceLog.begin("inv-1", "workspace.list", 30_000L)
        AgentToolTraceLog.end("inv-1", "SUCCEEDED")
        assertEquals(2, lines.size)
        assertTrue("begin must name the invocation", lines[0].contains("inv-1"))
        assertTrue("begin must name the tool", lines[0].contains("workspace.list"))
        assertTrue("begin must carry the deadline", lines[0].contains("30000"))
        assertTrue("end must name the invocation", lines[1].contains("inv-1"))
        assertTrue("end must carry the outcome", lines[1].contains("SUCCEEDED"))
    }

    @Test
    fun `a begin without an end is distinguishable`() {
        // 这正是要观测的形态：只有 begin。调用方 grep 日志即可发现悬挂。
        AgentToolTraceLog.installSink { lines += it }
        AgentToolTraceLog.begin("inv-hang", "device.screen", 30_000L)
        assertEquals(1, lines.size)
        assertTrue(lines.single().contains("begin"))
        assertTrue(lines.single().contains("inv-hang"))
    }

    @Test
    fun `diagnostic outcomes are distinct from real statuses`() {
        AgentToolTraceLog.installSink { lines += it }
        AgentToolTraceLog.end("inv-t", "TIMEOUT")
        AgentToolTraceLog.end("inv-x", "THREW")
        assertTrue(lines[0].contains("TIMEOUT"))
        assertTrue(lines[1].contains("THREW"))
    }

    @Test
    fun `the default sink is silent and never throws`() {
        AgentToolTraceLog.clearSink()
        AgentToolTraceLog.begin("inv-silent", "workspace.list", 1_000L)
        AgentToolTraceLog.end("inv-silent", "SUCCEEDED")
        assertTrue(lines.isEmpty())
    }
}
