package com.muyuchat.mca.agent.gui

import com.muyuchat.core.agent.contract.AgentEvidenceSourceKind
import com.muyuchat.core.agent.contract.AgentGoalEvidence
import com.muyuchat.core.agent.contract.AgentGoalKind
import com.muyuchat.core.agent.contract.AgentGoalSpec
import com.muyuchat.core.agent.contract.AgentGoalVerdict
import com.muyuchat.core.agent.contract.AgentGoalVerdictKind
import com.muyuchat.core.agent.runtime.run.AgentGoalCompletionJudge
import com.muyuchat.core.agent.runtime.run.AgentGoalJudgeInput
import com.muyuchat.core.dsh.a11y.policy.A11yNode
import java.util.Locale

/** Compact summary of one executed tool invocation for pure final-answer verification. */
data class ToolResultEvidenceItem(
    val toolKey: String,
    val status: String,
    val summary: String,
    val invocationId: String
)

/**
 * Pure Kotlin goal-spec inference and observation-to-evidence extraction (Agent 3.0 R02/R03).
 *
 * Eliminates T05/T06/T10 false successes by requiring typed, source-referenced evidence derived
 * from actual target pages and control properties — never Settings home summaries, search boxes,
 * or bare `"已完成任务。"` fallbacks. Never reads test IDs, device models, or hardcoded answers.
 */
object AgentGoalEvidenceVerifier {

    private val SETTINGS_HOME_MARKERS = listOf(
        "搜索系统设置项", "search settings", "平板专区", "使用体验评价"
    )
    private val APP_SEARCH_ONLY_LABELS = setOf(
        "搜索应用", "search apps", "search", "搜索", "取消", "cancel", "返回", "back", "所有应用", "应用设置"
    )
    private val EMPTY_APP_LIST_MARKERS = listOf(
        "没有找到应用", "未找到应用", "暂无应用", "no apps found", "no installed apps"
    )
    private val ON_STATES = setOf("已开启", "开启", "打开", "on", "enabled", "true")
    private val OFF_STATES = setOf("已关闭", "关闭", "off", "disabled", "false")

    /**
     * Derives the strict [AgentGoalSpec] for a user goal and optional plan.
     *
     * Returns `null` when the request is a general read-current-screen request whose answer IS a
     * page summary (preserving legitimate screen-read behavior without weakening field checks).
     */
    fun inferGoalSpec(
        goal: String,
        goalVersion: Int = 1,
        expectedSurface: String? = null,
        plan: GuiTaskPlan? = null
    ): AgentGoalSpec? {
        val g = goal.trim().lowercase(Locale.ROOT)
        if (g.isEmpty()) return null
        // X04: compound goals ("读当前页并查看蓝牙状态") MUST match specific domain intents BEFORE
        // generic overview-only screen.current so the first clause never swallows the real requirement.
        val asksInspect = listOf(
            "check", "inspect", "read", "status", "state", "whether", "which", "find", "list",
            "show", "what", "how", "查看", "检查", "读取", "看看", "是否", "状态", "哪些", "哪个", "多少", "排行", "判断"
        ).any { g.contains(it) }
        val isBatterySettingsNav = (g.contains("battery settings") || g.contains("电池设置")) &&
            !g.contains("排行") && !g.contains("ranking") && !g.contains("最耗电") && !g.contains("usage")
        if (isBatterySettingsNav) {
            return AgentGoalSpec(
                goalVersion = goalVersion,
                kind = AgentGoalKind.OPEN,
                subject = "settings.battery",
                requiredFields = listOf("battery_page_visible"),
                expectedSurface = expectedSurface
            )
        }
        val hasCompoundNav = listOf(
            " then ", " and ", "->", "然后", "接着", "再", "并", "进入", "切换"
        ).any { g.contains(it) }
        val namesSubPage = listOf(
            "display", "dark mode", "theme", "bluetooth", "sound", "volume", "storage",
            "wifi", "wi-fi", "wlan", "hotspot", "vpn", "notification", "privacy", "accessibility",
            "language", "locale", "keyboard", "input method", "developer", "usb debugging",
            "backup", "default app", "default browser", "date", "lock screen", "brightness",
            "ringtone", "sleep timeout", "screen timeout", "navigation", "digital wellbeing",
            "screen time", "do not disturb", "dnd", "alarm", "timer",
            "显示", "深色", "主题", "蓝牙", "声音", "音量", "存储", "热点", "通知", "隐私", "无障碍",
            "辅助功能", "语言", "输入法", "键盘", "开发者", "usb 调试", "usb调试", "备份", "亮度",
            "铃声", "提示音", "通知提醒", "息屏", "锁屏", "休眠", "导航", "健康使用", "屏幕时间",
            "勿扰", "默认应用", "默认浏览器", "闹钟", "计时器"
        ).any { g.contains(it) }
        val pureOpen = !asksInspect && !hasCompoundNav && !namesSubPage && (
            g.startsWith("open ") || g.startsWith("launch ") || g.startsWith("打开") || g.startsWith("启动")
            )
        if (pureOpen && plan?.targetPackage != null) {
            return AgentGoalSpec(
                goalVersion = goalVersion,
                kind = AgentGoalKind.OPEN,
                subject = "app.window",
                requiredFields = listOf("active_package"),
                expectedSurface = expectedSurface
            )
        }

        val isAppSettingsContext = g.contains("notification") || g.contains("permission") ||
            g.contains("app info") || g.contains("app details") || g.contains("storage") ||
            g.contains("通知") || g.contains("权限") || g.contains("应用信息") ||
            g.contains("应用详情") || g.contains("存储")
        val asksFreeSpace = g.contains("free space") || g.contains("available") ||
            g.contains("可用") || g.contains("剩余")

        val domainSpec = when {
            (g.contains("backup") || g.contains("备份")) && asksInspect ->
                AgentGoalSpec(
                    goalVersion = goalVersion,
                    kind = AgentGoalKind.INSPECT,
                    subject = "device.backup",
                    requiredFields = listOf("last_backup_status"),
                    constraints = listOf("readOnly"),
                    expectedSurface = expectedSurface,
                    acceptance = "backup_status_screen"
                )

            // Must precede system.locale so "Languages & input / virtual keyboard" selects IME.
            (g.contains("virtual keyboard") || g.contains("input method") || g.contains("keyboard") ||
                g.contains("输入法") || g.contains("键盘")) && asksInspect ->
                AgentGoalSpec(
                    goalVersion = goalVersion,
                    kind = AgentGoalKind.INSPECT,
                    subject = "input.active_keyboard",
                    requiredFields = listOf("active_input_method"),
                    constraints = listOf("readOnly"),
                    expectedSurface = expectedSurface,
                    acceptance = "active_ime_row"
                )

            (g.contains("usb debugging") || g.contains("developer options") ||
                g.contains("usb 调试") || g.contains("usb调试") || g.contains("开发者选项")) && asksInspect ->
                AgentGoalSpec(
                    goalVersion = goalVersion,
                    kind = AgentGoalKind.INSPECT,
                    subject = "system.developer_usb_debugging",
                    requiredFields = listOf("enabled"),
                    constraints = listOf("readOnly"),
                    expectedSurface = expectedSurface,
                    acceptance = "usb_debugging_switch_state"
                )

            (g.contains("bluetooth") || g.contains("蓝牙")) &&
                (g.contains("status") || g.contains("state") || g.contains("enabled") || g.contains("on") || g.contains("off") ||
                    g.contains("开关") || g.contains("状态") || g.contains("开着") || g.contains("关闭") || g.contains("开启") || asksInspect) ->
                AgentGoalSpec(
                    goalVersion = goalVersion,
                    kind = AgentGoalKind.INSPECT,
                    subject = "bluetooth.adapter",
                    requiredFields = listOf("enabled"),
                    constraints = listOf("readOnly"),
                    expectedSurface = expectedSurface,
                    acceptance = "bluetooth_detail_switch_state"
                )

            // Must precede device.wifi_connected so "Wi-Fi hotspot" routes to hotspot.
            (g.contains("hotspot") || g.contains("tethering") || g.contains("热点")) && asksInspect ->
                AgentGoalSpec(
                    goalVersion = goalVersion,
                    kind = AgentGoalKind.INSPECT,
                    subject = "device.hotspot",
                    requiredFields = listOf("enabled"),
                    constraints = listOf("readOnly"),
                    expectedSurface = expectedSurface,
                    acceptance = "hotspot_toggle_state"
                )

            (g.contains("wi-fi") || g.contains("wifi") || g.contains("wlan") || g.contains("connected network")) &&
                asksInspect ->
                AgentGoalSpec(
                    goalVersion = goalVersion,
                    kind = AgentGoalKind.INSPECT,
                    subject = "device.wifi_connected",
                    requiredFields = listOf("connected_status"),
                    constraints = listOf("readOnly"),
                    expectedSurface = expectedSurface,
                    acceptance = "wifi_status_redacted_ssid"
                )

            // Specific display sub-intents precede display.brightness.
            (g.contains("dark mode") || g.contains("display theme") || g.contains("theme page") ||
                g.contains("深色模式") || g.contains("暗黑模式") || g.contains("主题")) && asksInspect ->
                AgentGoalSpec(
                    goalVersion = goalVersion,
                    kind = AgentGoalKind.INSPECT,
                    subject = "display.dark_mode",
                    requiredFields = listOf("enabled"),
                    constraints = listOf("readOnly"),
                    expectedSurface = expectedSurface,
                    acceptance = "display_theme_toggle_state"
                )

            (g.contains("refresh rate") || g.contains("刷新率")) && asksInspect ->
                AgentGoalSpec(
                    goalVersion = goalVersion,
                    kind = AgentGoalKind.INSPECT,
                    subject = "display.refresh_rate",
                    requiredFields = listOf("value"),
                    constraints = listOf("readOnly"),
                    expectedSurface = expectedSurface
                )

            (g.contains("font size") || g.contains("display size") || g.contains("字号") || g.contains("字体大小") || g.contains("显示大小")) && asksInspect ->
                AgentGoalSpec(
                    goalVersion = goalVersion,
                    kind = AgentGoalKind.INSPECT,
                    subject = "display.font_size",
                    requiredFields = listOf("label"),
                    constraints = listOf("readOnly"),
                    expectedSurface = expectedSurface
                )

            (g.contains("sleep timeout") || g.contains("screen timeout") ||
                g.contains("息屏") || g.contains("锁屏时间") || g.contains("休眠")) && asksInspect ->
                AgentGoalSpec(
                    goalVersion = goalVersion,
                    kind = AgentGoalKind.INSPECT,
                    subject = "display.sleep_timeout",
                    requiredFields = listOf("duration"),
                    constraints = listOf("readOnly"),
                    expectedSurface = expectedSurface
                )

            (g.contains("brightness") || g.contains("亮度")) && asksInspect ->
                AgentGoalSpec(
                    goalVersion = goalVersion,
                    kind = AgentGoalKind.INSPECT,
                    subject = "display.brightness",
                    requiredFields = listOf("brightness_options"),
                    constraints = listOf("readOnly"),
                    expectedSurface = expectedSurface
                )

            // Must precede sound.media_volume and notifications.rules.
            (g.contains("ringtone") || g.contains("notification sound") ||
                g.contains("铃声") || g.contains("通知提醒") || g.contains("提示音")) && asksInspect ->
                AgentGoalSpec(
                    goalVersion = goalVersion,
                    kind = AgentGoalKind.INSPECT,
                    subject = "sound.ringtone",
                    requiredFields = listOf("sound_name"),
                    constraints = listOf("readOnly"),
                    expectedSurface = expectedSurface
                )

            (g.contains("media volume") || g.contains("媒体音量")) && asksInspect ->
                AgentGoalSpec(
                    goalVersion = goalVersion,
                    kind = AgentGoalKind.INSPECT,
                    subject = "sound.media_volume",
                    requiredFields = listOf("value"),
                    constraints = listOf("readOnly"),
                    expectedSurface = expectedSurface
                )

            (g.contains("notification settings") || g.contains("alert rules") ||
                g.contains("通知设置") || g.contains("通知规则")) && asksInspect ->
                AgentGoalSpec(
                    goalVersion = goalVersion,
                    kind = AgentGoalKind.INSPECT,
                    subject = "notifications.rules",
                    requiredFields = listOf("rules"),
                    constraints = listOf("readOnly"),
                    expectedSurface = expectedSurface
                )

            (g.contains("accessibility") || g.contains("enabled services") ||
                g.contains("无障碍") || g.contains("辅助功能")) && asksInspect ->
                AgentGoalSpec(
                    goalVersion = goalVersion,
                    kind = AgentGoalKind.INSPECT,
                    subject = "accessibility.services",
                    requiredFields = listOf("services"),
                    constraints = listOf("readOnly"),
                    expectedSurface = expectedSurface
                )

            (g.contains("do not disturb") || DND_WORD_REGEX.containsMatchIn(g) || g.contains("勿扰")) && asksInspect ->
                AgentGoalSpec(
                    goalVersion = goalVersion,
                    kind = AgentGoalKind.INSPECT,
                    subject = "device.dnd",
                    requiredFields = listOf("schedule_status"),
                    constraints = listOf("readOnly"),
                    expectedSurface = expectedSurface
                )

            (g.contains("privacy dashboard") || g.contains("permission usage") ||
                g.contains("隐私") || g.contains("权限使用")) && asksInspect ->
                AgentGoalSpec(
                    goalVersion = goalVersion,
                    kind = AgentGoalKind.INSPECT,
                    subject = "device.privacy_dashboard",
                    requiredFields = listOf("permission_usage"),
                    constraints = listOf("readOnly"),
                    expectedSurface = expectedSurface
                )

            (g.contains("default app") || g.contains("default browser") ||
                g.contains("默认应用") || g.contains("默认浏览器")) && asksInspect ->
                AgentGoalSpec(
                    goalVersion = goalVersion,
                    kind = AgentGoalKind.INSPECT,
                    subject = "device.default_apps",
                    requiredFields = listOf("selection"),
                    constraints = listOf("readOnly"),
                    expectedSurface = expectedSurface
                )

            (g.contains("system navigation") || g.contains("gesture") || g.contains("button navigation") ||
                g.contains("系统导航") || g.contains("导航方式")) && asksInspect ->
                AgentGoalSpec(
                    goalVersion = goalVersion,
                    kind = AgentGoalKind.INSPECT,
                    subject = "system.navigation",
                    requiredFields = listOf("mode"),
                    constraints = listOf("readOnly"),
                    expectedSurface = expectedSurface
                )

            (g.contains("digital wellbeing") || g.contains("screen time") ||
                g.contains("健康使用") || g.contains("屏幕时间")) && asksInspect ->
                AgentGoalSpec(
                    goalVersion = goalVersion,
                    kind = AgentGoalKind.INSPECT,
                    subject = "device.screen_time",
                    requiredFields = listOf("summary"),
                    constraints = listOf("readOnly"),
                    expectedSurface = expectedSurface
                )

            VPN_WORD_REGEX.containsMatchIn(g) && asksInspect ->
                AgentGoalSpec(
                    goalVersion = goalVersion,
                    kind = AgentGoalKind.INSPECT,
                    subject = "device.vpn",
                    requiredFields = listOf("entries"),
                    constraints = listOf("readOnly"),
                    expectedSurface = expectedSurface
                )

            (g.contains("language") || g.contains("locale") || g.contains("语言")) && asksInspect ->
                AgentGoalSpec(
                    goalVersion = goalVersion,
                    kind = AgentGoalKind.INSPECT,
                    subject = "system.locale",
                    requiredFields = listOf("locale"),
                    constraints = listOf("readOnly"),
                    expectedSurface = expectedSurface
                )

            // Guard against app-info / app-notification details pages referencing the Clock app.
            !isAppSettingsContext && (
                g.contains("alarm") || g.contains("timer") || g.contains("闹钟") || g.contains("计时器") ||
                    (CLOCK_WORD_REGEX.containsMatchIn(g) && (
                        asksInspect || g.contains("tab") || g.contains("标签") ||
                            g.contains("switch") || g.contains("切换")
                        ))
                ) ->
                AgentGoalSpec(
                    goalVersion = goalVersion,
                    kind = AgentGoalKind.INSPECT,
                    subject = "clock.tab",
                    requiredFields = listOf("selected_tab"),
                    constraints = listOf("readOnly"),
                    expectedSurface = expectedSurface
                )

            (g.contains("app management") || g.contains("installed apps") || g.contains("应用管理") || g.contains("已安装应用") || g.contains("应用列表")) &&
                asksInspect ->
                AgentGoalSpec(
                    goalVersion = goalVersion,
                    kind = AgentGoalKind.LIST,
                    subject = "apps.installed",
                    requiredFields = listOf("rows"),
                    constraints = listOf("readOnly"),
                    expectedSurface = expectedSurface,
                    acceptance = "app_list_rows_or_confirmed_empty"
                )

            (g.contains("battery usage") || g.contains("耗电排行") || g.contains("最耗电") || g.contains("哪个应用耗电")) ->
                AgentGoalSpec(
                    goalVersion = goalVersion,
                    kind = AgentGoalKind.INSPECT,
                    subject = "device.battery",
                    requiredFields = listOf("usage_ranking"),
                    constraints = listOf("readOnly"),
                    expectedSurface = expectedSurface
                )

            (g.contains("storage") || g.contains("free space") ||
                g.contains("存储空间") || g.contains("可用空间") || g.contains("剩余空间")) && asksInspect ->
                AgentGoalSpec(
                    goalVersion = goalVersion,
                    kind = AgentGoalKind.INSPECT,
                    subject = "device.storage",
                    requiredFields = listOf("free_space"),
                    constraints = listOf("readOnly"),
                    expectedSurface = expectedSurface,
                    acceptance = if (asksFreeSpace) "storage_explicit_free_space" else "storage_summary"
                )

            (g.contains("android version") || g.contains("安卓版本")) && asksInspect ->
                AgentGoalSpec(
                    goalVersion = goalVersion,
                    kind = AgentGoalKind.INSPECT,
                    subject = "device.about",
                    requiredFields = listOf("android_version"),
                    constraints = listOf("readOnly"),
                    expectedSurface = expectedSurface
                )

            (g.contains("power saver") || g.contains("省电模式") || g.contains("电池模式")) && asksInspect ->
                AgentGoalSpec(
                    goalVersion = goalVersion,
                    kind = AgentGoalKind.INSPECT,
                    subject = "device.battery_mode",
                    requiredFields = listOf("mode_label"),
                    constraints = listOf("readOnly"),
                    expectedSurface = expectedSurface
                )

            else -> null
        }
        if (domainSpec != null) return domainSpec

        val isExplicitReadScreen = listOf(
            "read current screen", "what is on screen", "describe screen", "读当前页", "读取当前页", "看看当前屏幕", "读取当前界面"
        ).any { g.contains(it) }
        if (isExplicitReadScreen) {
            return AgentGoalSpec(
                goalVersion = goalVersion,
                kind = AgentGoalKind.INSPECT,
                subject = "screen.current",
                requiredFields = listOf("summary"),
                constraints = listOf("readOnly"),
                expectedSurface = expectedSurface
            )
        }

        return if (asksInspect) {
            AgentGoalSpec(
                goalVersion = goalVersion,
                kind = AgentGoalKind.INSPECT,
                subject = "task.requested_fact",
                requiredFields = listOf("verified_extraction"),
                constraints = listOf("readOnly"),
                expectedSurface = expectedSurface
            )
        } else {
            null
        }
    }

