package com.muyuchat.feature.agent.workspace

import com.muyuchat.core.agent.contract.AgentModelLoadState
import com.muyuchat.core.agent.contract.AgentProtocolMode
import com.muyuchat.core.agent.contract.AgentRetryability
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Pure display formatting for the Agent workspace. No Android type, no locale-dependent test
 * assertions on the clock: dates are relative and times only appear in sanitized event details.
 */

private const val MINUTE_MILLIS = 60_000L
private const val HOUR_MILLIS = 3_600_000L
private const val DAY_MILLIS = 86_400_000L

/**
 * 相对时间的可信上界：一年。
 *
 * 超过它就不是"多久以前"，而是**时间戳本身不可信**（历史行用单调钟写入过）。
 * 此时 `relativeTimeOf` 返回 `unknown` bucket、`formatRelativeTime` 返回空串，
 * 都不显示成"20690 天前"。
 */
internal const val MAX_PLAUSIBLE_AGE_MILLIS: Long = 365L * DAY_MILLIS
private const val KIB = 1_024.0

/**
 * 相对时间的**结构化**版本：粒度 + 数值。
 *
 * 纯 Kotlin 层无法翻译（没有 `Context`），所以这里只给"几分钟前"这类事实，
 * 词与单位交给渲染层。`formatRelativeTime` 保留为中文兜底。
 */
data class AgentRelativeTime(val bucket: String, val value: Long)

internal fun relativeTimeOf(nowMillis: Long, thenMillis: Long): AgentRelativeTime {
    val delta = nowMillis - thenMillis
    // 历史脏时间戳（早期单调钟写入的行）会让 delta 变成几十年级别，
    // 真机上"刚刚/几分钟前"那一行会变成「20690 天前」。超过可信上界就按"未知"处理。
    if (delta > MAX_PLAUSIBLE_AGE_MILLIS) return AgentRelativeTime("unknown", 0L)
    return when {
        delta < MINUTE_MILLIS -> AgentRelativeTime("just_now", 0L)
        delta < HOUR_MILLIS -> AgentRelativeTime("minutes", delta / MINUTE_MILLIS)
        delta < DAY_MILLIS -> AgentRelativeTime("hours", delta / HOUR_MILLIS)
        else -> AgentRelativeTime("days", delta / DAY_MILLIS)
    }
}

internal fun formatRelativeTime(nowMillis: Long, thenMillis: Long): String {
    val delta = nowMillis - thenMillis
    // 与 relativeTimeOf 同一口径：荒谬的"年龄"不显示成天数。
    if (delta > MAX_PLAUSIBLE_AGE_MILLIS) return ""
    if (delta < MINUTE_MILLIS) return "刚刚"
    if (delta < HOUR_MILLIS) return "${delta / MINUTE_MILLIS} 分钟前"
    if (delta < DAY_MILLIS) return "${delta / HOUR_MILLIS} 小时前"
    return "${delta / DAY_MILLIS} 天前"
}

internal fun formatClockTime(millis: Long): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(millis))

internal fun formatBytes(bytes: Long): String {
    if (bytes < 1_024L) return "${bytes.coerceAtLeast(0L)} B"
    val kib = bytes / KIB
    if (kib < 1_024.0) return String.format(Locale.ROOT, "%.1f KB", kib)
    val mib = kib / KIB
    if (mib < 1_024.0) return String.format(Locale.ROOT, "%.1f MB", mib)
    return String.format(Locale.ROOT, "%.2f GB", mib / KIB)
}

/** Hashes are display-only; the full value is never claimed to be verified by the page. */
internal fun formatShortHash(hash: String?): String {
    val value = hash?.trim().orEmpty()
    if (value.isEmpty()) return "—"
    return if (value.length <= 16) value else value.take(12) + "…"
}

internal fun formatDurationShort(millis: Long): String {
    val totalSeconds = (millis.coerceAtLeast(0L) / 1_000L)
    if (totalSeconds < 60L) return "$totalSeconds 秒"
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    if (minutes < 60L) return "$minutes 分 $seconds 秒"
    return "${minutes / 60L} 时 ${minutes % 60L} 分"
}

