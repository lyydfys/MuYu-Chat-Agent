package com.muyuchat.core.agent.runtime.run

import java.util.concurrent.atomic.AtomicLong

/**
 * Monotonic millisecond clock for every budget, wait, timeout and TTL decision.
 *
 * Wall-clock dates are never used for durations, so user or NTP clock changes cannot extend a
 * budget or approval lifetime.
 */
fun interface AgentMonotonicClock {
    fun nowMillis(): Long
}

/** Production monotonic clock based on [System.nanoTime]. */
object AgentSystemMonotonicClock : AgentMonotonicClock {
    override fun nowMillis(): Long = System.nanoTime() / 1_000_000L
}

/** Deterministic clock for unit tests; advancing is explicit and never wall-clock dependent. */
class ManualAgentMonotonicClock(startMillis: Long = 1_000_000L) : AgentMonotonicClock {
    private val current = AtomicLong(startMillis)

    override fun nowMillis(): Long = current.get()

    fun advanceMillis(deltaMillis: Long) {
        require(deltaMillis >= 0L) { "manual clock cannot move backwards" }
        current.addAndGet(deltaMillis)
    }
}

/**
 * Wall-clock millisecond source for **persisted dates**, as distinct from [AgentMonotonicClock].
 *
 * The two must never be confused, and mixing them is what this type exists to prevent:
 *
 * - [AgentMonotonicClock] answers "how long has this taken" — it is immune to clock changes and is
 *   the only correct source for budgets, timeouts, watchdog deadlines and lease lifetimes.
 * - This one answers "what date was this" — it is the only correct source for a `createdAt` /
 *   `updatedAt` field that is stored, displayed, sorted on, or compared across process restarts.
 *
 * `System.nanoTime()` has an arbitrary origin (on Android, boot). Writing it into a stored date
 * produced timestamps ~10 days after 1970, so the notification shade showed 1970 and, worse, a run
 * created before a reboot sorted *after* one created following it. Dates and durations therefore
 * get separate seams rather than one shared `clock`.
 */
fun interface AgentDateClock {
    fun nowMillis(): Long
}

/** Production wall-clock source: epoch milliseconds, the same base the rest of the app stores. */
object AgentSystemDateClock : AgentDateClock {
    override fun nowMillis(): Long = System.currentTimeMillis()
}

/** Deterministic date clock for tests; moves only when told to. */
class ManualAgentDateClock(startMillis: Long = 1_700_000_000_000L) : AgentDateClock {
    private val current = AtomicLong(startMillis)

    override fun nowMillis(): Long = current.get()

    fun advanceMillis(deltaMillis: Long) {
        require(deltaMillis >= 0L) { "manual date clock cannot move backwards" }
        current.addAndGet(deltaMillis)
    }
}
