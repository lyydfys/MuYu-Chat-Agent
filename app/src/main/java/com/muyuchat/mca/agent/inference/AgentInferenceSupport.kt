package com.muyuchat.mca.agent.inference

import com.muyuchat.core.agent.contract.AgentError
import com.muyuchat.core.agent.contract.AgentErrorCategory
import com.muyuchat.core.agent.contract.AgentErrorCodes
import com.muyuchat.core.agent.contract.AgentModelAttemptRef
import com.muyuchat.core.agent.contract.AgentModelMessage
import com.muyuchat.core.agent.contract.AgentModelRequest
import com.muyuchat.core.agent.contract.AgentModelResult
import com.muyuchat.core.agent.contract.AgentModelUsage
import com.muyuchat.core.agent.contract.AgentRetryability
import com.muyuchat.core.engine.ChatMessage
import com.muyuchat.core.engine.ChatImageAttachment
import com.muyuchat.core.engine.ChatRequest
import com.muyuchat.core.engine.GenerationParams
import com.muyuchat.core.engine.ModelExecutionProfile
import com.muyuchat.core.engine.ReasoningMode
import com.muyuchat.core.engine.Role
import com.muyuchat.core.engine.RuntimeStats
import org.json.JSONObject

/** Monotonic-ish wall clock boundary so tests never depend on real time. */
internal fun interface AgentInferenceClock {
    fun nowMillis(): Long
}

internal object SystemAgentInferenceClock : AgentInferenceClock {
    override fun nowMillis(): Long = System.currentTimeMillis()
}

/**
 * Stable Agent attempt namespace from architecture 5.2: `agent:<runId>:<stepIndex>:<ordinal>`.
 * The ordinals are unique per run, so this id must never be reused for a second dispatch.
 */
internal fun agentRequestId(attempt: AgentModelAttemptRef): String =
    "agent:${attempt.runId}:${attempt.stepIndex}:${attempt.ordinal}"

/** Adapter-local stable error codes in the existing contract families. */
internal object AgentInferenceErrorCodes {
    /** The engine produced an Error event that has no narrower Agent V1 code. */
    const val MODEL_GENERATION_FAILED = "MODEL_GENERATION_FAILED"
}

internal object AgentInferenceErrors {
    fun of(
        code: String,
        category: AgentErrorCategory,
        safeMessage: String,
        attempt: AgentModelAttemptRef,
        retryability: AgentRetryability = AgentRetryability.AFTER_USER_ACTION,
        causeRef: String? = null,
        possibleSideEffects: Boolean = false
    ): AgentError = AgentError(
        code = code,
        category = category,
        retryability = retryability,
        safeMessage = safeMessage,
        correlationId = "agent-attempt:${attempt.attemptId}",
        causeRef = causeRef,
        possibleSideEffects = possibleSideEffects
    )

    fun failure(
        code: String,
        category: AgentErrorCategory,
        safeMessage: String,
        attempt: AgentModelAttemptRef,
        retryability: AgentRetryability = AgentRetryability.AFTER_USER_ACTION,
        causeRef: String? = null
    ): AgentModelResult.Failure = AgentModelResult.Failure(
        of(code, category, safeMessage, attempt, retryability, causeRef)
    )

    fun staleAttempt(attempt: AgentModelAttemptRef): AgentError = of(
        code = AgentErrorCodes.RESOURCE_LEASE_LOST,
        category = AgentErrorCategory.RESOURCE,
        safeMessage = "本次模型尝试已不再属于当前运行，结果未提交。",
        attempt = attempt,
        retryability = AgentRetryability.AFTER_USER_ACTION
    )
}

/** Set of already-dispatched request ids; the same attempt can never run twice. */
internal class AgentRequestIdLedger {
    private val lock = Any()
    private val used = HashSet<String>()

