package com.muyuchat.mca.agent.tools

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.AlarmClock
import android.provider.Settings
import java.util.Locale

/**
 * Starts another app or standard Android settings page by package id, system intent alias, or
 * visible launcher label.
 *
 * ## Why this is separate from the accessibility path
 *
 * Every other `device.screen` action needs the accessibility tree, because it has to find a control
 * and act on it. Launching an app needs none of that: Android already publishes a launch intent per
 * app and standard action intents for system settings/clock surfaces, so the reliable way is
 * `PackageManager`, not hunting a desktop icon.
 *
 * ## Matching order
 *
 * 1. exact system settings alias (`SETTINGS_ALIASES`) resolved via `Settings.ACTION_SETTINGS`;
 * 2. exact installed package id (`pm.getLaunchIntentForPackage`);
 * 3. standard Android SDK action intents (apps management aliases, clock/alarm/timer aliases via
 *    `AlarmClock`, or exact verbatim `Settings.*` / `Intent.ACTION_POWER_USAGE_SUMMARY` actions) —
 *    every candidate is verified via `pm.resolveActivity` before `startActivity`, with zero
 *    hardcoded OEM or Google package names;
 * 4. launchable apps (`MAIN` + `LAUNCHER`), matched by label (`exact` then `contains`); for
 *    clock/alarm/timer aliases that could not resolve via `AlarmClock`, also checks launcher labels
 *    `"时钟"` and `"Clock"`.
 */
internal fun launchAppOnDevice(context: Context, target: String): AgentScreenOutcome {
    val query = target.trim()
    if (query.isEmpty()) {
        return AgentScreenOutcome.Failed("launch 需要应用名称或包名")
    }
    val pm = context.packageManager
    val normalized = query.lowercase(Locale.ROOT)

    // 0) Direct system settings alias so localized/English "settings" always resolves reliably.
    if (normalized in SETTINGS_ALIASES) {
        tryStartIntents(
            context = context,
            pm = pm,
            candidates = listOf(Intent(Settings.ACTION_SETTINGS) to "设置")
        )?.let { return it }
    }

    // 1) Exact package id (preserves launching a real installed package verbatim, if present).
    pm.getLaunchIntentForPackage(query)?.let { intent ->
        if (canResolveActivity(pm, intent)) {
            return startLaunch(context, intent, query)
        }
    }

    // 2) Standard Android SDK system intents (no OEM/Google package allowlists).
    var fallbackLauncherLabels: List<String> = listOf(query)
    when {
        normalized in APP_MANAGEMENT_ALIASES -> {
            tryStartIntents(
                context = context,
                pm = pm,
                candidates = listOf(
                    Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS) to "应用管理",
                    Intent(Settings.ACTION_APPLICATION_SETTINGS) to "应用设置",
                    Intent(Settings.ACTION_SETTINGS) to "设置"
                )
            )?.let { return it }
        }

        normalized in TIMER_ALIASES -> {
            tryStartIntents(
                context = context,
                pm = pm,
                candidates = listOf(
                    Intent(AlarmClock.ACTION_SHOW_TIMERS) to "计时器",
                    Intent(AlarmClock.ACTION_SHOW_ALARMS) to "时钟（闹钟页）"
                )
            )?.let { return it }
            fallbackLauncherLabels = listOf(query, "时钟", "Clock")
        }

        normalized in CLOCK_ALARM_ALIASES -> {
            val clockLabel = if (normalized in ALARM_ONLY_ALIASES) "闹钟" else "时钟"
            tryStartIntents(
                context = context,
                pm = pm,
                candidates = listOf(Intent(AlarmClock.ACTION_SHOW_ALARMS) to clockLabel)
            )?.let { return it }
            fallbackLauncherLabels = listOf(query, "时钟", "Clock")
        }

        query in STANDARD_SETTINGS_SUBPAGE_ACTIONS -> {
            val (action, label) = STANDARD_SETTINGS_SUBPAGE_ACTIONS.getValue(query)
            return tryStartIntents(
                context = context,
                pm = pm,
                candidates = listOf(Intent(action) to label)
            ) ?: AgentScreenOutcome.Failed("找不到应用或系统页面 '$query'（当前设备未提供该系统 Intent）")
        }
    }

    // 3) Launchable apps, matched by label (exact across candidates first, then contains).
    val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val resolved = runCatching {
        pm.queryIntentActivities(launcherIntent, PackageManager.MATCH_ALL)
    }.getOrDefault(emptyList())
    if (resolved.isEmpty()) {
        return AgentScreenOutcome.Failed("这个设备上没有可启动的应用列表")
    }

    val labelled = resolved.mapNotNull { info ->
        val label = runCatching { info.loadLabel(pm).toString() }.getOrNull()
        if (label.isNullOrBlank()) null else Triple(label, info.activityInfo.packageName, info)
    }
    val dedupedLabels = fallbackLauncherLabels
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinctBy { it.lowercase(Locale.ROOT) }
    val match = findLauncherMatch(labelled, dedupedLabels)
        ?: return AgentScreenOutcome.Failed(
            "找不到应用 '$query'。可先用 read 看当前屏幕，或改用包名启动。"
        )

    val launch = pm.getLaunchIntentForPackage(match.second)
        ?.takeIf { canResolveActivity(pm, it) }
        ?: return AgentScreenOutcome.Failed("'${match.first}' 没有可启动的入口")
    return startLaunch(context, launch, match.first)
}

