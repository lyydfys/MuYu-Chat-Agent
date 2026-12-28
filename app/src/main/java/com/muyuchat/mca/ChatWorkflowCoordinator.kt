package com.muyuchat.mca

import com.muyuchat.mca.agent.live.AgentLiveController

import android.app.Application
import androidx.lifecycle.viewModelScope
import com.muyuchat.core.engine.ChatGeneratedImageRequest
import com.muyuchat.core.engine.ChatMessage
import com.muyuchat.core.engine.ChatRequest
import com.muyuchat.core.engine.ContextCompressionSettings
import com.muyuchat.core.engine.ContextCompressionTrigger
import com.muyuchat.core.engine.Role
import com.muyuchat.core.engine.compressChatRequestContext
import com.muyuchat.core.engine.localContextWindowAdmission
import com.muyuchat.feature.chat.ChatMessageIdentity
import com.muyuchat.feature.chat.withQuotedContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates chat conversation workflow mutations, including turn deletion and rollbacks.
 */
internal class ChatWorkflowCoordinator(
    private val store: UiStateWriter<ConversationWorkflowFields>,
    private val rejectWhileConversationMutationInProgress: () -> Boolean,
    private val showStatus: (String) -> Unit,
    private val isChatImageRequestActive: (ChatGeneratedImageRequest) -> Boolean = ::isChatImageRequestActive,
    private val pendingAssistantImageToolTurns: MutableMap<String, PendingAssistantImageToolTurn>,
    private val persistConversationMutation: (List<ChatSessionRecord>, ConversationMutationRollbackState, Boolean) -> Job?
) {
    private val chatImageSubmissionPreflight = AtomicBoolean(false)

    /**
     * Deletes the last conversation turn (user prompt and corresponding assistant response).
     *
     * Calculates message indices for the last turn, updates UI state, cancels/removes pending
     * image tasks, updates session summaries, and commits durable mutation preserving reusable native prefix.
     */
    fun deleteLastConversationTurn(
        chatSessionId: String? = null,
        expectedTarget: ChatMessageIdentity? = null
    ): Boolean {
        val state = store.state.value
        if (rejectWhileConversationMutationInProgress()) {
            android.util.Log.w("MCA-SEND", "rejected: conversation mutation in progress")
            return false
        }
        if (expectedTarget != null) {
            val targetIndex = expectedTarget.resolveIndex(state.messages, state.activeChatSessionId)
            val lastAssistant = state.messages.indexOfLast { it.role == Role.ASSISTANT }
            if (targetIndex == null || targetIndex != lastAssistant) return false
        }
        if (!state.canWriteToActiveAssistantSession()) return false
        if (state.isGenerating) {
            showStatus("请先停止当前生成，再删除本轮对话")
            return false
        }
        val prune = state.messages.pruneLastConversationTurn()
        if (prune == null) {
            showStatus("没有可删除的本轮对话")
            return false
        }
        val lastUserIndex = state.messages.indexOfLast { it.role == Role.USER }
        val lastAssistantIndex = state.messages.indexOfLast { it.role == Role.ASSISTANT }
        val removedEndIndex = if (lastAssistantIndex > lastUserIndex) lastAssistantIndex else lastUserIndex
        val removedRequests = if (lastUserIndex >= 0 && removedEndIndex >= lastUserIndex) {
            state.messages.subList(lastUserIndex, removedEndIndex + 1)
                .mapNotNull { it.generatedImageRequest }
        } else emptyList()
        if (removedRequests.any(isChatImageRequestActive)) {
            showStatus("本轮仍关联运行中的图片任务，请等任务结束后再删除。")
            return false
        }
        val rollback = state.conversationMutationRollbackState()
        val sessionId = chatSessionId ?: state.activeChatSessionId ?: UUID.randomUUID().toString()
        val occurredAt = System.currentTimeMillis()
        val committed = store.updateAndGet {
            val updatedSessions = if (prune.messages.isEmpty()) {
                it.chatSessions.map { session ->
                    if (session.id == sessionId) session.copy(
                        messages = emptyList(),
                        contextSummaries = emptyList(),
                        updatedAt = occurredAt
                    ) else session
                }
            } else {
                it.chatSessions.upsertSessionFor(
                    state = it.snapshot,
                    sessionId = sessionId,
                    messages = prune.messages,
                    assistantId = it.selectedAssistantId,
                    modelMode = it.selectedChatBackend.bindingValue(),
                    modelId = it.snapshot.currentChatModelId(),
                    occurredAt = occurredAt
                )
            }
            it.copy(
                messages = prune.messages,
                activeChatSessionId = sessionId,
                chatSessions = updatedSessions,
                promptContextUsage = null,
                statusMessage = "已删除最后一轮对话"
            )
        }
        removedRequests.forEach { pendingAssistantImageToolTurns.remove(it.id) }
        persistConversationMutation(
            committed.chatSessions,
            rollback,
            true // preserveReusableNativePrefix = true
        )
        return true
    }

    fun sendMessage(viewModel: MainViewModel): Boolean {
        val state = store.current
        android.util.Log.w(
            "MCA-SEND",
            "entered: agentMode=" + state.agentModeEnabled +
                " isGenerating=" + state.isGenerating
        )
        if (rejectWhileConversationMutationInProgress()) {
            android.util.Log.w("MCA-SEND", "rejected: conversation mutation in progress")
            return false
        }
        if (viewModel.assistantImageContinuationCoordinator.hasUnresolvedAssistantImageToolTurn(state.activeChatSessionId)) {
            android.util.Log.w("MCA-SEND", "rejected: unresolved assistant image tool turn")
            showStatus("请先确认、取消或等待上一张角色请求的图片完成。")
            return false
        }
        val preparedInput = viewModel.prepareChatInput(state)
        if ((preparedInput.text.isBlank() && preparedInput.imageAttachments.isEmpty()) ||
            state.isGenerating
        ) {
            android.util.Log.w(
                "MCA-SEND",
                "rejected: blank=" + preparedInput.text.isBlank() +
                    " images=" + preparedInput.imageAttachments.size +
                    " isGenerating=" + state.isGenerating
            )
            return false
        }
        if (state.agentModeEnabled && preparedInput.imageAttachments.isEmpty()) {
            return sendAgentTurn(viewModel, state, preparedInput)
        }
        if (state.agentModeEnabled && preparedInput.imageAttachments.isNotEmpty()) {
            if (AgentLiveController.runForChat(state.activeChatSessionId) != null) {
                showStatus("实时插话仅支持文字，请移除图片或等待任务结束。")
                return false
            }
            if (state.selectedChatBackend != ChatBackend.CLOUD) {
                return sendAgentTurn(viewModel, state, preparedInput)
            }
            showStatus("当前云端 Agent 模式不支持图片输入，这一轮按普通对话处理；要交给 Agent，请去掉图片后重发。")
        }
        if (preparedInput.imageAttachments.size > 1) {
            if (!chatImageSubmissionPreflight.compareAndSet(false, true)) return false
            viewModel.viewModelScope.launch(Dispatchers.IO) {
                try {
                    // The composer already performs an asynchronous dedup pass, but keep a final
                    // model-boundary check here as well. This protects message persistence and the
                    // actual runner input if a picker/import callback races that UI preflight.
                    val uniqueAttachments = preparedInput.imageAttachments
                        .deduplicatedVisionAttachmentsForSend(viewModel.getApplication<Application>())
                    withContext(Dispatchers.Main.immediate) {
                        val current = store.current
                        if (current.input != state.input || current.isGenerating) return@withContext
                        sendPreparedMessageAsync(viewModel, current, preparedInput.copy(imageAttachments = uniqueAttachments))
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    // A failed submission must never escape a viewModelScope coroutine: an
                    // uncaught throw here reaches the thread's default handler and kills the
                    // process, which is exactly what "tap send, app disappears" looked like.
                    reportSubmissionFailure(error)
                } finally {
                    chatImageSubmissionPreflight.set(false)
                }
            }
            return true
        }
        return sendPreparedMessage(viewModel, state, preparedInput)
    }

    internal fun sendPreparedMessage(
        viewModel: MainViewModel,
        state: MainUiState,
        preparedInput: PreparedChatInput
    ): Boolean {
        if (!chatImageSubmissionPreflight.compareAndSet(false, true)) return false
        viewModel.viewModelScope.launch {
            try {
                sendPreparedMessageAsync(viewModel, state, preparedInput)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                reportSubmissionFailure(error)
            } finally {
                chatImageSubmissionPreflight.set(false)
            }
        }
        return true
    }

    /**
     * Turns a submission-time failure into a visible status line instead of an uncaught exception.
     *
     * Everything before the provider call (context composition, admission, session persistence)
     * can fail on damaged storage or a store read error. Those paths used to escape the launched
     * coroutine and take the process down before any UI was published.
     */
    private fun reportSubmissionFailure(error: Throwable) {
        val reason = error.message?.takeIf { it.isNotBlank() } ?: error::class.java.simpleName
        store.update {
            it.copy(
                isGenerating = false,
                statusMessage = "发送失败：$reason。请重试；若持续失败，请检查会话数据是否损坏。"
            )
        }
    }

    private fun sendAgentTurn(
        viewModel: MainViewModel,
        state: MainUiState,
        preparedInput: PreparedChatInput
    ): Boolean {
        if (!chatImageSubmissionPreflight.compareAndSet(false, true)) return false
        val sessionIdForTurn = state.activeChatSessionId
            ?: java.util.UUID.randomUUID().toString()
        // Pin the destination before model lookup suspends. A replacement task cannot inherit the send.
        val expectedRun = AgentLiveController.runForChat(sessionIdForTurn)
        val turnNonce = java.util.UUID.randomUUID().toString()
        viewModel.viewModelScope.launch {
            try {
                // Everything from the send tap to this line is "resolve the agent model binding".
                val sendTappedAt = System.currentTimeMillis()
                val choices = viewModel.agentWorkspacePorts.modelCatalog.observeModelChoices().first()
                android.util.Log.w(
                    "MCA-SEND",
                    "model choices resolved after " +
                        (System.currentTimeMillis() - sendTappedAt) + "ms, choices=" + choices.size
                )
                val preferCloud = state.selectedChatBackend == ChatBackend.CLOUD
                val binding = com.muyuchat.mca.agent.inference.ChatAgentModelBinding.resolve(
                    choices = choices,
                    selectedCloudChatModelId = state.selectedCloudChatModelId,
                    preferCloud = preferCloud
                )
                    // debug + 标记文件时的兜底：没有真实模型也要能在真机上跑完整轮 run。
                    // 发布构建里 `active` 恒为 false，这一行等价于不写。
                    ?: com.muyuchat.mca.agent.testing.ScriptedAgentModel.fallbackBinding()
                val unresolvedReason = if (binding == null) {
                    com.muyuchat.mca.agent.inference.ChatAgentModelBinding.diagnoseUnresolved(
                        choices = choices,
                        selectedCloudChatModelId = state.selectedCloudChatModelId,
                        preferCloud = preferCloud
                    )
                } else {
                    null
                }
                // The user's turn must appear in the conversation even though the agent (not the chat
                // model) answers it: the thread is the record of what was asked, and a reply with no
                // question above it reads as an unexplained agent monologue.
                val images = preparedInput.imageAttachments
                if (images.isNotEmpty() && binding != null && !viewModel.agentBindingAcceptsImages(binding)) {
                    showStatus("当前本地模型的视觉组件未就绪，请加载视觉版本或去掉图片后重发。")
                    return@launch
                }
                val goal = preparedInput.text.ifBlank { "请分析所附图片。" }
                val userMessage = ChatMessage(
                    role = Role.USER,
                    content = goal,
                    imageAttachments = images
                )
                var userTurnPersisted = false
                if (store.current.activeChatSessionId != state.activeChatSessionId) return@launch
                val submission = viewModel.submitAgentTurn(
                    input = goal,
                    images = images,
                    sessionId = sessionIdForTurn,
                    displayTitle = goal,
                    binding = binding,
                    // The conversation so far, minus the turn being submitted: "help me fix that paragraph
                    // we just wrote" only works if the agent can read what was written.
                    history = state.messages,
                    seedFileName = com.muyuchat.mca.agent.projection.chatHistorySeedFileName(
                        System.currentTimeMillis()
                    ),
                    turnCommandNonce = turnNonce,
                    expectedRun = expectedRun,
                    unresolvedModelReason = unresolvedReason,
                    onTaskCreatedAccepted = {
                        val occurredAt = System.currentTimeMillis()
                        val rollback = store.current.conversationMutationRollbackState()
                        val committed = store.updateAndGet {
                            val active = it.activeChatSessionId == state.activeChatSessionId
                            val previous = it.chatSessions.firstOrNull { record -> record.id == sessionIdForTurn }
                            // A deleted conversation must not be resurrected by a late task callback.
                            if (!active && previous == null && state.activeChatSessionId != null) {
                                return@updateAndGet it
                            }
                            val history = if (active) it.messages else previous?.messages ?: state.messages
                            val messages = history + userMessage
                            val sessions = it.chatSessions.upsertSessionFor(
                                state = state,
                                sessionId = sessionIdForTurn,
                                messages = messages,
                                assistantId = state.selectedAssistantId,
                                modelMode = state.selectedChatBackend.bindingValue(),
                                modelId = state.currentChatModelId(),
                                occurredAt = occurredAt
                            )
                            if (!active) it.copy(chatSessions = sessions)
                            else it.copy(
                                input = if (it.input == state.input) "" else it.input,
                                activeChatSessionId = sessionIdForTurn,
                                messages = messages,
                                chatSessions = sessions
                            )
                        }
                        persistConversationMutation(committed.chatSessions, rollback, true)?.join()
                        userTurnPersisted = true
                    },
                    onLocalL0Answer = { answer ->
                        val occurredAt = System.currentTimeMillis()
                        val assistantMessage = ChatMessage(
                            role = Role.ASSISTANT,
                            content = answer
                        )
                        val rollback = store.current.conversationMutationRollbackState()
                        val committed = store.updateAndGet {
                            val active = it.activeChatSessionId == sessionIdForTurn
                            val previous = it.chatSessions.firstOrNull { record -> record.id == sessionIdForTurn }
                            if (!active && previous == null && state.activeChatSessionId != null) {
                                return@updateAndGet it
                            }
                            val history = if (active) it.messages else previous?.messages ?: state.messages
                            val messages = history + assistantMessage
                            val sessions = it.chatSessions.upsertSessionFor(
                                state = state,
                                sessionId = sessionIdForTurn,
                                messages = messages,
                                assistantId = state.selectedAssistantId,
                                modelMode = state.selectedChatBackend.bindingValue(),
                                modelId = state.currentChatModelId(),
                                occurredAt = occurredAt
                            )
                            if (!active) it.copy(chatSessions = sessions)
                            else it.copy(messages = messages, chatSessions = sessions)
                        }
                        persistConversationMutation(committed.chatSessions, rollback, true)?.join()
                    }
                )
                android.util.Log.w(
                    "MCA-SEND",
                    "startRun returned after " + (System.currentTimeMillis() - sendTappedAt) +
                        "ms, runId=" + (submission.runId ?: "<null>")
                )
                val submittedRunId = submission.runId
                if (!submittedRunId.isNullOrBlank()) {
                    viewModel.noteAgentRunStarted(
                        runId = submittedRunId,
                        chatSessionId = sessionIdForTurn,
                        priorityBucket = 3,
                        isQueued = true
                    )
                }
                val failure = submission.failure
                if (failure != null) {
                    if (userTurnPersisted) {
                        viewModel.showStatus("Agent 启动失败：$failure")
                    } else {
                        viewModel.showStatus(failure)
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                val reason = error.message?.takeIf { it.isNotBlank() } ?: error::class.java.simpleName
                viewModel.showStatus("Agent 发送失败：$reason")
            } finally {
                chatImageSubmissionPreflight.set(false)
            }
        }
        return true
    }

    internal suspend fun sendPreparedMessageAsync(
        viewModel: MainViewModel,
        state: MainUiState,
        preparedInput: PreparedChatInput
    ) {
        if (rejectWhileConversationMutationInProgress()) return
        if (!state.canWriteToActiveAssistantSession()) {
            showStatus("此对话的角色归属不明确或角色已删除，请在历史中查看并手动分支。")
            return
        }
        if (viewModel.assistantImageContinuationCoordinator.hasUnresolvedAssistantImageToolTurn(state.activeChatSessionId)) {
            showStatus("请先确认、取消或等待上一张角色请求的图片完成。")
            return
        }
        if ((preparedInput.text.isBlank() && preparedInput.imageAttachments.isEmpty()) || state.isGenerating) return
        // Reject unsupported image input before creating/persisting a chat turn.
        // Previously the request was first saved and marked as generating, then
        // failed deeper in startGeneration. Besides confusing users, that sent
        // stale/unsupported image state closer to native runtimes and made a
        // repeated tap look like a duplicate-image submission.
        if (preparedInput.imageAttachments.isNotEmpty()) {
            if (state.selectedChatBackend == ChatBackend.CLOUD) {
                val cloud = state.selectedChatCloudConfig()?.normalized()
                val unavailable = when {
                    cloud == null || !cloud.configured -> "请先配置并选择云端聊天模型，再发送图片。"
                    !cloud.supportsVision -> "当前云端模型未开启图片输入。请在模型管理中为该模型启用图片输入后重试。"
                    else -> null
                }
                if (unavailable != null) {
                    showStatus(unavailable)
                    return
                }
            } else if (!isLocalVisionRunnerAvailable(viewModel.visionAttachmentPort)) {
                val unavailable = localVisionUnavailableReason(
                    state, runCatching { viewModel.runtimeAssembly.nativeStatsJson() }.getOrNull()
                )
                store.showStatus(unavailable)
                return
            }
        }
        if (hasExplicitChatImageCommand(preparedInput.text)) {
            if (preparedInput.imageAttachments.isNotEmpty() ||
                preparedInput.text.contains(FILE_ATTACHMENT_MARKER)
            ) {
                store.update {
                    it.copy(statusMessage = "聊天生图暂不支持把已附加的图片或文件作为参考。请先移除附件，再发送 /image 图片描述。")
                }
                return
            }
            val imageIntent = parseExplicitChatImageIntent(preparedInput.text)
            if (imageIntent == null) {
                showStatus("请在 /image 后输入图片描述，再发送。")
                return
            }
            viewModel.hostSendChatImageRequestWithPromptBridge(
                visibleUserText = preparedInput.text,
                prompt = imageIntent.sourceText,
                requestedOutputCount = classifyChatImageIntent(preparedInput.text).requestedOutputCount
            )
            return
        }
        if (preparedInput.imageAttachments.isEmpty() &&
            !preparedInput.text.contains(FILE_ATTACHMENT_MARKER)
        ) {
            val lastImageRequest = state.messages.asReversed().firstNotNullOfOrNull {
                it.generatedImageRequest
            }
            val imageDecision = classifyChatImageIntent(
                preparedInput.text,
                ChatImageIntentContext(
                    sessionId = state.activeChatSessionId,
                    lastImageRequestId = lastImageRequest?.id,
                    lastImageSessionId = state.activeChatSessionId,
                    recentText = state.messages.takeLast(8).map { it.content },
                    characterName = state.activeAssistantSnapshot()?.name ?: state.selectedAssistant()?.name
                )
            )
            when (imageDecision.route) {
                ChatImageIntentRoute.GENERATE -> {
                    imageDecision.intent?.let { intent ->
                        viewModel.hostSendChatImageRequestWithPromptBridge(
                            visibleUserText = preparedInput.text,
                            prompt = intent.sourceText,
                            requestedOutputCount = imageDecision.requestedOutputCount
                        )
                        return
                    }
                }
                ChatImageIntentRoute.AMBIGUOUS -> {
                    val actionId = UUID.randomUUID().toString()
                    viewModel.container.runtimeAdmission.pendingChatImageAction = PendingChatImageAction(
                        id = actionId,
                        kind = com.muyuchat.feature.chat.ChatImageActionKind.AMBIGUOUS,
                        visibleUserText = preparedInput.text,
                        requestedOutputCount = imageDecision.requestedOutputCount,
                        stillOwned = {
                            val current = store.current
                            current.activeChatSessionId == state.activeChatSessionId &&
                                current.messages == state.messages &&
                                current.input == state.input &&
                                current.selectedChatBackend == state.selectedChatBackend &&
                                current.selectedImageBackend == state.selectedImageBackend
                        }
                    )
                    store.update {
                        it.copy(
                            pendingChatImageActionDraft = com.muyuchat.feature.chat.ChatImageActionDraftUi(
                                id = actionId,
                                sourceText = preparedInput.text,
                                kind = com.muyuchat.feature.chat.ChatImageActionKind.AMBIGUOUS,
                                reason = "这句话可能是图片请求。请选择本轮操作，也可先编辑描述。"
                            ),
                            statusMessage = null
                        )
                    }
                    return
                }
                ChatImageIntentRoute.CHAT -> Unit
            }
        }
        if (viewModel.activeImageGenerationBackend == ImageBackend.LOCAL &&
            viewModel.activeImageGenerationJobId != null &&
            state.selectedChatBackend == ChatBackend.LOCAL
        ) {
            store.update {
                it.copy(statusMessage = "本地生图正在运行，请等图片完成或停止后再启动本地聊天，避免设备内存冲突。")
            }
            return
        }
        val assistantSnapshot = state.activeAssistantSnapshot()
            ?: state.selectedAssistant()?.toConversationSnapshot()
        val conversationParams = assistantSnapshot?.applyTo(state.params) ?: state.params
        // Expand the bound Tavern preset once per turn: macros like {{addvar}} must not run once
        // for preflight and again for the real request.
        val presetPromptPlan = TavernPromptPipeline.activePresetPromptPlan(state)
        val conversationAssistantId = assistantSnapshot?.assistantId ?: state.selectedAssistantId
        val characterMemoryContext = if (state.assistants.any {
                it.id == conversationAssistantId && it.memoryEnabled
            }) {
            withContext(Dispatchers.IO) {
                buildCharacterMemoryContext(
                    assistantId = conversationAssistantId,
                    memories = viewModel.chatSessionStore.loadMemories(conversationAssistantId),
                    pendingTurns = viewModel.chatSessionStore.loadMemoryTurns(conversationAssistantId),
                    currentSessionId = state.activeChatSessionId
                )
            }
        } else ""
        // Tavern preset pipeline: regex_scripts(placement=1) first, then macro expansion. It is a
        // no-op unless the current model is bound to a preset carrying tavern_regex_scripts.
        // A blank result is only a refusal when the user's own macros produced it. When a preset
        // script is what emptied the text, the transform keeps the typed text (see
        // TavernPromptPipeline) and reports the cause so this turn still sends with an explanation
        // instead of a dead end.
        val userInputTransform = TavernPromptPipeline.transformUserInputFor(state, preparedInput.text)
        val modelInputText = userInputTransform.text
        if (userInputTransform.clearedByPreset) {
            store.update {
                it.copy(
                    statusMessage = "当前预设的输入正则把这段文字改写成了空，已按原文发送。" +
                        "如需保留改写效果，请到预设管理里调整该正则。"
                )
            }
        }
        if (modelInputText.isBlank() && preparedInput.imageAttachments.isEmpty()) {
            store.update {
                it.copy(statusMessage = "这条消息经预设处理后为空，请修改输入后再发送。")
            }
            return
        }
        val user = ChatMessage(
            role = Role.USER,
            content = modelInputText.ifBlank {
                if (preparedInput.imageAttachments.isNotEmpty()) "请描述这张图片。" else ""
            },
            imageAttachments = preparedInput.imageAttachments
        )
        // A quote is a request-scoped modifier: the persisted user message keeps the visible text,
        // while this copy carries the structured quote block into admission, token accounting and
        // every provider payload. No "他刚才说..." sentence is written into stored content.
        val requestUser = user.withQuotedContext(preparedInput.quotedMessage)
        // Context compression must run before the first admission decision.  The
        // old ordering rejected an over-budget request (or let a trimmed
        // request proceed without using that trimmed list) before the automatic
        // compression policy could fold historical turns.  Build a logical
        // request first, compress it in memory, then rebuild runtime context
        // and perform the final safety admission.  The persisted conversation
        // remains untouched; only the request crossing the runtime boundary is
        // compressed/trimmed.
        val preflightMessages = applyChatHistoryLimit(state.messages, conversationParams.historyLimit) + requestUser
        val preflightContext = withContext(Dispatchers.IO) { viewModel.chatContextComposer.compose(
            messages = preflightMessages,
            params = conversationParams,
            assistantId = conversationAssistantId,
            chatSessionId = state.activeChatSessionId,
            knowledgeBaseIds = state.selectedKnowledgeBaseIds,
            fileContextEnabled = assistantSnapshot?.fileContextEnabled
                ?: state.selectedAssistant()?.fileContextEnabled
                ?: true,
            presetPromptPlan = presetPromptPlan
        ) }
        val preflightDepthMessages = applyWorldBookDepthInjections(
            preflightMessages,
            preflightContext.worldBook.depthInjections + preflightContext.presetDepthInjections
        )
            .withPresetUserQuotes(preflightContext.presetWrapInQuotes)
            .withAssistantPrefill(preflightContext.presetAssistantPrefill)
        val preflightRequest = ChatRequest(
            messages = preflightDepthMessages,
            params = conversationParams
                .withPresetSystemPromptEnabled(preflightContext.useSysprompt)
                .withWorldBookPositions(
                beforeCharacter = listOf(
                    preflightContext.presetSystemPrompt,
                    preflightContext.beforeCharacterContext
                ).filter { it.isNotBlank() }.joinToString("\n\n"),
                afterCharacter = preflightContext.afterCharacterContext,
                beforeExamples = preflightContext.beforeExamplesContext,
                afterExamples = preflightContext.afterExamplesContext,
                postHistoryAnchor = assistantSnapshot?.postHistoryInstructions.orEmpty()
            ),
            protectedMessageIds = preflightDepthMessages.filter(ChatMessage::pinned).mapTo(hashSetOf()) { it.id },
            runtimeSystemContext = buildRuntimeSystemContext(
                plan = preflightContext,
                characterMemory = characterMemoryContext
            )
        )
        val initialAdmission = localContextWindowAdmission(preflightRequest)
        val preflightCompression = compressChatRequestContext(
            request = preflightRequest,
            settings = ContextCompressionSettings(
                threshold = viewModel.contextCompressionCoordinator.loadContextCompressionThreshold(),
                keepRecentMessages = 8
            ),
            // Force a compression attempt when the first safety decision is a
            // rejection.  This matters when the conservative token estimate is
            // below the configured threshold but runtime bytes/code points are
            // already over the window.
            trigger = if (initialAdmission.isAccepted) {
                ContextCompressionTrigger.AUTOMATIC
            } else {
                ContextCompressionTrigger.MANUAL
            }
        )
        val compressedPreflightMessages = applyChatHistoryLimit(
            preflightCompression.request.messages,
            conversationParams.historyLimit
        )
        val rebuiltPreflightContext = withContext(Dispatchers.IO) { viewModel.chatContextComposer.compose(
            messages = compressedPreflightMessages,
            params = conversationParams,
            assistantId = conversationAssistantId,
            chatSessionId = state.activeChatSessionId,
            knowledgeBaseIds = state.selectedKnowledgeBaseIds,
            fileContextEnabled = assistantSnapshot?.fileContextEnabled
                ?: state.selectedAssistant()?.fileContextEnabled
                ?: true,
            presetPromptPlan = presetPromptPlan
        ) }
        val finalPreflightRequest = preflightCompression.request.copy(
            params = conversationParams
                .withPresetSystemPromptEnabled(rebuiltPreflightContext.useSysprompt)
                .withWorldBookPositions(
                beforeCharacter = listOf(
                    rebuiltPreflightContext.presetSystemPrompt,
                    rebuiltPreflightContext.beforeCharacterContext
                ).filter { it.isNotBlank() }.joinToString("\n\n"),
                afterCharacter = rebuiltPreflightContext.afterCharacterContext,
                beforeExamples = rebuiltPreflightContext.beforeExamplesContext,
                afterExamples = rebuiltPreflightContext.afterExamplesContext,
                postHistoryAnchor = assistantSnapshot?.postHistoryInstructions.orEmpty()
            ),
            runtimeSystemContext = buildRuntimeSystemContext(
                plan = rebuiltPreflightContext,
                characterMemory = characterMemoryContext
            )
        )
        val admission = localContextWindowAdmission(finalPreflightRequest)
        if (!admission.isAccepted) {
            store.update {
                it.copy(
                    statusMessage = if (state.input.contains(FILE_ATTACHMENT_MARKER)) {
                        "当前文件内容超过模型上下文，消息未发送。请将长文件导入知识库后再提问。"
                    } else {
                        admission.userMessage
                            ?: "当前输入无法放入本机安全上下文，请缩短后重试。"
                    }
                )
            }
            return
        }
        val currentOwner = store.current
        if (currentOwner.activeChatSessionId != state.activeChatSessionId ||
            !currentOwner.canWriteToActiveAssistantSession() ||
            currentOwner.input != state.input || currentOwner.messages != state.messages ||
            currentOwner.selectedAssistantId != state.selectedAssistantId ||
            currentOwner.assistants != state.assistants ||
            currentOwner.assistantMemories != state.assistantMemories ||
            currentOwner.selectedKnowledgeBaseIds != state.selectedKnowledgeBaseIds ||
            currentOwner.worldBooks != state.worldBooks || currentOwner.params != state.params ||
            currentOwner.selectedChatBackend != state.selectedChatBackend ||
            currentOwner.loadedModelId != state.loadedModelId ||
            currentOwner.selectedCloudChatModelId != state.selectedCloudChatModelId || currentOwner.isGenerating
        ) return
        viewModel.discardPendingAssistantOutput()
        val assistant = ChatMessage(Role.ASSISTANT, "")
        val fallbackSessionId = UUID.randomUUID().toString()
        val occurredAt = System.currentTimeMillis()
        val promptContextUsage = viewModel.contextCompressionCoordinator.promptContextUsageFor(
            plan = rebuiltPreflightContext,
            admission = admission,
            params = conversationParams
        )
        val (sessionsToPersist, chatSessionIdForKnowledgeBinding, selectedKnowledgeBaseIdsForBinding) = store.updateWithResult {
            val sessionId = it.activeChatSessionId ?: fallbackSessionId
            val messages = it.messages + user + assistant
            val sessionsToPersist = it.chatSessions.upsertSessionFor(
                state = it.snapshot,
                sessionId = sessionId,
                messages = messages,
                assistantId = conversationAssistantId,
                assistantSnapshot = assistantSnapshot,
                modelMode = it.selectedChatBackend.bindingValue(),
                modelId = it.snapshot.currentChatModelId(),
                occurredAt = occurredAt
            )
            it.copy(
                input = "",
                messages = messages,
                activeChatSessionId = sessionId,
                chatSessions = sessionsToPersist,
                isGenerating = true,
                promptContextUsage = promptContextUsage,
                statusMessage = null,
                generationPhase = null,
                generationTokenProgress = null,
                generationPersistProgress = null,
                generationStats = null
            ) to Triple(sessionsToPersist, sessionId, it.selectedKnowledgeBaseIds)
        }
        viewModel.hostPersistChatSessions(
            sessions = sessionsToPersist,
            knowledgeBinding = chatSessionIdForKnowledgeBinding?.let { sessionId ->
                sessionId to selectedKnowledgeBaseIdsForBinding
            }
        )

        // Retain originals for source IDs while carrying the exact admitted preflight snapshot.
        viewModel.startGenerationFromCoordinator(
            preflightMessages,
            preflightCompression = preflightCompression.copy(request = finalPreflightRequest),
            presetPromptPlan = presetPromptPlan
        )
    }
}
