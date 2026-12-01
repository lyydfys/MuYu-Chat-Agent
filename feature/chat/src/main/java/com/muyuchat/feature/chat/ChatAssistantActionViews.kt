package com.muyuchat.feature.chat

import com.muyuchat.core.designsystem.McaIcons
import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import com.muyuchat.core.designsystem.McaIconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaIconPlate
import com.muyuchat.core.designsystem.McaPlateSize
import com.muyuchat.core.engine.ChatGeneratedImageRequest
import com.muyuchat.core.engine.ChatGeneratedImageOrigin
import com.muyuchat.core.engine.ChatImageToolContinuationStatus
import com.muyuchat.core.engine.ChatSourceReference
import com.muyuchat.core.engine.ChatWebSearchTrace
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.graphics.graphicsLayer
import com.muyuchat.core.designsystem.McaMotion
import com.muyuchat.core.designsystem.rememberMcaHaptics
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.muyuchat.core.designsystem.McaIconSize

@Composable
// P9/S17: private→internal（跨区入口：迁移的消息气泡复合区引用）
internal fun AssistantActionRow(
    readOnly: Boolean,
    canRegenerate: Boolean,
    onRegenerate: () -> Unit,
    /** Continue the partial answer in place; false while generating or when the turn is empty. */
    canContinue: Boolean = false,
    onContinue: () -> Unit = {},
    onDeleteLastTurn: () -> Unit,
    onQuote: () -> Unit,
    onCopy: () -> Unit,
    copied: Boolean = false,
    pinned: Boolean,
    canTogglePinned: Boolean,
    onTogglePinned: () -> Unit,
    /**
     * 朗读能力端口。**null 表示宿主没有提供朗读能力，菜单里就不出现这一项** ——
     * 显示一个点了没反应的按钮比不显示更糟。
     *
     * 非 null 时这一项是**可切换**的：`readAloud.speaking.value` 为 true 显示「停止朗读」并调
     * [ChatSpeech.stop]，否则显示「朗读回答」并调 `speak([readAloudText])`。状态由宿主注入的
     * 朗读实现唯一维护，菜单不另记一份。
     *
     * 由 `LocalChatSpeech` 在气泡层解析后传进来，避免为同一个回调穿透五层参数。
     */
    readAloud: ChatSpeech? = null,
    /** 要朗读的正文。与 [readAloud] 一起由气泡层传入，组件不再回头去猜消息内容。 */
    readAloudText: String = ""
) {
    val tint = MaterialTheme.colorScheme.onSurfaceVariant
    // i18n：本行动作的无障碍名与菜单文案统一从
    // values/strings_chat_chat_assistant_action_views.xml 取（英文集在 values-en/ 同名文件）。
    // 各标签在这个 composable 顶层取一次，再被按钮的 contentDescription 与菜单行共用：复制按钮
    // 与菜单里的「复制回答」因此永远来自同一条资源，同一动作不会出现两种措辞。
    val regenerateLabel = stringResource(R.string.chat_assistant_action_views_regenerate)
    val continueAnswerLabel = stringResource(R.string.chat_assistant_action_views_continue_answer)
    val copiedLabel = stringResource(R.string.chat_assistant_action_views_copied)
    val copyAnswerLabel = stringResource(R.string.chat_assistant_action_views_copy_answer)
    val moreActionsLabel = stringResource(R.string.chat_assistant_action_views_more_actions)
    val pinContextLabel = stringResource(R.string.chat_assistant_action_views_pin_context)
    val unpinContextLabel = stringResource(R.string.chat_assistant_action_views_unpin_context)
    val quoteReplyLabel = stringResource(R.string.chat_assistant_action_views_quote_reply)
    val deleteLastTurnLabel = stringResource(R.string.chat_assistant_action_views_delete_last_turn)
    val haptics = rememberMcaHaptics()
    var menuOpen by remember { mutableStateOf(false) }
    val regenerateInteraction = remember { MutableInteractionSource() }
    val copyInteraction = remember { MutableInteractionSource() }
    val moreInteraction = remember { MutableInteractionSource() }
    val moreIconRotation by animateFloatAsState(
        targetValue = if (menuOpen) 90f else 0f,
        animationSpec = McaMotion.sizeChange,
        label = "assistantMoreIconRotation"
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (!readOnly) {
            McaIconButton(
                contentDescription = regenerateLabel,
                onClick = {
                    haptics.tick()
                    onRegenerate()
                },
                enabled = canRegenerate,
                interactionSource = regenerateInteraction,
                glyphSize = McaPlateSize.Medium,
                // R08/a11y: the name lives on the clickable button, never only on the vector.
                // When an open composer menu clips this row, uiautomator keeps the partially
                // visible clickable but prunes its label child, which used to surface as an
                // unnamed sliver in the naming audit. A button-owned name survives that state.
                hapticsEnabled = false,
            ) {
                McaIconPlate(
                    size = 32.dp,
                    enabled = canRegenerate,
                    animateColors = false,
                ) {
                    Icon(
                        McaIcons.Replay,
                        contentDescription = null,
                        modifier = Modifier.size(McaIconSize.S),
                        tint = tint.copy(alpha = if (canRegenerate) 0.85f else 0.32f)
                    )
                }
            }
        }
        val accent = mcaChatAccent()
        McaIconButton(
            contentDescription = if (copied) copiedLabel else copyAnswerLabel,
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
                        (fadeIn(McaMotion.fade(120)) + scaleIn(
                            initialScale = 0.72f,
                            animationSpec = McaMotion.press
                        )) togetherWith (fadeOut(McaMotion.fade(90)) + scaleOut(
                            targetScale = 0.72f,
                            animationSpec = McaMotion.fade(90)
                        ))
                    },
                    label = "assistantCopyGlyph"
                ) { isCopied ->
                    Icon(
                        imageVector = if (isCopied) McaIcons.Check else McaIcons.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(McaIconSize.Optical.Inline),
                        tint = if (isCopied) accent else tint.copy(alpha = 0.85f)
                    )
                }
            }
        }
        if (!readOnly) Box {
            McaIconButton(
                contentDescription = moreActionsLabel,
                onClick = {
                    haptics.tick()
                    menuOpen = true
                },
                interactionSource = moreInteraction,
                glyphSize = McaPlateSize.Medium,
                hapticsEnabled = false,
            ) {
                McaIconPlate(
                    size = 32.dp,
                    selected = menuOpen,
                    accent = accent,
                ) {
                    Icon(
                        McaIcons.MoreVert,
                        contentDescription = null,
                        modifier = Modifier
                            .size(McaIconSize.S)
                            .graphicsLayer { rotationZ = moreIconRotation },
                        tint = if (menuOpen) accent else tint.copy(alpha = 0.85f)
                    )
                }
            }
            DropdownMenu(
                expanded = menuOpen,
                onDismissRequest = { menuOpen = false },
                containerColor = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(
                    0.5.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)
                )
            ) {
                DropdownMenuItem(
                    text = { Text(copyAnswerLabel) },
                    leadingIcon = { Icon(McaIcons.ContentCopy, contentDescription = null, modifier = Modifier.size(McaIconSize.M)) },
                    onClick = {
                        menuOpen = false
                        onCopy()
                    }
                )
                if (readAloud != null) {
                    // 只在宿主提供了朗读能力时出现；朗读中同一项切换成「停止朗读」。
                    ReadAloudMenuItem(
                        speech = readAloud,
                        text = readAloudText,
                        onDismiss = { menuOpen = false }
                    )
                }
                DropdownMenuItem(
                    text = { Text(if (pinned) unpinContextLabel else pinContextLabel) },
                    leadingIcon = {
                        Icon(
                            if (pinned) McaIcons.PushPin else McaIcons.PinUnselected,
                            contentDescription = null,
                            modifier = Modifier.size(McaIconSize.M)
                        )
                    },
                    enabled = canTogglePinned,
                    onClick = {
                        menuOpen = false
                        onTogglePinned()
                    }
                )
                DropdownMenuItem(
                    text = { Text(regenerateLabel) },
                    leadingIcon = { Icon(McaIcons.Replay, contentDescription = null, modifier = Modifier.size(McaIconSize.M)) },
                    enabled = canRegenerate,
                    onClick = {
                        menuOpen = false
                        onRegenerate()
                    }
                )
                DropdownMenuItem(
                    text = { Text(continueAnswerLabel) },
                    leadingIcon = { Icon(McaIcons.PlayArrow, contentDescription = null, modifier = Modifier.size(McaIconSize.M)) },
                    enabled = canContinue,
                    onClick = {
                        menuOpen = false
                        onContinue()
                    }
                )
                DropdownMenuItem(
                    text = { Text(quoteReplyLabel) },
                    leadingIcon = { Icon(McaIcons.ChatBubbleOutline, contentDescription = null, modifier = Modifier.size(McaIconSize.M)) },
                    onClick = {
                        menuOpen = false
                        onQuote()
                    }
                )
                DropdownMenuItem(
                    text = { Text(deleteLastTurnLabel, color = MaterialTheme.colorScheme.error) },
                    leadingIcon = {
                        Icon(
                            McaIcons.Delete,
                            contentDescription = null,
                            modifier = Modifier.size(McaIconSize.M),
                            tint = MaterialTheme.colorScheme.error
                        )
                    },
                    onClick = {
                        menuOpen = false
                        onDeleteLastTurn()
                    }
                )
            }
        }
    }
}

