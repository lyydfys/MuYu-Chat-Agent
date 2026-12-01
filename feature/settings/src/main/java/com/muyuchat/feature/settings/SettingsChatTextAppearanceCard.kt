package com.muyuchat.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaSwitch
import com.muyuchat.core.designsystem.LocalMcaChatReading
import com.muyuchat.core.designsystem.LocalMcaChatReadingControl
import com.muyuchat.core.designsystem.LocalMcaSpeechEngineAvailable
import com.muyuchat.core.designsystem.speechEngineUnavailableVisible
import com.muyuchat.core.designsystem.McaChatReading
import com.muyuchat.core.designsystem.appearance.LocalMcaChatTextAppearance
import com.muyuchat.core.designsystem.appearance.LocalMcaChatTextAppearanceControl
import com.muyuchat.core.designsystem.appearance.McaChatTextAppearance
import kotlin.math.roundToInt

/**
 * 外观页的「聊天正文字号 / 正文颜色」卡片。
 *
 * ## 为什么读 CompositionLocal 而不是新增参数
 *
 * 这个面板在设计上刻意无状态（见 `SettingsAppearancePanel` 的 KDoc），但"字号"与"颜色"是**全局
 * 偏好**，不是某个页面持有的状态。把值和写端口做成默认参数意味着要从 `:app` 一路透传到这个
 * 卡片，而中间每一层都只是搬运。项目里已经用同一套做法处理 `LocalChatSpeech`（朗读），
 * 这里沿用：宿主在根部提供一次，卡片自己取。
 *
 * ## 没有接线就不渲染
 *
 * `LocalMcaChatTextAppearanceControl` 为 `null` 时整个卡片直接返回（预览、golden、未接线的宿主）。
 * 宁可少一行，也不显示点了没反应的滑杆。
 *
 * ## 颜色预设为什么按主题取
 *
 * 只存一个 ARGB，所以预设必须选在**当前主题下都读得清**的中间调；`luminance()` 判断深浅后
 * 取深色或浅色变体，避免浅色主题下选到的深色调在深色背景上读不出来。
 */
/** 自定义颜色的默认起始值：一个不刺眼的中性紫，用户拖 R/G/B 即可调开。 */
private const val DEFAULT_CUSTOM_COLOR = 0xFF6D5BD0.toInt()

