package com.muyuchat.mca.agent.projection

import com.muyuchat.core.agent.runtime.run.AgentInterjectionPersistence
import com.muyuchat.core.agent.runtime.run.AgentInterjectionRejectionReason
import com.muyuchat.core.agent.runtime.run.InterjectionStatus
import com.muyuchat.core.agent.runtime.run.PersistedInterjectionRecord
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import org.json.JSONArray
import org.json.JSONObject

/**
 * File-backed durable [AgentInterjectionPersistence] under the no-backup `agent/` root.
 *
 * Uses atomic temp + fsync + rename replacement matching [FileAgentTaskChatBindingStore] so a
 * process crash leaves either the previous complete snapshot or the new one. Guarantees:
 * - write/size failures roll back the in-memory mutation and throw [IOException] (never swallowed);
 * - terminal records are evicted oldest-first before unapplied records are ever touched, and a
 *   store saturated exclusively by unapplied records fails closed instead of silently dropping one;
 * - status transitions are strictly monotonic and terminal records never regress.
 */
class FileAgentInterjectionStore(
    directory: File,
    private val maxRecords: Int = MAX_RECORDS
) : AgentInterjectionPersistence {

    private val root: File = directory.absoluteFile
    private val file = File(root, FILE_NAME)
    private val temp = File(root, "$FILE_NAME.tmp")
    private val lock = Any()
    private val records = LinkedHashMap<String, PersistedInterjectionRecord>()

    @Volatile
    private var loaded = false

    @Volatile
    var lastPersistError: String? = null
        private set

    init {
        require(maxRecords > 0) { "maxRecords must be positive" }
        root.mkdirs()
    }

    /** Checked persistence returning `false` on write/size/capacity failure (rollback already applied). */
    override fun saveChecked(record: PersistedInterjectionRecord): Boolean = try {
        save(record)
        true
    } catch (_: IOException) {
        false
    }

    /** Result-returning helper exposing the underlying [IOException] for diagnostics/tests. */
    fun saveResult(record: PersistedInterjectionRecord): Result<Unit> = runCatching {
        save(record)
    }

    override fun save(record: PersistedInterjectionRecord) {
        synchronized(lock) {
            ensureLoaded()
            val previous = records[record.interjectionId]
            if (previous != null && !isAllowedTransition(previous, record)) {
                return
            }
            val backup = LinkedHashMap(records)
            records[record.interjectionId] = record
            if (!trimLocked()) {
                records.clear()
                records.putAll(backup)
                val msg = "interjection store full of unapplied entries (max=$maxRecords)"
                lastPersistError = msg
                throw IOException(msg)
            }
            try {
                persistLocked()
                lastPersistError = null
            } catch (failure: IOException) {
                records.clear()
                records.putAll(backup)
                lastPersistError = failure.message ?: failure.javaClass.simpleName
                throw failure
            } catch (failure: RuntimeException) {
                records.clear()
                records.putAll(backup)
                lastPersistError = failure.message ?: failure.javaClass.simpleName
                throw IOException("interjection persistence failed: ${lastPersistError}", failure)
            }
        }
    }

    override fun findById(interjectionId: String): PersistedInterjectionRecord? = synchronized(lock) {
        ensureLoaded()
        records[interjectionId]
    }

    /** Returns every unapplied record across all runs in arrival order for cold-start recovery. */
    fun listAllUnapplied(): List<PersistedInterjectionRecord> = synchronized(lock) {
        ensureLoaded()
        records.values
            .filter { isUnapplied(it.status) }
            .sortedWith(compareBy<PersistedInterjectionRecord>({ it.createdAtMillis }, { it.interjectionId }))
    }

    override fun listUnappliedForRun(runId: String): List<PersistedInterjectionRecord> = synchronized(lock) {
        ensureLoaded()
        records.values
            .filter { it.runId == runId && isUnapplied(it.status) }
            .sortedWith(compareBy<PersistedInterjectionRecord>({ it.createdAtMillis }, { it.interjectionId }))
    }

    override fun listUnappliedForTask(taskId: String): List<PersistedInterjectionRecord> = synchronized(lock) {
        ensureLoaded()
        records.values
            .filter { it.taskId == taskId && isUnapplied(it.status) }
            .sortedWith(compareBy<PersistedInterjectionRecord>({ it.createdAtMillis }, { it.interjectionId }))
    }

    override fun listForRun(runId: String): List<PersistedInterjectionRecord> = synchronized(lock) {
        ensureLoaded()
        records.values
            .filter { it.runId == runId }
            .sortedWith(compareBy<PersistedInterjectionRecord>({ it.createdAtMillis }, { it.interjectionId }))
    }

    /**
     * Evicts only terminal records oldest-first. Returns `false` if the store still exceeds
     * [maxRecords] solely due to unapplied entries so callers fail closed instead of silently
     * dropping confirmed user directives.
     */
    private fun trimLocked(): Boolean {
        if (records.size <= maxRecords) return true
        val excess = records.size - maxRecords
        val terminalVictims = records.values
            .filter { !isUnapplied(it.status) }
            .sortedBy { it.updatedAtMillis }
            .take(excess)
            .map { it.interjectionId }
        terminalVictims.forEach(records::remove)
        return records.size <= maxRecords
    }

    private fun persistLocked() {
        val rows = JSONArray()
        records.values
            .sortedWith(compareBy<PersistedInterjectionRecord>({ it.createdAtMillis }, { it.interjectionId }))
            .forEach { rec ->
                rows.put(
                    JSONObject()
                        .put("commandId", rec.commandId)
                        .put("interjectionId", rec.interjectionId)
                        .put("version", rec.version)
                        .put("chatSessionId", rec.chatSessionId ?: JSONObject.NULL)
                        .put("taskId", rec.taskId ?: JSONObject.NULL)
                        .put("runId", rec.runId)
                        .put("revision", rec.revision)
                        .put("text", rec.text)
                        .put("status", rec.status.name)
                        .put("createdAtMillis", rec.createdAtMillis)
                        .put("updatedAtMillis", rec.updatedAtMillis)
                        .put("rejectionReason", rec.rejectionReason?.name ?: JSONObject.NULL)
                )
            }
        val bytes = JSONObject()
            .put("version", VERSION)
            .put("records", rows)
            .toString()
            .toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_BYTES) {
            throw IOException("interjection store exceeded size limit (${bytes.size} > $MAX_BYTES)")
        }
        try {
            if (!root.exists() && !root.mkdirs()) {
                throw IOException("unable to create interjection directory: ${root.name}")
            }
            temp.writeBytes(bytes)
            FileOutputStream(temp, true).use { it.fd.sync() }
            try {
                Files.move(
                    temp.toPath(),
                    file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    temp.toPath(),
                    file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
        } catch (failure: IOException) {
            runCatching { temp.delete() }
            throw failure
        } catch (failure: Exception) {
            runCatching { temp.delete() }
            throw IOException("interjection persist failed: ${failure.message ?: failure.javaClass.simpleName}", failure)
        }
    }

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        if (!file.isFile || file.length() > MAX_BYTES) return
        val parsed = runCatching { JSONObject(file.readText(Charsets.UTF_8)) }.getOrNull() ?: return
        if (parsed.optInt("version", VERSION) != VERSION) return
        val rows = parsed.optJSONArray("records") ?: return
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val interjectionId = row.optString("interjectionId").takeIf { it.isNotBlank() } ?: continue
            val commandId = row.optString("commandId").takeIf { it.isNotBlank() } ?: continue
            val runId = row.optString("runId").takeIf { it.isNotBlank() } ?: continue
            val status = runCatching { InterjectionStatus.valueOf(row.optString("status")) }.getOrNull() ?: continue
            val rejection = row.optString("rejectionReason")
                .takeIf { it.isNotBlank() && it != "null" }
                ?.let { runCatching { AgentInterjectionRejectionReason.valueOf(it) }.getOrNull() }
            records[interjectionId] = PersistedInterjectionRecord(
                commandId = commandId,
                interjectionId = interjectionId,
                version = row.optLong("version", 1L),
                chatSessionId = row.optString("chatSessionId").takeIf { it.isNotBlank() && it != "null" },
                taskId = row.optString("taskId").takeIf { it.isNotBlank() && it != "null" },
                runId = runId,
                revision = row.optLong("revision", 0L),
                text = row.optString("text"),
                status = status,
                createdAtMillis = row.optLong("createdAtMillis", 0L),
                updatedAtMillis = row.optLong("updatedAtMillis", 0L),
                rejectionReason = rejection
            )
        }
        trimLocked()
    }

    private fun isAllowedTransition(
        existing: PersistedInterjectionRecord,
        incoming: PersistedInterjectionRecord
    ): Boolean {
        val oldRank = statusRank(existing.status)
        val newRank = statusRank(incoming.status)
        // Terminal records never regress or change into a different terminal outcome.
        if (oldRank >= TERMINAL_RANK) return false
        if (newRank < oldRank) return false
        // Reject stale edits arriving out of order while still QUEUED/same rank.
        if (newRank == oldRank && incoming.version < existing.version) return false
        return true
    }

    private fun isUnapplied(status: InterjectionStatus): Boolean =
        when (status.name) {
            "SUBMITTING", "ACCEPTED", "QUEUED", "CLAIMED" -> true
            else -> false
        }

    private fun statusRank(status: InterjectionStatus): Int =
        when (status.name) {
            "SUBMITTING" -> 0
            "ACCEPTED" -> 1
            "QUEUED" -> 2
            "CLAIMED" -> 3
            "INCLUDED" -> 4
            "APPLIED" -> 5
            "WITHDRAWN", "REJECTED", "INEFFECTIVE" -> TERMINAL_RANK
            else -> 2
        }

    companion object {
        const val FILE_NAME: String = "agent-interjections.json"
        const val MAX_RECORDS: Int = 1_000
        const val MAX_BYTES: Long = 1024L * 1024L
        const val VERSION: Int = 1
        private const val TERMINAL_RANK: Int = 6
    }
}
