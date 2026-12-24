package com.muyuchat.feature.agent.workspace.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaIconButton
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.feature.agent.workspace.AgentSkillAdminLimits
import com.muyuchat.feature.agent.workspace.AgentWorkspaceActions
import com.muyuchat.feature.agent.workspace.AgentWorkspaceSurface
import com.muyuchat.feature.agent.workspace.AgentWorkspaceUiState
import com.muyuchat.feature.agent.workspace.R

/**
 * Settings-only surface of the Agent page: an overview hub of the five capability modules
 * (MCP, skills, tool packages, memory, workflows) that opens each full-screen sub-page on tap.
 */
@Composable
fun AgentSettingsContent(
    state: AgentWorkspaceUiState,
    actions: AgentWorkspaceActions,
    modifier: Modifier = Modifier
) {
    // Null means the overview hub is shown; non-null renders the chosen sub-page full-screen.
    var activeSurfaceName by rememberSaveable { mutableStateOf<String?>(null) }
    val activeSurface: AgentWorkspaceSurface? = activeSurfaceName?.let { name ->
        AgentWorkspaceSurface.entries.firstOrNull { it.name == name }
    } ?: state.surface.takeUnless {
        it == AgentWorkspaceSurface.HOME || it == AgentWorkspaceSurface.DETAIL
    }

    fun closeAllSurfaces() {
        actions.onCloseMcp()
        actions.onCloseSkills()
        actions.settings.onCloseToolPackages()
        actions.settings.onCloseMemory()
        actions.settings.onCloseWorkflows()
        activeSurfaceName = null
    }

    fun openSurface(surface: AgentWorkspaceSurface) {
        if (surface != AgentWorkspaceSurface.MCP) actions.onCloseMcp()
        if (surface != AgentWorkspaceSurface.SKILLS) actions.onCloseSkills()
        if (surface != AgentWorkspaceSurface.TOOL_PACKAGES) actions.settings.onCloseToolPackages()
        if (surface != AgentWorkspaceSurface.MEMORY) actions.settings.onCloseMemory()
        if (surface != AgentWorkspaceSurface.WORKFLOWS) actions.settings.onCloseWorkflows()
        activeSurfaceName = surface.name
        when (surface) {
            AgentWorkspaceSurface.MCP -> actions.onOpenMcp()
            AgentWorkspaceSurface.SKILLS -> actions.onOpenSkills()
            AgentWorkspaceSurface.TOOL_PACKAGES -> actions.settings.onOpenToolPackages()
            AgentWorkspaceSurface.MEMORY -> actions.settings.onOpenMemory()
            AgentWorkspaceSurface.WORKFLOWS -> actions.settings.onOpenWorkflows()
            AgentWorkspaceSurface.HOME, AgentWorkspaceSurface.DETAIL -> Unit
        }
    }

    BackHandler(enabled = activeSurface != null) {
        closeAllSurfaces()
    }

    if (activeSurface == null) {
        AgentSettingsOverviewHub(
            state = state,
            onOpenSurface = ::openSurface,
            modifier = modifier
        )
        return
    }

    Column(modifier = modifier.fillMaxSize()) {
        AgentSettingsSubPageHeader(
            current = activeSurface,
            state = state,
            actions = actions,
            onBackToHub = ::closeAllSurfaces
        )
        Box(Modifier.weight(1f)) {
            when (activeSurface) {
                AgentWorkspaceSurface.MCP -> AgentMcpScreen(
                    state = state.mcp,
                    actions = actions,
                    modifier = Modifier.fillMaxSize(),
                    embeddedInSettingsHost = true
                )

                AgentWorkspaceSurface.SKILLS -> AgentSkillsScreen(
                    state = state.skills,
                    actions = actions,
                    modifier = Modifier.fillMaxSize(),
                    embeddedInSettingsHost = true
                )

                AgentWorkspaceSurface.TOOL_PACKAGES -> AgentToolPackagesScreen(
                    state = state.settings.toolPackages,
                    actions = actions,
                    modifier = Modifier.fillMaxSize(),
                    embeddedInSettingsHost = true
                )

                AgentWorkspaceSurface.MEMORY -> AgentMemoryScreen(
                    state = state.settings.memory,
                    actions = actions,
                    modifier = Modifier.fillMaxSize(),
                    embeddedInSettingsHost = true
                )

                AgentWorkspaceSurface.WORKFLOWS -> AgentWorkflowsScreen(
                    state = state.settings.workflows,
                    launch = state.settings.workflowLaunch,
                    schedule = state.settings.workflowSchedule,
                    actions = actions,
                    modifier = Modifier.fillMaxSize(),
                    embeddedInSettingsHost = true
                )

                AgentWorkspaceSurface.HOME, AgentWorkspaceSurface.DETAIL -> Unit
            }
        }
    }
}

