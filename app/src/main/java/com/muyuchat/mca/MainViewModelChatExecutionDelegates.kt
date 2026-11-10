package com.muyuchat.mca

import androidx.lifecycle.viewModelScope
import com.muyuchat.mca.composition.modelCatalogWriter
import com.muyuchat.mca.composition.navigationWriter
import com.muyuchat.mca.composition.uiOperationFeedbackWriter
import com.muyuchat.core.download.DownloadStatus
import com.muyuchat.core.engine.ChatMessage
import com.muyuchat.core.engine.ChatToolExchange
import com.muyuchat.core.engine.GenerationParams
import com.muyuchat.feature.chat.ImagePromptTokenMeasurement
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

internal fun MainViewModel.sendPreparedMessage(
    state: MainUiState,
    preparedInput: PreparedChatInput
) {
    chatWorkflowCoordinator.sendPreparedMessage(this, state, preparedInput)
}

internal fun MainViewModel.startGenerationFromCoordinator(
    requestMessages: List<ChatMessage>,
    reservation: UiGenerationReservation? = null,
    toolExchanges: List<ChatToolExchange> = emptyList(),
    paramsOverride: GenerationParams? = null,
    offerAssistantImageTool: Boolean = true,
    chatModelIdOverride: String? = null,
    continuationRequestId: String? = null,
    preflightCompression: com.muyuchat.core.engine.ContextCompressionResult? = null
): Boolean = startGeneration(
    requestMessages = requestMessages,
    reservation = reservation,
    toolExchanges = toolExchanges,
    paramsOverride = paramsOverride,
    offerAssistantImageTool = offerAssistantImageTool,
    chatModelIdOverride = chatModelIdOverride,
    continuationRequestId = continuationRequestId,
    preflightCompression = preflightCompression
)

internal fun MainViewModel.prepareChatInput(state: MainUiState): PreparedChatInput =
    chatInputAndAttachmentCoordinator.prepareChatInput(state)

internal fun MainViewModel.mimeTypeForUri(uriString: String): String =
    chatInputAndAttachmentCoordinator.mimeTypeForUri(uriString)

internal fun MainViewModel.busy(message: String) {
    uiStateStore.uiOperationFeedbackWriter().update { it.copy(busy = true, statusMessage = message) }
}

internal fun MainViewModel.failDownload(message: String) {
    uiStateStore.modelCatalogWriter().update {
        it.copy(
            busy = false,
            downloadStatus = DownloadStatus.FAILED,
            downloadFailureSource = com.muyuchat.feature.modelhub.ModelHubDownloadFailureSource.DOWNLOAD,
            downloadSpeedBytesPerSecond = 0L,
            downloadRemainingSeconds = null,
            statusMessage = message
        )
    }
}

internal fun MainViewModel.fail(message: String) {
    uiStateStore.uiOperationFeedbackWriter().update { it.copy(busy = false, statusMessage = message) }
}

internal fun MainViewModel.persistFiles(files: List<FileAssetRecord> = uiStateStore.current.files) =
    chatInputAndAttachmentCoordinator.persistFiles(files)

internal fun MainViewModel.appendAssistant(
    delta: String,
    reasoningDelta: String = "",
    reasoningDurationMs: Long = 0L,
    forcePublish: Boolean = false,
    generationRunId: Long? = null
) = container.chatStreamAccumulator.append(
    delta = delta,
    reasoningDelta = reasoningDelta,
    reasoningDurationMs = reasoningDurationMs,
    forcePublish = forcePublish,
    generationRunId = generationRunId
)

internal fun MainViewModel.flushPendingAssistantOutput(generationRunId: Long? = null): Boolean =
    container.chatStreamAccumulator.flush(generationRunId)

internal fun MainViewModel.discardPendingAssistantOutput(generationRunId: Long? = null) =
    container.chatStreamAccumulator.discard(generationRunId)

internal fun MainViewModel.captureContentImportOwner(): ContentImportOwner = ContentImportOwner(
    sessionId = uiStateStore.current.activeChatSessionId,
    assistantId = uiStateStore.current.selectedAssistantId,
    selectionRevision = container.runtimeAdmission.contentImportSelectionRevision.get()
)

