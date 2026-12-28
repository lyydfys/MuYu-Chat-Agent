package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentError
import com.muyuchat.core.agent.contract.AgentErrorCategory
import com.muyuchat.core.agent.contract.AgentErrorCodes
import com.muyuchat.core.agent.contract.AgentGoalVerdict
import com.muyuchat.core.agent.contract.AgentGoalVerdictKind
import com.muyuchat.core.agent.contract.AgentRetryability
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentTask
import com.muyuchat.core.agent.contract.AgentToolResultStatus
import com.muyuchat.core.agent.runtime.AgentControlMessage
import com.muyuchat.core.agent.runtime.AgentJsonValue
import com.muyuchat.core.agent.runtime.AgentTranscriptEntry
import com.muyuchat.core.agent.runtime.StrictJsonCodec
import com.muyuchat.core.agent.runtime.protocol.AgentJsonValues
import kotlinx.coroutines.CancellationException

/** Machine-readable protocol-error code emitted when an L3 Final lacks required goal evidence. */
internal const val GOAL_EVIDENCE_MISSING_ERROR_CODE: String = "GOAL_EVIDENCE_MISSING"

/** Immutable input handed to [AgentFinalGoalVerifier] before any L3 Final turn may succeed. */
data class AgentFinalGoalCheckInput(
    val run: AgentRun,
    val task: AgentTask,
    val entries: List<AgentTranscriptEntry>,
    val handoff: AgentExecutionHandoff?,
    val finalMessage: AgentControlMessage.Final,
    val visibleText: String,
    val hasPendingSteer: Boolean,
    val goalVersion: Int
)

/** Optional seam allowing composition roots to verify L3 Final claims via [AgentGoalCompletionJudge]. */
fun interface AgentFinalGoalVerifier {
    fun verify(input: AgentFinalGoalCheckInput): AgentGoalVerdict?
}

/**
 * Pure L3 Final-turn goal gate preventing unverified plain-text claims from completing as SUCCEEDED.
 *
 * - Delegates to [verifier] when injected (catching non-cancellation failures fail-closed).
 * - Otherwise, when [handoff] is present and signals an unverified/escalated action or prior side
 *   effects with no new `SUCCEEDED` [AgentTranscriptEntry.ToolResult] appended after the handoff,
 *   returns [AgentGoalVerdictKind.UNVERIFIED] instead of silently succeeding.
 * - Pure conversational QA (`verifier == null && handoff == null`) returns `null` (allowed).
 */
internal object AgentLoopFinalGoalGate {

    private val ESCALATED_ACTION_MARKERS = listOf(
        "missing_goal_evidence",
        "target_not_found",
        "target_content_not_found",
        "unsatisfied",
        "incomplete",
        "no_progress",
        "loop_detected",
        "scroll_failed",
        "scroll_not_available",
        "repeated_failure",
        "app_not_found",
        "missing_observation",
        "missing_screen",
        "missing_battery_screen",
        "step_budget_exhausted",
        "gui_plan_unavailable",
        "gui_plan_rejected",
        "continuation_",
        "unverified",
        "not_verified",
        "verification_failed",
        "unknown_effect",
        "wrong_extraction_kind",
        "battery_ranking_unreadable",
        "virtual_screen_dimensions_unknown"
    )

    private val FAILING_GUI_OUTCOMES = setOf(
        GuiOutcomeKind.UNSATISFIED.name,
        GuiOutcomeKind.NO_PROGRESS.name,
        GuiOutcomeKind.TARGET_AMBIGUOUS.name,
        GuiOutcomeKind.STALE_SCREEN.name,
        GuiOutcomeKind.LOOP_DETECTED.name,
        GuiOutcomeKind.UNKNOWN_SIDE_EFFECT.name,
        GuiOutcomeKind.REPLAN_REQUIRED.name,
        GuiOutcomeKind.TAKEOVER_REQUIRED.name
    )

