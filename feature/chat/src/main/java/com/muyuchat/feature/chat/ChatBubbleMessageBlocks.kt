package com.muyuchat.feature.chat
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaIconPlate
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaPlateSize

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import com.muyuchat.core.designsystem.McaIconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaMotion
import com.muyuchat.core.engine.ChatMessage
import com.muyuchat.core.engine.ChatGeneratedImageRequest
import com.muyuchat.core.engine.GenerationPhase
import com.muyuchat.core.engine.RuntimeStats
import com.muyuchat.core.engine.PersistProgress
import com.muyuchat.core.engine.TokenProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.muyuchat.core.designsystem.McaIconSize

private data class CharacterHtmlProjection(
    val messageId: String,
    val source: String,
    val preview: String?,
    val blocks: List<CharacterHtmlBlock>?
)

/**
 * Display-rate token pacer for active streaming turns.
 *
 * Network SSE and local JNI chunks arrive in uneven bursts. When [isGenerating] is true, this
 * reveals newly appended characters smoothly across display frames using surrogate-safe prefixes
 * ([safePrefix]), and snaps immediately to [content] as soon as generation completes or when
 * system animations are disabled.
 */
@Composable
internal fun rememberSmoothedStreamingText(
    content: String,
    isGenerating: Boolean,
    contentIdentity: ChatMessageIdentity
): String {
    if (!isGenerating || content.isEmpty()) return content
    // Read the scale during composition so later chunks and mid-reply changes stay visible.
    val motion = rememberCoroutineScope().coroutineContext[MotionDurationScale]
    if (motion != null && motion.scaleFactor <= 0f) return content
    var revealedChars by remember(contentIdentity) { mutableIntStateOf(content.length) }
    val latestTarget by rememberUpdatedState(content)
    if (revealedChars > content.length) {
        revealedChars = content.length
    }
    LaunchedEffect(contentIdentity, isGenerating) {
        while (true) {
            if (revealedChars == latestTarget.length) {
                snapshotFlow { latestTarget.length }.first { it != revealedChars }
            }
            withFrameNanos { }
            val targetLen = latestTarget.length
            val current = revealedChars
            if (current < targetLen) {
                val backlog = targetLen - current
                val step = (backlog / 3).coerceAtLeast(2)
                revealedChars = (current + step).coerceAtMost(targetLen)
            } else if (current > targetLen) {
                revealedChars = targetLen
            }
        }
    }
    val effectiveChars = revealedChars.coerceIn(0, content.length)
    return if (effectiveChars >= content.length) {
        content
    } else {
        content.safePrefix(effectiveChars)
    }
}

