package com.muyuchat.feature.chat

import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource

@Composable
fun ModelImportDialog(
    visible: Boolean,
    onDismissRequest: () -> Unit,
    onImportDirectory: (Boolean) -> Unit,
    onImportFiles: (Boolean) -> Unit
) {
    if (!visible) return
    var modelImportTextOnly by rememberSaveable { mutableStateOf(false) }
    ImeAwareAlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(stringResource(R.string.chat_shell_dialogs_model_import_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.chat_shell_dialogs_model_import_hint))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = modelImportTextOnly, onCheckedChange = { modelImportTextOnly = it })
                    Text(stringResource(R.string.chat_shell_dialogs_model_import_text_only))
                }
                Text(stringResource(R.string.chat_shell_dialogs_model_import_text_only_hint))
                McaButton(style = McaButtonStyle.Text,onClick = {
                    onDismissRequest()
                    onImportDirectory(modelImportTextOnly)
                }) { Text(stringResource(R.string.chat_shell_dialogs_model_import_choose_directory)) }
                McaButton(style = McaButtonStyle.Text,onClick = {
                    onDismissRequest()
                    onImportFiles(modelImportTextOnly)
                }) { Text(stringResource(R.string.chat_shell_dialogs_model_import_choose_file_zip)) }
            }
        },
        confirmButton = { McaButton(style = McaButtonStyle.Text,onClick = onDismissRequest) { Text(stringResource(R.string.chat_shell_dialogs_cancel)) } }
    )
}

@Composable
fun AppUpdatePromptDialog(
    versionName: String?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    if (versionName == null) return
    ImeAwareAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chat_shell_dialogs_update_title)) },
        text = {
            Text(stringResource(R.string.chat_shell_dialogs_update_message, versionName))
        },
        confirmButton = {
            McaButton(style = McaButtonStyle.Text,onClick = onConfirm) { Text(stringResource(R.string.chat_shell_dialogs_update_view)) }
        },
        dismissButton = {
            McaButton(style = McaButtonStyle.Text,onClick = onDismiss) { Text(stringResource(R.string.chat_shell_dialogs_update_later)) }
        }
    )
}

@Composable
fun ChatBrowserDialogs(
    internalBrowserUrl: String?,
    onDismissInternalBrowser: () -> Unit,
    browserTask: BrowserTask?,
    onBrowserTaskEvent: (BrowserTaskEvent) -> Unit
) {
    internalBrowserUrl?.let { url ->
        InternalBrowserDialog(
            initialUrl = url,
            onDismiss = onDismissInternalBrowser
        )
    }
    browserTask?.takeIf { task ->
        task.phase == BrowserTaskPhase.QUEUED || task.windowVisible
    }?.let { task ->
        InternalBrowserDialog(
            task = task,
            onTaskEvent = onBrowserTaskEvent,
            onDismiss = {
                onBrowserTaskEvent(BrowserTaskEvent(task.taskId, task.navigationId, BrowserTaskAction.CANCEL))
            }
        )
    }
}
