package com.muyuchat.feature.chat
import androidx.compose.runtime.LaunchedEffect
import com.muyuchat.core.chat.agent.surface.ChatAgentInteractionLoader
import com.muyuchat.core.chat.agent.surface.ChatAgentInteractionUi
import com.muyuchat.core.chat.agent.surface.ChatAgentTraceLoader
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaIcons

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import com.muyuchat.core.designsystem.McaIconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import com.muyuchat.feature.chat.R
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.Role as SemanticsRole
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.LocalMcaSoftGlassTheme
import com.muyuchat.core.designsystem.McaMotion
import com.muyuchat.core.designsystem.McaSoftGlassTier
import com.muyuchat.core.designsystem.mcaPressScale
import com.muyuchat.core.designsystem.mcaSoftGlass
import com.muyuchat.core.designsystem.rememberMcaHaptics
import com.muyuchat.core.engine.Role
import com.muyuchat.core.designsystem.McaIconSize

/** Local editor target: the stable identity plus the text the dialog starts from. */
private data class ChatMessageEditTarget(
    val identity: ChatMessageIdentity,
    val initialText: String
)

/**
 * Message-list item motion: spring fade for appearing/removed rows, damped spring for placement.
 *
 * The placement spring never overshoots. Compose's LazyLayoutItemAnimator treats the scroll the
 * list consumed as a delta it must not animate (LazyLayoutItemAnimation.applyScrollOffset) and only
 * animates genuine data-change offsets, so the ChatScrollCoordinator's follow scroll keeps owning
 * scroll geometry. In follow mode item motion therefore contributes alpha only, never a second
 * displacement, and the first layout of a restored conversation does not fade in either.
 */
private val chatMessageAppearSpec: FiniteAnimationSpec<Float> =
    spring(
        dampingRatio = ChatMotion.CONTROL_DAMPING_RATIO,
        stiffness = ChatMotion.CONTROL_STIFFNESS
    )
private val chatMessagePlacementSpec: FiniteAnimationSpec<IntOffset> =
    spring(
        dampingRatio = ChatMotion.ITEM_DAMPING_RATIO,
        stiffness = ChatMotion.ITEM_STIFFNESS,
        visibilityThreshold = IntOffset.VisibilityThreshold
    )
private val chatMessageRemoveSpec: FiniteAnimationSpec<Float> = tween(durationMillis = 140)

