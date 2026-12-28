package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentError
import com.muyuchat.core.agent.contract.AgentErrorCodes
import com.muyuchat.core.agent.contract.AgentPauseReason

/**
 * Nine canonical runtime failure causes for user-facing recovery guidance.
 *
 * Pure classifier only: it executes no I/O, retries nothing automatically, and grants no
 * permission. Callers present [AgentRecoveryPlan] to the user or orchestrate explicit recovery.
 */
enum class AgentFailureCause {
    MODEL_UNRESPONSIVE,
    CONTEXT_OVERFLOW,
    TOOL_EXCEPTION,
    SYSTEM_PERMISSION_CHANGED,
    FGS_UNAVAILABLE,
    APP_LAUNCH_FAILURE,
    VIRTUAL_SCREEN_INVALID,
    NETWORK_ERROR,
    MODEL_RESOURCE_BUSY
}

/** Safe, explicit recovery actions offered for a classified failure. */
enum class AgentRecoveryAction {
    RETRY_SAFE,
    VERIFY_STATE_THEN_RETRY,
    CONTINUE_WITH_SUMMARY,
    TRIM_OR_NEW_SESSION,
    REQUEST_PERMISSION,
    RETURN_TO_FOREGROUND,
    RECREATE_VIRTUAL_SCREEN,
    FALLBACK_MAIN_SCREEN,
    CHECK_APP_INSTALLED,
    CHECK_NETWORK,
    WAIT_FOR_RESOURCE,
    SWITCH_MODEL,
    STOP_AND_REVIEW
}

/**
 * Actionable recovery plan for one classified failure.
 *
 * @property verifyExternalStateBeforeRetry true whenever an external side effect (device action,
 *   app launch, virtual screen operation, or remote write) may already have taken place and must
 *   be inspected before retrying.
 */
data class AgentRecoveryPlan(
    val cause: AgentFailureCause,
    val userMessage: String,
    val retryable: Boolean,
    val safeActions: List<AgentRecoveryAction>,
    val verifyExternalStateBeforeRetry: Boolean,
    val recommendedPauseReason: AgentPauseReason
)

/**
 * Deterministic failure-cause classifier and recovery plan mapper covering all nine failure modes.
 */
object AgentRecoveryStrategy {

    fun defaultSideEffectRisk(cause: AgentFailureCause): Boolean = when (cause) {
        AgentFailureCause.TOOL_EXCEPTION,
        AgentFailureCause.APP_LAUNCH_FAILURE,
        AgentFailureCause.VIRTUAL_SCREEN_INVALID -> true

        AgentFailureCause.MODEL_UNRESPONSIVE,
        AgentFailureCause.CONTEXT_OVERFLOW,
        AgentFailureCause.SYSTEM_PERMISSION_CHANGED,
        AgentFailureCause.FGS_UNAVAILABLE,
        AgentFailureCause.NETWORK_ERROR,
        AgentFailureCause.MODEL_RESOURCE_BUSY -> false
    }

