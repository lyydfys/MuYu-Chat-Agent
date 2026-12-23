package com.muyuchat.feature.chat

import com.muyuchat.core.designsystem.McaIconSize
import com.muyuchat.core.designsystem.McaIcons
import android.content.ClipData
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import com.muyuchat.core.designsystem.LocalMcaDarkTheme
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import com.muyuchat.core.designsystem.McaIconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaIconPlate
import com.muyuchat.core.designsystem.McaPlateSize
import androidx.compose.ui.unit.sp
import com.muyuchat.core.engine.ChatMessage
import com.muyuchat.core.engine.ChatGeneratedImageRequest
import com.muyuchat.core.engine.GenerationPhase
import com.muyuchat.core.engine.Role
import com.muyuchat.core.engine.RuntimeStats
import com.muyuchat.core.engine.PersistProgress
import com.muyuchat.core.engine.TokenProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.muyuchat.core.designsystem.LocalMcaSoftGlassTheme
import com.muyuchat.core.designsystem.appearance.LocalMcaChatTextAppearance
import com.muyuchat.core.designsystem.McaMotion
import com.muyuchat.core.designsystem.McaSoftGlassTier
import com.muyuchat.core.designsystem.mcaSoftGlass
import com.muyuchat.core.designsystem.rememberMcaHaptics

@Composable
internal fun MessageBubble(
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
    showAssistantActions: Boolean,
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
    onEdit: () -> Unit,
    onQuote: () -> Unit,
    canEditMessage: Boolean,
    canCopyMessage: () -> Boolean,
    /**
     * Live world-book/knowledge-base names for the "上下文来源" panel. Defaulted: a caller that
     * cannot supply names still renders recorded names (or a readable placeholder), never a UUID.
     */
    contextTraceNames: ContextTraceLibraryNames = ContextTraceLibraryNames(),
    /** 安全富文本块渲染开关（设置层提供；默认关闭保持既有 Markdown 外观）。 */
    richBlocksEnabled: Boolean = false,
    modifier: Modifier = Modifier
) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val haptics = rememberMcaHaptics()
    val isUser = message.role == Role.USER

    // `modifier` carries the LazyColumn item animation (appearance/move/removal springs) and is
    // applied to the item's root node. Static layout is unchanged: fillMaxWidth plus the same
    // horizontal arrangement as before.
    // Copy confirmation reflects a successful clipboard write: the action row swaps to a check
    // for ~1.4s and returns to the copy glyph without changing button geometry. User and assistant
    // messages now share this in-place confirmation instead of the user side raising a Toast.
    // `message.id` keeps the confirmation isolated per message: copying A never marks B as copied.
    var copiedRecently by remember(message.id) { mutableStateOf(false) }
    LaunchedEffect(copiedRecently) {
        if (copiedRecently) {
            delay(1_400)
            copiedRecently = false
        }
    }
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        if (isUser) {
            UserMessageBubble(
                message = message,
                readOnly = readOnly,
                canEdit = canEditMessage,
                onTogglePinned = {
                    haptics.confirm()
                    onTogglePinned()
                },
                canTogglePinned = canTogglePinned,
                onEdit = onEdit,
                onQuote = onQuote,
                copied = copiedRecently,
                onCopy = {
                    if (canCopyMessage()) {
                        val copyText = displayInputWithoutAttachment(message.content)
                        if (copyText.isNotBlank()) {
                            haptics.confirm()
                            scope.launch {
                                if (!canCopyMessage()) return@launch
                                clipboard.setClipEntry(
                                    ClipEntry(ClipData.newPlainText("MCA", copyText))
                                )
                                // Feedback only after the real clipboard write succeeded.
                                copiedRecently = true
                            }
                        }
                    }
                }
            )
        } else {
            AssistantMessageBlock(
                modifier = Modifier.fillMaxWidth(),
                message = message,
                readOnly = readOnly,
                browserSessionId = browserSessionId,
                characterCardHtml = characterCardHtml,
                richBlocksEnabled = richBlocksEnabled,
                onOpenBrowserTask = onOpenBrowserTask,
                generatedImageRequest = generatedImageRequest,
                generatedImageJob = generatedImageJob,
                generatedImageVisualState = generatedImageVisualState,
                generatedImages = generatedImages,
                onRetryChatImage = onRetryChatImage,
                onCancelChatImage = onCancelChatImage,
                onApproveChatImage = onApproveChatImage,
                onRejectChatImage = onRejectChatImage,
                onContinueAssistantImageTurn = onContinueAssistantImageTurn,
                onOpenImageModels = onOpenImageModels,
                onUseImageAsset = onUseImageAsset,
                onDeleteImageAsset = onDeleteImageAsset,
                onImageToVideo = onImageToVideo,
                showActions = showAssistantActions,
                canRegenerate = canRegenerate,
                canContinue = canContinue,
                isGenerating = isGenerating,
                generationPhase = generationPhase,
                generationTokenProgress = generationTokenProgress,
                generationPersistProgress = generationPersistProgress,
                generationStats = generationStats,
                onRegenerate = onRegenerate,
                onContinue = onContinue,
                onTogglePinned = {
                    haptics.confirm()
                    onTogglePinned()
                },
                canTogglePinned = canTogglePinned,
                onDeleteLastTurn = onDeleteLastTurn,
                onQuote = onQuote,
                onCopy = {
                    if (canCopyMessage()) {
                        haptics.confirm()
                        scope.launch {
                            if (!canCopyMessage()) return@launch
                            clipboard.setClipEntry(
                                ClipEntry(ClipData.newPlainText("MCA", message.content))
                            )
                            copiedRecently = true
                        }
                    }
                },
                copied = copiedRecently,
                contextTraceNames = contextTraceNames
            )
        }
    }
}

