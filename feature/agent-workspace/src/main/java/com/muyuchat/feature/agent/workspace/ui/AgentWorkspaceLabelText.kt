package com.muyuchat.feature.agent.workspace.ui

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.muyuchat.feature.agent.workspace.R
import com.muyuchat.feature.agent.workspace.statusToken
import com.muyuchat.feature.agent.workspace.AgentWorkspaceStatus
import com.muyuchat.core.agent.contract.AgentRetryability
import com.muyuchat.feature.agent.workspace.AgentToolLifecycleState
import com.muyuchat.feature.agent.workspace.retryabilityToken
import androidx.compose.ui.res.pluralStringResource

/**
 * Agent 纯 Kotlin 层的状态/工具标签 → 资源。
 *
 * ## 为什么这些映射在这里而不是投影层
 *
 * `AgentWorkspaceFormatting` / `AgentToolLifecycle` 都没有 `Context`（前者被 VM 直接调用，
 * 后者是枚举），所以它们只能给出中文兜底与稳定 token。翻译必须在有 `Context` 的一侧发生，
 * 也就是这里。
 *
 * ## 未知 token 一律返回 0
 *
 * `0` 是**回退信号**，调用方据此使用中文兜底。若这里静默兜底成某个"其他"文案，
 * 一个拼错的 token 会显示成错误但看着合理的字，比显示原文更难查。
 */
@StringRes
internal fun agentWorkspaceStatusRes(token: String?): Int = when (token) {
    "empty" -> R.string.agent_workspace_status_empty
    "loading" -> R.string.agent_workspace_status_loading
    "idle" -> R.string.agent_workspace_status_idle
    "queued" -> R.string.agent_workspace_status_queued
    "generating" -> R.string.agent_workspace_status_generating
    "waiting_resource" -> R.string.agent_workspace_status_waiting_resource
    "waiting_approval" -> R.string.agent_workspace_status_waiting_approval
    "waiting_user" -> R.string.agent_workspace_status_waiting_user
    "pausing" -> R.string.agent_workspace_status_pausing
    "stopping" -> R.string.agent_workspace_status_stopping
    "paused" -> R.string.agent_workspace_status_paused
    "denied" -> R.string.agent_workspace_status_denied
    "budget_limit" -> R.string.agent_workspace_status_budget_limit
    "protocol_unsupported" -> R.string.agent_workspace_status_protocol_unsupported
    "model_unloaded" -> R.string.agent_workspace_status_model_unloaded
    "no_model" -> R.string.agent_workspace_status_no_model
    "mcp_offline" -> R.string.agent_workspace_status_mcp_offline
    "skill_missing_tool" -> R.string.agent_workspace_status_skill_missing_tool
    "restored" -> R.string.agent_workspace_status_restored
    "needs_review" -> R.string.agent_workspace_status_needs_review
    "cancelled" -> R.string.agent_workspace_status_cancelled
    "failed" -> R.string.agent_workspace_status_failed
    "succeeded" -> R.string.agent_workspace_status_succeeded
    "package_exporting" -> R.string.agent_workspace_status_package_exporting
    "package_importing" -> R.string.agent_workspace_status_package_importing
    "package_deleting" -> R.string.agent_workspace_status_package_deleting
    "package_failed" -> R.string.agent_workspace_status_package_failed
    else -> 0
}

@StringRes
internal fun agentToolStateRes(token: String?): Int = when (token) {
    "proposed" -> R.string.agent_tool_state_proposed
    "waiting_approval" -> R.string.agent_tool_state_waiting_approval
    "approved" -> R.string.agent_tool_state_approved
    "running" -> R.string.agent_tool_state_running
    "succeeded" -> R.string.agent_tool_state_succeeded
    "failed" -> R.string.agent_tool_state_failed
    "denied" -> R.string.agent_tool_state_denied
    "cancelled" -> R.string.agent_tool_state_cancelled
    "not_executed" -> R.string.agent_tool_state_not_executed
    "expired" -> R.string.agent_tool_state_expired
    "unknown" -> R.string.agent_tool_state_unknown
    else -> 0
}

@StringRes
internal fun agentRetryabilityRes(token: String?): Int = when (token) {
    "never" -> R.string.agent_workspace_retry_never
    "after_user_action" -> R.string.agent_workspace_retry_after_user_action
    "safe" -> R.string.agent_workspace_retry_safe
    else -> 0
}

/**
 * 任务状态标签：优先翻译，未知则回退到中文兜底。
 *
 * [archived] 为 true 时显示"已归档/不可运行"而不是原始状态——归档任务是只读的，
 * 它原先停在哪个状态都不代表现在可运行。
 */
@Composable
internal fun agentWorkspaceStatusLabel(
    status: AgentWorkspaceStatus,
    fallback: String,
    archived: Boolean = false
): String {
    if (archived) return stringResource(R.string.agent_task_archived_label)
    val resId = agentWorkspaceStatusRes(statusToken(status))
    return if (resId != 0) stringResource(resId) else fallback
}

/** 工具生命周期标签：同上。 */
@Composable
internal fun agentToolStateLabel(state: AgentToolLifecycleState, fallback: String): String {
    val resId = agentToolStateRes(state.labelToken)
    return if (resId != 0) stringResource(resId) else fallback
}

/** 重试建议标签：同上。 */
@Composable
internal fun agentRetryabilityLabel(retryability: AgentRetryability, fallback: String): String {
    val resId = agentRetryabilityRes(retryabilityToken(retryability))
    return if (resId != 0) stringResource(resId) else fallback
}

