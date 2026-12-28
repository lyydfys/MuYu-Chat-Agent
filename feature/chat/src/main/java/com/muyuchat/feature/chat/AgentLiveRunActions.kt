package com.muyuchat.feature.chat

/**
 * 运行卡上「接管」相关按钮的可见性。
 *
 * ## 为什么单独抽出来
 *
 * 这两个判断本来写在 `AgentLiveRunCard` 里，只能靠 androidTest 覆盖；而"暂停按钮该不该出现"
 * 是个纯判断，抽出来就能在 JVM 单测里穷举。卡片只在 `if` 里读结果。
 *
 * ## 规则
 *
 * - **暂停**只在运行中（`running == true`）且不在暂停态时出现：已暂停的卡片再点暂停没有意义；
 * - **继续**只在暂停态出现：停止中/完成中再点继续会被 owner 拒绝，不如不给按钮；
 * - 两者互斥 —— 同一时刻卡片只该给一个"把控制权交出去/拿回来"的入口。
 */
/** Identifies which user action timed out awaiting confirmation from the owner. */
internal enum class AgentPendingRunAction {
    STOP,
    PAUSE,
    CONTINUE,
    SWITCH_MAIN,
    RETRY_VIRTUAL,
    RECOVER_INTERJECTION,
    SUBMIT_INTERACTION
}

/**
 * Pure anti-double-tap gate for run control buttons.
 *
 * Blocks duplicate clicks while an action is already in-flight awaiting owner confirmation or
 * within [debounceMillis], preventing duplicate pause/continue/stop/surface-switch commands.
 */
internal class AgentRunActionDebounceGate(
    private val debounceMillis: Long = DEFAULT_ACTION_DEBOUNCE_MILLIS
) {
    private val lastTapAt = HashMap<AgentPendingRunAction, Long>()

    fun tryAcquire(action: AgentPendingRunAction, inFlight: Boolean, nowMillis: Long): Boolean {
        if (inFlight) return false
        val previous = lastTapAt[action]
        if (previous != null && nowMillis - previous in 0L until debounceMillis) {
            return false
        }
        lastTapAt[action] = nowMillis
        return true
    }

    fun reset(action: AgentPendingRunAction? = null) {
        if (action == null) lastTapAt.clear() else lastTapAt.remove(action)
    }

    companion object {
        const val DEFAULT_ACTION_DEBOUNCE_MILLIS: Long = 600L
    }
}

/** Returns true only when an ineffective interjection has a real commandId and recovery handler. */
internal fun shouldShowRecoverUnappliedInterjection(
    receipt: ChatAgentSteeringReceipt?,
    hasCallback: Boolean
): Boolean = hasCallback &&
    receipt != null &&
    receipt.commandId.isNotBlank() &&
    receipt.status == "INEFFECTIVE"

internal data class AgentLiveRunActions(
    val showPause: Boolean,
    val showContinue: Boolean,
    val showStop: Boolean = true,
    val showRecover: Boolean = false,
    val showSurfaceMismatchActions: Boolean = false
)

/**
 * Returns true when [reasonLabel] denotes a transient/recoverable pause or failure where offering
 * an explicit recovery button is honest and actionable.
 */
internal fun isRecoverableReason(reasonLabel: String): Boolean {
    val code = reasonLabel.removePrefix("reason:").trim()
    return code in RECOVERABLE_STOP_REASONS
}

/**
 * @param statusToken 运行状态 token（`RUNNING` / `PAUSED` / `STOPPING` …）
 * @param running 卡片是否仍在自走（决定脉冲点与暂停按钮）
 * @param reasonLabel 可选的原因 token（如 `reason:RESOURCE_BUSY`），决定是否提供恢复入口
 * @param hasSurfaceMismatch true 表示当前任务因执行载体不可用等待用户明确选择
 */
internal fun agentLiveRunActions(
    statusToken: String,
    running: Boolean,
    reasonLabel: String = "",
    hasSurfaceMismatch: Boolean = false
): AgentLiveRunActions {
    val isPaused = statusToken == AGENT_RUN_STATUS_PAUSED
    val isFailed = statusToken == "FAILED"
    return AgentLiveRunActions(
        showPause = running && !isPaused &&
            statusToken != "PAUSING" && statusToken != "STOPPING",
        showContinue = isPaused,
        showStop = statusToken != "SUCCEEDED" && !isFailed &&
            statusToken != "CANCELLED",
        showRecover = (isFailed || isPaused) && isRecoverableReason(reasonLabel),
        showSurfaceMismatchActions = hasSurfaceMismatch
    )
}

/** 暂停态的 status token（由 `ChatAgentLiveRunUi` 的构造方从 run state 生成）。 */
internal const val AGENT_RUN_STATUS_PAUSED: String = "PAUSED"

private val RECOVERABLE_STOP_REASONS = setOf(
    "RESOURCE_BUSY",
    "APPROVAL_EXPIRED",
    "APPROVAL_STALE",
    "FOREGROUND_SERVICE_UNAVAILABLE",
    "INTERRUPTED",
    "USER_REQUESTED"
)
