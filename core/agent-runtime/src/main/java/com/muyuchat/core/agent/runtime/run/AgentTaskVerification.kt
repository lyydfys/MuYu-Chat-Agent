package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentToolResult
import com.muyuchat.core.agent.contract.AgentToolResultStatus
import com.muyuchat.core.agent.runtime.AgentJsonParseResult
import com.muyuchat.core.agent.runtime.AgentJsonValue
import com.muyuchat.core.agent.runtime.StrictJsonCodec
import com.muyuchat.core.agent.runtime.protocol.StrictAgentJsonCodec

/** Three-tier (plus explicit hold/user/review/unknown) verification outcome for tool results. */
enum class AgentTaskVerificationStatus {
    VERIFIED,
    PARTIALLY_VERIFIED,
    UNSATISFIED,
    NEEDS_REVIEW,
    NEEDS_USER,
    FAILED,
    UNKNOWN_SIDE_EFFECT
}

/** Structured evidence produced when evaluating whether a tool result genuinely satisfied its goal. */
data class AgentTaskVerificationEvidence(
    val status: AgentTaskVerificationStatus,
    val reasonCode: String,
    val safeMessage: String,
    val toolStatus: AgentToolResultStatus,
    val deviceActionVerified: Boolean,
    val guiOutcomeName: String? = null,
    val pageSignature: String? = null,
    val hostsTasks: Boolean? = null,
    val evidenceIndices: List<Int> = emptyList(),
    val possibleSideEffects: Boolean = false
)

/**
 * Post-dispatch verification report combining the strict evidence classification with caller-facing
 * loop control flags.
 */
data class AgentTaskVerificationReport(
    val toolKey: String,
    val expectedOutcome: String?,
    val status: AgentTaskVerificationStatus,
    val evidence: AgentTaskVerificationEvidence,
    val requiresObservation: Boolean = false,
    val requiresReplan: Boolean = false,
    val requiresUserAction: Boolean = false,
    val canClaimCompleted: Boolean = status == AgentTaskVerificationStatus.VERIFIED
)

/** Parsed fields extracted strictly from either an enveloped (`data.*`) or flat tool `dataJson`. */
internal data class ParsedToolDataEnvelope(
    val rawGuiOutcome: String?,
    val guiOutcome: GuiOutcomeKind?,
    val pageSignature: String?,
    val hostsTasks: Boolean?,
    val requiresObservation: Boolean,
    val foregroundMatched: Boolean?,
    val rootOk: Boolean?,
    val dataOk: Boolean?,
    val possibleSideEffects: Boolean?,
    val evidenceIndices: List<Int>,
    val reason: String?
)

/**
 * Strictly parses optional structured metadata from [dataJson], supporting both:
 * - wrapped envelopes (`{ "schemaVersion": 1, "ok": ..., "data": { "guiOutcome": ... } }`), and
 * - flat payloads (`{ "guiOutcome": ..., "pageSignature": ... }`).
 *
 * Uses [StrictJsonCodec] exclusively (no regex or substring sniffing).
 */
internal fun parseToolDataEnvelope(
    dataJson: String?,
    codec: StrictJsonCodec
): ParsedToolDataEnvelope? {
    if (dataJson.isNullOrBlank()) return null
    val parsed = codec.parse(dataJson) as? AgentJsonParseResult.Parsed ?: return null
    val root = parsed.value as? AgentJsonValue.Obj ?: return null
    val rootFields = root.fields.toMap()
    val dataFields = (rootFields["data"] as? AgentJsonValue.Obj)?.fields?.toMap()

    fun stringField(name: String): String? =
        (dataFields?.get(name) as? AgentJsonValue.Str)?.value
            ?: (rootFields[name] as? AgentJsonValue.Str)?.value

    fun boolField(name: String): Boolean? =
        (dataFields?.get(name) as? AgentJsonValue.Bool)?.value
            ?: (rootFields[name] as? AgentJsonValue.Bool)?.value

    val rawOutcome = stringField("guiOutcome")?.trim()?.takeIf { it.isNotEmpty() }
    val guiOutcome = rawOutcome?.let { raw ->
        GuiOutcomeKind.entries.firstOrNull { it.name == raw }
    }
    val pageSignature = stringField("pageSignature")?.trim()?.takeIf { it.isNotEmpty() }
    val rawIndices = (dataFields?.get("evidenceIndices") as? AgentJsonValue.Arr)
        ?: (rootFields["evidenceIndices"] as? AgentJsonValue.Arr)
    val evidenceIndices = rawIndices?.items
        ?.mapNotNull { (it as? AgentJsonValue.Num)?.literal?.toIntOrNull() }
        .orEmpty()

    return ParsedToolDataEnvelope(
        rawGuiOutcome = rawOutcome,
        guiOutcome = guiOutcome,
        pageSignature = pageSignature,
        hostsTasks = boolField("hostsTasks"),
        requiresObservation = boolField("requiresObservation") == true,
        foregroundMatched = boolField("foregroundMatched"),
        rootOk = (rootFields["ok"] as? AgentJsonValue.Bool)?.value,
        dataOk = (dataFields?.get("ok") as? AgentJsonValue.Bool)?.value,
        possibleSideEffects = boolField("possibleSideEffects"),
        evidenceIndices = evidenceIndices,
        reason = stringField("reason")?.trim()?.takeIf { it.isNotEmpty() }
    )
}

