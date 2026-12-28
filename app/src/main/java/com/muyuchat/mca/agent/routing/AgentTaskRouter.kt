package com.muyuchat.mca.agent.routing

import com.muyuchat.mca.agent.projection.AgentClockQuery
import java.util.Locale

/**
 * Pure deterministic routing tiers for Agent 2.0 (S05 / R05).
 *
 * Routing only chooses an execution strategy and never executes tools, reads files, or bypasses
 * authorization/model binding contracts. The exact same rules are mirrored in Rust `router::suggest`
 * (`native/agent-kernel/crates/kernel/src/router/mod.rs`).
 */
enum class RouteTier {
    L0_DETERMINISTIC,
    L1_SINGLE_TOOL,
    L2_BOUNDED_GUI,
    L3_GENERAL_PLAN
}

data class AgentRouteInput(
    val goal: String,
    val hasAttachments: Boolean = false,
    val isActiveInterjection: Boolean = false,
    val hasPendingQuestion: Boolean = false,
    val selectedTemplateId: String? = null,
    val explicitSurface: String? = null,
    val availableToolKeys: Set<String> = emptySet(),
    val modelSupportsVision: Boolean = false,
    val offlineForced: Boolean = false,
    val isCloud: Boolean = false
)

data class RouteDecision(
    val tier: RouteTier,
    val reason: String,
    val expectedOutcome: String,
    val fallbackAllowed: Boolean,
    val exclusions: List<String>,
    val suggestedToolKeys: List<String>,
    val needsDisambiguation: Boolean,
    val clockMatched: Boolean = false
)

internal object AgentTaskRouter {

    private const val TOOL_DEVICE_INFO = "device.info"
    private const val TOOL_DEVICE_STATUS = "device.status"
    private const val TOOL_DEVICE_SCREEN = "device.screen"
    private const val TOOL_VIRTUAL_SCREEN = "device.virtual_screen"
    private const val TOOL_WORKSPACE_READ = "workspace.read_text"
    private const val TOOL_WORKSPACE_LIST = "workspace.list"
    private const val TOOL_WORKSPACE_SEARCH = "workspace.search_text"
    private const val TOOL_HTTP_GET = "http.get"
    private const val TOOL_WEB_FETCH = "web.fetch"

    private const val SURFACE_VIRTUAL = "virtual_screen"
    private const val SURFACE_MAIN = "main_screen"
    private const val MAX_APP_TARGET_CHARS = 32

    private val CONTINUATION_OR_NEGATION_ZH = setOf(
        "继续", "接着", "继续吧", "继续做", "接着做", "下一步", "重试", "再来一次",
        "算了", "停止", "停一下", "暂停", "取消", "不用了",
        "别发", "不要发", "别发了", "不要发了", "不要发送", "别发送",
        "不要删除", "别删", "不要确认", "不要提交", "取消发送", "别点了", "不要点",
        "继续执行", "继续刚才的", "按刚才的继续", "按刚才的来"
    )

    private val CONTINUATION_OR_NEGATION_EN = setOf(
        "continue", "resume", "go on", "keep going", "next", "retry",
        "stop", "pause", "cancel", "abort", "never mind", "nevermind",
        "don't send", "dont send", "do not send", "don't", "dont",
        "no", "yes", "ok", "okay"
    )

    private val ZH_DEVICE_STATUS_QUERIES = setOf(
        "查电量", "看电量", "查询电量", "查看电量", "当前电量", "剩余电量",
        "还有多少电", "电量是多少", "电量", "在充电吗", "是否在充电", "充电状态",
        "电池电量", "电池状态", "存储空间", "剩余存储", "剩余空间", "网络状态"
    )

    private val EN_DEVICE_STATUS_QUERIES = setOf(
        "battery", "battery level", "battery status", "check battery",
        "how much battery", "what is the battery level", "is it charging",
        "device status", "storage space", "free storage", "network status"
    )