    /** Returns the request id exactly once for [attempt]; null means this attempt already ran. */
    fun claim(attempt: AgentModelAttemptRef): String? {
        val id = agentRequestId(attempt)
        synchronized(lock) {
            if (!used.add(id)) return null
        }
        return id
    }
}

/**
 * Translation of the frozen Agent transcript into the local chat request shape.
 *
 * Deliberately explicit: exactly one SYSTEM message from [AgentModelRequest.systemPrompt], then
 * USER/ASSISTANT turns only. LiteRT can receive declarations. Tool exchanges and cache ids stay empty;
 * request-scoped runtime context stays empty because the Agent SYSTEM is already explicit.
 */
internal fun mapAgentRequestToChatRequest(
    request: AgentModelRequest,
    sampling: GenerationParams,
    nPredict: Int = request.maxOutputTokens.coerceAtLeast(1),
    responseFormatJson: String? = null,
    userImages: List<ChatImageAttachment> = emptyList()
): ChatRequest {
    val messages = ArrayList<ChatMessage>(request.messages.size + 1)
    messages += ChatMessage(
        role = Role.SYSTEM,
        content = localAgentPrompt(request),
        id = "agent-system:${request.attempt.attemptId}"
    )
    // Multi-step screen tasks accumulate one inline screenshot per step; keeping only the most recent
    // screenshot(s) avoids overflowing LocalVisionInputPreparer.MAX_REQUEST_IMAGES and keeps VLM prefill fast.
    val inlineRetainLimit = if (agentModelRouteFor(request.binding) == AgentModelRoute.LOCAL) {
        MAX_RETAINED_INLINE_SCREENSHOTS_LOCAL
    } else {
        MAX_RETAINED_INLINE_SCREENSHOTS_CLOUD
    }
    val conversational = request.conversationalMessages
    val inlineIndices = conversational.mapIndexedNotNull { index, msg ->
        if (extractInlineImage(msg.content).attachment != null) index else null
    }
    val keptInlineIndices = inlineIndices.takeLast(inlineRetainLimit).toSet()

    conversational.forEachIndexed { index, message ->
        val (resolvedContent, inlineAttachment) = if (index in keptInlineIndices) {
            val inline = extractInlineImage(message.content)
            inline.content to inline.attachment
        } else {
            stripInlineImageAsStale(message.content) to null
        }
        messages += ChatMessage(
            role = message.role.toEngineRole(),
            content = resolvedContent,
            id = message.messageId,
            // 图片引用转成引擎的附件形态。
            //
            // 这里**只搬运引用**（artifact 标识），不做任何像素处理：
            // - 引用的解析与去重/上限/预算回收由 `LocalVisionInputPreparer` 在使用时决定；
            // - 是否真的把图喂给模型仍由 adapter 的能力声明把关（`modelAcceptsImages`）。
            //
            // 空列表时行为与改动前完全一致（既有工具行、文本行都不受影响）。
            imageAttachments = message.attachments.map { ref ->
                ChatImageAttachment(
                    name = ref.artifactId,
                    // 引用形态：引擎侧按 uri 读取，而不是内联 base64。
                    uriString = ref.artifactId,
                    mimeType = ref.mediaType
                )
            } + listOfNotNull(inlineAttachment) + if (index == 0) userImages else emptyList()
        )
    }
    return ChatRequest(
        messages = messages,
        params = sampling.copy(
            nPredict = nPredict.coerceAtLeast(1),
            systemPrompt = "",
            // Agent 回合要的是**可复现的结构化输出**，不是聊天里的发散。
            // R407 实测：同一个模型、同一条提示，温度 0.6 时「有时成功、有时在 `"kind":"` 处停住」；
            // 固定成贪心解码后，同样的输入每次得到同样的输出 —— 至少让成功/失败可复现、可回归。
            temperature = 0.0f,
            topK = 1,
            topP = 1.0f,
            minP = 0.0f,
            reasoningMode = ReasoningMode.OFF,
            hideReasoning = true
        ),
        runtimeSystemContext = "",
        persistentPrefixSystemPrompt = request.systemPrompt.trim().takeIf {
            it.isNotEmpty() &&
                request.binding.runtime == com.muyuchat.core.engine.LocalChatRuntime.LLAMA_CPP.backendId &&
                userImages.isEmpty()
        },
        persistentSessionId = null,
        persistentRoleId = null,
        persistentRoleCardVersion = null,
        persistentMemoryVersion = null,
        protectedMessageIds = emptySet(),
        tools = liteRtAgentDeclarations(request),
        toolExchanges = emptyList(),
        conversationContextRevision = null
    )
}

