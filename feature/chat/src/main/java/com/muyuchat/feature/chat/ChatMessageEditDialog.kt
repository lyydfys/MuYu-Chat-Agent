package com.muyuchat.feature.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaDialog
import com.muyuchat.core.designsystem.McaTextField

/**
 * Edits the text of one already-sent user message and re-submits it.
 *
 * The dialog only collects text; rollback, persistence and regeneration belong to the owner behind
 * `onConfirm`. It states the destructive consequence up front so the user knows every later turn is
 * retired before the new answer is generated.
 */
@Composable
internal fun ChatMessageEditDialog(
    initialText: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var text by remember(initialText) { mutableStateOf(initialText) }
    val tooLong = text.length > CHAT_MESSAGE_EDIT_MAX_CHARS
    // 字数计数的两条模板都带位置占位符（%1$d 当前字数、%2$d 上限），在 composable 顶层按分支
    // 取一次字符串，supportingText 里只做渲染。
    val lengthCounterText = if (tooLong) {
        stringResource(
            R.string.chat_message_edit_dialog_counter_over_limit,
            text.length,
            CHAT_MESSAGE_EDIT_MAX_CHARS
        )
    } else {
        stringResource(
            R.string.chat_message_edit_dialog_counter,
            text.length,
            CHAT_MESSAGE_EDIT_MAX_CHARS
        )
    }
    McaDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.chat_message_edit_dialog_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.chat_message_edit_dialog_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                McaTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 128.dp),
                    label = { Text(stringResource(R.string.chat_message_edit_dialog_message_label)) },
                    minLines = 4,
                    maxLines = 10,
                    isError = tooLong,
                    supportingText = {
                        Text(text = lengthCounterText)
                    }
                )
            }
        },
        confirmButton = {
            McaButton(
                style = McaButtonStyle.Primary,
                enabled = text.isNotBlank() && !tooLong,
                onClick = { onConfirm(text.trim()) }
            ) {
                Text(stringResource(R.string.chat_message_edit_dialog_confirm))
            }
        },
        dismissButton = {
            McaButton(style = McaButtonStyle.Text, onClick = onDismiss) {
                Text(stringResource(R.string.chat_message_edit_dialog_cancel))
            }
        }
    )
}
