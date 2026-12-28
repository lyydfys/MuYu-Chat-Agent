package com.muyuchat.mca.agent.gui

import com.muyuchat.mca.agent.gui.AgentL2GuiIntentParser.BATTERY_ENTRY_HINTS
import com.muyuchat.mca.agent.gui.AgentL2GuiIntentParser.SEARCH_CONTROL_HINTS
import com.muyuchat.mca.agent.gui.AgentL2GuiIntentParser.SETTINGS_PACKAGE
import com.muyuchat.mca.agent.gui.AgentL2GuiIntentParser.STORAGE_ENTRY_HINTS
import com.muyuchat.mca.agent.gui.AgentL2GuiIntentParser.TOOL_DEVICE_STATUS
import com.muyuchat.mca.agent.gui.AgentL2GuiIntentParser.TOOL_WORKSPACE_LIST
import com.muyuchat.mca.agent.gui.AgentL2GuiIntentParser.TOOL_WORKSPACE_READ
import com.muyuchat.mca.agent.gui.AgentL2GuiIntentParser.USAGE_RANKING_HINTS
import com.muyuchat.mca.agent.gui.AgentL2GuiIntentParser.extractFindPageIntent
import com.muyuchat.mca.agent.gui.AgentL2GuiIntentParser.extractInAppSearchQuery
import com.muyuchat.mca.agent.gui.AgentL2GuiIntentParser.extractOpenAppTarget
import com.muyuchat.mca.agent.gui.AgentL2GuiIntentParser.extractScrollLocateTarget
import com.muyuchat.mca.agent.gui.AgentL2GuiIntentParser.hasDisqualifyingMarker
import com.muyuchat.mca.agent.gui.AgentL2GuiIntentParser.isBatteryLevelQueryIntent
import com.muyuchat.mca.agent.gui.AgentL2GuiIntentParser.isBatteryUsageRankingIntent
import com.muyuchat.mca.agent.gui.AgentL2GuiIntentParser.isOpenBatterySettingsIntent
import com.muyuchat.mca.agent.gui.AgentL2GuiIntentParser.isOpenSettingsIntent
import com.muyuchat.mca.agent.gui.AgentL2GuiIntentParser.isPackageLike
import com.muyuchat.mca.agent.gui.AgentL2GuiIntentParser.isStorageInspectIntent
import com.muyuchat.mca.agent.gui.AgentL2GuiIntentParser.isWorkspaceSummaryIntent
import com.muyuchat.mca.agent.gui.AgentL2GuiIntentParser.selectScreenTool
import com.muyuchat.mca.agent.tools.ScreenActionCondition
import java.util.Locale

/**
 * 10 general, reusable semantic L2 GUI skill planners.
 *
 * Strictly zero hardcoded coordinates, zero hardcoded answers, and zero device-model whitelists.
 * Returns `null` whenever a goal is compound/sensitive/ambiguous, carries attachments, binds a
 * template, or lacks required tool availability so L3 handles it safely.
 */
object AgentL2GuiSkills {