internal fun protocolLabel(mode: AgentProtocolMode): String = when (mode) {
    AgentProtocolMode.NATIVE -> "原生协议"
    AgentProtocolMode.PROMPTED_V1 -> "提示词协议 V1"
    AgentProtocolMode.NONE -> "不支持 Agent 协议"
}

internal fun offlineLabel(availableOffline: Boolean): String =
    if (availableOffline) "离线可用" else "需要联网"

internal const val LOCAL_MODEL_SECTION_TITLE = "本地模型"
internal const val CLOUD_MODEL_SECTION_TITLE = "云端模型"
internal const val MODEL_LOADED_BADGE = "已加载"
internal const val MODEL_UNLOADED_BADGE = "未加载"
internal const val MODEL_UNLOADED_ACTION = "去聊天页加载"
internal const val MODEL_DIRECT_LOAD_ACTION = "直接加载"
internal const val MODEL_UNLOADED_SELECTION_REASON = "该模型已安装但未加载，不能开始任务。"
internal const val MODEL_OFFLINE_SELECTION_REASON = "当前离线，所选模型需要联网。"
internal const val CLOUD_PROTOCOL_UNSUPPORTED_REASON = "该协议暂不支持 Agent"

/**
 * Badge text for a local catalog entry. A loaded local model gets an explicit check badge instead of
 * silently looking identical to an unloaded entry; cloud entries have no local engine load state and
 * therefore no load badge.
 */
internal fun modelLoadBadge(loadState: AgentModelLoadState): String = when (loadState) {
    AgentModelLoadState.LOADED -> MODEL_LOADED_BADGE
    AgentModelLoadState.UNLOADED -> MODEL_UNLOADED_BADGE
}

internal fun modelUnloadedHint(modelDisplayName: String): String =
    "“$modelDisplayName”已安装但未加载，不能开始任务。请先去聊天页加载。"

/** Picker-specific wording: this surface offers both the direct load and the leave-tab path. */
internal fun modelUnloadedPickerHint(modelDisplayName: String): String =
    "“$modelDisplayName”已下载但未加载，不能开始任务。可直接加载，或去聊天页加载。"

/**
 * One-line explanation for an effective selection that cannot start. Pure, ordered by the concrete
 * blocking contract fact; never claims a model is runnable when only the row is visible.
 */
/**
 * 与 [modelSelectionReason] 同判据的稳定码。
 *
 * 判据顺序（协议 > 未加载 > 离线）留在这一处，避免 UI 与投影层各写一遍顺序而漂移。
 */
internal fun modelSelectionReasonCode(
    protocolMode: AgentProtocolMode,
    loadState: AgentModelLoadState,
    availableOffline: Boolean,
    networkEnabled: Boolean
): String? = when {
    protocolMode == AgentProtocolMode.NONE -> "protocol_unsupported"
    loadState == AgentModelLoadState.UNLOADED -> "unloaded"
    !networkEnabled && !availableOffline -> "offline"
    else -> null
}

internal fun modelSelectionReason(
    protocolMode: AgentProtocolMode,
    loadState: AgentModelLoadState,
    availableOffline: Boolean,
    networkEnabled: Boolean
): String? = when {
    protocolMode == AgentProtocolMode.NONE -> CLOUD_PROTOCOL_UNSUPPORTED_REASON
    loadState == AgentModelLoadState.UNLOADED -> MODEL_UNLOADED_SELECTION_REASON
    !networkEnabled && !availableOffline -> MODEL_OFFLINE_SELECTION_REASON
    else -> null
}

/**
 * 工作区状态的**稳定 token**，与 [statusLabel] 一一对应。
 *
 * 投影层没有 `Context`，所以只能用 token 把"要显示哪一个状态"传给 UI；翻译在渲染层
 * （`values/values-en` 的 `agent_workspace_status_*`）。[statusLabel] 保留中文兜底，
 * 让尚未迁移的调用方行为不变。
 */