    private val ZH_DEVICE_INFO_QUERIES = setOf(
        "设备信息", "手机信息", "查看设备信息", "查询设备信息",
        "手机型号", "什么型号", "设备型号", "系统版本",
        "android版本", "安卓版本", "查看系统版本"
    )

    private val EN_DEVICE_INFO_QUERIES = setOf(
        "device info", "device information", "phone model", "device model",
        "android version", "system version", "supported abis"
    )

    private val ZH_LAUNCH_PREFIXES = listOf("打开", "启动")
    private val EN_LAUNCH_PREFIXES = listOf("open ", "launch ")

    private val ZH_FILE_READ_PREFIXES = listOf("读取文件", "查看文件", "读文件", "读取")
    private val EN_FILE_READ_PREFIXES = listOf("read file ", "read ")

    private val COMPOUND_ZH_MARKERS = listOf(
        "然后", "并且", "顺便", "同时", "再把", "并把", "以及", "还要", "另外",
        "再帮", "帮我再", "提醒", "闹钟", "发送", "发给", "发消息", "删除", "转账", "支付"
    )

    private val COMPOUND_EN_MARKERS = listOf(
        " and then ", " then ", " also ", " remind ", " alarm ", " send ", " delete ",
        " pay ", " transfer ", " and "
    )

    private val HISTORY_OR_FILE_REF_ZH = listOf(
        "刚才", "刚刚", "之前", "上次", "上一步", "文件里", "文档里", "截图里", "图片上", "图片里",
        "聊天里", "微信里", "消息里", "那个", "这个", "它"
    )

    private val HISTORY_OR_FILE_REF_EN = listOf(
        "previous", "earlier", "before", "in the file", "from the file",
        "according to", "screenshot", "that one", "this one"
    )

    private val FOREIGN_TZ_MARKERS = listOf(
        "东京", "纽约", "伦敦", "巴黎", "首尔", "新加坡", "悉尼", "洛杉矶", "旧金山", "柏林",
        "tokyo", "new york", "london", "paris", "seoul", "singapore", "sydney",
        "los angeles", "san francisco", "berlin", "utc", "gmt", "est", "pst", "jst"
    )

    private val SENSITIVE_AUTH_MARKERS = listOf(
        "登录", "账号", "密码", "验证码", "支付", "付款", "转账", "授权", "删除", "清空", "发送", "发消息",
        "login", "log in", "sign in", "account", "password", "otp", "payment", "pay", "transfer", "authorize", "delete", "send"
    )

    private val COMPLEX_PLAN_MARKERS = listOf(
        "整理", "对比", "比较", "汇总", "总结", "分析", "批量", "逐个", "分别", "报告", "方案", "计划", "跨应用", "全部", "所有",
        "organize", "compare", "summarize", "summary", "analyze", "batch", "report", "plan", "all "
    )

    private val GUI_ACTION_MARKERS = listOf(
        "点击", "点开", "勾选", "取消勾选", "开启", "关闭", "切换", "滑动", "滚动", "截图",
        "看屏幕", "查看屏幕", "进入", "返回", "回到桌面", "输入", "检查设置", "设置页", "排行",
        "tap", "click", "toggle", "scroll", "swipe", "screenshot", "go back", "go home", "screen"
    )

    private val AMBIGUOUS_VAGUE_ZH = setOf(
        "帮我弄一下", "处理一下", "弄一下", "看看这个", "这个怎么搞", "帮帮我", "怎么办", "搞定它"
    )

    private val AMBIGUOUS_VAGUE_EN = setOf(
        "help me", "do it", "fix this", "handle this", "check this"
    )

    private val LAUNCH_BAD_TARGET_SUBSTRINGS = listOf(
        "并", "然后", "并且", "顺便", "同时", "或者", "或",
        "发消息", "发给", "发送", "搜索", "查询", "删除", "关闭", "开启", "切换", "查看", "里的"
    )