/**
 * Pure fail-closed classifier ensuring `AgentToolResultStatus.SUCCEEDED` is never blindly mapped
 * to [AgentTaskVerificationStatus.VERIFIED] when device/GUI evidence contradicts completion.
 */
object AgentTaskVerificationEvaluator {

    const val EXPECTED_TARGET_APP_FOREGROUND: String = "target_app_foreground"
    const val EXPECTED_VIRTUAL_SCREEN_OPENED: String = "virtual_screen_opened"

    fun evaluateToolOutcome(
        toolKey: String,
        result: AgentToolResult,
        expectedOutcome: String? = null,
        requireForegroundMatch: Boolean = false,
        codec: StrictJsonCodec = StrictAgentJsonCodec()
    ): AgentTaskVerificationEvidence {
        val env = parseToolDataEnvelope(result.dataJson, codec)
        val sideEffects = result.possibleSideEffects ||
            env?.possibleSideEffects == true ||
            result.status == AgentToolResultStatus.UNKNOWN ||
            env?.guiOutcome == GuiOutcomeKind.UNKNOWN_SIDE_EFFECT
        val baseMessage = (env?.reason ?: result.summary)
            .trim()
            .take(MAX_MESSAGE_CHARS)
            .ifBlank { "Tool verification outcome for $toolKey." }

        fun evidence(
            status: AgentTaskVerificationStatus,
            reasonCode: String,
            safeMessage: String = baseMessage,
            deviceActionVerified: Boolean = false,
            possibleSideEffects: Boolean = sideEffects
        ): AgentTaskVerificationEvidence = AgentTaskVerificationEvidence(
            status = status,
            reasonCode = reasonCode,
            safeMessage = safeMessage,
            toolStatus = result.status,
            deviceActionVerified = deviceActionVerified,
            guiOutcomeName = env?.rawGuiOutcome,
            pageSignature = env?.pageSignature,
            hostsTasks = env?.hostsTasks,
            evidenceIndices = env?.evidenceIndices.orEmpty(),
            possibleSideEffects = possibleSideEffects
        )

        if (env?.hostsTasks == false) {
            return evidence(
                status = AgentTaskVerificationStatus.UNSATISFIED,
                reasonCode = "virtual_screen_cannot_host_tasks",
                safeMessage = env.reason ?: "Virtual screen cannot host application tasks."
            )
        }
        if (result.status == AgentToolResultStatus.UNKNOWN ||
            env?.guiOutcome == GuiOutcomeKind.UNKNOWN_SIDE_EFFECT
        ) {
            return evidence(
                status = AgentTaskVerificationStatus.UNKNOWN_SIDE_EFFECT,
                reasonCode = if (env?.guiOutcome == GuiOutcomeKind.UNKNOWN_SIDE_EFFECT) {
                    "gui_unknown_side_effect"
                } else {
                    "tool_result_unknown"
                },
                possibleSideEffects = true
            )
        }
        if (env?.guiOutcome == GuiOutcomeKind.TAKEOVER_REQUIRED) {
            return evidence(
                status = AgentTaskVerificationStatus.NEEDS_USER,
                reasonCode = "takeover_required"
            )
        }
        if (env?.guiOutcome == GuiOutcomeKind.TARGET_AMBIGUOUS) {
            return evidence(
                status = AgentTaskVerificationStatus.NEEDS_USER,
                reasonCode = "target_ambiguous"
            )
        }
        if (result.status != AgentToolResultStatus.SUCCEEDED) {
            val code = result.errorCode?.lowercase()
                ?.takeIf { it.isNotBlank() }
                ?: "tool_${result.status.name.lowercase()}"
            return evidence(
                status = AgentTaskVerificationStatus.FAILED,
                reasonCode = code
            )
        }
        if (env?.dataOk == false || env?.rootOk == false) {
            return evidence(
                status = AgentTaskVerificationStatus.UNSATISFIED,
                reasonCode = "payload_not_ok"
            )
        }
        when (env?.guiOutcome) {
            GuiOutcomeKind.UNSATISFIED -> return evidence(
                status = AgentTaskVerificationStatus.UNSATISFIED,
                reasonCode = "gui_unsatisfied"
            )
            GuiOutcomeKind.STALE_SCREEN -> return evidence(
                status = AgentTaskVerificationStatus.UNSATISFIED,
                reasonCode = "stale_screen"
            )
            GuiOutcomeKind.NO_PROGRESS -> return evidence(
                status = AgentTaskVerificationStatus.UNSATISFIED,
                reasonCode = "no_progress"
            )
            GuiOutcomeKind.LOOP_DETECTED -> return evidence(
                status = AgentTaskVerificationStatus.UNSATISFIED,
                reasonCode = "loop_detected"
            )
            GuiOutcomeKind.REPLAN_REQUIRED -> return evidence(
                status = AgentTaskVerificationStatus.PARTIALLY_VERIFIED,
                reasonCode = "replan_required"
            )
            GuiOutcomeKind.SATISFIED,
            GuiOutcomeKind.TARGET_AMBIGUOUS,
            GuiOutcomeKind.TAKEOVER_REQUIRED,
            GuiOutcomeKind.UNKNOWN_SIDE_EFFECT,
            null -> Unit
        }
        if (env?.rawGuiOutcome != null && env.guiOutcome == null) {
            return evidence(
                status = AgentTaskVerificationStatus.NEEDS_REVIEW,
                reasonCode = "unknown_gui_outcome"
            )
        }
        if (env?.requiresObservation == true) {
            return evidence(
                status = AgentTaskVerificationStatus.PARTIALLY_VERIFIED,
                reasonCode = "requires_observation"
            )
        }
        if (requireForegroundMatch && env?.foregroundMatched == false) {
            return evidence(
                status = AgentTaskVerificationStatus.UNSATISFIED,
                reasonCode = "foreground_mismatch"
            )
        }
        val normalizedExpected = expectedOutcome?.trim()?.lowercase()
        val expectsDeviceVerification =
            normalizedExpected == EXPECTED_TARGET_APP_FOREGROUND ||
                normalizedExpected == EXPECTED_VIRTUAL_SCREEN_OPENED
        if (expectsDeviceVerification && env?.guiOutcome != GuiOutcomeKind.SATISFIED) {
            return evidence(
                status = AgentTaskVerificationStatus.PARTIALLY_VERIFIED,
                reasonCode = "expected_outcome_unverified"
            )
        }
        if (requireForegroundMatch &&
            env?.foregroundMatched != true &&
            env?.guiOutcome != GuiOutcomeKind.SATISFIED
        ) {
            return evidence(
                status = AgentTaskVerificationStatus.PARTIALLY_VERIFIED,
                reasonCode = "foreground_unverified"
            )
        }
        val verifiedDeviceAction = env?.guiOutcome == GuiOutcomeKind.SATISFIED
        val normalizedTool = toolKey.lowercase()
        val isGuiTool = normalizedTool.startsWith("device.screen") ||
            normalizedTool.startsWith("device.virtual_screen")
        if (isGuiTool && !verifiedDeviceAction && sideEffects) {
            return evidence(
                status = AgentTaskVerificationStatus.PARTIALLY_VERIFIED,
                reasonCode = "gui_side_effect_unverified"
            )
        }
        return evidence(
            status = AgentTaskVerificationStatus.VERIFIED,
            reasonCode = if (verifiedDeviceAction) "gui_satisfied" else "tool_succeeded",
            deviceActionVerified = verifiedDeviceAction
        )
    }

