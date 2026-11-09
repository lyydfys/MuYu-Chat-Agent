package com.muyuchat.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.engine.AgentTurnTrace

/**
 * One agent turn, rendered inside the chat transcript.
 *
 * The chat thread and the agent loop are the same conversation: asking the agent to "tidy up what we
 * just wrote" only works if the agent's work appears where that conversation lives. This component is
 * what the user sees of that work — a summary line, labelled as agent output so it is never mistaken
 * for the character speaking.
 *
 * ## Collapsed by default, expandable on demand
 *
 * The summary is the answer; the step timeline is the evidence. Showing twenty tool rows inline by
 * default would bury the conversation, so the timeline is behind an explicit "expand" affordance and
 * is loaded **only when tapped** (one query per expanded turn, not per message).
 *
 * ## Context isolation (unchanged, and load-bearing)
 *
 * The expanded rows are Composable state and are **never written into a `ChatMessage`**.
 * `ChatContextComposer.agentContextProjection()` keeps exactly one agent turn per run — the
 * `kind == "summary"` message with a non-blank `finalSummary` — and drops every other agent-tagged
 * message. Putting a step row into the transcript would re-teach the model the twenty tool results
 * that projection exists to exclude, which is the whole point of the isolation.
 */
@Composable
internal fun AgentTraceBubble(
    trace: AgentTurnTrace,
    content: String,
    modifier: Modifier = Modifier,
    traceLoader: ChatAgentTraceLoader = ChatAgentTraceLoader.Unavailable,
    interaction: ChatAgentInteractionUi? = null,
    onAnswerQuestion: (runId: String, revision: Long, questionId: String, answer: String) -> Unit =
        { _, _, _, _ -> },
    onResolveApproval: (runId: String, revision: Long, approvalId: String, allow: Boolean) -> Unit =
        { _, _, _, _ -> }
) {
    val accent = MaterialTheme.colorScheme.primary
    var expanded by remember(trace.turnId) { mutableStateOf(false) }
    // Loaded once per expansion; `remember` keyed by run id so a re-expansion does not re-query
    // while the same turn is on screen.
    var loaded by remember(trace.turnId) { mutableStateOf<ChatAgentTraceUi?>(null) }
    var loading by remember(trace.turnId) { mutableStateOf(false) }
    val canExpand = traceLoader !== ChatAgentTraceLoader.Unavailable

    if (expanded && loaded == null && !loading) {
        loading = true
        LaunchedEffect(trace.turnId) {
            loaded = traceLoader.load(trace.turnId)
            loading = false
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .background(
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.30f),
                RoundedCornerShape(14.dp)
            )
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = McaIcons.Build,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = agentTraceLabel(trace.kind),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = accent
            )
            Spacer0()
            Text(
                text = trace.turnId.take(8),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (canExpand) {
                androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                Text(
                    text = if (expanded) "收起轨迹" else "查看轨迹",
                    modifier = Modifier
                        .clickable { expanded = !expanded }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = accent
                )
            }
        }
        HorizontalDivider(thickness = McaHairline.Width, color = McaHairline.default())
        // The summary is the only thing the model ever sees of this turn, so it is also the thing the
        // user must be able to read without opening the task.
        val body = content.ifBlank { trace.finalSummary }
        Text(
            text = body.ifBlank { "Agent 本轮没有产出可读的结论。" },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        if (expanded) {
            AgentTurnTimeline(loaded = loaded, loading = loading)
        }
        // The run is waiting on the user: this is the one thing that must not be hidden behind an
        // expand, because nothing else in the conversation can make progress until it is answered.
        interaction?.question?.let { question ->
            AgentQuestionPrompt(
                question = question,
                onAnswer = { answer ->
                    onAnswerQuestion(trace.turnId, interaction.expectedRunRevision, question.questionId, answer)
                }
            )
        }
        interaction?.approval?.let { approval ->
            AgentApprovalPrompt(
                approval = approval,
                onDecide = { allow ->
                    onResolveApproval(trace.turnId, interaction.expectedRunRevision, approval.approvalId, allow)
                }
            )
        }
    }
}

