package com.muyuchat.core.agent.runtime.run

/**
 * Lifecycle state of one buffered user interjection (S02).
 *
 * Transitions are strictly monotonic except for the recoverable rollback path
 * `CLAIMED -> QUEUED` when context assembly fails or the model attempt does not complete.
 */
enum class InterjectionStatus {
    /** Accepted by the queue and waiting for the next barrier claim. */
    QUEUED,

    /** Tentatively claimed by one in-flight model request; not yet acknowledged. */
    CLAIMED,

    /** Included in a completed model attempt and committed to the transcript view. */
    INCLUDED,

    /** Rejected when the queue closed for a terminal/stopped run before application. */
    REJECTED,

    /** Withdrawn by the user before a barrier claimed it. */
    WITHDRAWN
}

/** One interjection claimed by [requestId] at a loop barrier; not yet acknowledged. */
data class ClaimedInterjection(
    val id: String,
    val text: String,
    val atMillis: Long,
    val version: Long,
    val requestId: String,
    val commandId: String? = null,
    val chatSessionId: String? = null,
    val taskId: String? = null,
    val revision: Long = 0L
)

/** Snapshot of an entry that remained unapplied when the queue closed for a terminal run. */
data class UnsettledInterjectionSnapshot(
    val id: String,
    val text: String,
    val atMillis: Long,
    val version: Long,
    val status: InterjectionStatus,
    val commandId: String? = null,
    val chatSessionId: String? = null,
    val taskId: String? = null,
    val revision: Long = 0L
)

/** Outcome of atomically closing a queue for a terminal run; callers report these explicitly. */
data class InterjectionTerminalClosure(
    val rejectedEntries: List<UnsettledInterjectionSnapshot>,
    val runId: String? = null,
    val alreadyClosed: Boolean = false
)

/** Read-only status metadata for one interjection id. */
data class InterjectionEntryState(
    val id: String,
    val status: InterjectionStatus,
    val version: Long,
    val requestId: String? = null,
    val commandId: String? = null,
    val chatSessionId: String? = null,
    val taskId: String? = null,
    val revision: Long = 0L
)

/** Non-null receipt DTO for accepted interjection offers carrying full identity metadata. */
data class InterjectionReceipt(
    val commandId: String,
    val interjectionId: String,
    val version: Long,
    val chatSessionId: String? = null,
    val taskId: String? = null,
    val runId: String,
    val revision: Long = 0L,
    val status: InterjectionStatus = InterjectionStatus.QUEUED
)

/** One still-undelivered interjection, addressed by its stable id rather than by its text. */
data class PendingInterjection(
    val id: String,
    val text: String,
    val atMillis: Long,
    val version: Long = 1L,
    val status: InterjectionStatus = InterjectionStatus.QUEUED,
    val chatSessionId: String? = null,
    val taskId: String? = null,
    val revision: Long = 0L,
    val commandId: String? = null
)

/** Typed outcome of an append; eviction is reported separately from rejection. */
sealed interface AgentInterjectionEnqueue {
    data class Accepted(
        val id: String,
        val evictedOldest: Boolean,
        val commandId: String? = null,
        val version: Long = 1L,
        val chatSessionId: String? = null,
        val taskId: String? = null,
        val runId: String? = null,
        val revision: Long = 0L,
        val status: InterjectionStatus = InterjectionStatus.QUEUED
    ) : AgentInterjectionEnqueue {
        fun toReceipt(fallbackRunId: String): InterjectionReceipt = InterjectionReceipt(
            commandId = commandId ?: id,
            interjectionId = id,
            version = version,
            chatSessionId = chatSessionId,
            taskId = taskId,
            runId = runId ?: fallbackRunId,
            revision = revision,
            status = status
        )
    }

    data class Rejected(val reason: AgentInterjectionRejectionReason) : AgentInterjectionEnqueue
}

/** Typed outcome of a withdraw/edit against the buffer. */
sealed interface AgentInterjectionMutation {
    data class Withdrawn(val interjectionId: String) : AgentInterjectionMutation

    data class Edited(val interjectionId: String, val text: String) : AgentInterjectionMutation

    data class Rejected(val reason: AgentInterjectionRejectionReason) : AgentInterjectionMutation
}

