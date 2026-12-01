package com.muyuchat.feature.agent.workspace

import java.util.Locale

/** Operation currently owned by [AgentMcpCoordinator]; at most one is in flight. */
enum class AgentMcpOperationKind { LISTING, ADD, TOGGLE, NETWORK, REMOVE }

data class AgentMcpAdminErrorUi(
    val code: String,
    val message: String
)

/** Editable add-dialog state; a rejected submit keeps the draft and its safe message. */
data class AgentMcpAddDraftUi(
    val displayName: String = "",
    val endpoint: String = "",
    val allowLocal: Boolean = false,
    val bearerToken: String = "",
    val validationMessage: String? = null,
    /** [validationMessage] 的稳定码，供渲染层翻译。 */
    val validationCode: String? = null,
    /** 带上限的码（`name_too_long` / `endpoint_too_long`）需要的数字。 */
    val validationLimit: Int = 0
)

data class AgentMcpRemoveConfirmationUi(
    val serverId: String,
    val displayName: String
)

/** Projected row for the MCP list; endpoints are shown as text, never opened or probed. */
data class AgentMcpUiItem(
    val serverId: String,
    val displayName: String,
    val endpoint: String,
    val enabled: Boolean,
    val allowLocal: Boolean,
    val statusLabel: String,
    val allowAgentNetwork: Boolean = false
)

data class AgentMcpUiState(
    val visible: Boolean = false,
    val loading: Boolean = false,
    val servers: List<AgentMcpUiItem> = emptyList(),
    val busy: AgentMcpOperationKind? = null,
    val error: AgentMcpAdminErrorUi? = null,
    val notice: String? = null,
    /** [notice] 的稳定码；有它时渲染层按码翻译。 */
    val noticeCode: String? = null,
    /** 码附带的动态值（如 Skill/服务器名）。 */
    val noticeArg: String? = null,
    val addDraft: AgentMcpAddDraftUi? = null,
    val removeConfirmation: AgentMcpRemoveConfirmationUi? = null
) {
    val empty: Boolean get() = !loading && servers.isEmpty()

    val enabledCount: Int get() = servers.count { it.enabled }

    val canAdd: Boolean get() = busy == null && addDraft == null

    fun canToggle(): Boolean = busy == null

    fun canRemove(): Boolean = busy == null
}

internal data class AgentMcpProjectionInput(
    val visible: Boolean = false,
    val loading: Boolean = false,
    val servers: List<AgentMcpServerItem> = emptyList(),
    val busy: AgentMcpOperationKind? = null,
    val error: AgentMcpAdminErrorUi? = null,
    val notice: String? = null,
    /** [notice] 的稳定码；有它时渲染层按码翻译。 */
    val noticeCode: String? = null,
    /** 码附带的动态值（如 Skill/服务器名）。 */
    val noticeArg: String? = null,
    val addDraft: AgentMcpAddDraftUi? = null,
    val removeConfirmation: AgentMcpRemoveConfirmationUi? = null
)

internal fun projectMcpState(input: AgentMcpProjectionInput): AgentMcpUiState = AgentMcpUiState(
    visible = input.visible,
    loading = input.loading,
    servers = input.servers.map(::projectMcpServer)
        .sortedWith(compareBy({ it.displayName.lowercase(Locale.ROOT) }, { it.serverId })),
    busy = input.busy,
    error = input.error,
    notice = input.notice,
    addDraft = input.addDraft,
    removeConfirmation = input.removeConfirmation
)

internal fun projectMcpServer(item: AgentMcpServerItem): AgentMcpUiItem = AgentMcpUiItem(
    serverId = item.serverId,
    displayName = item.displayName.take(AgentMcpAdminLimits.MAX_DISPLAY_NAME_CHARS),
    endpoint = item.endpoint.take(AgentMcpAdminLimits.MAX_ENDPOINT_CHARS),
    enabled = item.enabled,
    allowLocal = item.allowLocal,
    statusLabel = item.statusLabel?.takeIf { it.isNotBlank() }
        ?: if (item.enabled) "已启用" else "已停用",
    allowAgentNetwork = item.allowAgentNetwork
)

/**
 * Fast, user-safe form validation for the add dialog. The host store remains authoritative for the
 * full endpoint policy (credentials/query/fragments/private-host rules); a port rejection is shown
 * in the same dialog without closing it.
 */
/**
 * MCP 添加表单的本地校验结果：稳定码 + 可选数字上限。
 *
 * 判据留在这里一处；文案由渲染层按码翻译（表单里的提示必须跟随界面语言）。
 */
internal data class AgentMcpValidationError(
    val code: String,
    val limit: Int = 0
)

internal fun mcpDraftValidationErrorCode(
    displayName: String,
    endpoint: String,
    allowLocal: Boolean
): AgentMcpValidationError? {
    val name = displayName.trim()
    if (name.isEmpty()) return AgentMcpValidationError("name_required")
    if (name.length > AgentMcpAdminLimits.MAX_DISPLAY_NAME_CHARS) {
        return AgentMcpValidationError(
            "name_too_long",
            AgentMcpAdminLimits.MAX_DISPLAY_NAME_CHARS
        )
    }
    if (name.any { it == '\n' || it == '\r' || it.isISOControl() }) {
        return AgentMcpValidationError("name_control_chars")
    }
    val url = endpoint.trim()
    if (url.isEmpty()) return AgentMcpValidationError("endpoint_required")
    if (url.length > AgentMcpAdminLimits.MAX_ENDPOINT_CHARS) {
        return AgentMcpValidationError("endpoint_too_long", AgentMcpAdminLimits.MAX_ENDPOINT_CHARS)
    }
    if (url.any { it.isISOControl() }) return AgentMcpValidationError("endpoint_control_chars")
    val https = url.startsWith("https://", ignoreCase = true)
    val http = url.startsWith("http://", ignoreCase = true)
    if (!https && !http) return AgentMcpValidationError("endpoint_scheme")
    if (!https && !allowLocal) return AgentMcpValidationError("endpoint_requires_https")
    return null
}

/** 中文兜底（既有调用方仍在用；渲染侧应优先用 [mcpDraftValidationErrorCode]）。 */
internal fun mcpDraftValidationError(
    displayName: String,
    endpoint: String,
    allowLocal: Boolean
): String? {
    val error = mcpDraftValidationErrorCode(displayName, endpoint, allowLocal) ?: return null
    return when (error.code) {
        "name_required" -> "请输入服务器名称。"
        "name_too_long" -> "名称不能超过 ${error.limit} 个字符。"
        "name_control_chars" -> "名称只能是一行，不能包含控制字符。"
        "endpoint_required" -> "请输入 MCP 端点地址。"
        "endpoint_too_long" -> "端点地址不能超过 ${error.limit} 个字符。"
        "endpoint_control_chars" -> "端点地址不能包含控制字符。"
        "endpoint_scheme" -> "端点必须以 https:// 开头（本地服务器可使用 http://）。"
        "endpoint_requires_https" -> "远程服务器必须使用 HTTPS 地址。"
        else -> ""
    }
}

internal fun normalizedMcpDisplayName(value: String): String = value.trim()

internal fun normalizedMcpEndpoint(value: String): String = value.trim()
