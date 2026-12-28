package com.muyuchat.mca.agent.notify

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.mca.R
import com.muyuchat.mca.agent.platform.AgentRunNotificationProtocol

/**
 * 通知的 Android 线上表示：只有 runId / epoch / 会话 id 三个字段进 Intent。
 *
 * 为什么用 `setData` 而不是只靠 extra：不同任务必须落到不同的 PendingIntent，
 * 否则 FLAG_UPDATE_CURRENT 会把上一条任务的 extra 覆盖成新任务的，
 * 于是"点开旧通知却进了新会话"——正是要防的错配。
 */
object AgentAttentionIntents {
    const val ACTION_OPEN = "com.muyuchat.mca.agent.action.ATTENTION_OPEN"
    const val EXTRA_RUN_ID = "com.muyuchat.mca.agent.extra.ATTENTION_RUN_ID"
    const val EXTRA_RUN_EPOCH = "com.muyuchat.mca.agent.extra.ATTENTION_RUN_EPOCH"
    const val EXTRA_SESSION_ID = "com.muyuchat.mca.agent.extra.ATTENTION_SESSION_ID"

    /**
     * 复用包名的启动 Intent（不新建 Activity）。SINGLE_TOP + CLEAR_TOP 保证已在运行时
     * 只触发 `onNewIntent`，不会堆出第二个聊天页。
     */
    fun openIntent(context: Context, target: AgentAttentionTarget): Intent? {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: return null
        launch.action = ACTION_OPEN
        // 每条任务一个独立 data，避免更新复用同一条 PendingIntent 时串味。
        launch.data = Uri.parse(
            "mca://agent-attention/" + target.runId + "/" + target.epoch
        )
        launch.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
        )
        launch.putExtra(EXTRA_RUN_ID, target.runId)
        launch.putExtra(EXTRA_RUN_EPOCH, target.epoch)
        target.sessionId?.let { launch.putExtra(EXTRA_SESSION_ID, it) }
        return launch
    }

    /**
     * 读取并**清空**携带的身份，保证同一次点按只被消费一次。
     *
     * 为什么不校验 action：启动 Intent 的 action 由包管理器决定（通常保持 LAUNCHER），
     * 强行改写 action 反而可能让系统解析不到入口；这里只认三个 extra，
     * 而缺失/残缺的 extra 一律返回 null——宁可只打开应用，也不拿半截身份去导航。
     */
    fun consume(intent: Intent?): AgentAttentionTarget? {
        val safe = intent ?: return null
        val runId = safe.getStringExtra(EXTRA_RUN_ID)
        val epoch = if (safe.hasExtra(EXTRA_RUN_EPOCH)) {
            safe.getLongExtra(EXTRA_RUN_EPOCH, -1L)
        } else {
            null
        }
        val sessionId = safe.getStringExtra(EXTRA_SESSION_ID)
        safe.removeExtra(EXTRA_RUN_ID)
        safe.removeExtra(EXTRA_RUN_EPOCH)
        safe.removeExtra(EXTRA_SESSION_ID)
        if (runId.isNullOrBlank() || epoch == null) return null
        return runCatching {
            AgentAttentionTarget(
                runId = runId,
                epoch = epoch,
                sessionId = sessionId?.takeIf { it.isNotBlank() }
            )
        }.getOrNull()
    }
}

/**
 * 「任务需要你」的可点通知。
 *
 * ## 为什么单独一条通知，而不是塞进运行状态卡
 *
 * 运行状态卡（[AgentRunStatusNotifier]）挂在生成前台服务的槽位上，它的语义是"正在跑什么"，
 * 且随服务释放而消失；"需要你处理"是一个**事件**，必须在后台也能留着等人回来点。
 * 两者共用同一通知渠道（不新增权限、不新增渠道），但各自一个通知 id。
 *
 * ## 收敛
 *
 * 全局只有一条卡片：换任务时用同一个 id 覆盖，因此不会出现"上一个任务的等待和这一个任务的
 * 等待同时挂在通知栏"。撤销时机由 [AgentAttentionPlanner] 决定，此处只执行。
 *
 * ## 不抛异常
 *
 * 没有 POST_NOTIFICATIONS 授权、渠道被关、通知权限被用户撤销时，run 必须继续跑：
 * 每个入口都 runCatching，失败只是"没叫到人"，绝不影响执行。
 *
 * ## 渠道是与运行状态面共用的事实
 *
 * 卡片沿用 `mca_agent_runs`（与 Agent 运行通知面共用同一个渠道，不新增渠道、不新增权限）。
 * 正因为是共用渠道，这里**不得**调高 IMPORTANCE：把状态类渠道提升成打扰级，
 * 等于替用户改了他已经调过的通知偏好，也会让普通状态推送一起变成响铃。
 * "需要你"的紧迫性靠内容与点按落点表达，不靠改渠道级别。
 */