/**
 * 工具来源标签。
 *
 * ## 为什么要按 kind 分支而不是只翻译 [AgentToolSourceUi.label]
 *
 * 来源标签带动态内容（`Skill · id`、`工具包 · id @ version`、`MCP · server`）。把它们整句
 * 做成一个字符串资源会绑定语序（中文是「工具包 · id @ version」，英文未必想这么说）。
 * 所以动态部分单独放在 `detail` 里，用带参资源拼装。
 *
 * ## 为什么包版本用 `@` 拆分
 *
 * 构造侧把 `id@version` 存进 `detail`。这里拆开是为了能用两个占位符
 * （`agent_tool_source_package_versioned` 是 `%1$s @ %2$s`），版本号因此可以单独排版。
 */
@Composable
internal fun agentToolSourceLabel(
    source: com.muyuchat.feature.agent.workspace.AgentToolSourceUi
): String {
    val detail = source.detail
    return when (source.kind) {
        com.muyuchat.feature.agent.workspace.AgentToolSourceKind.BUILT_IN ->
            stringResource(R.string.agent_tool_source_builtin)

        com.muyuchat.feature.agent.workspace.AgentToolSourceKind.SKILL ->
            if (detail == null) {
                stringResource(R.string.agent_tool_source_skill)
            } else {
                stringResource(R.string.agent_tool_source_skill_named, detail)
            }

        com.muyuchat.feature.agent.workspace.AgentToolSourceKind.PACKAGE -> {
            val id = detail?.substringBefore('@')
            val version = detail?.substringAfter('@', "")?.takeIf { it.isNotBlank() }
            when {
                id.isNullOrBlank() -> stringResource(R.string.agent_tool_source_package)
                version == null -> stringResource(R.string.agent_tool_source_package_named, id)
                else -> stringResource(R.string.agent_tool_source_package_versioned, id, version)
            }
        }

        com.muyuchat.feature.agent.workspace.AgentToolSourceKind.MCP ->
            if (detail == null) {
                stringResource(R.string.agent_tool_source_mcp)
            } else {
                stringResource(R.string.agent_tool_source_mcp_named, detail)
            }

        com.muyuchat.feature.agent.workspace.AgentToolSourceKind.UNKNOWN ->
            stringResource(R.string.agent_tool_source_unknown)
    }
}

/**
 * 来源标签的资源 id（非 Composable 版本，供测试与需要先判断再渲染的调用方使用）。
 *
 * [named] 表示是否带动态标识。`PACKAGE` 的"带版本"另有资源，由调用方用
 * [agentToolSourceLabel] 处理；这里只区分"有无标识"两档。
 */
@StringRes
internal fun agentToolSourceRes(
    kind: com.muyuchat.feature.agent.workspace.AgentToolSourceKind,
    named: Boolean
): Int = when (kind) {
    com.muyuchat.feature.agent.workspace.AgentToolSourceKind.BUILT_IN ->
        R.string.agent_tool_source_builtin

    com.muyuchat.feature.agent.workspace.AgentToolSourceKind.SKILL ->
        if (named) R.string.agent_tool_source_skill_named else R.string.agent_tool_source_skill

    com.muyuchat.feature.agent.workspace.AgentToolSourceKind.PACKAGE ->
        if (named) R.string.agent_tool_source_package_named else R.string.agent_tool_source_package

    com.muyuchat.feature.agent.workspace.AgentToolSourceKind.MCP ->
        if (named) R.string.agent_tool_source_mcp_named else R.string.agent_tool_source_mcp

    com.muyuchat.feature.agent.workspace.AgentToolSourceKind.UNKNOWN ->
        R.string.agent_tool_source_unknown
}

/**
 * 任务详情页的运行标签。
 *
 * 由 [com.muyuchat.feature.agent.workspace.AgentRunLabelFacts] 拼装，而不是读投影层拼好的中文串：
 * 顺序与分隔符属于语言，英文的「Run 2 · model 3/12 · tools 1/8」与中文语序并不一致。
 *
 * `activeTimeMillis == 0` 表示**未记录**，因此不加耗时——与项目「0 不是 0 毫秒」的口径一致。
 */
@Composable
internal fun agentRunLabelText(
    facts: com.muyuchat.feature.agent.workspace.AgentRunLabelFacts,
    fallback: String?
): String {
    val parts = buildList {
        add(stringResource(R.string.agent_run_label_ordinal, facts.runOrdinal.toInt()))
        add(
            stringResource(
                R.string.agent_run_label_model,
                facts.modelAttempts,
                facts.modelAttemptsBudget
            )
        )
        add(
            stringResource(
                R.string.agent_run_label_tools,
                facts.toolInvocations,
                facts.toolInvocationsBudget
            )
        )
        if (facts.activeTimeMillis > 0L) {
            add(
                agentDurationText(facts.activeTimeMillis)
            )
        }
    }
    // fallback 只在 facts 不可用时才有意义；这里 facts 一定存在，所以保留它只为调用方对称。
    return parts.joinToString(" · ").ifBlank { fallback.orEmpty() }
}

/**
 * 短时长文本（如「1 分 20 秒」），走本地化资源。
 *
 * 与 [com.muyuchat.feature.agent.workspace.formatDurationShort] 的区别：后者是纯 Kotlin 层的中文串，
 * 供尚未迁移的调用方使用；这里是可翻译版本，格式与单位随语言变化。
 */
