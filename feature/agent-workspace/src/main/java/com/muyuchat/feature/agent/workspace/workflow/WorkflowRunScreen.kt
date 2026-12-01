package com.muyuchat.feature.agent.workspace.workflow

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
import com.muyuchat.feature.agent.workspace.ui.agentWorkflowReceiptStatusLabel
import com.muyuchat.feature.agent.workspace.ui.agentWorkflowStatusLabel
import com.muyuchat.feature.agent.workspace.ui.agentWorkflowTriggerRes

/** Intents of [WorkflowRunScreen]; every callback is forwarded to [WorkflowRunStateHolder]. */
data class WorkflowRunActions(
    val onBack: () -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onSelectDefinition: (String) -> Unit = {},
    val onRun: () -> Unit = {},
    val onDismissDefinitionsError: () -> Unit = {},
    val onDismissHistoryError: () -> Unit = {},
    val onDismissActionError: () -> Unit = {},
    val onDismissNotice: () -> Unit = {}
)

/**
 * Lifecycle-aware route: collects the holder state, launches intents on the composition scope and
 * performs the first load when the surface enters composition. The host only has to mount this
 * behind an existing entry; it owns no MainViewModel/MainActivity reference.
 */
@Composable
fun WorkflowRunRoute(
    holder: WorkflowRunStateHolder,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    initialDefinitionId: String? = null
) {
    val state by holder.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val actions = remember(holder, onBack, scope) {
        WorkflowRunActions(
            onBack = onBack,
            onRefresh = { scope.launch { holder.refresh() } },
            onSelectDefinition = { id -> scope.launch { holder.selectDefinition(id) } },
            onRun = { scope.launch { holder.runSelected() } },
            onDismissDefinitionsError = holder::dismissDefinitionsError,
            onDismissHistoryError = holder::dismissHistoryError,
            onDismissActionError = holder::dismissActionError,
            onDismissNotice = holder::dismissNotice
        )
    }
    LaunchedEffect(holder, initialDefinitionId) {
        holder.refresh()
        initialDefinitionId?.let { id -> holder.selectDefinition(id) }
    }
    WorkflowRunScreen(state = state, actions = actions, modifier = modifier)
}

/**
 * Manual workflow run surface: definition selection, explicit run, terminal receipt and bounded
 * history.
 *
 * Rendering only: the immutable [state] decides every branch and [actions] forwards intents. There
 * is no editor, no schedule control and no implicit retry; a repeated click is answered by the
 * facade receipt (shown as a replay notice) rather than by a second local execution.
 */
