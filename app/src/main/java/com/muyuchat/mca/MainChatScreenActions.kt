package com.muyuchat.mca

import com.muyuchat.core.chat.agent.surface.ChatAgentTaskActions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import com.muyuchat.mca.presentation.toLocalImagePreviewOptions
import com.muyuchat.feature.chat.AssistantEditorDraft
import com.muyuchat.feature.chat.ChatContentActions
import com.muyuchat.feature.chat.ChatConversationActions
import com.muyuchat.feature.chat.ChatGenerationActions
import com.muyuchat.feature.chat.ChatImageActions
import com.muyuchat.feature.agent.workspace.AgentDocumentLauncher
import com.muyuchat.feature.chat.ChatScreenActions
import com.muyuchat.feature.chat.ChatShellActions
import com.muyuchat.feature.chat.ChatVoiceInputUiState
import com.muyuchat.feature.chat.ImageGenerationUiLoraSelection
import com.muyuchat.feature.chat.ImageGenerationUiOptions
import com.muyuchat.feature.chat.WorldBookImportScope

/**
 * The chat page's actions, assembled once instead of inline in the composition root.
 *
 * This was 204 lines in the middle of `MainActivity`'s chat call site -- the single longest piece of
 * wiring there. It is a pure move: every lambda is the one that was there before, in the same order,
 * with the same receiver.
 *
 * Two things the old inline block captured are explicit parameters now. Five are callbacks the
 * enclosing composable owned; four are the shell bits the chat page drives but does not own -- three
 * `rememberSaveable` flags it only ever writes, plus the tab switch it calls. Passing the setters
 * keeps that state owned by `MainActivity`: the single-writer rule is intact and nothing is copied.
 *
 * ## P03: one stable bundle instead of 96 fresh lambdas per frame
 *
 * The chat page receives this bundle through `ChatRoute`/`ChatViewModel`. Rebuilding it every
 * composition also rebuilt `ChatViewModel.screenActions` (its identity check is `!==`), so a
 * streaming frame re-created ninety-six lambdas even though none of the covered intents changed.
 * [rememberMainChatScreenActions] now builds the bundle once per (viewModel, host) pair and keeps
 * only the **host callbacks** up to date:
 *
 * - Host callbacks (tab switch, import/export launchers, menu setters) are published to
 *   [MainChatScreenActionHost] in a `SideEffect`, i.e. only after a successful composition, and
 *   every wrapper reads the host field **at invocation time**. A lambda that ran during composition
 *   could see a half-published bundle; an event handler cannot run before the frame is applied.
 * - The only state-dependent intent, `onGenerateImagePrompt`, now resolves the current LoRA
 *   snapshot from the owner (`viewModel.uiState.value.localImageLoras`) when the user triggers it,
 *   exactly like the rest of the business validation that already lives behind the owner. No UI
 *   state is captured, frozen, or copied into the action bundle.
 * - Availability/nullability shape does not change: the three nullable translation/token-measure
 *   capabilities are always the same non-null owner methods, so a stable bundle cannot hide or
 *   invent an action.
 *
 * Nothing here writes business state, starts work, or renders. The side effect only publishes the
 * latest already-created callbacks; it executes no business action.
 */