@Composable
internal fun agentDurationText(millis: Long): String {
    if (millis <= 0L) return ""
    val totalSeconds = millis / 1_000L
    if (totalSeconds < 60L) {
        return stringResource(R.string.agent_workspace_elapsed_seconds, totalSeconds.toInt())
    }
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return if (minutes < 60L) {
        stringResource(
            R.string.agent_workspace_elapsed_minutes_seconds,
            minutes.toInt(),
            seconds.toInt()
        )
    } else {
        stringResource(
            R.string.agent_workspace_elapsed_hours_minutes,
            (minutes / 60L).toInt(),
            (minutes % 60L).toInt()
        )
    }
}

/** 协议名。 */
@Composable
internal fun agentProtocolLabel(mode: com.muyuchat.core.agent.contract.AgentProtocolMode): String =
    stringResource(agentProtocolLabelRes(mode))

/** 离线可用性标签；[conflict] 表示"需要联网但当前离线"的冲突状态。 */
@Composable
internal fun agentOfflineLabel(availableOffline: Boolean, conflict: Boolean = false): String =
    when {
        conflict -> stringResource(R.string.agent_model_offline_conflict)
        availableOffline -> stringResource(R.string.agent_offline_available)
        else -> stringResource(R.string.agent_offline_required)
    }

/** 本地模型的加载徽章资源 id。 */
@StringRes
internal fun agentModelLoadBadgeRes(
    loadState: com.muyuchat.core.agent.contract.AgentModelLoadState
): Int = when (loadState) {
    com.muyuchat.core.agent.contract.AgentModelLoadState.LOADED ->
        R.string.agent_model_badge_loaded

    com.muyuchat.core.agent.contract.AgentModelLoadState.UNLOADED ->
        R.string.agent_model_badge_unloaded
}

/** 模型分组标题资源。 */
@StringRes
internal fun agentModelSectionRes(local: Boolean): Int =
    if (local) R.string.agent_model_local_section else R.string.agent_model_cloud_section

/** 协议名的资源 id（非 Composable，供测试与需要先判断的调用方复用）。 */
@StringRes
internal fun agentProtocolLabelRes(mode: com.muyuchat.core.agent.contract.AgentProtocolMode): Int =
    when (mode) {
        com.muyuchat.core.agent.contract.AgentProtocolMode.NATIVE -> R.string.agent_protocol_native
        com.muyuchat.core.agent.contract.AgentProtocolMode.PROMPTED_V1 ->
            R.string.agent_protocol_prompted_v1
        com.muyuchat.core.agent.contract.AgentProtocolMode.NONE -> R.string.agent_protocol_none
    }

/** 选择受阻原因的资源 id。 */
@StringRes
internal fun agentSelectionReasonRes(code: String?): Int = when (code) {
    "protocol_unsupported" -> R.string.agent_model_reason_protocol_unsupported
    "unloaded" -> R.string.agent_model_reason_unloaded
    "offline" -> R.string.agent_model_reason_offline
    else -> 0
}

/** 产物提交状态标签资源。 */
@StringRes
internal fun agentArtifactCommitRes(
    state: com.muyuchat.core.agent.contract.AgentArtifactCommitState
): Int = when (state) {
    com.muyuchat.core.agent.contract.AgentArtifactCommitState.COMMITTED ->
        R.string.agent_artifact_commit_committed
    com.muyuchat.core.agent.contract.AgentArtifactCommitState.PREPARING ->
        R.string.agent_artifact_commit_preparing
    com.muyuchat.core.agent.contract.AgentArtifactCommitState.FAILED ->
        R.string.agent_artifact_commit_failed
    com.muyuchat.core.agent.contract.AgentArtifactCommitState.UNKNOWN ->
        R.string.agent_artifact_commit_unknown
}

/** 产物提交状态文本（优先翻译，回退中文兜底）。 */
@Composable
internal fun agentArtifactCommitLabel(
    state: com.muyuchat.core.agent.contract.AgentArtifactCommitState,
    fallback: String
): String = stringResource(agentArtifactCommitRes(state)).ifBlank { fallback }

/** 状态说明的资源 id；未知码返回 0（回退到投影层的中文串）。 */
@StringRes
internal fun agentStatusDetailRes(code: String?): Int = when (code) {
    "waiting_resource" -> R.string.agent_status_detail_waiting_resource
    "waiting_approval" -> R.string.agent_status_detail_waiting_approval
    "waiting_user" -> R.string.agent_status_detail_waiting_user
    "stopping" -> R.string.agent_status_detail_stopping
    "pausing" -> R.string.agent_status_detail_pausing
    "paused_binding_changed" -> R.string.agent_status_detail_paused_binding_changed
    "paused_no_foreground_service" -> R.string.agent_status_detail_paused_no_foreground_service
    "paused_resource_timeout" -> R.string.agent_status_detail_paused_resource_timeout
    "paused_generic" -> R.string.agent_status_detail_paused_generic
    "denied_approval_expired" -> R.string.agent_status_detail_denied_approval_expired
    "denied_approval_stale" -> R.string.agent_status_detail_denied_approval_stale
    "denied_loop" -> R.string.agent_status_detail_denied_loop
    "denied_tool" -> R.string.agent_status_detail_denied_tool
    "denied_approval_gone" -> R.string.agent_status_detail_denied_approval_gone
    "denied_generic" -> R.string.agent_status_detail_denied_generic
    "budget_context_limit" -> R.string.agent_status_detail_budget_context_limit
    "budget_protocol_repair" -> R.string.agent_status_detail_budget_protocol_repair
    "budget_spent" -> R.string.agent_status_detail_budget_spent
    "protocol_unsupported" -> R.string.agent_status_detail_protocol_unsupported
    "mcp_offline" -> R.string.agent_status_detail_mcp_offline
    "skill_missing_tool" -> R.string.agent_status_detail_skill_missing_tool
    "restored" -> R.string.agent_status_detail_restored
    "needs_review" -> R.string.agent_status_detail_needs_review
    "cancelled" -> R.string.agent_status_detail_cancelled
    "failed" -> R.string.agent_status_detail_failed
    "idle" -> R.string.agent_status_detail_idle
    else -> 0
}