private fun findLauncherMatch(
    labelled: List<Triple<String, String, android.content.pm.ResolveInfo>>,
    candidates: List<String>
): Triple<String, String, android.content.pm.ResolveInfo>? {
    for (candidate in candidates) {
        labelled.firstOrNull { it.first.equals(candidate, ignoreCase = true) }?.let { return it }
    }
    for (candidate in candidates) {
        labelled.firstOrNull { it.first.contains(candidate, ignoreCase = true) }?.let { return it }
    }
    return null
}

private fun tryStartIntents(
    context: Context,
    pm: PackageManager,
    candidates: List<Pair<Intent, String>>
): AgentScreenOutcome? {
    var lastFailure: AgentScreenOutcome.Failed? = null
    for ((intent, label) in candidates) {
        if (!canResolveActivity(pm, intent)) continue
        val outcome = startLaunch(context, intent, label)
        if (outcome is AgentScreenOutcome.Observed) return outcome
        if (outcome is AgentScreenOutcome.Failed) lastFailure = outcome
    }
    return lastFailure
}

private fun canResolveActivity(pm: PackageManager, intent: Intent): Boolean {
    val flags = if (intent.component != null) 0 else PackageManager.MATCH_DEFAULT_ONLY
    return runCatching { pm.resolveActivity(intent, flags) != null }.getOrDefault(false)
}

private val SETTINGS_ALIASES = setOf(
    "settings",
    "system settings",
    "com.android.settings",
    "设置",
    "系统设置"
)

private val APP_MANAGEMENT_ALIASES = setOf(
    "app_management",
    "apps",
    "manage apps",
    "application settings",
    "installed apps",
    "应用管理",
    "应用设置"
)

private val TIMER_ALIASES = setOf(
    "timer",
    "计时器"
)

private val ALARM_ONLY_ALIASES = setOf(
    "alarm",
    "alarms",
    "闹钟"
)

private val CLOCK_ALARM_ALIASES = setOf(
    "clock",
    "com.android.clock",
    "alarm",
    "alarms",
    "时钟",
    "闹钟"
)

private val STANDARD_SETTINGS_SUBPAGE_ACTIONS: Map<String, Pair<String, String>> = mapOf(
    Settings.ACTION_WIFI_SETTINGS to (Settings.ACTION_WIFI_SETTINGS to "WLAN 设置"),
    Settings.ACTION_BLUETOOTH_SETTINGS to (Settings.ACTION_BLUETOOTH_SETTINGS to "蓝牙设置"),
    Settings.ACTION_DISPLAY_SETTINGS to (Settings.ACTION_DISPLAY_SETTINGS to "显示设置"),
    Settings.ACTION_SOUND_SETTINGS to (Settings.ACTION_SOUND_SETTINGS to "声音设置"),
    Intent.ACTION_POWER_USAGE_SUMMARY to (Intent.ACTION_POWER_USAGE_SUMMARY to "电池用量"),
    Settings.ACTION_INTERNAL_STORAGE_SETTINGS to (Settings.ACTION_INTERNAL_STORAGE_SETTINGS to "存储设置"),
    Settings.ACTION_ACCESSIBILITY_SETTINGS to (Settings.ACTION_ACCESSIBILITY_SETTINGS to "无障碍设置"),
    Settings.ACTION_LOCALE_SETTINGS to (Settings.ACTION_LOCALE_SETTINGS to "语言设置"),
    Settings.ACTION_DATE_SETTINGS to (Settings.ACTION_DATE_SETTINGS to "日期和时间设置"),
    Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS to (Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS to "开发者选项"),
    Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS to (Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS to "默认应用设置"),
    Settings.ACTION_INPUT_METHOD_SETTINGS to (Settings.ACTION_INPUT_METHOD_SETTINGS to "输入法设置"),
    Settings.ACTION_PRIVACY_SETTINGS to (Settings.ACTION_PRIVACY_SETTINGS to "隐私设置"),
    Settings.ACTION_VPN_SETTINGS to (Settings.ACTION_VPN_SETTINGS to "VPN 设置")
)

private fun startLaunch(context: Context, intent: Intent, label: String): AgentScreenOutcome {
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
    return runCatching { context.startActivity(intent) }.fold(
        onSuccess = { AgentScreenOutcome.Observed("已启动 $label") },
        onFailure = { error ->
            AgentScreenOutcome.Failed("启动 $label 失败：${error.message ?: error.javaClass.simpleName}")
        }
    )
}