class AgentAttentionNotifier(
    context: Context,
    /** 应用是否在前台；由装配注入，测试可替换。 */
    private val isAppForeground: () -> Boolean = { false },
    /**
     * 当前正在看的会话 id；未知时为 null（未知一律不抑制，避免漏叫）。
     *
     * 刻意说明：生产装配（AgentHostAssembly）目前**没有**传入 provider，即恒为 null，
     * 所以"用户已在前台且正好看着该会话就不弹"的抑制在生产上是**不生效**的当前现状，
     * 不是 bug。取舍理由：拿不到会话时宁可多叫一次，也不冒漏叫的风险。
     * 补法只有一行——由容器（McaAppContainer）传入 `{ store.current.activeChatSessionId }`，
     * 装配层拿不到 UiStateStore，为它改容器属于另一片范围。
     * 因此：看到抑制没触发时不要去"顺手接一个全局会话变量"，那会造出第二份状态来源。
     */
    private val currentSessionId: () -> String? = { null }
) {
    private val appContext: Context = context.applicationContext
    private val manager: NotificationManager? =
        appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager

    private val lock = Any()
    private var shown: AgentAttentionShown? = null

    /**
     * 最近一次评估过的 run。
     *
     * 只用于 [refresh]：run 停在等审批时如果应用正在前台，planner 会正确地选择"不打扰"；
     * 但用户随后把应用切到后台，**没有任何新的 run 状态变化**再触发评估，
     * 这条"需要你"通知就永远发不出来（真机 2026-11-14 确认：run 停在 WAITING_APPROVAL、
     * 权限已授予、应用在后台，通知栏里空的）。所以记住最近一次的事实，退到后台时再算一遍。
     */
    private var lastRun: AgentRun? = null
    private var lastSessionId: String? = null

    /**
     * 用最新 run 快照刷新"需要你"卡片。[sessionId] 是该 run 绑定的会话，
     * 由调用方从任务-会话绑定里解析；null 表示这个 run 没有会话可回（例如定时任务）。
     */
    fun update(run: AgentRun, sessionId: String?) {
        synchronized(lock) {
            lastRun = run
            lastSessionId = sessionId
        }
        val action = AgentAttentionPlanner.plan(
            shown = synchronized(lock) { shown },
            state = run.state,
            target = AgentAttentionTarget.of(run, sessionId),
            appForeground = isAppForeground(),
            currentSessionId = currentSessionId()
        )
        when (action) {
            is AgentAttentionAction.Show -> post(action.target, action.kind, reAlert = true)
            is AgentAttentionAction.Refresh -> post(action.target, action.kind, reAlert = false)
            AgentAttentionAction.Clear -> clear()
            AgentAttentionAction.None -> Unit
        }
    }

    /**
     * 用**最近一次**的 run 事实重新评估一次。
     *
     * 调用时机是"进程刚退到后台"：此刻 `isAppForeground()` 已经变成 false，
     * planner 才可能给出 Show。没有这一步，在前台期间停下的 run 永远不会发通知。
     * 没有评估过任何 run 时什么也不做。
     */
    fun refresh() {
        val run: AgentRun
        val sessionId: String?
        synchronized(lock) {
            run = lastRun ?: return
            sessionId = lastSessionId
        }
        update(run, sessionId)
    }

    /** 进程级清理；不关心当前是哪一条。 */
    fun clear() {
        runCatching { NotificationManagerCompat.from(appContext).cancel(NOTIFICATION_ID) }
        synchronized(lock) { shown = null }
    }

    private fun post(target: AgentAttentionTarget, kind: AgentAttentionKind, reAlert: Boolean) {
        val content = AgentAttentionContent.copy(kind, target)
        runCatching {
            ensureChannel()
            val builder = NotificationCompat.Builder(appContext, AgentRunNotificationProtocol.CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_mca_api)
                .setContentTitle(content.title)
                .setContentText(content.text)
                // 通知栏正文已经只有通用文案 + 短标识；不再附任何任务内容。
                .setStyle(NotificationCompat.BigTextStyle().bigText(content.text))
                .setOnlyAlertOnce(!reAlert)
                .setAutoCancel(true)
                .setOngoing(false)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                // 「在等你」不是紧急事件（用户可能正要离开手机去做别的事），
                // 因此 26 以下的 priority 与 26+ 的渠道级别都取 LOW：否则会出现"新设备安静、
                // 旧设备响铃"的跨版本行为分叉。priority 只在 26 以下生效，且属于本次通知而非
                // 共用渠道，与上面固定 LOW 的渠道约束不冲突。
                .setPriority(NotificationCompat.PRIORITY_LOW)
            AgentAttentionIntents.openIntent(appContext, target)?.let { intent ->
                builder.setContentIntent(pendingIntent(target, intent))
            }
            try {
                NotificationManagerCompat.from(appContext).notify(NOTIFICATION_ID, builder.build())
            } catch (_: SecurityException) {
                return@runCatching
            }
            synchronized(lock) { shown = AgentAttentionShown.of(target) }
        }
    }

    private fun pendingIntent(target: AgentAttentionTarget, intent: Intent): PendingIntent? =
        runCatching {
            PendingIntent.getActivity(
                appContext,
                // 每条任务一个 request code：不同任务的通知不会互相覆盖 Intent 内容。
                (target.runId.hashCode() * 31 + target.epoch.hashCode()) and 0x0FFF,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }.getOrNull()

    /**
     * 渠道沿用既有 `mca_agent_runs`：若它已存在，这里什么都不会改变（Android 不允许
     * 事后修改渠道重要性），因此不会悄悄提升用户已经调低的级别。
     *
     * 该渠道与 Agent 运行通知面共用，所以这里固定 IMPORTANCE_LOW：
     * 共用渠道上任何一次重要性提升都会同时影响所有 Agent 通知，属于替用户改偏好，
     * 不是在给"需要你"加权；紧迫感由标题/正文与点按落点承担。
     */
    private fun ensureChannel() {
        // 渠道 API 只在 O 及以上存在；低版本走默认渠道，直接调用会在旧设备上崩。
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = manager ?: return
        if (manager.getNotificationChannel(AgentRunNotificationProtocol.CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                AgentRunNotificationProtocol.CHANNEL_ID,
                "Agent 任务",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Agent 任务的后台运行状态与需要你处理的任务"
                setShowBadge(true)
            }
        )
    }

    private companion object {
        /** 与运行状态卡（FGS 槽位）刻意分开，两者语义不同。 */
        const val NOTIFICATION_ID = 11440
    }
}
