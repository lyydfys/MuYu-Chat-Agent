@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.muyuchat.feature.modelhub

import com.muyuchat.core.designsystem.*

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muyuchat.core.download.DownloadStatus
import com.muyuchat.core.download.ModelScopeHubModel
import com.muyuchat.core.download.ModelScopeRecommendedModel
import com.muyuchat.core.download.RemoteModelFile
import com.muyuchat.core.modelstore.ModelManifest
import com.muyuchat.core.designsystem.McaMotion
import com.muyuchat.core.designsystem.McaIconButton
import com.muyuchat.core.designsystem.SmoothRightToLeftPage
import com.muyuchat.core.designsystem.mcaPressScale
import com.muyuchat.core.designsystem.rememberEnterVisibility
import com.muyuchat.core.designsystem.rememberMcaHaptics
import com.muyuchat.core.designsystem.McaIconSize

// 分页标识只保存字符串资源 id：枚举构造是普通 Kotlin 代码，不能调用 stringResource，
// 标签文案在 ModelHubTab 这个可组合作用域里解析。
private enum class ModelHubSection(@StringRes val titleRes: Int) {
    LOCAL(R.string.model_hub_screen_tab_local),
    CLOUD(R.string.model_hub_screen_tab_cloud),
    RECOMMENDED(R.string.model_hub_screen_tab_recommended),
    MARKET(R.string.model_hub_screen_tab_market),
    FILES(R.string.model_hub_screen_tab_files)
}

internal data class ModelHubHeaderPresentation(
    val downloadSummary: ModelHubUiState?,
    val downloadSummaryKey: String?,
    val canDismissDownloadSummary: Boolean,
    val statusMessage: String?,
    val statusIsError: Boolean
)

/**
 * Severity of the hub status line, published by the flow that produced the sentence.
 *
 * Status copy is localized, so severity is never inferred from the words: the same failure reads
 * "下载失败…" in Chinese and "Download failed…" in English. Producers publish this value together
 * with the sentence they wrote and consumers switch on it.
 */
internal enum class ModelHubStatusKind { NEUTRAL, SUCCESS, ERROR }

/**
 * One published status line: [message] is the sentence the producing flow wrote, [kind] is the
 * severity of the event behind it.
 *
 * [kind] applies only while [message] is still the sentence on screen. Comparing the two is not a
 * text heuristic: the sentence is treated as an opaque identity token, so a later unrelated status
 * can never inherit the severity of an older one.
 */
internal data class ModelHubStatus(val kind: ModelHubStatusKind, val message: String)

/** Status copy plus its severity, derived once per status value instead of per recomposition. */
internal data class ModelHubStatusPresentation(
    val message: String?,
    val kind: ModelHubStatusKind
)

/**
 * The severity the producing flow published for [ModelHubUiState.statusMessage], or null when that
 * flow published nothing.
 *
 * The cloud configuration flow publishes [CloudApiUiState.editorStatus] atomically with the sentence
 * it writes, and the hub header renders that same sentence, so the header reuses the published kind
 * instead of guessing from the copy. Flows that still write a bare sentence (download, import and
 * model-load failures) have to publish the same pair; until they do, their line renders as
 * [ModelHubStatusKind.NEUTRAL] instead of being classified by words that change with the UI
 * language.
 */
internal fun publishedModelHubStatus(state: ModelHubUiState): ModelHubStatus? =
    state.cloudApi.editorStatus?.let { status ->
        ModelHubStatus(
            kind = when (status.kind) {
                CloudEditorStatusKind.NEUTRAL -> ModelHubStatusKind.NEUTRAL
                CloudEditorStatusKind.SUCCESS -> ModelHubStatusKind.SUCCESS
                CloudEditorStatusKind.ERROR -> ModelHubStatusKind.ERROR
            },
            message = status.message
        )
    }

/**
 * Derives the model-hub header presentation without changing the authoritative download state.
 *
 * The download summary deliberately clears [ModelHubUiState.statusMessage] in its display copy:
 * a later status/error belongs in its own card and must stay visible even while the completed or
 * failed download summary remains on screen. Dismissing a completed summary only suppresses that
 * local presentation for the current task key; it never rewrites [DownloadStatus] or download
 * identity/progress.
 */
