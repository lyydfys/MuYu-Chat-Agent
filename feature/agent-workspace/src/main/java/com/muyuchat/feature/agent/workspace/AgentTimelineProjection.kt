package com.muyuchat.feature.agent.workspace

import com.muyuchat.core.agent.contract.AgentEvent
import com.muyuchat.core.agent.contract.AgentEventTypes
import java.util.Locale

/**
 * Timeline projection over the sanitized event stream.
 *
 * Only event summaries are used. No model reasoning or raw provider text is part of the event
 * contract, and this projection never renders streaming deltas. All five tool lifecycle events for
 * one invocation collapse into one row whose state moves proposed -> waiting/approved -> running ->
 * success/denied/cancelled/expired. Repeated identical terminal activity still collapses into one
 * row with a repeat count. Parameters/errors are available through the bounded expanded details,
 * with argument fields deliberately omitted.
 */

private val HIDDEN_EVENT_TYPES = setOf(
    AgentEventTypes.TASK_CREATED,
    AgentEventTypes.RUN_QUEUED,
    AgentEventTypes.RUN_STATE_CHANGED
)

private val TOOL_EVENT_TYPES = setOf(
    AgentEventTypes.TOOL_PROPOSED,
    AgentEventTypes.TOOL_APPROVAL_REQUESTED,
    AgentEventTypes.TOOL_APPROVAL_RESOLVED,
    AgentEventTypes.TOOL_STARTED,
    AgentEventTypes.TOOL_RESULT
)

private val FAILURE_MARKERS = listOf(
    "failed", "denied", "unknown", "error:", "失败", "拒绝", "错误", "未知"
)

private const val MAX_DETAIL_LINES = 10
private const val MAX_DETAIL_CHARS = 800
private const val MAX_PREVIEW_CHARS = 160
private const val MAX_FINAL_ANSWER_CHARS = 8_192
private const val HINT_SCAN_EVENTS = 40

internal enum class AgentTimelineHint { NONE, MCP_OFFLINE, SKILL_MISSING_TOOL }

/**
 * Forward-compatible status hint derived from a bounded safe summary. V1 has no dedicated
 * MCP/skill event type; when K12/K13 land a typed event, only this function changes.
 */
internal fun detectTimelineHint(events: List<AgentEvent>): AgentTimelineHint {
    val recent = events.takeLast(HINT_SCAN_EVENTS).asReversed()
    for (event in recent) {
        if (event.type !in TOOL_EVENT_TYPES) continue
        val summary = event.summary?.uppercase(Locale.ROOT) ?: continue
        if (summary.contains("MCP_OFFLINE")) return AgentTimelineHint.MCP_OFFLINE
        if (summary.contains("SKILL_MISSING_TOOL") ||
            (summary.contains("SKILL") && summary.contains("TOOL_NOT_FOUND"))
        ) {
            return AgentTimelineHint.SKILL_MISSING_TOOL
        }
    }
    return AgentTimelineHint.NONE
}

/**
 * 轨迹里会出现的中文提示句（截断 / 参数省略 / 摘要不可解析 / 还有 N 条）。
 *
 * 投影层没有 `Context`，所以这些句子由渲染层翻译后传进来；默认值保持中文兜底。
 */
internal data class AgentTimelineNotes(
    val truncated: String = "…（内容已截断）",
    val argsOmitted: String = "参数已省略（不展示原始参数）",
    val summaryUnparsable: String = "摘要不可解析（原始内容未展示）",
    /**
     * 模型往返两段事件的正文：它们的 `summary` 是 wire 值（`attemptOrdinal=1 step=0`、
     * `terminal=SUCCEEDED`），不是给用户看的。真机 2026-11-13 在任务详情页原样显示过。
     */
    val modelAttemptStarted: String = "模型开始",
    val modelAttemptSettled: String = "模型回复完成",
    val moreActivities: (Int) -> String = { "…（还有 $it 条活动未展开）" }
)

