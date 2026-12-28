package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentDisplayStatus
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.core.agent.contract.UpdateRunTransition
import com.muyuchat.core.agent.runtime.AgentTranscriptEntry
import com.muyuchat.core.agent.runtime.journal.AgentJournalRejectedException
import kotlinx.coroutines.CancellationException

private const val MAX_RETAINED_UNSETTLED_CLOSURES = 256

/**
 * Atomic owner-side arbitration for user interjections, durable persistence fan-out, steering
 * attempt interruption, and terminal closure reporting.
 *
 * Lock order: `interjectionArbitrationLock -> interjectionQueues.registryLock -> queue.lock`.
 * Persistence writes and callbacks strictly execute OUTSIDE every lock.
 */
internal fun AgentRunOwner.offerInterjectionAtomic(
    runId: String,
    commandId: String?,
    text: String,
    chatSessionId: String? = null,
    taskId: String? = null,
    expectedRunRevision: Long? = null
): AgentInterjectionEnqueue? {
    val now = wallClockMillis()
    val outcome: QueueOfferOutcome
    val steeringTarget: SteeringInterruptTarget?
    synchronized(interjectionArbitrationLock) {
        val active = activeExecution(runId)
        if (active == null) {
            val records = if (commandId != null) {
                listOf(
                    rejectedTerminalRecord(
                        runId = runId,
                        commandId = commandId,
                        text = text,
                        atMillis = now,
                        chatSessionId = chatSessionId,
                        taskId = taskId,
                        revision = expectedRunRevision ?: 0L
                    )
                )
            } else {
                emptyList()
            }
            outcome = QueueOfferOutcome(
                result = AgentInterjectionEnqueue.Rejected(AgentInterjectionRejectionReason.RUN_TERMINAL),
                isDuplicateReplay = false,
                records = records
            )
            steeringTarget = null
        } else {
            val revision = expectedRunRevision ?: active.revision
            val resolvedTaskId = taskId ?: active.taskId
            outcome = interjectionQueues.offerEntryWithMetadataUnpersisted(
                runId = runId,
                commandId = commandId,
                text = text,
                atMillis = now,
                chatSessionId = chatSessionId,
                taskId = resolvedTaskId,
                revision = revision
            )
            steeringTarget = claimSteeringTargetLocked(runId, active.epoch, resolvedTaskId, outcome)
        }
    }
    val persisted = persistOwnerAndQueueRecordsChecked(outcome.records)
    if (!persisted && !outcome.isDuplicateReplay && outcome.result is AgentInterjectionEnqueue.Accepted) {
        synchronized(interjectionArbitrationLock) {
            interjectionQueues.rollbackUnconfirmedOffer(runId, outcome)
            if (steeringTarget != null) {
                interjectionQueues.unmarkSteeringInterrupt(runId, steeringTarget.attemptId)
            }
        }
        return AgentInterjectionEnqueue.Rejected(AgentInterjectionRejectionReason.PERSISTENCE_FAILED)
    }
    if (steeringTarget != null) {
        triggerSteeringInterrupt(steeringTarget)
    }
    return outcome.result
}

internal fun AgentRunOwner.enqueueInterjectionAtomic(runId: String, text: String): Boolean {
    val now = wallClockMillis()
    val outcome: QueueOfferOutcome
    val steeringTarget: SteeringInterruptTarget?
    synchronized(interjectionArbitrationLock) {
        val active = activeExecution(runId) ?: return false
        outcome = interjectionQueues.enqueueEntryUnpersisted(
            runId = runId,
            text = text,
            atMillis = now,
            taskId = active.taskId,
            revision = active.revision
        )
        steeringTarget = claimSteeringTargetLocked(runId, active.epoch, active.taskId, outcome)
    }
    val persisted = persistOwnerAndQueueRecordsChecked(outcome.records)
    if (!persisted && !outcome.isDuplicateReplay && outcome.result is AgentInterjectionEnqueue.Accepted) {
        synchronized(interjectionArbitrationLock) {
            interjectionQueues.rollbackUnconfirmedOffer(runId, outcome)
            if (steeringTarget != null) {
                interjectionQueues.unmarkSteeringInterrupt(runId, steeringTarget.attemptId)
            }
        }
        return false
    }
    if (steeringTarget != null) {
        triggerSteeringInterrupt(steeringTarget)
    }
    return when (val result = outcome.result) {
        is AgentInterjectionEnqueue.Accepted -> !result.evictedOldest
        else -> false
    }
}

/**
 * Triggers attempt-level steering only when `(runId, expectedEpoch)` matches the currently active
 * execution and active attempt. Late calls from an old run or epoch are strictly ignored.
 */
