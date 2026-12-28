package com.muyuchat.core.agent.runtime.run

/**
 * Bounded, thread-safe queue of user interjections for a running agent loop.
 *
 * Supports both the legacy step-boundary [drainAtStepBoundary] and the S02 two-phase barrier
 * protocol ([claimAtBarrier] -> [acknowledgeIncluded] / [releaseUnapplied]) so an interjection
 * claimed for a request that fails, times out, cancels, or overflows context returns to `QUEUED`
 * instead of being silently dropped.
 *
 * Threading: every mutation and read shares a single monitor ([lock]). An offer racing a barrier
 * claim or [closeForTerminal] is serialized cleanly: either it is accepted and claimed, or rejected
 * explicitly with [AgentInterjectionRejectionReason.RUN_TERMINAL].
 *
 * Ordering: FIFO by arrival. When [releaseUnapplied] rolls back a failed attempt, released items
 * return to the front of the queue in their original arrival order ahead of newer arrivals.
 */
class AgentInterjectionQueue(
    private val ids: AgentIdGenerator = UuidAgentIdGenerator(),
    private val ownerRunId: String? = null
) {

    private val lock = Any()

    /** FIFO buffer of entries currently in [InterjectionStatus.QUEUED]. */
    private val entries = ArrayDeque<BufferedInterjection>()

    /** Entries currently in [InterjectionStatus.CLAIMED], keyed by owning barrier requestId. */
    private val claimedByRequest = LinkedHashMap<String, MutableList<BufferedInterjection>>()

    /** Command-id dedup ring (insertion order) so retried offers never create duplicates. */
    private val commandRecords = LinkedHashMap<String, CommandOfferRecord>()

    /** Ids already removed by an accepted retraction, newest last (bounded). */
    private val withdrawnIds = ArrayDeque<String>()

    /** Ids already delivered/included in the transcript, newest last (bounded). */
    private val deliveredIds = ArrayDeque<String>()

    /** Ids rejected when [closeForTerminal] ran while they were still unapplied (bounded). */
    private val rejectedTerminalIds = ArrayDeque<String>()

    /** Tracked status snapshots keyed by interjection id; terminal entries evict oldest-first. */
    private val entryStates = LinkedHashMap<String, InterjectionEntryState>()

    /** Attempt ids already marked for steering preemption (bounded; prevents repeated preempts). */
    private val steeringInterruptedAttempts = ArrayDeque<String>()

    /** Monotonic counter incremented on every newly accepted entry (never on duplicate replay). */
    private var arrivalGeneration: Long = 0L

    /** Once true, new offers are rejected and no queued/claimed entries remain active. */
    private var terminalClosed = false

    /**
     * Appends [text] as an interjection observed at [atMillis].
     *
     * @return true when accepted without evicting anything; false when rejected (blank, longer than
     *   [MAX_CHARS], closed for terminal, or full of claimed items) **or** accepted only by dropping
     *   the oldest queued entry.
     */
    fun enqueue(text: String, atMillis: Long): Boolean =
        when (val result = enqueueEntry(text, atMillis)) {
            is AgentInterjectionEnqueue.Accepted -> !result.evictedOldest
            is AgentInterjectionEnqueue.Rejected -> false
        }

    /** Null means full (queued + claimed >= [MAX_ENTRIES]). Earlier entries are preserved. */
    fun offerEntry(text: String, atMillis: Long): AgentInterjectionEnqueue? =
        offerWithMetadataWithRecords(commandId = null, text = text, atMillis = atMillis).result

    /**
     * Command-id deduplicated offer (S02). Null means full (queued + claimed >= [MAX_ENTRIES]).
     *
     * Retrying the same [commandId] with the same trimmed text returns the original
     * [AgentInterjectionEnqueue.Accepted] without adding a duplicate entry. Reusing a [commandId]
     * with different text returns [AgentInterjectionRejectionReason.COMMAND_ID_CONFLICT].
     */
    fun offerEntryWithId(
        commandId: String,
        text: String,
        atMillis: Long
    ): AgentInterjectionEnqueue? =
        offerWithMetadataWithRecords(commandId = commandId, text = text, atMillis = atMillis).result

    internal fun offerWithMetadataWithRecords(
        commandId: String?,
        text: String,
        atMillis: Long,
        runId: String? = ownerRunId,
        chatSessionId: String? = null,
        taskId: String? = null,
        revision: Long = 0L
    ): QueueOfferOutcome = synchronized(lock) {
        if (terminalClosed) {
            val rejectionRecords = if (commandId != null && runId != null) {
                listOf(
                    buildRejectedOfferRecord(
                        runId = runId,
                        commandId = commandId,
                        text = text,
                        atMillis = atMillis,
                        chatSessionId = chatSessionId,
                        taskId = taskId,
                        revision = revision,
                        reason = AgentInterjectionRejectionReason.RUN_TERMINAL
                    )
                )
            } else {
                emptyList()
            }
            return QueueOfferOutcome(
                result = AgentInterjectionEnqueue.Rejected(AgentInterjectionRejectionReason.RUN_TERMINAL),
                isDuplicateReplay = false,
                records = rejectionRecords
            )
        }
        val validation = validateText(text)
        if (validation is TextValidation.Invalid) {
            return QueueOfferOutcome(
                result = AgentInterjectionEnqueue.Rejected(validation.reason),
                isDuplicateReplay = false,
                records = emptyList()
            )
        }
        val trimmed = (validation as TextValidation.Valid).trimmed
        if (commandId != null) {
            val prior = commandRecords[commandId]
            if (prior != null) {
                return if (prior.trimmedText == trimmed) {
                    QueueOfferOutcome(
                        result = prior.result,
                        isDuplicateReplay = true,
                        records = emptyList()
                    )
                } else {
                    QueueOfferOutcome(
                        result = AgentInterjectionEnqueue.Rejected(
                            AgentInterjectionRejectionReason.COMMAND_ID_CONFLICT
                        ),
                        isDuplicateReplay = false,
                        records = emptyList()
                    )
                }
            }
        }
        if (activeCountLocked() >= MAX_ENTRIES) {
            return QueueOfferOutcome(result = null, isDuplicateReplay = false, records = emptyList())
        }
        val (accepted, entry) = appendQueuedLocked(
            trimmed = trimmed,
            atMillis = atMillis,
            commandId = commandId,
            chatSessionId = chatSessionId,
            taskId = taskId,
            revision = revision,
            runId = runId
        )
        if (commandId != null) {
            rememberCommandLocked(commandId, trimmed, accepted)
        }
        val records = runId?.let { listOf(entry.toPersisted(it, atMillis)) }.orEmpty()
        QueueOfferOutcome(result = accepted, isDuplicateReplay = false, records = records)
    }

    /** Returns a stable id on acceptance. Evicts the oldest QUEUED entry (never a CLAIMED one). */
    fun enqueueEntry(text: String, atMillis: Long): AgentInterjectionEnqueue =
        enqueueEntryWithRecords(text, atMillis, ownerRunId).result ?: AgentInterjectionEnqueue.Rejected(
            AgentInterjectionRejectionReason.QUEUE_FULL
        )

    internal fun enqueueEntryWithRecords(
        text: String,
        atMillis: Long,
        runId: String? = ownerRunId,
        chatSessionId: String? = null,
        taskId: String? = null,
        revision: Long = 0L
    ): QueueOfferOutcome {
        val validation = validateText(text)
        if (validation is TextValidation.Invalid) {
            return QueueOfferOutcome(
                result = AgentInterjectionEnqueue.Rejected(validation.reason),
                isDuplicateReplay = false,
                records = emptyList()
            )
        }
        val trimmed = (validation as TextValidation.Valid).trimmed
        synchronized(lock) {
            if (terminalClosed) {
                return QueueOfferOutcome(
                    result = AgentInterjectionEnqueue.Rejected(
                        AgentInterjectionRejectionReason.RUN_TERMINAL
                    ),
                    isDuplicateReplay = false,
                    records = emptyList()
                )
            }
            val records = ArrayList<PersistedInterjectionRecord>(2)
            var evicted = false
            while (activeCountLocked() >= MAX_ENTRIES) {
                val dropped = entries.removeFirstOrNull()
                    ?: return QueueOfferOutcome(
                        result = AgentInterjectionEnqueue.Rejected(
                            AgentInterjectionRejectionReason.QUEUE_FULL
                        ),
                        isDuplicateReplay = false,
                        records = records
                    )
                entryStates.remove(dropped.id)
                if (runId != null) {
                    records.add(
                        dropped.copy(status = InterjectionStatus.REJECTED).toPersisted(
                            runId = runId,
                            updatedAtMillis = atMillis,
                            rejectionReason = AgentInterjectionRejectionReason.QUEUE_FULL
                        )
                    )
                }
                evicted = true
            }
            val id = ids.nextId(ID_PREFIX)
            val entry = BufferedInterjection(
                id = id,
                text = trimmed,
                atMillis = atMillis,
                chatSessionId = chatSessionId,
                taskId = taskId,
                revision = revision
            )
            entries.addLast(entry)
            arrivalGeneration += 1L
            recordStateLocked(entry, InterjectionStatus.QUEUED, requestId = null)
            if (runId != null) records.add(entry.toPersisted(runId, atMillis))
            return QueueOfferOutcome(
                result = AgentInterjectionEnqueue.Accepted(
                    id = id,
                    evictedOldest = evicted,
                    version = entry.version,
                    chatSessionId = chatSessionId,
                    taskId = taskId,
                    runId = runId,
                    revision = revision,
                    status = InterjectionStatus.QUEUED
                ),
                isDuplicateReplay = false,
                records = records
            )
        }
    }

    /**
     * Takes every QUEUED interjection in arrival order, marks them included, and clears `entries`.
     *
     * Preserved for legacy callers and unit tests. New loop barrier sites use [claimAtBarrier] ->
     * [acknowledgeIncluded] / [releaseUnapplied].
     */
    fun drainAtStepBoundary(): List<String> = drainAtStepBoundaryWithRecords(ownerRunId, 0L).texts

    internal fun drainAtStepBoundaryWithRecords(
        runId: String?,
        atMillis: Long
    ): QueueDrainOutcome = synchronized(lock) {
        if (entries.isEmpty()) return QueueDrainOutcome(emptyList(), emptyList())
        val drained = ArrayList<String>(entries.size)
        val records = if (runId != null) ArrayList<PersistedInterjectionRecord>(entries.size) else null
        for (entry in entries) {
            remember(deliveredIds, entry.id)
            val included = entry.copy(status = InterjectionStatus.INCLUDED)
            recordStateLocked(included, InterjectionStatus.INCLUDED, requestId = null)
            drained.add(entry.text)
            if (runId != null) records?.add(included.toPersisted(runId, atMillis))
        }
        entries.clear()
        QueueDrainOutcome(drained, records.orEmpty())
    }

    /**
     * Phase 1 of the S02 barrier: atomically claims all currently QUEUED entries for [requestId].
     *
     * Calling again with the same [requestId] while its claim is still open returns the same
     * snapshot instead of double-claiming. Claimed entries stay recoverable via [releaseUnapplied]
     * until [acknowledgeIncluded] confirms they entered a completed model attempt.
     */
    fun claimAtBarrier(requestId: String, atMillis: Long): List<ClaimedInterjection> =
        claimAtBarrierWithRecords(ownerRunId, requestId, atMillis).claimed

    internal fun claimAtBarrierWithRecords(
        runId: String?,
        requestId: String,
        atMillis: Long
    ): QueueClaimOutcome = synchronized(lock) {
        if (terminalClosed) return QueueClaimOutcome(emptyList(), emptyList())
        val existing = claimedByRequest[requestId]
        if (existing != null) {
            return QueueClaimOutcome(existing.map { it.toClaimed(requestId) }, emptyList())
        }
        if (entries.isEmpty()) return QueueClaimOutcome(emptyList(), emptyList())
        val batch = ArrayList<BufferedInterjection>(entries.size)
        val records = if (runId != null) ArrayList<PersistedInterjectionRecord>(entries.size) else null
        while (entries.isNotEmpty()) {
            val entry = entries.removeFirst()
            val claimed = entry.copy(
                status = InterjectionStatus.CLAIMED,
                claimedByRequestId = requestId
            )
            batch.add(claimed)
            recordStateLocked(claimed, InterjectionStatus.CLAIMED, requestId)
            if (runId != null) records?.add(claimed.toPersisted(runId, atMillis))
        }
        claimedByRequest[requestId] = batch
        QueueClaimOutcome(batch.map { it.toClaimed(requestId) }, records.orEmpty())
    }

    /**
     * Phase 2 (commit): marks matching claimed entries under [requestId] as
     * [InterjectionStatus.INCLUDED]. Idempotent when repeated.
     */
    fun acknowledgeIncluded(
        requestId: String,
        ids: Collection<String>
    ): List<ClaimedInterjection> =
        acknowledgeIncludedWithRecords(ownerRunId, requestId, ids, 0L).claimed

    internal fun acknowledgeIncludedWithRecords(
        runId: String?,
        requestId: String,
        ids: Collection<String>,
        atMillis: Long
    ): QueueClaimOutcome = synchronized(lock) {
        val claimed = claimedByRequest[requestId] ?: return QueueClaimOutcome(emptyList(), emptyList())
        if (ids.isEmpty()) return QueueClaimOutcome(emptyList(), emptyList())
        val idSet = ids.toHashSet()
        val acked = ArrayList<ClaimedInterjection>()
        val records = if (runId != null) ArrayList<PersistedInterjectionRecord>() else null
        val iterator = claimed.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.id in idSet) {
                iterator.remove()
                remember(deliveredIds, entry.id)
                val included = entry.copy(status = InterjectionStatus.INCLUDED, claimedByRequestId = null)
                recordStateLocked(included, InterjectionStatus.INCLUDED, requestId)
                acked.add(entry.toClaimed(requestId))
                if (runId != null) records?.add(included.toPersisted(runId, atMillis))
            }
        }
        if (claimed.isEmpty()) {
            claimedByRequest.remove(requestId)
        }
        QueueClaimOutcome(acked, records.orEmpty())
    }

    /**
     * Phase 2 (rollback): releases every unacknowledged entry claimed by [requestId] back to the
     * front of the QUEUED buffer in original arrival order so nothing is lost on failure/timeout.
     */
    fun releaseUnapplied(requestId: String): List<PendingInterjection> =
        releaseUnappliedWithRecords(ownerRunId, requestId, 0L).released

    internal fun releaseUnappliedWithRecords(
        runId: String?,
        requestId: String,
        atMillis: Long
    ): QueueReleaseOutcome = synchronized(lock) {
        val claimed = claimedByRequest.remove(requestId) ?: return QueueReleaseOutcome(emptyList(), emptyList())
        if (terminalClosed) return QueueReleaseOutcome(emptyList(), emptyList())
        val released = ArrayList<PendingInterjection>(claimed.size)
        val records = if (runId != null) ArrayList<PersistedInterjectionRecord>(claimed.size) else null
        for (i in claimed.size - 1 downTo 0) {
            val restored = claimed[i].copy(
                status = InterjectionStatus.QUEUED,
                claimedByRequestId = null
            )
            entries.addFirst(restored)
            recordStateLocked(restored, InterjectionStatus.QUEUED, requestId = null)
        }
        for (entry in claimed) {
            val restored = entry.copy(status = InterjectionStatus.QUEUED, claimedByRequestId = null)
            released.add(restored.toPending())
            if (runId != null) records?.add(restored.toPersisted(runId, atMillis))
        }
        QueueReleaseOutcome(released, records.orEmpty())
    }

    /** Idempotently restores recovered `QUEUED`/`CLAIMED` records back into `QUEUED` (persisted outside locks). */
    internal fun restoreRecoveredEntries(
        runId: String,
        records: List<PersistedInterjectionRecord>,
        atMillis: Long
    ): List<PersistedInterjectionRecord> = synchronized(lock) {
        if (terminalClosed || records.isEmpty()) return emptyList()
        val restored = ArrayList<PersistedInterjectionRecord>(records.size)
        for (record in orderedRecoverableRecords(runId, records)) {
            if (activeCountLocked() >= MAX_ENTRIES) break
            val id = record.interjectionId
            val existing = entryStates[id]?.status
            if (existing != null && existing != InterjectionStatus.QUEUED && existing != InterjectionStatus.CLAIMED) continue
            if (id in withdrawnIds || id in deliveredIds || id in rejectedTerminalIds) continue
            if (entries.any { it.id == id } || isClaimedLocked(id)) continue
            val cmdId = record.commandId.trim().takeIf { it.isNotEmpty() }
            if (cmdId != null && (cmdId in commandRecords || entries.any { it.commandId == cmdId } ||
                    claimedByRequest.values.any { list -> list.any { it.commandId == cmdId } })
            ) continue
            val validation = validateText(record.text) as? TextValidation.Valid ?: continue
            val entry = BufferedInterjection(
                id = id, text = validation.trimmed, atMillis = record.createdAtMillis,
                version = maxOf(1L, record.version), status = InterjectionStatus.QUEUED,
                commandId = cmdId, claimedByRequestId = null,
                chatSessionId = record.chatSessionId, taskId = record.taskId, revision = record.revision
            )
            entries.addLast(entry)
            arrivalGeneration += 1L
            recordStateLocked(entry, InterjectionStatus.QUEUED, requestId = null)
            if (cmdId != null) {
                rememberCommandLocked(cmdId, validation.trimmed, AgentInterjectionEnqueue.Accepted(
                    id = id, evictedOldest = false, commandId = cmdId, version = entry.version,
                    chatSessionId = entry.chatSessionId, taskId = entry.taskId, runId = runId,
                    revision = entry.revision, status = InterjectionStatus.QUEUED
                ))
            }
            restored.add(entry.toPersisted(runId = runId, updatedAtMillis = maxOf(record.updatedAtMillis, atMillis)))
        }
        restored
    }

    /**
     * Atomically closes this queue for a terminal run, rejecting further offers and returning all
     * unsettled entries (CLAIMED first, then QUEUED) so the caller can surface them explicitly.
     */
    fun closeForTerminal(): InterjectionTerminalClosure =
        closeForTerminalWithRecords(ownerRunId, 0L).closure

    internal fun closeForTerminalWithRecords(
        runId: String?,
        atMillis: Long
    ): QueueCloseOutcome = synchronized(lock) {
        if (terminalClosed) {
            return QueueCloseOutcome(
                closure = InterjectionTerminalClosure(emptyList(), runId = runId, alreadyClosed = true),
                records = emptyList()
            )
        }
        terminalClosed = true
        val unsettled = ArrayList<UnsettledInterjectionSnapshot>()
        val records = if (runId != null) ArrayList<PersistedInterjectionRecord>() else null
        for (claimedList in claimedByRequest.values) {
            for (entry in claimedList) {
                remember(rejectedTerminalIds, entry.id)
                val rejected = entry.copy(status = InterjectionStatus.REJECTED, claimedByRequestId = null)
                recordStateLocked(rejected, InterjectionStatus.REJECTED, requestId = null)
                unsettled.add(rejected.toUnsettledSnapshot())
                if (runId != null) {
                    records?.add(
                        rejected.toPersisted(
                            runId = runId,
                            updatedAtMillis = atMillis,
                            rejectionReason = AgentInterjectionRejectionReason.RUN_TERMINAL
                        )
                    )
                }
            }
        }
        claimedByRequest.clear()
        for (entry in entries) {
            remember(rejectedTerminalIds, entry.id)
            val rejected = entry.copy(status = InterjectionStatus.REJECTED, claimedByRequestId = null)
            recordStateLocked(rejected, InterjectionStatus.REJECTED, requestId = null)
            unsettled.add(rejected.toUnsettledSnapshot())
            if (runId != null) {
                records?.add(
                    rejected.toPersisted(
                        runId = runId,
                        updatedAtMillis = atMillis,
                        rejectionReason = AgentInterjectionRejectionReason.RUN_TERMINAL
                    )
                )
            }
        }
        entries.clear()
        steeringInterruptedAttempts.clear()
        QueueCloseOutcome(
            closure = InterjectionTerminalClosure(unsettled, runId = runId, alreadyClosed = false),
            records = records.orEmpty()
        )
    }

    /** Read-only snapshot for the UI ("N 条插话待送达"); does not consume anything. */
    fun pending(): List<String> = synchronized(lock) { entries.map { it.text } }

    /** Read-only snapshot with stable ids, versions, and status. */
    fun pendingEntries(): List<PendingInterjection> = synchronized(lock) {
        entries.map { it.toPending() }
    }

    /** Read-only status of [interjectionId], or null when unknown/evicted from the bounded ring. */
    fun statusOf(interjectionId: String): InterjectionStatus? = synchronized(lock) {
        entryStates[interjectionId]?.status
    }

    /** Read-only full state snapshot of [interjectionId], or null when unknown/evicted. */
    fun entryStateOf(interjectionId: String): InterjectionEntryState? = synchronized(lock) {
        entryStates[interjectionId]
    }

    /** Number of entries currently waiting in [InterjectionStatus.QUEUED]. */
    fun pendingCount(): Int = synchronized(lock) { entries.size }

    /** Number of entries currently in-flight in [InterjectionStatus.CLAIMED]. */
    fun claimedCount(): Int = synchronized(lock) { totalClaimedCountLocked() }

    /** True when either QUEUED or CLAIMED entries remain unsettled. */
    fun hasUnapplied(): Boolean = synchronized(lock) {
        entries.isNotEmpty() || claimedByRequest.isNotEmpty()
    }

    /** True once [closeForTerminal] has closed this queue. */
    fun isClosedForTerminal(): Boolean = synchronized(lock) { terminalClosed }

    internal fun arrivalGeneration(): Long = synchronized(lock) { arrivalGeneration }

    internal fun markSteeringInterrupt(attemptId: String): Boolean = synchronized(lock) {
        if (terminalClosed) return false
        if (attemptId in steeringInterruptedAttempts) return false
        remember(steeringInterruptedAttempts, attemptId)
        true
    }

    internal fun unmarkSteeringInterrupt(attemptId: String) = synchronized(lock) {
        steeringInterruptedAttempts.remove(attemptId)
    }

    internal fun hasSteeringInterrupt(attemptId: String): Boolean = synchronized(lock) {
        attemptId in steeringInterruptedAttempts
    }

    internal fun consumeSteeringInterrupt(attemptId: String): Boolean = synchronized(lock) {
        steeringInterruptedAttempts.remove(attemptId)
    }

    /** Rolls back an unconfirmed offer from QUEUED or a racing CLAIMED batch; keeps confirmed items intact. */
    internal fun rollbackUnconfirmedOffer(interjectionId: String, commandId: String?): Boolean =
        synchronized(lock) {
            var removed = entries.removeAll { it.id == interjectionId }
            val claimIterator = claimedByRequest.values.iterator()
            while (claimIterator.hasNext()) {
                val list = claimIterator.next()
                if (list.removeAll { it.id == interjectionId }) removed = true
                if (list.isEmpty()) claimIterator.remove()
            }
            val status = entryStates[interjectionId]?.status
            if (status == InterjectionStatus.QUEUED || status == InterjectionStatus.CLAIMED) {
                entryStates.remove(interjectionId)
            }
            if (commandId != null && status != InterjectionStatus.INCLUDED &&
                (commandRecords[commandId]?.result as? AgentInterjectionEnqueue.Accepted)?.id == interjectionId
            ) {
                commandRecords.remove(commandId)
            }
            removed
        }

    /**
     * Removes the not-yet-claimed interjection [id], or explains why it cannot be removed.
     * Idempotent for already-withdrawn ids.
     */
    fun withdraw(id: String): AgentInterjectionMutation =
        withdrawWithRecords(ownerRunId, id, 0L).result

    internal fun withdrawWithRecords(
        runId: String?,
        id: String,
        atMillis: Long
    ): QueueMutationOutcome = synchronized(lock) {
        val index = entries.indexOfFirst { it.id == id }
        if (index >= 0) {
            val removed = entries.removeAt(index).copy(status = InterjectionStatus.WITHDRAWN)
            remember(withdrawnIds, id)
            recordStateLocked(removed, InterjectionStatus.WITHDRAWN, requestId = null)
            val records = runId?.let { listOf(removed.toPersisted(it, atMillis)) }.orEmpty()
            return QueueMutationOutcome(AgentInterjectionMutation.Withdrawn(id), records)
        }
        val outcome = when {
            id in withdrawnIds -> AgentInterjectionMutation.Withdrawn(id)
            isClaimedLocked(id) ->
                AgentInterjectionMutation.Rejected(AgentInterjectionRejectionReason.ALREADY_CLAIMED)
            id in deliveredIds ->
                AgentInterjectionMutation.Rejected(AgentInterjectionRejectionReason.ALREADY_DELIVERED)
            id in rejectedTerminalIds || terminalClosed ->
                AgentInterjectionMutation.Rejected(AgentInterjectionRejectionReason.RUN_TERMINAL)
            else -> AgentInterjectionMutation.Rejected(AgentInterjectionRejectionReason.UNKNOWN)
        }
        QueueMutationOutcome(outcome, emptyList())
    }

    /**
     * Replaces the text of the not-yet-claimed interjection [id], keeping its id and queue place.
     * Bumps [Interjection.version] when the trimmed text actually changes.
     */
    fun edit(id: String, text: String): AgentInterjectionMutation =
        editWithRecords(ownerRunId, id, text, 0L).result

    internal fun editWithRecords(
        runId: String?,
        id: String,
        text: String,
        atMillis: Long
    ): QueueMutationOutcome {
        val validation = validateText(text)
        if (validation is TextValidation.Invalid) {
            return QueueMutationOutcome(AgentInterjectionMutation.Rejected(validation.reason), emptyList())
        }
        val trimmed = (validation as TextValidation.Valid).trimmed
        synchronized(lock) {
            val index = entries.indexOfFirst { it.id == id }
            if (index >= 0) {
                val existing = entries[index]
                val changed = trimmed != existing.text
                val nextVersion = if (changed) existing.version + 1L else existing.version
                val updated = existing.copy(text = trimmed, version = nextVersion)
                entries[index] = updated
                recordStateLocked(updated, InterjectionStatus.QUEUED, requestId = null)
                val records = if (changed && runId != null) {
                    listOf(updated.toPersisted(runId, atMillis))
                } else {
                    emptyList()
                }
                return QueueMutationOutcome(AgentInterjectionMutation.Edited(id, trimmed), records)
            }
            val rejection = when {
                id in withdrawnIds ->
                    AgentInterjectionMutation.Rejected(AgentInterjectionRejectionReason.ALREADY_WITHDRAWN)
                isClaimedLocked(id) ->
                    AgentInterjectionMutation.Rejected(AgentInterjectionRejectionReason.ALREADY_CLAIMED)
                id in deliveredIds ->
                    AgentInterjectionMutation.Rejected(AgentInterjectionRejectionReason.ALREADY_DELIVERED)
                id in rejectedTerminalIds || terminalClosed ->
                    AgentInterjectionMutation.Rejected(AgentInterjectionRejectionReason.RUN_TERMINAL)
                else -> AgentInterjectionMutation.Rejected(AgentInterjectionRejectionReason.UNKNOWN)
            }
            return QueueMutationOutcome(rejection, emptyList())
        }
    }

    /** True when no QUEUED entries are waiting (see [hasUnapplied] to include CLAIMED). */
    fun isEmpty(): Boolean = synchronized(lock) { entries.isEmpty() }

    private fun appendQueuedLocked(
        trimmed: String,
        atMillis: Long,
        commandId: String?,
        chatSessionId: String?,
        taskId: String?,
        revision: Long,
        runId: String?
    ): Pair<AgentInterjectionEnqueue.Accepted, BufferedInterjection> {
        val id = ids.nextId(ID_PREFIX)
        val entry = BufferedInterjection(
            id = id,
            text = trimmed,
            atMillis = atMillis,
            version = 1L,
            status = InterjectionStatus.QUEUED,
            commandId = commandId,
            chatSessionId = chatSessionId,
            taskId = taskId,
            revision = revision
        )
        entries.addLast(entry)
        arrivalGeneration += 1L
        recordStateLocked(entry, InterjectionStatus.QUEUED, requestId = null)
        return AgentInterjectionEnqueue.Accepted(
            id = id,
            evictedOldest = false,
            commandId = commandId,
            version = entry.version,
            chatSessionId = chatSessionId,
            taskId = taskId,
            runId = runId,
            revision = revision,
            status = InterjectionStatus.QUEUED
        ) to entry
    }

    private fun activeCountLocked(): Int = entries.size + totalClaimedCountLocked()

    private fun totalClaimedCountLocked(): Int {
        var total = 0
        for (list in claimedByRequest.values) total += list.size
        return total
    }

    private fun isClaimedLocked(id: String): Boolean {
        for (list in claimedByRequest.values) {
            if (list.any { it.id == id }) return true
        }
        return false
    }

    private fun recordStateLocked(
        entry: BufferedInterjection,
        status: InterjectionStatus,
        requestId: String?
    ) {
        val existing = entryStates[entry.id]
        if (existing != null && !canAdvanceStatus(existing.status, status)) return
        entryStates.remove(entry.id)
        entryStates[entry.id] = InterjectionEntryState(
            id = entry.id,
            status = status,
            version = entry.version,
            requestId = requestId,
            commandId = entry.commandId,
            chatSessionId = entry.chatSessionId,
            taskId = entry.taskId,
            revision = entry.revision
        )
        if (entryStates.size > MAX_TRACKED_IDS) {
            val iterator = entryStates.entries.iterator()
            while (entryStates.size > MAX_TRACKED_IDS && iterator.hasNext()) {
                val st = iterator.next().value.status
                if (st != InterjectionStatus.QUEUED && st != InterjectionStatus.CLAIMED) {
                    iterator.remove()
                }
            }
        }
    }

    private fun rememberCommandLocked(
        commandId: String,
        trimmedText: String,
        result: AgentInterjectionEnqueue
    ) {
        commandRecords.remove(commandId)
        commandRecords[commandId] = CommandOfferRecord(trimmedText, result)
        while (commandRecords.size > MAX_TRACKED_COMMAND_IDS) {
            val first = commandRecords.entries.iterator()
            if (first.hasNext()) {
                first.next()
                first.remove()
            }
        }
    }

    private fun validateText(text: String): TextValidation {
        val trimmed = text.trim()
        return when {
            trimmed.isEmpty() -> TextValidation.Invalid(AgentInterjectionRejectionReason.BLANK_TEXT)
            trimmed.length > MAX_CHARS ->
                TextValidation.Invalid(AgentInterjectionRejectionReason.TEXT_TOO_LONG)
            else -> TextValidation.Valid(trimmed)
        }
    }

    private sealed interface TextValidation {
        data class Valid(val trimmed: String) : TextValidation
        data class Invalid(val reason: AgentInterjectionRejectionReason) : TextValidation
    }

    private data class CommandOfferRecord(
        val trimmedText: String,
        val result: AgentInterjectionEnqueue
    )

    private fun remember(ring: ArrayDeque<String>, id: String) {
        if (id in ring) return
        ring.addLast(id)
        while (ring.size > MAX_TRACKED_IDS) ring.removeFirst()
    }

    companion object {
        /** Bounded like the rest of the loop's user-supplied inputs. */
        const val MAX_ENTRIES: Int = 5

        /** Longer text is rejected rather than truncated, so the model never sees a half sentence. */
        const val MAX_CHARS: Int = 2_000

        /** How many retracted/delivered/rejected ids stay distinguishable. */
        const val MAX_TRACKED_IDS: Int = 64

        /** How many command ids remain deduplicated per run queue. */
        const val MAX_TRACKED_COMMAND_IDS: Int = 128

        /** Id prefix; keeps retraction ids in the runtime's `prefix-uuid` id family. */
        const val ID_PREFIX: String = "ij"
    }
}
