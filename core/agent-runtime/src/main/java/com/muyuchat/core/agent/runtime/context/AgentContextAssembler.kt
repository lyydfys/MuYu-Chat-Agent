package com.muyuchat.core.agent.runtime.context

import com.muyuchat.core.agent.contract.AgentContract
import com.muyuchat.core.agent.contract.AgentError
import com.muyuchat.core.agent.contract.AgentErrorCategory
import com.muyuchat.core.agent.contract.AgentErrorCodes
import com.muyuchat.core.agent.contract.AgentProtocolMode
import com.muyuchat.core.agent.contract.AgentRetryability
import com.muyuchat.core.agent.runtime.AgentJsonValue
import com.muyuchat.core.agent.runtime.AgentPromptedTranscriptContext
import com.muyuchat.core.agent.runtime.AgentTranscriptEntry
import com.muyuchat.core.agent.runtime.AgentTranscriptSerialization
import com.muyuchat.core.agent.runtime.AgentTranscriptSerializer
import com.muyuchat.core.agent.runtime.StrictJsonCodec
import com.muyuchat.core.agent.runtime.protocol.AgentJsonValues
import com.muyuchat.core.agent.runtime.protocol.StrictAgentJsonCodec
import kotlinx.coroutines.CancellationException

/**
 * Pure read-only snapshot emitted to [AgentContextAssembler]'s optional observer hook so app-layer
 * shadow/parity operators (e.g. `AgentKernelOperators.planContext`) can inspect planning stats
 * without adding any Android or app dependency to `core/agent-runtime`.
 */
data class ContextPlanSnapshot(
    val entryCount: Int,
    val estimatedTokens: Int,
    val contextWindowTokens: Int?,
    val reservedOutputTokens: Int,
    val toolResultToModelBytes: Int,
    val truncatedToolResults: Int,
    val overflow: Boolean,
    val protocolMode: AgentProtocolMode
)

/** Full-body segment passed to an optional external context planner (e.g. Rust kernel). */
data class AgentContextPlanSegment(
    val id: String,
    val role: String,
    val text: String,
    val invocationId: String? = null,
    val callHash: String? = null,
    val questionId: String? = null,
    val errorCode: String? = null,
    val explicitProtected: Boolean = false,
    val maxBytes: Long? = null
)

/** Full-body context-planning input derived from the real prompt, goal, and transcript entries. */
data class AgentContextPlanInput(
    val systemPrompt: String,
    val userGoal: String,
    val segments: List<AgentContextPlanSegment>,
    val contextWindowTokens: Int?,
    val reservedOutputTokens: Int,
    val toolResultToModelBytes: Int,
    val protocolMode: AgentProtocolMode,
    val modelId: String? = null,
    val tokenizerId: String? = null,
    val scope: String? = null,
    val generation: String? = null,
    val previousSystemPrompt: String? = null,
    val previousModelId: String? = null,
    val previousTokenizerId: String? = null,
    val previousScope: String? = null,
    val previousGeneration: String? = null,
    val previousSegments: List<AgentContextPlanSegment>? = null
)

/** Per-segment truncation and protection decision returned by an external context planner. */
data class AgentContextSegmentAdvice(
    val index: Int,
    val safeTruncateBytes: Int,
    val truncated: Boolean,
    val isProtected: Boolean,
    val estimatedTokens: Long
)

/** Full-body plan advice; adopted strictly when authoritative, paired, aligned, and in bounds. */
data class AgentContextPlanAdvice(
    val status: String,
    val paired: Boolean,
    val overflow: Boolean,
    val estimatedTokens: Long,
    val truncatedCount: Int,
    val segments: List<AgentContextSegmentAdvice>,
    val authoritative: Boolean,
    val prefixInvalidated: Boolean = false,
    val prefixInvalidationReason: String? = null,
    val sharedPrefixSegments: Int = 0,
    val sharedPrefixBytes: Long = 0L
)

/**
 * Input for one complete PROMPTED_V1 model request. Only the Agent transcript and the frozen
 * system prompt are accepted: there is no chat-history, other-task or page-state channel.
 */
