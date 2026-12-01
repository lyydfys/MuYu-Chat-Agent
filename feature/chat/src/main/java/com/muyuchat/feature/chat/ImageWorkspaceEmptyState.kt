package com.muyuchat.feature.chat

import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

@Composable
internal fun ImageWorkspaceEmptyState(
    onBack: () -> Unit,
    onOpenModels: () -> Unit,
    onImportModel: () -> Unit,
    offlineTranslationStatus: String,
    offlineTranslationInstalled: Boolean,
    offlineTranslationInstalling: Boolean,
    offlineTranslationDownloading: Boolean,
    offlineTranslationDownloadProgress: Float?,
    onDownloadOfflineTranslation: () -> Unit,
    onCancelOfflineTranslationDownload: () -> Unit,
    modifier: Modifier = Modifier
) {
    val noModelTitle = stringResource(R.string.image_workspace_empty_state_no_model_title)
    val chooseRecommendedModelLabel =
        stringResource(R.string.image_workspace_empty_state_choose_recommended_model)
    val importExistingModelLabel =
        stringResource(R.string.image_workspace_empty_state_import_existing_model)
    Column(
        modifier = modifier.fillMaxWidth().padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        ImageGalleryTitleBar(onBack = onBack)
        Text(noModelTitle, style = MaterialTheme.typography.titleMedium)
        McaButton(style = McaButtonStyle.Primary,onClick = onOpenModels) { Text(chooseRecommendedModelLabel) }
        McaButton(style = McaButtonStyle.Outlined,onClick = onImportModel) { Text(importExistingModelLabel) }
        ImageTranslationDownloadRow(
            status = offlineTranslationStatus,
            installed = offlineTranslationInstalled,
            installing = offlineTranslationInstalling,
            downloading = offlineTranslationDownloading,
            progress = offlineTranslationDownloadProgress,
            onDownload = onDownloadOfflineTranslation,
            onCancel = onCancelOfflineTranslationDownload
        )
    }
}