    /** Extracts only genuinely evidenced facts from the latest observation and extracted summary. */
    fun extractEvidence(
        spec: AgentGoalSpec,
        obs: GuiObservationSnapshot?,
        extractedEvidence: List<String>,
        expectedPackage: String? = null,
        observedAtMillis: Long = 0L
    ): List<AgentGoalEvidence> {
        val out = ArrayList<AgentGoalEvidence>()
        val sourcePrefix = if (obs != null) {
            "d${obs.displayId}/w${obs.windowId}/g${obs.generation}"
        } else {
            "no_obs"
        }
        val nodes = obs?.nodes.orEmpty().filterNot { it.password || it.redacted }
        val isHome = isSettingsHome(nodes)

        when (spec.subject) {
            "settings.battery" -> {
                val batteryPage = !isHome && nodes.any { n ->
                    val lbl = labelOf(n).lowercase(Locale.ROOT)
                    lbl.contains("省电与电池") || lbl.contains("电池与性能") || lbl.contains("耗电排行") || lbl.contains("battery usage") || lbl.contains("剩余电量")
                }
                if (batteryPage) {
                    out += AgentGoalEvidence(
                        evidenceId = "ev-battery-page",
                        goalVersion = spec.goalVersion,
                        subject = spec.subject,
                        field = "battery_page_visible",
                        typedValue = obs?.packageName.orEmpty().ifBlank { "battery_page" },
                        sourceKind = AgentEvidenceSourceKind.WINDOW_STATE,
                        sourceRef = "$sourcePrefix/battery_page",
                        observedAtMillis = observedAtMillis
                    )
                }
            }

            "device.hotspot" -> {
                if (!isHome && nodes.isNotEmpty()) {
                    val hasHotspot = nodes.any { n ->
                        val lbl = labelOf(n).lowercase(Locale.ROOT)
                        lbl.contains("热点") || lbl.contains("hotspot") || lbl.contains("tethering")
                    }
                    if (hasHotspot) {
                        val sw = nodes.firstOrNull { n ->
                            val lbl = labelOf(n).lowercase(Locale.ROOT)
                            (lbl.contains("热点") || lbl.contains("hotspot") || n.cls.contains("Switch", true)) && n.checkable == true
                        } ?: com.muyuchat.mca.agent.tools.AgentScreenTargetResolver.findUniqueRowSiblingControl(
                            rowLabel = "个人热点",
                            nodes = nodes,
                            requireCheckable = true
                        )
                        if (sw != null) {
                            out += AgentGoalEvidence(
                                evidenceId = "ev-hotspot-enabled",
                                goalVersion = spec.goalVersion,
                                subject = spec.subject,
                                field = "enabled",
                                typedValue = sw.checked.toString(),
                                sourceKind = AgentEvidenceSourceKind.NODE_PROPERTY,
                                sourceRef = "$sourcePrefix/r${sw.index}",
                                observedAtMillis = observedAtMillis
                            )
                        }
                    }
                }
            }

            "app.window" -> {
                val pkg = obs?.packageName.orEmpty()
                val matchesTarget = pkg.isNotBlank() && (expectedPackage.isNullOrBlank() || pkg == expectedPackage)
                if (matchesTarget) {
                    out += AgentGoalEvidence(
                        evidenceId = "ev-open-pkg",
                        goalVersion = spec.goalVersion,
                        subject = spec.subject,
                        field = "active_package",
                        typedValue = pkg,
                        sourceKind = AgentEvidenceSourceKind.WINDOW_STATE,
                        sourceRef = "$sourcePrefix/pkg=$pkg",
                        observedAtMillis = observedAtMillis
                    )
                }
            }

            "screen.current" -> {
                if (nodes.isNotEmpty() || !obs?.rawText.isNullOrBlank()) {
                    out += AgentGoalEvidence(
                        evidenceId = "ev-screen-summary",
                        goalVersion = spec.goalVersion,
                        subject = spec.subject,
                        field = "summary",
                        typedValue = "present:${nodes.size}",
                        sourceKind = AgentEvidenceSourceKind.NODE_LIST,
                        sourceRef = "$sourcePrefix/nodes=${nodes.size}",
                        observedAtMillis = observedAtMillis
                    )
                }
            }

            "bluetooth.adapter" -> {
                // Settings home merely displays a summary line ("蓝牙 / 已关闭"); never treat Settings
                // home as the Bluetooth adapter detail page (fixes T05 false success).
                if (!isHome && nodes.isNotEmpty()) {
                    val hasBtHeader = nodes.any { n ->
                        val lbl = labelOf(n).lowercase(Locale.ROOT)
                        lbl == "蓝牙" || lbl == "bluetooth"
                    }
                    if (hasBtHeader) {
                        val btSwitch = nodes.firstOrNull { n ->
                            val lbl = labelOf(n).lowercase(Locale.ROOT)
                            val looksBt = lbl.contains("蓝牙") || lbl.contains("bluetooth") || n.cls.contains("Switch", true)
                            looksBt && n.checkable == true
                        } ?: com.muyuchat.mca.agent.tools.AgentScreenTargetResolver.findUniqueRowSiblingControl(
                            rowLabel = "蓝牙",
                            nodes = nodes,
                            requireCheckable = true
                        ) ?: com.muyuchat.mca.agent.tools.AgentScreenTargetResolver.findUniqueRowSiblingControl(
                            rowLabel = "bluetooth",
                            nodes = nodes,
                            requireCheckable = true
                        )
                        if (btSwitch != null) {
                            out += AgentGoalEvidence(
                                evidenceId = "ev-bt-enabled",
                                goalVersion = spec.goalVersion,
                                subject = spec.subject,
                                field = "enabled",
                                typedValue = btSwitch.checked.toString(),
                                sourceKind = AgentEvidenceSourceKind.NODE_PROPERTY,
                                sourceRef = "$sourcePrefix/r${btSwitch.index}",
                                observedAtMillis = observedAtMillis
                            )
                        } else {
                            // Legacy node fallback ONLY on the dedicated Bluetooth detail page when
                            // a node carries an explicit Bluetooth switch class or paired state text.
                            val stateNode = nodes.firstOrNull { n ->
                                val lbl = labelOf(n).lowercase(Locale.ROOT)
                                (lbl in ON_STATES || lbl in OFF_STATES) &&
                                    nodes.any { p ->
                                        val pl = labelOf(p).lowercase(Locale.ROOT)
                                        (pl.contains("蓝牙") || pl.contains("bluetooth")) &&
                                            kotlin.math.abs(p.rect.y - n.rect.y) <= 120
                                    }
                            }
                            if (stateNode != null && stateNode.checkable != false) {
                                val valStr = if (labelOf(stateNode).lowercase(Locale.ROOT) in ON_STATES) "true" else "false"
                                out += AgentGoalEvidence(
                                    evidenceId = "ev-bt-state",
                                    goalVersion = spec.goalVersion,
                                    subject = spec.subject,
                                    field = "enabled",
                                    typedValue = valStr,
                                    sourceKind = AgentEvidenceSourceKind.NODE_PROPERTY,
                                    sourceRef = "$sourcePrefix/r${stateNode.index}",
                                    observedAtMillis = observedAtMillis
                                )
                            }
                        }
                    }
                }
            }

            "display.dark_mode" -> {
                // Reject Settings home (T10 had Bluetooth "已开启" on Settings home!).
                if (!isHome && nodes.isNotEmpty()) {
                    val darkNodes = nodes.filter { n ->
                        val lbl = labelOf(n).lowercase(Locale.ROOT)
                        lbl.contains("深色") || lbl.contains("浅色") || lbl.contains("dark mode") || lbl.contains("dark theme")
                    }
                    if (darkNodes.isNotEmpty()) {
                        val checkableToggle = darkNodes.firstOrNull { it.checkable == true }
                        if (checkableToggle != null) {
                            out += AgentGoalEvidence(
                                evidenceId = "ev-dark-enabled",
                                goalVersion = spec.goalVersion,
                                subject = spec.subject,
                                field = "enabled",
                                typedValue = checkableToggle.checked.toString(),
                                sourceKind = AgentEvidenceSourceKind.NODE_PROPERTY,
                                sourceRef = "$sourcePrefix/r${checkableToggle.index}",
                                observedAtMillis = observedAtMillis
                            )
                        } else {
                            val selectedMode = darkNodes.firstOrNull { it.selected }
                            val stateSameRow = nodes.firstOrNull { n ->
                                val lbl = labelOf(n).lowercase(Locale.ROOT)
                                (lbl in ON_STATES || lbl in OFF_STATES) &&
                                    darkNodes.any { d -> kotlin.math.abs(d.rect.y - n.rect.y) <= 120 }
                            }
                            if (selectedMode != null) {
                                out += AgentGoalEvidence(
                                    evidenceId = "ev-dark-selected",
                                    goalVersion = spec.goalVersion,
                                    subject = spec.subject,
                                    field = "enabled",
                                    typedValue = labelOf(selectedMode),
                                    sourceKind = AgentEvidenceSourceKind.NODE_PROPERTY,
                                    sourceRef = "$sourcePrefix/r${selectedMode.index}",
                                    observedAtMillis = observedAtMillis
                                )
                            } else if (stateSameRow != null) {
                                val lbl = labelOf(stateSameRow).lowercase(Locale.ROOT)
                                out += AgentGoalEvidence(
                                    evidenceId = "ev-dark-row",
                                    goalVersion = spec.goalVersion,
                                    subject = spec.subject,
                                    field = "enabled",
                                    typedValue = if (lbl in ON_STATES) "true" else "false",
                                    sourceKind = AgentEvidenceSourceKind.NODE_PROPERTY,
                                    sourceRef = "$sourcePrefix/r${stateSameRow.index}",
                                    observedAtMillis = observedAtMillis
                                )
                            }
                        }
                    }
                }
            }

            "apps.installed" -> {
                // Reject empty search header ([1] 搜索应用; [2] 取消) from T06!
                if (!isHome && nodes.isNotEmpty()) {
                    val emptyConfirmed = nodes.any { n ->
                        val lbl = labelOf(n).lowercase(Locale.ROOT)
                        EMPTY_APP_LIST_MARKERS.any { lbl.contains(it) }
                    }
                    val realRows = nodes.filter { n ->
                        val lbl = labelOf(n)
                        val lower = lbl.lowercase(Locale.ROOT)
                        lbl.isNotEmpty() &&
                            lower !in APP_SEARCH_ONLY_LABELS &&
                            !n.input &&
                            !n.cls.contains("EditText", true) &&
                            !lbl.startsWith("搜索")
                    }
                    if (emptyConfirmed) {
                        out += AgentGoalEvidence(
                            evidenceId = "ev-apps-empty",
                            goalVersion = spec.goalVersion,
                            subject = spec.subject,
                            field = "rows",
                            typedValue = "empty_confirmed",
                            sourceKind = AgentEvidenceSourceKind.NODE_LIST,
                            sourceRef = "$sourcePrefix/empty",
                            observedAtMillis = observedAtMillis
                        )
                    } else if (realRows.size >= 2) {
                        out += AgentGoalEvidence(
                            evidenceId = "ev-apps-rows",
                            goalVersion = spec.goalVersion,
                            subject = spec.subject,
                            field = "rows",
                            typedValue = "count:${realRows.size}",
                            sourceKind = AgentEvidenceSourceKind.NODE_LIST,
                            sourceRef = "$sourcePrefix/rows=${realRows.size}",
                            observedAtMillis = observedAtMillis
                        )
                    }
                }
            }

            "device.battery" -> {
                val hasPct = extractedEvidence.any { it.contains('%') || it.contains("限制") || it.contains("暂无") }
                if (hasPct) {
                    out += AgentGoalEvidence(
                        evidenceId = "ev-battery-rank",
                        goalVersion = spec.goalVersion,
                        subject = spec.subject,
                        field = "usage_ranking",
                        typedValue = extractedEvidence.take(5).joinToString(" | ").take(240),
                        sourceKind = AgentEvidenceSourceKind.NODE_LIST,
                        sourceRef = "$sourcePrefix/extract",
                        observedAtMillis = observedAtMillis
                    )
                }
            }

            "device.storage" -> {
                val requireFreeLabel = spec.acceptance != "storage_summary"
                val storageMatch = extractStorageEvidenceValue(nodes, extractedEvidence, isHome, requireFreeLabel)
                if (storageMatch != null) {
                    out += AgentGoalEvidence(
                        evidenceId = "ev-storage",
                        goalVersion = spec.goalVersion,
                        subject = spec.subject,
                        field = "free_space",
                        typedValue = storageMatch.first.take(160),
                        sourceKind = AgentEvidenceSourceKind.NODE_LIST,
                        sourceRef = if (storageMatch.second >= 0) "$sourcePrefix/r${storageMatch.second}" else "$sourcePrefix/extract",
                        observedAtMillis = observedAtMillis
                    )
                }
            }

            "device.battery_mode" -> {
                val concreteNode = nodes.firstOrNull {
                    !isHome && isConcreteBatteryMode(labelOf(it))
                }
                val modeLine = concreteNode?.let(::labelOf)
                    ?: extractedEvidence.firstOrNull { !it.contains('%') && isConcreteBatteryMode(it) }
                if (!modeLine.isNullOrBlank()) {
                    out += AgentGoalEvidence(
                        evidenceId = "ev-battery-mode",
                        goalVersion = spec.goalVersion,
                        subject = spec.subject,
                        field = "mode_label",
                        typedValue = modeLine.take(120),
                        sourceKind = AgentEvidenceSourceKind.NODE_PROPERTY,
                        sourceRef = if (concreteNode != null) "$sourcePrefix/r${concreteNode.index}" else "$sourcePrefix/mode",
                        observedAtMillis = observedAtMillis
                    )
                }
            }

            "sound.media_volume" -> {
                if (!isHome) {
                    val volNode = nodes.firstOrNull { n ->
                        val lbl = labelOf(n).lowercase(Locale.ROOT)
                        (lbl.contains("媒体") || lbl.contains("media") || lbl.contains("音量") || lbl.contains("volume")) &&
                            (n.rangeCurrent != null || n.stateDescription?.any(Char::isDigit) == true || lbl.any(Char::isDigit))
                    }
                    val volVal = when {
                        volNode?.rangeCurrent != null -> {
                            val cur = volNode.rangeCurrent!!
                            val max = volNode.rangeMax
                            if (max != null && max.isFinite()) "${formatNum(cur)}/${formatNum(max)}" else formatNum(cur)
                        }
                        volNode?.stateDescription?.isNotBlank() == true -> volNode.stateDescription!!.take(80)
                        volNode != null -> labelOf(volNode).take(80)
                        else -> extractedEvidence.firstOrNull { line ->
                            (line.contains("音量") || line.contains("volume", true)) && line.any(Char::isDigit)
                        }?.take(80)
                    }
                    if (!volVal.isNullOrBlank()) {
                        out += AgentGoalEvidence(
                            evidenceId = "ev-media-volume",
                            goalVersion = spec.goalVersion,
                            subject = spec.subject,
                            field = "value",
                            typedValue = volVal,
                            sourceKind = AgentEvidenceSourceKind.NODE_PROPERTY,
                            sourceRef = if (volNode != null) "$sourcePrefix/r${volNode.index}" else "$sourcePrefix/extract",
                            observedAtMillis = observedAtMillis
                        )
                    }
                }
            }

            "display.refresh_rate" -> {
                if (!isHome) {
                    val hzNode = nodes.firstOrNull { n ->
                        val lbl = labelOf(n)
                        HZ_REGEX.containsMatchIn(lbl)
                    }
                    val hzText = hzNode?.let(::labelOf)
                        ?: extractedEvidence.firstOrNull { HZ_REGEX.containsMatchIn(it) }
                    if (!hzText.isNullOrBlank()) {
                        out += AgentGoalEvidence(
                            evidenceId = "ev-refresh-rate",
                            goalVersion = spec.goalVersion,
                            subject = spec.subject,
                            field = "value",
                            typedValue = hzText.take(80),
                            sourceKind = AgentEvidenceSourceKind.NODE_PROPERTY,
                            sourceRef = if (hzNode != null) "$sourcePrefix/r${hzNode.index}" else "$sourcePrefix/extract",
                            observedAtMillis = observedAtMillis
                        )
                    }
                }
            }

            "display.font_size" -> {
                if (!isHome) {
                    val sizeNode = nodes.firstOrNull { n ->
                        val lbl = labelOf(n)
                        val lower = lbl.lowercase(Locale.ROOT)
                        (lower.contains("字体") || lower.contains("字号") || lower.contains("显示大小") ||
                            lower.contains("font size") || lower.contains("display size")) &&
                            !lower.startsWith("搜索")
                    }
                    val sizeText = sizeNode?.let { n ->
                        val lbl = labelOf(n)
                        val state = n.stateDescription?.trim().orEmpty()
                        if (state.isNotEmpty() && !lbl.contains(state)) "$lbl ($state)" else lbl
                    } ?: extractedEvidence.firstOrNull {
                        it.contains("字体") || it.contains("字号") || it.contains("显示大小") ||
                            it.contains("font size", true) || it.contains("display size", true)
                    }
                    if (!sizeText.isNullOrBlank()) {
                        out += AgentGoalEvidence(
                            evidenceId = "ev-font-size",
                            goalVersion = spec.goalVersion,
                            subject = spec.subject,
                            field = "label",
                            typedValue = sizeText.take(120),
                            sourceKind = AgentEvidenceSourceKind.NODE_PROPERTY,
                            sourceRef = if (sizeNode != null) "$sourcePrefix/r${sizeNode.index}" else "$sourcePrefix/extract",
                            observedAtMillis = observedAtMillis
                        )
                    }
                }
            }

            "device.about" -> {
                if (!isHome) {
                    val verNode = nodes.firstOrNull { n ->
                        val lbl = labelOf(n)
                        isExplicitAndroidVersionLine(lbl)
                    }
                    val verText = verNode?.let(::labelOf)
                        ?: extractedEvidence.firstOrNull(::isExplicitAndroidVersionLine)
                    if (!verText.isNullOrBlank()) {
                        out += AgentGoalEvidence(
                            evidenceId = "ev-android-version",
                            goalVersion = spec.goalVersion,
                            subject = spec.subject,
                            field = "android_version",
                            typedValue = verText.take(120),
                            sourceKind = AgentEvidenceSourceKind.NODE_PROPERTY,
                            sourceRef = if (verNode != null) "$sourcePrefix/r${verNode.index}" else "$sourcePrefix/extract",
                            observedAtMillis = observedAtMillis
                        )
                    }
                }
            }

            else -> {
                val extended = extractExtendedDomainEvidence(
                    spec = spec,
                    nodes = nodes,
                    extractedEvidence = extractedEvidence,
                    isHome = isHome,
                    sourcePrefix = sourcePrefix,
                    observedAtMillis = observedAtMillis
                )
                if (extended != null) {
                    out += extended
                } else if (spec.subject == "task.requested_fact") {
                    val field = spec.requiredFields.firstOrNull() ?: return emptyList()
                    val meaningful = extractedEvidence.filter { it.isNotBlank() && !it.startsWith("[1] 搜索系统设置项") }
                    val joinedLower = meaningful.joinToString(" ").lowercase(Locale.ROOT)
                    val looksLikeSidebarDump = joinedLower.contains("wlan") && joinedLower.contains("蓝牙")
                    if (meaningful.isNotEmpty() && !isHome && !looksLikeSidebarDump) {
                        out += AgentGoalEvidence(
                            evidenceId = "ev-generic-extract",
                            goalVersion = spec.goalVersion,
                            subject = spec.subject,
                            field = field,
                            typedValue = meaningful.take(8).joinToString(" | ").take(240),
                            sourceKind = AgentEvidenceSourceKind.NODE_LIST,
                            sourceRef = "$sourcePrefix/extract",
                            observedAtMillis = observedAtMillis
                        )
                    }
                }
            }
        }
        return out
    }