    /** Matches a task goal to one of the 10 reusable L2 skill plans, or returns `null`. */
    fun matchSkill(
        goal: String,
        availableToolKeys: Set<String>,
        explicitSurface: String? = null,
        hasAttachments: Boolean = false,
        selectedTemplateId: String? = null
    ): GuiTaskPlan? {
        if (hasAttachments || !selectedTemplateId.isNullOrBlank()) return null
        val raw = goal.trim()
        if (raw.isEmpty()) return null
        val lower = raw.lowercase(Locale.ROOT)
        if (hasDisqualifyingMarker(lower)) return null

        val screenTool = selectScreenTool(explicitSurface, availableToolKeys)

        if (isWorkspaceSummaryIntent(lower) && TOOL_WORKSPACE_LIST in availableToolKeys) {
            return planWorkspaceFileSummary(raw, availableToolKeys)
        }
        if ((isBatteryUsageRankingIntent(lower) || isExtraBatteryRankingPhrasing(lower)) && screenTool != null) {
            return planBatteryUsageRanking(raw, explicitSurface)
        }
        if (isOpenBatterySettingsIntent(lower) && screenTool != null) {
            return planOpenBatterySettings(raw, explicitSurface)
        }
        if (isStorageInspectIntent(lower)) {
            val wantsSettingsUi = lower.contains("设置") || lower.contains("settings")
            if (!wantsSettingsUi && TOOL_DEVICE_STATUS in availableToolKeys) {
                return planQuickStatusQuery(raw, "inspect_storage", GuiExtractionKind.STORAGE_SPACE, "storage_space_readout")
            }
            if (screenTool != null) return planInspectStorageInSettings(raw, explicitSurface)
        }
        if (isBatteryLevelQueryIntent(lower) && TOOL_DEVICE_STATUS in availableToolKeys) {
            return planQuickStatusQuery(raw, "query_battery_status", GuiExtractionKind.BATTERY_LEVEL, "battery_level_and_charging")
        }
        extractFindPageIntent(raw)?.let { (appTarget, pageTarget) ->
            if (screenTool != null) return planFindPageInApp(raw, appTarget, pageTarget, explicitSurface)
        }
        extractInAppSearchQuery(raw)?.let { query ->
            if (screenTool != null) return planInAppSearch(raw, query, explicitSurface)
        }
        extractScrollLocateTarget(raw)?.let { target ->
            if (screenTool != null) return planScrollToLocate(raw, target, explicitSurface)
        }
        if (isOpenSettingsIntent(lower) && screenTool != null) {
            return planOpenSettings(raw, explicitSurface)
        }
        extractOpenAppTarget(raw)?.let { target ->
            if (screenTool != null && !(explicitSurface == "virtual_screen" && !isPackageLike(target))) {
                return planOpenApp(raw, target, explicitSurface)
            }
        }
        return null
    }

    /** Skill 1: Open named or package app. */
    fun planOpenApp(goal: String, targetApp: String, surfaceHint: String? = null): GuiTaskPlan {
        val cond = if (isPackageLike(targetApp)) ScreenActionCondition.AppForeground(targetApp)
        else ScreenActionCondition.PageChanged()
        return GuiTaskPlan(
            skillId = "open_app",
            goal = goal,
            targetPackage = targetApp.takeIf(::isPackageLike),
            surfaceHint = surfaceHint,
            maxSteps = 4,
            maxLlmCalls = 0,
            subGoals = listOf(
                GuiSubGoal(
                    id = "launch_target_app",
                    title = "启动目标应用",
                    actionKind = GuiActionKind.LaunchApp(targetApp),
                    targetApp = targetApp,
                    targetHints = listOf(targetApp),
                    postcondition = GuiPostcondition.ScreenCondition(cond),
                    expectedEvidence = "target_app_foreground",
                    recoveryStrategy = GuiRecoveryStrategy.ESCALATE_L3
                )
            )
        )
    }

    /** Skill 2: Open system settings. */
    fun planOpenSettings(goal: String, surfaceHint: String? = null): GuiTaskPlan =
        planOpenApp(goal, SETTINGS_PACKAGE, surfaceHint).copy(skillId = "open_settings")

    /** Skill 3 / 6 (fast path): Query battery level or storage via `device.status`. */
    fun planQuickStatusQuery(goal: String, skillId: String, kind: GuiExtractionKind, evidence: String): GuiTaskPlan =
        GuiTaskPlan(
            skillId = skillId,
            goal = goal,
            maxSteps = 2,
            maxLlmCalls = 0,
            subGoals = listOf(
                GuiSubGoal(
                    id = "read_device_status",
                    title = if (kind == GuiExtractionKind.STORAGE_SPACE) "读取存储空间" else "读取电量与充电状态",
                    actionKind = GuiActionKind.DeviceStatusQuery,
                    postcondition = GuiPostcondition.ToolSucceeded,
                    expectedEvidence = evidence,
                    retryBudget = 1
                ),
                GuiSubGoal(
                    id = "extract_status",
                    title = "提取结果",
                    actionKind = GuiActionKind.ExtractData(kind, maxScrolls = 0),
                    postcondition = GuiPostcondition.EvidenceExtracted,
                    expectedEvidence = evidence,
                    retryBudget = 0
                )
            )
        )

