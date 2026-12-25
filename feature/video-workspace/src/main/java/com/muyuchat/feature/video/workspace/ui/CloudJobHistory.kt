package com.muyuchat.feature.video.workspace.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaDialog
import com.muyuchat.core.video.contract.CloudVideoConfig
import com.muyuchat.core.video.contract.CloudVideoStage
import com.muyuchat.feature.video.workspace.R
import com.muyuchat.feature.video.workspace.VideoWorkspaceViewModel

@Composable
internal fun CloudJobHistory(
    viewModel: VideoWorkspaceViewModel,
    config: CloudVideoConfig,
    stage: CloudVideoStage,
    onResume: () -> Unit,
) {
    val ids by viewModel.cloudHistory.collectAsStateWithLifecycle()
    var show by remember(config) { mutableStateOf(false) }
    var removing by remember(config) { mutableStateOf<String?>(null) }
    LaunchedEffect(viewModel, config, stage) { viewModel.refreshCloudHistory() }
    val failed by viewModel.cloudHistoryFailed.collectAsStateWithLifecycle()
    if (failed && config.isConfigured) {
        McaButton(onClick = viewModel::refreshCloudHistory, style = McaButtonStyle.Outlined) {
            Text(stringResource(R.string.video_retry_history))
        }
    }
    if (ids.isEmpty() || !config.isConfigured) return
    val title = stringResource(R.string.video_pending_jobs, ids.size)
    McaButton(onClick = { show = true }, style = McaButtonStyle.Tonal) { Text(title) }
    if (!show) return
    McaDialog(
        onDismissRequest = { show = false; removing = null },
        title = { Text(title) },
        text = {
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                items(ids, key = { it }) { id ->
                    Column {
                        Text(id, maxLines = 2)
                        if (removing == id) Text(stringResource(R.string.video_forget_warning))
                        Row {
                            McaButton(onClick = {
                                show = false
                                removing = null
                                onResume()
                                viewModel.resumeCloudVideo(id)
                            }, style = McaButtonStyle.Tonal) { Text(stringResource(R.string.video_resume_job)) }
                            McaButton(onClick = {
                                if (removing == id) {
                                    viewModel.forgetCloudVideo(id)
                                    removing = null
                                } else removing = id
                            }, style = McaButtonStyle.Outlined) {
                                Text(stringResource(if (removing == id) R.string.video_confirm_forget else R.string.video_forget_job))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            McaButton(onClick = { show = false; removing = null }, style = McaButtonStyle.Tonal) {
                Text(stringResource(R.string.video_close_jobs))
            }
        },
    )
}
