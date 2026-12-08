@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.muyuchat.feature.modelhub

import com.muyuchat.core.designsystem.*

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muyuchat.core.download.DownloadStatus
import com.muyuchat.core.download.ModelScopeHubModel
import com.muyuchat.core.download.RemoteModelFile
import com.muyuchat.core.download.RemoteModelFileKind
import com.muyuchat.core.download.fileKind
import com.muyuchat.core.download.isChatModelCandidate
import com.muyuchat.core.download.isImageModelCandidate
import com.muyuchat.core.download.isLiteRtLmModelCandidate
import com.muyuchat.core.download.isVisionModelCandidate
import com.muyuchat.core.download.kindLabel
import com.muyuchat.core.designsystem.McaMotion
import com.muyuchat.core.designsystem.McaTextField
import com.muyuchat.core.designsystem.McaIconSize

@Composable
internal fun MarketSection(
    state: ModelHubUiState,
    onHubQueryChange: (String) -> Unit,
    onSearchHubModels: (Boolean) -> Unit,
    onShowFiles: (ModelScopeHubModel) -> Unit,
    onOpenPage: (String) -> Unit,
    modifier: Modifier
) {
    val listState = rememberLazyListState()
    val canScrollBackward by remember(listState) {
        derivedStateOf { listState.canScrollBackward }
    }
    LazyColumn(
        state = listState,
        modifier = modifier
            .fillMaxWidth()
            .mcaTopScrollEdgeFade(scrolled = canScrollBackward, fadeHeight = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Text(stringResource(R.string.market_and_downloads_market_intro), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                McaTextField(
                    value = state.hubQuery,
                    onValueChange = onHubQueryChange,
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    label = { Text(stringResource(R.string.market_and_downloads_search_models)) }
                )
                McaIconButton(
                    contentDescription = stringResource(R.string.market_and_downloads_search_action),
                    onClick = { onSearchHubModels(true) },
                    enabled = !state.isBusy,
                    glyphSize = McaIconSize.L,
                ) {
                    Icon(McaIcons.Search, contentDescription = null)
                }
            }
        }
        // 搜索中显示行内加载占位；搜索完成且无结果时给出明确空态
        if (state.isBusy && state.hubModels.isEmpty()) {
            item { LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) }
        } else if (!state.isBusy && state.hubModels.isEmpty() && state.hubQuery.isNotBlank()) {
            item {
                EmptyCard(
                    stringResource(R.string.market_and_downloads_no_hub_results_title),
                    stringResource(R.string.market_and_downloads_no_hub_results_body)
                )
            }
        }
        if (state.hubModels.isNotEmpty()) {
            item {
                Text(
                    stringResource(
                        R.string.market_and_downloads_hub_page_summary,
                        state.hubModels.size,
                        state.hubTotalCount,
                        state.hubPage
                    ),
                    style = MaterialTheme.typography.bodySmall
                )
            }
            items(state.hubModels, key = { it.id }) { model ->
                Box(
                    modifier = Modifier.animateItem(McaMotion.fade(), McaMotion.pageSlide, McaMotion.fade())
                ) {
                    HubModelCard(
                        model = model,
                        enabled = !state.isBusy,
                        onShowFiles = { onShowFiles(model) },
                        onOpenPage = { onOpenPage(model.modelPageUrl) }
                    )
                }
            }
            item {
                McaButton(style = McaButtonStyle.Primary,
                    onClick = { onSearchHubModels(false) },
                    enabled = !state.isBusy && state.hubModels.size < state.hubTotalCount,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Text(stringResource(R.string.market_and_downloads_next_page))
                }
            }
        }
    }
}

