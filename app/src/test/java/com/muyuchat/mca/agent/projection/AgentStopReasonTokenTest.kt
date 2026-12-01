package com.muyuchat.mca.agent.projection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 暂停原因的两条路径必须分开。
 *
 * 这是本轮最容易被后人"顺手统一"的地方，所以口径要钉死：
 *
 * - **运行卡**走 token（`reason:BUDGET_LIMIT`），渲染层按当前语言翻译——瞬时投影，不落库；
 * - **停止交接摘要**走文案（`of()`），因为它会被写进 `ChatMessage.content` 并存库，写入即固化语言。
 *
 * 谁要把 `of()` 也改成 token，必须先解决"历史消息固化"这个问题（消息格式演进 + 版本边界），
 * 而不是在这里悄悄改一行。
 */
class AgentStopReasonTokenTest {

    @Test
    fun `known pause reasons become tokens`() {
        assertEquals("reason:BUDGET_LIMIT", AgentStopReasonText.tokenOf("BUDGET_LIMIT"))
        assertEquals("reason:USER_REQUESTED", AgentStopReasonText.tokenOf("USER_REQUESTED"))
        assertEquals("reason:FOREGROUND_SERVICE_UNAVAILABLE", AgentStopReasonText.tokenOf("FOREGROUND_SERVICE_UNAVAILABLE"))
    }

    @Test
    fun `no reason is empty rather than a placeholder`() {
        // NONE 表示"没什么要解释的"，渲染层据此整段隐藏；不能退回成"未知原因"。
        assertEquals("", AgentStopReasonText.tokenOf("NONE"))
    }

    @Test
    fun `an unmapped reason keeps its code instead of inventing copy`() {
        assertEquals("reason_raw:BRAND_NEW_CODE", AgentStopReasonText.tokenOf("BRAND_NEW_CODE"))
    }

    @Test
    fun `the live-run path carries no user-facing copy`() {
        // 结构性断言：token 里不许出现中文（曾经的回归点）。
        val token = AgentStopReasonText.tokenOf("BUDGET_LIMIT")
        assertFalse("tokens must not carry copy", token.any { it.code in 0x4E00..0x9FFF })
    }

    @Test
    fun `the handoff path still renders copy because it is persisted`() {
        // 这条断言是"刻意保留"的证明：交接摘要写入 ChatMessage，语言在写入时固化。
        assertTrue(AgentStopReasonText.of("BUDGET_LIMIT").isNotBlank())
        assertTrue(AgentStopReasonText.of("NONE").isEmpty())
    }

    @Test
    fun `tool error tokens only cover user-facing codes`() {
        assertEquals("tool_error:TOOL_TIMEOUT", AgentStopReasonText.toolErrorTokenOf("TOOL_TIMEOUT"))
        assertEquals("tool_error:SCREEN_SERVICE_DISABLED", AgentStopReasonText.toolErrorTokenOf("SCREEN_SERVICE_DISABLED"))
        // 内部诊断码不给一句话提示用：空 token 让它落到任务详情页，而不是训练用户忽略提示。
        assertEquals("", AgentStopReasonText.toolErrorTokenOf("INTERNAL_BOOM"))
        assertEquals("", AgentStopReasonText.toolErrorTokenOf(""))
    }
}
