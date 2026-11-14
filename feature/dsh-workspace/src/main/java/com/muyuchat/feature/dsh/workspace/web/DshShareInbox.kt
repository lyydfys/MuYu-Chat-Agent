package com.muyuchat.feature.dsh.workspace.web

/**
 * Text handed to MCA by another app ("share to MCA").
 *
 * The share arrives on MainActivity, which is not the same object that owns the WebView, and the workspace may not even be composed yet. So the
 * text is parked here for one hand-off: MainActivity offers it, the WebView host consumes it once the page is ready to accept it.
 *
 * ## Why consume, not read
 *
 * A share is a single event. If the host re-read it on every page load, rotating the screen or reopening the workspace would silently retype the
 * same text - so reading clears it.
 *
 * Kept in memory on purpose: a share that arrives while the app is dead is delivered by the system to the launched activity, and parking it on
 * disk would mean a stale note could resurface days later in an unrelated conversation.
 */
object DshShareInbox {

    @Volatile
    private var pending: String? = null

    /** Accepts [text] from an incoming share, ignoring empty or whitespace-only payloads. */
    fun offer(text: String?) {
        val trimmed = text?.trim()
        if (trimmed.isNullOrEmpty()) return
        pending = trimmed
        android.util.Log.i("McaShare", "inbox offer len=" + trimmed.length)
    }

    /** Shows the shared text without clearing it: a page that cannot place it yet must not consume it. */
    fun peek(): String? = pending

    /** Returns the shared text exactly once, or null when nothing is waiting. */
    fun consume(): String? {
        val value = pending
        pending = null
        android.util.Log.i("McaShare", "inbox consume present=" + (value != null))
        return value
    }

    /** True when something is waiting; used to decide whether a page load needs the injection at all. */
    fun hasPending(): Boolean = pending != null
}
