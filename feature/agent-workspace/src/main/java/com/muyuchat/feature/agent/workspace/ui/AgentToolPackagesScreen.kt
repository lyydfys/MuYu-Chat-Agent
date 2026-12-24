package com.muyuchat.feature.agent.workspace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaDialog
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.feature.agent.workspace.AgentExecutablePackageAction
import com.muyuchat.feature.agent.workspace.AgentExecutablePackageConfirmation
import com.muyuchat.feature.agent.workspace.AgentExecutablePackageUiItem
import com.muyuchat.feature.agent.workspace.AgentToolPackagePreviewToolUi
import com.muyuchat.feature.agent.workspace.AgentToolPackagePreviewUi
import com.muyuchat.feature.agent.workspace.AgentToolPackageUiItem
import com.muyuchat.feature.agent.workspace.AgentToolPackagesUiState
import com.muyuchat.feature.agent.workspace.AgentWorkspaceActions
import com.muyuchat.feature.agent.workspace.R

/**
 * Tool-package settings surface.
 *
 * Two blocks, deliberately separate:
 * - **已安装预览** (v1, read-only): listing plus a private ZIP preview. It still has no enable
 *   switch, no import-to-run-catalog path, and cannot create an executor;
 * - **可执行工具包** (format v2, R6): install a ZIP, then enable / disable / roll back / revoke /
 *   clear revocation / uninstall. Every destructive action goes through an explicit confirmation
 *   dialog; one lifecycle call at a time disables the other row actions. A host that has not wired
 *   the lifecycle backend shows an inert "not available" note instead of fake toggles.
 *
 * Touch targets are at least 48dp, every control carries a stable test tag, and each action button
 * has an accessibility label that names the package it belongs to.
 */