    /**
     * Pure final-answer gate for L3 (`ISS-V3-11`): prevents fabricated plain-text completions
     * from declaring `SUCCEEDED` without matching tool evidence while keeping pure conversational
     * QA unaffected (returns `null`).
     *
     * NEVER treats [finalText] claims (e.g. "已打开", "已完成", "16pt") as evidence.
     */
    fun evaluateL3Final(
        goalText: String,
        goalVersion: Int,
        @Suppress("UNUSED_PARAMETER") finalText: String,
        toolEvidenceSummaries: List<ToolResultEvidenceItem>,
        hasHandoff: Boolean,
        handoffHadSideEffects: Boolean,
        handoffReason: String?,
        hasNewSucceededToolSinceHandoff: Boolean,
        hasPendingSteer: Boolean
    ): AgentGoalVerdict? {
        val spec = inferGoalSpec(goalText, goalVersion = goalVersion.coerceAtLeast(1))
        val hasActionIntent = hasActionOrDeviceOrWorkspaceIntent(goalText)
        if ((spec == null || spec.subject == "task.requested_fact") && !hasHandoff && !hasActionIntent) {
            return null
        }

        val effectiveSpec = spec ?: AgentGoalSpec(
            goalVersion = goalVersion.coerceAtLeast(1),
            kind = if (isOpenOnlyIntent(goalText)) AgentGoalKind.OPEN else AgentGoalKind.INSPECT,
            subject = if (isWorkspaceGoal(goalText)) "workspace.files" else "task.requested_fact",
            requiredFields = listOf(if (isOpenOnlyIntent(goalText)) "active_package" else "verified_extraction"),
            constraints = listOf("readOnly")
        )

        if (hasPendingSteer) {
            return AgentGoalVerdict(
                verdict = AgentGoalVerdictKind.REPLAN,
                satisfiedFields = emptyList(),
                missingFields = effectiveSpec.requiredFields,
                evidenceIds = emptyList(),
                reason = "pending_steer",
                nextAllowed = "claim_steer_or_abort"
            )
        }

        if (hasHandoff && !hasNewSucceededToolSinceHandoff) {
            val suffix = handoffReason?.trim()?.takeIf { it.isNotEmpty() }?.let { ":$it" }.orEmpty()
            return if (handoffHadSideEffects) {
                AgentGoalVerdict(
                    verdict = AgentGoalVerdictKind.NEEDS_REVIEW,
                    satisfiedFields = emptyList(),
                    missingFields = effectiveSpec.requiredFields,
                    evidenceIds = emptyList(),
                    reason = "handoff_side_effects_unverified$suffix",
                    nextAllowed = "verify_receipt_or_user_review"
                )
            } else {
                AgentGoalVerdict(
                    verdict = AgentGoalVerdictKind.UNVERIFIED,
                    satisfiedFields = emptyList(),
                    missingFields = effectiveSpec.requiredFields,
                    evidenceIds = emptyList(),
                    reason = "handoff_without_new_tool_evidence$suffix",
                    nextAllowed = "observe_or_report_unverified"
                )
            }
        }

        val evidence = extractL3ToolEvidence(effectiveSpec, goalText, toolEvidenceSummaries)
        return AgentGoalCompletionJudge.evaluate(
            AgentGoalJudgeInput(
                goal = effectiveSpec,
                evidence = evidence,
                identityCurrent = true,
                goalCurrent = true,
                scopeMatches = true,
                proofFresh = evidence.isNotEmpty(),
                cancelled = false,
                pendingSteer = false,
                unknownEffect = false,
                unresolvedConflict = false,
                fallbackReason = "missing_l3_tool_evidence:${effectiveSpec.requiredFields.joinToString(",")}"
            )
        )
    }