data class AgentContextAssemblyRequest(
    val systemPrompt: String,
    val userGoal: String,
    val entries: List<AgentTranscriptEntry>,
    val contextWindowTokens: Int?,
    val reservedOutputTokens: Int,
    val toolResultToModelBytes: Int = AgentContract.MAX_TOOL_RESULT_TO_MODEL_BYTES,
    /** NATIVE selects the provider-item serializer (N05c); prompted modes keep the V1 mapping. */
    val protocolMode: com.muyuchat.core.agent.contract.AgentProtocolMode =
        com.muyuchat.core.agent.contract.AgentProtocolMode.PROMPTED_V1,
    /** Optional prefix-cache identity metadata forwarded to external context planners (K16). */
    val modelId: String? = null,
    val tokenizerId: String? = null,
    val scope: String? = null,
    val generation: String? = null
) {
    init {
        require(systemPrompt.isNotBlank()) { "systemPrompt must not be blank" }
        require(userGoal.isNotBlank()) { "userGoal must not be blank" }
        require(reservedOutputTokens >= 0) { "reservedOutputTokens must not be negative" }
        require(toolResultToModelBytes in 1..AgentContract.MAX_TOOL_RESULT_PERSIST_BYTES)
    }
}

sealed interface AgentContextAssemblyResult {
    data class Ready(
        val context: AgentPromptedTranscriptContext,
        val serialization: AgentTranscriptSerialization,
        val estimatedTokens: Int,
        val truncatedToolResults: Int
    ) : AgentContextAssemblyResult

    data class Overflow(
        val error: AgentError,
        val estimatedTokens: Int
    ) : AgentContextAssemblyResult

    data class InvalidHistory(
        val error: AgentError,
        val safeMessage: String
    ) : AgentContextAssemblyResult
}

/**
 * Builds the full paired transcript for the next model call.
 *
 * - The transcript must be paired before serialization: an accepted assistant envelope needs
 *   exactly one tool result or user answer, tool invocation ids are unique, and an unpaired turn
 *   is an invariant failure, never silently dropped.
 * - Tool results larger than the 16 KiB to-model budget are replaced with a bounded excerpt plus
 *   `truncated=true`, the full-result hash/size and any artifact references. Nothing is silently
 *   removed from history.
 * - When the estimated token count cannot fit the frozen context window after reserving output,
 *   the result is `Overflow` and the caller must pause with CONTEXT_LIMIT; no compression happens
 *   here.
 */
