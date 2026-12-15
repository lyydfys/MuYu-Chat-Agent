package com.muyuchat.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.feature.settings.R
import java.util.Locale
import kotlin.math.roundToInt

@Immutable
data class SettingsImageSafetyUiState(
    val enabled: Boolean = false,
    val threshold: Float = 0.70f,
    val blurAction: Boolean = true,
    val modelInstalled: Boolean = false,
    val modelPath: String = "",
    val downloading: Boolean = false,
    val downloadProgress: Float? = null,
    val statusMessage: String? = null
)

@Composable
internal fun SettingsImageSafetyCard(
    state: SettingsImageSafetyUiState,
    onEnabledChange: (Boolean) -> Unit,
    onThresholdChange: (Float) -> Unit,
    onActionModeChange: (blur: Boolean) -> Unit,
    onImportModel: () -> Unit,
    onDownloadModel: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val badgeText = if (state.enabled) {
        stringResource(R.string.settings_image_safety_badge_on)
    } else {
        stringResource(R.string.settings_image_safety_badge_off)
    }
    RuntimeSurfaceCard(modifier = modifier) {
        RuntimeCardHeader(
            icon = McaIcons.Lock,
            title = stringResource(R.string.settings_image_safety_title),
            tone = if (state.enabled) RuntimeTone.ACCENT else RuntimeTone.NEUTRAL,
            badgeText = badgeText,
            badgeTone = if (state.enabled) RuntimeTone.ONLINE else RuntimeTone.NEUTRAL
        )
        Text(
            text = stringResource(R.string.settings_image_safety_description),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.settings_image_safety_switch_label),
                style = MaterialTheme.typography.bodyMedium
            )
            Switch(
                checked = state.enabled,
                onCheckedChange = onEnabledChange
            )
        }
        Text(
            text = if (state.modelInstalled) {
                stringResource(R.string.settings_image_safety_model_ready, state.modelPath)
            } else {
                stringResource(R.string.settings_image_safety_model_missing)
            },
            style = MaterialTheme.typography.bodySmall,
            color = if (state.modelInstalled) {
                runtimeToneColor(RuntimeTone.ONLINE)
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
        if (state.enabled && !state.modelInstalled && !state.downloading) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = stringResource(R.string.settings_image_safety_warning_missing_banner),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
        }
        if (state.downloading) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                val pct = ((state.downloadProgress ?: 0f).coerceIn(0f, 1f) * 100f).roundToInt()
                Text(
                    text = stringResource(R.string.settings_image_safety_downloading, pct),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
                val progress = state.downloadProgress
                if (progress != null) {
                    LinearProgressIndicator(
                        progress = { progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }
        if (state.enabled) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(
                        R.string.settings_image_safety_threshold_label,
                        String.format(Locale.US, "%.2f", state.threshold)
                    ),
                    style = MaterialTheme.typography.bodySmall
                )
                Slider(
                    value = state.threshold,
                    onValueChange = onThresholdChange,
                    valueRange = 0.30f..0.95f
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = state.blurAction,
                        onClick = { onActionModeChange(true) },
                        label = { Text(stringResource(R.string.settings_image_safety_action_blur)) }
                    )
                    FilterChip(
                        selected = !state.blurAction,
                        onClick = { onActionModeChange(false) },
                        label = { Text(stringResource(R.string.settings_image_safety_action_block)) }
                    )
                }
            }
        }
        state.statusMessage?.takeIf { it.isNotBlank() }?.let { msg ->
            Text(
                text = msg,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        McaButton(
            style = if (state.enabled && !state.modelInstalled) {
                McaButtonStyle.Primary
            } else {
                McaButtonStyle.Outlined
            },
            enabled = !state.downloading,
            onClick = onDownloadModel,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.settings_image_safety_download_model))
        }
        McaButton(
            style = McaButtonStyle.Outlined,
            enabled = !state.downloading,
            onClick = onImportModel,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.settings_image_safety_import_model))
        }
    }
}