    fun report(
        toolKey: String,
        result: AgentToolResult,
        expectedOutcome: String? = null,
        requireForegroundMatch: Boolean = false,
        codec: StrictJsonCodec = StrictAgentJsonCodec()
    ): AgentTaskVerificationReport {
        val evidence = evaluateToolOutcome(
            toolKey = toolKey,
            result = result,
            expectedOutcome = expectedOutcome,
            requireForegroundMatch = requireForegroundMatch,
            codec = codec
        )
        val outcomeName = evidence.guiOutcomeName
        val requiresObservation =
            evidence.status == AgentTaskVerificationStatus.PARTIALLY_VERIFIED ||
                evidence.reasonCode == "requires_observation" ||
                evidence.reasonCode == "stale_screen"
        val requiresReplan =
            outcomeName == GuiOutcomeKind.REPLAN_REQUIRED.name ||
                outcomeName == GuiOutcomeKind.NO_PROGRESS.name ||
                outcomeName == GuiOutcomeKind.LOOP_DETECTED.name ||
                outcomeName == GuiOutcomeKind.STALE_SCREEN.name ||
                evidence.status == AgentTaskVerificationStatus.UNSATISFIED
        val requiresUserAction =
            evidence.status == AgentTaskVerificationStatus.NEEDS_USER ||
                evidence.status == AgentTaskVerificationStatus.NEEDS_REVIEW ||
                evidence.status == AgentTaskVerificationStatus.UNKNOWN_SIDE_EFFECT
        return AgentTaskVerificationReport(
            toolKey = toolKey,
            expectedOutcome = expectedOutcome,
            status = evidence.status,
            evidence = evidence,
            requiresObservation = requiresObservation,
            requiresReplan = requiresReplan,
            requiresUserAction = requiresUserAction,
            canClaimCompleted = evidence.status == AgentTaskVerificationStatus.VERIFIED
        )
    }

    private const val MAX_MESSAGE_CHARS: Int = 400
}
