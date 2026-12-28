package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentJournal
import com.muyuchat.core.agent.contract.AgentModelBinding
import com.muyuchat.core.agent.contract.AgentModelProgressSink
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentSpentBudget
import com.muyuchat.core.agent.contract.AgentTask
import com.muyuchat.core.agent.contract.AgentToolCatalog
import com.muyuchat.core.agent.contract.AgentToolDescriptor
import com.muyuchat.core.agent.runtime.AgentJsonValue
import com.muyuchat.core.agent.runtime.AgentToolSchemaValidator
import com.muyuchat.core.agent.runtime.AgentTranscriptEntry
import com.muyuchat.core.agent.runtime.StrictJsonCodec
import com.muyuchat.core.agent.runtime.journal.AgentToolInvocationLedger

/**
 * Execution context passed to an optional L0/L1/L2 direct-execution hook before any model request
 * or full tool-system prompt construction on a fresh run.
 */
data class AgentDirectExecutionContext(
    val run: AgentRun,
    val task: AgentTask,
    val catalog: AgentToolCatalog,
    val spent: AgentSpentBudget,
    val resume: AgentLoopResume?,
    val progress: AgentModelProgressSink,
    val emitEvent: suspend (AgentRun, String, String?, String?) -> AgentRun,
    val toolLedger: AgentToolInvocationLedger,
    val commandHook: AgentFrozenCommandHook,
    val budgetPolicy: AgentBudgetPolicy,
    val schemaValidator: AgentToolSchemaValidator,
    val ids: AgentIdGenerator,
    val clock: AgentMonotonicClock,
    val wallClockMillis: () -> Long,
    val deviceResourceKeys: AgentDeviceResourceKeyResolver,
    val codec: StrictJsonCodec,
    val journal: AgentJournal,
    val interjectionQueues: AgentInterjectionQueues = AgentInterjectionQueues.global,
    val guiGuard: AgentLoopGuiGuard = AgentLoopGuiGuard(codec),
    val dispatchGuard: AgentUnifiedDispatchGuard = AgentUnifiedDispatchGuard(interjectionQueues, guiGuard, codec)
)

/**
 * Durable execution state handed from an L1/L2 direct-execution path into the general L3 model
 * loop when actions, events, or budget changes already occurred. Passing this prevents stale
 * `revision` / `lastSequence` conflicts, budget resets, lost interjections, and repeated actions.
 */
