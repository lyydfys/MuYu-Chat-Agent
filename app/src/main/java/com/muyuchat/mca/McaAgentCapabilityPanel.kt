package com.muyuchat.mca

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.LocalMcaSoftGlassTheme
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaIconButton
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaShape
import com.muyuchat.core.designsystem.McaSoftGlassTier
import com.muyuchat.core.designsystem.McaTonal
import com.muyuchat.core.designsystem.mcaSoftGlass

/**
 * 「能力与权限」面板：Agent 在本机能做事的三项前置条件，一块卡片说完。
 *
 * ## 为什么是一块，而不是三张各自为政的小卡
 *
 * 这三项回答的是**同一个问题**："Agent 现在能做到哪一步？" —— 截屏与点击来自无障碍服务，
 * 隐藏屏幕来自截屏授权 + 特权通道。它们之前被拆成两套样式不同的行（一套只有状态，
 * 一套只有按钮），用户读到的是三段互不相干的话。
 *
 * 一块卡片带来三件事：
 * 1. **一个总数**（"2/3 就绪"）让人一眼知道还差什么；
 * 2. **同一套行结构**（图标 + 标题 + 一句状态 + 右侧动作），扫一眼就能对齐比较；
 * 3. **状态用颜色说话**（就绪是主色胶囊，待处理是错误色 + 按钮），不需要读完长句。
 *
 * ## 就绪时为什么显示胶囊而不是禁用按钮
 *
 * 禁用按钮暗示"这里本该能点、只是现在不行"，而事实是**这件事已经完成**。
 * 胶囊是陈述句，按钮是祈使句 —— 状态和动作不该长成同一个样子。
 */
@Composable
internal fun AgentCapabilityPanel(
    rows: List<CapabilityState>,
    modifier: Modifier = Modifier,
    /**
     * 卡片底部的一句说明，用来讲清楚某个能力的**实际边界**。
     *
     * 「已就绪」只说明前置条件齐了，不等于能力无所不能 —— 隐藏屏就是一个例子：
     * 它能抓帧、能注入输入，但 Android 14+ 不允许普通应用把别的应用跑在上面。
     * 不写这一句，用户会以为「已就绪」=「什么都能做」。
     */
    footnote: String? = null,
    expanded: Boolean = true,
    onToggleExpanded: (() -> Unit)? = null
) {
    val softGlass = LocalMcaSoftGlassTheme.current
    // 可选能力不进分母：把「按需」的东西算进就绪数，会让"还差一项"变成永久错觉。
    val requiredRows = rows.filter { !it.optional }
    val readyCount = requiredRows.count { it.ready }
    val missingCount = (requiredRows.size - readyCount).coerceAtLeast(0)
    val toggleLabel = if (expanded) {
        stringResource(R.string.agent_capability_collapse)
    } else {
        stringResource(R.string.agent_capability_expand)
    }
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .mcaSoftGlass(McaShape.Card, McaSoftGlassTier.Regular, sampleBackdrop = false),
        shape = McaShape.Card,
        color = if (softGlass) MaterialTheme.colorScheme.surface else McaTonal.fill(),
        border = androidx.compose.foundation.BorderStroke(
            com.muyuchat.core.designsystem.McaHairline.Width,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (softGlass) 0.34f else 0.6f)
        )
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (onToggleExpanded != null) {
                            Modifier
                                .clickable(onClick = onToggleExpanded)
                                .semantics { contentDescription = toggleLabel }
                        } else {
                            Modifier
                        }
                    ),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.agent_capability_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = if (!expanded) {
                            if (missingCount == 0) {
                                stringResource(R.string.agent_capability_summary_all_ready)
                            } else {
                                stringResource(R.string.agent_capability_summary_missing, missingCount)
                            }
                        } else {
                            stringResource(R.string.agent_capability_hint)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.width(8.dp))
                ReadinessChip(
                    ready = readyCount,
                    total = requiredRows.size
                )
                if (onToggleExpanded != null) {
                    McaIconButton(
                        contentDescription = toggleLabel,
                        onClick = onToggleExpanded,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    ) {
                        Icon(
                            imageVector = if (expanded) McaIcons.ExpandLess else McaIcons.ExpandMore,
                            contentDescription = null
                        )
                    }
                }
            }
            AnimatedVisibility(visible = expanded) {
                Column {
                    Spacer(Modifier.height(10.dp))
                    rows.forEachIndexed { index, row ->
                        if (index > 0) {
                            HorizontalDivider(
                                modifier = Modifier.padding(start = 48.dp),
                                thickness = com.muyuchat.core.designsystem.McaHairline.Width,
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                            )
                        }
                        CapabilityRow(row)
                    }
                    if (footnote != null) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = footnote,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f)
                        )
                    }
                }
            }
        }
    }
}

