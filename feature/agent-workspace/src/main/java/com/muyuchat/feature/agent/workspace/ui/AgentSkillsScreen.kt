package com.muyuchat.feature.agent.workspace.ui

import com.muyuchat.core.designsystem.McaIcons
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaIconButton
import com.muyuchat.core.designsystem.McaDialog
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaSwitch
import com.muyuchat.core.designsystem.mcaTopScrollEdgeFade
import com.muyuchat.feature.agent.workspace.AgentSkillAdminLimits
import com.muyuchat.feature.agent.workspace.AgentSkillOperationKind
import com.muyuchat.feature.agent.workspace.AgentSkillUiItem
import com.muyuchat.feature.agent.workspace.AgentSkillsUiState
import com.muyuchat.feature.agent.workspace.AgentWorkspaceActions
import com.muyuchat.feature.agent.workspace.R

/**
 * Skills management surface: one quiet LazyColumn, static progress text (no animation loop),
 * 48dp touch targets and the existing McaTheme roles only.
 *
 * The page never shows a raw manifest/hash/tool object; names/versions and the declared-tool count
 * are the only Skill facts rendered. Scripts are described as preview-only, never executable.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun AgentSkillsScreen(
    state: AgentSkillsUiState,
    actions: AgentWorkspaceActions,
    modifier: Modifier = Modifier,
    embeddedInSettingsHost: Boolean = false
) {
    val backDescription = stringResource(R.string.agent_skills_screen_action_back)
    val refreshLabel = stringResource(R.string.agent_skills_screen_action_refresh)
    val confirmationMarker = state.uninstallConfirmation
    val pendingUninstallText = if (confirmationMarker == null) {
        ""
    } else {
        stringResource(R.string.agent_skills_screen_pending_uninstall, confirmationMarker.name)
    }
    val installedTitle = stringResource(R.string.agent_skills_screen_section_installed)
    val enabledTrailing = stringResource(
        R.string.agent_skills_screen_section_enabled_trailing,
        state.enabledCount,
        AgentSkillAdminLimits.MAX_ENABLED_SKILLS
    )
    val loadingLabel = stringResource(R.string.agent_skills_screen_loading_skills)
    val emptyTitle = stringResource(R.string.agent_skills_screen_empty_title)
    val emptyBody = stringResource(R.string.agent_skills_screen_empty_body)
    val limitReachedMessage = stringResource(
        R.string.agent_skills_screen_limit_reached,
        AgentSkillAdminLimits.MAX_ENABLED_SKILLS
    )
    val scopeNote = stringResource(R.string.agent_skills_screen_note_scope)
    AgentSettingsScaffold(
        title = "Skills",
        listTestTag = "agent.skills",
        backDescription = backDescription,
        onBack = actions.onCloseSkills,
        onRefresh = actions.onRefreshSkills,
        refreshEnabled = state.busy == null && !state.loading,
        modifier = modifier,
        embeddedInSettingsHost = embeddedInSettingsHost
    ) {
            val notice = state.notice
            if (notice != null) {
                item("skills.notice") {
                    // 有通知码时按码翻译（名称走占位符）；否则显示原文。
                    AgentInlineBanner(
                        agentAdminNoticeText(state.noticeCode, state.noticeArg, notice),
                        onDismiss = actions.onDismissSkillStatus
                    )
                }
            }
            val error = state.error
            if (error != null) {
                item("skills.error") {
                    AgentInlineBanner(
                        // 按错误码翻译；码未登记时才显示原始 message。
                        message = agentAdminErrorText(error.code, error.message),
                        isError = true,
                        onDismiss = actions.onDismissSkillStatus
                    )
                }
            }
            val busyKind = state.busy
            if (busyKind != null) {
                item("skills.busy") { SkillsProgress(busyKind) }
            }
            if (confirmationMarker != null) {
                // The dialog owns its own focus; this row is intentionally not a focus target.
                item("skills.confirmation.marker") {
                    Text(
                        text = pendingUninstallText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            item("skills.header") {
                AgentSectionHeader(
                    title = installedTitle,
                    trailing = enabledTrailing
                )
            }

            when {
                state.loading && state.items.isEmpty() -> item("skills.loading") {
                    AgentStaticLoading(loadingLabel)
                }

                state.empty -> item("skills.empty") {
                    AgentSettingsEmptyState(
                        title = emptyTitle,
                        body = emptyBody,
                        icon = McaIcons.AutoAwesome
                    )
                }

                else -> items(state.items, key = { it.skillId }) { item ->
                    SkillsRow(item = item, state = state, actions = actions)
                }
            }

            if (state.limitReached) {
                item("skills.limit") {
                    AgentInlineBanner(message = limitReachedMessage)
                }
            }

            item("skills.import") {
                ImportActions(state = state, actions = actions)
            }
            item("skills.note") {
                AgentSettingsNote(text = scopeNote)
            }
    }

    state.uninstallConfirmation?.let { confirmation ->
        AgentSkillUninstallDialog(
            name = confirmation.name,
            busy = state.busy == AgentSkillOperationKind.UNINSTALL,
            onConfirm = actions.onConfirmSkillUninstall,
            onCancel = actions.onCancelSkillUninstall
        )
    }
}

@Composable
private fun SkillsRow(
    item: AgentSkillUiItem,
    state: AgentSkillsUiState,
    actions: AgentWorkspaceActions
) {
    val enabledStateLabel = stringResource(R.string.agent_skills_screen_state_enabled)
    val disabledStateLabel = stringResource(R.string.agent_skills_screen_state_disabled)
    val stateLabel = if (item.enabled) enabledStateLabel else disabledStateLabel
    val toggleDescription = if (item.enabled) {
        stringResource(R.string.agent_skills_screen_toggle_disable, item.name)
    } else {
        stringResource(R.string.agent_skills_screen_toggle_enable, item.name)
    }
    val uninstallLabel = stringResource(R.string.agent_skills_screen_action_uninstall)

    AgentSettingsCard(
        modifier = Modifier.testTag("skills.item.${item.skillId}"),
        highlighted = item.enabled
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = item.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    AgentTag(text = item.versionLabel)
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "$stateLabel · ${item.allowedToolsLabel}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (item.description.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = item.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            McaSwitch(
                checked = item.enabled,
                onCheckedChange = { enabled -> actions.onSetSkillEnabled(item.skillId, enabled) },
                enabled = state.canToggle(item),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("skills.toggle.${item.skillId}")
                    .semantics { contentDescription = toggleDescription }
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            McaButton(
                style = McaButtonStyle.Text,
                shape = ButtonDefaults.textShape,
                onClick = { actions.onRequestSkillUninstall(item.skillId) },
                enabled = state.canUninstall(),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("skills.uninstall.${item.skillId}"),
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                )
            ) {
                Text(uninstallLabel)
            }
        }
    }
}

@Composable
private fun ImportActions(state: AgentSkillsUiState, actions: AgentWorkspaceActions) {
    val importSectionTitle = stringResource(R.string.agent_skills_screen_import_section_title)
    val importZipLabel = stringResource(R.string.agent_skills_screen_action_import_zip)
    val importTreeLabel = stringResource(R.string.agent_skills_screen_action_import_tree)

    Column(modifier = Modifier.padding(top = 12.dp, bottom = 4.dp)) {
        Text(
            text = importSectionTitle,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            McaButton(
                style = McaButtonStyle.Outlined,
                shape = ButtonDefaults.outlinedShape,
                onClick = actions.onImportSkillZip,
                enabled = state.canImport,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("skills.import.zip")
            ) {
                Text(importZipLabel)
            }
            McaButton(
                style = McaButtonStyle.Outlined,
                shape = ButtonDefaults.outlinedShape,
                onClick = actions.onImportSkillTree,
                enabled = state.canImport,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("skills.import.tree")
            ) {
                Text(importTreeLabel)
            }
        }
    }
}

@Composable
private fun SkillsProgress(kind: AgentSkillOperationKind) {
    val text = when (kind) {
        AgentSkillOperationKind.LISTING -> stringResource(R.string.agent_skills_screen_loading_skills)
        AgentSkillOperationKind.IMPORT_ZIP ->
            stringResource(R.string.agent_skills_screen_progress_import_zip)
        AgentSkillOperationKind.IMPORT_TREE ->
            stringResource(R.string.agent_skills_screen_progress_import_tree)
        AgentSkillOperationKind.TOGGLE ->
            stringResource(R.string.agent_skills_screen_progress_toggle)
        AgentSkillOperationKind.UNINSTALL ->
            stringResource(R.string.agent_skills_screen_progress_uninstall)
    }
    Surface(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(8.dp)
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * Uninstall confirmation. Cancel is declared first and nothing requests initial focus, so the
 * destructive action is never the default focus target.
 */
