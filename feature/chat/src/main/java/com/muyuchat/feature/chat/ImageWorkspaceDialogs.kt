package com.muyuchat.feature.chat

import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.muyuchat.core.designsystem.McaDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun ImageWorkspaceDeleteDialog(
    pendingDeleteIds: Set<String>,
    onConfirmDelete: (List<String>) -> Unit,
    onDismiss: () -> Unit
) {
    if (pendingDeleteIds.isEmpty()) return
    val isSingleSelection = pendingDeleteIds.size == 1
    val deleteTitle = if (isSingleSelection) {
        stringResource(R.string.image_workspace_dialogs_delete_single_title)
    } else {
        stringResource(R.string.image_workspace_dialogs_delete_batch_title)
    }
    val deleteMessage = if (isSingleSelection) {
        stringResource(R.string.image_workspace_dialogs_delete_single_message)
    } else {
        stringResource(
            R.string.image_workspace_dialogs_delete_batch_message,
            pendingDeleteIds.size
        )
    }
    McaDialog(
        onDismissRequest = onDismiss,
        title = { Text(deleteTitle) },
        text = { Text(deleteMessage) },
        confirmButton = {
            McaButton(style = McaButtonStyle.Text,
                onClick = { onConfirmDelete(pendingDeleteIds.toList()) }
            ) {
                Text(
                    stringResource(R.string.image_workspace_dialogs_delete_confirm),
                    color = MaterialTheme.colorScheme.error
                )
            }
        },
        dismissButton = {
            McaButton(style = McaButtonStyle.Text,onClick = onDismiss) {
                Text(stringResource(R.string.image_workspace_dialogs_cancel))
            }
        }
    )
}

@Composable
internal fun ImageWorkspaceBackupDialogHost(
    show: Boolean,
    backupState: ImageLibraryBackupUiState,
    images: List<ImageAssetUiItem>,
    onExportBackup: (String, Boolean) -> Unit,
    onImportBackup: (String) -> Unit,
    onCancelBackup: () -> Unit,
    onDismiss: () -> Unit
) {
    if (!show) return
    var backupFavoritesOnly by rememberSaveable { mutableStateOf(false) }
    val backupExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        uri?.let { onExportBackup(it.toString(), backupFavoritesOnly) }
    }
    val backupImportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { onImportBackup(it.toString()) }
    }

    ImageLibraryBackupDialog(
        state = backupState,
        totalCount = images.size,
        totalBytes = images.sumOf(ImageAssetUiItem::sizeBytes),
        favoriteCount = images.count(ImageAssetUiItem::favorite),
        favoriteBytes = images.asSequence()
            .filter(ImageAssetUiItem::favorite)
            .sumOf(ImageAssetUiItem::sizeBytes),
        favoritesOnly = backupFavoritesOnly,
        onFavoritesOnlyChange = { backupFavoritesOnly = it },
        onExport = {
            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            backupExportLauncher.launch("MCA_image_library_$timestamp.zip")
        },
        onImport = {
            backupImportLauncher.launch(arrayOf("application/zip", "application/octet-stream"))
        },
        onCancel = onCancelBackup,
        onDismiss = { if (!backupState.running) onDismiss() }
    )
}