@Composable
internal fun rememberMainChatScreenActions(
    viewModel: MainViewModel,
    /**
     * Host-owned SAF pickers. `feature:chat` cannot create an ActivityResultLauncher, so the import
     * intent arrives here as a capability instead of being constructed in the feature module.
     */
    documentLauncher: AgentDocumentLauncher,
    onExportChatSession: (String) -> Unit,
    onImportAssistantCardFile: () -> Unit,
    onImportKnowledgeDocument: (String) -> Unit,
    onImportLocalImageModel: () -> Unit,
    onRefreshLocalImageCapabilities: () -> Unit = {},
    onImportWorldBookFile: (WorldBookImportScope) -> Unit,
    requestModelImport: () -> Unit,
    onTab: (AppTab) -> Unit,
    setAppMenuOpen: (Boolean) -> Unit,
    setStartModelsInRecommended: (Boolean) -> Unit,
    setStartSettingsInWebSearch: (Boolean) -> Unit,
): ChatScreenActions {
    val host = remember { MainChatScreenActionHost() }
    // The microphone capability is composed here because only an Activity can register the
    // permission launcher; `feature:chat` receives it as a typed value and shows nothing when the
    // device turns out to have no recognizer.
    val voiceInput = rememberMcaVoiceInputUiState()
    SideEffect {
        host.onExportChatSession = onExportChatSession
        host.onImportAssistantCardFile = onImportAssistantCardFile
        host.onImportKnowledgeDocument = onImportKnowledgeDocument
        host.onImportLocalImageModel = onImportLocalImageModel
        host.onRefreshLocalImageCapabilities = onRefreshLocalImageCapabilities
        host.onImportWorldBookFile = onImportWorldBookFile
        host.requestModelImport = requestModelImport
        host.onTab = onTab
        host.setAppMenuOpen = setAppMenuOpen
        host.setStartModelsInRecommended = setStartModelsInRecommended
        host.setStartSettingsInWebSearch = setStartSettingsInWebSearch
        host.documentLauncher = documentLauncher
    }
    return remember(viewModel, host, voiceInput) { mainChatScreenActions(viewModel, host, voiceInput) }
}

/**
 * The latest host callbacks, published after each successful composition.
 *
 * Holds callbacks only -- no screen state, no business owner, no ability to write state. The
 * wrappers in [mainChatScreenActions] read these fields when an intent fires, so a rebuilt caller
 * lambda never leaves a stale sink behind an action.
 */
internal class MainChatScreenActionHost {
    var onExportChatSession: (String) -> Unit = {}
    var onImportAssistantCardFile: () -> Unit = {}
    var onImportKnowledgeDocument: (String) -> Unit = {}
    var onImportLocalImageModel: () -> Unit = {}
    var onRefreshLocalImageCapabilities: () -> Unit = {}
    var onImportWorldBookFile: (WorldBookImportScope) -> Unit = {}
    var requestModelImport: () -> Unit = {}
    var onTab: (AppTab) -> Unit = {}
    var setAppMenuOpen: (Boolean) -> Unit = {}
    var setStartModelsInRecommended: (Boolean) -> Unit = {}
    var setStartSettingsInWebSearch: (Boolean) -> Unit = {}
    var documentLauncher: AgentDocumentLauncher = AgentDocumentLauncher.Unavailable
}

/**
 * Builds the bundle once; every host-callback wrapper reads [host] at invocation time and every
 * owner intent is a direct `viewModel` reference. The one state-dependent intent resolves the
 * current owner snapshot when it runs (see the class comment above).
 */
