package com.muyuchat.feature.chat
import com.muyuchat.core.designsystem.LocalMcaDarkTheme
import com.muyuchat.core.designsystem.LocalMcaSoftGlassTheme
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaColorMotion
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaSoftGlassTier
import com.muyuchat.core.designsystem.mcaSoftGlass

import android.content.ClipData
import android.util.Log
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

// P9/S8：从 ChatChromeScreens.kt 尾部等值移出的 markdown 块渲染器簇（解析器见 ChatMarkdownBlockParser.kt）。
// 原样逐字迁移，未做行为改动；跨区入口 @Composable 按协议提升为 internal。
@Composable
// P9/S8: private→internal（跨文件被 ChatChromeScreens 复合区引用的渲染器入口）
// R00: 增加显式 contentIdentity 入口并保留原兼容调用（content + modifier 位置参数不变）。
// 分页页数绑定当前显示 owner：换会话/换消息（identity 变化）即重置为第一页；同 owner 追加文本
// 保留用户已展开的页数。identity 为 null 时沿用旧行为（依赖父级 key 隔离），不退化。
internal fun PagedAssistantRichText(content: String, modifier: Modifier = Modifier, contentIdentity: ChatMessageIdentity? = null) {
    PagedAssistantRichText(
        content = content,
        modifier = modifier,
        contentIdentity = contentIdentity,
        isStreaming = false
    )
}

@Composable
internal fun PagedAssistantRichText(
    content: String,
    modifier: Modifier = Modifier,
    contentIdentity: ChatMessageIdentity? = null,
    isStreaming: Boolean
) {
    var visibleCharacters by rememberSaveable(contentIdentity) {
        mutableStateOf(MESSAGE_RENDER_PAGE_CHARS)
    }
    val visibleContent = remember(content, visibleCharacters) {
        content.safePrefix(visibleCharacters)
    }
    // 分页按钮文案带两个数字：已显示字符数与总字符数。在 composable 顶层取好再传给
    // 按钮内容 lambda，避免在 lambda 里调用 stringResource（会破坏可组合调用的作用域约束）。
    val showMoreLabel = stringResource(
        R.string.chat_markdown_block_renderers_show_more,
        visibleContent.length,
        content.length
    )
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(ChatTextMetrics.listItemGap())) {
        AssistantRichText(
            content = visibleContent,
            fullContent = content,
            contentIdentity = contentIdentity,
            visibleCharacters = visibleCharacters,
            isStreaming = isStreaming
        )
        if (visibleContent.length < content.length) {
            McaButton(style = McaButtonStyle.Text,
                onClick = {
                    visibleCharacters = (visibleCharacters + MESSAGE_RENDER_PAGE_CHARS)
                        .coerceAtMost(content.length)
                }
            ) {
                Text(showMoreLabel)
            }
        }
    }
}

@Composable
private fun AssistantRichText(
    content: String,
    fullContent: String = content,
    contentIdentity: ChatMessageIdentity? = null,
    visibleCharacters: Int = content.length,
    isStreaming: Boolean = false
) {
    val blocks = rememberMarkdownBlocks(
        content = content,
        fullContent = fullContent,
        contentIdentity = contentIdentity,
        visibleCharacters = visibleCharacters,
        isStreaming = isStreaming
    )
    if (blocks == null) {
        // R01: only pages above the synchronous budget wait here. Parsing runs once per pending
        // request on Dispatchers.Default, so this is not a per-token loading flicker; nothing about
        // math, links, tables or body text is dropped while the projection is being produced.
        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
        return
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        blocks.forEachIndexed { index, block ->
            if (index > 0) {
                Spacer(
                    modifier = Modifier.height(
                        ChatTextMetrics.interBlockGap(blocks[index - 1], block)
                    )
                )
            }
            key(index, block.blockKindKey) {
                when (block) {
                    is MarkdownBlock.Code -> CodeBlock(
                        language = block.language,
                        code = block.code,
                        fileName = block.fileName,
                        copyCode = block.copyCode,
                        isStreaming = isStreaming && index == blocks.lastIndex
                    )
                    is MarkdownBlock.Heading -> HeadingBlock(block.text, block.level)
                    is MarkdownBlock.Paragraph -> ParagraphBlock(block.text, isStreaming && index == blocks.lastIndex)
                    is MarkdownBlock.BulletList -> ListBlock(block.items, ordered = false)
                    is MarkdownBlock.NumberedList -> NumberedListBlock(block.items)
                    is MarkdownBlock.Quote -> QuoteBlock(block.text)
                    is MarkdownBlock.Table -> TableBlock(block.rows)
                    MarkdownBlock.Divider -> HorizontalDivider(
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                        modifier = Modifier.padding(vertical = 2.dp)
                    )
                }
            }
        }
    }
}