    /** Skill 4: Open system battery settings page. */
    fun planOpenBatterySettings(goal: String, surfaceHint: String? = null): GuiTaskPlan =
        GuiTaskPlan(
            skillId = "open_battery_settings",
            goal = goal,
            targetPackage = SETTINGS_PACKAGE,
            surfaceHint = surfaceHint,
            maxSteps = 10,
            maxLlmCalls = 1,
            subGoals = listOf(launchSettingsSubGoal(), observeSettingsSubGoal(), tapBatteryEntrySubGoal())
        )

    /** Skill 5: Inspect app battery usage ranking (target 0–2 LLM calls). */
    fun planBatteryUsageRanking(goal: String, surfaceHint: String? = null): GuiTaskPlan =
        GuiTaskPlan(
            skillId = "battery_usage_ranking",
            goal = goal,
            targetPackage = SETTINGS_PACKAGE,
            surfaceHint = surfaceHint,
            maxSteps = 16,
            maxLlmCalls = 2,
            subGoals = listOf(
                launchSettingsSubGoal(),
                observeSettingsSubGoal(),
                tapBatteryEntrySubGoal(),
                GuiSubGoal(
                    id = "open_usage_ranking",
                    title = "进入耗电排行",
                    actionKind = GuiActionKind.TapTarget(USAGE_RANKING_HINTS, descHints = USAGE_RANKING_HINTS),
                    targetApp = SETTINGS_PACKAGE,
                    targetHints = USAGE_RANKING_HINTS,
                    precondition = "battery_page_visible",
                    postcondition = GuiPostcondition.UsageRankingVisible(),
                    expectedEvidence = "usage_ranking_page_visible",
                    retryBudget = 3,
                    recoveryStrategy = GuiRecoveryStrategy.SCROLL_AND_RETRY
                ),
                GuiSubGoal(
                    id = "extract_battery_ranking",
                    title = "提取应用耗电排行",
                    actionKind = GuiActionKind.ExtractData(GuiExtractionKind.BATTERY_USAGE_RANKING, USAGE_RANKING_HINTS, maxScrolls = 4),
                    targetApp = SETTINGS_PACKAGE,
                    postcondition = GuiPostcondition.EvidenceExtracted,
                    expectedEvidence = "app_names_and_percentages_or_os_restriction",
                    retryBudget = 1,
                    recoveryStrategy = GuiRecoveryStrategy.ESCALATE_L3
                )
            )
        )

    /** Skill 6 (Settings UI path): Inspect storage space inside system settings. */
    fun planInspectStorageInSettings(goal: String, surfaceHint: String? = null): GuiTaskPlan =
        GuiTaskPlan(
            skillId = "inspect_storage",
            goal = goal,
            targetPackage = SETTINGS_PACKAGE,
            surfaceHint = surfaceHint,
            maxSteps = 12,
            maxLlmCalls = 1,
            subGoals = listOf(
                launchSettingsSubGoal(),
                observeSettingsSubGoal(),
                GuiSubGoal(
                    id = "open_storage_page",
                    title = "打开存储页面",
                    actionKind = GuiActionKind.TapTarget(STORAGE_ENTRY_HINTS, descHints = STORAGE_ENTRY_HINTS),
                    targetApp = SETTINGS_PACKAGE,
                    targetHints = STORAGE_ENTRY_HINTS,
                    postcondition = GuiPostcondition.StorageInfoVisible(),
                    expectedEvidence = "storage_info_visible",
                    retryBudget = 3,
                    recoveryStrategy = GuiRecoveryStrategy.SCROLL_AND_RETRY
                ),
                GuiSubGoal(
                    id = "extract_storage",
                    title = "提取存储详情",
                    actionKind = GuiActionKind.ExtractData(GuiExtractionKind.STORAGE_SPACE, STORAGE_ENTRY_HINTS, maxScrolls = 2),
                    targetApp = SETTINGS_PACKAGE,
                    postcondition = GuiPostcondition.EvidenceExtracted,
                    expectedEvidence = "storage_space_readout",
                    retryBudget = 1
                )
            )
        )

