package com.muyuchat.mca

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalContextInvalidationRetryTest {

    @Test
    fun retriesTheAsynchronousLiteRtCancellationAndThenSucceeds() = runBlocking {
        var calls = 0
        val delays = mutableListOf<Long>()
        val result = retryLocalContextInvalidation(
            attempts = 5,
            delayMillis = 400L,
            delay = { delays += it }
        ) {
            calls += 1
            if (calls < 3) {
                Result.failure(
                    IllegalStateException("LiteRT cancellation is still in progress.")
                )
            } else {
                Result.success(Unit)
            }
        }

        assertTrue(result.isSuccess)
        assertEquals(3, calls)
        assertEquals(listOf(400L, 400L), delays)
    }

    @Test
    fun doesNotRetryAnUnrelatedNativeFailure() = runBlocking {
        var calls = 0
        val delays = mutableListOf<Long>()
        val result = retryLocalContextInvalidation(
            attempts = 5,
            delayMillis = 400L,
            delay = { delays += it }
        ) {
            calls += 1
            Result.failure(IllegalStateException("model file is corrupt"))
        }

        assertTrue(result.isFailure)
        assertEquals(1, calls)
        assertTrue(delays.isEmpty())
    }

    @Test
    fun givesUpAfterTheConfiguredAttempts() = runBlocking {
        var calls = 0
        val result = retryLocalContextInvalidation(
            attempts = 3,
            delayMillis = 0L,
            delay = { }
        ) {
            calls += 1
            Result.failure(
                IllegalStateException("LiteRT-LM generation could not stop for context invalidation.")
            )
        }

        assertTrue(result.isFailure)
        assertEquals(3, calls)
    }

    @Test
    fun recognizesTheRetryableMessageInsideACauseChain() {
        val workerFailure = IllegalStateException("LiteRT cancellation is still in progress.")
        val binderFailure = RuntimeException("Binder transaction failed", workerFailure)
        val remoteFailure = RuntimeException("isolated worker failed", binderFailure)

        assertTrue(remoteFailure.isRetryableLocalContextInvalidation())
        assertFalse(IllegalStateException("native load failed").isRetryableLocalContextInvalidation())
        assertFalse((null as Throwable?).isRetryableLocalContextInvalidation())
    }

    @Test
    fun singleAttemptNeverRetries() = runBlocking {
        var calls = 0
        val result = retryLocalContextInvalidation(attempts = 1, delayMillis = 0L, delay = { }) {
            calls += 1
            Result.failure(IllegalStateException("LiteRT cancellation is still in progress."))
        }

        assertTrue(result.isFailure)
        assertEquals(1, calls)
    }
}