internal fun AgentRunOwner.requestSteeringInterruptForActive(
    runId: String,
    expectedEpoch: Long? = null
): Boolean {
    val target = synchronized(interjectionArbitrationLock) {
        val active = activeExecution(runId) ?: return false
        if (expectedEpoch != null && active.epoch != expectedEpoch) return false
        val attempt = attemptRegistry.active(runId) ?: return false
        if (attempt.epoch != active.epoch) return false
        if (!interjectionQueues.markSteeringInterrupt(runId, attempt.attemptId)) return false
        SteeringInterruptTarget(
            taskId = active.taskId,
            runId = runId,
            epoch = active.epoch,
            attemptId = attempt.attemptId
        )
    }
    return triggerSteeringInterrupt(target)
}

/**
 * Atomically checks and closes [runId]'s queue before committing `SUCCEEDED`.
 * Returns `false` when an interjection won the race before terminal commit so Final is deferred.
 */
internal fun AgentRunOwner.tryCloseInterjectionsBeforeComplete(runId: String): Boolean =
    synchronized(interjectionArbitrationLock) {
        interjectionQueues.closeIfEmpty(runId) is AgentInterjectionQueues.CloseIfEmptyResult.Closed
    }

/**
 * Persists elapsed active-time / spent-budget delta before relaunching a deferred Final so
 * `launchExecution`'s journal re-read never drops budget consumed before the racing interjection.
 */
internal suspend fun AgentRunOwner.persistDeferredFinalBudget(
    current: AgentRun,
    result: AgentLoopResult.Completed
): AgentRun? {
    if (result.run.spentBudget == current.spentBudget) return current
    val updated = current.copy(
        revision = current.revision + 1,
        updatedAtMillis = wallClockMillis(),
        spentBudget = result.run.spentBudget
    )
    return try {
        journal.commit(
            UpdateRunTransition(
                commandId = ids.nextId("cmd"),
                run = updated,
                taskDisplay = AgentDisplayStatus.RUNNING,
                expectedRevision = current.revision
            )
        )
        updated
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: AgentJournalRejectedException) {
        null
    }
}

/** Strips a trailing uncommitted Final `AssistantEnvelope` so the deferred transcript stays paired. */
internal fun deferredFinalResume(transcript: AgentLoopTranscript): AgentLoopResume {
    val entries = transcript.entries
    val trimmed = if (entries.lastOrNull() is AgentTranscriptEntry.AssistantEnvelope) {
        entries.dropLast(1)
    } else {
        entries
    }
    return AgentLoopResume(
        transcript = transcript.copy(
            entries = trimmed,
            nextStepIndex = transcript.nextStepIndex
        )
    )
}

/**
 * Closes [runId]'s queue and releases the execution slot under the same arbitration monitor, then
 * persists and surfaces every unsettled entry strictly outside locks.
 */
internal fun AgentRunOwner.closeInterjectionsAndReleaseExecution(
    runId: String
): ActiveExecution? {
    val closeOutcome: QueueCloseOutcome
    val removed: ActiveExecution?
    synchronized(interjectionArbitrationLock) {
        closeOutcome = interjectionQueues.closeAndClearUnpersisted(runId)
        removed = releaseExecution(runId)
        if (closeOutcome.closure.rejectedEntries.isNotEmpty()) {
            rememberUnsettledClosureLocked(runId, closeOutcome.closure.rejectedEntries)
        }
    }
    persistOwnerAndQueueRecords(closeOutcome.records)
    if (closeOutcome.closure.rejectedEntries.isNotEmpty()) {
        interjectionQueues.notifyUnsettledClosure(runId, closeOutcome.closure)
        notifyOwnerUnsettledClosure(runId, closeOutcome.closure)
    }
    return removed
}

internal fun AgentRunOwner.persistOwnerAndQueueRecords(records: List<PersistedInterjectionRecord>) {
    if (records.isEmpty()) return
    interjectionQueues.persistExternalRecords(records)
    val ownerPersistence = interjectionPersistence
    if (ownerPersistence != null && ownerPersistence !== interjectionQueues.persistence) {
        persistInterjectionRecordsSafely(ownerPersistence, records)
    }
}

internal fun AgentRunOwner.persistOwnerAndQueueRecordsChecked(
    records: List<PersistedInterjectionRecord>
): Boolean {
    if (records.isEmpty()) return true
    if (!interjectionQueues.persistExternalRecordsChecked(records)) return false
    val ownerPersistence = interjectionPersistence
    if (ownerPersistence != null && ownerPersistence !== interjectionQueues.persistence) {
        if (!persistInterjectionRecordsChecked(ownerPersistence, records)) return false
    }
    return true
}