    private fun extractL3ToolEvidence(
        spec: AgentGoalSpec,
        goalText: String,
        items: List<ToolResultEvidenceItem>
    ): List<AgentGoalEvidence> {
        val out = ArrayList<AgentGoalEvidence>()
        val succeeded = items.filter {
            it.status.equals("SUCCEEDED", ignoreCase = true) &&
                it.invocationId.isNotBlank() &&
                it.toolKey.isNotBlank()
        }
        for ((idx, item) in succeeded.withIndex()) {
            val summary = item.summary.trim()
            if (summary.isEmpty()) continue
            val lower = summary.lowercase(Locale.ROOT)
            val sourceRef = "tool:${item.toolKey}/${item.invocationId}"
            val id = "ev-l3-$idx"
            when (item.toolKey) {
                "device.status" -> {
                    when (spec.subject) {
                        "device.storage" -> {
                            val requireFreeLabel = spec.acceptance != "storage_summary"
                            val hasStorageValue = STORAGE_FREE_BYTES_REGEX.containsMatchIn(summary) ||
                                (STORAGE_SUMMARY_REGEX.containsMatchIn(summary) &&
                                    (!requireFreeLabel || STORAGE_FREE_MARKER_REGEX.containsMatchIn(summary)))
                            if (hasStorageValue) {
                                out += AgentGoalEvidence(
                                    evidenceId = id,
                                    goalVersion = spec.goalVersion,
                                    subject = spec.subject,
                                    field = "free_space",
                                    typedValue = summary.take(200),
                                    sourceKind = AgentEvidenceSourceKind.TOOL_RESULT,
                                    sourceRef = sourceRef,
                                    observedAtMillis = idx.toLong() + 1L
                                )
                            }
                        }
                        "device.battery_level" -> if (summary.contains('%') || lower.contains("battery") || summary.contains("电量")) {
                            out += AgentGoalEvidence(
                                evidenceId = id,
                                goalVersion = spec.goalVersion,
                                subject = spec.subject,
                                field = spec.requiredFields.firstOrNull() ?: "percent",
                                typedValue = summary.take(200),
                                sourceKind = AgentEvidenceSourceKind.TOOL_RESULT,
                                sourceRef = sourceRef,
                                observedAtMillis = idx.toLong() + 1L
                            )
                        }
                        "task.requested_fact" -> if (lower.contains("battery") || summary.contains("电量") ||
                            STORAGE_SUMMARY_REGEX.containsMatchIn(summary)
                        ) {
                            val g = goalText.lowercase(Locale.ROOT)
                            val matchesBattery = g.contains("battery") || g.contains("电量") || g.contains("充电")
                            val matchesStorage = g.contains("storage") || g.contains("存储") || g.contains("空间")
                            if (matchesBattery || matchesStorage) {
                                out += AgentGoalEvidence(
                                    evidenceId = id,
                                    goalVersion = spec.goalVersion,
                                    subject = spec.subject,
                                    field = spec.requiredFields.firstOrNull() ?: "verified_extraction",
                                    typedValue = summary.take(200),
                                    sourceKind = AgentEvidenceSourceKind.TOOL_RESULT,
                                    sourceRef = sourceRef,
                                    observedAtMillis = idx.toLong() + 1L
                                )
                            }
                        }
                    }
                }

                "workspace.read_text", "workspace.list" -> {
                    if (isWorkspaceGoal(goalText) && !isBareStatusAck(summary)) {
                        out += AgentGoalEvidence(
                            evidenceId = id,
                            goalVersion = spec.goalVersion,
                            subject = spec.subject,
                            field = spec.requiredFields.firstOrNull() ?: "verified_extraction",
                            typedValue = summary.take(200),
                            sourceKind = AgentEvidenceSourceKind.TOOL_RESULT,
                            sourceRef = sourceRef,
                            observedAtMillis = idx.toLong() + 1L
                        )
                    }
                }

                "device.screen", "device.virtual_screen" -> {
                    if (looksLikeFailureOrAmbiguity(lower) || isBareStatusAck(summary)) continue
                    val looksHome = SETTINGS_HOME_MARKERS.any { lower.contains(it) } &&
                        (lower.contains("wlan") || summary.contains("蓝牙"))
                    when (spec.subject) {
                        "app.window" -> if (spec.kind == AgentGoalKind.OPEN &&
                            (lower.contains("launch") || lower.contains("opened") || lower.contains("foreground") ||
                                lower.contains("com."))
                        ) {
                            out += AgentGoalEvidence(
                                id, spec.goalVersion, spec.subject, "active_package",
                                summary.take(160), AgentEvidenceSourceKind.WINDOW_STATE, sourceRef, idx.toLong() + 1L
                            )
                        }
                        "settings.battery" -> if (!looksHome && (summary.contains("省电与电池") ||
                                summary.contains("电池与性能") || summary.contains("剩余电量") ||
                                lower.contains("battery usage"))
                        ) {
                            out += AgentGoalEvidence(
                                id, spec.goalVersion, spec.subject, "battery_page_visible",
                                summary.take(160), AgentEvidenceSourceKind.WINDOW_STATE, sourceRef, idx.toLong() + 1L
                            )
                        }
                        "bluetooth.adapter", "device.hotspot", "display.dark_mode" -> {
                            val explicitBool = parseExplicitBooleanFromSummary(summary, looksHome)
                            if (explicitBool != null) {
                                out += AgentGoalEvidence(
                                    id, spec.goalVersion, spec.subject, "enabled",
                                    explicitBool, AgentEvidenceSourceKind.TOOL_RESULT, sourceRef, idx.toLong() + 1L
                                )
                            }
                        }
                        "apps.installed" -> if (!looksHome && !isSearchOnlySummary(summary) && summary.length >= 16) {
                            out += AgentGoalEvidence(
                                id, spec.goalVersion, spec.subject, "rows",
                                summary.take(200), AgentEvidenceSourceKind.TOOL_RESULT, sourceRef, idx.toLong() + 1L
                            )
                        }
                        "device.battery" -> if (summary.contains('%') || summary.contains("限制") || summary.contains("暂无")) {
                            out += AgentGoalEvidence(
                                id, spec.goalVersion, spec.subject, "usage_ranking",
                                summary.take(200), AgentEvidenceSourceKind.TOOL_RESULT, sourceRef, idx.toLong() + 1L
                            )
                        }
                        "device.storage" -> {
                            val requireFreeLabel = spec.acceptance != "storage_summary"
                            val hasStorageValue = STORAGE_SUMMARY_REGEX.containsMatchIn(summary) &&
                                (!requireFreeLabel || STORAGE_FREE_MARKER_REGEX.containsMatchIn(summary))
                            if (!looksHome && hasStorageValue) {
                                out += AgentGoalEvidence(
                                    id, spec.goalVersion, spec.subject, "free_space",
                                    summary.take(200), AgentEvidenceSourceKind.TOOL_RESULT, sourceRef, idx.toLong() + 1L
                                )
                            }
                        }
                        "sound.media_volume" -> if ((summary.contains("音量") || lower.contains("volume")) &&
                            (summary.any(Char::isDigit) || lower.contains("val="))
                        ) {
                            out += AgentGoalEvidence(
                                id, spec.goalVersion, spec.subject, "value",
                                summary.take(200), AgentEvidenceSourceKind.TOOL_RESULT, sourceRef, idx.toLong() + 1L
                            )
                        }
                        "display.refresh_rate" -> if (!looksHome && HZ_REGEX.containsMatchIn(summary)) {
                            out += AgentGoalEvidence(
                                id, spec.goalVersion, spec.subject, "value",
                                summary.take(200), AgentEvidenceSourceKind.TOOL_RESULT, sourceRef, idx.toLong() + 1L
                            )
                        }
                        "display.font_size" -> if (!looksHome && (summary.contains("字体") || summary.contains("字号") ||
                                summary.contains("显示大小") || lower.contains("font size") || lower.contains("display size"))
                        ) {
                            out += AgentGoalEvidence(
                                id, spec.goalVersion, spec.subject, "label",
                                summary.take(200), AgentEvidenceSourceKind.TOOL_RESULT, sourceRef, idx.toLong() + 1L
                            )
                        }
                        "device.about" -> if (!looksHome && isExplicitAndroidVersionLine(summary)) {
                            out += AgentGoalEvidence(
                                id, spec.goalVersion, spec.subject, "android_version",
                                summary.take(200), AgentEvidenceSourceKind.TOOL_RESULT, sourceRef, idx.toLong() + 1L
                            )
                        }
                        "device.battery_mode" -> if (!looksHome && !summary.contains('%') && isConcreteBatteryMode(summary)) {
                            out += AgentGoalEvidence(
                                id, spec.goalVersion, spec.subject, "mode_label",
                                summary.take(200), AgentEvidenceSourceKind.TOOL_RESULT, sourceRef, idx.toLong() + 1L
                            )
                        }
                        "screen.current" -> if (summary.isNotBlank()) {
                            out += AgentGoalEvidence(
                                id, spec.goalVersion, spec.subject, "summary",
                                summary.take(200), AgentEvidenceSourceKind.NODE_LIST, sourceRef, idx.toLong() + 1L
                            )
                        }
                        else -> {
                            val extendedL3 = extractExtendedL3ToolEvidence(
                                spec = spec,
                                id = id,
                                summary = summary,
                                lower = lower,
                                looksHome = looksHome,
                                sourceRef = sourceRef,
                                observedAtMillis = idx.toLong() + 1L
                            )
                            if (extendedL3 != null) {
                                out += extendedL3
                            } else if (spec.subject == "task.requested_fact" && !looksHome && summary.length >= 10 && !isActionOnlyScreenAck(lower)) {
                                out += AgentGoalEvidence(
                                    id, spec.goalVersion, spec.subject,
                                    spec.requiredFields.firstOrNull() ?: "verified_extraction",
                                    summary.take(200), AgentEvidenceSourceKind.TOOL_RESULT, sourceRef, idx.toLong() + 1L
                                )
                            }
                        }
                    }
                }
            }
        }
        return out
    }

    private fun extractStorageEvidenceValue(
        nodes: List<A11yNode>,
        extractedEvidence: List<String>,
        isHome: Boolean,
        requireFreeLabel: Boolean
    ): Pair<String, Int>? {
        val fromExtract = extractedEvidence.firstOrNull { line ->
            STORAGE_SUMMARY_REGEX.containsMatchIn(line) &&
                (!requireFreeLabel || STORAGE_FREE_MARKER_REGEX.containsMatchIn(line))
        }
        if (!fromExtract.isNullOrBlank()) return fromExtract to -1
        if (isHome || nodes.isEmpty()) return null

        val direct = nodes.firstOrNull { n ->
            val lbl = labelOf(n)
            STORAGE_SUMMARY_REGEX.containsMatchIn(lbl) && if (requireFreeLabel) {
                STORAGE_FREE_MARKER_REGEX.containsMatchIn(lbl)
            } else {
                lbl.contains('/') || lbl.contains("存储") || lbl.contains("可用") || lbl.contains("storage", true)
            }
        }
        if (direct != null) return labelOf(direct) to direct.index

        // Support split-node storage rows (e.g. label "可用空间" + sibling "14.1 GB"), never
        // pairing with bare used/total strings like "241.9GB/256GB".
        if (requireFreeLabel) {
            val markerNodes = nodes.filter { n ->
                val lbl = labelOf(n)
                STORAGE_FREE_MARKER_REGEX.containsMatchIn(lbl) &&
                    !lbl.contains("存储空间") && !STORAGE_SUMMARY_REGEX.containsMatchIn(lbl)
            }
            for (marker in markerNodes) {
                val valNode = nodes.firstOrNull { v ->
                    val vl = labelOf(v)
                    v.index != marker.index &&
                        kotlin.math.abs(v.rect.y - marker.rect.y) <= 120 &&
                        STORAGE_SUMMARY_REGEX.containsMatchIn(vl) &&
                        !BARE_USED_TOTAL_REGEX.containsMatchIn(vl)
                }
                if (valNode != null) {
                    return "${labelOf(marker)} ${labelOf(valNode)}" to valNode.index
                }
            }
        }
        return null
    }