/**
 * 状态说明文本：优先用码翻译，码缺失或未登记时回退中文串。
 *
 * `budget_spent` 需要四个数字，缺任一个就回退——半个数字的句子比原句更难读。
 */
@Composable
internal fun agentStatusDetailText(
    code: String?,
    usage: com.muyuchat.feature.agent.workspace.AgentStatusDetailUsage?,
    fallback: String?
): String? {
    val resId = agentStatusDetailRes(code)
    if (resId == 0) return fallback
    if (code == "budget_spent") {
        if (usage == null) return fallback
        // 四个数字：Compose 的 stringResource 只有 1~3 个参数的重载，所以直接走 Resources。
        return androidx.compose.ui.platform.LocalContext.current.resources.getString(
            resId,
            usage.modelAttemptsUsed,
            usage.modelAttemptsBudget,
            usage.toolInvocationsUsed,
            usage.toolInvocationsBudget
        )
    }
    return stringResource(resId)
}

/**
 * 相对时间文本。
 *
 * 单位与语序由资源决定（中文「3 分钟前」、英文「3 min ago」），数值只做占位符替换。
 */
/** 相对时间桶的资源 id；未知桶返回 0。 */
@StringRes
internal fun agentRelativeTimeRes(bucket: String?): Int = when (bucket) {
    "just_now" -> R.string.agent_workspace_relative_just_now
    "minutes" -> R.string.agent_workspace_relative_minutes_ago
    "hours" -> R.string.agent_workspace_relative_hours_ago
    "days" -> R.string.agent_workspace_relative_days_ago
    // 时间戳不可信（超过一年）：不编造"多少天前"，直接说未知。
    "unknown" -> R.string.agent_workspace_relative_unknown
    else -> 0
}

/**
 * 相对时间文本。
 *
 * 单位与语序由资源决定（中文「3 分钟前」、英文「3 min ago」），数值只做占位符替换。
 */
@Composable
internal fun agentRelativeTimeText(
    relative: com.muyuchat.feature.agent.workspace.AgentRelativeTime,
    fallback: String
): String {
    val resId = agentRelativeTimeRes(relative.bucket)
    if (resId == 0) return fallback
    return if (relative.bucket == "just_now") {
        stringResource(resId)
    } else {
        stringResource(resId, relative.value.toInt())
    }
}

/** 记忆错误横幅的资源 id（按错误码）。未知码返回 0，由调用方回退到端口带来的 message。 */
@StringRes
internal fun agentMemoryErrorRes(code: String?): Int = when (code) {
    "MEMORY_ADMIN_FAILED" -> R.string.agent_memory_error_admin_failed
    "MEMORY_ITEMS_FAILED" -> R.string.agent_memory_error_items_failed
    "MEMORY_CANDIDATES_FAILED" -> R.string.agent_memory_error_candidates_failed
    "MEMORY_ACTION_FAILED" -> R.string.agent_memory_error_action_failed
    "MEMORY_READ_FAILED" -> R.string.agent_memory_error_read_failed
    "MEMORY_SPACE_NOT_SELECTED" -> R.string.agent_memory_error_space_not_selected
    "MEMORY_READ_DELETED_ENTRY" -> R.string.agent_memory_error_read_deleted_entry
    "MEMORY_FULL_TEXT_UNAVAILABLE" -> R.string.agent_memory_error_full_text_unavailable
    else -> 0
}

/** 记忆错误横幅文本：优先按码翻译，未知码回退原始 message。 */
@Composable
internal fun agentMemoryErrorText(code: String, fallback: String): String {
    val resId = agentMemoryErrorRes(code)
    return if (resId != 0) stringResource(resId) else fallback
}

/**
 * 记忆页通知文本。
 *
 * `candidates_applied` 由三段拼接而成（已接受 / 已存在 / 被拒绝），**段的存在与否**由投影层决定，
 * 这里只负责每段的措辞。数字为 0 的段不加——"；0 条已存在"是噪音。
 */
@Composable
internal fun agentMemoryNoticeText(
    notice: com.muyuchat.feature.agent.workspace.memory.MemoryNoticeUi
): String {
    val resId = when (notice.code) {
        "entry_deleted" -> R.string.agent_memory_notice_entry_deleted
        "entry_restored" -> R.string.agent_memory_notice_entry_restored
        "entry_saved" -> R.string.agent_memory_notice_entry_saved
        "candidates_generated" -> R.string.agent_memory_notice_candidates_generated
        "candidates_truncated" -> R.string.agent_memory_notice_candidates_truncated
        "candidates_dismissed" -> R.string.agent_memory_notice_candidates_dismissed
        "candidates_applied" -> R.string.agent_memory_notice_candidates_applied
        else -> 0
    }
    if (resId == 0) return notice.fallback

    return when (notice.code) {
        "candidates_applied" -> buildString {
            append(stringResource(resId, notice.stored ?: 0))
            (notice.alreadyPresent ?: 0).takeIf { it > 0 }?.let {
                append(stringResource(R.string.agent_memory_notice_candidates_applied_more_already, it))
            }
            (notice.rejected ?: 0).takeIf { it > 0 }?.let {
                append(stringResource(R.string.agent_memory_notice_candidates_applied_more_rejected, it))
            }
        }

        else -> stringResource(resId, notice.count ?: 0)
    }
}

