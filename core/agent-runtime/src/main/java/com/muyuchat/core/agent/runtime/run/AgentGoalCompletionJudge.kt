package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentGoalEvidence
import com.muyuchat.core.agent.contract.AgentGoalSpec
import com.muyuchat.core.agent.contract.AgentGoalVerdict
import com.muyuchat.core.agent.contract.AgentGoalVerdictKind

/**
 * Finite boolean/bitmask inputs matching `docs/proposals/agent-3.0/05-rattle.md` section V01.
 *
 * Flag bit positions (LSB -> MSB):
 * - bit 0: [identityCurrent]
 * - bit 1: [goalCurrent]
 * - bit 2: [proofFresh]
 * - bit 3: [scopeMatches]
 * - bit 4: [cancelled]
 * - bit 5: [pendingSteer]
 * - bit 6: [unknownEffect]
 * - bit 7: [unresolvedConflict]
 *
 * [requiredMask] and [provenMask] are 4-bit integers in `0..15`.
 */
data class AgentCommitAllowInputs(
    val identityCurrent: Boolean,
    val goalCurrent: Boolean,
    val proofFresh: Boolean,
    val scopeMatches: Boolean,
    val cancelled: Boolean,
    val pendingSteer: Boolean,
    val unknownEffect: Boolean,
    val unresolvedConflict: Boolean,
    val requiredMask: Int,
    val provenMask: Int
) {
    init {
        require(requiredMask in 0..15) { "requiredMask must be in 0..15" }
        require(provenMask in 0..15) { "provenMask must be in 0..15" }
    }

    companion object {
        fun fromPacked(flags: Int, requiredMask: Int, provenMask: Int): AgentCommitAllowInputs {
            require(flags in 0..255) { "flags must be in 0..255" }
            return AgentCommitAllowInputs(
                identityCurrent = (flags and (1 shl 0)) != 0,
                goalCurrent = (flags and (1 shl 1)) != 0,
                proofFresh = (flags and (1 shl 2)) != 0,
                scopeMatches = (flags and (1 shl 3)) != 0,
                cancelled = (flags and (1 shl 4)) != 0,
                pendingSteer = (flags and (1 shl 5)) != 0,
                unknownEffect = (flags and (1 shl 6)) != 0,
                unresolvedConflict = (flags and (1 shl 7)) != 0,
                requiredMask = requiredMask,
                provenMask = provenMask
            )
        }
    }
}

/**
 * Pure finite commit-allow predicate matching the V01 Rattle research specification.
 *
 * Note: handles up to 4 required fields as a bitmask; production goals with >4 fields MUST use
 * [AgentGoalCompletionJudge.evaluate] directly without truncating field sets.
 */
object AgentCommitAllowPolicy {
    fun evaluate(input: AgentCommitAllowInputs): Boolean {
        val positiveOk = input.identityCurrent &&
            input.goalCurrent &&
            input.proofFresh &&
            input.scopeMatches
        val anyBlock = input.cancelled ||
            input.pendingSteer ||
            input.unknownEffect ||
            input.unresolvedConflict
        val fieldsOk = input.requiredMask != 0 &&
            (input.requiredMask and input.provenMask) == input.requiredMask
        return positiveOk && !anyBlock && fieldsOk
    }
}

/** Inputs to the unbounded, pure-Kotlin [AgentGoalCompletionJudge.evaluate] decision function. */
data class AgentGoalJudgeInput(
    val goal: AgentGoalSpec,
    val evidence: List<AgentGoalEvidence>,
    val identityCurrent: Boolean = true,
    val goalCurrent: Boolean = true,
    val scopeMatches: Boolean = true,
    val proofFresh: Boolean = true,
    val cancelled: Boolean = false,
    val pendingSteer: Boolean = false,
    val unknownEffect: Boolean = false,
    val unresolvedConflict: Boolean = false,
    val canObserveOnCurrentPage: Boolean = false,
    val windowValidAndAltPathAvailable: Boolean = false,
    val remainingBudgetAllowsEscalate: Boolean = false,
    val alreadyEscalated: Boolean = false,
    val materiallyAmbiguous: Boolean = false,
    val fallbackReason: String = "missing_goal_evidence"
)

/**
 * Single pure authority deciding whether an action/GUI task may claim completion (Agent 3.0 R03).
 *
 * Never invokes tools, writes journals, or calls models.
 */
object AgentGoalCompletionJudge {

    private val BOOLEAN_FIELDS = setOf("enabled", "checked", "active")

