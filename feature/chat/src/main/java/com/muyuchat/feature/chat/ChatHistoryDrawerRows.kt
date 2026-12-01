package com.muyuchat.feature.chat

import com.muyuchat.core.designsystem.McaIcons
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import com.muyuchat.core.designsystem.McaIconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.muyuchat.core.designsystem.LocalMcaDarkTheme
import com.muyuchat.core.designsystem.mcaPressScale
import com.muyuchat.core.designsystem.rememberMcaHaptics
import com.muyuchat.core.designsystem.McaIconSize

@Composable
internal fun HistorySectionHeader(title: String, modifier: Modifier = Modifier) {
    Text(
        title,
        modifier = modifier.padding(top = 10.dp, bottom = 5.dp, start = 8.dp),
        style = MaterialTheme.typography.labelLarge.copy(fontSize = 11.sp, lineHeight = 14.sp),
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
        fontWeight = FontWeight.SemiBold
    )
}

@Composable
internal fun HistoryEmptyState(text: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(18.dp),
        tonalElevation = 1.dp,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
    ) {
        Text(
            text,
            modifier = Modifier.padding(14.dp),
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 17.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
internal fun HistoryRow(
    item: ChatHistoryItem,
    onClick: () -> Unit,
    onRename: () -> Unit,
    onTogglePin: () -> Unit,
    onBranch: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val rowInteraction = remember { MutableInteractionSource() }
    val menuInteraction = remember { MutableInteractionSource() }
    val haptics = rememberMcaHaptics()
    // i18n: 行内文案统一在本 composable 顶层取一次，行内菜单与条件分支都只引用这里的值。
    val pinnedBadge = stringResource(R.string.chat_history_drawer_rows_pinned_badge)
    val mixedBadge = stringResource(R.string.chat_history_drawer_rows_mixed_badge)
    val summaryLabel = stringResource(R.string.chat_history_drawer_rows_summary_wrapped, item.summary)
    val updatedMetaLabel = stringResource(
        R.string.chat_history_drawer_rows_updated_and_message_count,
        item.updatedAtText,
        item.messageCount
    )
    val moreActionsLabel = stringResource(R.string.chat_history_drawer_rows_more_actions)
    val renameLabel = stringResource(R.string.chat_history_drawer_rows_rename)
    val pinMenuLabel = stringResource(R.string.chat_history_drawer_rows_pin_menu)
    val unpinMenuLabel = stringResource(R.string.chat_history_drawer_rows_unpin_menu)
    val createBranchLabel = stringResource(R.string.chat_history_drawer_rows_create_character_branch)
    val deleteLabel = stringResource(R.string.chat_history_drawer_rows_delete)
    val darkTheme = LocalMcaDarkTheme.current
    Surface(
        color = if (item.selected) {
            if (darkTheme) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surface
        } else {
            Color.Transparent
        },
        shape = RoundedCornerShape(12.dp),
        tonalElevation = 0.dp,
        shadowElevation = if (item.selected && !darkTheme) 5.dp else 0.dp,
        border = if (item.selected) {
            BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (darkTheme) 0.65f else 0.55f))
        } else {
            null
        },
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 36.dp)
            .clickable(
                interactionSource = rowInteraction,
                indication = LocalIndication.current,
                onClick = {
                    haptics.tick()
                    onClick()
                }
            )
            // Press weight only; the 36dp row height, radius and content are unchanged.
            .mcaPressScale(rowInteraction)
    ) {
        Row(
            modifier = Modifier.padding(start = 8.dp, end = 2.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        item.displayName,
                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 16.sp),
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (item.pinned) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Surface(
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f),
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                pinnedBadge,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, lineHeight = 12.sp),
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    if (item.mixedAssistantHistory) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(mixedBadge, style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error)
                    }
                }
                if (item.summary.isNotBlank()) {
                    Text(
                        summaryLabel,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp, lineHeight = 14.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    updatedMetaLabel,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp, lineHeight = 12.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
                )
            }
            Box {
                McaIconButton(
                    contentDescription = moreActionsLabel,
                    onClick = {
                        haptics.tick()
                        menuExpanded = true
                    },
                    modifier = Modifier.size(48.dp),
                    interactionSource = menuInteraction,
                    hapticsEnabled = false
                ) {
                    Icon(
                        McaIcons.MoreVert,
                        contentDescription = null,
                        modifier = Modifier.size(McaIconSize.S),
                        tint = if (menuExpanded) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    modifier = Modifier.width(216.dp),
                    shape = RoundedCornerShape(20.dp),
                    containerColor = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
                    tonalElevation = 0.dp,
                    shadowElevation = 18.dp
                ) {
                    Column(
                        modifier = Modifier
                            .background(MaterialTheme.colorScheme.surface)
                            .padding(vertical = 7.dp),
                        verticalArrangement = Arrangement.spacedBy(1.dp)
                    ) {
                        HistoryMenuItem(
                            text = renameLabel,
                            icon = { Icon(McaIcons.Edit, contentDescription = null, modifier = Modifier.size(McaIconSize.M)) },
                            onClick = {
                                haptics.tick()
                                menuExpanded = false
                                onRename()
                            }
                        )
                        HistoryMenuItem(
                            text = if (item.pinned) unpinMenuLabel else pinMenuLabel,
                            icon = { Icon(McaIcons.PushPin, contentDescription = null, modifier = Modifier.size(McaIconSize.M)) },
                            onClick = {
                                haptics.tick()
                                menuExpanded = false
                                onTogglePin()
                            }
                        )
                        if (item.mixedAssistantHistory) {
                            HistoryMenuItem(
                                text = createBranchLabel,
                                icon = { Icon(McaIcons.Add, contentDescription = null, modifier = Modifier.size(McaIconSize.M)) },
                                onClick = {
                                    haptics.tick()
                                    menuExpanded = false
                                    onBranch()
                                }
                            )
                        }
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)
                        )
                        HistoryMenuItem(
                            text = deleteLabel,
                            icon = {
                                Icon(
                                    McaIcons.Delete,
                                    contentDescription = null,
                                    modifier = Modifier.size(McaIconSize.M),
                                    tint = MaterialTheme.colorScheme.error
                                )
                            },
                            contentColor = MaterialTheme.colorScheme.error,
                            iconContainerColor = MaterialTheme.colorScheme.error.copy(alpha = 0.10f),
                            onClick = {
                                haptics.tick()
                                menuExpanded = false
                                onDelete()
                            }
                        )
                    }
                }
            }
        }
    }
}