data class AgentExecutionHandoff(
    val run: AgentRun,
    val spent: AgentSpentBudget,
    val entries: List<AgentTranscriptEntry>,
    val nextStepIndex: Int,
    val repairsUsed: Int = 0,
    val reason: String,
    val verifiedSubGoalIds: List<String> = emptyList(),
    val executedStepSummaries: List<String> = emptyList(),
    val lastObservationJson: String? = null,
    val hadSideEffects: Boolean = false,
    val chatId: String? = null,
    val pendingInterjections: List<String> = emptyList(),
    val sideEffectEvidence: List<String> = emptyList(),
    val failureReason: String? = null,
    val remainingModelAttempts: Int? = null,
    val remainingToolCalls: Int? = null
) {
    /**
     * Produces a strict, factual, bounded summary of prior L1/L2 execution for the L3 model
     * loop's dynamic prompt suffix so verified steps and mutating actions are never replayed.
     */
    fun formatVerifiedSummaryForModel(maxChars: Int = 1800): String {
        if (maxChars <= 0) return ""
        val lines = ArrayList<String>(10)
        lines += "[EXECUTION_HANDOFF]"
        val safeReason = sanitizeHandoffText(reason, maxLength = 120)
        lines += "reason=$safeReason; nextStepIndex=$nextStepIndex; spentModelAttempts=${spent.modelAttempts}; spentToolCalls=${spent.toolInvocations}"
        failureReason?.takeIf { it.isNotBlank() }?.let { raw ->
            lines += "failureReason=${sanitizeHandoffText(raw, maxLength = 200)}"
        }
        if (verifiedSubGoalIds.isNotEmpty()) {
            val verified = verifiedSubGoalIds
                .take(MAX_HANDOFF_LIST_ITEMS)
                .joinToString(", ") { sanitizeHandoffText(it, maxLength = 80) }
            val extra = if (verifiedSubGoalIds.size > MAX_HANDOFF_LIST_ITEMS) {
                " (+${verifiedSubGoalIds.size - MAX_HANDOFF_LIST_ITEMS} more)"
            } else {
                ""
            }
            lines += "verifiedSubGoals (DO NOT REPLAY): $verified$extra"
        }
        if (hadSideEffects || sideEffectEvidence.isNotEmpty()) {
            lines += "WARNING: hadSideEffects=$hadSideEffects; NEVER repeat mutating actions with unknown or already-applied outcome."
            if (sideEffectEvidence.isNotEmpty()) {
                val evidence = sideEffectEvidence
                    .take(MAX_HANDOFF_LIST_ITEMS)
                    .joinToString("; ") { sanitizeHandoffText(it, maxLength = 120) }
                val extra = if (sideEffectEvidence.size > MAX_HANDOFF_LIST_ITEMS) {
                    " (+${sideEffectEvidence.size - MAX_HANDOFF_LIST_ITEMS} more)"
                } else {
                    ""
                }
                lines += "sideEffectEvidence: $evidence$extra"
            }
        }
        if (remainingModelAttempts != null || remainingToolCalls != null) {
            lines += "remainingBudget: modelAttempts=${remainingModelAttempts ?: "unknown"}, toolCalls=${remainingToolCalls ?: "unknown"}"
        }
        if (executedStepSummaries.isNotEmpty()) {
            val stepItems = executedStepSummaries
                .take(MAX_HANDOFF_STEP_ITEMS)
                .mapIndexed { idx, summary -> "${idx + 1}. ${sanitizeHandoffText(summary, maxLength = 120)}" }
            val extra = if (executedStepSummaries.size > MAX_HANDOFF_STEP_ITEMS) {
                "; (+${executedStepSummaries.size - MAX_HANDOFF_STEP_ITEMS} more)"
            } else {
                ""
            }
            lines += "executedSteps: ${stepItems.joinToString("; ")}$extra"
        }
        if (pendingInterjections.isNotEmpty()) {
            val hints = pendingInterjections
                .take(MAX_HANDOFF_INTERJECTION_HINTS)
                .joinToString(" | ") { sanitizeHandoffText(it, maxLength = 48) }
            val extra = if (pendingInterjections.size > MAX_HANDOFF_INTERJECTION_HINTS) {
                " (+${pendingInterjections.size - MAX_HANDOFF_INTERJECTION_HINTS} more)"
            } else {
                ""
            }
            lines += "pendingInterjections: count=${pendingInterjections.size}; hints=$hints$extra"
        }
        val body = lines.joinToString("\n")
        val observation = lastObservationJson?.takeIf { it.isNotBlank() }?.let { raw ->
            val sanitized = sanitizeHandoffText(raw, maxLength = MAX_HANDOFF_OBSERVATION_CHARS)
            val remainingForObs = maxChars - body.length - OBS_LINE_OVERHEAD
            if (remainingForObs > 16) {
                "lastObservation: ${truncateWithEllipsis(sanitized, remainingForObs)}"
            } else {
                null
            }
        }
        val combined = if (observation != null) "$body\n$observation" else body
        return truncateWithEllipsis(combined, maxChars)
    }

    private companion object {
        const val MAX_HANDOFF_LIST_ITEMS: Int = 12
        const val MAX_HANDOFF_STEP_ITEMS: Int = 10
        const val MAX_HANDOFF_INTERJECTION_HINTS: Int = 5
        const val MAX_HANDOFF_OBSERVATION_CHARS: Int = 600
        const val OBS_LINE_OVERHEAD: Int = "\nlastObservation: ".length
    }
}

private val HANDOFF_BEARER_REGEX = Regex(
    """(?i)\b(authorization["']?\s*[:=]\s*["']?bearer|bearer)\s+[^\s"',;}\]]+"""
)