internal fun AgentRunOwner.markRecoveredSurfacedInternal(
    runId: String,
    interjectionIds: Collection<String>
): Int {
    if (interjectionIds.isEmpty()) return 0
    val now = wallClockMillis()
    val queueStore = interjectionQueues.persistence
    val ownerStore = interjectionPersistence
    val queueMarked = queueStore?.markRecoveredSurfaced(runId, interjectionIds, now) ?: 0
    val ownerMarked = if (ownerStore != null && ownerStore !== queueStore) {
        ownerStore.markRecoveredSurfaced(runId, interjectionIds, now)
    } else {
        0
    }
    return maxOf(queueMarked, ownerMarked)
}

internal fun AgentRunOwner.restoreRecoveredToQueueInternal(
    runId: String,
    records: List<PersistedInterjectionRecord>
): Int {
    if (records.isEmpty()) return 0
    val restored = synchronized(interjectionArbitrationLock) {
        interjectionQueues.restoreRecoveredToQueueUnpersisted(runId, records)
    }
    persistOwnerAndQueueRecords(restored)
    return restored.size
}

internal fun AgentRunOwner.applyRecoveryDispositionInternal(
    runId: String,
    runState: AgentRunState?,
    records: List<PersistedInterjectionRecord>
): Int {
    if (records.isEmpty()) return 0
    val toRestore = ArrayList<PersistedInterjectionRecord>()
    val toMarkSurfaced = ArrayList<String>()
    for (record in records) {
        val disposition = AgentInterjectionRecoveryClassifier.classify(runState, record.status)
        when {
            AgentInterjectionRecoveryClassifier.shouldRestoreToQueue(disposition) ->
                toRestore.add(record)
            AgentInterjectionRecoveryClassifier.shouldMarkSurfacedRejected(disposition) ->
                toMarkSurfaced.add(record.interjectionId)
            // KEEP_FOR_PAUSED, KEEP_FOR_APPROVAL, KEEP_FOR_USER_ANSWER, HOLD_FOR_REVIEW:
            // deliberately left untouched durably so nothing is dropped or prematurely rejected.
            else -> Unit
        }
    }
    val restoredCount = if (toRestore.isNotEmpty()) {
        restoreRecoveredToQueueInternal(runId, toRestore)
    } else {
        0
    }
    val surfacedCount = if (toMarkSurfaced.isNotEmpty()) {
        markRecoveredSurfacedInternal(runId, toMarkSurfaced)
    } else {
        0
    }
    return restoredCount + surfacedCount
}

internal fun AgentRunOwner.persistDistinctOwnerInterjectionRecord(
    runId: String,
    interjectionId: String,
    status: InterjectionStatus,
    textOverride: String? = null
) {
    val ownerPersistence = interjectionPersistence ?: return
    if (ownerPersistence === interjectionQueues.persistence) return
    val state = interjectionQueues.queueFor(runId).entryStateOf(interjectionId)
    val existing = ownerPersistence.findById(interjectionId)
    val now = wallClockMillis()
    val record = PersistedInterjectionRecord(
        commandId = state?.commandId ?: existing?.commandId ?: interjectionId,
        interjectionId = interjectionId,
        version = state?.version ?: existing?.version ?: 1L,
        chatSessionId = state?.chatSessionId ?: existing?.chatSessionId,
        taskId = state?.taskId ?: existing?.taskId,
        runId = runId,
        revision = state?.revision ?: existing?.revision ?: 0L,
        text = textOverride ?: existing?.text.orEmpty(),
        status = status,
        createdAtMillis = existing?.createdAtMillis ?: now,
        updatedAtMillis = now
    )
    persistInterjectionRecordsSafely(ownerPersistence, listOf(record))
}

internal fun AgentRunOwner.unsettledEntriesSnapshot(runId: String): List<UnsettledInterjectionSnapshot> =
    synchronized(interjectionArbitrationLock) { unsettledClosures[runId].orEmpty() }

private fun AgentRunOwner.claimSteeringTargetLocked(
    runId: String,
    activeEpoch: Long,
    taskId: String?,
    outcome: QueueOfferOutcome
): SteeringInterruptTarget? {
    if (interruptActiveModelAttemptTarget == null && interruptActiveModelAttempt == null) return null
    if (outcome.isDuplicateReplay) return null
    if (outcome.result !is AgentInterjectionEnqueue.Accepted) return null
    val attempt = attemptRegistry.active(runId) ?: return null
    if (attempt.epoch != activeEpoch) return null
    return if (interjectionQueues.markSteeringInterrupt(runId, attempt.attemptId)) {
        SteeringInterruptTarget(
            taskId = taskId,
            runId = runId,
            epoch = activeEpoch,
            attemptId = attempt.attemptId
        )
    } else {
        null
    }
}