/** Final answer text is the safe summary of the latest terminal event, bounded for display. */
internal fun extractFinalAnswer(events: List<AgentEvent>): String? {
    val terminal = events.asReversed().firstOrNull {
        it.type == AgentEventTypes.RUN_TERMINAL && !it.summary.isNullOrBlank()
    } ?: return null
    val text = terminal.summary?.trim().orEmpty()
    if (text.isEmpty()) return null
    return if (text.length <= MAX_FINAL_ANSWER_CHARS) text else text.take(MAX_FINAL_ANSWER_CHARS) + "\n…（内容已截断）"
}

internal fun projectTimeline(
    events: List<AgentEvent>,
    expandedRowKeys: Set<String>,
    notes: AgentTimelineNotes = AgentTimelineNotes()
): List<AgentTimelineRow> {
    val visible = events.filter { it.type !in HIDDEN_EVENT_TYPES }.sortedBy { it.sequence }
    if (visible.isEmpty()) return emptyList()

    val activities = mutableListOf<TimelineActivity>()
    for (event in visible) {
        val current = activities.lastOrNull()
        if (current != null && current.canAbsorb(event)) {
            current.absorb(event)
        } else {
            activities += TimelineActivity(event)
        }
    }

    val rows = mutableListOf<TimelineRowDraft>()
    for (activity in activities) {
        val row = activity.toDraft(notes)
        val previous = rows.lastOrNull()
        if (previous != null && previous.canMerge(row)) {
            rows[rows.lastIndex] = previous.merge(row)
        } else {
            rows += row
        }
    }
    return rows.map { it.toUi(expandedRowKeys) }
}

/**
 * One contiguous activity. Tool events only absorb a later phase of the same invocation; a second
 * terminal result without a shared invocation id becomes its own row and is then collapsed by the
 * repeat-count merge, never shown as a second lifecycle terminal.
 */
private class TimelineActivity(first: AgentEvent) {
    val events = mutableListOf(first)
    private val toolActivity = first.type in TOOL_EVENT_TYPES
    private var toolKey: String? = null
    private var invocationKey: String? = null
    private var state: AgentToolLifecycleState = AgentToolLifecycleState.UNKNOWN
    private var source: AgentToolSourceUi = AgentToolSourceUi.unknown()

    init {
        if (toolActivity) {
            val parsed = parseToolLifecycleEvent(first)
            toolKey = parsed.toolKey
            invocationKey = eventInvocationKey(first, parsed)
            state = parsed.state
            source = parsed.source
        }
    }

    fun canAbsorb(next: AgentEvent): Boolean {
        if (!toolActivity || next.type !in TOOL_EVENT_TYPES) return false
        val parsed = parseToolLifecycleEvent(next)
        val nextInvocation = eventInvocationKey(next, parsed)
        val sameInvocation = invocationKey != null && nextInvocation == invocationKey
        val sameTool = toolKey != null && parsed.toolKey != null && toolKey == parsed.toolKey
        val sameUnknownText = toolKey == null && parsed.toolKey == null &&
            events.last().summary == next.summary
        if (!sameInvocation && !sameTool && !sameUnknownText) return false

        val nextState = parsed.state
        if (nextState.rank > state.rank) return true
        if (nextState.terminal && state.terminal) return sameInvocation
        return sameInvocation
    }

    fun absorb(next: AgentEvent) {
        val parsed = parseToolLifecycleEvent(next)
        val nextState = parsed.state
        if (nextState.rank > state.rank) {
            state = nextState
        } else if (nextState.terminal && state.terminal &&
            nextState.terminalPriority > state.terminalPriority
        ) {
            state = nextState
        }
        if (toolKey == null) toolKey = parsed.toolKey
        if (invocationKey == null) invocationKey = eventInvocationKey(next, parsed)
        if (parsed.source.kind != AgentToolSourceKind.UNKNOWN) source = parsed.source
        events += next
    }