    /** Maps a known [cause] into a user-visible [AgentRecoveryPlan]. */
    fun planFor(
        cause: AgentFailureCause,
        possibleSideEffects: Boolean = defaultSideEffectRisk(cause)
    ): AgentRecoveryPlan = when (cause) {
        AgentFailureCause.MODEL_UNRESPONSIVE -> AgentRecoveryPlan(
            cause = cause,
            userMessage = "模型长时间未响应，当前步骤已暂停，可重试或切换模型。",
            retryable = true,
            safeActions = if (possibleSideEffects) {
                listOf(
                    AgentRecoveryAction.VERIFY_STATE_THEN_RETRY,
                    AgentRecoveryAction.CONTINUE_WITH_SUMMARY,
                    AgentRecoveryAction.SWITCH_MODEL
                )
            } else {
                listOf(
                    AgentRecoveryAction.RETRY_SAFE,
                    AgentRecoveryAction.CONTINUE_WITH_SUMMARY,
                    AgentRecoveryAction.SWITCH_MODEL
                )
            },
            verifyExternalStateBeforeRetry = possibleSideEffects,
            recommendedPauseReason = AgentPauseReason.BUDGET_LIMIT
        )

        AgentFailureCause.CONTEXT_OVERFLOW -> AgentRecoveryPlan(
            cause = cause,
            userMessage = "上下文已超出模型窗口限制，请先整理进度后继续，或新建会话。",
            retryable = false,
            safeActions = listOf(
                AgentRecoveryAction.CONTINUE_WITH_SUMMARY,
                AgentRecoveryAction.TRIM_OR_NEW_SESSION
            ),
            verifyExternalStateBeforeRetry = false,
            recommendedPauseReason = AgentPauseReason.CONTEXT_LIMIT
        )

        AgentFailureCause.TOOL_EXCEPTION -> AgentRecoveryPlan(
            cause = cause,
            userMessage = if (possibleSideEffects) {
                "工具执行异常，外部状态可能已改变，请先确认当前状态后再决定是否重试。"
            } else {
                "工具执行失败，未产生外部副作用，可安全重试或检查参数。"
            },
            retryable = !possibleSideEffects,
            safeActions = if (possibleSideEffects) {
                listOf(
                    AgentRecoveryAction.VERIFY_STATE_THEN_RETRY,
                    AgentRecoveryAction.STOP_AND_REVIEW
                )
            } else {
                listOf(
                    AgentRecoveryAction.RETRY_SAFE,
                    AgentRecoveryAction.STOP_AND_REVIEW
                )
            },
            verifyExternalStateBeforeRetry = possibleSideEffects,
            recommendedPauseReason = AgentPauseReason.UNKNOWN
        )

        AgentFailureCause.SYSTEM_PERMISSION_CHANGED -> AgentRecoveryPlan(
            cause = cause,
            userMessage = "系统权限或授权范围已变化，需要重新授权后才能继续执行。",
            retryable = false,
            safeActions = listOf(
                AgentRecoveryAction.REQUEST_PERMISSION,
                AgentRecoveryAction.STOP_AND_REVIEW
            ),
            verifyExternalStateBeforeRetry = false,
            recommendedPauseReason = AgentPauseReason.APPROVAL_STALE
        )

        AgentFailureCause.FGS_UNAVAILABLE -> AgentRecoveryPlan(
            cause = cause,
            userMessage = "后台保活服务当前不可用，任务已暂停，请回到前台后继续。",
            retryable = true,
            safeActions = listOf(
                AgentRecoveryAction.RETURN_TO_FOREGROUND,
                AgentRecoveryAction.RETRY_SAFE
            ),
            verifyExternalStateBeforeRetry = false,
            recommendedPauseReason = AgentPauseReason.FOREGROUND_SERVICE_UNAVAILABLE
        )

        AgentFailureCause.APP_LAUNCH_FAILURE -> AgentRecoveryPlan(
            cause = cause,
            userMessage = "目标应用启动失败，请确认应用是否已安装及当前前台状态后再重试。",
            retryable = true,
            safeActions = listOf(
                AgentRecoveryAction.VERIFY_STATE_THEN_RETRY,
                AgentRecoveryAction.CHECK_APP_INSTALLED,
                AgentRecoveryAction.STOP_AND_REVIEW
            ),
            verifyExternalStateBeforeRetry = true,
            recommendedPauseReason = AgentPauseReason.UNKNOWN
        )

        AgentFailureCause.VIRTUAL_SCREEN_INVALID -> AgentRecoveryPlan(
            cause = cause,
            userMessage = "虚拟屏会话已失效，请确认目标应用状态后重建虚拟屏或切回主屏。",
            retryable = true,
            safeActions = listOf(
                AgentRecoveryAction.VERIFY_STATE_THEN_RETRY,
                AgentRecoveryAction.RECREATE_VIRTUAL_SCREEN,
                AgentRecoveryAction.FALLBACK_MAIN_SCREEN
            ),
            verifyExternalStateBeforeRetry = true,
            recommendedPauseReason = AgentPauseReason.RESOURCE_BUSY
        )

        AgentFailureCause.NETWORK_ERROR -> AgentRecoveryPlan(
            cause = cause,
            userMessage = if (possibleSideEffects) {
                "网络异常中断，请求可能已发送至远端，请先核实结果再重试。"
            } else {
                "网络连接异常，请检查网络状态后重试。"
            },
            retryable = !possibleSideEffects,
            safeActions = if (possibleSideEffects) {
                listOf(
                    AgentRecoveryAction.VERIFY_STATE_THEN_RETRY,
                    AgentRecoveryAction.CHECK_NETWORK
                )
            } else {
                listOf(
                    AgentRecoveryAction.CHECK_NETWORK,
                    AgentRecoveryAction.RETRY_SAFE
                )
            },
            verifyExternalStateBeforeRetry = possibleSideEffects,
            recommendedPauseReason = AgentPauseReason.UNKNOWN
        )

        AgentFailureCause.MODEL_RESOURCE_BUSY -> AgentRecoveryPlan(
            cause = cause,
            userMessage = "模型资源正被占用，请稍候重试或切换其他可用模型。",
            retryable = true,
            safeActions = listOf(
                AgentRecoveryAction.WAIT_FOR_RESOURCE,
                AgentRecoveryAction.RETRY_SAFE,
                AgentRecoveryAction.SWITCH_MODEL
            ),
            verifyExternalStateBeforeRetry = false,
            recommendedPauseReason = AgentPauseReason.RESOURCE_BUSY
        )
    }

