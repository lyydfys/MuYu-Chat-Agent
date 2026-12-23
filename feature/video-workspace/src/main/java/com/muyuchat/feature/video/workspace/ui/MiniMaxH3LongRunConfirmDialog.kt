package com.muyuchat.feature.video.workspace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaDialog
import com.muyuchat.feature.video.workspace.MiniMaxH3EtaEstimator
import com.muyuchat.feature.video.workspace.R

/**
 * Advisory confirmation shown when an estimated MiniMax-H3 run exceeds 30 minutes.
 * Never blocks submission: the user can always proceed immediately or silence future prompts.
 */
@Composable
internal fun MiniMaxH3LongRunConfirmDialog(
    etaSeconds: Int,
    onConfirm: (dontAskAgain: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var dontAskAgain by remember { mutableStateOf(false) }
    val etaLabel = MiniMaxH3EtaEstimator.formatDuration(etaSeconds)
    val titleText = stringResource(R.string.video_mmh3_long_run_title)
    val bodyText = stringResource(R.string.video_mmh3_long_run_body, etaLabel)
    val dontAskText = stringResource(R.string.video_mmh3_long_run_dont_ask)
    val confirmLabel = stringResource(R.string.video_mmh3_long_run_confirm)
    val confirmA11y = stringResource(R.string.video_mmh3_long_run_confirm_a11y)
    val cancelLabel = stringResource(R.string.video_mmh3_long_run_cancel)
    val cancelA11y = stringResource(R.string.video_mmh3_long_run_cancel_a11y)

    McaDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("video.mmh3.long_run_dialog"),
        title = { Text(titleText) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    bodyText,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = dontAskAgain,
                        onCheckedChange = { dontAskAgain = it },
                    )
                    Text(
                        dontAskText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            A11yLabeledControl(
                contentDescription = confirmA11y,
                onClick = { onConfirm(dontAskAgain) },
            ) {
                McaButton(
                    onClick = { onConfirm(dontAskAgain) },
                    style = McaButtonStyle.Primary,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("video.mmh3.long_run_confirm"),
                ) {
                    Text(confirmLabel)
                }
            }
        },
        dismissButton = {
            A11yLabeledControl(
                contentDescription = cancelA11y,
                onClick = onDismiss,
            ) {
                McaButton(
                    onClick = onDismiss,
                    style = McaButtonStyle.Text,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(cancelLabel)
                }
            }
        },
    )
}
