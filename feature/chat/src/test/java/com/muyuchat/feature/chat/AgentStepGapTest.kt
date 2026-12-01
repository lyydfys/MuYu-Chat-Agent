package com.muyuchat.feature.chat

import com.muyuchat.core.chat.agent.surface.ChatAgentStepUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 步间耗时的口径。
 *
 * 这个数字的价值在于它是"工具卡了 30 秒"这类问题的唯一可见证据，所以口径必须钉死：
 * 首步不给（会混入排队时间）、时间戳缺失不给、顺序倒退不给——**宁可空着，也不给误导性的数字**。
 */
class AgentStepGapTest {

    @Test
    fun `the gap is the difference from the previous step`() {
        val steps = listOf(step(0, 1_000L), step(1, 3_500L), step(2, 5_000L))
        assertEquals(2_500L, agentStepGapMillis(steps, 1))
        assertEquals(1_500L, agentStepGapMillis(steps, 2))
    }

    @Test
    fun `the first step never reports a gap`() {
        // 用 run 起点算会混入排队时间，读起来像"第一步特别慢"。
        assertNull(agentStepGapMillis(listOf(step(0, 1_000L), step(1, 2_000L)), 0))
    }

    @Test
    fun `missing timestamps yield nothing`() {
        assertNull(agentStepGapMillis(listOf(step(0, 0L), step(1, 2_000L)), 1))
        assertNull(agentStepGapMillis(listOf(step(0, 1_000L), step(1, 0L)), 1))
    }

    @Test
    fun `a backwards clock yields nothing instead of a negative duration`() {
        // 单调钟理论上不会倒退，但跨进程恢复后的陈旧行可能如此；负数绝不能显示成"耗时"。
        assertNull(agentStepGapMillis(listOf(step(0, 5_000L), step(1, 4_000L)), 1))
    }

    @Test
    fun `out of range indices are safe`() {
        val steps = listOf(step(0, 1_000L))
        assertNull(agentStepGapMillis(steps, 1))
        assertNull(agentStepGapMillis(steps, -1))
    }

    private fun step(sequence: Long, atMillis: Long) = ChatAgentStepUi(
        sequence = sequence,
        type = "tool.result",
        summary = "step",
        atMillis = atMillis
    )
}
