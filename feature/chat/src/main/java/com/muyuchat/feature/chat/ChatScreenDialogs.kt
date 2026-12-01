package com.muyuchat.feature.chat

import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaTextField
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import com.muyuchat.feature.chat.ImeAwareAlertDialog as AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

@Composable
internal fun ChatImageTranslationDraftDialog(
    draft: ChatImageTranslationDraftUi,
    onConfirm: (draftId: String, positive: String, negative: String?) -> Unit,
    onCancel: (draftId: String) -> Unit
) {
    var positive by rememberSaveable(draft.id) { mutableStateOf(draft.proposedPositive) }
    var negative by rememberSaveable(draft.id) {
        mutableStateOf(draft.proposedNegative.orEmpty())
    }
    AlertDialog(
        onDismissRequest = { onCancel(draft.id) },
        title = { Text(stringResource(R.string.chat_screen_dialogs_image_translation_title)) },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(draft.sourceLabel, style = MaterialTheme.typography.bodySmall)
                Text(
                    stringResource(R.string.chat_screen_dialogs_image_translation_original_positive),
                    style = MaterialTheme.typography.labelMedium
                )
                SelectionContainer {
                    Text(draft.originalPositive, style = MaterialTheme.typography.bodyMedium)
                }
                draft.originalNegative?.let { original ->
                    Text(
                        stringResource(R.string.chat_screen_dialogs_image_translation_original_negative),
                        style = MaterialTheme.typography.labelMedium
                    )
                    SelectionContainer {
                        Text(original, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                McaTextField(
                    value = positive,
                    onValueChange = { positive = it },
                    label = {
                        Text(stringResource(R.string.chat_screen_dialogs_image_translation_positive_label))
                    },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 3,
                    maxLines = 7
                )
                McaTextField(
                    value = negative,
                    onValueChange = { negative = it },
                    label = {
                        Text(stringResource(R.string.chat_screen_dialogs_image_translation_negative_label))
                    },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 5
                )
            }
        },
        confirmButton = {
            McaButton(style = McaButtonStyle.Text,
                onClick = {
                    onConfirm(
                        draft.id,
                        positive,
                        negative.takeIf {
                            it.isNotEmpty() ||
                                draft.originalNegative != null ||
                                draft.proposedNegative != null
                        }
                    )
                },
                enabled = positive.isNotBlank()
            ) { Text(stringResource(R.string.chat_screen_dialogs_image_translation_confirm)) }
        },
        dismissButton = {
            McaButton(style = McaButtonStyle.Text,onClick = { onCancel(draft.id) }) {
                Text(stringResource(R.string.chat_screen_dialogs_cancel))
            }
        }
    )
}

@Composable
internal fun ChatImageActionDraftDialog(
    draft: ChatImageActionDraftUi,
    onResolve: (draftId: String, proceed: Boolean, editedText: String) -> Unit
) {
    var editedText by rememberSaveable(draft.id) { mutableStateOf(draft.sourceText) }
    // 两个分支各自一套文案：条目标题、确认动作与取消动作都随 kind 变化，故各做独立资源。
    val isAmbiguousDraft = draft.kind == ChatImageActionKind.AMBIGUOUS
    val draftTitleRes = if (isAmbiguousDraft) {
        R.string.chat_screen_dialogs_image_action_title_ambiguous
    } else {
        R.string.chat_screen_dialogs_image_action_title_cloud
    }
    val confirmLabelRes = if (isAmbiguousDraft) {
        R.string.chat_screen_dialogs_image_action_confirm_ambiguous
    } else {
        R.string.chat_screen_dialogs_image_action_confirm_cloud
    }
    val dismissLabelRes = if (isAmbiguousDraft) {
        R.string.chat_screen_dialogs_image_action_dismiss_ambiguous
    } else {
        R.string.chat_screen_dialogs_cancel
    }
    AlertDialog(
        onDismissRequest = { onResolve(draft.id, false, editedText) },
        title = { Text(stringResource(draftTitleRes)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(draft.reason, style = MaterialTheme.typography.bodyMedium)
                McaTextField(
                    value = editedText,
                    onValueChange = { editedText = it },
                    label = {
                        Text(stringResource(R.string.chat_screen_dialogs_image_action_source_text_label))
                    },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 6
                )
            }
        },
        confirmButton = {
            McaButton(style = McaButtonStyle.Text,
                onClick = { onResolve(draft.id, true, editedText) },
                enabled = editedText.isNotBlank()
            ) { Text(stringResource(confirmLabelRes)) }
        },
        dismissButton = {
            McaButton(style = McaButtonStyle.Text,onClick = { onResolve(draft.id, false, editedText) }) {
                Text(stringResource(dismissLabelRes))
            }
        }
    )
}

@Composable
internal fun ChatUltraFixSubmissionDialog(
    submission: Pair<String, ImageGenerationUiOptions>,
    onConfirm: (prompt: String, options: ImageGenerationUiOptions) -> Unit,
    onDismiss: () -> Unit
) {
    val (prompt, options) = submission
    val ultraFix = requireNotNull(options.ultraFix)
    val sizeWarning = stringResource(
        R.string.chat_screen_dialogs_ultrafix_size_warning,
        ultraFix.targetWidth,
        ultraFix.targetHeight
    )
    val stepsWarning = stringResource(
        R.string.chat_screen_dialogs_ultrafix_steps_warning,
        ultraFix.inversionSteps,
        ultraFix.refinementSteps
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chat_screen_dialogs_ultrafix_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(sizeWarning)
                Text(
                    stepsWarning,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        },
        confirmButton = {
            McaButton(style = McaButtonStyle.Text,
                onClick = { onConfirm(prompt, options) }
            ) { Text(stringResource(R.string.chat_screen_dialogs_ultrafix_confirm)) }
        },
        dismissButton = {
            McaButton(style = McaButtonStyle.Text,onClick = onDismiss) {
                Text(stringResource(R.string.chat_screen_dialogs_cancel))
            }
        }
    )
}

@Composable
internal fun ChatNewConversationPickerDialog(
    show: Boolean,
    assistants: List<AssistantUiItem>,
    history: List<ChatHistoryItem>,
    selectedAssistantId: String?,
    onSelectAssistant: (assistantId: String) -> Unit,
    onResume: (sessionId: String) -> Unit,
    onCreate: (assistantId: String) -> Unit,
    onBack: () -> Unit,
    onDismiss: () -> Unit
) {
    if (!show) return
    NewConversationAssistantDialog(
        assistants = assistants,
        history = history,
        selectedAssistantId = selectedAssistantId,
        onSelectAssistant = onSelectAssistant,
        onResume = onResume,
        onCreate = onCreate,
        onBack = onBack,
        onDismiss = onDismiss
    )
}
