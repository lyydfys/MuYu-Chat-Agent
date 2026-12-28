package com.muyuchat.mca.agent.projection

import com.muyuchat.core.agent.contract.AgentEvent
import com.muyuchat.core.agent.contract.AgentEventTypes
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.core.engine.AgentTurnTrace
import com.muyuchat.core.engine.ChatMessage
import com.muyuchat.core.engine.Role

/**
 * Turns a *paused* Agent run into the one-line wrap-up the chat shows after the user presses stop.
 *
 * ## Why this exists separately from [AgentTurnSummaryWriter]
 *
 * That writer is SUCCEEDED-only on purpose: a failed or cancelled run's transcript ends in an error,
 * so replaying its last text as a "conclusion" would teach the model that an aborted attempt was the
 * answer. A **paused** run differs in kind — it did not fail, it stopped because the user said stop,
 * and the contract names exactly one continuable state: `AgentRunState.PAUSED` (the continue planner
 * refuses every other state). The two writers answer two different questions:
 *  - succeeded → *what did it conclude?* → a summary that may re-enter later prompts
 *  - paused → *where did it stop, and can I say continue?* → a handoff that must **not** re-enter
 *    the prompt as a conclusion
 *
 * ## Why it reads events instead of a transcript
 *
 * The runtime's `AgentTranscriptEntry` list is in-memory: it exists while the loop runs and is not
 * persisted. By the time this sink is called the run is already settled, so a durable reader can
 * only see the journal's `AgentEvent`s. [buildHandoff] is therefore not reused directly (it takes a
 * transcript); the same three facts are derived from the event stream, which is what the journal
 * actually keeps. [AgentStopHandoffSummary]'s shape and budgets are honoured so the chat line stays
 * one short line.
 *
 * ## Why the handoff never enters the model context
 *
 * Its `AgentTurnTrace.kind` is `"step"`, not `AgentTurnTrace.SUMMARY`, and `finalSummary` is blank.
 * The projection (`ChatContextComposer.agentContextProjection()`) keeps only `summary` traces with a
 * non-blank `finalSummary` and drops every other agent-tagged message, so this bubble is visible to
 * the user but invisible to the next prompt. Deliberate: "执行了 3 步 / 调用 2 次工具" is bookkeeping
 * about an interrupted attempt; feeding it forward would bias the resumed turn toward believing the
 * work was done.
 */
internal object AgentStopHandoffWriter {

    /** Wire value for "an agent turn that is visible but is not a conclusion". */
    const val HANDOFF_KIND: String = "step"

    /** Same user-facing budget as the core handoff renderer; the bubble is never a report. */
    private const val MAX_RENDERED_CHARS = 200

    /** Per-fact cap so one huge tool summary cannot crowd out the other facts. */
    private const val FACT_MAX_CHARS = 120