    private val LAUNCH_BAD_TARGET_EXACT_ZH = setOf(
        "应用", "软件", "文件", "它", "那个", "这个", "刚才", "刚才的"
    )

    private val LAUNCH_BAD_TARGET_EN = setOf(
        "app", "it", "this", "that", "file", "page", "screen"
    )

    fun route(input: AgentRouteInput): RouteDecision {
        val rawGoal = input.goal.trim()
        val lower = normalizeText(rawGoal)
        val compact = rawGoal.filterNot(Char::isWhitespace).lowercase(Locale.ROOT)
        val strippedCompact = stripTrailingPunct(compact)
        val strippedLower = stripTrailingPunct(lower)

        // 0. Active interjection / pending question must never trigger a new shortcut task.
        if (input.isActiveInterjection) {
            return blockedDecision("active_interjection_must_not_start_new_shortcut", "interjection_handled_in_existing_run", "active_interjection", false)
        }
        if (input.hasPendingQuestion) {
            return blockedDecision("pending_question_must_receive_reply", "pending_question_answered", "pending_question", false)
        }
        if (rawGoal.isEmpty()) {
            return blockedDecision("empty_goal_needs_input", "clarified_user_goal", "empty_goal", true)
        }
        if (isContinuationOrNegation(strippedCompact, strippedLower)) {
            return blockedDecision("continuation_or_negation_never_starts_shortcut", "clarified_target_or_active_run_control", "continuation_or_negation", true)
        }

        val exclusions = ArrayList<String>()
        val hasTemplate = !input.selectedTemplateId.isNullOrBlank()
        val surface = input.explicitSurface?.trim()?.takeIf { it.isNotEmpty() }
        if (input.hasAttachments) exclusions += "has_attachments"
        if (hasTemplate) exclusions += "template_selected"
        if (surface != null) exclusions += "explicit_surface"
        if (input.offlineForced && input.isCloud) exclusions += "offline_forced"

        // Collect diagnostic reasons when a clock-like phrase cannot take L0.
        if (hasAny(lower, FOREIGN_TZ_MARKERS)) exclusions += "foreign_timezone"
        if (hasAny(lower, HISTORY_OR_FILE_REF_ZH) || hasAny(lower, HISTORY_OR_FILE_REF_EN)) {
            exclusions += "history_or_file_reference"
        }
        if (hasAny(lower, COMPOUND_ZH_MARKERS) || hasAny(" $lower ", COMPOUND_EN_MARKERS)) {
            exclusions += "compound_or_action"
        }

        // 1. L0 deterministic local clock/date query (never reads history or files).
        val clockMatched = AgentClockQuery.matches(rawGoal)
        if (clockMatched && !input.hasAttachments && !hasTemplate && surface == null) {
            return RouteDecision(
                tier = RouteTier.L0_DETERMINISTIC,
                reason = "unambiguous_local_clock_query",
                expectedOutcome = "local_clock_or_date_answer",
                fallbackAllowed = true,
                exclusions = emptyList(),
                suggestedToolKeys = emptyList(),
                needsDisambiguation = false,
                clockMatched = true
            )
        }

        // 2. L1 single tool (only simple unambiguous single-action intents, no attachments/templates).
        val hasCompoundOrSep = hasClauseSeparatorInside(rawGoal) ||
            hasAny(lower, COMPOUND_ZH_MARKERS) ||
            hasAny(" $lower ", COMPOUND_EN_MARKERS)
        val hasHistoryOrFileRef = hasAny(lower, HISTORY_OR_FILE_REF_ZH) ||
            hasAny(lower, HISTORY_OR_FILE_REF_EN)

        if (!input.hasAttachments && !hasTemplate && !hasCompoundOrSep) {
            if (!hasHistoryOrFileRef) {
                routeL1DeviceStatus(strippedCompact, strippedLower, input.availableToolKeys, exclusions)?.let {
                    return it
                }
                routeL1DeviceInfo(strippedCompact, strippedLower, input.availableToolKeys, exclusions)?.let {
                    return it
                }
                routeL1AppLaunch(rawGoal, strippedLower, surface, input.availableToolKeys, exclusions)?.let {
                    return it
                }
            }
            routeL1AuthorizedFileRead(rawGoal, lower, input.availableToolKeys, exclusions)?.let {
                return it
            }
        }

        // 3. L2 bounded GUI (clear observable screen task without sensitive auth or complex planning).
        val hasSensitive = hasAny(lower, SENSITIVE_AUTH_MARKERS)
        val hasComplex = hasAny(lower, COMPLEX_PLAN_MARKERS)
        val hasGuiIntent = hasAny(lower, GUI_ACTION_MARKERS)
        if (hasSensitive) exclusions += "sensitive_or_auth_action"
        if (hasComplex) exclusions += "complex_plan"
        if (input.offlineForced) exclusions += "offline_no_cloud_vision"
        if (!input.modelSupportsVision) exclusions += "no_vision_a11y_only"

        if (!input.hasAttachments && !hasTemplate && !hasCompoundOrSep && !hasSensitive && !hasComplex && hasGuiIntent) {
            val screenTools = selectScreenTools(surface, input.availableToolKeys)
            if (screenTools.isNotEmpty()) {
                return RouteDecision(
                    tier = RouteTier.L2_BOUNDED_GUI,
                    reason = "bounded_gui_observable_goal",
                    expectedOutcome = "observable_page_condition_satisfied",
                    fallbackAllowed = false,
                    exclusions = exclusions.distinct(),
                    suggestedToolKeys = screenTools,
                    needsDisambiguation = false,
                    clockMatched = clockMatched
                )
            }
            exclusions += "no_screen_tool_available"
        }

        // 4. L3 general plan.
        val needsDisambiguation = hasSensitive ||
            strippedCompact in AMBIGUOUS_VAGUE_ZH ||
            strippedLower in AMBIGUOUS_VAGUE_EN
        if (strippedCompact in AMBIGUOUS_VAGUE_ZH || strippedLower in AMBIGUOUS_VAGUE_EN) {
            exclusions += "ambiguous_goal"
        }

        val suggestedTools = suggestRankedTools(lower, surface, input)
        return RouteDecision(
            tier = RouteTier.L3_GENERAL_PLAN,
            reason = when {
                hasSensitive -> "sensitive_or_auth_requires_general_plan_and_user_confirmation"
                input.hasAttachments -> "attachments_require_general_plan"
                hasTemplate -> "template_task_requires_general_plan"
                hasCompoundOrSep -> "compound_goal_requires_general_plan"
                hasComplex -> "complex_goal_requires_general_plan"
                needsDisambiguation -> "ambiguous_goal_needs_disambiguation"
                else -> "general_plan_default"
            },
            expectedOutcome = if (needsDisambiguation) {
                "user_clarification_or_verified_plan"
            } else {
                "itemized_verified_completion"
            },
            fallbackAllowed = false,
            exclusions = exclusions.distinct(),
            suggestedToolKeys = suggestedTools,
            needsDisambiguation = needsDisambiguation,
            clockMatched = clockMatched
        )
    }