private val HANDOFF_SECRET_VALUE_REGEX = Regex(
    """(?i)\b(api[_-]?key|access[_-]?token|refresh[_-]?token|token|secret|password|passwd|cookie|session[_-]?id|authorization)\b(["']?\s*[:=]\s*|\s+)(?:"[^"]*"|'[^']*'|[^\s,;}\]]+)"""
)

private fun sanitizeHandoffText(raw: String, maxLength: Int): String {
    if (maxLength <= 0) return ""
    val collapsed = raw
        .replace(Regex("""[\r\n\t]+"""), " ")
        .replace(Regex("""\s{2,}"""), " ")
        .trim()
    val bearerRedacted = HANDOFF_BEARER_REGEX.replace(collapsed) { match ->
        "${match.groupValues[1]} [REDACTED]"
    }
    val redacted = HANDOFF_SECRET_VALUE_REGEX.replace(bearerRedacted) { match ->
        "${match.groupValues[1]}${match.groupValues[2]}[REDACTED]"
    }
    return truncateWithEllipsis(redacted, maxLength)
}

private fun truncateWithEllipsis(text: String, maxChars: Int): String {
    if (maxChars <= 0) return ""
    if (text.length <= maxChars) return text
    return if (maxChars == 1) "…" else text.take(maxChars - 1) + "…"
}

/**
 * Appends [handoffSummary] to the dynamic suffix of [prompt], keeping the static prefix
 * byte-identical for KV cache reuse. Returns [prompt] unchanged when [handoffSummary] is blank.
 */
internal fun withExecutionHandoffSuffix(prompt: String, handoffSummary: String?): String {
    if (handoffSummary.isNullOrBlank()) return prompt
    return "$prompt\n\n$handoffSummary"
}

/**
 * Appends a compact Tier-2 tool stub section right after the static system prompt prefix so
 * non-expanded tools remain discoverable without mutating the prefix itself.
 */
internal fun withCompactToolStubsSuffix(prompt: String, compactStubSection: String?): String {
    if (compactStubSection.isNullOrBlank()) return prompt
    return "$prompt\n\n$compactStubSection"
}

internal data class StepPromptAndTools(
    val tools: List<AgentToolDescriptor>,
    val systemPrompt: String
)

internal fun buildStepToolSelectionRequest(
    binding: AgentModelBinding,
    goal: String,
    entries: List<AgentTranscriptEntry>,
    catalog: List<AgentToolDescriptor>,
    repairs: Int,
    interjectionClaimed: Boolean
): AgentToolSelectionRequest {
    val protocolErrorOccurred = entries.lastOrNull() is AgentTranscriptEntry.ProtocolError
    val lastNonInterjection = entries.lastOrNull { it !is AgentTranscriptEntry.UserInterjection }
    val toolErrorOccurred = lastNonInterjection is AgentTranscriptEntry.ToolResult &&
        isFailedToolResult(lastNonInterjection)
    val failureCounts = HashMap<String, Int>()
    for (entry in entries) {
        if (entry is AgentTranscriptEntry.ToolResult && isFailedToolResult(entry)) {
            failureCounts[entry.toolKey] = (failureCounts[entry.toolKey] ?: 0) + 1
        }
    }
    val repeatedFailureTools = failureCounts.filterValues { it >= 2 }.keys
    val requestedExpandTools = extractRequestedExpandTools(entries, catalog)
    val forceExpandAll = repairs >= 1 && (protocolErrorOccurred || toolErrorOccurred)
    return AgentToolSelectionRequest(
        binding = binding,
        goal = goal,
        entries = entries,
        catalog = catalog,
        protocolErrorOccurred = protocolErrorOccurred,
        toolErrorOccurred = toolErrorOccurred,
        interjectionClaimed = interjectionClaimed,
        repeatedFailureTools = repeatedFailureTools,
        requestedExpandTools = requestedExpandTools,
        forceExpandAll = forceExpandAll
    )
}

