package com.muyuchat.mca.agent.tools

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/**
 * Starts another app on the phone by package id or by its visible name.
 *
 * ## Why this is separate from the accessibility path
 *
 * Every other `device.screen` action needs the accessibility tree, because it has to find a control
 * and act on it. Launching an app needs none of that: Android already publishes a launch intent per
 * app, so the reliable way is `PackageManager`, not hunting a desktop icon. On a real device the
 * agent burned a whole turn budget scrolling home-screen pages looking for an icon that was in the
 * app drawer — this is that failure's fix.
 *
 * ## Matching order
 *
 * 1. exact package id (`com.tencent.mobileqq`);
 * 2. exact launchable label, case-insensitive (`QQ`);
 * 3. launchable label containing the query (`QQ` → `QQ音乐` only when nothing matched exactly).
 *
 * Only apps that actually expose a launcher entry are considered, so this can never start a
 * background component that has no UI.
 */
internal fun launchAppOnDevice(context: Context, target: String): AgentScreenOutcome {
    val query = target.trim()
    if (query.isEmpty()) {
        return AgentScreenOutcome.Failed("launch 需要应用名称或包名")
    }
    val pm = context.packageManager

    // 1) Exact package id.
    pm.getLaunchIntentForPackage(query)?.let { intent ->
        return startLaunch(context, intent, query)
    }

    // 2) Launchable apps, matched by label.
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
    val match = labelled.firstOrNull { it.first.equals(query, ignoreCase = true) }
        ?: labelled.firstOrNull { it.first.contains(query, ignoreCase = true) }
        ?: return AgentScreenOutcome.Failed(
            "找不到应用 '$query'。可先用 read 看当前屏幕，或改用包名启动。"
        )

    val launch = pm.getLaunchIntentForPackage(match.second)
        ?: return AgentScreenOutcome.Failed("'${match.first}' 没有可启动的入口")
    return startLaunch(context, launch, match.first)
}

private fun startLaunch(context: Context, intent: Intent, label: String): AgentScreenOutcome {
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
    return runCatching { context.startActivity(intent) }.fold(
        onSuccess = { AgentScreenOutcome.Observed("已启动 $label") },
        onFailure = { error ->
            AgentScreenOutcome.Failed("启动 $label 失败：${error.message ?: error.javaClass.simpleName}")
        }
    )
}
