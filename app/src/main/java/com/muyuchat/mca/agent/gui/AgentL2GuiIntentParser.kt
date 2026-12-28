package com.muyuchat.mca.agent.gui

import java.util.Locale

/**
 * Pure intent parsing helpers for [AgentL2GuiSkills].
 *
 * Strictly zero device-model whitelists, zero hardcoded coordinates, and zero sensitive-action
 * bypasses.
 */
internal object AgentL2GuiIntentParser {

    const val SETTINGS_PACKAGE = "com.android.settings"
    const val TOOL_DEVICE_STATUS = "device.status"
    const val TOOL_DEVICE_SCREEN = "device.screen"
    const val TOOL_VIRTUAL_SCREEN = "device.virtual_screen"
    const val TOOL_WORKSPACE_LIST = "workspace.list"
    const val TOOL_WORKSPACE_READ = "workspace.read_text"

    val BATTERY_ENTRY_HINTS = listOf(
        "电池", "电量", "电池与性能", "省电与电池", "Battery", "Power"
    )
    val USAGE_RANKING_HINTS = listOf(
        "耗电排行", "应用耗电", "电池用量", "耗电详情", "耗电统计", "应用耗电详情",
        "Battery usage", "Usage by app", "App usage", "Power usage"
    )
    val STORAGE_ENTRY_HINTS = listOf(
        "存储空间", "存储", "储存空间", "内存与存储", "Storage"
    )
    val SEARCH_CONTROL_HINTS = listOf(
        "搜索", "查找", "Search"
    )

    fun hasDisqualifyingMarker(lower: String): Boolean =
        SENSITIVE_OR_WRITE_MARKERS.any { lower.contains(it) }

    fun selectScreenTool(surface: String?, available: Set<String>): String? = when (surface) {
        "virtual_screen" -> TOOL_VIRTUAL_SCREEN.takeIf { it in available }
        "main_screen" -> TOOL_DEVICE_SCREEN.takeIf { it in available }
        else -> when {
            TOOL_DEVICE_SCREEN in available -> TOOL_DEVICE_SCREEN
            TOOL_VIRTUAL_SCREEN in available -> TOOL_VIRTUAL_SCREEN
            else -> null
        }
    }

    fun isBatteryUsageRankingIntent(lower: String): Boolean =
        lower.contains("最耗电") || lower.contains("耗电排行") || lower.contains("应用耗电") ||
            lower.contains("电池用量") || lower.contains("耗电情况") ||
            lower.contains("battery usage") || lower.contains("most battery") ||
            lower.contains("usage by app") || lower.contains("draining")

    fun isOpenBatterySettingsIntent(lower: String): Boolean =
        (lower.contains("设置") || lower.contains("settings") || lower.contains("打开") || lower.contains("open")) &&
            (lower.contains("电池") || lower.contains("电量") || lower.contains("battery"))

    fun isBatteryLevelQueryIntent(lower: String): Boolean =
        lower.trim('。', '.', '!', '！', '?', '？') in BATTERY_LEVEL_QUERIES

    fun isStorageInspectIntent(lower: String): Boolean =
        lower.contains("存储空间") || lower.contains("剩余空间") || lower.contains("查看存储") ||
            lower.contains("storage space") || lower.contains("free storage")

    fun isOpenSettingsIntent(lower: String): Boolean =
        lower.trim('。', '.', '!', '！') in OPEN_SETTINGS_QUERIES

    fun isWorkspaceSummaryIntent(lower: String): Boolean =
        (lower.contains("工作区") && (lower.contains("摘要") || lower.contains("整理") || lower.contains("总结"))) ||
            (lower.contains("workspace") && (lower.contains("summary") || lower.contains("summarize")))

