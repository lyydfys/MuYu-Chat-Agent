package com.muyuchat.mca

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.ui.Modifier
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
 *
 * This file stays a container only: `MainShellMotionContractTest` forbids visual tokens and clickable
 * surfaces here. The screen-control status row therefore lives in its own file
 * ([AgentScreenAccessRow]) and is merely placed by this container.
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
        // 页面本身负责铺背景与页头；这里只做容器与参数搬运。
        val agentSettingsContext = LocalContext.current.applicationContext
        AgentSettingsScreen(
            viewModel = viewModel,
            modifier = pageModifier,
            onBack = closePage,
            // 页面被保留在组合里，重新进入时不会再走 ON_RESUME；
            // 把可见性传进去，屏幕状态才会重读而不是停在旧快照。
            visible = visible
        ) {
            AgentWorkspaceRoute(
                queries = viewModel.agentWorkspacePorts.runtime.queries,
                commands = viewModel.agentWorkspacePorts.runtime,
                modelCatalog = viewModel.agentWorkspacePorts.modelCatalog,
                onBack = closePage,
                onLoadLocalModel = viewModel::selectChatModel,
                modifier = Modifier.weight(1f),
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
}