@Composable
internal fun AssistantMessageBlock(
    modifier: Modifier = Modifier,
    message: ChatMessage,
    readOnly: Boolean,
    browserSessionId: String?,
    characterCardHtml: Boolean,
    onOpenBrowserTask: (BrowserTaskLaunch) -> Unit,
    generatedImageRequest: ChatGeneratedImageRequest?,
    generatedImageJob: ImageGenerationUiJob?,
    generatedImageVisualState: ChatGeneratedImageUiState?,
    generatedImages: List<ImageAssetUiItem>,
    onRetryChatImage: () -> Unit,
    onCancelChatImage: () -> Unit,
    onApproveChatImage: () -> Unit,
    onRejectChatImage: () -> Unit,
    onContinueAssistantImageTurn: () -> Unit,
    onOpenImageModels: () -> Unit,
    onUseImageAsset: (String) -> Unit,
    onDeleteImageAsset: (String) -> Unit,
    onImageToVideo: ((String, String) -> Unit)? = null,
    showActions: Boolean,
    canRegenerate: Boolean,
    canContinue: Boolean,
    isGenerating: Boolean,
    generationPhase: GenerationPhase?,
    generationTokenProgress: TokenProgress?,
    generationPersistProgress: PersistProgress?,
    generationStats: RuntimeStats?,
    onRegenerate: () -> Unit,
    onContinue: () -> Unit,
    onTogglePinned: () -> Unit,
    canTogglePinned: Boolean,
    onDeleteLastTurn: () -> Unit,
    onQuote: () -> Unit,
    onCopy: () -> Unit,
    copied: Boolean = false,
    /** Live library names for the trace panel; the trace's own recorded names win over these. */
    contextTraceNames: ContextTraceLibraryNames = ContextTraceLibraryNames(),
    /**
     * 安全富文本块开关：由 `ChatUiState.richBlocksEnabled`（设置层投影）提供。
     * 默认 false，既有 Markdown/角色卡预览路径完全不变。
     */
    richBlocksEnabled: Boolean = false
) {
    val richTextIdentity = ChatMessageIdentity(browserSessionId, message.id)
    // 自动朗读：只在生成结束后念一次整段回答（见 AutoReadAloudEffect 的 KDoc）。
    // 关闭时不产生任何副作用，也不绑定引擎（ChatTtsSpeaker 懒初始化）。
    AutoReadAloudEffect(
        messageKey = message.id,
        text = message.content,
        isComplete = !isGenerating
    )
    // i18n: 文案统一在 composable 顶层取一次，下面的按钮/无障碍内容 lambda 只引用局部变量，
    // 避免在事件回调 lambda 里调用 stringResource。
    val backToPreviewLabel = stringResource(R.string.chat_bubble_message_blocks_back_to_preview)
    val viewSourceLabel = stringResource(R.string.chat_bubble_message_blocks_view_source)
    val htmlOnlyUndisplayableLabel = stringResource(R.string.chat_bubble_message_blocks_html_only_undisplayable)
    val contextSourcesLabel = stringResource(R.string.chat_bubble_message_blocks_context_sources)
    val unpinContextLabel = stringResource(R.string.chat_bubble_message_blocks_unpin_context)
    val pinContextLabel = stringResource(R.string.chat_bubble_message_blocks_pin_context)
    val quoteReplyLabel = stringResource(R.string.chat_bubble_message_blocks_quote_reply)
    val streamedContent = rememberSmoothedStreamingText(
        content = message.content,
        isGenerating = isGenerating,
        contentIdentity = richTextIdentity
    )
    val contextTrace = remember(message.id, message.contextAssemblyTraceJson) {
        parseContextAssemblyTrace(message.contextAssemblyTraceJson)
    }
    var showContextTrace by remember(message.id) { mutableStateOf(false) }
    val htmlCandidate = remember(message.content, characterCardHtml) {
        characterHtmlMayNeedPreview(message.content) &&
            (characterCardHtml || characterHtmlHasStatus(message.content))
    }
    val htmlProjection by produceState<CharacterHtmlProjection?>(
        initialValue = null,
        key1 = message.id,
        key2 = if (htmlCandidate) message.content else null,
        key3 = htmlCandidate
    ) {
        val blocks = if (htmlCandidate) {
            withContext(Dispatchers.Default) { characterHtmlBlocks(message.content) }
        } else null
        val preview = blocks?.joinToString("\n\n") { block ->
            when (block) {
                is CharacterHtmlBlock.Text -> block.content
                is CharacterHtmlBlock.Details -> listOf(block.title, block.content)
                    .filter(String::isNotBlank)
                    .joinToString("\n")
            }
        }
        value = CharacterHtmlProjection(message.id, message.content, preview, blocks)
    }
    val currentProjection = htmlProjection?.takeIf { it.messageId == message.id }
    val visibleHtmlPreview = currentProjection?.preview?.takeIf { htmlCandidate }
    val visibleHtmlBlocks = currentProjection?.blocks?.takeIf { htmlCandidate }
    val previewPending = htmlCandidate && currentProjection?.source != message.content && visibleHtmlPreview == null
    // 富文本块只在生成结束后解析：流式半截标签不该反复切换布局；关闭时完全不进入该路径。
    val richBlocksActive = richBlocksEnabled && !isGenerating
    val richProjection by produceState<RichBlockResult?>(
        initialValue = null,
        key1 = message.id,
        key2 = if (richBlocksActive) message.content else null,
        key3 = richBlocksActive,
    ) {
        value = if (richBlocksActive && message.content.isNotBlank()) {
            withContext(Dispatchers.Default) { sanitizeRichBlocks(message.content) }
        } else {
            null
        }
    }
    var showHtmlSource by remember(message.id) { mutableStateOf(false) }
    Surface(
        color = Color.Transparent,
        shape = RoundedCornerShape(0.dp),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        border = null,
        modifier = modifier
            .fillMaxWidth()
            .padding(end = 4.dp)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 2.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // agent 总结消息把 `agent-run:<runId>` 写在 reasoningContent 列当去重标记
            // （复用该列以避免一次只为内部标记的 schema 迁移）。它不是推理内容：
            // 原样渲染会把 `agent-run:run-xxxx` 显示成"模型的思考过程"。
            val reasoningText = message.reasoningContent
                .takeIf { it.isNotBlank() && !it.startsWith(AGENT_RUN_MARKER) }
                .orEmpty()
            if (reasoningText.isNotBlank()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top
                ) {
                    AnimatedMcaAssistantMark(
                        isGenerating = isGenerating,
                        modifier = Modifier.padding(top = 1.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    ReasoningPanel(
                        content = reasoningText,
                        durationMs = message.reasoningDurationMs,
                        awaitingFinalAnswer = isGenerating && message.content.isBlank(),
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            if (message.content.isBlank() && reasoningText.isBlank()) {
                if (isGenerating) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top
                    ) {
                        AnimatedMcaAssistantMark(
                            isGenerating = true,
                            modifier = Modifier.padding(top = 1.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        PendingReasoningPanel(
                            ownerCreatedAt = message.createdAt,
                            phase = generationPhase,
                            tokenProgress = generationTokenProgress,
                            persistProgress = generationPersistProgress,
                            modifier = Modifier.weight(1f)
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.height(18.dp))
                }
            } else if (message.content.isNotBlank() && generatedImageRequest == null) {
                val richResult = richProjection
                if (richBlocksActive && richResult != null && richResult.detected) {
                    var showRichSource by remember(message.id) { mutableStateOf(false) }
                    Column {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            McaButton(style = McaButtonStyle.Text, onClick = { showRichSource = !showRichSource }) {
                                Text(if (showRichSource) backToPreviewLabel else viewSourceLabel)
                            }
                        }
                        SelectionContainer {
                            when {
                                showRichSource -> PagedAssistantRichText(
                                    message.content,
                                    contentIdentity = richTextIdentity
                                )

                                richResult.blocks.isEmpty() -> Text(
                                    htmlOnlyUndisplayableLabel,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )

                                else -> RichBlockView(
                                    blocks = richResult.blocks,
                                    truncated = richResult.truncated,
                                )
                            }
                        }
                    }
                } else if (visibleHtmlPreview != null) {
                    Column {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            McaButton(style = McaButtonStyle.Text,onClick = { showHtmlSource = !showHtmlSource }) {
                                Text(if (showHtmlSource) backToPreviewLabel else viewSourceLabel)
                            }
                        }
                        SelectionContainer {
                            if (showHtmlSource) {
                                PagedAssistantRichText(message.content, contentIdentity = richTextIdentity)
                            } else if (visibleHtmlBlocks != null) {
                                CharacterHtmlBlocksContent(visibleHtmlBlocks)
                            } else {
                                PagedAssistantRichText(visibleHtmlPreview, contentIdentity = richTextIdentity)
                            }
                        }
                    }
                } else if (previewPending) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else if (isGenerating) {
                    // Defer SelectionContainer registration until streaming settles so SelectionRegistrar
                    // does not re-index layout coordinates on every incoming token frame.
                    PagedAssistantRichText(
                        streamedContent,
                        contentIdentity = richTextIdentity,
                        isStreaming = true
                    )
                } else {
                    SelectionContainer {
                        PagedAssistantRichText(
                            streamedContent,
                            contentIdentity = richTextIdentity,
                            isStreaming = false
                        )
                    }
                }
            }
            if (generatedImageRequest != null && generatedImageVisualState != null) {
                ChatGeneratedImageContent(
                    request = generatedImageRequest,
                    job = generatedImageJob,
                    visualState = generatedImageVisualState,
                    images = generatedImages,
                    readOnly = readOnly,
                    onRetry = onRetryChatImage,
                    onCancel = onCancelChatImage,
                    onApprove = onApproveChatImage,
                    onReject = onRejectChatImage,
                    onContinueAssistantImageTurn = onContinueAssistantImageTurn,
                    onOpenImageModels = onOpenImageModels,
                    onUseImageAsset = onUseImageAsset,
                    onDeleteImageAsset = onDeleteImageAsset,
                    onImageToVideo = onImageToVideo
                )
            }
            // 回答尾部：正文与尾部之间仍由外层 12dp 分界；尾部内部（统计 → 来源 → 操作）用更紧
            // 的 4dp 节奏，让它们读作同一条回答，而不影响推理区、图片和正文的既有间距。
            Column(
                modifier = Modifier.animateContentSize(animationSpec = McaMotion.sizeChangePx),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (isGenerating) {
                    GenerationPerformanceLine(generationStats)
                } else {
                    if (generatedImageRequest == null && !characterCardHtml && message.content.isNotBlank()) {
                        ChatHtmlPreviewActions(richTextIdentity, message.content)
                    }
                    message.generationMetricsFields()?.let { fields ->
                        GenerationMetricsRow(fields)
                    }
                }
                if (message.sourceReferences.isNotEmpty() || message.webSearchTrace?.hasContent == true) {
                    WebSearchSourcesRow(
                        sources = message.sourceReferences,
                        trace = message.webSearchTrace,
                        sessionId = browserSessionId,
                        messageId = message.id,
                        onOpenBrowserTask = onOpenBrowserTask
                    )
                }
                if (contextTrace != null) {
                    McaButton(style = McaButtonStyle.Text,
                        onClick = { showContextTrace = true },
                        modifier = Modifier.testTag("context-trace-${message.id}"),
                        contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp)
                    ) {
                        Icon(McaIcons.Info, contentDescription = null, modifier = Modifier.size(McaIconSize.Xs))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(contextSourcesLabel, style = MaterialTheme.typography.labelMedium)
                    }
                }
                if (showActions) {
                    Spacer(modifier = Modifier.height(2.dp))
                    AssistantActionRow(
                        readOnly = readOnly,
                        canRegenerate = canRegenerate,
                        onRegenerate = onRegenerate,
                        canContinue = canContinue,
                        onContinue = onContinue,
                        onDeleteLastTurn = onDeleteLastTurn,
                        onQuote = onQuote,
                        onCopy = onCopy,
                        copied = copied,
                        pinned = message.pinned,
                        canTogglePinned = canTogglePinned,
                        onTogglePinned = onTogglePinned,
                        // 朗读：宿主（app 层）通过 LocalChatSpeech 注入平台 TTS 实现。
                        // 没有注入时为 null，菜单里就不会出现「朗读回答」这一项；注入时菜单项
                        // 按 speech.speaking 在「朗读回答 / 停止朗读」之间切换（停止入口在这里）。
                        readAloud = LocalChatSpeech.current,
                        readAloudText = message.content
                    )
                } else if (!readOnly) {
                    val accent = mcaChatAccent()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        McaIconButton(
                            contentDescription = if (message.pinned) unpinContextLabel else pinContextLabel,
                            onClick = onTogglePinned,
                            enabled = canTogglePinned,
                            hapticsEnabled = false,
                            size = 48.dp,
                            glyphSize = McaPlateSize.Medium,
                            tint = if (message.pinned) accent else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                        ) {
                            McaIconPlate(
                                size = 32.dp,
                                selected = message.pinned,
                                enabled = canTogglePinned,
                                accent = accent,
                            ) {
                                Icon(
                                    if (message.pinned) McaIcons.PushPin else McaIcons.PinUnselected,
                                    contentDescription = null,
                                    modifier = Modifier.size(McaIconSize.Optical.Inline),
                                )
                            }
                        }
                        McaIconButton(
                            contentDescription = quoteReplyLabel,
                            onClick = onQuote,
                            hapticsEnabled = false,
                            size = 48.dp,
                            glyphSize = McaPlateSize.Medium,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                        ) {
                            McaIconPlate(size = 32.dp, animateColors = false) {
                                Icon(
                                    McaIcons.ChatBubbleOutline,
                                    contentDescription = null,
                                    modifier = Modifier.size(McaIconSize.Xs),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    if (showContextTrace && contextTrace != null) {
        ContextAssemblyTraceDialog(
            contextTrace,
            onDismiss = { showContextTrace = false },
            names = contextTraceNames
        )
    }
}

/**
 * 去重标记前缀，与 `RoomAgentTurnSummarySink` 的 `RUN_MARKER_PREFIX` 必须一致。
 *
 * 它不是推理内容，是持久层复用了 `reasoningContent` 列存放的内部值；
 * 渲染时必须跳过，否则用户会看到 `agent-run:run-xxxx` 被当成"模型的思考过程"。
 * `AgentRunMarkerContractTest` 会在两侧不一致时失败。
 */
private const val AGENT_RUN_MARKER: String = "agent-run:"
