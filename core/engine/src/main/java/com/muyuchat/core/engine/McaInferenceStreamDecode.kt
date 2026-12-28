package com.muyuchat.core.engine

import com.muyuchat.core.telemetry.MemorySnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.math.max

internal data class McaInferenceStreamDecodeOutcome(val returnedEarly: Boolean)

private class DecodeLoopState(
    var activePersistentPrefix: PreparedPersistentPrefix?,
    var managedPersistentPrefixFailure: ManagedPersistentPrefixFailure?,
    var firstTokenAt: Long? = null,
    var lastTokenAt: Long,
    var generatedChunks: Int = 0,
    var generatedTokens: Int = 0,
    var finalStats: RuntimeStats,
    var latestMemory: MemorySnapshot,
    var lastStatsSampleAt: Long = 0L,
    var lastMemorySampleAt: Long,
    var cachedNativeStats: JSONObject? = null,
    var reasoningStartedAt: Long? = null,
    var reasoningDurationMs: Long = 0L,
    var visibleOutputSeen: Boolean = false,
    var mnnGenerationCompletedNormally: Boolean = false,
    var mnnGenerationWasInterrupted: Boolean = false,
    var downstreamEmissionFailed: Boolean = false,
    var persistPhaseEmitted: Boolean = false,
    var decodePhaseEmitted: Boolean = false,
    var pendingRead: Deferred<Result<String?>>? = null
)

