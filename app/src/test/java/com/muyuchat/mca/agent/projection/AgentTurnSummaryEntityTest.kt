package com.muyuchat.mca.agent.projection

import com.muyuchat.core.engine.AgentTurnTrace
import com.muyuchat.core.engine.ChatMessage
import com.muyuchat.core.engine.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * agent 轮次的落库必须同时保留"去重标记"和"轨迹投影"。
 *
 * ## 这条测试对应的真实故障
 *
 * 2026-11-12 真机：run 已经 `SUCCEEDED`，聊天里也出现了它的摘要回复，但**没有"查看轨迹"入口**。
 *
 * 原因不在渲染层：`RoomAgentTurnSummarySink` 有**自己的** `toEntity`（同文件优先于
 * `ChatSessionPersistenceMapping` 里的那个），它只把 `agent-run:<turnId>` 写进 `reasoningContent`
 * 当去重标记，**没有写 `agentTraceJson`**。而轨迹气泡的入口条件正是 `message.agentTrace != null`，
 * 于是这条 agent 摘要在界面上等同于一条普通回复。
 *
 * 两个字段不是重复信息：标记是给去重用的内部值，trace 是给渲染层用的投影。少任何一个都会坏。
 */
class AgentTurnSummaryEntityTest {

    private fun summaryMessage(turnId: String = "run-xyz") = ChatMessage(
        role = Role.ASSISTANT,
        content = "整理完成",
        agentTrace = AgentTurnTrace(
            turnId = turnId,
            kind = AgentTurnTrace.SUMMARY,
            finalSummary = "整理完成"
        )
    )

    @Test
    fun `the persisted row carries the trace so the chat can offer the timeline`() {
        val entity = summaryMessage().toEntity("session-1", position = 7)

        val raw = entity.agentTraceJson
        assertTrue("the trace column must be written, was: $raw", raw != null && raw.isNotBlank())

        val decoded = com.muyuchat.mca.ChatAgentTraceJson.decode(raw)
        assertNotNull("the encoded trace must decode back", decoded)
        assertEquals("run-xyz", decoded?.turnId)
        assertEquals(AgentTurnTrace.SUMMARY, decoded?.kind)
        assertEquals("整理完成", decoded?.finalSummary)
    }

    @Test
    fun `the dedupe marker is still written`() {
        // alreadyPresent() 依赖这个标记；丢了它，同一 run 报告两次会产生两个气泡。
        assertEquals("agent-run:run-xyz", summaryMessage().toEntity("session-1", 7).reasoningContent)
    }

    @Test
    fun `a message without a trace writes no trace column and no marker`() {
        val plain = ChatMessage(role = Role.ASSISTANT, content = "普通回复")
        val entity = plain.toEntity("session-1", position = 8)

        assertNull("a plain reply must not claim an agent trace", entity.agentTraceJson)
        assertEquals("", entity.reasoningContent)
    }

    @Test
    fun `dedupe must scan every agent summary instead of only the last message`() {
        // 只检查"最后一条 assistant 消息"会漏掉这种情况：
        //   运行 A 写入总结 → 用户正常聊一轮（末尾变成不带标记的普通回复）
        //   → 运行 A 的总结再次投递 → 看起来"没写过" → 写出重复气泡。
        // 这里钉住实现形状：必须遍历全部 AGENT_ROLE 行，而不是取 lastOrNull。
        val source = java.io.File(
            projectRoot(),
            "app/src/main/java/com/muyuchat/mca/agent/projection/RoomAgentTurnSummarySink.kt"
        ).readText(Charsets.UTF_8)

        assertTrue(
            "the sink must collect markers from all rows",
            source.contains("summarizedRunIds(sessionId).contains(runId)")
        )
        assertFalse(
            "a lastOrNull-based dedupe misses a summary followed by a normal reply",
            source.contains("dao.messages(sessionId).lastOrNull { it.role == AGENT_ROLE }\n            ?.reasoningContent")
        )
        assertTrue(
            "the marker scan must filter only agent rows",
            source.contains(".filter { it.role == AGENT_ROLE }")
        )
    }

    private fun projectRoot(): java.io.File {
        var directory: java.io.File? =
            java.io.File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        while (directory != null) {
            if (java.io.File(directory, "settings.gradle.kts").isFile) return directory
            directory = directory.parentFile
        }
        error("project root not found from ${System.getProperty("user.dir")}")
    }
}