    fun evaluate(input: AgentGoalJudgeInput): AgentGoalVerdict {
        val required = input.goal.requiredFields.distinct()
        val matchingByField = LinkedHashMap<String, AgentGoalEvidence>()
        val conflictingFields = LinkedHashSet<String>()
        val invalidTypeFields = LinkedHashSet<String>()

        for (ev in input.evidence) {
            if (ev.goalVersion != input.goal.goalVersion ||
                ev.subject != input.goal.subject ||
                ev.sourceRef.isBlank() ||
                ev.typedValue.isBlank()
            ) {
                continue
            }
            if (!isValidFieldValue(ev.field, ev.typedValue)) {
                invalidTypeFields += ev.field
                continue
            }
            val normalized = normalizeTypedValue(ev.field, ev.typedValue)
            val existing = matchingByField[ev.field]
            if (existing == null) {
                matchingByField[ev.field] = ev
            } else {
                val existingNorm = normalizeTypedValue(existing.field, existing.typedValue)
                if (existingNorm != normalized) {
                    // X01: same goalVersion/subject/field with disagreeing values MUST NOT depend on
                    // list order. Unless a newer observation from the SAME sourceRef supersedes it,
                    // mark conflict unconditionally.
                    val sameSourceNewer = existing.sourceKind == ev.sourceKind &&
                        existing.sourceRef == ev.sourceRef &&
                        ev.observedAtMillis != existing.observedAtMillis
                    if (sameSourceNewer) {
                        if (ev.observedAtMillis > existing.observedAtMillis) {
                            matchingByField[ev.field] = ev
                        }
                    } else {
                        conflictingFields += ev.field
                    }
                }
            }
        }
        val satisfied = required.filter { it in matchingByField && it !in conflictingFields && it !in invalidTypeFields }
        val missing = required.filterNot { it in satisfied }
        val usedIds = satisfied.mapNotNull { matchingByField[it]?.evidenceId }
        val hasConflict = input.unresolvedConflict || conflictingFields.any { it in required }
        val hasInvalidType = invalidTypeFields.any { it in required && it !in matchingByField }

        if (input.cancelled) {
            return AgentGoalVerdict(
                verdict = AgentGoalVerdictKind.STOPPED,
                satisfiedFields = satisfied,
                missingFields = missing,
                evidenceIds = usedIds,
                reason = "cancelled",
                nextAllowed = "none"
            )
        }
        if (input.pendingSteer || !input.identityCurrent || !input.goalCurrent) {
            val reason = when {
                input.pendingSteer -> "pending_steer"
                !input.identityCurrent -> "stale_identity"
                else -> "stale_goal_version"
            }
            return AgentGoalVerdict(
                verdict = AgentGoalVerdictKind.REPLAN,
                satisfiedFields = satisfied,
                missingFields = missing,
                evidenceIds = usedIds,
                reason = reason,
                nextAllowed = "claim_steer_or_abort"
            )
        }
        if (input.unknownEffect) {
            return AgentGoalVerdict(
                verdict = AgentGoalVerdictKind.NEEDS_REVIEW,
                satisfiedFields = satisfied,
                missingFields = missing,
                evidenceIds = usedIds,
                reason = "unknown_side_effect",
                nextAllowed = "verify_receipt_or_user_review"
            )
        }
        if (hasConflict) {
            return AgentGoalVerdict(
                verdict = AgentGoalVerdictKind.OBSERVE,
                satisfiedFields = satisfied,
                missingFields = (missing + conflictingFields).distinct(),
                evidenceIds = usedIds,
                reason = "conflicting_evidence:${conflictingFields.joinToString(",")}",
                nextAllowed = "reobserve_and_resolve_conflict"
            )
        }
        if (hasInvalidType) {
            return AgentGoalVerdict(
                verdict = AgentGoalVerdictKind.UNVERIFIED,
                satisfiedFields = satisfied,
                missingFields = missing,
                evidenceIds = usedIds,
                reason = "invalid_field_type:${invalidTypeFields.joinToString(",")}",
                nextAllowed = "reobserve_typed_value"
            )
        }
        if (required.isNotEmpty() &&
            missing.isEmpty() &&
            input.proofFresh &&
            input.scopeMatches
        ) {
            return AgentGoalVerdict(
                verdict = AgentGoalVerdictKind.VERIFIED,
                satisfiedFields = satisfied,
                missingFields = emptyList(),
                evidenceIds = usedIds,
                reason = "all_required_fields_verified",
                nextAllowed = "commit_success"
            )
        }
        if (input.canObserveOnCurrentPage) {
            return AgentGoalVerdict(
                verdict = AgentGoalVerdictKind.OBSERVE,
                satisfiedFields = satisfied,
                missingFields = missing,
                evidenceIds = usedIds,
                reason = "missing_fields_observable:${missing.joinToString(",")}",
                nextAllowed = "observe_current_page"
            )
        }
        if (input.windowValidAndAltPathAvailable) {
            return AgentGoalVerdict(
                verdict = AgentGoalVerdictKind.REPLAN,
                satisfiedFields = satisfied,
                missingFields = missing,
                evidenceIds = usedIds,
                reason = input.fallbackReason.ifBlank { "alt_path_available" },
                nextAllowed = "replan_remaining"
            )
        }
        if (input.remainingBudgetAllowsEscalate && !input.alreadyEscalated) {
            return AgentGoalVerdict(
                verdict = AgentGoalVerdictKind.ESCALATE,
                satisfiedFields = satisfied,
                missingFields = missing,
                evidenceIds = usedIds,
                reason = input.fallbackReason.ifBlank { "missing_goal_evidence" },
                nextAllowed = "escalate_l3"
            )
        }
        if (input.materiallyAmbiguous) {
            return AgentGoalVerdict(
                verdict = AgentGoalVerdictKind.ASK,
                satisfiedFields = satisfied,
                missingFields = missing,
                evidenceIds = usedIds,
                reason = "materially_ambiguous",
                nextAllowed = "ask_user"
            )
        }
        return AgentGoalVerdict(
            verdict = AgentGoalVerdictKind.UNVERIFIED,
            satisfiedFields = satisfied,
            missingFields = missing,
            evidenceIds = usedIds,
            reason = input.fallbackReason.ifBlank { "missing_goal_evidence:${missing.joinToString(",")}" },
            nextAllowed = "report_partial"
        )
    }

    private fun isValidFieldValue(field: String, value: String): Boolean {
        if (field in BOOLEAN_FIELDS) {
            val norm = value.trim().lowercase()
            return norm == "true" || norm == "false"
        }
        return value.isNotBlank()
    }

    private fun normalizeTypedValue(field: String, value: String): String {
        val trimmed = value.trim()
        return if (field in BOOLEAN_FIELDS) trimmed.lowercase() else trimmed
    }
}