/**
 * Applies the chat's answer to a run's open question.
 *
 * The revision is the one the transcript captured when it rendered the card, not a fresh read: a
 * fresh read would race the run's own step and let the user "answer" a question that already moved
 * on. The owner rejects a stale revision, which is the correct outcome.
 */
internal fun MainViewModel.submitAgentQuestionAnswer(
    runId: String,
    expectedRunRevision: Long,
    questionId: String,
    answer: String
) {
    viewModelScope.launch {
        agentWorkspacePorts.runtime.answerQuestion(
            com.muyuchat.core.agent.contract.AnswerAgentQuestion(
                commandId = "chat-answer-" + runId + "-" + questionId,
                runId = runId,
                expectedRunRevision = expectedRunRevision,
                questionId = questionId,
                answer = answer
            )
        )
    }
}

/**
 * Applies the chat's one-shot decision to a run's pending approval.
 *
 * [allow] maps to `ALLOW_ONCE` / `DENY`; the approval itself is bound to the exact frozen invocation
 * and cannot be reused, so a denial simply ends that call rather than blocking the tool forever.
 */
internal fun MainViewModel.submitAgentApprovalDecision(
    runId: String,
    expectedRunRevision: Long,
    approvalId: String,
    allow: Boolean
) {
    viewModelScope.launch {
        agentWorkspacePorts.runtime.resolveApproval(
            com.muyuchat.core.agent.contract.ResolveAgentApproval(
                commandId = "chat-approval-" + runId + "-" + approvalId,
                runId = runId,
                expectedRunRevision = expectedRunRevision,
                approvalId = approvalId,
                decision = if (allow) {
                    com.muyuchat.core.agent.contract.AgentApprovalDecision.ALLOW_ONCE
                } else {
                    com.muyuchat.core.agent.contract.AgentApprovalDecision.DENY
                }
            )
        )
    }
}

/**
 * Deletes one agent task from the chat's task list.
 *
 * Delegates to the workspace package service rather than reimplementing the stop-first policy:
 * `AgentPackageActions.deleteTask` already cancels a live run before removing the workspace, and a
 * second implementation would eventually disagree about when a task is safe to remove.
 */
internal fun MainViewModel.requestDeleteAgentTask(taskId: String) {
    viewModelScope.launch {
        agentWorkspacePorts.packageActions.deleteTask(taskId)
    }
}

/**
 * Exports one agent task to the app-chosen Downloads location.
 *
 * The Downloads path is used instead of the SAF picker: `CreateDocument` returns without a usable Uri
 * on some OEM builds, and the chat has no document-launcher plumbing of its own. The workspace keeps
 * the picker path for users who want to choose a location.
 */
internal fun MainViewModel.exportAgentTaskPackage(taskId: String) {
    viewModelScope.launch {
        agentWorkspacePorts.packageActions.exportToDownloads(taskId)
    }
}

/**
 * Imports one task package from a document the host already picked.
 *
 * The picker itself lives in the Activity (it needs an `ActivityResultLauncher`); this side only
 * receives the resolved reference and hands it to the same package service the workspace uses, so
 * validation and the import transaction stay one implementation.
 */
internal fun MainViewModel.importAgentTaskPackage(
    source: com.muyuchat.feature.agent.workspace.AgentDocumentRef
) {
    viewModelScope.launch {
        agentWorkspacePorts.packageActions.importPackage(source)
    }
}

/**
 * The agent run the chat most recently started, so the transcript can show it working.
 *
 * ## Why a single slot rather than a per-conversation map
 *
 * The first version keyed this by chat session id, which is the value the send path knows
 * (`activeChatSessionId`). The transcript polls with the value *it* knows
 * (`ChatUiState.activeConversationId`). Those are usually equal, but not always — a first message in
 * a fresh conversation has no stored id yet — and a mismatch made this lookup silently return null,
 * so the card never appeared and the chat looked frozen while the agent was in fact working.
 *
 * The runtime also serializes agent runs behind one owner slot, so at most one can be live. A single
 * volatile reference is therefore both simpler and immune to the key mismatch. The parameter is kept
 * on the accessors so callers and the loader signature stay unchanged.
 */
private val liveAgentRun = java.util.concurrent.atomic.AtomicReference<String?>(null)

/** Records that [runId] is now the in-flight agent turn. */
internal fun MainViewModel.noteAgentRunStarted(runId: String?) {
    if (runId.isNullOrBlank()) return
    liveAgentRun.set(runId)
}