/** 记忆检索降级原因的资源 id。 */
@StringRes
internal fun agentMemoryReasonRes(reason: String?): Int = when (reason) {
    null -> R.string.agent_memory_reason_unspecified
    "NOT_CONFIGURED" -> R.string.agent_memory_reason_not_configured
    "DISABLED_BY_POLICY" -> R.string.agent_memory_reason_disabled_by_policy
    "INDEX_UNAVAILABLE" -> R.string.agent_memory_reason_index_unavailable
    "EMBEDDING_FAILED" -> R.string.agent_memory_reason_embedding_failed
    "FINGERPRINT_MISMATCH" -> R.string.agent_memory_reason_fingerprint_mismatch
    "DIMENSION_MISMATCH" -> R.string.agent_memory_reason_dimension_mismatch
    else -> 0
}

/** 记忆条目来源的资源 id。 */
@StringRes
internal fun agentMemorySourceRes(sourceKind: String?): Int = when (sourceKind) {
    "AUTO_EXTRACTION" -> R.string.agent_memory_source_auto_extraction
    "FILE_IMPORT" -> R.string.agent_memory_source_file_import
    "USER_TEXT" -> R.string.agent_memory_source_user_text
    else -> 0
}

/** 记忆候选置信度的资源 id。 */
@StringRes
internal fun agentMemoryConfidenceRes(
    confidence: com.muyuchat.feature.agent.workspace.AgentMemoryCandidateConfidence
): Int = when (confidence) {
    com.muyuchat.feature.agent.workspace.AgentMemoryCandidateConfidence.LOW ->
        R.string.agent_memory_confidence_low
    com.muyuchat.feature.agent.workspace.AgentMemoryCandidateConfidence.MEDIUM ->
        R.string.agent_memory_confidence_medium
    com.muyuchat.feature.agent.workspace.AgentMemoryCandidateConfidence.HIGH ->
        R.string.agent_memory_confidence_high
}

/** 条目来源标签（优先翻译，回退中文兜底）。 */
@Composable
internal fun agentMemorySourceLabel(sourceKind: String, fallback: String): String {
    val resId = agentMemorySourceRes(sourceKind)
    return if (resId != 0) stringResource(resId) else fallback
}

/** 候选置信度标签。 */
@Composable
internal fun agentMemoryConfidenceLabel(
    confidence: com.muyuchat.feature.agent.workspace.AgentMemoryCandidateConfidence,
    fallback: String
): String = stringResource(agentMemoryConfidenceRes(confidence)).ifBlank { fallback }

/** 条目数量标签。 */
@Composable
internal fun agentMemoryItemsLabel(count: Int): String =
    pluralStringResource(R.plurals.agent_memory_items_count_p, count, count)

/** Skill / MCP 管理错误横幅的资源 id。未知码返回 0（回退到端口带来的 message）。 */
@StringRes
internal fun agentAdminErrorRes(code: String?): Int = when (code) {
    "SKILL_STATUS_UPDATE_FAILED" -> R.string.agent_admin_error_skill_status_update
    "SKILL_UNINSTALL_FAILED" -> R.string.agent_admin_error_skill_uninstall
    "SKILL_IMPORT_FAILED" -> R.string.agent_admin_error_skill_import
    "SKILL_ADMIN_UNAVAILABLE" -> R.string.agent_admin_error_skill_unavailable
    "SKILL_ADMIN_FAILED" -> R.string.agent_admin_error_skill_status_update
    "SKILL_ADMIN_UNKNOWN_RESULT" -> R.string.agent_admin_error_skill_unknown_result
    "SKILL_ADMIN_LIST_FAILED" -> R.string.agent_admin_error_skill_list_failed
    "MCP_ADD_FAILED" -> R.string.agent_admin_error_mcp_add
    "MCP_STATUS_UPDATE_FAILED" -> R.string.agent_admin_error_mcp_status_update
    "MCP_NETWORK_GRANT_FAILED" -> R.string.agent_admin_error_mcp_network_grant
    "MCP_REMOVE_FAILED" -> R.string.agent_admin_error_mcp_remove
    "MCP_ADMIN_UNAVAILABLE" -> R.string.agent_admin_error_mcp_unavailable
    "MCP_ADMIN_UNKNOWN_RESULT" -> R.string.agent_admin_error_mcp_unknown_result
    "MCP_ADMIN_LIST_FAILED" -> R.string.agent_admin_error_mcp_list_failed
    else -> 0
}

/** 管理错误横幅文本：优先按码翻译，未知码回退原始 message。 */
@Composable
internal fun agentAdminErrorText(code: String, fallback: String): String {
    val resId = agentAdminErrorRes(code)
    return if (resId != 0) stringResource(resId) else fallback
}

