package com.muyuchat.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.feature.settings.R

@Immutable
data class SettingsModelStorageUiState(
    val useExternalDownloads: Boolean = false,
    val hasAllFilesAccess: Boolean = false,
    val internalPath: String = "",
    val externalPath: String = "",
    val activePath: String = "",
    val migrating: Boolean = false,
    val progressFraction: Float? = null,
    val progressDetail: String = "",
    val statusMessage: String? = null,
    val statusIsError: Boolean = false
)

@Composable
internal fun SettingsRuntimeStorageCard(
    state: SettingsModelStorageUiState,
    onRelocateToExternal: () -> Unit,
    onRelocateToInternal: () -> Unit,
    onRequestAllFilesAccess: () -> Unit,
    modifier: Modifier = Modifier
) {
    val badgeText = if (state.useExternalDownloads) {
        stringResource(R.string.settings_model_storage_badge_external)
    } else {
        stringResource(R.string.settings_model_storage_badge_internal)
    }
    RuntimeSurfaceCard(modifier = modifier) {
        RuntimeCardHeader(
            icon = McaIcons.Folder,
            title = stringResource(R.string.settings_model_storage_title),
            tone = if (state.statusIsError) {
                RuntimeTone.ERROR
            } else if (state.useExternalDownloads) {
                RuntimeTone.ONLINE
            } else {
                RuntimeTone.ACCENT
            },
            badgeText = badgeText,
            badgeTone = if (state.useExternalDownloads) RuntimeTone.ONLINE else RuntimeTone.NEUTRAL
        )
        Text(
            text = stringResource(R.string.settings_model_storage_description),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (state.activePath.isNotBlank()) {
            Text(
                text = stringResource(R.string.settings_model_storage_active_path, state.activePath),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        Text(
            text = if (state.hasAllFilesAccess) {
                stringResource(R.string.settings_model_storage_permission_granted)
            } else {
                stringResource(R.string.settings_model_storage_permission_missing)
            },
            style = MaterialTheme.typography.bodySmall,
            color = if (state.hasAllFilesAccess) {
                runtimeToneColor(RuntimeTone.ONLINE)
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
        if (state.migrating) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val fraction = state.progressFraction
                if (fraction != null) {
                    LinearProgressIndicator(
                        progress = { fraction.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                if (state.progressDetail.isNotBlank()) {
                    Text(
                        text = state.progressDetail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        state.statusMessage?.takeIf { it.isNotBlank() }?.let { message ->
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = if (state.statusIsError) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.padding(top = 2.dp)
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!state.useExternalDownloads) {
                if (!state.hasAllFilesAccess) {
                    McaButton(
                        style = McaButtonStyle.Primary,
                        onClick = onRequestAllFilesAccess,
                        enabled = !state.migrating,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(stringResource(R.string.settings_model_storage_action_grant))
                    }
                } else {
                    McaButton(
                        style = McaButtonStyle.Primary,
                        onClick = onRelocateToExternal,
                        enabled = !state.migrating,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(stringResource(R.string.settings_model_storage_action_move_external))
                    }
                }
            } else {
                McaButton(
                    style = McaButtonStyle.Outlined,
                    onClick = onRelocateToInternal,
                    enabled = !state.migrating,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(stringResource(R.string.settings_model_storage_action_move_internal))
                }
            }
        }
    }
}
