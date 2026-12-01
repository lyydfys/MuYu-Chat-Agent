@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.muyuchat.feature.agent

import com.muyuchat.core.designsystem.*

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.muyuchat.core.advisor.AgentCandidate
import com.muyuchat.core.advisor.AgentRecommendation
import com.muyuchat.core.designsystem.McaMotion
import com.muyuchat.core.tuning.PerformanceMode
import com.muyuchat.core.tuning.UserPreference

/**
 * W9: stable projection for [SmartDebugCard]. Only the six values the card actually reads are
 * passed, so runtime/progress updates that leave them unchanged can skip the card entirely.
 */
internal data class SmartDebugCardUi(
    val preference: UserPreference,
    val isBusy: Boolean,
    val loadedModelName: String?,
    val hasBenchmark: Boolean,
    val hasRecommendation: Boolean,
    val localStabilitySmokeSummary: String?
)

@Composable
internal fun SmartDebugCard(
    state: SmartDebugCardUi,
    onPreferenceChange: (UserPreference) -> Unit,
    onQuickDebug: () -> Unit,
    onStandardDebug: () -> Unit,
    onDeepDebug: () -> Unit,
    onPowerDebug: () -> Unit,
    onStabilitySmoke: (() -> Unit)?,
    onAgentInfo: () -> Unit
) {
    // Resolved here in the composable scope: the badge, the chip labels and the button labels are all
    // evaluated inside lambdas, which is not a place to call `stringResource`.
    val cardTitle = stringResource(R.string.agent_tuning_cards_title)
    val notLoadedLabel = stringResource(R.string.agent_tuning_cards_model_not_loaded)
    val currentModelText = stringResource(
        R.string.agent_tuning_cards_current_model,
        shortName(state.loadedModelName) ?: notLoadedLabel
    )
    val roleHint = stringResource(R.string.agent_tuning_cards_role_hint)
    val debugTargetTitle = stringResource(R.string.agent_tuning_cards_debug_target)
    val quickDebugLabel = stringResource(R.string.agent_tuning_cards_quick_debug)
    val standardDebugLabel = stringResource(R.string.agent_tuning_cards_standard_debug)
    val deepDebugLabel = stringResource(R.string.agent_tuning_cards_deep_debug)
    val powerDebugLabel = stringResource(R.string.agent_tuning_cards_power_debug)
    val tuningGuideLabel = stringResource(R.string.agent_tuning_cards_info_tuning_guide)
    val debugExplanationLabel = stringResource(R.string.agent_tuning_cards_info_debug_explanation)
    val infoButtonLabel = if (!state.hasBenchmark || !state.hasRecommendation) {
        tuningGuideLabel
    } else {
        debugExplanationLabel
    }
    val stabilitySmokeLabel = stringResource(R.string.agent_tuning_cards_stability_smoke)

    AgentSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(McaIcons.Science, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Text(cardTitle, fontWeight = FontWeight.Bold)
                }
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = McaShape.Capsule
                ) {
                    Text(
                        cardTitle,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            Text(
                currentModelText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                roleHint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionTitle(debugTargetTitle)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    listOf(PerformanceMode.PowerSave, PerformanceMode.Balanced, PerformanceMode.Speed).forEach { mode ->
                        McaChip(
                            selected = state.preference.mode == mode,
                            onClick = { onPreferenceChange(state.preference.copy(mode = mode)) },
                            label = { Text(mode.label) }
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    listOf(PerformanceMode.Quality, PerformanceMode.LongContext).forEach { mode ->
                        McaChip(
                            selected = state.preference.mode == mode,
                            onClick = { onPreferenceChange(state.preference.copy(mode = mode)) },
                            label = { Text(mode.label) }
                        )
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                McaButton(style = McaButtonStyle.Primary,
                    onClick = onQuickDebug,
                    enabled = !state.isBusy && state.loadedModelName != null,
                    modifier = Modifier.weight(1f),
                    size = McaButtonSize.CardAction
                ) {
                    Text(quickDebugLabel)
                }
                McaButton(style = McaButtonStyle.Outlined,
                    onClick = onStandardDebug,
                    enabled = !state.isBusy && state.loadedModelName != null,
                    modifier = Modifier.weight(1f),
                    size = McaButtonSize.CardAction
                ) {
                    Text(standardDebugLabel)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                McaButton(style = McaButtonStyle.Outlined,
                    onClick = onDeepDebug,
                    enabled = !state.isBusy && state.loadedModelName != null,
                    modifier = Modifier.weight(1f),
                    size = McaButtonSize.CardAction
                ) {
                    Text(deepDebugLabel)
                }
                McaButton(style = McaButtonStyle.Outlined,
                    onClick = onPowerDebug,
                    enabled = !state.isBusy && state.loadedModelName != null,
                    modifier = Modifier.weight(1f),
                    size = McaButtonSize.CardAction
                ) {
                    Text(powerDebugLabel)
                }
            }
            McaButton(style = McaButtonStyle.Text, onClick = onAgentInfo, modifier = Modifier.fillMaxWidth()) {
                Text(infoButtonLabel)
            }
            McaButton(style = McaButtonStyle.Outlined,
                onClick = { onStabilitySmoke?.invoke() },
                enabled = onStabilitySmoke != null && !state.isBusy && state.loadedModelName != null,
                modifier = Modifier.fillMaxWidth(),
                size = McaButtonSize.CardAction
            ) {
                Text(stabilitySmokeLabel)
            }
            state.localStabilitySmokeSummary?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun CurrentModelReportCard(
    loadedModelName: String?,
    presentation: AgentCurrentModelReportPresentation?
) {
    // The presentation branch below only swaps subtrees; both texts are resolved up front so the
    // `if` arms stay free of `stringResource` calls.
    val reportTitle = stringResource(R.string.agent_tuning_cards_report_title)
    val notLoadedLabel = stringResource(R.string.agent_tuning_cards_report_model_not_loaded)
    val modelTitle = shortName(loadedModelName) ?: notLoadedLabel
    val reportHint = stringResource(R.string.agent_tuning_cards_report_hint)

    AgentSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(McaIcons.Bolt, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(reportTitle, fontWeight = FontWeight.Bold)
            }
            Text(modelTitle, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            val labels = presentation?.labels
            if (labels == null) {
                Text(reportHint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StaticStatusTag(labels.speedText)
                    StaticStatusTag(labels.firstTokenText)
                    StaticStatusTag(labels.stabilityText)
                }
                presentation.autoTuningSummary?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
internal fun RuntimeProfileCard(
    state: AgentUiState,
    onStartTuning: ((AgentTuningMode, Boolean) -> Unit)?,
    onPauseTuning: (() -> Unit)?,
    onResumeTuning: (() -> Unit)?,
    onCancelTuning: (() -> Unit)?,
    onQueryTuningJob: (() -> Unit)?,
    onApplyPendingProfile: (() -> Unit)?,
    onDiscardPendingProfile: (() -> Unit)?,
    onRollbackProfile: (() -> Unit)?
) {
    var selectedMode by rememberSaveable { mutableStateOf(AgentTuningMode.QUICK) }
    var autoApply by rememberSaveable { mutableStateOf(false) }
    val jobState = state.tuningJobState
    val pending = state.pending
    val rollback = state.rollback
    val controlsConnected = listOf(
        onStartTuning,
        onPauseTuning,
        onResumeTuning,
        onCancelTuning,
        onQueryTuningJob,
        onApplyPendingProfile,
        onDiscardPendingProfile,
        onRollbackProfile
    ).any { it != null }

    // Resolved once in the composable scope. Every string below is either forwarded to a
    // `RuntimeStatusLine` slot or built inside a `buildString` lambda, and neither place may call
    // `stringResource`. The remaining-time and candidate-progress formats depend on `progress`, so
    // they are resolved closer to their use, still inside the `Column` content scope.
    val profileTitle = stringResource(R.string.agent_tuning_cards_profile_title)
    val profileDescription = stringResource(R.string.agent_tuning_cards_profile_description)
    val currentProfileLabel = stringResource(R.string.agent_tuning_cards_profile_label_current)
    val notEstablishedLabel = stringResource(R.string.agent_tuning_cards_profile_not_established)
    val recordVerificationLabel =
        stringResource(R.string.agent_tuning_cards_profile_label_record_verification)
    val engineJobLabel = stringResource(R.string.agent_tuning_cards_profile_label_engine_job)
    val reloadRequiredNotice = stringResource(R.string.agent_tuning_cards_reload_required)
    val pendingRowLabel = stringResource(R.string.agent_tuning_cards_pending_label)
    val stagedLabel = stringResource(R.string.agent_tuning_cards_pending_staged)
    val rollbackRowLabel = stringResource(R.string.agent_tuning_cards_rollback_label)
    val previousStableLabel = stringResource(R.string.agent_tuning_cards_rollback_previous_stable)
    val tuningModeTitle = stringResource(R.string.agent_tuning_cards_tuning_mode)
    val autoApplyTitle = stringResource(R.string.agent_tuning_cards_auto_apply_title)
    val autoApplyHint = stringResource(R.string.agent_tuning_cards_auto_apply_hint)
    val startTuningLabel = stringResource(R.string.agent_tuning_cards_start_tuning)
    val pauseLabel = stringResource(R.string.agent_tuning_cards_pause)
    val resumeLabel = stringResource(R.string.agent_tuning_cards_resume)
    val cancelingLabel = stringResource(R.string.agent_tuning_cards_cancel_canceling)
    val cancelJobLabel = stringResource(R.string.agent_tuning_cards_cancel_job)
    val cancelLabel = if (jobState == AgentTuningJobState.CANCELING) cancelingLabel else cancelJobLabel
    val applyAndReloadLabel = stringResource(R.string.agent_tuning_cards_apply_and_reload)
    val discardChangesLabel = stringResource(R.string.agent_tuning_cards_discard_changes)
    val rollbackStableLabel = stringResource(R.string.agent_tuning_cards_rollback_stable)
    val queryJobStateLabel = stringResource(R.string.agent_tuning_cards_query_job_state)
    val footerConnected = stringResource(R.string.agent_tuning_cards_footer_controls_connected)
    val footerMissing = stringResource(R.string.agent_tuning_cards_footer_controls_missing)
    val footerText = if (controlsConnected) footerConnected else footerMissing

    AgentSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(profileTitle, fontWeight = FontWeight.Bold)
                Text(
                    profileDescription,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            RuntimeStatusLine(
                label = currentProfileLabel,
                value = buildString {
                    append(shortIdentifier(state.profileId) ?: notEstablishedLabel)
                    state.revision?.let { append(" · r$it") }
                }
            )
            RuntimeStatusLine(
                label = recordVerificationLabel,
                value = "${state.profileRecordState.label} · ${state.verification.label}"
            )
            RuntimeStatusLine(
                label = engineJobLabel,
                value = "${state.engineLifecycle.label} · ${jobState.label}"
            )

            if (state.reloadRequired) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        reloadRequiredNotice,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }

            pending?.let { value ->
                RuntimeStatusLine(
                    label = pendingRowLabel,
                    value = buildString {
                        append(shortIdentifier(value.profileId) ?: stagedLabel)
                        value.revision?.let { append(" · r$it") }
                        value.summary?.takeIf(String::isNotBlank)?.let { append(" · $it") }
                    }
                )
            }
            rollback?.takeIf { it.available }?.let { value ->
                RuntimeStatusLine(
                    label = rollbackRowLabel,
                    value = buildString {
                        append(shortIdentifier(value.targetProfileId) ?: previousStableLabel)
                        value.targetRevision?.let { append(" · r$it") }
                        value.summary?.takeIf(String::isNotBlank)?.let { append(" · $it") }
                    }
                )
            }

            val progress = state.candidateProgress
            if (state.phase != null || state.etaSeconds != null || progress.total > 0) {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    // Resolved inside the Column content scope: the two formats read `progress` and
                    // `etaSeconds`, and both are needed as a plain String argument of `buildString`.
                    val etaSeconds = state.etaSeconds?.takeIf { it >= 0L }
                    val etaRemainingLabel = if (etaSeconds == null) {
                        null
                    } else if (etaSeconds >= 3600L) {
                        stringResource(
                            R.string.agent_tuning_cards_eta_remaining_hours_minutes,
                            etaSeconds / 3600L,
                            (etaSeconds % 3600L) / 60L
                        )
                    } else if (etaSeconds >= 60L) {
                        stringResource(
                            R.string.agent_tuning_cards_eta_remaining_minutes_seconds,
                            etaSeconds / 60L,
                            etaSeconds % 60L
                        )
                    } else {
                        stringResource(
                            R.string.agent_tuning_cards_eta_remaining_seconds,
                            etaSeconds
                        )
                    }
                    Text(
                        buildString {
                            append(state.phase?.takeIf(String::isNotBlank) ?: jobState.label)
                            etaRemainingLabel?.let { append(" · $it") }
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                    if (progress.total > 0) {
                        val candidateProgressText = stringResource(
                            R.string.agent_tuning_cards_candidates_progress,
                            progress.completed.coerceIn(0, progress.total),
                            progress.total
                        )
                        val passedRejectedText = stringResource(
                            R.string.agent_tuning_cards_candidates_passed_rejected,
                            progress.passed,
                            progress.rejected
                        )
                        LinearProgressIndicator(
                            progress = { progress.fraction },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            buildString {
                                append(candidateProgressText)
                                progress.currentCandidate?.takeIf(String::isNotBlank)?.let { append(" · $it") }
                                append(" · ")
                                append(passedRejectedText)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text(tuningModeTitle, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Medium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    AgentTuningMode.entries.forEach { mode ->
                        McaChip(
                            selected = selectedMode == mode,
                            onClick = { selectedMode = mode },
                            enabled = !jobState.isActive && !state.isBusy,
                            label = { Text(mode.label) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(autoApplyTitle, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            autoApplyHint,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    McaSwitch(
                        checked = autoApply,
                        onCheckedChange = { autoApply = it },
                        contentDescription = autoApplyTitle,
                        enabled = !jobState.isActive && !state.isBusy
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                McaButton(style = McaButtonStyle.Primary,
                    onClick = { onStartTuning?.invoke(selectedMode, autoApply) },
                    enabled = onStartTuning != null && !state.isBusy && state.loadedModelName != null && jobState.canStart,
                    modifier = Modifier.weight(1f),
                    size = McaButtonSize.CardAction
                ) {
                    Text(startTuningLabel)
                }
                McaButton(style = McaButtonStyle.Outlined,
                    onClick = { onPauseTuning?.invoke() },
                    enabled = onPauseTuning != null &&
                        jobState.canPauseSearch(pending?.readyToApply == true),
                    modifier = Modifier.weight(1f),
                    size = McaButtonSize.CardAction
                ) {
                    Text(pauseLabel)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                McaButton(style = McaButtonStyle.Outlined,
                    onClick = { onResumeTuning?.invoke() },
                    enabled = onResumeTuning != null &&
                        jobState.canResumeSearch(pending?.readyToApply == true),
                    modifier = Modifier.weight(1f),
                    size = McaButtonSize.CardAction
                ) {
                    Text(resumeLabel)
                }
                McaButton(style = McaButtonStyle.Outlined,
                    onClick = { onCancelTuning?.invoke() },
                    enabled = onCancelTuning != null &&
                        jobState.canCancelSearch(pending?.readyToApply == true),
                    modifier = Modifier.weight(1f),
                    size = McaButtonSize.CardAction
                ) {
                    Text(cancelLabel)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                McaButton(style = McaButtonStyle.Primary,
                    onClick = { onApplyPendingProfile?.invoke() },
                    enabled = onApplyPendingProfile != null &&
                        pending?.readyToApply == true &&
                        !state.isBusy &&
                        jobState.canApplyPendingWhenIdle,
                    modifier = Modifier.weight(1f),
                    size = McaButtonSize.CardAction
                ) {
                    Text(applyAndReloadLabel)
                }
                McaButton(style = McaButtonStyle.Outlined,
                    onClick = { onDiscardPendingProfile?.invoke() },
                    enabled = onDiscardPendingProfile != null && pending?.readyToApply == true && !state.isBusy,
                    modifier = Modifier.weight(1f),
                    size = McaButtonSize.CardAction
                ) {
                    Text(discardChangesLabel)
                }
            }
            McaButton(style = McaButtonStyle.Outlined,
                onClick = { onRollbackProfile?.invoke() },
                enabled = onRollbackProfile != null && rollback?.available == true && !state.isBusy,
                modifier = Modifier.fillMaxWidth(),
                size = McaButtonSize.CardAction
            ) {
                Text(rollbackStableLabel)
            }
            McaButton(style = McaButtonStyle.Text,
                onClick = { onQueryTuningJob?.invoke() },
                enabled = onQueryTuningJob != null,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(queryJobStateLabel)
            }
            Text(
                footerText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun RuntimeStatusLine(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Text(
            label,
            modifier = Modifier.weight(0.36f),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            value,
            modifier = Modifier.weight(0.64f),
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium
        )
    }
}

/**
 * W9: stable copy for the recommendation card so runtime updates do not rebuild it.
 *
 * The three tag values stay numeric on purpose. AgentScreen.kt builds this object inside
 * `remember(recommendation) { ... }`, which is not a composable scope and therefore cannot call
 * `stringResource`; [RecommendationCard] formats them in its own scope instead.
 */
internal data class RecommendationCardUi(
    val riskLabel: String,
    val explanation: String,
    val nCtx: Int,
    val nThreads: Int,
    val nPredict: Int,
    val reason: String
)

internal fun recommendationCardUi(recommendation: AgentRecommendation): RecommendationCardUi =
    RecommendationCardUi(
        riskLabel = recommendation.risk.name,
        explanation = recommendation.explanation,
        nCtx = recommendation.tuningPlan.nCtx,
        nThreads = recommendation.tuningPlan.nThreads,
        nPredict = recommendation.tuningPlan.nPredict,
        reason = recommendation.tuningPlan.reason
    )

/**
 * W9: stable copy for one candidate row; [modelId] doubles as the list's stable key.
 *
 * Like [RecommendationCardUi] this only carries the advisor's raw values: it is built inside
 * `remember(recommendation) { ... }` in AgentScreen.kt, which cannot call `stringResource`, so
 * [CandidateCard] formats the row text in its own scope.
 */
internal data class CandidateCardUi(
    val modelId: String,
    val displayName: String,
    val source: String,
    val parametersB: Double?,
    val quant: String?,
    val score: Int,
    val expectedDecodeTpsRange: String,
    val memoryRisk: String,
    val reason: String
)

internal fun candidateCardUi(candidate: AgentCandidate): CandidateCardUi =
    CandidateCardUi(
        modelId = candidate.model.id,
        displayName = candidate.model.displayName,
        source = candidate.model.source,
        parametersB = candidate.model.parametersB,
        quant = candidate.model.quant,
        score = candidate.score,
        expectedDecodeTpsRange = candidate.expectedDecodeTpsRange,
        memoryRisk = candidate.memoryRisk,
        reason = candidate.reason
    )

@Composable
internal fun RecommendationCard(
    ui: RecommendationCardUi,
    onApplyRecommendation: () -> Unit
) {
    // Resolved here in the composable scope: both labels are forwarded into slots that are evaluated
    // as lambdas, where `stringResource` cannot be called.
    val recommendationTitle = stringResource(R.string.agent_tuning_cards_recommendation_title)
    val applyParamsLabel = stringResource(R.string.agent_tuning_cards_apply_params)
    // The three tags are formatted here because [RecommendationCardUi] only carries numbers.
    val contextTag = stringResource(R.string.agent_tuning_cards_recommendation_context, ui.nCtx)
    val threadsTag = stringResource(R.string.agent_tuning_cards_recommendation_threads, ui.nThreads)
    val replyTag = stringResource(R.string.agent_tuning_cards_recommendation_reply, ui.nPredict)

    AgentSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(McaIcons.Tune, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Text(recommendationTitle, fontWeight = FontWeight.Bold)
                }
                RiskBadge(ui.riskLabel)
            }
            Text(ui.explanation, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StaticStatusTag(contextTag)
                StaticStatusTag(threadsTag)
                StaticStatusTag(replyTag)
            }
            if (ui.reason.isNotBlank()) {
                Text(ui.reason, style = MaterialTheme.typography.bodySmall)
            }
            McaButton(style = McaButtonStyle.Primary,
                onClick = onApplyRecommendation,
                modifier = Modifier.fillMaxWidth(),
                size = McaButtonSize.CardAction
            ) {
                Text(applyParamsLabel)
            }
        }
    }
}

// Preserve chip-equivalent density without exposing click semantics.
@Composable
internal fun StaticStatusTag(text: String, modifier: Modifier = Modifier) {
    // Layout is driven only by the current label; the outgoing label is drawn in a matchParentSize
    // overlay, so this cross-fade never changes the tag's measured size or the row geometry.
    val outgoingLabel = remember { mutableStateOf<String?>(null) }
    val outgoingAlpha = remember { Animatable(1f) }
    val shownLabel = remember { mutableStateOf(text) }
    LaunchedEffect(text) {
        if (text == shownLabel.value) return@LaunchedEffect
        outgoingLabel.value = shownLabel.value
        shownLabel.value = text
        outgoingAlpha.snapTo(1f)
        outgoingAlpha.animateTo(0f, McaMotion.fade(160))
        outgoingLabel.value = null
    }
    Surface(
        modifier = modifier.heightIn(min = 32.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(8.dp)
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            outgoingLabel.value?.let { previous ->
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .graphicsLayer { alpha = outgoingAlpha.value },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = previous,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun RiskBadge(label: String) {
    // Resolved here in the composable scope: the badge text used to be built by a pure helper, which
    // cannot read resources. The two `when (label.lowercase())` blocks below stay untouched because
    // they only pick colors from the advisor's English risk names, never from translated copy.
    val riskNameLabel = when (label.lowercase()) {
        "low" -> stringResource(R.string.agent_tuning_cards_risk_low)
        "medium" -> stringResource(R.string.agent_tuning_cards_risk_medium)
        "high" -> stringResource(R.string.agent_tuning_cards_risk_high)
        "blocked" -> stringResource(R.string.agent_tuning_cards_risk_blocked)
        else -> stringResource(R.string.agent_tuning_cards_risk_unknown)
    }
    val riskBadgeText = stringResource(R.string.agent_tuning_cards_risk_badge, riskNameLabel)
    val dark = LocalMcaDarkTheme.current
    val key = label.lowercase()
    val accent = when (key) {
        "low" -> if (dark) Color(0xFF81C995) else Color(0xFF137333)
        "medium" -> if (dark) Color(0xFFFDD663) else Color(0xFFB06000)
        else -> if (dark) Color(0xFFF28B82) else Color(0xFFC5221F)
    }
    val container = when (key) {
        "low" -> if (dark) Color(0xFF81C995).copy(alpha = 0.16f) else Color(0xFFE6F4EA)
        "medium" -> if (dark) Color(0xFFFDD663).copy(alpha = 0.16f) else Color(0xFFFFF4D7)
        else -> if (dark) Color(0xFFF28B82).copy(alpha = 0.18f) else Color(0xFFFCE8E6)
    }
    Surface(
        color = container,
        shape = McaShape.Capsule,
        border = BorderStroke(McaHairline.Width, accent.copy(alpha = if (dark) 0.28f else 0.18f))
    ) {
        Text(
            riskBadgeText,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = accent
        )
    }
}

@Composable
internal fun CandidateCard(ui: CandidateCardUi) {
    // Every string is resolved here: [CandidateCardUi] only carries the advisor's raw values because
    // it is built inside `remember(recommendation) { ... }` in AgentScreen.kt.
    val candidateTitle = stringResource(R.string.agent_tuning_cards_candidate_title)
    val unknownQuantLabel = stringResource(R.string.agent_tuning_cards_candidate_quant_unknown)
    val matchLabel = stringResource(R.string.agent_tuning_cards_candidate_match, ui.score)
    val expectationText = stringResource(
        R.string.agent_tuning_cards_candidate_expectation,
        ui.expectedDecodeTpsRange,
        ui.memoryRisk
    )
    val sourceLabel = candidateSourceLabel(ui.source)
    val title = shortName(ui.displayName) ?: candidateTitle
    // Only the " · " separator and the billion-parameter unit stay in code; every wording is a resource.
    val specification = buildString {
        append(sourceLabel)
        append(" · ")
        append(ui.parametersB?.toString() ?: "?")
        append("B · ")
        append(ui.quant ?: unknownQuantLabel)
        append(" · ")
        append(matchLabel)
    }
    AgentSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(title, fontWeight = FontWeight.Bold)
            Text(specification)
            Text(expectationText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(ui.reason, style = MaterialTheme.typography.bodySmall)
        }
    }
}

private fun shortIdentifier(value: String?): String? =
    value?.takeIf { it.isNotBlank() }?.let {
        if (it.length > 20) "${it.take(9)}…${it.takeLast(7)}" else it
    }

// Resolved in the composable scope of [CandidateCard]; the advisor's source ids stay untranslated
// when they are unknown, only the empty case falls back to a resource.
@Composable
private fun candidateSourceLabel(source: String): String = when (source.lowercase()) {
    "local" -> stringResource(R.string.agent_tuning_cards_candidate_source_local)
    "modelscope" -> stringResource(R.string.agent_tuning_cards_candidate_source_modelscope)
    else -> if (source.isBlank()) {
        stringResource(R.string.agent_tuning_cards_candidate_source_unknown)
    } else {
        source
    }
}
