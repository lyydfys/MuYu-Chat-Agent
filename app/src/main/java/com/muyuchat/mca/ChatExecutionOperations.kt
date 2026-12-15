package com.muyuchat.mca

import com.muyuchat.api.local.LocalApiRuntime
import com.muyuchat.core.engine.ChatMessage
import com.muyuchat.core.engine.ChatRequest
import com.muyuchat.core.engine.ChatToolExchange
import com.muyuchat.core.engine.GenerateEvent
import com.muyuchat.core.engine.ContextCompressionResult
import com.muyuchat.core.engine.GenerationParams
import com.muyuchat.core.engine.LocalChatExecutionContext
import com.muyuchat.core.engine.LocalChatRuntime
import com.muyuchat.core.engine.ReasoningMode
import com.muyuchat.core.engine.Role
import com.muyuchat.core.engine.RuntimeStats
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import com.muyuchat.mca.presentation.ChatContextOperations
import com.muyuchat.mca.presentation.ChatGenerationUiPublisher
import com.muyuchat.mca.presentation.afterGenerationTerminated
import com.muyuchat.mca.dsh.DshPromptedToolStreamGate
import com.muyuchat.mca.dsh.protocolAttemptStart

internal suspend fun ChatGenerationExecutionPort.runChatGeneration(
    requestMessages: List<ChatMessage>,
    reservation: UiGenerationReservation,
    replyMetrics: ReplyGenerationMetrics,
    toolExchanges: List<ChatToolExchange>,
    paramsOverride: GenerationParams?,
    offerAssistantImageTool: Boolean,
    chatModelIdOverride: String?,
    continuationRequestId: String?,
    preflightCompression: ContextCompressionResult?,
    /** Expanded preset prompt prepared once by the UI turn owner; null lets this call resolve it. */
    presetPromptPlan: TavernPresetPromptPlan? = null
) {
    val generationRunId = reservation.runId
    // This coroutine's own Job handle, taken from its own scope receiver. The body used to
    // close over the `lateinit var` that was still being assigned while the lambda was
    // built; removing that self-reference is what lets the body be handed to a future
    // execution owner instead of reaching back into its own launcher.
    val selfJob = requireNotNull(coroutineContext[Job]) {
        "startGeneration body must run as a launched coroutine"
    }
    var terminalEventSeen = false
    // Set when a local-tools envelope was intercepted. It must travel through the terminal
    // settlement (which writes its own statusMessage) or the explanation is overwritten.
    var suppressedToolStatus: String? = null
    var continuationCompleted = false
    var continuationFailureMessage = "角色回复未完成，可点击继续角色回复重试。"
    val preparedUiVisionFiles = mutableListOf<File>()
    fun generationStillOwnsUi(): Boolean =
        chatRuns.matches(generationRunId)

    fun settleGenerationUi(
        stats: RuntimeStats,
        statusMessage: String? = null
    ) {
        if (!generationStillOwnsUi()) return
        val metrics = replyMetrics.finish()
        generationUiWriter.update { state ->
            if (!generationStillOwnsUi()) {
                state
            } else {
                state.afterGenerationTerminated(stats, statusMessage)
                    .withReplyGenerationMetrics(metrics)
            }
        }
    }

    val generationUiPublisher = ChatGenerationUiPublisher(chatRuns, generationRunId, generationUiWriter)
    // A cancelled coroutine otherwise enters the cleanup below with a pending
    // CancellationException. ART's interpreter aborts while resolving a field in
    // that state (AssertNoPendingException), so catch cancellation first, clean up
    // normally, and rethrow afterwards to keep structured cancellation semantics.
    var pendingCancellation: CancellationException? = null

    try {
    if (!generationStillOwnsUi()) return
    val initialState = uiState.value
    val activePresetPromptPlan = presetPromptPlan
        ?: TavernPromptPipeline.activePresetPromptPlan(initialState)
    if (!canWriteToActiveAssistantSession(initialState)) {
        terminalEventSeen = true
        settleGenerationUi(engine.stats.value, "此对话的角色归属不明确，无法继续生成；请先手动分支。")
        return
    }
    val frozenSession = initialState.chatSessions.firstOrNull {
        it.id == initialState.activeChatSessionId
    }
    // The active session id can point at a session that is no longer in the list (a store read
    // that failed mid-save, a deleted session restored from an old snapshot, or a concurrent
    // reset). `first {}` threw NoSuchElementException here and killed the process on send.
    val frozenAssistantSnapshot = frozenSession?.assistantSnapshot
    if (frozenSession == null || frozenAssistantSnapshot == null) {
        terminalEventSeen = true
        settleGenerationUi(
            engine.stats.value,
            "当前会话缺少角色信息，无法继续生成；请新建对话或从历史中重新打开该会话。"
        )
        return
    }
    val frozenAssistantId = frozenAssistantSnapshot.assistantId
    val effectiveChatBackend = if (chatModelIdOverride != null) {
        ChatBackend.CLOUD
    } else {
        initialState.selectedChatBackend
    }
    if (effectiveChatBackend == ChatBackend.LOCAL) {
        // Foreground reconciliation probes the isolated worker on IO. A send issued
        // immediately after returning to the app must not overtake that probe and
        // observe the transient unloaded projection before worker-loss recovery is armed.
        recoveryJobToAwait(foregroundRecoveryJob, selfJob)?.join()
        if (!generationStillOwnsUi()) return
    }
    val assistantSnapshot = frozenAssistantSnapshot
    val characterMemoryEnabled = initialState.assistants.any {
        it.id == frozenAssistantId &&
            it.memoryEnabled
    }
    if (effectiveChatBackend == ChatBackend.LOCAL &&
        !ensureLocalConversationContextInvalidated()
    ) {
        return
    }
    val baseParams = (paramsOverride ?: initialState.params).let { current ->
        val backendParams = if (effectiveChatBackend == ChatBackend.CLOUD) {
            current.copy(
                reasoningMode = ReasoningMode.STANDARD,
                hideReasoning = false
            )
        } else {
            current
        }
        backendParams.copy(nPredict = backendParams.effectiveNPredict())
    }
    if (effectiveChatBackend == ChatBackend.LOCAL && baseParams != initialState.params) {
        persistGenerationParams(baseParams)
        generationUiPublisher.publishNormalizedTurnParams(baseParams)
    }
    val requestParams = assistantSnapshot?.applyTo(baseParams) ?: baseParams
    // User-selectable read window: applied to the request copy only, before compression and
    // admission see it. The persisted session keeps every message.
    val windowedRequestMessages = applyChatHistoryLimit(requestMessages, requestParams.historyLimit)
    val memoryForTurn = if (characterMemoryEnabled) {
        withContext(Dispatchers.IO) {
            chatSessionStore.loadMemories(frozenAssistantId) to
                chatSessionStore.loadMemoryTurns(frozenAssistantId)
        }
    } else emptyList<MemoryRecord>() to emptyList<AssistantMemoryTurnRecord>()
    val characterMemoryContextForTurn = if (characterMemoryEnabled) {
        buildCharacterMemoryContext(
            assistantId = frozenAssistantId,
            memories = memoryForTurn.first,
            pendingTurns = memoryForTurn.second,
            currentSessionId = frozenSession.id
        )
    } else ""
    val frozenRoleCardVersion = com.muyuchat.core.engine.PrefixCacheKey.sha256Utf8(
        frozenAssistantSnapshot.toJsonString()
    )
    val frozenMemoryRevision = com.muyuchat.core.engine.PrefixCacheKey.sha256Utf8(
        buildString {
            append(frozenAssistantId).append('\n')
            memoryForTurn.first.sortedBy { it.id }.forEach { memory ->
                append(memory.id).append('\u001f').append(memory.scope).append('\u001f')
                    .append(memory.content).append('\n')
            }
            memoryForTurn.second.sortedBy { it.id }.forEach { turn ->
                append(turn.id).append('\u001f').append(turn.sessionId).append('\u001f')
                    .append(turn.userText).append('\u001f').append(turn.assistantText).append('\n')
            }
        }
    )
    // A private summary request completes before the normal chat request takes
    // the runtime lease. Original messages remain the revision source.
    val manualCompression = manualContextCompressionRequests.consume(initialState.activeChatSessionId)
    val compressionThreshold = loadContextCompressionThreshold()
    if (manualCompression) {
        generationUiPublisher.publishManualCompressionConsumed()
    }
    val summaryRecords = frozenSession.contextSummaries
    val allowSummaryCandidate = manualCompression || summaryRecords.isEmpty() || summaryRecords.any { it.active }
    val compression = summarizeTurnContextFor(manualCompression, compressionThreshold, preflightCompression, windowedRequestMessages, requestParams, characterMemoryContextForTurn, initialState, effectiveChatBackend, chatModelIdOverride, generationRunId, allowSummaryCandidate)
    if (effectiveChatBackend == ChatBackend.LOCAL && !ensureLocalConversationContextInvalidated()) return
    if (!generationStillOwnsUi()) return
    val summaryTurn = selectTurnSummaryFor(windowedRequestMessages, requestParams, assistantSnapshot, summaryRecords, compression, allowSummaryCandidate, generationUiPublisher)
    val imageModelBindingForToolTurn = chatImageModelBinding(initialState)
    // Light local tools (clock / arithmetic / dice) ride the prompted protocol, which is the only
    // tool channel every backend can actually carry: the OpenAI-compatible and Anthropic
    // transports never serialize `ChatRequest.tools`, and the local llama.cpp runner ignores them.
    // Vision turns stay excluded because the assistant image tool already owns that lane.
    val chatLocalToolsEnabled = initialState.chatLocalToolsEnabled &&
        toolExchanges.isEmpty() &&
        summaryTurn.effectiveMessages.none { it.imageAttachments.isNotEmpty() }
    val runtimeContextPlan = withContext(Dispatchers.IO) {
        chatContextComposer.compose(
            messages = summaryTurn.effectiveMessages,
            params = requestParams,
            assistantId = assistantSnapshot?.assistantId ?: initialState.selectedAssistantId,
            chatSessionId = initialState.activeChatSessionId,
            knowledgeBaseIds = initialState.selectedKnowledgeBaseIds,
            fileContextEnabled = assistantSnapshot?.fileContextEnabled
                ?: selectedAssistant(initialState)?.fileContextEnabled
                ?: true,
            presetPromptPlan = activePresetPromptPlan
        )
    }
    // The wording decision now lives in ChatContextOperations.turnContextStatus, pinned by tests.
    publishTurnContextStatusFor(initialState, assistantSnapshot, runtimeContextPlan, generationUiPublisher)
    // Tavern's before/after-character positions are rendered around the role card, not appended to
    // the generic runtime block. This copy is request-scoped; the persisted card is untouched.
    val positionedRequestParams = requestParams
        .withPresetSystemPromptEnabled(runtimeContextPlan.useSysprompt)
        .withWorldBookPositions(
        beforeCharacter = listOf(
            runtimeContextPlan.presetSystemPrompt,
            runtimeContextPlan.beforeCharacterContext
        ).filter { it.isNotBlank() }.joinToString("\n\n"),
        afterCharacter = runtimeContextPlan.afterCharacterContext,
        beforeExamples = runtimeContextPlan.beforeExamplesContext,
        afterExamples = runtimeContextPlan.afterExamplesContext,
        postHistoryAnchor = assistantSnapshot?.postHistoryInstructions.orEmpty()
    )
    // The persistent prefix is the exact request system prompt (preset system prompt + role card),
    // not just the card: a stable preset prompt can still reuse the cached KV. World-book entries
    // placed around the card/examples change per turn, so those turns keep the optimization off.
    val positionedSystemPrompt = positionedRequestParams.systemPrompt.trim()
    val persistentLlamaPrefix = positionedSystemPrompt.takeIf {
        it.isNotBlank() &&
            initialState.persistentPrefixCacheEnabled &&
            activeRuntimeIdentity?.runtime == LocalChatRuntime.LLAMA_CPP &&
            runtimeContextPlan.beforeCharacterContext.isBlank() &&
            runtimeContextPlan.afterCharacterContext.isBlank() &&
            runtimeContextPlan.beforeExamplesContext.isBlank() &&
            runtimeContextPlan.afterExamplesContext.isBlank()
    }
    // A request whose last turn is the assistant is a "continue the previous answer" turn: the
    // existing partial text already *is* the trailing prefill, so appending the preset prefill
    // would produce two assistant turns back to back. Tavern's `continue_prefill` only matters
    // here when the partial answer is still empty (generation stopped before the first token):
    // true seeds it with the preset prefill so the continuation starts from that text, false
    // leaves it empty and the model starts the answer itself.
    val prefillPlan = planAssistantPrefillFor(
        messages = summaryTurn.effectiveMessages,
        presetPrefill = runtimeContextPlan.presetAssistantPrefill,
        continuePrefill = runtimeContextPlan.presetContinuePrefill
    )
    val messagesForRequest = applyWorldBookDepthInjections(
        prefillPlan.messages,
        runtimeContextPlan.worldBook.depthInjections + runtimeContextPlan.presetDepthInjections
    )
        .withPresetUserQuotes(runtimeContextPlan.presetWrapInQuotes)
        .withAssistantPrefill(prefillPlan.trailingPrefill)
    val webSearchTurn = runWebSearchTurnFor(initialState, generationUiPublisher, summaryTurn.effectiveMessages, windowedRequestMessages, assistantSnapshot, generationRunId)
    val runtimeSystemContextForTurn = buildRuntimeSystemContext(
        plan = runtimeContextPlan,
        characterMemory = characterMemoryContextForTurn,
        webSearch = webSearchTurn.promptContext,
        // Request-scoped by design: the persisted prefix cache excludes this text, so offering
        // tools never invalidates the on-disk role prefix.
        toolInstruction = if (chatLocalToolsEnabled) ChatLocalToolCatalog.instruction() else ""
    )
    attachWebSearchEvidenceToPendingAssistant(
        sources = webSearchTurn.sourceReferences,
        trace = webSearchTurn.diagnostic?.toChatWebSearchTrace(),
        generationRunId = generationRunId
    )
    publishWebSearchOutcomeFor(webSearchTurn, generationUiPublisher)
    val contextAdmission = admitTurnContextFor(messagesForRequest, positionedRequestParams, windowedRequestMessages, runtimeSystemContextForTurn)
    if (!contextAdmission.isAccepted) {
        appendAssistant(
            "\n${contextAdmission.userMessage ?: "当前请求超过模型上下文窗口，请压缩历史对话或缩短输入后重试。"}",
            generationRunId = generationRunId
        )
        generationUiPublisher.refuseGenerationBeforeStream(
            contextAdmission.userMessage ?: "当前请求超过模型上下文窗口"
        )
        persistChatSessions(generationRunId = generationRunId)
        return
    }
    publishPromptContextUsageFor(runtimeContextPlan, contextAdmission, positionedRequestParams, generationUiPublisher)
    // Admission may deterministically trim older turns after the
    // compression pass.  Use that exact list for every provider; the
    // full list remains in the persisted session for future summaries.
    val admittedRequestMessages = contextAdmission.request.messages
    // 历史消息可能还引用已删除的图片（图片库删图、旧版本未清理）。分级处理：
    //  * 完全没有图片引用 → 不进入任何图片校验/加载路径；
    //  * 历史消息的缺失图 → 静默剔除引用，不让它变成「当前消息」的红色错误；
    //  * 只有本轮用户消息自己声明的图片不可读，才是可操作的发送错误。
    val imageAudit = withContext(Dispatchers.IO) {
        auditChatImageAttachments(admittedRequestMessages) { attachment ->
            chatImageAttachmentReadState(application, attachment)
        }
    }
    if (imageAudit.currentTurnNeedsRecovery) {
        appendAssistant(
            "\n图片读取失败：所选图片无法读取或已丢失，请重新选择图片后再发送。",
            generationRunId = generationRunId
        )
        generationUiPublisher.refuseGenerationBeforeStream("图片读取失败")
        persistChatSessions(generationRunId = generationRunId)
        return
    }
    val imageSafeAdmittedMessages = imageAudit.messages
    // Live KV invalidation changes on every role switch. Keep the disk identity
    // stable for a return visit; native token-prefix validation rejects edited history.
    val frozenContextRevision = frozenContextRevisionFor(frozenSession.id, summaryRecords, summaryTurn.candidate)
    attachTurnContextAssemblyTraceFor(runtimeContextPlan, generationRunId, initialState)
    val state = uiState.value
    var hasImageAttachments = imageSafeAdmittedMessages.any { it.imageAttachments.isNotEmpty() }
    var cloudModelIdForToolTurn: String? = chatModelIdOverride
    var chatModelIdentityForToolTurn: String? = null
    var chatConfigForToolTurn: CloudApiConfig? = null
    // P03: register the exact engine request before it is admitted or dispatched. It is frozen
    // here, before the run becomes stoppable, so the user stop never has to infer its target from
    // whichever token the engine happens to own later. The id encodes this run id and a fresh
    // UUID, so it can never name another run's attempt. A prompted tool turn streams twice under
    // the same attempt id: both rounds belong to this one user-visible run.
    val localRequestId: String? = if (effectiveChatBackend == ChatBackend.LOCAL) {
        val uiRequestId = "ui-$generationRunId-${UUID.randomUUID().toString().replace("-", "")}"
        val registered = chatRuns.markLocalAttempt(
            generationRunId,
            selfJob,
            ChatAttemptIdentity(generationRunId, uiRequestId)
        )
        if (!registered) return
        uiRequestId
    } else {
        null
    }
    val streamRuntimePhase = if (effectiveChatBackend == ChatBackend.LOCAL) {
        UiGenerationRuntimePhase.LOCAL_ACTIVE
    } else {
        UiGenerationRuntimePhase.CLOUD_ACTIVE
    }
    if (!chatRuns.markPhase(
            generationRunId,
            selfJob,
            streamRuntimePhase
        )
    ) {
        return
    }
    var turnMessages = imageSafeAdmittedMessages
    var promptedToolRounds = 0
    var promptedToolContext = ""
    // A prompted tool round is one more stream over the same user turn plus the executed tool
    // results. MAX_ROUNDS is a single continuation, so this loop always terminates and a model can
    // never keep a turn alive by asking for tools forever.
    while (true) {
        if (promptedToolRounds > 0) {
            // Tool results are request-scoped text. Re-admit so a nearly full context window is
            // reported here instead of failing mid-stream after the user already waited.
            val toolAdmission = admitTurnContextFor(
                messagesForRequest,
                positionedRequestParams,
                windowedRequestMessages,
                listOf(runtimeSystemContextForTurn, promptedToolContext)
                    .filter { it.isNotBlank() }
                    .joinToString("\n\n")
            )
            if (!toolAdmission.isAccepted) break
            // 工具轮会重新准入一份消息列表：只保留可读的图片引用，避免历史缺失图再次让整轮失败。
            turnMessages = withContext(Dispatchers.IO) {
                auditChatImageAttachments(toolAdmission.request.messages) { attachment ->
                    chatImageAttachmentReadState(application, attachment)
                }.messages
            }
        }
        val turnSystemContext = listOf(runtimeSystemContextForTurn, promptedToolContext)
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString("\n\n")
        // The gate keeps a possible tool-call envelope out of the transcript: text is released as
        // soon as it cannot be part of the start marker, and the envelope is parsed at the end.
        val promptedToolGate = if (chatLocalToolsEnabled) {
            DshPromptedToolStreamGate(
                offeredNames = ChatLocalToolCatalog.offeredNames,
                callId = "$generationRunId-${promptedToolRounds + 1}",
                limits = ChatLocalToolCatalog.limits
            )
        } else {
            null
        }
        var promptedToolAdvance = false
        val turnText = StringBuilder()
        val stream = if (effectiveChatBackend == ChatBackend.CLOUD) {
        val cloudConfig = (chatModelIdOverride?.let { modelId ->
            state.cloudModels.firstOrNull {
                it.id == modelId && it.kind == CloudModelKind.CHAT && it.configured
            }?.toChatConfig()
        } ?: selectedChatCloudConfig(state))?.normalized()
        if (cloudConfig == null) {
            appendAssistant(
                "\n请先在模型管理 > 云端 加载一个对话推理模型。",
                generationRunId = generationRunId
            )
            generationUiPublisher.refuseGenerationBeforeStream("未加载云端推理模型")
            persistChatSessions(generationRunId = generationRunId)
            return
        }
        chatConfigForToolTurn = cloudConfig
        cloudModelIdForToolTurn = chatModelIdOverride ?: currentChatModelId(initialState)
        chatModelIdentityForToolTurn = chatImageToolChatModelIdentity(
            cloudModelIdForToolTurn,
            cloudConfig
        )
        if (hasImageAttachments && !cloudConfig.supportsVision) {
            if (!imageAudit.currentTurnDeclaresImage) {
                // 只有历史消息带图、而当前只是文本：降级为纯文本继续，不把历史图片问题挂到本轮。
                turnMessages = messagesWithoutImageAttachments(turnMessages)
                hasImageAttachments = false
            } else {
                appendAssistant(
                    "\n当前云端推理引擎未开启图片输入。请在模型管理中编辑该云端推理引擎，打开“支持图片输入”后再发送图片。",
                    generationRunId = generationRunId
                )
                generationUiPublisher.refuseGenerationBeforeStream("云端识图未启用")
                persistChatSessions(generationRunId = generationRunId)
                return
            }
        }
        val cloudMessages = runCatching {
            withInlineImageDataForCloud(turnMessages)
        }.getOrElse { error ->
            if (!imageAudit.currentTurnDeclaresImage) {
                // 历史消息里的图片损坏/不可压缩：丢掉历史图片后按纯文本继续，不报红色错误。
                runCatching { withInlineImageDataForCloud(messagesWithoutImageAttachments(turnMessages)) }
                    .getOrDefault(messagesWithoutImageAttachments(turnMessages))
            } else {
                appendAssistant(
                    "\n图片读取失败：所选图片无法读取或已压缩失败，请重新选择图片后再发送。${error.message?.let { "\n原因：$it" } ?: ""}",
                    generationRunId = generationRunId
                )
                generationUiPublisher.refuseGenerationBeforeStream("图片读取失败")
                persistChatSessions(generationRunId = generationRunId)
                return
            }
        }
        cloudChatProvider.streamChat(
            cloudConfig,
            ChatRequest(
                messages = cloudMessages,
                params = positionedRequestParams,
                runtimeSystemContext = turnSystemContext,
                // Stable conversation identity. The local engine uses it as the disk KV key; the
                // cloud transports use it only to derive an opaque provider prompt-cache key, and
                // the raw id is never put on the wire.
                persistentSessionId = frozenSession.id,
                tools = if (offerAssistantImageTool && toolExchanges.isEmpty() &&
                    cloudConfig.apiFormat == CloudApiFormat.OPENAI_RESPONSES &&
                    cloudConfig.supportsTools &&
                    imageModelBindingForToolTurn != null
                ) {
                    listOf(chatImageToolDefinition())
                } else {
                    emptyList()
                },
                toolExchanges = toolExchanges
            )
        )
    } else {
        if (hasImageAttachments && !localVisionRunnerAvailable()) {
            if (!imageAudit.currentTurnDeclaresImage) {
                turnMessages = messagesWithoutImageAttachments(turnMessages)
                hasImageAttachments = false
            } else {
                appendAssistant(
                    "\n${localVisionUnavailableMessage(state)}",
                    generationRunId = generationRunId
                )
                generationUiPublisher.refuseGenerationBeforeStream("本地视觉 runner 未启用")
                persistChatSessions(generationRunId = generationRunId)
                return
            }
        }
        val localMessages = if (hasImageAttachments) {
            runCatching { withLocalImageFilesForVision(turnMessages, preparedUiVisionFiles) }
                .getOrElse { error ->
                    if (!imageAudit.currentTurnDeclaresImage) {
                        // 历史图片损坏/无法压缩：按纯文本继续，不把历史问题升级成本轮错误。
                        messagesWithoutImageAttachments(turnMessages)
                    } else {
                        appendAssistant(
                            "\n本地图片预处理失败：所选图片压缩或缓存失败，请重新选择图片后重试。${error.message?.let { "\n原因：$it" } ?: ""}",
                            generationRunId = generationRunId
                        )
                        generationUiPublisher.refuseGenerationBeforeStream("本地图片预处理失败")
                        persistChatSessions(generationRunId = generationRunId)
                        return
                    }
                }
        } else {
            turnMessages
        }
        // Registered once per run above: both prompted tool rounds stream under one attempt id, so a
        // user stop still targets exactly this run.
        val uiRequestId = localRequestId ?: return
        val executionContext = LocalChatExecutionContext(requestId = uiRequestId)
        // The editor may contain a not-yet-applied load-bound value.
        // Ordinary chat must continue with the committed profile until
        // the explicit reload transaction succeeds.
        val activeRequestParams = engine.activeExecutionProfile()
            ?.let { profile -> mergeExecutionProfile(positionedRequestParams, profile) }
            ?: positionedRequestParams
        LocalApiRuntime.streamChat(
            ChatRequest(
                messages = localMessages,
                params = activeRequestParams,
                runtimeSystemContext = turnSystemContext,
                persistentPrefixSystemPrompt = persistentLlamaPrefix,
                persistentSessionId = frozenSession.id,
                persistentRoleId = frozenAssistantId,
                persistentRoleCardVersion = frozenRoleCardVersion,
                persistentMemoryVersion = frozenMemoryRevision,
                protectedMessageIds = localMessages.filter(ChatMessage::pinned).mapTo(hashSetOf()) { it.id },
                conversationContextRevision = frozenContextRevision
            ),
            executionContext
        ) ?: error("The single chat execution facade is not attached to LocalApiRuntime")
    }
    stream.collect { event ->
        // Flow cancellation is cooperative. A transport can therefore
        // deliver a late event after a newer generation has claimed the
        // UI; never let that event overwrite the newer projection.
        if (!generationStillOwnsUi()) return@collect
        if (terminalEventSeen) return@collect
        when (event) {
            is GenerateEvent.Phase -> {
                if (!generationStillOwnsUi()) return@collect
                generationUiPublisher.publishStreamPhase(
                    event.stats,
                    event.phase,
                    event.tokenProgress
                )
            }
            is GenerateEvent.Chunk -> {
                if (!generationStillOwnsUi()) return@collect
                replyMetrics.record(event.stats)
                turnText.append(event.text)
                // Anything that could begin a tool-call envelope is withheld here, so the raw
                // protocol marker never reaches the transcript even while the answer streams.
                val visibleText = promptedToolGate?.feed(event.text) ?: event.text
                if (visibleText.isNotEmpty() || event.reasoning.isNotEmpty() ||
                    event.reasoningDurationMs > 0L
                ) {
                    appendAssistant(
                        delta = visibleText,
                        reasoningDelta = event.reasoning,
                        reasoningDurationMs = event.reasoningDurationMs,
                        generationRunId = generationRunId
                    )
                }
                generationUiPublisher.publishStreamChunkStats(event.stats)
            }
            is GenerateEvent.Persist -> {
                if (!generationStillOwnsUi() || !event.progress.isActive) return@collect
                generationUiPublisher.publishPersistProgress(event.progress)
            }
            is GenerateEvent.Done -> {
                if (!generationStillOwnsUi()) return@collect
                replyMetrics.record(event.stats)
                if (promptedToolGate != null) {
                    val toolTurn = resolveChatLocalToolTurn(promptedToolGate.finish())
                    if (toolTurn is ChatLocalToolTurn.Continue &&
                        promptedToolRounds < ChatLocalToolCatalog.MAX_ROUNDS
                    ) {
                        // A tool round is not the answer: nothing is settled here, so the
                        // generation surface keeps its spinner while the tools run locally.
                        val results = withContext(Dispatchers.IO) {
                            toolTurn.calls.map { call -> ChatLocalToolExecutor.execute(call) }
                        }
                        // Only the prose the user already saw is echoed back; the envelope itself
                        // must never be quoted to the model or to the transcript.
                        val said = turnText.toString().let { raw ->
                            val start = protocolAttemptStart(raw)
                            if (start >= 0) raw.substring(0, start) else raw
                        }
                        promptedToolContext = ChatLocalToolCatalog.continuationContext(results, said)
                        promptedToolAdvance = true
                        return@collect
                    }
                    if (toolTurn is ChatLocalToolTurn.Plain && toolTurn.tail.isNotEmpty()) {
                        appendAssistant(delta = toolTurn.tail, generationRunId = generationRunId)
                    }
                    if (toolTurn is ChatLocalToolTurn.Suppressed) {
                        // The model produced something shaped like a tool envelope but the parse
                        // failed, so by design none of it reaches the transcript. Without an
                        // explanation the user only sees "no visible text" and is told to reload
                        // the model, which cannot help: the cause is the weak model answering the
                        // local-tools instruction. The status line names the real cause and the
                        // one action that fixes it (turn the tools off for this chat).
                        suppressedToolStatus = "模型输出了无效的本地工具调用块，已按安全规则拦截；" +
                            "本轮没有可见正文。可在聊天工具设置中关闭本地工具后重试。"
                    }
                }
                // One aggregate per finished turn: a prompted tool round returned above, so a turn
                // that needed tools is counted once, on its final answer.
                recordPrefixCacheTelemetry(event.stats)
                chatRuns.markPhase(
                    generationRunId,
                    selfJob,
                    UiGenerationRuntimePhase.TERMINAL
                )
                terminalEventSeen = true
                // This must happen before diagnostics, persistence, or
                // any Binder-backed reads. Those operations can be slow
                // or fail after native generation has already completed.
                settleGenerationUi(event.stats, suppressedToolStatus)
                if (!generationStillOwnsUi()) return@collect
                try {
                    flushPendingAssistantOutput(generationRunId)
                    if (!generationStillOwnsUi()) return@collect
                    if (event.toolCalls.isNotEmpty()) {
                        // Tool turns verify/refresh local image engines, which can read and hash
                        // multi-gigabyte model components. Keep that work off the UI thread: the
                        // generation collector runs on main, and a first-run image proof used to
                        // freeze the surface here.
                        val handled = withContext(Dispatchers.IO) {
                            handleAssistantImageToolCalls(
                                calls = event.toolCalls,
                                originalRequestMessages = requestMessages,
                                paramsBeforeAssistant = requestParams,
                                chatSessionId = initialState.activeChatSessionId,
                                cloudModelId = cloudModelIdForToolTurn,
                                chatModelIdentity = chatModelIdentityForToolTurn,
                                imageModelBinding = imageModelBindingForToolTurn,
                                chatConfig = chatConfigForToolTurn
                            )
                        }
                        if (handled) {
                            persistChatSessions(generationRunId = generationRunId)
                            return@collect
                        }
                    }
                    val requestId = localRequestId
                    val sequence = if (requestId == null) {
                        null
                    } else {
                        withContext(Dispatchers.IO) {
                            LocalApiRuntime.generationSequence()
                        }
                    }
                    if (!generationStillOwnsUi()) return@collect
                    if (requestId != null && sequence != null) {
                        // Pair the UI-owned request id with the native
                        // sequence for the redacted acceptance trace.
                        // The context id is also the one registered by
                        // LocalApiRuntime.streamChat above.
                        LocalApiRuntime.recordGenerationSequence(requestId, sequence)
                    }
                    if (!generationStillOwnsUi()) return@collect
                    val citationAudit = applyWebSearchAnswerGuardsToLastAssistant(generationRunId)
    recordCitationAuditFor(citationAudit, webSearchTurn, generationRunId)
                    if (!generationStillOwnsUi()) return@collect
                    ensureVisibleAssistantReplyAfterCompletion(generationRunId)
    publishSummaryActivationFor(summaryTurn.candidate, admittedRequestMessages, summaryTurn.scope, generationRunId, initialState, frozenSession, frozenAssistantId, frozenAssistantSnapshot, generationUiPublisher)
                    val logs = if (state.selectedChatBackend == ChatBackend.LOCAL) {
                        withContext(Dispatchers.IO) { engine.recentLogs() }
                    } else {
                        null
                    }
                    if (!generationStillOwnsUi()) return@collect
                    if (logs != null && generationStillOwnsUi()) {
                        generationUiPublisher.publishRuntimeLogs(logs)
                    }
                    if (!generationStillOwnsUi()) return@collect
    recordCompletedTurnMemoryFor(event.toolCalls, characterMemoryEnabled, assistantSnapshot, initialState, requestMessages, effectiveChatBackend, requestParams, chatConfigForToolTurn, generationRunId)
                    continuationCompleted = true
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    continuationFailureMessage = "角色回复收尾失败：${error.message ?: "未知错误"}"
                    settleGenerationUi(
                        event.stats,
                        "生成已完成，但收尾处理失败：${error.message ?: "未知错误"}"
                    )
                }
            }
            is GenerateEvent.Error -> {
                if (!generationStillOwnsUi()) return@collect
                chatRuns.markPhase(
                    generationRunId,
                    selfJob,
                    UiGenerationRuntimePhase.TERMINAL
                )
                terminalEventSeen = true
                settleGenerationUi(event.stats, event.message)
                continuationFailureMessage = event.message.ifBlank { continuationFailureMessage }
                if (!generationStillOwnsUi()) return@collect
                try {
                    flushPendingAssistantOutput(generationRunId)
                    if (!generationStillOwnsUi()) return@collect
                    val requestId = localRequestId
                    val sequence = if (requestId == null) {
                        null
                    } else {
                        withContext(Dispatchers.IO) {
                            LocalApiRuntime.generationSequence()
                        }
                    }
                    if (!generationStillOwnsUi()) return@collect
                    if (requestId != null && sequence != null) {
                        LocalApiRuntime.recordGenerationSequence(requestId, sequence)
                    }
                    if (!generationStillOwnsUi()) return@collect
    appendErrorOutcomeFor(event, generationRunId)
                    if (!generationStillOwnsUi()) return@collect
                    persistChatSessions(generationRunId = generationRunId)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    continuationFailureMessage = "角色回复收尾失败：${error.message ?: "未知错误"}"
                    settleGenerationUi(
                        event.stats,
                        "${event.message}；生成收尾失败：${error.message ?: "未知错误"}"
                    )
                }
            }
        }
    }   // end of stream.collect
        // The loop tail runs after this round's stream ended: a prompted tool round continues the
        // same user turn, and anything else is the answer, so the loop stops.
        if (!promptedToolAdvance) break
        promptedToolRounds += 1
    }
    } catch (error: CancellationException) {
        pendingCancellation = error
    } catch (error: Throwable) {
        chatRuns.markPhase(
            generationRunId,
            selfJob,
            UiGenerationRuntimePhase.TERMINAL
        )
        terminalEventSeen = true
        val message = error.message?.takeIf { it.isNotBlank() }
            ?: error::class.java.simpleName
        continuationFailureMessage = "角色回复失败：$message"
        val stats = engine.stats.value.copy(lastError = message)
        settleGenerationUi(stats, "生成失败：$message")
        if (!generationStillOwnsUi()) return
        try {
            flushPendingAssistantOutput(generationRunId)
            if (!generationStillOwnsUi()) return
            appendAssistant(
                "\n生成失败：$message",
                forcePublish = true,
                generationRunId = generationRunId
            )
            if (!generationStillOwnsUi()) return
            persistChatSessions(generationRunId = generationRunId)
        } catch (finalizationError: CancellationException) {
            pendingCancellation = finalizationError
        } catch (_: Throwable) {
            // The UI has already been released; do not let a secondary
            // persistence failure leave the generation lock behind.
        }
    } finally {
        withContext(NonCancellable + Dispatchers.IO) {
            preparedUiVisionFiles.forEach { file -> runCatching { file.delete() } }
            preparedUiVisionFiles.clear()
        }
        chatRuns.markPhase(
            generationRunId,
            selfJob,
            UiGenerationRuntimePhase.TERMINAL
        )
        if (!terminalEventSeen && generationStillOwnsUi()) {
            val fallbackStats = engine.stats.value
            generationUiPublisher.publishFallbackTermination(
                fallbackStats,
                "生成流已结束，但运行时未返回完成状态，请重试。",
                { replyMetrics.finish() }
            )
            try {
                flushPendingAssistantOutput(generationRunId)
                if (generationStillOwnsUi()) {
                    persistChatSessions(generationRunId = generationRunId)
                }
            } catch (_: Throwable) {
                // The terminal UI state above is intentionally independent
                // from best-effort output persistence.
            }
        }
        continuationRequestId?.let { requestId ->
            finishAssistantImageContinuation(
                requestId = requestId,
                completed = continuationCompleted,
                failureMessage = continuationFailureMessage
            )
        }
    }
    pendingCancellation?.let { throw it }
}

/**
 * 去掉历史消息里的图片引用，保留全部文本。仅用于「本轮没有声明图片、历史图不可用」的降级路径：
 * 不能因为旧图损坏/已删除就让这轮纯文本消息失败。
 */
private fun messagesWithoutImageAttachments(messages: List<ChatMessage>): List<ChatMessage> =
    messages.map { message ->
        if (message.imageAttachments.isEmpty()) message
        else message.copy(imageAttachments = emptyList())
    }

