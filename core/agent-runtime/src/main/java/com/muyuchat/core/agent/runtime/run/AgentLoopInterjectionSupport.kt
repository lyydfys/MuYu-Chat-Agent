package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentEventTypes
import com.muyuchat.core.agent.contract.AgentGoalVerdictKind
import com.muyuchat.core.agent.contract.AgentPauseReason
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentSpentBudget
import com.muyuchat.core.agent.contract.AgentTask
import com.muyuchat.core.agent.runtime.AgentControlMessage
import com.muyuchat.core.agent.runtime.AgentTranscriptEntry
import com.muyuchat.core.agent.runtime.protocol.AgentProtocolErrorCodes
import kotlinx.coroutines.CancellationException

/**
 * Per-execution tracker implementing the S02 two-phase interjection barrier protocol inside
 * [AgentPromptedLoopCoordinator].
 *
 * Guarantees:
 * - Each interjection id is appended to `entries` at most once per execution (deduped by id).
 * - Claimed entries stay `CLAIMED` until the model request succeeds; if context assembly fails,
 *   budget blocks the model call, or the model attempt fails/times out/cancels, [releaseUnapplied]
 *   returns them to the front of `QUEUED` in original FIFO order and removes the tentative
 *   transcript entries so nothing is lost, duplicated, or falsely acknowledged.
 * - Barrier checks after model response, before tool dispatch, and before `Final` completion claim
 *   newly arrived interjections so a stale candidate plan or final answer is discarded instead of
 *   ignoring user steering.
 */
internal class LoopInterjectionTracker(
    private val queues: AgentInterjectionQueues,
    private val runId: String
) {
    private val appendedIds = LinkedHashSet<String>()
    private val openClaims = ArrayDeque<OpenClaim>()
    private var requestSeq: Long = 0L

    /** Authoritative monotonic goal version for this run (starts at 1). */
    fun currentGoalVersion(): Int = queues.goalVersion(runId)

    /** Claims all currently QUEUED interjections and appends any unseen ids to [entries]. */
    fun claimAtBarrier(
        entries: MutableList<AgentTranscriptEntry>,
        atMillis: Long,
        prefix: String
    ): Boolean {
        val requestId = "$runId-$prefix-${++requestSeq}"
        val claimed = queues.claimAtBarrier(runId, requestId, atMillis)
        if (claimed.isEmpty()) return false
        val addedEntries = ArrayList<AgentTranscriptEntry.UserInterjection>(claimed.size)
        for (item in claimed) {
            if (appendedIds.add(item.id)) {
                val entry = AgentTranscriptEntry.UserInterjection(
                    text = item.text,
                    receivedAtMillis = item.atMillis
                )
                entries.add(entry)
                addedEntries.add(entry)
            }
        }
        openClaims.addLast(
            OpenClaim(
                requestId = requestId,
                claimed = claimed,
                addedEntries = addedEntries
            )
        )
        return true
    }

    /** Acknowledges all open claims as INCLUDED after a model attempt succeeded. */
    fun acknowledgeCurrent(): List<ClaimedInterjection> {
        if (openClaims.isEmpty()) return emptyList()
        val acknowledged = ArrayList<ClaimedInterjection>()
        for (claim in openClaims) {
            acknowledged += queues.acknowledgeIncluded(
                runId = runId,
                requestId = claim.requestId,
                ids = claim.claimed.map { it.id }
            )
        }
        openClaims.clear()
        return acknowledged
    }

    /** Acknowledges open claims and notifies [onApplied] strictly outside queue/registry locks. */
    fun acknowledgeAndNotify(
        onApplied: ((runId: String, commandIds: List<String>, detail: String) -> Unit)?
    ) {
        val acked = acknowledgeCurrent()
        if (acked.isEmpty() || onApplied == null) return
        val commandIds = acked.map { it.commandId ?: it.id }
        val detail = "count=${acked.size};ids=${acked.joinToString(",") { it.id }}"
        try {
            onApplied(runId, commandIds, detail)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            // Applied-hook listener failures must never abort a successful model turn.
        }
    }

    /**
     * Releases all unacknowledged claims back to the front of `QUEUED` (in original arrival order)
     * and removes their tentative [AgentTranscriptEntry.UserInterjection] instances from [entries].
     */
    fun releaseUnapplied(entries: MutableList<AgentTranscriptEntry>) {
        if (openClaims.isEmpty()) return
        // Roll back newest-first so addFirst restores the exact original arrival order.
        while (openClaims.isNotEmpty()) {
            val claim = openClaims.removeLast()
            queues.releaseUnapplied(runId, claim.requestId)
            for (item in claim.claimed) {
                appendedIds.remove(item.id)
            }
            if (claim.addedEntries.isNotEmpty()) {
                entries.removeAll { existing ->
                    claim.addedEntries.any { added -> existing === added }
                }
            }
        }
    }

    private data class OpenClaim(
        val requestId: String,
        val claimed: List<ClaimedInterjection>,
        val addedEntries: List<AgentTranscriptEntry.UserInterjection>
    )
}