/**
 * R01: short replies keep the exact synchronous parse that shipped before. Only pages above the
 * scheduling budget go through one bounded background projection owned by [contentIdentity].
 * Active streaming turns incrementally memoize settled top-level blocks so each completed
 * paragraph or code fence is parsed once instead of re-parsed on every incoming token.
 */
@Composable
private fun rememberMarkdownBlocks(
    content: String,
    fullContent: String,
    contentIdentity: ChatMessageIdentity?,
    visibleCharacters: Int,
    isStreaming: Boolean = false
): List<MarkdownBlock>? {
    if (contentIdentity != null) {
        remember(content, fullContent, isStreaming) {
            standaloneChatMarkupBlock(content, fullContent, isStreaming)
        }?.let { return listOf(it) }
    }
    if (isStreaming && content == fullContent) {
        val incrementalCache = remember(contentIdentity) { IncrementalStreamingMarkdownCache() }
        val split = remember(content) { splitStableMarkdownPrefix(content) }
        if (split.second.length <= MARKDOWN_SYNC_PARSE_BUDGET_CHARS) {
            return remember(content, incrementalCache) { incrementalCache.resolve(content, split) }
        }
    }
    if (!markdownProjectionNeedsBackground(content, fullContent)) {
        return remember(content, fullContent) { parseMarkdownBlocks(content, fullContent) }
    }
    val displayed = remember { mutableStateOf<MarkdownProjectionResult?>(null) }
    val controller = remember {
        MarkdownProjectionController(
            parseBlocks = { displayContent, completeContent ->
                withContext(Dispatchers.Default) {
                    // Both the block parse and the complete-copy payload scan of the parser run off
                    // the main thread; the parser itself is unchanged.
                    parseMarkdownBlocks(displayContent, completeContent)
                }
            },
            onCommitted = { result ->
                displayed.value = result
                result.failure?.let { failure ->
                    Log.w(MARKDOWN_PROJECTION_LOG_TAG, "Markdown projection fell back to source: $failure")
                }
            }
        )
    }
    val request = remember(content, fullContent, contentIdentity, visibleCharacters) {
        MarkdownProjectionRequest(
            owner = contentIdentity,
            visibleCharacters = visibleCharacters,
            contentLength = fullContent.length,
            displayContent = content,
            fullContent = fullContent
        )
    }
    LaunchedEffect(controller) { controller.run() }
    LaunchedEffect(controller, request) { controller.submit(request) }
    // While the newest projection is pending, keep the previous blocks only when they are a strict
    // prefix of the new page. A replaced body, a different owner or a page range that is no longer
    // compatible must not show the old result.
    return displayed.value?.takeIf { request.canDisplay(it) }?.blocks
}

private const val MARKDOWN_PROJECTION_LOG_TAG = "McaMarkdownProjection"

@Composable
private fun HeadingBlock(text: String, level: Int) {
    // 顶层标题与前后块的“上疏（14sp）下密（5sp）”间距已由 AssistantRichText 中的
    // ChatTextMetrics.interBlockGap 统一按上下文注入，确保首块标题顶部零冗余留白。
    Text(
        text = inlineMarkdownText(text),
        color = MaterialTheme.colorScheme.onSurface,
        style = ChatTextMetrics.heading(level),
        modifier = Modifier.fillMaxWidth(),
        softWrap = true
    )
}