    private fun blockedDecision(
        reason: String,
        expectedOutcome: String,
        exclusion: String,
        needsDisambiguation: Boolean
    ): RouteDecision = RouteDecision(
        tier = RouteTier.L3_GENERAL_PLAN,
        reason = reason,
        expectedOutcome = expectedOutcome,
        fallbackAllowed = false,
        exclusions = listOf(exclusion),
        suggestedToolKeys = emptyList(),
        needsDisambiguation = needsDisambiguation
    )

    private fun routeL1DeviceStatus(
        compact: String,
        lower: String,
        availableTools: Set<String>,
        exclusions: MutableList<String>
    ): RouteDecision? {
        if (compact !in ZH_DEVICE_STATUS_QUERIES && lower !in EN_DEVICE_STATUS_QUERIES) return null
        if (TOOL_DEVICE_STATUS !in availableTools) {
            exclusions += "tool_unavailable:$TOOL_DEVICE_STATUS"
            return null
        }
        return RouteDecision(
            tier = RouteTier.L1_SINGLE_TOOL,
            reason = "single_tool_device_status",
            expectedOutcome = "device_status_snapshot",
            fallbackAllowed = true,
            exclusions = exclusions.distinct(),
            suggestedToolKeys = listOf(TOOL_DEVICE_STATUS),
            needsDisambiguation = false
        )
    }

