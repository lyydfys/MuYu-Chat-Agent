package com.muyuchat.feature.chat

import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.muyuchat.core.designsystem.LocalMcaDarkTheme
import com.muyuchat.core.designsystem.LocalMcaSoftGlassTheme
import com.muyuchat.core.designsystem.McaSoftGlassTier
import com.muyuchat.core.designsystem.mcaPressScale
import com.muyuchat.core.designsystem.mcaSoftGlass
import com.muyuchat.core.designsystem.rememberMcaHaptics

/**
 * Gemini 风格「聊天 | 任务」弹簧双态切换胶囊 + 任务态专属「后台虚拟屏 / 当前主屏」微型药丸。
 *
 * 紧贴底部悬浮对话框正上方，零心智负担地区分纯对话与 Agent 执行；
 * 仅在切到「任务」时在右侧平滑滑出执行载体切换药丸，聊天模式下保持绝对干净。
 */
@Composable
internal fun ChatTaskModePillRow(
    agentMode: Boolean,
    onSelectAgentMode: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val haptics = rememberMcaHaptics()
    val darkTheme = LocalMcaDarkTheme.current
    val softGlass = LocalMcaSoftGlassTheme.current
    val liveBridge = LocalChatAgentLiveBridge.current
    val preferVirtualScreen by (liveBridge?.preferVirtualScreen?.collectAsState()
        ?: remember { androidx.compose.runtime.mutableStateOf(true) })

    val pillWidth = 124.dp
    val thumbWidth = 58.dp
    val thumbOffset by animateDpAsState(
        targetValue = if (agentMode) 60.dp else 0.dp,
        animationSpec = spring(
            dampingRatio = 0.72f,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "chatTaskThumbOffset"
    )

    val trackBg = when {
        darkTheme -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.68f)
        softGlass -> Color.White.copy(alpha = 0.62f)
        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.75f)
    }
    val thumbBg = if (darkTheme) {
        MaterialTheme.colorScheme.surface
    } else {
        Color.White
    }
    val chatTextColor by animateColorAsState(
        targetValue = if (!agentMode) {
            MaterialTheme.colorScheme.onSurface
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        label = "chatTabColor"
    )
    val taskTextColor by animateColorAsState(
        targetValue = if (agentMode) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        label = "taskTabColor"
    )

    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            modifier = Modifier
                .width(pillWidth)
                .height(34.dp)
                .mcaSoftGlass(CircleShape, McaSoftGlassTier.Pill, sampleBackdrop = false),
            shape = CircleShape,
            color = trackBg,
            border = BorderStroke(
                width = 0.75.dp,
                color = if (darkTheme) {
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                } else {
                    Color.White.copy(alpha = 0.9f)
                }
            ),
            shadowElevation = if (softGlass) 0.dp else 2.dp
        ) {
            Box(modifier = Modifier.padding(3.dp)) {
                Surface(
                    modifier = Modifier
                        .offset(x = thumbOffset)
                        .width(thumbWidth)
                        .fillMaxHeight(),
                    shape = CircleShape,
                    color = thumbBg,
                    shadowElevation = 2.dp
                ) {}

                Row(modifier = Modifier.fillMaxWidth().fillMaxHeight()) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(CircleShape)
                            .semantics {
                                selected = !agentMode
                                role = Role.Tab
                            }
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) {
                                if (agentMode) {
                                    haptics.tick()
                                    onSelectAgentMode(false)
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = stringResource(R.string.chat_live_chat),
                            style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.5.sp),
                            fontWeight = if (!agentMode) FontWeight.SemiBold else FontWeight.Medium,
                            color = chatTextColor
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(CircleShape)
                            .semantics {
                                selected = agentMode
                                role = Role.Tab
                            }
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) {
                                if (!agentMode) {
                                    haptics.tick()
                                    onSelectAgentMode(true)
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = stringResource(R.string.chat_live_task),
                            style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.5.sp),
                            fontWeight = if (agentMode) FontWeight.SemiBold else FontWeight.Medium,
                            color = taskTextColor
                        )
                    }
                }
            }
        }

        // 仅任务态平滑滑出「后台虚拟屏 / 当前主屏」切换药丸
        AnimatedVisibility(
            visible = agentMode && liveBridge != null,
            enter = fadeIn() + expandHorizontally(expandFrom = Alignment.Start),
            exit = fadeOut() + shrinkHorizontally(shrinkTowards = Alignment.Start)
        ) {
            val chipInteraction = remember { MutableInteractionSource() }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    modifier = Modifier
                        .height(32.dp)
                        .mcaPressScale(chipInteraction)
                        .clip(CircleShape)
                        .semantics { role = Role.Button }
                        .clickable(interactionSource = chipInteraction, indication = null) {
                            haptics.tick()
                            liveBridge?.selectExecutionSurface(virtual = !preferVirtualScreen)
                        },
                    shape = CircleShape,
                    color = if (darkTheme) {
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.78f)
                    } else {
                        Color.White.copy(alpha = 0.84f)
                    },
                    border = BorderStroke(
                        0.75.dp,
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
                    ),
                    shadowElevation = if (softGlass) 0.dp else 1.dp
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(
                                    if (preferVirtualScreen) Color(0xFF10B981) else Color(0xFF0EA5E9)
                                )
                        )
                        Text(
                            text = if (preferVirtualScreen) stringResource(R.string.chat_live_background) else stringResource(R.string.chat_live_main),
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
    }
}