@Composable
private fun ParagraphBlock(text: String, isStreamingTail: Boolean = false) {
    // 正文颜色：用户在外观页选了自定义颜色时用它，否则跟随主题。见 ChatTextMetrics.bodyColor。
    val baseColor = ChatTextMetrics.bodyColor()
    val inlineText = inlineMarkdownText(text)
    val layout = remember { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
    Text(
        text = inlineText,
        color = baseColor,
        // 正文 15sp/22sp ≈ 1.47×，与富文本路径同一档（ChatTextMetrics.body），
        // 因此生成结束切换渲染器时不会出现字号/行高跳变。数值依据见 ChatTextMetrics 的 KDoc。
        style = ChatTextMetrics.body(),
        modifier = Modifier.fillMaxWidth().streamingTailFade(inlineText.text, isStreamingTail) { layout.value },
        onTextLayout = { layout.value = it },
        softWrap = true
    )
}

@Composable
private fun ListBlock(items: List<String>, ordered: Boolean) {
    val itemGap = ChatTextMetrics.listItemGap()
    val markerGap = ChatTextMetrics.listMarkerGap()
    Column(verticalArrangement = Arrangement.spacedBy(itemGap)) {
        items.forEachIndexed { index, item ->
            key(index) {
                Row(horizontalArrangement = Arrangement.spacedBy(markerGap)) {
                    Text(
                        text = if (ordered) "${index + 1}." else "•",
                        color = MaterialTheme.colorScheme.primary,
                        style = ChatTextMetrics.body(),
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.widthIn(min = if (ordered) 22.dp else 12.dp)
                    )
                    Text(
                        text = inlineMarkdownText(item),
                        color = ChatTextMetrics.bodyColor(),
                        style = ChatTextMetrics.body(),
                        modifier = Modifier.weight(1f),
                        softWrap = true
                    )
                }
            }
        }
    }
}

@Composable
private fun NumberedListBlock(items: List<OrderedMarkdownItem>) {
    val itemGap = ChatTextMetrics.listItemGap()
    val markerGap = ChatTextMetrics.listMarkerGap()
    Column(verticalArrangement = Arrangement.spacedBy(itemGap)) {
        items.forEachIndexed { index, item ->
            key(index, item.number) {
                Row(horizontalArrangement = Arrangement.spacedBy(markerGap)) {
                    Text(
                        text = "${item.number}.",
                        color = MaterialTheme.colorScheme.primary,
                        style = ChatTextMetrics.body(),
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.widthIn(min = 22.dp)
                    )
                    Text(
                        text = inlineMarkdownText(item.text),
                        color = ChatTextMetrics.bodyColor(),
                        style = ChatTextMetrics.body(),
                        modifier = Modifier.weight(1f),
                        softWrap = true
                    )
                }
            }
        }
    }
}

@Composable
private fun QuoteBlock(text: String) {
    Row(
        modifier = Modifier
            .height(IntrinsicSize.Min)
            .padding(vertical = 1.dp),
        horizontalArrangement = Arrangement.spacedBy(ChatTextMetrics.listMarkerGap())
    ) {
        Box(
            modifier = Modifier
                .width(2.5.dp)
                .fillMaxHeight()
                .background(
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.45f),
                    RoundedCornerShape(3.dp)
                )
        )
        Text(
            text = inlineMarkdownText(text),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            // 与正文同字号同行高：层级交给颜色与左侧竖线，而不是引入第三种正文尺寸。
            style = ChatTextMetrics.quote(),
            modifier = Modifier.weight(1f),
            softWrap = true
        )
    }
}


