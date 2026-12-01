package com.muyuchat.core.designsystem.appearance

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaChip
import com.muyuchat.core.designsystem.McaIconButton
import com.muyuchat.core.designsystem.McaIconSize
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaSlider
import com.muyuchat.core.designsystem.R
import com.muyuchat.core.designsystem.mcaSoftGlassCanvas
import com.muyuchat.core.designsystem.mcaTopScrollEdgeFade
import kotlin.math.roundToInt

/**
 * 聊天背景设置页（A2：从 feature:chat 的 ChatBackgroundScreens.kt 等值搬入共享设计系统）。
 *
 * 页面本体逐字保持原实现：作用范围 chip、状态行、选图/重置、遮罩与模糊滑杆、缩放方式、覆盖提示，
 * 一行都没改，视觉冻结。搬家的只有归属：设置模块（「设置 → 外观」卡片）与 app 层接线都以
 * [McaChatBackgroundSettingsPage] 为唯一实现，feature:chat 只保留画布渲染器。
 *
 * 页面不持有任何持久化：每个回调都由宿主（app 层）提供，页面只表达意图。
 *
 * @param onDismiss 页面返回动作。A2 之后它返回的是「外观」，不再是应用菜单。
 * @param onChooseImage 请求宿主拉起系统选图。
 * @param onChange 某个作用范围的新背景状态；`null` 表示改为继承上一级。
 * @param onReset 把某个作用范围恢复默认/改为继承。
 */
