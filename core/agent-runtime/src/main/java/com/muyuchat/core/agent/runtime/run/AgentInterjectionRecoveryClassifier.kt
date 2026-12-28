package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentRunState

/**
 * Cold-start disposition for one persisted unapplied interjection record.
 *
 * Keeps paused, approval-waiting, and user-question-waiting interjections alive across process
 * restarts instead of blindly marking them rejected.
 */
enum class InterjectionRecoveryDisposition {
    /** Re-enqueue into the run's live queue so the resumed run delivers it at the next barrier. */
    RESTORE_TO_QUEUE,

    /** Retain durably for a paused run; never mark rejected during startup reconciliation. */
    KEEP_FOR_PAUSED,

    /** Retain durably while waiting on approval so undispatched actions can be re-verified. */
    KEEP_FOR_APPROVAL,

    /** Retain durably with independent identity while waiting for a user question answer. */
    KEEP_FOR_USER_ANSWER,

    /** Run already succeeded; surface visibly in the owning chat as unapplied with resend action. */
    SURFACE_TO_CHAT_UNAPPLIED,

    /** Run was cancelled; persist an explicit cancelled disposition while keeping text recoverable. */
    CANCELLED_DISPOSITION,

    /** Failed, review, stopping, superseded, or uncertain state; hold for explicit review. */
    HOLD_FOR_REVIEW
}

/**
 * Pure cold-start classifier mapping `(runState, recordStatus)` to a single recovery disposition.
 */
object AgentInterjectionRecoveryClassifier {

    fun isRecoverableStatus(recordStatus: String): Boolean {
        val normalized = recordStatus.trim().uppercase()
        return normalized == InterjectionStatus.QUEUED.name ||
            normalized == InterjectionStatus.CLAIMED.name
    }

    fun classify(
        runState: AgentRunState?,
        recordStatus: InterjectionStatus
    ): InterjectionRecoveryDisposition = classify(runState, recordStatus.name)

    fun classify(
        runState: AgentRunState?,
        recordStatus: String
    ): InterjectionRecoveryDisposition {
        if (!isRecoverableStatus(recordStatus)) {
            return InterjectionRecoveryDisposition.HOLD_FOR_REVIEW
        }
        return when (runState) {
            AgentRunState.RUNNING,
            AgentRunState.QUEUED,
            AgentRunState.INTERRUPTED -> InterjectionRecoveryDisposition.RESTORE_TO_QUEUE
            AgentRunState.PAUSED -> InterjectionRecoveryDisposition.KEEP_FOR_PAUSED
            AgentRunState.WAITING_APPROVAL -> InterjectionRecoveryDisposition.KEEP_FOR_APPROVAL
            AgentRunState.WAITING_USER -> InterjectionRecoveryDisposition.KEEP_FOR_USER_ANSWER
            AgentRunState.SUCCEEDED -> InterjectionRecoveryDisposition.SURFACE_TO_CHAT_UNAPPLIED
            AgentRunState.CANCELLED -> InterjectionRecoveryDisposition.CANCELLED_DISPOSITION
            AgentRunState.FAILED,
            AgentRunState.NEEDS_REVIEW,
            AgentRunState.STOPPING,
            AgentRunState.PAUSING,
            AgentRunState.WAITING_RESOURCE,
            AgentRunState.SUPERSEDED,
            null -> InterjectionRecoveryDisposition.HOLD_FOR_REVIEW
        }
    }

    /**
     * String-state helper supporting persisted or legacy state names such as `"STARTING"`.
     * Unknown state strings fail closed to [InterjectionRecoveryDisposition.HOLD_FOR_REVIEW].
     */
    fun classifyByStateName(
        runStateName: String?,
        recordStatus: String
    ): InterjectionRecoveryDisposition {
        if (!isRecoverableStatus(recordStatus)) {
            return InterjectionRecoveryDisposition.HOLD_FOR_REVIEW
        }
        val normalized = runStateName?.trim()?.uppercase()
            ?: return InterjectionRecoveryDisposition.HOLD_FOR_REVIEW
        if (normalized == "STARTING") {
            return InterjectionRecoveryDisposition.RESTORE_TO_QUEUE
        }
        val state = AgentRunState.entries.firstOrNull { it.name == normalized }
        return classify(state, recordStatus)
    }

    fun shouldRestoreToQueue(disposition: InterjectionRecoveryDisposition): Boolean =
        disposition == InterjectionRecoveryDisposition.RESTORE_TO_QUEUE

    fun shouldMarkSurfacedRejected(disposition: InterjectionRecoveryDisposition): Boolean =
        disposition == InterjectionRecoveryDisposition.SURFACE_TO_CHAT_UNAPPLIED ||
            disposition == InterjectionRecoveryDisposition.CANCELLED_DISPOSITION
}

internal fun orderedRecoverableRecords(
    runId: String,
    records: List<PersistedInterjectionRecord>
): List<PersistedInterjectionRecord> = records
    .filter {
        it.runId == runId &&
            (it.status == InterjectionStatus.QUEUED || it.status == InterjectionStatus.CLAIMED)
    }
    .sortedWith(compareBy<PersistedInterjectionRecord>({ it.createdAtMillis }, { it.interjectionId }))