internal fun modelHubHeaderPresentation(
    state: ModelHubUiState,
    dismissedCompletedDownloadKey: String? = null,
    // W9: callers that recompose on every download tick pass a cached status presentation so the
    // trim/publication match below runs once per status value instead of per frame.
    statusPresentation: ModelHubStatusPresentation = modelHubStatusPresentation(
        message = state.statusMessage,
        publishedStatus = publishedModelHubStatus(state)
    )
): ModelHubHeaderPresentation {
    val downloadKey = state.downloadTaskId ?: state.downloadFileName
    val downloadCompleted = state.downloadStatus == DownloadStatus.DONE
    val summaryDismissed = downloadCompleted &&
        downloadKey != null &&
        downloadKey == dismissedCompletedDownloadKey
    val showDownloadSummary = state.downloadFileName != null && !summaryDismissed

    return ModelHubHeaderPresentation(
        downloadSummary = if (showDownloadSummary) {
            state.copy(statusMessage = null)
        } else {
            null
        },
        downloadSummaryKey = downloadKey,
        canDismissDownloadSummary = showDownloadSummary && downloadCompleted && downloadKey != null,
        statusMessage = statusPresentation.message,
        statusIsError = statusPresentation.kind == ModelHubStatusKind.ERROR
    )
}

/**
 * Projects a status sentence plus the severity the producing flow published for it.
 *
 * [publishedStatus] is the producer's structured signal, and it is applied only while it still
 * describes [message]; a missing or stale publication renders as [ModelHubStatusKind.NEUTRAL].
 * Nothing here inspects the sentence itself — its words are localized copy, so matching them would
 * work in exactly one UI language.
 */
internal fun modelHubStatusPresentation(
    message: String?,
    publishedStatus: ModelHubStatus? = null
): ModelHubStatusPresentation {
    val visibleMessage = message?.trim()?.takeIf { it.isNotEmpty() }
    val publishedKind = publishedStatus
        ?.takeIf { visibleMessage != null && it.message.trim() == visibleMessage }
        ?.kind
    return ModelHubStatusPresentation(
        message = visibleMessage,
        kind = publishedKind ?: ModelHubStatusKind.NEUTRAL
    )
}

/**
 * Language-independent code the cloud editor compares against when it maps a failed model listing
 * to its localized "not wired" copy (`CloudModelEditorPage` in CloudModelsSection.kt).
 *
 * The two default callbacks below only serve preview/test hosts, but the failure still travels to
 * the editor through `Result.failure(Throwable.message)`. That boundary carries a wire code, never a
 * translated sentence: a Chinese reason would no longer match the editor's code and every UI
 * language would show the wrong copy.
 */
private const val MODEL_HUB_CLOUD_FETCH_NOT_WIRED_CODE = "cloud-model-fetch-not-wired"