    fun toDraft(notes: AgentTimelineNotes): TimelineRowDraft {
        val first = events.first()
        val parsedEvents = if (toolActivity) events.map(::parseToolLifecycleEvent) else emptyList()
        val toolSource = source
        // `model.*` / `protocol.*` 的 summary 是 wire 值（`attemptOrdinal=1 step=0`、
        // `terminal=SUCCEEDED`、`PROTOCOL_INVALID_JSON`）——真机在详情页「轨迹」tab 原样显示过。
        // 这里按**事件类型**改写，不靠"这段摘要脏不脏"的模糊判断；判据是稳定枚举，
        // 所以历史脏数据也被一并拦住。
        //
        // 注意这是本文件的**第二条**渲染路径（第一条是 `timelineLines` 的 `events.map`，
        // R196 修的是那条；详情页走这条 `TimelineActivity.toDraft`）。
        val typedSummary = when {
            first.type == AgentEventTypes.MODEL_ATTEMPT_STARTED -> notes.modelAttemptStarted
            first.type == AgentEventTypes.MODEL_ATTEMPT_SETTLED -> notes.modelAttemptSettled
            first.type == AgentEventTypes.PROTOCOL_ERROR || first.type.startsWith("protocol.") ->
                eventTypeLabel(first.type)
            else -> null
        }
        val summary = typedSummary ?: parsedEvents.asReversed()
            .firstNotNullOfOrNull { it.summary }
            ?.let(::previewText)
            ?: if (!toolActivity) previewText(first.summary) else null
        val kind = when {
            !toolActivity -> timelineKind(first.type)
            events.any {
                it.type == AgentEventTypes.TOOL_STARTED || it.type == AgentEventTypes.TOOL_RESULT
            } -> AgentTimelineKind.TOOL
            first.type == AgentEventTypes.TOOL_APPROVAL_REQUESTED ||
                first.type == AgentEventTypes.TOOL_APPROVAL_RESOLVED -> AgentTimelineKind.APPROVAL
            else -> AgentTimelineKind.TOOL
        }
        // 工具行用 toolKey 作为稳定标识（它就是工具名，渲染层另有本地化名）；
        // 其它行用事件类型 token。两者都不含人类语言，翻译留给渲染层。
        val titleToken = if (toolActivity) toolFallbackToken(first.type) else activityToken(first.type)
        return TimelineRowDraft(
            key = first.eventId,
            kind = kind,
            titleToken = titleToken,
            tone = if (toolActivity) toolStateTone(state) else eventTone(first.type, first.summary),
            title = if (toolActivity) {
                toolKey ?: toolFallbackTitle(first.type)
            } else {
                activityTitle(first.type)
            },
            summary = summary,
            timeText = formatClockTime(first.createdAtMillis),
            eventIds = events.map { it.eventId },
            details = buildDetails(events, toolActivity, notes),
            repeatCount = 1,
            toolKey = toolKey,
            toolState = if (toolActivity) state else null,
            source = if (toolActivity) toolSource else null
        )
    }
}

private fun eventInvocationKey(event: AgentEvent, parsed: AgentToolLifecycleEvent): String? =
    event.causationId?.trim()?.takeIf { it.isNotEmpty() } ?: parsed.invocationId

