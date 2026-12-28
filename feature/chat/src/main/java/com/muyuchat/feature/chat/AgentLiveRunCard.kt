package com.muyuchat.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.muyuchat.core.chat.agent.surface.ChatAgentInteractionUi
import com.muyuchat.core.chat.agent.surface.ChatAgentLiveRunUi
import com.muyuchat.core.chat.agent.surface.ChatAgentStepUi
import java.util.Locale

/**
 * The in-flight agent turn, shown in the transcript the moment it is accepted.
 *
 * ## What it has to communicate
 *
 * Three things, in this order: *something is happening*, *what it is doing*, and *it has done N
 * things so far*. The pulsing dot covers the first (motion is the only honest signal for "waiting on
 * something you cannot see"), the status line covers the second, and the step counter covers the
 * third — a number that keeps rising is what separates "still working" from "wedged".
 *
 * ## Why it is not expandable into a full trace here
 *
 * The steps are shown inline only for the newest few. A live run can produce hundreds of rows, and
 * the finished turn already offers the full timeline through [AgentTraceBubble]; expanding a running
 * run would compete with the scroll position the user is trying to hold.
 *
 * Supporting visual sections live in [AgentLiveRunCardSections].
 */
@Composable
internal fun AgentLiveRunCard(
    run: ChatAgentLiveRunUi,
    modifier: Modifier = Modifier,
    /**
     * 这一轮正在等人回答/审批的交互。
     *
     * 运行还没结束时不存在「Agent 总结」消息，所以运行中卡片必须承载审批与问答入口。
     */
    interaction: ChatAgentInteractionUi? = null,
    onAnswerQuestion: (runId: String, revision: Long, questionId: String, answer: String) -> Unit =
        { _, _, _, _ -> },
    onResolveApproval: (runId: String, revision: Long, approvalId: String, allow: Boolean) -> Unit =
        { _, _, _, _ -> },
    /** 停止这一轮。null 表示宿主没提供该能力，此时不渲染按钮。 */
    onStop: (() -> Unit)? = null,
    /** 暂停这一轮，把手机交回用户。null 表示宿主没提供该能力。 */
    onPause: (() -> Unit)? = null,
    /** 从暂停处继续（走 `ContinueAgentTask`，由暂停时的交接摘要重新起步）。 */
    onContinue: (() -> Unit)? = null,
    /** 打开「Agent 任务」列表；null 时队列提示只是文字，不可点。 */
    onOpenTaskList: (() -> Unit)? = null,
    /** Sync status of the pending approval/question loader when run.awaitingUser is true. */
    interactionSyncState: AgentInteractionSyncState = AgentInteractionSyncState.IDLE,
    /** Optional retry trigger rendered when pending interaction sync fails or times out. */
    onRetryInteraction: (() -> Unit)? = null,
    /** Active runs registered on the live controller; switcher renders only when size > 1. */
    registeredRuns: List<ChatAgentLiveRunSummary> = emptyList(),
    /** Focuses another active run without letting background registrations steal control. */
    onFocusRun: (String) -> Unit = {},
    /** Non-null when the requested execution surface is unavailable and awaits user choice. */
    surfaceMismatch: ChatAgentSurfaceMismatch? = null,
    /** User explicitly switches this mismatched task to the main screen for this run. */
    onSwitchToMainScreen: (String) -> Unit = {},
    /** User retries the background virtual screen for this run. */
    onRetryVirtualScreen: (String) -> Unit = {},
    /** User ends this task from the surface-mismatch prompt. */
    onEndRunFromMismatch: (String) -> Unit = {},
    /** Optional recovery callback for paused/failed runs with a recoverable cause. */
    onRecoverRun: ((String) -> Unit)? = null,
    /** Latest steering command receipt lifecycle status. */
    steeringReceipt: ChatAgentSteeringReceipt? = null,
    /** Execution surface label (`virtual_screen` / `main_screen` / empty). */
    surfaceLabel: String = "",
    /** Optional host callback to recover an interjection whose receipt reported INEFFECTIVE. */
    onRecoverUnappliedInterjection: ((runId: String, commandId: String) -> Unit)? = null,
    /** Optional host callback to edit a still-QUEUED interjection (`D06` / `ISS-V3-01`). */
    onEditQueuedInterjection: ((runId: String, expectedRunRevision: Long, interjectionId: String, text: String, onResult: (String?) -> Unit) -> Unit)? = null,
    /** Optional host callback to withdraw a still-QUEUED interjection (`D06` / `ISS-V3-01`). */
    onRetractQueuedInterjection: ((runId: String, expectedRunRevision: Long, interjectionId: String, onResult: (String?) -> Unit) -> Unit)? = null,
    /** Optional read-only task progress metadata reported by the host (never faked). */
    taskGoal: String = "",
    activeApp: String = "",
    currentSubTask: String = "",
    waitingReason: String = "",
) {
    var expanded by remember(run.runId, run.statusToken) { mutableStateOf(false) }
    val accent = MaterialTheme.colorScheme.primary

    val stepCountLabel = pluralStringResource(
        R.plurals.agent_live_run_card_step_count_p, run.stepCount, run.stepCount
    )
    val stopLabel = stringResource(R.string.agent_live_run_card_stop)
    val stoppingLabel = stringResource(R.string.agent_live_run_card_stopping)
    val pauseLabel = stringResource(R.string.agent_live_run_card_pause)
    val pausingLabel = stringResource(R.string.agent_live_run_card_pausing)
    val continueLabel = stringResource(R.string.agent_live_run_card_continue)
    val continuingLabel = stringResource(R.string.agent_live_run_card_continuing)
    val submittingLabel = stringResource(R.string.agent_live_run_card_submitting)
    val actionUnconfirmedLabel = stringResource(R.string.agent_live_run_card_action_unconfirmed)
    val recoverLabel = stringResource(R.string.agent_live_run_card_recover)
    val interactionSyncingLabel = stringResource(R.string.agent_live_run_card_interaction_syncing)
    val interactionSyncFailedLabel = stringResource(R.string.agent_live_run_card_interaction_sync_failed)
    val retryLabel = stringResource(R.string.agent_live_run_card_retry)
    val takeoverHint = stringResource(R.string.agent_live_run_card_takeover_hint)
    val surfaceBadge = agentSurfaceBadgeText(surfaceLabel)
    var stopRequested by remember(run.runId, run.statusToken) { mutableStateOf(false) }
    var pauseRequested by remember(run.runId, run.statusToken) { mutableStateOf(false) }
    var continueRequested by remember(run.runId, run.statusToken) { mutableStateOf(false) }
    var switchMainRequested by remember(run.runId, surfaceMismatch?.requestedSurface) { mutableStateOf(false) }
    var retryVirtualRequested by remember(run.runId, surfaceMismatch?.requestedSurface) { mutableStateOf(false) }
    var recoverInterjectionRequested by remember(run.runId, steeringReceipt?.commandId, steeringReceipt?.status) {
        mutableStateOf(false)
    }
    val actionGate = remember(run.runId) { AgentRunActionDebounceGate() }
    var unconfirmedAction by remember(run.runId, run.statusToken) {
        mutableStateOf<AgentPendingRunAction?>(null)
    }
    val takeover = agentLiveRunActions(
        statusToken = run.statusToken,
        running = run.running,
        reasonLabel = run.reasonLabel,
        hasSurfaceMismatch = surfaceMismatch != null
    )
    val paused = takeover.showContinue
    val interactionKey = remember(
        interaction?.runId,
        interaction?.expectedRunRevision,
        interaction?.approval?.approvalId,
        interaction?.question?.questionId
    ) {
        if (interaction == null) {
            ""
        } else {
            "${interaction.runId}:${interaction.expectedRunRevision}:" +
                "${interaction.approval?.approvalId.orEmpty()}:${interaction.question?.questionId.orEmpty()}"
        }
    }
    var submittingInteractionKey by remember(run.runId, interactionKey) { mutableStateOf<String?>(null) }
    val detailsToggleLabel = stringResource(
        if (expanded) {
            R.string.agent_live_run_card_hide_details
        } else {
            R.string.agent_live_run_card_show_details
        }
    )

    val liveBridge = LocalChatAgentLiveBridge.current
    val live = liveBridge?.snapshot?.collectAsState()?.value?.takeIf { it.runId == run.runId }
    LaunchedEffect(
        run.runId,
        run.statusToken,
        pauseRequested,
        stopRequested,
        continueRequested,
        switchMainRequested,
        retryVirtualRequested,
        recoverInterjectionRequested
    ) {
        val pending = when {
            stopRequested -> AgentPendingRunAction.STOP
            pauseRequested -> AgentPendingRunAction.PAUSE
            continueRequested -> AgentPendingRunAction.CONTINUE
            switchMainRequested -> AgentPendingRunAction.SWITCH_MAIN
            retryVirtualRequested -> AgentPendingRunAction.RETRY_VIRTUAL
            recoverInterjectionRequested -> AgentPendingRunAction.RECOVER_INTERJECTION
            else -> null
        }
        if (pending != null) {
            kotlinx.coroutines.delay(ACTION_CONFIRM_TIMEOUT_MILLIS)
            pauseRequested = false
            stopRequested = false
            continueRequested = false
            switchMainRequested = false
            retryVirtualRequested = false
            recoverInterjectionRequested = false
            actionGate.reset(pending)
            unconfirmedAction = pending
        }
    }
    LaunchedEffect(run.runId, interactionKey, submittingInteractionKey) {
        if (submittingInteractionKey != null) {
            kotlinx.coroutines.delay(ACTION_CONFIRM_TIMEOUT_MILLIS)
            submittingInteractionKey = null
            unconfirmedAction = AgentPendingRunAction.SUBMIT_INTERACTION
        }
    }
    val hasPendingInteraction = interaction?.approval != null || interaction?.question != null ||
        surfaceMismatch != null
    val canopyShape = RoundedCornerShape(22.dp)
    val pillShape = RoundedCornerShape(999.dp)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            // 不透明底色 + 投影：防止底下正文透上来影响可读性；等待审批/提问/载体确认时以琥珀边框强调。
            .shadow(elevation = 10.dp, shape = canopyShape)
            .background(MaterialTheme.colorScheme.surface, canopyShape)
            .border(
                width = if (hasPendingInteraction) 1.25.dp else 0.75.dp,
                color = if (hasPendingInteraction) {
                    Color(0xFFD97706).copy(alpha = 0.7f)
                } else {
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.52f)
                },
                shape = canopyShape
            )
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        if (registeredRuns.size > 1) {
            AgentLiveRunSwitcherRow(runs = registeredRuns, onFocusRun = onFocusRun)
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AgentLivePulseDot(running = run.running, accent = accent)
            Text(
                text = agentLiveRunStatusText(run),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp),
                fontWeight = FontWeight.SemiBold,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (surfaceBadge.isNotBlank()) {
                Text(
                    text = surfaceBadge,
                    modifier = Modifier
                        .background(accent.copy(alpha = 0.10f), pillShape)
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    fontWeight = FontWeight.Medium,
                    color = accent
                )
            }
            Text(
                text = stepCountLabel,
                modifier = Modifier
                    .background(
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                        pillShape
                    )
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (run.recentSteps.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .semantics { role = Role.Button }
                        .clickable { expanded = !expanded },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = detailsToggleLabel,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                        fontWeight = FontWeight.Medium,
                        color = accent
                    )
                }
            }
        }

        val metaLine = listOfNotNull(
            taskGoal.trim().takeIf { it.isNotEmpty() },
            activeApp.trim().takeIf { it.isNotEmpty() },
            currentSubTask.trim().takeIf { it.isNotEmpty() },
            waitingReason.trim().takeIf { it.isNotEmpty() }
        ).joinToString(COST_PART_SEPARATOR)
        if (metaLine.isNotBlank()) {
            Text(
                text = metaLine,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        live?.status?.takeIf { it.isNotBlank() && run.running && !hasPendingInteraction }?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        steeringReceipt?.let { receipt ->
            AgentLiveRunSteeringReceiptLine(
                receipt = receipt,
                showRecoverButton = shouldShowRecoverUnappliedInterjection(
                    receipt = receipt,
                    hasCallback = onRecoverUnappliedInterjection != null
                ),
                recoverEnabled = !recoverInterjectionRequested && !stopRequested,
                onRecoverUnapplied = {
                    val cmdId = receipt.commandId
                    if (cmdId.isNotBlank() && actionGate.tryAcquire(
                            AgentPendingRunAction.RECOVER_INTERJECTION,
                            inFlight = recoverInterjectionRequested || stopRequested,
                            nowMillis = android.os.SystemClock.elapsedRealtime()
                        )
                    ) {
                        unconfirmedAction = null
                        recoverInterjectionRequested = true
                        onRecoverUnappliedInterjection?.invoke(run.runId, cmdId)
                    }
                }
            )
        }
        if (run.queuedInterjections.isNotEmpty()) {
            AgentLiveRunQueuedInterjectionsSection(
                runId = run.runId,
                expectedRunRevision = run.expectedRunRevision,
                entries = run.queuedInterjections,
                onEdit = onEditQueuedInterjection,
                onRetract = onRetractQueuedInterjection
            )
        }
        if (surfaceMismatch != null) {
            AgentSurfaceMismatchPrompt(
                mismatch = surfaceMismatch,
                switchMainBusy = switchMainRequested,
                retryVirtualBusy = retryVirtualRequested,
                endTaskBusy = stopRequested,
                onSwitchToMainScreen = {
                    if (actionGate.tryAcquire(
                            AgentPendingRunAction.SWITCH_MAIN,
                            inFlight = switchMainRequested || stopRequested,
                            nowMillis = android.os.SystemClock.elapsedRealtime()
                        )
                    ) {
                        unconfirmedAction = null
                        switchMainRequested = true
                        onSwitchToMainScreen(surfaceMismatch.runId)
                    }
                },
                onRetryVirtualScreen = {
                    if (actionGate.tryAcquire(
                            AgentPendingRunAction.RETRY_VIRTUAL,
                            inFlight = retryVirtualRequested || stopRequested,
                            nowMillis = android.os.SystemClock.elapsedRealtime()
                        )
                    ) {
                        unconfirmedAction = null
                        retryVirtualRequested = true
                        onRetryVirtualScreen(surfaceMismatch.runId)
                    }
                },
                onEndTask = {
                    if (actionGate.tryAcquire(
                            AgentPendingRunAction.STOP,
                            inFlight = stopRequested,
                            nowMillis = android.os.SystemClock.elapsedRealtime()
                        )
                    ) {
                        unconfirmedAction = null
                        stopRequested = true
                        onEndRunFromMismatch(surfaceMismatch.runId)
                    }
                }
            )
        }

        val showPipPill = live?.canOpen(run.runId) == true
        val showStopButton = takeover.showStop && onStop != null
        val showRecoverButton = takeover.showRecover && onRecoverRun != null && !paused
        val showPauseButton = takeover.showPause && onPause != null
        val showContinueButton = paused && onContinue != null
        if (showPipPill || showRecoverButton || showPauseButton || showContinueButton || showStopButton) {
            AgentLiveRunActionBar(
                showRecoverButton = showRecoverButton,
                showPipPill = showPipPill,
                showContinueButton = showContinueButton,
                showPauseButton = showPauseButton,
                showStopButton = showStopButton,
                stopRequested = stopRequested,
                pauseRequested = pauseRequested,
                continueRequested = continueRequested,
                recoverLabel = recoverLabel,
                continueLabel = continueLabel,
                continuingLabel = continuingLabel,
                pauseLabel = pauseLabel,
                pausingLabel = pausingLabel,
                stopLabel = stopLabel,
                stoppingLabel = stoppingLabel,
                onRecover = {
                    unconfirmedAction = null
                    onRecoverRun?.invoke(run.runId)
                },
                onOpenPip = { liveBridge?.openVirtualScreenPip(run.runId) },
                onContinue = {
                    if (actionGate.tryAcquire(
                            AgentPendingRunAction.CONTINUE,
                            inFlight = continueRequested || stopRequested,
                            nowMillis = android.os.SystemClock.elapsedRealtime()
                        )
                    ) {
                        unconfirmedAction = null
                        continueRequested = true
                        onContinue?.invoke()
                    }
                },
                onPause = {
                    if (actionGate.tryAcquire(
                            AgentPendingRunAction.PAUSE,
                            inFlight = pauseRequested || continueRequested || stopRequested,
                            nowMillis = android.os.SystemClock.elapsedRealtime()
                        )
                    ) {
                        unconfirmedAction = null
                        pauseRequested = true
                        onPause?.invoke()
                    }
                },
                onStop = {
                    if (actionGate.tryAcquire(
                            AgentPendingRunAction.STOP,
                            inFlight = stopRequested,
                            nowMillis = android.os.SystemClock.elapsedRealtime()
                        )
                    ) {
                        unconfirmedAction = null
                        stopRequested = true
                        onStop?.invoke()
                    }
                }
            )
        }

        val pendingUnconfirmed = unconfirmedAction
        if (pendingUnconfirmed != null && !pauseRequested && !stopRequested && !continueRequested) {
            Text(
                text = agentPendingActionUnconfirmedText(pendingUnconfirmed).ifBlank { actionUnconfirmedLabel },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error
            )
        }

        if (paused) {
            Text(
                text = takeoverHint,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        AgentLiveRunInteractionSection(
            run = run,
            interaction = interaction,
            hasPendingInteraction = hasPendingInteraction,
            submitting = submittingInteractionKey != null,
            submittingLabel = submittingLabel,
            interactionSyncState = interactionSyncState,
            interactionSyncingLabel = interactionSyncingLabel,
            interactionSyncFailedLabel = interactionSyncFailedLabel,
            retryLabel = retryLabel,
            onAnswerQuestion = onAnswerQuestion,
            onResolveApproval = onResolveApproval,
            onRetryInteraction = onRetryInteraction,
            onStartSubmit = { submittingInteractionKey = interactionKey },
            onClearUnconfirmed = { unconfirmedAction = null }
        )

        val userPause = run.reasonLabel == "reason:USER_REQUESTED" &&
            (run.statusToken == "PAUSING" || paused)
        if (userPause && !paused) {
            Text(text = pausingLabel, style = MaterialTheme.typography.bodySmall)
        } else if (!userPause && run.reasonLabel.isNotBlank()) {
            Text(
                text = agentStopReasonText(run.reasonLabel),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface
            )
        }

        val queueAhead = run.queueAheadCount
        if (queueAhead != null && queueAhead > 0) {
            Text(
                text = pluralStringResource(
                    R.plurals.agent_live_run_card_queue_ahead_p, queueAhead, queueAhead
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (run.otherAwaitingCount > 0) {
            val queueLabel = pluralStringResource(
                R.plurals.agent_live_run_card_other_awaiting_p,
                run.otherAwaitingCount,
                run.otherAwaitingCount
            )
            if (onOpenTaskList != null) {
                Box(
                    modifier = Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .semantics { role = Role.Button }
                        .clickable { onOpenTaskList() },
                    contentAlignment = Alignment.CenterStart
                ) {
                    Text(
                        text = queueLabel,
                        modifier = Modifier.padding(vertical = 4.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            } else {
                Text(
                    text = queueLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        run.recentSteps.lastOrNull()?.let { step ->
            Text(
                text = agentStepHeadline(step),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface
            )
        }

        AgentQuietLabel(run)

        val cost = agentCostSummaryOf(run)
        val costTokensPart = if (cost.tokens.isEmpty()) {
            ""
        } else if (cost.tokensEstimated) {
            stringResource(R.string.agent_live_run_card_cost_tokens_estimated, cost.tokens)
        } else {
            stringResource(R.string.agent_live_run_card_cost_tokens, cost.tokens)
        }
        val costElapsed = cost.elapsed
        val costElapsedPart = if (costElapsed == null) {
            ""
        } else {
            stringResource(
                R.string.agent_live_run_card_cost_elapsed,
                agentCostElapsedText(costElapsed)
            )
        }
        val costRoundTripsPart = if (cost.roundTrips.isEmpty()) {
            ""
        } else {
            stringResource(
                R.string.agent_live_run_card_cost_model_round_trips,
                cost.roundTrips
            )
        }
        val costLine = joinAgentCostParts(
            listOf(costTokensPart, costElapsedPart, costRoundTripsPart)
        )
        if (costLine.isNotBlank()) {
            Text(
                text = costLine,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (expanded) {
            AgentLiveRunExpandedSteps(steps = run.recentSteps, accent = accent)
        }
    }
}

/** 折叠态的一行：标题在前，"做到哪一步"在后，两者用间隔点连接，永不产生悬空分隔符。 */
@Composable
private fun agentStepHeadline(step: ChatAgentStepUi): String {
    val body = agentStepLineText(step).ifBlank { step.type }
    val head = agentStepTitleText(step.title, step.type)
    return if (head.isBlank()) body else "$head · $body"
}

/** 静默行：`quietForMillis` 只回答"静默了多久"，文案在这里按秒/分/时翻译。 */
@Composable
internal fun agentQuietLabelText(run: ChatAgentLiveRunUi, nowMillis: Long): String {
    val quietMillis = run.quietForMillis(nowMillis) ?: return ""
    val seconds = quietMillis / 1_000L
    return when {
        seconds < 60L -> stringResource(R.string.agent_live_run_status_quiet_seconds, seconds.toInt())
        seconds < 3600L -> stringResource(
            R.string.agent_live_run_status_quiet_minutes,
            (seconds / 60L).toInt()
        )
        else -> stringResource(
            R.string.agent_live_run_status_quiet_hours,
            (seconds / 3600L).toInt()
        )
    }
}

/** 静默了多少毫秒，或 null（= 不该说这句）。 */
internal fun ChatAgentLiveRunUi.quietForMillis(nowMillis: Long): Long? {
    if (!running || lastActivityAtMillis <= 0L) return null
    val quietMillis = nowMillis - lastActivityAtMillis
    if (quietMillis < QUIET_NOTICE_MILLIS) return null
    if (quietMillis > MAX_PLAUSIBLE_QUIET_MILLIS) return null
    return quietMillis
}

/** 成本摘要的结构化形态：三段各自可能为空（= 没测到），整行是否出现只看它是不是全空。 */
internal data class AgentCostSummary(
    val tokens: String = "",
    val elapsed: GenerationElapsed? = null,
    val roundTrips: String = "",
    val tokensEstimated: Boolean = false
) {
    val visible: Boolean get() = tokens.isNotEmpty() || elapsed != null || roundTrips.isNotEmpty()
}

/** 把运行卡的展示字段折算成成本摘要。纯函数，不读 Context 或时钟。 */
internal fun agentCostSummaryOf(run: ChatAgentLiveRunUi): AgentCostSummary {
    val tokens = agentCostCountText(run.generatedTokens)
    return AgentCostSummary(
        tokens = tokens,
        elapsed = agentCostElapsedOf(run.elapsedMillis),
        roundTrips = agentCostCountText(run.modelRoundTrips),
        tokensEstimated = run.estimated && tokens.isNotEmpty()
    )
}

/** 计数文案；null、0、负数一律返回空串，千分位固定 Locale.US。 */
internal fun agentCostCountText(value: Int?): String {
    val count = value ?: return ""
    if (count <= 0) return ""
    return String.format(Locale.US, "%,d", count)
}

/** 用时分解；null、0 与负数均返回 null。 */
internal fun agentCostElapsedOf(millis: Long?): GenerationElapsed? {
    val value = millis ?: return null
    if (value <= 0L) return null
    return generationElapsedOf(value)
}

/** 用同一个分隔符拼三段，并丢掉空段；全空时结果也是空串。 */
internal fun joinAgentCostParts(parts: List<String>): String =
    parts.filter { it.isNotBlank() }.joinToString(COST_PART_SEPARATOR)

/** 用时段的单位文案，取自完成统计行同一组资源（`chat_generation_metrics_ui_elapsed_*`）。 */
@Composable
internal fun agentCostElapsedText(elapsed: GenerationElapsed): String = when (elapsed) {
    GenerationElapsed.SubSecond ->
        stringResource(R.string.chat_generation_metrics_ui_elapsed_under_one_second)

    is GenerationElapsed.Seconds ->
        stringResource(R.string.chat_generation_metrics_ui_elapsed_seconds, elapsed.seconds)

    is GenerationElapsed.MinutesSeconds -> stringResource(
        R.string.chat_generation_metrics_ui_elapsed_minutes_seconds,
        elapsed.minutes,
        elapsed.seconds
    )

    is GenerationElapsed.HoursMinutesSeconds -> stringResource(
        R.string.chat_generation_metrics_ui_elapsed_hours_minutes_seconds,
        elapsed.hours,
        elapsed.minutes,
        elapsed.seconds
    )
}

private const val COST_PART_SEPARATOR = " · "
private const val QUIET_NOTICE_MILLIS: Long = 20_000L
private const val ACTION_CONFIRM_TIMEOUT_MILLIS: Long = 5_000L
internal const val QUIET_TICK_MILLIS: Long = 5_000L
internal const val MAX_PLAUSIBLE_QUIET_MILLIS: Long = 24L * 60L * 60L * 1000L
