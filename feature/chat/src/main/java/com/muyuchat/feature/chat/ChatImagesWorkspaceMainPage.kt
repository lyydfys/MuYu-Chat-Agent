package com.muyuchat.feature.chat

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.muyuchat.core.designsystem.rememberMcaNotify
import kotlinx.coroutines.launch

@Composable
internal fun ImagesWorkspaceMainPageSection(bindings: ImagesWorkspaceOverlayBindings) {
    val notify = rememberMcaNotify()
    // i18n: these notices are raised from the event lambdas passed to ImagesWorkspaceScreen, and
    // those lambdas are not composable scopes, so every fixed sentence is resolved here once at the
    // composable top level and captured as a plain String. The one message that interpolates the
    // artifact format takes its argument only inside the toggle lambda, so that call formats the
    // resource there through bindings.context; the resource file stays the only source of copy.
    val loraSelectionLimitMessage = stringResource(
        R.string.chat_images_workspace_main_page_lora_selection_limit
    )
    val textualInversionMissingMessage = stringResource(
        R.string.chat_images_workspace_main_page_textual_inversion_missing
    )
    val textualInversionSelectionLimitMessage = stringResource(
        R.string.chat_images_workspace_main_page_textual_inversion_selection_limit
    )
    val ultraFixSourceRequiredMessage = stringResource(
        R.string.chat_images_workspace_main_page_ultrafix_source_missing
    )
    val ultraFixProbePendingMessage = stringResource(
        R.string.chat_images_workspace_main_page_ultrafix_probe_pending
    )
    val ultraFixProbeFailedMessage = stringResource(
        R.string.chat_images_workspace_main_page_ultrafix_probe_failed
    )
    val ultraFixSourceSizeUnconfirmedMessage = stringResource(
        R.string.chat_images_workspace_main_page_ultrafix_source_size_unconfirmed
    )
    val ultraFixTargetRangeMessage = stringResource(
        R.string.chat_images_workspace_main_page_ultrafix_target_range_exceeded
    )
    with(bindings) {
            SmoothRightToLeftPage(
                visible = showImages,
                onDismiss = onDismiss
            ) { pageModifier, closePage ->
                ImagesWorkspaceScreen(
                    onOpenModels = onOpenRecommendedModels,
                    onImportModel = onImportImageModel,
                    offlineTranslationStatus = offlineTranslationStatus,
                    offlineTranslationInstalled = offlineTranslationInstalled,
                    offlineTranslationInstalling = offlineTranslationInstalling,
                    offlineTranslationDownloading = offlineTranslationDownloading,
                    offlineTranslationDownloadProgress = offlineTranslationDownloadProgress,
                    onDownloadOfflineTranslation = onDownloadOfflineTranslation,
                    onCancelOfflineTranslationDownload = onCancelOfflineTranslationDownload,
                    onTranslateImagePrompt = onTranslateImagePrompt,
                    onTranslateImageNegativePrompt = onTranslateImageNegativePrompt,
                    statusMessage = imageValidationError ?: state.statusMessage,
                    onDismissStatusMessage = { imageValidationError = null; onDismissStatusMessage() },
                    images = state.images,
                    generationStartSignal = imageGenerationStartSignal,
                    backupState = state.imageLibraryBackup,
                    jobs = state.imageJobs,
                    imageModels = state.imageModels,
                    imageModelsLoading = state.imageModelsLoading,
                    selectedImageModelId = state.selectedImageModelId,
                    selectedImageModelName = state.selectedImageModelName,
                    selectedImageModelIsCloud = state.selectedImageModelIsCloud,
                    supportedTaskModes = selectedImageTaskModes,
                    supportsNegativePrompt = supportsImageNegativePrompt,
                    supportsClipSkip = supportsImageClipSkip,
                    supportsVaeTiling = supportsImageVaeTiling,
                    supportsTextualInversion = supportsImageTextualInversion,
                    supportsUltraFix = supportsImageUltraFix,
                    supportsLora = supportsImageLora,
                    supportsLivePreview = supportsImageLivePreview,
                    loras = state.imageLoras,
                    selectedLoras = imageLoraDraftsFromJson(imageLoraDraftJson),
                    loraRestoreWarning = imageLoraRestoreWarning,
                    onAcceptLoraRestore = { imageLoraRestoreWarning = null },
                    loraImporting = state.imageLoraImporting,
                    loraMessage = state.imageLoraMessage,
                    loraMessageKind = state.imageLoraMessageKind,
                    textualInversions = imageTextualInversionsForSelectedModel,
                    selectedTextualInversionIds = imageTextualInversionIdsFromJson(
                        imageTextualInversionIdsJson
                    ),
                    textualInversionImporting = state.imageTextualInversionImporting,
                    textualInversionMessage = state.imageTextualInversionMessage,
                    textualInversionMessageKind = state.imageTextualInversionMessageKind,
                    upscalers = state.imageUpscalers,
                    selectedUpscalerId = state.selectedImageUpscalerId,
                    upscalerImporting = state.imageUpscalerImporting,
                    upscalerMessage = state.imageUpscalerMessage,
                    upscaleJob = state.imageUpscaleJob,
                    batchCount = if (imageUltraFixEnabled) 1 else imageBatchCount,
                    maxBatchCount = maxImageBatchCount,
                    taskMode = imageTaskMode,
                    inputImageUri = imageInputUri,
                    inputImageWidth = imageInputSourceWidth.takeIf {
                        !imageInputDimensionsProbing && imageInputDimensionsUri == imageInputUri
                    } ?: 0,
                    inputImageHeight = imageInputSourceHeight.takeIf {
                        !imageInputDimensionsProbing && imageInputDimensionsUri == imageInputUri
                    } ?: 0,
                    maskImageUri = imageMaskUri,
                    controlImageUri = imageControlUri,
                    referenceImageUris = imageReferenceUrisFromJson(imageReferenceUrisJson),
                    increaseRefIndex = imageIncreaseRefIndex,
                    useConvRotWeight = imageUseConvRotWeight,
                    qwenWeightVariant = imageQwenWeightVariant,
                    qwenBackendMode = imageQwenBackendMode,
                    onQwenBackendModeChange = { imageQwenBackendMode = it },
                    onDownloadQwenEditPack = {
                        selectedImageModelChoice?.id?.let(onDownloadQwenEditPack)
                    },
                    onQwenWeightVariantChange = { variantId ->
                        imageQwenWeightVariant = variantId
                        val model = selectedImageModelChoice
                        if (variantId == null) {
                            if (model != null) {
                                imageStepsText = model.imageDefaultSteps.toString()
                                imageCfgScaleText = model.imageDefaultCfgScale.toString()
                            }
                        } else {
                            model?.qwenWeightVariants?.firstOrNull { it.id == variantId }?.let { spec ->
                                imageStepsText = spec.defaultSteps.toString()
                                imageCfgScaleText = spec.defaultCfgScale.toString()
                            }
                        }
                    },
                    onDownloadQwenWeightVariant = { variantId ->
                        selectedImageModelChoice?.id?.let { modelId ->
                            onDownloadQwenWeightVariant(modelId, variantId)
                        }
                    },
                    inputRestoreWarning = imageInputRestoreWarning,
                    strengthText = imageStrengthText,
                    controlStrengthText = imageControlStrengthText,
                    negativePrompt = imageNegativePrompt,
                    disableModelNegativePrompt = imageDisableModelNegativePrompt,
                    clipSkipText = imageClipSkipText,
                    // UltraFix forces these values only for its request. The ordinary controls
                    // remain untouched and are restored verbatim when UltraFix is disabled.
                    vaeTilingEnabled = imageVaeTilingEnabled || imageUltraFixEnabled,
                    ultraFixEnabled = imageUltraFixEnabled,
                    ultraFixStrengthText = imageUltraFixStrengthText,
                    ultraFixInversionStepsText = imageUltraFixInversionStepsText,
                    ultraFixRefinementStepsText = imageUltraFixRefinementStepsText,
                    ultraFixTileSizeText = imageUltraFixTileSizeText,
                    ultraFixOverlapText = imageUltraFixOverlapText,
                    livePreviewEnabled = imageLivePreviewEnabled && !imageUltraFixEnabled,
                    livePreviewInterval = imageLivePreviewInterval,
                    widthText = imageWidthText,
                    heightText = imageHeightText,
                    stepsText = imageStepsText,
                    cfgScaleText = imageCfgScaleText,
                    seedText = imageSeedText,
                     sampler = imageSampler,
                     prompt = imagePrompt,
                     onMeasureImagePromptTokens = onMeasureImagePromptTokens,
                     onPromptChange = { imagePrompt = it },
                    onSubmitPrompt = { text -> enqueueImagePrompt(text, notify) },
                    onCancelGeneration = onCancelImageGeneration,
                    onRetryJob = { job -> onRetryImageGeneration(job.id) },
                    onRecreateImageAsset = onRecreateImageAsset,
                    onImageToVideo = onImageToVideo,
                    onBack = closePage,
                    onTaskModeChange = { mode ->
                        imageInputRestoreWarning = null
                        imageTaskModeName = mode.name
                        when (mode) {
                            ImageGenerationUiTaskMode.TEXT_TO_IMAGE -> {
                                imageInputUri = null
                                imageMaskUri = null
                                imageControlUri = null
                                imageReferenceUrisJson = "[]"
                                imageIncreaseRefIndex = false
                            }
                            ImageGenerationUiTaskMode.IMG2IMG -> {
                                imageMaskUri = null
                                imageControlUri = null
                                imageReferenceUrisJson = "[]"
                                imageIncreaseRefIndex = false
                            }
                            ImageGenerationUiTaskMode.EDIT -> {
                                imageMaskUri = null
                                imageControlUri = null
                            }
                            ImageGenerationUiTaskMode.INPAINT -> {
                                imageControlUri = null
                                imageReferenceUrisJson = "[]"
                                imageIncreaseRefIndex = false
                            }
                            ImageGenerationUiTaskMode.CONTROL -> {
                                imageInputUri = null
                                imageMaskUri = null
                                imageReferenceUrisJson = "[]"
                                imageIncreaseRefIndex = false
                            }
                        }
                    },
                    onPickImageRole = { role ->
                        pendingGenerationImageRole = role
                        generationPhotoPicker.launch(arrayOf("image/*"))
                    },
                    onCropImageRole = { role ->
                        val source = if (role == "control") imageControlUri else imageInputUri
                        if (source != null) {
                            val model = selectedImageModelChoice
                            val targetWidth = model?.let {
                                normalizedImageGenerationDimensionText(
                                    rawValue = imageWidthText,
                                    defaultValue = it.imageDefaultWidth,
                                    minValue = if (imageUltraFixEnabled) {
                                        it.imageUltraFixMinWidth
                                    } else {
                                        it.imageMinWidth
                                    },
                                    maxValue = if (imageUltraFixEnabled) {
                                        it.imageUltraFixMaxWidth
                                    } else {
                                        it.imageMaxWidth
                                    },
                                    multiple = if (imageUltraFixEnabled) {
                                        it.imageUltraFixWidthMultiple
                                    } else {
                                        it.imageWidthMultiple
                                    }
                                ).toInt()
                            } ?: 512
                            val targetHeight = model?.let {
                                normalizedImageGenerationDimensionText(
                                    rawValue = imageHeightText,
                                    defaultValue = it.imageDefaultHeight,
                                    minValue = if (imageUltraFixEnabled) {
                                        it.imageUltraFixMinHeight
                                    } else {
                                        it.imageMinHeight
                                    },
                                    maxValue = if (imageUltraFixEnabled) {
                                        it.imageUltraFixMaxHeight
                                    } else {
                                        it.imageMaxHeight
                                    },
                                    multiple = if (imageUltraFixEnabled) {
                                        it.imageUltraFixHeightMultiple
                                    } else {
                                        it.imageHeightMultiple
                                    }
                                ).toInt()
                            } ?: 512
                            generationImageEditorRequest = GenerationImageEditorRequest.Crop(
                                sourceUri = source,
                                role = role,
                                targetWidth = targetWidth,
                                targetHeight = targetHeight
                            )
                        }
                    },
                    onDrawImageMask = {
                        imageInputUri?.let { source ->
                            generationImageEditorRequest = GenerationImageEditorRequest.Mask(source)
                        }
                    },
                    onSketchImage = {
                        val model = selectedImageModelChoice
                        val blankW = (imageWidthText.toIntOrNull()
                            ?: model?.imageDefaultWidth
                            ?: 512).coerceIn(64, 2_048)
                        val blankH = (imageHeightText.toIntOrNull()
                            ?: model?.imageDefaultHeight
                            ?: 512).coerceIn(64, 2_048)
                        generationImageEditorRequest = GenerationImageEditorRequest.Sketch(
                            sourceUri = imageInputUri.orEmpty(),
                            blankWidth = blankW,
                            blankHeight = blankH
                        )
                    },
                    onClearImageRole = { role ->
                        imageInputRestoreWarning = null
                        val refSlotIndex = role.removePrefix("ref_").toIntOrNull()
                        when {
                            role == "mask" -> imageMaskUri = null
                            role == "control" -> imageControlUri = null
                            refSlotIndex != null && refSlotIndex in 0 until MAX_IMAGE_EDIT_REFERENCE_COUNT -> {
                                imageReferenceUrisJson = imageReferenceUrisToJson(
                                    imageReferenceUrisWithSlotUpdated(
                                        imageReferenceUrisFromJson(imageReferenceUrisJson),
                                        refSlotIndex,
                                        null,
                                    )
                                )
                            }
                            else -> {
                                imageInputUri = null
                                if (imageUltraFixEnabled) {
                                    imageUltraFixTargetWidthText = imageWidthText
                                    imageUltraFixTargetHeightText = imageHeightText
                                    imageWidthText = imageNormalWidthText
                                    imageHeightText = imageNormalHeightText
                                    imageUltraFixEnabled = false
                                }
                            }
                        }
                    },
                    onStrengthTextChange = { imageStrengthText = it },
                    onControlStrengthTextChange = { imageControlStrengthText = it },
                    onIncreaseRefIndexChange = { imageIncreaseRefIndex = it },
                    onUseConvRotWeightChange = { imageUseConvRotWeight = it },
                    onNegativePromptChange = { imageNegativePrompt = it },
                    onDisableModelNegativePromptChange = { imageDisableModelNegativePrompt = it },
                    onClipSkipTextChange = { imageClipSkipText = it },
                    onVaeTilingEnabledChange = { imageVaeTilingEnabled = it },
                    onLivePreviewEnabledChange = { imageLivePreviewEnabled = it },
                    onLivePreviewIntervalChange = {
                        imageLivePreviewInterval = it.coerceIn(1, 10)
                        imageLivePreviewIntervalExplicit = true
                    },
                    onToggleLora = { id ->
                        val current = imageLoraDraftsFromJson(imageLoraDraftJson)
                        val alreadySelected = current.any { it.id == id }
                        if (!alreadySelected && current.size >= 8) {
                            notify(loraSelectionLimitMessage)
                        } else {
                            val next = if (alreadySelected) {
                                current.filterNot { it.id == id }
                            } else {
                                current + ImageGenerationUiLoraDraft(id, "1.0")
                            }
                            imageLoraDraftJson = imageLoraDraftsToJson(next)
                            imageLoraRestoreWarning = null
                        }
                    },
                    onLoraMultiplierChange = { id, value ->
                        val current = imageLoraDraftsFromJson(imageLoraDraftJson)
                        imageLoraDraftJson = imageLoraDraftsToJson(
                            current.map { draft ->
                                if (draft.id == id) draft.copy(multiplierText = value.take(32)) else draft
                            }
                        )
                    },
                    onImportLora = { generationLoraPicker.launch(arrayOf("*/*")) },
                    onDownloadOfficialViggleLora = onDownloadOfficialViggleLora,
                    onDownloadOfficialLightX2vLora = onDownloadOfficialLightX2vLora,
                    onDeleteLora = onDeleteImageLora,
                    onToggleTextualInversion = onToggleTextualInversion@ { id ->
                        val artifact = state.imageTextualInversions.firstOrNull { it.id == id }
                        if (artifact == null) {
                            notify(textualInversionMissingMessage)
                            return@onToggleTextualInversion
                        }
                        val current = imageTextualInversionIdsFromJson(
                            imageTextualInversionIdsJson
                        )
                        if (id !in current &&
                            !artifact.isSupportedBy(supportedImageTextualInversionFormats)
                        ) {
                            notify(
                                bindings.context.getString(
                                    R.string.chat_images_workspace_main_page_textual_inversion_format_unsupported,
                                    artifact.format,
                                )
                            )
                            return@onToggleTextualInversion
                        }
                        val next = if (id in current) {
                            imagePrompt = imagePromptWithoutTextualInversionTrigger(
                                imagePrompt,
                                artifact.trigger
                            )
                            imageNegativePrompt = imagePromptWithoutTextualInversionTrigger(
                                imageNegativePrompt,
                                artifact.trigger
                            )
                            imageTextualInversionTriggerById.remove(id)
                            current - id
                        } else if (current.size < 8) {
                            imagePrompt = imagePromptWithTextualInversionTrigger(
                                imagePrompt,
                                artifact.trigger
                            )
                            imageTextualInversionTriggerById[id] = artifact.trigger
                            current + id
                        } else {
                            notify(textualInversionSelectionLimitMessage)
                            current
                        }
                        imageTextualInversionIdsJson = imageTextualInversionIdsToJson(next)
                    },
                    onImportTextualInversion = {
                        generationTextualInversionPicker.launch(
                            arrayOf("application/octet-stream", "application/zip", "*/*")
                        )
                    },
                    onDeleteTextualInversion = { id ->
                        val current = imageTextualInversionIdsFromJson(
                            imageTextualInversionIdsJson
                        )
                        if (id in current) {
                            val trigger = imageTextualInversionTriggerById[id]
                                ?: state.imageTextualInversions.firstOrNull { it.id == id }?.trigger
                            if (trigger != null) {
                                imagePrompt = imagePromptWithoutTextualInversionTrigger(
                                    imagePrompt,
                                    trigger
                                )
                                imageNegativePrompt = imagePromptWithoutTextualInversionTrigger(
                                    imageNegativePrompt,
                                    trigger
                                )
                            }
                            imageTextualInversionIdsJson = imageTextualInversionIdsToJson(current - id)
                            imageTextualInversionTriggerById.remove(id)
                        }
                        onDeleteImageTextualInversion(id)
                    },
                    onUltraFixEnabledChange = onUltraFixEnabledChange@ { enabled ->
                        if (!enabled) {
                            imageUltraFixTargetWidthText = imageWidthText
                            imageUltraFixTargetHeightText = imageHeightText
                            imageWidthText = imageNormalWidthText
                            imageHeightText = imageNormalHeightText
                            imageUltraFixEnabled = false
                            return@onUltraFixEnabledChange true
                        }
                        val model = selectedImageModelChoice
                            ?.takeIf(ChatModelChoice::supportsImageUltraFix)
                        if (imageInputUri == null) {
                            notify(ultraFixSourceRequiredMessage)
                            return@onUltraFixEnabledChange false
                        }
                        if (imageInputDimensionsProbing) {
                            notify(ultraFixProbePendingMessage)
                            return@onUltraFixEnabledChange false
                        }
                        if (imageInputDimensionsUri != imageInputUri ||
                            imageInputSourceWidth <= 0 || imageInputSourceHeight <= 0
                        ) {
                            notify(
                                if (imageInputDimensionsProbeFailed) {
                                    ultraFixProbeFailedMessage
                                } else {
                                    ultraFixSourceSizeUnconfirmedMessage
                                },
                            )
                            return@onUltraFixEnabledChange false
                        }
                        val sourceTarget = model?.ultraFixTargetSizeForSourceOrNull(
                            imageInputSourceWidth,
                            imageInputSourceHeight
                        )
                        if (model == null || sourceTarget == null) {
                            notify(ultraFixTargetRangeMessage)
                            return@onUltraFixEnabledChange false
                        }
                        if (!imageUltraFixEnabled) {
                            imageNormalWidthText = imageWidthText
                            imageNormalHeightText = imageHeightText
                        }
                        imageUltraFixEnabled = true
                        run {
                            imageTaskModeName = ImageGenerationUiTaskMode.IMG2IMG.name
                            val refinementSteps = imageUltraFixRefinementStepsText.toIntOrNull()
                                ?.coerceIn(1, IMAGE_GENERATION_ULTRAFIX_MAX_REFINEMENT_STEPS)
                                ?: 10
                            val denoisingSteps = imageUltraFixInversionStepsText.toIntOrNull()
                                ?.coerceIn(
                                    1,
                                    minOf(
                                        IMAGE_GENERATION_ULTRAFIX_MAX_DENOISING_STEPS,
                                        refinementSteps,
                                    ),
                                )
                                ?: minOf(4, refinementSteps)
                            imageUltraFixRefinementStepsText = refinementSteps.toString()
                            imageUltraFixInversionStepsText = denoisingSteps.toString()
                            imageUltraFixStrengthText =
                                imageGenerationUltraFixStrengthForDenoisingSteps(
                                    refinementSteps,
                                    denoisingSteps,
                                ).toString()
                            model.let {
                                    val selection = normalizedImageGenerationUltraFixTileSelection(
                                        model = model,
                                        rawValue = imageUltraFixTileSizeText,
                                        explicit = imageUltraFixTileSizeExplicit,
                                        sourceVersion = IMAGE_GENERATION_UI_PARAMETER_SNAPSHOT_VERSION,
                                    )
                                    imageUltraFixTileSizeText = selection.tileSize.toString()
                                    imageUltraFixTileSizeExplicit = selection.explicit
                                    imageWidthText = normalizedImageGenerationDimensionText(
                                        rawValue = imageUltraFixTargetWidthText,
                                        defaultValue = model.imageDefaultWidth,
                                        minValue = maxOf(
                                            sourceTarget.first,
                                            model.imageUltraFixMinWidth,
                                            selection.tileSize,
                                        ),
                                        maxValue = model.imageUltraFixMaxWidth,
                                        multiple = model.imageUltraFixWidthMultiple,
                                    )
                                    imageHeightText = normalizedImageGenerationDimensionText(
                                        rawValue = imageUltraFixTargetHeightText,
                                        defaultValue = model.imageDefaultHeight,
                                        minValue = maxOf(
                                            sourceTarget.second,
                                            model.imageUltraFixMinHeight,
                                            selection.tileSize,
                                        ),
                                        maxValue = model.imageUltraFixMaxHeight,
                                        multiple = model.imageUltraFixHeightMultiple,
                                    )
                                    imageUltraFixTargetWidthText = imageWidthText
                                    imageUltraFixTargetHeightText = imageHeightText
                                }
                        }
                        true
                    },
                     onResetUltraFix = {
                         val model = selectedImageModelChoice
                         imageUltraFixRefinementStepsText = "10"
                         imageUltraFixInversionStepsText = "4"
                         imageUltraFixStrengthText =
                             imageGenerationUltraFixStrengthForDenoisingSteps(10, 4).toString()
                         imageUltraFixTileSizeText = model
                             ?.resolvedImageUltraFixDefaultTileSize()
                             ?.toString()
                             ?: "512"
                         imageUltraFixTileSizeExplicit = false
                         imageUltraFixOverlapText = "0.25"
                         model?.let { selected ->
                             val tile = selected.resolvedImageUltraFixDefaultTileSize()
                             val sourceTarget = selected.ultraFixTargetSizeForSourceOrNull(
                                 imageInputSourceWidth,
                                 imageInputSourceHeight
                             )
                             imageWidthText = normalizedImageGenerationDimensionText(
                                 rawValue = imageUltraFixTargetWidthText,
                                 defaultValue = selected.imageDefaultWidth,
                                 minValue = maxOf(
                                     sourceTarget?.first ?: 0,
                                     selected.imageUltraFixMinWidth,
                                     tile
                                 ),
                                 maxValue = selected.imageUltraFixMaxWidth,
                                 multiple = selected.imageUltraFixWidthMultiple,
                             )
                             imageHeightText = normalizedImageGenerationDimensionText(
                                 rawValue = imageUltraFixTargetHeightText,
                                 defaultValue = selected.imageDefaultHeight,
                                 minValue = maxOf(
                                     sourceTarget?.second ?: 0,
                                     selected.imageUltraFixMinHeight,
                                     tile
                                 ),
                                 maxValue = selected.imageUltraFixMaxHeight,
                                 multiple = selected.imageUltraFixHeightMultiple,
                             )
                             imageUltraFixTargetWidthText = imageWidthText
                             imageUltraFixTargetHeightText = imageHeightText
                         }
                     },
                     onUltraFixDenoisingStepsTextChange = { value ->
                        imageUltraFixInversionStepsText = value.take(3)
                        val denoisingSteps = value.toIntOrNull()
                        val refinementSteps = imageUltraFixRefinementStepsText.toIntOrNull()
                        if (denoisingSteps != null && refinementSteps != null &&
                            refinementSteps in 1..IMAGE_GENERATION_ULTRAFIX_MAX_REFINEMENT_STEPS &&
                            denoisingSteps in 1..minOf(
                                IMAGE_GENERATION_ULTRAFIX_MAX_DENOISING_STEPS,
                                refinementSteps,
                            )
                        ) {
                            imageUltraFixStrengthText =
                                imageGenerationUltraFixStrengthForDenoisingSteps(
                                    refinementSteps,
                                    denoisingSteps,
                                ).toString()
                        }
                    },
                    onUltraFixRefinementStepsTextChange = { value ->
                        imageUltraFixRefinementStepsText = value.take(2)
                        val refinementSteps = value.toIntOrNull()
                        if (refinementSteps != null &&
                            refinementSteps in 1..IMAGE_GENERATION_ULTRAFIX_MAX_REFINEMENT_STEPS
                        ) {
                            val denoisingSteps = imageUltraFixInversionStepsText.toIntOrNull()
                                ?.coerceIn(
                                    1,
                                    minOf(
                                        IMAGE_GENERATION_ULTRAFIX_MAX_DENOISING_STEPS,
                                        refinementSteps,
                                    ),
                                )
                                ?: minOf(4, refinementSteps)
                            imageUltraFixInversionStepsText = denoisingSteps.toString()
                            imageUltraFixStrengthText =
                                imageGenerationUltraFixStrengthForDenoisingSteps(
                                    refinementSteps,
                                    denoisingSteps,
                                ).toString()
                        }
                    },
                    onUltraFixTileSizeTextChange = { value ->
                        val required = selectedImageModelChoice
                            ?.imageUltraFixRequiredTileSize
                            ?.takeIf { it > 0 }
                        imageUltraFixTileSizeText = required?.toString() ?: value.take(4)
                        imageUltraFixTileSizeExplicit = required == null
                    },
                    onUltraFixOverlapTextChange = { imageUltraFixOverlapText = it.take(16) },
                    onImportUpscaler = { generationUpscalerPicker.launch(arrayOf("*/*")) },
                    onDownloadRecommendedUpscaler = onDownloadRecommendedUpscaler,
                    onDeleteUpscaler = onDeleteImageUpscaler,
                    onSelectUpscaler = onSelectImageUpscaler,
                    onUpscaleImage = onUpscaleImageAsset,
                    onUpscaleExternalPhoto = onUpscaleExternalPhoto,
                    onCancelUpscale = onCancelImageUpscale,
                    onBatchCountChange = { imageBatchCount = it.coerceIn(1, maxImageBatchCount) },
                    onWidthTextChange = { value ->
                        imageWidthText = value
                        if (imageUltraFixEnabled) {
                            imageUltraFixTargetWidthText = value
                        } else {
                            imageNormalWidthText = value
                        }
                    },
                    onHeightTextChange = { value ->
                        imageHeightText = value
                        if (imageUltraFixEnabled) {
                            imageUltraFixTargetHeightText = value
                        } else {
                            imageNormalHeightText = value
                        }
                    },
                    onStepsTextChange = {
                        imageStepsText = it
                        imageViggleAutoSteps = false
                        imageStepsEditedByUser = true
                    },
                    onCfgScaleTextChange = {
                        imageCfgScaleText = it
                        imageViggleAutoCfg = false
                        imageCfgEditedByUser = true
                    },
                    onSeedTextChange = { imageSeedText = it },
                    onSamplerChange = { imageSampler = it },
                    onSelectImageModel = onSelectImageModel,
                    onUseImageAsGenerationInput = { uri, width, height ->
                        imageInputDimensionsUri = uri
                        imageInputSourceWidth = width
                        imageInputSourceHeight = height
                        // Library assets already carry trusted decoded dimensions. Clear any
                        // probe state from the previous source before a same-frame UltraFix
                        // action evaluates readiness; the URI-keyed probe will still revalidate.
                        imageInputDimensionsProbing = false
                        imageInputDimensionsProbeFailed = false
                        imageInputRestoreWarning = null
                        imageInputUri = uri
                        imageMaskUri = null
                        imageControlUri = null
                    },
                    onUseImageAsset = {
                        onUseImageAsset(it)
                        closePage()
                    },
                    onDeleteImageAsset = onDeleteImageAsset,
                    onDeleteImageAssets = onDeleteImageAssets,
                    onSetImageAssetFavorite = onSetImageAssetFavorite,
                    onExportBackup = onExportImageLibraryBackup,
                    onImportBackup = onImportImageLibraryBackup,
                    onCancelBackup = onCancelImageLibraryBackup,
                    modifier = pageModifier
                )
            }
    }
}
