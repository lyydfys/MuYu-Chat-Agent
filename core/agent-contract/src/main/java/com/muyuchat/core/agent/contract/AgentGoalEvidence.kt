package com.muyuchat.core.agent.contract

/** High-level semantic category of a user task goal (Agent 3.0 R02). */
enum class AgentGoalKind {
    OPEN,
    INSPECT,
    LIST,
    COMPARE,
    MODIFY,
    CREATE_ARTIFACT
}

/** Trusted provenance source backing one piece of goal evidence. */
enum class AgentEvidenceSourceKind {
    NODE_PROPERTY,
    NODE_LIST,
    TOOL_RESULT,
    WINDOW_STATE,
    FILE_HASH,
    COMMAND_EXIT
}

/** Verdict returned by the pure goal completion judge (never mutates run state). */
enum class AgentGoalVerdictKind {
    VERIFIED,
    OBSERVE,
    REPLAN,
    ESCALATE,
    ASK,
    UNVERIFIED,
    NEEDS_REVIEW,
    STOPPED
}

/**
 * Versioned semantic representation of what the user asked for.
 *
 * Models may suggest actions or candidates; they may NEVER shrink [requiredFields], remove
 * [constraints], or forge [AgentGoalEvidence] records.
 */
data class AgentGoalSpec(
    val goalVersion: Int,
    val kind: AgentGoalKind,
    val subject: String,
    val requiredFields: List<String>,
    val constraints: List<String> = emptyList(),
    val expectedSurface: String? = null,
    val acceptance: String = ""
) {
    init {
        require(goalVersion >= 1) { "goalVersion must be >= 1" }
        AgentContract.requireNotBlank(subject, "subject")
    }
}

/** Ephemeral observation reference scoped to one snapshot generation. */
data class AgentPageObservationRef(
    val runId: String,
    val epoch: Long,
    val sessionKey: String,
    val displayId: Int,
    val windowId: Int,
    val generation: Long,
    val region: String = "",
    val ref: String = ""
) {
    init {
        AgentContract.requireId(runId, "runId")
        require(epoch >= 0L) { "epoch must be non-negative" }
        require(generation >= 0L) { "generation must be non-negative" }
    }
}

/** Trusted, source-bound evidence item produced exclusively by host tools or observers. */
data class AgentGoalEvidence(
    val evidenceId: String,
    val goalVersion: Int,
    val subject: String,
    val field: String,
    val typedValue: String,
    val sourceKind: AgentEvidenceSourceKind,
    val sourceRef: String,
    val observedAtMillis: Long,
    val scope: String = "device",
    val redacted: Boolean = false
) {
    init {
        AgentContract.requireNotBlank(evidenceId, "evidenceId")
        require(goalVersion >= 1) { "goalVersion must be >= 1" }
        AgentContract.requireNotBlank(subject, "subject")
        AgentContract.requireNotBlank(field, "field")
        AgentContract.requireNotBlank(sourceRef, "sourceRef")
        require(observedAtMillis >= 0L) { "observedAtMillis must be non-negative" }
    }
}

/** Pure judgement output determining whether a run may honestly declare completion. */
data class AgentGoalVerdict(
    val verdict: AgentGoalVerdictKind,
    val satisfiedFields: List<String>,
    val missingFields: List<String>,
    val evidenceIds: List<String>,
    val reason: String,
    val nextAllowed: String
) {
    val canClaimCompleted: Boolean
        get() = verdict == AgentGoalVerdictKind.VERIFIED
}

/** Versioned, optional recovery checkpoint summary (missing fields default to unverified). */
data class AgentGoalCheckpoint(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val goalVersion: Int,
    val verifiedIds: List<String> = emptyList(),
    val missingIds: List<String> = emptyList(),
    val spentBudget: AgentSpentBudget = AgentSpentBudget(),
    val effects: List<String> = emptyList(),
    val lastSafeLocation: String = ""
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION: Int = 1
    }
}