@Composable
internal fun AgentToolPackagesScreen(
    state: AgentToolPackagesUiState,
    actions: AgentWorkspaceActions,
    modifier: Modifier = Modifier,
    embeddedInSettingsHost: Boolean = false
) {
    val confirmation = state.executable.confirmation
    if (confirmation != null) {
        ExecutablePackageConfirmDialog(confirmation = confirmation, actions = actions)
    }
    AgentSettingsScaffold(
        title = stringResource(R.string.agent_tool_packages_screen_title),
        listTestTag = "agent.toolPackages",
        backDescription = stringResource(R.string.agent_tool_packages_screen_back),
        onBack = actions.settings.onCloseToolPackages,
        onRefresh = actions.settings.onRefreshToolPackages,
        refreshEnabled = state.canRefresh,
        modifier = modifier,
        embeddedInSettingsHost = embeddedInSettingsHost
    ) {
        val notice = state.notice
        if (notice != null) {
            item("toolPackages.notice") {
                AgentInlineBanner(
                    message = notice,
                    onDismiss = actions.settings.onDismissToolPackageStatus
                )
            }
        }
        val error = state.error
        if (error != null) {
            item("toolPackages.error") {
                Column {
                    AgentInlineBanner(
                        message = error.message,
                        isError = true,
                        onDismiss = actions.settings.onDismissToolPackageStatus
                    )
                    error.details.forEach { detail ->
                        Text(
                            text = "· $detail",
                            modifier = Modifier.padding(top = 6.dp, start = 4.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        item("toolPackages.gate") {
            Column {
                AgentInlineBanner(message = state.gateMessage)
                Text(
                    text = stringResource(R.string.agent_tool_packages_screen_gate_footnote),
                    modifier = Modifier.padding(top = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        item("toolPackages.header") {
            AgentSectionHeader(
                title = stringResource(R.string.agent_tool_packages_screen_preview_section_title),
                trailing = stringResource(
                    R.string.agent_tool_packages_screen_preview_section_trailing,
                    state.items.size,
                    state.totalToolCount
                )
            )
        }

        when {
            state.loading && state.items.isEmpty() -> item("toolPackages.loading") {
                AgentStaticLoading(stringResource(R.string.agent_tool_packages_screen_preview_loading))
            }

            state.empty -> item("toolPackages.empty") {
                AgentSettingsEmptyState(
                    title = stringResource(R.string.agent_tool_packages_screen_preview_empty_title),
                    body = stringResource(R.string.agent_tool_packages_screen_preview_empty_body),
                    icon = McaIcons.Build
                )
            }

            else -> items(state.items, key = { it.rowKey }) { item ->
                ToolPackageRow(item = item)
            }
        }

        item("toolPackages.actions") {
            Column(modifier = Modifier.padding(top = 16.dp)) {
                Text(
                    text = stringResource(R.string.agent_tool_packages_screen_read_only_label),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    McaButton(
                        style = McaButtonStyle.Outlined,
                        shape = ButtonDefaults.outlinedShape,
                        onClick = actions.settings.onPreviewToolPackages,
                        enabled = state.previewEnabled,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("toolPackages.preview")
                    ) {
                        Text(
                            if (state.previewing) {
                                stringResource(R.string.agent_tool_packages_screen_preview_busy)
                            } else {
                                stringResource(R.string.agent_tool_packages_screen_preview_action)
                            }
                        )
                    }
                    McaButton(
                        style = McaButtonStyle.Outlined,
                        shape = ButtonDefaults.outlinedShape,
                        onClick = actions.settings.onImportToolPackages,
                        enabled = state.importEnabled,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("toolPackages.import")
                    ) {
                        Text(stringResource(R.string.agent_tool_packages_screen_import_action))
                    }
                }
                if (!state.importEnabled) {
                    Text(
                        text = stringResource(R.string.agent_tool_packages_screen_preview_hint),
                        modifier = Modifier.padding(top = 6.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (state.previewing) {
                    Text(
                        text = stringResource(R.string.agent_tool_packages_screen_preview_progress_note),
                        modifier = Modifier.padding(top = 6.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        val preview = state.preview
        if (preview != null) {
            item("toolPackages.previewCard") {
                ToolPackagePreviewCard(preview = preview)
            }
        }

        item("toolPackages.executable.header") {
            AgentSectionHeader(
                title = stringResource(R.string.agent_tool_packages_screen_executable_title),
                trailing = if (state.executable.supported) {
                    state.executable.countLabel
                } else {
                    stringResource(R.string.agent_tool_packages_screen_executable_not_wired)
                }
            )
        }

        if (!state.executable.supported) {
            item("toolPackages.executable.unavailable") {
                AgentSettingsNote(
                    text = stringResource(R.string.agent_tool_packages_screen_executable_unavailable)
                )
            }
        } else {
            val executableError = state.executable.error
            if (executableError != null) {
                item("toolPackages.executable.error") {
                    AgentInlineBanner(
                        message = executableError.message,
                        isError = true,
                        onDismiss = actions.settings.onDismissToolPackageStatus
                    )
                }
            }
            val executableNotice = state.executable.notice
            if (executableNotice != null) {
                item("toolPackages.executable.notice") {
                    AgentInlineBanner(
                        message = executableNotice,
                        onDismiss = actions.settings.onDismissToolPackageStatus
                    )
                }
            }
            when {
                state.executable.loading && state.executable.items.isEmpty() ->
                    item("toolPackages.executable.loading") {
                        AgentStaticLoading(
                            stringResource(R.string.agent_tool_packages_screen_executable_loading)
                        )
                    }

                state.executable.empty -> item("toolPackages.executable.empty") {
                    AgentSettingsEmptyState(
                        title = stringResource(R.string.agent_tool_packages_screen_executable_empty_title),
                        body = stringResource(R.string.agent_tool_packages_screen_executable_empty_body),
                        icon = McaIcons.Build
                    )
                }

                else -> items(
                    state.executable.items,
                    key = { "executable.${it.rowKey}" }
                ) { item ->
                    ExecutablePackageRow(item = item, actions = actions)
                }
            }
            item("toolPackages.executable.actions") {
                Column(modifier = Modifier.padding(top = 4.dp)) {
                    McaButton(
                        style = if (state.executable.empty) McaButtonStyle.Primary else McaButtonStyle.Outlined,
                        shape = if (state.executable.empty) ButtonDefaults.shape else ButtonDefaults.outlinedShape,
                        onClick = actions.settings.onInstallExecutableToolPackage,
                        enabled = state.executable.canInstall,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("toolPackages.executable.install")
                    ) {
                        Text(
                            if (state.executable.installing) {
                                stringResource(R.string.agent_tool_packages_screen_executable_installing)
                            } else {
                                stringResource(R.string.agent_tool_packages_screen_executable_install_action)
                            }
                        )
                    }
                    Text(
                        text = stringResource(R.string.agent_tool_packages_screen_executable_install_hint),
                        modifier = Modifier.padding(top = 6.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        item("toolPackages.note") {
            AgentSettingsNote(
                text = stringResource(R.string.agent_tool_packages_screen_executable_note)
            )
        }
    }
}

@Composable
private fun ToolPackageRow(item: AgentToolPackageUiItem) {
    AgentSettingsCard(modifier = Modifier.testTag("toolPackages.item.${item.packageId}")) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.displayName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "${item.packageId}@${item.versionLabel}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(
                        R.string.agent_tool_packages_screen_side_effect,
                        item.sideEffectLabel
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                item.sourceLabel?.let { source ->
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = stringResource(R.string.agent_tool_packages_screen_source, source),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            AgentTag(text = agentToolPackageCountLabel(item.toolCount))
        }
    }
}

@Composable
private fun ToolPackagePreviewCard(preview: AgentToolPackagePreviewUi) {
    AgentSettingsCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .testTag("toolPackages.previewCard")
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = preview.displayName,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.width(8.dp))
            AgentTag(text = stringResource(R.string.agent_tool_packages_screen_preview_tag))
        }
        Spacer(Modifier.height(2.dp))
        Text(
            text = "${preview.packageId}@${preview.versionLabel}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "${preview.toolCountLabel} · " +
            "${agentToolPackageResourceLabel(preview.resourceCount)} · ${preview.sizeLabel}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = stringResource(R.string.agent_tool_packages_screen_source, preview.sourceLabel),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = stringResource(R.string.agent_tool_packages_screen_side_effect, preview.sideEffectLabel),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        preview.tools.forEach { tool ->
            ToolPackagePreviewToolRow(tool = tool)
        }
        AgentSettingsNote(
            text = stringResource(R.string.agent_tool_packages_screen_preview_card_note)
        )
    }
}

@Composable
private fun ToolPackagePreviewToolRow(tool: AgentToolPackagePreviewToolUi) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
    ) {
        Text(
            text = "${tool.displayName} · ${tool.toolName}",
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = stringResource(R.string.agent_tool_packages_screen_host_operation, tool.hostOperation),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = stringResource(
                R.string.agent_tool_packages_screen_tool_side_effect_line,
                tool.sideEffectLabel,
                tool.dataClassLabel,
                tool.timeoutLabel
            ),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = stringResource(R.string.agent_tool_packages_screen_tool_parameters, tool.parametersLabel),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        HorizontalDivider(
            modifier = Modifier.padding(top = 6.dp),
            color = MaterialTheme.colorScheme.outlineVariant
        )
    }
}

/** One executable (format v2) package row with its lifecycle actions. */
@Composable
private fun ExecutablePackageRow(
    item: AgentExecutablePackageUiItem,
    actions: AgentWorkspaceActions
) {
    AgentSettingsCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("toolPackages.executable.item.${item.packageId}"),
        highlighted = item.enabled && !item.revoked
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.displayName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "${item.packageId}@${item.versionLabel} · ${agentToolPackageCountLabel(item.toolCount)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(8.dp))
            AgentTag(
                text = if (item.busy) {
                    stringResource(R.string.agent_tool_packages_screen_executable_busy)
                } else {
                    agentToolPackageStatusLabel(
                revoked = item.revoked,
                contentVerified = item.contentVerified,
                enabled = item.enabled,
                fallback = item.statusLabel
            )
                }
            )
        }
        if (item.rollbackAvailable && item.contentVerified) {
            Spacer(Modifier.height(4.dp))
            AgentTag(
                text = stringResource(R.string.agent_tool_packages_screen_executable_rollback_available)
            )
        }
        item.problemLabel?.let { problem ->
            Spacer(Modifier.height(4.dp))
            Text(
                text = problem,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            if (item.enabled) {
                ExecutableActionButton(
                    item = item,
                    action = AgentExecutablePackageAction.DISABLE,
                    label = stringResource(R.string.agent_tool_packages_screen_action_disable),
                    enabled = item.canDisable,
                    onAction = actions.settings.onExecutableToolPackageAction
                )
            } else {
                ExecutableActionButton(
                    item = item,
                    action = AgentExecutablePackageAction.ENABLE,
                    label = stringResource(R.string.agent_tool_packages_screen_action_enable),
                    enabled = item.canEnable,
                    onAction = actions.settings.onExecutableToolPackageAction
                )
            }
            ExecutableActionButton(
                item = item,
                action = AgentExecutablePackageAction.ROLLBACK,
                label = stringResource(R.string.agent_tool_packages_screen_action_rollback),
                enabled = item.canRollback,
                onAction = actions.settings.onExecutableToolPackageAction
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            if (item.revoked) {
                ExecutableActionButton(
                    item = item,
                    action = AgentExecutablePackageAction.CLEAR_REVOCATION,
                    label = stringResource(R.string.agent_tool_packages_screen_action_clear_revocation),
                    enabled = item.canClearRevocation,
                    onAction = actions.settings.onExecutableToolPackageAction
                )
            } else {
                ExecutableActionButton(
                    item = item,
                    action = AgentExecutablePackageAction.REVOKE,
                    label = stringResource(R.string.agent_tool_packages_screen_action_revoke),
                    enabled = item.canRevoke,
                    onAction = actions.settings.onExecutableToolPackageAction
                )
            }
            ExecutableActionButton(
                item = item,
                action = AgentExecutablePackageAction.UNINSTALL,
                label = stringResource(R.string.agent_tool_packages_screen_action_uninstall),
                enabled = item.canUninstall,
                onAction = actions.settings.onExecutableToolPackageAction
            )
        }
    }
}

/** 48dp-minimum action button with a package-scoped accessibility label and stable test tag. */
@Composable
private fun RowScope.ExecutableActionButton(
    item: AgentExecutablePackageUiItem,
    action: AgentExecutablePackageAction,
    label: String,
    enabled: Boolean,
    onAction: (String, AgentExecutablePackageAction) -> Unit
) {
    val actionTag = when (action) {
        AgentExecutablePackageAction.ENABLE -> "enable"
        AgentExecutablePackageAction.DISABLE -> "disable"
        AgentExecutablePackageAction.ROLLBACK -> "rollback"
        AgentExecutablePackageAction.REVOKE -> "revoke"
        AgentExecutablePackageAction.CLEAR_REVOCATION -> "clearRevocation"
        AgentExecutablePackageAction.UNINSTALL -> "uninstall"
    }
    // i18n: the accessibility description is only read inside Modifier.semantics, which is not a
    // composable scope, so the package-scoped label is resolved here and passed down as a value.
    val actionContentDescription = stringResource(
        R.string.agent_tool_packages_screen_action_content_description,
        item.displayName,
        label
    )
    McaButton(
        style = McaButtonStyle.Outlined,
        shape = ButtonDefaults.outlinedShape,
        onClick = { onAction(item.packageId, action) },
        enabled = enabled,
        modifier = Modifier
            .weight(1f)
            .heightIn(min = 48.dp)
            .testTag("toolPackages.executable.${item.packageId}.$actionTag")
            .semantics {
                contentDescription = actionContentDescription
            }
    ) {
        Text(text = label)
    }
}

@Composable
private fun ExecutablePackageConfirmDialog(
    confirmation: AgentExecutablePackageConfirmation,
    actions: AgentWorkspaceActions
) {
    // 文案按 action 从资源取（title/body/confirm 三段）；资源缺失时回退投影层带来的中文。
    val texts = agentToolPackageConfirmText(confirmation.action)
    val title = if (texts != null) {
        stringResource(texts.titleRes)
    } else {
        confirmation.title
    }
    val body = if (texts != null) {
        stringResource(texts.bodyRes)
    } else {
        confirmation.body
    }
    val confirmLabel = if (texts != null) {
        stringResource(texts.confirmRes)
    } else {
        confirmation.confirmLabel
    }
    McaDialog(
        onDismissRequest = actions.settings.onCancelExecutableToolPackageAction,
        title = { Text(text = title) },
        text = { Text(text = "${confirmation.displayName}\n$body") },
        confirmButton = {
            McaButton(
                style = McaButtonStyle.Text,
                shape = ButtonDefaults.textShape,
                onClick = actions.settings.onConfirmExecutableToolPackageAction,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("toolPackages.executable.confirm")
            ) {
                Text(text = confirmLabel)
            }
        },
        dismissButton = {
            McaButton(
                style = McaButtonStyle.Text,
                shape = ButtonDefaults.textShape,
                onClick = actions.settings.onCancelExecutableToolPackageAction,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("toolPackages.executable.cancel")
            ) {
                Text(text = stringResource(R.string.agent_tool_packages_screen_dialog_cancel))
            }
        }
    )
}
