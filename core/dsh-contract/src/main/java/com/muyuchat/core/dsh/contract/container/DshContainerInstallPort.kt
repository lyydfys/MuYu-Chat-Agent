package com.muyuchat.core.dsh.contract.container

import kotlinx.coroutines.flow.StateFlow

/**
 * What the container (proot + rootfs) install is doing right now, as a value the app layer can render.
 *
 * This exists so the first-run flow can show a *real* install without importing the implementation
 * module: `:app` may not depend on `:feature:dsh-workspace`, and the implementation's own progress type
 * carries console log lines that mean nothing to a first-run page.
 *
 * [detail] is always something the owner actually reported — the failing step's reason, the extractor's
 * last line, or the cancellation note. It is never assembled from a timer, so a page that shows it can
 * never display progress that did not happen.
 */
public data class DshContainerInstallSnapshot(
    /** Coarse phase; [Phase.IDLE] means no run has happened in this process yet. */
    public val phase: Phase = Phase.IDLE,
    /** 0..100 while the owner reports a real denominator, otherwise null (never a guess). */
    public val progressPercent: Int? = null,
    /** The owner's own line for the current or terminal event, verbatim. */
    public val detail: String? = null
) {
    /** Cancelled is its own terminal phase: it is not a failure and must not be shown as one. */
    public enum class Phase { IDLE, RUNNING, CANCELLED, SUCCEEDED, FAILED }

    /** True when the flow must not start another run on its own. */
    public val terminal: Boolean
        get() = phase == Phase.CANCELLED || phase == Phase.SUCCEEDED || phase == Phase.FAILED
}

/**
 * The narrow seam the first-run flow uses to install the local runtime.
 *
 * Deliberately three members: the whole capability is "read the state, start it, stop it". Everything
 * else about the container (probing, console logs, SAF trees, exec policy) stays in the implementation
 * module, so a caller cannot reach past this contract.
 *
 * Implementations must:
 *  - run the work on their own long-lived scope, never on the caller's composition (an install outlives
 *    a screen; a rotation must not cancel it);
 *  - keep [state] as a read-only projection of the single authoritative owner value, updated only from
 *    real owner events;
 *  - treat [cancel] as a terminal, non-failure outcome.
 */
public interface DshContainerInstallPort {

    /** Current progress. Read-only: the caller renders it and can never write it. */
    public val state: StateFlow<DshContainerInstallSnapshot>

    /**
     * Starts the install, or restarts it after a failure/cancellation.
     *
     * Calling it while [DshContainerInstallSnapshot.phase] is `RUNNING` is a no-op: one owner, one run.
     */
    public fun start()

    /** Requests cancellation of the running install; a no-op when nothing is running. */
    public fun cancel()
}