/**
 * Verifies final artifacts and checks the pre-Final interjection barrier (S02).
 *
 * Returns [FinalTurnOutcome.ReenterLoop] when an interjection arrived while the model or verifier
 * ran, discarding the stale `Final` answer so the next step answers the updated instruction.
 */
internal sealed interface FinalTurnOutcome {
    data class Completed(val result: AgentLoopResult.Completed) : FinalTurnOutcome
    data class ReenterLoop(val run: AgentRun, val nextStepIndex: Int) : FinalTurnOutcome
    data class Repair(val run: AgentRun, val nextStepIndex: Int, val nextRepairs: Int, val nextSpent: AgentSpentBudget) : FinalTurnOutcome
    data class Stop(val result: AgentLoopResult) : FinalTurnOutcome
}

internal suspend fun AgentPromptedLoopCoordinator.evaluateFinalTurn(
    message: AgentControlMessage.Final,
    visibleText: String,
    currentRun: AgentRun,
    task: AgentTask,
    entries: MutableList<AgentTranscriptEntry>,
    stepIndex: Int,
    repairs: Int,
    spent: AgentSpentBudget,
    artifactVerifier: AgentArtifactVerifier,
    interjections: LoopInterjectionTracker,
    handoff: AgentExecutionHandoff? = null
): FinalTurnOutcome {
    val unknown = try {
        artifactVerifier.verify(task.taskId, message.artifactIds)
    } catch (failure: Throwable) {
        if (failure is CancellationException) throw failure
        return FinalTurnOutcome.Stop(
            AgentLoopResult.Failed(
                currentRun.copy(spentBudget = spent),
                transcript(entries, stepIndex, repairs),
                internalError("The artifact verifier failed.")
            )
        )
    }
    if (unknown.isNotEmpty()) {
        entries += AgentTranscriptEntry.ProtocolError(
            errorCode = AgentProtocolErrorCodes.FINAL_ARTIFACT_UNKNOWN,
            schemaHintJson = ""
        )
        val loggedRun = appendEvent(
            currentRun,
            AgentEventTypes.PROTOCOL_ERROR,
            AgentProtocolErrorCodes.FINAL_ARTIFACT_UNKNOWN
        )
        if (repairs >= loggedRun.budget.protocolRepairs) {
            return FinalTurnOutcome.Stop(
                AgentLoopResult.Paused(
                    run = loggedRun.copy(spentBudget = spent),
                    transcript = transcript(entries, stepIndex, repairs),
                    reason = AgentPauseReason.MODEL_PROTOCOL_ERROR,
                    error = protocolError("The final answer cited unregistered artifacts.")
                )
            )
        }
        return FinalTurnOutcome.Repair(
            run = loggedRun,
            nextStepIndex = stepIndex + 1,
            nextRepairs = repairs + 1,
            nextSpent = budgetPolicy.chargeProtocolRepair(spent)
        )
    }
    // Final barrier: if a new interjection arrived while the model or verifier was running,
    // discard the stale Final answer and loop once more with the new instruction appended.
    if (interjections.claimAtBarrier(entries, clock.nowMillis(), "pre-final")) {
        return FinalTurnOutcome.ReenterLoop(currentRun, stepIndex + 1)
    }
    val hasPendingSteer = interjectionQueues.pendingCount(currentRun.runId) > 0
    val goalVerdict = AgentLoopFinalGoalGate.evaluate(
        input = AgentFinalGoalCheckInput(
            run = currentRun,
            task = task,
            entries = entries,
            handoff = handoff,
            finalMessage = message,
            visibleText = visibleText,
            hasPendingSteer = hasPendingSteer,
            goalVersion = interjections.currentGoalVersion()
        ),
        verifier = finalGoalVerifier
    )
    if (goalVerdict != null && goalVerdict.verdict != AgentGoalVerdictKind.VERIFIED) {
        return when (goalVerdict.verdict) {
            AgentGoalVerdictKind.STOPPED -> FinalTurnOutcome.Stop(
                AgentLoopResult.Cancelled(
                    run = currentRun.copy(spentBudget = spent),
                    transcript = transcript(entries, stepIndex, repairs),
                    error = null
                )
            )
            AgentGoalVerdictKind.NEEDS_REVIEW -> FinalTurnOutcome.Stop(
                AgentLoopResult.NeedsReview(
                    run = currentRun.copy(spentBudget = spent),
                    transcript = transcript(entries, stepIndex, repairs),
                    error = AgentLoopFinalGoalGate.buildUnverifiedError(currentRun, goalVerdict, handoff)
                )
            )
            AgentGoalVerdictKind.ASK -> {
                val question = AgentLoopFinalGoalGate.buildAskQuestion(goalVerdict)
                val loggedRun = appendEvent(
                    currentRun,
                    AgentEventTypes.QUESTION_ASKED,
                    "questionChars=${question.length};goalAsk=true"
                )
                FinalTurnOutcome.Stop(
                    AgentLoopResult.WaitingUser(
                        run = loggedRun.copy(spentBudget = spent),
                        transcript = transcript(entries, stepIndex + 1, repairs),
                        questionText = question,
                        options = emptyList()
                    )
                )
            }
            AgentGoalVerdictKind.OBSERVE,
            AgentGoalVerdictKind.REPLAN -> {
                if (goalVerdict.reason == "pending_steer" &&
                    interjections.claimAtBarrier(entries, clock.nowMillis(), "pre-final-recheck")
                ) {
                    return FinalTurnOutcome.ReenterLoop(currentRun, stepIndex + 1)
                }
                if (repairs < currentRun.budget.protocolRepairs) {
                    entries += AgentTranscriptEntry.ProtocolError(
                        errorCode = GOAL_EVIDENCE_MISSING_ERROR_CODE,
                        schemaHintJson = AgentLoopFinalGoalGate.buildRepairHintJson(codec, goalVerdict)
                    )
                    val loggedRun = appendEvent(
                        currentRun,
                        AgentEventTypes.PROTOCOL_ERROR,
                        GOAL_EVIDENCE_MISSING_ERROR_CODE
                    )
                    FinalTurnOutcome.Repair(
                        run = loggedRun,
                        nextStepIndex = stepIndex + 1,
                        nextRepairs = repairs + 1,
                        nextSpent = budgetPolicy.chargeProtocolRepair(spent)
                    )
                } else {
                    FinalTurnOutcome.Stop(
                        AgentLoopResult.NeedsReview(
                            run = currentRun.copy(spentBudget = spent),
                            transcript = transcript(entries, stepIndex, repairs),
                            error = AgentLoopFinalGoalGate.buildUnverifiedError(currentRun, goalVerdict, handoff)
                        )
                    )
                }
            }
            AgentGoalVerdictKind.ESCALATE,
            AgentGoalVerdictKind.UNVERIFIED -> FinalTurnOutcome.Stop(
                AgentLoopResult.NeedsReview(
                    run = currentRun.copy(spentBudget = spent),
                    transcript = transcript(entries, stepIndex, repairs),
                    error = AgentLoopFinalGoalGate.buildUnverifiedError(currentRun, goalVerdict, handoff)
                )
            )
            AgentGoalVerdictKind.VERIFIED -> error("unreachable")
        }
    }
    entries += AgentTranscriptEntry.AssistantEnvelope(visibleText)
    val nextStep = stepIndex + 1
    return FinalTurnOutcome.Completed(
        completed(
            currentRun,
            spent,
            transcript(entries, nextStep, repairs),
            message.text,
            message.artifactIds
        )
    )
}