@Composable
fun ModelHubScreen(
    startInRecommended: Boolean = false,
    state: ModelHubUiState,
    onImportClick: () -> Unit,
    onRepoInputChange: (String) -> Unit,
    onFetchRemoteFiles: () -> Unit,
    onHubQueryChange: (String) -> Unit,
    onSearchHubModels: (Boolean) -> Unit,
    onFetchHubModelFiles: (ModelScopeHubModel) -> Unit,
    onShowRecommendedFiles: (ModelScopeRecommendedModel) -> Unit,
    onDownloadRecommended: (ModelScopeRecommendedModel) -> Unit,
    onDownloadRecommendedVariant: (ModelScopeRecommendedModel, String) -> Unit = { model, _ ->
        onDownloadRecommended(model)
    },
    onOpenModelPage: (String) -> Unit,
    onOpenInAppPage: (String) -> Unit = onOpenModelPage,
    onOpenLocalModel: (String) -> Unit = {},
    onVerifyLocalModel: (String) -> Unit = {},
    onDownload: (RemoteModelFile) -> Unit,
    onLoad: (ModelManifest) -> Unit,
    onUnload: (ModelManifest) -> Unit,
    onVerify: (ModelManifest) -> Unit,
    onDelete: (ModelManifest) -> Unit,
    onAttachVisionProjector: (ModelManifest) -> Unit,
    onImportLocalImageModel: () -> Unit,
    onSelectLocalImageModel: (String) -> Unit,
    onVerifyLocalImageModel: (String) -> Unit,
    onDeleteLocalImageModel: (String) -> Unit,
    onRemoveLocalImageModelRecord: (String) -> Unit = {},
    onCloudEnabledChange: (Boolean) -> Unit,
    onBeginAddCloudModel: (String) -> Unit,
    onEditCloudModel: (String) -> Unit,
    onCloudProviderPreset: (String) -> Unit,
    onCloudFormatChange: (String) -> Unit,
    onCloudBaseUrlChange: (String) -> Unit,
    onCloudApiKeyChange: (String) -> Unit,
    onCloudChatModelChange: (String) -> Unit,
    onCloudSupportsVisionChange: (Boolean) -> Unit,
    onCloudSupportsToolsChange: (Boolean) -> Unit = {},
    onCloudResponsesReasoningChange: (Boolean) -> Unit = {},
    onCloudStreamingChange: (Boolean) -> Unit = {},
    onCloudImageFormatChange: (String) -> Unit,
    onCloudImageModelChange: (String) -> Unit,
    onCloudImageSizeChange: (String) -> Unit,
    onCloudImageEndpointPathChange: (String) -> Unit,
    onCloudDisplayNameChange: (String) -> Unit,
    onSaveCloudChatModel: () -> Unit,
    onSaveCloudImageModel: () -> Unit,
    onTestCloudApi: () -> Unit,
    // 未接入时抛稳定 wire code（默认参数值不是 composable 作用域，不能在这里取资源）。
    onFetchCloudModels: suspend () -> Result<List<String>> = {
        Result.failure(UnsupportedOperationException(MODEL_HUB_CLOUD_FETCH_NOT_WIRED_CODE))
    },
    onFetchCloudImageModels: suspend () -> Result<List<String>> = {
        Result.failure(UnsupportedOperationException(MODEL_HUB_CLOUD_FETCH_NOT_WIRED_CODE))
    },
    onSelectCloudChat: (String) -> Unit,
    onSelectCloudImage: (String) -> Unit,
    onDeleteCloudModel: (String) -> Unit,
    onRefreshLocal: () -> Unit,
    onBack: () -> Unit,
    onPauseDownloads: () -> Unit = {},
    onResumeDownloads: () -> Unit = {},
    onPauseImport: (String) -> Unit = {},
    onResumeImport: (String) -> Unit = {},
    onCancelBusyOperation: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val haptics = rememberMcaHaptics()
    var section by rememberSaveable(startInRecommended) {
        mutableStateOf(if (startInRecommended) ModelHubSection.RECOMMENDED else ModelHubSection.LOCAL)
    }
    var cloudEditorKind by rememberSaveable { mutableStateOf<String?>(null) }

    McaSoftGlassPageScope {
        Box(
            modifier = modifier
                .fillMaxSize()
                .mcaSoftGlassPageCanvas()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                ModelHubHeader(
                    state = state,
                    selected = section,
                    onSection = {
                        if (section != it) haptics.tick()
                        section = it
                    },
                    onBack = onBack,
                    onRefreshLocal = onRefreshLocal,
                    onPauseDownloads = onPauseDownloads,
                    onResumeDownloads = onResumeDownloads,
                    onCancelBusyOperation = onCancelBusyOperation
                )

                if (startInRecommended && section == ModelHubSection.RECOMMENDED) {
                    Text(
                        stringResource(R.string.model_hub_screen_recommended_notice),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                AnimatedContent(
                    targetState = section,
                    transitionSpec = {
                        fadeIn(McaMotion.fade(150)) togetherWith fadeOut(McaMotion.fade(100))
                    },
                    label = "modelHubSectionContent",
                    modifier = Modifier.weight(1f)
                ) { targetSection ->
                    when (targetSection) {
                        ModelHubSection.LOCAL -> LocalModelsSection(
                            state = state,
                            onImportClick = onImportClick,
                            onPauseImport = onPauseImport,
                            onResumeImport = onResumeImport,
                            onLoad = onLoad,
                            onUnload = onUnload,
                            onVerify = onVerify,
                            onDelete = onDelete,
                            onAttachVisionProjector = onAttachVisionProjector,
                            onImportLocalImageModel = onImportLocalImageModel,
                            onSelectLocalImageModel = onSelectLocalImageModel,
                            onVerifyLocalImageModel = onVerifyLocalImageModel,
                            onDeleteLocalImageModel = onDeleteLocalImageModel,
                            onRemoveLocalImageModelRecord = onRemoveLocalImageModelRecord,
                            onRefreshLocal = onRefreshLocal,
                            modifier = Modifier.fillMaxSize()
                        )
                        ModelHubSection.CLOUD -> CloudModelsSection(
                            state = state,
                            onBeginAddCloudModel = { kind ->
                                onBeginAddCloudModel(kind)
                                cloudEditorKind = kind
                            },
                            onEditCloudModel = { modelId ->
                                onEditCloudModel(modelId)
                                cloudEditorKind = state.cloudApi.connectedModels.firstOrNull { it.id == modelId }?.kind ?: "CHAT"
                            },
                            onSelectCloudChat = onSelectCloudChat,
                            onSelectCloudImage = onSelectCloudImage,
                            onDeleteCloudModel = onDeleteCloudModel,
                            modifier = Modifier.fillMaxSize()
                        )
                        ModelHubSection.RECOMMENDED -> RecommendedModelsSection(
                            state = state,
                            onShowFiles = { model ->
                                section = ModelHubSection.FILES
                                onShowRecommendedFiles(model)
                            },
                            onDownload = onDownloadRecommended,
                            onDownloadVariant = onDownloadRecommendedVariant,
                            onOpenPage = onOpenModelPage,
                            onOpenInAppPage = onOpenInAppPage,
                            onOpenLocalModel = { modelId ->
                                section = ModelHubSection.LOCAL
                                onOpenLocalModel(modelId)
                            },
                            onVerifyLocalModel = onVerifyLocalModel,
                            onImportLocalImageModel = onImportLocalImageModel,
                            onLoadLocalChatModel = { model ->
                                section = ModelHubSection.LOCAL
                                onLoad(model)
                            },
                            onVerifyLocalChatModel = onVerify,
                            onBrowseCommunityRepository = { repoUrl ->
                                onRepoInputChange(repoUrl)
                                section = ModelHubSection.FILES
                                onFetchRemoteFiles()
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                        ModelHubSection.MARKET -> MarketSection(
                            state = state,
                            onHubQueryChange = onHubQueryChange,
                            onSearchHubModels = onSearchHubModels,
                            onShowFiles = { model ->
                                section = ModelHubSection.FILES
                                onFetchHubModelFiles(model)
                            },
                            onOpenPage = onOpenModelPage,
                            modifier = Modifier.fillMaxSize()
                        )
                        ModelHubSection.FILES -> RemoteFilesSection(
                            state = state,
                            onImportClick = onImportClick,
                            onPauseImport = onPauseImport,
                            onResumeImport = onResumeImport,
                            onRepoInputChange = onRepoInputChange,
                            onFetchRemoteFiles = onFetchRemoteFiles,
                            onDownload = onDownload,
                            onOpenPage = onOpenModelPage,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }

            SmoothRightToLeftPage(
                visible = cloudEditorKind != null,
                onDismiss = { cloudEditorKind = null }
            ) { pageModifier, closePage ->
                CloudModelEditorPage(
                    kind = cloudEditorKind ?: "CHAT",
                    cloud = state.cloudApi,
                    enabled = !state.isBusy,
                    statusMessage = state.statusMessage,
                    onBack = closePage,
                    onEnabledChange = onCloudEnabledChange,
                    onFormatChange = onCloudFormatChange,
                    onImageFormatChange = onCloudImageFormatChange,
                    onBaseUrlChange = onCloudBaseUrlChange,
                    onApiKeyChange = onCloudApiKeyChange,
                    onChatModelChange = onCloudChatModelChange,
                    onSupportsVisionChange = onCloudSupportsVisionChange,
                    onSupportsToolsChange = onCloudSupportsToolsChange,
                    onResponsesReasoningChange = onCloudResponsesReasoningChange,
                    onStreamingChange = onCloudStreamingChange,
                    onImageModelChange = onCloudImageModelChange,
                    onImageSizeChange = onCloudImageSizeChange,
                    onImageEndpointPathChange = onCloudImageEndpointPathChange,
                    onDisplayNameChange = onCloudDisplayNameChange,
                    onSaveChat = {
                        onSaveCloudChatModel()
                        closePage()
                    },
                    onSaveImage = {
                        onSaveCloudImageModel()
                        closePage()
                    },
                    onTest = onTestCloudApi,
                    onFetchModels = onFetchCloudModels,
                    onFetchImageModels = onFetchCloudImageModels,
                    modifier = pageModifier
                )
            }
        }
    }
}

@Composable
private fun ModelHubHeader(
    state: ModelHubUiState,
    selected: ModelHubSection,
    onSection: (ModelHubSection) -> Unit,
    onBack: () -> Unit,
    onRefreshLocal: () -> Unit,
    onPauseDownloads: () -> Unit,
    onResumeDownloads: () -> Unit,
    onCancelBusyOperation: (() -> Unit)? = null
) {
    Column(
        modifier = Modifier.animateContentSize(McaMotion.sizeChangePx),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 2.0x 大字号下给标题列限宽，副标题省略而不是把右侧刷新/图标挤出屏幕
            Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                McaIconButton(
                    onClick = onBack,
                    contentDescription = stringResource(R.string.model_hub_screen_back_to_chat),
                    glyphSize = McaIconSize.L,
                    tint = LocalContentColor.current
                ) {
                    Icon(McaIcons.Close, contentDescription = null, modifier = Modifier.size(McaIconSize.L))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.model_hub_screen_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        stringResource(R.string.model_hub_screen_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                McaIconButton(
                    onClick = onRefreshLocal,
                    enabled = !state.isBusy,
                    contentDescription = stringResource(R.string.model_hub_screen_refresh_local),
                    glyphSize = McaIconSize.L,
                    tint = LocalContentColor.current
                ) {
                    Icon(McaIcons.Refresh, contentDescription = null, modifier = Modifier.size(McaIconSize.L))
                }
                McaIconPlate(
                    size = McaPlateSize.Medium,
                    shape = McaShape.Badge,
                    selected = true
                ) {
                    Icon(
                        McaIcons.Folder,
                        contentDescription = null,
                        // 容器配对前景色：primary 在暗色 primaryContainer 上仅约 2.1:1，非文本图标也不足 3:1
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(McaIconSize.S)
                    )
                }
            }
        }

        var dismissedCompletedDownloadKey by rememberSaveable { mutableStateOf<String?>(null) }
        // The severity rides on the published status, so the cache key covers the sentence and the
        // publication together; a newer publication for the same sentence must still re-derive.
        val statusPresentation = remember(state.statusMessage, state.cloudApi.editorStatus) {
            modelHubStatusPresentation(
                message = state.statusMessage,
                publishedStatus = publishedModelHubStatus(state)
            )
        }
        val presentation = modelHubHeaderPresentation(
            state = state,
            dismissedCompletedDownloadKey = dismissedCompletedDownloadKey,
            statusPresentation = statusPresentation
        )

        presentation.downloadSummary?.let { summary ->
            var downloadDetailsOpen by rememberSaveable(
                summary.downloadTaskId ?: summary.downloadFileName ?: "download-task"
            ) {
                mutableStateOf(false)
            }
            AnimatedVisibility(
                visibleState = rememberEnterVisibility(true),
                enter = fadeIn(animationSpec = McaMotion.fade(180))
            ) {
                DownloadProgressPanel(
                    state = summary,
                    onShowDetails = { downloadDetailsOpen = true },
                    onPauseDownloads = onPauseDownloads,
                    onResumeDownloads = onResumeDownloads
                )
            }
            if (presentation.canDismissDownloadSummary) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    McaButton(style = McaButtonStyle.Text,
                        onClick = {
                            presentation.downloadSummaryKey?.let { dismissedCompletedDownloadKey = it }
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        Text(
                            stringResource(R.string.model_hub_screen_collapse_download_summary),
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
            }
            if (downloadDetailsOpen) {
                DownloadDetailsDialog(
                    state = summary,
                    onDismiss = { downloadDetailsOpen = false },
                    onOpenLocalModels = {
                        downloadDetailsOpen = false
                        onSection(ModelHubSection.LOCAL)
                    },
                    onResumeDownloads = onResumeDownloads
                )
            }
        }
        presentation.statusMessage?.let { message ->
            StatusMessageCard(message = message, isError = presentation.statusIsError)
        }
        if (presentation.downloadSummary == null && state.isBusy) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            if (onCancelBusyOperation != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    McaButton(
                        style = McaButtonStyle.Text,
                        onClick = onCancelBusyOperation,
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        Text(
                            stringResource(R.string.model_hub_screen_cancel_busy_operation),
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
            }
        }

        ModelHubSegmentedTabs(selected = selected, onSection = onSection)
    }
}

@Composable
private fun ModelHubSegmentedTabs(
    selected: ModelHubSection,
    onSection: (ModelHubSection) -> Unit
) {
    val softGlass = LocalMcaSoftGlassTheme.current
    val isDark = LocalMcaDarkTheme.current
    val compactForLargeText = LocalDensity.current.fontScale >= 1.5f
    val trackShape = if (softGlass && !compactForLargeText) McaShape.Capsule else RoundedCornerShape(16.dp)
    val trackBorder = if (softGlass) {
        BorderStroke(
            0.75.dp,
            if (isDark) MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.30f)
            else Color.White.copy(alpha = 0.84f)
        )
    } else {
        McaHairline.stroke()
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .mcaSoftGlass(trackShape, McaSoftGlassTier.Regular, sampleBackdrop = false),
        color = if (softGlass) {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (isDark) 0.42f else 0.50f)
        } else {
            MaterialTheme.colorScheme.surface
        },
        shape = trackShape,
        border = trackBorder
    ) {
        if (compactForLargeText) {
            // Five equal segments cannot hold 2.0x labels; wrap them instead of clipping the last
            // one, the same adaptation the settings tabs use.
            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                ModelHubSection.entries.forEach { item ->
                    ModelHubTab(
                        item = item,
                        active = selected == item,
                        onSection = onSection
                    )
                }
            }
        } else {
            Row(modifier = Modifier.fillMaxWidth().padding(3.dp)) {
                ModelHubSection.entries.forEach { item ->
                    ModelHubTab(
                        item = item,
                        active = selected == item,
                        onSection = onSection,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun ModelHubTab(
    item: ModelHubSection,
    active: Boolean,
    onSection: (ModelHubSection) -> Unit,
    modifier: Modifier = Modifier
) {
    val softGlass = LocalMcaSoftGlassTheme.current
    val isDark = LocalMcaDarkTheme.current
    val interactionSource = remember { MutableInteractionSource() }
    val tabShape = if (softGlass) McaShape.Capsule else RoundedCornerShape(12.dp)
    val tabContainerColor by animateColorAsState(
        targetValue = when {
            active && softGlass -> if (isDark) {
                MaterialTheme.colorScheme.surfaceContainerHigh
            } else {
                MaterialTheme.colorScheme.surfaceBright.copy(alpha = 0.94f)
            }
            active -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
            else -> Color.Transparent
        },
        animationSpec = McaColorMotion.state,
        label = "modelHubTabContainerColor"
    )
    val tabContentColor by animateColorAsState(
        targetValue = when {
            active && softGlass -> MaterialTheme.colorScheme.primary
            active -> MaterialTheme.colorScheme.onPrimaryContainer
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = McaColorMotion.state,
        label = "modelHubTabContentColor"
    )
    val activeBorder = when {
        !active -> null
        softGlass -> BorderStroke(
            0.75.dp,
            if (isDark) MaterialTheme.colorScheme.primary.copy(alpha = 0.34f)
            else MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
        )
        else -> BorderStroke(McaHairline.Width, McaHairline.selected(MaterialTheme.colorScheme.primary))
    }
    Surface(
        onClick = { onSection(item) },
        modifier = modifier
            .heightIn(min = 48.dp)
            .semantics {
                role = Role.Tab
                selected = active
            }
            .mcaPressScale(interactionSource)
            .then(
                if (active) {
                    Modifier.mcaSoftGlass(tabShape, McaSoftGlassTier.Pill, sampleBackdrop = false)
                } else {
                    Modifier
                }
            ),
        interactionSource = interactionSource,
        color = tabContainerColor,
        border = activeBorder,
        shape = tabShape
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
        ) {
            Text(
                stringResource(item.titleRes),
                textAlign = TextAlign.Center,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                // onPrimaryContainer reads 5.95:1 light / 6.30:1 dark on this container;
                // primary only reached 4.12 / 3.43.
                color = tabContentColor
            )
        }
    }
}
