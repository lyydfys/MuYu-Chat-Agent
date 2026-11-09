package com.muyuchat.feature.agent.workspace.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.muyuchat.feature.agent.workspace.AgentWorkspaceActions
import com.muyuchat.feature.agent.workspace.AgentWorkspaceSurface
import com.muyuchat.feature.agent.workspace.AgentWorkspaceUiState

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
    when (requested) {
        AgentWorkspaceSurface.MCP -> AgentMcpScreen(
            state = state.mcp,
            actions = actions,
            modifier = modifier
        )

        AgentWorkspaceSurface.SKILLS -> AgentSkillsScreen(
            state = state.skills,
            actions = actions,
            modifier = modifier
        )

        AgentWorkspaceSurface.TOOL_PACKAGES -> AgentToolPackagesScreen(
            state = state.settings.toolPackages,
            actions = actions,
            modifier = modifier
        )

        AgentWorkspaceSurface.MEMORY -> AgentMemoryScreen(
            state = state.settings.memory,
            actions = actions,
            modifier = modifier
        )

        AgentWorkspaceSurface.WORKFLOWS -> AgentWorkflowsScreen(
            state = state.settings.workflows,
            launch = state.settings.workflowLaunch,
            schedule = state.settings.workflowSchedule,
            actions = actions,
            modifier = modifier
        )

        // Unreachable: HOME/DETAIL were mapped to MCP above. Kept so the `when` stays exhaustive
        // when a new surface is added.
        AgentWorkspaceSurface.HOME, AgentWorkspaceSurface.DETAIL -> Unit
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