@Composable
internal fun SettingsChatTextAppearanceCard(modifier: Modifier = Modifier) {
    val appearance = LocalMcaChatTextAppearance.current
    val control = LocalMcaChatTextAppearanceControl.current ?: return

    val darkSurface = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val presets = chatTextColorPresets(darkSurface)
    val scalePercent = appearance.normalizedScale * 100f
    val valueLabel = stringResource(
        R.string.settings_appearance_panel_chat_text_value,
        ((scalePercent / 5f).roundToInt() * 5 / 100f).toString()
    )

    RuntimeSurfaceCard(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalSpacing = 8.dp
    ) {
        RuntimeCardHeader(
            icon = McaIcons.Tune,
            title = stringResource(R.string.settings_appearance_panel_chat_text_title)
        )
        Text(
            stringResource(R.string.settings_appearance_panel_chat_text_body),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            valueLabel,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Slider(
            value = appearance.normalizedScale,
            onValueChange = { control.setScale(it) },
            valueRange = McaChatTextAppearance.MIN_SCALE..McaChatTextAppearance.MAX_SCALE,
            // 每档 0.05：0.85..1.40 共 11 档，用户不需要在无级滑杆上对准数值。
            steps = 10,
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    contentDescription = "聊天正文字号"
                }
        )
        // 预览行：用**和正文完全相同的换算**，否则用户看到的预览和聊天里的实际大小对不上。
        Text(
            stringResource(R.string.settings_appearance_panel_chat_text_preview),
            style = MaterialTheme.typography.bodyMedium.copy(
                fontSize = (15f * appearance.normalizedScale).sp,
                lineHeight = (22f * appearance.normalizedScale).sp
            ),
            color = appearance.textColorArgb?.let { Color(it) }
                ?: MaterialTheme.colorScheme.onSurface
        )

        Text(
            stringResource(R.string.settings_appearance_panel_chat_text_color_title),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            stringResource(R.string.settings_appearance_panel_chat_text_color_body),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        // 自定义颜色：展开时用本地状态记住 RGB，拖动即写入（预览在下方实时更新）。
        var customExpanded by rememberSaveable { mutableStateOf(false) }
        var customArgb by rememberSaveable {
            mutableStateOf(appearance.textColorArgb ?: DEFAULT_CUSTOM_COLOR)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            presets.forEach { preset ->
                ChatTextColorSwatch(
                    preset = preset,
                    selected = !customExpanded && appearance.textColorArgb == preset.argb,
                    onSelect = {
                        customExpanded = false
                        control.setColor(preset.argb)
                    }
                )
            }
            ChatTextColorSwatch(
                label = stringResource(R.string.settings_appearance_panel_chat_text_color_custom),
                fill = Color(customArgb),
                selected = customExpanded,
                onSelect = {
                    customExpanded = true
                    control.setColor(customArgb)
                }
            )
        }
        if (customExpanded) {
            CustomColorSliders(
                argb = customArgb,
                onArgbChange = { next ->
                    customArgb = next
                    control.setColor(next)
                }
            )
        }
        ReadingSection()

        if (!appearance.isDefault) {
            McaButton(style = McaButtonStyle.Outlined, onClick = { control.setColor(null) }) {
                Text(stringResource(R.string.settings_appearance_panel_chat_text_reset))
            }
        }
    }
}

/** 一个颜色预设；`argb == null` 表示"跟随主题"。 */
internal data class ChatTextColorPreset(
    val labelRes: Int,
    val argb: Int?
)

/**
 * 正文颜色预设。
 *
 * `darkSurface` 为真时取浅色变体：颜色是**正文色**，必须和背景拉开亮度差，否则调完比默认更难读。
 */
internal fun chatTextColorPresets(darkSurface: Boolean): List<ChatTextColorPreset> = listOf(
    ChatTextColorPreset(R.string.settings_appearance_panel_chat_text_color_default, null),
    ChatTextColorPreset(
        R.string.settings_appearance_panel_chat_text_color_slate,
        if (darkSurface) 0xFFCBD3DC.toInt() else 0xFF37474F.toInt()
    ),
    ChatTextColorPreset(
        R.string.settings_appearance_panel_chat_text_color_blue,
        if (darkSurface) 0xFF9CC7F0.toInt() else 0xFF10456B.toInt()
    ),
    ChatTextColorPreset(
        R.string.settings_appearance_panel_chat_text_color_green,
        if (darkSurface) 0xFFA8D9A8.toInt() else 0xFF1F4D2E.toInt()
    )
)

/**
 * 自动朗读区块。
 *
 * 只在宿主提供了 `LocalMcaChatReadingControl` 时渲染。
 *
 * 引擎不可用的情况由朗读宿主自己提示（`ChatTtsSpeaker.onUnavailable` 弹一条可见说明）：
 * `feature:settings` 不依赖 `feature:chat`，拿不到朗读能力本身。
 */
@Composable
private fun ReadingSection() {
    val readingControl = LocalMcaChatReadingControl.current ?: return
    val reading = LocalMcaChatReading.current
    // 引擎可用性是运行时事实：只有确认不可用（false）才提示，未探测过（null）不吓人。
    val engineUnavailable = speechEngineUnavailableVisible(LocalMcaSpeechEngineAvailable.current)
    val switchLabel = stringResource(R.string.settings_appearance_panel_chat_read_aloud_switch)

    HorizontalDivider(
        thickness = McaHairline.Width,
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.42f)
    )
    Text(
        stringResource(R.string.settings_appearance_panel_chat_read_aloud_title),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurface
    )
    Text(
        stringResource(R.string.settings_appearance_panel_chat_read_aloud_body),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            switchLabel,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        McaSwitch(
            checked = reading.autoReadAloud,
            onCheckedChange = { readingControl.setAutoReadAloud(it) },
            contentDescription = switchLabel
        )
    }

    if (engineUnavailable) {
        Text(
            stringResource(R.string.settings_appearance_panel_chat_read_aloud_unavailable),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error
        )
    }
    Text(
        stringResource(
            R.string.settings_appearance_panel_chat_read_aloud_rate,
            reading.normalizedSpeechRate.toString()
        ),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Slider(
        value = reading.normalizedSpeechRate,
        onValueChange = { readingControl.setSpeechRate(it) },
        valueRange = McaChatReading.MIN_SPEECH_RATE..McaChatReading.MAX_SPEECH_RATE,
        steps = 14,
        modifier = Modifier.fillMaxWidth()
    )
}
/** RGB 滑杆：仅当用户点开「自定义」时出现，拖动即写入偏好并在卡片里实时预览。 */
@Composable
private fun CustomColorSliders(argb: Int, onArgbChange: (Int) -> Unit) {
    val red = (argb shr 16) and 0xFF
    val green = (argb shr 8) and 0xFF
    val blue = argb and 0xFF
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        listOf(
            Triple("R", red, { value: Int -> (argb and 0xFF00FFFF.toInt()) or ((value and 0xFF) shl 16) }),
            Triple("G", green, { value: Int -> (argb and 0xFFFF00FF.toInt()) or ((value and 0xFF) shl 8) }),
            Triple("B", blue, { value: Int -> (argb and 0xFFFFFF00.toInt()) or (value and 0xFF) })
        ).forEach { (label, value, assemble) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "$label $value",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.width(56.dp)
                )
                Slider(
                    value = value.toFloat(),
                    onValueChange = { raw -> onArgbChange(assemble(raw.toInt().coerceIn(0, 255))) },
                    valueRange = 0f..255f,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun ChatTextColorSwatch(
    label: String,
    fill: Color,
    selected: Boolean,
    onSelect: () -> Unit
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .background(fill, CircleShape)
                .border(
                    width = if (selected) 2.dp else 1.dp,
                    color = if (selected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.outlineVariant
                    },
                    shape = CircleShape
                )
                .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
                .semantics { contentDescription = label }
        )
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ChatTextColorSwatch(
    preset: ChatTextColorPreset,
    selected: Boolean,
    onSelect: () -> Unit
) {
    val label = stringResource(preset.labelRes)
    val fill = preset.argb?.let { Color(it) } ?: MaterialTheme.colorScheme.onSurface
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .background(fill, CircleShape)
                .border(
                    width = if (selected) 2.dp else 1.dp,
                    color = if (selected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.outlineVariant
                    },
                    shape = CircleShape
                )
                // 无障碍：色块是单选按钮，读屏软件要念出颜色名与选中状态。`selectable` 已经带上
                // 角色与选中语义，这里只补一个可读名称。
                .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
                .semantics { contentDescription = label }
        )
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
