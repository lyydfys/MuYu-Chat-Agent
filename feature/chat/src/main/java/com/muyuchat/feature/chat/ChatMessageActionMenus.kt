package com.muyuchat.feature.chat

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaIconButton
import com.muyuchat.core.designsystem.McaIconPlate
import com.muyuchat.core.designsystem.McaIconSize
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaPlateSize
import com.muyuchat.core.designsystem.rememberMcaHaptics
import com.muyuchat.feature.chat.R

/**
 * The overflow menu on a user message.
 *
 * Editing a sent user message is the one action that retires later turns, so its disabled wording
 * explains why it cannot run while generating. Quoting is available for every role and is the entry
 * point for the composer quote bar; deletion is deliberately not here — the single delete entry is
 * the assistant row's "删除本轮对话", which cannot orphan half a turn.
 */
@Composable
internal fun UserMessageActionMenu(
    readOnly: Boolean,
    canEdit: Boolean,
    onEdit: () -> Unit,
    onQuote: () -> Unit,
    modifier: Modifier = Modifier
) {
    var menuOpen by remember { mutableStateOf(false) }
    val haptics = rememberMcaHaptics()
    val interaction = remember { MutableInteractionSource() }
    val editEnabled = !readOnly && canEdit
    val moreActionsLabel = stringResource(R.string.chat_message_action_menus_more_actions)
    val editResendLabel = stringResource(R.string.chat_message_action_menus_edit_resend)
    val editResendReadOnlyLabel =
        stringResource(R.string.chat_message_action_menus_edit_resend_read_only)
    val editResendUnavailableLabel =
        stringResource(R.string.chat_message_action_menus_edit_resend_unavailable)
    val quoteReplyLabel = stringResource(R.string.chat_message_action_menus_quote_reply)
    Box(modifier = modifier) {
        McaIconButton(
            contentDescription = moreActionsLabel,
            onClick = {
                haptics.tick()
                menuOpen = true
            },
            interactionSource = interaction,
            glyphSize = McaPlateSize.Medium,
            hapticsEnabled = false
        ) {
            val accent = mcaChatAccent()
            McaIconPlate(
                size = 32.dp,
                selected = menuOpen,
                accent = accent,
            ) {
                Icon(
                    imageVector = McaIcons.MoreVert,
                    contentDescription = null,
                    modifier = Modifier.size(McaIconSize.S),
                    tint = if (menuOpen) {
                        accent
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f)
                    }
                )
            }
        }
        DropdownMenu(
            expanded = menuOpen,
            onDismissRequest = { menuOpen = false },
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(
                0.5.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)
            )
        ) {
            DropdownMenuItem(
                text = {
                    Text(
                        when {
                            readOnly -> editResendReadOnlyLabel
                            !canEdit -> editResendUnavailableLabel
                            else -> editResendLabel
                        }
                    )
                },
                leadingIcon = { Icon(McaIcons.Edit, contentDescription = null) },
                enabled = editEnabled,
                onClick = {
                    menuOpen = false
                    onEdit()
                }
            )
            DropdownMenuItem(
                text = { Text(quoteReplyLabel) },
                leadingIcon = { Icon(McaIcons.ChatBubbleOutline, contentDescription = null) },
                enabled = !readOnly,
                onClick = {
                    menuOpen = false
                    onQuote()
                }
            )
        }
    }
}