@Composable
fun WorkflowRunScreen(
    state: WorkflowRunState,
    actions: WorkflowRunActions,
    modifier: Modifier = Modifier
) {
    AgentSettingsScaffold(
        title = stringResource(R.string.workflow_run_screen_title),
        listTestTag = TAG_SCREEN,
        backDescription = stringResource(R.string.workflow_run_screen_back_description),
        onBack = actions.onBack,
        onRefresh = actions.onRefresh,
        refreshEnabled = state.canRefresh,
        modifier = modifier
    ) {
        state.notice?.let { notice ->
            item("workflow.run.notice") {
                Column(Modifier.testTag(TAG_NOTICE)) {
                    AgentInlineBanner(message = notice, onDismiss = actions.onDismissNotice)
                }
            }
        }
        state.actionError?.let { error ->
            item("workflow.run.actionError") {
                Column(Modifier.testTag(TAG_ACTION_ERROR)) {
                    AgentInlineBanner(
                        message = error.message,
                        isError = true,
                        onDismiss = actions.onDismissActionError
                    )
                }
            }
        }

        item("workflow.run.definitions.header") {
            AgentSectionHeader(
                title = stringResource(R.string.workflow_run_screen_definitions_header),
                trailing = stringResource(
                    R.string.workflow_run_screen_definitions_trailing,
                    state.definitions.size
                )
            )
        }
        state.definitionsError?.let { error ->
            item("workflow.run.definitions.error") {
                Column(Modifier.testTag(TAG_DEFINITIONS_ERROR)) {
                    AgentInlineBanner(
                        message = error.message,
                        isError = true,
                        onDismiss = actions.onDismissDefinitionsError
                    )
                }
            }
        }
        when {
            state.loadingDefinitions && state.definitions.isEmpty() -> item("workflow.run.definitions.loading") {
                AgentStaticLoading(
                    message = stringResource(R.string.workflow_run_screen_definitions_loading),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
            }

            state.definitionsEmpty -> item("workflow.run.definitions.empty") {
                AgentSettingsEmptyState(
                    title = stringResource(R.string.workflow_run_screen_definitions_empty_title),
                    body = stringResource(R.string.workflow_run_screen_definitions_empty_body)
                )
            }

            else -> items(state.definitions, key = { it.definitionId }) { definition ->
                DefinitionRow(
                    definition = definition,
                    selected = state.isSelected(definition.definitionId),
                    onClick = { actions.onSelectDefinition(definition.definitionId) }
                )
            }
        }

        item("workflow.run.submit") {
            val runActionLabel = stringResource(R.string.workflow_run_screen_run_action)
            val runBusyLabel = stringResource(R.string.workflow_run_screen_run_busy)
            val runBusyA11y = stringResource(R.string.workflow_run_screen_run_busy_a11y)
            Column(Modifier.padding(top = 12.dp)) {
                AgentPrimaryButton(
                    text = if (state.running) runBusyLabel else runActionLabel,
                    onClick = actions.onRun,
                    enabled = state.canRun,
                    busy = state.running,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(TAG_RUN)
                        .semantics {
                            contentDescription = if (state.running) runBusyA11y else runActionLabel
                        }
                )
                val selected = state.selectedDefinition
                if (selected != null && !selected.runnable) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stringResource(
                            R.string.workflow_run_screen_version_hint,
                            selected.versionLabel
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag(TAG_VERSION_HINT)
                    )
                }
            }
        }

        state.receipt?.let { receipt ->
            item("workflow.run.receipt") { ReceiptCard(receipt) }
        }

        item("workflow.run.history.header") {
            AgentSectionHeader(
                title = stringResource(R.string.workflow_run_screen_history_header),
                trailing = stringResource(
                    R.string.workflow_run_screen_history_trailing,
                    state.history.size
                )
            )
        }
        state.historyError?.let { error ->
            item("workflow.run.history.error") {
                Column(Modifier.testTag(TAG_HISTORY_ERROR)) {
                    AgentInlineBanner(
                        message = error.message,
                        isError = true,
                        onDismiss = actions.onDismissHistoryError
                    )
                }
            }
        }
        when {
            state.loadingHistory && state.history.isEmpty() -> item("workflow.run.history.loading") {
                AgentStaticLoading(
                    message = stringResource(R.string.workflow_run_screen_history_loading),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
            }

            state.historyEmpty -> item("workflow.run.history.empty") {
                AgentSettingsEmptyState(
                    title = stringResource(R.string.workflow_run_screen_history_empty_title),
                    body = stringResource(R.string.workflow_run_screen_history_empty_body)
                )
            }

            else -> items(state.history, key = { it.runId }) { row -> HistoryRow(row) }
        }

        item("workflow.run.note") {
            AgentSettingsNote(text = stringResource(R.string.workflow_run_screen_note))
        }
        state.lastRefreshLabel?.let { label ->
            item("workflow.run.refreshed") {
                Text(
                    text = stringResource(R.string.workflow_run_screen_last_refreshed, label),
                    modifier = Modifier.testTag(TAG_REFRESHED),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun DefinitionRow(
    definition: WorkflowRunDefinitionUi,
    selected: Boolean,
    onClick: () -> Unit
) {
    val runnableA11y = stringResource(
        R.string.workflow_run_screen_definition_a11y,
        definition.displayName,
        definition.versionLabel
    )
    val unresolvedA11y = stringResource(
        R.string.workflow_run_screen_definition_unresolved_a11y,
        definition.displayName,
        definition.versionLabel
    )
    val versionTag = stringResource(
        R.string.workflow_run_screen_version_tag,
        definition.versionLabel
    )
    val updatedLabel = definition.updatedLabel
    val updatedText = if (updatedLabel != null) {
        stringResource(R.string.workflow_run_screen_updated, updatedLabel)
    } else {
        null
    }
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .testTag(TAG_DEFINITION_PREFIX + definition.definitionId)
                .selectable(
                    selected = selected,
                    role = Role.RadioButton,
                    onClick = onClick
                )
                .semantics(mergeDescendants = true) {
                    contentDescription = if (definition.runnable) runnableA11y else unresolvedA11y
                },
            verticalAlignment = Alignment.CenterVertically
        ) {
            // The icon itself must select too: a null onClick made taps on the radio a no-op on
            // device while the rest of the row worked, so users who tap the control saw nothing.
            RadioButton(selected = selected, onClick = onClick)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 4.dp, top = 8.dp, bottom = 8.dp)
            ) {
                Text(
                    text = definition.displayName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AgentTag(
                        text = versionTag,
                        modifier = Modifier.testTag(TAG_VERSION)
                    )
                    updatedText?.let { text ->
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = text,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (definition.goalPreview.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = definition.goalPreview,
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
private fun ReceiptCard(receipt: WorkflowRunReceiptUi) {
    val statusA11y = stringResource(
        R.string.workflow_run_screen_receipt_a11y_status,
        agentWorkflowReceiptStatusLabel(receipt.status, receipt.statusLabel)
    )
    val runId = receipt.runId
    val errorCode = receipt.errorCode
    val runIdA11y = if (runId != null) {
        stringResource(R.string.workflow_run_screen_receipt_a11y_run_id, runId)
    } else {
        null
    }
    val errorA11y = if (errorCode != null) {
        stringResource(R.string.workflow_run_screen_receipt_a11y_error, errorCode)
    } else {
        null
    }
    val replayA11y = if (receipt.replay) {
        stringResource(R.string.workflow_run_screen_receipt_a11y_replay)
    } else {
        null
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp)
            .testTag(TAG_RECEIPT)
            .semantics(mergeDescendants = true) {
                contentDescription = listOfNotNull(
                    statusA11y,
                    runIdA11y,
                    errorA11y,
                    replayA11y
                ).joinToString("")
            }
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AgentTag(
                text = agentWorkflowReceiptStatusLabel(receipt.status, receipt.statusLabel),
                modifier = Modifier
                    .testTag(TAG_RECEIPT_STATUS)
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = receipt.finishedLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (runId != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.workflow_run_screen_receipt_run_id, runId),
                modifier = Modifier.testTag(TAG_RECEIPT_RUN_ID),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        val detail = errorCode ?: receipt.safeMessage
        if (detail != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = listOfNotNull(receipt.errorCode, receipt.safeMessage).joinToString(" · "),
                modifier = Modifier.testTag(TAG_RECEIPT_ERROR),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
        if (receipt.replay) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = WorkflowRunStateHolder.NOTICE_REPLAY,
                modifier = Modifier.testTag(TAG_RECEIPT_REPLAY),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun HistoryRow(row: WorkflowRunHistoryRowUi) {
    val rowA11y = stringResource(
        R.string.workflow_run_screen_history_a11y,
        row.runId,
        agentWorkflowStatusLabel(row.status, row.statusLabel),
        stringResource(agentWorkflowTriggerRes(row.trigger)),
        row.timeLabel
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(vertical = 8.dp)
            .testTag(TAG_HISTORY_ITEM_PREFIX + row.runId)
            .semantics(mergeDescendants = true) {
                contentDescription = rowA11y
            }
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = row.runId,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            AgentTag(text = agentWorkflowStatusLabel(row.status, row.statusLabel), modifier = Modifier.testTag(TAG_HISTORY_STATUS))
        }
        Spacer(Modifier.height(2.dp))
        Text(
            text = "${row.detailLabel} · ${stringResource(agentWorkflowTriggerRes(row.trigger))} · ${row.timeLabel}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        row.errorCode?.let { code ->
            Spacer(Modifier.height(2.dp))
            Text(
                text = code,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.height(6.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

internal const val TAG_SCREEN: String = "workflow.run"
internal const val TAG_NOTICE: String = "workflow.run.notice.text"
internal const val TAG_ACTION_ERROR: String = "workflow.run.actionError.text"
internal const val TAG_DEFINITIONS_ERROR: String = "workflow.run.definitionsError.text"
internal const val TAG_HISTORY_ERROR: String = "workflow.run.historyError.text"
internal const val TAG_DEFINITION_PREFIX: String = "workflow.run.definition."
internal const val TAG_VERSION: String = "workflow.run.version"
internal const val TAG_VERSION_HINT: String = "workflow.run.versionHint"
internal const val TAG_RUN: String = "workflow.run.submit"
internal const val TAG_RECEIPT: String = "workflow.run.receipt"
internal const val TAG_RECEIPT_STATUS: String = "workflow.run.receipt.status"
internal const val TAG_RECEIPT_RUN_ID: String = "workflow.run.receipt.runId"
internal const val TAG_RECEIPT_ERROR: String = "workflow.run.receipt.error"
internal const val TAG_RECEIPT_REPLAY: String = "workflow.run.receipt.replay"
internal const val TAG_HISTORY_ITEM_PREFIX: String = "workflow.run.history.item."
internal const val TAG_HISTORY_STATUS: String = "workflow.run.history.status"
internal const val TAG_REFRESHED: String = "workflow.run.refreshed"