@Composable
private fun UserMessageBubble(
    message: ChatMessage,
    readOnly: Boolean,
    canEdit: Boolean,
    onTogglePinned: () -> Unit,
    canTogglePinned: Boolean,
    onEdit: () -> Unit,
    onQuote: () -> Unit,
    copied: Boolean,
    onCopy: () -> Unit
) {
    val context = LocalContext.current
    // 本气泡里四处无障碍描述（图片占位、固定/取消固定、复制/已复制）都在这里取好：
    // 调用点分别落在 ifBlank 的内联 lambda、McaIconButton 的参数位置和条件表达式里，
    // 统一用 composable 顶层的 val + stringResource，避免在非 composable 作用域直接取资源。
    val imageAttachmentFallbackLabel = stringResource(R.string.chat_message_bubble_screens_image_attachment_description)
    val unpinContextLabel = stringResource(R.string.chat_message_bubble_screens_unpin_context)
    val pinContextLabel = stringResource(R.string.chat_message_bubble_screens_pin_context)
    val copiedLabel = stringResource(R.string.chat_message_bubble_screens_copied)
    val copyPromptLabel = stringResource(R.string.chat_message_bubble_screens_copy_prompt)
    // The bubble colour was hardcoded to a light value, so on a dark theme the user's own
    // messages rendered as solid white blocks. It now follows the same
    // "if (darkTheme) colorScheme.<role> else <light value>" shape the rest of this file uses --
    // primaryContainer at 0.42 is the brand-tinted surface already used for blue surfaces at
    // lines 2287, 2389 and 2490, and surfaceVariant is the neutral one used at 2391 and 4080.
    // Only the two colour expressions change: size, radius, padding, spacing and text are untouched.
    val darkTheme = LocalMcaDarkTheme.current
    val softGlass = LocalMcaSoftGlassTheme.current
    val bubbleColor = when {
        softGlass && darkTheme -> Color(0x991A4F9C)
        softGlass -> Color(0xC8DCEBFF)
        darkTheme -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f)
        else -> Color(0xFFEEF4FF)
    }
    // The colour above is an alpha-modified derived value, so Surface cannot resolve a matching
    // content colour through contentColorFor and falls back to the ambient one, which left the text
    // dim against the blue. On dark the pair is explicit: onPrimaryContainer is the role that
    // belongs with primaryContainer. On light LocalContentColor.current is exactly what Surface
    // would have fallen back to, so the light rendering is unchanged down to the colour value.
    val bubbleContentColor = if (darkTheme) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        LocalContentColor.current
    }
    val attachmentPlaceholderColor = if (darkTheme) {
        MaterialTheme.colorScheme.surfaceVariant
    } else {
        Color.White.copy(alpha = 0.72f)
    }
    val copyableContent = displayInputWithoutAttachment(message.content)
    // Press feedback for the message action buttons; drawn in graphicsLayer, no layout change and
    // the 48dp touch target stays exactly as before.
    val pinInteraction = remember { MutableInteractionSource() }
    val copyInteraction = remember { MutableInteractionSource() }
    val visibleImageAttachments by produceState(
        initialValue = message.imageAttachments.takeIf { it.size <= 1 }.orEmpty(),
        key1 = message.imageAttachments
    ) {
        // Legacy histories may keep distinct content:// URIs for the same bytes.
        // Resolve their identities off the UI thread before showing thumbnails.
        value = withContext(Dispatchers.IO) {
            deduplicateChatImageAttachments(message.imageAttachments) { uri ->
                chatImageAttachmentContentIdentity(context, uri)
            }
        }
    }
    val bubbleShape = RoundedCornerShape(
        topStart = 20.dp,
        topEnd = 20.dp,
        bottomStart = 20.dp,
        bottomEnd = 6.dp
    )
    Column(
        modifier = Modifier.widthIn(max = 280.dp),
        horizontalAlignment = Alignment.End
    ) {
        Surface(
            color = bubbleColor,
            contentColor = bubbleContentColor,
            shape = bubbleShape,
            border = BorderStroke(
                0.5.dp,
                if (darkTheme) {
                    MaterialTheme.colorScheme.primary.copy(alpha = if (softGlass) 0.22f else 0.28f)
                } else {
                    McaPrimaryBlue.copy(alpha = if (softGlass) 0.14f else 0.16f)
                }
            ),
            modifier = Modifier
                .fillMaxWidth()
                .mcaSoftGlass(bubbleShape, McaSoftGlassTier.TintedAccent, sampleBackdrop = false)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 17.dp, vertical = 13.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (visibleImageAttachments.isNotEmpty()) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.horizontalScroll(rememberScrollState())
                    ) {
                        // Each attachment keeps its own retry epoch and request identity (URI plus the
                        // attachment identity as task identity), so an insert or reorder never borrows a
                        // neighbour's decoded state and a stale frame is never shown for another item.
                        visibleImageAttachments.forEach { attachment ->
                            key(attachment.uriString) {
                                val attachmentDisplay = rememberChatImageBitmap(
                                    context = context,
                                    uriString = attachment.uriString,
                                    maxDimensionPx = 384,
                                    revisionKey = attachment.uriString,
                                    taskIdentity = attachment.uriString
                                )
                                val displayBitmap = attachmentDisplay.readyValue
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = attachmentPlaceholderColor,
                                    modifier = Modifier.size(104.dp)
                                ) {
                                    when {
                                        displayBitmap != null -> Image(
                                            bitmap = displayBitmap.asImageBitmap(),
                                            contentDescription = attachment.name.ifBlank { imageAttachmentFallbackLabel },
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                        // 历史图片文件已丢失/被删除时只降级成一行浅色提示：
                                        // 不显示红色错误、不提供无意义的“重试”，也不影响正文。
                                        // 只有本轮用户新选的图片不可读才会在执行层给出可操作错误。
                                        attachmentDisplay.phase == ImageDisplayPhase.FAILED -> Column(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .padding(6.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.Center
                                        ) {
                                            Icon(
                                                McaIcons.Image,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                                            )
                                            // 纯函数返回资源 id，文案在这里解析，英文界面下才会是英文。
                                            imageAbsenceHint(
                                                hasOtherContent = message.content.isNotBlank() ||
                                                    visibleImageAttachments.size > 1
                                            )?.let { hintRes ->
                                                Text(
                                                    stringResource(hintRes),
                                                    fontSize = 11.sp,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                        .copy(alpha = 0.75f)
                                                )
                                            }
                                        }
                                        attachmentDisplay.phase == ImageDisplayPhase.LOADING -> Box(
                                            modifier = Modifier.fillMaxSize(),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(20.dp),
                                                strokeWidth = 2.dp
                                            )
                                        }
                                        else -> Box(
                                            modifier = Modifier.fillMaxSize(),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                McaIcons.Image,
                                                contentDescription = null,
                                                tint = mcaChatAccent().copy(alpha = 0.72f)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (message.content.isNotBlank()) {
                    PagedPlainMessageText(
                        content = message.content,
                        // Third hardcoded light value in this function. The bubble background became
                        // theme-aware first, which left this near-black text on a blue surface:
                        // readable enough to look deliberate, dim enough to be wrong. An explicit
                        // colour here also wins over the Surface contentColor above, which is why
                        // that pair on its own did not fix it. Light keeps 0xFF202124 exactly.
                        // 用户消息正文也吃外观页的自定义颜色：默认（未设置）时保留原来的深色/主题色，
                        // 因为这两个值是在蓝底气泡上实测出来的，不能换成 onSurface。
                        color = LocalMcaChatTextAppearance.current.textColorArgb?.let { Color(it) }
                            ?: if (darkTheme) MaterialTheme.colorScheme.onPrimaryContainer else Color(0xFF202124),
                        // 24sp = 1.5× the 16sp body size, matching Gemini's message density
                        // (16/24) and the assistant paragraph ratio of ~1.47×. The 20sp (1.25×)
                        // attempt was too tight: CJK glyphs fill the em box, so Chinese text at
                        // 1.25× collides visually. The old 24sp was never the problem — the
                        // assistant body at 1.53× was.
                        // 度量统一从 ChatTextMetrics 取（16sp/24sp），并按用户倍数缩放；
                        // 默认 1.0 时与写死值完全一致。
                        style = ChatTextMetrics.userBody()
                    )
                }
            }
        }
        val pinIconScale by animateFloatAsState(
            targetValue = if (message.pinned) 1.12f else 1.0f,
            animationSpec = McaMotion.sizeChange,
            label = "userPinIconScale"
        )
        val pinIconRotation by animateFloatAsState(
            targetValue = if (message.pinned) 12f else 0f,
            animationSpec = McaMotion.sizeChange,
            label = "userPinIconRotation"
        )
        val accent = mcaChatAccent()
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (!readOnly) {
                McaIconButton(
                    contentDescription = if (message.pinned) unpinContextLabel else pinContextLabel,
                    onClick = onTogglePinned,
                    enabled = canTogglePinned,
                    hapticsEnabled = false,
                    interactionSource = pinInteraction,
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
                            modifier = Modifier
                                .size(McaIconSize.Optical.Inline)
                                .graphicsLayer {
                                    scaleX = pinIconScale
                                    scaleY = pinIconScale
                                    rotationZ = pinIconRotation
                                },
                        )
                    }
                }
            }
            if (copyableContent.isNotBlank()) {
            McaIconButton(
                contentDescription = if (copied) copiedLabel else copyPromptLabel,
                onClick = onCopy,
                hapticsEnabled = false,
                interactionSource = copyInteraction,
                glyphSize = McaPlateSize.Medium,
            ) {
                McaIconPlate(
                    size = 32.dp,
                    selected = copied,
                    accent = accent,
                ) {
                    AnimatedContent(
                        targetState = copied,
                        transitionSpec = {
                            (fadeIn(tween(150)) + scaleIn(initialScale = 0.72f, animationSpec = McaMotion.sizeChange))
                                .togetherWith(fadeOut(tween(100)) + scaleOut(targetScale = 0.72f))
                        },
                        label = "userCopyIconSwap"
                    ) { isCopied ->
                        Icon(
                            if (isCopied) McaIcons.Check else McaIcons.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(McaIconSize.Optical.Inline),
                            tint = if (isCopied) {
                                accent
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f)
                            }
                        )
                    }
                }
            }
            }
            if (!readOnly) {
                UserMessageActionMenu(
                    readOnly = readOnly,
                    canEdit = canEdit,
                    onEdit = onEdit,
                    onQuote = onQuote
                )
            }
        }
    }
}
