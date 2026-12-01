package com.muyuchat.feature.video.workspace.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaShape
import com.muyuchat.core.designsystem.McaSoftGlassTier
import com.muyuchat.core.designsystem.mcaSoftGlass
import com.muyuchat.core.video.contract.VideoRunProjection
import com.muyuchat.core.video.contract.VideoRunState
import com.muyuchat.feature.video.workspace.R
import com.muyuchat.feature.video.workspace.VideoWorkspaceViewModel

/**
 * Real run status of the video owner (V1-05). Shows the active projection's state, stage, step
 * progress, resource state and error verbatim. Step percentages exist only when the owner
 * reported both step and total; the unwired state keeps the original honest copy.
 *
 * Copy lives in values/strings_videow_video_run_status_section.xml. The state, stage, resource-state
 * and progress labels stay owned by VideoWorkspacePresentation.kt and are wrapped, not re-formatted.
 */
@Composable
internal fun VideoRunStatusSection(viewModel: VideoWorkspaceViewModel) {
    val activeRun by viewModel.activeRun.collectAsStateWithLifecycle()
    val runsError by viewModel.runsError.collectAsStateWithLifecycle()
    val retryNotice by viewModel.retryNotice.collectAsStateWithLifecycle()
    val title = stringResource(R.string.video_run_status_section_title)
    val unwiredBody = stringResource(R.string.video_run_status_section_unwired)
    // The port failure detail is a runtime value, so the template keeps the sentence structure.
    val loadFailedBody = stringResource(
        R.string.video_run_status_section_load_failed,
        runsError.orEmpty(),
    )
    val reloadDescription = stringResource(R.string.video_run_status_section_reload_a11y)
    val retryLabel = stringResource(R.string.video_run_status_section_retry)
    val emptyBody = stringResource(R.string.video_run_status_section_empty)
    Column(Modifier.padding(top = 16.dp).testTag("video.run_status")) {
        Text(
            title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(8.dp))
        when {
            !viewModel.executionWired -> Text(
                unwiredBody,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            runsError != null -> {
                Text(
                    loadFailedBody,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                Spacer(Modifier.height(6.dp))
                A11yLabeledControl(
                    contentDescription = reloadDescription,
                    onClick = viewModel::refreshRuns,
                ) {
                    McaButton(
                        onClick = viewModel::refreshRuns,
                        style = McaButtonStyle.Outlined,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("video.run_retry"),
                    ) {
                        Text(retryLabel)
                    }
                }
            }

            activeRun == null -> Text(
                emptyBody,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            else -> VideoRunStatusCard(
                run = activeRun!!,
                retryNotice = retryNotice,
                onCancel = { viewModel.requestCancel(activeRun!!.runId) },
                onRetry = { viewModel.retry(activeRun!!.runId) },
            )
        }
    }
}

@Composable
private fun VideoRunStatusCard(
    run: VideoRunProjection,
    retryNotice: String?,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
) {
    // Each label is resolved once and shared by the visible line and the spoken name.
    val stateLabel = videoRunStateLabel(run.state)
    val stageLabel = videoRunStageLabel(run.stage)
    val resourceStateLabel = videoResourceStateLabel(run.resourceState)
    val progress = videoRunProgress(run.step, run.stepTotal)
    // `Modifier.semantics {}` is not a composable scope, so every spoken segment is built here.
    val a11yStateStage = stringResource(
        R.string.video_run_status_section_a11y_state_stage,
        stateLabel,
        stageLabel,
    )
    val a11yProgressSegment = if (progress != null) {
        stringResource(R.string.video_run_status_section_a11y_progress_segment, progress)
    } else {
        null
    }
    val a11yResourceSegment = stringResource(
        R.string.video_run_status_section_a11y_resource_segment,
        resourceStateLabel,
    )
    val stateLine = stringResource(R.string.video_run_status_section_state, stateLabel)
    val stageLine = if (progress != null) {
        stringResource(
            R.string.video_run_status_section_stage_with_progress,
            stageLabel,
            progress,
        )
    } else {
        stringResource(R.string.video_run_status_section_stage, stageLabel)
    }
    val snapshotLine = stringResource(
        R.string.video_run_status_section_revision_attempt,
        run.revisionId.value,
        run.attemptId.value,
    )
    val errorCodeLine = stringResource(
        R.string.video_run_status_section_error_code,
        run.errorCode?.name.orEmpty(),
    )
    val publishedLine = stringResource(
        R.string.video_run_status_section_output_published,
        run.outputMediaId?.value.orEmpty(),
    )
    val cancelLabel = stringResource(R.string.video_run_status_section_cancel)
    val cancelDescription = stringResource(R.string.video_run_status_section_cancel_a11y)
    val runStateDescription = stringResource(
        R.string.video_run_status_section_state_a11y,
        stateLabel,
    )
    val retryActionLabel = if (run.state == VideoRunState.COMPLETED) {
        stringResource(R.string.video_run_status_section_restart)
    } else {
        stringResource(R.string.video_run_status_section_retry)
    }
    val retryActionDescription = if (run.state == VideoRunState.COMPLETED) {
        stringResource(R.string.video_run_status_section_restart_task_a11y)
    } else {
        stringResource(R.string.video_run_status_section_retry_task_a11y)
    }
    val updatedLine = stringResource(
        R.string.video_run_status_section_updated_at,
        formatVideoCreatedAt(run.updatedAtMs),
    )
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = McaShape.Card,
        border = BorderStroke(McaHairline.Width, McaHairline.default()),
        modifier = Modifier
            .fillMaxWidth()
            .mcaSoftGlass(McaShape.Card, McaSoftGlassTier.Regular, sampleBackdrop = false)
            .testTag("video.run_card")
            .semantics {
                contentDescription = buildString {
                    append(a11yStateStage)
                    a11yProgressSegment?.let { append(it) }
                    append(a11yResourceSegment)
                }
            },
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stateLine,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    color = runStateColor(run.state),
                )
                Spacer(Modifier.weight(1f))
                Text(
                    resourceStateLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                stageLine,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                snapshotLine,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (run.errorCode != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    errorCodeLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            run.errorDetail?.let { detail ->
                Text(
                    detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("video.run_error"),
                )
            }
            if (run.outputMediaId != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    publishedLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (run.state in CANCELABLE_STATES) {
                Spacer(Modifier.height(8.dp))
                A11yLabeledControl(
                    contentDescription = cancelDescription,
                    stateDescription = runStateDescription,
                    onClick = onCancel,
                ) {
                    McaButton(
                        onClick = onCancel,
                        style = McaButtonStyle.Outlined,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("video.run_cancel"),
                    ) {
                        Text(cancelLabel)
                    }
                }
            }
            if (run.state in RETRYABLE_STATES) {
                Spacer(Modifier.height(8.dp))
                A11yLabeledControl(
                    contentDescription = retryActionDescription,
                    stateDescription = runStateDescription,
                    onClick = onRetry,
                ) {
                    McaButton(
                        onClick = onRetry,
                        style = McaButtonStyle.Outlined,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("video.run_retry_action"),
                    ) {
                        Text(retryActionLabel)
                    }
                }
            }
            retryNotice?.let { notice ->
                Spacer(Modifier.height(4.dp))
                Text(
                    notice,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("video.run_retry_error"),
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                updatedLine,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private val CANCELABLE_STATES = setOf(
    VideoRunState.QUEUED,
    VideoRunState.PREPARING,
    VideoRunState.CONDITIONING,
    VideoRunState.SAMPLING,
    VideoRunState.DECODING,
    VideoRunState.ENCODING,
    VideoRunState.PUBLISHING,
    VideoRunState.CANCEL_REQUESTED,
)

/** Terminal states the owner can explicitly retry with a new attempt on the frozen snapshot. */
private val RETRYABLE_STATES = setOf(
    VideoRunState.COMPLETED,
    VideoRunState.FAILED,
    VideoRunState.CANCELLED,
    VideoRunState.INTERRUPTED,
)

@Composable
private fun runStateColor(state: VideoRunState) = when (state) {
    VideoRunState.COMPLETED -> MaterialTheme.colorScheme.primary
    VideoRunState.FAILED,
    VideoRunState.INTERRUPTED,
    VideoRunState.CANCELLED,
    -> MaterialTheme.colorScheme.error

    else -> MaterialTheme.colorScheme.onSurface
}