internal fun statusToken(status: AgentWorkspaceStatus): String = when (status) {
    AgentWorkspaceStatus.EMPTY -> "empty"
    AgentWorkspaceStatus.LOADING -> "loading"
    AgentWorkspaceStatus.IDLE -> "idle"
    AgentWorkspaceStatus.QUEUED -> "queued"
    AgentWorkspaceStatus.GENERATING -> "generating"
    AgentWorkspaceStatus.WAITING_RESOURCE -> "waiting_resource"
    AgentWorkspaceStatus.WAITING_APPROVAL -> "waiting_approval"
    AgentWorkspaceStatus.WAITING_USER -> "waiting_user"
    AgentWorkspaceStatus.PAUSING -> "pausing"
    AgentWorkspaceStatus.STOPPING -> "stopping"
    AgentWorkspaceStatus.PAUSED -> "paused"
    AgentWorkspaceStatus.DENIED -> "denied"
    AgentWorkspaceStatus.BUDGET_LIMIT -> "budget_limit"
    AgentWorkspaceStatus.PROTOCOL_UNSUPPORTED -> "protocol_unsupported"
    AgentWorkspaceStatus.MODEL_UNLOADED -> "model_unloaded"
    AgentWorkspaceStatus.NO_MODEL -> "no_model"
    AgentWorkspaceStatus.MCP_OFFLINE -> "mcp_offline"
    AgentWorkspaceStatus.SKILL_MISSING_TOOL -> "skill_missing_tool"
    AgentWorkspaceStatus.RESTORED -> "restored"
    AgentWorkspaceStatus.NEEDS_REVIEW -> "needs_review"
    AgentWorkspaceStatus.CANCELLED -> "cancelled"
    AgentWorkspaceStatus.FAILED -> "failed"
    AgentWorkspaceStatus.SUCCEEDED -> "succeeded"
    AgentWorkspaceStatus.PACKAGE_EXPORTING -> "package_exporting"
    AgentWorkspaceStatus.PACKAGE_IMPORTING -> "package_importing"
    AgentWorkspaceStatus.PACKAGE_DELETING -> "package_deleting"
    AgentWorkspaceStatus.PACKAGE_FAILED -> "package_failed"
}

/// 重试建议的稳定 token，与 [retryabilityLabel] 一一对应。
internal fun retryabilityToken(retryability: AgentRetryability): String = when (retryability) {
    AgentRetryability.NEVER -> "never"
    AgentRetryability.AFTER_USER_ACTION -> "after_user_action"
    AgentRetryability.SAFE_RETRY -> "safe"
}

internal fun statusLabel(status: AgentWorkspaceStatus): String = when (status) {
    AgentWorkspaceStatus.EMPTY -> "还没有任务"
    AgentWorkspaceStatus.LOADING -> "载入中"
    AgentWorkspaceStatus.IDLE -> "待开始"
    AgentWorkspaceStatus.QUEUED -> "排队中"
    AgentWorkspaceStatus.GENERATING -> "生成中"
    AgentWorkspaceStatus.WAITING_RESOURCE -> "等待模型资源"
    AgentWorkspaceStatus.WAITING_APPROVAL -> "等待授权"
    AgentWorkspaceStatus.WAITING_USER -> "等待回答"
    AgentWorkspaceStatus.PAUSING -> "正在暂停"
    AgentWorkspaceStatus.STOPPING -> "正在停止"
    AgentWorkspaceStatus.PAUSED -> "已暂停"
    AgentWorkspaceStatus.DENIED -> "已拒绝"
    AgentWorkspaceStatus.BUDGET_LIMIT -> "已到运行上限"
    AgentWorkspaceStatus.PROTOCOL_UNSUPPORTED -> "协议不支持"
    AgentWorkspaceStatus.MODEL_UNLOADED -> "模型未加载"
    AgentWorkspaceStatus.NO_MODEL -> "没有可用模型"
    AgentWorkspaceStatus.MCP_OFFLINE -> "MCP 已断线"
    AgentWorkspaceStatus.SKILL_MISSING_TOOL -> "Skill 缺少工具"
    AgentWorkspaceStatus.RESTORED -> "中断已恢复"
    AgentWorkspaceStatus.NEEDS_REVIEW -> "需要人工确认"
    AgentWorkspaceStatus.CANCELLED -> "已取消"
    AgentWorkspaceStatus.FAILED -> "失败"
    AgentWorkspaceStatus.SUCCEEDED -> "已完成"
    AgentWorkspaceStatus.PACKAGE_EXPORTING -> "正在导出任务包"
    AgentWorkspaceStatus.PACKAGE_IMPORTING -> "正在导入任务包"
    AgentWorkspaceStatus.PACKAGE_DELETING -> "正在删除任务"
    AgentWorkspaceStatus.PACKAGE_FAILED -> "任务包操作失败"
}

