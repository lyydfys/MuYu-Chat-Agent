package com.muyuchat.mca

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.ui.platform.LocalContext
import com.muyuchat.feature.agent.workspace.AgentWorkspaceRoute
import com.muyuchat.mca.settings.AgentNetworkPreferenceStore
import com.muyuchat.mca.presentation.rememberAgentDocumentLauncher

/**
 * The Agent settings overlay: the Agent workspace opened in `settingsOnly` mode.
 *
 * Extracted from `McaApp` for the same reason as [McaSettingsTab] - every overlay tab is ~30 lines
 * of a single screen call, and `MainActivity` sits against an 800-line budget (EX-001). A tab that
 * grows inside `McaApp` pushes the file over the line even when nothing about the shell changed.
 *
 * The rule this establishes: **a new overlay tab gets its own file**, so adding one cannot silently
 * breach the budget again.
 *
 * Behaviour is unchanged: same crossfade keys, same dismiss target, and the same workspace arguments.
 * The `settingsOnly = true` flag is what makes this page the settings-scoped variant rather than the
 * regular workspace tab.
 */
@Composable
internal fun McaAgentSettingsTab(
    visible: Boolean,
    stateHolder: SaveableStateHolder,
    viewModel: MainViewModel,
    onDismissStart: () -> Unit,
    onDismiss: () -> Unit
) {
    CrossfadeTabPage(
        visible = visible,
        stateHolder = stateHolder,
        tabKey = AppTab.AGENT_SETTINGS.name,
        label = "tab-agent-settings",
        onDismissStart = onDismissStart,
        onDismiss = onDismiss
    ) { pageModifier, closePage ->
        // Resolved here rather than inside the route: the route receives a store, not a Context.
        val agentSettingsContext = LocalContext.current.applicationContext
        AgentWorkspaceRoute(
            queries = viewModel.agentWorkspacePorts.runtime.queries,
            commands = viewModel.agentWorkspacePorts.runtime,
            modelCatalog = viewModel.agentWorkspacePorts.modelCatalog,
            onBack = closePage,
            onLoadLocalModel = viewModel::selectChatModel,
            modifier = pageModifier,
            packageActions = viewModel.agentWorkspacePorts.packageActions,
            skillAdmin = viewModel.agentWorkspacePorts.skillAdmin,
            mcpAdmin = viewModel.agentWorkspacePorts.mcpAdmin,
            toolPackageAdmin = viewModel.agentWorkspacePorts.toolPackageAdmin,
            memoryAdmin = viewModel.agentWorkspacePorts.memoryAdmin,
            workflowAdmin = viewModel.agentWorkspacePorts.workflowAdmin,
            workflowLaunch = viewModel.agentWorkspacePorts.workflowAdmin,
            workflowSchedule = viewModel.agentWorkspacePorts.workflowSchedule,
            networkPreference = remember(agentSettingsContext) {
                AgentNetworkPreferenceStore(agentSettingsContext)
            },
            documentLauncher = rememberAgentDocumentLauncher(),
            settingsOnly = true
        )
    }
}
