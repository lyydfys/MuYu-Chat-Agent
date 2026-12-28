package com.muyuchat.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.muyuchat.core.designsystem.LocalMcaDarkTheme
import com.muyuchat.core.designsystem.LocalMcaSoftGlassTheme
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaIconSize
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaMotion
import com.muyuchat.core.designsystem.McaShape
import com.muyuchat.core.designsystem.McaSoftGlassTier
import com.muyuchat.core.designsystem.mcaSoftGlass
import com.muyuchat.core.designsystem.mcaTopScrollEdgeFade

private enum class ImageGalleryStudioTab { CREATE, LIBRARY, TOOLS }

// P9/S28：统一手机优先的单栏 Studio 标签页架构（「创作 | 图库 | 工具」），
// 宽屏设备居中限宽至 720dp，与底部浮动输入框保持一致的视觉秩序，不再拆分平板双栏。
@Composable
// P9/S28: private→internal（跨文件被 ImagesWorkspaceScreen 引用）
internal fun ImageGalleryHome(
    offlineTranslationStatus: String,
    offlineTranslationInstalled: Boolean,
    offlineTranslationInstalling: Boolean,
    offlineTranslationDownloading: Boolean,
    offlineTranslationDownloadProgress: Float?,
    onDownloadOfflineTranslation: () -> Unit,
    onCancelOfflineTranslationDownload: () -> Unit,
    revealParameters: Int,
    returnToCreateSignal: Int = 0,
    images: List<ImageAssetUiItem>,
    totalImageCount: Int,
    libraryQuery: String,
    favoritesOnly: Boolean,
    selectedLibraryModelId: String?,
    selectedLibraryTaskMode: String?,
    selectedLibraryOperation: String?,
    selectedLibraryDateRange: ImageLibraryDateRange?,
    selectedLibraryDateStartUtcMillis: Long?,
    selectedLibraryDateEndUtcMillis: Long?,
    selectedLibraryDimensionsKey: String?,
    selectedLibraryScheduler: String?,
    selectedLibraryRuntime: String?,
    selectedLibraryDevice: String?,
    newestFirst: Boolean,
    libraryModels: List<Pair<String, String>>,
    libraryTaskModes: List<String>,
    libraryOperations: List<String>,
    libraryDimensions: List<ImageLibraryDimensions>,
    librarySchedulers: List<String>,
    libraryRuntimes: List<String>,
    libraryDevices: List<String>,
    selectionMode: Boolean,
    selectedImageIds: Set<String>,
    batchSaving: Boolean,
    imageModels: List<ChatModelChoice>,
    imageModelsLoading: Boolean,
    imageModelSwitchEnabled: Boolean,
    selectedImageModelId: String?,
    selectedImageModelName: String?,
    selectedImageModelIsCloud: Boolean,
    supportedTaskModes: Set<ImageGenerationUiTaskMode>,
    supportsNegativePrompt: Boolean,
    supportsClipSkip: Boolean,
    supportsVaeTiling: Boolean,
    supportsTextualInversion: Boolean,
    supportsUltraFix: Boolean,
    supportsLora: Boolean,
    supportsLivePreview: Boolean,
    loras: List<ImageLoraUiItem>,
    selectedLoras: List<ImageGenerationUiLoraDraft>,
    loraRestoreWarning: String?,
    onAcceptLoraRestore: () -> Unit,
    loraImporting: Boolean,
    loraMessage: String,
    loraMessageKind: ImageAdapterNoticeKind,
    textualInversions: List<ImageTextualInversionUiItem>,
    selectedTextualInversionIds: List<String>,
    textualInversionImporting: Boolean,
    textualInversionMessage: String,
    textualInversionMessageKind: ImageAdapterNoticeKind,
    batchCount: Int,
    maxBatchCount: Int,
    taskMode: ImageGenerationUiTaskMode,
    inputImageUri: String?,
    inputImageWidth: Int,
    inputImageHeight: Int,
    maskImageUri: String?,
    controlImageUri: String?,
    referenceImageUris: List<String> = emptyList(),
    increaseRefIndex: Boolean = false,
    useConvRotWeight: Boolean? = null,
    inputRestoreWarning: String?,
    strengthText: String,
    controlStrengthText: String,
    negativePrompt: String,
    disableModelNegativePrompt: Boolean,
    clipSkipText: String,
    vaeTilingEnabled: Boolean,
    ultraFixEnabled: Boolean,
    ultraFixStrengthText: String,
    ultraFixInversionStepsText: String,
    ultraFixRefinementStepsText: String,
    ultraFixTileSizeText: String,
    ultraFixOverlapText: String,
    livePreviewEnabled: Boolean,
    livePreviewInterval: Int,
    widthText: String,
    heightText: String,
    stepsText: String,
    cfgScaleText: String,
    seedText: String,
    sampler: String,
    onMeasureImagePromptTokens: (suspend (
        modelId: String,
        prompt: String,
    ) -> ImagePromptTokenMeasurement?)?,
    onBack: () -> Unit,
    onSelectImageModel: (String) -> Unit,
    onTaskModeChange: (ImageGenerationUiTaskMode) -> Unit,
    onPickImageRole: (String) -> Unit,
    onCropImageRole: (String) -> Unit,
    onDrawImageMask: () -> Unit,
    onSketchImage: () -> Unit = {},
    onUseImageAsGenerationInput: (String, Int, Int) -> Unit = { _, _, _ -> },
    onClearImageRole: (String) -> Unit,
    onStrengthTextChange: (String) -> Unit,
    onControlStrengthTextChange: (String) -> Unit,
    onIncreaseRefIndexChange: (Boolean) -> Unit = {},
    onUseConvRotWeightChange: (Boolean?) -> Unit = {},
    qwenWeightVariant: String? = null,
    onQwenWeightVariantChange: (String?) -> Unit = {},
    onDownloadQwenWeightVariant: (String) -> Unit = {},
    qwenBackendMode: String = "auto",
    onQwenBackendModeChange: (String) -> Unit = {},
    onDownloadQwenEditPack: () -> Unit = {},
    onNegativePromptChange: (String) -> Unit,
    onDisableModelNegativePromptChange: (Boolean) -> Unit,
    onClipSkipTextChange: (String) -> Unit,
    onVaeTilingEnabledChange: (Boolean) -> Unit,
    onLivePreviewEnabledChange: (Boolean) -> Unit,
    onLivePreviewIntervalChange: (Int) -> Unit,
    onToggleLora: (String) -> Unit,
    onLoraMultiplierChange: (String, String) -> Unit,
    onImportLora: () -> Unit,
    onDownloadOfficialViggleLora: () -> Unit = {},
    onDownloadOfficialLightX2vLora: (String) -> Unit = {},
    onDeleteLora: (String) -> Unit,
    onToggleTextualInversion: (String) -> Unit,
    onImportTextualInversion: () -> Unit,
    onDeleteTextualInversion: (String) -> Unit,
    onUltraFixEnabledChange: (Boolean) -> Boolean,
    onResetUltraFix: () -> Unit,
    onUltraFixDenoisingStepsTextChange: (String) -> Unit,
    onUltraFixRefinementStepsTextChange: (String) -> Unit,
    onUltraFixTileSizeTextChange: (String) -> Unit,
    onUltraFixOverlapTextChange: (String) -> Unit,
    onBatchCountChange: (Int) -> Unit,
    onWidthTextChange: (String) -> Unit,
    onHeightTextChange: (String) -> Unit,
    onStepsTextChange: (String) -> Unit,
    onCfgScaleTextChange: (String) -> Unit,
    onSeedTextChange: (String) -> Unit,
    onSamplerChange: (String) -> Unit,
    onPromptChange: (String) -> Unit,
    onOpenImagePreview: (String) -> Unit,
    onDeleteImageAsset: (String) -> Unit,
    onSetImageAssetFavorite: (String, Boolean) -> Unit,
    onLibraryQueryChange: (String) -> Unit,
    onFavoritesOnlyChange: (Boolean) -> Unit,
    onLibraryModelChange: (String?) -> Unit,
    onLibraryTaskModeChange: (String?) -> Unit,
    onLibraryOperationChange: (String?) -> Unit,
    onLibraryDateRangeChange: (Long?, Long?) -> Unit,
    onLibraryDimensionsChange: (String?) -> Unit,
    onLibrarySchedulerChange: (String?) -> Unit,
    onLibraryRuntimeChange: (String?) -> Unit,
    onLibraryDeviceChange: (String?) -> Unit,
    onNewestFirstChange: (Boolean) -> Unit,
    onClearLibraryFilters: () -> Unit,
    onSelectionModeChange: (Boolean) -> Unit,
    onToggleImageSelection: (String) -> Unit,
    onSelectAllVisible: () -> Unit,
    onBatchSave: () -> Unit,
    onBatchDelete: () -> Unit,
    onOpenBackup: () -> Unit,
    upscalers: List<ImageUpscalerUiItem> = emptyList(),
    selectedUpscalerId: String? = null,
    upscalerImporting: Boolean = false,
    upscalerMessage: String = "",
    upscaleJob: ImageUpscaleUiJob? = null,
    onImportUpscaler: () -> Unit = {},
    onSelectUpscaler: (String) -> Unit = {},
    onUpscaleExternalPhoto: (String, Int) -> Unit = { _, _ -> },
    onCancelUpscale: () -> Unit = {},
    currentPrompt: String = "",
    onOpenModels: () -> Unit = {}
) {
    val darkTheme = LocalMcaDarkTheme.current
    val softGlass = LocalMcaSoftGlassTheme.current
    val titleColor = if (darkTheme || softGlass) MaterialTheme.colorScheme.onBackground else Color(0xFF202124)
    var activeTab by rememberSaveable { mutableStateOf(ImageGalleryStudioTab.CREATE) }
    LaunchedEffect(returnToCreateSignal) {
        if (returnToCreateSignal > 0) activeTab = ImageGalleryStudioTab.CREATE
    }
    val showTranslationBadge = offlineTranslationDownloading || !offlineTranslationInstalled
    val executionModel = imageModels.firstOrNull { it.id == selectedImageModelId }
    val isQwenImage21Selected = executionModel?.isQwenImage21Model() == true
    val qwenVersionModels = remember(imageModels) {
        imageModels.filter { it.isQwenImage21Model() }
    }
    val resultImageUri = upscaleJob?.resultImageAssetId?.let { resultId ->
        images.firstOrNull { it.id == resultId }?.uriString
    }
    val hasActiveToolActivity = offlineTranslationDownloading || upscaleJob?.running == true
    val listState = rememberLazyListState()
    val canScrollBackward by remember(listState) {
        derivedStateOf { listState.canScrollBackward }
    }
    val inspirationTitle = stringResource(R.string.image_gallery_home_inspiration_title)
    val emptyGeneratedHint = stringResource(R.string.image_gallery_home_empty_generated_hint)
    val emptyFilteredHint = stringResource(R.string.image_gallery_home_empty_filtered_hint)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .testTag("image.gallery"),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .widthIn(max = 720.dp)
                .fillMaxSize()
                .mcaTopScrollEdgeFade(scrolled = canScrollBackward, fadeHeight = 18.dp)
                .padding(horizontal = 16.dp),
            contentPadding = PaddingValues(top = 14.dp, bottom = 140.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item(key = "studio-title-bar") {
                ImageGalleryTitleBar(
                    onBack = onBack,
                    trailing = if (showTranslationBadge) {
                        {
                            TranslationStatusPill(
                                downloading = offlineTranslationDownloading,
                                onClick = { activeTab = ImageGalleryStudioTab.TOOLS }
                            )
                        }
                    } else null
                )
            }
            item(key = "studio-tabs") {
                ImageStudioTabBar(
                    selectedTab = activeTab,
                    imageCount = totalImageCount,
                    hasToolActivity = hasActiveToolActivity,
                    onSelectTab = { activeTab = it }
                )
            }
            when (activeTab) {
                ImageGalleryStudioTab.CREATE -> {
                    item(key = "studio-engine-switcher") {
                        ImageEngineSwitcher(
                            models = imageModels,
                            selectedModelId = selectedImageModelId,
                            selectedModelName = selectedImageModelName,
                            selectedModelIsCloud = selectedImageModelIsCloud,
                            enabled = imageModelSwitchEnabled,
                            loading = imageModelsLoading,
                            onSelectModel = onSelectImageModel
                        )
                    }
                    if (offlineTranslationDownloading) {
                        item(key = "studio-translation-live") {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                color = MaterialTheme.colorScheme.surface,
                                shape = McaShape.Card,
                                border = McaHairline.stroke()
                            ) {
                                Box(modifier = Modifier.padding(12.dp)) {
                                    ImageTranslationDownloadRow(
                                        status = offlineTranslationStatus,
                                        installed = offlineTranslationInstalled,
                                        installing = offlineTranslationInstalling,
                                        downloading = offlineTranslationDownloading,
                                        progress = offlineTranslationDownloadProgress,
                                        onDownload = onDownloadOfflineTranslation,
                                        onCancel = onCancelOfflineTranslationDownload,
                                        showDivider = false
                                    )
                                }
                            }
                        }
                    }
                    item(key = "studio-options-panel") {
                        ImageInputOptionsPanel(
                            revealParameters = revealParameters,
                            taskMode = taskMode,
                            selectedModelIsCloud = selectedImageModelIsCloud,
                            executionModel = executionModel,
                            supportedTaskModes = supportedTaskModes,
                            supportsNegativePrompt = supportsNegativePrompt,
                            supportsClipSkip = supportsClipSkip,
                            supportsVaeTiling = supportsVaeTiling,
                            supportsTextualInversion = supportsTextualInversion,
                            supportsUltraFix = supportsUltraFix,
                            supportsLora = supportsLora,
                            supportsLivePreview = supportsLivePreview,
                            loras = loras,
                            selectedLoras = selectedLoras,
                            loraRestoreWarning = loraRestoreWarning,
                            onAcceptLoraRestore = onAcceptLoraRestore,
                            loraImporting = loraImporting,
                            loraMessage = loraMessage,
                            loraMessageKind = loraMessageKind,
                            textualInversions = textualInversions,
                            selectedTextualInversionIds = selectedTextualInversionIds,
                            textualInversionImporting = textualInversionImporting,
                            textualInversionMessage = textualInversionMessage,
                            textualInversionMessageKind = textualInversionMessageKind,
                            batchCount = batchCount,
                            maxBatchCount = maxBatchCount,
                            inputImageUri = inputImageUri,
                            inputImageWidth = inputImageWidth,
                            inputImageHeight = inputImageHeight,
                            maskImageUri = maskImageUri,
                            controlImageUri = controlImageUri,
                            referenceImageUris = referenceImageUris,
                            increaseRefIndex = increaseRefIndex,
                            useConvRotWeight = useConvRotWeight,
                            inputRestoreWarning = inputRestoreWarning,
                            strengthText = strengthText,
                            controlStrengthText = controlStrengthText,
                            negativePrompt = negativePrompt,
                            disableModelNegativePrompt = disableModelNegativePrompt,
                            clipSkipText = clipSkipText,
                            vaeTilingEnabled = vaeTilingEnabled,
                            ultraFixEnabled = ultraFixEnabled,
                            ultraFixStrengthText = ultraFixStrengthText,
                            ultraFixInversionStepsText = ultraFixInversionStepsText,
                            ultraFixRefinementStepsText = ultraFixRefinementStepsText,
                            ultraFixTileSizeText = ultraFixTileSizeText,
                            ultraFixOverlapText = ultraFixOverlapText,
                            livePreviewEnabled = livePreviewEnabled,
                            livePreviewInterval = livePreviewInterval,
                            widthText = widthText,
                            heightText = heightText,
                            stepsText = stepsText,
                            cfgScaleText = cfgScaleText,
                            seedText = seedText,
                            sampler = sampler,
                            modelId = selectedImageModelId,
                            onMeasureTokens = onMeasureImagePromptTokens,
                            onPromptChange = onPromptChange,
                            currentPrompt = currentPrompt,
                            onTaskModeChange = onTaskModeChange,
                            onPickImageRole = onPickImageRole,
                            onCropImageRole = onCropImageRole,
                            onDrawImageMask = onDrawImageMask,
                            onSketchImage = onSketchImage,
                            onClearImageRole = onClearImageRole,
                            onStrengthTextChange = onStrengthTextChange,
                            onControlStrengthTextChange = onControlStrengthTextChange,
                            onIncreaseRefIndexChange = onIncreaseRefIndexChange,
                            onUseConvRotWeightChange = onUseConvRotWeightChange,
                            qwenWeightVariant = qwenWeightVariant,
                            onQwenWeightVariantChange = onQwenWeightVariantChange,
                            onDownloadQwenWeightVariant = onDownloadQwenWeightVariant,
                            qwenBackendMode = qwenBackendMode,
                            onQwenBackendModeChange = onQwenBackendModeChange,
                            onDownloadQwenEditPack = onDownloadQwenEditPack,
                            onNegativePromptChange = onNegativePromptChange,
                            onDisableModelNegativePromptChange = onDisableModelNegativePromptChange,
                            onClipSkipTextChange = onClipSkipTextChange,
                            onVaeTilingEnabledChange = onVaeTilingEnabledChange,
                            onLivePreviewEnabledChange = onLivePreviewEnabledChange,
                            onLivePreviewIntervalChange = onLivePreviewIntervalChange,
                            onToggleLora = onToggleLora,
                            onLoraMultiplierChange = onLoraMultiplierChange,
                            onImportLora = onImportLora,
                            onDownloadOfficialViggleLora = onDownloadOfficialViggleLora,
                            onDownloadOfficialLightX2vLora = onDownloadOfficialLightX2vLora,
                            onDeleteLora = onDeleteLora,
                            onToggleTextualInversion = onToggleTextualInversion,
                            onImportTextualInversion = onImportTextualInversion,
                            onDeleteTextualInversion = onDeleteTextualInversion,
                            onUltraFixEnabledChange = onUltraFixEnabledChange,
                            onResetUltraFix = onResetUltraFix,
                            onUltraFixDenoisingStepsTextChange = onUltraFixDenoisingStepsTextChange,
                            onUltraFixRefinementStepsTextChange = onUltraFixRefinementStepsTextChange,
                            onUltraFixTileSizeTextChange = onUltraFixTileSizeTextChange,
                            onUltraFixOverlapTextChange = onUltraFixOverlapTextChange,
                            onBatchCountChange = onBatchCountChange,
                            onWidthTextChange = onWidthTextChange,
                            onHeightTextChange = onHeightTextChange,
                            onStepsTextChange = onStepsTextChange,
                            onCfgScaleTextChange = onCfgScaleTextChange,
                            onSeedTextChange = onSeedTextChange,
                            onSamplerChange = onSamplerChange,
                            onUseImageAsGenerationInput = onUseImageAsGenerationInput,
                            onUpscaleExternalPhoto = onUpscaleExternalPhoto,
                            qwenVersionModels = qwenVersionModels,
                            onSelectImageModel = onSelectImageModel,
                            onOpenModels = onOpenModels
                        )
                    }
                    if (taskMode == ImageGenerationUiTaskMode.TEXT_TO_IMAGE) {
                        item(key = "studio-inspiration-title") {
                            Text(
                                inspirationTitle,
                                style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp),
                                fontWeight = FontWeight.Bold,
                                color = titleColor
                            )
                        }
                        item(key = "studio-inspiration-strip") {
                            ImageInspirationStrip(
                                onSelectTemplate = { template ->
                                    onPromptChange(template.prompt)
                                    val cfgOne = cfgScaleText.toDoubleOrNull()?.let { it <= 1.0 } == true
                                    val allowTemplateNegative = supportsNegativePrompt &&
                                        !(isQwenImage21Selected && cfgOne)
                                    onNegativePromptChange(if (allowTemplateNegative) template.negativePrompt else "")
                                    onDisableModelNegativePromptChange(false)
                                }
                            )
                        }
                    } else if (taskMode == ImageGenerationUiTaskMode.EDIT && isQwenImage21Selected) {
                        item(key = "studio-edit-workflow") {
                            ImageEditWorkflowStrip(
                                hasSubject = inputImageUri != null,
                                hasReference = referenceImageUris.isNotEmpty(),
                                hasPrompt = currentPrompt.isNotBlank()
                            )
                        }
                    }
                }
                ImageGalleryStudioTab.LIBRARY -> {
                    item(key = "studio-library-toolbar") {
                        ImageLibraryToolbar(
                            query = libraryQuery,
                            resultCount = images.size,
                            totalCount = totalImageCount,
                            favoritesOnly = favoritesOnly,
                            selectedModelId = selectedLibraryModelId,
                            selectedTaskMode = selectedLibraryTaskMode,
                            selectedOperation = selectedLibraryOperation,
                            selectedDateRange = selectedLibraryDateRange,
                            selectedDateStartUtcMillis = selectedLibraryDateStartUtcMillis,
                            selectedDateEndUtcMillis = selectedLibraryDateEndUtcMillis,
                            selectedDimensionsKey = selectedLibraryDimensionsKey,
                            selectedScheduler = selectedLibraryScheduler,
                            selectedRuntime = selectedLibraryRuntime,
                            selectedDevice = selectedLibraryDevice,
                            newestFirst = newestFirst,
                            models = libraryModels,
                            taskModes = libraryTaskModes,
                            operations = libraryOperations,
                            dimensions = libraryDimensions,
                            schedulers = librarySchedulers,
                            runtimes = libraryRuntimes,
                            devices = libraryDevices,
                            selectionMode = selectionMode,
                            selectedCount = selectedImageIds.size,
                            batchSaving = batchSaving,
                            allVisibleSelected = images.isNotEmpty() && images.all { it.id in selectedImageIds },
                            onQueryChange = onLibraryQueryChange,
                            onFavoritesOnlyChange = onFavoritesOnlyChange,
                            onModelChange = onLibraryModelChange,
                            onTaskModeChange = onLibraryTaskModeChange,
                            onOperationChange = onLibraryOperationChange,
                            onDateRangeChange = onLibraryDateRangeChange,
                            onDimensionsChange = onLibraryDimensionsChange,
                            onSchedulerChange = onLibrarySchedulerChange,
                            onRuntimeChange = onLibraryRuntimeChange,
                            onDeviceChange = onLibraryDeviceChange,
                            onNewestFirstChange = onNewestFirstChange,
                            onClearFilters = onClearLibraryFilters,
                            onSelectionModeChange = onSelectionModeChange,
                            onSelectAllVisible = onSelectAllVisible,
                            onBatchSave = onBatchSave,
                            onBatchDelete = onBatchDelete,
                            onOpenBackup = onOpenBackup
                        )
                    }
                    imageGalleryGridItems(
                        images = images,
                        totalImageCount = totalImageCount,
                        columns = 3,
                        favoritesOnly = favoritesOnly,
                        emptyGeneratedHint = emptyGeneratedHint,
                        emptyFilteredHint = emptyFilteredHint,
                        selectedImageIds = selectedImageIds,
                        selectionMode = selectionMode,
                        onToggleImageSelection = onToggleImageSelection,
                        onOpenImagePreview = onOpenImagePreview,
                        onSelectionModeChange = onSelectionModeChange,
                        onSetImageAssetFavorite = onSetImageAssetFavorite
                    )
                }
                ImageGalleryStudioTab.TOOLS -> {
                    item(key = "studio-tools") {
                        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            ImageStandaloneUpscaleCard(
                                upscalers = upscalers,
                                selectedUpscalerId = selectedUpscalerId,
                                upscalerImporting = upscalerImporting,
                                upscalerMessage = upscalerMessage,
                                upscaleJob = upscaleJob,
                                resultImageUri = resultImageUri,
                                onImportUpscaler = onImportUpscaler,
                                onSelectUpscaler = onSelectUpscaler,
                                onUpscaleExternalPhoto = onUpscaleExternalPhoto,
                                onCancelUpscale = onCancelUpscale
                            )
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                color = MaterialTheme.colorScheme.surface,
                                shape = McaShape.Card,
                                border = McaHairline.stroke()
                            ) {
                                Box(modifier = Modifier.padding(16.dp)) {
                                    ImageTranslationDownloadRow(
                                        status = offlineTranslationStatus,
                                        installed = offlineTranslationInstalled,
                                        installing = offlineTranslationInstalling,
                                        downloading = offlineTranslationDownloading,
                                        progress = offlineTranslationDownloadProgress,
                                        onDownload = onDownloadOfflineTranslation,
                                        onCancel = onCancelOfflineTranslationDownload,
                                        showDivider = false
                                    )
                                }
                            }
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                color = MaterialTheme.colorScheme.surface,
                                shape = McaShape.Card,
                                border = McaHairline.stroke()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Icon(
                                        McaIcons.Storage,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(McaIconSize.M)
                                    )
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Text(
                                            text = stringResource(R.string.image_gallery_home_tools_backup_title),
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            text = stringResource(R.string.image_gallery_home_tools_backup_subtitle),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    McaButton(
                                        style = McaButtonStyle.Outlined,
                                        onClick = onOpenBackup,
                                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                                    ) {
                                        Text(
                                            stringResource(R.string.image_gallery_home_tools_backup_action),
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TranslationStatusPill(
    downloading: Boolean,
    onClick: () -> Unit
) {
    val accent = if (downloading) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (downloading) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
        },
        border = McaHairline.stroke()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                McaIcons.Translate,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = stringResource(
                    if (downloading) {
                        R.string.image_gallery_home_translation_badge_downloading
                    } else {
                        R.string.image_gallery_home_translation_badge_setup
                    }
                ),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = accent,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
private fun ImageStudioTabBar(
    selectedTab: ImageGalleryStudioTab,
    imageCount: Int,
    hasToolActivity: Boolean,
    onSelectTab: (ImageGalleryStudioTab) -> Unit
) {
    val darkTheme = LocalMcaDarkTheme.current
    val softGlass = LocalMcaSoftGlassTheme.current
    val libraryLabel = if (imageCount > 0) {
        stringResource(R.string.image_gallery_home_tab_library_count, imageCount)
    } else {
        stringResource(R.string.image_gallery_home_tab_library)
    }
    val tabs = listOf(
        Triple(ImageGalleryStudioTab.CREATE, stringResource(R.string.image_gallery_home_tab_create), McaIcons.AutoAwesome),
        Triple(ImageGalleryStudioTab.LIBRARY, libraryLabel, McaIcons.PhotoLibrary),
        Triple(ImageGalleryStudioTab.TOOLS, stringResource(R.string.image_gallery_home_tab_tools), McaIcons.AutoFixHigh),
    )
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .mcaSoftGlass(RoundedCornerShape(16.dp), McaSoftGlassTier.Regular, sampleBackdrop = false),
        color = if (darkTheme || softGlass) {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f)
        } else {
            Color(0xFFF0F3F8)
        },
        shape = RoundedCornerShape(16.dp),
        border = McaHairline.stroke()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            tabs.forEach { (tab, label, icon) ->
                val selected = tab == selectedTab
                Surface(
                    onClick = { onSelectTab(tab) },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 38.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = if (selected) {
                        if (darkTheme) MaterialTheme.colorScheme.surface else Color.White
                    } else {
                        Color.Transparent
                    },
                    shadowElevation = if (selected && !darkTheme) 1.5.dp else 0.dp,
                    border = if (selected) McaHairline.stroke(alpha = 0.45f) else null
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            icon,
                            contentDescription = null,
                            tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (tab == ImageGalleryStudioTab.TOOLS && hasToolActivity) {
                            Spacer(modifier = Modifier.width(4.dp))
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .background(MaterialTheme.colorScheme.primary, CircleShape)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ImageInspirationStrip(
    onSelectTemplate: (ImagePromptTemplate) -> Unit
) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val cardWidth = ((maxWidth - 27.dp) / 4f).coerceIn(72.dp, 128.dp)
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(end = 12.dp)
        ) {
            items(imagePromptTemplates, key = { it.title }) { template ->
                ImageTemplateCard(
                    template = template,
                    cardWidth = cardWidth,
                    onClick = { onSelectTemplate(template) }
                )
            }
        }
    }
}

@Composable
private fun ImageEditWorkflowStrip(
    hasSubject: Boolean,
    hasReference: Boolean,
    hasPrompt: Boolean = false
) {
    val steps = listOf(
        Triple("1", stringResource(R.string.image_gallery_home_edit_step_subject), hasSubject),
        Triple("2", stringResource(R.string.image_gallery_home_edit_step_reference), hasReference),
        Triple("3", stringResource(R.string.image_gallery_home_edit_step_template), hasPrompt),
    )
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = McaHairline.stroke()
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.image_gallery_home_edit_flow_title),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                steps.forEachIndexed { idx, (num, label, completed) ->
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Surface(
                            modifier = Modifier.size(20.dp),
                            shape = CircleShape,
                            color = if (completed) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                if (completed) {
                                    Icon(
                                        McaIcons.Check,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onPrimary,
                                        modifier = Modifier.size(12.dp)
                                    )
                                } else {
                                    Text(
                                        text = num,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (completed) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (completed) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (idx < steps.lastIndex) {
                        Icon(
                            McaIcons.ChevronRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.outlineVariant,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }
        }
    }
}

private fun LazyListScope.imageGalleryGridItems(
    images: List<ImageAssetUiItem>,
    totalImageCount: Int,
    columns: Int,
    favoritesOnly: Boolean,
    emptyGeneratedHint: String,
    emptyFilteredHint: String,
    selectedImageIds: Set<String>,
    selectionMode: Boolean,
    onToggleImageSelection: (String) -> Unit,
    onOpenImagePreview: (String) -> Unit,
    onSelectionModeChange: (Boolean) -> Unit,
    onSetImageAssetFavorite: (String, Boolean) -> Unit
) {
    if (images.isEmpty()) {
        item(key = "gallery-empty") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = if (favoritesOnly) McaIcons.FavoriteBorder else McaIcons.Image,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(30.dp)
                )
                Text(
                    if (totalImageCount == 0) emptyGeneratedHint else emptyFilteredHint,
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    } else {
        items(
            images.chunked(columns),
            key = { row -> "grid-$columns-" + row.joinToString("-") { it.id } }
        ) { row ->
            Row(
                modifier = Modifier.animateItem(
                    fadeInSpec = McaMotion.contentEnter,
                    placementSpec = McaMotion.pageSlide,
                    fadeOutSpec = McaMotion.fade(millis = 140)
                ),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                row.forEach { image ->
                    ImageAssetTile(
                        image = image,
                        selected = image.id in selectedImageIds,
                        selectionMode = selectionMode,
                        onOpen = {
                            if (selectionMode) onToggleImageSelection(image.id)
                            else onOpenImagePreview(image.id)
                        },
                        onLongPress = {
                            if (!selectionMode) onSelectionModeChange(true)
                            onToggleImageSelection(image.id)
                        },
                        onToggleFavorite = {
                            onSetImageAssetFavorite(image.id, !image.favorite)
                        },
                        modifier = Modifier
                            .weight(1f)
                            .aspectRatio(1f)
                    )
                }
                repeat(columns - row.size) {
                    Spacer(
                        modifier = Modifier
                            .weight(1f)
                            .aspectRatio(1f)
                    )
                }
            }
        }
    }
}