@Composable
private fun CodeBlock(
    language: String?,
    code: String,
    fileName: String? = null,
    copyCode: String = code,
    isStreaming: Boolean = false
) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var copied by remember { mutableStateOf(false) }
    val darkTheme = LocalMcaDarkTheme.current
    val softGlass = LocalMcaSoftGlassTheme.current
    val useLightCodeBlock = !darkTheme && !softGlass
    val codeShape = RoundedCornerShape(12.dp)
    // 复制按钮的两个状态各有一套可见文案与一套无障碍描述；都必须在 composable 顶层取好，
    // 不能在 onClick 的事件 lambda 里、翻页 header 的 ifBlank{} 里或 Icon 参数的分支表达式里
    // 直接调用 stringResource。
    val copyCodeLabel = stringResource(R.string.chat_markdown_block_renderers_copy_code)
    val copiedCodeLabel = stringResource(R.string.chat_markdown_block_renderers_copied_code)
    val copyCodeDescription = stringResource(R.string.chat_markdown_block_renderers_copy_code_description)
    val copiedCodeDescription = stringResource(R.string.chat_markdown_block_renderers_copied_code_description)
    // 既没有 fileName 也没有 language 时 header 只剩这个兜底标签。
    val codeBlockFallbackLabel = stringResource(R.string.chat_markdown_block_renderers_code_block_label_fallback)
    val copyActionTint by animateColorAsState(
        targetValue = when {
            copied && useLightCodeBlock -> Color(0xFF188038)
            copied -> Color(0xFF93C5FD)
            useLightCodeBlock -> Color(0xFF444746)
            else -> Color.White.copy(alpha = 0.78f)
        },
        animationSpec = McaColorMotion.state,
        label = "codeCopyTint"
    )
    // While the active code block is still streaming, skip per-token full-buffer regex syntax
    // highlighting; once the closing fence arrives or generation ends, highlight once cleanly.
    val highlightedCode = remember(code, language, isStreaming, useLightCodeBlock) {
        if (isStreaming) {
            AnnotatedString(code)
        } else {
            buildHighlightedCode(code, language, darkTheme = !useLightCodeBlock)
        }
    }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1400)
            copied = false
        }
    }
    val containerColor = if (useLightCodeBlock) Color(0xFFF6F8FA) else Color(0xFF181F2C)
    val borderColor = when {
        useLightCodeBlock -> Color(0xFFDADCE0)
        softGlass -> Color.White.copy(alpha = 0.16f)
        else -> Color.White.copy(alpha = 0.12f)
    }
    val headerBackgroundColor = if (useLightCodeBlock) Color(0xFFEBEEF2) else Color.White.copy(alpha = 0.055f)
    val headerLabelColor = if (useLightCodeBlock) Color(0xFF5F6368) else Color.White.copy(alpha = 0.74f)
    val dividerColor = if (useLightCodeBlock) Color(0xFFDADCE0).copy(alpha = 0.80f) else Color.White.copy(alpha = 0.08f)
    val baseCodeColor = if (useLightCodeBlock) Color(0xFF1F2328) else Color.White
    Surface(
        color = containerColor,
        shape = codeShape,
        border = BorderStroke(0.5.dp, borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .mcaSoftGlass(codeShape, McaSoftGlassTier.Regular, sampleBackdrop = false)
    ) {
        Column {
            DisableSelection {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(headerBackgroundColor)
                        .padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        listOfNotNull(fileName, language?.ifBlank { null }).joinToString(" · ").ifBlank { codeBlockFallbackLabel },
                        color = headerLabelColor,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    McaButton(style = McaButtonStyle.Text,
                        onClick = {
                            scope.launch {
                                clipboard.setClipEntry(
                                    ClipEntry(ClipData.newPlainText("MCA code", copyCode))
                                )
                                copied = true
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        // R08: the row geometry stays 30dp at the normal font size (min, not fixed), so
                        // 2x font scaling cannot clip the label while the frozen visual height holds.
                        modifier = Modifier.heightIn(min = 30.dp)
                    ) {
                        AnimatedContent(
                            targetState = copied,
                            transitionSpec = {
                                (fadeIn(tween(150)) + scaleIn(initialScale = 0.72f, animationSpec = McaMotion.sizeChange))
                                    .togetherWith(fadeOut(tween(100)) + scaleOut(targetScale = 0.72f))
                            },
                            label = "codeCopyIconSwap"
                        ) { isCopied ->
                            Icon(
                                imageVector = if (isCopied) McaIcons.Check else McaIcons.ContentCopy,
                                contentDescription = if (isCopied) copiedCodeDescription else copyCodeDescription,
                                modifier = Modifier.size(14.dp),
                                tint = copyActionTint
                            )
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            if (copied) copiedCodeLabel else copyCodeLabel,
                            color = copyActionTint,
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
            }
            HorizontalDivider(thickness = 0.5.dp, color = dividerColor)
            Text(
                text = highlightedCode,
                color = baseCodeColor,
                fontFamily = FontFamily.Monospace,
                style = ChatTextMetrics.code(),
                modifier = Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(12.dp)
            )
        }
    }
}

internal const val MIN_TABLE_COLUMN_DP = 92f
internal const val MAX_TABLE_COLUMN_DP = 190f

/**
 * Estimated single-line width of a table cell at the 13sp table style. CJK glyphs take roughly a
 * full em, Latin glyphs about 0.55em. Pure so the alignment contract can be tested without Compose.
 */
internal fun estimatedTableCellWidthDp(text: String): Float {
    var units = 0f
    for (character in text) {
        units += if (character.code > 0x2E80) 1.0f else 0.55f
    }
    return units * 14f + 20f
}

/**
 * One width per column, taken from the widest cell in that column across every row. Rows are
 * allowed to be ragged: a missing cell simply does not contribute to that column's width.
 */
internal fun tableColumnWidthsDp(rows: List<List<String>>): List<Float> {
    val columnCount = rows.maxOfOrNull { it.size } ?: 0
    return (0 until columnCount).map { column ->
        val widest = rows.maxOfOrNull { row ->
            estimatedTableCellWidthDp(row.getOrNull(column).orEmpty())
        } ?: MIN_TABLE_COLUMN_DP
        widest.coerceIn(MIN_TABLE_COLUMN_DP, MAX_TABLE_COLUMN_DP)
    }
}

@Composable
private fun TableBlock(rows: List<List<String>>) {
    if (rows.isEmpty()) return
    val scrollState = rememberScrollState()
    val softGlass = LocalMcaSoftGlassTheme.current
    val tableShape = RoundedCornerShape(12.dp)
    val tableSurfaceColor = if (softGlass) {
        MaterialTheme.colorScheme.surfaceBright
    } else {
        MaterialTheme.colorScheme.surface
    }
    // One width per column, taken from the widest cell in that column across every row, so the
    // grid lines up instead of each row sizing its own cells independently.
    val columnWidths = remember(rows) { tableColumnWidthsDp(rows) }
    // 窄屏（手机 411dp）下三列表格会超出屏宽，末列被裁切且**没有任何滚动提示**，用户会以为
    // 被截断的列名就是完整内容。此处在可继续横滚时给出**功能性**右缘渐隐（不是装饰性渐变）。
    Box(modifier = Modifier.fillMaxWidth()) {
        Surface(
            color = tableSurfaceColor,
            shape = tableShape,
            border = BorderStroke(
                0.75.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (softGlass) 0.36f else 0.68f)
            ),
            modifier = Modifier
                .fillMaxWidth()
                .mcaSoftGlass(tableShape, McaSoftGlassTier.Regular, sampleBackdrop = false)
                .horizontalScroll(scrollState)
        ) {
            Column {
                rows.forEachIndexed { rowIndex, row ->
                    key(rowIndex) {
                        Row(
                            modifier = Modifier
                                .height(IntrinsicSize.Min)
                                .background(
                                    if (rowIndex == 0) {
                                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.74f)
                                    } else {
                                        Color.Transparent
                                    }
                                )
                        ) {
                            row.forEachIndexed { cellIndex, cell ->
                                Text(
                                    text = inlineMarkdownText(cell),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    style = ChatTextMetrics.tableCell(),
                                    fontWeight = if (rowIndex == 0) FontWeight.Bold else FontWeight.Normal,
                                    modifier = Modifier
                                        .width(columnWidths.getOrElse(cellIndex) { MIN_TABLE_COLUMN_DP }.dp)
                                        .padding(
                                            horizontal = ChatTextMetrics.tableCellHorizontalPadding,
                                            vertical = ChatTextMetrics.tableCellVerticalPadding
                                        ),
                                    softWrap = true
                                )
                                if (cellIndex != row.lastIndex) {
                                    Box(
                                        modifier = Modifier
                                            .width(0.5.dp)
                                            .fillMaxHeight()
                                            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.36f))
                                    )
                                }
                            }
                        }
                        if (rowIndex != rows.lastIndex) {
                            HorizontalDivider(
                                thickness = 0.5.dp,
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.52f)
                            )
                        }
                    }
                }
            }
        }
        val canScrollForward = remember(scrollState) {
            derivedStateOf { scrollState.canScrollForward }
        }
        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .width(TABLE_SCROLL_HINT_WIDTH)
                .graphicsLayer { alpha = if (canScrollForward.value) 1f else 0f }
                .drawWithCache {
                    val hintBrush = Brush.horizontalGradient(
                        0f to Color.Transparent,
                        1f to tableSurfaceColor
                    )
                    onDrawBehind {
                        if (canScrollForward.value) {
                            drawRect(brush = hintBrush)
                        }
                    }
                }
        )
    }
}