    /** Rendered when a fact has no value. Matches `AGENT_STOP_HANDOFF_NONE`. */
    /**
     * 这条 summary 是否是**运行时状态标记**而不是模型说的话。
     *
     * 判据只看稳定的字段名形态：`terminal=…` / `attemptOrdinal=…` / `step=…` / `epoch=…`，
     * 以及 `PROTOCOL_*` 错误码。它们都是 wire 值，写进聊天记录对用户没有意义。
     */
    private fun isStatusMarkerSummary(summary: String): Boolean {
        val trimmed = summary.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed.startsWith("PROTOCOL_")) return true
        val eq = trimmed.indexOf('=')
        if (eq <= 0) return false
        return trimmed.substring(0, eq).trim().lowercase() in STATUS_MARKER_KEYS
    }

    /** 状态标记的键名（小写）。 */
    private val STATUS_MARKER_KEYS = setOf("terminal", "attemptordinal", "step", "epoch")

    private const val NONE = "无"

    /**
     * Pause reasons a "继续" reply can actually resume.
     *
     * A user stop and a foreground restriction are recoverable by acting; a spent budget or a
     * protocol error is not, and telling the user to say "继续" there would be false.
     */
    private val RESUMABLE = setOf(
        com.muyuchat.core.agent.contract.AgentPauseReason.USER_REQUESTED,
        com.muyuchat.core.agent.contract.AgentPauseReason.FOREGROUND_SERVICE_UNAVAILABLE,
        com.muyuchat.core.agent.contract.AgentPauseReason.RESOURCE_BUSY
    )

    /**
     * Returns the handoff message for a paused [run], or `null` when nothing may be written.
     *
     * Rejects, in order, each for its own reason:
     *  - blank session — a message with nowhere to live is an orphan;
     *  - any state other than [AgentRunState.PAUSED] — only a user stop is continuable. Offering
     *    "say continue" on a CANCELLED run would be a lie: the planner refuses it;
     *  - no visible activity — a paused run with neither a model reply nor a tool result has nothing
     *    honest to say, so it stays silent rather than emitting a filler line.
     */
    fun messageFor(
        run: AgentRun,
        events: List<AgentEvent>,
        chatSessionId: String?,
        createdAtMillis: Long = System.currentTimeMillis()
    ): ChatMessage? {
        if (chatSessionId.isNullOrBlank()) return null
        if (run.state != AgentRunState.PAUSED) return null

        // Only this run's events describe this run.
        val mine = events.filter { it.runId == run.runId }
        val replies = mine.count { it.type == AgentEventTypes.MODEL_ATTEMPT_SETTLED }
        val toolCalls = mine.count { it.type == AgentEventTypes.TOOL_RESULT }
        if (replies == 0 && toolCalls == 0) return null

        val sawWhat = mine.asReversed()
            .firstOrNull { it.type == AgentEventTypes.TOOL_RESULT && !it.summary.isNullOrBlank() }
            ?.summary
            ?.let(::bounded)
            ?: NONE
        // What is still owed: the last text the model produced is the best available statement of
        // intent, because nothing after it settled the step.
        // `MODEL_ATTEMPT_SETTLED` 的 summary 是**运行时状态标记**（`terminal=SUCCEEDED` 这类
        // wire 值），不是"模型想做什么"。真机 2026-11-13 因此写出过
        // 「…还差 terminal=SUCCEEDED。」——一句对用户毫无意义的话。
        // 只接受**不像状态标记**的 summary，否则退回 NONE（"无"）。
        val leftToDo = mine.asReversed()
            .firstOrNull { event ->
                event.type == AgentEventTypes.MODEL_ATTEMPT_SETTLED &&
                    !event.summary.isNullOrBlank() &&
                    !isStatusMarkerSummary(event.summary.orEmpty())
            }
            ?.summary
            ?.let(::bounded)
            ?: NONE

        val rendered = buildString {
            // `replies` 是 `MODEL_ATTEMPT_SETTLED` 的个数，即**模型往返次数**，不是 `agent_steps`
            // 的行数。运行卡上的"N 步"读的是 `steps.size`，两者对同一次 run 可以是 0 与 2。
            // 这里若沿用"步"，用户拿它和运行卡对账就会以为数字错了（2026-11-13 Round 152 真机：
            // 卡片 `0 步`、交接 `执行了 2 步`）。改用成本行已有的"模型往返"口径。
            append("已停止：模型往返 ")
            append(replies)
            append(" 次 / 调用 ")
            append(toolCalls)
            append(" 次工具。")
            // The typed reason was always on the run and never surfaced: a PAUSED run was described
            // to the user as if they had pressed stop, even when the runtime paused it for
            // BUDGET_LIMIT or MODEL_PROTOCOL_ERROR. That is exactly what made a failed task read as
            // "打开 QQ 永远是失败的，也看不到具体原因".
            val detailedL2Msg = if (run.reason == com.muyuchat.core.agent.contract.AgentPauseReason.UNKNOWN) {
                mine.asReversed()
                    .firstOrNull { it.type == "route.direct_l2" && it.summary?.contains("msg=") == true }
                    ?.summary
                    ?.substringAfter("msg=")
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let(::bounded)
            } else {
                null
            }
            val reasonText = detailedL2Msg ?: AgentStopReasonText.of(run.reason.name).takeIf { it.isNotBlank() }
            reasonText?.let {
                append("原因：")
                append(it.trimEnd('。'))
                append("。")
            }
            append("看到 ")
            append(sawWhat)
            append("；还差 ")
            append(leftToDo)
            // "说继续" is true only when the pause is resumable. A budget or protocol pause cannot be
            // continued by asking again, so promising it would send the user into a dead end.
            append(if (run.reason in RESUMABLE) "。说「继续」我可以接着做。" else "。")
        }.take(MAX_RENDERED_CHARS)

        return ChatMessage(
            role = Role.ASSISTANT,
            content = rendered,
            createdAt = createdAtMillis,
            agentTrace = AgentTurnTrace(
                turnId = run.runId,
                kind = HANDOFF_KIND,
                // Deliberately blank: this turn may not enter a later prompt. The text lives in
                // `content` for the user only.
                finalSummary = ""
            )
        )
    }

    private fun bounded(text: String): String? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        return if (trimmed.length <= FACT_MAX_CHARS) trimmed else trimmed.take(FACT_MAX_CHARS) + "…"
    }
}
