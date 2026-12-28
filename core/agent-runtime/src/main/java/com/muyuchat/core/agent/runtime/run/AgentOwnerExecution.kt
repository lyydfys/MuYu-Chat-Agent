package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentApproval
import com.muyuchat.core.agent.contract.AgentApprovalStatus
import com.muyuchat.core.agent.contract.AgentCommandResult
import com.muyuchat.core.agent.contract.AgentDisplayStatus
import com.muyuchat.core.agent.contract.AgentError
import com.muyuchat.core.agent.contract.AgentErrorCategory
import com.muyuchat.core.agent.contract.AgentErrorCodes
import com.muyuchat.core.agent.contract.AgentEvent
import com.muyuchat.core.agent.contract.AgentEventTypes
import com.muyuchat.core.agent.contract.AgentJournal
import com.muyuchat.core.agent.contract.AgentModelBinding
import com.muyuchat.core.agent.contract.AgentModelProgressSink
import com.muyuchat.core.agent.contract.AgentPauseReason
import com.muyuchat.core.agent.contract.AgentQuestion
import com.muyuchat.core.agent.contract.AgentQuestionStatus
import com.muyuchat.core.agent.contract.AgentRetryability
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentRunPolicy
import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.core.agent.contract.AgentSpentBudget
import com.muyuchat.core.agent.contract.AgentTask
import com.muyuchat.core.agent.contract.AgentTaskLifecycle
import com.muyuchat.core.agent.contract.AgentTransition
import com.muyuchat.core.agent.contract.ToolInvocationStatus
import com.muyuchat.core.agent.contract.AnswerQuestionTransition
import com.muyuchat.core.agent.contract.AppendEventsTransition
import com.muyuchat.core.agent.contract.AskQuestionTransition
import com.muyuchat.core.agent.contract.CancelAgentRun
import com.muyuchat.core.agent.contract.ConsumeApprovalTransition
import com.muyuchat.core.agent.contract.ContinueAgentTask
import com.muyuchat.core.agent.contract.CreateRunTransition
import com.muyuchat.core.agent.contract.FrozenToolCommand
import com.muyuchat.core.agent.contract.PauseAgentRun
import com.muyuchat.core.agent.contract.UpdateRunTransition
import com.muyuchat.core.agent.contract.UpsertApprovalTransition
import com.muyuchat.core.agent.runtime.AgentJsonValue
import com.muyuchat.core.agent.runtime.StrictJsonCodec
import com.muyuchat.core.agent.runtime.journal.AgentApprovalReader
import com.muyuchat.core.agent.runtime.journal.AgentCommandLedger
import com.muyuchat.core.agent.runtime.journal.AgentCommandRecord
import com.muyuchat.core.agent.runtime.journal.AgentJournalRejectedException
import com.muyuchat.core.agent.runtime.journal.AgentQuestionReader
import com.muyuchat.core.agent.runtime.journal.AgentTaskReader
import com.muyuchat.core.agent.runtime.protocol.AgentHashes
import com.muyuchat.core.agent.runtime.protocol.AgentJsonValues
import com.muyuchat.core.agent.runtime.protocol.StrictAgentJsonCodec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch

/**
 * Queues the exact resume of a run that already committed `RUNNING` after a park (S2).
 *
 * The resume is stored before [schedule], so both the immediate promotion and a later
 * [promoteNextWaiting] read the same one-shot material. The run never executes beside the active
 * run: [promote] re-validates the epoch/state and only then grants the single admission slot.
 */
internal suspend fun AgentRunOwner.scheduleResume(
        run: AgentRun,
        resume: AgentLoopResume,
        kind: PendingResumeKind,
        invocationId: String? = null
    ) {
        pendingResumes[run.runId] = PendingOwnerResume(
            runId = run.runId,
            epoch = run.epoch,
            resume = resume,
            kind = kind,
            invocationId = invocationId
        )
        schedule(run)
    }

