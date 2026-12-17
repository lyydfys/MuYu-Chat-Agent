package com.muyuchat.feature.dsh.workspace.web

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.os.Build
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

    /**
     * Shows the same pending approval on the overlay (whale ball / top strip).
     *
     * Filled in by the app module, because only it owns the overlay service. This device renders neither notification actions nor home screen
     * widgets, so the overlay is the surface that can actually take a decision without opening the app.
     */
    @Volatile
    var overlayShower: ((Long, String) -> Unit)? = null

    /**
     * Removes the overlay card for an approval that was answered elsewhere (the shade, or the page itself).
     *
     * Filled in by the app module for the same reason as [overlayShower]: only it owns the overlay service. Without this, answering from the notification
     * left the card showing a decision that had already been made.
     */
    @Volatile
    var overlayClearer: ((Long) -> Unit)? = null

    /** True while an overlay card is showing for [id]; the notification's own buttons stay attached regardless. */
    @Volatile
    var overlayApprovalId: Long? = null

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

    /**
     * 用输入法的提交通道往 WebView 的焦点编辑器写字。
     *
     * DSH 的输入框是 contenteditable 编辑器：execCommand、合成事件、ACTION_SET_TEXT 都会"成功"但什么也不写。
     * InputConnection.commitText 是真实键盘走的那条路，也是编辑器唯一还没被喂过的管道。
     * 这里只负责提交，是否真的写进去由页面回读校验（页面读 DOM 比这里可靠）。
     */
    /** The live view, for callers that must dispatch input at the system level. */
    fun currentView(): WebView? = webView

    fun commitText(text: String): Boolean {
        val target = webView ?: return false
        if (text.isEmpty()) return false
        return runCatching {
            // 页面里的 el.focus() 只给 DOM 焦点；onCreateInputConnection 需要 WebView 在视图层也有焦点，否则返回 null。
            val view = target.rootView
            if (view != null && !target.hasWindowFocus()) view.requestFocus()
            target.requestFocus()
            val connection = target.onCreateInputConnection(android.view.inputmethod.EditorInfo()) ?: run {
                android.util.Log.i("McaShare", "commitText: no input connection")
                return false
            }
            val committed = connection.commitText(text, 1)
            connection.finishComposingText()
            android.util.Log.i("McaShare", "commitText: committed=" + committed + " len=" + text.length)
            committed
        }.getOrDefault(false)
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
        // Also offer the answers on the overlay: this device draws neither notification actions nor home screen widgets.
        runCatching {
            val shower = DshApprovalBridge.overlayShower
            android.util.Log.i("McaApproval", "overlay hook present=" + (shower != null))
            if (shower != null) {
                val id = nextOverlayId()
                DshApprovalBridge.overlayApprovalId = id
                android.util.Log.i("McaApproval", "overlay show id=" + id)
                shower.invoke(id, parsed.second)
            }
        }
        // The widget mirrors the notification: this device's shade cannot answer, so the home screen has to say the same thing at the same time.
        runCatching { McaApprovalWidgetProvider.setPending(context, parsed.second) }
    }

    @JavascriptInterface
    fun cleared() {
        android.util.Log.i("McaApproval", "cleared() firing, overlayId=" + DshApprovalBridge.overlayApprovalId)
        runCatching { notifier.dismiss() }
        runCatching {
            val id = DshApprovalBridge.overlayApprovalId
            DshApprovalBridge.overlayApprovalId = null
            if (id != null) DshApprovalBridge.overlayClearer?.invoke(id)
        }
        runCatching { McaApprovalWidgetProvider.setPending(context, null) }
    }
}

/** Ids for overlay approval cards. Starts high so they can never collide with the command approval queue's ids. */
private val overlayApprovalCounter = java.util.concurrent.atomic.AtomicLong(9_000_000L)

private fun nextOverlayId(): Long = overlayApprovalCounter.incrementAndGet()

