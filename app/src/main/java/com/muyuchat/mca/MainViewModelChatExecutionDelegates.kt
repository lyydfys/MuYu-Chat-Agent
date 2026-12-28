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
    if (runId.isBlank() || questionId.isBlank()) return
    viewModelScope.launch {
        runCatching {
            agentWorkspacePorts.runtime.answerQuestion(
                com.muyuchat.core.agent.contract.AnswerAgentQuestion(
                    commandId = "chat-answer-$runId-$expectedRunRevision-$questionId",
                    runId = runId,
                    expectedRunRevision = expectedRunRevision,
                    questionId = questionId,
                    answer = answer
                )
            )
        }.onSuccess { result ->
            if (result is com.muyuchat.core.agent.contract.AgentCommandResult.Rejected) {
                val msg = com.muyuchat.mca.agent.projection.AgentCommandFailureText.of(result.error)
                uiStateStore.uiOperationFeedbackWriter().update { it.copy(statusMessage = "回复未生效：$msg") }
            }
        }.onFailure { failure ->
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            val msg = failure.message?.takeIf { it.isNotBlank() } ?: failure.javaClass.simpleName
            uiStateStore.uiOperationFeedbackWriter().update { it.copy(statusMessage = "回复提交失败：$msg") }
        }
    }
}

private val controlCommandsInFlight = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

/**
 * 从聊天里停止一轮正在执行的 Agent（允许在暂停等待期间紧急停止）。
 */
