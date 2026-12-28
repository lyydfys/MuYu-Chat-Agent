package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentCommandResult
import com.muyuchat.core.agent.contract.AgentErrorCodes
import com.muyuchat.core.agent.contract.AgentRetryability
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.EditUserInterjection
import com.muyuchat.core.agent.contract.RetractUserInterjection
import com.muyuchat.core.agent.runtime.journal.AgentCommandRecord

/**
 * Retract/edit handlers for queued user interjections.
 *
 * These are the only commands that mutate the transient interjection buffer. They deliberately do
 * **not** commit a journal transition and do **not** bump the run revision: the buffer is a side
 * channel, not durable run state, so an edit must not look like a state change to polling clients.
 * What they do need is the ordinary command discipline — ledger replay before revision validation,
 * the owner's revision guard, and a typed refusal once the run is terminal.
 *
 * Race with a barrier: the queue's single monitor decides the ordering. Either the entry is still
 * QUEUED (the mutation applies), CLAIMED by an in-flight model request (refused as retryable),
 * INCLUDED in a completed model attempt (`INTERJECTION_ALREADY_DELIVERED`), or closed with the run.
 */
internal suspend fun AgentRunOwner.retractInterjectionLocked(
    command: RetractUserInterjection
): AgentCommandResult {
    val fingerprint = fingerprintRetractInterjection(command)
    replay(command.commandId, fingerprint)?.let { return it }
    return when (
        val gate = gateInterjectionCommand(
            command.commandId,
            command.runId,
            command.expectedRunRevision
        )
    ) {
        is InterjectionCommandGate.Refused -> gate.result
        is InterjectionCommandGate.Ready -> {
            val mutation = interjectionQueues.withdraw(
                command.runId,
                command.interjectionId
            )
            if (mutation is AgentInterjectionMutation.Withdrawn) {
                persistDistinctOwnerInterjectionRecord(
                    runId = command.runId,
                    interjectionId = command.interjectionId,
                    status = InterjectionStatus.WITHDRAWN
                )
            }
            settleInterjectionMutation(
                commandId = command.commandId,
                fingerprint = fingerprint,
                run = gate.run,
                mutation = mutation
            )
        }
    }
}

internal suspend fun AgentRunOwner.editInterjectionLocked(
    command: EditUserInterjection
): AgentCommandResult {
    val fingerprint = fingerprintEditInterjection(command)
    replay(command.commandId, fingerprint)?.let { return it }
    return when (
        val gate = gateInterjectionCommand(
            command.commandId,
            command.runId,
            command.expectedRunRevision
        )
    ) {
        is InterjectionCommandGate.Refused -> gate.result
        is InterjectionCommandGate.Ready -> {
            val mutation = interjectionQueues.edit(
                command.runId,
                command.interjectionId,
                command.text
            )
            if (mutation is AgentInterjectionMutation.Edited) {
                persistDistinctOwnerInterjectionRecord(
                    runId = command.runId,
                    interjectionId = command.interjectionId,
                    status = InterjectionStatus.QUEUED,
                    textOverride = mutation.text
                )
            }
            settleInterjectionMutation(
                commandId = command.commandId,
                fingerprint = fingerprint,
                run = gate.run,
                mutation = mutation
            )
        }
    }
}

/** Either the run is still able to hold buffered text, or the command is refused. */
private sealed interface InterjectionCommandGate {
    data class Ready(val run: AgentRun) : InterjectionCommandGate

    data class Refused(val result: AgentCommandResult) : InterjectionCommandGate
}

/**
 * Shared preconditions: the run exists, the caller's revision is current, and the run is not
 * terminal. Revision is checked before state so a stale client refreshes before diagnosing state.
 */
