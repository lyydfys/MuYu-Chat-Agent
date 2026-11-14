package com.muyuchat.feature.dsh.workspace.web

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.core.app.NotificationCompat
import org.json.JSONObject

/**
 * Approval from the notification shade.
 *
 * The risk gate already refuses a high-impact device operation until somebody answers the official approval dialog, and that dialog lives in
 * the WebView. While the agent is driving other apps the MCA window is in the background, so the request is invisible exactly when it matters -
 * the same gap DSH Go fills by putting 允许/拒绝 in the shade.
 *
 * ## How it works
 *
 * The page signals twice over one small bridge: `pending` when an approval dialog appears (with the reason text) and `cleared` when it goes
 * away. Native turns that into one notification whose actions call back into the page through [resolve], which clicks the same button the user
 * would have tapped. The notification is dismissed on the page's `cleared`.
 *
 * ## Deliberate choices
 *
 * - **The page stays the source of truth.** Native never decides anything; it names a button and the page clicks it. If the dialog is gone by
 *   the time the action fires, the click is a no-op and nothing is approved by accident.
 * - **No app launch.** Tapping 允许 must not yank the user into MCA; the intent is to answer, not to navigate.
 * - **Never throws.** A missing POST_NOTIFICATIONS grant or a destroyed WebView must not fail the run.
 */
object DshApprovalBridge {

    const val INTERFACE_NAME = "__McaApproval"

    /**
     * Set by the app module so this feature can ask for the notification permission without depending on it.
     *
     * A pending approval is invisible without that grant: on the device the first run showed
     * `POST_NOTIFICATIONS: granted=false`, and the system drops the notification silently. The workspace is exactly where an approval can
     * appear, so this is the moment to ask.
     */
    @Volatile
    var permissionRequester: ((android.app.Activity) -> Unit)? = null

    /** The live page, so a notification action can reach it without an Activity. Cleared on release. */
    @Volatile
    private var webView: WebView? = null

    fun attach(view: WebView?) {
        webView = view
        // Asking here rather than at cold start: the workspace is where an approval can appear, so the prompt has a reason next to it.
        runCatching {
            val activity = view?.context as? android.app.Activity
            if (activity != null) permissionRequester?.invoke(activity)
        }
    }

    fun detach(view: WebView?) {
        if (webView === view) webView = null
    }

    /** Clicks the page's own button for [decision]; anything else is ignored rather than guessed. */
    fun resolve(decision: String) {
        val target = webView ?: return
        val action = when (decision) {
            "allow" -> "allow"
            "deny" -> "deny"
            else -> return
        }
        runCatching {
            target.evaluateJavascript(
                "window.__mcaResolveApproval && window.__mcaResolveApproval('" + action + "')",
                null
            )
        }
    }

    /** Parses the page's payload into the pair the notification needs. Null means "show nothing". */
    fun parsePending(raw: String?): Pair<String, String>? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty() || text == "null") return null
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return null
        val title = json.optString("title").trim().ifEmpty { "需要确认" }
        val detail = json.optString("detail").trim()
        if (detail.isEmpty()) return null
        return title.take(60) to detail.take(160)
    }
}

/** The interface the page calls. Kept separate so the object above stays free of Android callbacks. */
class McaApprovalInterface(
    private val context: Context,
    private val notifier: DshApprovalNotifier
) {

    @JavascriptInterface
    fun pending(payload: String) {
        val parsed = DshApprovalBridge.parsePending(payload) ?: return
        runCatching { notifier.show(parsed.first, parsed.second) }
        // The widget mirrors the notification: this device's shade cannot answer, so the home screen has to say the same thing at the same time.
        runCatching { McaApprovalWidgetProvider.setPending(context, parsed.second) }
    }

    @JavascriptInterface
    fun cleared() {
        runCatching { notifier.dismiss() }
        runCatching { McaApprovalWidgetProvider.setPending(context, null) }
    }
}

/** The share inbox as the page sees it: read without clearing, and clear only after the text landed. */
class McaShareInterface {

    @JavascriptInterface
    fun peek(): String = DshShareInbox.peek() ?: ""

    @JavascriptInterface
    fun ack() {
        DshShareInbox.consume()
    }

    /**
     * 用无障碍通道把待分享的文字写进当前焦点输入框。
     *
     * 页面先聚焦输入框再调这里。DSH 的编辑器忽略 execCommand 与合成事件（真机实测：返回 true 但内容为空），
     * 所以唯一的可行路径是 ACTION_SET_TEXT。写入成功才 ack，失败则把文字留在收件箱里等下一次。
     */
    @JavascriptInterface
    fun typeIntoComposer(): Boolean {
        val text = DshShareInbox.peek() ?: return false
        if (text.isEmpty()) return false
        val typed = runCatching { com.muyuchat.core.dsh.a11y.android.DshA11yTextGate.type(text) }.getOrDefault(false)
        if (typed) DshShareInbox.consume()
        return typed
    }
}

/** Posts and clears the single approval notification. */
class DshApprovalNotifier(private val context: Context) {

    private val manager: NotificationManager? =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager

    fun show(title: String, detail: String) {
        val manager = manager ?: return
        ensureChannel(manager)
        val allow = action(context, "allow", "允许")
        val deny = action(context, "deny", "拒绝")
        // A custom RemoteViews layout was tried and removed: this device records such a notification and then draws nothing at all, which is
        // worse than a card without an action row. Plain BigTextStyle keeps the card visible everywhere; the answers are offered by the home
        // screen widget instead, and the system action row still appears on shades that render it.
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(title)
            .setContentText(detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            // Not ongoing and not CATEGORY_CALL: MIUI styles both as a call card, which hides the action row entirely.
            .setOngoing(false)
            .setAutoCancel(false)
            .setOnlyAlertOnce(true)
            // No content intent: answering must not pull the app forward.
            .addAction(android.R.drawable.checkbox_on_background, "允许一次", allow)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "拒绝", deny)
            .build()
        runCatching { manager.notify(NOTIFICATION_ID, notification) }
    }

    fun dismiss() {
        runCatching { manager?.cancel(NOTIFICATION_ID) }
    }

    private fun ensureChannel(manager: NotificationManager) {
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(CHANNEL_ID, "需要确认", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "高风险设备操作等待确认时提醒"
            setShowBadge(true)
        }
        manager.createNotificationChannel(channel)
    }

    private fun action(context: Context, decision: String, label: String): PendingIntent {
        val intent = Intent(context, DshApprovalActionReceiver::class.java).apply {
            this.action = ACTION_PREFIX + decision
            putExtra(EXTRA_DECISION, decision)
        }
        return PendingIntent.getBroadcast(
            context,
            decision.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    companion object {
        const val CHANNEL_ID = "mca-approval"
        const val NOTIFICATION_ID = 4711
        const val ACTION_PREFIX = "com.muyuchat.mca.approval."
        const val EXTRA_DECISION = "decision"
    }
}

/** Receives an action tap and hands the decision to the live page. */
class DshApprovalActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        val decision = intent?.getStringExtra(DshApprovalNotifier.EXTRA_DECISION) ?: return
        DshApprovalBridge.resolve(decision)
        // Answered from here, so both surfaces stop asking. The page reports `cleared` on its own when the dialog closes; doing it here as well
        // means a widget tap clears immediately even if the page is slow to notice.
        if (context != null) {
            runCatching { DshApprovalNotifier(context).dismiss() }
            runCatching { McaApprovalWidgetProvider.setPending(context, null) }
        }
    }
}
