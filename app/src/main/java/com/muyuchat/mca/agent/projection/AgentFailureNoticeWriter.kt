package com.muyuchat.mca.agent.projection

import com.muyuchat.core.agent.contract.AgentEvent
import com.muyuchat.core.agent.contract.AgentEventTypes
import com.muyuchat.core.agent.contract.AgentPauseReason
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.core.engine.AgentTurnTrace
import com.muyuchat.core.engine.ChatMessage
import com.muyuchat.core.engine.Role

/**
 * Produces a non-summarizable notice bubble when an Agent run settles without a conclusion
 * ([AgentTurnSummaryWriter]) and without a progress handoff ([AgentStopHandoffWriter]).
 *
 * Without this fallback, failed runs or zero-step pauses disappear when the live run card dismisses,
 * leaving the user's request unanswered with no visible reason. The emitted message always uses
 * [AgentStopHandoffWriter.HANDOFF_KIND] and blank `finalSummary` so it is never fed back into later
 * chat prompts.
 */
internal object AgentFailureNoticeWriter {

    private const val MAX_NOTICE_CHARS = 320
    private const val MAX_DETAIL_CHARS = 200

    fun messageFor(
        run: AgentRun,
        events: List<AgentEvent>,
        chatSessionId: String?,
        createdAtMillis: Long = System.currentTimeMillis()
    ): ChatMessage? {
        if (chatSessionId.isNullOrBlank()) return null
        val headline = when (run.state) {
            AgentRunState.FAILED -> "Agent 任务未能完成"
            AgentRunState.NEEDS_REVIEW -> "Agent 任务需要人工确认"
            AgentRunState.PAUSED -> {
                if (run.reason == AgentPauseReason.USER_REQUESTED) return null
                val mapped = AgentStopReasonText.of(run.reason.name)
                if (mapped.isNotBlank()) "Agent 任务已暂停（$mapped）" else "Agent 任务已暂停"
            }
            else -> return null
        }

        val mine = events.filter { it.runId == run.runId }
        val detail = extractReadableDetail(run, mine)
        val content = buildString {
            append(headline)
            if (!detail.isNullOrBlank()) {
                append("：")
                append(detail)
            } else {
                append("，可点击查看任务详情以排查模型、网络或权限配置。")
            }
        }.take(MAX_NOTICE_CHARS)

        return ChatMessage(
            role = Role.ASSISTANT,
            content = content,
            createdAt = createdAtMillis,
            agentTrace = AgentTurnTrace(
                turnId = run.runId,
                kind = AgentStopHandoffWriter.HANDOFF_KIND,
                finalSummary = ""
            )
        )
    }

    private fun extractReadableDetail(run: AgentRun, events: List<AgentEvent>): String? {
        val candidate = events.asReversed().firstOrNull { event ->
            (event.type == AgentEventTypes.RUN_TERMINAL ||
                event.type == AgentEventTypes.BUDGET_PAUSED ||
                event.type == AgentEventTypes.RUN_INTERRUPTED ||
                event.type == AgentEventTypes.MODEL_ATTEMPT_SETTLED ||
                event.type == AgentEventTypes.PROTOCOL_ERROR) &&
                !event.summary.isNullOrBlank() &&
                !isInternalWireToken(event.summary.orEmpty())
        }?.summary?.trim()
        if (!candidate.isNullOrBlank()) return candidate.take(MAX_DETAIL_CHARS)
        val reason = AgentStopReasonText.of(run.reason.name).trim()
        return reason.takeIf { it.isNotEmpty() }
    }

    private fun isInternalWireToken(summary: String): Boolean {
        val trimmed = summary.trim()
        if (trimmed.isEmpty()) return true
        if (trimmed.startsWith("PROTOCOL_")) return true
        val eq = trimmed.indexOf('=')
        if (eq <= 0) return false
        val key = trimmed.substring(0, eq).trim().lowercase()
        return key in INTERNAL_WIRE_KEYS
    }

    private val INTERNAL_WIRE_KEYS = setOf("terminal", "attemptordinal", "step", "epoch")
}