@Composable
private fun AgentSkillUninstallDialog(
    name: String,
    busy: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit
) {
    val dialogTitle = stringResource(R.string.agent_skills_screen_uninstall_dialog_title)
    val dialogBody = stringResource(R.string.agent_skills_screen_uninstall_dialog_body)
    val busyLabel = stringResource(R.string.agent_skills_screen_busy_uninstalling)
    val cancelLabel = stringResource(R.string.agent_skills_screen_action_cancel)
    val confirmUninstallLabel = stringResource(R.string.agent_skills_screen_action_uninstall)

    McaDialog(
        onDismissRequest = { if (!busy) onCancel() },
        title = { Text(dialogTitle) },
        text = {
            Column {
                Text(
                    text = name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = dialogBody,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (busy) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = busyLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        dismissButton = {
            McaButton(
                style = McaButtonStyle.Text,
                shape = ButtonDefaults.textShape,
                onClick = onCancel,
                enabled = !busy,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("skills.cancel.uninstall")
            ) {
                Text(cancelLabel)
            }
        },
        confirmButton = {
            McaButton(
                style = McaButtonStyle.Text,
                shape = ButtonDefaults.textShape,
                onClick = onConfirm,
                enabled = !busy,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("skills.confirm.uninstall"),
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                )
            ) {
                Text(confirmUninstallLabel)
            }
        }
    )
}

