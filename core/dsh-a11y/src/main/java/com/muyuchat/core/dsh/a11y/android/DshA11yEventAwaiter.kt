package com.muyuchat.core.dsh.a11y.android

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** Lifecycle states for event-driven GUI observation after an accessibility action. */
enum class GuiObservationState {
    ACTION_DISPATCHED,
    WINDOW_CHANGED,
    CONTENT_CHANGED,
    PAGE_LOADING,
    PAGE_STABLE,
    EXPECTED_STATE_REACHED,
    NO_EFFECT,
    STALE_OBSERVATION,
    TIMEOUT,
    INTERRUPTED
}

/**
 * Pure JVM snapshot of an accessibility event.
 *
 * `eventType` uses the standard public Android `AccessibilityEvent.TYPE_*` integer constants
 * declared on [DshA11yEventAwaiter.Companion], keeping the waiter free of Android dependencies.
 */
data class A11yObservedEvent(
    val eventType: Int,
    val packageName: String,
    val windowId: Int,
    val displayId: Int = 0,
    val timestampMillis: Long
)

/** Parameters governing one bounded event-driven wait. */
data class A11yWaitRequest(
    val afterPackage: String,
    val afterWindowId: Int,
    val expectedDisplayId: Int = 0,
    val actionDispatchedAtMillis: Long,
    val timeoutMillis: Long = DshA11yEventAwaiter.DEFAULT_TIMEOUT_MILLIS,
    val settleQuietMillis: Long = DshA11yEventAwaiter.DEFAULT_SETTLE_QUIET_MILLIS,
    val pollFallbackMillis: Long = DshA11yEventAwaiter.DEFAULT_POLL_FALLBACK_MILLIS,
    val isCancelled: () -> Boolean = { false },
    val expectWindowOrContentChange: Boolean = true,
    val expectedStateCheck: (() -> Boolean)? = null
)

/** Outcome of one bounded [DshA11yEventAwaiter.awaitChange] call. */
data class A11yWaitResult(
    val state: GuiObservationState,
    val eventCount: Int,
    val coalescedEvents: Int,
    val waitedMillis: Long,
    val lastPackage: String,
    val lastWindowId: Int,
    val usedPollFallback: Boolean
)

/**
 * Pure, unit-testable, event-driven waiter for accessibility transitions.
 *
 * Ownership / concurrency:
 * - [onEvent] may be called safely from the Android main thread while [awaitChange] suspends on
 *   any coroutine dispatcher;
 * - internal state and wakeup signals are guarded by a narrow lock that is never held while
 *   invoking [A11yWaitRequest.expectedStateCheck], [A11yWaitRequest.isCancelled], or completing
 *   deferreds;
 * - no busy spin, no `Thread.sleep`, and `CancellationException` is always propagated.
 */
