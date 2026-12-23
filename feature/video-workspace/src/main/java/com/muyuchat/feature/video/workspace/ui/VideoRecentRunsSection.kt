package com.muyuchat.feature.video.workspace.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.muyuchat.core.video.contract.VideoRunProjection
import com.muyuchat.core.video.contract.VideoRunState
import com.muyuchat.feature.video.workspace.R
import com.muyuchat.feature.video.workspace.VideoWorkspaceViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Newest-first list of the owner's runs. The page edits the graph; this is the only place a caller
 * (UI or Local API) can see that a submitted run exists and how it ended, without leaving the page.
 */
@Composable
internal fun VideoRecentRunsSection(
    viewModel: VideoWorkspaceViewModel,
    showTechnicalIds: Boolean = true,
) {
    val runs by viewModel.runs.collectAsStateWithLifecycle()
    val media by viewModel.media.collectAsStateWithLifecycle()
    var playingMediaId by rememberSaveable { mutableStateOf<String?>(null) }
    val playingMedia = playingMediaId?.let { id -> media.firstOrNull { it.mediaId.value == id } }
    LaunchedEffect(media, playingMediaId) {
        if (playingMediaId != null && playingMedia == null) playingMediaId = null
    }
    if (runs.isEmpty()) return
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp)
            .testTag("video.recent_runs"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            stringResource(R.string.video_recent_runs_title),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
        runs.take(6).forEach { run ->
            val linkedMedia = run.outputMediaId?.let { id -> media.firstOrNull { it.mediaId == id } }
            RecentRunRow(
                run = run,
                showTechnicalIds = showTechnicalIds,
                onPlay = linkedMedia?.let { item -> { playingMediaId = item.mediaId.value } },
            )
        }
    }
    if (playingMedia != null) {
        VideoPlayerDialog(
            media = playingMedia,
            onDismiss = { playingMediaId = null },
        )
    }
}

@Composable
private fun RecentRunRow(
    run: VideoRunProjection,
    showTechnicalIds: Boolean,
    onPlay: (() -> Unit)?,
) {
    val rowModifier = if (onPlay != null) {
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClick = onPlay)
            .padding(horizontal = 4.dp, vertical = 4.dp)
    } else {
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 2.dp)
    }
    Row(
        modifier = rowModifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (showTechnicalIds) run.state.name else videoRunStateLabel(run.state),
            style = MaterialTheme.typography.labelMedium,
            color = when (run.state) {
                VideoRunState.COMPLETED -> MaterialTheme.colorScheme.primary
                VideoRunState.FAILED, VideoRunState.INTERRUPTED -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
        Text(
            recentRunSummary(run, showTechnicalIds = showTechnicalIds),
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (onPlay != null) {
            Text(
                stringResource(R.string.video_recent_runs_play_hint),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

/** One line of facts for a run row; pure so JVM tests can pin both technical and consumer formats. */
internal fun recentRunSummary(
    run: VideoRunProjection,
    showTechnicalIds: Boolean = true,
): String {
    val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(run.createdAtMs))
    val step = run.step?.let { current ->
        run.stepTotal?.let { total -> "$current/$total" } ?: current.toString()
    }
    val errorCode = run.errorCode
    val stageLabel = if (showTechnicalIds) run.stage.name else videoRunStageLabel(run.stage)
    val outcome = when {
        errorCode != null -> if (showTechnicalIds) errorCode.name else "失败"
        run.outputMediaId != null -> "已出片"
        showTechnicalIds -> run.stage.name
        else -> null
    }
    return buildString {
        append(time)
        append(" · ").append(stageLabel)
        if (step != null) append(" · ").append(step)
        if (outcome != null && outcome != stageLabel) append(" · ").append(outcome)
        if (showTechnicalIds) {
            run.runId.value.takeLast(8).let { append(" · ").append(it) }
        }
    }
}