/**
 * Stable identifiers for starter task templates shown above the composer in task mode (S08).
 * Display copy is resolved separately from localized resources.
 */
internal enum class AgentTaskTemplateId {
    PARCELS,
    BATTERY,
    FILES
}

/** Suggested execution surface attached to a task template; never grants additional authority. */
internal enum class AgentTaskSuggestedSurface {
    VIRTUAL_SCREEN,
    CURRENT_SCREEN,
    WORKSPACE
}

/** Metadata specification for one composer task starter template. */
internal data class AgentTaskTemplateSpec(
    val id: AgentTaskTemplateId,
    val promptRes: Int,
    val tagRes: Int,
    val suggestedSurface: AgentTaskSuggestedSurface,
    val readOnly: Boolean,
    val requiresFastGuiCheck: Boolean,
    val requiresAuthorizedWorkspace: Boolean
)

/** A template paired with its localized prompt and tag text for matching and rendering. */
internal data class ResolvedAgentTaskTemplate(
    val spec: AgentTaskTemplateSpec,
    val prompt: String,
    val tag: String
)

/**
 * Returns the starter task templates in display order.
 * The battery template only advertises Fast GUI when [fastGuiEnabled] is actually true.
 */
internal fun agentTaskTemplates(fastGuiEnabled: Boolean = false): List<AgentTaskTemplateSpec> = listOf(
    AgentTaskTemplateSpec(
        id = AgentTaskTemplateId.PARCELS,
        promptRes = R.string.chat_live_parcels,
        tagRes = R.string.chat_live_virtual,
        suggestedSurface = AgentTaskSuggestedSurface.VIRTUAL_SCREEN,
        readOnly = true,
        requiresFastGuiCheck = false,
        requiresAuthorizedWorkspace = false
    ),
    AgentTaskTemplateSpec(
        id = AgentTaskTemplateId.BATTERY,
        promptRes = R.string.chat_live_power,
        tagRes = if (fastGuiEnabled) R.string.chat_live_fast else R.string.chat_live_power_tag,
        suggestedSurface = AgentTaskSuggestedSurface.CURRENT_SCREEN,
        readOnly = true,
        requiresFastGuiCheck = true,
        requiresAuthorizedWorkspace = false
    ),
    AgentTaskTemplateSpec(
        id = AgentTaskTemplateId.FILES,
        promptRes = R.string.chat_live_files,
        tagRes = R.string.chat_live_summary,
        suggestedSurface = AgentTaskSuggestedSurface.WORKSPACE,
        readOnly = true,
        requiresFastGuiCheck = false,
        requiresAuthorizedWorkspace = true
    )
)

/**
 * Re-evaluates whether [currentText] still corresponds to one of [templates].
 * Any edit away from the template text returns null so stale template metadata never sticks.
 */
internal fun matchTemplateId(
    currentText: String,
    templates: List<ResolvedAgentTaskTemplate>
): AgentTaskTemplateId? {
    val normalized = currentText.trim()
    if (normalized.isEmpty()) return null
    return templates.firstOrNull { it.prompt.trim() == normalized }?.spec?.id
}

/**
 * 任务态快捷场景芯片条：当切到「任务」且输入框为空时展示在双态胶囊上方，解决冷启动。
 * Clicking a chip only fills the composer draft and never auto-executes.
 */
@Composable
internal fun AgentTaskQuickChipsRow(
    onPickPrompt: (String) -> Unit,
    modifier: Modifier = Modifier,
    fastGuiEnabled: Boolean = false,
    selectedTemplateId: AgentTaskTemplateId? = null,
    onPickTemplate: ((AgentTaskTemplateSpec, String) -> Unit)? = null
) {
    val haptics = rememberMcaHaptics()
    val darkTheme = LocalMcaDarkTheme.current
    val resolved = agentTaskTemplates(fastGuiEnabled = fastGuiEnabled).map { spec ->
        ResolvedAgentTaskTemplate(
            spec = spec,
            prompt = stringResource(spec.promptRes),
            tag = stringResource(spec.tagRes)
        )
    }
    LazyRow(
        modifier = modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(resolved, key = { it.spec.id }) { template ->
            val isSelected = selectedTemplateId == template.spec.id
            val interaction = remember { MutableInteractionSource() }
            Surface(
                modifier = Modifier
                    .mcaPressScale(interaction)
                    .clip(RoundedCornerShape(16.dp))
                    .semantics {
                        role = Role.Button
                        selected = isSelected
                    }
                    .clickable(interactionSource = interaction, indication = null) {
                        haptics.tick()
                        onPickPrompt(template.prompt)
                        onPickTemplate?.invoke(template.spec, template.prompt)
                    },
                shape = RoundedCornerShape(16.dp),
                color = when {
                    isSelected -> MaterialTheme.colorScheme.primary.copy(alpha = if (darkTheme) 0.20f else 0.12f)
                    darkTheme -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f)
                    else -> Color.White.copy(alpha = 0.82f)
                },
                border = BorderStroke(
                    if (isSelected) 1.dp else 0.6.dp,
                    if (isSelected) {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
                    } else {
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                    }
                )
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = template.tag,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = template.prompt,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}
