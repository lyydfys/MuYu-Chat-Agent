package com.muyuchat.feature.chat
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaIcons

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaIconSize

@Composable
// P9/S24: private→internal（跨文件被 ImageWorkspaceScreens 复合区引用）
internal fun ImageTranslationDownloadRow(
    status: String,
    installed: Boolean,
    installing: Boolean,
    downloading: Boolean,
    progress: Float?,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    showDivider: Boolean = true
) {
    val titleText = stringResource(R.string.image_translation_download_row_title)
    val installedLabel = stringResource(R.string.image_translation_download_row_installed)
    val downloadLabel = stringResource(R.string.image_translation_download_row_download)
    val cancelLabel = stringResource(R.string.image_translation_download_row_cancel)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("image.translation.status"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                McaIcons.Translate,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(McaIconSize.S)
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(titleText, style = MaterialTheme.typography.titleSmall)
                Text(
                    status,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (installed && !downloading) {
                Text(
                    installedLabel,
                    modifier = Modifier.testTag("image.translation.installed"),
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelLarge
                )
            } else {
                McaButton(style = McaButtonStyle.Outlined,
                    onClick = if (downloading) onCancel else onDownload,
                    enabled = downloading || (!installing && !installed),
                    modifier = Modifier.testTag(if (downloading) "image.translation.download.cancel" else "image.translation.download")
                ) {
                    Icon(
                        if (downloading) McaIcons.Stop else McaIcons.Download,
                        contentDescription = null,
                        modifier = Modifier.size(McaIconSize.S)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(if (downloading) cancelLabel else downloadLabel)
                }
            }
        }
        if (downloading) {
            val boundedProgress = progress?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
            if (boundedProgress == null) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(
                    progress = { boundedProgress },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        if (showDivider) {
            HorizontalDivider()
        }
    }
}
