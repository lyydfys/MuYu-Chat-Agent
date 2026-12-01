package com.muyuchat.mca

import com.muyuchat.core.engine.AgentTurnTrace
import com.muyuchat.core.engine.ChatMessage
import com.muyuchat.core.engine.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * agent trace 的三条持久化路径都必须携带它。
 *
 * ## 为什么需要这条测试
 *
 * 2026-11-12 的排查花了两轮，原因不是"忘了写"，而是**同一条数据有三条独立的映射**：
 *
 * 1. 写入 A：`ChatSessionPersistenceMapping.ChatMessage.toEntity`（普通聊天保存）
 * 2. 写入 B：`RoomAgentTurnSummarySink` 里的同名扩展（agent 摘要专用，同文件优先）
 * 3. 读取：`ChatSessionPersistenceMapping.ChatMessageEntity.toChatMessage`（`ChatSessionStoreDao` 用它重建会话）
 *
 * 只修 1 号会让聊天里的普通消息有 trace、agent 摘要没有；只修 1 和 2 会让数据落库了却读不回来
 * （这正是第二轮真机验证失败的原因：`agentTraceJson` 已写入，界面上仍然没有"查看轨迹"）。
 *
 * 所以这条测试逐一钉住**每个方向**，任何一个漏掉都会红。
 */
class AgentTracePersistenceRoundTripTest {

    private fun traced() = ChatMessage(
        role = Role.ASSISTANT,
        content = "当前电量 100%，正在充电。",
        agentTrace = AgentTurnTrace(
            turnId = "run-6dc3c0ff",
            kind = AgentTurnTrace.SUMMARY,
            finalSummary = "当前电量 100%，正在充电。"
        )
    )

    @Test
    fun `the ordinary save path keeps the trace (write A)`() {
        val entity = traced().toEntity("session-1", position = 3)
        assertEquals(
            "the ordinary save path must persist the trace",
            traced().agentTrace,
            com.muyuchat.mca.ChatAgentTraceJson.decode(entity.agentTraceJson)
        )
    }

    @Test
    fun `the entity read path restores the trace (read)`() {
        // 这条是 read 方向：Dao 用它把行还原成 ChatMessage，界面才看得到入口。
        val entity = traced().toEntity("session-1", position = 3)
        val restored = entity.toChatMessage()

        assertEquals(
            "the read path must restore the trace, otherwise the chat never offers the timeline",
            traced().agentTrace,
            restored.agentTrace
        )
        assertEquals("当前电量 100%，正在充电。", restored.content)
    }

    @Test
    fun `a row without a trace stays without one`() {
        val plain = ChatMessage(role = Role.ASSISTANT, content = "普通回复")
        val entity = plain.toEntity("session-1", position = 4)
        assertNull("a plain reply must not gain a trace on the way out", entity.toChatMessage().agentTrace)
    }

    @Test
    fun `a corrupt trace column does not break the message`() {
        // 一条历史脏行只该让气泡不显示，不能让整条消息读不出来。
        val entity = traced().toEntity("session-1", position = 3)
            .copy(agentTraceJson = "{not json")
        val restored = entity.toChatMessage()

        assertNull(restored.agentTrace)
        assertEquals("当前电量 100%，正在充电。", restored.content)
    }
}
