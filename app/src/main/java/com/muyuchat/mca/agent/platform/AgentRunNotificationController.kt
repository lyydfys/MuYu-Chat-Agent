package com.muyuchat.mca.agent.platform

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.muyuchat.core.agent.contract.AgentContract
import com.muyuchat.core.agent.contract.AgentError
import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.mca.McaGenerationForegroundService
import com.muyuchat.mca.R

/**
 * Pure wire representation of the Agent notification stop action. Only runId + epoch are carried;
 * goal, prompt, file path, reasoning text, model key and approval details must never enter the Intent.
 */
data class AgentStopAction(
    val runId: String,
    val epoch: Long
) {
    init {
        AgentContract.requireId(runId, "runId")
        require(epoch > 0L) { "run epoch must be positive" }
    }
}

data class AgentStopActionExtras(
    val runId: String,
    val epoch: Long
)

sealed interface AgentStopActionDecodeResult {
    data class Decoded(val action: AgentStopAction) : AgentStopActionDecodeResult

    data class Rejected(val reason: AgentStopRejectionReason) : AgentStopActionDecodeResult
}

enum class AgentStopRejectionReason {
    MALFORMED_ACTION,
    NO_ACTIVE_RUN,
    DIFFERENT_RUN,
    STALE_EPOCH
}

sealed interface AgentStopRouteResult {
    data class Accepted(val key: AgentStopAction) : AgentStopRouteResult

    data class Rejected(val reason: AgentStopRejectionReason) : AgentStopRouteResult
}

/** Pure intent/epoch codec. Android Intent is a thin carrier around this object. */
object AgentStopActionCodec {
    fun encode(action: AgentStopAction): AgentStopActionExtras =
        AgentStopActionExtras(runId = action.runId, epoch = action.epoch)

    fun decode(runId: String?, epoch: Long?): AgentStopActionDecodeResult {
        if (runId.isNullOrBlank() || !AgentContract.isValidId(runId) || epoch == null || epoch <= 0L) {
            return AgentStopActionDecodeResult.Rejected(AgentStopRejectionReason.MALFORMED_ACTION)
        }
        return AgentStopActionDecodeResult.Decoded(AgentStopAction(runId = runId, epoch = epoch))
    }
}

/**
 * The only place a stale notification is rejected. Routing compares the full `(runId, epoch)` with
 * the owner's current run: a different run is rejected and an older epoch of the same run is stale.
 */
object AgentRunStopRouter {
    fun route(
        decoded: AgentStopActionDecodeResult,
        activeRun: AgentStopAction?
    ): AgentStopRouteResult {
        val action = when (decoded) {
            is AgentStopActionDecodeResult.Rejected ->
                return AgentStopRouteResult.Rejected(decoded.reason)

            is AgentStopActionDecodeResult.Decoded -> decoded.action
        }
        if (activeRun == null) {
            return AgentStopRouteResult.Rejected(AgentStopRejectionReason.NO_ACTIVE_RUN)
        }
        if (activeRun.runId != action.runId) {
            return AgentStopRouteResult.Rejected(AgentStopRejectionReason.DIFFERENT_RUN)
        }
        if (activeRun.epoch != action.epoch) {
            return AgentStopRouteResult.Rejected(AgentStopRejectionReason.STALE_EPOCH)
        }
        return AgentStopRouteResult.Accepted(action)
    }
}

data class AgentNotificationContent(
    val title: String,
    val text: String,
    val ongoing: Boolean
)

/**
 * Generic, privacy-safe notification copy. The function only accepts a state, so no task-specific
 * text can be introduced accidentally.
 */
object AgentRunNotificationText {
    private const val TITLE = "MCA Agent"

    fun forState(state: AgentRunState): AgentNotificationContent {
        val text = when (state) {
            AgentRunState.RUNNING -> "Agent 正在执行任务"
            AgentRunState.WAITING_APPROVAL -> "Agent 等待授权"
            AgentRunState.WAITING_RESOURCE,
            AgentRunState.WAITING_USER,
            AgentRunState.QUEUED -> "Agent 正在等待"

            AgentRunState.PAUSING,
            AgentRunState.STOPPING -> "Agent 正在停止"

            AgentRunState.PAUSED,
            AgentRunState.NEEDS_REVIEW,
            AgentRunState.INTERRUPTED -> "Agent 已暂停"

            AgentRunState.SUCCEEDED -> "Agent 已完成"

            AgentRunState.FAILED,
            AgentRunState.CANCELLED,
            AgentRunState.SUPERSEDED -> "Agent 已结束"
        }
        val ongoing = state == AgentRunState.RUNNING ||
            state == AgentRunState.PAUSING ||
            state == AgentRunState.STOPPING
        return AgentNotificationContent(title = TITLE, text = text, ongoing = ongoing)
    }
}

sealed interface AgentNotificationResult {
    data class Updated(val state: AgentRunState, val stopActionAvailable: Boolean) : AgentNotificationResult

    data object Cancelled : AgentNotificationResult

    data object AlreadyClear : AgentNotificationResult

    data class Rejected(val reason: AgentStopRejectionReason) : AgentNotificationResult

    data class Unavailable(val error: AgentError) : AgentNotificationResult
}


/**
 * Android wire constants and Intent decoder used by the existing generation service after the
 * reported minimal service hunk. The pure codec above is what unit tests exercise.
 */
object AgentRunNotificationProtocol {
    /**
     * 「需要你」与运行状态卡共用的通知渠道。
     *
     * 放在协议对象上而不是某个控制器内部：渠道标识是跨进程、跨组件共享的 ABI，谁都可以新建
     * 一条同 id 渠道（Android 只认第一个），所以它必须有一个中立、稳定、不随实现类存亡而移动的家。
     * 共用渠道的级别固定为 LOW —— 提升共用渠道等于替用户改他已调过的偏好。
     */
    const val CHANNEL_ID = "mca_agent_runs"

    const val ACTION_STOP_RUN = "com.muyuchat.mca.agent.action.STOP_RUN"
    const val EXTRA_RUN_ID = "com.muyuchat.mca.agent.extra.RUN_ID"
    const val EXTRA_RUN_EPOCH = "com.muyuchat.mca.agent.extra.RUN_EPOCH"

    fun decodeStopIntent(intent: Intent?): AgentStopActionDecodeResult {
        val safeIntent = intent
            ?: return AgentStopActionDecodeResult.Rejected(AgentStopRejectionReason.MALFORMED_ACTION)
        if (safeIntent.action != ACTION_STOP_RUN) {
            return AgentStopActionDecodeResult.Rejected(AgentStopRejectionReason.MALFORMED_ACTION)
        }
        val runId = safeIntent.getStringExtra(EXTRA_RUN_ID)
        val epoch = if (safeIntent.hasExtra(EXTRA_RUN_EPOCH)) {
            safeIntent.getLongExtra(EXTRA_RUN_EPOCH, -1L)
        } else {
            null
        }
        return AgentStopActionCodec.decode(runId, epoch)
    }
}