@Composable
internal fun RemoteFilesSection(
    state: ModelHubUiState,
    onImportClick: () -> Unit,
    onPauseImport: (String) -> Unit,
    onResumeImport: (String) -> Unit,
    onRepoInputChange: (String) -> Unit,
    onFetchRemoteFiles: () -> Unit,
    onDownload: (RemoteModelFile) -> Unit,
    onOpenPage: (String) -> Unit = {},
    modifier: Modifier
) {
    var fileFilter by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()
    val canScrollBackward by remember(listState) {
        derivedStateOf { listState.canScrollBackward }
    }
    // W9: filtering the remote file list is a per-item string scan. It only depends on the file
    // list and the filter, so a download-progress recomposition must not redo it.
    val visibleFiles = remember(state.remoteFiles, fileFilter) {
        filterRemoteModelFiles(state.remoteFiles, fileFilter)
    }
    val communityQnnPartition = remember(visibleFiles, state.deviceChipsetCode) {
        partitionCommunityQnnFiles(visibleFiles, state.deviceChipsetCode)
    }
    LazyColumn(
        state = listState,
        modifier = modifier
            .fillMaxWidth()
            .mcaTopScrollEdgeFade(scrolled = canScrollBackward, fadeHeight = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(state.importTasks, key = { "import-${it.id}" }) { task ->
            Box(
                modifier = Modifier.animateItem(McaMotion.fade(), McaMotion.pageSlide, McaMotion.fade())
            ) {
                ModelImportProgressCard(task, onPauseImport, onResumeImport)
            }
        }
        item {
            McaButton(style = McaButtonStyle.Primary, onClick = onImportClick, enabled = !state.isBusy, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(999.dp)) {
                Icon(McaIcons.UploadFile, contentDescription = null, modifier = Modifier.size(McaIconSize.S))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.market_and_downloads_import_local_engine))
            }
        }
        item {
            Text(stringResource(R.string.market_and_downloads_remote_files_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                McaTextField(
                    value = state.repoInput,
                    onValueChange = onRepoInputChange,
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    label = { Text(stringResource(R.string.market_and_downloads_repo_input_label)) }
                )
                McaIconButton(
                    contentDescription = stringResource(R.string.market_and_downloads_fetch_remote_files),
                    onClick = onFetchRemoteFiles,
                    enabled = !state.isBusy,
                    glyphSize = McaIconSize.L,
                ) {
                    Icon(McaIcons.Search, contentDescription = null)
                }
            }
        }
        item(key = "community-qnn-preset-shelf") {
            CommunityQnnPresetShelf(
                repoInput = state.repoInput,
                deviceChipsetCode = state.deviceChipsetCode,
                enabled = !state.isBusy,
                onSelectPreset = { preset ->
                    onRepoInputChange(preset.fetchUrl)
                    onFetchRemoteFiles()
                },
                onOpenPage = onOpenPage
            )
        }
        if (state.isBusy && state.remoteFiles.isNotEmpty()) {
            item(key = "remote-files-refreshing") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text(
                        stringResource(R.string.market_and_downloads_reading_file_list),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        if (state.remoteFiles.isNotEmpty()) {
            item {
                McaTextField(
                    value = fileFilter,
                    onValueChange = { fileFilter = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(stringResource(R.string.market_and_downloads_filter_current_files)) },
                    placeholder = { Text(stringResource(R.string.market_and_downloads_filter_placeholder)) },
                    trailingIcon = {
                        if (fileFilter.isNotEmpty()) {
                            McaIconButton(
                                contentDescription = stringResource(R.string.market_and_downloads_clear_filter),
                                onClick = { fileFilter = "" },
                                glyphSize = McaIconSize.L,
                            ) {
                                Icon(McaIcons.Close, contentDescription = null)
                            }
                        }
                    }
                )
            }
        }
        // 加载中优先显示读取占位，避免把“暂无文件”误当空态
        if (state.isBusy && state.remoteFiles.isEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text(
                        stringResource(R.string.market_and_downloads_reading_file_list),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else if (state.remoteFiles.isEmpty()) {
            item {
                EmptyCard(
                    stringResource(R.string.market_and_downloads_no_files_title),
                    stringResource(R.string.market_and_downloads_no_files_body)
                )
            }
        } else if (visibleFiles.isEmpty()) {
            item {
                EmptyCard(
                    stringResource(R.string.market_and_downloads_no_matching_files_title),
                    stringResource(R.string.market_and_downloads_no_matching_files_body)
                )
            }
        } else {
            if (communityQnnPartition.groups.isNotEmpty()) {
                val totalCommunityVariants = communityQnnPartition.groups.sumOf { it.variants.size }
                item(key = "community-qnn-group-summary") {
                    Text(
                        text = stringResource(
                            R.string.community_qnn_group_summary,
                            communityQnnPartition.groups.size,
                            totalCommunityVariants
                        ),
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                items(communityQnnPartition.groups, key = { "qnn-group-${it.key}" }) { group ->
                    Box(
                        modifier = Modifier.animateItem(McaMotion.fade(), McaMotion.pageSlide, McaMotion.fade())
                    ) {
                        CommunityQnnModelGroupCard(
                            group = group,
                            installedImageModels = state.localImageModels,
                            enabled = !state.isBusy,
                            onDownload = onDownload
                        )
                    }
                }
                if (communityQnnPartition.remainingFiles.isNotEmpty()) {
                    item(key = "community-qnn-other-files-header") {
                        Text(
                            text = stringResource(R.string.community_qnn_other_files_header),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                }
            }
            items(communityQnnPartition.remainingFiles, key = { it.path }) { file ->
                Box(
                    modifier = Modifier.animateItem(McaMotion.fade(), McaMotion.pageSlide, McaMotion.fade())
                ) {
                    RemoteFileCard(file = file, enabled = !state.isBusy, onDownload = { onDownload(file) })
                }
            }
        }
    }
}

@Composable
internal fun DownloadProgressPanel(
    state: ModelHubUiState,
    onShowDetails: () -> Unit,
    onPauseDownloads: () -> Unit,
    onResumeDownloads: () -> Unit
) {
    val total = state.downloadTotalBytes
    val downloaded = state.downloadedBytes
    val progress = if (total > 0L) (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
    // The animation is read only inside the draw-phase progress lambda below, so the 350 ms tween
    // never drives layout or composition; only the target float changes per download tick.
    val animatedProgress by animateFloatAsState(
        targetValue = progress,
        animationSpec = tween(durationMillis = 350),
        label = "downloadProgress"
    )
    // 文案统一在 composable 顶层解析：下面的 remember{} 不是 composable 作用域。
    // downloadPhase.label 是 ModelHubUiTypes.kt 里的中文枚举字段（本分片不可改），这里只透传。
    val failedLabel = stringResource(R.string.market_and_downloads_failed)
    val pausedLabel = stringResource(R.string.market_and_downloads_paused)
    val doneLabel = stringResource(R.string.market_and_downloads_done)
    val processingLabel = stringResource(R.string.market_and_downloads_processing)
    val downloadingLabel = stringResource(R.string.market_and_downloads_downloading)
    val unknownSizeLabel = stringResource(R.string.market_and_downloads_unknown_size)
    val pauseLabel = stringResource(R.string.market_and_downloads_pause)
    val retryLabel = stringResource(R.string.market_and_downloads_retry)
    val continueLabel = stringResource(R.string.market_and_downloads_continue)
    val transferWithRemaining = stringResource(R.string.market_and_downloads_transfer_with_remaining)
    val transferRemainingOnly = stringResource(R.string.market_and_downloads_transfer_remaining_only)
    val failureWithSource = stringResource(R.string.market_and_downloads_failure_with_source)
    val downloadFailedFallback = stringResource(R.string.market_and_downloads_download_failed_fallback)
    val durationHoursMinutes = stringResource(R.string.market_and_downloads_duration_hours_minutes)
    val durationMinutesSeconds = stringResource(R.string.market_and_downloads_duration_minutes_seconds)
    val durationSeconds = stringResource(R.string.market_and_downloads_duration_seconds)
    // W9: status/percentage/size formatting is mapped from its real inputs, not rebuilt on every
    // recomposition caused by unrelated model-hub state (busy, selection, status text).
    val percentText = remember(
        state.downloadStatus,
        state.downloadPhase,
        progress,
        total,
        failedLabel,
        pausedLabel,
        doneLabel,
        processingLabel,
        downloadingLabel
    ) {
        when (state.downloadStatus) {
            DownloadStatus.FAILED -> failedLabel
            DownloadStatus.PAUSED -> pausedLabel
            DownloadStatus.DONE -> doneLabel
            else -> when (state.downloadPhase) {
                ModelHubDownloadPhase.INSTALLING,
                ModelHubDownloadPhase.INTEGRITY_CHECK,
                ModelHubDownloadPhase.EXECUTION_CHECK -> state.downloadPhase?.label ?: processingLabel
                else -> if (total > 0L) "%.1f%%".format(progress * 100f) else downloadingLabel
            }
        }
    }
    val totalText = remember(total, unknownSizeLabel) {
        if (total > 0L) formatBytes(total) else unknownSizeLabel
    }
    // 深色下给下载面板补与云端提示条一致的细描边，避免半透明容器与背景融为一体
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f),
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
    ) {
        Column(
            modifier = Modifier.padding(start = 8.dp, end = 2.dp, top = 2.dp, bottom = 3.dp),
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    state.downloadFileName.orEmpty(),
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    percentText,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum")
                )
                if (state.downloadStatus == DownloadStatus.RUNNING || state.downloadStatus == DownloadStatus.QUEUED) {
                    McaButton(style = McaButtonStyle.Text,
                        onClick = onPauseDownloads,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        // W9 accessibility: keep the dense look while guaranteeing a >= 44dp target.
                        modifier = Modifier.heightIn(min = 44.dp)
                    ) { Text(pauseLabel, style = MaterialTheme.typography.labelMedium) }
                }
                if (state.downloadStatus == DownloadStatus.PAUSED || state.downloadStatus == DownloadStatus.FAILED) {
                    McaButton(style = McaButtonStyle.Text,
                        onClick = onResumeDownloads,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        modifier = Modifier.heightIn(min = 44.dp)
                    ) { Text(if (state.downloadStatus == DownloadStatus.FAILED) retryLabel else continueLabel,
                        style = MaterialTheme.typography.labelMedium) }
                }
                McaIconButton(
                    contentDescription = stringResource(R.string.market_and_downloads_view_download_details),
                    onClick = onShowDetails,
                    modifier = Modifier.size(48.dp),
                    glyphSize = McaIconSize.S,
                ) {
                    Icon(
                        imageVector = McaIcons.ExpandMore,
                        contentDescription = null,
                        modifier = Modifier.size(McaIconSize.S)
                    )
                }
            }
            if (total > 0L || state.downloadStatus == DownloadStatus.FAILED ||
                state.downloadStatus == DownloadStatus.PAUSED || state.downloadStatus == DownloadStatus.DONE
            ) {
                LinearProgressIndicator(
                    progress = { animatedProgress },
                    modifier = Modifier.fillMaxWidth().height(2.dp)
                )
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(2.dp))
            }
            val transferSummary = remember(
                state.downloadSpeedBytesPerSecond,
                state.downloadRemainingSeconds,
                transferWithRemaining,
                transferRemainingOnly,
                durationHoursMinutes,
                durationMinutesSeconds,
                durationSeconds
            ) {
                val rateText = if (state.downloadSpeedBytesPerSecond > 0L) {
                    formatDownloadRate(state.downloadSpeedBytesPerSecond)
                } else {
                    ""
                }
                val remainingText = state.downloadRemainingSeconds?.let { seconds ->
                    formatDuration(seconds, durationHoursMinutes, durationMinutesSeconds, durationSeconds)
                }
                when {
                    rateText.isNotEmpty() && remainingText != null ->
                        transferWithRemaining.format(rateText, remainingText)
                    remainingText != null -> transferRemainingOnly.format(remainingText)
                    else -> rateText
                }
            }
            AnimatedVisibility(
                visible = transferSummary.isNotEmpty() && state.downloadStatus == DownloadStatus.RUNNING,
                enter = fadeIn(animationSpec = McaMotion.fade()) +
                    expandVertically(animationSpec = McaMotion.sizeChangePx),
                exit = fadeOut(animationSpec = McaMotion.fade()) +
                    shrinkVertically(animationSpec = McaMotion.sizeChangePx)
            ) {
                Text(
                    transferSummary,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            AnimatedVisibility(
                visible = state.downloadStatus == DownloadStatus.FAILED,
                enter = fadeIn(animationSpec = McaMotion.fade()) +
                    expandVertically(animationSpec = McaMotion.sizeChangePx),
                exit = fadeOut(animationSpec = McaMotion.fade()) +
                    shrinkVertically(animationSpec = McaMotion.sizeChangePx)
            ) {
                val failureText = remember(
                    state.downloadFailureSource,
                    state.statusMessage,
                    failureWithSource,
                    downloadFailedFallback
                ) {
                    val sourceLabel = state.downloadFailureSource?.label
                    val message = state.statusMessage
                    val combined = when {
                        sourceLabel == null -> message.orEmpty()
                        message == null -> sourceLabel
                        else -> failureWithSource.format(sourceLabel, message)
                    }
                    combined.ifBlank { downloadFailedFallback }
                }
                Text(
                    failureText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
internal fun DownloadDetailsDialog(
    state: ModelHubUiState,
    onDismiss: () -> Unit,
    onOpenLocalModels: () -> Unit,
    onResumeDownloads: () -> Unit
) {
    val context = LocalContext.current
    val total = state.downloadTotalBytes
    val downloaded = state.downloadedBytes
    // 文案在 composable 顶层解析：下面的 remember{}、confirm/dismiss 的事件 lambda 都不是
    // composable 作用域，拿不到 stringResource。
    val unknownSizeLabel = stringResource(R.string.market_and_downloads_unknown_size)
    val retryLabel = stringResource(R.string.market_and_downloads_retry)
    val continueLabel = stringResource(R.string.market_and_downloads_continue)
    val estimatingLabel = stringResource(R.string.market_and_downloads_estimating)
    val durationHoursMinutes = stringResource(R.string.market_and_downloads_duration_hours_minutes)
    val durationMinutesSeconds = stringResource(R.string.market_and_downloads_duration_minutes_seconds)
    val durationSeconds = stringResource(R.string.market_and_downloads_duration_seconds)
    val diagnosticsLabels = DownloadDiagnosticsLabels(
        task = stringResource(R.string.market_and_downloads_diagnostics_task),
        file = stringResource(R.string.market_and_downloads_diagnostics_file),
        status = stringResource(R.string.market_and_downloads_diagnostics_status),
        phase = stringResource(R.string.market_and_downloads_diagnostics_phase),
        failureSource = stringResource(R.string.market_and_downloads_diagnostics_failure_source),
        progress = stringResource(R.string.market_and_downloads_diagnostics_progress),
        speed = stringResource(R.string.market_and_downloads_diagnostics_speed),
        eta = stringResource(R.string.market_and_downloads_diagnostics_eta),
        etaSeconds = stringResource(R.string.market_and_downloads_diagnostics_eta_seconds),
        integrity = stringResource(R.string.market_and_downloads_diagnostics_integrity),
        execution = stringResource(R.string.market_and_downloads_diagnostics_execution),
        note = stringResource(R.string.market_and_downloads_diagnostics_note),
        unknown = stringResource(R.string.market_and_downloads_unknown)
    )
    val diagnosticsClipLabel = stringResource(R.string.market_and_downloads_diagnostics_clip_label)
    val totalText = remember(total, unknownSizeLabel) {
        if (total > 0L) formatBytes(total) else unknownSizeLabel
    }
    val stageLabel = if (state.downloadStatus == DownloadStatus.RUNNING || state.downloadStatus == DownloadStatus.QUEUED) {
        state.downloadPhase?.label ?: state.downloadStatus.downloadStatusLabel()
    } else {
        state.downloadStatus.downloadStatusLabel()
    }
    McaDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                state.downloadFileName.orEmpty(),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                fontWeight = FontWeight.SemiBold
            )
        },
        text = {
            Column(modifier = Modifier.heightIn(min = 164.dp, max = 280.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    stringResource(
                        R.string.market_and_downloads_downloaded_progress,
                        stageLabel,
                        formatBytes(downloaded),
                        totalText
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (state.downloadStatus == DownloadStatus.FAILED) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
                if (state.downloadStatus == DownloadStatus.RUNNING &&
                    (state.downloadPhase == null || state.downloadPhase == ModelHubDownloadPhase.DOWNLOADING)) {
                    Text(
                        stringResource(
                            R.string.market_and_downloads_current_speed,
                            if (state.downloadSpeedBytesPerSecond > 0L) {
                                formatDownloadRate(state.downloadSpeedBytesPerSecond)
                            } else {
                                estimatingLabel
                            }
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    val etaText = when {
                        total <= 0L -> stringResource(R.string.market_and_downloads_total_size_unknown)
                        state.downloadRemainingSeconds != null -> stringResource(
                            R.string.market_and_downloads_eta_approx,
                            formatDuration(
                                state.downloadRemainingSeconds,
                                durationHoursMinutes,
                                durationMinutesSeconds,
                                durationSeconds
                            )
                        )
                        downloaded >= total ->
                            stringResource(R.string.market_and_downloads_download_complete_processing)
                        else -> estimatingLabel
                    }
                    Text(
                        stringResource(R.string.market_and_downloads_eta_label, etaText),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                DownloadCheckLine(
                    stringResource(R.string.market_and_downloads_integrity_check),
                    state.downloadIntegrityStatus,
                    state.downloadIntegrityMessage
                )
                DownloadCheckLine(
                    stringResource(R.string.market_and_downloads_execution_check),
                    state.downloadExecutionStatus,
                    state.downloadExecutionMessage
                )
                if (state.downloadStatus == DownloadStatus.FAILED) {
                    state.statusMessage?.let { message ->
                        Text(message, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            if (state.downloadStatus == DownloadStatus.FAILED || state.downloadStatus == DownloadStatus.PAUSED) {
                McaButton(style = McaButtonStyle.Text, onClick = onResumeDownloads) {
                    Text(if (state.downloadStatus == DownloadStatus.FAILED) retryLabel else continueLabel)
                }
            } else if (state.downloadStatus == DownloadStatus.DONE && !state.isBusy) {
                McaButton(style = McaButtonStyle.Text, onClick = onOpenLocalModels) {
                    Text(stringResource(R.string.market_and_downloads_view_local_models))
                }
            }
        },
        dismissButton = {
            McaButton(style = McaButtonStyle.Text, onClick = {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(
                    ClipData.newPlainText(diagnosticsClipLabel, downloadDiagnostics(state, diagnosticsLabels))
                )
            }) {
                // 行内图标统一 18dp，16dp 是全模块孤例
                Icon(McaIcons.ContentCopy, contentDescription = null, modifier = Modifier.size(McaIconSize.S))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.market_and_downloads_copy_diagnostics))
            }
            McaButton(style = McaButtonStyle.Text, onClick = onDismiss) {
                Text(stringResource(R.string.market_and_downloads_close))
            }
        }
    )
}

/**
 * 剪贴板诊断文本用到的固定文案。
 *
 * downloadDiagnostics 是纯函数，且只能从 dismissButton 的 onClick 事件回调里调用，两条路径都不是
 * composable 作用域，所以文案由 DownloadDetailsDialog 在 composable 顶层解析后传进来。
 */
private class DownloadDiagnosticsLabels(
    val task: String,
    val file: String,
    val status: String,
    val phase: String,
    val failureSource: String,
    val progress: String,
    val speed: String,
    val eta: String,
    val etaSeconds: String,
    val integrity: String,
    val execution: String,
    val note: String,
    val unknown: String
)

private fun downloadDiagnostics(state: ModelHubUiState, labels: DownloadDiagnosticsLabels): String = buildString {
    appendLine(labels.task.format(state.downloadTaskId ?: labels.unknown))
    appendLine(labels.file.format(state.downloadFileName ?: labels.unknown))
    appendLine(labels.status.format((state.downloadStatus ?: "UNKNOWN").toString()))
    appendLine(labels.phase.format((state.downloadPhase ?: "UNKNOWN").toString()))
    state.downloadFailureSource?.let { appendLine(labels.failureSource.format(it.toString())) }
    appendLine(labels.progress.format(state.downloadedBytes, state.downloadTotalBytes))
    appendLine(labels.speed.format(state.downloadSpeedBytesPerSecond))
    appendLine(
        labels.eta.format(
            state.downloadRemainingSeconds?.let { labels.etaSeconds.format(it) } ?: labels.unknown
        )
    )
    appendLine(labels.integrity.format(state.downloadIntegrityStatus, state.downloadIntegrityMessage.orEmpty()))
    appendLine(labels.execution.format(state.downloadExecutionStatus, state.downloadExecutionMessage.orEmpty()))
    state.statusMessage?.let { appendLine(labels.note.format(it)) }
}

@Composable
private fun DownloadCheckLine(title: String, status: String, message: String?) {
    val normalized = status.uppercase()
    // Missing acceptance/metadata alone is internal state, not a user warning.
    if (normalized == "EXPERIMENTAL" && message.isNullOrBlank()) return
    // 状态键是英文常量（PASSED / FAILED / ...），不是中文判据；这里只把键映射到资源 id。
    val labelRes = when (normalized) {
        "PASSED" -> R.string.market_and_downloads_check_passed
        "PREFLIGHT_PASSED" -> R.string.market_and_downloads_check_preflight_passed
        "FAILED" -> R.string.market_and_downloads_failed
        "PENDING" -> R.string.market_and_downloads_check_pending
        "RUNNING" -> R.string.market_and_downloads_check_running
        "EXPERIMENTAL" -> R.string.market_and_downloads_check_experimental
        "NOT_APPLICABLE" -> R.string.market_and_downloads_check_not_applicable
        else -> R.string.market_and_downloads_check_unknown
    }
    val label = stringResource(labelRes)
    val color = when (normalized) {
        "FAILED" -> MaterialTheme.colorScheme.error
        "PASSED", "PREFLIGHT_PASSED" -> MaterialTheme.colorScheme.primary
        "EXPERIMENTAL" -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val detail = message?.takeIf { it.isNotBlank() }
    val lineText = if (detail == null) {
        stringResource(R.string.market_and_downloads_check_line, title, label)
    } else {
        stringResource(R.string.market_and_downloads_check_line_with_message, title, label, detail)
    }
    Text(
        lineText,
        style = MaterialTheme.typography.labelSmall,
        color = color,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
private fun HubModelCard(
    model: ModelScopeHubModel,
    enabled: Boolean,
    onShowFiles: () -> Unit,
    onOpenPage: () -> Unit
) {
    CardBox {
        Text(shortName(model.displayName), fontWeight = FontWeight.Bold)
        val licenseLabel = model.license ?: stringResource(R.string.market_and_downloads_unknown_license)
        Text(
            stringResource(
                R.string.market_and_downloads_hub_model_stats,
                formatBytes(model.fileSizeBytes),
                model.downloads,
                model.likes,
                licenseLabel
            ),
            style = MaterialTheme.typography.bodySmall
        )
        val tags = remember(model.tags) {
            model.tags.filter {
                it.contains("gguf", ignoreCase = true) ||
                    it.contains("mnn", ignoreCase = true) ||
                    it.startsWith("task:")
            }.take(3)
        }
        if (tags.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                tags.forEach { tag -> StaticStatusTag(tag.substringAfter(':')) }
            }
        }
        if (model.private || model.gated) {
            Text(
                stringResource(R.string.market_and_downloads_model_gated_notice),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            McaButton(style = McaButtonStyle.Primary, onClick = onShowFiles, enabled = enabled, modifier = Modifier.weight(1f), shape = RoundedCornerShape(999.dp)) {
                Text(stringResource(R.string.market_and_downloads_open_files))
            }
            McaButton(style = McaButtonStyle.Outlined, onClick = onOpenPage, modifier = Modifier.weight(1f), shape = RoundedCornerShape(999.dp)) {
                Text(stringResource(R.string.market_and_downloads_open_page))
            }
        }
    }
}

// Preserve chip-equivalent density without exposing click semantics.
@Composable
private fun StaticStatusTag(text: String) {
    Surface(
        modifier = Modifier.heightIn(min = 32.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(8.dp)
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun RemoteFileCard(file: RemoteModelFile, enabled: Boolean, onDownload: () -> Unit) {
    val kind = file.fileKind()
    val isProjector = kind == RemoteModelFileKind.PROJECTOR
    val isLiteRtLm = file.isLiteRtLmModelCandidate()
    val isDownloadableModel =
        file.isChatModelCandidate() || file.isVisionModelCandidate() || file.isImageModelCandidate() || isProjector
    // file.kindLabel() 的中文标签定义在 :core:download（本分片不可改），这里只引用，不重复映射。
    val sizeText = file.sizeBytes?.let(::formatBytes) ?: stringResource(R.string.market_and_downloads_unknown_size)
    CardBox {
        Text(shortName(file.name), fontWeight = FontWeight.Bold)
        Text("${file.kindLabel()} · $sizeText", style = MaterialTheme.typography.bodySmall)
        Text(
            stringResource(R.string.market_and_downloads_file_source, file.provider.label),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (!isDownloadableModel) {
            Text(
                stringResource(R.string.market_and_downloads_auxiliary_file_notice),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        } else if (isProjector) {
            Text(
                stringResource(R.string.market_and_downloads_projector_notice),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else if (isLiteRtLm) {
            Text(
                stringResource(R.string.market_and_downloads_litertlm_notice),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        McaButton(style = McaButtonStyle.Primary, onClick = onDownload, enabled = enabled && isDownloadableModel, shape = RoundedCornerShape(999.dp)) {
            Icon(McaIcons.Download, contentDescription = null, modifier = Modifier.size(McaIconSize.S))
            Spacer(Modifier.width(6.dp))
            Text(
                when {
                    isProjector -> stringResource(R.string.market_and_downloads_download_and_bind)
                    isDownloadableModel -> stringResource(R.string.market_and_downloads_download_to_device)
                    else -> stringResource(R.string.market_and_downloads_auxiliary_file_action)
                }
            )
        }
    }
}

private fun formatDownloadRate(bytesPerSecond: Long): String = when {
    bytesPerSecond >= 1024L * 1024L * 1024L -> "%.2f GB/s".format(bytesPerSecond / (1024.0 * 1024.0 * 1024.0))
    bytesPerSecond >= 1024L * 1024L -> "%.2f MB/s".format(bytesPerSecond / (1024.0 * 1024.0))
    bytesPerSecond >= 1024L -> "%.1f KB/s".format(bytesPerSecond / 1024.0)
    else -> "${bytesPerSecond.coerceAtLeast(0L)} B/s"
}

private fun formatDuration(
    seconds: Long,
    hoursMinutes: String,
    minutesSeconds: String,
    secondsOnly: String
): String {
    val safe = seconds.coerceAtLeast(0L)
    val minutes = safe / 60
    val remainSeconds = safe % 60
    val hours = minutes / 60
    val remainMinutes = minutes % 60
    return when {
        hours > 0 -> hoursMinutes.format(hours, remainMinutes)
        minutes > 0 -> minutesSeconds.format(minutes, remainSeconds)
        else -> secondsOnly.format(remainSeconds)
    }
}

@Composable
private fun DownloadStatus?.downloadStatusLabel(): String = when (this) {
    DownloadStatus.QUEUED -> stringResource(R.string.market_and_downloads_status_queued)
    DownloadStatus.RUNNING -> stringResource(R.string.market_and_downloads_downloading)
    DownloadStatus.PAUSED -> stringResource(R.string.market_and_downloads_paused)
    DownloadStatus.FAILED -> stringResource(R.string.market_and_downloads_status_failed_retry_hint)
    DownloadStatus.DONE -> stringResource(R.string.market_and_downloads_status_done_imported)
    null -> stringResource(R.string.market_and_downloads_status_preparing)
}
