package com.muyuchat.core.dsh.a11y.android

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DshA11yEventAwaiterTest {

    @Test
    fun `coalesces rapid content changed burst without stalling past timeout`() = runTest {
        val start = 1_000L
        val awaiter = DshA11yEventAwaiter(nowMillis = { start + testScheduler.currentTime })

        val deferred = launch {
            // Producer emits 50 rapid CONTENT_CHANGED events (1ms apart).
            for (i in 0 until 50) {
                awaiter.onEvent(
                    A11yObservedEvent(
                        eventType = DshA11yEventAwaiter.TYPE_WINDOW_CONTENT_CHANGED,
                        packageName = "com.example.app",
                        windowId = 10,
                        displayId = 0,
                        timestampMillis = start + i
                    )
                )
                delay(1L)
            }
        }

        val result = awaiter.awaitChange(
            A11yWaitRequest(
                afterPackage = "com.example.app",
                afterWindowId = 10,
                expectedDisplayId = 0,
                actionDispatchedAtMillis = start,
                timeoutMillis = 1_500L,
                settleQuietMillis = 160L
            )
        )
        deferred.join()

        assertEquals(GuiObservationState.PAGE_STABLE, result.state)
        assertEquals(1, result.eventCount)
        assertEquals(49, result.coalescedEvents)
        assertTrue("expected settle well before timeout, got ${result.waitedMillis}", result.waitedMillis < 1_500L)
        assertEquals(160L, result.waitedMillis)
        assertFalse(result.usedPollFallback)
        assertEquals("com.example.app", result.lastPackage)
        assertEquals(10, result.lastWindowId)
    }

    @Test
    fun `continuous content storm is strictly bounded by timeoutMillis`() = runTest {
        val start = 5_000L
        val awaiter = DshA11yEventAwaiter(nowMillis = { start + testScheduler.currentTime })

        val storm = launch {
            for (i in 0 until 50) {
                awaiter.onEvent(
                    A11yObservedEvent(
                        eventType = DshA11yEventAwaiter.TYPE_WINDOW_CONTENT_CHANGED,
                        packageName = "com.example.anim",
                        windowId = 7,
                        displayId = 0,
                        timestampMillis = start + (i * 40L)
                    )
                )
                delay(40L)
            }
        }

        val result = awaiter.awaitChange(
            A11yWaitRequest(
                afterPackage = "com.example.anim",
                afterWindowId = 7,
                expectedDisplayId = 0,
                actionDispatchedAtMillis = start,
                timeoutMillis = 1_000L,
                settleQuietMillis = 160L
            )
        )
        storm.cancel()

        assertEquals(GuiObservationState.TIMEOUT, result.state)
        assertTrue("must not exceed timeoutMillis, got ${result.waitedMillis}", result.waitedMillis <= 1_000L)
        assertTrue("expected coalescing to absorb burst events, got ${result.coalescedEvents}", result.coalescedEvents > 0)
        assertEquals(GuiObservationState.TIMEOUT, awaiter.currentState())
    }

    @Test
    fun `ignores stale events, wrong displayId, and unrelated package content noise`() = runTest {
        val start = 2_000L
        val awaiter = DshA11yEventAwaiter(nowMillis = { start + testScheduler.currentTime })

        // Pre-action stale event.
        awaiter.onEvent(
            A11yObservedEvent(
                eventType = DshA11yEventAwaiter.TYPE_WINDOW_STATE_CHANGED,
                packageName = "com.example.app",
                windowId = 1,
                displayId = 0,
                timestampMillis = start - 5L
            )
        )
        // Wrong display event.
        awaiter.onEvent(
            A11yObservedEvent(
                eventType = DshA11yEventAwaiter.TYPE_WINDOW_STATE_CHANGED,
                packageName = "com.example.app",
                windowId = 2,
                displayId = 1,
                timestampMillis = start + 10L
            )
        )
        // Unrelated package content churn (e.g., overlay or IME).
        awaiter.onEvent(
            A11yObservedEvent(
                eventType = DshA11yEventAwaiter.TYPE_WINDOW_CONTENT_CHANGED,
                packageName = "com.example.ime",
                windowId = 99,
                displayId = 0,
                timestampMillis = start + 20L
            )
        )

        val result = awaiter.awaitChange(
            A11yWaitRequest(
                afterPackage = "com.example.app",
                afterWindowId = 1,
                expectedDisplayId = 0,
                actionDispatchedAtMillis = start,
                timeoutMillis = 600L,
                settleQuietMillis = 120L
            )
        )

        assertEquals(GuiObservationState.NO_EFFECT, result.state)
        assertEquals(0, result.eventCount)
        assertEquals(0, result.coalescedEvents)
        assertEquals("com.example.app", result.lastPackage)
        assertEquals(1, result.lastWindowId)
        assertFalse(result.usedPollFallback)
    }

    @Test
    fun `returns EXPECTED_STATE_REACHED immediately upon matching event`() = runTest {
        val start = 3_000L
        val awaiter = DshA11yEventAwaiter(nowMillis = { start + testScheduler.currentTime })
        var targetReady = false

        val producer = launch {
            delay(35L)
            targetReady = true
            awaiter.onEvent(
                A11yObservedEvent(
                    eventType = DshA11yEventAwaiter.TYPE_WINDOW_STATE_CHANGED,
                    packageName = "com.example.next",
                    windowId = 42,
                    displayId = 0,
                    timestampMillis = start + testScheduler.currentTime
                )
            )
        }

        val result = awaiter.awaitChange(
            A11yWaitRequest(
                afterPackage = "com.example.app",
                afterWindowId = 1,
                expectedDisplayId = 0,
                actionDispatchedAtMillis = start,
                timeoutMillis = 1_500L,
                settleQuietMillis = 160L,
                expectedStateCheck = { targetReady }
            )
        )
        producer.join()

        assertEquals(GuiObservationState.EXPECTED_STATE_REACHED, result.state)
        assertEquals(35L, result.waitedMillis)
        assertEquals(1, result.eventCount)
        assertEquals("com.example.next", result.lastPackage)
        assertEquals(42, result.lastWindowId)
        assertFalse(result.usedPollFallback)
    }

    @Test
    fun `uses bounded poll fallback once when no event arrives`() = runTest {
        val start = 4_000L
        val awaiter = DshA11yEventAwaiter(nowMillis = { start + testScheduler.currentTime })
        var checks = 0

        val resultReached = awaiter.awaitChange(
            A11yWaitRequest(
                afterPackage = "com.example.app",
                afterWindowId = 1,
                expectedDisplayId = 0,
                actionDispatchedAtMillis = start,
                timeoutMillis = 1_000L,
                pollFallbackMillis = 220L,
                expectedStateCheck = {
                    checks++
                    true
                }
            )
        )
        assertEquals(GuiObservationState.EXPECTED_STATE_REACHED, resultReached.state)
        assertTrue(resultReached.usedPollFallback)
        assertEquals(1, checks)
        assertEquals(220L, resultReached.waitedMillis)

        var missedChecks = 0
        val missStart = start + testScheduler.currentTime
        val resultMissed = awaiter.awaitChange(
            A11yWaitRequest(
                afterPackage = "com.example.app",
                afterWindowId = 1,
                expectedDisplayId = 0,
                actionDispatchedAtMillis = missStart,
                timeoutMillis = 700L,
                pollFallbackMillis = 220L,
                expectedStateCheck = {
                    missedChecks++
                    false
                }
            )
        )
        assertEquals(GuiObservationState.NO_EFFECT, resultMissed.state)
        assertTrue(resultMissed.usedPollFallback)
        assertEquals(1, missedChecks)
        assertEquals(700L, resultMissed.waitedMillis)
    }

    @Test
    fun `returns INTERRUPTED immediately when cancelled via predicate or interruptActive`() = runTest {
        val start = 6_000L
        val awaiter = DshA11yEventAwaiter(nowMillis = { start + testScheduler.currentTime })
        var cancelled = false

        val canceller = launch {
            delay(45L)
            cancelled = true
            awaiter.interruptActive()
        }

        val result = awaiter.awaitChange(
            A11yWaitRequest(
                afterPackage = "com.example.app",
                afterWindowId = 1,
                expectedDisplayId = 0,
                actionDispatchedAtMillis = start,
                timeoutMillis = 1_500L,
                isCancelled = { cancelled }
            )
        )
        canceller.join()

        assertEquals(GuiObservationState.INTERRUPTED, result.state)
        assertEquals(45L, result.waitedMillis)
        assertEquals(GuiObservationState.INTERRUPTED, awaiter.currentState())
    }

    @Test
    fun `propagates coroutine CancellationException and updates state`() = runTest {
        val start = 7_000L
        val awaiter = DshA11yEventAwaiter(nowMillis = { start + testScheduler.currentTime })
        var sawCancellation = false

        val waiter = launch {
            try {
                awaiter.awaitChange(
                    A11yWaitRequest(
                        afterPackage = "com.example.app",
                        afterWindowId = 1,
                        expectedDisplayId = 0,
                        actionDispatchedAtMillis = start,
                        timeoutMillis = 1_500L
                    )
                )
            } catch (e: CancellationException) {
                sawCancellation = true
                throw e
            }
        }

        advanceTimeBy(25L)
        runCurrent()
        waiter.cancel()
        waiter.join()

        assertTrue(sawCancellation)
        assertEquals(GuiObservationState.INTERRUPTED, awaiter.currentState())
    }

    @Test
    fun `view clicked alone does not prematurely settle as PAGE_STABLE`() = runTest {
        val start = 8_000L
        val awaiter = DshA11yEventAwaiter(nowMillis = { start + testScheduler.currentTime })

        awaiter.onEvent(
            A11yObservedEvent(
                eventType = DshA11yEventAwaiter.TYPE_VIEW_CLICKED,
                packageName = "com.example.app",
                windowId = 5,
                displayId = 0,
                timestampMillis = start + 10L
            )
        )

        val result = awaiter.awaitChange(
            A11yWaitRequest(
                afterPackage = "com.example.app",
                afterWindowId = 5,
                expectedDisplayId = 0,
                actionDispatchedAtMillis = start,
                timeoutMillis = 500L,
                settleQuietMillis = 120L
            )
        )

        assertEquals(GuiObservationState.NO_EFFECT, result.state)
        assertEquals(1, result.eventCount)
    }
}