/** Skill / MCP 通知的资源 id。 */
@StringRes
internal fun agentAdminNoticeRes(code: String?): Int = when (code) {
    "import_cancelled" -> R.string.agent_admin_notice_import_cancelled
    "limit_reached" -> R.string.agent_admin_notice_limit_reached
    "enabled" -> R.string.agent_admin_notice_skill_enabled
    "disabled" -> R.string.agent_admin_notice_skill_disabled
    "uninstalled" -> R.string.agent_admin_notice_skill_uninstalled
    "imported" -> R.string.agent_admin_notice_skill_imported
    "updated" -> R.string.agent_admin_notice_skill_updated
    "server_added" -> R.string.agent_admin_notice_server_added
    "server_updated" -> R.string.agent_admin_notice_server_updated
    "server_enabled" -> R.string.agent_admin_notice_server_enabled
    "server_disabled" -> R.string.agent_admin_notice_server_disabled
    "server_removed" -> R.string.agent_admin_notice_server_removed
    "network_allowed" -> R.string.agent_admin_notice_network_allowed
    "network_denied" -> R.string.agent_admin_notice_network_denied
    else -> 0
}

/**
 * 管理通知文本：优先按码翻译，码未登记或缺少名称时回退中文原文。
 *
 * 缺名称时不硬拼：`已启用 `（后面什么都没有）比原文更难读。
 */
@Composable
internal fun agentAdminNoticeText(code: String?, arg: String?, fallback: String): String {
    val resId = agentAdminNoticeRes(code)
    if (resId == 0) return fallback
    // 只有 import_cancelled 不需要参数，其余都必须有 arg。
    if (code == "import_cancelled") return stringResource(resId)
    if (arg.isNullOrBlank()) return fallback
    return stringResource(resId, arg)
}

/** 工作流运行状态的资源 id。 */
@StringRes
internal fun agentWorkflowStatusRes(
    status: com.muyuchat.feature.agent.workspace.workflow.WorkflowRunStatus
): Int = when (status) {
    com.muyuchat.feature.agent.workspace.workflow.WorkflowRunStatus.STARTED ->
        R.string.agent_workflow_run_status_started
    com.muyuchat.feature.agent.workspace.workflow.WorkflowRunStatus.COMPLETED ->
        R.string.agent_workflow_run_status_completed
    com.muyuchat.feature.agent.workspace.workflow.WorkflowRunStatus.FAILED ->
        R.string.agent_workflow_run_status_failed
    com.muyuchat.feature.agent.workspace.workflow.WorkflowRunStatus.REJECTED ->
        R.string.agent_workflow_run_status_rejected
}

/** 工作流收据状态的资源 id。 */
@StringRes
internal fun agentWorkflowReceiptStatusRes(
    status: com.muyuchat.feature.agent.workspace.workflow.WorkflowRunReceiptStatus
): Int = when (status) {
    com.muyuchat.feature.agent.workspace.workflow.WorkflowRunReceiptStatus.COMPLETED ->
        R.string.agent_workflow_run_status_completed
    com.muyuchat.feature.agent.workspace.workflow.WorkflowRunReceiptStatus.FAILED ->
        R.string.agent_workflow_run_status_failed
    com.muyuchat.feature.agent.workspace.workflow.WorkflowRunReceiptStatus.REJECTED ->
        R.string.agent_workflow_run_status_rejected
    com.muyuchat.feature.agent.workspace.workflow.WorkflowRunReceiptStatus.PAUSED ->
        R.string.agent_workflow_receipt_status_paused
}

/** 工作流触发源的资源 id。 */
@StringRes
internal fun agentWorkflowTriggerRes(
    trigger: com.muyuchat.feature.agent.workspace.workflow.WorkflowRunTrigger
): Int = when (trigger) {
    com.muyuchat.feature.agent.workspace.workflow.WorkflowRunTrigger.MANUAL ->
        R.string.agent_workflow_trigger_manual
    com.muyuchat.feature.agent.workspace.workflow.WorkflowRunTrigger.SCHEDULE ->
        R.string.agent_workflow_trigger_schedule
    com.muyuchat.feature.agent.workspace.workflow.WorkflowRunTrigger.INTENT ->
        R.string.agent_workflow_trigger_intent
}

/** 运行状态标签（优先翻译，回退中文兜底）。 */
@Composable
internal fun agentWorkflowStatusLabel(
    status: com.muyuchat.feature.agent.workspace.workflow.WorkflowRunStatus,
    fallback: String
): String = stringResource(agentWorkflowStatusRes(status)).ifBlank { fallback }

/** 收据状态标签。 */
@Composable
internal fun agentWorkflowReceiptStatusLabel(
    status: com.muyuchat.feature.agent.workspace.workflow.WorkflowRunReceiptStatus,
    fallback: String
): String = stringResource(agentWorkflowReceiptStatusRes(status)).ifBlank { fallback }

/** 星期短标签的资源 id。 */
@StringRes
internal fun agentWorkflowWeekdayRes(
    day: com.muyuchat.feature.agent.workspace.AgentWorkflowWeekday
): Int = when (day) {
    com.muyuchat.feature.agent.workspace.AgentWorkflowWeekday.MONDAY ->
        R.string.agent_workflow_weekday_mon
    com.muyuchat.feature.agent.workspace.AgentWorkflowWeekday.TUESDAY ->
        R.string.agent_workflow_weekday_tue
    com.muyuchat.feature.agent.workspace.AgentWorkflowWeekday.WEDNESDAY ->
        R.string.agent_workflow_weekday_wed
    com.muyuchat.feature.agent.workspace.AgentWorkflowWeekday.THURSDAY ->
        R.string.agent_workflow_weekday_thu
    com.muyuchat.feature.agent.workspace.AgentWorkflowWeekday.FRIDAY ->
        R.string.agent_workflow_weekday_fri
    com.muyuchat.feature.agent.workspace.AgentWorkflowWeekday.SATURDAY ->
        R.string.agent_workflow_weekday_sat
    com.muyuchat.feature.agent.workspace.AgentWorkflowWeekday.SUNDAY ->
        R.string.agent_workflow_weekday_sun
}