    fun evaluate(
        input: AgentFinalGoalCheckInput,
        verifier: AgentFinalGoalVerifier?
    ): AgentGoalVerdict? {
        if (verifier != null) {
            return try {
                verifier.verify(input)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                AgentGoalVerdict(
                    verdict = AgentGoalVerdictKind.NEEDS_REVIEW,
                    satisfiedFields = emptyList(),
                    missingFields = emptyList(),
                    evidenceIds = emptyList(),
                    reason = "goal_verifier_failed:${failure.javaClass.simpleName}",
                    nextAllowed = "user_review"
                )
            }
        }
        val handoff = input.handoff ?: return null
        if (!requiresPostHandoffEvidence(handoff)) return null
        if (hasNewSucceededToolResultAfterHandoff(input.entries, handoff)) return null
        val reasonSuffix = handoff.reason.trim().ifBlank {
            if (handoff.hadSideEffects) "side_effects_unverified" else "escalated_action_unverified"
        }
        val missingSource = handoff.reason.takeIf { it.contains("missing_goal_evidence:") }
            ?: handoff.failureReason
            ?: handoff.reason
        return AgentGoalVerdict(
            verdict = AgentGoalVerdictKind.UNVERIFIED,
            satisfiedFields = emptyList(),
            missingFields = extractMissingFieldsFromReason(missingSource),
            evidenceIds = emptyList(),
            reason = "unverified_after_handoff:${reasonSuffix.take(120)}",
            nextAllowed = "call_tool_or_report_unverified"
        )
    }

    internal fun buildRepairHintJson(codec: StrictJsonCodec, verdict: AgentGoalVerdict): String =
        codec.write(
            AgentJsonValues.canonical(
                AgentJsonValues.obj(
                    "errorCode" to AgentJsonValues.str(GOAL_EVIDENCE_MISSING_ERROR_CODE),
                    "verdict" to AgentJsonValues.str(verdict.verdict.name),
                    "missingFields" to AgentJsonValues.arr(
                        verdict.missingFields.map { AgentJsonValues.str(it) }
                    ),
                    "reason" to AgentJsonValues.str(verdict.reason.take(240)),
                    "nextAllowed" to AgentJsonValues.str(verdict.nextAllowed.take(120))
                )
            )
        )

    internal fun buildUnverifiedError(
        run: AgentRun,
        verdict: AgentGoalVerdict,
        handoff: AgentExecutionHandoff?
    ): AgentError {
        val code = if (verdict.reason == "unknown_side_effect") {
            AgentErrorCodes.TOOL_RESULT_UNKNOWN
        } else {
            AgentErrorCodes.INTERNAL_INVARIANT
        }
        val missingPart = if (verdict.missingFields.isNotEmpty()) {
            "缺少验证字段：${verdict.missingFields.joinToString(", ")}。"
        } else {
            ""
        }
        val reasonPart = verdict.reason.trim().ifBlank { verdict.verdict.name }
        val message = "任务结果尚未通过验证，未标记为完成（$reasonPart）。$missingPart"
            .trim()
            .take(400)
        return AgentError(
            code = code,
            category = if (code == AgentErrorCodes.TOOL_RESULT_UNKNOWN) {
                AgentErrorCategory.TOOL
            } else {
                AgentErrorCategory.INTERNAL
            },
            retryability = AgentRetryability.AFTER_USER_ACTION,
            safeMessage = message,
            correlationId = run.runId,
            causeRef = "goal_${verdict.verdict.name.lowercase()}",
            possibleSideEffects = handoff?.hadSideEffects == true || verdict.reason == "unknown_side_effect"
        )
    }

    internal fun buildAskQuestion(verdict: AgentGoalVerdict): String {
        val reason = verdict.reason.trim().ifBlank { "需要更多信息以继续执行。" }
        val missingPart = if (verdict.missingFields.isNotEmpty()) {
            "（待确认：${verdict.missingFields.joinToString(", ")}）"
        } else {
            ""
        }
        return "$reason$missingPart".take(400)
    }

