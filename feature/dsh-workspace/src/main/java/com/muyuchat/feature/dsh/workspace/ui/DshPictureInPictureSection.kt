package com.muyuchat.feature.dsh.workspace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.rememberMcaNotify
import com.muyuchat.feature.dsh.workspace.DshConsoleRow
import com.muyuchat.feature.dsh.workspace.DshConsoleTone
import com.muyuchat.feature.dsh.workspace.R

/**
 * Picture-in-picture block of the DSH console.
 *
 * PiP is a *shell* capability (it needs an Activity), so this block only talks to [DshPipHost]. It
 * is the alternative to the app-outside floating ball: the whole DSH page keeps running in a small
 * system window, which is what the reference project offers for "watch DSH over another app"
 * without granting the overlay permission.
 */
@Composable
internal fun DshPictureInPictureSection(modifier: Modifier = Modifier) {
    val notify = rememberMcaNotify()
    val port = DshPipHost.port
    var note by remember { mutableStateOf<String?>(null) }
    val available = port?.isAvailable() == true
    // Copy is resolved here because only a composable scope may call stringResource; the onClick
    // lambda below and the row model it feeds are not composable.
    val sectionTitle = stringResource(R.string.dsh_picture_in_picture_section_title)
    val systemWindowLabel = stringResource(R.string.dsh_picture_in_picture_section_row_system_window)
    val entryMissingText = stringResource(R.string.dsh_picture_in_picture_section_unavailable_no_port)
    val unsupportedText = stringResource(R.string.dsh_picture_in_picture_section_unavailable_unsupported)
    val availableText = stringResource(R.string.dsh_picture_in_picture_section_available_description)
    val lastResultLabel = stringResource(R.string.dsh_picture_in_picture_section_row_last_result)
    val enterActionLabel = stringResource(R.string.dsh_picture_in_picture_section_action_enter)
    val enteredNotice = stringResource(R.string.dsh_picture_in_picture_section_entered)
    DshConsoleBlock(
        title = sectionTitle,
        modifier = modifier
    ) {
        DshConsoleRowView(
            DshConsoleRow(
                label = systemWindowLabel,
                value = when {
                    port == null -> entryMissingText
                    !available -> unsupportedText
                    else -> availableText
                },
                tone = if (available) DshConsoleTone.POSITIVE else DshConsoleTone.NEUTRAL
            )
        )
        note?.let { failure ->
            DshConsoleRowView(
                DshConsoleRow(
                    label = lastResultLabel,
                    // The shell port reports its own reason text; this section renders it as-is.
                    value = failure,
                    tone = DshConsoleTone.NEGATIVE
                )
            )
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            McaButton(
                style = McaButtonStyle.Primary,
                enabled = available,
                onClick = {
                    val failure = port?.enterShrunken()
                    note = failure
                    if (failure == null) notify(enteredNotice)
                }
            ) {
                Text(enterActionLabel)
            }
        }
    }
}
