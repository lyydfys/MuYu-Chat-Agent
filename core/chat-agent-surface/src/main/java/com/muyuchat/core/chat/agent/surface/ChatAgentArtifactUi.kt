package com.muyuchat.core.chat.agent.surface

/**
 * One artifact an agent turn produced, as the chat bubble lists it.
 *
 * ## Why this is derived from events, not from an artifact catalog
 *
 * The chat holds `AgentWorkspaceQueries` (run events), not the workspace file store: listing the
 * artifact directory needs `workspaceId + taskId` and the file read port, neither of which a finished
 * `AgentTurnTrace` carries (it stores the run id). Widening the agent contract to hand the chat a file
 * store would put a filesystem-capable port in the transcript renderer.
 *
 * `artifact.committed` events already carry the committed path in their summary
 * (`"artifact committed: <logicalPath>"`, written by `AgentArtifactStore`). Reading them keeps the
 * chat on the read-only event surface it already has, and the list stays truthful: it shows exactly
 * the commits the run recorded, in commit order.
 *
 * ## Display-only
 *
 * Like [ChatAgentStepUi] this never enters a `ChatMessage`; see the context-isolation note on
 * [AgentTraceBubble]. Opening a file is deliberately not offered here — the chat has no artifact
 * viewer, and a dead tap target would be worse than none.
 */
data class ChatAgentArtifactUi(
    /** Task-relative logical path, e.g. `artifacts/report.md`. */
    val logicalPath: String,
    /** File-name part for the row label. */
    val displayName: String,
    /** The step whose commit produced it; keeps ordering stable across re-reads. */
    val sequence: Long
)