internal fun resolveStepPromptAndTools(
    binding: AgentModelBinding,
    goal: String,
    entries: List<AgentTranscriptEntry>,
    catalog: List<AgentToolDescriptor>,
    repairs: Int,
    interjectionClaimed: Boolean,
    toolDiscloser: AgentToolDiscloser?,
    toolSelector: AgentToolSelector?,
    buildStaticPrompt: (List<AgentToolDescriptor>) -> String,
    budgetPressure: AgentBudgetPressure,
    handoffSummaryBlock: String?
): StepPromptAndTools {
    val request = buildStepToolSelectionRequest(
        binding = binding,
        goal = goal,
        entries = entries,
        catalog = catalog,
        repairs = repairs,
        interjectionClaimed = interjectionClaimed
    )
    val disclosure = toolDiscloser?.disclose(request)
    val stepTools = when {
        disclosure != null -> disclosure.expandedDescriptors.ifEmpty { catalog }
        toolSelector != null -> toolSelector.select(request)
        else -> selectAgentTools(binding, goal, entries, catalog)
    }
    val staticPrefix = buildStaticPrompt(stepTools)
    val withStubs = withCompactToolStubsSuffix(staticPrefix, disclosure?.compactStubSection)
    val withHandoff = withExecutionHandoffSuffix(withStubs, handoffSummaryBlock)
    val systemPrompt = withBudgetAdvisory(withHandoff, budgetPressure)
    return StepPromptAndTools(tools = stepTools, systemPrompt = systemPrompt)
}

private fun unwrapToolObservation(value: AgentJsonValue): Map<String, AgentJsonValue> {
    val obj = value as? AgentJsonValue.Obj ?: return emptyMap()
    val fields = obj.fields.toMap()
    val nested = fields["result"] as? AgentJsonValue.Obj
    return nested?.fields?.toMap() ?: fields
}

private fun isFailedToolResult(entry: AgentTranscriptEntry.ToolResult): Boolean {
    val fields = unwrapToolObservation(entry.result)
    val ok = (fields["ok"] as? AgentJsonValue.Bool)?.value
    if (ok == false) return true
    val status = (fields["status"] as? AgentJsonValue.Str)?.value?.uppercase()
    if (status != null && status != "SUCCEEDED") return true
    val errorCode = (fields["errorCode"] as? AgentJsonValue.Str)?.value
    return !errorCode.isNullOrBlank()
}

private fun extractRequestedExpandTools(
    entries: List<AgentTranscriptEntry>,
    catalog: List<AgentToolDescriptor>
): Set<String> {
    val catalogKeys = catalog.mapTo(HashSet()) { it.toolKey }
    if (catalogKeys.isEmpty()) return emptySet()
    val matched = LinkedHashSet<String>()
    for (entry in entries.takeLast(4)) {
        val text = when (entry) {
            is AgentTranscriptEntry.ProtocolError -> entry.schemaHintJson
            is AgentTranscriptEntry.ToolResult -> {
                val fields = unwrapToolObservation(entry.result)
                val code = (fields["errorCode"] as? AgentJsonValue.Str)?.value.orEmpty()
                val summary = (fields["summary"] as? AgentJsonValue.Str)?.value.orEmpty()
                val isRelevant = code.contains("TOOL_NOT_FOUND", ignoreCase = true) ||
                    code.contains("INVALID", ignoreCase = true) ||
                    code.contains("SCHEMA", ignoreCase = true) ||
                    code.contains("ARGUMENT", ignoreCase = true) ||
                    summary.contains("unknown", ignoreCase = true) ||
                    summary.contains("invalid", ignoreCase = true) ||
                    summary.contains(EXPAND_TOOLS_TOOL_KEY, ignoreCase = true) ||
                    entry.toolKey == EXPAND_TOOLS_TOOL_KEY
                if (!isRelevant) "" else "$code $summary"
            }
            else -> ""
        }
        if (entry is AgentTranscriptEntry.ToolResult && text.isNotBlank() && entry.toolKey in catalogKeys) {
            matched += entry.toolKey
        }
        if (text.isBlank()) continue
        for (key in catalogKeys) {
            if (text.contains(key)) matched += key
        }
    }
    return matched
}

/**
 * Typed outcome for direct-execution hooks. Returning `null` after performing work is prohibited;
 * use [EscalateToModel] with the latest [AgentExecutionHandoff] instead.
 */
sealed interface AgentDirectExecutionOutcome {
    /** No tool executed, no event appended, and no state changed. Safe to start L3 cleanly. */
    data object NotApplicable : AgentDirectExecutionOutcome

