package com.muyuchat.mca

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.muyuchat.feature.dsh.workspace.web.DshApprovalNotifier

/**
 * Posts the approval notification without a page, for verifying the notification surface on a device.
 *
 * The approval notification normally comes from the DSH page through `__McaApproval.pending`, so it cannot be raised when the page has not loaded
 * (or when DSH is refusing to start at all). This lets the status bar chip / island presentation be checked on its own, with a fixed title and a
 * caller-supplied detail line.
 *
 * Debug builds only: a release build ignores the broadcast entirely, so no product surface changes.
 */
class DshApprovalPreviewReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (!BuildConfig.DEBUG) return
        if (intent.action != ACTION) return
        val detail = intent.getStringExtra(EXTRA_DETAIL)
            ?: "android_tap 的目标是高影响界面（输入：删除）"
        runCatching { DshApprovalNotifier(context.applicationContext).show("需要确认", detail) }
    }

    companion object {
        const val ACTION = "com.muyuchat.mca.DEBUG_APPROVAL_PREVIEW"
        const val EXTRA_DETAIL = "detail"
    }
}
