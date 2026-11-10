package com.muyuchat.mca.agent.platform

import com.muyuchat.core.agent.contract.AgentRunState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers

/**
 * Periodically settles Agent runs that stopped making progress, so one wedged run cannot block the
 * product indefinitely.
 *
 * ## The failure this exists for
 *
 * The runtime serializes runs behind a single owner slot. On a real device a run froze at
 * `tool.started` with no `tool.result` (an accessibility-engine call that never answered) and stayed
 * `RUNNING` for over an hour. Every later turn in every conversation then sat behind it: the chat
 * accepted the message, created nothing to execute, and showed no reason. From the user's side the
 * whole feature simply stopped working, and only a full app restart — which runs
 * [AgentStartupRecovery.reconcile] once — unwedged it.
 *
 * [AgentStartupRecovery.reconcile] is already idempotent and covers every non-terminal run, so the
 * fix is not new recovery logic: it is running that same reconciler *periodically* instead of only
 * at cold start.
 *
 * ## What it will not do
 *
 * A run that is legitimately parked on the user is never touched. The reconciler decides per run
 * whether recovery applies (parked questions stay armed, approvals keep their grace), so a chat
 * sitting on "等待你答复" is not mistaken for a stall. This class only decides *when* to ask.
 */
internal class AgentStalledRunWatchdog(
    private val scope: CoroutineScope,
    private val reconcile: suspend () -> Unit,
    private val intervalMillis: Long = DEFAULT_INTERVAL_MILLIS
) {
    constructor(
        scope: CoroutineScope,
        recovery: AgentStartupRecovery,
        intervalMillis: Long = DEFAULT_INTERVAL_MILLIS
    ) : this(scope, { recovery.reconcile() }, intervalMillis)

    /**
     * Starts the loop once. A second call is a no-op: the host assembly is lazy and may be built
     * twice during a configuration change.
     */
    fun start() {
        if (started) return
        started = true
        scope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(intervalMillis)
                try {
                    withContext(Dispatchers.IO) { reconcile() }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    // A scan failure must never stop the loop: the next tick retries, and the run
                    // that needed recovery is still non-terminal for that scan to find.
                }
            }
        }
    }

    private var started = false

    companion object {
        /**
         * Two minutes.
         *
         * Long enough that a slow model turn or a tool waiting on the user is never mistaken for a
         * stall, short enough that a wedged run is cleared before the user concludes the feature is
         * broken. The reconciler decides what actually deserves settling, so this is only a scan
         * cadence.
         */
        const val DEFAULT_INTERVAL_MILLIS: Long = 2L * 60L * 1000L
    }
}
