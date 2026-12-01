package com.muyuchat.feature.video.workspace.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaShape
import com.muyuchat.core.designsystem.McaSoftGlassTier
import com.muyuchat.core.designsystem.mcaSoftGlass
import com.muyuchat.core.video.contract.VideoModelAssetComponentState
import com.muyuchat.core.video.contract.VideoModelAssetPhase
import com.muyuchat.core.video.contract.VideoModelAssetState
import com.muyuchat.feature.video.workspace.R
import com.muyuchat.feature.video.workspace.VideoWorkspaceViewModel

/**
 * Production acquisition surface for the Wan2.2 TI2V-5B components. It shows the pinned roles,
 * exact bytes and the honest verification state; the process-level port owns the transfer, so
 * leaving the page does not cancel it and re-entering sees the same progress.
 *
 * All user-visible copy comes from `strings_videow_video_model_assets_section.xml`, so the card
 * semantics and the progress semantics only capture finished strings resolved in a composable
 * scope.
 */
@Composable
internal fun VideoModelAssetsSection(viewModel: VideoWorkspaceViewModel) {
    val wired = viewModel.modelAssetsWired
    val state by viewModel.modelAssets.collectAsStateWithLifecycle()
    val current = state
    // The card semantics and the progress semantics run outside composition, so every spoken
    // string is resolved once here and the lambdas below only capture the finished values.
    val sectionTitle = stringResource(R.string.video_model_assets_section_title)
    val phaseText = phaseLabel(current?.phase)
    val downloadedBytesText = formatBytes(current?.downloadedBytes ?: 0L)
    val totalBytesText = formatBytes(current?.totalBytes ?: 0L)
    val cardDescription = if (current == null) {
        sectionTitle
    } else {
        stringResource(
            R.string.video_model_assets_section_a11y_summary,
            phaseText,
            downloadedBytesText,
            totalBytesText,
        )
    }
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = McaShape.Card,
        border = BorderStroke(McaHairline.Width, McaHairline.default()),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp)
            .mcaSoftGlass(McaShape.Card, McaSoftGlassTier.Regular, sampleBackdrop = false)
            .testTag("video.model_assets")
            .semantics { contentDescription = cardDescription },
    ) {
        Column(Modifier.padding(12.dp)) {
            Row {
                Text(
                    sectionTitle,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    "Wan2.2 TI2V-5B",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(4.dp))
            if (!wired) {
                Text(
                    stringResource(R.string.video_model_assets_section_unwired),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                return@Column
            }
            if (current == null) {
                Text(
                    stringResource(R.string.video_model_assets_section_loading),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                return@Column
            }
            Text(
                phaseText,
                style = MaterialTheme.typography.bodySmall,
                color = when (current.phase) {
                    VideoModelAssetPhase.READY -> MaterialTheme.colorScheme.primary
                    VideoModelAssetPhase.FAILED -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            current.message?.let { message ->
                Spacer(Modifier.height(2.dp))
                Text(
                    message,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (current.phase == VideoModelAssetPhase.FAILED) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.testTag("video.model_assets_message"),
                )
            }
            Spacer(Modifier.height(6.dp))
            current.components.forEach { component ->
                VideoModelAssetComponentRow(component)
            }
            // Byte progress only exists while downloading (or paused mid-download). During a local
            // integrity check `active` is also true, but nothing is transferring — showing a bar and
            // "0 B / 7.5 GB" there reads as a stalled download.
            val showsTransfer = current.phase == VideoModelAssetPhase.DOWNLOADING ||
                current.phase == VideoModelAssetPhase.CANCELLED
            if (showsTransfer && current.totalBytes > 0L) {
                Spacer(Modifier.height(8.dp))
                val fraction = if (current.totalBytes <= 0L) {
                    0f
                } else {
                    (current.downloadedBytes.toFloat() / current.totalBytes.toFloat()).coerceIn(0f, 1f)
                }
                val transferDescription = stringResource(
                    R.string.video_model_assets_section_progress_state,
                    downloadedBytesText,
                    totalBytesText,
                )
                if (current.phase == VideoModelAssetPhase.DOWNLOADING) {
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .testTag("video.model_assets_progress")
                            .semantics { stateDescription = transferDescription },
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant,
                    )
                } else if (current.active) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .testTag("video.model_assets_progress")
                            .semantics { stateDescription = phaseText },
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant,
                    )
                }
                Text(
                    stringResource(
                        R.string.video_model_assets_section_bytes_progress,
                        downloadedBytesText,
                        totalBytesText,
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            current.errorCode?.let { code ->
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.video_model_assets_section_error_code, code),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!current.ready && current.canDownload) {
                    val cancelled = current.phase == VideoModelAssetPhase.CANCELLED
                    val downloadLabel = stringResource(
                        if (cancelled) {
                            R.string.video_model_assets_section_resume_missing
                        } else {
                            R.string.video_model_assets_section_download_missing
                        },
                    )
                    A11yLabeledControl(
                        contentDescription = downloadLabel,
                        onClick = viewModel::downloadModelAssets,
                    ) {
                        McaButton(
                            onClick = viewModel::downloadModelAssets,
                            style = McaButtonStyle.Primary,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("video.model_assets_download"),
                        ) {
                            Text(
                                stringResource(
                                    if (cancelled) {
                                        R.string.video_model_assets_section_resume_download
                                    } else {
                                        R.string.video_model_assets_section_download_missing
                                    },
                                ),
                            )
                        }
                    }
                }
                if (current.active) {
                    val checking = current.phase == VideoModelAssetPhase.CHECKING ||
                        current.phase == VideoModelAssetPhase.VERIFYING
                    val cancelLabel = stringResource(
                        if (checking) {
                            R.string.video_model_assets_section_cancel_verification
                        } else {
                            R.string.video_model_assets_section_pause_download
                        },
                    )
                    A11yLabeledControl(
                        contentDescription = cancelLabel,
                        onClick = viewModel::cancelModelAssetDownload,
                    ) {
                        McaButton(
                            onClick = viewModel::cancelModelAssetDownload,
                            style = McaButtonStyle.Outlined,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("video.model_assets_cancel"),
                        ) {
                            Text(cancelLabel)
                        }
                    }
                }
                if (!current.active) {
                    A11yLabeledControl(
                        contentDescription = stringResource(
                            R.string.video_model_assets_section_refresh_description,
                        ),
                        onClick = viewModel::refreshModelAssets,
                    ) {
                        McaButton(
                            onClick = viewModel::refreshModelAssets,
                            style = McaButtonStyle.Text,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("video.model_assets_refresh"),
                        ) {
                            Text(stringResource(R.string.video_model_assets_section_refresh))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VideoModelAssetComponentRow(component: VideoModelAssetComponentState) {
    val verifiedLabel = stringResource(R.string.video_model_assets_section_component_verified)
    val notReadyLabel = stringResource(R.string.video_model_assets_section_component_not_ready)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                component.label,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
            )
            Text(
                "${component.relativePath} · ${formatBytes(component.expectedBytes)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            component.detail ?: if (component.verified) verifiedLabel else notReadyLabel,
            style = MaterialTheme.typography.labelSmall,
            color = when {
                component.verified -> MaterialTheme.colorScheme.primary
                component.present -> MaterialTheme.colorScheme.onSurfaceVariant
                else -> MaterialTheme.colorScheme.error
            },
        )
    }
}

/**
 * Spoken phase label for [phase]; `null` means the state has not been read yet.
 *
 * The copy lives in resources, so this function has to be composable. The card semantics and the
 * progress semantics run outside composition, so callers resolve the label in a composable scope
 * first and capture the finished string.
 */
@Composable
private fun phaseLabel(phase: VideoModelAssetPhase?): String = when (phase) {
    VideoModelAssetPhase.UNKNOWN, null ->
        stringResource(R.string.video_model_assets_section_phase_unknown)
    VideoModelAssetPhase.CHECKING ->
        stringResource(R.string.video_model_assets_section_phase_checking)
    VideoModelAssetPhase.MISSING ->
        stringResource(R.string.video_model_assets_section_phase_missing)
    VideoModelAssetPhase.DOWNLOADING ->
        stringResource(R.string.video_model_assets_section_phase_downloading)
    VideoModelAssetPhase.VERIFYING ->
        stringResource(R.string.video_model_assets_section_phase_verifying)
    VideoModelAssetPhase.READY ->
        stringResource(R.string.video_model_assets_section_phase_ready)
    VideoModelAssetPhase.FAILED ->
        stringResource(R.string.video_model_assets_section_phase_failed)
    VideoModelAssetPhase.CANCELLED ->
        stringResource(R.string.video_model_assets_section_phase_cancelled)
}

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val gb = bytes / 1073741824.0
    val mb = bytes / 1048576.0
    return when {
        gb >= 1.0 -> "%.1f GB".format(gb)
        mb >= 1.0 -> "%.0f MB".format(mb)
        else -> "$bytes B"
    }
}