private fun buildDetails(
    events: List<AgentEvent>,
    toolActivity: Boolean,
    notes: AgentTimelineNotes
): List<String> {
    val lines = events.map { event ->
        val label = eventTypeLabel(event.type)
        val safeSummary = if (toolActivity && event.type in TOOL_EVENT_TYPES) {
            val parsed = parseToolLifecycleEvent(event)
            when {
                parsed.summary != null -> parsed.summary
                parsed.argumentsOmitted -> notes.argsOmitted
                parsed.malformedSummary -> notes.summaryUnparsable
                else -> null
            }
        } else {
            // `model.*` 与 `protocol.*` 的 summary 是 wire 值（真机详情页显示过
            // `attemptOrdinal=1 step=0` / `terminal=SUCCEEDED` / `PROTOCOL_INVALID_JSON`）。
            // 与 `feature:chat` 的 `agentStepBodyText` 同一口径：按**事件类型**改写，
            // 不靠"这段摘要脏不脏"的模糊判断，因此历史脏数据也一并拦住。
            when {
                event.type == AgentEventTypes.MODEL_ATTEMPT_STARTED -> notes.modelAttemptStarted
                event.type == AgentEventTypes.MODEL_ATTEMPT_SETTLED -> notes.modelAttemptSettled
                event.type == AgentEventTypes.PROTOCOL_ERROR || event.type.startsWith("protocol.") ->
                    eventTypeLabel(event.type)
                else -> boundedText(event.summary, MAX_DETAIL_CHARS, "\n" + notes.truncated)
            }
        }
        val prefix = "#${event.sequence} · ${formatClockTime(event.createdAtMillis)} · $label"
        if (safeSummary == null) prefix else "$prefix\n$safeSummary"
    }
    if (lines.size <= MAX_DETAIL_LINES) return lines
    return lines.take(MAX_DETAIL_LINES) + notes.moreActivities(lines.size - MAX_DETAIL_LINES)
}

private fun timelineKind(type: String): AgentTimelineKind = when {
    type == AgentEventTypes.TOOL_APPROVAL_REQUESTED || type == AgentEventTypes.TOOL_APPROVAL_RESOLVED ->
        AgentTimelineKind.APPROVAL
    type in TOOL_EVENT_TYPES -> AgentTimelineKind.TOOL
    type == AgentEventTypes.MODEL_ATTEMPT_STARTED || type == AgentEventTypes.MODEL_ATTEMPT_SETTLED ->
        AgentTimelineKind.MODEL
    type == AgentEventTypes.QUESTION_ASKED || type == AgentEventTypes.QUESTION_ANSWERED ->
        AgentTimelineKind.QUESTION
    type == AgentEventTypes.ARTIFACT_COMMITTED -> AgentTimelineKind.ARTIFACT
    type == AgentEventTypes.BUDGET_PAUSED -> AgentTimelineKind.BUDGET
    type == AgentEventTypes.PROTOCOL_ERROR -> AgentTimelineKind.ERROR
    type == AgentEventTypes.RUN_INTERRUPTED || type == AgentEventTypes.RUN_SUPERSEDED ||
        type == AgentEventTypes.RUN_TERMINAL -> AgentTimelineKind.RUN
    else -> AgentTimelineKind.OTHER
}

/**
 * 工具活动标题的 **token**（`tool_proposed` 等）。
 *
 * 投影层没有 `Context`，所以这里只能产出 token；翻译在渲染层（`values/values-en` 的
 * `agent_timeline_label_tool_*`）。[toolFallbackTitle] 保留中文兜底，供尚未迁移的调用方使用。
 */
private fun toolFallbackToken(type: String): String = when (type) {
    AgentEventTypes.TOOL_PROPOSED -> "tool_proposed"
    AgentEventTypes.TOOL_APPROVAL_REQUESTED -> "tool_approval_requested"
    AgentEventTypes.TOOL_APPROVAL_RESOLVED -> "tool_approval_resolved"
    AgentEventTypes.TOOL_STARTED -> "tool_started"
    AgentEventTypes.TOOL_RESULT -> "tool_result"
    else -> "tool_other"
}

private fun toolFallbackTitle(type: String): String = when (type) {
    AgentEventTypes.TOOL_PROPOSED -> "准备工具调用"
    AgentEventTypes.TOOL_APPROVAL_REQUESTED -> "请求工具授权"
    AgentEventTypes.TOOL_APPROVAL_RESOLVED -> "授权已处理"
    AgentEventTypes.TOOL_STARTED -> "工具调用"
    AgentEventTypes.TOOL_RESULT -> "工具结果"
    else -> "工具活动"
}

