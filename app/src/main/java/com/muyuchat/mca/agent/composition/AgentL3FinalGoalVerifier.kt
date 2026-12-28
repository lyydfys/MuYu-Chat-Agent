package com.muyuchat.mca.agent.composition

import com.muyuchat.core.agent.contract.AgentToolResultStatus
import com.muyuchat.core.agent.runtime.AgentJsonValue
import com.muyuchat.core.agent.runtime.AgentTranscriptEntry
import com.muyuchat.core.agent.runtime.run.AgentFinalGoalCheckInput
import com.muyuchat.core.agent.runtime.run.AgentFinalGoalVerifier
import com.muyuchat.mca.agent.gui.AgentGoalEvidenceVerifier
import com.muyuchat.mca.agent.gui.ToolResultEvidenceItem
import com.muyuchat.mca.agent.projection.stripChatHistorySeedHint

/**
 * Production L3 completion gate wiring [AgentGoalEvidenceVerifier.evaluateL3Final] into
 * `AgentPromptedLoopCoordinator` so plain-text model outputs cannot fabricate `SUCCEEDED` runs
 * without matching trusted tool evidence (Agent 3.0 R03 / ISS-V3-11).
 */
internal object AgentL3FinalGoalVerifier : AgentFinalGoalVerifier {

    private const val MAX_COMBINED_EVIDENCE_CHARS = 4_000

    override fun verify(input: AgentFinalGoalCheckInput) = run {
        val cleanGoal = stripChatHistorySeedHint(input.task.goal)
        val handoff = input.handoff
        val handoffCount = handoff?.entries?.size ?: 0
        val seenHandoffInvocations = handoff?.entries
            ?.filterIsInstance<AgentTranscriptEntry.ToolResult>()
            ?.mapTo(HashSet()) { it.invocationId }
            ?: emptySet()

        val items = ArrayList<ToolResultEvidenceItem>()
        var hasNewSucceededTool = false
        input.entries.forEachIndexed { idx, entry ->
            if (entry !is AgentTranscriptEntry.ToolResult) return@forEachIndexed
            val payload = unwrapResultObject(entry.result)
            val status = stringField(payload, "status").orEmpty()
            val errorCode = stringField(payload, "errorCode").orEmpty()
            val ok = boolField(payload, "ok")
            val effectiveStatus = if (status.equals(AgentToolResultStatus.SUCCEEDED.name, ignoreCase = true) &&
                ok != false && errorCode.isBlank()
            ) {
                AgentToolResultStatus.SUCCEEDED.name
            } else {
                status.ifBlank { AgentToolResultStatus.FAILED.name }
            }
            val evidenceText = buildEvidenceSummary(payload)
            if (effectiveStatus == AgentToolResultStatus.SUCCEEDED.name &&
                handoff != null &&
                idx >= handoffCount &&
                entry.invocationId !in seenHandoffInvocations
            ) {
                hasNewSucceededTool = true
            }
            items += ToolResultEvidenceItem(
                toolKey = entry.toolKey,
                status = effectiveStatus,
                summary = evidenceText,
                invocationId = entry.invocationId
            )
        }

        AgentGoalEvidenceVerifier.evaluateL3Final(
            goalText = cleanGoal,
            goalVersion = input.goalVersion,
            finalText = input.finalMessage.text,
            toolEvidenceSummaries = items,
            hasHandoff = handoff != null,
            handoffHadSideEffects = handoff?.hadSideEffects == true,
            handoffReason = handoff?.failureReason ?: handoff?.reason,
            hasNewSucceededToolSinceHandoff = hasNewSucceededTool,
            hasPendingSteer = input.hasPendingSteer
        )
    }

    private fun unwrapResultObject(value: AgentJsonValue): AgentJsonValue.Obj? {
        val obj = value as? AgentJsonValue.Obj ?: return null
        val nested = obj.fields.firstOrNull { it.first == "result" }?.second as? AgentJsonValue.Obj
        return if (nested != null && obj.fields.none { it.first == "status" }) nested else obj
    }

    private fun buildEvidenceSummary(payload: AgentJsonValue.Obj?): String {
        if (payload == null) return ""
        val parts = ArrayList<String>(4)
        stringField(payload, "summary")?.trim()?.takeIf { it.isNotEmpty() }?.let { parts += it }
        val dataObj = payload.fields.firstOrNull { it.first == "data" }?.second
        when (dataObj) {
            is AgentJsonValue.Obj -> {
                stringField(dataObj, "text")?.trim()?.takeIf { it.isNotEmpty() }?.let { parts += it }
                stringField(dataObj, "content")?.trim()?.takeIf { it.isNotEmpty() }?.let { parts += it }
                if (parts.size <= 1) {
                    val flat = dataObj.fields
                        .filter { it.first != "nodes" && it.first != "rawNodes" }
                        .joinToString("; ") { (k, v) -> "$k=${renderCompact(v)}" }
                    if (flat.isNotEmpty()) parts += flat
                }
            }
            is AgentJsonValue.Str -> dataObj.value.trim().takeIf { it.isNotEmpty() }?.let { parts += it }
            else -> Unit
        }
        stringField(payload, "dataText")?.trim()?.takeIf { it.isNotEmpty() }?.let { parts += it }
        return parts.joinToString("\n").take(MAX_COMBINED_EVIDENCE_CHARS)
    }

    private fun renderCompact(value: AgentJsonValue): String = when (value) {
        is AgentJsonValue.Str -> value.value.take(160)
        is AgentJsonValue.Num -> value.literal
        is AgentJsonValue.Bool -> value.value.toString()
        AgentJsonValue.Null -> "null"
        is AgentJsonValue.Arr -> "[${value.items.size}]"
        is AgentJsonValue.Obj -> "{${value.fields.size}}"
    }

    private fun stringField(obj: AgentJsonValue.Obj?, key: String): String? =
        (obj?.fields?.firstOrNull { it.first == key }?.second as? AgentJsonValue.Str)?.value

    private fun boolField(obj: AgentJsonValue.Obj?, key: String): Boolean? =
        (obj?.fields?.firstOrNull { it.first == key }?.second as? AgentJsonValue.Bool)?.value
}
