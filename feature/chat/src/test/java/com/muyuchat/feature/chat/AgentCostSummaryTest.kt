package com.muyuchat.feature.chat

import com.muyuchat.core.chat.agent.surface.ChatAgentLiveRunUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 运行卡成本摘要的纯格式化契约。
 *
 * 这一层只钉三件事，都不需要 Android 环境：
 *
 *  1. **未知必须是空，不能是 0。** 契约里的 AgentSpentBudget 用 0 表示"还没记过账"，一个刚被
 *     受理、还没有模型调用的运行同样三段全未知。把 0 当成测量结果，卡片就会在什么都没发生时
 *     先写下一行"0 个 token · 已耗时 0 秒"，用户读到的成本全是假的。
 *  2. **数字写法只有一处。** 分组固定在 Locale.US、时长分解复用完成统计行的
 *     [generationElapsedOf]，所以同一次运行在两张卡上不会写出两种"1,234"或两种"3 分钟"。
 *  3. **估算只在真的显示估算数字时才标记。** 运输层原样透传 estimated，标记责任在这里：
 *     没有 token 段就没有可标的东西。
 *
 * 文案本身（"个 token / 已耗时 / 模型往返"）在 values(-en)/strings_chat_agent_cost.xml，
 * 由 AgentLiveRunCard 在 Compose 边缘解析；这里断言的是结构化信号，因此英文界面下同样成立。
 */
class AgentCostSummaryTest {

    @Test
    fun `an unknown run has no cost line at all`() {
        val summary = agentCostSummaryOf(
            ChatAgentLiveRunUi(runId = "run-1", statusToken = "RUNNING", stepCount = 0)
        )

        assertEquals("", summary.tokens)
        assertNull("unknown elapsed must stay null, not 0s", summary.elapsed)
        assertEquals("", summary.roundTrips)
        assertFalse("nothing is shown, so nothing may be marked estimated", summary.tokensEstimated)
        assertFalse("三段全未知时不渲染整行", summary.visible)
    }

    @Test
    fun `explicit zeros are unknown, never measured zeros`() {
        val summary = agentCostSummaryOf(
            ChatAgentLiveRunUi(
                runId = "run-1",
                statusToken = "RUNNING",
                stepCount = 0,
                generatedTokens = 0,
                elapsedMillis = 0L,
                modelRoundTrips = 0,
                estimated = true
            )
        )

        assertEquals("0 不是测量值", "", summary.tokens)
        assertNull("0 毫秒不是「已耗时 0秒」", summary.elapsed)
        assertEquals("", summary.roundTrips)
        assertFalse("没有可标的数字时不得出现估算标记", summary.tokensEstimated)
        assertFalse(summary.visible)
    }

    @Test
    fun `a measured run renders all three parts`() {
        val summary = agentCostSummaryOf(
            ChatAgentLiveRunUi(
                runId = "run-1",
                statusToken = "RUNNING",
                stepCount = 4,
                generatedTokens = 1_234,
                elapsedMillis = 72_000L,
                modelRoundTrips = 3,
                estimated = false
            )
        )

        assertEquals("千分位分组固定 Locale.US", "1,234", summary.tokens)
        assertEquals("1分12秒", GenerationElapsed.MinutesSeconds(1, 12), summary.elapsed)
        assertEquals("3", summary.roundTrips)
        assertFalse("实测数字不得标成估算", summary.tokensEstimated)
        assertTrue(summary.visible)
    }

    @Test
    fun `estimated marks the token segment only`() {
        val estimated = agentCostSummaryOf(
            ChatAgentLiveRunUi(
                runId = "run-1",
                statusToken = "RUNNING",
                stepCount = 1,
                generatedTokens = 128,
                elapsedMillis = 5_000L,
                modelRoundTrips = 1,
                estimated = true
            )
        )
        assertTrue("估算值必须可标出，不能伪装精确", estimated.tokensEstimated)

        // 只有用时和往返有值、token 未知时，没有被估算的数字，标记不该出现。
        val elapsedOnly = agentCostSummaryOf(
            ChatAgentLiveRunUi(
                runId = "run-1",
                statusToken = "RUNNING",
                stepCount = 1,
                generatedTokens = null,
                elapsedMillis = 5_000L,
                modelRoundTrips = 2,
                estimated = true
            )
        )
        assertFalse("用时与往返都是实测，不能被连坐标成估算", elapsedOnly.tokensEstimated)
        assertTrue("其余两段仍然显示", elapsedOnly.visible)
    }

    @Test
    fun `count text groups thousands and drops unusable values`() {
        assertEquals("", agentCostCountText(null))
        assertEquals("", agentCostCountText(0))
        assertEquals("", agentCostCountText(-5))
        assertEquals("999", agentCostCountText(999))
        assertEquals("1,234", agentCostCountText(1_234))
        assertEquals("1,000,000", agentCostCountText(1_000_000))
    }

    @Test
    fun `elapsed text distinguishes unknown, sub-second and long runs`() {
        assertNull(agentCostElapsedOf(null))
        assertNull("0 毫秒是未知，不是「0秒」", agentCostElapsedOf(0L))
        assertNull("负时钟值同样按未知处理", agentCostElapsedOf(-1_000L))

        assertEquals(GenerationElapsed.SubSecond, agentCostElapsedOf(750L))
        assertEquals(GenerationElapsed.Seconds(59), agentCostElapsedOf(59_999L))
        assertEquals(GenerationElapsed.MinutesSeconds(1, 0), agentCostElapsedOf(60_000L))
        assertEquals(GenerationElapsed.MinutesSeconds(1, 12), agentCostElapsedOf(72_000L))
        assertEquals(
            GenerationElapsed.HoursMinutesSeconds(1, 3, 8),
            agentCostElapsedOf(3_788_000L)
        )
    }

    @Test
    fun `joining drops unknown parts instead of leaving stray separators`() {
        assertEquals("", joinAgentCostParts(emptyList()))
        assertEquals("整行未知时不得只剩分隔符", "", joinAgentCostParts(listOf("", "", "")))
        assertEquals("只有一段时不带分隔符", "128", joinAgentCostParts(listOf("128", "", "")))
        assertEquals(
            "128 · 1分12秒 · 3",
            joinAgentCostParts(listOf("128", "1分12秒", "3"))
        )
    }
}