    /**
     * Strict domain extractors for secondary settings and app surfaces. Returns `null` when
     * [spec.subject] is not one of the extended domains, or an empty list when unmatched/rejected.
     */
    private fun extractExtendedDomainEvidence(
        spec: AgentGoalSpec,
        nodes: List<A11yNode>,
        extractedEvidence: List<String>,
        isHome: Boolean,
        sourcePrefix: String,
        observedAtMillis: Long
    ): List<AgentGoalEvidence>? {
        val field = spec.requiredFields.firstOrNull() ?: return null
        fun single(
            id: String,
            value: String,
            kind: AgentEvidenceSourceKind = AgentEvidenceSourceKind.NODE_LIST,
            refSuffix: String = "extract",
            redacted: Boolean = false
        ): List<AgentGoalEvidence> = listOf(
            AgentGoalEvidence(
                evidenceId = id,
                goalVersion = spec.goalVersion,
                subject = spec.subject,
                field = field,
                typedValue = value.take(200),
                sourceKind = kind,
                sourceRef = "$sourcePrefix/$refSuffix",
                observedAtMillis = observedAtMillis,
                redacted = redacted
            )
        )

        return when (spec.subject) {
            "device.backup" -> {
                if (isHome) return emptyList()
                val isAboutOverview = isAboutDeviceOverview(nodes)
                val backupNodes = nodes.filter { isBackupStatusLine(labelOf(it)) }
                val backupNode = backupNodes.firstOrNull { isExplicitBackupTimestampOrState(labelOf(it)) }
                    ?: backupNodes.firstOrNull()
                val backupLine = if (backupNode == null && !isAboutOverview) {
                    extractedEvidence.firstOrNull(::isBackupStatusLine)
                } else {
                    null
                }
                when {
                    backupNode != null -> single(
                        "ev-backup-status",
                        (listOf(backupNode) + backupNodes.filterNot { it.index == backupNode.index })
                            .map(::labelOf).distinct().take(3).joinToString(" | "),
                        refSuffix = "r${backupNode.index}"
                    )
                    backupLine != null -> single("ev-backup-status", backupLine)
                    else -> emptyList()
                }
            }

            "input.active_keyboard" -> {
                if (isHome) return emptyList()
                val hasStylus = nodes.any { isStylusOnlyLine(labelOf(it)) } ||
                    extractedEvidence.any(::isStylusOnlyLine)
                val explicitImeNodes = nodes.filter { isExplicitImeCue(labelOf(it)) }
                val imeNodes = if (explicitImeNodes.isNotEmpty() || hasStylus) {
                    explicitImeNodes
                } else {
                    nodes.filter { isImeRowCue(labelOf(it)) }
                }
                if (imeNodes.isNotEmpty()) {
                    val primary = imeNodes.first()
                    val rowValues = nodes.filter { v ->
                        val vl = labelOf(v)
                        vl.isNotBlank() &&
                            !isStylusOnlyLine(vl) &&
                            kotlin.math.abs(v.rect.y - primary.rect.y) <= 120 &&
                            (v.index == primary.index || isImeRowCue(vl) || !isChromeOrTabOnly(vl))
                    }.map { n ->
                        val lbl = labelOf(n)
                        val st = n.stateDescription?.trim().orEmpty()
                        if (st.isNotEmpty() && !lbl.contains(st)) "$lbl ($st)" else lbl
                    }.distinct().take(4)
                    val extraIme = imeNodes.drop(1).map(::labelOf).filterNot { it in rowValues }.take(3)
                    single(
                        "ev-active-ime",
                        (rowValues + extraIme).joinToString(" | "),
                        kind = AgentEvidenceSourceKind.NODE_PROPERTY,
                        refSuffix = "r${primary.index}"
                    )
                } else {
                    val imeLine = extractedEvidence.firstOrNull { line ->
                        if (hasStylus) isExplicitImeCue(line) else isImeRowCue(line)
                    }
                    if (imeLine != null) single("ev-active-ime", imeLine) else emptyList()
                }
            }

            "system.developer_usb_debugging" -> {
                if (isHome || nodes.isEmpty()) return emptyList()
                val sw = nodes.firstOrNull { n ->
                    val lbl = labelOf(n).lowercase(Locale.ROOT)
                    isUsbDebuggingLabel(lbl) && n.checkable == true
                } ?: com.muyuchat.mca.agent.tools.AgentScreenTargetResolver.findUniqueRowSiblingControl(
                    rowLabel = "USB 调试",
                    nodes = nodes,
                    requireCheckable = true
                ) ?: com.muyuchat.mca.agent.tools.AgentScreenTargetResolver.findUniqueRowSiblingControl(
                    rowLabel = "USB调试",
                    nodes = nodes,
                    requireCheckable = true
                ) ?: com.muyuchat.mca.agent.tools.AgentScreenTargetResolver.findUniqueRowSiblingControl(
                    rowLabel = "USB debugging",
                    nodes = nodes,
                    requireCheckable = true
                )
                if (sw != null) {
                    single(
                        "ev-usb-debugging",
                        sw.checked.toString(),
                        kind = AgentEvidenceSourceKind.NODE_PROPERTY,
                        refSuffix = "r${sw.index}"
                    )
                } else {
                    emptyList()
                }
            }

            "device.wifi_connected" -> {
                if (isHome) return emptyList()
                val hasHeader = nodes.any { isWifiLabel(labelOf(it)) }
                if (!hasHeader) return emptyList()
                val sw = nodes.firstOrNull { n ->
                    (isWifiLabel(labelOf(n)) || n.cls.contains("Switch", true)) && n.checkable == true
                } ?: com.muyuchat.mca.agent.tools.AgentScreenTargetResolver.findUniqueRowSiblingControl(
                    rowLabel = "WLAN",
                    nodes = nodes,
                    requireCheckable = true
                ) ?: com.muyuchat.mca.agent.tools.AgentScreenTargetResolver.findUniqueRowSiblingControl(
                    rowLabel = "Wi-Fi",
                    nodes = nodes,
                    requireCheckable = true
                )
                val connStatus = extractRedactedWifiConnectionStatus(nodes.map(::labelOf))
                val parts = ArrayList<String>(2)
                if (sw != null) parts += if (sw.checked) "wifi=on" else "wifi=off"
                if (connStatus != null) parts += "status=$connStatus"
                if (parts.isEmpty()) {
                    emptyList()
                } else {
                    single(
                        "ev-wifi-status",
                        parts.joinToString(", "),
                        kind = AgentEvidenceSourceKind.NODE_PROPERTY,
                        refSuffix = if (sw != null) "r${sw.index}" else "wifi_status",
                        redacted = true
                    )
                }
            }

            "display.brightness" -> {
                if (isHome) return emptyList()
                val optNodes = nodes.filter(::isBrightnessOptionNode)
                if (optNodes.isNotEmpty()) {
                    val formatted = ArrayList<String>(4)
                    for (n in optNodes.take(4)) {
                        val lbl = labelOf(n)
                        val detail = when {
                            n.rangeCurrent != null -> {
                                val max = n.rangeMax
                                if (max != null && max.isFinite()) "${formatNum(n.rangeCurrent!!)}/${formatNum(max)}"
                                else formatNum(n.rangeCurrent!!)
                            }
                            n.checkable == true -> n.checked.toString()
                            !n.stateDescription.isNullOrBlank() -> n.stateDescription!!.trim()
                            else -> ""
                        }
                        formatted += when {
                            lbl.isNotEmpty() && detail.isNotEmpty() -> "$lbl=$detail"
                            lbl.isNotEmpty() -> lbl
                            else -> "brightness=$detail"
                        }
                    }
                    if (optNodes.none { it.rangeCurrent != null }) {
                        val bLabel = optNodes.firstOrNull { labelOf(it).contains("亮度") || labelOf(it).contains("brightness", true) }
                        val slider = bLabel?.let { lblNode ->
                            nodes.firstOrNull { s ->
                                s.rangeCurrent != null &&
                                    (s.cls.contains("SeekBar", true) || s.role.equals("slider", true)) &&
                                    kotlin.math.abs(s.rect.y - lblNode.rect.y) <= 160
                            }
                        }
                        if (slider?.rangeCurrent != null) {
                            val max = slider.rangeMax
                            val valStr = if (max != null && max.isFinite()) "${formatNum(slider.rangeCurrent!!)}/${formatNum(max)}"
                            else formatNum(slider.rangeCurrent!!)
                            formatted += "slider=$valStr"
                        }
                    }
                    single(
                        "ev-brightness",
                        formatted.distinct().joinToString(" | "),
                        kind = AgentEvidenceSourceKind.NODE_PROPERTY,
                        refSuffix = "r${optNodes.first().index}"
                    )
                } else {
                    val line = extractedEvidence.firstOrNull { isBrightnessOptionText(it) }
                    if (line != null) single("ev-brightness", line) else emptyList()
                }
            }

            "sound.ringtone" -> {
                if (isHome) return emptyList()
                val match = extractRingtoneNodeValue(nodes)
                    ?: extractedEvidence.firstOrNull(::isRingtoneLineWithValue)?.let { it to -1 }
                if (match != null) {
                    single(
                        "ev-ringtone",
                        match.first,
                        kind = AgentEvidenceSourceKind.NODE_PROPERTY,
                        refSuffix = if (match.second >= 0) "r${match.second}" else "extract"
                    )
                } else {
                    emptyList()
                }
            }

            "notifications.rules" -> {
                if (isHome) return emptyList()
                val ruleNodes = nodes.filter { isNotificationRuleLine(labelOf(it)) }
                if (ruleNodes.isNotEmpty()) {
                    single(
                        "ev-notification-rules",
                        ruleNodes.map(::labelOf).distinct().take(6).joinToString(" | "),
                        refSuffix = "r${ruleNodes.first().index}"
                    )
                } else {
                    val ruleLines = extractedEvidence.filter(::isNotificationRuleLine).take(6)
                    if (ruleLines.isNotEmpty()) single("ev-notification-rules", ruleLines.joinToString(" | "))
                    else emptyList()
                }
            }

            "accessibility.services" -> {
                if (isHome) return emptyList()
                val accNodes = nodes.filter { isAccessibilityControlLine(labelOf(it)) }
                if (accNodes.isNotEmpty()) {
                    single(
                        "ev-accessibility",
                        accNodes.map(::labelOf).distinct().take(6).joinToString(" | "),
                        refSuffix = "r${accNodes.first().index}"
                    )
                } else {
                    val accLines = extractedEvidence.filter(::isAccessibilityControlLine).take(6)
                    if (accLines.isNotEmpty()) single("ev-accessibility", accLines.joinToString(" | "))
                    else emptyList()
                }
            }

            "device.dnd" -> {
                if (isHome) return emptyList()
                val hasDnd = nodes.any { isDndLabel(labelOf(it)) } || extractedEvidence.any(::isDndLabel)
                if (!hasDnd) return emptyList()
                val sw = nodes.firstOrNull { n -> isDndLabel(labelOf(n)) && n.checkable == true }
                    ?: com.muyuchat.mca.agent.tools.AgentScreenTargetResolver.findUniqueRowSiblingControl(
                        rowLabel = "勿扰模式",
                        nodes = nodes,
                        requireCheckable = true
                    )
                    ?: com.muyuchat.mca.agent.tools.AgentScreenTargetResolver.findUniqueRowSiblingControl(
                        rowLabel = "Do Not Disturb",
                        nodes = nodes,
                        requireCheckable = true
                    )
                val statusNodes = nodes.filter { isDndScheduleOrStatusLine(labelOf(it)) }
                val statusLine = if (statusNodes.isEmpty()) {
                    extractedEvidence.firstOrNull(::isDndScheduleOrStatusLine)
                } else {
                    null
                }
                val parts = ArrayList<String>(4)
                if (sw != null) parts += "enabled=${sw.checked}"
                parts += statusNodes.map(::labelOf).distinct().take(3)
                if (statusLine != null) parts += statusLine
                if (parts.isEmpty()) {
                    emptyList()
                } else {
                    single(
                        "ev-dnd-status",
                        parts.joinToString(" | "),
                        kind = if (sw != null) AgentEvidenceSourceKind.NODE_PROPERTY else AgentEvidenceSourceKind.NODE_LIST,
                        refSuffix = when {
                            sw != null -> "r${sw.index}"
                            statusNodes.isNotEmpty() -> "r${statusNodes.first().index}"
                            else -> "extract"
                        }
                    )
                }
            }

            "device.privacy_dashboard" -> {
                if (isHome) return emptyList()
                val allLabels = nodes.map(::labelOf).ifEmpty { extractedEvidence }
                val hasHistory = allLabels.any(::isPrivacyHistoryLine)
                val categoryIndices = nodes.indices.filter { isPrivacyCategoryLabel(labelOf(nodes[it])) }
                val categoryLabels = allLabels.filter(::isPrivacyCategoryLabel).distinct()
                if (hasHistory || categoryLabels.size >= 2) {
                    val countRegex = Regex("""^\d+(?:\s*次)?$""")
                    val pairedItems = if (nodes.isNotEmpty() && categoryIndices.isNotEmpty()) {
                        val seenCat = LinkedHashSet<String>()
                        val usedCountIdx = HashSet<Int>()
                        categoryIndices.mapNotNull { ci ->
                            val catNode = nodes[ci]
                            val catLabel = labelOf(catNode)
                            if (!seenCat.add(catLabel)) return@mapNotNull null
                            val countNode = nodes.withIndex().firstOrNull { (ni, cand) ->
                                if (ni == ci || ni in usedCountIdx) return@firstOrNull false
                                val t = labelOf(cand)
                                if (!countRegex.matches(t)) return@firstOrNull false
                                val b1 = catNode.rect
                                val b2 = cand.rect
                                val hasBounds = b1.w > 0 && b1.h > 0 && b2.w > 0 && b2.h > 0
                                if (hasBounds) {
                                    val belowSameCol = kotlin.math.abs(b2.x - b1.x) <= 160 &&
                                        (b2.y - (b1.y + b1.h)) in -10..180
                                    val sameRowRight = kotlin.math.abs(b2.y - b1.y) <= 60 &&
                                        (b2.x - (b1.x + b1.w)) in -10..260
                                    belowSameCol || sameRowRight
                                } else {
                                    ni == ci + 1
                                }
                            }
                            if (countNode != null) {
                                usedCountIdx += countNode.index
                                "$catLabel=${labelOf(countNode.value)}"
                            } else {
                                catLabel
                            }
                        }
                    } else {
                        val out = ArrayList<String>()
                        var idx = 0
                        while (idx < allLabels.size) {
                            val lbl = allLabels[idx]
                            if (isPrivacyCategoryLabel(lbl)) {
                                val next = allLabels.getOrNull(idx + 1)?.trim()
                                if (next != null && countRegex.matches(next)) {
                                    out += "$lbl=$next"
                                    idx += 2
                                    continue
                                }
                                out += lbl
                            }
                            idx += 1
                        }
                        out.distinct()
                    }
                    val items = (allLabels.filter(::isPrivacyHistoryLine).take(2) + pairedItems.take(5)).distinct()
                    val firstNode = nodes.firstOrNull { n ->
                        val lbl = labelOf(n)
                        isPrivacyHistoryLine(lbl) || isPrivacyCategoryLabel(lbl)
                    }
                    single(
                        "ev-privacy-dashboard",
                        items.joinToString(" | "),
                        refSuffix = if (firstNode != null) "r${firstNode.index}" else "extract"
                    )
                } else {
                    emptyList()
                }
            }

            "device.default_apps" -> {
                if (isHome) return emptyList()
                val hasHeader = nodes.any {
                    val l = labelOf(it).lowercase(Locale.ROOT)
                    l.contains("默认应用") || l.contains("default app")
                }
                val catNodes = nodes.filter { n ->
                    isDefaultAppEntryLine(labelOf(n)) ||
                        (hasHeader && !n.stateDescription.isNullOrBlank() && DEFAULT_APP_GENERIC_CAT_MARKERS.any { labelOf(n).contains(it, true) })
                }
                if (catNodes.isNotEmpty()) {
                    val values = catNodes.take(4).map { n ->
                        val lbl = labelOf(n)
                        val st = n.stateDescription?.trim().orEmpty()
                        if (st.isNotEmpty() && !lbl.contains(st)) "$lbl ($st)" else lbl
                    }
                    single("ev-default-apps", values.joinToString(" | "), refSuffix = "r${catNodes.first().index}")
                } else {
                    val catLines = extractedEvidence.filter(::isDefaultAppEntryLine).take(4)
                    if (catLines.isNotEmpty()) single("ev-default-apps", catLines.joinToString(" | "))
                    else emptyList()
                }
            }

            "display.sleep_timeout" -> {
                if (isHome) return emptyList()
                val sleepNodes = nodes.filter { isSleepTimeoutContext(labelOf(it)) }
                val direct = sleepNodes.firstOrNull { DURATION_REGEX.containsMatchIn(labelOf(it)) }
                val sibling = if (direct == null && sleepNodes.isNotEmpty()) {
                    nodes.firstOrNull { v ->
                        DURATION_REGEX.containsMatchIn(labelOf(v)) &&
                            sleepNodes.any { s -> kotlin.math.abs(s.rect.y - v.rect.y) <= 120 }
                    }
                } else {
                    null
                }
                val fromExtract = if (direct == null && sibling == null) {
                    val hasCtx = sleepNodes.isNotEmpty() || extractedEvidence.any(::isSleepTimeoutContext)
                    if (hasCtx) extractedEvidence.firstOrNull { DURATION_REGEX.containsMatchIn(it) } else null
                } else {
                    null
                }
                when {
                    direct != null -> single("ev-sleep-timeout", labelOf(direct), AgentEvidenceSourceKind.NODE_PROPERTY, "r${direct.index}")
                    sibling != null -> single("ev-sleep-timeout", labelOf(sibling), AgentEvidenceSourceKind.NODE_PROPERTY, "r${sibling.index}")
                    fromExtract != null -> single("ev-sleep-timeout", fromExtract)
                    else -> emptyList()
                }
            }

            "system.navigation" -> {
                if (isHome) return emptyList()
                val navNodes = nodes.filter { isNavigationModeLine(labelOf(it)) }
                val active = navNodes.firstOrNull { it.selected || (it.checkable == true && it.checked) }
                if (active != null) {
                    single("ev-navigation-mode", "${labelOf(active)} (selected)", AgentEvidenceSourceKind.NODE_PROPERTY, "r${active.index}")
                } else if (navNodes.isNotEmpty()) {
                    single("ev-navigation-mode", navNodes.map(::labelOf).distinct().take(4).joinToString(" | "), refSuffix = "r${navNodes.first().index}")
                } else {
                    val line = extractedEvidence.firstOrNull(::isNavigationModeLine)
                    if (line != null) single("ev-navigation-mode", line) else emptyList()
                }
            }

            "device.screen_time" -> {
                if (isHome) return emptyList()
                val allLabels = nodes.map(::labelOf).ifEmpty { extractedEvidence }
                val hasCtx = allLabels.any(::isScreenTimeContext)
                if (!hasCtx) return emptyList()
                val summaryNode = nodes.firstOrNull {
                    isScreenTimeSummaryLine(labelOf(it)) && labelOf(it).any(Char::isDigit)
                } ?: nodes.firstOrNull { isScreenTimeSummaryLine(labelOf(it)) }
                val summaryLine = if (summaryNode == null) {
                    extractedEvidence.firstOrNull { isScreenTimeSummaryLine(it) && it.any(Char::isDigit) }
                        ?: extractedEvidence.firstOrNull(::isScreenTimeSummaryLine)
                } else {
                    null
                }
                val ctxLabel = allLabels.firstOrNull(::isScreenTimeContext)
                when {
                    summaryNode != null -> {
                        val valLabel = labelOf(summaryNode)
                        val hasDayScope = valLabel.contains("今天") || valLabel.contains("今日") ||
                            valLabel.contains("today", ignoreCase = true)
                        val combined = if (!hasDayScope && ctxLabel != null && !valLabel.contains(ctxLabel) && valLabel.any(Char::isDigit)) {
                            "$ctxLabel | $valLabel"
                        } else {
                            valLabel
                        }
                        single("ev-screen-time", combined, refSuffix = "r${summaryNode.index}")
                    }
                    summaryLine != null -> single("ev-screen-time", summaryLine)
                    else -> emptyList()
                }
            }

            "device.vpn" -> {
                if (isHome) return emptyList()
                val hasHeader = nodes.any { VPN_WORD_REGEX.containsMatchIn(labelOf(it)) } ||
                    extractedEvidence.any { VPN_WORD_REGEX.containsMatchIn(it) }
                if (!hasHeader) return emptyList()
                val entryNode = nodes.firstOrNull { isVpnEntryOrEmptyLine(labelOf(it)) }
                val entryLine = if (entryNode == null) {
                    extractedEvidence.firstOrNull(::isVpnEntryOrEmptyLine)
                } else {
                    null
                }
                when {
                    entryNode != null -> single("ev-vpn-entries", labelOf(entryNode), refSuffix = "r${entryNode.index}")
                    entryLine != null -> single("ev-vpn-entries", entryLine)
                    else -> emptyList()
                }
            }

            "system.locale" -> {
                if (isHome) return emptyList()
                val localeNode = nodes.firstOrNull(::isLocaleSettingNode)
                val localeLine = if (localeNode == null) {
                    extractedEvidence.firstOrNull(::isLocaleSettingLine)
                } else {
                    null
                }
                when {
                    localeNode != null -> {
                        val lbl = labelOf(localeNode)
                        val st = localeNode.stateDescription?.trim().orEmpty()
                        val value = if (st.isNotEmpty() && !lbl.contains(st)) "$lbl ($st)" else lbl
                        single("ev-locale", value, AgentEvidenceSourceKind.NODE_PROPERTY, "r${localeNode.index}")
                    }
                    localeLine != null -> single("ev-locale", localeLine)
                    else -> emptyList()
                }
            }

            "clock.tab" -> {
                if (isHome) return emptyList()
                val selectedTab = nodes.firstOrNull { n ->
                    n.selected && CLOCK_TAB_LABEL_REGEX.containsMatchIn(labelOf(n))
                }
                if (selectedTab != null) {
                    single("ev-clock-tab", labelOf(selectedTab), AgentEvidenceSourceKind.NODE_PROPERTY, "r${selectedTab.index}")
                } else if (hasClockContentWithoutAppDetails(nodes.map(::labelOf).ifEmpty { extractedEvidence })) {
                    val activeLine = nodes.map(::labelOf).ifEmpty { extractedEvidence }
                        .firstOrNull(::isActiveClockContentLine)
                    if (activeLine != null) single("ev-clock-content", activeLine) else emptyList()
                } else {
                    emptyList()
                }
            }

            else -> null
        }
    }