internal suspend fun McaInferenceService.runDecodeSamplingLoop(
    started: Long,
    memoryBeforeGenerate: MemorySnapshot,
    promptEndsInsideReasoning: Boolean,
    request: ChatRequest,
    activeRequest: ChatRequest,
    runner: LocalChatRunner,
    generationStopToken: GenerationStopToken,
    executionContext: LocalChatExecutionContext,
    shouldRefreshMnnAfterRequest: Boolean,
    hasImageAttachments: Boolean,
    pendingRollbackContext: PendingRollbackContext?,
    activePersistentPrefixSeed: PreparedPersistentPrefix?,
    managedPersistentPrefixFailureSeed: ManagedPersistentPrefixFailure?,
    markPendingCommitted: () -> Unit,
    markPendingDeferred: () -> Unit,
    emit: suspend (GenerateEvent) -> Unit
): McaInferenceStreamDecodeOutcome {
    val state = DecodeLoopState(
        activePersistentPrefix = activePersistentPrefixSeed,
        managedPersistentPrefixFailure = managedPersistentPrefixFailureSeed,
        lastTokenAt = started,
        finalStats = _stats.value,
        latestMemory = memoryBeforeGenerate,
        lastMemorySampleAt = started
    )
    val reasoningFilter = ReasoningContentFilter(startsInsideReasoning = promptEndsInsideReasoning)
    val stopFilter = StreamingStopFilter(activeRequest.params.stopWords)
    val page = request.messages.lastOrNull()?.takeIf { it.role == Role.USER }
        ?.let { HtmlOnlyCompletion.forPrompt(it.content) }
    val reasoningLoopGuard = ReasoningLoopGuard()
    val hideReasoning = request.params.hideReasoning || request.params.reasoningMode == ReasoningMode.OFF

    // A failure thrown by FlowCollector.emit() belongs to the downstream consumer.
    // It must escape unchanged: attempting to emit a second error event from our
    // catch block violates Flow's exception-transparency contract.
    suspend fun emitGenerated(event: GenerateEvent) {
        try {
            emit(event)
        } catch (error: Throwable) {
            state.downstreamEmissionFailed = true
            throw error
        }
    }

    suspend fun emitPersistPhase(stats: RuntimeStats) {
        if (!state.persistPhaseEmitted) {
            emitGenerated(GenerateEvent.Phase(GenerationPhase.PERSIST, stats))
            state.persistPhaseEmitted = true
        }
    }

    // At most one real read can overlap a slow collector. Only the collecting
    // coroutine handles filters, statistics, callbacks and request state.
    val requestScope = CoroutineScope(currentCoroutineContext())
    fun stopRequested() = synchronized(generationStopGate) { stopRequestedToken == generationStopToken }

    try {
        while (true) {
            requestScope.ensureActive()
            val read = state.pendingRead
            val rawChunk = if (read == null) {
                withContext(io) { runner.generateNextChunk() }
            } else {
                read.await().also { state.pendingRead = null }.getOrThrow()
            } ?: break
            // A one-way stop can race an in-flight read. Suppress late text,
            // retaining the runner's normal drain to its terminal null.
            if (stopRequested()) continue
            if (rawChunk.isEmpty()) continue
            if (!state.decodePhaseEmitted) {
                emitGenerated(GenerateEvent.Phase(GenerationPhase.DECODE, _stats.value))
                state.decodePhaseEmitted = true
            }
            val chunk = stopFilter.accept(rawChunk)
            if (stopFilter.stopped) runner.requestStop()
            // A standalone space/newline is a valid model delta. Do
            // not drop it here: code indentation, Markdown and word
            // boundaries are carried by whitespace-only chunks.
            if (chunk.isEmpty()) {
                if (stopFilter.stopped) break
                continue
            }
            val now = clock.nowMs()
            val firstTokenTime = state.firstTokenAt ?: now.also { state.firstTokenAt = it }
            state.lastTokenAt = now
            state.generatedChunks += 1
            state.generatedTokens += estimateTokens(chunk)
            val shouldSampleStats = state.cachedNativeStats == null ||
                now - state.lastStatsSampleAt >= STATS_SAMPLE_INTERVAL_MS
            val nativeStats = if (shouldSampleStats) {
                state.lastStatsSampleAt = now
                runCatching { JSONObject(nativeStatsJsonOnIo()) }
                    .onFailure { if (it is CancellationException) throw it }.getOrNull()
                    ?.also { state.cachedNativeStats = it }
            } else {
                state.cachedNativeStats
            }
            val parsed = reasoningFilter.filter(chunk)
            val filtered = if (page == null) parsed else parsed.copy(visible = page.accept(parsed.visible))
            if (page?.complete == true) {
                state.mnnGenerationWasInterrupted = shouldRefreshMnnAfterRequest
                runner.requestStop()
            }
            if (filtered.visible.any { !it.isWhitespace() }) {
                state.visibleOutputSeen = true
            }
            var stopForReasoningLoop = false
            if (filtered.reasoning.isNotEmpty() && !hideReasoning) {
                if (filtered.reasoning.any { !it.isWhitespace() }) {
                    val reasoningStart = state.reasoningStartedAt ?: now.also { state.reasoningStartedAt = it }
                    state.reasoningDurationMs = (now - reasoningStart).coerceAtLeast(0L)
                    stopForReasoningLoop = reasoningLoopGuard.shouldStop(filtered.reasoning)
                    if (stopForReasoningLoop) {
                        state.mnnGenerationWasInterrupted = shouldRefreshMnnAfterRequest
                        runner.requestStop()
                    }
                }
            }
            if (page?.complete != true && !stopFilter.stopped && !stopForReasoningLoop &&
                runner.runtime == LocalChatRuntime.LLAMA_CPP &&
                (nativeStats?.optJSONObject("moeCache")?.optInt("layers") ?: 0) > 0
            ) {
                requestScope.ensureActive()
                if (stopRequested()) continue
                // Deliver a failed read at its own position, after the current
                // chunk. A failed native read must not cancel the collector.
                state.pendingRead = requestScope.async(io) {
                    runCatching { runner.generateNextChunk() }
                        .onFailure { if (it is CancellationException) throw it }
                }
            }
            if (now - state.lastMemorySampleAt >= MEMORY_SAMPLE_INTERVAL_MS) {
                state.latestMemory = telemetry.memorySnapshotDetailed()
                state.lastMemorySampleAt = now
            }
            val chunkStats = buildChunkRuntimeStats(
                base = _stats.value,
                activeRequest = activeRequest,
                nativeStats = nativeStats,
                shouldSampleStats = shouldSampleStats,
                started = started,
                firstTokenTime = firstTokenTime,
                lastTokenAt = state.lastTokenAt,
                currentGeneratedTokens = state.generatedTokens,
                latestMemory = state.latestMemory
            )
            state.generatedTokens = chunkStats.completionTokens
            state.finalStats = chunkStats
            if (shouldSampleStats) {
                _stats.value = chunkStats
            }
            if (filtered.visible.isNotEmpty() || (filtered.reasoning.isNotEmpty() && !hideReasoning)) {
                emitGenerated(
                    GenerateEvent.Chunk(
                        text = filtered.visible,
                        stats = state.finalStats,
                        reasoning = if (hideReasoning) "" else filtered.reasoning,
                        reasoningDurationMs = state.reasoningDurationMs
                    )
                )
            } else if (filtered.reasoning.isNotBlank() && hideReasoning &&
                state.generatedTokens % HIDDEN_REASONING_PROGRESS_STEP_TOKENS == 0
            ) {
                emitGenerated(
                    GenerateEvent.Chunk(
                        text = "",
                        stats = state.finalStats,
                        hiddenReasoning = true
                    )
                )
            }
            if (page?.complete == true || stopForReasoningLoop || stopFilter.stopped) break
        }
        return finalizeDecodeLoop(
            state = state,
            started = started,
            activeRequest = activeRequest,
            runner = runner,
            shouldRefreshMnnAfterRequest = shouldRefreshMnnAfterRequest,
            reasoningFilter = reasoningFilter,
            stopFilter = stopFilter,
            page = page,
            hideReasoning = hideReasoning,
            executionContext = executionContext,
            pendingRollbackContext = pendingRollbackContext,
            stopRequested = ::stopRequested,
            markPendingCommitted = markPendingCommitted,
            markPendingDeferred = markPendingDeferred,
            emitGenerated = ::emitGenerated,
            emitPersistPhase = ::emitPersistPhase
        )
    } catch (t: Throwable) {
        // Never let cleanup hide a downstream/cancellation exception.
        stopRunnerAfterDecodeError(state.pendingRead, runner)
        if (t is CancellationException || state.downstreamEmissionFailed) throw t
        val message = t.message ?: "Generation failed."
        val errorStats = errorStatsForRunnerFailure(runner, message)
        _stats.value = errorStats
        emitPersistPhase(errorStats)
        writeLog(errorStats, activeRequest.params, error = message)
        emit(GenerateEvent.Error(message, errorStats))
    } finally {
        releaseDecodePersistentPrefix(state)
        // Native beginCompletion() calls reset() for every request. That reset only
        // covers the base LLM context, however; MNN Omni keeps visual state in its
        // subclass. Recreate an MNN session before the next request after every
        // image turn so image embeddings/counters cannot leak into a later turn.
        val mustRefreshMnnForVisualState = hasImageAttachments
        val mustRefreshMnnForTextCompatibility =
            !hasImageAttachments &&
                activeLoadSession?.let { session ->
                    MnnSessionLifecyclePolicy
                        .requiresFreshSessionAfterSuccessfulTextTurn(session.modelPath)
                } == true
        if (shouldRefreshMnnAfterRequest &&
            (!state.mnnGenerationCompletedNormally ||
                mustRefreshMnnForVisualState ||
                mustRefreshMnnForTextCompatibility)
        ) {
            mnnSessionNeedsReloadBeforeNextRequest = true
        }
    }
    return McaInferenceStreamDecodeOutcome(false)
}

