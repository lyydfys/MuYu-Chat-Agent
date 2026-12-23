package com.muyuchat.feature.agent.workspace.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaIconButton
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.feature.agent.workspace.AgentWorkspaceActions
import com.muyuchat.feature.agent.workspace.AgentWorkspaceSurface
import com.muyuchat.feature.agent.workspace.AgentWorkspaceUiState
import androidx.compose.ui.res.stringResource
import com.muyuchat.feature.agent.workspace.R

/**
 * Settings-only surface of the Agent page: MCP, skills, tool packages, memory, workflows.
 *
 * ## Why this exists
 *
 * These five screens are *configuration*, not task work. They used to be reachable only from inside
 * the independent Agent workspace tab (`AgentWorkspaceContent`'s surface navigation), which meant a
 * user who worked entirely from the chat page could never open them. This composable renders the
 * same screens — same state, same actions, same view model — from any caller that owns an
 * [AgentWorkspaceUiState] and [AgentWorkspaceActions], so a second entry point needs no duplicated
 * callback surface (a duplicate would silently stop working for whichever route forgot to map a new
 * intent).
 *
 * ## Why it renders nothing for HOME / DETAIL
 *
 * The caller decides *when* this surface is relevant (a settings entry). Rendering the task list
 * here as a fallback would make "open settings" land on the task list whenever no settings screen
 * happens to be flagged visible, which reads as a broken button. Returning an empty box keeps the
 * caller's own chrome in charge of the back affordance; [preferredSurface] tells the caller which
 * settings surface to open first.
 *
 * ## Contract
 *
 * - Purely presentational: it never opens/closes a settings surface itself, so back handling stays
 *   with the caller (which owns the same `actions.settings` callbacks).
 * - The five screens are unchanged; this only routes to them.
 */
@Composable
fun AgentSettingsContent(
    state: AgentWorkspaceUiState,
    actions: AgentWorkspaceActions,
    modifier: Modifier = Modifier
) {
    // Fall back to the first settings surface when no settings screen is flagged visible.
    //
    // The five screens are opened by the view model's own intents (`mcpBinding.open()`, ...), so a
    // page that is freshly entered reports HOME. Rendering nothing there made the entry look broken:
    // the tab switched (verified by a visible=true log) but the user still saw the chat page behind
    // it. Rendering the MCP surface is the honest default — it is the screen that explains itself
    // (list + "add a server") and needs no configuration to be useful.
    val requested = when (state.surface) {
        AgentWorkspaceSurface.HOME, AgentWorkspaceSurface.DETAIL -> AgentWorkspaceSurface.MCP
        else -> state.surface
    }
    Column(modifier = modifier.fillMaxSize()) {
        // Without this row the settings entry could only ever show MCP: all five screens exist and
        // each one is complete, but nothing inside them navigates to a sibling, so 技能 / 工具包 /
        // 记忆 / 工作流 were reachable only from the (now removed) workspace tab. A user opening
        // "Agent 配置" therefore saw MCP forever — which reads as four missing pages, not as a
        // missing switcher.
        AgentSettingsSurfaceTabs(
            current = requested,
            actions = actions,
            state = state
        )
        Box(Modifier.weight(1f)) {
            when (requested) {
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

                // Unreachable: HOME/DETAIL were mapped to MCP above. Kept so the `when` stays
                // exhaustive when a new surface is added.
                AgentWorkspaceSurface.HOME, AgentWorkspaceSurface.DETAIL -> Unit
            }
        }
    }
}

/**
 * The five-way switcher at the top of the settings surface.
 *
 * Only opens: closing an individual settings screen is the caller's back affordance, and leaving it
 * to the tabs would let two screens be "open" at once, since `surface` is a single projection of
 * five independent `visible` flags.
 */
@Composable
private fun AgentSettingsSurfaceTabs(
    current: AgentWorkspaceSurface,
    actions: AgentWorkspaceActions,
    state: AgentWorkspaceUiState
) {
    // 分组标签走资源（这是界面上的导航名，必须跟随语言）。
    val entries = listOf(
        AgentWorkspaceSurface.MCP to stringResource(R.string.agent_settings_tab_mcp),
        AgentWorkspaceSurface.SKILLS to stringResource(R.string.agent_settings_tab_skills),
        AgentWorkspaceSurface.TOOL_PACKAGES to
            stringResource(R.string.agent_settings_tab_tool_packages),
        AgentWorkspaceSurface.MEMORY to stringResource(R.string.agent_settings_tab_memory),
        AgentWorkspaceSurface.WORKFLOWS to stringResource(R.string.agent_settings_tab_workflows)
    )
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
            .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            entries.forEach { (surface, label) ->
                val selected = surface == current
                McaButton(
                    style = if (selected) McaButtonStyle.Primary else McaButtonStyle.Outlined,
                    shape = ButtonDefaults.textShape,
                    onClick = {
                        // Close every other settings surface first, then open the chosen one.
                        //
                        // `state.surface` is a projection of five independent `visible` flags resolved
                        // by a fixed priority (MCP > SKILLS > TOOL_PACKAGES > MEMORY > WORKFLOWS). Opening
                        // a tab without closing the others therefore does nothing visible: the higher
                        // priority surface keeps winning. On device exactly that happened — tapping 工具包
                        // / 记忆 / 工作流 left the SKILLS content in place, while tapping MCP appeared to
                        // work only because MCP is the highest-priority surface anyway.
                        if (surface != AgentWorkspaceSurface.MCP) actions.onCloseMcp()
                        if (surface != AgentWorkspaceSurface.SKILLS) actions.onCloseSkills()
                        if (surface != AgentWorkspaceSurface.TOOL_PACKAGES) {
                            actions.settings.onCloseToolPackages()
                        }
                        if (surface != AgentWorkspaceSurface.MEMORY) actions.settings.onCloseMemory()
                        if (surface != AgentWorkspaceSurface.WORKFLOWS) actions.settings.onCloseWorkflows()
                        when (surface) {
                            AgentWorkspaceSurface.MCP -> actions.onOpenMcp()
                            AgentWorkspaceSurface.SKILLS -> actions.onOpenSkills()
                            AgentWorkspaceSurface.TOOL_PACKAGES -> actions.settings.onOpenToolPackages()
                            AgentWorkspaceSurface.MEMORY -> actions.settings.onOpenMemory()
                            AgentWorkspaceSurface.WORKFLOWS -> actions.settings.onOpenWorkflows()
                            else -> Unit
                        }
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("agent-settings-tab-" + surface.name)
                ) {
                    Text(label, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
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

/**
 * The settings surface an entry point should open first, and the action that opens it.
 *
 * A settings entry cannot call `binding.open()` directly: those live on the view model, which the
 * caller may not hold. It passes the intent instead, so the same five screens work no matter who
 * owns the view model. Order is deliberate — MCP first because a user who has never configured a
 * server sees the most explanatory screen (it lists servers and explains how to add one), while
 * 技能/工具包 are empty until a package is imported.
 */
enum class AgentSettingsEntry(val surface: AgentWorkspaceSurface) {
    MCP(AgentWorkspaceSurface.MCP),
    SKILLS(AgentWorkspaceSurface.SKILLS),
    TOOL_PACKAGES(AgentWorkspaceSurface.TOOL_PACKAGES),
    MEMORY(AgentWorkspaceSurface.MEMORY),
    WORKFLOWS(AgentWorkspaceSurface.WORKFLOWS)
}