/**
 * 定时计划的一行摘要：`计划 · 时区 · 状态`。
 *
 * 三段各自可翻译，拼接顺序也走资源（`%1$s · %2$s · %3$s`）——某些语言的分隔符不是 `·`。
 */
@Composable
internal fun agentWorkflowScheduleSummary(
    schedule: com.muyuchat.feature.agent.workspace.AgentWorkflowScheduleUi,
    intervalFallback: Int,
    timeFallback: String
): String {
    val plan = when (schedule.kind) {
        com.muyuchat.feature.agent.workspace.AgentWorkflowScheduleKind.INTERVAL ->
            stringResource(
                R.string.agent_workflow_schedule_plan_interval,
                schedule.everyMinutes ?: intervalFallback
            )

        com.muyuchat.feature.agent.workspace.AgentWorkflowScheduleKind.DAILY ->
            stringResource(
                R.string.agent_workflow_schedule_plan_daily,
                schedule.timeLabel ?: timeFallback
            )

        com.muyuchat.feature.agent.workspace.AgentWorkflowScheduleKind.WEEKLY -> {
            val separator = stringResource(R.string.agent_workflow_weekday_separator)
            // 先逐个取值再拼接：`joinToString` 的转换 lambda 不是 @Composable 上下文。
            val dayLabels = schedule.weekdays.sorted()
                .map { stringResource(agentWorkflowWeekdayRes(it)) }
            val days = dayLabels.joinToString(separator)
            stringResource(
                R.string.agent_workflow_schedule_plan_weekly,
                days,
                schedule.timeLabel ?: timeFallback
            )
        }
    }
    val state = if (schedule.enabled) {
        stringResource(R.string.agent_workflow_schedule_state_enabled)
    } else {
        stringResource(R.string.agent_workflow_schedule_state_disabled)
    }
    return stringResource(R.string.agent_workflow_schedule_summary, plan, schedule.zoneId, state)
}

/** 工具包状态资源 id；状态由三个布尔事实推导（与投影层同一判据）。 */
@StringRes
internal fun agentToolPackageStatusRes(
    revoked: Boolean,
    contentVerified: Boolean,
    enabled: Boolean
): Int = when {
    revoked -> R.string.agent_tool_pkg_status_revoked
    !contentVerified -> R.string.agent_tool_pkg_status_unverified
    enabled -> R.string.agent_tool_pkg_status_enabled
    else -> R.string.agent_tool_pkg_status_disabled
}

/** 工具包状态标签。 */
@Composable
internal fun agentToolPackageStatusLabel(
    revoked: Boolean,
    contentVerified: Boolean,
    enabled: Boolean,
    fallback: String
): String = stringResource(
    agentToolPackageStatusRes(revoked, contentVerified, enabled)
).ifBlank { fallback }

/** 工具数量标签。 */
@Composable
internal fun agentToolPackageCountLabel(count: Int): String =
    pluralStringResource(R.plurals.agent_tool_pkg_count_p, count, count)

/** 校验问题标签：前缀走资源，问题码原样附在后面。 */
@Composable
internal fun agentToolPackageProblemLabel(problemCode: String?): String? =
    problemCode?.let { stringResource(R.string.agent_tool_pkg_verification_prefix, it) }

/** 确认对话框的三段文案（title / body / confirm），按 action 选择。 */
internal data class AgentToolPackageConfirmText(
    @StringRes val titleRes: Int,
    @StringRes val bodyRes: Int,
    @StringRes val confirmRes: Int
)

/**
 * 确认对话框文案；`CLEAR_REVOCATION` 不需要确认（直接执行），因此返回 null。
 *
 * 与投影层 `executablePackageConfirmation` 的判据一致：那里也对这个 action 返回 null。
 */
internal fun agentToolPackageConfirmText(
    action: com.muyuchat.feature.agent.workspace.AgentExecutablePackageAction
): AgentToolPackageConfirmText? = when (action) {
    com.muyuchat.feature.agent.workspace.AgentExecutablePackageAction.ENABLE ->
        AgentToolPackageConfirmText(
            R.string.agent_tool_pkg_confirm_enable_title,
            R.string.agent_tool_pkg_confirm_enable_body,
            R.string.agent_tool_pkg_confirm_enable_confirm
        )

    com.muyuchat.feature.agent.workspace.AgentExecutablePackageAction.DISABLE ->
        AgentToolPackageConfirmText(
            R.string.agent_tool_pkg_confirm_disable_title,
            R.string.agent_tool_pkg_confirm_disable_body,
            R.string.agent_tool_pkg_confirm_disable_confirm
        )

    com.muyuchat.feature.agent.workspace.AgentExecutablePackageAction.ROLLBACK ->
        AgentToolPackageConfirmText(
            R.string.agent_tool_pkg_confirm_rollback_title,
            R.string.agent_tool_pkg_confirm_rollback_body,
            R.string.agent_tool_pkg_confirm_rollback_confirm
        )

    com.muyuchat.feature.agent.workspace.AgentExecutablePackageAction.REVOKE ->
        AgentToolPackageConfirmText(
            R.string.agent_tool_pkg_confirm_revoke_title,
            R.string.agent_tool_pkg_confirm_revoke_body,
            R.string.agent_tool_pkg_confirm_revoke_confirm
        )

    com.muyuchat.feature.agent.workspace.AgentExecutablePackageAction.UNINSTALL ->
        AgentToolPackageConfirmText(
            R.string.agent_tool_pkg_confirm_uninstall_title,
            R.string.agent_tool_pkg_confirm_uninstall_body,
            R.string.agent_tool_pkg_confirm_uninstall_confirm
        )

    // 解除撤销无需确认：它是把包恢复到可用状态的非破坏性操作。
    com.muyuchat.feature.agent.workspace.AgentExecutablePackageAction.CLEAR_REVOCATION -> null
}

