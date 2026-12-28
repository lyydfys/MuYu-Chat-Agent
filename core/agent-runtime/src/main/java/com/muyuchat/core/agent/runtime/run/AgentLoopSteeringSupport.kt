package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentModelResult
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.core.agent.runtime.AgentTranscriptEntry
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.isActive

/**
 * Attempt-level steering helpers for [AgentPromptedLoopCoordinator].
 *
 * A steering interrupt cancels only the active model attempt so the loop keeps its task, context,
 * and confirmed tool results intact, re-drains newly arrived interjections, and re-plans. Whole-run
 * pause/cancel/terminal states ALWAYS win and never trigger steering recovery.
 */
internal suspend fun AgentPromptedLoopCoordinator.shouldRecoverSteeringCancel(
    runId: String,
    attemptId: String,
    preAttemptArrivalGeneration: Long,
    result: AgentModelResult.Cancelled
): Boolean {
    if (!coroutineContext.isActive) return false
    val marked = interjectionQueues.consumeSteeringInterrupt(runId, attemptId)
    val arrivedDuringAttempt = interjectionQueues.arrivalGeneration(runId) > preAttemptArrivalGeneration &&
        interjectionQueues.pendingCount(runId) > 0
    if (!marked && !arrivedDuringAttempt) return false
    // Whole-run pause, stop, or terminal states strictly override steering recovery.
    val durableState = journal.readRun(runId)?.run?.state ?: return false
    if (durableState != AgentRunState.RUNNING) return false
    return result.error == null || marked
}

/**
 * Checks whether a [CancellationException] thrown out of `modelPort.infer` belongs strictly to an
 * attempt-level steering interrupt while the enclosing run coroutine is still active and `RUNNING`.
 *
 * Fast-path: when no steering mark matches [attemptId] or the parent coroutine is cancelled, this
 * returns false immediately with zero suspend calls so cancellation is never swallowed.
 */
internal suspend fun AgentPromptedLoopCoordinator.isSteeringAttemptCancellation(
    runId: String,
    attemptId: String
): Boolean {
    if (!coroutineContext.isActive) return false
    if (!interjectionQueues.hasSteeringInterrupt(runId, attemptId)) return false
    val durableState = journal.readRun(runId)?.run?.state ?: return false
    return durableState == AgentRunState.RUNNING
}

/**
 * Rolls back tentative claims from the aborted attempt, re-claims all queued interjections (old
 * plus new) in FIFO order, and advances the step counter so the next iteration re-plans cleanly.
 */
internal fun AgentPromptedLoopCoordinator.replanAfterSteeringInterrupt(
    interjections: LoopInterjectionTracker,
    entries: MutableList<AgentTranscriptEntry>,
    atMillis: Long,
    stepIndex: Int
): Int {
    interjections.releaseUnapplied(entries)
    interjections.claimAtBarrier(entries, atMillis, "steer")
    return stepIndex + 1
}

/**
 * Best-effort attempt-level preemption triggered by a fresh steering interjection arriving at the
 * coordinator directly (when the caller does not route through [AgentRunOwner]).
 *
 * Deduplicated per active `attemptId` so duplicate/repeated submissions do not hammer the model
 * adapter while the attempt is already winding down.
 */
internal fun AgentPromptedLoopCoordinator.dispatchSteeringInterruptIfActive(
    run: AgentRun,
    attemptRegistry: AgentActiveAttemptRegistry,
    interruptCallback: ((String) -> Boolean)?,
    interruptTargetCallback: ((SteeringInterruptTarget) -> Boolean)? = null,
    taskId: String? = null
): Boolean {
    if (interruptTargetCallback == null && interruptCallback == null) return false
    val active = attemptRegistry.active(run.runId) ?: return false
    if (active.epoch != run.epoch) return false
    if (!interjectionQueues.markSteeringInterrupt(run.runId, active.attemptId)) return false
    val target = SteeringInterruptTarget(
        taskId = taskId ?: run.taskId,
        runId = run.runId,
        epoch = active.epoch,
        attemptId = active.attemptId
    )
    return try {
        val accepted = if (interruptTargetCallback != null) {
            interruptTargetCallback(target)
        } else {
            requireNotNull(interruptCallback)(target.runId)
        }
        if (!accepted) {
            interjectionQueues.unmarkSteeringInterrupt(run.runId, active.attemptId)
        }
        accepted
    } catch (cancelled: CancellationException) {
        interjectionQueues.unmarkSteeringInterrupt(run.runId, active.attemptId)
        throw cancelled
    } catch (_: Throwable) {
        interjectionQueues.unmarkSteeringInterrupt(run.runId, active.attemptId)
        false
    }
}