    /** Skill 7: Find a specified page or menu inside an app. */
    fun planFindPageInApp(goal: String, targetApp: String, pageLabel: String, surfaceHint: String? = null): GuiTaskPlan {
        val pkg = if (targetApp.equals("设置", ignoreCase = true) || targetApp.equals("系统设置", ignoreCase = true) ||
            targetApp.equals("settings", ignoreCase = true)
        ) SETTINGS_PACKAGE else targetApp
        val cond = if (isPackageLike(pkg)) ScreenActionCondition.AppForeground(pkg) else ScreenActionCondition.PageChanged()
        return GuiTaskPlan(
            skillId = "find_in_app_page",
            goal = goal,
            targetPackage = pkg.takeIf(::isPackageLike),
            surfaceHint = surfaceHint,
            maxSteps = 12,
            maxLlmCalls = 1,
            subGoals = listOf(
                GuiSubGoal("launch_app", "打开应用", GuiActionKind.LaunchApp(pkg), pkg, postcondition = GuiPostcondition.ScreenCondition(cond), expectedEvidence = "target_app_foreground"),
                GuiSubGoal("observe_app", "读取当前界面", GuiActionKind.ObserveScreen, pkg, postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "readable_tree"),
                GuiSubGoal(
                    id = "open_target_menu",
                    title = "定位并进入目标页面",
                    actionKind = GuiActionKind.TapTarget(listOf(pageLabel), descHints = listOf(pageLabel)),
                    targetApp = pkg,
                    targetHints = listOf(pageLabel),
                    postcondition = GuiPostcondition.AnyTextPresent(listOf(pageLabel), requirePageChange = true),
                    expectedEvidence = "target_page_reached",
                    retryBudget = 3,
                    recoveryStrategy = GuiRecoveryStrategy.SCROLL_AND_RETRY
                )
            )
        )
    }

    /** Skill 8: In-app search (never logs sensitive input; refuses blind ambiguity). */
    fun planInAppSearch(goal: String, query: String, surfaceHint: String? = null): GuiTaskPlan =
        GuiTaskPlan(
            skillId = "in_app_search",
            goal = goal,
            surfaceHint = surfaceHint,
            maxSteps = 8,
            maxLlmCalls = 1,
            subGoals = listOf(
                GuiSubGoal("observe_before_search", "读取搜索入口", GuiActionKind.ObserveScreen, postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "search_control_visible"),
                GuiSubGoal(
                    id = "tap_search_control",
                    title = "点击搜索框",
                    actionKind = GuiActionKind.TapTarget(SEARCH_CONTROL_HINTS, descHints = SEARCH_CONTROL_HINTS),
                    targetHints = SEARCH_CONTROL_HINTS,
                    postcondition = GuiPostcondition.InputFieldStateChanged(expectNonEmpty = false),
                    expectedEvidence = "search_input_focused",
                    retryBudget = 1,
                    recoveryStrategy = GuiRecoveryStrategy.ASK_USER
                ),
                GuiSubGoal(
                    id = "input_search_query",
                    title = "输入搜索关键词",
                    actionKind = GuiActionKind.InputText(query, isSensitive = false),
                    postcondition = GuiPostcondition.InputFieldStateChanged(expectNonEmpty = true),
                    expectedEvidence = "search_text_entered",
                    retryBudget = 1,
                    recoveryStrategy = GuiRecoveryStrategy.ESCALATE_L3
                )
            )
        )

