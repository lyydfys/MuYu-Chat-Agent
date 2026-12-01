package com.muyuchat.mca.agent.projection

import com.muyuchat.core.agent.contract.AgentEvent
import com.muyuchat.core.agent.contract.AgentEventTypes
import com.muyuchat.core.agent.contract.AgentPauseReason
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.core.engine.AgentTurnTrace
import com.muyuchat.core.engine.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the two properties that make the stop handoff safe to show in a chat:
 *
 * 1. it appears only for a *paused* run (the one state the continue planner accepts), and
 * 2. it can never become part of a later prompt, because its trace kind is `step` and its
 *    `finalSummary` is blank — the projection keeps only `summary` traces with a non-blank summary.
 *
 * The rendered line is also checked for the two affordances the user needs: how far it got, and the
 * explicit "说「继续」" offer. Without those the bubble is noise.
 */
class AgentStopHandoffWriterTest {

    private fun event(
        runId: String = RUN_ID,
        type: String,
        summary: String? = null,
        sequence: Long = 1L
    ): AgentEvent = AgentEvent(
        eventId = "evt-$sequence",
        runId = runId,
        sequence = sequence,
        type = type,
        createdAtMillis = 1_000L,
        summary = summary
    )

    private fun run(
        state: AgentRunState,
        reason: AgentPauseReason = AgentPauseReason.NONE
    ): AgentRun = com.muyuchat.mca.agent.data.AgentTestFixtures.run(
        runId = RUN_ID,
        state = state,
        reason = reason
    )

    private val busyEvents = listOf(
        event(type = AgentEventTypes.MODEL_ATTEMPT_SETTLED, summary = "我先看看工作区", sequence = 1L),
        event(type = AgentEventTypes.TOOL_RESULT, summary = "三个文件", sequence = 2L),
        event(type = AgentEventTypes.MODEL_ATTEMPT_SETTLED, summary = "准备改写报告", sequence = 3L)
    )

    @Test
    fun `a paused run produces a visible handoff`() {
        val message = AgentStopHandoffWriter.messageFor(
            // A user stop is the reason that actually offers "继续"; the fixture default (NONE) is
            // not a state a real PAUSED run can be in, and asking to continue a spent budget would
            // be a promise the runtime cannot keep.
            run = run(AgentRunState.PAUSED, AgentPauseReason.USER_REQUESTED),
            events = busyEvents,
            chatSessionId = SESSION_ID,
            createdAtMillis = 3_000L
        )
        requireNotNull(message)
        assertEquals(Role.ASSISTANT, message.role)
        assertEquals(3_000L, message.createdAt)
        val text = message.content
        // 措辞口径：`replies` 是 MODEL_ATTEMPT_SETTLED 的个数（模型往返），不是 agent_steps 行数。
        // 运行卡的"N 步"读 steps.size，同一次 run 可以是 0 与 2 并存（2026-11-13 真机实测）。
        // 用"模型往返"与成本行同一口径，避免用户拿两个"步"对账。
        assertTrue("must say how far it got: $text", text.contains("模型往返 2 次"))
        assertTrue("must say how many tools: $text", text.contains("1 次工具"))
        assertTrue("must offer the continue affordance: $text", text.contains("继续"))
        assertTrue("must stay one short line, was ${text.length}", text.length <= 200)
    }

    @Test
    fun `a budget pause explains itself and does not promise a continue that cannot work`() {
        val message = AgentStopHandoffWriter.messageFor(
            run = run(AgentRunState.PAUSED, AgentPauseReason.BUDGET_LIMIT),
            events = busyEvents,
            chatSessionId = SESSION_ID
        )
        requireNotNull(message)
        val text = message.content
        // The reason was always on the run and never shown: a task that ran out of budget read as
        // an unexplained stop, which is the reported "永远是 agent 已暂停，看不到原因".
        assertTrue("must name the cause: $text", text.contains("上限"))
        assertFalse("must not offer a resume that cannot work: $text", text.contains("继续"))
    }

    @Test
    fun `the handoff can never enter a later prompt`() {
        val message = AgentStopHandoffWriter.messageFor(
            run = run(AgentRunState.PAUSED),
            events = busyEvents,
            chatSessionId = SESSION_ID
        )
        requireNotNull(message)
        val trace = requireNotNull(message.agentTrace)
        assertEquals("step", trace.kind)
        assertEquals("", trace.finalSummary)
        // The one predicate the projection actually consults.
        assertTrue("a handoff must not be summarisable", !trace.carriesContextSummary)
    }

    @Test
    fun `cancelled runs get no handoff because continue would be refused`() {
        assertNull(
            AgentStopHandoffWriter.messageFor(
                run = run(AgentRunState.CANCELLED),
                events = busyEvents,
                chatSessionId = SESSION_ID
            )
        )
    }

    @Test
    fun `failed and interrupted runs get no handoff`() {
        assertNull(
            AgentStopHandoffWriter.messageFor(
                run = run(AgentRunState.FAILED),
                events = busyEvents,
                chatSessionId = SESSION_ID
            )
        )
        assertNull(
            AgentStopHandoffWriter.messageFor(
                run = run(AgentRunState.INTERRUPTED),
                events = busyEvents,
                chatSessionId = SESSION_ID
            )
        )
    }

    @Test
    fun `a paused run with no visible activity stays silent`() {
        assertNull(
            AgentStopHandoffWriter.messageFor(
                run = run(AgentRunState.PAUSED),
                events = listOf(event(type = AgentEventTypes.RUN_QUEUED)),
                chatSessionId = SESSION_ID
            )
        )
    }