    /** Classifies an [AgentError], [AgentPauseReason], and optional [detailHint]. */
    fun classify(
        error: AgentError?,
        pauseReason: AgentPauseReason = AgentPauseReason.NONE,
        detailHint: String? = null
    ): AgentFailureCause {
        val code = error?.code.orEmpty()
        val hint = buildString {
            detailHint?.let { append(it).append(' ') }
            error?.causeRef?.let { append(it).append(' ') }
            error?.safeMessage?.let { append(it) }
        }.lowercase()

        return when {
            pauseReason == AgentPauseReason.FOREGROUND_SERVICE_UNAVAILABLE ||
                hint.contains("foreground_service") ||
                hint.contains("fgs") -> AgentFailureCause.FGS_UNAVAILABLE

            pauseReason == AgentPauseReason.CONTEXT_LIMIT ||
                code == AgentErrorCodes.MODEL_CONTEXT_LIMIT ||
                hint.contains("context_limit") ||
                hint.contains("context overflow") -> AgentFailureCause.CONTEXT_OVERFLOW

            code == AgentErrorCodes.PERMISSION_DENIED ||
                code == AgentErrorCodes.PERMISSION_EXPIRED ||
                code == AgentErrorCodes.PERMISSION_SCOPE_REVOKED ||
                code == AgentErrorCodes.PERMISSION_ARGUMENTS_CHANGED ||
                code == AgentErrorCodes.PERMISSION_DENIED_LOOP ||
                pauseReason == AgentPauseReason.APPROVAL_EXPIRED ||
                pauseReason == AgentPauseReason.APPROVAL_STALE ||
                pauseReason == AgentPauseReason.PERMISSION_DENIED_LOOP ||
                hint.contains("permission") ||
                hint.contains("accessibility") -> AgentFailureCause.SYSTEM_PERMISSION_CHANGED

            hint.contains("virtual_screen") ||
                hint.contains("virtual screen") ||
                hint.contains("vscreen") ||
                hint.contains("display_invalid") ||
                hint.contains("display invalid") -> AgentFailureCause.VIRTUAL_SCREEN_INVALID

            hint.contains("app_launch") ||
                hint.contains("launch_app") ||
                hint.contains("launch failed") ||
                hint.contains("activity not found") ||
                hint.contains("package not found") -> AgentFailureCause.APP_LAUNCH_FAILURE

            code == AgentErrorCodes.RESOURCE_BUSY ||
                pauseReason == AgentPauseReason.RESOURCE_BUSY ||
                hint.contains("model_busy") ||
                hint.contains("resource_busy") -> AgentFailureCause.MODEL_RESOURCE_BUSY

            code == AgentErrorCodes.BUDGET_TIME_LIMIT ||
                code == AgentErrorCodes.BUDGET_STEP_TIMEOUT ||
                hint.contains("model_wall_timeout") ||
                hint.contains("unresponsive") ||
                hint.contains("model timeout") -> AgentFailureCause.MODEL_UNRESPONSIVE

            code == AgentErrorCodes.POLICY_OFFLINE ||
                code == AgentErrorCodes.POLICY_EGRESS_DENIED ||
                code == AgentErrorCodes.MODEL_TERMINAL_UNVERIFIED ||
                hint.contains("network") ||
                hint.contains("socket") ||
                hint.contains("dns") ||
                hint.contains("unreachable") ||
                hint.contains("connection reset") ||
                hint.contains("http") -> AgentFailureCause.NETWORK_ERROR

            code == AgentErrorCodes.TOOL_FAILED ||
                code == AgentErrorCodes.TOOL_TIMEOUT ||
                code == AgentErrorCodes.TOOL_RESULT_UNKNOWN ||
                code == AgentErrorCodes.TOOL_INPUT_INVALID ||
                code == AgentErrorCodes.TOOL_NOT_FOUND -> AgentFailureCause.TOOL_EXCEPTION

            else -> AgentFailureCause.TOOL_EXCEPTION
        }
    }

    /** Convenience classifier + plan lookup preserving [AgentError.possibleSideEffects]. */
    fun planForError(
        error: AgentError?,
        pauseReason: AgentPauseReason = AgentPauseReason.NONE,
        detailHint: String? = null
    ): AgentRecoveryPlan {
        val cause = classify(error, pauseReason, detailHint)
        val hasSideEffects = when {
            error?.code == AgentErrorCodes.TOOL_RESULT_UNKNOWN -> true
            error?.code == AgentErrorCodes.TOOL_TIMEOUT -> true
            error != null -> error.possibleSideEffects
            else -> defaultSideEffectRisk(cause)
        }
        return planFor(cause, hasSideEffects)
    }
}