    private fun extractExtendedL3ToolEvidence(
        spec: AgentGoalSpec,
        id: String,
        summary: String,
        lower: String,
        looksHome: Boolean,
        sourceRef: String,
        observedAtMillis: Long
    ): List<AgentGoalEvidence>? {
        val field = spec.requiredFields.firstOrNull() ?: return null
        fun single(value: String, redacted: Boolean = false): List<AgentGoalEvidence> = listOf(
            AgentGoalEvidence(
                evidenceId = id,
                goalVersion = spec.goalVersion,
                subject = spec.subject,
                field = field,
                typedValue = value.take(200),
                sourceKind = AgentEvidenceSourceKind.TOOL_RESULT,
                sourceRef = sourceRef,
                observedAtMillis = observedAtMillis,
                redacted = redacted
            )
        )
        return when (spec.subject) {
            "device.backup" -> if (!looksHome && isBackupStatusLine(summary) &&
                !isAboutDeviceOverviewText(lower)
            ) single(summary) else emptyList()

            "input.active_keyboard" -> {
                val lines = summary.lines()
                val hasStylus = isStylusOnlyLine(summary)
                val imeLine = lines.firstOrNull { line ->
                    if (hasStylus) isExplicitImeCue(line) else isImeRowCue(line)
                }
                if (!looksHome && imeLine != null) single(imeLine) else emptyList()
            }

            "system.developer_usb_debugging" -> {
                val boolVal = parseScopedBooleanFromSummary(
                    summary = summary,
                    looksHome = looksHome,
                    keywordMatches = ::isUsbDebuggingLabel
                )
                if (boolVal != null) single(boolVal) else emptyList()
            }

            "device.wifi_connected" -> {
                if (looksHome || !isWifiLabel(summary)) return emptyList()
                val boolVal = parseScopedBooleanFromSummary(summary, looksHome, ::isWifiLabel)
                val conn = extractRedactedWifiConnectionStatus(summary.lines())
                val parts = ArrayList<String>(2)
                if (boolVal != null) parts += if (boolVal == "true") "wifi=on" else "wifi=off"
                if (conn != null) parts += "status=$conn"
                if (parts.isNotEmpty()) single(parts.joinToString(", "), redacted = true) else emptyList()
            }

            "display.brightness" -> if (!looksHome && isBrightnessOptionText(summary)) single(summary) else emptyList()

            "sound.ringtone" -> if (!looksHome && isRingtoneLineWithValue(summary)) single(summary) else emptyList()

            "notifications.rules" -> if (!looksHome && isNotificationRuleLine(summary)) single(summary) else emptyList()

            "accessibility.services" -> if (!looksHome && isAccessibilityControlLine(summary)) single(summary) else emptyList()

            "device.dnd" -> {
                if (looksHome || !isDndLabel(summary)) return emptyList()
                val boolVal = parseScopedBooleanFromSummary(summary, looksHome, ::isDndLabel)
                val hasStatus = isDndScheduleOrStatusLine(summary)
                if (boolVal != null || hasStatus) single(summary) else emptyList()
            }

            "device.privacy_dashboard" -> {
                val lines = summary.lines().flatMap { it.split('|') }
                val hasHistory = isPrivacyHistoryLine(summary)
                val cats = lines.filter(::isPrivacyCategoryLabel).distinct()
                if (!looksHome && (hasHistory || cats.size >= 2)) single(summary) else emptyList()
            }

            "device.default_apps" -> if (!looksHome && isDefaultAppEntryLine(summary)) single(summary) else emptyList()

            "display.sleep_timeout" -> if (!looksHome && isSleepTimeoutContext(summary) &&
                DURATION_REGEX.containsMatchIn(summary)
            ) single(summary) else emptyList()

            "system.navigation" -> if (!looksHome && isNavigationModeLine(summary)) single(summary) else emptyList()

            "device.screen_time" -> if (!looksHome && isScreenTimeContext(summary) &&
                isScreenTimeSummaryLine(summary)
            ) single(summary) else emptyList()

            "device.vpn" -> if (!looksHome && VPN_WORD_REGEX.containsMatchIn(summary) &&
                isVpnEntryOrEmptyLine(summary)
            ) single(summary) else emptyList()

            "system.locale" -> if (!looksHome && isLocaleSettingLine(summary)) single(summary) else emptyList()

            "clock.tab" -> {
                val hasSelected = CLOCK_TAB_LABEL_REGEX.containsMatchIn(summary) &&
                    (lower.contains("selected=true") || lower.contains("selected\":true") || lower.contains("[selected]"))
                val hasContent = hasClockContentWithoutAppDetails(summary.lines())
                if (!looksHome && (hasSelected || hasContent)) single(summary) else emptyList()
            }

            else -> null
        }
    }

