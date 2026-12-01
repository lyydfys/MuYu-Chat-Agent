package com.muyuchat.feature.chat

import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaChip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import com.muyuchat.feature.chat.ImeAwareAlertDialog as AlertDialog
import com.muyuchat.core.designsystem.McaChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.muyuchat.feature.chat.R

// P9/S24：从 ImageWorkspaceScreens.kt 等值移出的图库支撑簇（备份对话框 + 体积格式化 + 工作态扩展 + 翻译下载行）。
// 原样逐字迁移，未做行为改动；3 个跨区入口按协议提升 internal。
@Composable
// P9/S24: private→internal（跨文件被 ImageWorkspaceScreens 复合区引用）
internal fun ImageLibraryBackupDialog(
    state: ImageLibraryBackupUiState,
    totalCount: Int,
    totalBytes: Long,
    favoriteCount: Int,
    favoriteBytes: Long,
    favoritesOnly: Boolean,
    onFavoritesOnlyChange: (Boolean) -> Unit,
    onExport: () -> Unit,
    onImport: () -> Unit,
    onCancel: () -> Unit,
    onDismiss: () -> Unit
) {
    // i18n: stringResource 只能在 composable 作用域里取。下面这批文案会被 AlertDialog 的
    // title/text/confirmButton 槽位和 chip/button 的 label lambda 引用，统一在这里取好再传下去。
    val backupTitle = stringResource(R.string.image_library_support_screens_backup_title)
    val backupDescription =
        stringResource(R.string.image_library_support_screens_backup_description)
    // 摘要把两组数字和两份体积文案一起交给资源，换行符留在资源里，中英文各自决定断行位置。
    val librarySummary = stringResource(
        R.string.image_library_support_screens_backup_summary,
        totalCount,
        formatImageLibraryBytes(totalBytes),
        favoriteCount,
        formatImageLibraryBytes(favoriteBytes)
    )
    val exportAllLabel = stringResource(
        R.string.image_library_support_screens_backup_export_all
    )
    val favoritesOnlyLabel = stringResource(
        R.string.image_library_support_screens_backup_favorites_only
    )
    val importingProgressLabel = stringResource(
        R.string.image_library_support_screens_progress_importing,
        state.done,
        state.total
    )
    val exportingProgressLabel = stringResource(
        R.string.image_library_support_screens_progress_exporting,
        state.done,
        state.total
    )
    val exportZipLabel = stringResource(R.string.image_library_support_screens_export_zip)
    val mergeRestoreLabel = stringResource(R.string.image_library_support_screens_merge_restore)
    val cancelLabel = stringResource(R.string.image_library_support_screens_cancel)
    val closeLabel = stringResource(R.string.image_library_support_screens_close)

    AlertDialog(
        onDismissRequest = { if (!state.running) onDismiss() },
        title = { Text(backupTitle) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    backupDescription,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    librarySummary,
                    style = MaterialTheme.typography.bodyMedium
                )
                if (!state.running) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        McaChip(
                            selected = !favoritesOnly,
                            onClick = { onFavoritesOnlyChange(false) },
                            label = { Text(exportAllLabel) },
                            modifier = Modifier.weight(1f)
                        )
                        McaChip(
                            selected = favoritesOnly,
                            onClick = { onFavoritesOnlyChange(true) },
                            label = { Text(favoritesOnlyLabel) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                if (state.running) {
                    if (state.total > 0) {
                        LinearProgressIndicator(
                            progress = { state.done.coerceIn(0, state.total).toFloat() / state.total },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    Text(
                        if (state.importing) {
                            importingProgressLabel
                        } else {
                            exportingProgressLabel
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    if (state.message.isNotBlank()) {
                        Text(
                            state.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (state.failed) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.primary
                            }
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        McaButton(style = McaButtonStyle.Primary,
                            onClick = onExport,
                            enabled = if (favoritesOnly) favoriteCount > 0 else totalCount > 0,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(exportZipLabel)
                        }
                        McaButton(style = McaButtonStyle.Primary,
                            onClick = onImport,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(mergeRestoreLabel)
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (state.running) {
                McaButton(style = McaButtonStyle.Text,onClick = onCancel) { Text(cancelLabel) }
            } else {
                McaButton(style = McaButtonStyle.Text,onClick = onDismiss) { Text(closeLabel) }
            }
        }
    )
}

private fun formatImageLibraryBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB")
    var value = bytes.toDouble()
    var index = 0
    while (value >= 1024.0 && index < units.lastIndex) {
        value /= 1024.0
        index++
    }
    return if (index == 0) {
        "${value.toLong()} ${units[index]}"
    } else {
        "${"%.1f".format(value)} ${units[index]}"
    }
}

// P9/S24: private→internal（跨文件被 ImageWorkspaceScreens 复合区引用）
internal val ImageGenerationUiJob.isWorking: Boolean
    get() = !terminal
