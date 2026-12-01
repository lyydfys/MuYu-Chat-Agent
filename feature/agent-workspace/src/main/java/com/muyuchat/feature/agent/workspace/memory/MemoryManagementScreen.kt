package com.muyuchat.feature.agent.workspace.memory

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaSwitch
import com.muyuchat.core.designsystem.McaTextField
import com.muyuchat.core.designsystem.rememberMcaHaptics
import com.muyuchat.feature.agent.workspace.R
import com.muyuchat.feature.agent.workspace.ui.AgentInlineBanner
import com.muyuchat.feature.agent.workspace.ui.AgentPrimaryButton
import com.muyuchat.feature.agent.workspace.ui.AgentSectionHeader
import com.muyuchat.feature.agent.workspace.ui.AgentSettingsEmptyState
import com.muyuchat.feature.agent.workspace.ui.AgentSettingsNote
import com.muyuchat.feature.agent.workspace.ui.AgentSettingsScaffold
import com.muyuchat.feature.agent.workspace.ui.AgentStaticLoading
import com.muyuchat.feature.agent.workspace.ui.AgentTag
import kotlinx.coroutines.launch
import androidx.compose.ui.res.pluralStringResource

/**
 * Intents of [MemoryManagementScreen]. Every callback is forwarded to
 * [MemoryManagementStateHolder]; the screen itself owns no business rule.
 */
data class MemoryManagementActions(
    val onBack: () -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onSelectSpace: (String) -> Unit = {},
    val onQueryChange: (String) -> Unit = {},
    val onSearch: () -> Unit = {},
    val onLoadMore: () -> Unit = {},
    val onIncludeRevokedChange: (Boolean) -> Unit = {},
    val onDeleteItem: (String) -> Unit = {},
    val onRestoreItem: (String) -> Unit = {},
    val onEditItem: (String) -> Unit = {},
    val onEditorTitleChange: (String) -> Unit = {},
    val onEditorTextChange: (String) -> Unit = {},
    val onSaveEditor: () -> Unit = {},
    val onCloseEditor: () -> Unit = {},
    val onExtractionInputChange: (String) -> Unit = {},
    val onSubmitExtraction: () -> Unit = {},
    val onAcceptCandidate: (String) -> Unit = {},
    val onRejectCandidate: (String) -> Unit = {},
    val onDismissActionError: () -> Unit = {},
    val onDismissSpacesError: () -> Unit = {},
    val onDismissItemsError: () -> Unit = {},
    val onDismissCandidatesError: () -> Unit = {},
    val onDismissNotice: () -> Unit = {}
)

/**
 * Lifecycle-aware glue: collects the holder state, launches intents on the composition scope and
 * loads the first page when the surface enters composition. A host only needs to place this route
 * behind its existing memory settings entry.
 */
@Composable
fun MemoryManagementRoute(
    holder: MemoryManagementStateHolder,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val state by holder.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val actions = remember(holder, onBack, scope) {
        MemoryManagementActions(
            onBack = onBack,
            onRefresh = { scope.launch { holder.refresh() } },
            onSelectSpace = { spaceId -> scope.launch { holder.selectSpace(spaceId) } },
            onQueryChange = holder::onQueryChange,
            onSearch = { scope.launch { holder.search() } },
            onLoadMore = { scope.launch { holder.loadMore() } },
            onIncludeRevokedChange = { enabled -> scope.launch { holder.setIncludeRevoked(enabled) } },
            onDeleteItem = { itemId -> scope.launch { holder.deleteItem(itemId) } },
            onRestoreItem = { itemId -> scope.launch { holder.restoreItem(itemId) } },
            onEditItem = { itemId -> scope.launch { holder.openEditor(itemId) } },
            onEditorTitleChange = holder::onEditorTitleChange,
            onEditorTextChange = holder::onEditorTextChange,
            onSaveEditor = { scope.launch { holder.saveEditor() } },
            onCloseEditor = holder::closeEditor,
            onExtractionInputChange = holder::onExtractionInputChange,
            onSubmitExtraction = { scope.launch { holder.submitExtraction() } },
            onAcceptCandidate = { candidateId ->
                scope.launch { holder.acceptCandidates(listOf(candidateId)) }
            },
            onRejectCandidate = { candidateId ->
                scope.launch { holder.rejectCandidates(listOf(candidateId)) }
            },
            onDismissActionError = holder::dismissActionError,
            onDismissSpacesError = holder::dismissSpacesError,
            onDismissItemsError = holder::dismissItemsError,
            onDismissCandidatesError = holder::dismissCandidatesError,
            onDismissNotice = holder::dismissNotice
        )
    }
    LaunchedEffect(holder) { holder.refresh() }
    MemoryManagementScreen(state = state, actions = actions, modifier = modifier)
}