internal fun AgentPromptedLoopCoordinator.modelTimeoutPause(
    run: AgentRun,
    entries: List<AgentTranscriptEntry>,
    stepIndex: Int,
    repairs: Int,
    spent: com.muyuchat.core.agent.contract.AgentSpentBudget,
    modelTimeoutMillis: Long
): AgentLoopResult.Paused = pause(
    run,
    entries,
    stepIndex,
    repairs,
    spent,
    AgentBudgetDecision.Exceeded(
        kind = AgentBudgetKind.MODEL_WALL_TIME,
        error = com.muyuchat.core.agent.contract.AgentError(
            code = com.muyuchat.core.agent.contract.AgentErrorCodes.BUDGET_TIME_LIMIT,
            category = com.muyuchat.core.agent.contract.AgentErrorCategory.RESOURCE,
            retryability = com.muyuchat.core.agent.contract.AgentRetryability.AFTER_USER_ACTION,
            safeMessage = "模型超过 ${modelTimeoutMillis}ms 没有响应，任务已暂停。",
            correlationId = run.runId,
            causeRef = "model_wall_timeout",
            possibleSideEffects = false
        ),
        pauseReason = AgentPauseReason.BUDGET_LIMIT
    )
)

internal fun AgentPromptedLoopCoordinator.mapModelFailureResult(
    run: AgentRun,
    entries: List<AgentTranscriptEntry>,
    stepIndex: Int,
    repairs: Int,
    spent: com.muyuchat.core.agent.contract.AgentSpentBudget,
    error: com.muyuchat.core.agent.contract.AgentError
): AgentLoopResult = when (error.code) {
    com.muyuchat.core.agent.contract.AgentErrorCodes.RESOURCE_BUSY -> AgentLoopResult.Paused(
        run.copy(spentBudget = spent),
        transcript(entries, stepIndex, repairs),
        AgentPauseReason.RESOURCE_BUSY,
        error
    )
    com.muyuchat.core.agent.contract.AgentErrorCodes.MODEL_CONTEXT_LIMIT -> AgentLoopResult.Paused(
        run.copy(spentBudget = spent),
        transcript(entries, stepIndex, repairs),
        AgentPauseReason.CONTEXT_LIMIT,
        error
    )
    com.muyuchat.core.agent.contract.AgentErrorCodes.MODEL_PROTOCOL_ERROR,
    com.muyuchat.core.agent.contract.AgentErrorCodes.MODEL_TERMINAL_UNVERIFIED -> AgentLoopResult.Paused(
        run.copy(spentBudget = spent),
        transcript(entries, stepIndex, repairs),
        AgentPauseReason.MODEL_PROTOCOL_ERROR,
        error
    )
    else -> AgentLoopResult.Failed(
        run.copy(spentBudget = spent),
        transcript(entries, stepIndex, repairs),
        error
    )
}

