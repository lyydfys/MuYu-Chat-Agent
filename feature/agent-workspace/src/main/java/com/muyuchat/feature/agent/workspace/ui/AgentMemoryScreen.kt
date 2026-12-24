package com.muyuchat.feature.agent.workspace.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.feature.agent.workspace.AgentMemorySelectionUi
import com.muyuchat.feature.agent.workspace.AgentMemorySpaceUiItem
import com.muyuchat.feature.agent.workspace.AgentMemoryUiState
import com.muyuchat.feature.agent.workspace.AgentWorkspaceActions
import com.muyuchat.feature.agent.workspace.R
import com.muyuchat.core.designsystem.McaIconSize

/**
 * Agent memory-spaces list.
 *
 * It shows only real space names, store-provided labels and item counts. Selection is local view
 * state, and the page never reads or synthesises memory content: an empty or rejected list shows an
 * empty/error state rather than a placeholder space.
 */
@Composable
internal fun AgentMemoryScreen(
    state: AgentMemoryUiState,
    actions: AgentWorkspaceActions,
    modifier: Modifier = Modifier,
    embeddedInSettingsHost: Boolean = false
) {
    val titleText = stringResource(R.string.agent_memory_screen_title)
    val backDescription = stringResource(R.string.agent_memory_screen_back_description)
    val spacesTrailing = stringResource(
        R.string.agent_memory_screen_spaces_trailing,
        state.spaces.size,
        state.totalItemCount
    )
    val manageEntriesLabel = stringResource(R.string.agent_memory_screen_action_manage_entries)
    val loadingLabel = stringResource(R.string.agent_memory_screen_loading)
    val emptyTitle = stringResource(R.string.agent_memory_screen_empty_title)
    val emptyBody = stringResource(R.string.agent_memory_screen_empty_body)
    val selectionHeader = stringResource(R.string.agent_memory_screen_selection_header)
    val selectionEmptyTitle = stringResource(R.string.agent_memory_screen_selection_empty_title)
    val selectionEmptyBody = stringResource(R.string.agent_memory_screen_selection_empty_body)
    val scopeNote = stringResource(R.string.agent_memory_screen_note)

    AgentSettingsScaffold(
        title = titleText,
        listTestTag = "agent.memory",
        backDescription = backDescription,
        onBack = actions.settings.onCloseMemory,
        onRefresh = actions.settings.onRefreshMemory,
        refreshEnabled = state.canRefresh,
        modifier = modifier,
        embeddedInSettingsHost = embeddedInSettingsHost
    ) {
        val notice = state.notice
        if (notice != null) {
            item("memory.notice") {
                AgentInlineBanner(
                    message = notice,
                    onDismiss = actions.settings.onDismissMemoryStatus
                )
            }
        }
        val error = state.error
        if (error != null) {
            item("memory.error") {
                AgentInlineBanner(
                    message = error.message,
                    isError = true,
                    onDismiss = actions.settings.onDismissMemoryStatus
                )
            }
        }

        item("memory.header") {
            AgentSectionHeader(
                title = titleText,
                trailing = spacesTrailing
            )
        }

        item("memory.openManagement") {
            AgentSettingsCard(
                highlighted = true,
                modifier = Modifier
                    .clickable(onClick = actions.settings.onOpenMemoryManagement)
                    .testTag("agent.memory.openManagement")
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = McaIcons.Psychology,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = manageEntriesLabel,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = spacesTrailing,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(
                        imageVector = McaIcons.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(McaIconSize.S)
                    )
                }
            }
        }

        when {
            state.loading && state.spaces.isEmpty() -> item("memory.loading") {
                AgentStaticLoading(loadingLabel)
            }

            state.empty -> item("memory.empty") {
                AgentSettingsEmptyState(
                    title = emptyTitle,
                    body = emptyBody,
                    icon = McaIcons.Psychology
                )
            }

            else -> items(state.spaces, key = { it.spaceId }) { space ->
                MemorySpaceRow(space = space, state = state, actions = actions)
            }
        }

        item("memory.selection") {
            AgentSectionHeader(title = selectionHeader)
            val selected = state.selectedSpace
            if (selected == null) {
                AgentSettingsEmptyState(
                    title = selectionEmptyTitle,
                    body = selectionEmptyBody
                )
            } else {
                AgentSettingsCard(modifier = Modifier.testTag("memory.selection.info")) {
                    Text(
                        text = selected.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = selectionMeta(selected),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (selected.description.isNotEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = selected.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        item("memory.note") {
            AgentSettingsNote(text = scopeNote)
        }
    }
}

@Composable
private fun MemorySpaceRow(
    space: AgentMemorySpaceUiItem,
    state: AgentMemoryUiState,
    actions: AgentWorkspaceActions
) {
    val selected = state.isSelected(space)
    val selectDescription = stringResource(
        R.string.agent_memory_screen_select_space_a11y,
        space.displayName
    )
    val selectedTag = stringResource(R.string.agent_memory_screen_selected)
    val storedUpdatedLabel = space.updatedLabel
    val updatedSuffix = if (storedUpdatedLabel != null) {
        stringResource(R.string.agent_memory_screen_meta_updated, storedUpdatedLabel)
    } else {
        null
    }
    AgentSettingsCard(
        highlighted = selected,
        modifier = Modifier
            .clickable(
                onClickLabel = selectDescription
            ) { actions.settings.onSelectMemorySpace(space.spaceId) }
            .testTag("memory.item.${space.spaceId}")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = space.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (selected) {
                        Spacer(Modifier.width(8.dp))
                        AgentTag(
                            text = selectedTag,
                            color = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    text = rowMeta(space, updatedSuffix),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (space.description.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = space.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Icon(
                imageVector = McaIcons.Forward,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(McaIconSize.S)
            )
        }
    }
}

/**
 * Item-count / egress / update labels of one space row.
 *
 * Pure on purpose: the localized update label (a resource with one %1$s placeholder) is resolved
 * by the caller in its composable scope and passed in as [updatedSuffix], because stringResource
 * cannot be called here.
 */
private fun rowMeta(space: AgentMemorySpaceUiItem, updatedSuffix: String?): String = buildString {
    append(space.itemsLabel)
    space.egressLabel?.let { append(" · ").append(it) }
    if (updatedSuffix != null) {
        append(" · ").append(updatedSuffix)
    }
}

private fun selectionMeta(selection: AgentMemorySelectionUi): String =
    buildString {
        append(selection.itemsLabel)
        selection.egressLabel?.let { append(" · ").append(it) }
    }
