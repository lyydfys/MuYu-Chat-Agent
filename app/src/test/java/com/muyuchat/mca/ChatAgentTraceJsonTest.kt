package com.muyuchat.mca

import com.muyuchat.core.engine.AgentTurnTrace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * `AgentTurnTrace` 的落库编解码。
 *
 * ## 这条测试对应的真实缺陷
 *
 * 2026-11-12 真机：Agent 运行成功后，聊天里**没有"查看轨迹"入口**。
 *
 * 排查结论是数据在落库时就被丢掉了：`ChatMessage.agentTrace` 从来没有被持久化，
 * `chat_messages` 表有 `webSearchTraceJson` / `contextAssemblyTraceJson`，唯独没有 agent 轨迹列。
 * 于是读库重建消息时 `agentTrace` 恒为 null，气泡的入口条件 `message.agentTrace != null` 永远
 * 不成立——前几轮反复"验证轨迹"失败的真正原因不在渲染层。
 *
 * 这里钉住编码往返与解码的失败方向：**坏数据只让气泡不显示，不能让消息读不出来**。
 */
class ChatAgentTraceJsonTest {

    @Test
    fun `a summary trace survives a round trip`() {
        val trace = AgentTurnTrace(
            turnId = "run-abc",
            kind = AgentTurnTrace.SUMMARY,
            finalSummary = "整理完成：2 个产物"
        )
        assertEquals(trace, ChatAgentTraceJson.decode(ChatAgentTraceJson.encode(trace)))
    }

    @Test
    fun `a non-summary stage keeps its kind`() {
        val trace = AgentTurnTrace(turnId = "run-abc", kind = "step")
        assertEquals(trace, ChatAgentTraceJson.decode(ChatAgentTraceJson.encode(trace)))
    }

    @Test
    fun `a null trace encodes to nothing, not an empty object`() {
        // `{}` 的语义是"有 trace 但内容为空"，与"没有 trace"是两件事；混同会让气泡入口误判。
        assertNull(ChatAgentTraceJson.encode(null))
    }

    @Test
    fun `missing or blank input decodes to nothing`() {
        assertNull(ChatAgentTraceJson.decode(null))
        assertNull(ChatAgentTraceJson.decode(""))
        assertNull(ChatAgentTraceJson.decode("   "))
    }

    @Test
    fun `malformed json decodes to nothing instead of throwing`() {
        // 读库路径不能因为一条历史脏行而失败：一份坏 trace 只该让气泡不显示。
        assertNull(ChatAgentTraceJson.decode("not json"))
        assertNull(ChatAgentTraceJson.decode("[]"))
        assertNull(ChatAgentTraceJson.decode("{\"kind\":\"summary\"}"))
    }

    @Test
    fun `a trace without a turn id is dropped`() {
        // 没有 turnId 就无法发起轨迹查询，留着它只会得到一个点了没反应的入口。
        assertNull(ChatAgentTraceJson.decode("""{"turnId":"","kind":"summary"}"""))
    }

    @Test
    fun `an unknown kind defaults to summary rather than claiming a step`() {
        // 未知 stage 若被当成非 summary，上下文装配会把它丢掉；默认成 summary 更保守地保留内容。
        val decoded = ChatAgentTraceJson.decode("""{"turnId":"run-1","kind":""}""")
        assertEquals(AgentTurnTrace.SUMMARY, decoded?.kind)
        assertEquals("run-1", decoded?.turnId)
    }
}