/** The share inbox as the page sees it: read without clearing, and clear only after the text landed. */
class McaShareInterface(private val typeSharedText: (String) -> Boolean) {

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
    /**
     * 先模拟一次真实触摸落到输入框上，再走输入法通道。
     *
     * 真机实测：仅靠页面 focus() 时 WebView 没有输入连接（onCreateInputConnection 返回 null），
     * 因为系统层的输入焦点来自真实触摸。所以这里按页面给出的控件矩形派发一次 down/up，
     * 等输入连接建立后再 commitText；结果仍由页面回读 DOM 确认。
     */
    @JavascriptInterface
    fun tapAndCommit(left: Float, top: Float, right: Float, bottom: Float): Boolean {
        val text = DshShareInbox.peek() ?: return false
        if (text.isEmpty()) return false
        val view = DshApprovalBridge.currentView() ?: return false
        val density = view.resources.displayMetrics.density
        val x = ((left + right) / 2f) * density
        val y = ((top + bottom) / 2f) * density
        val now = android.os.SystemClock.uptimeMillis()
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        return runCatching {
            view.requestFocus()
            handler.post {
                val down = android.view.MotionEvent.obtain(now, now, android.view.MotionEvent.ACTION_DOWN, x, y, 0)
                val up = android.view.MotionEvent.obtain(now, now + 40, android.view.MotionEvent.ACTION_UP, x, y, 0)
                view.dispatchTouchEvent(down)
                view.dispatchTouchEvent(up)
                down.recycle()
                up.recycle()
                handler.postDelayed({
                    val committed = DshApprovalBridge.commitText(text)
                    android.util.Log.i("McaShare", "tapAndCommit: committed=" + committed)
                    if (committed) DshShareInbox.consume()
                }, 180)
            }
            true
        }.getOrDefault(false)
    }

    /** 输入法通道；页面随后回读确认，成功才 ack。 */
    @JavascriptInterface
    fun commitText(): Boolean {
        val text = DshShareInbox.peek() ?: return false
        if (text.isEmpty()) return false
        return runCatching { DshApprovalBridge.commitText(text) }.getOrDefault(false)
    }

    @JavascriptInterface
    fun typeIntoComposer(): Boolean {
        val text = DshShareInbox.peek() ?: return false
        if (text.isEmpty()) return false
        val typed = runCatching { typeSharedText(text) }.getOrDefault(false)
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
        val facts = runCatching { DshNotificationPromotion.probe(context) }.getOrNull()
        // A custom RemoteViews layout was tried and removed: this device records such a notification and then draws nothing, which is worse
        // than a card without an action row. The action row stays for shades that render it; the decision is taken on the overlay card.
        if (facts?.anyChannel == true && Build.VERSION.SDK_INT >= 36) {
            showAsLiveUpdate(manager, facts, title, detail, allow, deny)
            return
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(title)
            .setContentText(detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            // Not ongoing and not CATEGORY_CALL: MIUI styles both as a call card, which hides the action row.
            .setOngoing(false)
            .setAutoCancel(false)
            .setOnlyAlertOnce(true)
            // No content intent: answering must not pull the app forward.
            .addAction(android.R.drawable.checkbox_on_background, "允许一次", allow)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "拒绝", deny)
            .build()
        runCatching { manager.notify(NOTIFICATION_ID, notification) }
    }

    /**
     * The same approval, built so the system may surface it in the status bar chip and the island.
     *
     * Android 16 promotes a notification that asks for promotion and carries a progress presentation; the Xiaomi focus template rides along when
     * [DshNotificationPromotion.canShowFocus] allowed it. The actions stay for shades that draw them, but the chip and the island are read-only, so
     * the decision is still taken on the overlay card.
     */
    private fun showAsLiveUpdate(
        manager: NotificationManager,
        facts: DshNotificationPromotion.Facts,
        title: String,
        detail: String,
        allow: android.app.PendingIntent,
        deny: android.app.PendingIntent
    ) {
        val word = "待确认"
        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(title)
            .setContentText(detail)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setOngoing(true)
            .setAutoCancel(false)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setStyle(Notification.ProgressStyle().setProgressIndeterminate(true))
            .addAction(Notification.Action.Builder(null, "允许一次", allow).build())
            .addAction(Notification.Action.Builder(null, "拒绝", deny).build())
        runCatching { builder.setShortCriticalText(word) }
        DshNotificationPromotion.markPromoted(builder)
        if (facts.xiaomiFocusAllowed) {
            runCatching {
                builder.addExtras(
                    android.os.Bundle().apply {
                        putString(
                            DshNotificationPromotion.XIAOMI_EXTRA_PARAM,
                            DshNotificationPromotion.xiaomiParam(word, title, detail)
                        )
                    }
                )
                DshNotificationPromotion.addXiaomiPicture(
                    builder,
                    android.graphics.drawable.Icon.createWithResource(
                        context,
                        android.R.drawable.stat_sys_warning
                    )
                )
            }.onFailure {
                android.util.Log.w("McaPromo", "focus template skipped: ${it.javaClass.simpleName}")
            }
        }
        runCatching { manager.notify(NOTIFICATION_ID, builder.build()) }
            .onFailure { android.util.Log.w("McaPromo", "live update failed: ${it.javaClass.simpleName}") }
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