private suspend fun McaInferenceService.stopRunnerAfterDecodeError(
    pending: Deferred<Result<String?>>?,
    runner: LocalChatRunner
) {
    if (pending != null) {
        pending.cancel()
        withContext(NonCancellable + io) {
            runCatching { runner.requestStop() }
            pending.join()
        }
    } else {
        // Always hop off the caller dispatcher so cancellation cleanup cannot
        // issue a synchronous Binder/JNI stop on the Android UI thread.
        withContext(NonCancellable + io) {
            runCatching { runner.requestStop() }
        }
    }
}

private suspend fun McaInferenceService.releaseDecodePersistentPrefix(state: DecodeLoopState) {
    state.activePersistentPrefix?.let { pending ->
        withContext(NonCancellable + io) {
            discardPersistentPrefix(pending)
            if (state.activePersistentPrefix === pending) state.activePersistentPrefix = null
        }
    }
}

private suspend fun McaInferenceService.finalizeDecodeLoop(
    state: DecodeLoopState,
    started: Long,
    activeRequest: ChatRequest,
    runner: LocalChatRunner,
    shouldRefreshMnnAfterRequest: Boolean,
    reasoningFilter: ReasoningContentFilter,
    stopFilter: StreamingStopFilter,
    page: HtmlOnlyCompletion?,
    hideReasoning: Boolean,
    executionContext: LocalChatExecutionContext,
    pendingRollbackContext: PendingRollbackContext?,
    stopRequested: () -> Boolean,
    markPendingCommitted: () -> Unit,
    markPendingDeferred: () -> Unit,
    emitGenerated: suspend (GenerateEvent) -> Unit,
    emitPersistPhase: suspend (RuntimeStats) -> Unit
): McaInferenceStreamDecodeOutcome {
    if (stopRequested()) {
        val cancelled = state.finalStats.copy(lastError = "Generation cancelled by its request owner.")
        _stats.value = cancelled
        emitGenerated(GenerateEvent.Error(cancelled.lastError.orEmpty(), cancelled, code = "REQUEST_CANCELLED"))
        return McaInferenceStreamDecodeOutcome(true)
    }
    val finalNativeStats = runCatching { JSONObject(nativeStatsJsonOnIo()) }.getOrNull()
    state.finalStats = mergeNativeStats(
        base = state.finalStats,
        nativeStats = finalNativeStats,
        memory = telemetry.memorySnapshotDetailed(),
        started = started,
        lastTokenAt = state.lastTokenAt,
        request = activeRequest,
        managedPrefixFailure = state.managedPersistentPrefixFailure
    )
    _stats.value = state.finalStats
    if (shouldRefreshMnnAfterRequest) {
        val nativeStopReason = finalNativeStats?.optString("generationStopReason").orEmpty()
        if (nativeStopReason in MNN_UNSAFE_STOP_REASONS) {
            state.mnnGenerationWasInterrupted = true
        }
    }
    emitTailPart(
        state = state,
        part = reasoningFilter.filter(stopFilter.finish()),
        page = page,
        hideReasoning = hideReasoning,
        updateReasoningDuration = false,
        emitGenerated = emitGenerated
    )
    emitTailPart(
        state = state,
        part = reasoningFilter.finish(),
        page = page,
        hideReasoning = hideReasoning,
        updateReasoningDuration = true,
        emitGenerated = emitGenerated
    )
    if (!state.visibleOutputSeen) {
        val message = "本地模型本轮没有生成可见正文。请重试；若持续发生，请降低上下文或更换模型。"
        // Treat a whitespace-only/filtered turn as failed state.
        withContext(NonCancellable + io) {
            runCatching { runner.invalidateConversationContext() }
        }
        val errorStats = state.finalStats.copy(lastError = message)
        _stats.value = errorStats
        emitPersistPhase(errorStats)
        writeLog(errorStats, activeRequest.params, error = message)
        emitGenerated(GenerateEvent.Error(message, errorStats))
        return McaInferenceStreamDecodeOutcome(true)
    }
    state.activePersistentPrefix?.takeIf { it.request.fullSessionState }?.let { pending ->
        withContext(io) {
            finishPersistentPrefix(pending, 0, runner)?.let { failure ->
                state.managedPersistentPrefixFailure = failure
                state.finalStats = state.finalStats.copy(
                    persistentPrefixCacheHit = false,
                    persistentPrefixCacheTokens = failure.tokens,
                    persistentPrefixCacheReason = failure.reason
                )
                _stats.value = state.finalStats
            }
            if (state.activePersistentPrefix === pending) state.activePersistentPrefix = null
        }
    }
    emitPersistPhase(state.finalStats)
    writeLog(state.finalStats, activeRequest.params, error = null)
    if (activeRuntime == LocalChatRuntime.GENIEX_QAIRT) {
        qairtDryRunWitness?.sawVisibleCompletion = true
    }
    pendingRollbackContext?.let { transaction ->
        if (executionContext.pendingProfileDisposition ==
            PendingProfileDisposition.COMMIT_ON_VISIBLE_SUCCESS
        ) {
            val committed = parameterCoordinator.commitAuthorizedPending(transaction.authorization)
            adoptCommittedProfileSessionLocked(committed)
            markPendingCommitted()
        } else if (executionContext.pendingProfileDisposition ==
            PendingProfileDisposition.DEFER_TO_LEASE_HOLDER
        ) {
            val lease = executionContext.lifecycleLease as? EngineLifecycleLease
                ?: error("deferred pending disposition requires an exclusive lifecycle lease")
            deferPendingAuthorization(lease, transaction.authorization)
            markPendingDeferred()
        }
    }
    state.mnnGenerationCompletedNormally = !state.mnnGenerationWasInterrupted
    emitGenerated(GenerateEvent.Done(state.finalStats))
    return McaInferenceStreamDecodeOutcome(false)
}