/** 活动标题的 token；与 [activityTitle] 一一对应。 */
private fun activityToken(type: String): String = when (type) {
    AgentEventTypes.MODEL_ATTEMPT_STARTED -> "activity_model_started"
    AgentEventTypes.MODEL_ATTEMPT_SETTLED -> "activity_model_settled"
    AgentEventTypes.PROTOCOL_ERROR -> "activity_protocol_error"
    AgentEventTypes.QUESTION_ASKED -> "activity_question_asked"
    AgentEventTypes.QUESTION_ANSWERED -> "activity_question_answered"
    AgentEventTypes.ARTIFACT_COMMITTED -> "activity_artifact_committed"
    AgentEventTypes.BUDGET_PAUSED -> "activity_budget_paused"
    AgentEventTypes.RUN_INTERRUPTED -> "activity_run_interrupted"
    AgentEventTypes.RUN_SUPERSEDED -> "activity_run_superseded"
    AgentEventTypes.RUN_TERMINAL -> "activity_run_terminal"
    else -> "activity_other"
}

private fun activityTitle(type: String): String = when (type) {
    AgentEventTypes.MODEL_ATTEMPT_STARTED -> "模型生成"
    AgentEventTypes.MODEL_ATTEMPT_SETTLED -> "模型回复完成"
    AgentEventTypes.PROTOCOL_ERROR -> "协议错误"
    AgentEventTypes.QUESTION_ASKED -> "向你提问"
    AgentEventTypes.QUESTION_ANSWERED -> "问题已回答"
    AgentEventTypes.ARTIFACT_COMMITTED -> "产物已保存"
    AgentEventTypes.BUDGET_PAUSED -> "运行达到上限"
    AgentEventTypes.RUN_INTERRUPTED -> "运行中断"
    AgentEventTypes.RUN_SUPERSEDED -> "运行被继续运行替代"
    AgentEventTypes.RUN_TERMINAL -> "运行结束"
    else -> "运行活动"
}

private fun previewText(rawSummary: String?): String? {
    val firstLine = rawSummary?.lineSequence()
        ?.firstOrNull { it.isNotBlank() }
        ?.trim()
        ?: return null
    if (firstLine.isEmpty()) return null
    return if (firstLine.length <= MAX_PREVIEW_CHARS) firstLine else firstLine.take(MAX_PREVIEW_CHARS) + "…"
}

private fun toolStateTone(state: AgentToolLifecycleState): AgentStatusTone = when (state) {
    AgentToolLifecycleState.PROPOSED,
    AgentToolLifecycleState.APPROVED,
    AgentToolLifecycleState.UNKNOWN -> AgentStatusTone.NEUTRAL
    AgentToolLifecycleState.WAITING_APPROVAL,
    AgentToolLifecycleState.CANCELLED,
    AgentToolLifecycleState.NOT_EXECUTED,
    AgentToolLifecycleState.EXPIRED -> AgentStatusTone.WARNING
    AgentToolLifecycleState.RUNNING -> AgentStatusTone.ACTIVE
    AgentToolLifecycleState.SUCCEEDED -> AgentStatusTone.SUCCESS
    AgentToolLifecycleState.FAILED,
    AgentToolLifecycleState.DENIED -> AgentStatusTone.ERROR
}

private fun eventTone(type: String, summary: String?): AgentStatusTone {
    val normalized = summary?.lowercase(Locale.ROOT).orEmpty()
    val failure = FAILURE_MARKERS.any { normalized.contains(it) }
    return when {
        type == AgentEventTypes.PROTOCOL_ERROR -> AgentStatusTone.ERROR
        type == AgentEventTypes.RUN_INTERRUPTED || type == AgentEventTypes.BUDGET_PAUSED ->
            AgentStatusTone.WARNING
        type == AgentEventTypes.ARTIFACT_COMMITTED -> AgentStatusTone.SUCCESS
        type == AgentEventTypes.MODEL_ATTEMPT_STARTED || type == AgentEventTypes.QUESTION_ASKED ->
            AgentStatusTone.ACTIVE
        type == AgentEventTypes.RUN_TERMINAL && failure -> AgentStatusTone.ERROR
        else -> AgentStatusTone.NEUTRAL
    }
}

