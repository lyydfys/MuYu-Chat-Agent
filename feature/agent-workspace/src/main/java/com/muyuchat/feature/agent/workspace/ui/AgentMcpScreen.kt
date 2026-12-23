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
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import com.muyuchat.core.designsystem.McaSoftGlassPageScope
import com.muyuchat.core.designsystem.McaSwitch
import com.muyuchat.core.designsystem.McaTextField
import com.muyuchat.core.designsystem.mcaSoftGlassPageCanvas
import com.muyuchat.core.designsystem.mcaTopScrollEdgeFade
import com.muyuchat.feature.agent.workspace.AgentMcpAddDraftUi
import com.muyuchat.feature.agent.workspace.AgentMcpOperationKind
import com.muyuchat.feature.agent.workspace.AgentMcpUiItem
import com.muyuchat.feature.agent.workspace.AgentMcpUiState
import com.muyuchat.feature.agent.workspace.AgentWorkspaceActions
import com.muyuchat.feature.agent.workspace.R

/**
 * MCP registry surface: one quiet LazyColumn, static progress text, 48dp targets, McaTheme roles.
 *
 * This page only edits durable server configs. It deliberately offers no "connect"/"test" action:
 * connections stay gated by the per-run egress policy, so a green enabled switch must never imply
 * reachability. A bearer token may be entered; it is stored only in the Keystore-backed credential
 * store and never rendered back.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun AgentMcpScreen(
    state: AgentMcpUiState,
    actions: AgentWorkspaceActions,
    modifier: Modifier = Modifier,
    embeddedInSettingsHost: Boolean = false
) {
    val titleText = stringResource(R.string.agent_mcp_screen_title)
    val backDescription = stringResource(R.string.agent_mcp_screen_action_back)
    val refreshLabel = stringResource(R.string.agent_mcp_screen_action_refresh)
    val registeredTitle = stringResource(R.string.agent_mcp_screen_section_registered)
    val registeredTrailing = stringResource(
        R.string.agent_mcp_screen_section_registered_trailing,
        state.servers.size,
        state.enabledCount
    )
    val loadingLabel = stringResource(R.string.agent_mcp_screen_loading_servers)
    val emptyTitle = stringResource(R.string.agent_mcp_screen_empty_title)
    val emptyBody = stringResource(R.string.agent_mcp_screen_empty_body)
    val addServerLabel = stringResource(R.string.agent_mcp_screen_action_add_server)
    val scopeNote = stringResource(R.string.agent_mcp_screen_note_scope)
    val listState = rememberLazyListState()
    val canScrollBackward by remember(listState) { derivedStateOf { listState.canScrollBackward } }

    McaSoftGlassPageScope {
        Box(modifier = modifier.fillMaxSize().mcaSoftGlassPageCanvas()) {
            Scaffold(
                modifier = Modifier.fillMaxSize(),
                containerColor = Color.Transparent,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                topBar = {
                    if (!embeddedInSettingsHost) {
                        TopAppBar(
                            expandedHeight = 52.dp,
                            windowInsets = WindowInsets(0, 0, 0, 0),
                            title = { Text(titleText, style = MaterialTheme.typography.titleMedium) },
                            navigationIcon = {
                                McaIconButton(
                                    contentDescription = backDescription,
                                    onClick = actions.onCloseMcp
                                ) {
                                    Icon(McaIcons.Back, contentDescription = null)
                                }
                            },
                            actions = {
                                McaButton(
                                    style = McaButtonStyle.Text,
                                    shape = ButtonDefaults.textShape,
                                    onClick = actions.onRefreshMcp,
                                    enabled = state.busy == null && !state.loading,
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text(refreshLabel)
                                }
                            },
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = Color.Transparent,
                                titleContentColor = MaterialTheme.colorScheme.onSurface
                            )
                        )
                    }
                }
            ) { innerPadding ->
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .mcaTopScrollEdgeFade(scrolled = canScrollBackward, fadeHeight = 16.dp)
                        .testTag("agent.mcp"),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp)
                ) {
            val notice = state.notice
            if (notice != null) {
                item("mcp.notice") {
                    // 有通知码时按码翻译（名称走占位符）；否则显示原文。
                    AgentInlineBanner(
                        agentAdminNoticeText(state.noticeCode, state.noticeArg, notice),
                        onDismiss = actions.onDismissMcpStatus
                    )
                }
            }
            val error = state.error
            if (error != null) {
                item("mcp.error") {
                    AgentInlineBanner(
                        // 按错误码翻译；码未登记时才显示原始 message。
                        message = agentAdminErrorText(error.code, error.message),
                        isError = true,
                        onDismiss = actions.onDismissMcpStatus
                    )
                }
            }
            val busyKind = state.busy
            if (busyKind != null) {
                item("mcp.busy") { McpProgress(busyKind) }
            }

            item("mcp.header") {
                AgentSectionHeader(
                    title = registeredTitle,
                    trailing = registeredTrailing
                )
            }

            when {
                state.loading && state.servers.isEmpty() -> item("mcp.loading") {
                    AgentStaticLoading(loadingLabel)
                }

                state.empty -> item("mcp.empty") {
                    Column(modifier = Modifier.padding(vertical = 8.dp)) {
                        Text(
                            text = emptyTitle,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = emptyBody,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                else -> items(state.servers, key = { it.serverId }) { server ->
                    McpServerRow(server = server, state = state, actions = actions)
                }
            }

            item("mcp.add") {
                McaButton(
                    style = McaButtonStyle.Outlined,
                    shape = ButtonDefaults.outlinedShape,
                    onClick = actions.onOpenMcpAddDialog,
                    enabled = state.canAdd,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp)
                        .heightIn(min = 48.dp)
                        .testTag("mcp.add")
                ) {
                    Text(addServerLabel)
                }
            }
            item("mcp.note") {
                Text(
                    text = scopeNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp, bottom = 8.dp)
                )
            }
                }
            }
        }
    }

    state.removeConfirmation?.let { confirmation ->
        McpRemoveDialog(
            displayName = confirmation.displayName,
            busy = state.busy == AgentMcpOperationKind.REMOVE,
            onConfirm = actions.onConfirmMcpRemove,
            onCancel = actions.onCancelMcpRemove
        )
    }

    state.addDraft?.let { draft ->
        McpAddDialog(
            draft = draft,
            busy = state.busy == AgentMcpOperationKind.ADD,
            onNameChange = actions.onMcpAddNameChange,
            onEndpointChange = actions.onMcpAddEndpointChange,
            onTokenChange = actions.onMcpAddTokenChange,
            onAllowLocalChange = actions.onMcpAddAllowLocalChange,
            onSubmit = actions.onSubmitMcpAdd,
            onDismiss = actions.onDismissMcpAddDialog
        )
    }
}

@Composable
private fun McpServerRow(
    server: AgentMcpUiItem,
    state: AgentMcpUiState,
    actions: AgentWorkspaceActions
) {
    val localBadge = stringResource(R.string.agent_mcp_screen_badge_local)
    val allowNetworkLabel = stringResource(R.string.agent_mcp_screen_label_allow_network)
    val allowNetworkHint = stringResource(R.string.agent_mcp_screen_hint_allow_network)
    val removeLabel = stringResource(R.string.agent_mcp_screen_action_remove)
    val toggleDescription = if (server.enabled) {
        stringResource(R.string.agent_mcp_screen_toggle_disable, server.displayName)
    } else {
        stringResource(R.string.agent_mcp_screen_toggle_enable, server.displayName)
    }
    val networkDescription = if (server.allowAgentNetwork) {
        stringResource(R.string.agent_mcp_screen_network_desc_off, server.displayName)
    } else {
        stringResource(R.string.agent_mcp_screen_network_desc_on, server.displayName)
    }

    Column(modifier = Modifier.testTag("mcp.item.${server.serverId}")) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = server.displayName,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (server.allowLocal) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = localBadge,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = server.endpoint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = server.statusLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            McaSwitch(
                checked = server.enabled,
                onCheckedChange = { enabled -> actions.onSetMcpEnabled(server.serverId, enabled) },
                enabled = state.canToggle(),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("mcp.toggle.${server.serverId}")
                    .semantics {
                        contentDescription = toggleDescription
                    }
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = allowNetworkLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = allowNetworkHint,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            McaSwitch(
                checked = server.allowAgentNetwork,
                onCheckedChange = { allowed ->
                    actions.onSetMcpAgentNetworkAllowed(server.serverId, allowed)
                },
                enabled = state.canToggle(),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("mcp.network.${server.serverId}")
                    .semantics {
                        contentDescription = networkDescription
                    }
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
            horizontalArrangement = Arrangement.End
        ) {
            McaButton(
                style = McaButtonStyle.Text,
                shape = ButtonDefaults.textShape,
                onClick = { actions.onRequestMcpRemove(server.serverId) },
                enabled = state.canRemove(),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("mcp.remove.${server.serverId}"),
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                )
            ) {
                Text(removeLabel)
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
private fun McpProgress(kind: AgentMcpOperationKind) {
    val text = when (kind) {
        AgentMcpOperationKind.LISTING -> stringResource(R.string.agent_mcp_screen_loading_servers)
        AgentMcpOperationKind.ADD -> stringResource(R.string.agent_mcp_screen_progress_saving_config)
        AgentMcpOperationKind.TOGGLE -> stringResource(R.string.agent_mcp_screen_progress_toggle)
        AgentMcpOperationKind.NETWORK -> stringResource(R.string.agent_mcp_screen_progress_network)
        AgentMcpOperationKind.REMOVE -> stringResource(R.string.agent_mcp_screen_progress_remove)
    }
    AgentInlineBanner(message = text)
}

/**
 * Add dialog. Cancel is declared first and no focus is requested, so the destructive/none-default
 * path is never focused. A rejected submit keeps the draft open with the host's safe message.
 */
