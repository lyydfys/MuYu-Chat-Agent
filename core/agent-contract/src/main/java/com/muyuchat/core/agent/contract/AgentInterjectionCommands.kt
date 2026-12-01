package com.muyuchat.core.agent.contract

/**
 * Replayable commands that retract or edit user text the model has **not taken yet**.
 *
 * The runtime keeps interjections in a transient, process-local buffer that is drained only at an
 * agent step boundary (Mika's "read it before the next step" semantics). These two commands are the
 * only contract-level way to touch that buffer:
 *
 * - they address an entry by its stable id, never by its text, because two pending messages may be
 *   worded identically and either one may be retracted independently;
 * - they are replayable through the same command ledger and expected-revision discipline as every
 *   other owner command, so a retried tap cannot retract two entries;
 * - they can only affect entries that are still buffered. A drained entry is already part of the
 *   transcript, so the owner answers with a typed rejection instead of rewriting history. That
 *   rejection is a command result, never a thrown exception.
 *
 * The buffer is not durable run state, so neither command writes a journal transition or bumps the
 * run revision. That is deliberate: retracting a queued message must not look like a run state
 * change to a client polling the row.
 *
 * Both types live in their own file (rather than beside `PauseAgentRun`/`CancelAgentRun`) because
 * AgentRunTypes.kt is already at the 300-line hard ceiling for contract Kotlin files.
 */

/**
 * Withdraws one queued interjection that the model has not taken yet.
 *
 * [interjectionId] is the stable id reported when the text was buffered. It travels back through the
 * run owner's pending snapshot rather than through `AgentRun`: `AgentRun` is the frozen durable row
 * and the buffer is a side channel, so adding the id there would change a persisted DTO for a purely
 * transient concern.
 */
data class RetractUserInterjection(
    val commandId: String,
    val runId: String,
    val expectedRunRevision: Long,
    val interjectionId: String
) {
    init {
        AgentContract.requireId(commandId, "commandId")
        AgentContract.requireId(runId, "runId")
        require(expectedRunRevision >= 0L) { "expectedRunRevision must not be negative" }
        AgentContract.requireId(interjectionId, "interjectionId")
    }
}

/**
 * Replaces the text of one queued interjection that the model has not taken yet.
 *
 * Editing keeps the id and the queue position: an edited instruction is the same instruction, so it
 * must not be promoted or demoted relative to the other pending entries. [text] must be non-blank;
 * the length bound is the runtime queue's existing user-input limit, so over-long text is a typed
 * rejection from the owner rather than a silently truncated instruction. An already-drained or
 * already-withdrawn id is a typed rejection.
 */
data class EditUserInterjection(
    val commandId: String,
    val runId: String,
    val expectedRunRevision: Long,
    val interjectionId: String,
    val text: String
) {
    init {
        AgentContract.requireId(commandId, "commandId")
        AgentContract.requireId(runId, "runId")
        require(expectedRunRevision >= 0L) { "expectedRunRevision must not be negative" }
        AgentContract.requireId(interjectionId, "interjectionId")
        AgentContract.requireNotBlank(text, "text")
    }
}