/**
 * Full memory management surface: spaces, paged/keyword item list, editor, delete/restore and
 * extraction review.
 *
 * Rendering only: the immutable [state] decides every branch and [actions] forwards intents. Loading,
 * empty, typed error and busy states are all explicit; revoking is presented as a recoverable delete
 * because the backend keeps a tombstone.
 */
@Composable
fun MemoryManagementScreen(
    state: MemoryManagementState,
    actions: MemoryManagementActions,
    modifier: Modifier = Modifier
) {
    AgentSettingsScaffold(
        title = stringResource(R.string.memory_management_screen_title),
        listTestTag = TEST_TAG_SCREEN,
        backDescription = stringResource(R.string.memory_management_screen_back_description),
        onBack = actions.onBack,
        onRefresh = actions.onRefresh,
        refreshEnabled = !state.loadingSpaces,
        modifier = modifier
    ) {
        // 结构化通知存在时，翻译必须发生在 item 内部（@Composable 上下文）。
        val hasNotice = state.notice != null || state.noticeUi != null
        if (hasNotice) {
            item("memory.management.notice") {
                val notice = state.noticeUi
                    ?.let { com.muyuchat.feature.agent.workspace.ui.agentMemoryNoticeText(it) }
                    ?: state.notice
                if (notice != null) {
                    AgentInlineBanner(
                        message = notice,
                        onDismiss = actions.onDismissNotice
                    )
                }
            }
        }
        state.actionError?.let { error ->
            item("memory.management.actionError") {
                ErrorBanner(
                    error = error,
                    onDismiss = actions.onDismissActionError,
                    testTag = "memory.management.actionError.text"
                )
            }
        }

        item("memory.management.spaces.header") {
            AgentSectionHeader(
                title = stringResource(R.string.memory_management_screen_spaces_header),
                trailing = pluralStringResource(
                    R.plurals.memory_management_screen_spaces_trailing_p,
                    state.spaces.size,
                    state.spaces.size
                )
            )
        }
        when {
            state.loadingSpaces && state.spaces.isEmpty() -> item("memory.management.spaces.loading") {
                AgentStaticLoading(
                    message = stringResource(R.string.memory_management_screen_spaces_loading),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
            }

            state.spacesError != null -> item("memory.management.spaces.error") {
                ErrorBanner(
                    error = requireNotNull(state.spacesError),
                    onDismiss = actions.onDismissSpacesError,
                    testTag = "memory.management.spaces.error.text"
                )
            }

            state.spacesEmpty -> item("memory.management.spaces.empty") {
                AgentSettingsEmptyState(
                    title = stringResource(R.string.memory_management_screen_spaces_empty_title),
                    body = stringResource(R.string.memory_management_screen_spaces_empty_body)
                )
            }

            else -> state.spaces.forEach { space ->
                item("memory.management.space.${space.spaceId}") {
                    SpaceRow(space = space, selected = state.isSelected(space.spaceId), actions = actions)
                }
            }
        }

        val selectedSpace = state.selectedSpace
        if (selectedSpace == null) {
            item("memory.management.selectHint") {
                AgentSettingsNote(stringResource(R.string.memory_management_screen_select_space_hint))
            }
            return@AgentSettingsScaffold
        }

        item("memory.management.items.header") {
            AgentSectionHeader(
                title = stringResource(R.string.memory_management_screen_items_header),
                trailing = stringResource(
                    R.string.memory_management_screen_items_trailing,
                    state.itemsTotal,
                    selectedSpace.displayName
                )
            )
        }
        item("memory.management.search") {
            SearchRow(state = state, actions = actions)
        }
        item("memory.management.includeRevoked") {
            IncludeRevokedRow(
                checked = state.includeRevoked,
                enabled = !state.busy,
                onCheckedChange = actions.onIncludeRevokedChange
            )
        }

        when {
            state.loadingItems && state.items.isEmpty() -> item("memory.management.items.loading") {
                AgentStaticLoading(
                    message = stringResource(R.string.memory_management_screen_items_loading),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
            }

            state.itemsError != null -> item("memory.management.items.error") {
                ErrorBanner(
                    error = requireNotNull(state.itemsError),
                    onDismiss = actions.onDismissItemsError,
                    testTag = "memory.management.items.error.text"
                )
            }

            state.itemsEmpty -> item("memory.management.items.empty") {
                AgentSettingsEmptyState(
                    title = if (state.query.isBlank()) {
                        stringResource(R.string.memory_management_screen_items_empty_no_entries)
                    } else {
                        stringResource(R.string.memory_management_screen_items_empty_no_match)
                    },
                    body = if (state.query.isBlank()) {
                        stringResource(R.string.memory_management_screen_items_empty_body_no_entries)
                    } else {
                        stringResource(R.string.memory_management_screen_items_empty_body_no_match)
                    }
                )
            }

            else -> state.items.forEach { item ->
                item("memory.management.item.${item.itemId}") {
                    ItemRow(
                        item = item,
                        busy = state.actionInFlight == item.itemId,
                        actions = actions
                    )
                }
            }
        }

        if (state.hasMoreItems) {
            item("memory.management.items.more") {
                McaButton(
                    style = McaButtonStyle.Text,
                    shape = ButtonDefaults.textShape,
                    onClick = actions.onLoadMore,
                    enabled = state.canLoadMore,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("memory.management.loadMore")
                ) {
                    Text(
                        if (state.loadingMore) {
                            stringResource(R.string.memory_management_screen_load_more_loading)
                        } else {
                            stringResource(R.string.memory_management_screen_load_more)
                        }
                    )
                }
            }
        }

        state.editor?.let { editor ->
            item("memory.management.editor") {
                EditorSection(editor = editor, actions = actions)
            }
        }

        item("memory.management.extraction") {
            ExtractionSection(state = state, actions = actions)
        }
        when {
            state.loadingCandidates -> item("memory.management.candidates.loading") {
                AgentStaticLoading(
                    message = stringResource(R.string.memory_management_screen_candidates_loading),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
            }

            state.candidatesEmpty -> item("memory.management.candidates.empty") {
                AgentSettingsNote(stringResource(R.string.memory_management_screen_candidates_empty))
            }

            else -> state.candidates.forEach { candidate ->
                item("memory.management.candidate.${candidate.candidateId}") {
                    CandidateRow(
                        candidate = candidate,
                        busy = state.candidateActionInFlight,
                        actions = actions
                    )
                }
            }
        }

        item("memory.management.semantic") {
            val storedSemanticLabel = state.semanticLabel
            val semanticLabel = if (storedSemanticLabel != null) {
                storedSemanticLabel
            } else {
                stringResource(R.string.memory_management_screen_semantic_unknown)
            }
            AgentSettingsNote(
                stringResource(R.string.memory_management_screen_semantic_note, semanticLabel)
            )
            AgentSettingsNote(stringResource(R.string.memory_management_screen_tombstone_note))
        }
    }
}

@Composable
private fun SpaceRow(
    space: MemorySpaceRowUi,
    selected: Boolean,
    actions: MemoryManagementActions
) {
    val spaceA11y = stringResource(
        R.string.memory_management_screen_space_a11y,
        space.displayName,
        com.muyuchat.feature.agent.workspace.ui.agentMemoryItemsLabel(space.itemCount)
    )
    val selectedSuffix = stringResource(R.string.memory_management_screen_selected_suffix)
    val selectedTag = stringResource(R.string.memory_management_screen_selected)
    val storedUpdatedLabel = space.updatedLabel
    val updatedText = if (storedUpdatedLabel != null) {
        stringResource(R.string.memory_management_screen_space_meta_updated, storedUpdatedLabel)
    } else {
        null
    }
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .selectable(
                    selected = selected,
                    role = Role.RadioButton,
                    onClick = { actions.onSelectSpace(space.spaceId) }
                )
                .heightIn(min = 56.dp)
                .testTag("memory.management.space.row.${space.spaceId}")
                .semantics {
                    contentDescription = spaceA11y + if (selected) selectedSuffix else ""
                }
                .padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = space.displayName,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (selected) {
                        Spacer(Modifier.width(8.dp))
                        AgentTag(text = selectedTag)
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = buildSpaceMeta(
                        space = space,
                        itemsLabel = com.muyuchat.feature.agent.workspace.ui.agentMemoryItemsLabel(
                            space.itemCount
                        ),
                        updatedText = updatedText
                    ),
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
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
private fun SearchRow(state: MemoryManagementState, actions: MemoryManagementActions) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        McaTextField(
            value = state.query,
            onValueChange = actions.onQueryChange,
            modifier = Modifier
                .weight(1f)
                .testTag("memory.management.search.field"),
            label = { Text(stringResource(R.string.memory_management_screen_search_label)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            enabled = !state.busy
        )
        McaButton(
            style = McaButtonStyle.Text,
            shape = ButtonDefaults.textShape,
            onClick = actions.onSearch,
            enabled = !state.busy,
            modifier = Modifier.heightIn(min = 48.dp).testTag("memory.management.search.submit")
        ) {
            Text(stringResource(R.string.memory_management_screen_search))
        }
    }
}

@Composable
private fun IncludeRevokedRow(
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val haptics = rememberMcaHaptics()
    val toggleA11y = stringResource(R.string.memory_management_screen_include_revoked_a11y)
    val toggleLabel = stringResource(R.string.memory_management_screen_include_revoked)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = { value ->
                    haptics.toggle(value)
                    onCheckedChange(value)
                }
            )
            .heightIn(min = 48.dp)
            .testTag("memory.management.includeRevoked")
            .semantics { contentDescription = toggleA11y },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = toggleLabel,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        McaSwitch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun ItemRow(
    item: MemoryItemRowUi,
    busy: Boolean,
    actions: MemoryManagementActions
) {
    val itemA11y = stringResource(
        R.string.memory_management_screen_item_a11y,
        item.title,
        item.revision
    )
    val revokedSuffix = stringResource(R.string.memory_management_screen_revoked_suffix)
    val versionTag = stringResource(R.string.memory_management_screen_version_tag, item.revision)
    val revokedTag = stringResource(R.string.memory_management_screen_revoked)
    val noSourceRefTag = stringResource(R.string.memory_management_screen_no_source_ref)
    val restoreLoading = stringResource(R.string.memory_management_screen_restore_loading)
    val restoreLabel = stringResource(R.string.memory_management_screen_restore)
    val editLabel = stringResource(R.string.memory_management_screen_edit)
    val deleteLoading = stringResource(R.string.memory_management_screen_delete_loading)
    val deleteLabel = stringResource(R.string.memory_management_screen_delete)
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(
            text = item.title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics {
                contentDescription = itemA11y + if (item.revoked) revokedSuffix else ""
            }
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = item.excerpt,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(4.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            AgentTag(
                text = com.muyuchat.feature.agent.workspace.ui.agentMemorySourceLabel(
                    item.sourceKind,
                    item.sourceLabel
                )
            )
            AgentTag(text = versionTag)
            // 有结构化相对时间时按语言翻译（`updatedLabel` 仅作兜底）。
            AgentTag(
                text = item.updatedRelative
                    ?.let {
                        com.muyuchat.feature.agent.workspace.ui.agentRelativeTimeText(
                            it,
                            item.updatedLabel
                        )
                    }
                    ?: item.updatedLabel
            )
            if (item.revoked) AgentTag(text = revokedTag)
            if (!item.hasSourceRef) AgentTag(text = noSourceRefTag)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (item.revoked) {
                McaButton(
                    style = McaButtonStyle.Text,
                    shape = ButtonDefaults.textShape,
                    onClick = { actions.onRestoreItem(item.itemId) },
                    enabled = !busy,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("memory.management.item.restore.${item.itemId}")
                ) {
                    Text(if (busy) restoreLoading else restoreLabel)
                }
            } else {
                McaButton(
                    style = McaButtonStyle.Text,
                    shape = ButtonDefaults.textShape,
                    onClick = { actions.onEditItem(item.itemId) },
                    enabled = !busy,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("memory.management.item.edit.${item.itemId}")
                ) {
                    Text(editLabel)
                }
                McaButton(
                    style = McaButtonStyle.Text,
                    shape = ButtonDefaults.textShape,
                    onClick = { actions.onDeleteItem(item.itemId) },
                    enabled = !busy,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("memory.management.item.delete.${item.itemId}")
                ) {
                    Text(if (busy) deleteLoading else deleteLabel)
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
private fun EditorSection(editor: MemoryEditorUi, actions: MemoryManagementActions) {
    val headerLabel = stringResource(R.string.memory_management_screen_editor_header)
    val versionTrailing =
        stringResource(R.string.memory_management_screen_version_tag, editor.expectedRevision)
    val loadingMessage = stringResource(R.string.memory_management_screen_editor_loading)
    val titleFieldLabel = stringResource(R.string.memory_management_screen_editor_title_label)
    val textFieldLabel = stringResource(R.string.memory_management_screen_editor_text_label)
    val saveLabel = stringResource(R.string.memory_management_screen_save)
    val cancelLabel = stringResource(R.string.memory_management_screen_cancel)
    Column(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
        AgentSectionHeader(title = headerLabel, trailing = versionTrailing)
        val editorError = editor.error
        if (editor.loading) {
            AgentStaticLoading(
                message = loadingMessage,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
            return@Column
        }
        McaTextField(
            value = editor.title,
            onValueChange = actions.onEditorTitleChange,
            modifier = Modifier.fillMaxWidth().testTag("memory.management.editor.title"),
            label = { Text(titleFieldLabel) },
            singleLine = true,
            enabled = !editor.saving
        )
        Spacer(Modifier.height(8.dp))
        McaTextField(
            value = editor.text,
            onValueChange = actions.onEditorTextChange,
            modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp).testTag("memory.management.editor.text"),
            label = { Text(textFieldLabel) },
            minLines = 4,
            enabled = !editor.saving
        )
        if (editorError != null) {
            AgentInlineBanner(
                message = stringResource(
                    R.string.memory_management_screen_editor_error,
                    editorError.message,
                    editorError.code
                ),
                isError = true
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AgentPrimaryButton(
                text = saveLabel,
                onClick = actions.onSaveEditor,
                enabled = editor.text.isNotBlank() && !editor.saving,
                busy = editor.saving,
                modifier = Modifier.testTag("memory.management.editor.save")
            )
            McaButton(
                style = McaButtonStyle.Text,
                shape = ButtonDefaults.textShape,
                onClick = actions.onCloseEditor,
                enabled = !editor.saving,
                modifier = Modifier.heightIn(min = 48.dp).testTag("memory.management.editor.cancel")
            ) {
                Text(cancelLabel)
            }
        }
        AgentSettingsNote(stringResource(R.string.memory_management_screen_editor_note))
    }
}

@Composable
private fun ExtractionSection(state: MemoryManagementState, actions: MemoryManagementActions) {
    val headerLabel = stringResource(R.string.memory_management_screen_extraction_header)
    val trailingLabel = stringResource(R.string.memory_management_screen_extraction_trailing)
    val inputLabel = stringResource(R.string.memory_management_screen_extraction_input_label)
    val submitLabel = stringResource(R.string.memory_management_screen_extraction_submit)
    Column(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
        AgentSectionHeader(title = headerLabel, trailing = trailingLabel)
        McaTextField(
            value = state.extractionInput,
            onValueChange = actions.onExtractionInputChange,
            modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp).testTag("memory.management.extraction.input"),
            label = { Text(inputLabel) },
            minLines = 3,
            enabled = !state.busy
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AgentPrimaryButton(
                text = submitLabel,
                onClick = actions.onSubmitExtraction,
                enabled = state.extractionInput.isNotBlank() && !state.busy,
                busy = state.submittingExtraction,
                modifier = Modifier.testTag("memory.management.extraction.submit")
            )
            val submittedLabel = state.candidatesSubmittedLabel
            if (submittedLabel != null) {
                Text(
                    text = stringResource(
                        R.string.memory_management_screen_candidates_submitted,
                        submittedLabel
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.CenterVertically)
                )
            }
        }
        state.candidatesError?.let { error ->
            ErrorBanner(
                error = error,
                onDismiss = actions.onDismissCandidatesError,
                testTag = "memory.management.candidates.error.text"
            )
        }
    }
}

@Composable
private fun CandidateRow(
    candidate: MemoryCandidateRowUi,
    busy: Boolean,
    actions: MemoryManagementActions
) {
    val candidateA11y =
        stringResource(R.string.memory_management_screen_candidate_a11y, candidate.title)
    val confidenceTag =
        stringResource(
            R.string.memory_management_screen_confidence_tag,
            com.muyuchat.feature.agent.workspace.ui.agentMemoryConfidenceLabel(
                candidate.confidence,
                candidate.confidenceLabel
            )
        )
    val acceptLabel = stringResource(R.string.memory_management_screen_accept)
    val ignoreLabel = stringResource(R.string.memory_management_screen_ignore)
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(
            text = candidate.title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics {
                contentDescription = candidateA11y
            }
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = candidate.text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AgentTag(text = confidenceTag)
            AgentTag(text = candidate.originLabel)
            candidate.duplicateLabel?.let { AgentTag(text = it) }
            candidate.errorLabel?.let { errorLabel ->
                AgentTag(
                    text = stringResource(
                        R.string.memory_management_screen_candidate_error_tag,
                        errorLabel
                    )
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            McaButton(
                style = McaButtonStyle.Text,
                shape = ButtonDefaults.textShape,
                onClick = { actions.onAcceptCandidate(candidate.candidateId) },
                enabled = !busy,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("memory.management.candidate.accept.${candidate.candidateId}")
            ) {
                Text(acceptLabel)
            }
            McaButton(
                style = McaButtonStyle.Text,
                shape = ButtonDefaults.textShape,
                onClick = { actions.onRejectCandidate(candidate.candidateId) },
                enabled = !busy,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("memory.management.candidate.reject.${candidate.candidateId}")
            ) {
                Text(ignoreLabel)
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
private fun ErrorBanner(
    error: MemoryManagementErrorUi,
    onDismiss: () -> Unit,
    testTag: String
) {
    Column(modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        AgentInlineBanner(
            // 优先按错误码翻译；码未登记时才显示端口带来的原文（那种情况通常已经本地化过）。
            message = com.muyuchat.feature.agent.workspace.ui.agentMemoryErrorText(
                error.code,
                error.message
            ),
            isError = true,
            onDismiss = onDismiss
        )
        Text(
            text = error.code,
            modifier = Modifier.padding(start = 12.dp, top = 2.dp).testTag(testTag),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * 一行空间的次要信息。
 *
 * [itemsLabel] 由调用方在 Composable 上下文里翻译好再传进来：这个函数是纯函数，
 * 在其中调用 `stringResource` 会把翻译职责藏进工具函数（也让非 Composable 调用方无法复用）。
 */
private fun buildSpaceMeta(
    space: MemorySpaceRowUi,
    itemsLabel: String,
    updatedText: String?
): String = buildString {
    append(itemsLabel)
    space.egressLabel?.let { append(" · ").append(it) }
    updatedText?.let { append(" · ").append(it) }
}

internal const val TEST_TAG_SCREEN: String = "memory.management"
