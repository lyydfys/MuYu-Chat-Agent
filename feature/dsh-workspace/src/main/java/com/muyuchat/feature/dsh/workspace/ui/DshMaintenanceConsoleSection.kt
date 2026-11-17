package com.muyuchat.feature.dsh.workspace.ui

import com.muyuchat.core.designsystem.*

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.muyuchat.core.dsh.contract.console.DshMaintenanceConsoleIntent
import com.muyuchat.core.dsh.contract.console.DshMaintenanceConsolePort
import com.muyuchat.feature.dsh.workspace.DshMaintenanceConsolePolicy
import com.muyuchat.feature.dsh.workspace.DshMaintenanceConsoleUiState
import com.muyuchat.feature.dsh.workspace.DshMaintenanceConsoleViewModel
import com.muyuchat.feature.dsh.workspace.DshMaintenanceDocumentReader
import com.muyuchat.feature.dsh.workspace.R
import com.muyuchat.feature.dsh.workspace.requiresUserDocument
import com.muyuchat.feature.dsh.workspace.withDocument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * D23 maintenance section host.
 *
 * A missing port renders an honest disabled note; a present port is projected by
 * [DshMaintenanceConsoleViewModel]. This composable never touches files, SAF, session data or the
 * maintenance owner — it only shows the bounded projection and submits typed intents.
 */
@Composable
fun DshMaintenanceConsoleHost(
    port: DshMaintenanceConsolePort?,
    modifier: Modifier = Modifier,
    refreshKey: Any? = null
) {
    if (port == null) {
        DshMaintenanceConsoleDisabledNote(
            text = stringResource(R.string.dsh_maintenance_console_section_port_unavailable),
            modifier = modifier
        )
        return
    }
    val viewModel: DshMaintenanceConsoleViewModel = viewModel(
        key = "dsh-maintenance-console",
        factory = DshMaintenanceConsoleViewModel.factory(port)
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) { viewModel.start() }
    // The maintenance capabilities are host-phase derived; refresh them whenever the console
    // projection changes (stop/restart, manual console refresh) instead of only on first show.
    LaunchedEffect(refreshKey) { if (refreshKey != null) viewModel.refresh() }
    // Patch/theme actions need a user-selected document. The picker is launched only after the
    // policy confirmation, and the document is strictly validated by the maintenance adapter.
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pendingDocument by remember { mutableStateOf<DshMaintenanceConsoleIntent?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val target = pendingDocument
        pendingDocument = null
        if (uri == null || target == null) return@rememberLauncherForActivityResult
        scope.launch {
            val document = withContext(Dispatchers.IO) {
                DshMaintenanceDocumentReader.read(context, uri)
            }
            if (document == null) {
                viewModel.reportDocumentUnreadable()
            } else {
                viewModel.execute(withDocument(target, document))
            }
        }
    }
    DshMaintenanceConsoleSection(
        state = state,
        onIntent = viewModel::execute,
        onRetry = viewModel::retry,
        onRequestDocument = { intent ->
            pendingDocument = intent
            // The content is validated strictly downstream (patch JSON / theme schema), so the
            // picker must not hide a file just because a provider reports a generic MIME type.
            val launched = runCatching { picker.launch(arrayOf("*/*")) }.isSuccess
            if (!launched) {
                pendingDocument = null
                viewModel.reportDocumentUnreadable()
            }
        },
        modifier = modifier
    )
}

/**
 * Stateless maintenance console section. Destructive intents are never submitted directly: the
 * section first shows the policy confirmation, then submits the confirmed copy of the intent.
 */