    private fun parseScopedBooleanFromSummary(
        summary: String,
        looksHome: Boolean,
        keywordMatches: (String) -> Boolean
    ): String? {
        if (looksHome) return null
        val segments = summary.split('\n', '|', ';')
        val target = segments.firstOrNull { keywordMatches(it.lowercase(Locale.ROOT)) } ?: return null
        return parseExplicitBooleanFromSummary(target, looksHome = false)
    }

    private fun isAboutDeviceOverview(nodes: List<A11yNode>): Boolean {
        val labels = nodes.map(::labelOf)
        val hasStorage = labels.any { it.contains("存储空间") || it.contains("storage", true) }
        val hasVer = labels.any {
            it.contains("OS版本") || it.contains("有新版本") || VERSION_VALUE_REGEX.containsMatchIn(it)
        }
        return hasStorage && hasVer
    }

    private fun isAboutDeviceOverviewText(lower: String): Boolean {
        val hasStorage = lower.contains("存储空间") || lower.contains("storage")
        val hasVer = lower.contains("os版本") || lower.contains("有新版本") || VERSION_VALUE_REGEX.containsMatchIn(lower)
        return hasStorage && hasVer
    }

    private fun isBackupStatusLine(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        val lower = t.lowercase(Locale.ROOT)
        if (lower == "备份与恢复" || lower == "backup & restore" || lower == "backup and restore" || lower == "备份") {
            return false
        }
        return BACKUP_STATUS_MARKERS.any { lower.contains(it) }
    }

    private fun isExplicitBackupTimestampOrState(text: String): Boolean {
        val lower = text.trim().lowercase(Locale.ROOT)
        return BACKUP_EXPLICIT_STATE_MARKERS.any { lower.contains(it) }
    }