private suspend fun AgentRunOwner.gateInterjectionCommand(
    commandId: String,
    runId: String,
    expectedRunRevision: Long
): InterjectionCommandGate {
    val snapshot = journal.readRun(runId)
        ?: return InterjectionCommandGate.Refused(
            rejected(AgentErrorCodes.COMMAND_NOT_FOUND, "Run '$runId' not found.")
        )
    val run = snapshot.run
    if (run.revision != expectedRunRevision) {
        return InterjectionCommandGate.Refused(revisionConflict(commandId))
    }
    if (run.state.isTerminal) {
        return InterjectionCommandGate.Refused(
            invalidState(
                commandId,
                "A terminal run no longer holds queued interjections."
            )
        )
    }
    return InterjectionCommandGate.Ready(run)
}

/**
 * Turns an accepted queue mutation into an accepted command and records it in the ledger.
 * `appliedRevision` stays unchanged because the buffer is not durable run state.
 */
private suspend fun AgentRunOwner.settleInterjectionMutation(
    commandId: String,
    fingerprint: String,
    run: AgentRun,
    mutation: AgentInterjectionMutation
): AgentCommandResult {
    val rejection = (mutation as? AgentInterjectionMutation.Rejected)?.reason
    if (rejection != null) return interjectionRejection(run.runId, rejection)
    ledger.recordCommand(
        AgentCommandRecord(
            commandId = commandId,
            contentHash = fingerprint,
            appliedRevision = run.revision,
            runId = run.runId
        )
    )
    return AgentCommandResult.Accepted(run.revision, run.runId)
}

/** Typed, user-explainable refusal for every queue rejection reason. */
private fun AgentRunOwner.interjectionRejection(
    runId: String,
    reason: AgentInterjectionRejectionReason
): AgentCommandResult.Rejected = when (reason) {
    AgentInterjectionRejectionReason.UNKNOWN -> rejected(
        AgentErrorCodes.COMMAND_NOT_FOUND,
        "No undelivered interjection is queued for run '$runId'."
    )

    AgentInterjectionRejectionReason.ALREADY_DELIVERED -> rejected(
        AgentErrorCodes.INTERJECTION_ALREADY_DELIVERED,
        "The interjection was already delivered to the model at a step boundary.",
        retryability = AgentRetryability.NEVER
    )

    AgentInterjectionRejectionReason.ALREADY_CLAIMED -> rejected(
        AgentErrorCodes.INTERJECTION_ALREADY_DELIVERED,
        "The interjection is currently claimed by an in-flight model request.",
        retryability = AgentRetryability.SAFE_RETRY
    )

    AgentInterjectionRejectionReason.ALREADY_WITHDRAWN -> rejected(
        AgentErrorCodes.INTERJECTION_ALREADY_WITHDRAWN,
        "The interjection was already withdrawn.",
        retryability = AgentRetryability.NEVER
    )

    AgentInterjectionRejectionReason.BLANK_TEXT -> rejected(
        AgentErrorCodes.INTERJECTION_TEXT_INVALID,
        "An interjection must not be blank."
    )

    AgentInterjectionRejectionReason.TEXT_TOO_LONG -> rejected(
        AgentErrorCodes.INTERJECTION_TEXT_TOO_LONG,
        "The interjection exceeds the ${AgentInterjectionQueue.MAX_CHARS} character limit."
    )

    AgentInterjectionRejectionReason.RUN_TERMINAL -> rejected(
        AgentErrorCodes.COMMAND_INVALID_STATE,
        "Run '$runId' has closed and no longer accepts or edits interjections.",
        retryability = AgentRetryability.NEVER
    )

    AgentInterjectionRejectionReason.QUEUE_FULL -> rejected(
        AgentErrorCodes.RESOURCE_BUSY,
        "The interjection queue for run '$runId' is full of in-flight entries.",
        retryability = AgentRetryability.SAFE_RETRY
    )

    AgentInterjectionRejectionReason.COMMAND_ID_CONFLICT -> rejected(
        AgentErrorCodes.COMMAND_IDEMPOTENCY_CONFLICT,
        "The command id was already used for a different interjection text.",
        retryability = AgentRetryability.NEVER
    )

    AgentInterjectionRejectionReason.PERSISTENCE_FAILED -> rejected(
        AgentErrorCodes.INTERNAL_INVARIANT,
        "The interjection could not be saved durably and was not queued.",
        retryability = AgentRetryability.SAFE_RETRY
    )
}