    /** Direct execution settled a terminal or owner-wait [AgentLoopResult]. */
    data class Terminal(val result: AgentLoopResult) : AgentDirectExecutionOutcome

    /** Work already occurred and L3 must continue from [handoff]'s exact run/revision/context. */
    data class EscalateToModel(val handoff: AgentExecutionHandoff) : AgentDirectExecutionOutcome
}

internal sealed interface DirectOrResumeSeed {
    data class Terminal(val result: AgentLoopResult) : DirectOrResumeSeed

    data class Continue(
        val run: AgentRun,
        val entries: ArrayList<AgentTranscriptEntry>,
        val stepIndex: Int,
        val repairs: Int,
        val spent: AgentSpentBudget,
        val handoff: AgentExecutionHandoff? = null
    ) : DirectOrResumeSeed
}

/**
 * Runs [AgentPromptedLoopCoordinator.directExecutionOutcomeHook] (or falls back to the legacy
 * [AgentPromptedLoopCoordinator.directExecutionHook]) strictly for fresh non-frame runs before
 * constructing decoders, system prompts, or issuing model requests, then seeds loop state.
 */
internal suspend fun AgentPromptedLoopCoordinator.resolveDirectOrResumeSeed(
    run: AgentRun,
    task: AgentTask,
    catalog: AgentToolCatalog,
    initialSpent: AgentSpentBudget,
    resume: AgentLoopResume?,
    progress: AgentModelProgressSink,
    catalogOverride: AgentToolCatalog?
): DirectOrResumeSeed {
    if (resume == null && catalogOverride == null) {
        val outcomeHook = directExecutionOutcomeHook
        val legacyHook = directExecutionHook
        if (outcomeHook != null || legacyHook != null) {
            val context = AgentDirectExecutionContext(
                run = run,
                task = task,
                catalog = catalog,
                spent = initialSpent,
                resume = resume,
                progress = progress,
                emitEvent = { eventRun, type, summary, invocationId ->
                    appendEvent(eventRun, type, summary, invocationId)
                },
                toolLedger = toolLedger,
                commandHook = commandHook,
                budgetPolicy = budgetPolicy,
                schemaValidator = schemaValidator,
                ids = ids,
                clock = clock,
                wallClockMillis = wallClockMillis,
                deviceResourceKeys = deviceResourceKeys,
                codec = codec,
                journal = journal,
                interjectionQueues = interjectionQueues,
                guiGuard = guiGuard,
                dispatchGuard = dispatchGuard
            )
            val outcome = if (outcomeHook != null) {
                outcomeHook(context)
            } else {
                when (val legacyResult = legacyHook!!(context)) {
                    null -> AgentDirectExecutionOutcome.NotApplicable
                    else -> AgentDirectExecutionOutcome.Terminal(legacyResult)
                }
            }
            when (outcome) {
                AgentDirectExecutionOutcome.NotApplicable -> Unit
                is AgentDirectExecutionOutcome.Terminal -> {
                    return DirectOrResumeSeed.Terminal(outcome.result)
                }
                is AgentDirectExecutionOutcome.EscalateToModel -> {
                    val handoff = outcome.handoff
                    val seeded = ArrayList<AgentTranscriptEntry>(handoff.entries.size)
                    seeded += handoff.entries
                    return DirectOrResumeSeed.Continue(
                        run = handoff.run.copy(spentBudget = handoff.spent),
                        entries = seeded,
                        stepIndex = handoff.nextStepIndex,
                        repairs = handoff.repairsUsed,
                        spent = handoff.spent,
                        handoff = handoff
                    )
                }
            }
        }
    }
    val entries = ArrayList<AgentTranscriptEntry>()
    return if (resume == null) {
        DirectOrResumeSeed.Continue(run, entries, stepIndex = 0, repairs = 0, spent = initialSpent)
    } else {
        entries += resume.transcript.entries
        DirectOrResumeSeed.Continue(
            run = run,
            entries = entries,
            stepIndex = resume.transcript.nextStepIndex,
            repairs = resume.transcript.repairsUsed,
            spent = initialSpent
        )
    }
}