/**
 * Runs a validated native read-only batch and returns either a loop continuation (after claiming
 * any mid-batch or post-batch interjections outside the tool pairs) or a terminal/park result.
 */
internal sealed interface BatchTurnDispatchOutcome {
    data class ReenterLoop(
        val run: AgentRun,
        val spent: AgentSpentBudget,
        val nextStepIndex: Int
    ) : BatchTurnDispatchOutcome

    data class Stop(val result: AgentLoopResult) : BatchTurnDispatchOutcome
}

internal suspend fun AgentPromptedLoopCoordinator.runBatchTurnWithBarrier(
    batchTurn: com.muyuchat.core.agent.contract.AgentModelTurn,
    currentRun: AgentRun,
    task: AgentTask,
    stepIndex: Int,
    repairs: Int,
    catalog: com.muyuchat.core.agent.contract.AgentToolCatalog,
    spent: AgentSpentBudget,
    entries: MutableList<AgentTranscriptEntry>,
    interjections: LoopInterjectionTracker
): BatchTurnDispatchOutcome {
    if (interjections.claimAtBarrier(entries, clock.nowMillis(), "pre-batch")) {
        return BatchTurnDispatchOutcome.ReenterLoop(currentRun, spent, stepIndex + 1)
    }
    return when (
        val batch = executeToolBatch(
            turn = batchTurn,
            run = currentRun,
            task = task,
            stepIndex = stepIndex,
            catalog = catalog,
            spentStart = spent,
            entries = entries
        )
    ) {
        is AgentToolBatchOutcome.Continue -> {
            // Post-batch barrier (d): claimed strictly after paired tool results are appended.
            interjections.claimAtBarrier(entries, clock.nowMillis(), "post-batch")
            BatchTurnDispatchOutcome.ReenterLoop(
                run = batch.run.copy(spentBudget = batch.spent),
                spent = batch.spent,
                nextStepIndex = batch.nextStepIndex
            )
        }
        is AgentToolBatchOutcome.Paused -> BatchTurnDispatchOutcome.Stop(
            AgentLoopResult.Paused(
                run = batch.run.copy(spentBudget = batch.spent),
                transcript = transcript(entries, stepIndex, repairs),
                reason = batch.reason,
                error = batch.error
            )
        )
        is AgentToolBatchOutcome.NeedsReview -> BatchTurnDispatchOutcome.Stop(
            AgentLoopResult.NeedsReview(
                run = batch.run.copy(spentBudget = batch.spent),
                transcript = transcript(entries, stepIndex, repairs),
                error = batch.error
            )
        )
        is AgentToolBatchOutcome.Waiting -> BatchTurnDispatchOutcome.Stop(
            AgentLoopResult.WaitingApproval(
                run = batch.run.copy(spentBudget = spent),
                transcript = transcript(entries, stepIndex, repairs),
                invocationId = batch.invocationId,
                callHash = batch.callHash,
                approval = batch.approval
            )
        )
    }
}