internal fun mainChatScreenActions(
    viewModel: MainViewModel,
    host: MainChatScreenActionHost,
    /** Hold-to-talk capability, resolved in the composition where the permission launcher lives. */
    voiceInput: ChatVoiceInputUiState = ChatVoiceInputUiState.Unavailable,
): ChatScreenActions = ChatScreenActions(
        conversation = ChatConversationActions(
            onClearHistory = viewModel::clearChatHistory,
            onDeleteConversation = viewModel::deleteChatSession,
            onDeleteLastTurn = viewModel::deleteLastConversationTurn,
            onDeleteMessage = viewModel::deleteMessageAt,
            onExportConversation = { sessionId -> host.onExportChatSession(sessionId) },
            onRenameConversation = viewModel::renameChatSession,
            onSelectConversation = viewModel::selectChatSession,
            onTogglePinConversation = viewModel::toggleChatSessionPinned,
            onTogglePinMessage = viewModel::toggleMessagePinned,
            onBranchMixedConversation = viewModel::branchMixedChatSession,
            onCreateConversationForAssistant = viewModel::createChatForAssistant,
            onRegenerate = viewModel::regenerateLastResponse,
            onRequestContextCompression = viewModel::requestContextCompression,
            onSetContextCompressionThreshold = viewModel::setContextCompressionThreshold,
            onSetContextSummaryModel = viewModel::setContextSummaryModel,
            onUndoContextSummary = viewModel::undoContextSummary,
            onSearchContextSummarySources = viewModel::contextSummaryEvidenceForQuery,
            onMessageIntent = viewModel::handleChatMessageIntent,
            onEditAndResend = viewModel::editAndResendMessage,
            // Expanding an agent turn reads that run's event page on demand. The chat never gets a
            // live subscription: a finished turn's steps do not change, and one query per expanded
            // bubble beats one open flow per agent message in every conversation.
            agentTraceLoader = com.muyuchat.mca.agent.projection.RoomAgentTraceLoader(
                queries = viewModel.agentWorkspacePorts.runtime.queries,
                // 轨迹展开时左列说人话（"读取文件"），与运行卡同一套 token。
                // 一次查询取本 run 全部调用，按 invocationId 对上事件 causationId。
                toolKeyByCausation = { runId ->
                    (viewModel.agentWorkspacePorts.runtime.queries as? com.muyuchat.mca.agent.data.RoomAgentWorkspaceQueries)
                        ?.invocationToolKeysByInvocation(runId)
                        .orEmpty()
                },
                // 一次性快照：展开轨迹时不做订阅，直接读当前行。走 Flow 会等 invalidation
                // tracker 首次推送，真机上因此把"正在读取轨迹…"卡成了死界面。
                snapshotFor = { runId ->
                    (viewModel.agentWorkspacePorts.runtime.queries as? com.muyuchat.mca.agent.data.RoomAgentWorkspaceQueries)
                        ?.snapshotOnce(runId)
                }
            ),
            agentInteractionLoader =
                com.muyuchat.mca.agent.projection.RoomAgentInteractionLoader(
                    viewModel.agentWorkspacePorts.runtime.queries
                ),
            // Both commands are optimistic-concurrency writes; the revision travels with the card
            // so the decision is applied against the state the user actually saw.
            onAnswerAgentQuestion = { runId, revision, questionId, answer ->
                viewModel.submitAgentQuestionAnswer(runId, revision, questionId, answer)
            },
            onResolveAgentApproval = { runId, revision, approvalId, allow ->
                viewModel.submitAgentApprovalDecision(runId, revision, approvalId, allow)
            },
            // 聊天里的「停止」：与通知栏走同一条 CancelAgentRun，revision 在点击时现读。
            onStopAgentRun = { runId -> viewModel.stopAgentRun(runId)
            },
            // 接管：暂停把手机交回用户；继续用暂停时写的交接摘要续跑（同一 task 的后继 run）。
            onPauseAgentRun = { runId -> viewModel.pauseAgentRun(runId) },
            onContinueAgentRun = { runId -> viewModel.continueAgentRun(runId) },
            // A submitted agent turn is invisible until its summary lands, which reads as a frozen
            // chat. This reports the in-flight run so the transcript can show it working.
            agentLiveRunLoader = com.muyuchat.mca.agent.projection.RoomAgentLiveRunLoader(
                queries = viewModel.agentWorkspacePorts.runtime.queries,
                // 内存优先，空了回退查库：进程被杀后 `liveAgentRun` 归 null，而库里那条 run
                // 仍是 RUNNING —— 不回退的话运行卡永远查不到它（真机上每秒一条
                // `MCA-LIVE: no live run id`，卡片与轨迹入口都不出现）。
                runIdFor = { sessionId ->
                    val focusedForSession = com.muyuchat.mca.agent.live.AgentLiveController.state.value
                        .registeredRuns.firstOrNull { it.isFocused && it.chatId == sessionId }?.runId
                    focusedForSession
                        ?: viewModel.liveAgentRunFor(sessionId)
                        ?: viewModel.recoverLiveAgentRunFor(sessionId)
                },
                onSettled = { sessionId -> viewModel.forgetAgentRun(sessionId) },
                onSettledRun = { sessionId, settledRunId ->
                    viewModel.forgetAgentRun(sessionId, settledRunId)
                },
                // 同一会话还有几条在等：卡片只显示一条，其余的要靠这个数字才可见。
                otherAwaitingFor = { runId, sessionId ->
                    viewModel.agentWorkspacePorts.runtime.parkedRunCountForSession(
                        chatSessionId = sessionId,
                        excludeRunId = runId
                    )
                },
                // Room-backed so the card can name the tool ("读取文件") rather than only counting
                // steps. The queries interface deliberately does not grow this: it is a contract
                // in `core:agent-contract`, and the table read is an app-data concern.
                toolKeysFor = { runId ->
                    (viewModel.agentWorkspacePorts.runtime.queries as? com.muyuchat.mca.agent.data.RoomAgentWorkspaceQueries)
                        ?.toolKeysByStep(runId)
                        .orEmpty()
                },
                // 「排队中 · 前面还有 N 个任务」：单槽调度下，只有这个数字能让"排队"和"卡死"
                // 区分开。同样是 app 数据层的表读取，所以走 lambda 而不是往契约里加成员。
                queueAheadOf = { runId ->
                    (viewModel.agentWorkspacePorts.runtime.queries as? com.muyuchat.mca.agent.data.RoomAgentWorkspaceQueries)
                        ?.activeRunsAheadOf(runId)
                },
                queuedInterjectionsFor = { runId ->
                    viewModel.agentWorkspacePorts.runtime.queuedInterjectionsForRun(runId).map { entry ->
                        com.muyuchat.core.chat.agent.surface.ChatAgentQueuedInterjectionUi(
                            interjectionId = entry.id,
                            text = entry.text,
                            version = entry.version,
                            statusToken = entry.status.name
                        )
                    }
                }
            ),
            // 任务详情的实现由 app 注入：feature:chat 只持有槽位，避免复制 699 行的详情页。
            agentTaskDetail = { taskId, onClose ->
                McaAgentTaskDetail(viewModel = viewModel, taskId = taskId, onClose = onClose)
            },
        ),
        generation = ChatGenerationActions(
            onInputChange = viewModel::onInputChange,
            onSend = viewModel::sendMessage,
            onSendImagePrompt = viewModel::sendChatImagePrompt,
            onStop = viewModel::stopGeneration,
            onGenerationParamsChange = viewModel::updateParams,
            onReasoningModeChange = viewModel::updateReasoningMode,
            onCloudReasoningModeLocked = viewModel::showCloudReasoningModeLocked,
            onModelBackendChange = { modelId, backendId ->
                    viewModel.updateModelBackendPreference(modelId, backendId)
                },
            onLoadModel = viewModel::selectChatModel,
            onUploadFile = viewModel::attachFile,
            onQuoteMessage = viewModel::setQuotedMessage,
            releaseGenerationImageGrantsIfCoordinatorIdle =
                    viewModel::releaseGenerationImageGrantsIfCoordinatorIdle,
        ),
        content = ChatContentActions(
            onDeleteAssistant = viewModel::deleteAssistant,
            onSaveAssistant = { draft: AssistantEditorDraft ->
                    viewModel.saveAssistantProfile(
                        id = draft.id,
                        name = draft.name,
                        avatar = draft.avatar,
                        tag = draft.tag,
                        systemPrompt = draft.systemPrompt,
                        defaultModelMode = draft.defaultModelMode,
                        defaultModelId = draft.defaultModelId?.removePrefix(MainViewModel.CLOUD_MODEL_CHOICE_PREFIX),
                        temperature = draft.temperature,
                        topP = draft.topP,
                        nPredict = draft.nPredict,
                        topK = draft.topK,
                        minP = draft.minP,
                        repeatPenalty = draft.repeatPenalty,
                        presencePenalty = draft.presencePenalty,
                        frequencyPenalty = draft.frequencyPenalty,
                        stopWords = draft.stopWords,
                        reasoningMode = draft.reasoningMode,
                        memoryEnabled = draft.memoryEnabled,
                        memorySummaryInterval = draft.memorySummaryInterval,
                        webSearchEnabled = draft.webSearchEnabled,
                        fileContextEnabled = draft.fileContextEnabled,
                        generationOverrideFields = draft.generationOverrideFields
                    )
                },
            onSelectAssistant = viewModel::selectAssistant,
            onImportAssistantCard = viewModel::importAssistantCard,
            onImportAssistantCardFile = { host.onImportAssistantCardFile() },
            onDeleteWorldBook = viewModel::deleteWorldBook,
            onSetWorldBookEnabled = viewModel::setWorldBookEnabled,
            onImportWorldBookFile = { scope -> host.onImportWorldBookFile(scope) },
            onCreateKnowledgeBase = { name -> viewModel.createKnowledgeBase(name) },
            onDeleteKnowledgeBase = viewModel::deleteKnowledgeBase,
            onImportKnowledgeDocument = { knowledgeBaseId -> host.onImportKnowledgeDocument(knowledgeBaseId) },
            onSetKnowledgeBaseSelected = viewModel::setKnowledgeBaseSelected,
            onDeleteAssistantMemory = viewModel::deleteAssistantMemory,
            onUpsertAssistantMemory = viewModel::upsertAssistantMemory,
        ),
        image = ChatImageActions(
            onApproveChatImageRequest = viewModel::approveChatImageRequest,
            onRejectChatImageRequest = viewModel::rejectChatImageRequest,
            onRetryChatImageRequest = viewModel::retryChatImageGeneration,
            onCancelChatImageGeneration = viewModel::cancelChatImageGeneration,
            onCancelImageGeneration = viewModel::cancelImageGeneration,
            onChatImageLoraSelectionChange = { selections ->
                    viewModel.updateChatImageLoraSelection(
                        selections?.map { selection -> selection.id to selection.multiplier }
                    )
                },
            onConfirmImageTranslationDraft = viewModel::confirmChatImageTranslationDraft,
            onCancelImageTranslationDraft = viewModel::cancelChatImageTranslationDraft,
            onResolveImageActionDraft = viewModel::resolveChatImageActionDraft,
            onDeleteImageAsset = viewModel::deleteImageAsset,
            onDeleteImageAssets = viewModel::deleteImageAssets,
            onDeleteImageLora = viewModel::deleteLocalImageLora,
            onDeleteImageTextualInversion = viewModel::deleteLocalImageTextualInversion,
            onDeleteImageUpscaler = viewModel::deleteLocalImageUpscaler,
            onExportImageLibraryBackup = viewModel::exportImageLibraryBackup,
            onImportImageLibraryBackup = viewModel::importImageLibraryBackup,
            onCancelImageLibraryBackup = viewModel::cancelImageLibraryBackup,
            onImportImageLora = viewModel::importLocalImageLora,
            onImportImageModel = { host.onImportLocalImageModel() },
            onImportImageTextualInversion = viewModel::importLocalImageTextualInversion,
            onImportImageUpscaler = viewModel::importLocalImageUpscaler,
            onSelectImageModel = viewModel::selectImageGenerationModel,
            onSelectImageUpscaler = viewModel::selectLocalImageUpscaler,
            onSetImageAssetFavorite = viewModel::setImageAssetFavorite,
            onUpscaleImageAsset = viewModel::upscaleImageAsset,
            onUpscaleExternalPhoto = viewModel::upscaleExternalPhoto,
            onCancelImageUpscale = viewModel::cancelImageUpscale,
            onRecreateImageAsset = viewModel::recreateImageAsset,
            onRetryImageGeneration = viewModel::retryImageGeneration,
            onUseImageAsset = viewModel::useImageAsset,
            onGenerateImagePrompt = { prompt, uiOptions ->
                    submitChatImageFromUi(
                        prompt = prompt,
                        uiOptions = uiOptions,
                        currentLocalLoras = { viewModel.uiState.value.localImageLoras },
                        onMissingLocalImageLora = viewModel::reportMissingLocalImageLoraSelection,
                        submit = viewModel::generateImageAsset
                    )
                },
            onContinueAssistantImageTurn = viewModel::continueAssistantImageTurn,
            onSetAssistantImageToolAutoApproval = viewModel::setAssistantImageToolAutoApproval,
            onDownloadOfficialViggleLora = viewModel::downloadOfficialViggleLora,
            onDownloadOfficialLightX2vLora = viewModel::downloadOfficialLightX2vLora,
            onDownloadQwenEditPack = viewModel::downloadQwenImage21EditPack,
            onDownloadQwenWeightVariant = viewModel::downloadQwenImage21WeightVariant,
            onRefreshLocalImageCapabilities = { host.onRefreshLocalImageCapabilities() },
            onTranslateImagePrompt = viewModel::translateImagePromptPreview,
            onTranslateImageNegativePrompt = viewModel::translateImageNegativePromptPreview,
            onMeasureImagePromptTokens = viewModel::measureImagePromptTokens,
            onImageToVideo = { uriString, prompt ->
                if (viewModel.runtimeAssembly.videoHost.i2vHandoffStore.stage(uriString, prompt)) {
                    host.onTab(AppTab.VIDEO_WORKSPACE)
                }
            },
        ),
        shell = ChatShellActions(
            onAppMenuOpenChange = { open -> host.setAppMenuOpen(open) },
            onDismissStatusMessage = viewModel::clearStatusMessage,
            onOpenModels = { host.setStartModelsInRecommended(false); host.onTab(AppTab.MODELS) },
            onOpenPresets = { host.onTab(AppTab.PRESETS) },
            onOpenRecommendedModels = {
                    host.setStartModelsInRecommended(true)
                    host.onTab(AppTab.MODELS)
                },
            onOpenSettings = {
                    host.setStartSettingsInWebSearch(false)
                    host.onTab(AppTab.SETTINGS)
                },
            onOpenAgent = { host.onTab(AppTab.AGENT) },
            // The five Agent configuration surfaces get their own tab so the app menu has one
            // row for them, next to 预设管理. Same route, same view model, settingsOnly = true.
            onOpenAgentSettings = { host.onTab(AppTab.AGENT_SETTINGS) },
            onOpenDshWorkspace = { host.onTab(AppTab.DSH_WORKSPACE) },
            onOpenVideoWorkspace = { host.onTab(AppTab.VIDEO_WORKSPACE) },
            onOpenApi = { host.onTab(AppTab.API) },
            onOpenWebSearchSettings = {
                    host.setStartSettingsInWebSearch(true)
                    host.onTab(AppTab.SETTINGS)
                },
            onImportChatModel = { host.requestModelImport() },
            onBrowserTaskEvent = viewModel::onBrowserTaskEvent,
            onOpenBrowserTask = viewModel::startBrowserTask,
            onSelectWebSearchResearchMode = viewModel::selectWebSearchResearchModeForNextTurn,
            onChangeAgentMode = viewModel::changeAgentMode,
            // Hold-to-talk microphone: the composer hides the entry when this port is unavailable.
            voiceInput = voiceInput,
            // Task-package and delete intents come from the chat's agent task list. They reuse the
            // workspace coordinator, so the confirmation dialog and the delete policy stay the ones
            // the workspace already defines rather than a second implementation.
            agentTaskActions = com.muyuchat.core.chat.agent.surface.ChatAgentTaskActions(
                onExport = viewModel::exportAgentTaskPackage,
                onRequestDelete = viewModel::requestDeleteAgentTask
            ),
            // 聊天里的「最近任务」列表与工作区读同一份 Room 投影，两个界面不会对同一个任务给出不同结论。
            agentTaskListLoader = com.muyuchat.mca.agent.projection.RoomAgentTaskLoader(
                viewModel.agentWorkspacePorts.runtime.queries
            ),
            onImportAgentTaskPackage = {
                // Read through `host` so a rebuilt launcher never leaves a stale one behind, same
                // as every other host-owned callback in this bundle.
                val launcher = host.documentLauncher
                if (launcher === AgentDocumentLauncher.Unavailable) {
                    false
                } else {
                    launcher.openDocument { source ->
                        if (source != null) viewModel.importAgentTaskPackage(source)
                    }
                    true
                }
            },
            onClearWebSearchResearchMode = viewModel::clearWebSearchResearchModeForNextTurn,
            onToggleWebSearchForTurn = viewModel::toggleWebSearchForNextTurn,
            onDeleteFileAsset = viewModel::deleteFileAsset,
            onUseFileAsset = viewModel::useFileAsset,
            onDownloadOfflineTranslation = viewModel::downloadOfflinePromptTranslationBundle,
            onCancelOfflineTranslationDownload = viewModel::cancelOfflinePromptTranslationDownload,
        ),
    )