/** The in-flight run, or null when nothing is running. */
@Suppress("UNUSED_PARAMETER")
internal fun MainViewModel.liveAgentRunFor(chatSessionId: String): String? = liveAgentRun.get()

/** Forgets a run once it settled; the finished summary takes over the transcript. */
@Suppress("UNUSED_PARAMETER")
internal fun MainViewModel.forgetAgentRun(chatSessionId: String) {
    liveAgentRun.set(null)
}

fun MainViewModel.selectTab(tab: AppTab) {
    uiStateStore.navigationWriter().update { it.copy(tab = tab) }
    if (tab == AppTab.MODELS) {
        viewModelScope.launch(Dispatchers.IO) {
            refreshRuntimeReadiness(managedRuntimeReadinessPort)
        }
    }
}

internal fun MainViewModel.restorePendingContentImportPreview() =
    contentImportPreviewCoordinator.restorePendingContentImportPreview()

/** Canonical app entry; preview ownership and persistence remain with the content coordinator. */
internal suspend fun MainViewModel.stageContentImportPreview(preview: ContentImportPreview) =
    contentImportPreviewCoordinator.stageContentImportPreview(preview)

internal fun MainViewModel.finishSelectingNewAssistant(assistant: AssistantRecord) {
    assistantProfileCoordinator.finishSelectingNewAssistant(assistant)
}

internal fun MainViewModel.invalidatePendingChatImagePreparation() =
    offlinePromptTranslationAndChatImageCoordinator.invalidatePendingChatImagePreparation()

suspend fun MainViewModel.translateImagePromptPreview(prompt: String): String =
    offlinePromptTranslationAndChatImageCoordinator.translateImagePromptPreview(prompt)

suspend fun MainViewModel.translateImageNegativePromptPreview(prompt: String): String =
    offlinePromptTranslationAndChatImageCoordinator.translateImageNegativePromptPreview(prompt)

internal fun MainViewModel.hostSendChatImageRequestWithPromptBridge(
    visibleUserText: String,
    prompt: String,
    requestedOutputCount: Int? = null,
    allowCloudTranslationFallback: Boolean = false
) = sendChatImageRequestWithPromptBridge(
    visibleUserText = visibleUserText,
    prompt = prompt,
    requestedOutputCount = requestedOutputCount,
    allowCloudTranslationFallback = allowCloudTranslationFallback
)

internal fun MainViewModel.chatImageToolPermissionUiState(): ChatImageToolPermissionUiState =
    offlinePromptTranslationAndChatImageCoordinator.chatImageToolPermissionUiState()

internal fun MainViewModel.continueAssistantImageToolTurn(requestId: String, outputJson: String) =
    assistantImageContinuationCoordinator.continueAssistantImageToolTurn(requestId, outputJson)

internal fun MainViewModel.hostPersistChatSessions(
    sessions: List<ChatSessionRecord>? = null,
    knowledgeBinding: Pair<String, Set<String>>? = null,
    generationRunId: Long? = null
): kotlinx.coroutines.Job? = persistChatSessions(sessions, knowledgeBinding, generationRunId)

internal fun MainViewModel.persistKnowledgeBaseBindings(sessionId: String, knowledgeBaseIds: Set<String>) {
    persistChatSessions(
        sessions = uiStateStore.current.chatSessions,
        knowledgeBinding = sessionId to knowledgeBaseIds
    )
}

internal fun MainViewModel.chatImageOptionsForCurrentSelection(state: MainUiState): LocalImageGenerationOptions =
    chatImageOptionsForCurrentSelectionFor(state)

internal suspend fun MainViewModel.reconcileModelIdentities() =
    mainPostStartupCoordinator.reconcileModelIdentities()

suspend fun MainViewModel.measureImagePromptTokens(
    modelChoiceId: String,
    prompt: String,
): ImagePromptTokenMeasurement? = chatInputAndAttachmentCoordinator.measureImagePromptTokens(
    modelChoiceId = modelChoiceId,
    prompt = prompt
)

suspend fun MainViewModel.createUpscaledImageAsset(
    spec: ImageUpscaleJobSpec,
    result: LocalImageResult,
    requestId: String
): ImageAssetRecord =
    chatImageWorkflowCoordinator.createUpscaledImageAsset(spec, result, requestId)