@Composable
public fun McaChatBackgroundSettingsPage(
    modifier: Modifier = Modifier,
    effectiveState: McaChatBackgroundState,
    globalState: McaChatBackgroundState,
    assistantState: McaChatBackgroundState?,
    sessionState: McaChatBackgroundState?,
    hasActiveSession: Boolean,
    importing: Boolean,
    onDismiss: () -> Unit,
    onChooseImage: (McaChatBackgroundScope) -> Unit,
    onChange: (McaChatBackgroundScope, McaChatBackgroundState?) -> Unit,
    onReset: (McaChatBackgroundScope) -> Unit
) {
    var scope by rememberSaveable(hasActiveSession) {
        mutableStateOf(if (hasActiveSession) McaChatBackgroundScope.SESSION else McaChatBackgroundScope.ASSISTANT)
    }
    val explicitState = when (scope) {
        McaChatBackgroundScope.GLOBAL -> globalState
        McaChatBackgroundScope.ASSISTANT -> assistantState
        McaChatBackgroundScope.SESSION -> sessionState
    }
    val inheritedState = when (scope) {
        McaChatBackgroundScope.GLOBAL -> McaChatBackgroundState()
        McaChatBackgroundScope.ASSISTANT -> globalState
        McaChatBackgroundScope.SESSION -> assistantState ?: globalState
    }
    val state = explicitState ?: inheritedState
    val hasOverride = when (scope) {
        McaChatBackgroundScope.GLOBAL -> globalState != McaChatBackgroundState()
        McaChatBackgroundScope.ASSISTANT -> assistantState != null
        McaChatBackgroundScope.SESSION -> sessionState != null
    }
    // i18n: stringResource 只能在 composable 作用域里取。这一页的文字落在 McaChip/McaButton 的
    // label/content lambda、状态 when 分支与滑杆标签里，统一在 composable 顶层解析后引用，
    // 保证每处文案只有一个来源，也避免在 lambda 里重复取资源。
    val backToMenuLabel = stringResource(R.string.chat_background_screens_back_to_app_menu)
    val pageTitleLabel = stringResource(R.string.chat_background_screens_title)
    val scopeSectionLabel = stringResource(R.string.chat_background_screens_scope_section)
    val scopeGlobalLabel = stringResource(R.string.chat_background_screens_scope_global)
    val scopeAssistantLabel = stringResource(R.string.chat_background_screens_scope_assistant)
    val scopeSessionLabel = stringResource(R.string.chat_background_screens_scope_session)
    val statusText = when {
        importing -> stringResource(R.string.chat_background_screens_status_importing)
        state.imageUri.isNullOrBlank() -> stringResource(R.string.chat_background_screens_status_default_theme)
        explicitState == null -> stringResource(R.string.chat_background_screens_status_inherited)
        else -> stringResource(R.string.chat_background_screens_status_custom)
    }
    val chooseImageLabel = stringResource(R.string.chat_background_screens_choose_image)
    // 重置按钮的文字随作用范围变化：全局是恢复默认，其余是改为继承。
    val resetOrInheritLabel = if (scope == McaChatBackgroundScope.GLOBAL) {
        stringResource(R.string.chat_background_screens_reset_default)
    } else {
        stringResource(R.string.chat_background_screens_inherit_instead)
    }
    val scaleSectionLabel = stringResource(R.string.chat_background_screens_scale_section)
    val scaleCropLabel = stringResource(R.string.chat_background_screens_scale_crop)
    val scaleFitLabel = stringResource(R.string.chat_background_screens_scale_fit)
    val scaleCenterLabel = stringResource(R.string.chat_background_screens_scale_center)
    val overriddenNotice = stringResource(R.string.chat_background_screens_overridden_notice)
    val scrollState = rememberScrollState()
    Column(modifier.fillMaxSize().mcaSoftGlassCanvas().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            // Same 48dp target and 24dp glyph as the previous IconButton; only the shared bounded
            // ripple + layer-phase press weight differ. Tint keeps the previous content colour.
            McaIconButton(
                contentDescription = backToMenuLabel,
                onClick = onDismiss,
                glyphSize = McaIconSize.L,
                tint = LocalContentColor.current
            ) {
                Icon(McaIcons.Back, contentDescription = null)
            }
            Text(pageTitleLabel, style = MaterialTheme.typography.titleLarge)
        }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .mcaTopScrollEdgeFade(scrolled = scrollState.value > 0, fadeHeight = 16.dp)
                    .verticalScroll(scrollState)
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(scopeSectionLabel, style = MaterialTheme.typography.labelLarge)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState())
                ) {
                    McaChip(
                        selected = scope == McaChatBackgroundScope.GLOBAL,
                        onClick = { scope = McaChatBackgroundScope.GLOBAL },
                        label = { Text(scopeGlobalLabel) }
                    )
                    McaChip(
                        selected = scope == McaChatBackgroundScope.ASSISTANT,
                        onClick = { scope = McaChatBackgroundScope.ASSISTANT },
                        label = { Text(scopeAssistantLabel) }
                    )
                    McaChip(
                        selected = scope == McaChatBackgroundScope.SESSION,
                        onClick = { scope = McaChatBackgroundScope.SESSION },
                        enabled = hasActiveSession,
                        label = { Text(scopeSessionLabel) }
                    )
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState())
                ) {
                    McaButton(style = McaButtonStyle.Primary,onClick = { onChooseImage(scope) }, enabled = !importing) { Text(chooseImageLabel) }
                    McaButton(style = McaButtonStyle.Text,
                        onClick = { onReset(scope) },
                        enabled = hasOverride && !importing
                    ) { Text(resetOrInheritLabel) }
                }
                Text(
                    stringResource(
                        R.string.chat_background_screens_scrim_label,
                        ((state.scrimAlpha.coerceIn(0f, 1f)) * 100).roundToInt()
                    ),
                    style = MaterialTheme.typography.labelLarge
                )
                McaSlider(
                    value = state.scrimAlpha.coerceIn(0f, 0.9f),
                    onValueChange = { onChange(scope, state.copy(scrimAlpha = it)) },
                    enabled = !importing,
                    valueRange = 0f..0.9f
                )
                Text(
                    stringResource(R.string.chat_background_screens_blur_label, state.blurRadius.roundToInt()),
                    style = MaterialTheme.typography.labelLarge
                )
                McaSlider(
                    value = state.blurRadius.coerceIn(0f, 24f),
                    onValueChange = { onChange(scope, state.copy(blurRadius = it)) },
                    enabled = !importing,
                    valueRange = 0f..24f
                )
                Text(scaleSectionLabel, style = MaterialTheme.typography.labelLarge)
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    McaChip(
                        selected = state.scaleMode == McaChatBackgroundScaleMode.CROP,
                        onClick = { onChange(scope, state.copy(scaleMode = McaChatBackgroundScaleMode.CROP)) },
                        label = { Text(scaleCropLabel) }
                    )
                    McaChip(
                        selected = state.scaleMode == McaChatBackgroundScaleMode.FIT,
                        onClick = { onChange(scope, state.copy(scaleMode = McaChatBackgroundScaleMode.FIT)) },
                        label = { Text(scaleFitLabel) }
                    )
                    McaChip(
                        selected = state.scaleMode == McaChatBackgroundScaleMode.CENTER,
                        onClick = { onChange(scope, state.copy(scaleMode = McaChatBackgroundScaleMode.CENTER)) },
                        label = { Text(scaleCenterLabel) }
                    )
                }
                if (effectiveState.imageUri != state.imageUri) {
                    Text(
                        overriddenNotice,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
    }
}