private fun AgentRunOwner.triggerSteeringInterrupt(target: SteeringInterruptTarget): Boolean {
    val targetCallback = interruptActiveModelAttemptTarget
    val legacyCallback = interruptActiveModelAttempt
    if (targetCallback == null && legacyCallback == null) {
        interjectionQueues.unmarkSteeringInterrupt(target.runId, target.attemptId)
        return false
    }
    return try {
        val interrupted = if (targetCallback != null) {
            targetCallback(target)
        } else {
            requireNotNull(legacyCallback)(target.runId)
        }
        if (!interrupted) {
            interjectionQueues.unmarkSteeringInterrupt(target.runId, target.attemptId)
        }
        interrupted
    } catch (cancelled: CancellationException) {
        interjectionQueues.unmarkSteeringInterrupt(target.runId, target.attemptId)
        throw cancelled
    } catch (_: Throwable) {
        interjectionQueues.unmarkSteeringInterrupt(target.runId, target.attemptId)
        false
    }
}

private fun AgentRunOwner.notifyOwnerUnsettledClosure(
    runId: String,
    closure: InterjectionTerminalClosure
) {
    val callback = onUnsettledInterjections ?: return
    try {
        callback(runId, closure)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Throwable) {
        // Listener failure must never abort terminal cleanup.
    }
}

private fun AgentRunOwner.rememberUnsettledClosureLocked(
    runId: String,
    entries: List<UnsettledInterjectionSnapshot>
) {
    unsettledClosures.remove(runId)
    unsettledClosures[runId] = entries.toList()
    while (unsettledClosures.size > MAX_RETAINED_UNSETTLED_CLOSURES) {
        val first = unsettledClosures.entries.iterator()
        if (first.hasNext()) {
            first.next()
            first.remove()
        }
    }
}

private fun rejectedTerminalRecord(
    runId: String,
    commandId: String,
    text: String,
    atMillis: Long,
    chatSessionId: String?,
    taskId: String?,
    revision: Long
): PersistedInterjectionRecord = PersistedInterjectionRecord(
    commandId = commandId,
    interjectionId = "rej-$commandId",
    version = 1L,
    chatSessionId = chatSessionId,
    taskId = taskId,
    runId = runId,
    revision = revision,
    text = text.trim().take(AgentInterjectionQueue.MAX_CHARS),
    status = InterjectionStatus.REJECTED,
    createdAtMillis = atMillis,
    updatedAtMillis = atMillis,
    rejectionReason = AgentInterjectionRejectionReason.RUN_TERMINAL
)

internal fun AgentRunOwner.chargeActiveTimeOnResult(
    result: AgentLoopResult,
    activeSinceMillis: Long
): AgentLoopResult {
    val updatedSpent = AgentBudgetPolicy(clock).chargeRunActiveTime(result.run.spentBudget, activeSinceMillis)
    val updatedRun = result.run.copy(spentBudget = updatedSpent)
    return when (result) {
        is AgentLoopResult.Completed -> result.copy(run = updatedRun)
        is AgentLoopResult.WaitingUser -> result.copy(run = updatedRun)
        is AgentLoopResult.WaitingApproval -> result.copy(run = updatedRun)
        is AgentLoopResult.Paused -> result.copy(run = updatedRun)
        is AgentLoopResult.NeedsReview -> result.copy(run = updatedRun)
        is AgentLoopResult.Failed -> result.copy(run = updatedRun)
        is AgentLoopResult.Cancelled -> result.copy(run = updatedRun)
    }
}

internal fun AgentRunOwner.hydratePendingInterjectionsForRun(
    runId: String,
    epoch: Long,
    revision: Long,
    taskId: String?
) {
    val persisted = effectiveInterjectionPersistence?.listUnappliedForRun(runId).orEmpty()
    if (persisted.isEmpty()) return
    // Preserve each persisted record's interjectionId/commandId/version so later ack/withdraw/close
    // transitions update the exact durable row instead of leaving a phantom QUEUED duplicate.
    val records = if (taskId == null) {
        persisted
    } else {
        persisted.map { record ->
            if (record.taskId == null) record.copy(taskId = taskId) else record
        }
    }
    val restored = synchronized(interjectionArbitrationLock) {
        if (activeExecution(runId)?.epoch != epoch) return
        interjectionQueues.restoreRecoveredToQueueUnpersisted(runId, records)
    }
    persistOwnerAndQueueRecords(restored)
}

/** Bounded visible-answer text for the terminal audit event (4 KiB summary hard limit). */
internal fun boundedTerminalSummary(text: String?): String? {
    val normalized = text
        ?.filterNot { it.isISOControl() && it != '\n' && it != '\t' }
        ?.trim()
        .orEmpty()
    return normalized
        .take(1_200)
        .takeIf { it.isNotEmpty() }
}