internal suspend fun AgentRunOwner.promote(run: AgentRun) {
        val pending = pendingResumes.remove(run.runId)
        if (pending != null && run.state != AgentRunState.QUEUED) {
            // An already-RUNNING parked run: never re-promote it from a bare transcript. Any other
            // state is a stale resume and fails closed instead of being executed.
            promotePendingResume(run, pending)
            return
        }
        val now = wallClockMillis()
        val running = run.copy(
            state = AgentRunState.RUNNING,
            revision = run.revision + 1,
            updatedAtMillis = now
        )
        try {
            journal.commit(
                UpdateRunTransition(
                    commandId = ids.nextId("cmd"),
                    run = running,
                    taskDisplay = AgentDisplayStatus.RUNNING,
                    expectedRevision = run.revision
                )
            )
        } catch (rejected: AgentJournalRejectedException) {
            promoteNextWaiting()
            return
        }
        activeRunIdValue = running.runId
        launchExecution(
            running.runId,
            running.epoch,
            suspended.remove(running.runId)?.let { transcript ->
                AgentLoopResume(transcript = transcript)
            },
            modelKey = modelResources.resolve(running.modelBinding),
            revision = running.revision,
            taskId = running.taskId
        )
    }

/**
 * Grants the single admission slot to an already-`RUNNING` parked run.
 *
 * The epoch and durable state are re-checked at the moment the slot is granted. A resume that no
 * longer belongs to this row fails closed: it is discarded, the run is paused with a recoverable
 * reason, and no executor is called. This is the only path that can start a parked resume.
 */
private suspend fun AgentRunOwner.promotePendingResume(run: AgentRun, pending: PendingOwnerResume) {
        if (run.runId == pending.runId &&
            run.epoch == pending.epoch &&
            run.state == AgentRunState.RUNNING
        ) {
            activeRunIdValue = run.runId
            launchExecution(
            run.runId,
            run.epoch,
            pending.resume,
            modelKey = modelResources.resolve(run.modelBinding),
            revision = run.revision,
            taskId = run.taskId
        )
            return
        }
        failClosedPendingResume(run, pending)
        promoteNextWaiting()
    }

/**
 * Discards an unusable queued resume without executing it.
 *
 * A run that another settlement already moved (cancelled/paused/terminal) is left untouched; a row
 * still `RUNNING` is paused with a recoverable reason so the user can continue the task. An approved
 * invocation that never executed is settled `NOT_EXECUTED`, so a later dispatch can never claim it.
 */