    private fun isStylusOnlyLine(text: String): Boolean {
        val trimmed = text.trim()
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower == "手写笔与键盘") return false
        return STYLUS_ONLY_MARKERS.any { lower.contains(it) }
    }

    private fun isExplicitImeCue(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty() || isStylusOnlyLine(t)) return false
        if (t.length > 20 && (t.contains("手写") || t.contains("仅部分"))) return false
        return EXPLICIT_IME_NAME_OR_HEADER_REGEX.containsMatchIn(t)
    }

    private fun isImeRowCue(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty() || isStylusOnlyLine(t)) return false
        val lower = t.lowercase(Locale.ROOT)
        if (lower == "手写笔与键盘" || lower == "键盘" || lower == "keyboard") return false
        return IME_ROW_MARKERS.any { lower.contains(it) }
    }

    private fun isChromeOrTabOnly(text: String): Boolean {
        val lower = text.trim().lowercase(Locale.ROOT)
        return lower in CHROME_OR_TAB_LABELS
    }

    private fun isUsbDebuggingLabel(lower: String): Boolean =
        lower.contains("usb 调试") || lower.contains("usb调试") || lower.contains("usb debugging")

    private fun isWifiLabel(text: String): Boolean {
        val lower = text.lowercase(Locale.ROOT)
        return lower.contains("wlan") || lower.contains("wi-fi") || lower.contains("wifi")
    }

    private fun extractRedactedWifiConnectionStatus(lines: List<String>): String? {
        val joined = lines.joinToString(" ").lowercase(Locale.ROOT)
        return when {
            joined.contains("未连接") || joined.contains("not connected") ||
                joined.contains("disconnected") || joined.contains("已断开") -> "disconnected"
            joined.contains("已连接") || joined.contains("connected") -> "connected"
            else -> null
        }
    }

    private fun isBrightnessOptionNode(n: A11yNode): Boolean {
        val lbl = labelOf(n)
        val lower = lbl.lowercase(Locale.ROOT)
        if (lower == "显示与亮度" || lower == "display & brightness" || lower == "display") return false
        return BRIGHTNESS_OPTION_MARKERS.any { lower.contains(it) } ||
            ((lower.contains("亮度") || lower.contains("brightness")) &&
                (n.rangeCurrent != null || n.checkable == true || !n.stateDescription.isNullOrBlank()))
    }

    private fun isBrightnessOptionText(text: String): Boolean {
        val lower = text.trim().lowercase(Locale.ROOT)
        if (lower == "显示与亮度" || lower == "display & brightness" || lower == "display") return false
        return BRIGHTNESS_OPTION_MARKERS.any { lower.contains(it) }
    }

    private fun extractRingtoneNodeValue(nodes: List<A11yNode>): Pair<String, Int>? {
        val labelNodes = nodes.filter { RINGTONE_LABEL_REGEX.containsMatchIn(labelOf(it)) }
        for (n in labelNodes) {
            val lbl = labelOf(n)
            val state = n.stateDescription?.trim().orEmpty()
            if (state.isNotEmpty() && !lbl.contains(state)) {
                return "$lbl: $state" to n.index
            }
            if (isRingtoneLineWithValue(lbl)) {
                return lbl to n.index
            }
            val sibling = nodes.firstOrNull { v ->
                val vl = labelOf(v)
                v.index != n.index &&
                    vl.isNotEmpty() &&
                    kotlin.math.abs(v.rect.y - n.rect.y) <= 120 &&
                    !RINGTONE_LABEL_ONLY_REGEX.matches(vl.trim()) &&
                    !SOUND_OTHER_ROW_LABELS.any { vl.trim().equals(it, ignoreCase = true) } &&
                    !vl.contains("音量") && !vl.contains("volume", ignoreCase = true)
            }
            if (sibling != null) {
                return "$lbl: ${labelOf(sibling)}" to sibling.index
            }
        }
        return null
    }

    private fun isRingtoneLineWithValue(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty() || !RINGTONE_LABEL_REGEX.containsMatchIn(t)) return false
        if (RINGTONE_LABEL_ONLY_REGEX.matches(t)) return false
        val remainder = t.replace(RINGTONE_LABEL_REGEX, "")
            .replace(Regex("""[:：·=\-—\s()（）\[\]]+"""), "")
        return remainder.isNotEmpty()
    }

    private fun isNotificationRuleLine(text: String): Boolean {
        val lower = text.trim().lowercase(Locale.ROOT)
        if (lower == "通知与状态栏" || lower == "notifications & status bar") return false
        return NOTIFICATION_RULE_MARKERS.any { lower.contains(it) }
    }

    private fun isAccessibilityControlLine(text: String): Boolean {
        val lower = text.trim().lowercase(Locale.ROOT)
        if (lower == "辅助功能" || lower == "无障碍" || lower == "accessibility") return false
        return ACCESSIBILITY_CONTROL_MARKERS.any { lower.contains(it) }
    }

    private fun isDndLabel(text: String): Boolean {
        val lower = text.lowercase(Locale.ROOT)
        return lower.contains("勿扰") || lower.contains("do not disturb") || DND_WORD_REGEX.containsMatchIn(lower)
    }

    private fun isDndScheduleOrStatusLine(text: String): Boolean {
        val lower = text.trim().lowercase(Locale.ROOT)
        return DND_STATUS_MARKERS.any { lower.contains(it) }
    }

    private fun isPrivacyHistoryLine(text: String): Boolean {
        val lower = text.lowercase(Locale.ROOT)
        return PRIVACY_HISTORY_MARKERS.any { lower.contains(it) }
    }

    private fun isPrivacyCategoryLabel(text: String): Boolean {
        val lower = text.trim().lowercase(Locale.ROOT)
        if (lower.contains("存储空间")) return false
        return PRIVACY_CATEGORY_MARKERS.any { lower.contains(it) }
    }

    private fun isDefaultAppEntryLine(text: String): Boolean {
        val lower = text.trim().lowercase(Locale.ROOT)
        if (lower == "默认应用" || lower == "default apps" || lower == "default app") return false
        return DEFAULT_APP_ENTRY_MARKERS.any { lower.contains(it) }
    }

    private fun isSleepTimeoutContext(text: String): Boolean {
        val lower = text.lowercase(Locale.ROOT)
        return SLEEP_TIMEOUT_MARKERS.any { lower.contains(it) }
    }

    private fun isNavigationModeLine(text: String): Boolean {
        val lower = text.lowercase(Locale.ROOT)
        return NAVIGATION_MODE_MARKERS.any { lower.contains(it) }
    }

    private fun isScreenTimeContext(text: String): Boolean {
        val lower = text.lowercase(Locale.ROOT)
        return SCREEN_TIME_CONTEXT_MARKERS.any { lower.contains(it) }
    }

    private fun isScreenTimeSummaryLine(text: String): Boolean {
        val lower = text.trim().lowercase(Locale.ROOT)
        if (lower == "健康使用设备" || lower == "健康使用手机" || lower == "屏幕使用时间" ||
            lower == "屏幕时间" || lower == "digital wellbeing" || lower == "screen time"
        ) return false
        return DURATION_REGEX.containsMatchIn(lower) ||
            SCREEN_TIME_DAY_REGEX.containsMatchIn(lower)
    }

    private fun isVpnEntryOrEmptyLine(text: String): Boolean {
        val t = text.trim()
        val lower = t.lowercase(Locale.ROOT)
        if (lower == "vpn") return false
        if (t == "无") return true
        return VPN_ENTRY_OR_EMPTY_MARKERS.any { lower.contains(it) }
    }

    private fun isLocaleSettingNode(n: A11yNode): Boolean {
        val lbl = labelOf(n).trim()
        val st = n.stateDescription?.trim().orEmpty()
        val lower = lbl.lowercase(Locale.ROOT)
        if (lower in LOCALE_REJECT_ONLY_LABELS) return false
        if (isLocaleSettingLine(lbl)) return true
        return (lower.contains("语言") || lower.contains("language") || lower.contains("locale")) &&
            st.isNotEmpty() &&
            !st.contains("输入法") && !st.contains("键盘") && !st.contains("手写笔")
    }

    private fun isLocaleSettingLine(text: String): Boolean {
        val lower = text.trim().lowercase(Locale.ROOT)
        if (lower in LOCALE_REJECT_ONLY_LABELS) return false
        if (lower.contains("更多设置") && !LOCALE_VALUE_MARKERS.any { lower.contains(it) }) return false
        return LOCALE_VALUE_MARKERS.any { lower.contains(it) }
    }

    private fun hasClockContentWithoutAppDetails(lines: List<String>): Boolean {
        val joined = lines.joinToString(" ").lowercase(Locale.ROOT)
        val looksLikeAppDetails = joined.contains("应用信息") || joined.contains("app info") ||
            joined.contains("通知管理") || joined.contains("应用通知") || joined.contains("app notifications")
        if (looksLikeAppDetails) return false
        val hasClockCue = lines.any { CLOCK_TAB_LABEL_REGEX.containsMatchIn(it) }
        return hasClockCue && lines.any(::isActiveClockContentLine)
    }

    private fun isActiveClockContentLine(text: String): Boolean {
        val lower = text.trim().lowercase(Locale.ROOT)
        return CLOCK_TIME_REGEX.containsMatchIn(lower) || CLOCK_CONTENT_MARKERS.any { lower.contains(it) }
    }

    private fun parseExplicitBooleanFromSummary(summary: String, looksHome: Boolean): String? {
        if (looksHome) return null
        val lower = summary.lowercase(Locale.ROOT)
        return when {
            lower.contains("checked=true") || lower.contains("checked\":true") ||
                lower.contains("enabled=true") || lower.contains("enabled\":true") ||
                summary.contains("[ON]") || lower.contains("已开启") -> "true"
            lower.contains("checked=false") || lower.contains("checked\":false") ||
                lower.contains("enabled=false") || lower.contains("enabled\":false") ||
                summary.contains("[OFF]") || lower.contains("已关闭") -> "false"
            else -> null
        }
    }

    private fun hasActionOrDeviceOrWorkspaceIntent(goalText: String): Boolean {
        val g = goalText.trim().lowercase(Locale.ROOT)
        if (g.isEmpty()) return false
        return ACTION_OR_DEVICE_KEYWORDS.any { g.contains(it) }
    }

    private fun isOpenOnlyIntent(goalText: String): Boolean {
        val g = goalText.trim().lowercase(Locale.ROOT)
        val hasOpen = g.startsWith("open ") || g.startsWith("launch ") || g.startsWith("打开") || g.startsWith("启动")
        val hasInspectOrSub = listOf("inspect", "check", "read", "list", "status", "state", "查看", "检查", "读取", "状态", "开关", "多少", "哪个", "哪些")
            .any { g.contains(it) }
        return hasOpen && !hasInspectOrSub
    }

    private fun isWorkspaceGoal(goalText: String): Boolean {
        val g = goalText.lowercase(Locale.ROOT)
        return g.contains("workspace") || g.contains("工作区") || g.contains("文件") || g.contains("file")
    }

    private fun isBareStatusAck(summary: String): Boolean {
        val trimmed = summary.trim().lowercase(Locale.ROOT)
        return trimmed == "ok" || trimmed == "succeeded" || trimmed == "done" ||
            (trimmed.startsWith("{") && !trimmed.contains("text") && !trimmed.contains("data") &&
                !trimmed.contains("checked") && !trimmed.contains("storage") && !trimmed.contains("battery") &&
                trimmed.length <= 80)
    }

    private fun isActionOnlyScreenAck(lower: String): Boolean =
        lower == "tapped" || lower == "launched" || lower == "scrolled" ||
            lower.startsWith("tapped ") || lower.startsWith("launched ") || lower.startsWith("scrolled ") ||
            lower.startsWith("no exact control matched")

    private fun looksLikeFailureOrAmbiguity(lower: String): Boolean =
        lower.contains("target_ambiguous") || lower.contains("not found") ||
            lower.contains("failed") || lower.contains("ambiguous conflict")

    private fun isSearchOnlySummary(summary: String): Boolean {
        val lower = summary.lowercase(Locale.ROOT)
        return (lower.contains("搜索应用") || lower.contains("search apps")) &&
            summary.length < 40 && !summary.contains('\n')
    }

    private fun formatNum(value: Float): String =
        if (value == value.toInt().toFloat()) value.toInt().toString() else String.format(Locale.ROOT, "%.1f", value)

    /** True when the observation looks like the top-level Settings home screen or left sidebar. */
    fun isSettingsHome(nodes: List<A11yNode>): Boolean {
        if (nodes.isEmpty()) return false
        var hits = 0
        var hasWlan = false
        var hasBluetooth = false
        for (n in nodes) {
            val lbl = labelOf(n).lowercase(Locale.ROOT)
            if (SETTINGS_HOME_MARKERS.any { lbl.contains(it) }) hits += 1
            if (lbl.contains("wlan")) hasWlan = true
            if (lbl.contains("蓝牙") || lbl.contains("bluetooth")) hasBluetooth = true
        }
        return (hits >= 1 && (hasWlan || hasBluetooth)) || (hasWlan && hasBluetooth)
    }

    private fun labelOf(node: A11yNode): String = node.text.trim().ifEmpty { node.desc.trim() }

    private fun isConcreteBatteryMode(text: String): Boolean {
        val lower = text.trim().lowercase(Locale.ROOT)
        if (lower.isEmpty() || lower == "当前模式" || lower == "电池模式" || lower == "battery mode") return false
        return CONCRETE_BATTERY_MODES.any { lower.contains(it) }
    }

    private fun isExplicitAndroidVersionLine(text: String): Boolean {
        val trimmed = text.trim()
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower.isEmpty() || lower.contains("有新版本") || lower.contains("hyperos") || lower.contains("os版本") || lower.contains("os 版本")) {
            return false
        }
        val mentionsAndroid = lower.contains("android") || trimmed.contains("安卓")
        return mentionsAndroid && (VERSION_VALUE_REGEX.containsMatchIn(trimmed) || ANDROID_MAJOR_VERSION_REGEX.containsMatchIn(trimmed))
    }

    private val ANDROID_MAJOR_VERSION_REGEX = Regex(
        """(?:android|安卓)(?:\s*(?:version|版本)\s*[:：]?)?\s*\d{1,2}\b""",
        RegexOption.IGNORE_CASE
    )
    private val CONCRETE_BATTERY_MODES = listOf(
        "均衡模式", "省电模式", "超级省电", "性能模式", "智能省电", "极致模式",
        "balanced", "power saver", "battery saver", "performance", "ultra power"
    )
    private val HZ_REGEX = Regex("""(?<!\d)\d{2,3}\s*Hz(?![a-zA-Z0-9])""", RegexOption.IGNORE_CASE)
    private val STORAGE_SUMMARY_REGEX = Regex("""\d+(?:\.\d+)?\s*(?:TB|GB|MB|KB)""", RegexOption.IGNORE_CASE)
    private val STORAGE_FREE_MARKER_REGEX = Regex("""(?:可用|剩余|free|available)""", RegexOption.IGNORE_CASE)
    private val STORAGE_FREE_BYTES_REGEX = Regex("""(?:"?storageFreeBytes"?|"?availableBytes"?)\s*[:=]\s*\d+""", RegexOption.IGNORE_CASE)
    private val BARE_USED_TOTAL_REGEX = Regex("""^\s*\d+(?:\.\d+)?\s*(?:TB|GB|MB|KB)\s*/\s*\d+(?:\.\d+)?\s*(?:TB|GB|MB|KB)\s*$""", RegexOption.IGNORE_CASE)
    private val VERSION_VALUE_REGEX = Regex("""\d+(?:\.\d+)+""")
    private val DURATION_REGEX = Regex("""\d+\s*(?:秒钟?|分钟?|小时|(?:seconds?|minutes?|hours?|secs?|mins?|hrs?)\b)""", RegexOption.IGNORE_CASE)
    private val DND_WORD_REGEX = Regex("""\bdnd\b""", RegexOption.IGNORE_CASE)
    private val VPN_WORD_REGEX = Regex("""\bvpn\b""", RegexOption.IGNORE_CASE)
    private val CLOCK_WORD_REGEX = Regex("""\bclock\b|时钟""", RegexOption.IGNORE_CASE)
    private val CLOCK_TAB_LABEL_REGEX = Regex("""闹钟|时钟|世界时钟|秒表|计时器|alarm|clock|world clock|stopwatch|timer""", RegexOption.IGNORE_CASE)
    private val CLOCK_TIME_REGEX = Regex("""\b\d{1,2}:\d{2}(?::\d{2})?\b""")
    private val SCREEN_TIME_DAY_REGEX = Regex("""今天|今日|\btoday\b|\bmin\b|\bhr\b|\bmins\b|\bhrs\b|分钟|小时""", RegexOption.IGNORE_CASE)
    private val RINGTONE_LABEL_REGEX = Regex("""通知提醒|闹钟铃声|电话铃声|来电铃声|短信铃声|系统铃声|默认通知音|提示音|铃声|notification sound|alarm sound|ringtone_value|ringtone""", RegexOption.IGNORE_CASE)
    private val RINGTONE_LABEL_ONLY_REGEX = Regex("""^(?:通知提醒|闹钟铃声|电话铃声|来电铃声|短信铃声|系统铃声|默认通知音|提示音|铃声|notification sound|alarm sound|ringtone)$""", RegexOption.IGNORE_CASE)
    private val EXPLICIT_IME_NAME_OR_HEADER_REGEX = Regex("""当前输入法|默认输入法|管理输入法|输入法管理|安全键盘|输入法|input method|current keyboard|default keyboard|virtual keyboard|on-screen keyboard|gboard|sogou|搜狗|讯飞|百度输入法|iflytek|baidu ime""", RegexOption.IGNORE_CASE)

    private val BACKUP_STATUS_MARKERS = listOf(
        "云备份", "本地备份", "上次备份", "未备份", "暂无备份", "备份记录", "最近备份", "从未备份",
        "备份成功", "备份失败", "已备份", "last backup", "never backed up", "cloud backup",
        "local backup", "backup status", "no backup", "backed up"
    )
    private val BACKUP_EXPLICIT_STATE_MARKERS = listOf(
        "上次备份", "未备份", "暂无备份", "最近备份", "从未备份", "备份成功", "备份失败", "已备份",
        "last backup", "never backed up", "no backup", "backed up"
    )
    private val STYLUS_ONLY_MARKERS = listOf(
        "随手写", "息屏灵感速记", "还没有连接手写笔", "使用手写笔", "手写笔", "仅部分输入法", "触控笔", "stylus"
    )
    private val IME_ROW_MARKERS = listOf(
        "当前输入法", "默认输入法", "管理输入法", "输入法管理", "安全键盘", "输入法", "已启用",
        "input method", "current keyboard", "default keyboard", "virtual keyboard",
        "on-screen keyboard", "gboard", "sogou", "搜狗", "讯飞", "百度输入法", "iflytek", "baidu ime"
    )
    private val CHROME_OR_TAB_LABELS = setOf(
        "手写笔与键盘", "手写笔", "键盘", "keyboard", "stylus", "返回", "back", "更多", "more"
    )
    private val BRIGHTNESS_OPTION_MARKERS = listOf(
        "屏幕亮度", "自动调整亮度", "自动亮度", "亮度级别", "brightness level",
        "adaptive brightness", "auto-brightness", "auto brightness", "screen brightness", "brightness"
    )
    private val SOUND_OTHER_ROW_LABELS = listOf("音量", "volume", "铃声", "提示音", "振动", "vibrate", "静音", "silent")
    private val NOTIFICATION_RULE_MARKERS = listOf(
        "锁屏通知", "悬浮通知", "桌面角标", "通知管理", "通知设置", "横幅通知", "通知显示",
        "lock screen notifications", "floating notifications", "app badges", "notification history",
        "notification settings", "alert"
    )
    private val ACCESSIBILITY_CONTROL_MARKERS = listOf(
        "无障碍功能菜单", "已下载的应用", "“无障碍”按钮", "\"无障碍\"按钮", "无障碍快捷方式",
        "无障碍服务", "随选朗读", "talkback", "switch access", "downloaded apps",
        "accessibility menu", "accessibility shortcut", "accessibility button", "accessibility"
    )
    private val DND_STATUS_MARKERS = listOf(
        "定时开启", "自动规则", "定时", "schedule", "未启用", "已启用",
        "已开启", "已关闭", "not enabled", "enabled", "disabled"
    )
    private val PRIVACY_HISTORY_MARKERS = listOf(
        "近7天权限使用记录", "近7天", "权限使用记录", "隐私保护", "权限管理",
        "privacy dashboard", "permission usage", "past 24 hours", "past 7 days"
    )
    private val PRIVACY_CATEGORY_MARKERS = listOf(
        "位置", "麦克风", "相机", "location", "microphone", "camera",
        "通讯录", "contacts", "短信", "sms", "通话记录"
    )
    private val DEFAULT_APP_ENTRY_MARKERS = listOf(
        "默认浏览器", "默认桌面", "默认电话", "默认短信", "默认相机", "默认音乐", "默认图库", "默认拨号",
        "default browser", "browser app", "phone app", "sms app", "home app", "digital assistant", "launcher"
    )
    private val DEFAULT_APP_GENERIC_CAT_MARKERS = listOf("浏览器", "桌面", "电话", "短信", "相机", "音乐", "图库", "browser", "phone", "sms")
    private val SLEEP_TIMEOUT_MARKERS = listOf(
        "息屏", "锁屏时间", "自动锁屏", "休眠", "sleep", "screen timeout", "auto-lock", "screen off"
    )
    private val NAVIGATION_MODE_MARKERS = listOf(
        "手势", "全面屏手势", "经典导航键", "三键", "虚拟按键", "gesture", "3-button", "button navigation", "navigation bar"
    )
    private val SCREEN_TIME_CONTEXT_MARKERS = listOf(
        "健康使用", "屏幕时间", "屏幕使用时间", "使用时长", "digital wellbeing", "screen time"
    )
    private val VPN_ENTRY_OR_EMPTY_MARKERS = listOf(
        "未添加", "暂无", "未配置", "none", "no vpn", "no vpns",
        "添加 vpn", "添加vpn", "add vpn", "已连接", "未连接", "connected", "disconnected", "始终开启", "always-on"
    )
    private val LOCALE_REJECT_ONLY_LABELS = setOf(
        "更多设置", "more settings", "语言与输入法", "语言和输入法", "languages & input", "language & input", "语言", "language"
    )
    private val LOCALE_VALUE_MARKERS = listOf(
        "简体中文", "繁体中文", "中文", "english", "日本語", "한국어", "français", "deutsch", "español",
        "system language", "系统语言", "语言设置", "当前语言", "添加语言", "add a language", "add language", "locale"
    )
    private val CLOCK_CONTENT_MARKERS = listOf(
        "暂无闹钟", "no alarms", "倒计时", "响铃", "计时中", "已开启", "未开启", "remaining"
    )
    private val ACTION_OR_DEVICE_KEYWORDS = listOf(
        "open ", "launch ", "turn on", "turn off", "toggle ", "enable ", "disable ",
        "modify ", "change ", "delete ", "write file", "create file", "send ",
        "workspace", "settings", "battery", "storage", "bluetooth", "wifi", "wi-fi", "wlan",
        "hotspot", "tethering", "vpn", "dark mode", "brightness", "refresh rate", "font size",
        "display size", "media volume", "ringtone", "default app", "lock screen",
        "sleep timeout", "developer options", "backup", "accessibility", "notification",
        "permission", "privacy", "android version", "power saver", "do not disturb", "dnd",
        "clock", "alarm", "timer", "locale", "language", "keyboard", "input method", "usb debugging",
        "digital wellbeing", "screen time", "navigation", "read current screen",
        "打开", "启动", "开启", "关闭", "切换", "修改", "调整", "删除", "写入", "创建文件",
        "工作区", "文件", "设置", "电量", "电池", "存储", "蓝牙", "热点", "音量", "声音", "亮度",
        "刷新率", "字体", "字号", "深色", "通知", "通知提醒", "提示音", "权限", "隐私",
        "无障碍", "辅助功能", "开发者", "usb 调试", "usb调试", "备份", "铃声",
        "默认应用", "锁屏", "息屏", "休眠", "省电模式", "勿扰", "安卓版本", "闹钟", "计时器",
        "语言", "输入法", "键盘", "导航", "健康使用", "屏幕时间", "当前页", "屏幕"
    )
}