    private fun routeL1DeviceInfo(
        compact: String,
        lower: String,
        availableTools: Set<String>,
        exclusions: MutableList<String>
    ): RouteDecision? {
        if (compact !in ZH_DEVICE_INFO_QUERIES && lower !in EN_DEVICE_INFO_QUERIES) return null
        if (TOOL_DEVICE_INFO !in availableTools) {
            exclusions += "tool_unavailable:$TOOL_DEVICE_INFO"
            return null
        }
        return RouteDecision(
            tier = RouteTier.L1_SINGLE_TOOL,
            reason = "single_tool_device_info",
            expectedOutcome = "device_info_snapshot",
            fallbackAllowed = true,
            exclusions = exclusions.distinct(),
            suggestedToolKeys = listOf(TOOL_DEVICE_INFO),
            needsDisambiguation = false
        )
    }

    private fun routeL1AppLaunch(
        rawGoal: String,
        lower: String,
        surface: String?,
        availableTools: Set<String>,
        exclusions: MutableList<String>
    ): RouteDecision? {
        val candidateRaw = extractAppTarget(rawGoal, lower) ?: return null
        val target = stripTrailingPunct(candidateRaw.trim())
        if (target.isEmpty() || target.codePointCount(0, target.length) > MAX_APP_TARGET_CHARS) return null
        if (target.contains('/') || target.contains('\\') || target.contains("或") || target.lowercase(Locale.ROOT).contains(" or ")) {
            exclusions += "ambiguous_app_target"
            return null
        }
        val targetLower = target.lowercase(Locale.ROOT)
        if (targetLower in LAUNCH_BAD_TARGET_EN ||
            target in LAUNCH_BAD_TARGET_EXACT_ZH ||
            hasAny(target, LAUNCH_BAD_TARGET_SUBSTRINGS)
        ) {
            return null
        }
        // Reject multi-word targets with more than 2 tokens or non-ASCII spaces (likely extra verbs).
        if (target.any(Char::isWhitespace)) {
            val tokens = target.split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (tokens.size > 2 || target.any { it.code > 0x7F }) return null
        }
        if (target.contains('.') && !isPackageLike(target)) return null

        val tools = selectScreenTools(surface, availableTools)
        if (tools.isEmpty()) {
            exclusions += "tool_unavailable:$TOOL_DEVICE_SCREEN"
            return null
        }
        val primaryTool = if (surface == SURFACE_VIRTUAL && TOOL_VIRTUAL_SCREEN in availableTools) {
            listOf(TOOL_VIRTUAL_SCREEN)
        } else if (TOOL_DEVICE_SCREEN in availableTools) {
            listOf(TOOL_DEVICE_SCREEN)
        } else {
            listOf(TOOL_VIRTUAL_SCREEN)
        }
        return RouteDecision(
            tier = RouteTier.L1_SINGLE_TOOL,
            reason = "single_tool_app_launch",
            expectedOutcome = "target_app_foreground_or_disambiguate_if_multiple",
            fallbackAllowed = false,
            exclusions = exclusions.distinct(),
            suggestedToolKeys = primaryTool,
            needsDisambiguation = false
        )
    }