/**
 * 溢出菜单里的「朗读回答 / 停止朗读」条目。
 *
 * ## 为什么单独抽出来
 *
 * 这一项的行为随状态切换，而不是固定动作：`speaking == true` 时它会变成「停止朗读」，
 * 点击必须走 [ChatSpeech.stop]（云端合成/播放、Kokoro、系统 TTS 三级都在那一刻被停掉）。
 * 抽成单独 composable 后，单测可以直接渲染这一行、用假 [ChatSpeech] 钉住
 * 「文案随状态切换」与「点击分别调 stop / speak」，不必打开整个 DropdownMenu/popup。
 *
 * ## 无障碍
 *
 * 菜单行的 `contentDescription` 与可见文案同源：读屏用户听到的也是「停止朗读」，
 * 不会出现“看到停止、听到朗读”的分裂。
 */
@Composable
internal fun ReadAloudMenuItem(
    speech: ChatSpeech,
    text: String,
    onDismiss: () -> Unit
) {
    // 读取可观察状态：朗读自然播完后宿主把它置回 false，这一行自动变回「朗读回答」。
    val speaking = speech.speaking.value
    val label = stringResource(
        if (speaking) {
            R.string.chat_assistant_action_views_stop_read_aloud
        } else {
            R.string.chat_assistant_action_views_read_aloud
        }
    )
    DropdownMenuItem(
        text = { Text(label) },
        // 文案与无障碍名一起切换；`Text` 本身也会被读，但这里给出与可见文案逐字一致的名称。
        modifier = Modifier.semantics { contentDescription = label },
        leadingIcon = {
            Icon(
                if (speaking) McaIcons.Stop else McaIcons.VolumeUp,
                contentDescription = null,
                modifier = Modifier.size(McaIconSize.M)
            )
        },
        onClick = {
            onDismiss()
            if (speaking) speech.stop() else speech.speak(text)
        }
    )
}