    /** Skill 9: Scroll to locate target content on the current screen. */
    fun planScrollToLocate(goal: String, targetLabel: String, surfaceHint: String? = null): GuiTaskPlan =
        GuiTaskPlan(
            skillId = "scroll_to_locate",
            goal = goal,
            surfaceHint = surfaceHint,
            maxSteps = 8,
            maxLlmCalls = 0,
            subGoals = listOf(
                GuiSubGoal("observe_initial", "读取当前内容", GuiActionKind.ObserveScreen, postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "readable_tree"),
                GuiSubGoal(
                    id = "scroll_find_target",
                    title = "滚动查找目标内容",
                    actionKind = GuiActionKind.ExtractData(GuiExtractionKind.TARGET_CONTENT, listOf(targetLabel), maxScrolls = 5),
                    targetHints = listOf(targetLabel),
                    postcondition = GuiPostcondition.ScrollProgressedOrFound(listOf(targetLabel)),
                    expectedEvidence = "matching_visible_lines",
                    retryBudget = 1,
                    recoveryStrategy = GuiRecoveryStrategy.ESCALATE_L3
                )
            )
        )

    /** Skill 10: Workspace file summary via authorized workspace tools. */
    fun planWorkspaceFileSummary(goal: String, availableToolKeys: Set<String>): GuiTaskPlan {
        val goals = mutableListOf(
            GuiSubGoal("list_workspace", "列出工作区文件", GuiActionKind.WorkspaceList(""), postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "authorized_workspace_entries", retryBudget = 1)
        )
        if (TOOL_WORKSPACE_READ in availableToolKeys) {
            goals += GuiSubGoal("summarize_workspace", "读取并汇总最近文件", GuiActionKind.ExtractData(GuiExtractionKind.WORKSPACE_SUMMARY, maxScrolls = 0), postcondition = GuiPostcondition.EvidenceExtracted, expectedEvidence = "workspace_file_summary", retryBudget = 0)
        }
        return GuiTaskPlan("workspace_file_summary", goal, maxSteps = 6, maxLlmCalls = 0, subGoals = goals)
    }

    private fun isExtraBatteryRankingPhrasing(lower: String): Boolean =
        lower.contains("耗电第一") || lower.contains("耗电第1") ||
            lower.contains("耗电排名") || lower.contains("最费电")

    private fun launchSettingsSubGoal() = GuiSubGoal(
        id = "launch_settings",
        title = "打开系统设置",
        actionKind = GuiActionKind.LaunchApp(SETTINGS_PACKAGE),
        targetApp = SETTINGS_PACKAGE,
        postcondition = GuiPostcondition.ScreenCondition(ScreenActionCondition.AppForeground(SETTINGS_PACKAGE)),
        expectedEvidence = "settings_foreground",
        retryBudget = 2
    )

    private fun observeSettingsSubGoal() = GuiSubGoal(
        id = "observe_settings",
        title = "读取设置界面",
        actionKind = GuiActionKind.ObserveScreen,
        targetApp = SETTINGS_PACKAGE,
        postcondition = GuiPostcondition.ToolSucceeded,
        expectedEvidence = "settings_tree_readable",
        retryBudget = 1
    )

    private fun tapBatteryEntrySubGoal() = GuiSubGoal(
        id = "open_battery_page",
        title = "进入电池页面",
        actionKind = GuiActionKind.TapTarget(BATTERY_ENTRY_HINTS, descHints = BATTERY_ENTRY_HINTS),
        targetApp = SETTINGS_PACKAGE,
        targetHints = BATTERY_ENTRY_HINTS,
        precondition = "settings_foreground",
        postcondition = GuiPostcondition.BatteryPageReached(),
        expectedEvidence = "battery_page_visible",
        retryBudget = 3,
        recoveryStrategy = GuiRecoveryStrategy.SCROLL_AND_RETRY
    )
}