private fun com.muyuchat.core.agent.contract.AgentTranscriptRole.toEngineRole(): Role =
    when (this) {
        com.muyuchat.core.agent.contract.AgentTranscriptRole.SYSTEM -> Role.SYSTEM
        com.muyuchat.core.agent.contract.AgentTranscriptRole.USER -> Role.USER
        com.muyuchat.core.agent.contract.AgentTranscriptRole.ASSISTANT -> Role.ASSISTANT
    }

/** Load-bound fields must never be smuggled in through per-attempt sampling JSON. */
private val loadBoundParameterKeys = setOf(
    "n_ctx",
    "max_num_tokens",
    "maxNumTokens",
    "n_threads",
    "n_threads_batch",
    "mmap",
    "mlock",
    "backend",
    "mmproj_path",
    "geniex_compute_unit"
)

internal sealed interface AgentSamplingParse {
    data class Accepted(val params: GenerationParams) : AgentSamplingParse
    data class Rejected(val field: String) : AgentSamplingParse
}

/**
 * Parses the frozen `samplingJson`. The per-request output cap always wins and reasoning is off
 * because Agent V1 only consumes visible text (the other channel is ignored by contract).
 */
/**
 * Builds the generation defaults from the ACTIVE profile's full parameter set.
 *
 * Using only `hotExecutionValues` leaves load-bound fields (`n_ctx`, `n_threads`, ...) at the
 * deserialized defaults; `GenerationParams.toJson()` then submits those defaults with the request
 * and the engine preflight rejects it as `model_reload_required`. Merging the resolved load-bound
 * and behavior values keeps the request identical to the loaded profile so a plain Agent turn can
 * run without a reload.
 */
internal fun activeAgentSampling(profile: ModelExecutionProfile): GenerationParams {
    val merged = JSONObject()
    listOf(
        profile.resolvedLoadBoundValues,
        profile.hotExecutionValues,
        profile.modelBehaviorValues
    ).forEach { values ->
        val json = values.toJsonObject()
        json.keys().forEach { key -> merged.put(key, json.get(key)) }
    }
    return GenerationParams.fromJson(merged, GenerationParams())
}

internal fun parseAgentSampling(
    samplingJson: String,
    maxOutputTokens: Int,
    activeDefaults: GenerationParams = GenerationParams()
): AgentSamplingParse {
    val root = runCatching { JSONObject(samplingJson.ifBlank { "{}" }) }.getOrNull()
        ?: return AgentSamplingParse.Rejected("samplingJson")
    val offending = loadBoundParameterKeys.firstOrNull { key -> root.has(key) && !root.isNull(key) }
    if (offending != null) return AgentSamplingParse.Rejected(offending)
    // Local Agent runs must not silently override the model's committed hot-execution profile:
    // ordinary chat requests are forbidden from doing so, and a frozen Agent sampling snapshot may
    // differ from the values the engine actually loaded. The active profile is the single source of
    // truth for local generation parameters; only the max-output budget is enforced by the loop.
    val params = runCatching {
        GenerationParams.fromJson(root, activeDefaults)
    }.getOrDefault(activeDefaults)
    val cappedNPredict = activeDefaults.nPredict.takeIf { it > 0 }
        ?.let { minOf(it, maxOutputTokens.coerceAtLeast(1)) }
        ?: maxOutputTokens.coerceAtLeast(1)
    return AgentSamplingParse.Accepted(
        params.copy(
            nPredict = cappedNPredict,
            systemPrompt = "",
            reasoningMode = ReasoningMode.OFF,
            hideReasoning = true
        )
    )
}

