package com.muyuchat.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected as semanticsSelected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.LocalMcaAccentPreset
import com.muyuchat.core.designsystem.LocalMcaAccentPresetSetter
import com.muyuchat.core.designsystem.LocalMcaDarkTheme
import com.muyuchat.core.designsystem.McaAccentPreset
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaShape
import com.muyuchat.core.designsystem.McaSoftGlassTier
import com.muyuchat.core.designsystem.mcaSoftGlass
import com.muyuchat.core.designsystem.rememberMcaHaptics
import com.muyuchat.feature.settings.R

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsAccentPresetCard(
    modifier: Modifier = Modifier
) {
    val setter = LocalMcaAccentPresetSetter.current ?: return
    val current = LocalMcaAccentPreset.current
    val darkTheme = LocalMcaDarkTheme.current
    val haptics = rememberMcaHaptics()

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .mcaSoftGlass(McaShape.Card, McaSoftGlassTier.Regular, sampleBackdrop = false),
        color = MaterialTheme.colorScheme.surface,
        shape = McaShape.Card,
        border = McaHairline.stroke()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.settings_accent_preset_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = stringResource(R.string.settings_accent_preset_description),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                McaAccentPreset.entries.forEach { preset ->
                    val isSelected = preset == current
                    val swatch = Color(if (darkTheme) preset.darkSwatchArgb else preset.lightSwatchArgb)
                    val label = stringResource(accentPresetLabelRes(preset))
                    val chipShape = RoundedCornerShape(999.dp)
                    Surface(
                        shape = chipShape,
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.secondaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        },
                        border = if (isSelected) {
                            androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
                        } else {
                            McaHairline.stroke()
                        },
                        modifier = Modifier
                            .clip(chipShape)
                            .semantics {
                                semanticsSelected = isSelected
                            }
                            .clickable(role = Role.RadioButton) {
                                haptics.tick()
                                setter(preset)
                            }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(16.dp)
                                    .clip(CircleShape)
                                    .background(swatch)
                                    .border(0.5.dp, MaterialTheme.colorScheme.outline, CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                if (isSelected) {
                                    Icon(
                                        imageVector = McaIcons.Check,
                                        contentDescription = null,
                                        tint = if (darkTheme) Color(0xFF121212) else Color.White,
                                        modifier = Modifier.size(11.dp)
                                    )
                                }
                            }
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun accentPresetLabelRes(preset: McaAccentPreset): Int = when (preset) {
    McaAccentPreset.DEFAULT -> R.string.settings_accent_preset_default
    McaAccentPreset.EMERALD -> R.string.settings_accent_preset_emerald
    McaAccentPreset.AMBER -> R.string.settings_accent_preset_amber
    McaAccentPreset.CORAL -> R.string.settings_accent_preset_coral
    McaAccentPreset.VIOLET -> R.string.settings_accent_preset_violet
    McaAccentPreset.SLATE -> R.string.settings_accent_preset_slate
}