private data class SettingsHubModule(
    val surface: AgentWorkspaceSurface,
    val title: String,
    val subtitle: String,
    val badge: String,
    val badgeHighlighted: Boolean,
    val icon: ImageVector
)

@Composable
private fun AgentSettingsOverviewHub(
    state: AgentWorkspaceUiState,
    onOpenSurface: (AgentWorkspaceSurface) -> Unit,
    modifier: Modifier = Modifier
) {
    val mcpLabel = stringResource(R.string.agent_settings_tab_mcp)
    val skillsLabel = stringResource(R.string.agent_settings_tab_skills)
    val toolPackagesLabel = stringResource(R.string.agent_settings_tab_tool_packages)
    val memoryLabel = stringResource(R.string.agent_settings_tab_memory)
    val workflowsLabel = stringResource(R.string.agent_settings_tab_workflows)

    val mcpCount = state.mcp.servers.size
    val mcpEnabled = state.mcp.enabledCount
    val skillCount = state.skills.items.size
    val skillEnabled = state.skills.enabledCount
    val toolPkgCount = state.settings.toolPackages.items.size +
        state.settings.toolPackages.executable.items.size
    val memorySpaceCount = state.settings.memory.spaces.size
    val memoryItemCount = state.settings.memory.totalItemCount
    val workflowCount = state.settings.workflows.recipes.size

    val modules = listOf(
        SettingsHubModule(
            surface = AgentWorkspaceSurface.MCP,
            title = mcpLabel,
            subtitle = stringResource(R.string.agent_mcp_screen_empty_body),
            badge = if (mcpCount > 0) "$mcpEnabled/$mcpCount 已启用" else "未配置",
            badgeHighlighted = mcpEnabled > 0,
            icon = McaIcons.Layers
        ),
        SettingsHubModule(
            surface = AgentWorkspaceSurface.SKILLS,
            title = skillsLabel,
            subtitle = stringResource(R.string.agent_skills_screen_empty_body),
            badge = if (skillCount > 0) {
                "$skillEnabled/${AgentSkillAdminLimits.MAX_ENABLED_SKILLS} 已启用"
            } else {
                "未导入"
            },
            badgeHighlighted = skillEnabled > 0,
            icon = McaIcons.AutoAwesome
        ),
        SettingsHubModule(
            surface = AgentWorkspaceSurface.TOOL_PACKAGES,
            title = toolPackagesLabel,
            subtitle = stringResource(R.string.agent_tool_packages_screen_preview_empty_body),
            badge = if (toolPkgCount > 0) "$toolPkgCount 个工具包" else "未安装",
            badgeHighlighted = toolPkgCount > 0,
            icon = McaIcons.Build
        ),
        SettingsHubModule(
            surface = AgentWorkspaceSurface.MEMORY,
            title = memoryLabel,
            subtitle = stringResource(R.string.agent_memory_screen_empty_body),
            badge = if (memoryItemCount > 0) {
                "$memorySpaceCount 空间 · $memoryItemCount 条"
            } else if (memorySpaceCount > 0) {
                "$memorySpaceCount 个空间"
            } else {
                "暂无记忆"
            },
            badgeHighlighted = memoryItemCount > 0,
            icon = McaIcons.Psychology
        ),
        SettingsHubModule(
            surface = AgentWorkspaceSurface.WORKFLOWS,
            title = workflowsLabel,
            subtitle = stringResource(R.string.agent_workflows_screen_empty_body),
            badge = if (workflowCount > 0) "$workflowCount 个工作流" else "未创建",
            badgeHighlighted = workflowCount > 0,
            icon = McaIcons.AccountTree
        )
    )

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("agent-settings-hub"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(modules, key = { it.surface.name }) { module ->
            AgentSettingsCard(
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .clickable { onOpenSurface(module.surface) }
                    .testTag("agent-settings-tab-${module.surface.name}"),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (module.badgeHighlighted) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        },
                        modifier = Modifier.size(42.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = module.icon,
                                contentDescription = null,
                                tint = if (module.badgeHighlighted) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = module.title,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            AgentTag(
                                text = module.badge,
                                color = if (module.badgeHighlighted) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant
                                },
                                contentColor = if (module.badgeHighlighted) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = module.subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        imageVector = McaIcons.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun AgentSettingsSubPageHeader(
    current: AgentWorkspaceSurface,
    state: AgentWorkspaceUiState,
    actions: AgentWorkspaceActions,
    onBackToHub: () -> Unit
) {
    val title = when (current) {
        AgentWorkspaceSurface.MCP -> stringResource(R.string.agent_settings_tab_mcp)
        AgentWorkspaceSurface.SKILLS -> stringResource(R.string.agent_settings_tab_skills)
        AgentWorkspaceSurface.TOOL_PACKAGES -> stringResource(R.string.agent_settings_tab_tool_packages)
        AgentWorkspaceSurface.MEMORY -> stringResource(R.string.agent_settings_tab_memory)
        AgentWorkspaceSurface.WORKFLOWS -> stringResource(R.string.agent_settings_tab_workflows)
        AgentWorkspaceSurface.HOME, AgentWorkspaceSurface.DETAIL -> ""
    }
    val refreshAction: (() -> Unit)? = when (current) {
        AgentWorkspaceSurface.MCP -> actions.onRefreshMcp
        AgentWorkspaceSurface.SKILLS -> actions.onRefreshSkills
        AgentWorkspaceSurface.TOOL_PACKAGES -> actions.settings.onRefreshToolPackages
        AgentWorkspaceSurface.MEMORY -> actions.settings.onRefreshMemory
        AgentWorkspaceSurface.WORKFLOWS -> actions.settings.onRefreshWorkflows
        AgentWorkspaceSurface.HOME, AgentWorkspaceSurface.DETAIL -> null
    }
    val refreshEnabled = when (current) {
        AgentWorkspaceSurface.MCP -> state.mcp.busy == null && !state.mcp.loading
        AgentWorkspaceSurface.SKILLS -> state.skills.busy == null && !state.skills.loading
        AgentWorkspaceSurface.TOOL_PACKAGES -> state.settings.toolPackages.canRefresh
        AgentWorkspaceSurface.MEMORY -> state.settings.memory.canRefresh
        AgentWorkspaceSurface.WORKFLOWS -> state.settings.workflows.canRefresh
        AgentWorkspaceSurface.HOME, AgentWorkspaceSurface.DETAIL -> false
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 8.dp, end = 8.dp, top = 2.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        McaIconButton(
            contentDescription = stringResource(R.string.agent_mcp_screen_action_back),
            onClick = onBackToHub,
            tint = MaterialTheme.colorScheme.onSurface
        ) {
            Icon(
                imageVector = McaIcons.Back,
                contentDescription = null
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        if (refreshAction != null) {
            McaIconButton(
                contentDescription = stringResource(R.string.agent_mcp_screen_action_refresh),
                onClick = refreshAction,
                enabled = refreshEnabled,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            ) {
                Icon(
                    imageVector = McaIcons.Refresh,
                    contentDescription = null
                )
            }
        }
    }
}

enum class AgentSettingsEntry(val surface: AgentWorkspaceSurface) {
    MCP(AgentWorkspaceSurface.MCP),
    SKILLS(AgentWorkspaceSurface.SKILLS),
    TOOL_PACKAGES(AgentWorkspaceSurface.TOOL_PACKAGES),
    MEMORY(AgentWorkspaceSurface.MEMORY),
    WORKFLOWS(AgentWorkspaceSurface.WORKFLOWS)
}
