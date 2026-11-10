package com.muyuchat.mca.agent.platform

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentRunState

/**
 * Ambient status for the agent turn that is running right now, carried by the foreground service
 * notification that already backs agent execution.
 *
 * ## Why this shares the service's notification slot
 *
 * `AgentRunProcessGuard` + `AgentForegroundLeaseController` already keep
 * `McaGenerationForegroundService` in the foreground for the duration of a run, and that service
 * already posts a notification on [CHANNEL_ID] / [NOTIFICATION_ID] with a working "停止" action.
 * Posting a second, separate status card would mean two cards for one run — so this writes into the
 * same slot: Android keeps the foreground association on that id while the content is replaced.
 *
 * ## Why the chat page alone is not enough
 *
 * The agent drives the phone: it presses Home and opens other apps, so the MCA window is in the
 * background for most of a run. An in-chat progress card is off screen exactly when the user wants to
 * know whether anything is happening. On a real run the phone showed the launcher for 48 seconds and
 * the only feedback was silence.
 *
 * ## Deliberate choices
 *
 * - **Chronometer, not a fake percentage.** The runtime exposes no total step count, so a bar would
 *   be invented progress. A running timer anchored at the run's creation time is truthful.
 * - **State text, not task text.** The copy is derived from [AgentRunState] only, so a card on a
 *   locked screen cannot leak the goal.
 * - **Stop action preserved.** The service's card owns the one control that matters; replacing the
 *   content without re-adding it would silently remove the ability to stop an agent from the shade.
 * - **Never throws.** A missing POST_NOTIFICATIONS grant, a disabled channel or a missing foreground
 *   service must not fail a run; every call is guarded.
 */
class AgentRunStatusNotifier(private val context: Context) {

    private val manager: NotificationManager? =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager

    private var shownRunId: String? = null
    private var shownState: AgentRunState? = null

    /**
     * Publishes or refreshes the status card for [run].
     *
     * Call this *after* the process guard has updated: when a run stops being self-propelling the
     * guard releases the foreground service (which removes the card), so writing first would be
     * erased immediately.
     */
    fun update(run: AgentRun) {
        val manager = manager ?: return
        runCatching {
            ensureChannel(manager)
            manager.notify(NOTIFICATION_ID, build(run))
            shownRunId = run.runId
            shownState = run.state
        }
    }

    /** True when this update would visibly change the card, so callers can skip redundant posts. */
    fun wouldChange(run: AgentRun): Boolean =
        shownRunId != run.runId || shownState != run.state

    /** Removes the card. Safe to call for a run that never had one. */
    fun clear() {
        val manager = manager ?: return
        runCatching { manager.cancel(NOTIFICATION_ID) }
        shownRunId = null
        shownState = null
    }

    private fun ensureChannel(manager: NotificationManager) {
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_LOW).apply {
                description = CHANNEL_DESCRIPTION
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }
        )
    }

    private fun build(run: AgentRun): Notification {
        val selfPropelling = isSelfPropelling(run.state)
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(TITLE)
            .setContentText(describe(run.state))
            // Anchored at the run's start so the timer counts the whole turn instead of restarting
            // on every state change.
            .setWhen(run.createdAtMillis)
            .setUsesChronometer(selfPropelling)
            .setOnlyAlertOnce(true)
            .setOngoing(selfPropelling)
            .setAutoCancel(false)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
        if (selfPropelling) {
            builder.setProgress(0, 0, true)
        }
        openAppIntent()?.let(builder::setContentIntent)
        stopAction(run)?.let { builder.addAction(0, "停止", it) }
        return builder.build()
    }

    private fun openAppIntent(): PendingIntent? {
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: return null
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return runCatching {
            PendingIntent.getActivity(
                context,
                OPEN_REQUEST_CODE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }.getOrNull()
    }

    /**
     * The same wire action `McaGenerationForegroundService` handles, so a stop tapped on this card
     * reaches the same router as the one the service draws.
     */
    private fun stopAction(run: AgentRun): PendingIntent? {
        val intent = Intent(context, com.muyuchat.mca.McaGenerationForegroundService::class.java)
            .setAction(AgentRunNotificationProtocol.ACTION_STOP_RUN)
            .putExtra(AgentRunNotificationProtocol.EXTRA_RUN_ID, run.runId)
            .putExtra(AgentRunNotificationProtocol.EXTRA_RUN_EPOCH, run.epoch)
        return runCatching {
            PendingIntent.getService(
                context,
                STOP_REQUEST_CODE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }.getOrNull()
    }

    private fun describe(state: AgentRunState): String = when (state) {
        AgentRunState.RUNNING -> "Agent 正在执行"
        AgentRunState.QUEUED -> "Agent 排队中"
        AgentRunState.WAITING_RESOURCE -> "Agent 等待资源"
        AgentRunState.WAITING_APPROVAL -> "Agent 等待你授权"
        AgentRunState.WAITING_USER -> "Agent 等待你答复"
        AgentRunState.PAUSING -> "Agent 正在暂停"
        AgentRunState.STOPPING -> "Agent 正在停止"
        AgentRunState.PAUSED -> "Agent 已暂停"
        AgentRunState.NEEDS_REVIEW -> "Agent 待确认"
        AgentRunState.SUCCEEDED -> "Agent 已完成"
        AgentRunState.FAILED -> "Agent 失败"
        AgentRunState.CANCELLED -> "Agent 已取消"
        AgentRunState.SUPERSEDED -> "Agent 已被新任务接替"
        AgentRunState.INTERRUPTED -> "Agent 已中断"
    }

    /** Only a self-propelling run gets a spinner and an un-dismissable card. */
    private fun isSelfPropelling(state: AgentRunState): Boolean = when (state) {
        AgentRunState.RUNNING,
        AgentRunState.PAUSING,
        AgentRunState.STOPPING -> true

        else -> false
    }

    private companion object {
        /**
         * The foreground service's own slot. Sharing it is the whole point: one run, one card.
         * Kept in sync with `McaGenerationForegroundService`.
         */
        const val CHANNEL_ID = "mca_generation"
        const val CHANNEL_NAME = "MCA 生成任务"
        const val CHANNEL_DESCRIPTION = "本地生成与 Agent 任务的后台运行状态"
        const val NOTIFICATION_ID = 11438

        const val TITLE = "MCA Agent"

        const val OPEN_REQUEST_CODE = 0x41
        const val STOP_REQUEST_CODE = 0x42
    }
}
