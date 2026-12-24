package com.muyuchat.feature.chat

import com.muyuchat.core.designsystem.McaIcons
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role as SemanticsRole
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.muyuchat.core.engine.GenerationParams
import com.muyuchat.core.engine.ReasoningMode
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.muyuchat.core.designsystem.LocalMcaSoftGlassTheme
import com.muyuchat.core.designsystem.McaIconButton
import com.muyuchat.core.designsystem.McaMotion
import com.muyuchat.core.designsystem.McaSoftGlassTier
import com.muyuchat.core.designsystem.mcaPressScale
import com.muyuchat.core.designsystem.mcaSoftGlass
import com.muyuchat.core.designsystem.McaIconSize

@Composable
internal fun ChatStatusBar(
    state: ChatUiState,
    onOpenHistory: () -> Unit,
    onNewConversation: () -> Unit,
    onLoadModel: (String) -> Unit,
    onModelBackendChange: (String, String) -> Unit,
    generationParams: GenerationParams,
    onGenerationParamsChange: (GenerationParams) -> Unit,
    onOpenModels: () -> Unit,
    onReasoningModeChange: (ReasoningMode) -> Unit,
    onCloudReasoningModeLocked: () -> Unit,
    onOpenAppMenu: () -> Unit
) {
    val softGlass = LocalMcaSoftGlassTheme.current
    val apiActive = state.selectedModelIsCloud || state.apiEnabled || state.restEnabled
    var modelMenuExpanded by rememberSaveable { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    // 头图文案在 composable 顶层取好：contentDescription / onClickLabel 走的是 Modifier 参数和
    // 事件回调路径，不是能随手调用 stringResource 的作用域。
    val openHistoryLabel = stringResource(R.string.chat_status_bar_header_open_history)
    val switchModelLabel = stringResource(R.string.chat_status_bar_header_switch_model)
    val selectModelLabel = stringResource(R.string.chat_status_bar_header_select_model)
    val newChatLabel = stringResource(R.string.chat_status_bar_header_new_chat)
    val openAppMenuLabel = stringResource(R.string.chat_status_bar_header_open_app_menu)
    // Press weight for the model capsule; drawn in graphicsLayer so the 48dp/56dp header geometry,
    // the API pill and the model text metrics are untouched.
    val modelCapsuleInteraction = remember { MutableInteractionSource() }
    val compactForLargeText = LocalDensity.current.fontScale >= 1.5f
    // Large-font accessibility adaptation, not a default-style change: the API state is information
    // and must never be dropped just because the header is tight. Only the pill padding tightens at
    // large font scale; at the default scale these values are exactly the previous 8/4 dp.
    val apiBadgeHorizontalPadding = if (compactForLargeText) 5.dp else 8.dp
    val apiBadgeVerticalPadding = if (compactForLargeText) 2.dp else 4.dp
    val cacheEvidence = cacheEvidenceLabel(state.stats).takeIf { state.hasReadyLocalModelForHeader() }
    val modelSubtitle = state.modelHeaderSubtitle()
    val capsuleBorder = BorderStroke(
        0.75.dp,
        if (softGlass) {
            androidx.compose.ui.graphics.Color.White.copy(alpha = 0.55f)
        } else {
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
        }
    )
    val chevronRotation by animateFloatAsState(
        targetValue = if (modelMenuExpanded) 180f else 0f,
        animationSpec = McaMotion.press,
        label = "modelChevronRotation"
    )
    val topBarSurface = MaterialTheme.colorScheme.surface
    val topBarBackground = remember(softGlass, topBarSurface) {
        androidx.compose.ui.graphics.Brush.verticalGradient(
            colors = if (softGlass) {
                listOf(
                    topBarSurface.copy(alpha = 0.72f),
                    topBarSurface.copy(alpha = 0.24f),
                    androidx.compose.ui.graphics.Color.Transparent
                )
            } else {
                listOf(
                    topBarSurface,
                    topBarSurface.copy(alpha = 0.94f),
                    topBarSurface.copy(alpha = 0.0f)
                )
            }
        )
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(topBarBackground)
            .padding(start = if (compactForLargeText) 12.dp else 18.dp, end = if (compactForLargeText) 12.dp else 18.dp, top = 14.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val menuInteraction = remember { MutableInteractionSource() }
        Surface(
            modifier = Modifier.size(48.dp)
                .mcaPressScale(menuInteraction)
                .mcaSoftGlass(CircleShape, McaSoftGlassTier.Pill, sampleBackdrop = false),
            color = MaterialTheme.colorScheme.surface,
            shape = CircleShape,
            border = capsuleBorder,
            // Calibrated elevation + 0.5dp optical hairline keeps the capsule crisp in both light & dark themes.
            shadowElevation = if (softGlass) 0.dp else 2.dp
        ) {
            McaIconButton(
                contentDescription = openHistoryLabel,
                onClick = onOpenHistory,
                glyphSize = McaIconSize.L,
                onClickLabel = openHistoryLabel,
                // Press scale lives on the outer circular Surface so border + icon compress together.
                pressScaleEnabled = false,
                interactionSource = menuInteraction,
                // Preserve the previous IconButton content colour (the Surface's onSurface),
                // instead of the shared component's lower-emphasis default tint.
                tint = LocalContentColor.current,
            ) {
                Icon(
                    McaIcons.Menu,
                    contentDescription = null,
                    modifier = Modifier.size(McaIconSize.L)
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Box(modifier = Modifier.weight(1f)) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) {
                        // The visible model name/subtitle already name this capsule; an extra
                        // contentDescription duplicated the text and hid the current model.
                        role = SemanticsRole.Button
                    }
                    .clickable(
                        interactionSource = modelCapsuleInteraction,
                        indication = ripple(bounded = true),
                        onClickLabel = switchModelLabel
                    ) {
                        focusManager.clearFocus(force = true)
                        keyboardController?.hide()
                        modelMenuExpanded = true
                    }
                    .mcaPressScale(modelCapsuleInteraction)
                    .mcaSoftGlass(CircleShape, McaSoftGlassTier.Pill, sampleBackdrop = false),
                color = MaterialTheme.colorScheme.surface,
                shape = CircleShape,
                border = capsuleBorder,
                shadowElevation = if (softGlass) 0.dp else 3.dp
            ) {
                Row(
                    modifier = Modifier.padding(start = 10.dp, end = 12.dp, top = 7.dp, bottom = 7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // At 2.0x font scale the model name needs every dp of the capsule; the mark
                    // is decorative, the name is the information.
                    if (!compactForLargeText) {
                        McaLogoMark(size = 24.dp, cornerRadius = 8.dp)
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = displayModelName(state.selectedModelName) ?: selectModelLabel,
                            // Only the large-font layout gets a second line so the name stays
                            // readable instead of clipping; the default layout keeps one line.
                            // One ellipsised line: at 2.0x font scale the narrow capsule turned the name
                            // into a vertical character stack, which reads as broken.
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp, lineHeight = 15.sp),
                            color = MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = modelSubtitle,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, lineHeight = 13.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        cacheEvidence?.let { evidence ->
                            Text(
                                text = evidence,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, lineHeight = 12.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    // The API pill is state, not chrome, so it stays at every font scale. At large
                    // font scale it only tightens its padding; the dropdown chevron below is a
                    // decorative affordance (the whole capsule already exposes "选择模型" as a
                    // button), so it is the only element that yields space there.
                    val apiContainerColor by animateColorAsState(
                        targetValue = if (apiActive) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                        animationSpec = androidx.compose.animation.core.tween(durationMillis = 160),
                        label = "apiBadgeContainerColor"
                    )
                    val apiContentColor by animateColorAsState(
                        targetValue = if (apiActive) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        animationSpec = androidx.compose.animation.core.tween(durationMillis = 160),
                        label = "apiBadgeContentColor"
                    )
                    val apiBorderColor by animateColorAsState(
                        targetValue = if (apiActive) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
                        } else {
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                        },
                        animationSpec = androidx.compose.animation.core.tween(durationMillis = 160),
                        label = "apiBadgeBorderColor"
                    )
                    Surface(
                        color = apiContainerColor,
                        shape = CircleShape,
                        border = BorderStroke(0.5.dp, apiBorderColor)
                    ) {
                        Text(
                            text = "API",
                            modifier = Modifier.padding(
                                horizontal = apiBadgeHorizontalPadding,
                                vertical = apiBadgeVerticalPadding
                            ),
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                            color = apiContentColor,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    if (!compactForLargeText) {
                        Icon(
                            imageVector = McaIcons.KeyboardArrowDown,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .padding(start = 4.dp)
                                .size(15.dp)
                                .graphicsLayer { rotationZ = chevronRotation }
                        )
                    }
                }
            }
            ModelSwitcherDropdown(
                expanded = modelMenuExpanded,
                models = state.localModels,
                selectedModelIsCloud = state.selectedModelIsCloud,
                isGenerating = state.isGenerating,
                reasoningMode = state.reasoningMode,
                onDismiss = { modelMenuExpanded = false },
                onLoadModel = { id ->
                    modelMenuExpanded = false
                    onLoadModel(id)
                },
                onModelBackendChange = onModelBackendChange,
                generationParams = generationParams,
                onGenerationParamsChange = onGenerationParamsChange,
                onReasoningModeChange = onReasoningModeChange,
                onCloudReasoningModeLocked = onCloudReasoningModeLocked,
                onOpenModels = {
                    modelMenuExpanded = false
                    onOpenModels()
                }
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Surface(
            modifier = Modifier.mcaSoftGlass(CircleShape, McaSoftGlassTier.Pill, sampleBackdrop = false),
            color = MaterialTheme.colorScheme.surface,
            shape = CircleShape,
            border = capsuleBorder,
            shadowElevation = if (softGlass) 0.dp else 2.dp
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                McaIconButton(
                    contentDescription = newChatLabel,
                    onClick = onNewConversation,
                    glyphSize = McaIconSize.M,
                    onClickLabel = newChatLabel,
                    // Previous IconButton content colour; keeps the header icons unchanged.
                    tint = LocalContentColor.current,
                ) {
                    Icon(
                        McaIcons.Edit,
                        contentDescription = null,
                        modifier = Modifier.size(McaIconSize.M)
                    )
                }
                Box(
                    modifier = Modifier
                        .width(0.5.dp)
                        .height(16.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.36f))
                )
                McaIconButton(
                    contentDescription = openAppMenuLabel,
                    onClick = onOpenAppMenu,
                    glyphSize = 28.dp,
                    onClickLabel = openAppMenuLabel,
                    delegateRippleToPlate = false,
                ) {
                    McaLogoMark(size = 28.dp, cornerRadius = 10.dp)
                }
            }
        }
    }
}
