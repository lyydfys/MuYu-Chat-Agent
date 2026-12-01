package com.muyuchat.mca

import kotlinx.coroutines.delay as coroutineDelay

/**
 * Retries a local context invalidation while LiteRT is still settling a previous cancellation.
 *
 * `LocalChatCancellationState.begin("invalidate")` refuses to enter while a stop ticket is pending;
 * the one-way native cancel is asynchronous and the worker's own watchdog needs up to 1.5 s before
 * it reclaims a wedged process. A user stop followed by regenerate/send therefore used to surface
 * "LiteRT cancellation is still in progress." as a fatal, turn-cancelling error even though the
 * same invalidation succeeds a moment later (or succeeds trivially against the replacement worker
 * that the watchdog starts).
 *
 * This helper only retries the two errors that mean "the previous cancellation has not finished
 * yet". Every other native failure is returned on the first attempt: retrying a corrupt model or a
 * closed runner would only add latency without changing the outcome.
 *
 * The delay is injectable so the retry policy is unit-tested without sleeping.
 */
internal suspend fun retryLocalContextInvalidation(
    attempts: Int = DEFAULT_LOCAL_CONTEXT_INVALIDATION_ATTEMPTS,
    delayMillis: Long = DEFAULT_LOCAL_CONTEXT_INVALIDATION_DELAY_MS,
    delay: suspend (Long) -> Unit = { coroutineDelay(it) },
    invalidate: suspend () -> Result<Unit>
): Result<Unit> {
    require(attempts >= 1) { "attempts must be at least one" }
    require(delayMillis >= 0L) { "delayMillis must not be negative" }

    var result = runCatching { invalidate().getOrThrow() }
    var attempt = 1
    while (result.isFailure && attempt < attempts && result.isRetryableCancellation()) {
        delay(delayMillis)
        result = runCatching { invalidate().getOrThrow() }
        attempt += 1
    }
    return result
}

/**
 * True when [error] means the previous LiteRT cancellation is still owning the native conversation.
 *
 * Both messages are produced by the worker's cancellation gate / invalidation path. They are
 * matched by their stable English text because that text already crosses the Binder boundary and
 * is the only evidence the main process has.
 */
internal fun Throwable?.isRetryableLocalContextInvalidation(): Boolean {
    var current: Throwable? = this
    var depth = 0
    while (current != null && depth < MAX_CAUSE_DEPTH) {
        val message = current.message.orEmpty()
        if (message.contains(CANCELLATION_IN_PROGRESS_MESSAGE, ignoreCase = true) ||
            message.contains(INVALIDATION_STOP_FAILED_MESSAGE, ignoreCase = true)
        ) {
            return true
        }
        current = current.cause
        depth += 1
    }
    return false
}

private fun Result<Unit>.isRetryableCancellation(): Boolean =
    exceptionOrNull().isRetryableLocalContextInvalidation()

internal const val DEFAULT_LOCAL_CONTEXT_INVALIDATION_ATTEMPTS: Int = 5
internal const val DEFAULT_LOCAL_CONTEXT_INVALIDATION_DELAY_MS: Long = 400L

private const val CANCELLATION_IN_PROGRESS_MESSAGE = "cancellation is still in progress"
private const val INVALIDATION_STOP_FAILED_MESSAGE = "could not stop for context invalidation"
private const val MAX_CAUSE_DEPTH = 6
