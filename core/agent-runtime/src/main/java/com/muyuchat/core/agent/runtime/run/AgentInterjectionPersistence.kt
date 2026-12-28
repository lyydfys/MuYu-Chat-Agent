package com.muyuchat.core.agent.runtime.run

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException

/**
 * Durable record snapshot for one user interjection across its lifecycle.
 *
 * Pure JVM DTO (no Android/Room types). Persistence adapters store rows keyed by
 * [interjectionId] and deduplicated by [commandId] within a run.
 */
data class PersistedInterjectionRecord(
    val commandId: String,
    val interjectionId: String,
    val version: Long,
    val chatSessionId: String? = null,
    val taskId: String? = null,
    val runId: String,
    val revision: Long = 0L,
    val text: String,
    val status: InterjectionStatus,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
    val rejectionReason: AgentInterjectionRejectionReason? = null
)

/**
 * Non-suspending durable boundary for interjection lifecycle records.
 *
 * Callers invoke this strictly outside queue/registry locks so slow storage never blocks barrier
 * claims or arbitration. Implementations must never swallow [CancellationException].
 */
interface AgentInterjectionPersistence {
    /** Inserts or updates [record], keyed by [PersistedInterjectionRecord.interjectionId]. */
    fun save(record: PersistedInterjectionRecord)

    /**
     * Inserts or updates [record] and returns true only when durably confirmed.
     * Default delegates to [save] and returns true for backwards compatibility.
     */
    fun saveChecked(record: PersistedInterjectionRecord): Boolean {
        save(record)
        return true
    }

    /** Reads the latest record for [interjectionId], or null when absent. */
    fun findById(interjectionId: String): PersistedInterjectionRecord?

    /** Lists unapplied (`QUEUED` or `CLAIMED`) records for [runId] in arrival order. */
    fun listUnappliedForRun(runId: String): List<PersistedInterjectionRecord>

    /** Lists unapplied (`QUEUED` or `CLAIMED`) records for [taskId] in arrival order. */
    fun listUnappliedForTask(taskId: String): List<PersistedInterjectionRecord>

    /** Lists all records for [runId] in arrival order (audit/recovery/diagnostics). */
    fun listForRun(runId: String): List<PersistedInterjectionRecord> =
        listUnappliedForRun(runId)

    /**
     * Marks unapplied records from [runId] as surfaced once so subsequent startup recoveries do
     * not surface or double-execute them. Returns the count of records durably transitioned.
     */
    fun markRecoveredSurfaced(
        runId: String,
        interjectionIds: Collection<String>,
        atMillis: Long = System.currentTimeMillis()
    ): Int {
        var marked = 0
        for (id in interjectionIds.distinct()) {
            val existing = findById(id) ?: continue
            if (existing.runId != runId) continue
            if (existing.status != InterjectionStatus.QUEUED &&
                existing.status != InterjectionStatus.CLAIMED
            ) {
                continue
            }
            if (!canAdvanceStatus(existing.status, InterjectionStatus.REJECTED)) continue
            val next = existing.copy(
                status = InterjectionStatus.REJECTED,
                updatedAtMillis = maxOf(existing.updatedAtMillis, atMillis),
                rejectionReason = AgentInterjectionRejectionReason.RUN_TERMINAL
            )
            if (saveChecked(next)) marked += 1
        }
        return marked
    }
}

/**
 * Enforces monotonic interjection lifecycle progression.
 *
 * Terminal statuses (`INCLUDED`, `WITHDRAWN`, `REJECTED`) can never regress to `QUEUED` or
 * `CLAIMED` or transition to another status. `CLAIMED -> QUEUED` remains allowed solely for the
 * recoverable attempt rollback path when a request fails before completion.
 */
fun canAdvanceStatus(from: InterjectionStatus, to: InterjectionStatus): Boolean {
    if (from == to) return true
    return when (from) {
        InterjectionStatus.QUEUED ->
            to == InterjectionStatus.CLAIMED ||
                to == InterjectionStatus.INCLUDED ||
                to == InterjectionStatus.WITHDRAWN ||
                to == InterjectionStatus.REJECTED
        InterjectionStatus.CLAIMED ->
            to == InterjectionStatus.QUEUED ||
                to == InterjectionStatus.INCLUDED ||
                to == InterjectionStatus.REJECTED
        InterjectionStatus.INCLUDED,
        InterjectionStatus.WITHDRAWN,
        InterjectionStatus.REJECTED -> false
    }
}