@Composable
internal fun ChatMessageListSection(
    listState: LazyListState,
    agentTraceLoader: ChatAgentTraceLoader = ChatAgentTraceLoader.Unavailable,
    /**
     * Opens one agent run's task detail from its bubble.
     *
     * Passed through to [AgentTraceBubble] as an explicit parameter rather than reached through a
     * composition local: the transcript only renders rows, so the page that owns navigation hands
     * the intent down in the type instead of leaving it discoverable at a distance.
     */
    onOpenAgentTask: (taskId: String) -> Unit = {},
    /** Opens the in-chat agent task list; `null` when this host has no task list. */
    onOpenAgentTaskList: (() -> Unit)? = null,
    /**
     * 「这一轮现在是不是在等我」的加载器。
     *
     * ## 为什么必须有
     *
     * 气泡里的问答/审批卡片只有在拿到 `interaction` 时才会出现。宿主不接这个加载器，
     * `interaction` 恒为 null——**审批闸门根本不显示**，而审批是写文件、执行命令、联网之前的
     * 唯一一次性确认。这不是"少个装饰"，是安全交互缺失。
     */
    agentInteractionLoader: ChatAgentInteractionLoader = ChatAgentInteractionLoader.Unavailable,
    /**
     * 「这一轮的状态变了」的信号，形如 `runId|STATUS`。
     *
     * ## 为什么必须有
     *
     * 内联审批卡片靠 [agentInteractionLoader] 一次性加载。而 run 是在**气泡渲染之后**
     * 才进入 `WAITING_APPROVAL` 的，此时 `message.id` / `turnId` / loader 都没变，
     * 那个 `LaunchedEffect` 不会再跑 —— 于是卡片上只显示「等待你答复或授权」，
     * **没有允许/拒绝按钮**，所有需要审批的工具（`device.screen`、`http.get`、
     * `terminal.exec`、写外部）在聊天里根本点不到批准。
     *
     * 宿主把 live-run 的 `runId|statusToken` 传进来：它只在状态**真的变化**时改变，
     * 因此不会引入每帧一次数据库读，却能保证审批卡片在需要时出现。
     */
    agentInteractionSignal: String = "",
    /**
     * 内联问答与内联审批的真实命令。
     *
     * ## 为什么必须显式传下去
     *
     * 气泡里的"回答/允许/拒绝"是 optimistic-concurrency 命令，带 `expectedRunRevision`；宿主若
     * 不接这两个动作，[AgentTraceBubble] 会落回默认空实现——按钮看起来正常、点下去什么都没发生，
     * 而 run 永远停在 `WAITING_USER`/`WAITING_APPROVAL`。默认值在这里是"静默失败"，不是"可选功能"。
     */
    onAnswerAgentQuestion: (runId: String, revision: Long, questionId: String, answer: String) -> Unit =
        { _, _, _, _ -> },
    onResolveAgentApproval: (runId: String, revision: Long, approvalId: String, allow: Boolean) -> Unit =
        { _, _, _, _ -> },
    state: ChatUiState,
    composerOverlap: Dp,
    onOpenRecommendedModels: () -> Unit,
    onImportChatModel: () -> Unit,
    onOpenQuickStart: () -> Unit,
    onOpenBrowserTask: (BrowserTaskLaunch) -> Unit,
    onRetryChatImageRequest: (String) -> Unit,
    onCancelChatImageGeneration: (String) -> Unit,
    onApproveChatImageRequest: (String) -> Unit,
    onRejectChatImageRequest: (String) -> Unit,
    onContinueAssistantImageTurn: (String) -> Unit,
    onOpenModels: () -> Unit,
    onUseImageAsset: (String) -> Unit,
    onImageToVideo: ((String, String) -> Unit)? = null,
    onDeleteImageAsset: (String) -> Unit,
    onRegenerate: () -> Unit,
    onDeleteMessage: (Int) -> Unit,
    onTogglePinMessage: (String) -> Unit,
    onDeleteLastTurn: () -> Unit,
    onMessageIntent: ((ChatMessageIntent) -> Unit)?,
    onEditAndResend: (ChatMessageIdentity, String) -> Unit = { _, _ -> },
    onQuoteMessage: (ChatQuotedMessage) -> Unit = {},
    onBrowserTaskEvent: (BrowserTaskEvent) -> Unit,
    nestedScrollConnection: NestedScrollConnection,
    hasWallpaper: Boolean = false,
    onScrollToBottom: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val haptics = rememberMcaHaptics()
    val latestState = rememberUpdatedState(state)
    val latestOnDeleteMessage = rememberUpdatedState(onDeleteMessage)
    val latestOnRegenerate = rememberUpdatedState(onRegenerate)
    val latestOnDeleteLastTurn = rememberUpdatedState(onDeleteLastTurn)
    val latestOnMessageIntent = rememberUpdatedState(onMessageIntent)
    val actionDispatcher = remember {
        ChatMessageIntentDispatcher(
            currentMessages = { latestState.value.messages },
            activeConversationId = { latestState.value.activeConversationId },
            onIntent = { latestOnMessageIntent.value },
            legacyOnDeleteMessage = { latestOnDeleteMessage.value(it) },
            legacyOnRegenerate = { latestOnRegenerate.value() },
            legacyOnDeleteLastTurn = { latestOnDeleteLastTurn.value() }
        )
    }
    val messageRows = remember(state.messages, state.activeConversationId) {
        chatMessageRows(state.messages, state.activeConversationId)
    }
    val lastAssistantIndex = messageRows.indexOfLast { row -> row.message.role == Role.ASSISTANT }
    val characterCardHtml = remember(state.assistants, state.selectedAssistantId) {
        state.assistants.any { assistant ->
            assistant.id == state.selectedAssistantId && assistant.characterCardImported
        }
    }
    // Live id→name maps for the "上下文来源" panel. Derived once per library change; the panel also
    // carries the name recorded inside each trace, which is what keeps a deleted book readable.
    val contextTraceLibraryNames = remember(state.worldBooks, state.knowledgeBases) {
        ContextTraceLibraryNames(
            worldBookNames = state.worldBooks.associate { it.id to it.name },
            knowledgeBaseNames = state.knowledgeBases.associate { it.id to it.name }
        )
    }
    // 解析在 composable 顶层完成：remember{} 的作用域不是 composable，里面调不了 stringResource。
    val defaultAssistantLabel = stringResource(R.string.chat_role_assistant)
    val meLabel = stringResource(R.string.chat_role_me)
    val assistantQuoteLabel = remember(state.assistants, state.selectedAssistantId, defaultAssistantLabel) {
        state.assistants.firstOrNull { it.id == state.selectedAssistantId }
            ?.name
            ?.takeIf(String::isNotBlank)
            ?: defaultAssistantLabel
    }
    var editTarget by remember { mutableStateOf<ChatMessageEditTarget?>(null) }
    val canScrollBackward by remember(listState) {
        derivedStateOf { listState.canScrollBackward }
    }
    val showScrollToBottomPill by remember(listState, state.messages.size) {
        derivedStateOf { state.messages.isNotEmpty() && listState.canScrollForward }
    }

    val scrollToBottomLabel = stringResource(R.string.chat_back_to_bottom)
    val softGlass = LocalMcaSoftGlassTheme.current
    // Dual-edge BlendMode.DstIn viewport mask across all themes and custom wallpapers:
    // - Top edge (18dp) feathers scrolled glyphs smoothly beneath the top bar when canScrollBackward.
    // - Bottom edge feathers message lines entering the floating composer zone and clears alpha in
    //   the bottom margin below ChatInputBar so sliced lines never peek underneath the capsule.
    // - Strictly a zero-FBO no-op when neither scroll edge is active.
    val viewportEdgeMaskModifier = if (canScrollBackward || showScrollToBottomPill) {
        Modifier
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
            .drawWithCache {
                val h = size.height.coerceAtLeast(1f)
                val topRatio = if (canScrollBackward) {
                    (18.dp.toPx() / h).coerceIn(0f, 0.12f)
                } else {
                    0f
                }
                val overlapPx = composerOverlap.toPx().coerceAtLeast(0f)
                val maskBrush = if (showScrollToBottomPill && overlapPx > 1f) {
                    val bottomStartPx = (h - overlapPx - 6.dp.toPx()).coerceIn(h * topRatio, h)
                    val bottomEndPx = (h - overlapPx * 0.52f).coerceIn(bottomStartPx + 1f, h)
                    val bottomStartRatio = (bottomStartPx / h).coerceIn(topRatio, 1f)
                    val bottomEndRatio = (bottomEndPx / h).coerceIn(bottomStartRatio, 1f)
                    if (topRatio > 0f) {
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            topRatio to Color.Black,
                            bottomStartRatio to Color.Black,
                            bottomEndRatio to Color.Transparent,
                            1f to Color.Transparent,
                            startY = 0f,
                            endY = h
                        )
                    } else {
                        Brush.verticalGradient(
                            0f to Color.Black,
                            bottomStartRatio to Color.Black,
                            bottomEndRatio to Color.Transparent,
                            1f to Color.Transparent,
                            startY = 0f,
                            endY = h
                        )
                    }
                } else {
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        topRatio.coerceAtLeast(0.001f) to Color.Black,
                        1f to Color.Black,
                        startY = 0f,
                        endY = h
                    )
                }
                onDrawWithContent {
                    drawContent()
                    drawRect(brush = maskBrush, blendMode = BlendMode.DstIn)
                }
            }
    } else {
        Modifier
    }
    Box(modifier = modifier.nestedScroll(nestedScrollConnection)) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .then(viewportEdgeMaskModifier)
                .padding(horizontal = 18.dp),
            contentPadding = PaddingValues(
                top = 18.dp,
                bottom = resolveChatListBottomPaddingDp(composerOverlap),
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (state.messages.isEmpty()) {
                item(key = "empty_chat_panel", contentType = "empty_chat_panel") {
                    EmptyChatPanel(
                        modelName = state.selectedModelName,
                        onChooseModel = onOpenRecommendedModels,
                        onImportModel = onImportChatModel,
                        showSetup = state.history.isEmpty() && state.localModels.isEmpty() && !state.isGenerating,
                        onOpenQuickStart = onOpenQuickStart
                    )
                }
            }
            itemsIndexed(
                items = messageRows,
                key = { _, row -> row.identity },
                contentType = { _, row ->
                    val message = row.message
                    when {
                        message.agentTrace != null -> "agent_trace"
                        message.role == Role.USER -> "user_message"
                        message.generatedImageRequest != null -> "assistant_image"
                        else -> "assistant_message"
                    }
                }
            ) { index, row ->
                val message = row.message
                // An agent turn is a transcript of what the agent did, not a chat reply. It is shown
                // inline so the conversation reads as one thread, but it is marked as machine work so
                // the user can tell an agent summary from the character speaking.
                val agentTrace = message.agentTrace
                val generatedImageRequest = message.generatedImageRequest
                val generatedImageJob = generatedImageRequest?.let { request ->
                    chatGeneratedImageJob(
                        request = request,
                        jobs = state.imageJobs,
                        activeConversationId = state.activeConversationId
                    )
                }
                val generatedImages = generatedImageRequest?.let { request ->
                    chatGeneratedImageItems(
                        request = request,
                        job = generatedImageJob,
                        availableImages = state.images
                    )
                }.orEmpty()
                val generatedImageVisualState = generatedImageRequest?.let { request ->
                    chatGeneratedImageUiState(
                        request = request,
                        job = generatedImageJob,
                        imageCount = generatedImages.size
                    )
                }
                if (agentTrace != null) {
                    // 「这一轮现在是不是在等我」：先读一次，没读到就**对最新一条有限轮询**。
                    //
                    // ## 为什么必须轮询（真机缺陷，2026-11-14）
                    //
                    // run 是在**气泡渲染之后**才进入 `WAITING_APPROVAL` 的。原先这里只读一次，
                    // 而且 `LaunchedEffect` 的 key（`message.id` / `turnId` / loader）在该时刻
                    // 全都没变，于是卡片上只有「等待你答复或授权」，**没有允许/拒绝按钮** ——
                    // 所有需要审批的工具（`device.screen`、`http.get`、`terminal.exec`、写外部）
                    // 在聊天里根本点不到批准，run 永远停在那里。
                    //
                    // 靠宿主传 live-run 状态不可行：那个加载器只对仍在 `listActive` 里的 run
                    // 给出非空值，停在等人状态的 run 拿不到稳定信号（`MCA-LIVE: no live run id`）。
                    //
                    // 所以这里自己等：**只有最新一条消息**需要等，且一旦读到交互就停止轮询，
                    // 历史气泡（`index != lastIndex`）仍然只读一次，不引入持续查询。
                    var interaction by remember(message.id, agentTrace.turnId) {
                        mutableStateOf<ChatAgentInteractionUi?>(null)
                    }
                    LaunchedEffect(
                        message.id,
                        agentTrace.turnId,
                        agentInteractionLoader,
                        agentInteractionSignal,
                        index,
                    ) {
                        suspend fun readInteraction(): ChatAgentInteractionUi? = try {
                            agentInteractionLoader.load(agentTrace.turnId)
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            // 取消不是失败：`LazyColumn` 回收 item 会取消这个 effect。
                            // 吞掉它会在已被取消的作用域里写 `interaction`，之后重组可能把
                            // "未加载完"当成"没有交互"。
                            throw cancelled
                        } catch (_: Throwable) {
                            null
                        }

                        interaction = readInteraction()
                        if (index != messageRows.lastIndex) return@LaunchedEffect

                        var waited = 0
                        while (interaction == null && waited < INTERACTION_WAIT_ATTEMPTS) {
                            kotlinx.coroutines.delay(INTERACTION_WAIT_POLL_MILLIS)
                            interaction = readInteraction()
                            waited += 1
                        }
                    }
                    AgentTraceBubble(
                        trace = agentTrace,
                        content = message.content,
                        traceLoader = agentTraceLoader,
                        interaction = interaction,
                        onOpenTask = onOpenAgentTask,
                        onOpenTaskList = onOpenAgentTaskList,
                        // 这两个不是"可选美化"：不接就是按钮点了没反应、run 永远停在等人。
                        onAnswerQuestion = onAnswerAgentQuestion,
                        onResolveApproval = onResolveAgentApproval
                    )
                    return@itemsIndexed
                }
                MessageBubble(
                    message = message,
                    readOnly = state.conversationReadOnly,
                    browserSessionId = state.activeConversationId,
                    characterCardHtml = characterCardHtml,
                    richBlocksEnabled = state.richBlocksEnabled,
                    contextTraceNames = contextTraceLibraryNames,
                    onOpenBrowserTask = onOpenBrowserTask,
                    generatedImageRequest = generatedImageRequest,
                    generatedImageJob = generatedImageJob,
                    generatedImageVisualState = generatedImageVisualState,
                    generatedImages = generatedImages,
                    onRetryChatImage = {
                        generatedImageRequest?.let { onRetryChatImageRequest(it.id) }
                    },
                    onCancelChatImage = {
                        generatedImageRequest?.let { onCancelChatImageGeneration(it.id) }
                    },
                    onApproveChatImage = {
                        generatedImageRequest?.let { onApproveChatImageRequest(it.id) }
                    },
                    onRejectChatImage = {
                        generatedImageRequest?.let { onRejectChatImageRequest(it.id) }
                    },
                    onContinueAssistantImageTurn = {
                        generatedImageRequest?.let { onContinueAssistantImageTurn(it.id) }
                    },
                    onOpenImageModels = onOpenModels,
                    onUseImageAsset = onUseImageAsset,
                    onImageToVideo = onImageToVideo,
                    onDeleteImageAsset = onDeleteImageAsset,
                    showAssistantActions = index == lastAssistantIndex && message.role == Role.ASSISTANT,
                    canRegenerate = !state.isGenerating && !state.conversationReadOnly,
                    canContinue = !state.isGenerating &&
                        !state.conversationReadOnly &&
                        message.content.isNotBlank(),
                    isGenerating = state.isGenerating && index == lastAssistantIndex,
                    generationPhase = if (state.isGenerating && index == lastAssistantIndex) {
                        state.generationPhase
                    } else {
                        null
                    },
                    generationTokenProgress = if (state.isGenerating && index == lastAssistantIndex) {
                        state.generationTokenProgress
                    } else {
                        null
                    },
                    generationPersistProgress = if (state.isGenerating && index == lastAssistantIndex) {
                        state.generationPersistProgress
                    } else {
                        null
                    },
                    generationStats = if (state.isGenerating && index == lastAssistantIndex) {
                        state.generationStats
                    } else {
                        null
                    },
                    onRegenerate = { actionDispatcher.regenerate(row.identity) },
                    onContinue = { actionDispatcher.continueAnswer(row.identity) },
                    onEdit = {
                        editTarget = ChatMessageEditTarget(
                            identity = row.identity,
                            initialText = displayInputWithoutAttachment(message.content)
                        )
                    },
                    onQuote = {
                        chatQuotedMessageFor(
                            message = message,
                            // `meLabel` 已在 composable 顶层解析：事件 lambda 不是 composable 作用域。
                            authorLabel = if (message.role == Role.USER) meLabel else assistantQuoteLabel
                        )?.let(onQuoteMessage)
                    },
                    canEditMessage = message.role == Role.USER &&
                        !state.isGenerating &&
                        !state.conversationReadOnly,
                    onTogglePinned = {
                        if (actionDispatcher.isCurrent(row.identity)) onTogglePinMessage(message.id)
                    },
                    canTogglePinned = !state.isGenerating && !state.conversationReadOnly,
                    onDeleteLastTurn = { actionDispatcher.deleteLastTurn(row.identity) },
                    canCopyMessage = { actionDispatcher.isCurrent(row.identity) },
                    modifier = Modifier.animateItem(
                        fadeInSpec = chatMessageAppearSpec,
                        placementSpec = chatMessagePlacementSpec,
                        fadeOutSpec = chatMessageRemoveSpec
                    )
                )
            }
            state.browserTask?.takeIf { task ->
                task.kind == BrowserTaskKind.SEARCH && !task.windowVisible && task.phase in setOf(
                    BrowserTaskPhase.SEARCHING,
                    BrowserTaskPhase.AWAITING_CONFIRMATION
                )
            }?.let { task ->
                item(key = task.taskId, contentType = "browser_search_card") {
                    Column(
                        modifier = Modifier
                            .animateItem(
                                fadeInSpec = chatMessageAppearSpec,
                                placementSpec = chatMessagePlacementSpec,
                                fadeOutSpec = chatMessageRemoveSpec
                            )
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(McaIcons.Search, contentDescription = null, modifier = Modifier.size(McaIconSize.S))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                task.query.orEmpty(),
                                modifier = Modifier.weight(1f),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodyMedium
                            )
                            McaIconButton(
                                contentDescription = stringResource(
                                    R.string.chat_retrieval_cancel
                                ),
                                onClick = {
                                onBrowserTaskEvent(
                                    BrowserTaskEvent(
                                        task.taskId, task.navigationId, BrowserTaskAction.CANCEL
                                    )
                                )
                            }, glyphSize = McaIconSize.L) { Icon(McaIcons.Close, contentDescription = null) }
                        }
                        Text(
                            if (task.phase == BrowserTaskPhase.SEARCHING) {
                                stringResource(R.string.chat_retrieval_running)
                            } else {
                                stringResource(R.string.chat_retrieval_pick_source)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        task.candidateUrls.forEach { url ->
                            McaButton(style = McaButtonStyle.Text,onClick = {
                                onBrowserTaskEvent(
                                    BrowserTaskEvent(
                                        task.taskId, task.navigationId,
                                        BrowserTaskAction.SELECT_RESULT, url = url,
                                        userInitiated = true
                                    )
                                )
                            }, modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    url, modifier = Modifier.fillMaxWidth(), maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
        ChatDeviceStatusOverlay(
            state = state,
            modifier = Modifier.matchParentSize().padding(bottom = composerOverlap)
        )
        AnimatedVisibility(
            visible = showScrollToBottomPill,
            enter = fadeIn(McaMotion.fade(150)) + scaleIn(
                initialScale = 0.84f,
                animationSpec = McaMotion.sizeChange
            ),
            exit = fadeOut(McaMotion.fade(110)) + scaleOut(
                targetScale = 0.84f,
                animationSpec = McaMotion.sizeChange
            ),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = (composerOverlap - 2.dp).coerceAtLeast(0.dp))
        ) {
            val pillInteraction = remember { MutableInteractionSource() }
            // Full 48dp accessible hit target wrapping a sleek 36dp visual capsule docked just
            // above the composer bar, with high-occlusion surfaceBright in Soft-Light Glass mode.
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(48.dp)
                    .mcaPressScale(pillInteraction)
                    .clip(CircleShape)
                    .clickable(
                        interactionSource = pillInteraction,
                        indication = ripple(bounded = true),
                        role = SemanticsRole.Button,
                        onClick = {
                            haptics.confirm()
                            onScrollToBottom()
                        }
                    )
                    .semantics { contentDescription = scrollToBottomLabel }
            ) {
                Surface(
                    shape = CircleShape,
                    color = if (softGlass) {
                        MaterialTheme.colorScheme.surfaceBright
                    } else {
                        MaterialTheme.colorScheme.surface
                    },
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    tonalElevation = if (softGlass) 0.dp else 1.dp,
                    shadowElevation = if (softGlass) 0.dp else 3.dp,
                    border = BorderStroke(
                        0.5.dp,
                        MaterialTheme.colorScheme.outlineVariant.copy(
                            alpha = if (softGlass) 0.34f else 0.72f
                        )
                    ),
                    modifier = Modifier
                        .size(36.dp)
                        .mcaSoftGlass(CircleShape, McaSoftGlassTier.Pill, sampleBackdrop = false)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = McaIcons.KeyboardArrowDown,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }
    }
    editTarget?.let { target ->
        ChatMessageEditDialog(
            initialText = target.initialText,
            onDismiss = { editTarget = null },
            onConfirm = { text ->
                editTarget = null
                onEditAndResend(target.identity, text)
            }
        )
    }
}

/**
 * 等一轮运行转到"等我回答/审批"的上限：2 秒 × 45 次 = 90 秒。
 *
 * 一次工具调用审批从"运行开始"到"发起审批"通常远小于这个窗口；超时后就停止轮询，
 * 避免一条迟迟没有交互的消息永久占着一个协程。
 */
private const val INTERACTION_WAIT_ATTEMPTS = 45
private const val INTERACTION_WAIT_POLL_MILLIS = 2_000L
