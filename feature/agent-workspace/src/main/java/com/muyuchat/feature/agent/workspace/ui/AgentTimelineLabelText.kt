package com.muyuchat.feature.agent.workspace.ui

import androidx.annotation.StringRes
import com.muyuchat.feature.agent.workspace.R

/**
 * 时间线行的标签 token → 资源 id。
 *
 * ## 为什么需要这一层
 *
 * `AgentTimelineProjection` 是纯 Kotlin 投影层（没有 `Context`），过去只能把中文标签硬编码进去，
 * 于是英文界面显示中文。现在投影层产出稳定 token（如 `activity_model_started`），
 * 翻译在这里发生。
 *
 * ## 为什么未知 token 返回 0 而不是兜底成 "其他活动"
 *
 * 返回 0 让**调用方**决定怎么降级（通常是回退到投影层仍带的人类语言 `title`）。
 * 若这里直接兜底成"其他活动"，一个拼写错误的 token 会静默显示成错误但"合理"的文字——
 * 那种错比显示原始值更难查。
 */
@StringRes
internal fun agentTimelineLabelRes(token: String?): Int = when (token) {
    // 折叠行：活动标题
    "activity_model_started" -> R.string.agent_timeline_label_activity_model_started
    "activity_model_settled" -> R.string.agent_timeline_label_activity_model_settled
    "activity_protocol_error" -> R.string.agent_timeline_label_activity_protocol_error
    "activity_question_asked" -> R.string.agent_timeline_label_activity_question_asked
    "activity_question_answered" -> R.string.agent_timeline_label_activity_question_answered
    "activity_artifact_committed" -> R.string.agent_timeline_label_activity_artifact_committed
    "activity_budget_paused" -> R.string.agent_timeline_label_activity_budget_paused
    "activity_run_interrupted" -> R.string.agent_timeline_label_activity_run_interrupted
    "activity_run_superseded" -> R.string.agent_timeline_label_activity_run_superseded
    "activity_run_terminal" -> R.string.agent_timeline_label_activity_run_terminal
    "activity_other" -> R.string.agent_timeline_label_activity_other

    // 折叠行：工具活动标题
    "tool_proposed" -> R.string.agent_timeline_label_tool_proposed
    "tool_approval_requested" -> R.string.agent_timeline_label_tool_approval_requested
    "tool_approval_resolved" -> R.string.agent_timeline_label_tool_approval_resolved
    "tool_started" -> R.string.agent_timeline_label_tool_started
    "tool_result" -> R.string.agent_timeline_label_tool_result
    "tool_other" -> R.string.agent_timeline_label_tool_other

    // 展开详情前缀
    "detail_model_started" -> R.string.agent_timeline_label_detail_model_started
    "detail_model_settled" -> R.string.agent_timeline_label_detail_model_settled
    "detail_protocol_error" -> R.string.agent_timeline_label_detail_protocol_error
    "detail_tool_proposed" -> R.string.agent_timeline_label_detail_tool_proposed
    "detail_tool_approval_requested" -> R.string.agent_timeline_label_detail_tool_approval_requested
    "detail_tool_approval_resolved" -> R.string.agent_timeline_label_detail_tool_approval_resolved
    "detail_tool_started" -> R.string.agent_timeline_label_detail_tool_started
    "detail_tool_result" -> R.string.agent_timeline_label_detail_tool_result
    "detail_question_asked" -> R.string.agent_timeline_label_detail_question_asked
    "detail_question_answered" -> R.string.agent_timeline_label_detail_question_answered
    "detail_artifact_committed" -> R.string.agent_timeline_label_detail_artifact_committed
    "detail_budget_paused" -> R.string.agent_timeline_label_detail_budget_paused
    "detail_run_interrupted" -> R.string.agent_timeline_label_detail_run_interrupted
    "detail_run_superseded" -> R.string.agent_timeline_label_detail_run_superseded
    "detail_run_terminal" -> R.string.agent_timeline_label_detail_run_terminal

    "kind_other" -> R.string.agent_timeline_label_kind_other

    // 未知 token：交给调用方回退（见上面的 KDoc）。
    else -> 0
}

/**
 * 一行时间线的可见标题。
 *
 * 优先用 token 翻译；token 为 null 或未登记时回退到投影层带来的 `title`（中文兜底）。
 * 这样**未迁移的调用方行为不变**，已迁移的调用方自动获得本地化标题。
 */
@androidx.compose.runtime.Composable
internal fun agentTimelineRowTitle(
    row: com.muyuchat.feature.agent.workspace.AgentTimelineRow
): String {
    val resId = agentTimelineLabelRes(row.titleToken)
    return if (resId != 0) {
        androidx.compose.ui.res.stringResource(resId)
    } else {
        row.title
    }
}
