package com.muyuchat.mca.agent.platform

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentRunState

/**
 * Ambient status for the agent turn that is running right now.
 *
 * ## Why the chat page is not enough
 *
 * The agent drives the phone: it presses Home, opens other apps, scrolls. During almost all of that
 * the MCA window is in the background, so an in-chat progress card is literally off screen exactly
 * when the user wants to know whether anything is happening. On a real run the phone showed the
 * launcher for 48 seconds and the only "feedback" was silence.
 *
 * A notification is the one surface that stays visible while another app is in front. This is the
 * same shape Mika/IRIDIS use: a persistent, silent status card that survives the agent leaving the
 * app.
 *
 * ## Deliberate choices
 *
 * - **Chronometer, not a fake percentage.** The runtime does not expose a total step count, so a bar
 *   would be invented progress. A running timer is a truthful "still working" signal.
 * - **Silent and low importance.** This fires many times per run; alerting each update would be
 *   noise. The channel is created once with IMPORTANCE_LOW.
 * - **Generic text only.** The copy is derived from `AgentRunState` and nothing task-specific, so a
 *   notification on a lock screen cannot leak a goal.
 * - **Never throws.** A missing POST_NOTIFICATIONS grant or a disabled channel must not fail a run;
 *   every call is guarded.
 */
class AgentRunStatusNotifier(private val context: Context) {

    private val manager: NotificationManager? =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager

    private var shownRunId: String? = null
    private var shownState: AgentRunState? = null
    private var shownStepCount: Int = -1

    /**
     * Publishes or refreshes the status card for [run].
     *
     * [stepCount] is what makes the card feel alive beyond the timer; -1 means "unknown", which just
     * leaves the counter out instead of printing a made-up number.
     */
    fun update(run: AgentRun, stepCount: Int = -1) {
        val manager = manager ?: return
        runCatching {
            ensureChannel(manager)
            val notification = build(run, stepCount)
            manager.notify(NOTIFICATION_ID, notification)
            shownRunId = run.runId
            shownState = run.state
            shownStepCount = stepCount
        }
    }

    /** True when this update would visibly change the card, so callers can skip redundant posts. */
    fun wouldChange(run: AgentRun, stepCount: Int = -1): Boolean =
        shownRunId != run.runId || shownState != run.state || shownStepCount != stepCount

    /** Removes the card. Safe to call for a run that never had one. */
    fun clear() {
        val manager = manager ?: return
        runCatching { manager.cancel(NOTIFICATION_ID) }
        shownRunId = null
        shownState = null
        shownStepCount = -1
    }

    private fun ensureChannel(manager: NotificationManager) {
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = CHANNEL_DESCRIPTION
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }
        )
    }

    private fun build(run: AgentRun, stepCount: Int): Notification {
        val text = describe(run.state, stepCount)
        val openApp = context.packageManager.getLaunchIntentForPackage(context.packageName)
        val contentIntent = openApp?.let {
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            PendingIntent.getActivity(
                context,
                0,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("MCA Agent")
            .setContentText(text)
            // A live timer is the honest "it is still working" signal; see the class note.
            .setUsesChronometer(true)
            .setWhen(run.updatedAtMillis)
            .setOnlyAlertOnce(true)
            .setOngoing(isOngoing(run.state))
            .setAutoCancel(false)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
        if (isOngoing(run.state)) {
            builder.setProgress(0, 0, true)
        }
        if (contentIntent != null) builder.setContentIntent(contentIntent)
        return builder.build()
    }

    private fun describe(state: AgentRunState, stepCount: Int): String {
        val base = when (state) {
            AgentRunState.RUNNING -> "正在执行"
            AgentRunState.QUEUED -> "排队中"
            AgentRunState.WAITING_RESOURCE -> "等待资源"
            AgentRunState.WAITING_APPROVAL -> "等待你授权"
            AgentRunState.WAITING_USER -> "等待你答复"
            AgentRunState.PAUSING -> "正在暂停"
            AgentRunState.STOPPING -> "正在停止"
            AgentRunState.PAUSED -> "已暂停"
            AgentRunState.NEEDS_REVIEW -> "待确认"
            AgentRunState.SUCCEEDED -> "已完成"
            AgentRunState.FAILED -> "失败"
            AgentRunState.CANCELLED -> "已取消"
            AgentRunState.SUPERSEDED -> "已被新任务接替"
            AgentRunState.INTERRUPTED -> "已中断"
        }
        return if (stepCount > 0) "$base · 第 $stepCount 步" else base
    }

    /** Only a self-propelling run gets a spinner and an un-dismissable card. */
    private fun isOngoing(state: AgentRunState): Boolean = when (state) {
        AgentRunState.RUNNING,
        AgentRunState.QUEUED,
        AgentRunState.WAITING_RESOURCE,
        AgentRunState.WAITING_APPROVAL,
        AgentRunState.WAITING_USER,
        AgentRunState.PAUSING,
        AgentRunState.STOPPING -> true

        else -> false
    }

    private companion object {
        const val CHANNEL_ID = "mca_agent_run_status"
        const val CHANNEL_NAME = "Agent 运行状态"
        const val CHANNEL_DESCRIPTION = "Agent 执行任务时的实时状态，可在其他应用之上看到进度"

        /**
         * One at a time: the runtime serializes runs behind a single owner slot, so a second card
         * would always be stale.
         */
        const val NOTIFICATION_ID = 0x4D4341
    }
}
