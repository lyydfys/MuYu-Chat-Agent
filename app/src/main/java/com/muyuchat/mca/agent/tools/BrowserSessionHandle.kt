package com.muyuchat.mca.agent.tools

import com.muyuchat.core.dsh.browser.DshBrowserOp
import com.muyuchat.core.dsh.browser.DshBrowserSession
import com.muyuchat.core.dsh.browser.DshBrowserUrlDecision
import com.muyuchat.core.dsh.browser.DshBrowserUrlPolicy
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException

/**
 * Per-run browser ownership: one session, and exactly the origins the user approved for it.
 *
 * ## Why a run owns the session
 *
 * A browser is stateful in a way `http.get` is not: after `open`, a later `click` acts on the live
 * page. Sharing one session process-wide would let one task's page (and its logged-in tab) leak into
 * the next task — the cross-task leak the `agentTrace` filters exist to prevent. One run, one
 * session, released on run settlement.
 *
 * ## Why origins are recorded here
 *
 * The typed scope has to name what the call may touch, and it must come from a host fact rather than
 * model text. [registerApprovedOpen] is called **after** a frozen `open` has been approved and has
 * actually loaded, so the origin set can only grow through approvals the user granted. Later actions
 * are then scoped to that set instead of re-asking for every click.
 *
 * ## Lifecycle
 *
 * [close] is idempotent and must be called on every terminal run state. A failed close never
 * propagates: releasing resources must not turn a settled run into a failed command.
 */
class BrowserSessionHandle(private val session: DshBrowserSession) {

    private val origins = ConcurrentHashMap<String, Boolean>()
    private val lock = Any()

    /** Origins already approved for this run, sorted so the scope fingerprint is stable. */
    fun grantedOrigins(): List<String> = synchronized(lock) { origins.keys.sorted() }

    /**
     * Record the origin of an approved `open`.
     *
     * Returns the canonical origin, or null when the URL has no usable origin (the policy already
     * refuses those, so null here means "this open cannot be scoped" and the caller must not run it).
     */
    fun registerApprovedOpen(url: String): String? {
        val origin = runCatching {
            val uri = URI(url)
            val scheme = uri.scheme?.lowercase() ?: return null
            val host = uri.host?.lowercase() ?: return null
            val port = uri.port
            // Canonical origin form the Network scope accepts: scheme://host[:port], no path.
            if (port == URI_DEFAULT_HTTP_PORT && scheme == "http") "http://$host"
            else if (port == URI_DEFAULT_HTTPS_PORT && scheme == "https") "https://$host"
            else if (port == -1) "$scheme://$host"
            else "$scheme://$host:$port"
        }.getOrNull() ?: return null
        synchronized(lock) { origins[origin] = true }
        return origin
    }

    /** True when [url]'s origin was approved earlier in this run. */
    fun isOriginApproved(url: String): Boolean {
        val origin = runCatching {
            val uri = URI(url)
            val scheme = uri.scheme?.lowercase() ?: return false
            val host = uri.host?.lowercase() ?: return false
            val port = uri.port
            if (port == URI_DEFAULT_HTTP_PORT && scheme == "http") "http://$host"
            else if (port == URI_DEFAULT_HTTPS_PORT && scheme == "https") "https://$host"
            else if (port == -1) "$scheme://$host"
            else "$scheme://$host:$port"
        }.getOrNull() ?: return false
        return synchronized(lock) { origins.containsKey(origin) }
    }

    /**
     * The origin an `open` about to be frozen would add, or null when this call is not an `open`.
     *
     * The scope is built before execution, so it cannot consult a loaded page. It reads the frozen
     * `url` argument instead — model-authored text, but a *host fact* by freeze time, which is the
     * same basis `http.get` uses for its Network scope.
     */
    fun pendingOpenOriginOf(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return when (val decision = DshBrowserUrlPolicy.evaluate(url)) {
            is DshBrowserUrlDecision.Block -> null
            is DshBrowserUrlDecision.Allow -> runCatching {
                val uri = URI(decision.url)
                val scheme = uri.scheme?.lowercase() ?: return null
                val host = uri.host?.lowercase() ?: return null
                val port = uri.port
                if (port == URI_DEFAULT_HTTP_PORT && scheme == "http") "http://$host"
                else if (port == URI_DEFAULT_HTTPS_PORT && scheme == "https") "https://$host"
                else if (port == -1) "$scheme://$host"
                else "$scheme://$host:$port"
            }.getOrNull()
        }
    }

    suspend fun execute(call: com.muyuchat.core.dsh.browser.DshBrowserCall) =
        session.execute(call)

    /** Releases every tab and the engine. Idempotent; never throws. */
    suspend fun close() {
        try {
            session.close()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            // Releasing must never fail a settled run.
        } finally {
            synchronized(lock) { origins.clear() }
        }
    }

    private companion object {
        const val URI_DEFAULT_HTTP_PORT = 80
        const val URI_DEFAULT_HTTPS_PORT = 443
    }
}

/** The wire `op` token of a browser tool `action`, so the model and the session agree on names. */
internal fun browserOpOf(action: String): DshBrowserOp? = when (action) {
    "open" -> DshBrowserOp.OPEN
    "snapshot" -> DshBrowserOp.SNAPSHOT
    "find" -> DshBrowserOp.FIND
    "click" -> DshBrowserOp.CLICK
    "type" -> DshBrowserOp.TYPE
    "read" -> DshBrowserOp.READ
    "scroll" -> DshBrowserOp.SCROLL
    "nav" -> DshBrowserOp.NAV
    "tabs_list" -> DshBrowserOp.TABS_LIST
    "tabs_new" -> DshBrowserOp.TABS_NEW
    "tabs_switch" -> DshBrowserOp.TABS_SWITCH
    "tabs_close" -> DshBrowserOp.TABS_CLOSE
    else -> null
}

/** True for the one action whose arguments name a destination URL. */
internal fun DshBrowserOp.namesDestination(): Boolean = this == DshBrowserOp.OPEN ||
    this == DshBrowserOp.TABS_NEW
