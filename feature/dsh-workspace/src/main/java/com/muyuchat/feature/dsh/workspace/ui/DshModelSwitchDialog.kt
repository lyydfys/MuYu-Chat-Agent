package com.muyuchat.feature.dsh.workspace.ui

import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaDialog

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.muyuchat.feature.dsh.workspace.DshModelSwitchState
import com.muyuchat.feature.dsh.workspace.R

/**
 * Model panel launched from the DSH floating ball.
 *
 * The list is MCA's downloaded local models (the same source as the chat picker). Selecting one
 * submits the production load/switch owner; once that owner reports the model active, the user gets
 * one explicit "restart DSH" action because the official provider freezes its model list per host
 * generation. Nothing here invents a loaded state: the active id and the loading stage come from the
 * host projection.
 *
 * Every user-visible string is resolved from strings_dshwor_dsh_model_switch_dialog.xml and its
 * values-en counterpart, so no copy is inlined in this file.
 */
@Composable
internal fun DshModelSwitchDialog(
    state: DshModelSwitchState,
    pendingModelId: String?,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val pendingLoaded = pendingModelId != null && state.activeModelId == pendingModelId

    // Copy is resolved in the composable scope so the dialog lambdas below only pass plain strings
    // into Text; the per-row status labels are shared by the loaded / selected branches.
    val titleLabel = stringResource(R.string.dsh_model_switch_dialog_title)
    val descriptionLabel = stringResource(R.string.dsh_model_switch_dialog_description)
    val emptyLabel = stringResource(R.string.dsh_model_switch_dialog_empty)
    val loadedLabel = stringResource(R.string.dsh_model_switch_dialog_loaded)
    val loadingLabel = stringResource(R.string.dsh_model_switch_dialog_loading)
    val selectedLabel = stringResource(R.string.dsh_model_switch_dialog_selected)
    val readyLabel = stringResource(R.string.dsh_model_switch_dialog_ready)
    val closeLabel = stringResource(R.string.dsh_model_switch_dialog_close)

    McaDialog(
        onDismissRequest = onDismiss,
        title = { Text(titleLabel) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 440.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    descriptionLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (state.status != null) {
                    Text(
                        state.status,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                if (state.choices.isEmpty()) {
                    Text(emptyLabel, style = MaterialTheme.typography.bodyMedium)
                }
                state.choices.forEach { choice ->
                    val selected = pendingModelId == choice.modelId
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !state.busy) { onSelect(choice.modelId) }
                            .padding(vertical = 10.dp, horizontal = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(choice.label, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                choice.detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (choice.loaded) {
                            Text(loadedLabel, style = MaterialTheme.typography.labelMedium)
                        } else if (selected) {
                            Text(
                                if (state.busy) loadingLabel else selectedLabel,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
                if (pendingLoaded) {
                    Text(
                        readyLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        },
        confirmButton = {
            McaButton(style = McaButtonStyle.Text, onClick = onDismiss) { Text(closeLabel) }
        }
    )
}