internal fun statusTone(status: AgentWorkspaceStatus): AgentStatusTone = when (status) {
    AgentWorkspaceStatus.GENERATING,
    AgentWorkspaceStatus.QUEUED,
    AgentWorkspaceStatus.WAITING_RESOURCE,
    AgentWorkspaceStatus.WAITING_APPROVAL,
    AgentWorkspaceStatus.WAITING_USER,
    AgentWorkspaceStatus.PACKAGE_EXPORTING,
    AgentWorkspaceStatus.PACKAGE_IMPORTING,
    AgentWorkspaceStatus.PACKAGE_DELETING -> AgentStatusTone.ACTIVE

    AgentWorkspaceStatus.SUCCEEDED -> AgentStatusTone.SUCCESS
    AgentWorkspaceStatus.PAUSING,
    AgentWorkspaceStatus.STOPPING,
    AgentWorkspaceStatus.PAUSED,
    AgentWorkspaceStatus.BUDGET_LIMIT,
    AgentWorkspaceStatus.MCP_OFFLINE,
    AgentWorkspaceStatus.SKILL_MISSING_TOOL,
    AgentWorkspaceStatus.RESTORED,
    AgentWorkspaceStatus.NEEDS_REVIEW,
    AgentWorkspaceStatus.MODEL_UNLOADED -> AgentStatusTone.WARNING

    AgentWorkspaceStatus.DENIED,
    AgentWorkspaceStatus.PROTOCOL_UNSUPPORTED,
    AgentWorkspaceStatus.NO_MODEL,
    AgentWorkspaceStatus.CANCELLED,
    AgentWorkspaceStatus.FAILED,
    AgentWorkspaceStatus.PACKAGE_FAILED -> AgentStatusTone.ERROR

    AgentWorkspaceStatus.EMPTY,
    AgentWorkspaceStatus.LOADING,
    AgentWorkspaceStatus.IDLE -> AgentStatusTone.NEUTRAL
}

internal fun retryabilityLabel(retryability: AgentRetryability): String = when (retryability) {
    AgentRetryability.NEVER -> "不可重试"
    AgentRetryability.AFTER_USER_ACTION -> "处理后可重试"
    AgentRetryability.SAFE_RETRY -> "可安全重试"
}

/** Truncation helper shared by approval arguments and event details. */
/**
 * 按字符上限截断文本；超限时追加 [truncationNote]。
 *
 * 为什么截断提示是**参数**而不是写死在这里：这句话会显示给用户，必须跟随界面语言；
 * 这个函数本身是纯函数（无 `Context`），翻译只能由调用方在做完渲染决策后传入。
 */
internal fun boundedText(
    text: String?,
    maxChars: Int,
    truncationNote: String = "\n…（内容已截断）"
): String? {
    val value = text?.trim().orEmpty()
    if (value.isEmpty()) return null
    return if (value.length <= maxChars) value else value.take(maxChars).trimEnd() + truncationNote
}