internal fun MainViewModel.stopAgentRun(runId: String) {
    if (runId.isBlank()) return
    val key = "stop:$runId"
    if (!controlCommandsInFlight.add(key)) return
    viewModelScope.launch {
        try {
            val runtime = runCatching { agentWorkspacePorts.runtime }.getOrNull()
            if (runtime == null) {
                android.util.Log.w("MCA-STOP", "runtime unavailable; stop ignored run=" + runId)
                uiStateStore.uiOperationFeedbackWriter().update { it.copy(statusMessage = "Agent 运行时不可用，未能发送停止。") }
                return@launch
            }
            val snapshot = runCatching {
                runtime.queries.observeRun(runId).first()
            }.getOrNull()
            if (snapshot == null || snapshot.run.runId != runId) {
                android.util.Log.w("MCA-STOP", "no readable snapshot; stop ignored run=" + runId)
                uiStateStore.uiOperationFeedbackWriter().update { it.copy(statusMessage = "未读取到任务状态，未能发送停止，请刷新重试。") }
                return@launch
            }
            val targetRun = snapshot.run
            val wasQueued = targetRun.state == com.muyuchat.core.agent.contract.AgentRunState.QUEUED
            val action = if (wasQueued) "cancel_queued" else "stop"
            android.util.Log.i(
                "MCA-PAUSE-TIMING",
                "MCA-PAUSE-TIMING phase=T0 action=$action run=$runId task=${targetRun.taskId} " +
                    "epoch=${targetRun.epoch} rev=${targetRun.revision} state=${targetRun.state.name}"
            )
            val result = runtime.requestCancel(
                com.muyuchat.core.agent.contract.CancelAgentRun(
                    commandId = "chat-stop-$runId-${targetRun.revision}",
                    runId = runId,
                    expectedRunRevision = targetRun.revision
                )
            )
            android.util.Log.i(
                "MCA-PAUSE-TIMING",
                "MCA-PAUSE-TIMING phase=T1 action=$action run=$runId " +
                    "accepted=${result is com.muyuchat.core.agent.contract.AgentCommandResult.Accepted}"
            )
            android.util.Log.w("MCA-STOP", "cancel sent run=$runId revision=${targetRun.revision} result=$result")
            when (result) {
                is com.muyuchat.core.agent.contract.AgentCommandResult.Accepted -> {
                    if (wasQueued || targetRun.state.isTerminal) {
                        sessionForLiveAgentRun(runId)?.let { sessionId ->
                            LiveAgentRunSessionCache.forget(sessionId, runId)
                        }
                    }
                    val message = if (wasQueued) {
                        "已取消排队中的任务。"
                    } else {
                        "已请求停止任务，正在等待资源释放…"
                    }
                    uiStateStore.uiOperationFeedbackWriter().update { it.copy(statusMessage = message) }
                }
                is com.muyuchat.core.agent.contract.AgentCommandResult.Rejected -> {
                    val msg = com.muyuchat.mca.agent.projection.AgentCommandFailureText.of(result.error)
                    uiStateStore.uiOperationFeedbackWriter().update { it.copy(statusMessage = "停止未生效：$msg") }
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            android.util.Log.w("MCA-STOP", "cancel failed run=$runId ${failure.javaClass.simpleName} ${failure.message}")
            val msg = failure.message?.takeIf { it.isNotBlank() } ?: failure.javaClass.simpleName
            uiStateStore.uiOperationFeedbackWriter().update { it.copy(statusMessage = "停止请求失败：$msg") }
        } finally {
            controlCommandsInFlight.remove(key)
        }
    }
}

/**
 * 接管：暂停这一轮，把手机交回用户。
 */
internal fun MainViewModel.pauseAgentRun(runId: String) {
    if (runId.isBlank()) return
    val key = "pause:$runId"
    if (!controlCommandsInFlight.add(key)) return
    viewModelScope.launch {
        try {
            val runtime = runCatching { agentWorkspacePorts.runtime }.getOrNull()
            if (runtime == null) {
                android.util.Log.w("MCA-TAKEOVER", "runtime unavailable; pause ignored run=" + runId)
                uiStateStore.uiOperationFeedbackWriter().update { it.copy(statusMessage = "Agent 运行时不可用，未能发送暂停。") }
                return@launch
            }
            val snapshot = runCatching {
                runtime.queries.observeRun(runId).first()
            }.getOrNull()
            if (snapshot == null || snapshot.run.runId != runId) {
                android.util.Log.w("MCA-TAKEOVER", "no readable snapshot; pause ignored run=" + runId)
                uiStateStore.uiOperationFeedbackWriter().update { it.copy(statusMessage = "未读取到任务状态，未能发送暂停，请刷新重试。") }
                return@launch
            }
            val targetRun = snapshot.run
            android.util.Log.i(
                "MCA-PAUSE-TIMING",
                "MCA-PAUSE-TIMING phase=T0 action=pause run=$runId task=${targetRun.taskId} " +
                    "epoch=${targetRun.epoch} rev=${targetRun.revision} state=${targetRun.state.name}"
            )
            val result = runtime.requestPause(
                com.muyuchat.core.agent.contract.PauseAgentRun(
                    commandId = "chat-pause-$runId-${targetRun.revision}",
                    runId = runId,
                    expectedRunRevision = targetRun.revision,
                    reason = com.muyuchat.core.agent.contract.AgentPauseReason.USER_REQUESTED
                )
            )
            android.util.Log.i(
                "MCA-PAUSE-TIMING",
                "MCA-PAUSE-TIMING phase=T1 action=pause run=$runId " +
                    "accepted=${result is com.muyuchat.core.agent.contract.AgentCommandResult.Accepted}"
            )
            android.util.Log.w("MCA-TAKEOVER", "pause sent run=$runId revision=${targetRun.revision} result=$result")
            when (result) {
                is com.muyuchat.core.agent.contract.AgentCommandResult.Accepted -> {
                    uiStateStore.uiOperationFeedbackWriter().update { it.copy(statusMessage = "已请求暂停，等待到达安全边界…") }
                }
                is com.muyuchat.core.agent.contract.AgentCommandResult.Rejected -> {
                    val msg = com.muyuchat.mca.agent.projection.AgentCommandFailureText.of(result.error)
                    uiStateStore.uiOperationFeedbackWriter().update { it.copy(statusMessage = "暂停未生效：$msg") }
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            android.util.Log.w("MCA-TAKEOVER", "pause failed run=$runId error=${failure.message}")
            val msg = failure.message?.takeIf { it.isNotBlank() } ?: failure.javaClass.simpleName
            uiStateStore.uiOperationFeedbackWriter().update { it.copy(statusMessage = "暂停请求失败：$msg") }
        } finally {
            controlCommandsInFlight.remove(key)
        }
    }
}

/**
 * 接管完继续：防连点，并将后继 run 精确绑定到原会话。
 */
internal fun MainViewModel.continueAgentRun(runId: String) {
    if (runId.isBlank()) return
    val key = "continue:$runId"
    if (!controlCommandsInFlight.add(key)) return
    viewModelScope.launch {
        try {
            val runtime = runCatching { agentWorkspacePorts.runtime }.getOrNull()
            if (runtime == null) {
                android.util.Log.w("MCA-TAKEOVER", "runtime unavailable; continue ignored run=" + runId)
                uiStateStore.uiOperationFeedbackWriter().update { it.copy(statusMessage = "Agent 运行时不可用，未能继续任务。") }
                return@launch
            }
            val snapshot = runCatching { runtime.queries.observeRun(runId).first() }.getOrNull()
            if (snapshot == null) {
                android.util.Log.w("MCA-TAKEOVER", "no readable snapshot; continue ignored run=" + runId)
                uiStateStore.uiOperationFeedbackWriter().update { it.copy(statusMessage = "未读取到任务快照，请刷新后重试。") }
                return@launch
            }
            val result = runtime.continueTask(
                com.muyuchat.core.agent.contract.ContinueAgentTask(
                    commandId = "chat-continue-$runId-${snapshot.task.revision}",
                    taskId = snapshot.task.taskId,
                    expectedTaskRevision = snapshot.task.revision
                )
            )
            android.util.Log.w("MCA-TAKEOVER", "continue sent run=$runId task=${snapshot.task.taskId} result=$result")
            when (result) {
                is com.muyuchat.core.agent.contract.AgentCommandResult.Accepted -> {
                    val successorId = result.runId
                    val sessionForOldRun = sessionForLiveAgentRun(runId)
                    if (!successorId.isNullOrBlank() && !sessionForOldRun.isNullOrBlank()) {
                        forgetAgentRun(sessionForOldRun, runId)
                        noteAgentRunStarted(
                            runId = successorId,
                            chatSessionId = sessionForOldRun,
                            priorityBucket = 3,
                            isQueued = true
                        )
                    }
                    uiStateStore.uiOperationFeedbackWriter().update { it.copy(statusMessage = "已创建续跑任务，正在重新观察状态…") }
                }
                is com.muyuchat.core.agent.contract.AgentCommandResult.Rejected -> {
                    val msg = com.muyuchat.mca.agent.projection.AgentCommandFailureText.of(result.error)
                    uiStateStore.uiOperationFeedbackWriter().update { it.copy(statusMessage = "继续未生效：$msg") }
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            android.util.Log.w("MCA-TAKEOVER", "continue failed run=$runId error=${failure.message}")
            val msg = failure.message?.takeIf { it.isNotBlank() } ?: failure.javaClass.simpleName
            uiStateStore.uiOperationFeedbackWriter().update { it.copy(statusMessage = "继续请求失败：$msg") }
        } finally {
            controlCommandsInFlight.remove(key)
        }
    }
}

internal fun MainViewModel.submitAgentApprovalDecision(
    runId: String,
    expectedRunRevision: Long,
    approvalId: String,
    allow: Boolean
) {
    if (runId.isBlank() || approvalId.isBlank()) return
    val key = "approval:$runId:$approvalId"
    if (!controlCommandsInFlight.add(key)) return
    viewModelScope.launch {
        try {
            val result = agentWorkspacePorts.runtime.resolveApproval(
                com.muyuchat.core.agent.contract.ResolveAgentApproval(
                    commandId = "chat-approval-$runId-$expectedRunRevision-$approvalId",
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
            if (result is com.muyuchat.core.agent.contract.AgentCommandResult.Rejected) {
                val msg = com.muyuchat.mca.agent.projection.AgentCommandFailureText.of(result.error)
                uiStateStore.uiOperationFeedbackWriter().update { it.copy(statusMessage = "审批未生效：$msg") }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            val msg = failure.message?.takeIf { it.isNotBlank() } ?: failure.javaClass.simpleName
            uiStateStore.uiOperationFeedbackWriter().update { it.copy(statusMessage = "审批提交失败：$msg") }
        } finally {
            controlCommandsInFlight.remove(key)
        }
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
 * 会话绑定的多任务内存运行投影（D97 / ISS-V25-03）。
 *
 * 从单槽 `Map<String, String>` 升级为每会话多 run 跟踪：
 * - 按 `chatSessionId` 精确索引，空字符串绝不共享；
 * - 显式传入状态优先级时，`QUEUED` (3) / `PAUSED` (2) 绝不覆盖 `RUNNING` (1) / `WAITING_*` (0)；
 * - 无状态参数的兼容调用在会话内已有显式跟踪 run 时不会覆盖或降级活跃 run；
 *   仅在会话只含历史无状态条目时保持兼容替换语义；
 * - 清理时校验 `(chatSessionId, expectedRunId)`，只移除目标 run，其余活跃 run 自动顶上。
 * - 权威来源仍是持久化的任务→会话绑定与 journal 查询，这里只是当前进程内的快速投影缓存。
 */
internal object LiveAgentRunSessionCache {
    private data class RunEntry(
        val runId: String,
        val priorityBucket: Int,
        val sequence: Long,
        val isQueued: Boolean,
        val explicitlyTracked: Boolean
    )

    private val bySession = LinkedHashMap<String, LinkedHashMap<String, RunEntry>>()
    private var nextSequence = 0L

    @Synchronized
    fun record(chatSessionId: String?, runId: String?) {
        if (chatSessionId.isNullOrBlank() || runId.isNullOrBlank()) return
        val sessionRuns = bySession.getOrPut(chatSessionId) { LinkedHashMap() }
        val existing = sessionRuns[runId]
        if (existing != null && existing.explicitlyTracked) {
            sessionRuns[runId] = existing.copy(sequence = ++nextSequence)
            return
        }
        val hasTrackedRuns = sessionRuns.values.any { it.explicitlyTracked }
        if (hasTrackedRuns) {
            // Never let a state-less submission blindly clobber an actively tracked run.
            sessionRuns[runId] = RunEntry(
                runId = runId,
                priorityBucket = 3,
                sequence = ++nextSequence,
                isQueued = true,
                explicitlyTracked = false
            )
            return
        }
        sessionRuns.clear()
        sessionRuns[runId] = RunEntry(
            runId = runId,
            priorityBucket = 1,
            sequence = ++nextSequence,
            isQueued = false,
            explicitlyTracked = false
        )
    }

    @Synchronized
    fun record(
        chatSessionId: String?,
        runId: String?,
        priorityBucket: Int,
        isQueued: Boolean = priorityBucket >= 3
    ) {
        if (chatSessionId.isNullOrBlank() || runId.isNullOrBlank()) return
        val sessionRuns = bySession.getOrPut(chatSessionId) { LinkedHashMap() }
        sessionRuns[runId] = RunEntry(
            runId = runId,
            priorityBucket = priorityBucket,
            sequence = ++nextSequence,
            isQueued = isQueued,
            explicitlyTracked = true
        )
    }

    @Synchronized
    fun get(chatSessionId: String?): String? {
        if (chatSessionId.isNullOrBlank()) return null
        return orderedRunsLocked(chatSessionId).firstOrNull()
    }

    @Synchronized
    fun runsFor(chatSessionId: String?): List<String> {
        if (chatSessionId.isNullOrBlank()) return emptyList()
        return orderedRunsLocked(chatSessionId)
    }

    @Synchronized
    fun sessionFor(runId: String): String? {
        if (runId.isBlank()) return null
        return bySession.entries.firstOrNull { (_, runs) -> runs.containsKey(runId) }?.key
    }

    @Synchronized
    fun forget(chatSessionId: String?, expectedRunId: String? = null): Boolean {
        if (chatSessionId.isNullOrBlank()) return false
        if (expectedRunId.isNullOrBlank()) {
            return bySession.remove(chatSessionId) != null
        }
        val sessionRuns = bySession[chatSessionId] ?: return false
        val removed = sessionRuns.remove(expectedRunId) != null
        if (sessionRuns.isEmpty()) bySession.remove(chatSessionId)
        return removed
    }

    @Synchronized
    fun clearForTests() {
        bySession.clear()
        nextSequence = 0L
    }

    private fun orderedRunsLocked(chatSessionId: String): List<String> {
        val sessionRuns = bySession[chatSessionId] ?: return emptyList()
        return sessionRuns.values
            .sortedWith(
                compareBy<RunEntry> { it.priorityBucket }
                    .thenByDescending { it.sequence }
                    .thenBy { it.runId }
            )
            .map { it.runId }
    }
}

private fun sessionForLiveAgentRun(runId: String): String? = LiveAgentRunSessionCache.sessionFor(runId)

/** Records that [runId] is now an in-flight agent turn bound to [chatSessionId]. */
internal fun MainViewModel.noteAgentRunStarted(
    runId: String?,
    chatSessionId: String? = uiStateStore.current.activeChatSessionId,
    priorityBucket: Int? = null,
    isQueued: Boolean? = null
) {
    if (priorityBucket != null || isQueued != null) {
        val resolvedPriority = priorityBucket ?: if (isQueued == true) 3 else 1
        LiveAgentRunSessionCache.record(
            chatSessionId = chatSessionId,
            runId = runId,
            priorityBucket = resolvedPriority,
            isQueued = isQueued ?: (resolvedPriority >= 3)
        )
    } else {
        LiveAgentRunSessionCache.record(chatSessionId, runId)
    }
}

/** The in-flight run bound to [chatSessionId], or null when blank or none is tracked. */
internal fun MainViewModel.liveAgentRunFor(chatSessionId: String): String? =
    LiveAgentRunSessionCache.get(chatSessionId)

internal suspend fun MainViewModel.recoverLiveAgentRunFor(chatSessionId: String): String? {
    if (chatSessionId.isBlank()) return null
    val runtime = runCatching { agentWorkspacePorts.runtime }.getOrNull() ?: return null
    return runCatching { runtime.currentRunIdForSession(chatSessionId, RECOVERY_SCAN_LIMIT) }.getOrNull()
}

/** 恢复扫描上限；与启动恢复同量级，避免一次轮询扫描过多行。 */
private const val RECOVERY_SCAN_LIMIT: Int = 20

/** Forgets a run once it settled, guarded by exact `(chatSessionId, expectedRunId)`. */
internal fun MainViewModel.forgetAgentRun(chatSessionId: String, expectedRunId: String? = null) {
    LiveAgentRunSessionCache.forget(chatSessionId, expectedRunId)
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