/**
 * Validates the currently selected LoRA ids against the owner's current catalog.
 *
 * Returns the prepared adapters in the exact order of [selections], or `null` when any selection is
 * no longer present. The old inline block did the same `mapNotNull` + size comparison; keeping it a
 * pure function is what lets the action test prove the latest-snapshot behavior without a
 * `MainViewModel`.
 */
internal fun resolvePreparedChatImageLoras(
    availableLoras: List<LocalImageLoraRecord>,
    selections: List<ImageGenerationUiLoraSelection>,
): List<LocalImagePreparedLora>? {
    val prepared = selections.mapNotNull { selection ->
        availableLoras
            .firstOrNull { adapter -> adapter.id == selection.id }
            ?.toPrepared(selection.multiplier)
    }
    return prepared.takeIf { it.size == selections.size }
}

/**
 * The body of the `onGenerateImagePrompt` intent.
 *
 * The old lambda captured the state of the frame that built it. Here the LoRA snapshot is read
 * through [currentLocalLoras] when the intent fires, i.e. from the real owner's latest committed
 * state; validation, failure reporting, argument mapping and the returned submission result are the
 * ones the inline lambda had.
 */
internal fun submitChatImageFromUi(
    prompt: String,
    uiOptions: ImageGenerationUiOptions,
    currentLocalLoras: () -> List<LocalImageLoraRecord>,
    onMissingLocalImageLora: () -> Unit,
    submit: (String, LocalImageInputDraft, LocalImageGenerationOptions) -> Boolean,
): Boolean {
    // The old inline block only read the catalog inside `mapNotNull`, i.e. never for an empty
    // selection list. Keep that: no selection means no owner-state read at all.
    val loras = if (uiOptions.loras.isEmpty()) {
        emptyList<LocalImagePreparedLora>()
    } else {
        resolvePreparedChatImageLoras(currentLocalLoras(), uiOptions.loras)
    }
    if (loras == null) {
        onMissingLocalImageLora()
        return false
    }
    return submit(
        prompt,
        LocalImageInputDraft(
            taskMode = LocalImageTaskMode.fromWireName(uiOptions.taskMode.wireName),
            inputImageReference = uiOptions.inputImageUri,
            maskImageReference = uiOptions.maskImageUri,
            controlImageReference = uiOptions.controlImageUri,
            strength = uiOptions.strength,
            controlStrength = uiOptions.controlStrength,
            referenceImageReferences = uiOptions.referenceImageUris,
            increaseRefIndex = uiOptions.increaseRefIndex
        ),
        LocalImageGenerationOptions(
            negativePrompt = uiOptions.negativePrompt,
            width = uiOptions.width,
            height = uiOptions.height,
            steps = uiOptions.steps,
            seed = uiOptions.seed,
            cfgScale = uiOptions.cfgScale,
            sampleMethod = uiOptions.sampleMethod,
            backendMode = uiOptions.backendMode,
            paramsBackend = null,
            isConvRot = uiOptions.useConvRotWeight,
            qwenWeightVariant = uiOptions.qwenWeightVariant,
            clipSkip = uiOptions.clipSkip,
            batchCount = uiOptions.batchCount,
            loras = loras,
            vaeTiling = uiOptions.vaeTileSize?.let { tileSize ->
                LocalImageVaeTilingOptions(
                    tileSize = tileSize,
                    overlap = uiOptions.vaeTileOverlap ?: 0.5
                )
            },
            textualInversionIds = uiOptions.textualInversionIds,
            ultraFix = uiOptions.ultraFix?.let { request ->
                LocalImageUltraFixOptions(
                    targetWidth = request.targetWidth,
                    targetHeight = request.targetHeight,
                    strength = request.strength,
                    inversionSteps = request.inversionSteps,
                    refinementSteps = request.refinementSteps,
                    tileSize = request.tileSize,
                    overlap = request.overlap,
                )
            },
            preview = uiOptions.toLocalImagePreviewOptions()
        )
    )
}