@Composable
fun DshMaintenanceConsoleSection(
    state: DshMaintenanceConsoleUiState,
    onIntent: (DshMaintenanceConsoleIntent) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    /** Called instead of [onIntent] for the confirmed intents that need a user document. */
    onRequestDocument: ((DshMaintenanceConsoleIntent) -> Unit)? = null
) {
    var pendingConfirmation by remember { mutableStateOf<DshMaintenanceConsoleIntent?>(null) }
    // Copy is resolved here because only a composable scope may call stringResource; the branches
    // and lambdas below only read the resulting values.
    val sectionTitle = stringResource(R.string.dsh_maintenance_console_section_title)
    val retryLabel = stringResource(R.string.dsh_maintenance_console_section_retry)
    Column(
        modifier = modifier.fillMaxWidth(),
        // groupSpacing rather than a local literal: the block has to breathe at the same rhythm as the console's own
        // sections, which is what makes the composed screen read as one page instead of two stacked ones.
        verticalArrangement = Arrangement.spacedBy(DshConsoleMetrics.groupSpacing)
    ) {
        Text(
            text = sectionTitle,
            // titleMedium, not titleSmall: this heading owns the whole maintenance block, and at titleSmall it read as
            // the same rank as the group header directly below it (\u201c\u4fdd\u7559\u72b6\u6001\u201d), which made the page look like it had two
            // adjacent titles instead of a block containing a group.
            style = MaterialTheme.typography.titleMedium,
            // onSurface, like every other heading in the console: the accent colour made this one read as a link.
            color = MaterialTheme.colorScheme.onSurface,
            // The groups own the side inset; every other line in this block has to match it explicitly.
            modifier = Modifier.padding(horizontal = DshConsoleMetrics.groupHorizontal)
        )
        when (state) {
            DshMaintenanceConsoleUiState.Loading -> {
                CircularProgressIndicator(
                    modifier = Modifier.padding(
                        horizontal = DshConsoleMetrics.groupHorizontal,
                        vertical = 8.dp
                    )
                )
            }

            is DshMaintenanceConsoleUiState.Disabled ->
                DshMaintenanceConsoleDisabledNote(
                    text = state.reason,
                    modifier = Modifier.padding(horizontal = DshConsoleMetrics.groupHorizontal)
                )

            is DshMaintenanceConsoleUiState.Failure -> {
                Text(
                    text = stringResource(
                        R.string.dsh_maintenance_console_section_failure,
                        state.code
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = DshConsoleMetrics.groupHorizontal)
                )
                if (state.retryable) {
                    McaButton(
                        style = McaButtonStyle.Primary,
                        onClick = onRetry,
                        modifier = Modifier.padding(horizontal = DshConsoleMetrics.groupHorizontal)
                    ) {
                        Text(retryLabel)
                    }
                }
            }

            is DshMaintenanceConsoleUiState.Ready -> DshMaintenanceReadyContent(
                state = state,
                onIntent = onIntent,
                onRequestConfirmation = { pendingConfirmation = it }
            )
        }
    }
    val confirmationTarget = pendingConfirmation
    val confirmation = confirmationTarget?.let(DshMaintenanceConsolePolicy::confirmationFor)
    if (confirmationTarget != null && confirmation != null) {
        DshMaintenanceConfirmationDialog(
            title = confirmation.title,
            detail = confirmation.detail,
            confirmLabel = confirmation.confirmLabel,
            onConfirm = {
                pendingConfirmation = null
                val confirmed = DshMaintenanceConsolePolicy.confirmed(confirmationTarget)
                val needsDocument = requiresUserDocument(confirmed) && onRequestDocument != null
                if (needsDocument) {
                    onRequestDocument?.invoke(confirmed)
                } else {
                    onIntent(confirmed)
                }
            },
            onDismiss = { pendingConfirmation = null }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DshMaintenanceReadyContent(
    state: DshMaintenanceConsoleUiState.Ready,
    onIntent: (DshMaintenanceConsoleIntent) -> Unit,
    onRequestConfirmation: (DshMaintenanceConsoleIntent) -> Unit
) {
    val enabled = !state.busy
    val available = state.availableIntents
    // Only a composable scope may call stringResource, so every label is resolved once here; the
    // row lambdas below are not composable and only capture these values.
    val maintenanceActionsTitle =
        stringResource(R.string.dsh_maintenance_console_section_actions_title)
    val backupsTitle = stringResource(R.string.dsh_maintenance_console_section_backups_title)
    val backupsEmpty = stringResource(R.string.dsh_maintenance_console_section_backups_empty)
    val sessionsTitle = stringResource(R.string.dsh_maintenance_console_section_sessions_title)
    val sessionsEmpty = stringResource(R.string.dsh_maintenance_console_section_sessions_empty)
    val restoreLabel = stringResource(R.string.dsh_maintenance_console_section_action_restore)
    val purgeSessionLabel =
        stringResource(R.string.dsh_maintenance_console_section_action_purge_session)
    val trashSessionLabel =
        stringResource(R.string.dsh_maintenance_console_section_action_trash_session)
    val repairSessionLabel =
        stringResource(R.string.dsh_maintenance_console_section_action_repair_session)
    val createBackupLabel =
        stringResource(R.string.dsh_maintenance_console_section_action_create_backup)
    val applyConsolePatchLabel =
        stringResource(R.string.dsh_maintenance_console_section_action_apply_console_patch)
    val rollbackConsolePatchLabel =
        stringResource(R.string.dsh_maintenance_console_section_action_rollback_console_patch)
    val importThemeLabel =
        stringResource(R.string.dsh_maintenance_console_section_action_import_theme)
    val importMcpDeclarationLabel =
        stringResource(R.string.dsh_maintenance_console_section_action_import_mcp_declaration)
    val resetThemeLabel =
        stringResource(R.string.dsh_maintenance_console_section_action_reset_theme)
    val runClosureUpgradeLabel =
        stringResource(R.string.dsh_maintenance_console_section_action_run_closure_upgrade)
    val resumeClosureUpgradeLabel =
        stringResource(R.string.dsh_maintenance_console_section_action_resume_closure_upgrade)
    val exportDiagnosticsLabel =
        stringResource(R.string.dsh_maintenance_console_section_action_export_diagnostics)

    state.notice?.let { text ->
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.secondary
        )
    }
    state.model.sections.forEach { section ->
        DshConsoleGroup(title = section.title) {
            section.rows.forEachIndexed { index, row ->
                if (index > 0) DshConsoleRowSeparator()
                DshConsoleTile(
                    title = row.label,
                    value = row.value,
                    valueTone = row.tone.toValueTone()
                )
            }
        }
    }
    DshConsoleGroup(title = backupsTitle) {
        if (state.model.backups.isEmpty()) {
            // A quiet line, not a full-height tile: an empty list is an absence, not a record, and it should not
            // outweigh the items that would appear here.
            Text(
                text = state.model.backupsNote ?: backupsEmpty,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(
                    horizontal = DshConsoleMetrics.inset,
                    vertical = DshConsoleMetrics.rowVertical
                )
            )
        } else {
            state.model.backups.forEachIndexed { index, backup ->
                if (index > 0) DshConsoleRowSeparator()
                MaintenanceItemRow(label = backup.label, detail = backup.detail) {
                DshMaintenanceActionButton(
                    label = restoreLabel,
                    enabled = enabled && DshMaintenanceConsoleIntent.RestoreBackup(backup.backupId) in available,
                    onIntent = { onRequestConfirmation(DshMaintenanceConsoleIntent.RestoreBackup(backup.backupId)) }
                )
            }
            }
        }
    }
    DshConsoleGroup(title = sessionsTitle) {
        if (state.model.sessions.isEmpty()) {
            // A quiet line, not a full-height tile: an empty list is an absence, not a record, and it should not
            // outweigh the items that would appear here.
            Text(
                text = state.model.sessionsNote ?: sessionsEmpty,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(
                    horizontal = DshConsoleMetrics.inset,
                    vertical = DshConsoleMetrics.rowVertical
                )
            )
        } else {
            state.model.sessions.forEachIndexed { index, session ->
                if (index > 0) DshConsoleRowSeparator()
            MaintenanceItemRow(label = session.label, detail = session.detail) {
                if (session.trashed) {
                    DshMaintenanceActionButton(
                        label = restoreLabel,
                        enabled = enabled &&
                            DshMaintenanceConsoleIntent.RestoreTrashedSession(session.sessionId) in available,
                        onIntent = {
                            onIntent(DshMaintenanceConsoleIntent.RestoreTrashedSession(session.sessionId))
                        }
                    )
                    DshMaintenanceActionButton(
                        label = purgeSessionLabel,
                        enabled = enabled &&
                            DshMaintenanceConsoleIntent.PurgeTrashedSession(session.sessionId) in available,
                        onIntent = {
                            onRequestConfirmation(
                                DshMaintenanceConsoleIntent.PurgeTrashedSession(session.sessionId)
                            )
                        }
                    )
                } else {
                    DshMaintenanceActionButton(
                        label = trashSessionLabel,
                        enabled = enabled &&
                            DshMaintenanceConsoleIntent.TrashSession(session.sessionId) in available,
                        onIntent = { onIntent(DshMaintenanceConsoleIntent.TrashSession(session.sessionId)) }
                    )
                    DshMaintenanceActionButton(
                        label = repairSessionLabel,
                        enabled = enabled &&
                            DshMaintenanceConsoleIntent.RepairSession(session.sessionId) in available,
                        onIntent = {
                            onRequestConfirmation(
                                DshMaintenanceConsoleIntent.RepairSession(session.sessionId)
                            )
                        }
                    )
                }
            }
            }
        }
    }
    DshConsoleGroup(title = maintenanceActionsTitle) {
        // The buttons stay buttons: they are commands, not navigation rows, and each already carries its own
        // enabled rule. What changed is that they now sit inside the same card as every other group instead of
        // floating as a wall of outlined rectangles on the page background.
        FlowRow(
            modifier = Modifier.padding(
                horizontal = DshConsoleMetrics.inset,
                vertical = DshConsoleMetrics.rowVertical
            ),
            // Two per row rather than one: eighteen single-column rows made the card a wall.
            maxItemsInEachRow = 2,
            horizontalArrangement = Arrangement.spacedBy(DshConsoleMetrics.groupVertical),
            verticalArrangement = Arrangement.spacedBy(DshConsoleMetrics.groupVertical)
        ) {
            DshMaintenanceActionButton(
                label = DshMaintenanceConsolePolicy.kindLabel(
                    com.muyuchat.core.dsh.contract.console.DshMaintenanceOperationKind.LIST_BACKUPS
                ),
            enabled = enabled && DshMaintenanceConsoleIntent.ListBackups in available,
            onIntent = { onIntent(DshMaintenanceConsoleIntent.ListBackups) }
        )
        DshMaintenanceActionButton(
            label = DshMaintenanceConsolePolicy.kindLabel(
                com.muyuchat.core.dsh.contract.console.DshMaintenanceOperationKind.LIST_SESSIONS
            ),
            enabled = enabled && DshMaintenanceConsoleIntent.ListSessions in available,
            onIntent = { onIntent(DshMaintenanceConsoleIntent.ListSessions) }
        )
        DshMaintenanceActionButton(
            label = DshMaintenanceConsolePolicy.kindLabel(
                com.muyuchat.core.dsh.contract.console.DshMaintenanceOperationKind.RUN_SELF_CHECK
            ),
            enabled = enabled && DshMaintenanceConsoleIntent.RunSelfCheck in available,
            onIntent = { onIntent(DshMaintenanceConsoleIntent.RunSelfCheck) }
        )
        // Precise repair of the build's declared managed files. It is offered only when the host
        // reports that operation (inventory + verified source present) and always confirms first.
        DshMaintenanceActionButton(
            label = DshMaintenanceConsolePolicy.kindLabel(
                com.muyuchat.core.dsh.contract.console.DshMaintenanceOperationKind.REPAIR_MANAGED_FILES
            ),
            enabled = enabled && DshMaintenanceConsoleIntent.RepairManagedFiles() in available,
            onIntent = {
                onRequestConfirmation(DshMaintenanceConsoleIntent.RepairManagedFiles())
            }
        )
        DshMaintenanceActionButton(
            label = createBackupLabel,
            enabled = enabled && DshMaintenanceConsoleIntent.CreateBackup() in available,
            onIntent = { onIntent(DshMaintenanceConsoleIntent.CreateBackup()) }
        )
        val safeModeIntent = if (state.model.safeModeActive) {
            DshMaintenanceConsoleIntent.ExitSafeMode
        } else {
            DshMaintenanceConsoleIntent.EnterSafeMode
        }
        DshMaintenanceActionButton(
            label = DshMaintenanceConsolePolicy.kindLabel(safeModeIntent.kind),
            enabled = enabled && safeModeIntent in available,
            onIntent = { onIntent(safeModeIntent) }
        )
        DshMaintenanceActionButton(
            label = applyConsolePatchLabel,
            enabled = enabled && DshMaintenanceConsoleIntent.ApplyConsolePatch() in available,
            onIntent = { onRequestConfirmation(DshMaintenanceConsoleIntent.ApplyConsolePatch()) }
        )
        DshMaintenanceActionButton(
            label = rollbackConsolePatchLabel,
            enabled = enabled && DshMaintenanceConsoleIntent.RollbackConsolePatch in available,
            onIntent = { onIntent(DshMaintenanceConsoleIntent.RollbackConsolePatch) }
        )
        DshMaintenanceActionButton(
            label = importThemeLabel,
            enabled = enabled && DshMaintenanceConsoleIntent.ImportTheme() in available,
            onIntent = { onRequestConfirmation(DshMaintenanceConsoleIntent.ImportTheme()) }
        )
        DshMaintenanceActionButton(
            label = importMcpDeclarationLabel,
            enabled = enabled && DshMaintenanceConsoleIntent.ImportMcpDeclaration() in available,
            onIntent = { onRequestConfirmation(DshMaintenanceConsoleIntent.ImportMcpDeclaration()) }
        )
        DshMaintenanceActionButton(
            label = resetThemeLabel,
            enabled = enabled && DshMaintenanceConsoleIntent.ResetTheme in available,
            onIntent = { onIntent(DshMaintenanceConsoleIntent.ResetTheme) }
        )
        DshMaintenanceActionButton(
            label = runClosureUpgradeLabel,
            enabled = enabled && DshMaintenanceConsoleIntent.RunClosureUpgrade() in available,
            onIntent = { onRequestConfirmation(DshMaintenanceConsoleIntent.RunClosureUpgrade()) }
        )
        DshMaintenanceActionButton(
            label = resumeClosureUpgradeLabel,
            enabled = enabled && DshMaintenanceConsoleIntent.ResumeClosureUpgrade in available,
            onIntent = { onIntent(DshMaintenanceConsoleIntent.ResumeClosureUpgrade) }
        )
        DshMaintenanceActionButton(
            label = DshMaintenanceConsolePolicy.kindLabel(
                com.muyuchat.core.dsh.contract.console.DshMaintenanceOperationKind.ABANDON_CLOSURE_UPGRADE
            ),
            enabled = enabled && DshMaintenanceConsoleIntent.AbandonClosureUpgrade() in available,
            onIntent = {
                onRequestConfirmation(DshMaintenanceConsoleIntent.AbandonClosureUpgrade())
            }
        )
        DshMaintenanceActionButton(
            label = exportDiagnosticsLabel,
            enabled = enabled && DshMaintenanceConsoleIntent.ExportDiagnostics in available,
            onIntent = { onIntent(DshMaintenanceConsoleIntent.ExportDiagnostics) }
        )
        }
    }
}

@Composable
private fun MaintenanceItemRow(
    label: String,
    detail: String,
    actions: @Composable () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        DshConsoleTile(title = label, subtitle = detail)
        // The actions keep their own row: a full-width outlined button under the label stays legible at every font
        // scale, where squeezing two of them into a trailing slot would clip both.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = DshConsoleMetrics.inset,
                    end = DshConsoleMetrics.inset,
                    bottom = DshConsoleMetrics.groupVertical
                ),
            horizontalArrangement = Arrangement.spacedBy(DshConsoleMetrics.groupVertical)
        ) {
            actions()
        }
    }
}

@Composable
private fun DshMaintenanceActionButton(
    label: String,
    enabled: Boolean,
    onIntent: () -> Unit
) {
    // Sized to its label, and no fillMaxWidth: inside a card the button is an action on the item above it, not a bar
    // spanning the whole card.
    McaButton(
        style = McaButtonStyle.Outlined,
        onClick = onIntent,
        enabled = enabled
    ) {
        Text(label)
    }
}

@Composable
private fun DshMaintenanceConsoleDisabledNote(text: String, modifier: Modifier = Modifier) {
    // No heading of its own: the section already draws one directly above, and re-using the same string rendered
    // "数据维护" twice, once dark and once in the accent colour.
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.fillMaxWidth()
    )
}

@Composable
private fun DshMaintenanceConfirmationDialog(
    title: String,
    detail: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val cancelLabel = stringResource(R.string.dsh_maintenance_console_section_dialog_cancel)
    McaDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(detail) },
        confirmButton = {
            McaButton(style = McaButtonStyle.Text, onClick = onConfirm) { Text(confirmLabel) }
        },
        dismissButton = {
            McaButton(style = McaButtonStyle.Text, onClick = onDismiss) { Text(cancelLabel) }
        }
    )
}
