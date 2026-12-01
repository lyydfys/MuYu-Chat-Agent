package com.muyuchat.feature.chat

import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import com.muyuchat.core.designsystem.LocalMcaDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun AssistantCurrentCard(
    assistant: AssistantUiItem?,
    selectedModelName: String?,
    onEdit: () -> Unit,
    onExport: () -> Unit
) {
    val assistantTag = assistant?.tag.orEmpty()
    val editInteraction = remember { MutableInteractionSource() }
    val exportInteraction = remember { MutableInteractionSource() }
    // i18n: stringResource 只能在本 composable 的作用域里取。卡片里按钮的 content lambda 虽然也是
    // composable lambda，但把取值统一提到这里，后续若有人把文案搬进 remember 或事件回调也不会失效。
    val currentTitleLabel = stringResource(R.string.assistant_role_cards_current_title)
    val defaultAssistantName = stringResource(R.string.assistant_role_cards_default_name)
    val followCurrentModelLabel = stringResource(R.string.assistant_role_cards_follow_current_model)
    val memoryChipLabel = stringResource(R.string.assistant_role_cards_chip_memory)
    val webSearchChipLabel = stringResource(R.string.assistant_role_cards_chip_web_search)
    val fileContextChipLabel = stringResource(R.string.assistant_role_cards_chip_file_context)
    val editLabel = stringResource(R.string.assistant_role_cards_action_edit)
    val exportLabel = stringResource(R.string.assistant_role_cards_action_export)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(24.dp),
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.50f))
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(currentTitleLabel, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(verticalAlignment = Alignment.CenterVertically) {
                AssistantAvatar(assistant?.name ?: "MCA", assistant?.avatar.orEmpty(), selected = true)
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        assistant?.name ?: defaultAssistantName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (assistantTag.isNotBlank()) {
                        Text(
                            assistantTag,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        assistant?.modelSummary?.takeIf { it.isNotBlank() } ?: selectedModelName ?: followCurrentModelLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            // 2.0x font: three chips no longer fit one line; FlowRow keeps the 1.0x single row
            // unchanged and wraps instead of clipping when the type scale grows.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistantCapabilityChip(memoryChipLabel, assistant?.memoryEnabled == true)
                AssistantCapabilityChip(webSearchChipLabel, assistant?.webSearchEnabled == true)
                AssistantCapabilityChip(fileContextChipLabel, assistant?.fileContextEnabled != false)
            }
            // Same wrapping rule for the two text actions: 1.0x stays one row, 2.0x wraps.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // With no assistant available the current-card actions have nothing to act on;
                // disable them instead of leaving dead taps that look enabled.
                val hasAssistant = assistant != null
                AssistantPillButton(
                    onClick = {
                        onEdit()
                    },
                    enabled = hasAssistant,
                    modifier = Modifier,
                    interactionSource = editInteraction
                ) { Text(editLabel) }
                AssistantPillButton(
                    onClick = {
                        onExport()
                    },
                    enabled = hasAssistant,
                    modifier = Modifier,
                    interactionSource = exportInteraction
                ) { Text(exportLabel) }
            }
        }
    }
}

@Composable
internal fun AssistantListCard(
    assistant: AssistantUiItem,
    onSelect: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val darkTheme = LocalMcaDarkTheme.current
    val selectInteraction = remember { MutableInteractionSource() }
    val editInteraction = remember { MutableInteractionSource() }
    val deleteInteraction = remember { MutableInteractionSource() }
    // i18n: 同上 —— 文案在 composable 顶层取一次，卡片内只引用变量。
    val noPromptLabel = stringResource(R.string.assistant_role_cards_no_prompt)
    val inUseLabel = stringResource(R.string.assistant_role_cards_state_in_use)
    val switchLabel = stringResource(R.string.assistant_role_cards_action_switch)
    val editLabel = stringResource(R.string.assistant_role_cards_action_edit)
    val deleteLabel = stringResource(R.string.assistant_role_cards_action_delete)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = if (assistant.selected) {
            if (darkTheme) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f) else Color(0xFFEAF1FF)
        } else {
            if (darkTheme) MaterialTheme.colorScheme.surface else Color(0xFFF8F9FA)
        },
        shape = RoundedCornerShape(20.dp),
        border = if (assistant.selected) {
            BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.72f))
        } else {
            BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
        }
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AssistantAvatar(assistant.name, assistant.avatar, selected = assistant.selected)
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        assistant.name,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        assistant.tag.ifBlank { assistant.systemPrompt.ifBlank { noPromptLabel } },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (assistant.selected) {
                    Icon(McaIcons.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                }
            }
            // 2.0x font: three actions can exceed the card width; FlowRow wraps them while the
            // 1.0x layout keeps its single row and 8dp rhythm.
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                AssistantPillButton(
                    onClick = {
                        onSelect()
                    },
                    enabled = !assistant.selected,
                    modifier = Modifier,
                    interactionSource = selectInteraction
                ) { Text(if (assistant.selected) inUseLabel else switchLabel) }
                AssistantPillButton(
                    onClick = {
                        onEdit()
                    },
                    modifier = Modifier,
                    interactionSource = editInteraction
                ) { Text(editLabel) }
                val deletable = assistant.id != "default"
                AssistantPillButton(
                    onClick = {
                        onDelete()
                    },
                    enabled = deletable,
                    modifier = Modifier,
                    interactionSource = deleteInteraction
                ) {
                    // Disabled delete inherits the Material3 disabled content colour instead of
                    // the normal neutral colour, so it no longer reads as an available action.
                    Text(
                        deleteLabel,
                        color = if (deletable) MaterialTheme.colorScheme.error else LocalContentColor.current
                    )
                }
            }
        }
    }
}

/**
 * Secondary action rendered as a tactile micro-capsule (tonal fill + 0.5dp hairline) instead of a
 * bare floating text button. Behaviour, semantics and the press scale supplied by callers are the
 * same TextButton ones; only the surface craftsmanship changes.
 */
@Composable
private fun AssistantPillButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit
) {
    McaButton(style = McaButtonStyle.Text,
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        interactionSource = interactionSource,
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.textButtonColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
            disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.22f)
        ),
        border = BorderStroke(
            0.5.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (enabled) 0.45f else 0.22f)
        ),
        content = content
    )
}