private suspend fun AgentRunOwner.failClosedPendingResume(run: AgentRun, pending: PendingOwnerResume) {
        suspended.remove(run.runId)
        pendingApprovals.remove(run.runId)
        val invocationId = pending.invocationId
        if (run.state == AgentRunState.RUNNING) {
            if (invocationId != null) {
                try {
                    toolLedger.markTerminal(
                        invocationId = invocationId,
                        status = ToolInvocationStatus.NOT_EXECUTED,
                        possibleSideEffects = false,
                        resultRef = null,
                        atMillis = wallClockMillis()
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    // The pause below still fails closed; the terminal invocation is defense in depth.
                }
            }
            val paused = run.copy(
                state = AgentRunState.PAUSED,
                reason = pending.failClosedReason,
                revision = run.revision + 1,
                updatedAtMillis = wallClockMillis()
            )
            try {
                journal.commit(
                    UpdateRunTransition(ids.nextId("cmd"), paused, AgentDisplayStatus.PAUSED, run.revision)
                )
            } catch (_: AgentJournalRejectedException) {
                return
            }
        }
    }

internal fun AgentRunOwner.promoteNextWaiting() {
        // 单槽时这一句就等价于旧实现；放开并发后它把剩余容量填满。
        if (activeCount >= maxConcurrentRuns || waiting.isEmpty()) return
        schedulePromoteNextWaiting()
    }

internal fun AgentRunOwner.schedulePromoteNextWaiting() {
        if (activeCount >= maxConcurrentRuns) return
        scope.launch {
            processor.submit(AgentCommandPriority.CONTROL) {
                val first = if (activeCount < maxConcurrentRuns) waiting.removeFirstOrNull() else null
                var nextId: String? = first
                // 因为模型争用而让位的 run：这一轮不放行，保持相对顺序放回队首。
                val deferred = ArrayDeque<String>()
                while (nextId != null) {
                    if (activeCount >= maxConcurrentRuns) {
                        // Another run won the slot first; keep this queued run for the next release.
                        waiting.addFirst(nextId)
                        break
                    }
                    val current = nextId
                    val snapshot = journal.readRun(current)
                    when {
                        snapshot == null -> {
                            // The run row disappeared; drop the stale in-memory material.
                            pendingResumes.remove(current)
                            suspended.remove(current)
                        }
                        snapshot.run.state == AgentRunState.QUEUED ||
                            pendingResumes.containsKey(current) -> {
                            // 本地模型是有争用的资源：与在跑的 run 用同一份权重时让位，等它结束再上。
                            if (modelResourceConflictsWithActive(snapshot.run)) {
                                deferred.addLast(current)
                            } else {
                                promote(snapshot.run)
                            }
                        }
                        // The run settled elsewhere while queued (cancel/pause/terminal): never start.
                        else -> Unit
                    }
                    nextId = if (activeCount < maxConcurrentRuns) waiting.removeFirstOrNull() else null
                }
                deferred.reversed().forEach { waiting.addFirst(it) }
                AgentCommandResult.Accepted(0L, first)
            }
        }
    }

internal fun AgentRunOwner.launchExecution(
    runId: String,
    epoch: Long,
    resume: AgentLoopResume?,
    /** 这次执行争用的本地模型键；云端为 null。留给后续准入判断用。 */
    modelKey: AgentDeviceResourceLock.ResourceKey? = null,
    revision: Long = 0L,
    taskId: String? = null
) {
        admitExecution(ActiveExecution(runId, epoch, null, modelKey, revision, taskId))
        // ISS-V26-18: hydrate any interjections persisted while a predecessor was PAUSED (and
        // copied to this successor runId on continueLocked) so they execute at the first safe point.
        hydratePendingInterjectionsForRun(runId, epoch, revision, taskId)
        val job = scope.launch {
            // Every early exit below has to give the slot back.
            //
            // The slot is the owner's single admission token: `schedule()` puts anything else on
            // a waiting queue that only drains when this slot is released. A bare `return@launch`
            // therefore did not just skip one run - it wedged every later one. On device that was
            // a run stuck at `RUNNING / lastSequence = 0` forever while new turns were accepted by
            // the owner and never executed.
            var handedBack = false
            try {
                val snapshot = journal.readRun(runId)
                if (snapshot == null) {
                    handedBack = true
                    releaseSlotAndPromote(runId)
                    return@launch
                }
                // A cancel that landed between scheduling and job start must not run the model.
                if (snapshot.run.state != AgentRunState.RUNNING) {
                    handedBack = true
                    releaseSlotAndPromote(runId)
                    return@launch
                }
                val activeSince = clock.nowMillis()
                val result = try {
                    executor.execute(snapshot.run, snapshot.task, resume, AgentModelProgressSink { })
                } catch (cancelled: CancellationException) {
                    handedBack = true
                    releaseSlotAndPromote(runId)
                    return@launch
                } catch (failure: Throwable) {
                    processor.submit(AgentCommandPriority.CONTROL) {
                        applyLoopFailure(runId, failure)
                        AgentCommandResult.Accepted(0L, runId)
                    }
                    // applyLoopFailure settles the run and releases the slot on its own path.
                    handedBack = true
                    return@launch
                }
                val chargedResult = chargeActiveTimeOnResult(result, activeSince)
                processor.submit(AgentCommandPriority.CONTROL) {
                    applyLoopResult(runId, chargedResult)
                    AgentCommandResult.Accepted(chargedResult.run.revision, runId)
                }
                handedBack = true
            } finally {
                // Belt and braces: an unexpected throw must not leave the slot held either.
                if (!handedBack) runCatching { releaseSlotAndPromote(runId) }
            }
        }
        attachJob(runId, job)
    }

    /**
     * Gives the admission slot back and lets the next queued run start.
     *
     * Releases only when the slot still belongs to [runId], so a late exit from a superseded
     * execution cannot steal the slot from the run that legitimately holds it now.
     */
    internal suspend fun AgentRunOwner.releaseSlotAndPromote(runId: String) {
        if (activeExecution(runId) == null) return
        // A run that is stopping keeps the slot on purpose: its native/foreground settlement is the
        // only thing allowed to release it (`AgentRunStopSettlementTest` pins this contract). The
        // slot exists to stop a second execution starting beside one that is still winding down.
        val state = runCatching { journal.readRun(runId)?.run?.state }.getOrNull()
        if (state == AgentRunState.STOPPING || state == AgentRunState.PAUSING) return
        if (releaseExecution(runId) != null) {
            schedulePromoteNextWaiting()
        }
    }

internal suspend fun AgentRunOwner.settlePause(runId: String) {
        val snapshot = journal.readRun(runId) ?: return
        val run = snapshot.run
        if (run.state != AgentRunState.PAUSING) return
        val now = wallClockMillis()
        // Carry the typed request reason through the PAUSING window; legacy/unknown values fall
        // back to USER_REQUESTED rather than persisting an internal recovery reason.
        val pauseReason = when (run.reason) {
            AgentPauseReason.FOREGROUND_SERVICE_UNAVAILABLE,
            AgentPauseReason.UNKNOWN,
            AgentPauseReason.RESOURCE_BUSY,
            AgentPauseReason.APPROVAL_EXPIRED,
            AgentPauseReason.APPROVAL_STALE,
            AgentPauseReason.MODEL_PROTOCOL_ERROR,
            AgentPauseReason.CONTEXT_LIMIT,
            AgentPauseReason.PERMISSION_DENIED_LOOP,
            AgentPauseReason.BUDGET_LIMIT -> run.reason
            else -> AgentPauseReason.USER_REQUESTED
        }
        val paused = run.copy(
            state = AgentRunState.PAUSED,
            reason = pauseReason,
            revision = run.revision + 1,
            updatedAtMillis = now
        )
        try {
            journal.commit(
                UpdateRunTransition(
                    ids.nextId("cmd"),
                    paused,
                    AgentDisplayStatus.PAUSED,
                    run.revision
                )
            )
        } catch (_: AgentJournalRejectedException) {
            return
        }
        releaseActive(runId)
    }

internal suspend fun AgentRunOwner.settleCancel(runId: String) {
        val snapshot = journal.readRun(runId) ?: return
        val run = snapshot.run
        if (run.state != AgentRunState.STOPPING) return
        val now = wallClockMillis()
        val cancelled = run.copy(
            state = AgentRunState.CANCELLED,
            reason = AgentPauseReason.NONE,
            revision = run.revision + 1,
            updatedAtMillis = now
        )
        try {
            journal.commit(
                UpdateRunTransition(
                    ids.nextId("cmd"),
                    cancelled,
                    AgentDisplayStatus.CANCELLED,
                    run.revision
                )
            )
        } catch (_: AgentJournalRejectedException) {
            return
        }
        appendTerminalEventIfNeeded(cancelled, AgentDisplayStatus.CANCELLED)
        releaseActive(runId)
    }

internal suspend fun AgentRunOwner.applyLoopResult(runId: String, result: AgentLoopResult) {
        val snapshot = journal.readRun(runId) ?: return
        val current = snapshot.run
        if (current.state.isTerminal) {
            releaseActive(runId)
            return
        }
        if (current.state == AgentRunState.STOPPING) {
            // The loop ended, but the native/network owner may still be winding down. Settle only
            // through the typed resource settlement; never write CANCELLED from loop completion.
            startStopSettlement(
                runId = runId,
                runEpoch = current.epoch,
                job = null,
                executionReturned = true
            )
            return
        }
        when (result) {
            is AgentLoopResult.Completed -> completeRun(runId, current, result)
            is AgentLoopResult.WaitingUser -> waitForUser(runId, current, result)
            is AgentLoopResult.WaitingApproval -> waitForApproval(runId, current, result)
            is AgentLoopResult.Paused -> {
                if (current.state != AgentRunState.RUNNING) {
                    releaseActive(runId)
                    return
                }
                val paused = current.copy(
                    state = AgentRunState.PAUSED,
                    reason = result.reason,
                    revision = current.revision + 1,
                    updatedAtMillis = wallClockMillis(),
                    spentBudget = result.run.spentBudget
                )
                commitOrRelease(runId, paused, AgentDisplayStatus.PAUSED)
            }
            is AgentLoopResult.NeedsReview -> {
                if (current.state != AgentRunState.RUNNING) {
                    releaseActive(runId)
                    return
                }
                val review = current.copy(
                    state = AgentRunState.NEEDS_REVIEW,
                    reason = AgentPauseReason.UNKNOWN,
                    revision = current.revision + 1,
                    updatedAtMillis = wallClockMillis(),
                    spentBudget = result.run.spentBudget
                )
                commitOrRelease(runId, review, AgentDisplayStatus.NEEDS_REVIEW)
            }
            is AgentLoopResult.Failed -> {
                if (current.state == AgentRunState.PAUSING) {
                    return
                }
                val failed = current.copy(
                    state = AgentRunState.FAILED,
                    reason = AgentPauseReason.NONE,
                    revision = current.revision + 1,
                    updatedAtMillis = wallClockMillis(),
                    spentBudget = result.run.spentBudget
                )
                commitOrRelease(runId, failed, AgentDisplayStatus.FAILED)
            }
            is AgentLoopResult.Cancelled -> {
                if (current.state == AgentRunState.PAUSING) {
                    settlePause(runId)
                } else {
                    val interrupted = current.copy(
                        state = AgentRunState.INTERRUPTED,
                        reason = AgentPauseReason.INTERRUPTED,
                        revision = current.revision + 1,
                        updatedAtMillis = wallClockMillis(),
                        spentBudget = result.run.spentBudget
                    )
                    commitOrRelease(runId, interrupted, AgentDisplayStatus.INTERRUPTED)
                }
            }
        }
    }

internal suspend fun AgentRunOwner.completeRun(
        runId: String,
        current: AgentRun,
        result: AgentLoopResult.Completed
    ) {
        if (current.state != AgentRunState.RUNNING) {
            releaseActive(runId)
            return
        }
        // Final-vs-interjection arbitration: atomically close only if no interjection arrived.
        if (!tryCloseInterjectionsBeforeComplete(runId)) {
            val runForRelaunch = persistDeferredFinalBudget(current, result) ?: return
            launchExecution(
                runId = runId,
                epoch = runForRelaunch.epoch,
                resume = deferredFinalResume(result.transcript),
                modelKey = modelResources.resolve(runForRelaunch.modelBinding),
                revision = runForRelaunch.revision,
                taskId = runForRelaunch.taskId
            )
            return
        }
        val succeeded = current.copy(
            state = AgentRunState.SUCCEEDED,
            reason = AgentPauseReason.NONE,
            revision = current.revision + 1,
            updatedAtMillis = wallClockMillis(),
            spentBudget = result.run.spentBudget
        )
        commitOrRelease(
            runId,
            succeeded,
            AgentDisplayStatus.SUCCEEDED,
            terminalSummary = result.finalText
        )
    }

internal suspend fun AgentRunOwner.waitForUser(
        runId: String,
        current: AgentRun,
        result: AgentLoopResult.WaitingUser
    ) {
        if (current.state != AgentRunState.RUNNING) {
            releaseActive(runId)
            return
        }
        // 落库时间戳一律墙钟：askedAtMillis 会被 journal 抄进 task.updatedAtMillis，
        // 与 createdAt 混用两套时钟会直接撞上 task 的不变量。
        val now = wallClockMillis()
        val question = AgentQuestion(
            questionId = ids.nextId("question"),
            runId = runId,
            stepIndex = result.transcript.nextStepIndex - 1,
            text = result.questionText,
            options = result.options,
            status = AgentQuestionStatus.OPEN,
            askedAtMillis = now
        )
        val next = current.copy(
            state = AgentRunState.WAITING_USER,
            reason = AgentPauseReason.NONE,
            revision = current.revision + 1,
            updatedAtMillis = now,
            spentBudget = result.run.spentBudget
        )
        val committed = try {
            journal.commit(
                AskQuestionTransition(
                    commandId = ids.nextId("cmd"),
                    question = question,
                    nextRun = next,
                    taskDisplay = AgentDisplayStatus.WAITING_USER,
                    expectedRevision = current.revision
                )
            )
        } catch (_: AgentJournalRejectedException) {
            return
        }
        if (committed.runRevision == null) return
        suspended[runId] = result.transcript
        // S4: the durable token is the restart material for this exact park.
        recordParkToken(
            run = next,
            transcript = result.transcript,
            kind = AgentParkKind.USER,
            questionId = question.questionId
        )
        // S2 / WF-17: an ordinary park releases the single admission slot. The durable question and
        // the in-memory transcript stay; only the owner's slot is handed to the next queued run.
        releaseSlotForPark(runId)
    }

/**
 * Enters WAITING_APPROVAL only for a durable invocation and a PENDING approval that are fully bound
 * to each other and to the current run epoch/policy version. A missing or unbound pairing fails the
 * run closed instead of leaving a pending prompt with no invocation behind it.
 */
internal suspend fun AgentRunOwner.waitForApproval(
        runId: String,
        current: AgentRun,
        result: AgentLoopResult.WaitingApproval
    ) {
        if (current.state != AgentRunState.RUNNING) {
            releaseActive(runId)
            return
        }
        val approval = result.approval
        if (approval == null) {
            failApprovalWait(runId, current, "The runtime produced no approval for the waiting tool call.")
            return
        }
        val invocation = toolLedger.readInvocation(result.invocationId)
        val bound = invocation != null &&
            invocation.runId == runId &&
            invocation.status == ToolInvocationStatus.WAITING_APPROVAL &&
            approval.invocationId == invocation.invocationId &&
            approval.argumentsHash == invocation.argumentsHash &&
            approval.toolSchemaHash == invocation.schemaHash &&
            approval.resourceFingerprint == invocation.resourceFingerprint &&
            approval.runEpoch == current.epoch &&
            approval.policyVersion == current.policy.policyVersion
        if (!bound) {
            failApprovalWait(
                runId,
                current,
                "The pending approval is not bound to a recorded invocation."
            )
            return
        }
        val committed = try {
            journal.commit(
                UpsertApprovalTransition(
                    commandId = ids.nextId("cmd"),
                    approval = approval,
                    expectedRevision = current.revision
                )
            )
        } catch (_: AgentJournalRejectedException) {
            return
        }
        val revision = committed.runRevision ?: current.revision
        val now = wallClockMillis()
        val next = current.copy(
            state = AgentRunState.WAITING_APPROVAL,
            reason = AgentPauseReason.NONE,
            revision = revision + 1,
            updatedAtMillis = now,
            spentBudget = result.run.spentBudget
        )
        try {
            journal.commit(
                UpdateRunTransition(
                    ids.nextId("cmd"),
                    next,
                    AgentDisplayStatus.WAITING_APPROVAL,
                    revision
                )
            )
        } catch (_: AgentJournalRejectedException) {
            return
        }
        pendingApprovals[runId] = PendingApprovalExecution(
            approvalId = approval.approvalId,
            invocationId = invocation.invocationId,
            callHash = result.callHash,
            toolKey = invocation.toolKey
        )
        suspended[runId] = result.transcript
        // S4: persist the exact approval-park material before releasing the admission slot.
        recordParkToken(
            run = next,
            transcript = result.transcript,
            kind = AgentParkKind.APPROVAL,
            approvalId = approval.approvalId,
            invocationId = invocation.invocationId
        )
        // S2 / WF-17: an ordinary tool-approval park releases the single admission slot too. The
        // pending approval + invocation stay durable; only the in-memory slot is freed.
        releaseSlotForPark(runId)
    }

/** Fails the run closed when a waiting result cannot be paired with a durable invocation. */
private suspend fun AgentRunOwner.failApprovalWait(
    runId: String,
    current: AgentRun,
    message: String
) {
    val failed = current.copy(
        state = AgentRunState.FAILED,
        reason = AgentPauseReason.NONE,
        revision = current.revision + 1,
        updatedAtMillis = wallClockMillis()
    )
    try {
        journal.commit(
            UpdateRunTransition(
                ids.nextId("cmd"),
                failed,
                AgentDisplayStatus.FAILED,
                current.revision
            )
        )
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: AgentJournalRejectedException) {
        releaseActive(runId)
        return
    }
    appendTerminalEventIfNeeded(failed, AgentDisplayStatus.FAILED, message)
    clearParkToken(runId)
    releaseActive(runId)
}

internal suspend fun AgentRunOwner.commitOrRelease(
        runId: String,
        updated: AgentRun,
        display: AgentDisplayStatus,
        terminalSummary: String? = null
    ) {
        val snapshot = journal.readRun(runId) ?: return
        try {
            journal.commit(
                UpdateRunTransition(
                    ids.nextId("cmd"),
                    updated.copy(revision = snapshot.run.revision + 1),
                    display,
                    snapshot.run.revision
                )
            )
            appendTerminalEventIfNeeded(updated, display, terminalSummary)
        } catch (_: AgentJournalRejectedException) {
            return
        }
        clearParkToken(runId)
        releaseActive(runId)
    }

internal suspend fun AgentRunOwner.appendTerminalEventIfNeeded(
        updated: AgentRun,
        display: AgentDisplayStatus,
        terminalSummary: String? = null
    ) {
        if (display != AgentDisplayStatus.SUCCEEDED &&
            display != AgentDisplayStatus.FAILED &&
            display != AgentDisplayStatus.CANCELLED
        ) {
            return
        }
        val snapshot = journal.readRun(updated.runId) ?: return
        val event = AgentEvent(
            eventId = ids.nextId("event"),
            runId = updated.runId,
            sequence = snapshot.run.lastSequence + 1,
            type = AgentEventTypes.RUN_TERMINAL,
            createdAtMillis = wallClockMillis(),
            summary = if (display == AgentDisplayStatus.SUCCEEDED) {
                boundedTerminalSummary(terminalSummary) ?: display.name
            } else {
                display.name
            }
        )
        try {
            journal.commit(
                AppendEventsTransition(
                    ids.nextId("cmd"),
                    updated.runId,
                    listOf(event),
                    snapshot.run.revision
                )
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: AgentJournalRejectedException) {
            // A concurrent terminal/recovery commit already settled; the audit event is optional.
        }
    }

internal suspend fun AgentRunOwner.applyLoopFailure(runId: String, failure: Throwable) {
        val snapshot = journal.readRun(runId) ?: return
        val current = snapshot.run
        if (current.state.isTerminal) {
            releaseActive(runId)
            return
        }
        if (current.state == AgentRunState.STOPPING) {
            // A throw while stopping is still a stop: keep the fence until real quiescence.
            startStopSettlement(
                runId = runId,
                runEpoch = current.epoch,
                job = null,
                executionReturned = true
            )
            return
        }
        val failed = current.copy(
            state = AgentRunState.FAILED,
            reason = AgentPauseReason.NONE,
            revision = current.revision + 1,
            updatedAtMillis = wallClockMillis()
        )
        try {
            journal.commit(
                UpdateRunTransition(ids.nextId("cmd"), failed, AgentDisplayStatus.FAILED, current.revision)
            )
        } catch (_: AgentJournalRejectedException) {
            return
        }
        appendTerminalEventIfNeeded(failed, AgentDisplayStatus.FAILED)
        clearParkToken(runId)
        releaseActive(runId)
    }

/**
 * Releases the single owner admission slot for a run that is durably parked (S2 / WF-17).
 *
 * Deliberately NOT [releaseActive]: a park must keep [AgentRunOwner.suspended] and
 * [AgentRunOwner.pendingApprovals] because the later answer/approval resume consumes them. Only the
 * in-memory slot is freed, then the next queued run is promoted.
 */
internal fun AgentRunOwner.releaseSlotForPark(runId: String) {
    if (activeExecution(runId) == null) return
    releaseExecution(runId)
    promoteNextWaiting()
}

internal fun AgentRunOwner.releaseActive(runId: String) {
    suspended.remove(runId)
    pendingApprovals.remove(runId)
    pendingResumes.remove(runId)
    stopSettlements.remove(runId)
    val removed = closeInterjectionsAndReleaseExecution(runId)
    scope.launch { clearParkToken(runId) }
    if (removed != null) promoteNextWaiting()
}