/**
 * The run's clarification question, answered in place.
 *
 * Options are offered as one-tap answers when the model supplied them (the contract caps it at
 * three), and a free-text field is always present because a model that asked in prose may not have
 * enumerated the acceptable answers.
 */
@Composable
private fun AgentQuestionPrompt(
    question: ChatAgentQuestionUi,
    onAnswer: (String) -> Unit
) {
    var draft by remember(question.questionId) { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "Agent 需要你的答复",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            text = question.text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface
        )
        question.options.forEach { option ->
            Text(
                text = option,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onAnswer(option) }
                    .padding(vertical = 6.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
        BasicTextField(
            value = draft,
            onValueChange = { draft = it },
            textStyle = MaterialTheme.typography.bodySmall.copy(
                color = MaterialTheme.colorScheme.onSurface
            ),
            modifier = Modifier.fillMaxWidth(),
            decorationBox = { inner ->
                if (draft.isEmpty()) {
                    Text(
                        text = "输入答复…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                inner()
            }
        )
        Text(
            text = "发送答复",
            modifier = Modifier
                .clickable(enabled = draft.isNotBlank()) { onAnswer(draft.trim()) }
                .padding(vertical = 6.dp),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = if (draft.isNotBlank()) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
    }
}

/**
 * The run's pending one-shot approval.
 *
 * Shows only what a decision needs: the action, the targets it will touch, and whether it overwrites.
 * Approving is one-shot and bound to the exact frozen invocation, so this is a yes/no, not a
 * configuration step.
 */
@Composable
private fun AgentApprovalPrompt(
    approval: ChatAgentApprovalUi,
    onDecide: (Boolean) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = "Agent 请求授权" + (approval.actionLabel?.let { "：$it" } ?: ""),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary
        )
        approval.toolLabel?.let { tool ->
            Text(
                text = tool,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        approval.targets.forEach { target ->
            Text(
                text = "· $target",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        if (approval.overwrites) {
            Text(
                text = "这会覆盖已有内容。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(
                text = "允许一次",
                modifier = Modifier
                    .clickable(enabled = approval.actionable) { onDecide(true) }
                    .padding(vertical = 6.dp),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (approval.actionable) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
            Text(
                text = "拒绝",
                modifier = Modifier
                    .clickable(enabled = approval.actionable) { onDecide(false) }
                    .padding(vertical = 6.dp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (!approval.actionable) {
            Text(
                text = "这个授权已经失效。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** The expanded step timeline. Display-only state; see the KDoc on [AgentTraceBubble]. */
@Composable
private fun AgentTurnTimeline(loaded: ChatAgentTraceUi?, loading: Boolean) {
    HorizontalDivider(thickness = McaHairline.Width, color = McaHairline.default())
    when {
        loading -> Text(
            text = "正在读取轨迹…",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        loaded == null || loaded.steps.isEmpty() -> Text(
            text = "这一轮没有可显示的步骤。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        else -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // Artifacts first: they are the turn's deliverable, while the steps are how it got there.
            if (loaded.artifacts.isNotEmpty()) {
                Text(
                    text = "产物",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                loaded.artifacts.forEach { artifact ->
                    Text(
                        text = "· " + artifact.displayName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                HorizontalDivider(thickness = McaHairline.Width, color = McaHairline.default())
            }
            loaded.steps.forEach { step ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = step.type,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.width(120.dp)
                    )
                    Text(
                        text = step.summary,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
            if (loaded.truncated) {
                Text(
                    text = "仅显示最近的步骤。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** Human label for the transcript kind; unknown kinds fall back to a neutral word. */
internal fun agentTraceLabel(kind: String): String = when (kind) {
    "step" -> "Agent 步骤"
    "approval" -> "Agent 待审批"
    "question" -> "Agent 提问"
    "artifact" -> "Agent 产物"
    "summary" -> "Agent 总结"
    else -> "Agent"
}

/**
 * Fixed-width gap between the label and the turn id.
 *
 * A `Spacer` with `weight` would push the id to the far edge; a small fixed gap keeps the header
 * together when the label is long ("Agent 待审批").
 */
@Composable
private fun Spacer0() {
    androidx.compose.foundation.layout.Spacer(Modifier.width(2.dp))
}
