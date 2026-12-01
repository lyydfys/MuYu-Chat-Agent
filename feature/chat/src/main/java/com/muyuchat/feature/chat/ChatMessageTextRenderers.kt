package com.muyuchat.feature.chat
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaIcons

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role as SemanticsRole
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.muyuchat.core.designsystem.McaMotion
import com.muyuchat.core.designsystem.rememberMcaHaptics
import com.muyuchat.core.designsystem.McaIconSize

// P9/S9：从 ChatChromeScreens.kt 尾部等值移出的分页纯文本与角色 HTML 块渲染器。
// 原样逐字迁移，未做行为改动；跨区入口 @Composable 按协议提升为 internal。
@Composable
// P9/S9: private→internal（跨文件被 ChatChromeScreens 复合区引用的渲染器入口）
internal fun PagedPlainMessageText(
    content: String,
    color: Color,
    style: TextStyle
) {
    var visibleCharacters by rememberSaveable { mutableStateOf(MESSAGE_RENDER_PAGE_CHARS) }
    val visibleContent = remember(content, visibleCharacters) {
        content.safePrefix(visibleCharacters)
    }
    val displayContent = remember(visibleContent) { wrapForDisplay(visibleContent) }
    // i18n: 计数句子交给资源模板，两个数字按位置参数传入；在 composable 顶层取好，
    // 按钮内容与事件 lambda 里不再现取资源。
    val showMoreLabel = stringResource(
        R.string.chat_message_text_renderers_show_more,
        visibleContent.length,
        content.length
    )
    Column {
        Text(
            text = displayContent,
            color = color,
            style = style,
            softWrap = true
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
// P9/S9: private→internal（跨文件被 ChatChromeScreens 复合区引用的渲染器入口）
internal fun CharacterHtmlBlocksContent(blocks: List<CharacterHtmlBlock>) {
    Column(verticalArrangement = Arrangement.spacedBy(ChatTextMetrics.blockGap())) {
        blocks.forEachIndexed { index, block ->
            when (block) {
                is CharacterHtmlBlock.Text -> {
                    if (block.content.isNotBlank()) {
                        PagedAssistantRichText(block.content)
                    }
                }
                is CharacterHtmlBlock.Details -> CharacterHtmlDetails(
                    block = block,
                    key = index
                )
            }
        }
    }
}

@Composable
private fun CharacterHtmlDetails(
    block: CharacterHtmlBlock.Details,
    key: Int
) {
    var expanded by rememberSaveable(key, block.title) { mutableStateOf(block.initiallyOpen) }
    val colors = MaterialTheme.colorScheme
    val haptics = rememberMcaHaptics()
    // i18n: semantics{} 与 clickable(onClickLabel=) 都不是 composable 作用域，
    // 展开/收起两条分支各占一条独立资源，在这里的 composable 顶层选中后再引用。
    val expandedStateLabel = if (expanded) {
        stringResource(R.string.chat_message_text_renderers_state_expanded)
    } else {
        stringResource(R.string.chat_message_text_renderers_state_collapsed)
    }
    val toggleStatusBarLabel = if (expanded) {
        stringResource(R.string.chat_message_text_renderers_collapse_status_bar)
    } else {
        stringResource(R.string.chat_message_text_renderers_expand_status_bar)
    }
    val arrowRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = McaMotion.press,
        label = "characterHtmlDetailsChevron"
    )
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = colors.surfaceVariant.copy(alpha = 0.28f),
        border = BorderStroke(0.5.dp, colors.outlineVariant.copy(alpha = 0.65f))
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .semantics(mergeDescendants = true) {
                        stateDescription = expandedStateLabel
                    }
                    .clickable(
                        role = SemanticsRole.Button,
                        onClickLabel = toggleStatusBarLabel
                    ) {
                        haptics.tick()
                        expanded = !expanded
                    }
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = block.title,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.onSurfaceVariant,
                    fontWeight = FontWeight.Medium
                )
                Icon(
                    imageVector = McaIcons.KeyboardArrowDown,
                    contentDescription = toggleStatusBarLabel,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier
                        .size(McaIconSize.M)
                        .graphicsLayer { rotationZ = arrowRotation }
                )
            }
            AnimatedVisibility(
                visible = expanded,
                enter = fadeIn(McaMotion.fade(120)) + expandVertically(animationSpec = McaMotion.sizeChangePx),
                exit = fadeOut(McaMotion.fade(90)) + shrinkVertically(animationSpec = McaMotion.sizeChangePx)
            ) {
                Column {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = colors.outlineVariant.copy(alpha = 0.55f)
                    )
                    if (block.content.isNotBlank()) {
                        PagedAssistantRichText(
                            content = block.content,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                        )
                    }
                }
            }
        }
    }
}
