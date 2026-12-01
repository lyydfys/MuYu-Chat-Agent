package com.muyuchat.feature.chat

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaIconSize
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaMotion
import com.muyuchat.core.designsystem.McaShape

/**
 * 安全富文本块的 Compose 渲染。
 *
 * 只消费 [RichBlockSanitizer] 产出的纯数据模型：没有 WebView、没有 HTML 解析、没有脚本、没有
 * 样式/链接。排版沿用聊天页现有体系（surface 卡 + hairline 边 + bodyMedium/bodySmall），
 * 未知标签以可展开的小字块保留原文，绝不静默丢内容。
 *
 * UI copy lives in `res/values/strings_chat_rich_block_view.xml` (English mirror under `values-en/`);
 * both files must stay one-to-one. Block titles, keys, cells and raw text stay as data.
 */
@Composable
internal fun RichBlockView(
    blocks: List<RichBlock>,
    truncated: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val truncatedLabel = stringResource(R.string.rich_block_view_truncated)
    Column(
        modifier = modifier.fillMaxWidth().testTag("rich.blocks"),
        verticalArrangement = Arrangement.spacedBy(ChatTextMetrics.blockGap()),
    ) {
        blocks.forEachIndexed { index, block ->
            when (block) {
                is RichBlock.Section -> RichSection(block = block, key = index)
                is RichBlock.Text -> Text(
                    text = block.text,
                    // 与 Markdown 路径（ChatTextMetrics.body）同一档 15sp/22sp。
                    // 这里的裸 bodyMedium 曾经是"生成完毕整体变紧凑"的根因：McaTheme 没有自建
                    // Typography，裸用的 bodyMedium 拿到 Material3 默认 14sp/20sp，比生成中
                    // 的 Markdown 正文小一档、紧一档，切换渲染器时整段文字会跳一下。
                    style = ChatTextMetrics.body(),
                    // 与 Markdown 路径同一口径：自定义正文颜色在这里同样生效。
                    color = ChatTextMetrics.bodyColor(),
                    modifier = Modifier.testTag("rich.text"),
                )

                is RichBlock.KeyValue -> RichKeyValueRow(block)
                is RichBlock.Table -> RichTable(block)
                is RichBlock.Unknown -> RichUnknownBlock(block)
            }
        }
        if (truncated) {
            Text(
                truncatedLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.testTag("rich.truncated"),
            )
        }
    }
}

@Composable
private fun RichSection(block: RichBlock.Section, key: Int) {
    var expanded by rememberSaveable("rich.section.$key.${block.title}") {
        mutableStateOf(block.initiallyExpanded)
    }
    // Read in the composable scope: the accessibility label feeds a Modifier.clickable argument,
    // and the section title is data, so it goes through a positional placeholder.
    val sectionToggleLabel = stringResource(
        if (expanded) {
            R.string.rich_block_view_collapse_section
        } else {
            R.string.rich_block_view_expand_section
        },
        block.title,
    )
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = McaShape.CardAction,
        border = BorderStroke(McaHairline.Width, McaHairline.default()),
        modifier = Modifier.fillMaxWidth().testTag("rich.section"),
    ) {
        Column(
            Modifier
                .animateContentSize(McaMotion.sizeChangePx)
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        role = Role.Button,
                        onClickLabel = sectionToggleLabel,
                        onClick = { expanded = !expanded },
                    )
                    .semantics {
                        contentDescription = block.title
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    block.title,
                    style = ChatTextMetrics.sectionTitle(),
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    if (expanded) McaIcons.ExpandLess else McaIcons.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(McaIconSize.S),
                )
            }
            if (expanded && block.body.isNotEmpty()) {
                Spacer(Modifier.height(ChatTextMetrics.listItemGap()))
                RichBlockView(block.body)
            }
        }
    }
}

@Composable
private fun RichKeyValueRow(block: RichBlock.KeyValue) {
    Row(
        modifier = Modifier.fillMaxWidth().testTag("rich.key_value"),
        horizontalArrangement = Arrangement.spacedBy(ChatTextMetrics.listMarkerGap()),
    ) {
        Text(
            block.key,
            style = ChatTextMetrics.sectionTitle(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.widthIn(min = 64.dp, max = 128.dp),
        )
        Text(
            block.value,
            // 与正文同一档：键值对的右列仍然是回答正文，不能比 Markdown 正文字小。
            style = ChatTextMetrics.body(),
            color = ChatTextMetrics.bodyColor(),
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun RichTable(block: RichBlock.Table) {
    val markerGap = ChatTextMetrics.listMarkerGap()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .testTag("rich.table"),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        block.rows.forEachIndexed { index, row ->
            if (index == 1) {
                HorizontalDivider(
                    thickness = McaHairline.Width,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = ChatTextMetrics.tableCellVerticalPadding),
                horizontalArrangement = Arrangement.spacedBy(markerGap),
                verticalAlignment = Alignment.Top,
            ) {
                row.forEach { cell ->
                    Text(
                        cell,
                        // 表格单元格与 Markdown 表格同一档 13sp/19sp；修复前表头 labelMedium
                        // 12/16、正文 bodySmall 12/16，整个表格比正文小两档。
                        style = ChatTextMetrics.tableCell(),
                        fontWeight = if (index == 0) FontWeight.Bold else null,
                        color = if (index == 0) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        modifier = Modifier.widthIn(min = 72.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun RichUnknownBlock(block: RichBlock.Unknown) {
    if (block.tagName == "hr") {
        HorizontalDivider(
            thickness = McaHairline.Width,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
        )
        return
    }
    var expanded by rememberSaveable("rich.unknown.${block.tagName}") { mutableStateOf(false) }
    // Read in the composable scope: both the click label and the title line are consumed outside a
    // composable slot (Modifier.clickable argument, an `ifBlank` lambda), so they are resolved here.
    val rawToggleLabel = stringResource(
        if (expanded) {
            R.string.rich_block_view_collapse_raw
        } else {
            R.string.rich_block_view_expand_raw
        }
    )
    val unknownBlockTitle = stringResource(R.string.rich_block_view_unknown_block, block.tagName)
    val emptyRawLabel = stringResource(R.string.rich_block_view_empty_placeholder)
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth().testTag("rich.unknown"),
    ) {
        Column(
            Modifier
                .animateContentSize(McaMotion.sizeChangePx)
                .padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        role = Role.Button,
                        onClickLabel = rawToggleLabel,
                        onClick = { expanded = !expanded },
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    unknownBlockTitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    if (expanded) McaIcons.ExpandLess else McaIcons.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(McaIconSize.Xs),
                )
            }
            if (expanded) {
                Spacer(Modifier.height(4.dp))
                Text(
                    block.rawText.ifBlank { emptyRawLabel },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