/** 一行能力的状态与动作。文案由调用方本地化好再传进来，面板本身不认识具体能力。 */
internal data class CapabilityState(
    val icon: ImageVector,
    val title: String,
    val detail: String,
    val ready: Boolean,
    /** 待处理时右侧按钮的文字；`ready` 为真时忽略。 */
    val actionLabel: String,
    val onAction: () -> Unit,
    /**
     * 非必需能力：不影响「N/M 就绪」的总数，未授权时也不算错误。
     *
     * 虚拟屏改由特权通道承载后，截屏授权只剩 `device.screen` 截图在用；
     * 仍按"必需"红字提示，用户会以为缺它就什么都做不了。
     */
    val optional: Boolean = false
)

@Composable
private fun CapabilityRow(state: CapabilityState) {
    val iconTint by animateColorAsState(
        targetValue = if (state.ready) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        label = "capability-icon"
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // 整行可点：手指不该只准落在右侧那个小按钮上。
            .then(
                if (state.ready) Modifier else Modifier.clickable(onClick = state.onAction)
            )
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(McaTonal.accentFill(iconTint)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = state.icon,
                contentDescription = null,
                modifier = Modifier.size(19.dp),
                tint = iconTint
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = state.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (state.optional) {
                    Spacer(Modifier.width(6.dp))
                    OptionalTag()
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(
                text = state.detail,
                style = MaterialTheme.typography.bodySmall,
                color = if (state.ready || state.optional) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.error
                },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(10.dp))
        if (state.ready) {
            ReadyPill(
                text = if (state.optional) {
                    stringResource(R.string.agent_capability_granted)
                } else {
                    stringResource(R.string.agent_capability_ready)
                },
                accent = if (state.optional) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.primary
                }
            )
        } else {
            McaButton(style = McaButtonStyle.Text, onClick = state.onAction) {
                Text(state.actionLabel)
            }
        }
    }
}

@Composable
private fun ReadyPill(text: String, accent: androidx.compose.ui.graphics.Color) {
    Surface(shape = McaShape.Capsule, color = McaTonal.accentFill(accent)) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelSmall,
            color = accent
        )
    }
}

/** 「按需」小标签：告诉读者这一项不进就绪总数。 */
@Composable
private fun OptionalTag() {
    Surface(
        shape = McaShape.Capsule,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
    ) {
        Text(
            text = stringResource(R.string.agent_capability_optional),
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** 右上角的总数胶囊：颜色随"是否全部就绪"变化，是全卡唯一需要一眼看到的信息。 */
@Composable
private fun ReadinessChip(ready: Int, total: Int) {
    val allReady = ready == total
    val accent = if (allReady) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.error
    }
    Surface(shape = McaShape.Capsule, color = McaTonal.accentFill(accent)) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (allReady) {
                Icon(
                    imageVector = McaIcons.CheckCircle,
                    contentDescription = null,
                    modifier = Modifier.size(13.dp),
                    tint = accent
                )
            }
            Text(
                text = stringResource(R.string.agent_capability_count, ready, total),
                style = MaterialTheme.typography.labelSmall,
                color = accent
            )
        }
    }
}
