package com.muyuchat.mca

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.feature.chat.ImeAwareAlertDialog

@Composable
internal fun ContentImportPreviewDialog(
    preview: ContentImportPreview,
    committing: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit
) {
    // 文案统一在组合作用域顶层取好：对话框槽位与按钮 lambda 里不再直接调 stringResource。
    val titleText = stringResource(R.string.content_import_preview_dialog_title, preview.title)
    val ownerSessionTemplate = stringResource(R.string.content_import_preview_dialog_owner_session)
    val ownerAssistantTemplate = stringResource(R.string.content_import_preview_dialog_owner_assistant)
    val confirmLabel = stringResource(R.string.content_import_preview_dialog_confirm)
    val cancelLabel = stringResource(R.string.content_import_preview_dialog_cancel)
    // 有会话时显示所属对话，否则显示所属角色；模板各自成条，译文语序可自由调整。
    val sessionId = preview.owner.sessionId
    val ownerText = if (sessionId != null) {
        ownerSessionTemplate.format(sessionId)
    } else {
        ownerAssistantTemplate.format(preview.owner.assistantId)
    }
    ImeAwareAlertDialog(
        onDismissRequest = { if (!committing) onCancel() },
        title = { Text(titleText) },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(preview.format, style = MaterialTheme.typography.labelMedium)
                Text("SHA-256 ${preview.sourceHash.take(16)}", style = MaterialTheme.typography.labelSmall)
                Text(ownerText, style = MaterialTheme.typography.labelSmall)
                preview.fields.forEach { (name, value) ->
                    Text(name, style = MaterialTheme.typography.labelMedium)
                    Text(value.ifBlank { "(empty)" }, style = MaterialTheme.typography.bodySmall)
                }
                preview.warnings.forEach { warning ->
                    Text(warning, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                if (committing) LinearProgressIndicator()
            }
        },
        confirmButton = { McaButton(style = McaButtonStyle.Text, onClick = onConfirm, enabled = !committing) { Text(confirmLabel) } },
        dismissButton = { McaButton(style = McaButtonStyle.Text, onClick = onCancel, enabled = !committing) { Text(cancelLabel) } }
    )
}