/** Explicit no-op persistence for harnesses and callers that do not wire durable storage. */
object NoAgentInterjectionPersistence : AgentInterjectionPersistence {
    override fun save(record: PersistedInterjectionRecord) = Unit

    override fun saveChecked(record: PersistedInterjectionRecord): Boolean = true

    override fun findById(interjectionId: String): PersistedInterjectionRecord? = null

    override fun listUnappliedForRun(runId: String): List<PersistedInterjectionRecord> = emptyList()

    override fun listUnappliedForTask(taskId: String): List<PersistedInterjectionRecord> = emptyList()
}

/**
 * Thread-safe in-memory [AgentInterjectionPersistence] for tests and process-local verification.
 */
class InMemoryAgentInterjectionPersistence : AgentInterjectionPersistence {
    private val records = ConcurrentHashMap<String, PersistedInterjectionRecord>()

    override fun save(record: PersistedInterjectionRecord) {
        saveChecked(record)
    }

    override fun saveChecked(record: PersistedInterjectionRecord): Boolean {
        var accepted = false
        records.compute(record.interjectionId) { _, existing ->
            if (existing != null && !canAdvanceStatus(existing.status, record.status)) {
                accepted = false
                existing
            } else {
                accepted = true
                record
            }
        }
        return accepted
    }

    override fun findById(interjectionId: String): PersistedInterjectionRecord? =
        records[interjectionId]

    override fun listUnappliedForRun(runId: String): List<PersistedInterjectionRecord> =
        records.values
            .filter {
                it.runId == runId &&
                    (it.status == InterjectionStatus.QUEUED || it.status == InterjectionStatus.CLAIMED)
            }
            .sortedWith(compareBy<PersistedInterjectionRecord>({ it.createdAtMillis }, { it.interjectionId }))

    override fun listUnappliedForTask(taskId: String): List<PersistedInterjectionRecord> =
        records.values
            .filter {
                it.taskId == taskId &&
                    (it.status == InterjectionStatus.QUEUED || it.status == InterjectionStatus.CLAIMED)
            }
            .sortedWith(compareBy<PersistedInterjectionRecord>({ it.createdAtMillis }, { it.interjectionId }))

    override fun listForRun(runId: String): List<PersistedInterjectionRecord> =
        records.values
            .filter { it.runId == runId }
            .sortedWith(compareBy<PersistedInterjectionRecord>({ it.createdAtMillis }, { it.interjectionId }))
}

/**
 * Saves [records] through [persistence] outside locks.
 *
 * Always rethrows [CancellationException]; non-cancellation failures are forwarded to
 * [onFailure] so queue invariants remain consistent without silently swallowing errors.
 */
internal fun persistInterjectionRecordsSafely(
    persistence: AgentInterjectionPersistence?,
    records: List<PersistedInterjectionRecord>,
    onFailure: ((PersistedInterjectionRecord, Throwable) -> Unit)? = null
) {
    if (persistence == null || records.isEmpty()) return
    for (record in records) {
        try {
            val existing = persistence.findById(record.interjectionId)
            if (existing != null && !canAdvanceStatus(existing.status, record.status)) continue
            persistence.saveChecked(record)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            onFailure?.invoke(record, failure)
        }
    }
}

/**
 * Persists [records] through [AgentInterjectionPersistence.saveChecked] outside locks and returns
 * true only when every record is durably confirmed. Always rethrows [CancellationException].
 */
internal fun persistInterjectionRecordsChecked(
    persistence: AgentInterjectionPersistence?,
    records: List<PersistedInterjectionRecord>,
    onFailure: ((PersistedInterjectionRecord, Throwable) -> Unit)? = null
): Boolean {
    if (persistence == null || records.isEmpty()) return true
    for (record in records) {
        try {
            val existing = persistence.findById(record.interjectionId)
            if (existing != null && !canAdvanceStatus(existing.status, record.status)) return false
            if (!persistence.saveChecked(record)) return false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            onFailure?.invoke(record, failure)
            return false
        }
    }
    return true
}