private suspend fun McaInferenceService.emitTailPart(
    state: DecodeLoopState,
    part: ReasoningFilterOutput,
    page: HtmlOnlyCompletion?,
    hideReasoning: Boolean,
    updateReasoningDuration: Boolean,
    emitGenerated: suspend (GenerateEvent) -> Unit
) {
    val remaining = if (page == null) part else part.copy(visible = page.accept(part.visible))
    if (updateReasoningDuration && remaining.reasoning.isNotBlank() && !hideReasoning) {
        val now = clock.nowMs()
        val reasoningStart = state.reasoningStartedAt ?: now.also { state.reasoningStartedAt = it }
        state.reasoningDurationMs = (now - reasoningStart).coerceAtLeast(0L)
    }
    if (remaining.visible.any { !it.isWhitespace() }) {
        state.visibleOutputSeen = true
    }
    if (remaining.visible.isNotEmpty() || (remaining.reasoning.isNotEmpty() && !hideReasoning)) {
        emitGenerated(
            GenerateEvent.Chunk(
                text = remaining.visible,
                stats = state.finalStats,
                reasoning = if (hideReasoning) "" else remaining.reasoning,
                reasoningDurationMs = state.reasoningDurationMs
            )
        )
    }
}

private fun McaInferenceService.buildChunkRuntimeStats(
    base: RuntimeStats,
    activeRequest: ChatRequest,
    nativeStats: JSONObject?,
    shouldSampleStats: Boolean,
    started: Long,
    firstTokenTime: Long,
    lastTokenAt: Long,
    currentGeneratedTokens: Int,
    latestMemory: MemorySnapshot
): RuntimeStats {
    val nativeCompletionTokens = if (shouldSampleStats) {
        nativeStats?.optInt("completionTokens")?.takeIf { it > 0 }
    } else null
    val nativePromptTokens = if (shouldSampleStats) {
        nativeStats?.optInt("promptTokens")?.takeIf { it > 0 }
    } else null
    val generatedTokens = nativeCompletionTokens ?: currentGeneratedTokens
    val ttft = (firstTokenTime - started).coerceAtLeast(0L)
    val decodeMs = (if (shouldSampleStats) {
        nativeStats?.optLong("decodeMs")?.takeIf { it > 0L }
    } else null) ?: max(1L, lastTokenAt - firstTokenTime)
    val totalMs = max(1L, lastTokenAt - started)
    val promptTokens = nativePromptTokens ?: estimatePromptTokens(activeRequest)
    val prefillMs = if (shouldSampleStats) {
        nativeStats?.optLong("prefillMs") ?: base.prefillMs
    } else base.prefillMs
    val cacheReuse = nativeStats?.optJSONObject("cacheReuse")
    val gpuEvidence = nativeGpuOffloadEvidence(nativeStats, base)
    val backendEvidence = nativeBackendExecutionEvidence(nativeStats, base)
    val prefillTokens = (if (shouldSampleStats) {
        nativeStats?.optInt("prefillTokens", -1)?.takeIf { it >= 0 }
    } else null) ?: base.prefillTokens.takeIf { it > 0 } ?: promptTokens
    return base.copy(
        promptTokens = promptTokens,
        completionTokens = generatedTokens,
        promptTokensEstimated = nativePromptTokens == null ||
            nativeStats?.optBoolean("promptTokensEstimated", false) == true,
        completionTokensEstimated = nativeCompletionTokens == null ||
            nativeStats?.optBoolean("completionTokensEstimated", false) == true,
        ttftMs = ttft,
        prefillMs = prefillMs,
        prefillTokens = prefillTokens,
        prefillTps = nativeStats?.optDouble("prefillTps")
            ?.takeIf { it.isFinite() && it >= 0.0 }
            ?: if (prefillMs > 0L) prefillTokens * 1000.0 / prefillMs else 0.0,
        effectivePromptTps = nativeStats?.optDouble("effectivePromptTps")
            ?.takeIf { it.isFinite() && it >= 0.0 }
            ?: if (prefillMs > 0L) promptTokens * 1000.0 / prefillMs else 0.0,
        decodeMs = decodeMs,
        decodeTps = (if (shouldSampleStats) {
            nativeStats?.optDouble("decodeTps")?.takeIf { it > 0.0 }
        } else null) ?: (generatedTokens * 1000.0 / decodeMs),
        e2eTps = generatedTokens * 1000.0 / totalMs,
        nThreads = nativeStats?.optInt("nThreads") ?: base.nThreads,
        nThreadsBatch = nativeStats?.optInt("nThreadsBatch") ?: base.nThreadsBatch,
        nBatch = nativeStats?.optInt("nBatch") ?: base.nBatch,
        nUbatch = nativeStats?.optInt("nUbatch") ?: base.nUbatch,
        nCtx = nativeStats?.optInt("nCtx")?.takeIf { it > 0 } ?: base.nCtx,
        maxAllTokens = nativeStats?.optInt("maxAllTokens")?.takeIf { it > 0 } ?: base.maxAllTokens,
        maxNewTokens = nativeStats?.optInt("maxNewTokens")?.takeIf { it > 0 } ?: base.maxNewTokens,
        backendDevices = nativeStats?.optJSONArray("backendDevices")?.toString() ?: base.backendDevices,
        requestedBackend = backendEvidence.requestedBackend,
        actualBackend = backendEvidence.actualBackend,
        backendExecutionObserved = backendEvidence.executionObserved,
        backendExecutionEvidence = backendEvidence.evidenceSource,
        npuExecutionObserved = backendEvidence.npuExecutionObserved,
        htpCompletedBatches = backendEvidence.htpCompleted,
        gpuCompletedKernels = backendEvidence.gpuCompleted,
        npuSupported = backendEvidence.npuSupported,
        gpuOffloadActive = gpuEvidence.active,
        gpuOffloadAllocationObserved = gpuEvidence.allocationObserved,
        gpuOffloadExecutionObserved = gpuEvidence.executionObserved,
        gpuOffloadBytes = gpuEvidence.bytes,
        gpuOffloadLayers = gpuEvidence.layers,
        gpuOffloadLayersKnown = gpuEvidence.layersKnown,
        gpuAutoFallbackApplied = gpuEvidence.autoFallbackApplied,
        gpuAutoFallbackReason = gpuEvidence.autoFallbackReason,
        cacheReuseHit = cacheReuse?.optBoolean("hit", false) ?: false,
        cacheReusedTokens = cacheReuse?.optInt("reusedTokens", 0) ?: 0,
        cacheReuseReason = cacheReuse?.optString("reason")
            ?.takeIf { it.isNotBlank() }
            ?: "unknown",
        cacheReuseHits = cacheReuse?.optLong("hits", 0) ?: 0,
        cacheReuseMisses = cacheReuse?.optLong("misses", 0) ?: 0,
        generationParameterApplicationJson = nativeStats?.optJSONObject("parameterApplication")?.toString() ?: "{}",
        lastError = null
    ).withMemory(latestMemory)
}