/** Builds a bounded, redacted error for an engine or transport failure. */
internal fun agentEngineFailure(
    attempt: AgentModelAttemptRef,
    code: String?,
    message: String?
): AgentModelResult.Failure {
    val normalized = code?.trim()?.uppercase().orEmpty()
    return when (normalized) {
        "CONTEXT_LENGTH_EXCEEDED" -> AgentInferenceErrors.failure(
            code = AgentErrorCodes.MODEL_CONTEXT_LIMIT,
            category = AgentErrorCategory.MODEL,
            safeMessage = "请求超出本地模型上下文，请缩小资料或更换模型。",
            attempt = attempt
        )

        "MODEL_NOT_LOADED" -> AgentInferenceErrors.failure(
            code = AgentErrorCodes.MODEL_NOT_LOADED,
            category = AgentErrorCategory.MODEL,
            safeMessage = "本地模型尚未加载。",
            attempt = attempt
        )

        else -> AgentInferenceErrors.failure(
            code = AgentInferenceErrorCodes.MODEL_GENERATION_FAILED,
            category = AgentErrorCategory.MODEL,
            safeMessage = "本地模型生成失败：" + (message ?: "未知错误").take(160),
            attempt = attempt,
            causeRef = code?.take(64)
        )
    }
}

/** Keeps local VLM prefill fast while giving cloud models brief visual continuity. */
private const val MAX_RETAINED_INLINE_SCREENSHOTS_LOCAL = 1
private const val MAX_RETAINED_INLINE_SCREENSHOTS_CLOUD = 2

internal fun usageFromStats(stats: RuntimeStats?): AgentModelUsage? {
    if (stats == null) return null
    val estimated = stats.promptTokensEstimated || stats.completionTokensEstimated
    return AgentModelUsage(
        inputTokens = stats.promptTokens.takeIf { it > 0 },
        outputTokens = stats.completionTokens.takeIf { it > 0 },
        estimated = estimated
    )
}

internal fun formatAttemptStatsLog(
    attempt: AgentModelAttemptRef,
    modelId: String,
    runtimeId: String,
    stats: RuntimeStats
): String = "run=${attempt.runId} attempt=${attempt.attemptId} step=${attempt.stepIndex} " +
    "ord=${attempt.ordinal} model_id=$modelId engine=$runtimeId " +
    "backend=${stats.backend} actual_backend=${stats.actualBackend ?: "unknown"} " +
    "prompt_tokens=${stats.promptTokens} reused_tokens=${stats.cacheReusedTokens} " +
    "cache_hit=${stats.cacheReuseHit} cache_reason=${stats.cacheReuseReason ?: "none"} " +
    "persist_hit=${stats.persistentPrefixCacheHit} persist_tokens=${stats.persistentPrefixCacheTokens} " +
    "persist_reason=${stats.persistentPrefixCacheReason ?: "none"} " +
    "new_prefill_tokens=${stats.prefillTokens} prefill_ms=${stats.prefillMs} ttft_ms=${stats.ttftMs} " +
    "decode_tokens=${stats.completionTokens} decode_ms=${stats.decodeMs} " +
    "decode_tps=${"%.3f".format(java.util.Locale.ROOT, stats.decodeTps)} " +
    "gpu_active=${stats.gpuOffloadActive} gpu_layers=${stats.gpuOffloadLayers} " +
    "gpu_fallback=${stats.gpuAutoFallbackApplied} est_in=${stats.promptTokensEstimated} " +
    "est_out=${stats.completionTokensEstimated}"