    private fun extractAppTarget(rawGoal: String, lower: String): String? {
        val zhClean = rawGoal.trim().removePrefix("请").removePrefix("帮我").trim()
        for (prefix in ZH_LAUNCH_PREFIXES) {
            if (zhClean.startsWith(prefix)) {
                return zhClean.removePrefix(prefix).trim()
            }
        }
        val enClean = lower.removePrefix("please ").trim()
        for (prefix in EN_LAUNCH_PREFIXES) {
            if (enClean.startsWith(prefix)) {
                return enClean.removePrefix(prefix).trim()
            }
        }
        return null
    }

    private fun routeL1AuthorizedFileRead(
        rawGoal: String,
        lower: String,
        availableTools: Set<String>,
        exclusions: MutableList<String>
    ): RouteDecision? {
        val rawPath = extractFilePath(rawGoal, lower) ?: return null
        val path = stripTrailingPunct(rawPath.trim()).trim('"', '\'', '`')
        if (path.isEmpty()) return null
        if (!isSafeRelativePath(path)) {
            exclusions += "unauthorized_path"
            return null
        }
        if (TOOL_WORKSPACE_READ !in availableTools) {
            exclusions += "tool_unavailable:$TOOL_WORKSPACE_READ"
            return null
        }
        return RouteDecision(
            tier = RouteTier.L1_SINGLE_TOOL,
            reason = "single_tool_authorized_file_read",
            expectedOutcome = "authorized_file_content",
            fallbackAllowed = true,
            exclusions = exclusions.distinct(),
            suggestedToolKeys = listOf(TOOL_WORKSPACE_READ),
            needsDisambiguation = false
        )
    }

    private fun extractFilePath(rawGoal: String, lower: String): String? {
        val zhClean = rawGoal.trim().removePrefix("请").removePrefix("帮我").trim()
        for (prefix in ZH_FILE_READ_PREFIXES) {
            if (zhClean.startsWith(prefix)) {
                val rest = zhClean.removePrefix(prefix).trim()
                if (looksLikePathToken(rest)) return rest
            }
        }
        val enClean = lower.removePrefix("please ").trim()
        for (prefix in EN_FILE_READ_PREFIXES) {
            if (enClean.startsWith(prefix)) {
                val rest = enClean.removePrefix(prefix).trim()
                if (looksLikePathToken(rest)) return rest
            }
        }
        return null
    }

    private fun looksLikePathToken(candidate: String): Boolean {
        val clean = stripTrailingPunct(candidate.trim()).trim('"', '\'', '`')
        if (clean.isEmpty() || clean.any(Char::isWhitespace)) return false
        return clean.contains('/') || clean.contains('\\') || clean.contains('.')
    }

