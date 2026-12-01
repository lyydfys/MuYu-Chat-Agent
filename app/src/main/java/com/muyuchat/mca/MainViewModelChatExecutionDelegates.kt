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
import kotlinx.coroutines.flow.first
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
    preflightCompression: com.muyuchat.core.engine.ContextCompressionResult? = null,
    presetPromptPlan: TavernPresetPromptPlan? = null
): Boolean = startGeneration(
    requestMessages = requestMessages,
    reservation = reservation,
    toolExchanges = toolExchanges,
    paramsOverride = paramsOverride,
    offerAssistantImageTool = offerAssistantImageTool,
    chatModelIdOverride = chatModelIdOverride,
    continuationRequestId = continuationRequestId,
    preflightCompression = preflightCompression,
    presetPromptPlan = presetPromptPlan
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
/**
 * 从聊天里停止一轮正在执行的 Agent。
 *
 * ## revision 为什么在点击时现读
 *
 * `CancelAgentRun` 带 `expectedRunRevision`，而 run 每提交一步 revision 就前进。
 * 沿用渲染时的旧值会让 owner 直接拒绝，表现为"按了停止但没停"。
 *
 * ## 每一档都记日志
 *
 * 「点了停止却没停」是这条链路最糟的失败形态；静默吞异常会让它无法排查。
 */
internal fun MainViewModel.stopAgentRun(runId: String) {
    if (runId.isBlank()) return
    viewModelScope.launch {
        val runtime = runCatching { agentWorkspacePorts.runtime }.getOrNull()
        if (runtime == null) {
            android.util.Log.w("MCA-STOP", "runtime unavailable; stop ignored run=" + runId)
            return@launch
        }
        val revision = runCatching {
            runtime.queries.observeRun(runId).first().run.revision
        }.getOrNull()
        if (revision == null) {
            android.util.Log.w("MCA-STOP", "no readable snapshot; stop ignored run=" + runId)
            return@launch
        }
        runCatching {
            runtime.requestCancel(
                com.muyuchat.core.agent.contract.CancelAgentRun(
                    commandId = "chat-stop-" + runId + "-" + revision,
                    runId = runId,
                    expectedRunRevision = revision
                )
            )
        }.onSuccess { result ->
            android.util.Log.w("MCA-STOP", "cancel sent run=" + runId + " revision=" + revision + " result=" + result)
        }.onFailure { failure ->
            android.util.Log.w("MCA-STOP", "cancel failed run=" + runId + " revision=" + revision +
                " " + failure.javaClass.simpleName + " " + failure.message)
        }
    }
}

/**
 * 接管：暂停这一轮，把手机交回用户。
 *
 * ## 为什么这条命令存在
 *
 * `device.screen`/`device.virtual_screen` 能做的事有一类永远不该由 Agent 自己做：输入密码、
 * 收验证码、扫码付款、以及需要指纹/面容确认的步骤。以前聊天里只有「停止」，用户被要求
 * "你自己去操作"时只能把整轮杀掉，之前的步骤全废。
 *
 * 暂停把手机交给用户，做完再「继续」（见 [continueAgentRun]）——两个动作合起来才算"接管"。
 *
 * revision 同样在点击时现读：暂停命令带 `expectedRunRevision`，用渲染时的旧值会被 owner 拒绝。
 */
internal fun MainViewModel.pauseAgentRun(runId: String) {
    if (runId.isBlank()) return
    viewModelScope.launch {
        val runtime = runCatching { agentWorkspacePorts.runtime }.getOrNull()
        if (runtime == null) {
            android.util.Log.w("MCA-TAKEOVER", "runtime unavailable; pause ignored run=" + runId)
            return@launch
        }
        val revision = runCatching {
            runtime.queries.observeRun(runId).first().run.revision
        }.getOrNull()
        if (revision == null) {
            android.util.Log.w("MCA-TAKEOVER", "no readable snapshot; pause ignored run=" + runId)
            return@launch
        }
        runCatching {
            runtime.requestPause(
                com.muyuchat.core.agent.contract.PauseAgentRun(
                    commandId = "chat-pause-" + runId + "-" + revision,
                    runId = runId,
                    expectedRunRevision = revision,
                    reason = com.muyuchat.core.agent.contract.AgentPauseReason.USER_REQUESTED
                )
            )
        }.onSuccess { result ->
            android.util.Log.w("MCA-TAKEOVER", "pause sent run=" + runId + " revision=" + revision + " result=" + result)
        }.onFailure { failure ->
            android.util.Log.w("MCA-TAKEOVER", "pause failed run=" + runId + " error=" + failure.message)
        }
    }
}

/**
 * 接管完继续：把暂停的这条 run 以新的后继 run 续起来。
 *
 * 走的是既有的 `ContinueAgentTask`（与 Agent 任务页同一个命令）：暂停时写的交接摘要会成为
 * 新 run 的起点，所以"我登录好了，接着干"真的能接着干，而不是从头再来。
 */
internal fun MainViewModel.continueAgentRun(runId: String) {
    if (runId.isBlank()) return
    viewModelScope.launch {
        val runtime = runCatching { agentWorkspacePorts.runtime }.getOrNull()
        if (runtime == null) {
            android.util.Log.w("MCA-TAKEOVER", "runtime unavailable; continue ignored run=" + runId)
            return@launch
        }
        val snapshot = runCatching { runtime.queries.observeRun(runId).first() }.getOrNull()
        if (snapshot == null) {
            android.util.Log.w("MCA-TAKEOVER", "no readable snapshot; continue ignored run=" + runId)
            return@launch
        }
        runCatching {
            runtime.continueTask(
                com.muyuchat.core.agent.contract.ContinueAgentTask(
                    commandId = "chat-continue-" + runId + "-" + snapshot.task.revision,
                    taskId = snapshot.task.taskId,
                    expectedTaskRevision = snapshot.task.revision
                )
            )
        }.onSuccess { result ->
            android.util.Log.w("MCA-TAKEOVER", "continue sent run=" + runId + " task=" + snapshot.task.taskId + " result=" + result)
        }.onFailure { failure ->
            android.util.Log.w("MCA-TAKEOVER", "continue failed run=" + runId + " error=" + failure.message)
        }
    }
}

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

/**
 * 内存里没有时，从库里找回这个会话的非终态 run。
 *
 * ## 为什么这个回退必须有
 *
 * [liveAgentRun] 只在"本进程刚发出这一轮"时非空。用户清后台、系统回收或崩溃重启之后它归 null，
 * 而数据库里那条 run 可能仍是 `RUNNING` —— 于是运行卡查不到 run：卡片不渲染、轨迹入口不出现，
 * 界面上只剩一条每秒重复的 `MCA-LIVE: no live run id`，而 run 就那样悬着。
 *
 * 2026-11-12 真机上正是这个状态：库里有一条 RUNNING，界面什么也没有。
 *
 * ## 反查所需的信息都已持久化
 *
 * - `run → taskId`：journal 的 `readRun`；
 * - `taskId → chatSessionId`：[com.muyuchat.mca.agent.projection.AgentTaskChatBindingStore]（文件型、
 *   原子写、`all()` 可取全表）。
 *
 * 所以这里不需要新建恢复机制，只补一次"内存空了就查库"。选择口径放在
 * [com.muyuchat.mca.agent.projection.AgentLiveRunFallback] 的纯函数里，便于用 JVM 测试钉住。
 *
 * ## 失败时返回 null，而不是抛出
 *
 * 这个函数在轮询路径上每秒被调用一次。一次读库失败只应让卡片继续不显示，
 * 不该把界面拖进异常路径。
 */
internal suspend fun MainViewModel.recoverLiveAgentRunFor(chatSessionId: String): String? {
    if (chatSessionId.isBlank()) return null
    val runtime = runCatching { agentWorkspacePorts.runtime }.getOrNull() ?: return null
    return runCatching { runtime.currentRunIdForSession(chatSessionId, RECOVERY_SCAN_LIMIT) }.getOrNull()
}

/** 恢复扫描上限；与启动恢复同量级，避免一次轮询扫描过多行。 */
private const val RECOVERY_SCAN_LIMIT: Int = 20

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
