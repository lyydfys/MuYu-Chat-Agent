package com.muyuchat.feature.chat

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.muyuchat.core.chat.agent.surface.ChatAgentInteractionUi
import com.muyuchat.core.chat.agent.surface.ChatAgentLiveRunUi
import com.muyuchat.core.chat.agent.surface.ChatAgentStepUi

/**
 * Isolated animated pulse dot for [AgentLiveRunCard].
 *
 * Keeping the infinite transition read inside this child composable prevents the header row and
 * its clickable action chips from recomposing every frame (which previously cancelled taps).
 */
@Composable
internal fun AgentLivePulseDot(running: Boolean, accent: Color) {
    val pulse = rememberInfiniteTransition(label = "agentLivePulse")
    val pulseAlpha by pulse.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900),
            repeatMode = RepeatMode.Reverse
        ),
        label = "agentLiveDot"
    )
    Box(
        modifier = Modifier
            .size(8.dp)
            .clip(CircleShape)
            .alpha(if (running) pulseAlpha else 1f)
            .background(accent)
    )
}

/**
 * Isolated quiet-duration row for [AgentLiveRunCard].
 *
 * Owns its own periodic clock state so ticking only recomposes this label instead of the whole
 * live card and its interactive controls.
 */
@Composable
internal fun AgentQuietLabel(run: ChatAgentLiveRunUi) {
    var nowMillis by remember(run.runId) { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(run.runId, run.running) {
        while (run.running) {
            nowMillis = System.currentTimeMillis()
            kotlinx.coroutines.delay(QUIET_TICK_MILLIS)
        }
    }
    val quietLabel = agentQuietLabelText(run, nowMillis)
    if (quietLabel.isNotBlank()) {
        Text(
            text = quietLabel,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** Displays the localized receipt lifecycle label for the latest steering command. */
@Composable
internal fun AgentLiveRunSteeringReceiptLine(
    receipt: ChatAgentSteeringReceipt,
    showRecoverButton: Boolean = false,
    recoverEnabled: Boolean = true,
    onRecoverUnapplied: () -> Unit = {}
) {
    val receiptText = agentSteeringReceiptText(receipt)
    if (receiptText.isBlank()) return
    val isError = receipt.status == "REJECTED" || receipt.status == "INEFFECTIVE"
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = receiptText,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.labelSmall,
            color = if (isError) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
        if (showRecoverButton) {
            AgentLivePillButton(
                label = stringResource(R.string.agent_live_run_card_recover_unapplied),
                backgroundColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                textColor = MaterialTheme.colorScheme.primary,
                enabled = recoverEnabled,
                onClick = onRecoverUnapplied
            )
        }
    }
}

/** Multi-task focus switcher rendered when more than one active run is registered. */
@Composable
internal fun AgentLiveRunSwitcherRow(
    runs: List<ChatAgentLiveRunSummary>,
    onFocusRun: (String) -> Unit
) {
    val accent = MaterialTheme.colorScheme.primary
    val pillShape = RoundedCornerShape(999.dp)
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        items(runs, key = { it.runId }) { entry ->
            val shortId = entry.runId.takeLast(4)
            val surface = agentSurfaceBadgeText(entry.surfaceLabel)
            val title = stringResource(R.string.agent_live_run_card_switch_task_prefix, shortId)
            val label = if (surface.isNotBlank()) "$title · $surface" else title
            Box(
                modifier = Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .semantics { role = Role.Button }
                    .clickable { onFocusRun(entry.runId) },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    modifier = Modifier
                        .background(
                            if (entry.isFocused) accent.copy(alpha = 0.14f)
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                            pillShape
                        )
                        .border(
                            0.75.dp,
                            if (entry.isFocused) accent.copy(alpha = 0.5f)
                            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                            pillShape
                        )
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    fontWeight = if (entry.isFocused) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (entry.isFocused) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/** Explicit 3-button confirmation prompt for unavailable execution surfaces. */
@Composable
internal fun AgentSurfaceMismatchPrompt(
    mismatch: ChatAgentSurfaceMismatch,
    switchMainBusy: Boolean = false,
    retryVirtualBusy: Boolean = false,
    endTaskBusy: Boolean = false,
    onSwitchToMainScreen: () -> Unit,
    onRetryVirtualScreen: () -> Unit,
    onEndTask: () -> Unit
) {
    val accent = MaterialTheme.colorScheme.primary
    val warnColor = Color(0xFFD97706)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(warnColor.copy(alpha = 0.08f), RoundedCornerShape(14.dp))
            .border(0.75.dp, warnColor.copy(alpha = 0.4f), RoundedCornerShape(14.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = stringResource(R.string.chat_live_mismatch_title),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
        if (mismatch.reason.isNotBlank()) {
            Text(
                text = mismatch.reason,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (mismatch.canOfferMainScreenSwitch) {
                item(key = "switch_main") {
                    AgentLivePillButton(
                        label = stringResource(R.string.chat_live_mismatch_switch_main),
                        backgroundColor = accent.copy(alpha = 0.14f),
                        textColor = accent,
                        enabled = !switchMainBusy && !endTaskBusy,
                        onClick = onSwitchToMainScreen
                    )
                }
            }
            item(key = "retry_virtual") {
                AgentLivePillButton(
                    label = stringResource(R.string.chat_live_mismatch_retry_virtual),
                    backgroundColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.8f),
                    textColor = MaterialTheme.colorScheme.onSurface,
                    enabled = !retryVirtualBusy && !endTaskBusy,
                    onClick = onRetryVirtualScreen
                )
            }
            item(key = "end_task") {
                AgentLivePillButton(
                    label = stringResource(
                        if (endTaskBusy) R.string.agent_live_run_card_stopping else R.string.chat_live_mismatch_end_task
                    ),
                    backgroundColor = MaterialTheme.colorScheme.error.copy(alpha = 0.12f),
                    textColor = MaterialTheme.colorScheme.error,
                    enabled = !endTaskBusy,
                    onClick = onEndTask
                )
            }
        }
    }
}

/** Scrollable action pill row so controls stay 48dp+ and never clip on large font scales. */
@Composable
internal fun AgentLiveRunActionBar(
    showRecoverButton: Boolean,
    showPipPill: Boolean,
    showContinueButton: Boolean,
    showPauseButton: Boolean,
    showStopButton: Boolean,
    stopRequested: Boolean,
    pauseRequested: Boolean,
    continueRequested: Boolean,
    recoverLabel: String,
    continueLabel: String,
    continuingLabel: String,
    pauseLabel: String,
    pausingLabel: String,
    stopLabel: String,
    stoppingLabel: String,
    onRecover: () -> Unit,
    onOpenPip: () -> Unit,
    onContinue: () -> Unit,
    onPause: () -> Unit,
    onStop: () -> Unit
) {
    val accent = MaterialTheme.colorScheme.primary
    val pipLabel = stringResource(R.string.chat_live_pip)
    val pipColor = Color(0xFF059669)
    val pipBg = Color(0xFF10B981).copy(alpha = 0.14f)
    val pipBorder = Color(0xFF10B981).copy(alpha = 0.35f)
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (showRecoverButton) {
            item(key = "recover") {
                AgentLivePillButton(
                    label = recoverLabel,
                    backgroundColor = accent.copy(alpha = 0.12f),
                    textColor = accent,
                    enabled = true,
                    onClick = onRecover
                )
            }
        }
        if (showPipPill) {
            item(key = "pip") {
                AgentLivePillButton(
                    label = pipLabel,
                    backgroundColor = pipBg,
                    textColor = pipColor,
                    borderColor = pipBorder,
                    enabled = true,
                    onClick = onOpenPip
                )
            }
        }
        if (showContinueButton) {
            item(key = "continue") {
                AgentLivePillButton(
                    label = if (continueRequested) continuingLabel else continueLabel,
                    backgroundColor = accent.copy(alpha = 0.12f),
                    textColor = accent,
                    enabled = !stopRequested && !continueRequested,
                    onClick = onContinue
                )
            }
        }
        if (showPauseButton) {
            item(key = "pause") {
                AgentLivePillButton(
                    label = if (pauseRequested) pausingLabel else pauseLabel,
                    backgroundColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
                    textColor = MaterialTheme.colorScheme.onSurface,
                    enabled = !stopRequested && !pauseRequested && !continueRequested,
                    onClick = onPause
                )
            }
        }
        if (showStopButton) {
            item(key = "stop") {
                // Stop intentionally stays enabled during pauseRequested and continueRequested.
                AgentLivePillButton(
                    label = if (stopRequested) stoppingLabel else stopLabel,
                    backgroundColor = MaterialTheme.colorScheme.error.copy(alpha = 0.12f),
                    textColor = MaterialTheme.colorScheme.error,
                    enabled = !stopRequested,
                    onClick = onStop
                )
            }
        }
    }
}

/** Pending question/approval prompts plus sync-error retry affordance. */
@Composable
internal fun AgentLiveRunInteractionSection(
    run: ChatAgentLiveRunUi,
    interaction: ChatAgentInteractionUi?,
    hasPendingInteraction: Boolean,
    submitting: Boolean,
    submittingLabel: String,
    interactionSyncState: AgentInteractionSyncState,
    interactionSyncingLabel: String,
    interactionSyncFailedLabel: String,
    retryLabel: String,
    onAnswerQuestion: (runId: String, revision: Long, questionId: String, answer: String) -> Unit,
    onResolveApproval: (runId: String, revision: Long, approvalId: String, allow: Boolean) -> Unit,
    onRetryInteraction: (() -> Unit)?,
    onStartSubmit: () -> Unit,
    onClearUnconfirmed: () -> Unit
) {
    val accent = MaterialTheme.colorScheme.primary
    interaction?.question?.let { question ->
        AgentQuestionPrompt(
            question = question,
            onAnswer = { answer ->
                if (!submitting) {
                    onClearUnconfirmed()
                    onStartSubmit()
                    onAnswerQuestion(run.runId, interaction.expectedRunRevision, question.questionId, answer)
                }
            }
        )
    }
    interaction?.approval?.let { approval ->
        AgentApprovalPrompt(
            approval = approval,
            onDecide = { allow ->
                if (!submitting) {
                    onClearUnconfirmed()
                    onStartSubmit()
                    onResolveApproval(
                        run.runId,
                        interaction.expectedRunRevision,
                        approval.approvalId,
                        allow
                    )
                }
            }
        )
    }
    if (submitting && hasPendingInteraction) {
        Text(
            text = submittingLabel,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    if (!hasPendingInteraction && run.awaitingUser) {
        when (interactionSyncState) {
            AgentInteractionSyncState.SYNCING -> Text(
                text = interactionSyncingLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            AgentInteractionSyncState.FAILED -> Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = interactionSyncFailedLabel,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (onRetryInteraction != null) {
                    Box(
                        modifier = Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .semantics { role = Role.Button }
                            .clickable {
                                onClearUnconfirmed()
                                onRetryInteraction()
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = retryLabel,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = accent
                        )
                    }
                }
            }
            AgentInteractionSyncState.IDLE -> Unit
        }
    }
}

/** Expanded recent-steps list for [AgentLiveRunCard]. */
@Composable
internal fun AgentLiveRunExpandedSteps(
    steps: List<ChatAgentStepUi>,
    accent: Color
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        steps.forEach { step ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = agentStepTitleText(step.title, step.type),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = accent
                )
                Text(
                    text = agentStepLineText(step),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun AgentLivePillButton(
    label: String,
    backgroundColor: Color,
    textColor: Color,
    enabled: Boolean,
    borderColor: Color? = null,
    onClick: () -> Unit
) {
    val pillShape = RoundedCornerShape(999.dp)
    Box(
        modifier = Modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .semantics {
                role = Role.Button
                if (!enabled) disabled()
            }
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            modifier = Modifier
                .background(backgroundColor, pillShape)
                .let { mod ->
                    if (borderColor != null) mod.border(0.75.dp, borderColor, pillShape) else mod
                }
                .padding(horizontal = 10.dp, vertical = 5.dp),
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
            fontWeight = FontWeight.SemiBold,
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
