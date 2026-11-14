package com.muyuchat.feature.dsh.workspace.web

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import com.muyuchat.feature.dsh.workspace.R

/**
 * The approval card on the home screen.
 *
 * ## Why this exists
 *
 * The approval dialog lives in the WebView, so answering it meant opening the app - and this device's shade refuses the two shortcuts that would
 * have avoided that: it does not draw a notification's action row, and it drops notifications built from a custom RemoteViews (recorded, never
 * drawn). A widget is the one mobile surface MCA draws itself and whose buttons are guaranteed to be tappable.
 *
 * ## What it shows
 *
 * An idle card ("没有待确认的操作") and a pending card naming the operation. The buttons are only visible while something is pending: an
 * "允许" that cannot do anything is worse than no button at all.
 *
 * ## How a tap is answered
 *
 * Both buttons fire the same broadcast the notification uses ([DshApprovalNotifier.ACTION_PREFIX]), which resolves the approval by clicking the
 * page's own button. If the page is gone the click is a no-op - nothing is approved by a stale tap.
 */
class McaApprovalWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        for (id in ids) {
            runCatching { manager.updateAppWidget(id, render(context)) }
        }
    }

    companion object {

        private const val PREFS = "mca_approval_widget"
        private const val KEY_DETAIL = "pending_detail"

        /** Records the pending detail (null clears it) and redraws every placed widget. */
        fun setPending(context: Context, detail: String?) {
            runCatching {
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(KEY_DETAIL, detail)
                    .apply()
                refresh(context)
            }
        }

        fun refresh(context: Context) {
            runCatching {
                val manager = AppWidgetManager.getInstance(context) ?: return
                val ids = manager.getAppWidgetIds(ComponentName(context, McaApprovalWidgetProvider::class.java))
                if (ids == null || ids.isEmpty()) return
                for (id in ids) manager.updateAppWidget(id, render(context))
            }
        }

        /**
         * What the card should say, decided without touching Android.
         *
         * Rendering a RemoteViews cannot be exercised on the JVM without Robolectric, but the decision that matters - does this card ask a
         * question or is it idle - is a pure mapping, and a wrong answer there is what would put an inert 允许 on somebody's home screen.
         */
        internal fun card(
            pendingDetail: String?,
            idleTitle: String,
            idleDetail: String
        ): Triple<String, String, Boolean> {
            val detail = pendingDetail?.trim()
            val pending = !detail.isNullOrEmpty()
            return Triple(
                if (pending) idTitle else idleTitle,
                if (pending) detail!! else idleDetail,
                pending
            )
        }

        /** Shown while something is waiting; kept separate so the pending and idle branches cannot drift. */
        internal const val idTitle = "DSH 审批"

        private fun render(context: Context): RemoteViews {
            val stored = runCatching {
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_DETAIL, null)
            }.getOrNull()
            val (title, detail, pending) = card(
                stored,
                context.getString(R.string.mca_approval_widget_idle_title),
                context.getString(R.string.mca_approval_widget_idle_detail)
            )
            val views = RemoteViews(context.packageName, R.layout.mca_approval_widget)
            views.setTextViewText(R.id.mca_widget_title, title)
            views.setTextViewText(R.id.mca_widget_detail, detail)
            val visibility = if (pending) View.VISIBLE else View.GONE
            views.setViewVisibility(R.id.mca_widget_actions, visibility)
            if (pending) {
                views.setOnClickPendingIntent(R.id.mca_widget_allow, decision(context, "allow", 41))
                views.setOnClickPendingIntent(R.id.mca_widget_deny, decision(context, "deny", 42))
            }
            return views
        }

        private fun decision(context: Context, decision: String, requestCode: Int): PendingIntent {
            val intent = Intent(context, DshApprovalActionReceiver::class.java).apply {
                action = DshApprovalNotifier.ACTION_PREFIX + decision
                putExtra(DshApprovalNotifier.EXTRA_DECISION, decision)
            }
            return PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }
}
