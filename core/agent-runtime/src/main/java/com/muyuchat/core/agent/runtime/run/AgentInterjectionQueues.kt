package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.runtime.AgentTranscriptEntry
import kotlinx.coroutines.CancellationException

/**
 * Registry of [AgentInterjectionQueue]s, one per live run, protected by a single monitor and a
 * bounded tombstone map ([MAX_TOMBSTONES]) so once a run is closed via [closeForTerminal],
 * [closeAndClear], or [clear], concurrent or late offers can NEVER resurrect an open queue.
 *
 * Lock order: `registryLock -> queue.lock`. Persistence and callbacks strictly execute OUTSIDE all
 * locks so storage latency or listeners never block barrier claims or arbitration.
 */
class AgentInterjectionQueues(
    private val ids: AgentIdGenerator = UuidAgentIdGenerator(),
    internal val persistence: AgentInterjectionPersistence? = null,
    private val wallClockMillis: () -> Long = System::currentTimeMillis,
    private val onUnsettledClosure: ((runId: String, closure: InterjectionTerminalClosure) -> Unit)? = null,
    private val onPersistenceFailure: ((PersistedInterjectionRecord, Throwable) -> Unit)? = null
) {
    private val registryLock = Any()
    private val queues = HashMap<String, AgentInterjectionQueue>()
    private val closedTombstones = LinkedHashMap<String, Long>()
    private val goalVersions = HashMap<String, Int>()
    private val countedClaimedIdsByRun = HashMap<String, LinkedHashSet<String>>()

    /**
     * The queue for [runId], created on first use. If [runId] has already been tombstoned, returns
     * a detached already-closed queue so late callers receive `RUN_TERMINAL` without resurrecting
     * registry state.
     */
    fun queueFor(runId: String): AgentInterjectionQueue = synchronized(registryLock) {
        if (runId in closedTombstones) {
            return AgentInterjectionQueue(ids, ownerRunId = runId).apply { closeForTerminal() }
        }
        queues.getOrPut(runId) { AgentInterjectionQueue(ids, ownerRunId = runId) }
    }

    /** Buffers one interjection for [runId]. */
    fun enqueue(runId: String, text: String, atMillis: Long): Boolean =
        when (val result = enqueueEntry(runId, text, atMillis)) {
            is AgentInterjectionEnqueue.Accepted -> !result.evictedOldest
            is AgentInterjectionEnqueue.Rejected -> false
        }

    /** See [AgentInterjectionQueue.offerEntry]. Null means the run queue is full. */
    fun offerEntry(runId: String, text: String, atMillis: Long): AgentInterjectionEnqueue? =
        offerEntryWithMetadataDetailed(runId, commandId = null, text = text, atMillis = atMillis).result

    /** Command-id deduplicated offer. Null means the run queue is full. */
    fun offerEntryWithId(
        runId: String,
        commandId: String,
        text: String,
        atMillis: Long
    ): AgentInterjectionEnqueue? =
        offerEntryWithMetadataDetailed(runId, commandId = commandId, text = text, atMillis = atMillis).result

    /** Metadata-carrying deduplicated offer; persists records strictly outside locks. */
    fun offerEntryWithMetadata(
        runId: String,
        commandId: String,
        text: String,
        atMillis: Long,
        chatSessionId: String? = null,
        taskId: String? = null,
        revision: Long = 0L
    ): AgentInterjectionEnqueue? = offerEntryWithMetadataDetailed(
        runId = runId,
        commandId = commandId,
        text = text,
        atMillis = atMillis,
        chatSessionId = chatSessionId,
        taskId = taskId,
        revision = revision
    ).result

    internal fun offerEntryWithMetadataDetailed(
        runId: String,
        commandId: String?,
        text: String,
        atMillis: Long,
        chatSessionId: String? = null,
        taskId: String? = null,
        revision: Long = 0L
    ): QueueOfferOutcome {
        val outcome = offerEntryWithMetadataUnpersisted(
            runId = runId,
            commandId = commandId,
            text = text,
            atMillis = atMillis,
            chatSessionId = chatSessionId,
            taskId = taskId,
            revision = revision
        )
        val persisted = persistInterjectionRecordsChecked(persistence, outcome.records, onPersistenceFailure)
        if (!persisted && !outcome.isDuplicateReplay && outcome.result is AgentInterjectionEnqueue.Accepted) {
            rollbackUnconfirmedOffer(runId, outcome)
            return QueueOfferOutcome(
                result = AgentInterjectionEnqueue.Rejected(AgentInterjectionRejectionReason.PERSISTENCE_FAILED),
                isDuplicateReplay = false,
                records = emptyList()
            )
        }
        return outcome
    }

    internal fun offerEntryWithMetadataUnpersisted(
        runId: String,
        commandId: String?,
        text: String,
        atMillis: Long,
        chatSessionId: String? = null,
        taskId: String? = null,
        revision: Long = 0L
    ): QueueOfferOutcome = synchronized(registryLock) {
        if (runId in closedTombstones) {
            val records = if (commandId != null) {
                listOf(
                    PersistedInterjectionRecord(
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
                )
            } else {
                emptyList()
            }
            return QueueOfferOutcome(
                result = AgentInterjectionEnqueue.Rejected(AgentInterjectionRejectionReason.RUN_TERMINAL),
                isDuplicateReplay = false,
                records = records
            )
        }
        val queue = queues.getOrPut(runId) { AgentInterjectionQueue(ids, ownerRunId = runId) }
        queue.offerWithMetadataWithRecords(
            commandId = commandId,
            text = text,
            atMillis = atMillis,
            runId = runId,
            chatSessionId = chatSessionId,
            taskId = taskId,
            revision = revision
        )
    }

    fun enqueueEntry(runId: String, text: String, atMillis: Long): AgentInterjectionEnqueue {
        val outcome = enqueueEntryUnpersisted(runId, text, atMillis)
        val persisted = persistInterjectionRecordsChecked(persistence, outcome.records, onPersistenceFailure)
        if (!persisted && !outcome.isDuplicateReplay && outcome.result is AgentInterjectionEnqueue.Accepted) {
            rollbackUnconfirmedOffer(runId, outcome)
            return AgentInterjectionEnqueue.Rejected(AgentInterjectionRejectionReason.PERSISTENCE_FAILED)
        }
        return outcome.result
            ?: AgentInterjectionEnqueue.Rejected(AgentInterjectionRejectionReason.QUEUE_FULL)
    }

    internal fun enqueueEntryUnpersisted(
        runId: String,
        text: String,
        atMillis: Long,
        chatSessionId: String? = null,
        taskId: String? = null,
        revision: Long = 0L
    ): QueueOfferOutcome = synchronized(registryLock) {
        if (runId in closedTombstones) {
            return QueueOfferOutcome(
                result = AgentInterjectionEnqueue.Rejected(AgentInterjectionRejectionReason.RUN_TERMINAL),
                isDuplicateReplay = false,
                records = emptyList()
            )
        }
        val queue = queues.getOrPut(runId) { AgentInterjectionQueue(ids, ownerRunId = runId) }
        queue.enqueueEntryWithRecords(
            text = text,
            atMillis = atMillis,
            runId = runId,
            chatSessionId = chatSessionId,
            taskId = taskId,
            revision = revision
        )
    }

    /** Takes everything pending for [runId]; empty when the run has no queue. */
    fun drain(runId: String): List<String> {
        val outcome = synchronized(registryLock) {
            queues[runId]?.drainAtStepBoundaryWithRecords(runId, wallClockMillis())?.also { res ->
                for (record in res.records) advanceGoalVersionLocked(runId, record.interjectionId)
            }
        } ?: return emptyList()
        persistInterjectionRecordsSafely(persistence, outcome.records, onPersistenceFailure)
        return outcome.texts
    }

    /** Takes everything pending for [runId] as transcript entries stamped with [atMillis]. */
    fun drainAsEntries(runId: String, atMillis: Long): List<AgentTranscriptEntry.UserInterjection> =
        drain(runId).map { text ->
            AgentTranscriptEntry.UserInterjection(text = text, receivedAtMillis = atMillis)
        }

    /** Phase 1 of the S02 barrier: claims queued entries for [requestId]. */
    fun claimAtBarrier(
        runId: String,
        requestId: String,
        atMillis: Long
    ): List<ClaimedInterjection> {
        val outcome = synchronized(registryLock) {
            queues[runId]?.claimAtBarrierWithRecords(runId, requestId, atMillis)?.also { res ->
                for (item in res.claimed) advanceGoalVersionLocked(runId, item.id)
            }
        } ?: return emptyList()
        persistInterjectionRecordsSafely(persistence, outcome.records, onPersistenceFailure)
        return outcome.claimed
    }

    /** Phase 2 (commit): marks matching claimed entries as INCLUDED. */
    fun acknowledgeIncluded(
        runId: String,
        requestId: String,
        ids: Collection<String>
    ): List<ClaimedInterjection> {
        val outcome = synchronized(registryLock) {
            queues[runId]?.acknowledgeIncludedWithRecords(runId, requestId, ids, wallClockMillis())
        } ?: return emptyList()
        persistInterjectionRecordsSafely(persistence, outcome.records, onPersistenceFailure)
        return outcome.claimed
    }

    /** Phase 2 (rollback): returns unapplied claimed entries to the front of the queue. */
    fun releaseUnapplied(runId: String, requestId: String): List<PendingInterjection> {
        val outcome = synchronized(registryLock) {
            queues[runId]?.releaseUnappliedWithRecords(runId, requestId, wallClockMillis())
        } ?: return emptyList()
        persistInterjectionRecordsSafely(persistence, outcome.records, onPersistenceFailure)
        return outcome.released
    }

    /**
     * Idempotently restores recovered `QUEUED`/`CLAIMED` interjections for [runId] back into the
     * live queue and persists transitions strictly outside locks. Never resurrects a tombstoned run.
     */
    fun restoreRecoveredToQueue(
        runId: String,
        records: List<PersistedInterjectionRecord>
    ): Int {
        val restored = restoreRecoveredToQueueUnpersisted(runId, records)
        persistInterjectionRecordsSafely(persistence, restored, onPersistenceFailure)
        return restored.size
    }

    internal fun restoreRecoveredToQueueUnpersisted(
        runId: String,
        records: List<PersistedInterjectionRecord>
    ): List<PersistedInterjectionRecord> = synchronized(registryLock) {
        if (records.isEmpty() || runId in closedTombstones) return emptyList()
        val queue = queues.getOrPut(runId) { AgentInterjectionQueue(ids, ownerRunId = runId) }
        queue.restoreRecoveredEntries(runId, records, wallClockMillis())
    }

    /** Atomically closes [runId] (tombstoned in place) and returns unsettled entries. */
    fun closeForTerminal(runId: String): InterjectionTerminalClosure {
        val outcome = synchronized(registryLock) {
            val wasClosed = runId in closedTombstones
            markClosedLocked(runId)
            queues[runId]?.closeForTerminalWithRecords(runId, wallClockMillis())
                ?: QueueCloseOutcome(
                    InterjectionTerminalClosure(emptyList(), runId = runId, alreadyClosed = wasClosed),
                    emptyList()
                )
        }
        persistInterjectionRecordsSafely(persistence, outcome.records, onPersistenceFailure)
        notifyUnsettledClosure(runId, outcome.closure)
        return outcome.closure
    }

    /** Closes [runId], records its tombstone, removes the queue, and reports unsettled items. */
    fun closeAndClear(runId: String): InterjectionTerminalClosure {
        val outcome = closeAndClearUnpersisted(runId)
        persistInterjectionRecordsSafely(persistence, outcome.records, onPersistenceFailure)
        notifyUnsettledClosure(runId, outcome.closure)
        return outcome.closure
    }

    internal fun closeAndClearUnpersisted(runId: String): QueueCloseOutcome = synchronized(registryLock) {
        val wasClosed = runId in closedTombstones
        markClosedLocked(runId)
        goalVersions.remove(runId)
        countedClaimedIdsByRun.remove(runId)
        val removed = queues.remove(runId)
            ?: return QueueCloseOutcome(
                InterjectionTerminalClosure(emptyList(), runId = runId, alreadyClosed = wasClosed),
                emptyList()
            )
        removed.closeForTerminalWithRecords(runId, wallClockMillis())
    }

    /**
     * Atomically closes and tombstones [runId] only when no QUEUED or CLAIMED entries exist.
     * Used before committing `SUCCEEDED` so a racing interjection defers Final instead of losing it.
     */
    internal fun closeIfEmpty(runId: String): CloseIfEmptyResult = synchronized(registryLock) {
        val queue = queues[runId]
        if (queue == null) {
            markClosedLocked(runId)
            return CloseIfEmptyResult.Closed
        }
        if (queue.hasUnapplied()) {
            return CloseIfEmptyResult.HasUnapplied
        }
        queue.closeForTerminal()
        queues.remove(runId)
        goalVersions.remove(runId)
        countedClaimedIdsByRun.remove(runId)
        markClosedLocked(runId)
        CloseIfEmptyResult.Closed
    }

    /** Read-only snapshot for a "N 条插话待送达" hint. */
    fun pending(runId: String): List<String> = synchronized(registryLock) {
        queues[runId]?.pending().orEmpty()
    }

    /** Read-only snapshot carrying the ids, versions, and statuses needed to retract or edit. */
    fun pendingEntries(runId: String): List<PendingInterjection> = synchronized(registryLock) {
        queues[runId]?.pendingEntries().orEmpty()
    }

    /** Read-only status of [interjectionId] for [runId], or null if unknown/evicted. */
    fun statusOf(runId: String, interjectionId: String): InterjectionStatus? =
        synchronized(registryLock) { queues[runId]?.statusOf(interjectionId) }

    /** Read-only count of queued entries waiting for a barrier claim. */
    fun pendingCount(runId: String): Int = synchronized(registryLock) {
        queues[runId]?.pendingCount() ?: 0
    }

    /** True when [runId] still has queued or claimed-but-unacknowledged entries. */
    fun hasUnapplied(runId: String): Boolean = synchronized(registryLock) {
        queues[runId]?.hasUnapplied() ?: false
    }

    /** True when [runId] has been closed/tombstoned and cannot accept new entries. */
    fun isClosed(runId: String): Boolean = synchronized(registryLock) {
        runId in closedTombstones || queues[runId]?.isClosedForTerminal() == true
    }

    internal fun arrivalGeneration(runId: String): Long = synchronized(registryLock) {
        queues[runId]?.arrivalGeneration() ?: 0L
    }

    /** Authoritative monotonic per-run goal version (starts at 1). */
    fun goalVersion(runId: String): Int = synchronized(registryLock) {
        goalVersions[runId] ?: 1
    }

    internal fun markSteeringInterrupt(runId: String, attemptId: String): Boolean =
        synchronized(registryLock) {
            if (runId in closedTombstones) return false
            val queue = queues.getOrPut(runId) { AgentInterjectionQueue(ids) }
            queue.markSteeringInterrupt(attemptId)
        }

    internal fun unmarkSteeringInterrupt(runId: String, attemptId: String) =
        synchronized(registryLock) { queues[runId]?.unmarkSteeringInterrupt(attemptId) }

    internal fun hasSteeringInterrupt(runId: String, attemptId: String): Boolean =
        synchronized(registryLock) { queues[runId]?.hasSteeringInterrupt(attemptId) ?: false }

    internal fun consumeSteeringInterrupt(runId: String, attemptId: String): Boolean =
        synchronized(registryLock) { queues[runId]?.consumeSteeringInterrupt(attemptId) ?: false }

    /**
     * Withdraws one interjection of [runId] by id (see [AgentInterjectionQueue.withdraw]).
     * Never creates a queue for a run that does not have one.
     */
    fun withdraw(runId: String, interjectionId: String): AgentInterjectionMutation {
        val outcome = synchronized(registryLock) {
            val queue = queues[runId]
                ?: return@synchronized if (runId in closedTombstones) {
                    QueueMutationOutcome(
                        AgentInterjectionMutation.Rejected(AgentInterjectionRejectionReason.RUN_TERMINAL),
                        emptyList()
                    )
                } else {
                    QueueMutationOutcome(
                        AgentInterjectionMutation.Rejected(AgentInterjectionRejectionReason.UNKNOWN),
                        emptyList()
                    )
                }
            queue.withdrawWithRecords(runId, interjectionId, wallClockMillis())
        }
        persistInterjectionRecordsSafely(persistence, outcome.records, onPersistenceFailure)
        return outcome.result
    }

    /** Edits one interjection of [runId] by id (see [AgentInterjectionQueue.edit]). */
    fun edit(runId: String, interjectionId: String, text: String): AgentInterjectionMutation {
        val outcome = synchronized(registryLock) {
            val queue = queues[runId]
                ?: return@synchronized if (runId in closedTombstones) {
                    QueueMutationOutcome(
                        AgentInterjectionMutation.Rejected(AgentInterjectionRejectionReason.RUN_TERMINAL),
                        emptyList()
                    )
                } else {
                    QueueMutationOutcome(
                        AgentInterjectionMutation.Rejected(AgentInterjectionRejectionReason.UNKNOWN),
                        emptyList()
                    )
                }
            queue.editWithRecords(runId, interjectionId, text, wallClockMillis())
        }
        persistInterjectionRecordsSafely(persistence, outcome.records, onPersistenceFailure)
        return outcome.result
    }

    /** Closes, tombstones, and removes the queue of a finished run. */
    fun clear(runId: String) {
        closeAndClear(runId)
    }

    /** Test/diagnostic view of the live open queue count. */
    fun trackedRunCount(): Int = synchronized(registryLock) { queues.size }

    /** Test/diagnostic view of retained closed tombstones. */
    fun closedTombstoneCount(): Int = synchronized(registryLock) { closedTombstones.size }

    /** Clears live queues and tombstones for test isolation only. */
    fun resetForTest() = synchronized(registryLock) {
        queues.values.forEach { it.closeForTerminal() }
        queues.clear()
        closedTombstones.clear()
        goalVersions.clear()
        countedClaimedIdsByRun.clear()
    }

    internal fun notifyUnsettledClosure(runId: String, closure: InterjectionTerminalClosure) {
        val callback = onUnsettledClosure ?: return
        if (closure.rejectedEntries.isEmpty()) return
        try {
            callback(runId, closure)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            // Listener failures must never abort terminal release.
        }
    }

    internal fun rollbackUnconfirmedOffer(runId: String, outcome: QueueOfferOutcome) {
        if (outcome.isDuplicateReplay) return
        val accepted = outcome.result as? AgentInterjectionEnqueue.Accepted ?: return
        synchronized(registryLock) {
            queues[runId]?.rollbackUnconfirmedOffer(accepted.id, accepted.commandId)
        }
    }

    internal fun persistExternalRecords(records: List<PersistedInterjectionRecord>) {
        persistInterjectionRecordsSafely(persistence, records, onPersistenceFailure)
    }

    internal fun persistExternalRecordsChecked(records: List<PersistedInterjectionRecord>): Boolean =
        persistInterjectionRecordsChecked(persistence, records, onPersistenceFailure)

    private fun advanceGoalVersionLocked(runId: String, interjectionId: String) {
        val counted = countedClaimedIdsByRun.getOrPut(runId) { LinkedHashSet() }
        if (!counted.add(interjectionId)) return
        goalVersions[runId] = (goalVersions[runId] ?: 1) + 1
        val iterator = counted.iterator()
        while (counted.size > AgentInterjectionQueue.MAX_TRACKED_IDS && iterator.hasNext()) {
            iterator.next()
            iterator.remove()
        }
    }

    private fun markClosedLocked(runId: String) {
        if (runId in closedTombstones) return
        closedTombstones[runId] = wallClockMillis()
        while (closedTombstones.size > MAX_TOMBSTONES) {
            val oldest = closedTombstones.entries.iterator()
            if (oldest.hasNext()) {
                oldest.next()
                oldest.remove()
            }
        }
    }

    internal sealed interface CloseIfEmptyResult {
        data object Closed : CloseIfEmptyResult
        data object HasUnapplied : CloseIfEmptyResult
    }

    companion object {
        /** Bounded FIFO cap for tombstoned closed runIds so memory cannot grow unboundedly. */
        const val MAX_TOMBSTONES: Int = 2_048

        /** Production instance: one per process, shared by the owner and the loop. */
        val global: AgentInterjectionQueues = AgentInterjectionQueues()
    }
}