    fun extractOpenAppTarget(raw: String): String? {
        val clean = raw.trim().removePrefix("请").removePrefix("帮我").trim().trimEnd('。', '.', '!', '！')
        val zh = listOf("打开", "启动").firstOrNull { clean.startsWith(it) }?.let { clean.removePrefix(it).trim() }
        val en = listOf("open ", "launch ").firstOrNull { clean.lowercase(Locale.ROOT).startsWith(it) }
            ?.let { clean.substring(it.length).trim() }
        val target = zh ?: en ?: return null
        if (target.isEmpty() || target.length > 40 || target.contains('，') || target.contains(',')) return null
        val targetLower = target.lowercase(Locale.ROOT)
        if (COMPOUND_APP_TARGET_MARKERS.any { targetLower.contains(it) }) return null
        return target
    }

    fun extractFindPageIntent(raw: String): Pair<String, String>? {
        val match = ZH_FIND_PAGE_REGEX.matchEntire(raw.trim()) ?: return null
        val app = match.groupValues[1].trim()
        val page = match.groupValues[2].trim()
            .trimEnd('。', '.', '!', '！')
            .removeSuffix("菜单")
            .removeSuffix("选项")
            .removeSuffix("页面")
            .removeSuffix("页")
            .removeSuffix("面")
            .trim()
        return if (app.isNotEmpty() && page.length >= 2) app to page else null
    }

    fun extractInAppSearchQuery(raw: String): String? {
        val clean = raw.trim().trimEnd('。', '.', '!', '！')
        val zh = ZH_SEARCH_PREFIXES.firstOrNull { clean.startsWith(it) }?.let { clean.removePrefix(it).trim() }
        val en = if (clean.lowercase(Locale.ROOT).startsWith("search ")) clean.substring(7).trim() else null
        return (zh ?: en)?.takeIf { it.isNotEmpty() && it.length <= 64 && !it.contains('，') }
    }

    fun extractScrollLocateTarget(raw: String): String? {
        val clean = raw.trim().trimEnd('。', '.', '!', '！')
        val zh = listOf("往下找", "向下找", "滑动找", "滚动查找", "滚动寻找", "下滑查找")
            .firstOrNull { clean.startsWith(it) }?.let { clean.removePrefix(it).trim() }
        val en = if (clean.lowercase(Locale.ROOT).startsWith("scroll to find ")) clean.substring(15).trim() else null
        return (zh ?: en)?.takeIf { it.length >= 2 && it.length <= 40 }
    }

    fun isPackageLike(target: String): Boolean {
        val segs = target.split('.')
        return segs.size >= 2 && segs.all { s ->
            s.isNotEmpty() && s.all { (it in 'a'..'z') || (it in 'A'..'Z') || (it in '0'..'9') || it == '_' }
        }
    }

    private val BATTERY_LEVEL_QUERIES = setOf(
        "查电量", "看电量", "当前电量", "还有多少电", "在充电吗", "battery", "battery level", "is it charging"
    )
    private val OPEN_SETTINGS_QUERIES = setOf(
        "打开设置", "打开系统设置", "启动设置", "open settings", "launch settings"
    )
    private val ZH_SEARCH_PREFIXES = listOf("在当前页面搜索", "在应用内搜索", "页内搜索", "搜索")
    private val ZH_FIND_PAGE_REGEX = Regex("""^(?:请|帮我)?(?:打开|在)(.{1,16}?)(?:里|中|，|,)?\s*(?:进入|找到|打开)\s*(.{2,24})$""")
    private val SENSITIVE_OR_WRITE_MARKERS = listOf(
        "密码", "验证码", "支付", "付款", "转账", "删除", "清空", "卸载", "发送", "登录", "账号",
        "password", "otp", "pay", "transfer", "delete", "uninstall", "send", "login", "sign in"
    )
    private val COMPOUND_APP_TARGET_MARKERS = listOf(
        " and ", " then ", " also ", " to check ", " to view ", " to inspect ",
        "然后", "并且", "查看", "检查", "看看", "搜索", "查找", "读取"
    )
}