    private fun requiresPostHandoffEvidence(handoff: AgentExecutionHandoff): Boolean {
        if (handoff.hadSideEffects) return true
        val reasonLower = handoff.reason.lowercase()
        val failureLower = handoff.failureReason?.lowercase().orEmpty()
        return ESCALATED_ACTION_MARKERS.any { marker ->
            reasonLower.contains(marker) || failureLower.contains(marker)
        }
    }

    private fun hasNewSucceededToolResultAfterHandoff(
        entries: List<AgentTranscriptEntry>,
        handoff: AgentExecutionHandoff
    ): Boolean {
        if (entries.size <= handoff.entries.size) return false
        val priorInvocationIds = handoff.entries
            .filterIsInstance<AgentTranscriptEntry.ToolResult>()
            .mapTo(HashSet()) { it.invocationId }
        return entries.subList(handoff.entries.size, entries.size).any { entry ->
            entry is AgentTranscriptEntry.ToolResult &&
                entry.invocationId !in priorInvocationIds &&
                isSucceededToolResult(entry)
        }
    }

    private fun isSucceededToolResult(entry: AgentTranscriptEntry.ToolResult): Boolean {
        val fields = unwrapObservation(entry.result)
        val status = (fields["status"] as? AgentJsonValue.Str)?.value?.uppercase()
        if (status != AgentToolResultStatus.SUCCEEDED.name) return false
        val ok = (fields["ok"] as? AgentJsonValue.Bool)?.value
        if (ok == false) return false
        val errorCode = (fields["errorCode"] as? AgentJsonValue.Str)?.value
        if (!errorCode.isNullOrBlank()) return false
        val dataObj = (fields["data"] as? AgentJsonValue.Obj)?.fields?.toMap() ?: fields
        val guiOutcome = (dataObj["guiOutcome"] as? AgentJsonValue.Str)?.value?.uppercase()
        if (guiOutcome != null && guiOutcome in FAILING_GUI_OUTCOMES) return false
        return true
    }

    private fun unwrapObservation(value: AgentJsonValue): Map<String, AgentJsonValue> {
        val obj = value as? AgentJsonValue.Obj ?: return emptyMap()
        val fields = obj.fields.toMap()
        val nested = fields["result"] as? AgentJsonValue.Obj
        return nested?.fields?.toMap() ?: fields
    }

    private fun extractMissingFieldsFromReason(reason: String): List<String> {
        val prefix = "missing_goal_evidence:"
        val idx = reason.indexOf(prefix)
        if (idx < 0) return emptyList()
        return reason.substring(idx + prefix.length)
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }
}

/**
 * Evaluates protocol fallback completion strictly through the L3 goal gate.
 * Skipped whenever [handoff] is non-null or [AgentPromptedLoopCoordinator.finalGoalVerifier]
 * returns a non-null non-VERIFIED verdict.
 */
internal fun AgentPromptedLoopCoordinator.guardedProtocolFallbackCompletion(
    run: AgentRun,
    task: AgentTask,
    entries: List<AgentTranscriptEntry>,
    transcript: AgentLoopTranscript,
    visibleText: String,
    handoff: AgentExecutionHandoff?,
    interjections: LoopInterjectionTracker
): AgentLoopResult.Completed? {
    if (handoff != null) return null
    val candidate = protocolFallbackCompletion(run, transcript, visibleText) ?: return null
    val verifier = finalGoalVerifier ?: return candidate
    val verdict = AgentLoopFinalGoalGate.evaluate(
        input = AgentFinalGoalCheckInput(
            run = run,
            task = task,
            entries = entries,
            handoff = null,
            finalMessage = AgentControlMessage.Final(text = candidate.finalText, artifactIds = emptyList()),
            visibleText = visibleText,
            hasPendingSteer = interjectionQueues.pendingCount(run.runId) > 0,
            goalVersion = interjections.currentGoalVersion()
        ),
        verifier = verifier
    )
    return if (verdict == null || verdict.canClaimCompleted) candidate else null
}