    @Test
    fun `events of another run never describe this run`() {
        val foreign = listOf(
            event(runId = "other", type = AgentEventTypes.MODEL_ATTEMPT_SETTLED, summary = "别人的活", sequence = 1L)
        )
        assertNull(
            AgentStopHandoffWriter.messageFor(
                run = run(AgentRunState.PAUSED),
                events = foreign,
                chatSessionId = SESSION_ID
            )
        )
    }

    @Test
    fun `a blank session has nowhere to write`() {
        assertNull(
            AgentStopHandoffWriter.messageFor(
                run = run(AgentRunState.PAUSED),
                events = busyEvents,
                chatSessionId = null
            )
        )
        assertNull(
            AgentStopHandoffWriter.messageFor(
                run = run(AgentRunState.PAUSED),
                events = busyEvents,
                chatSessionId = "   "
            )
        )
    }

    @Test
    fun `facts are bounded so one huge result cannot crowd out the rest`() {
        val huge = "x".repeat(500)
        val message = AgentStopHandoffWriter.messageFor(
            run = run(AgentRunState.PAUSED),
            events = listOf(
                event(type = AgentEventTypes.MODEL_ATTEMPT_SETTLED, summary = huge, sequence = 1L),
                event(type = AgentEventTypes.TOOL_RESULT, summary = huge, sequence = 2L)
            ),
            chatSessionId = SESSION_ID
        )
        requireNotNull(message)
        assertTrue("the bubble must stay bounded, was ${message.content.length}", message.content.length <= 200)
        assertTrue("a cut fact says so", message.content.contains("…"))
    }

    private companion object {
        const val RUN_ID = "run-1"
        const val SESSION_ID = "session-1"
    }

    @Test
    fun `the reply count is worded as model round trips not as steps`() {
        // 运行卡与交接消息读的是两个不同的计数：
        //   运行卡 `N 步`   → agent_steps 行数（steps.size）
        //   交接 `N 次`     → MODEL_ATTEMPT_SETTLED 个数
        // 同一次 run 可以同时是 0 与 2。若两边都叫"步"，用户对账时会以为数字错了。
        val message = AgentStopHandoffWriter.messageFor(
            run = run(AgentRunState.PAUSED, AgentPauseReason.MODEL_PROTOCOL_ERROR),
            events = busyEvents,
            chatSessionId = SESSION_ID
        )
        requireNotNull(message)
        val text = message.content
        assertTrue(
            "the model attempt count must not be called 步: $text",
            text.contains("模型往返 2 次")
        )
        assertFalse(
            "an attempt count must never be rendered as a step count: $text",
            text.contains("执行了 2 步")
        )
    }

    @Test
    fun `a status-marker summary is never offered as the model intent`() {
        // 2026-11-13 真机：`MODEL_ATTEMPT_SETTLED` 的 summary 是 `terminal=SUCCEEDED` 这种
        // **运行时状态标记**，而 `leftToDo` 曾把它当成"模型想做什么"写进聊天记录，
        // 于是出现「…还差 terminal=SUCCEEDED。」——对用户毫无意义。
        //
        // R199 修法：只接受**不像状态标记**的 summary，否则退回「无」。
        // 这条测试守的就是它（此前只有真机实证、没有单元测试）。
        val message = AgentStopHandoffWriter.messageFor(
            run = run(AgentRunState.PAUSED, AgentPauseReason.USER_REQUESTED),
            events = listOf(event(type = AgentEventTypes.MODEL_ATTEMPT_SETTLED, summary = "terminal=SUCCEEDED")),
            chatSessionId = SESSION_ID
        )
        assertNotNull(message)
        val content = message!!.content
        assertFalse("a wire marker must not reach the chat text: $content", content.contains("terminal="))
        assertTrue("it must fall back to the neutral word instead: $content", content.contains("还差 无"))
    }

    @Test
    fun `other state-marker shapes are also rejected`() {
        // 判据是稳定的键名形态，不靠"这段摘要脏不脏"的模糊猜测。
        for (marker in listOf("attemptOrdinal=2 step=1", "step=3", "epoch=2", "PROTOCOL_INVALID_JSON")) {
            val message = AgentStopHandoffWriter.messageFor(
                run = run(AgentRunState.PAUSED, AgentPauseReason.USER_REQUESTED),
                events = listOf(event(type = AgentEventTypes.MODEL_ATTEMPT_SETTLED, summary = marker)),
                chatSessionId = SESSION_ID
            )
            assertNotNull(message)
            val content = message!!.content
            assertFalse("marker [$marker] leaked into: $content", content.contains("terminal=") || content.contains(marker))
        }
    }

    @Test
    fun `a genuine model reply is still offered as the intent`() {
        // 反向保证：不能因为过滤过狠，把模型真的说的话也吃掉
        // （R175/R178 的清洗尝试就因为判据模糊误伤过正常回答）。
        val reply = "我会先列出目录，再读取配置文件"
        val message = AgentStopHandoffWriter.messageFor(
            run = run(AgentRunState.PAUSED, AgentPauseReason.USER_REQUESTED),
            events = listOf(event(type = AgentEventTypes.MODEL_ATTEMPT_SETTLED, summary = reply)),
            chatSessionId = SESSION_ID
        )
        assertNotNull(message)
        assertTrue("a real reply must survive: ${message!!.content}", message.content.contains(reply))
    }
}
