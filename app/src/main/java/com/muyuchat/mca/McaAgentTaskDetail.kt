package com.muyuchat.mca

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.muyuchat.feature.agent.workspace.AgentWorkspaceRoute
import com.muyuchat.mca.settings.AgentNetworkPreferenceStore
import com.muyuchat.mca.presentation.rememberAgentDocumentLauncher

/**
 * 聊天里就地打开「某个 Agent 任务」的详情。
 *
 * ## 为什么复用官方工作区路由，而不是再造一个详情页
 *
 * `AgentTaskDetailScreen` 是 699 行的时线 / 审批 / 提问 / 制品界面，且属于 `feature:agent-workspace`
 * ——`feature:chat` 既不能 import 它，也不该复制一份，否则两个视图迟早对同一次 run 给出不同说法。
 * 因此 `feature:chat` 只留一个 `@Composable (taskId, onClose)` 插槽，由 app 注入本文件；
 * `AgentWorkspaceRoute(initialTaskId = …)` 自己会把视图模型切到 DETAIL 表面。
 *
 * ## 为什么不是 `settingsOnly`
 *
 * 设置页那一条传 `true`，只渲染五个配置面；这里是任务的详情，必须传 `false` 并给出
 * `initialTaskId`——给出任务 id 正是该路由「有内容」的判据，没有 id 它会立刻 `onBack()`。
 */
@Composable
internal fun McaAgentTaskDetail(
    viewModel: MainViewModel,
    taskId: String,
    onClose: () -> Unit
) {
    val context = LocalContext.current.applicationContext
    AgentWorkspaceRoute(
        queries = viewModel.agentWorkspacePorts.runtime.queries,
        commands = viewModel.agentWorkspacePorts.runtime,
        modelCatalog = viewModel.agentWorkspacePorts.modelCatalog,
        onBack = onClose,
        onLoadLocalModel = viewModel::selectChatModel,
        packageActions = viewModel.agentWorkspacePorts.packageActions,
        skillAdmin = viewModel.agentWorkspacePorts.skillAdmin,
        mcpAdmin = viewModel.agentWorkspacePorts.mcpAdmin,
        toolPackageAdmin = viewModel.agentWorkspacePorts.toolPackageAdmin,
        memoryAdmin = viewModel.agentWorkspacePorts.memoryAdmin,
        workflowAdmin = viewModel.agentWorkspacePorts.workflowAdmin,
        workflowLaunch = viewModel.agentWorkspacePorts.workflowAdmin,
        workflowSchedule = viewModel.agentWorkspacePorts.workflowSchedule,
        networkPreference = remember(context) { AgentNetworkPreferenceStore(context) },
        documentLauncher = rememberAgentDocumentLauncher(),
        settingsOnly = false,
        initialTaskId = taskId
    )
}
