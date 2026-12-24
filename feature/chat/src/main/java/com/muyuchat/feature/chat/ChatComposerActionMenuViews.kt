package com.muyuchat.feature.chat

import androidx.compose.material3.contentColorFor
import com.muyuchat.core.designsystem.McaIconPlate
import com.muyuchat.core.designsystem.McaIcons
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import com.muyuchat.core.designsystem.LocalMcaDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import com.muyuchat.feature.chat.ImeAwareAlertDialog as AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import com.muyuchat.feature.chat.R
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.muyuchat.core.designsystem.LocalMcaSoftGlassTheme
import com.muyuchat.core.designsystem.McaMotion
import com.muyuchat.core.designsystem.McaSoftGlassTier
import com.muyuchat.core.designsystem.mcaPressScale
import com.muyuchat.core.designsystem.mcaSoftGlass
import com.muyuchat.core.designsystem.rememberMcaHaptics
import com.muyuchat.core.engine.ChatImageAttachment
import com.muyuchat.core.engine.visionDeduplicationKey
import com.muyuchat.core.engine.ReasoningMode
import kotlinx.coroutines.Dispatchers
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlin.math.roundToInt
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

@Composable
internal fun CompactInputActionMenu(
    menu: ComposerMenuLifecycle,
    onCamera: () -> Unit,
    onPhoto: () -> Unit,
    onFile: () -> Unit,
    onLibrary: () -> Unit,
    onImagePromptMode: () -> Unit,
    /** Agent mode is mutually exclusive with image-prompt and research mode (see [ChatComposerModes]). */
    agentMode: Boolean,
    onToggleAgentMode: () -> Unit,
    showExecutionSurface: Boolean,
    assistantImageToolAvailable: Boolean,
    assistantImageToolUnavailableReason: String,
    assistantImageToolAutoApproval: Boolean,
    assistantImageToolCanChange: Boolean,
    onSetAssistantImageToolAutoApproval: (Boolean) -> Unit,
    imagePromptMode: Boolean,
    onWebSearch: () -> Unit,
    onSelectWebSearchResearchMode: (String) -> Unit,
    onOpenWebSearchSettings: () -> Unit,
    webSearchEnabled: Boolean,
    webSearchConfigured: Boolean,
    webSearchEnabledForTurn: Boolean,
    webSearchTurnModeLabel: String,
    webSearchResearchMode: String,
    webSearchResearchModeLabel: String,
    webSearchResearchOverridden: Boolean,
    webSearchProviderLabel: String,
    /** 稳定信号：「公开 JSON 协议自检源」与否，替代对 provider 显示名的中文子串匹配。 */
    webSearchIsPublicCheckSource: Boolean,
    /** 稳定信号：触发模式，替代对 provider 显示名里「智能 / 始终」的中文子串匹配。 */
    webSearchTriggerMode: ChatWebSearchTriggerMode,
    modifier: Modifier = Modifier
) {
    val darkTheme = LocalMcaDarkTheme.current
    val scrollState = rememberScrollState()
    val haptics = rememberMcaHaptics()
    // `semantics{}` 与 `clickable{}` 的作用域不是 composable，里面调不了 stringResource，
    // 所以这两句必须在函数顶层先解析成普通 String。
    val menuCloseLabel = stringResource(R.string.chat_composer_action_menu_views_menu_close_label)
    val menuCloseAction = stringResource(R.string.chat_composer_action_menu_views_menu_close_action)
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 28.dp)
            .navigationBarsPadding(),
        contentAlignment = Alignment.BottomStart
    ) {
        // R04：the scrim lives from the first closing frame until the layer is really removed, so
        // the visible exit can never pass a tap to the message list. Its existing look (transparent,
        // no added dim) is unchanged; a repeated dismiss is an idempotent no-op.
        if (menu.isComposed) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    // R12 a11y: this scrim IS the dismiss affordance for every user, so it must be
                    // named. As a bare clickable it showed up in the accessibility tree as a
                    // full-screen unlabelled control (caught by scripts/audit-a11y-naming.ps1).
                    .semantics { contentDescription = menuCloseLabel }
                    .clickable(onClickLabel = menuCloseAction) { menu.dismiss() }
            )
        }
        // R05：the cap is the height the host really leaves above the composer (IME, safe area and
        // composer already removed by the host layout), not a fixed 520dp.
        var contentHeightPx by remember { mutableStateOf(0) }
        val contentHeightDp = with(LocalDensity.current) { contentHeightPx.toDp() }
        val hostAvailableHeightDp = if (constraints.hasBoundedHeight) {
            maxHeight.value.roundToInt()
        } else {
            Int.MAX_VALUE
        }
        val heightBudget = composerMenuHeightBudget(
            hostAvailableHeightDp = hostAvailableHeightDp,
            contentHeightDp = if (contentHeightPx == 0) {
                // Before the first measure: keep the scroll container armed instead of assuming the
                // content fits, so a short screen can never clip its last row for one frame.
                Int.MAX_VALUE
            } else {
                contentHeightDp.value.roundToInt()
            }
        )
        // Composed while open *and* while closing: the exit keeps drawing and the rows stay in the
        // tree, they simply refuse business actions from the first closing frame.
        AnimatedVisibility(
            visible = menu.menu.wantsVisible,
            enter = fadeIn(tween(120)) + slideInHorizontally(
                animationSpec = spring(
                    dampingRatio = ChatMotion.SURFACE_DAMPING_RATIO,
                    stiffness = ChatMotion.SURFACE_STIFFNESS,
                    visibilityThreshold = IntOffset.VisibilityThreshold
                ),
                initialOffsetX = { -it / 5 }
            ),
            exit = fadeOut(tween(100)) + slideOutHorizontally(
                animationSpec = tween(100),
                targetOffsetX = { -it / 5 }
            ),
            modifier = Modifier
                .padding(bottom = ComposerMenuMetrics.SHEET_BOTTOM_OFFSET_DP.dp)
                .width(ComposerMenuMetrics.SHEET_WIDTH_DP.dp)
        ) {
            // Content presence is the lifecycle's "on screen" signal; disposal is the end of the
            // exit. Neither depends on an animation callback that the system may collapse (animator
            // scale 0x) or that a newer open may have overtaken.
            DisposableEffect(menu) {
                menu.menu.onContentComposed()
                onDispose { menu.menu.onContentDisposed() }
            }
            val softGlass = LocalMcaSoftGlassTheme.current
            Surface(
                modifier = Modifier
                    .clickable(enabled = false) {}
                    .mcaSoftGlass(RoundedCornerShape(30.dp), McaSoftGlassTier.Elevated),
                color = if (darkTheme || softGlass) MaterialTheme.colorScheme.surface else Color.White,
                shape = RoundedCornerShape(30.dp),
                border = BorderStroke(
                    0.5.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (softGlass) 0.30f else 0.60f)
                ),
                shadowElevation = if (softGlass) 0.dp else 10.dp
            ) {
                Column(
                    modifier = Modifier
                        .then(
                            if (heightBudget.maxHeightDp >= Int.MAX_VALUE) {
                                Modifier
                            } else {
                                Modifier.heightIn(max = heightBudget.maxHeightDp.dp)
                            }
                        )
                        .verticalScroll(scrollState, enabled = heightBudget.scrollable)
                ) {
                    Column(
                        modifier = Modifier
                            .onSizeChanged { contentHeightPx = it.height }
                            .padding(
                                horizontal = ComposerMenuMetrics.SHEET_HORIZONTAL_PADDING_DP.dp,
                                vertical = ComposerMenuMetrics.SHEET_VERTICAL_PADDING_DP.dp
                            ),
                        verticalArrangement = Arrangement.spacedBy(
                            ComposerMenuMetrics.SHEET_ROW_SPACING_DP.dp
                        )
                    ) {
                        CompactInputActionRow(
                            icon = { Icon(McaIcons.Build, contentDescription = null, modifier = Modifier.size(ComposerMenuMetrics.ROW_ICON_GLYPH_DP.dp)) },
                            label = ChatComposerModes.agentMenuLabel(agentMode),
                            subtitle = ChatComposerModes.agentMenuSubtitle(agentMode),
                            actionable = menu.menu.acceptsActions,
                            onClick = {
                                haptics.tick()
                                menu.runMenuAction(onToggleAgentMode)
                            }
                        )
                        if (showExecutionSurface) {
                            LocalChatAgentLiveBridge.current?.let { bridge ->
                                val virtual by bridge.preferVirtualScreen.collectAsState()
                                val destination = !virtual
                                CompactInputActionRow(
                                    icon = {
                                        Icon(McaIcons.Settings, contentDescription = null,
                                            modifier = Modifier.size(ComposerMenuMetrics.ROW_ICON_GLYPH_DP.dp))
                                    },
                                    label = stringResource(
                                        if (destination) R.string.chat_live_to_virtual else R.string.chat_live_to_main
                                    ),
                                    subtitle = stringResource(
                                        if (destination) R.string.chat_live_main else R.string.chat_live_background
                                    ),
                                    actionable = menu.menu.acceptsActions,
                                    onClick = {
                                        menu.runMenuAction {
                                            haptics.tick()
                                            bridge.selectExecutionSurface(destination)
                                        }
                                    }
                                )
                            }
                        }
                        CompactInputActionRow(
                            icon = { Icon(McaIcons.Image, contentDescription = null, modifier = Modifier.size(ComposerMenuMetrics.ROW_ICON_GLYPH_DP.dp)) },
                            label = if (imagePromptMode) {
                                stringResource(R.string.chat_composer_action_menu_views_image_exit_mode)
                            } else {
                                stringResource(R.string.chat_composer_action_menu_views_image_enter_mode)
                            },
                            actionable = menu.menu.acceptsActions,
                            onClick = {
                                haptics.tick()
                                menu.runMenuAction(onImagePromptMode)
                            }
                        )
                        CompactInputActionRow(
                            icon = { Icon(McaIcons.AutoFixHigh, contentDescription = null, modifier = Modifier.size(ComposerMenuMetrics.ROW_ICON_GLYPH_DP.dp)) },
                            label = if (assistantImageToolAutoApproval) {
                                stringResource(R.string.chat_composer_action_menu_views_role_image_auto)
                            } else {
                                stringResource(R.string.chat_composer_action_menu_views_role_image_ask)
                            },
                            subtitle = when {
                                !assistantImageToolAvailable -> assistantImageToolUnavailableReason
                                !assistantImageToolCanChange ->
                                stringResource(R.string.chat_composer_action_menu_views_role_image_need_chat)
                                assistantImageToolAutoApproval ->
                                stringResource(R.string.chat_composer_action_menu_views_role_image_auto_hint)
                                else -> stringResource(R.string.chat_composer_action_menu_views_role_image_ask_hint)
                            },
                            enabled = assistantImageToolAvailable && assistantImageToolCanChange,
                            actionable = menu.menu.acceptsActions,
                            onClick = {
                                haptics.tick()
                                menu.runMenuAction {
                                    onSetAssistantImageToolAutoApproval(
                                        !assistantImageToolAutoApproval
                                    )
                                }
                            }
                        )
                        CompactInputActionRow(
                            icon = { Icon(McaIcons.PhotoCamera, contentDescription = null, modifier = Modifier.size(ComposerMenuMetrics.ROW_ICON_GLYPH_DP.dp)) },
                            label = stringResource(R.string.chat_composer_action_menu_views_attach_camera),
                            actionable = menu.menu.acceptsActions,
                            onClick = {
                                haptics.tick()
                                menu.runMenuAction(onCamera)
                            }
                        )
                        CompactInputActionRow(
                            icon = { Icon(McaIcons.PhotoLibrary, contentDescription = null, modifier = Modifier.size(ComposerMenuMetrics.ROW_ICON_GLYPH_DP.dp)) },
                            label = stringResource(R.string.chat_composer_action_menu_views_attach_photo),
                            actionable = menu.menu.acceptsActions,
                            onClick = {
                                haptics.tick()
                                menu.runMenuAction(onPhoto)
                            }
                        )
                        CompactInputActionRow(
                            icon = { Icon(McaIcons.AttachFile, contentDescription = null, modifier = Modifier.size(ComposerMenuMetrics.ROW_ICON_GLYPH_DP.dp)) },
                            label = stringResource(R.string.chat_composer_action_menu_views_attach_file),
                            actionable = menu.menu.acceptsActions,
                            onClick = {
                                haptics.tick()
                                menu.runMenuAction(onFile)
                            }
                        )
                        CompactInputActionRow(
                            icon = { Icon(McaIcons.Folder, contentDescription = null, modifier = Modifier.size(ComposerMenuMetrics.ROW_ICON_GLYPH_DP.dp)) },
                            label = stringResource(R.string.chat_composer_action_menu_views_attach_from_library),
                            actionable = menu.menu.acceptsActions,
                            onClick = {
                                haptics.tick()
                                menu.runMenuAction(onLibrary)
                            }
                        )
                        CompactInputActionRow(
                            icon = { Icon(McaIcons.Search, contentDescription = null, modifier = Modifier.size(ComposerMenuMetrics.ROW_ICON_GLYPH_DP.dp)) },
                            label = when {
                                !webSearchEnabled -> stringResource(R.string.chat_composer_action_menu_views_search_enable_now)
                                !webSearchConfigured && webSearchIsPublicCheckSource ->
                                stringResource(R.string.chat_composer_action_menu_views_search_self_check)
                                !webSearchConfigured -> stringResource(R.string.chat_composer_action_menu_views_search_direct_read)
                                webSearchTurnModeLabel.isNotBlank() ->
                                stringResource(R.string.chat_composer_action_menu_views_search_named_mode, webSearchTurnModeLabel)
                                webSearchTriggerMode == ChatWebSearchTriggerMode.SMART ->
                                stringResource(R.string.chat_composer_action_menu_views_search_auto)
                                webSearchTriggerMode == ChatWebSearchTriggerMode.ALWAYS ->
                                stringResource(R.string.chat_composer_action_menu_views_search_always)
                                webSearchEnabledForTurn -> stringResource(R.string.chat_composer_action_menu_views_search_turn)
                                else -> stringResource(R.string.chat_composer_action_menu_views_search_manual)
                            },
                            subtitle = when {
                                !webSearchEnabled -> stringResource(R.string.chat_composer_action_menu_views_search_turn_enable)
                                !webSearchConfigured && webSearchIsPublicCheckSource ->
                                stringResource(R.string.chat_composer_action_menu_views_search_direct_read_hint)
                                !webSearchConfigured -> stringResource(R.string.chat_composer_action_menu_views_search_link_hint)
                                else -> webSearchProviderLabel.takeIf { it.isNotBlank() }
                            },
                            actionable = menu.menu.acceptsActions,
                            onClick = {
                                haptics.tick()
                                menu.runMenuAction(onWebSearch)
                            }
                        )
                        CompactInputActionRow(
                            icon = { Icon(McaIcons.Psychology, contentDescription = null, modifier = Modifier.size(ComposerMenuMetrics.ROW_ICON_GLYPH_DP.dp)) },
                            label = stringResource(
                                R.string.chat_composer_action_menu_views_research_mode,
                                webSearchResearchModeLabel.ifBlank {
                                    stringResource(R.string.chat_composer_action_menu_views_research_auto)
                                }
                            ),
                            subtitle = when {
                                !webSearchEnabled -> stringResource(R.string.chat_composer_action_menu_views_research_need_search)
                                webSearchResearchOverridden -> stringResource(R.string.chat_composer_action_menu_views_research_next_turn_only)
                                else -> stringResource(R.string.chat_composer_action_menu_views_research_default)
                            },
                            actionable = menu.menu.acceptsActions,
                            onClick = {
                                haptics.tick()
                                // The submenu is a layer above the sheet, not a new sheet: opening it
                                // keeps the sheet open, while an unavailable search config closes the
                                // family the same way it did before.
                                if (webSearchEnabled) {
                                    menu.toggleResearch()
                                } else {
                                    menu.runMenuAction {
                                        onSelectWebSearchResearchMode(webSearchResearchMode)
                                    }
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactInputActionRow(
    icon: @Composable () -> Unit,
    label: String,
    subtitle: String? = null,
    enabled: Boolean = true,
    actionable: Boolean = true,
    onClick: () -> Unit
) {
    val darkTheme = LocalMcaDarkTheme.current
    val titleColor = if (darkTheme) MaterialTheme.colorScheme.onSurface else Color(0xFF202124)
    // One disabled colour for the whole row: title, subtitle and the leading glyph/plate all drop
    // to the existing 0.58 title alpha instead of the glyph staying at full strength. No new token:
    // the alpha and both base colours already exist in this row.
    val disabledAlpha = 0.58f
    val disabledColor = titleColor.copy(alpha = disabledAlpha)
    val plateColor = (if (darkTheme) MaterialTheme.colorScheme.surfaceVariant else Color(0xFFF1F3F4))
        .copy(alpha = if (enabled) 1f else disabledAlpha)
    // R04：colour state follows the row's own business availability only. The closing phase stops
    // the action (`interactive`) but must not grey the visible exit out: it keeps its last colours.
    val interactive = enabled && actionable
    val largeFont = LocalDensity.current.fontScale >= ComposerMenuMetrics.LARGE_FONT_SCALE
    var pressed by remember { mutableStateOf(false) }
    val rowScale = animateFloatAsState(
        targetValue = if (pressed && interactive) McaMotion.PRESS_SCALE else 1f,
        animationSpec = McaMotion.press,
        label = "compactInputActionRowPress"
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // min height, not a fixed 48dp: at 2.0x font scale a title plus a two-line subtitle
            // must be allowed to grow instead of being clipped/overlapped.
            .heightIn(min = ComposerMenuMetrics.ROW_MIN_HEIGHT_DP.dp)
            .graphicsLayer {
                scaleX = rowScale.value
                scaleY = rowScale.value
            }
            .pointerInput(interactive) {
                if (!interactive) {
                    pressed = false
                    return@pointerInput
                }
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    pressed = true
                    waitForUpOrCancellation()
                    pressed = false
                }
            }
            .clip(CircleShape)
            .clickable(enabled = interactive, onClick = onClick)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        McaIconPlate(
            size = ComposerMenuMetrics.ROW_ICON_PLATE_DP.dp,
            enabled = enabled,
            containerColor = plateColor,
            borderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (enabled) 0.45f else 0.25f),
            animateColors = false,
        ) {
            // Surface previously resolved this role from plateColor; retain that exact tint.
            CompositionLocalProvider(
                LocalContentColor provides if (enabled) contentColorFor(plateColor) else disabledColor
            ) {
                icon()
            }
        }
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
            Text(
                text = label,
                color = if (enabled) titleColor else disabledColor,
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 19.sp),
                fontWeight = FontWeight.Medium,
                // R05：1x keeps the frozen single-line baseline. From 1.5x the state words
                // ("角色生图：本对话自动授权／每次询问", "联网检索：<长源名>") must wrap completely:
                // the row grows inside the scrollable sheet instead of ellipsising.
                maxLines = if (largeFont) Int.MAX_VALUE else 1,
                overflow = TextOverflow.Ellipsis
            )
            subtitle?.takeIf(String::isNotBlank)?.let {
                Text(
                    text = it,
                    color = if (enabled) {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.82f)
                    } else {
                        disabledColor
                    },
                    style = MaterialTheme.typography.labelSmall,
                    // R05：the longest permission/backend explanation must stay fully visible at
                    // 1.5x/2x; the permission words are not moved behind a details entry.
                    maxLines = if (largeFont) Int.MAX_VALUE else 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