class AgentContextAssembler(
    private val serializer: AgentTranscriptSerializer,
    private val nativeSerializer: AgentTranscriptSerializer? = null,
    private val codec: StrictJsonCodec = StrictAgentJsonCodec(),
    /** Optional pure observer hook; null keeps assembly behavior completely unchanged. */
    private val planObserver: ((ContextPlanSnapshot) -> Unit)? = null,
    /** Optional full-body planner hook; adopted only when authoritative, paired, and valid. */
    private val contextPlanner: ((AgentContextPlanInput) -> AgentContextPlanAdvice?)? = null
) {

    private data class PrefixSnapshot(
        val systemPrompt: String,
        val modelId: String?,
        val tokenizerId: String?,
        val scope: String?,
        val generation: String?,
        val segments: List<AgentContextPlanSegment>
    )

    @Volatile
    private var lastPrefixSnapshot: PrefixSnapshot? = null

    fun assemble(request: AgentContextAssemblyRequest): AgentContextAssemblyResult {
        validatePairing(request.entries)?.let { reason ->
            return AgentContextAssemblyResult.InvalidHistory(
                error = integrityError(reason),
                safeMessage = reason
            )
        }
        val activeSerializer = if (request.protocolMode == AgentProtocolMode.NATIVE) {
            nativeSerializer ?: return AgentContextAssemblyResult.InvalidHistory(
                error = integrityError("native transcript serializer is not configured"),
                safeMessage = "The native transcript serializer is not configured."
            )
        } else {
            serializer
        }
        val toolJsonByIndex = arrayOfNulls<String>(request.entries.size)
        val toolBytesByIndex = IntArray(request.entries.size)
        for ((index, entry) in request.entries.withIndex()) {
            if (entry is AgentTranscriptEntry.ToolResult) {
                val json = codec.write(AgentJsonValues.canonical(entry.result))
                toolJsonByIndex[index] = json
                toolBytesByIndex[index] = json.toByteArray(Charsets.UTF_8).size
            }
        }
        val segments = buildPlanSegments(request, toolJsonByIndex)
        val validatedAdvice = consultPlanner(request, segments, toolBytesByIndex)
        val adviceByIndex = validatedAdvice?.segments?.associateBy { it.index }
        var kotlinTruncated = 0
        val projected = request.entries.mapIndexed { index, entry ->
            if (entry is AgentTranscriptEntry.ToolResult) {
                val resultJson = requireNotNull(toolJsonByIndex[index])
                val totalBytes = toolBytesByIndex[index]
                val segAdvice = adviceByIndex?.get(index)
                val segProtected = segments[index].explicitProtected || (segAdvice?.isProtected == true)
                when {
                    segAdvice != null && segAdvice.truncated && !segProtected -> {
                        kotlinTruncated += 1
                        entry.copy(
                            result = truncatedResult(
                                resultJson = resultJson,
                                totalBytes = totalBytes,
                                limitBytes = request.toolResultToModelBytes,
                                maxExcerptBytes = segAdvice.safeTruncateBytes
                            )
                        )
                    }
                    totalBytes > request.toolResultToModelBytes && !segProtected -> {
                        kotlinTruncated += 1
                        entry.copy(
                            result = truncatedResult(
                                resultJson = resultJson,
                                totalBytes = totalBytes,
                                limitBytes = request.toolResultToModelBytes
                            )
                        )
                    }
                    else -> entry
                }
            } else {
                entry
            }
        }
        val context = AgentPromptedTranscriptContext(
            systemPrompt = request.systemPrompt,
            userGoal = request.userGoal,
            entries = projected
        )
        val serialization = activeSerializer.serialize(context)
        val estimatedTokens = validatedAdvice?.estimatedTokens?.toInt()
            ?: estimateTokens(request.systemPrompt, serialization)
        val truncated = validatedAdvice?.truncatedCount ?: kotlinTruncated
        val window = request.contextWindowTokens
        val overflow = validatedAdvice?.overflow
            ?: (window != null && estimatedTokens + request.reservedOutputTokens > window)
        if (overflow) {
            notifyPlanObserver(
                ContextPlanSnapshot(
                    entryCount = request.entries.size,
                    estimatedTokens = estimatedTokens,
                    contextWindowTokens = window,
                    reservedOutputTokens = request.reservedOutputTokens,
                    toolResultToModelBytes = request.toolResultToModelBytes,
                    truncatedToolResults = truncated,
                    overflow = true,
                    protocolMode = request.protocolMode
                )
            )
            return AgentContextAssemblyResult.Overflow(
                error = AgentError(
                    code = AgentErrorCodes.MODEL_CONTEXT_LIMIT,
                    category = AgentErrorCategory.MODEL,
                    retryability = AgentRetryability.AFTER_USER_ACTION,
                    safeMessage = "The paired transcript does not fit the model context window.",
                    correlationId = CORRELATION_ID
                ),
                estimatedTokens = estimatedTokens
            )
        }
        notifyPlanObserver(
            ContextPlanSnapshot(
                entryCount = request.entries.size,
                estimatedTokens = estimatedTokens,
                contextWindowTokens = window,
                reservedOutputTokens = request.reservedOutputTokens,
                toolResultToModelBytes = request.toolResultToModelBytes,
                truncatedToolResults = truncated,
                overflow = false,
                protocolMode = request.protocolMode
            )
        )
        return AgentContextAssemblyResult.Ready(
            context = context,
            serialization = serialization,
            estimatedTokens = estimatedTokens,
            truncatedToolResults = truncated
        )
    }

    private fun buildPlanSegments(
        request: AgentContextAssemblyRequest,
        toolJsonByIndex: Array<String?>
    ): List<AgentContextPlanSegment> = request.entries.mapIndexed { index, entry ->
        when (entry) {
            is AgentTranscriptEntry.AssistantEnvelope -> AgentContextPlanSegment(
                id = entry.providerCallId ?: "assistant-$index",
                role = "assistant",
                text = entry.rawEnvelope,
                explicitProtected = false
            )
            is AgentTranscriptEntry.ToolResult -> AgentContextPlanSegment(
                id = entry.invocationId,
                role = "tool",
                text = requireNotNull(toolJsonByIndex[index]),
                invocationId = entry.invocationId,
                callHash = entry.callHash,
                explicitProtected = false,
                maxBytes = request.toolResultToModelBytes.toLong()
            )
            is AgentTranscriptEntry.UserAnswer -> AgentContextPlanSegment(
                id = entry.questionId,
                role = "user",
                text = entry.text,
                questionId = entry.questionId,
                explicitProtected = true
            )
            is AgentTranscriptEntry.UserInterjection -> AgentContextPlanSegment(
                id = "interjection-$index",
                role = "user",
                text = entry.text,
                explicitProtected = true
            )
            is AgentTranscriptEntry.ProtocolError -> AgentContextPlanSegment(
                id = "protocol-error-$index",
                role = "system",
                text = entry.schemaHintJson,
                errorCode = entry.errorCode,
                explicitProtected = true
            )
        }
    }

    private fun consultPlanner(
        request: AgentContextAssemblyRequest,
        segments: List<AgentContextPlanSegment>,
        toolBytesByIndex: IntArray
    ): AgentContextPlanAdvice? {
        val planner = contextPlanner ?: return null
        val prev = lastPrefixSnapshot
        val hasCurrentMeta = request.modelId != null ||
            request.tokenizerId != null ||
            request.scope != null ||
            request.generation != null
        val input = AgentContextPlanInput(
            systemPrompt = request.systemPrompt,
            userGoal = request.userGoal,
            segments = segments,
            contextWindowTokens = request.contextWindowTokens,
            reservedOutputTokens = request.reservedOutputTokens,
            toolResultToModelBytes = request.toolResultToModelBytes,
            protocolMode = request.protocolMode,
            modelId = request.modelId,
            tokenizerId = request.tokenizerId,
            scope = request.scope,
            generation = request.generation,
            previousSystemPrompt = prev?.systemPrompt,
            previousModelId = prev?.modelId,
            previousTokenizerId = prev?.tokenizerId,
            previousScope = prev?.scope,
            previousGeneration = prev?.generation,
            previousSegments = prev?.segments
        )
        if (hasCurrentMeta || prev != null) {
            lastPrefixSnapshot = PrefixSnapshot(
                systemPrompt = request.systemPrompt,
                modelId = request.modelId,
                tokenizerId = request.tokenizerId,
                scope = request.scope,
                generation = request.generation,
                segments = segments
            )
        }
        val advice = try {
            planner(input)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            return null
        } ?: return null
        if (!advice.authoritative || !advice.paired) return null
        if (advice.segments.size != request.entries.size) return null
        if (advice.estimatedTokens < 0L || advice.estimatedTokens > Int.MAX_VALUE.toLong()) return null
        if (advice.truncatedCount < 0) return null
        val seen = HashSet<Int>(advice.segments.size)
        for (seg in advice.segments) {
            if (seg.index !in request.entries.indices || !seen.add(seg.index)) return null
            val entry = request.entries[seg.index]
            if (entry is AgentTranscriptEntry.ToolResult && seg.truncated && !seg.isProtected) {
                val rawBytes = toolBytesByIndex[seg.index]
                if (seg.safeTruncateBytes !in 0..rawBytes) return null
            }
        }
        return advice
    }

    private fun notifyPlanObserver(snapshot: ContextPlanSnapshot) {
        val observer = planObserver ?: return
        try {
            observer(snapshot)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            // Best-effort observer must never alter or abort context assembly.
        }
    }

    /** Returns a safe reason when the transcript is not perfectly paired, otherwise null. */
    private fun validatePairing(entries: List<AgentTranscriptEntry>): String? {
        var pendingAssistant = false
        val invocationIds = HashSet<String>()
        for (entry in entries) {
            when (entry) {
                is AgentTranscriptEntry.AssistantEnvelope -> {
                    if (pendingAssistant) return "Two assistant envelopes without a paired observation."
                    pendingAssistant = true
                }
                is AgentTranscriptEntry.ToolResult -> {
                    if (!pendingAssistant) return "A tool result has no preceding assistant envelope."
                    if (!AgentContract.isValidId(entry.invocationId)) {
                        return "A tool result has an invalid invocation id."
                    }
                    if (!invocationIds.add(entry.invocationId)) {
                        return "Two tool results share the invocation id '${entry.invocationId}'."
                    }
                    if (entry.callHash.isBlank()) return "A tool result is missing its call hash."
                    pendingAssistant = false
                }
                is AgentTranscriptEntry.UserAnswer -> {
                    if (!pendingAssistant) return "A user answer has no preceding assistant question."
                    if (!AgentContract.isValidId(entry.questionId)) {
                        return "A user answer has an invalid question id."
                    }
                    pendingAssistant = false
                }
                is AgentTranscriptEntry.ProtocolError -> {
                    if (pendingAssistant) {
                        return "A protocol error interrupted an accepted envelope before its result."
                    }
                    if (entry.errorCode.isBlank()) return "A protocol error record is missing its code."
                }
                is AgentTranscriptEntry.UserInterjection -> {
                    // Delivered only at a step boundary, where no assistant turn is open. If one is,
                    // the interjection would sever the call/result pair, so fail closed instead.
                    if (pendingAssistant) {
                        return "A user interjection interrupted an accepted envelope before its result."
                    }
                    if (entry.text.isBlank()) return "A user interjection is empty."
                }
            }
        }
        if (pendingAssistant) return "The transcript ends with an unpaired assistant envelope."
        return null
    }

    private fun truncatedResult(
        resultJson: String,
        totalBytes: Int,
        limitBytes: Int,
        maxExcerptBytes: Int? = null
    ): AgentJsonValue {
        val refs = extractArtifactRefs(resultJson)
        val fullHash = com.muyuchat.core.agent.runtime.protocol.AgentHashes.sha256HexUtf8(resultJson)
        fun skeleton(excerpt: String): AgentJsonValue.Obj = AgentJsonValue.Obj(
            listOf(
                "truncated" to AgentJsonValue.Bool(true),
                "totalBytes" to AgentJsonValue.Num(totalBytes.toString()),
                "fullResultSha256" to AgentJsonValue.Str(fullHash),
                "artifactRefs" to AgentJsonValue.Arr(refs.map { AgentJsonValue.Str(it) }),
                "excerpt" to AgentJsonValue.Str(excerpt)
            )
        )
        val overhead = codec.write(AgentJsonValues.canonical(skeleton(""))).toByteArray(Charsets.UTF_8).size
        val maxEnvelopeExcerpt = (limitBytes - overhead - ENVELOPE_RESERVE_BYTES).coerceAtLeast(0)
        val excerptBudget = if (maxExcerptBytes != null) {
            minOf(maxExcerptBytes.coerceAtLeast(0), maxEnvelopeExcerpt)
        } else {
            maxEnvelopeExcerpt
        }
        return skeleton(utf8Prefix(resultJson, excerptBudget))
    }

    private fun extractArtifactRefs(resultJson: String): List<String> {
        val parsed = codec.parse(resultJson)
        val root = (parsed as? com.muyuchat.core.agent.runtime.AgentJsonParseResult.Parsed)
            ?.value as? AgentJsonValue.Obj ?: return emptyList()
        val fields = root.fields.toMap()
        val candidates = listOf("artifactIds", "artifactRefs", "artifacts")
            .firstNotNullOfOrNull { key -> (fields[key] as? AgentJsonValue.Arr)?.items }
            ?: return emptyList()
        return candidates.mapNotNull { (it as? AgentJsonValue.Str)?.value }
            .filter { AgentContract.isValidId(it) }
            .distinct()
            .take(AgentContract.MAX_FINAL_ARTIFACTS)
    }

    private fun estimateTokens(
        systemPrompt: String,
        serialization: AgentTranscriptSerialization
    ): Int {
        var tokens = estimateTextTokens(systemPrompt)
        for (message in serialization.messages) {
            tokens += estimateTextTokens(message.content) + MESSAGE_OVERHEAD_TOKENS
        }
        return tokens
    }

    /**
     * Conservative estimate without a model tokenizer: ceil(UTF-8 bytes / 3) + 1, which
     * overestimates English and roughly matches CJK text. Callers surface it as estimated.
     */
    private fun estimateTextTokens(text: String): Int =
        (text.toByteArray(Charsets.UTF_8).size + 2) / 3 + 1

    private fun utf8Prefix(text: String, maxBytes: Int): String {
        if (maxBytes <= 0) return ""
        var used = 0
        var index = 0
        val builder = StringBuilder()
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            val charCount = Character.charCount(codePoint)
            val byteCount = utf8Length(codePoint)
            if (used + byteCount > maxBytes) break
            builder.appendCodePoint(codePoint)
            used += byteCount
            index += charCount
        }
        return builder.toString()
    }

    private fun utf8Length(codePoint: Int): Int = when {
        codePoint < 0x80 -> 1
        codePoint < 0x800 -> 2
        codePoint < 0x10000 -> 3
        else -> 4
    }

    private fun integrityError(reason: String): AgentError = AgentError(
        code = AgentErrorCodes.INTERNAL_INVARIANT,
        category = AgentErrorCategory.INTERNAL,
        retryability = AgentRetryability.NEVER,
        safeMessage = reason.take(2 * 1024),
        correlationId = CORRELATION_ID
    )

    companion object {
        const val CORRELATION_ID: String = "agent-context-assembler"
        private const val MESSAGE_OVERHEAD_TOKENS = 4
        private const val ENVELOPE_RESERVE_BYTES = 64
    }
}