    private fun isSafeRelativePath(path: String): Boolean {
        if (path.startsWith('/') || path.startsWith('\\') || path.startsWith('~')) return false
        if (path.contains(':') || path.contains('\\')) return false
        val segments = path.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) return false
        return path.all { ch ->
            (ch in 'a'..'z') || (ch in 'A'..'Z') || (ch in '0'..'9') ||
                ch == '.' || ch == '_' || ch == '-' || ch == '/'
        }
    }

    private fun isPackageLike(target: String): Boolean {
        val segments = target.split('.')
        return segments.size >= 2 && segments.all { seg ->
            seg.isNotEmpty() && seg.all { (it in 'a'..'z') || (it in 'A'..'Z') || (it in '0'..'9') || it == '_' }
        }
    }

    private fun isContinuationOrNegation(strippedCompact: String, strippedLower: String): Boolean {
        if (strippedCompact in CONTINUATION_OR_NEGATION_ZH) return true
        if (strippedLower in CONTINUATION_OR_NEGATION_EN) return true
        if (strippedCompact.length <= 16 &&
            (strippedCompact.startsWith("不要") || strippedCompact.startsWith("别") ||
                strippedCompact.startsWith("按刚才") || strippedCompact.startsWith("继续刚才") ||
                strippedCompact.startsWith("接着刚才"))
        ) {
            return true
        }
        if (strippedLower.length <= 24 &&
            (strippedLower.startsWith("don't send ") || strippedLower.startsWith("dont send ") ||
                strippedLower.startsWith("do not send "))
        ) {
            return true
        }
        return false
    }

    private fun selectScreenTools(surface: String?, availableTools: Set<String>): List<String> = when (surface) {
        SURFACE_VIRTUAL -> listOfNotNull(TOOL_VIRTUAL_SCREEN.takeIf { it in availableTools })
        SURFACE_MAIN -> listOfNotNull(TOOL_DEVICE_SCREEN.takeIf { it in availableTools })
        else -> buildList {
            if (TOOL_VIRTUAL_SCREEN in availableTools) add(TOOL_VIRTUAL_SCREEN)
            if (TOOL_DEVICE_SCREEN in availableTools) add(TOOL_DEVICE_SCREEN)
        }
    }

    private fun suggestRankedTools(
        lower: String,
        surface: String?,
        input: AgentRouteInput
    ): List<String> {
        val out = LinkedHashSet<String>()
        val avail = input.availableToolKeys
        if (hasAny(lower, GUI_ACTION_MARKERS) || lower.contains("打开") || lower.contains("open ")) {
            out.addAll(selectScreenTools(surface, avail))
        }
        if (lower.contains("文件") || lower.contains("目录") || lower.contains("file") || input.hasAttachments) {
            if (TOOL_WORKSPACE_LIST in avail) out += TOOL_WORKSPACE_LIST
            if (TOOL_WORKSPACE_READ in avail) out += TOOL_WORKSPACE_READ
            if (TOOL_WORKSPACE_SEARCH in avail) out += TOOL_WORKSPACE_SEARCH
        }
        if (lower.contains("电量") || lower.contains("battery") || lower.contains("状态")) {
            if (TOOL_DEVICE_STATUS in avail) out += TOOL_DEVICE_STATUS
        }
        if (lower.contains("型号") || lower.contains("版本") || lower.contains("device info")) {
            if (TOOL_DEVICE_INFO in avail) out += TOOL_DEVICE_INFO
        }
        if (!input.offlineForced && (lower.contains("http://") || lower.contains("https://") || lower.contains("网页"))) {
            if (TOOL_WEB_FETCH in avail) out += TOOL_WEB_FETCH
            if (TOOL_HTTP_GET in avail) out += TOOL_HTTP_GET
        }
        return out.toList()
    }

    private fun hasClauseSeparatorInside(raw: String): Boolean {
        val body = stripTrailingPunct(raw.trim())
        return body.any {
            it == ',' || it == '\uFF0C' || it == ';' || it == '\uFF1B' ||
                it == '?' || it == '\uFF1F' || it == '!' || it == '\uFF01' ||
                it == '\u3002' || it == '\n'
        }
    }

    private fun hasAny(text: String, markers: List<String>): Boolean =
        markers.any { text.contains(it) }

    private fun normalizeText(raw: String): String {
        val builder = StringBuilder(raw.length)
        var pendingSpace = false
        for (ch in raw.trim().lowercase(Locale.ROOT)) {
            val mapped = when (ch) {
                '\u2019', '\u2018' -> '\''
                else -> ch
            }
            if (mapped.isWhitespace()) {
                pendingSpace = builder.isNotEmpty()
            } else {
                if (pendingSpace) builder.append(' ')
                pendingSpace = false
                builder.append(mapped)
            }
        }
        return builder.toString()
    }

    private fun stripTrailingPunct(text: String): String =
        text.trimEnd {
            it == '?' || it == '\uFF1F' || it == '.' || it == '\u3002' ||
                it == '!' || it == '\uFF01' || it == ',' || it == '\uFF0C' ||
                it == ';' || it == '\uFF1B' || it.isWhitespace()
        }
}