class DshA11yEventAwaiter(
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000L },
    private val contentCoalesceWindowMillis: Long = DEFAULT_CONTENT_COALESCE_WINDOW_MILLIS
) {
    private class StampedEvent(val seq: Long, val event: A11yObservedEvent)

    private val lock = Any()
    private val recentEvents = ArrayDeque<StampedEvent>(MAX_BUFFERED_EVENTS)
    private val waiters = ArrayList<CompletableDeferred<Unit>>(2)
    private var nextSeq: Long = 0L

    @Volatile
    private var observationState: GuiObservationState = GuiObservationState.PAGE_STABLE

    @Volatile
    private var lastDispatchedAtMillis: Long? = null

    /** Returns the latest observed GUI state. */
    fun currentState(): GuiObservationState = observationState

    /** Timestamp of the most recent mutating action dispatch, if any. */
    fun lastActionDispatchedAtMillis(): Long? = lastDispatchedAtMillis

    /** Marks the start of a mutating accessibility action so subsequent events align cleanly. */
    fun markActionDispatched(atMillis: Long = nowMillis()) {
        synchronized(lock) {
            lastDispatchedAtMillis = atMillis
            observationState = GuiObservationState.ACTION_DISPATCHED
        }
    }

    /** Returns true when a waiter is currently suspended or an action was dispatched recently. */
    fun isTracking(recentLookbackMillis: Long = DEFAULT_TIMEOUT_MILLIS): Boolean {
        val now = nowMillis()
        synchronized(lock) {
            if (waiters.isNotEmpty()) return true
            val dispatched = lastDispatchedAtMillis ?: return false
            return (now - dispatched) in 0L..recentLookbackMillis
        }
    }

    /**
     * Records a new accessibility event and wakes any active waiters immediately.
     *
     * Stale/wrong-display filtering happens per [A11yWaitRequest] so concurrent or back-to-back
     * callers never drop events needed by another wait window.
     */
    fun onEvent(event: A11yObservedEvent) {
        if (!isSupportedEventType(event.eventType)) return
        val toWake: List<CompletableDeferred<Unit>>
        synchronized(lock) {
            if (recentEvents.size >= MAX_BUFFERED_EVENTS) {
                recentEvents.removeFirst()
            }
            recentEvents.addLast(StampedEvent(nextSeq++, event))
            observationState = when (event.eventType) {
                TYPE_WINDOW_STATE_CHANGED,
                TYPE_WINDOWS_CHANGED -> GuiObservationState.WINDOW_CHANGED

                TYPE_WINDOW_CONTENT_CHANGED ->
                    if (observationState == GuiObservationState.CONTENT_CHANGED ||
                        observationState == GuiObservationState.PAGE_LOADING
                    ) {
                        GuiObservationState.PAGE_LOADING
                    } else {
                        GuiObservationState.CONTENT_CHANGED
                    }

                TYPE_VIEW_SCROLLED,
                TYPE_VIEW_TEXT_CHANGED -> GuiObservationState.CONTENT_CHANGED

                else -> observationState
            }
            toWake = if (waiters.isEmpty()) emptyList() else waiters.toList().also { waiters.clear() }
        }
        toWake.forEach { it.complete(Unit) }
    }

    /** Wakes active waiters so they re-evaluate cancellation promptly (e.g., on service detach). */
    fun interruptActive() {
        val toWake: List<CompletableDeferred<Unit>>
        synchronized(lock) {
            observationState = GuiObservationState.INTERRUPTED
            toWake = if (waiters.isEmpty()) emptyList() else waiters.toList().also { waiters.clear() }
        }
        toWake.forEach { it.complete(Unit) }
    }

    /**
     * Waits until the expected state check succeeds, a relevant transition settles for
     * [A11yWaitRequest.settleQuietMillis], the request is cancelled, or [A11yWaitRequest.timeoutMillis]
     * elapses.
     */
    suspend fun awaitChange(request: A11yWaitRequest): A11yWaitResult {
        val waitStart = nowMillis()
        val timeoutMs = request.timeoutMillis.coerceAtLeast(0L)
        val settleQuietMs = request.settleQuietMillis.coerceAtLeast(0L)
        val pollFallbackMs = request.pollFallbackMillis.coerceAtLeast(0L)
        val deadline = waitStart + timeoutMs
        var virtualElapsedMs = 0L

        var cursorSeq = synchronized(lock) { recentEvents.firstOrNull()?.seq ?: nextSeq }
        var eventCount = 0
        var coalescedEvents = 0
        var lastPackage = request.afterPackage
        var lastWindowId = request.afterWindowId
        var hasRelevantChange = false
        var lastAcceptedContentAtMillis: Long? = null
        var lastAcceptedContentPackage = ""
        var lastAcceptedContentWindowId = -1
        var settleDeadline = deadline
        var usedPollFallback = false

        fun effectiveNow(): Long = maxOf(nowMillis(), waitStart + virtualElapsedMs)

        fun result(state: GuiObservationState): A11yWaitResult {
            observationState = state
            val waited = (effectiveNow() - waitStart).coerceIn(0L, timeoutMs.coerceAtLeast(0L))
            return A11yWaitResult(
                state = state,
                eventCount = eventCount,
                coalescedEvents = coalescedEvents,
                waitedMillis = waited,
                lastPackage = lastPackage,
                lastWindowId = lastWindowId,
                usedPollFallback = usedPollFallback
            )
        }

        if (request.isCancelled()) {
            return result(GuiObservationState.INTERRUPTED)
        }

        try {
            while (true) {
                if (request.isCancelled()) {
                    return result(GuiObservationState.INTERRUPTED)
                }

                val batch = synchronized(lock) {
                    val out = ArrayList<A11yObservedEvent>()
                    for (item in recentEvents) {
                        if (item.seq >= cursorSeq) {
                            out.add(item.event)
                            cursorSeq = item.seq + 1L
                        }
                    }
                    out
                }

                val nowAfterDrain = effectiveNow()
                for (event in batch) {
                    if (!isRelevantEvent(event, request)) continue

                    if (event.eventType == TYPE_WINDOW_CONTENT_CHANGED) {
                        val lastContent = lastAcceptedContentAtMillis
                        if (lastContent != null &&
                            event.packageName == lastAcceptedContentPackage &&
                            event.windowId == lastAcceptedContentWindowId &&
                            (event.timestampMillis - lastContent) in 0L until contentCoalesceWindowMillis
                        ) {
                            coalescedEvents++
                            continue
                        }
                        lastAcceptedContentAtMillis = event.timestampMillis
                        lastAcceptedContentPackage = event.packageName
                        lastAcceptedContentWindowId = event.windowId
                    } else if (event.eventType == TYPE_WINDOW_STATE_CHANGED ||
                        event.eventType == TYPE_WINDOWS_CHANGED
                    ) {
                        lastAcceptedContentAtMillis = null
                        lastAcceptedContentPackage = ""
                        lastAcceptedContentWindowId = -1
                    }

                    eventCount++
                    if (event.packageName.isNotBlank()) lastPackage = event.packageName
                    if (event.windowId >= 0) lastWindowId = event.windowId

                    if (isPageChangeEvent(event.eventType)) {
                        val firstChange = !hasRelevantChange
                        hasRelevantChange = true
                        val changeAt = event.timestampMillis.coerceIn(
                            minOf(request.actionDispatchedAtMillis, nowAfterDrain),
                            nowAfterDrain
                        )
                        val candidateSettle = minOf(deadline, changeAt + settleQuietMs)
                        settleDeadline = if (firstChange || candidateSettle > settleDeadline) {
                            candidateSettle
                        } else {
                            settleDeadline
                        }
                    }

                    if (request.expectedStateCheck?.invoke() == true) {
                        return result(GuiObservationState.EXPECTED_STATE_REACHED)
                    }
                }

                if (request.isCancelled()) {
                    return result(GuiObservationState.INTERRUPTED)
                }

                val now = effectiveNow()
                if (hasRelevantChange && now >= settleDeadline) {
                    if (coalescedEvents > 0 && request.expectedStateCheck?.invoke() == true) {
                        return result(GuiObservationState.EXPECTED_STATE_REACHED)
                    }
                    if (now >= deadline && eventCount > 0 && settleQuietMs > 0L &&
                        lastAcceptedContentAtMillis != null &&
                        (now - lastAcceptedContentAtMillis) < settleQuietMs
                    ) {
                        return result(GuiObservationState.TIMEOUT)
                    }
                    return result(GuiObservationState.PAGE_STABLE)
                }

                if (!hasRelevantChange && !usedPollFallback && request.expectedStateCheck != null) {
                    val pollAt = minOf(deadline, waitStart + pollFallbackMs)
                    if (now >= pollAt) {
                        usedPollFallback = true
                        if (request.expectedStateCheck.invoke()) {
                            return result(GuiObservationState.EXPECTED_STATE_REACHED)
                        }
                    }
                }

                val updatedNow = effectiveNow()
                if (updatedNow >= deadline) {
                    if (hasRelevantChange) {
                        val lastContent = lastAcceptedContentAtMillis
                        val stillChurning = lastContent != null &&
                            settleQuietMs > 0L &&
                            (updatedNow - lastContent) < settleQuietMs
                        return result(
                            if (stillChurning) GuiObservationState.TIMEOUT else GuiObservationState.PAGE_STABLE
                        )
                    }
                    return result(GuiObservationState.NO_EFFECT)
                }

                val nextWakeAt = when {
                    hasRelevantChange -> minOf(deadline, settleDeadline)
                    !usedPollFallback && request.expectedStateCheck != null ->
                        minOf(deadline, waitStart + pollFallbackMs)
                    else -> deadline
                }
                val sliceMs = (nextWakeAt - updatedNow).coerceAtLeast(1L)

                var registeredSignal: CompletableDeferred<Unit>? = null
                val signal = synchronized(lock) {
                    val hasPending = recentEvents.any { it.seq >= cursorSeq }
                    if (hasPending) {
                        null
                    } else {
                        CompletableDeferred<Unit>().also {
                            waiters.add(it)
                            registeredSignal = it
                        }
                    }
                } ?: continue

                val woke = try {
                    withTimeoutOrNull(sliceMs) { signal.await() } != null
                } finally {
                    registeredSignal?.let { pending ->
                        synchronized(lock) { waiters.remove(pending) }
                    }
                }
                if (!woke) {
                    val afterWait = nowMillis()
                    if (afterWait - updatedNow < sliceMs) {
                        virtualElapsedMs += sliceMs - (afterWait - updatedNow).coerceAtLeast(0L)
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            observationState = GuiObservationState.INTERRUPTED
            throw cancelled
        }
    }

    private fun isRelevantEvent(event: A11yObservedEvent, request: A11yWaitRequest): Boolean {
        if (!isSupportedEventType(event.eventType)) return false
        // Reject stale events from before the action dispatch timestamp.
        if (event.timestampMillis < request.actionDispatchedAtMillis) return false
        // Never cross display boundaries.
        if (event.displayId != request.expectedDisplayId) return false
        if (event.packageName.isBlank()) return false
        // Content/scroll/text/click events from other packages are overlay/IME/background noise.
        if (isSamePackageOnlyEvent(event.eventType) &&
            request.afterPackage.isNotBlank() &&
            event.packageName != request.afterPackage
        ) {
            return false
        }
        return true
    }

    private fun isSupportedEventType(eventType: Int): Boolean = when (eventType) {
        TYPE_VIEW_CLICKED,
        TYPE_VIEW_TEXT_CHANGED,
        TYPE_WINDOW_STATE_CHANGED,
        TYPE_WINDOW_CONTENT_CHANGED,
        TYPE_VIEW_SCROLLED,
        TYPE_WINDOWS_CHANGED -> true

        else -> false
    }

    private fun isSamePackageOnlyEvent(eventType: Int): Boolean = when (eventType) {
        TYPE_WINDOW_CONTENT_CHANGED,
        TYPE_VIEW_SCROLLED,
        TYPE_VIEW_TEXT_CHANGED,
        TYPE_VIEW_CLICKED -> true

        else -> false
    }

    private fun isPageChangeEvent(eventType: Int): Boolean = when (eventType) {
        TYPE_WINDOW_STATE_CHANGED,
        TYPE_WINDOWS_CHANGED,
        TYPE_WINDOW_CONTENT_CHANGED,
        TYPE_VIEW_SCROLLED,
        TYPE_VIEW_TEXT_CHANGED -> true

        else -> false
    }

    companion object {
        // Exact public android.view.accessibility.AccessibilityEvent.TYPE_* values.
        const val TYPE_VIEW_CLICKED: Int = 0x00000001
        const val TYPE_VIEW_TEXT_CHANGED: Int = 0x00000010
        const val TYPE_WINDOW_STATE_CHANGED: Int = 0x00000020
        const val TYPE_WINDOW_CONTENT_CHANGED: Int = 0x00000800
        const val TYPE_VIEW_SCROLLED: Int = 0x00001000
        const val TYPE_WINDOWS_CHANGED: Int = 0x00400000

        const val DEFAULT_TIMEOUT_MILLIS: Long = 1_500L
        const val DEFAULT_SETTLE_QUIET_MILLIS: Long = 160L
        const val DEFAULT_POLL_FALLBACK_MILLIS: Long = 220L
        const val DEFAULT_CONTENT_COALESCE_WINDOW_MILLIS: Long = 80L
        private const val MAX_BUFFERED_EVENTS: Int = 64
    }
}