@Composable
private fun McpAddDialog(
    draft: AgentMcpAddDraftUi,
    busy: Boolean,
    onNameChange: (String) -> Unit,
    onEndpointChange: (String) -> Unit,
    onTokenChange: (String) -> Unit,
    onAllowLocalChange: (Boolean) -> Unit,
    onSubmit: () -> Unit,
    onDismiss: () -> Unit
) {
    val dialogTitle = stringResource(R.string.agent_mcp_screen_add_dialog_title)
    val nameLabel = stringResource(R.string.agent_mcp_screen_label_name)
    val endpointLabel = stringResource(R.string.agent_mcp_screen_label_endpoint)
    val tokenLabel = stringResource(R.string.agent_mcp_screen_label_bearer_token)
    val tokenPlaceholder = stringResource(R.string.agent_mcp_screen_placeholder_token)
    val localServerLabel = stringResource(R.string.agent_mcp_screen_label_local_server)
    val localServerHint = stringResource(R.string.agent_mcp_screen_hint_local_server)
    val addNote = stringResource(R.string.agent_mcp_screen_add_note)
    val savingLabel = stringResource(R.string.agent_mcp_screen_busy_saving)
    val cancelLabel = stringResource(R.string.agent_mcp_screen_action_cancel)
    val confirmAddLabel = stringResource(R.string.agent_mcp_screen_action_add)

    McaDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(dialogTitle) },
        text = {
            Column {
                McaTextField(
                    value = draft.displayName,
                    onValueChange = onNameChange,
                    label = { Text(nameLabel) },
                    singleLine = true,
                    enabled = !busy,
                    isError = draft.validationMessage != null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("mcp.add.name")
                )
                Spacer(Modifier.height(8.dp))
                McaTextField(
                    value = draft.endpoint,
                    onValueChange = onEndpointChange,
                    label = { Text(endpointLabel) },
                    placeholder = { Text("https://example.com/mcp") },
                    singleLine = true,
                    enabled = !busy,
                    isError = draft.validationMessage != null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("mcp.add.endpoint")
                )
                Spacer(Modifier.height(8.dp))
                McaTextField(
                    value = draft.bearerToken,
                    onValueChange = onTokenChange,
                    label = { Text(tokenLabel) },
                    placeholder = { Text(tokenPlaceholder) },
                    singleLine = true,
                    enabled = !busy,
                    isError = draft.validationMessage != null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("mcp.add.token")
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = localServerLabel,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = localServerHint,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    McaSwitch(
                        checked = draft.allowLocal,
                        onCheckedChange = onAllowLocalChange,
                        enabled = !busy,
                        contentDescription = localServerLabel,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("mcp.add.local")
                    )
                }
                val validation = draft.validationMessage
                if (validation != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        // 有校验码时按码翻译（带上限的码传数字）；否则显示原文。
                        text = agentMcpFormText(
                            draft.validationCode,
                            draft.validationLimit,
                            validation
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                Text(
                    text = addNote,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp)
                )
                if (busy) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = savingLabel,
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
                onClick = onDismiss,
                enabled = !busy,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("mcp.add.cancel")
            ) {
                Text(cancelLabel)
            }
        },
        confirmButton = {
            McaButton(
                style = McaButtonStyle.Text,
                shape = ButtonDefaults.textShape,
                onClick = onSubmit,
                enabled = !busy,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("mcp.add.submit")
            ) {
                Text(confirmAddLabel)
            }
        }
    )
}

/** Remove confirmation; cancel comes first and nothing requests initial focus. */
@Composable
private fun McpRemoveDialog(
    displayName: String,
    busy: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit
) {
    val dialogTitle = stringResource(R.string.agent_mcp_screen_remove_dialog_title)
    val dialogBody = stringResource(R.string.agent_mcp_screen_remove_dialog_body)
    val busyLabel = stringResource(R.string.agent_mcp_screen_busy_removing)
    val cancelLabel = stringResource(R.string.agent_mcp_screen_action_cancel)
    val confirmRemoveLabel = stringResource(R.string.agent_mcp_screen_action_remove)

    McaDialog(
        onDismissRequest = { if (!busy) onCancel() },
        title = { Text(dialogTitle) },
        text = {
            Column {
                Text(
                    text = displayName,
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
                    .testTag("mcp.remove.cancel")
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
                    .testTag("mcp.remove.confirm"),
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                )
            ) {
                Text(confirmRemoveLabel)
            }
        }
    )
}