private fun toneRank(tone: AgentStatusTone): Int = when (tone) {
    AgentStatusTone.NEUTRAL -> 0
    AgentStatusTone.SUCCESS -> 1
    AgentStatusTone.ACTIVE -> 2
    AgentStatusTone.WARNING -> 3
    AgentStatusTone.ERROR -> 4
}

private fun eventTypeLabel(type: String): String = when (type) {
    AgentEventTypes.MODEL_ATTEMPT_STARTED -> "模型开始"
    AgentEventTypes.MODEL_ATTEMPT_SETTLED -> "模型结束"
    AgentEventTypes.PROTOCOL_ERROR -> "协议错误"
    AgentEventTypes.TOOL_PROPOSED -> "工具提案"
    AgentEventTypes.TOOL_APPROVAL_REQUESTED -> "申请授权"
    AgentEventTypes.TOOL_APPROVAL_RESOLVED -> "授权结果"
    AgentEventTypes.TOOL_STARTED -> "工具开始"
    AgentEventTypes.TOOL_RESULT -> "工具结果"
    AgentEventTypes.QUESTION_ASKED -> "模型提问"
    AgentEventTypes.QUESTION_ANSWERED -> "用户回答"
    AgentEventTypes.ARTIFACT_COMMITTED -> "产物提交"
    AgentEventTypes.BUDGET_PAUSED -> "预算暂停"
    AgentEventTypes.RUN_INTERRUPTED -> "运行中断"
    AgentEventTypes.RUN_SUPERSEDED -> "运行替代"
    AgentEventTypes.RUN_TERMINAL -> "运行终态"
    else -> type
}

private data class TimelineRowDraft(
    val key: String,
    val kind: AgentTimelineKind,
    val tone: AgentStatusTone,
    val title: String,
    /** 稳定标签 token；[title] 是中文兜底，token 供渲染层翻译。 */
    val titleToken: String,
    val summary: String?,
    val timeText: String,
    val eventIds: List<String>,
    val details: List<String>,
    val repeatCount: Int,
    val toolKey: String?,
    val toolState: AgentToolLifecycleState?,
    val source: AgentToolSourceUi?
) {
    fun canMerge(next: TimelineRowDraft): Boolean {
        if (kind != next.kind || title != next.title) return false
        if (kind == AgentTimelineKind.TOOL || kind == AgentTimelineKind.APPROVAL) {
            if (toolState != next.toolState) return false
            if (toolKey != next.toolKey) return false
            if (source?.kind != next.source?.kind) return false
            if (source?.label != next.source?.label) return false
            // Without a stable tool key, only an exactly repeated summary may collapse; otherwise
            // two different unknown tools would be misrepresented as one repeated activity.
            if (toolKey == null && summary != next.summary) return false
        }
        return true
    }

    fun merge(next: TimelineRowDraft): TimelineRowDraft = copy(
        tone = if (toneRank(next.tone) > toneRank(tone)) next.tone else tone,
        summary = summary ?: next.summary,
        eventIds = eventIds + next.eventIds,
        details = (details + next.details).take(MAX_DETAIL_LINES + 1),
        repeatCount = repeatCount + next.repeatCount
    )

    fun toUi(expandedRowKeys: Set<String>): AgentTimelineRow = AgentTimelineRow(
        key = key,
        kind = kind,
        tone = tone,
        title = title,
        titleToken = titleToken,
        summary = summary,
        timeText = timeText,
        eventIds = eventIds,
        details = details,
        repeatCount = repeatCount,
        expandable = eventIds.size > 1 || details.size > 1 || (summary?.length ?: 0) > 80,
        expanded = key in expandedRowKeys,
        toolKey = toolKey,
        toolState = toolState,
        source = source
    )
}