/** Why a queue offer or mutation could not be applied. */
enum class AgentInterjectionRejectionReason {
    /** No such id was ever buffered for this run (dropped, cleared, or never existing). */
    UNKNOWN,

    /** The loop already acknowledged this message into a completed model request. */
    ALREADY_DELIVERED,

    /** The message is currently claimed by an in-flight model request; retry if released. */
    ALREADY_CLAIMED,

    /** The same id was already withdrawn; an edit can no longer target it. */
    ALREADY_WITHDRAWN,

    /** Empty or whitespace-only text is never delivered to the model. */
    BLANK_TEXT,

    /** Longer than [AgentInterjectionQueue.MAX_CHARS]; rejected rather than truncated. */
    TEXT_TOO_LONG,

    /** The run closed for a terminal/stopped state and no longer accepts or edits entries. */
    RUN_TERMINAL,

    /** All slots are currently held by in-flight claimed entries. */
    QUEUE_FULL,

    /** The same commandId was already used with different text. */
    COMMAND_ID_CONFLICT,

    /** Durable persistence failed or refused the record; nothing was left queued. */
    PERSISTENCE_FAILED
}

/** Exact identity target for attempt-scoped steering preemption (never drops attemptId/epoch). */
data class SteeringInterruptTarget(
    val taskId: String?,
    val runId: String,
    val epoch: Long,
    val attemptId: String
)

internal data class QueueOfferOutcome(
    val result: AgentInterjectionEnqueue?,
    val isDuplicateReplay: Boolean,
    val records: List<PersistedInterjectionRecord>
)

internal data class QueueMutationOutcome(
    val result: AgentInterjectionMutation,
    val records: List<PersistedInterjectionRecord>
)

internal data class QueueClaimOutcome(
    val claimed: List<ClaimedInterjection>,
    val records: List<PersistedInterjectionRecord>
)

internal data class QueueReleaseOutcome(
    val released: List<PendingInterjection>,
    val records: List<PersistedInterjectionRecord>
)

internal data class QueueCloseOutcome(
    val closure: InterjectionTerminalClosure,
    val records: List<PersistedInterjectionRecord>
)

internal data class QueueDrainOutcome(
    val texts: List<String>,
    val records: List<PersistedInterjectionRecord>
)

internal fun buildRejectedOfferRecord(
    runId: String,
    commandId: String,
    text: String,
    atMillis: Long,
    chatSessionId: String?,
    taskId: String?,
    revision: Long,
    reason: AgentInterjectionRejectionReason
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
    rejectionReason = reason
)

internal data class BufferedInterjection(
    val id: String,
    val text: String,
    val atMillis: Long,
    val version: Long = 1L,
    val status: InterjectionStatus = InterjectionStatus.QUEUED,
    val commandId: String? = null,
    val claimedByRequestId: String? = null,
    val chatSessionId: String? = null,
    val taskId: String? = null,
    val revision: Long = 0L
) {
    fun toPending(): PendingInterjection = PendingInterjection(
        id = id, text = text, atMillis = atMillis, version = version,
        status = InterjectionStatus.QUEUED, chatSessionId = chatSessionId,
        taskId = taskId, revision = revision, commandId = commandId
    )

    fun toClaimed(requestId: String): ClaimedInterjection = ClaimedInterjection(
        id = id, text = text, atMillis = atMillis, version = version,
        requestId = requestId, commandId = commandId,
        chatSessionId = chatSessionId, taskId = taskId, revision = revision
    )

    fun toUnsettledSnapshot(): UnsettledInterjectionSnapshot = UnsettledInterjectionSnapshot(
        id = id, text = text, atMillis = atMillis, version = version,
        status = InterjectionStatus.REJECTED, commandId = commandId,
        chatSessionId = chatSessionId, taskId = taskId, revision = revision
    )

    fun toPersisted(
        runId: String,
        updatedAtMillis: Long,
        rejectionReason: AgentInterjectionRejectionReason? = null
    ): PersistedInterjectionRecord = PersistedInterjectionRecord(
        commandId = commandId ?: id, interjectionId = id, version = version,
        chatSessionId = chatSessionId, taskId = taskId, runId = runId,
        revision = revision, text = text, status = status,
        createdAtMillis = atMillis, updatedAtMillis = updatedAtMillis,
        rejectionReason = rejectionReason
    )
}