/** 审批状态资源 id（按状态码）。 */
@StringRes
internal fun agentApprovalStatusRes(code: String?): Int = when (code) {
    "pending" -> R.string.agent_approval_status_pending
    "approved" -> R.string.agent_approval_status_approved
    "denied" -> R.string.agent_approval_status_denied
    "expired" -> R.string.agent_approval_status_expired
    "consumed" -> R.string.agent_approval_status_consumed
    "invalidated" -> R.string.agent_approval_status_invalidated
    else -> 0
}

/** 审批状态标签（优先翻译，回退中文兜底）。 */
@Composable
internal fun agentApprovalStatusLabel(code: String?, fallback: String): String {
    val resId = agentApprovalStatusRes(code)
    return if (resId != 0) stringResource(resId) else fallback
}

/** MCP 表单校验的资源 id。 */
@StringRes
internal fun agentMcpFormRes(code: String?): Int = when (code) {
    "name_required" -> R.string.agent_mcp_form_name_required
    "name_too_long" -> R.string.agent_mcp_form_name_too_long
    "name_control_chars" -> R.string.agent_mcp_form_name_control_chars
    "endpoint_required" -> R.string.agent_mcp_form_endpoint_required
    "endpoint_too_long" -> R.string.agent_mcp_form_endpoint_too_long
    "endpoint_control_chars" -> R.string.agent_mcp_form_endpoint_control_chars
    "endpoint_scheme" -> R.string.agent_mcp_form_endpoint_scheme
    "endpoint_requires_https" -> R.string.agent_mcp_form_endpoint_requires_https
    else -> 0
}

/** MCP 表单校验文本：按码翻译；带上限的码传入数字。 */
@Composable
internal fun agentMcpFormText(code: String?, limit: Int, fallback: String): String {
    val resId = agentMcpFormRes(code)
    if (resId == 0) return fallback
    return if (code == "name_too_long" || code == "endpoint_too_long") {
        stringResource(resId, limit)
    } else {
        stringResource(resId)
    }
}

/** 工作区页面级通知的资源 id。 */
@StringRes
internal fun agentWorkspaceNoticeRes(code: String?): Int = when (code) {
    "goal_required" -> R.string.agent_ws_notice_goal_required
    "no_model" -> R.string.agent_ws_notice_no_model
    "protocol_unsupported" -> R.string.agent_ws_notice_protocol_unsupported
    "model_unloaded" -> R.string.agent_ws_notice_model_unloaded
    "offline_needs_network" -> R.string.agent_ws_notice_offline_needs_network
    "answer_required" -> R.string.agent_ws_notice_answer_required
    "export_saved" -> R.string.agent_ws_notice_export_saved
    "export_cancelled" -> R.string.agent_ws_notice_export_cancelled
    "import_done" -> R.string.agent_ws_notice_import_done
    "import_done_titled" -> R.string.agent_ws_notice_import_done_titled
    "task_deleted" -> R.string.agent_pkg_notice_deleted
    "package_saved" -> R.string.agent_pkg_notice_saved
    "export_task_not_found" -> R.string.agent_pkg_notice_task_not_found
    "delete_task_not_found" -> R.string.agent_pkg_notice_delete_not_found
    "import_cancelled" -> R.string.agent_pkg_notice_import_cancelled
    else -> 0
}

/**
 * 页面级通知文本：按码翻译，码缺失时回退中文原文。
 *
 * `import_done_titled` 的标题来自通知文案本身（`任务包已导入：X（已归档）`），
 * 所以这里从兜底串里取 `：` 后面的部分作为占位符参数——保持既有行为不变。
 */
@Composable
internal fun agentWorkspaceNoticeText(code: String?, fallback: String): String {
    val resId = agentWorkspaceNoticeRes(code)
    if (resId == 0) return fallback
    if (code == "import_done_titled") {
        val title = fallback.substringAfter('：', missingDelimiterValue = "")
            .substringBefore('（', missingDelimiterValue = "")
            .ifBlank { return fallback }
        return stringResource(resId, title)
    }
    return stringResource(resId)
}

/** 离线状态标签的资源 id（三种状态各不同）。 */
@StringRes
internal fun agentOfflineLabelRes(availableOffline: Boolean, conflict: Boolean): Int = when {
    conflict -> R.string.agent_model_offline_conflict
    availableOffline -> R.string.agent_offline_available
    else -> R.string.agent_offline_required
}

/** 工具包资源数量标签。 */
@Composable
internal fun agentToolPackageResourceLabel(count: Int): String =
    pluralStringResource(R.plurals.agent_tool_pkg_resource_count_p, count, count)

/** 运行统计：轮数资源（与步数分开，避免词序被烘焙）。 */
@StringRes
internal fun agentRunStatsRoundsRes(): Int = R.string.agent_run_stats_rounds

/** 运行统计：步数资源。 */
@StringRes
internal fun agentRunStatsStepsRes(): Int = R.string.agent_run_stats_steps
