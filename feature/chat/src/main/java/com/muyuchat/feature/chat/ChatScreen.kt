package com.muyuchat.feature.chat

import com.muyuchat.core.chat.agent.surface.ChatAgentInteractionUi
import com.muyuchat.core.chat.agent.surface.ChatAgentLiveRunLoader
import com.muyuchat.core.chat.agent.surface.ChatAgentLiveRunUi
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import com.muyuchat.feature.chat.R
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.LocalMcaSoftGlassTheme
import com.muyuchat.core.designsystem.McaAmbientSoftLightField
import com.muyuchat.core.designsystem.McaGlassBackdropHost
import com.muyuchat.core.designsystem.McaMotion
import com.muyuchat.core.designsystem.appearance.McaChatBackgroundState
import com.muyuchat.core.designsystem.mcaSoftGlassCanvas
import com.muyuchat.core.designsystem.rememberMcaHaptics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex

@Composable
@OptIn(ExperimentalLayoutApi::class)
fun ChatScreen(
    state: ChatUiState,
    /**
     * 离线翻译包状态文案。空串表示「调用方没给出状态」，由本组件在转发处兜底成「未安装」。
     *
     * 默认值不能直接写死中文：默认参数在调用点求值，不在 composition 里，调不了 stringResource。
     */
    offlineTranslationStatus: String = "",
    offlineTranslationInstalled: Boolean = false,
    offlineTranslationInstalling: Boolean = false,
    offlineTranslationDownloading: Boolean = false,
    offlineTranslationDownloadProgress: Float? = null,
    assistantMemories: List<AssistantMemoryUiItem> = emptyList(),
    appMenuOpen: Boolean = false,
    chatBackground: McaChatBackgroundState = McaChatBackgroundState(),
    modifier: Modifier = Modifier,
    actions: ChatScreenActions,
) {
    val onClearHistory = actions.conversation.onClearHistory
    val onDeleteConversation = actions.conversation.onDeleteConversation
    val onDeleteLastTurn = actions.conversation.onDeleteLastTurn
    val onDeleteMessage = actions.conversation.onDeleteMessage
    val onMessageIntent = actions.conversation.onMessageIntent
    val onEditAndResend = actions.conversation.onEditAndResend
    val onExportConversation = actions.conversation.onExportConversation
    val onRenameConversation = actions.conversation.onRenameConversation
    val onSelectConversation = actions.conversation.onSelectConversation
    val onTogglePinConversation = actions.conversation.onTogglePinConversation
    val onTogglePinMessage = actions.conversation.onTogglePinMessage
    val onBranchMixedConversation = actions.conversation.onBranchMixedConversation
    val onCreateConversationForAssistant = actions.conversation.onCreateConversationForAssistant
    val onRegenerate = actions.conversation.onRegenerate
    val onRequestContextCompression = actions.conversation.onRequestContextCompression
    val onSetContextCompressionThreshold = actions.conversation.onSetContextCompressionThreshold
    val onSetContextSummaryModel = actions.conversation.onSetContextSummaryModel
    val onUndoContextSummary = actions.conversation.onUndoContextSummary
    val onSearchContextSummarySources = actions.conversation.onSearchContextSummarySources
    val onInputChange = actions.generation.onInputChange
    val onSend = actions.generation.onSend
    val onSendImagePrompt = actions.generation.onSendImagePrompt
    val onStop = actions.generation.onStop
    val onGenerationParamsChange = actions.generation.onGenerationParamsChange
    val onReasoningModeChange = actions.generation.onReasoningModeChange
    val onCloudReasoningModeLocked = actions.generation.onCloudReasoningModeLocked
    val onModelBackendChange = actions.generation.onModelBackendChange
    val onLoadModel = actions.generation.onLoadModel
    val onUploadFile = actions.generation.onUploadFile
    val onQuoteMessage = actions.generation.onQuoteMessage
    val releaseGenerationImageGrantsIfCoordinatorIdle = actions.generation.releaseGenerationImageGrantsIfCoordinatorIdle
    val onDeleteAssistant = actions.content.onDeleteAssistant
    val onSaveAssistant = actions.content.onSaveAssistant
    val onSelectAssistant = actions.content.onSelectAssistant
    val onImportAssistantCard = actions.content.onImportAssistantCard
    val onImportAssistantCardFile = actions.content.onImportAssistantCardFile
    val onDeleteWorldBook = actions.content.onDeleteWorldBook
    val onSetWorldBookEnabled = actions.content.onSetWorldBookEnabled
    val onImportWorldBookFile = actions.content.onImportWorldBookFile
    val onCreateKnowledgeBase = actions.content.onCreateKnowledgeBase
    val onDeleteKnowledgeBase = actions.content.onDeleteKnowledgeBase
    val onImportKnowledgeDocument = actions.content.onImportKnowledgeDocument
    val onSetKnowledgeBaseSelected = actions.content.onSetKnowledgeBaseSelected
    val onDeleteAssistantMemory = actions.content.onDeleteAssistantMemory
    val onUpsertAssistantMemory = actions.content.onUpsertAssistantMemory
    val onApproveChatImageRequest = actions.image.onApproveChatImageRequest
    val onRejectChatImageRequest = actions.image.onRejectChatImageRequest
    val onRetryChatImageRequest = actions.image.onRetryChatImageRequest
    val onCancelChatImageGeneration = actions.image.onCancelChatImageGeneration
    val onCancelImageGeneration = actions.image.onCancelImageGeneration
    val onChatImageLoraSelectionChange = actions.image.onChatImageLoraSelectionChange
    val onConfirmImageTranslationDraft = actions.image.onConfirmImageTranslationDraft
    val onCancelImageTranslationDraft = actions.image.onCancelImageTranslationDraft
    val onResolveImageActionDraft = actions.image.onResolveImageActionDraft
    val onDeleteImageAsset = actions.image.onDeleteImageAsset
    val onDeleteImageAssets = actions.image.onDeleteImageAssets
    val onDeleteImageLora = actions.image.onDeleteImageLora
    val onDeleteImageTextualInversion = actions.image.onDeleteImageTextualInversion
    val onDeleteImageUpscaler = actions.image.onDeleteImageUpscaler
    val onExportImageLibraryBackup = actions.image.onExportImageLibraryBackup
    val onImportImageLibraryBackup = actions.image.onImportImageLibraryBackup
    val onCancelImageLibraryBackup = actions.image.onCancelImageLibraryBackup
    val onImportImageLora = actions.image.onImportImageLora
    val onImportImageModel = actions.image.onImportImageModel
    val onImportImageTextualInversion = actions.image.onImportImageTextualInversion
    val onImportImageUpscaler = actions.image.onImportImageUpscaler
    val onSelectImageModel = actions.image.onSelectImageModel
    val onSelectImageUpscaler = actions.image.onSelectImageUpscaler
    val onSetImageAssetFavorite = actions.image.onSetImageAssetFavorite
    val onUpscaleImageAsset = actions.image.onUpscaleImageAsset
    val onCancelImageUpscale = actions.image.onCancelImageUpscale
    val onRecreateImageAsset = actions.image.onRecreateImageAsset
    val onRetryImageGeneration = actions.image.onRetryImageGeneration
    val onUseImageAsset = actions.image.onUseImageAsset
    val onGenerateImagePrompt = actions.image.onGenerateImagePrompt
    val onContinueAssistantImageTurn = actions.image.onContinueAssistantImageTurn
    val onSetAssistantImageToolAutoApproval = actions.image.onSetAssistantImageToolAutoApproval
    val onDownloadOfficialViggleLora = actions.image.onDownloadOfficialViggleLora
    val onDownloadOfficialLightX2vLora = actions.image.onDownloadOfficialLightX2vLora
    val onTranslateImagePrompt = actions.image.onTranslateImagePrompt
    val onTranslateImageNegativePrompt = actions.image.onTranslateImageNegativePrompt
    val onMeasureImagePromptTokens = actions.image.onMeasureImagePromptTokens
    val onAppMenuOpenChange = actions.shell.onAppMenuOpenChange
    val onDismissStatusMessage = actions.shell.onDismissStatusMessage
    val onOpenModels = actions.shell.onOpenModels
    val onOpenPresets = actions.shell.onOpenPresets
    val onOpenRecommendedModels = actions.shell.onOpenRecommendedModels
    val onOpenSettings = actions.shell.onOpenSettings
    val onOpenAgent = actions.shell.onOpenAgent
    val onOpenAgentSettings = actions.shell.onOpenAgentSettings
    val agentTaskActions = actions.shell.agentTaskActions
    val onImportAgentTaskPackage = actions.shell.onImportAgentTaskPackage
    val agentTaskDetail = actions.conversation.agentTaskDetail
    val agentLiveRunLoader = actions.conversation.agentLiveRunLoader
    val agentTraceLoader = actions.conversation.agentTraceLoader
    // 内联问答/审批的真实命令：不往下传，气泡里的按钮就是点了没反应的死按钮。
    val onAnswerAgentQuestion = actions.conversation.onAnswerAgentQuestion
    val onResolveAgentApproval = actions.conversation.onResolveAgentApproval
    // 审批/问答卡片只有在拿到 interaction 时才出现；不接它，一次性审批闸门根本不显示。
    val agentInteractionLoader = actions.conversation.agentInteractionLoader
    val onOpenDshWorkspace = actions.shell.onOpenDshWorkspace
    val onOpenVideoWorkspace = actions.shell.onOpenVideoWorkspace
    val onOpenApi = actions.shell.onOpenApi
    val onOpenWebSearchSettings = actions.shell.onOpenWebSearchSettings
    val onImportChatModel = actions.shell.onImportChatModel
    val onBrowserTaskEvent = actions.shell.onBrowserTaskEvent
    val onOpenBrowserTask = actions.shell.onOpenBrowserTask
    val onSelectWebSearchResearchMode = actions.shell.onSelectWebSearchResearchMode
    val onToggleWebSearchForTurn = actions.shell.onToggleWebSearchForTurn
    val onChangeAgentMode = actions.shell.onChangeAgentMode
    val onClearWebSearchResearchMode = actions.shell.onClearWebSearchResearchMode
    val onDeleteFileAsset = actions.shell.onDeleteFileAsset
    val onUseFileAsset = actions.shell.onUseFileAsset
    val onDownloadOfflineTranslation = actions.shell.onDownloadOfflineTranslation
    val onCancelOfflineTranslationDownload = actions.shell.onCancelOfflineTranslationDownload
    val listState = rememberLazyListState()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val haptics = rememberMcaHaptics()
    val scrollFollowThresholdPx = with(LocalDensity.current) {
        CHAT_SCROLL_FOLLOW_THRESHOLD_DP.dp.toPx()
    }
    val scrollCoordinator = remember(listState, scope, scrollFollowThresholdPx) {
        ChatScrollCoordinator(
            listState = listState,
            scope = scope,
            followThresholdPx = scrollFollowThresholdPx,
        )
    }
    val scrollNestedScrollConnection = remember(scrollCoordinator) {
        chatScrollNestedScrollConnection(scrollCoordinator)
    }
    DisposableEffect(scrollCoordinator) {
        onDispose { scrollCoordinator.close() }
    }
    var chatAttachmentPreflightRunning by remember { mutableStateOf(false) }
    val latestChatInput = rememberUpdatedState(state.input)
    val latestOnInputChange = rememberUpdatedState(onInputChange)
    val latestOnSend = rememberUpdatedState(onSend)
    val submitChatMessage = {
        haptics.confirm()
        val submittedInput = latestChatInput.value
        if (!chatAttachmentPreflightRunning) {
            // Run the same asynchronous content-identity pass for every image
            // marker. A single marker can still represent two logical images
            // after picker/import recovery (or a file URI copied into a second
            // private path); waiting until the native boundary is too late and
            // makes the user bubble briefly show two images.
            if (chatImageAttachmentMarkerCount(submittedInput) < 1) {
                scrollCoordinator.onUserSentMessage()
                latestOnSend.value()
            } else {
                chatAttachmentPreflightRunning = true
                scope.launch {
                    try {
                        val normalizedInput = withContext(Dispatchers.IO) {
                            deduplicateChatImageAttachmentMarkers(submittedInput) { uri ->
                                chatImageAttachmentContentIdentity(context, uri)
                            }
                        }
                        // Keep a fast edit or a just-imported attachment from being overwritten
                        // by the snapshot that began the asynchronous content check.
                        if (latestChatInput.value != submittedInput) return@launch
                        if (normalizedInput != submittedInput) {
                            latestOnInputChange.value(normalizedInput)
                        }
                        scrollCoordinator.onUserSentMessage()
                        latestOnSend.value()
                    } finally {
                        chatAttachmentPreflightRunning = false
                    }
                }
            }
        }
    }
    // Image-generation submits take a different app path than a text send: nothing told the
    // tail-following owner that the user sent a turn, so a new image turn could land while the
    // list stayed where it was, and the composer kept the prompt. Track one submit and clear it
    // exactly when the image turn is published; a rejected submit appends no message, so the
    // user's draft stays untouched.
    var pendingImagePromptSubmit by remember { mutableStateOf<PendingImagePromptSubmit?>(null) }
    val submitImagePrompt = {
        haptics.confirm()
        // Same contract as a text send: an explicit product action resumes tail-following.
        scrollCoordinator.onUserSentMessage()
        pendingImagePromptSubmit = PendingImagePromptSubmit(
            text = state.input,
            conversationId = state.activeConversationId,
            messageCount = state.messages.size,
            jobIds = state.imageJobs.mapTo(HashSet()) { job -> job.id }
        )
        onSendImagePrompt()
    }
    LaunchedEffect(
        pendingImagePromptSubmit,
        state.input,
        state.activeConversationId,
        state.messages.size,
        state.imageJobs.size
    ) {
        val pending = pendingImagePromptSubmit ?: return@LaunchedEffect
        // A null id means the submit created a brand-new conversation, so any id is that turn.
        val sameConversation = pending.conversationId == null ||
            state.activeConversationId == pending.conversationId
        val imageTurnPublished = state.messages.size > pending.messageCount ||
            state.imageJobs.any { job -> job.id !in pending.jobIds }
        when {
            // The user switched conversations: never clear the new conversation's draft.
            !sameConversation -> pendingImagePromptSubmit = null
            // The app cleared the draft or the user edited it: nothing left to do.
            state.input != pending.text -> pendingImagePromptSubmit = null
            imageTurnPublished -> {
                onInputChange("")
                pendingImagePromptSubmit = null
            }
        }
    }
    val imageParameterPreferences = remember(context) {
        context.applicationContext.getSharedPreferences(
            IMAGE_GENERATION_UI_PARAMETER_PREFS,
            Context.MODE_PRIVATE
        )
    }
    val generationImageGrantMutex = remember { Mutex() }
    var showImages by rememberSaveable { mutableStateOf(false) }
    var showAssistants by rememberSaveable { mutableStateOf(false) }
    var showNewConversationPicker by rememberSaveable { mutableStateOf(false) }
    var newConversationAssistantId by rememberSaveable { mutableStateOf<String?>(null) }
    val requestNewConversation: () -> Unit = {
        newConversationAssistantId = null
        showNewConversationPicker = true
    }
    var showQuickStart by rememberSaveable { mutableStateOf(false) }
    var showFileLibrary by rememberSaveable { mutableStateOf(false) }
    // Which in-chat agent surface replaces the transcript (conversation / one task's detail /
    // the task list). The transitions are pure data in ChatAgentEntryState and unit-tested there.
    val agentTaskEntry = rememberChatAgentTaskEntry()
    // The list entry exists only when this host can actually list tasks: without a loader the
    // affordance is hidden rather than opening an empty page.
    val openAgentTaskList: () -> Unit = { agentTaskEntry.openTaskList() }
    val agentTaskListAvailable = agentTaskListEntry(
        loader = actions.shell.agentTaskListLoader,
        onOpen = openAgentTaskList
    ) != null
    // The conversation's in-flight agent run, polled while it exists. A one-second cadence is enough:
    // the counter and the newest step are the only moving parts, and a faster loop would cost a
    // database read per frame for no visible gain.
    var agentLiveRun by remember(state.activeConversationId, agentLiveRunLoader) {
        mutableStateOf<ChatAgentLiveRunUi?>(null)
    }
    LaunchedEffect(state.activeConversationId, agentLiveRunLoader) {
        // An empty key is fine: the loader resolves the run from the app's own bookkeeping, not from
        // the conversation id, so a first message in an unsaved conversation still shows the card.
        val sessionId = state.activeConversationId.orEmpty()
        if (agentLiveRunLoader === ChatAgentLiveRunLoader.Unavailable) {
            agentLiveRun = null
            return@LaunchedEffect
        }
        // Never exits while the conversation is open. Breaking on the first null would mean a run
        // submitted a minute later is never noticed: the effect's keys did not change, so nothing
        // restarts it. The idle tick is cheap — the tracked-id lookup is an in-memory map read, and
        // only a live run reaches the database.
        while (true) {
            val live = agentLiveRunLoader.load(sessionId)
            agentLiveRun = live
            kotlinx.coroutines.delay(
                if (live == null) LIVE_RUN_IDLE_POLL_MILLIS else LIVE_RUN_POLL_MILLIS
            )
        }
    }
    // App contract readers verify these tokens in ChatScreen.kt:
    // releaseOwnedUrisIfCoordinatorIdle
    // libraryHistoryReferencedUris
    // onRetryImageGeneration(job.id)
    // 按原参数再生成
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { onUploadFile(it.toString()) }
    }
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { onUploadFile(it.toString()) }
    }
    val cameraPicker = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bitmap ->
        bitmap?.let { onUploadFile(saveCameraPreview(context, it).toString()) }
    }
    val browserSearchCardVisible = state.browserTask?.let { task ->
        task.kind == BrowserTaskKind.SEARCH && !task.windowVisible && task.phase in setOf(
            BrowserTaskPhase.SEARCHING,
            BrowserTaskPhase.AWAITING_CONFIRMATION
        )
    } == true
    val scrollRestoreTargetIndex = when {
        state.messages.isNotEmpty() ->
            state.messages.lastIndex + if (browserSearchCardVisible) 1 else 0
        browserSearchCardVisible -> 1
        else -> 0
    }
    LaunchedEffect(scrollCoordinator, state.activeConversationId) {
        scrollCoordinator.activateSession(
            conversationId = state.activeConversationId,
            restoreTargetItemIndex = scrollRestoreTargetIndex,
        )
        snapshotFlow { listState.toChatScrollLayoutObservation() }
            .distinctUntilChanged()
            .collect { observation ->
                scrollCoordinator.onLayoutObservation(observation)
            }
    }

    // Material3 1.4 exposes DrawerPredictiveBackHandler, but ModalNavigationDrawer does not wire
    // it automatically: with no callback of our own, the system back gesture closed the whole
    // activity while the drawer was open (verified on device). The drawer therefore owns back
    // again and closes with Material3's own animated DrawerState.close(). Finger-following
    // predictive back for the sheet would require replacing ModalNavigationDrawer with a custom
    // predictive sheet, which changes the frozen drawer geometry and is not done here.
    val historyBackEnabled = !WindowInsets.isImeVisible && (
        drawerState.currentValue == DrawerValue.Open ||
            drawerState.targetValue == DrawerValue.Open
        )
    BackHandler(enabled = historyBackEnabled) {
        scope.launch { drawerState.close() }
    }
    var bottomChromeHeightPx by remember { mutableStateOf(0) }
    val bottomChromeHeight = resolveChatComposerOverlapDp(
        with(LocalDensity.current) { bottomChromeHeightPx.toDp() }
    )
    val isOverlayOrDrawerOpen = drawerState.targetValue == DrawerValue.Open ||
        drawerState.currentValue == DrawerValue.Open ||
        appMenuOpen ||
        showImages ||
        showAssistants ||
        showFileLibrary
    val mainCanvasScale by animateFloatAsState(
        targetValue = if (isOverlayOrDrawerOpen) 0.98f else 1.0f,
        animationSpec = McaMotion.sizeChange,
        label = "chatMainCanvasDepthScale"
    )
    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = !appMenuOpen,
        drawerContent = {
            ChatHistoryDrawer(
                history = state.history,
                assistants = state.assistants,
                onClose = { scope.launch { drawerState.close() } },
                onNewConversation = {
                    requestNewConversation()
                    scope.launch { drawerState.close() }
                },
                onOpenAppMenu = {
                    onAppMenuOpenChange(true)
                    scope.launch { drawerState.close() }
                },
                onOpenImages = {
                    showImages = true
                    scope.launch { drawerState.close() }
                },
                // No agent-workspace exit: history rows are the whole surface of this drawer.
                onOpenDshWorkspace = {
                    onOpenDshWorkspace()
                    scope.launch { drawerState.close() }
                },
                onOpenVideoWorkspace = {
                    // Same navigate-then-close order as the Agent/DSH entries: closing the
                    // drawer first can suspend forever when the same gesture already dismissed it.
                    onOpenVideoWorkspace()
                    scope.launch { drawerState.close() }
                },
                onSelectConversation = { id ->
                    onSelectConversation(id)
                    scope.launch { drawerState.close() }
                },
                onBranchMixedConversation = { id, assistantId ->
                    onBranchMixedConversation(id, assistantId)
                    scope.launch { drawerState.close() }
                },
                onDeleteConversation = onDeleteConversation,
                onClearHistory = onClearHistory,
                onRenameConversation = onRenameConversation,
                onTogglePinConversation = onTogglePinConversation,
                onExportConversation = onExportConversation
            )
        }
    ) {
        Box(
            modifier = Modifier
                .then(modifier)
                .fillMaxSize()
                .mcaSoftGlassCanvas()
                // Keep the composer above the IME. adjustResize alone is not
                // sufficient on all MIUI/edge-to-edge configurations and can
                // leave the send/stop control underneath the keyboard.
                .imePadding()
        ) {
            McaGlassBackdropHost(
                modifier = Modifier.fillMaxSize(),
                backdrop = {
                    if (LocalMcaSoftGlassTheme.current) {
                        McaAmbientSoftLightField(Modifier.fillMaxSize())
                    }
                    ChatBackground(
                        state = chatBackground,
                        modifier = Modifier.fillMaxSize()
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = mainCanvasScale
                                scaleY = mainCanvasScale
                            }
                    ) {
                        ChatStatusBar(
                            state = state,
                            onOpenHistory = { scope.launch { drawerState.open() } },
                            onNewConversation = requestNewConversation,
                            onLoadModel = onLoadModel,
                            onModelBackendChange = onModelBackendChange,
                            generationParams = state.generationParams,
                            onGenerationParamsChange = onGenerationParamsChange,
                            onOpenModels = onOpenModels,
                            onReasoningModeChange = onReasoningModeChange,
                            onCloudReasoningModeLocked = onCloudReasoningModeLocked,
                            onOpenAppMenu = { onAppMenuOpenChange(true) }
                        )

                        state.promptContextUsage?.let { usage ->
                            PromptContextUsageLine(usage)
                        }

                        // A conversation switch replaces the whole message data set, so it must not be
                        // played as "every old row removed + every new row added": the item enter/remove
                        // animations (and the list's offscreen feather layer) kept the previous
                        // conversation's rows on screen as semi-transparent, misaligned layers that the
                        // next switch stacked on top of ("the old conversation as wallpaper"). Re-keying
                        // the list subtree by conversation disposes those layers with the old composition;
                        // animations inside one conversation are unchanged.
                        key(state.activeConversationId ?: "") {
                            ChatMessageListSection(
                                agentTraceLoader = agentTraceLoader,
                                // The bubble's two entries: this run's task detail, and the whole list.
                                onOpenAgentTask = { agentTaskEntry.set(agentTaskEntry.state.openTask(it, fromList = false)) },
                                onOpenAgentTaskList = if (agentTaskListAvailable) openAgentTaskList else null,
                                onAnswerAgentQuestion = onAnswerAgentQuestion,
                                onResolveAgentApproval = onResolveAgentApproval,
                                agentInteractionLoader = agentInteractionLoader,
                                // 只在状态真的变化时改变：run 转入等授权时把审批卡片"叫醒"。
                                agentInteractionSignal = agentLiveRun
                                    ?.let { it.runId + "|" + it.statusToken }
                                    .orEmpty(),
                                listState = listState,
                                state = state,
                                composerOverlap = bottomChromeHeight,
                                onOpenRecommendedModels = onOpenRecommendedModels,
                                onImportChatModel = onImportChatModel,
                                onOpenQuickStart = { showQuickStart = true },
                                onOpenBrowserTask = onOpenBrowserTask,
                                onRetryChatImageRequest = onRetryChatImageRequest,
                                onCancelChatImageGeneration = onCancelChatImageGeneration,
                                onApproveChatImageRequest = onApproveChatImageRequest,
                                onRejectChatImageRequest = onRejectChatImageRequest,
                                onContinueAssistantImageTurn = onContinueAssistantImageTurn,
                                onOpenModels = onOpenModels,
                                onUseImageAsset = onUseImageAsset,
                                onImageToVideo = actions.image.onImageToVideo,
                                onDeleteImageAsset = onDeleteImageAsset,
                                onRegenerate = onRegenerate,
                                onDeleteMessage = { onDeleteMessage(it) },
                                onTogglePinMessage = { onTogglePinMessage(it) },
                                onDeleteLastTurn = onDeleteLastTurn,
                                onMessageIntent = onMessageIntent,
                                onEditAndResend = onEditAndResend,
                                onQuoteMessage = onQuoteMessage,
                                onBrowserTaskEvent = onBrowserTaskEvent,
                                nestedScrollConnection = scrollNestedScrollConnection,
                                hasWallpaper = !chatBackground.imageUri.isNullOrBlank(),
                                onScrollToBottom = { scrollCoordinator.scrollToBottomNow() },
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                            )
                        }
                    }
                }
            ) {
                if (state.conversationReadOnly) {
                Text(
                    stringResource(R.string.chat_session_read_only),
                    modifier = Modifier.align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .onSizeChanged { bottomChromeHeightPx = it.height }
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else ChatInputBar(
                onOpenModels = onOpenModels,
                input = state.input,
                isGenerating = state.isGenerating,
                selectedImageModelName = state.selectedImageModelName,
                selectedImageModelIsCloud = state.selectedImageModelIsCloud,
                assistantImageToolAvailable = state.assistantImageToolAvailable,
                assistantImageToolUnavailableReason = state.assistantImageToolUnavailableReason,
                assistantImageToolAutoApproval = state.assistantImageToolAutoApproval,
                assistantImageToolCanChange = state.assistantImageToolCanChange,
                imageGenerationBusy = state.imageJobs.any { job -> !job.terminal },
                statusMessage = state.statusMessage,
                onInputChange = onInputChange,
                onDismissStatusMessage = onDismissStatusMessage,
                onSend = submitChatMessage,
                onSendImagePrompt = submitImagePrompt,
                attachmentPreflightRunning = chatAttachmentPreflightRunning,
                onSetAssistantImageToolAutoApproval = onSetAssistantImageToolAutoApproval,
                onStop = {
                    haptics.stop()
                    onStop()
                },
                onOpenCamera = {
                    cameraPicker.launch(null)
                },
                onOpenPhoto = {
                    photoPicker.launch("image/*")
                },
                onOpenFile = {
                    filePicker.launch(arrayOf("text/*", "application/json", "application/xml"))
                },
                onOpenFileLibrary = {
                    showFileLibrary = true
                },
                reasoningMode = state.reasoningMode,
                onReasoningModeChange = onReasoningModeChange,
                webSearchEnabled = state.webSearchEnabled,
                webSearchConfigured = state.webSearchConfigured,
                webSearchEnabledForTurn = state.webSearchEnabledForTurn,
                webSearchStatusMessage = state.webSearchStatusMessage,
                webSearchTurnModeLabel = state.webSearchTurnModeLabel,
                webSearchResearchMode = state.webSearchResearchMode,
                webSearchResearchModeLabel = state.webSearchResearchModeLabel,
                webSearchResearchOverridden = state.webSearchResearchOverridden,
                webSearchProviderLabel = state.webSearchProviderLabel,
                webSearchIsPublicCheckSource = state.webSearchIsPublicCheckSource,
                webSearchTriggerMode = state.webSearchTriggerMode,
                visionCapabilityLabel = state.visionCapabilityLabel,
                visionCapabilityDetail = state.visionCapabilityDetail,
                visionCapabilityReady = state.visionCapabilityReady,
                onToggleWebSearchForTurn = onToggleWebSearchForTurn,
                agentMode = state.agentModeEnabled,
                onAgentModeChange = onChangeAgentMode,
                showModeSwitcher = state.messages.isEmpty() && agentLiveRun == null,
                onClearWebSearchResearchMode = onClearWebSearchResearchMode,
                onSelectWebSearchResearchMode = onSelectWebSearchResearchMode,
                onOpenWebSearchSettings = onOpenWebSearchSettings,
                quotedMessage = state.quotedMessage,
                onDismissQuote = { onQuoteMessage(null) },
                // Hold-to-talk fills the draft and stops there: sending stays the user's own action.
                voiceInput = actions.shell.voiceInput,
                onVoiceTranscript = { spoken ->
                    onInputChange(insertVoiceTranscript(state.input, spoken))
                },
                onMeasuredHeight = { bottomChromeHeightPx = it },
                modifier = Modifier.align(Alignment.BottomCenter)
            )

            if (showQuickStart) {
                QuickStartDialog(
                    onDismiss = { showQuickStart = false },
                    onChooseModel = { showQuickStart = false; onOpenRecommendedModels() }
                )
            }

            agentLiveRun?.let { live ->
                ChatAgentLiveRunOverlay(
                    run = live,
                    interactionLoader = agentInteractionLoader,
                    onAnswerQuestion = onAnswerAgentQuestion,
                    onResolveApproval = onResolveAgentApproval,
                    conversation = actions.conversation,
                    onOpenTaskList = if (agentTaskListAvailable) openAgentTaskList else null,
                    bottomInset = bottomChromeHeight
                )
            }

            // The agent detail and task list open over the transcript, in place. Rendering lives in
            // ChatAgentTaskEntryHost so this screen only names the state and the capabilities.
            ChatAgentTaskEntryHost(
                state = agentTaskEntry.state,
                onStateChange = { agentTaskEntry.set(it) },
                detailHost = agentTaskDetail,
                taskListLoader = actions.shell.agentTaskListLoader,
                taskListActions = agentTaskActions,
                onImportTaskPackage = onImportAgentTaskPackage
            )

            state.pendingImageTranslationDraft?.let { draft ->
                ChatImageTranslationDraftDialog(
                    draft = draft,
                    onConfirm = onConfirmImageTranslationDraft,
                    onCancel = onCancelImageTranslationDraft
                )
            }

            state.pendingImageActionDraft?.let { draft ->
                ChatImageActionDraftDialog(
                    draft = draft,
                    onResolve = onResolveImageActionDraft
                )
            }

            ChatAssistantRoleSubpage(
                visible = showAssistants,
                onDismiss = { showAssistants = false },
                state = state,
                assistantMemories = assistantMemories,
                onSaveAssistant = onSaveAssistant,
                onUpsertAssistantMemory = onUpsertAssistantMemory,
                onDeleteAssistantMemory = onDeleteAssistantMemory,
                onSelectAssistant = onSelectAssistant,
                onDeleteAssistant = onDeleteAssistant,
                onImportAssistantCard = onImportAssistantCard,
                onImportAssistantCardFile = onImportAssistantCardFile,
                onImportWorldBookFile = onImportWorldBookFile,
                onDeleteWorldBook = onDeleteWorldBook,
                onSetWorldBookEnabled = onSetWorldBookEnabled,
                onCreateKnowledgeBase = onCreateKnowledgeBase,
                onImportKnowledgeDocument = onImportKnowledgeDocument,
                onSetKnowledgeBaseSelected = onSetKnowledgeBaseSelected,
                onDeleteKnowledgeBase = onDeleteKnowledgeBase
            )

            ChatImagesWorkspaceOverlay(
                visible = showImages,
                onDismiss = { showImages = false },
                state = state,
                actions = actions,
                // 空串在这里兜底成真正的文案，这样默认值不必是硬编码中文。
                offlineTranslationStatus = offlineTranslationStatus
                    .ifBlank { stringResource(R.string.chat_not_installed) },
                offlineTranslationInstalled = offlineTranslationInstalled,
                offlineTranslationInstalling = offlineTranslationInstalling,
                offlineTranslationDownloading = offlineTranslationDownloading,
                offlineTranslationDownloadProgress = offlineTranslationDownloadProgress,
                onDownloadOfflineTranslation = onDownloadOfflineTranslation,
                onCancelOfflineTranslationDownload = onCancelOfflineTranslationDownload,
                onOpenRecommendedModels = onOpenRecommendedModels,
                onOpenModels = onOpenModels
            )

            ChatFileLibrarySubpage(
                visible = showFileLibrary,
                onDismiss = { showFileLibrary = false },
                files = state.files,
                onUseFileAsset = onUseFileAsset,
                onDeleteFileAsset = onDeleteFileAsset
            )

            ChatPredictiveAppMenuSubpage(
                visible = appMenuOpen,
                onDismiss = { onAppMenuOpenChange(false) },
                state = state,
                onOpenQuickStart = { showQuickStart = true },
                onOpenModels = onOpenModels,
                onOpenPresets = onOpenPresets,
                onOpenAgentSettings = onOpenAgentSettings,
                onOpenAgentTasks = openAgentTaskList,
                onOpenAgent = onOpenAgent,
                onOpenApi = onOpenApi,
                onOpenSettings = onOpenSettings,
                onOpenImages = { showImages = true },
                onOpenAssistants = { showAssistants = true },
                onClearHistory = onClearHistory,
                onRequestContextCompression = onRequestContextCompression,
                onUndoContextSummary = onUndoContextSummary,
                onSearchContextSummarySources = onSearchContextSummarySources,
                onSetContextCompressionThreshold = onSetContextCompressionThreshold,
                onSetContextSummaryModel = onSetContextSummaryModel
            )
            }
        }
    }

    ChatNewConversationPickerDialog(
        show = showNewConversationPicker,
        assistants = state.assistants,
        history = state.history,
        selectedAssistantId = newConversationAssistantId,
        onSelectAssistant = { assistantId ->
            if (state.history.any { it.assistantId == assistantId }) {
                newConversationAssistantId = assistantId
            } else {
                onCreateConversationForAssistant(assistantId)
                showNewConversationPicker = false
            }
        },
        onResume = { sessionId ->
            onSelectConversation(sessionId)
            showNewConversationPicker = false
        },
        onCreate = { assistantId ->
            onCreateConversationForAssistant(assistantId)
            showNewConversationPicker = false
        },
        onBack = { newConversationAssistantId = null },
        onDismiss = { showNewConversationPicker = false }
    )
}

/** One image-prompt submit waiting for its image turn to be published. */
private data class PendingImagePromptSubmit(
    val text: String,
    /** Null when the submit is the first turn of a brand-new conversation. */
    val conversationId: String?,
    val messageCount: Int,
    val jobIds: Set<String>
)

/** How often the transcript re-reads a live agent run: fast enough to see steps land. */
private const val LIVE_RUN_POLL_MILLIS = 1_000L

/** Idle cadence: no run yet, but one may start at any moment from the composer. */
private const val LIVE_RUN_IDLE_POLL_MILLIS = 2_000L

/** live 卡片等交互的上限：2 秒 × 45 次 = 90 秒；超时停止轮询。 */
private const val LIVE_INTERACTION_WAIT_ATTEMPTS = 45
private const val LIVE_INTERACTION_WAIT_POLL_MILLIS = 2_000L
