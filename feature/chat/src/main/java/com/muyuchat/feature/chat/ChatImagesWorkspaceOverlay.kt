package com.muyuchat.feature.chat

import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import android.content.Context
import android.net.Uri
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.muyuchat.core.designsystem.rememberMcaNotify
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.muyuchat.core.designsystem.McaDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.sync.Mutex

@Composable
private fun rememberImagesWorkspacePickers(
    context: Context,
    notify: (String) -> Unit,
    imageReadPermissionMessage: String,
    actions: ChatScreenActions,
    pendingGenerationImageRole: () -> String,
    onPickedMask: (String) -> Unit,
    onPickedControl: (String) -> Unit,
    onPickedRefSlot: (Int, String) -> Unit,
    onPickedInput: (String) -> Unit,
): ImagesWorkspacePickers {
    val generationPhotoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { selectedUri ->
            val selected = persistGenerationImageUri(context, selectedUri)
            if (selected == null) {
                notify(imageReadPermissionMessage)
                return@rememberLauncherForActivityResult
            }
            val role = pendingGenerationImageRole()
            val refSlotIndex = role.removePrefix("ref_").toIntOrNull()
            when {
                role == "mask" -> onPickedMask(selected)
                role == "control" -> onPickedControl(selected)
                refSlotIndex != null && refSlotIndex in 0 until MAX_IMAGE_EDIT_REFERENCE_COUNT ->
                    onPickedRefSlot(refSlotIndex, selected)
                else -> onPickedInput(selected)
            }
        }
    }
    val generationLoraPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { selectedUri -> actions.image.onImportImageLora(selectedUri.toString()) }
    }
    val generationTextualInversionPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { selectedUri ->
            val stem = selectedUri.lastPathSegment.orEmpty()
                .substringAfterLast('/')
                .substringAfterLast(':')
                .substringBeforeLast('.')
                .replace(Regex("[^A-Za-z0-9_-]"), "_")
                .trim('_')
                .take(48)
                .ifBlank { "embedding" }
            actions.image.onImportImageTextualInversion(selectedUri.toString(), "<$stem>")
        }
    }
    val generationUpscalerPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { selectedUri -> actions.image.onImportImageUpscaler(selectedUri.toString()) }
    }
    return ImagesWorkspacePickers(
        photo = generationPhotoPicker,
        lora = generationLoraPicker,
        textualInversion = generationTextualInversionPicker,
        upscaler = generationUpscalerPicker
    )
}

private class ImagesWorkspacePickers(
    val photo: ManagedActivityResultLauncher<Array<String>, Uri?>,
    val lora: ManagedActivityResultLauncher<Array<String>, Uri?>,
    val textualInversion: ManagedActivityResultLauncher<Array<String>, Uri?>,
    val upscaler: ManagedActivityResultLauncher<Array<String>, Uri?>,
)

@Composable
internal fun ChatImagesWorkspaceOverlay(
    visible: Boolean,
    onDismiss: () -> Unit,
    state: ChatUiState,
    actions: ChatScreenActions,
    // i18n: this label used to be a hardcoded Chinese default argument. A default argument is not
    // a composable scope, so it stays null here and the localized fallback is resolved in the body;
    // every existing caller passes a non-blank label already.
    offlineTranslationStatus: String? = null,
    offlineTranslationInstalled: Boolean = false,
    offlineTranslationInstalling: Boolean = false,
    offlineTranslationDownloading: Boolean = false,
    offlineTranslationDownloadProgress: Float? = null,
    onDownloadOfflineTranslation: () -> Unit,
    onCancelOfflineTranslationDownload: () -> Unit,
    onOpenRecommendedModels: () -> Unit,
    onOpenModels: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val notify = rememberMcaNotify()
    val offlineTranslationStatusFallback = stringResource(
        R.string.chat_images_workspace_overlay_offline_translation_status_missing
    )
    val resolvedOfflineTranslationStatus = offlineTranslationStatus
        ?: offlineTranslationStatusFallback
    val imageReadPermissionMessage = stringResource(
        R.string.chat_images_workspace_overlay_image_read_permission_denied
    )
    val imageParameterPreferences = remember(context) {
        context.applicationContext.getSharedPreferences(
            IMAGE_GENERATION_UI_PARAMETER_PREFS,
            Context.MODE_PRIVATE
        )
    }
    val generationImageGrantMutex = remember { Mutex() }
    val showImages = visible
    LaunchedEffect(visible) {
        if (visible) {
            actions.image.onRefreshLocalImageCapabilities()
        }
    }
    var imagePrompt by rememberSaveable { mutableStateOf("") }
    var imageValidationError by rememberSaveable { mutableStateOf<String?>(null) }
    var imageTaskModeName by rememberSaveable {
        mutableStateOf(ImageGenerationUiTaskMode.TEXT_TO_IMAGE.name)
    }
    var imageInputUri by rememberSaveable { mutableStateOf<String?>(null) }
    var imageMaskUri by rememberSaveable { mutableStateOf<String?>(null) }
    var imageControlUri by rememberSaveable { mutableStateOf<String?>(null) }
    var imageReferenceUrisJson by rememberSaveable { mutableStateOf("[]") }
    var imageIncreaseRefIndex by rememberSaveable { mutableStateOf(false) }
    var imageUseConvRotWeight by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var imageQwenWeightVariant by rememberSaveable { mutableStateOf<String?>(null) }
    var imageQwenBackendMode by rememberSaveable { mutableStateOf("auto") }
    var imageInputDimensionsUri by rememberSaveable { mutableStateOf<String?>(null) }
    var imageInputSourceWidth by rememberSaveable { mutableStateOf(0) }
    var imageInputSourceHeight by rememberSaveable { mutableStateOf(0) }
    var imageInputDimensionsProbing by remember { mutableStateOf(false) }
    var imageInputDimensionsProbeFailed by remember { mutableStateOf(false) }
    var imageStrengthText by rememberSaveable { mutableStateOf("0.75") }
    var imageControlStrengthText by rememberSaveable { mutableStateOf("1.0") }
    var imageNegativePrompt by rememberSaveable { mutableStateOf("") }
    var imageDisableModelNegativePrompt by rememberSaveable { mutableStateOf(false) }
    var imageClipSkipText by rememberSaveable { mutableStateOf("") }
    var imageVaeTilingEnabled by rememberSaveable { mutableStateOf(false) }
    var imageLivePreviewEnabled by rememberSaveable { mutableStateOf(true) }
    var imageLivePreviewInterval by rememberSaveable { mutableStateOf(1) }
    var imageLivePreviewIntervalExplicit by rememberSaveable { mutableStateOf(false) }
    var imageBatchCount by rememberSaveable { mutableStateOf(1) }
    var imageWidthText by rememberSaveable { mutableStateOf("512") }
    var imageHeightText by rememberSaveable { mutableStateOf("512") }
    // imageWidthText/imageHeightText are the active fields shown to the editor. Keep the
    // ordinary generation dimensions separately so UltraFix can temporarily target a larger
    // canvas without overwriting the user's normal preset.
    var imageNormalWidthText by rememberSaveable { mutableStateOf("512") }
    var imageNormalHeightText by rememberSaveable { mutableStateOf("512") }
    var imageUltraFixTargetWidthText by rememberSaveable { mutableStateOf("512") }
    var imageUltraFixTargetHeightText by rememberSaveable { mutableStateOf("512") }
    var imageStepsText by rememberSaveable { mutableStateOf("20") }
    var imageCfgScaleText by rememberSaveable { mutableStateOf("7") }
    var imageViggleAutoSteps by rememberSaveable { mutableStateOf(false) }
    var imageViggleAutoCfg by rememberSaveable { mutableStateOf(false) }
    var imageStepsEditedByUser by rememberSaveable { mutableStateOf(false) }
    var imageCfgEditedByUser by rememberSaveable { mutableStateOf(false) }
    var imageViggleSelected by rememberSaveable { mutableStateOf(false) }
    var imageSeedText by rememberSaveable { mutableStateOf("") }
    var imageSampler by rememberSaveable { mutableStateOf("euler") }
    var imageLoraDraftJson by rememberSaveable { mutableStateOf("[]") }
    var imageTextualInversionIdsJson by rememberSaveable { mutableStateOf("[]") }
    val imageTextualInversionTriggerById = remember { mutableStateMapOf<String, String>() }
    val ultraFixVars = rememberImagesWorkspaceUltraFixVars()
    var restoredImageParameterModelId by rememberSaveable { mutableStateOf<String?>(null) }
    var imageInputRestoreWarning by rememberSaveable { mutableStateOf<String?>(null) }
    var imageLoraRestoreWarning by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingGenerationImageRole by rememberSaveable { mutableStateOf("input") }
    var pendingUltraFixSubmission by remember {
        mutableStateOf<Pair<String, ImageGenerationUiOptions>?>(null)
    }
    var pendingImagePromptJob by remember { mutableStateOf<PendingImagePromptJob?>(null) }
    var imageGenerationStartSignal by remember { mutableStateOf(0L) }
    var generationImageEditorRequest by remember {
        mutableStateOf<GenerationImageEditorRequest?>(null)
    }
    val imageTaskMode = ImageGenerationUiTaskMode.entries.firstOrNull {
        it.name == imageTaskModeName
    } ?: ImageGenerationUiTaskMode.TEXT_TO_IMAGE
    val selectedImageModelChoice = state.imageModels
        .firstOrNull { model -> model.id == state.selectedImageModelId }
    val selectedImageTaskModes = selectedImageModelChoice
        ?.supportedImageTaskModes
        ?.takeIf { modes -> modes.isNotEmpty() }
        ?: setOf(ImageGenerationUiTaskMode.TEXT_TO_IMAGE)
    val supportedImageTextualInversionFormats = selectedImageModelChoice
        ?.supportedImageTextualInversionFormats
        ?.mapTo(mutableSetOf()) { it.trim().lowercase() }
        .orEmpty()
    val supportsImageTextualInversion =
        selectedImageModelChoice?.supportsImageTextualInversion == true
    val selectedImagePreviewMode = selectedImageModelChoice?.resolvedImagePreviewMode()
    val pickers = rememberImagesWorkspacePickers(
        context = context,
        notify = notify,
        imageReadPermissionMessage = imageReadPermissionMessage,
        actions = actions,
        pendingGenerationImageRole = { pendingGenerationImageRole },
        onPickedMask = { selected ->
            imageMaskUri = selected
            imageInputRestoreWarning = null
        },
        onPickedControl = { selected ->
            imageControlUri = selected
            imageInputRestoreWarning = null
        },
        onPickedRefSlot = { slotIndex, selected ->
            imageReferenceUrisJson = imageReferenceUrisToJson(
                imageReferenceUrisWithSlotUpdated(
                    imageReferenceUrisFromJson(imageReferenceUrisJson),
                    slotIndex,
                    selected,
                )
            )
            imageInputRestoreWarning = null
        },
        onPickedInput = { selected ->
            imageInputUri = selected
            imageMaskUri = null
            imageInputRestoreWarning = null
        },
    )
    val bindings = ImagesWorkspaceOverlayBindings(
        state = state,
        context = context,
        imageParameterPreferences = imageParameterPreferences,
        generationImageGrantMutex = generationImageGrantMutex,
        showImages = showImages,
        onDismiss = onDismiss,
        onDismissStatusMessage = actions.shell.onDismissStatusMessage,
        onTranslateImagePrompt = actions.image.onTranslateImagePrompt,
        onTranslateImageNegativePrompt = actions.image.onTranslateImageNegativePrompt,
        onImportImageModel = actions.image.onImportImageModel,
        releaseGenerationImageGrantsIfCoordinatorIdle = actions.generation.releaseGenerationImageGrantsIfCoordinatorIdle,
        onSelectImageModel = { modelId ->
            actions.image.onSelectImageModel(modelId)
            actions.image.onRefreshLocalImageCapabilities()
        },
        onGenerateImagePrompt = actions.image.onGenerateImagePrompt,
        onCancelImageGeneration = actions.image.onCancelImageGeneration,
        onRetryImageGeneration = actions.image.onRetryImageGeneration,
        onChatImageLoraSelectionChange = actions.image.onChatImageLoraSelectionChange,
        onDeleteImageLora = actions.image.onDeleteImageLora,
        onDeleteImageTextualInversion = actions.image.onDeleteImageTextualInversion,
        onSelectImageUpscaler = actions.image.onSelectImageUpscaler,
        onDownloadRecommendedUpscaler = { presetId ->
            actions.image.onImportImageUpscaler("mca-upscaler-preset://$presetId")
        },
        onDownloadOfficialViggleLora = actions.image.onDownloadOfficialViggleLora,
        onDownloadOfficialLightX2vLora = actions.image.onDownloadOfficialLightX2vLora,
        onDownloadQwenEditPack = actions.image.onDownloadQwenEditPack,
        onDownloadQwenWeightVariant = actions.image.onDownloadQwenWeightVariant,
        onDeleteImageUpscaler = actions.image.onDeleteImageUpscaler,
        onUpscaleImageAsset = actions.image.onUpscaleImageAsset,
        onUpscaleExternalPhoto = actions.image.onUpscaleExternalPhoto,
        onCancelImageUpscale = actions.image.onCancelImageUpscale,
        onUseImageAsset = actions.image.onUseImageAsset,
        onDeleteImageAsset = actions.image.onDeleteImageAsset,
        onDeleteImageAssets = actions.image.onDeleteImageAssets,
        onSetImageAssetFavorite = actions.image.onSetImageAssetFavorite,
        onExportImageLibraryBackup = actions.image.onExportImageLibraryBackup,
        onImportImageLibraryBackup = actions.image.onImportImageLibraryBackup,
        onCancelImageLibraryBackup = actions.image.onCancelImageLibraryBackup,
        onRecreateImageAsset = actions.image.onRecreateImageAsset,
        onMeasureImagePromptTokens = actions.image.onMeasureImagePromptTokens,
        onImageToVideo = actions.image.onImageToVideo?.let { callback ->
            { uriString, prompt ->
                onDismiss()
                callback(uriString, prompt)
            }
        },
        onDownloadOfflineTranslation = onDownloadOfflineTranslation,
        onCancelOfflineTranslationDownload = onCancelOfflineTranslationDownload,
        onOpenRecommendedModels = onOpenRecommendedModels,
        offlineTranslationStatus = resolvedOfflineTranslationStatus,
        offlineTranslationInstalled = offlineTranslationInstalled,
        offlineTranslationInstalling = offlineTranslationInstalling,
        offlineTranslationDownloading = offlineTranslationDownloading,
        offlineTranslationDownloadProgress = offlineTranslationDownloadProgress,
        imageTextualInversionTriggerById = imageTextualInversionTriggerById,
        imageTaskMode = imageTaskMode,
        selectedImageModelChoice = selectedImageModelChoice,
        selectedImageTaskModes = selectedImageTaskModes,
        supportsImageNegativePrompt = selectedImageModelChoice?.supportsImageNegativePrompt == true,
        supportsImageClipSkip = selectedImageModelChoice?.supportsImageClipSkip == true,
        supportsImageVaeTiling = selectedImageModelChoice?.supportsImageVaeTiling == true,
        supportsImageTextualInversion = supportsImageTextualInversion,
        supportedImageTextualInversionFormats = supportedImageTextualInversionFormats,
        imageTextualInversionsForSelectedModel = state.imageTextualInversions.map { artifact ->
            artifact.copy(
                compatibleWithSelectedModel = supportsImageTextualInversion &&
                    artifact.isSupportedBy(supportedImageTextualInversionFormats)
            )
        },
        supportsImageUltraFix = selectedImageModelChoice?.supportsImageUltraFix == true,
        supportsImageLora = selectedImageModelChoice?.supportsImageLora == true,
        selectedImagePreviewMode = selectedImagePreviewMode,
        supportsImageLivePreview = selectedImagePreviewMode != null,
        selectedImageSupportedSamplers = selectedImageModelChoice
            ?.imageSupportedSamplersForTask(imageTaskMode)
            .orEmpty(),
        selectedImageDefaultSampler = selectedImageModelChoice?.imageDefaultSampler.orEmpty(),
        maxImageBatchCount = selectedImageModelChoice?.maxImageBatchCount?.coerceIn(1, 8) ?: 1,
        currentImageModelIds = state.existingImageModelIds.ifEmpty {
            state.imageModels.mapTo(mutableSetOf(), ChatModelChoice::id)
        },
        transientGenerationImageUris = setOfNotNull(
            imageInputUri,
            imageMaskUri,
            imageControlUri,
            generationImageEditorRequest?.sourceUri
        ) + imageReferenceUrisFromJson(imageReferenceUrisJson),
        libraryHistoryGenerationImageUris = normalizedGenerationImageHistoryReferences(
            state.generationHistoryInputUris
        ),
        generationPhotoPicker = pickers.photo,
        generationLoraPicker = pickers.lora,
        generationTextualInversionPicker = pickers.textualInversion,
        generationUpscalerPicker = pickers.upscaler,
        imagePromptVar = ImagesWorkspaceBoundVar({ imagePrompt }, { imagePrompt = it }),
        imageValidationErrorVar = ImagesWorkspaceBoundVar({ imageValidationError }, { imageValidationError = it }),
        imageTaskModeNameVar = ImagesWorkspaceBoundVar({ imageTaskModeName }, { imageTaskModeName = it }),
        imageInputUriVar = ImagesWorkspaceBoundVar({ imageInputUri }, { imageInputUri = it }),
        imageMaskUriVar = ImagesWorkspaceBoundVar({ imageMaskUri }, { imageMaskUri = it }),
        imageControlUriVar = ImagesWorkspaceBoundVar({ imageControlUri }, { imageControlUri = it }),
        imageReferenceUrisJsonVar = ImagesWorkspaceBoundVar({ imageReferenceUrisJson }, { imageReferenceUrisJson = it }),
        imageIncreaseRefIndexVar = ImagesWorkspaceBoundVar({ imageIncreaseRefIndex }, { imageIncreaseRefIndex = it }),
        imageUseConvRotWeightVar = ImagesWorkspaceBoundVar({ imageUseConvRotWeight }, { imageUseConvRotWeight = it }),
        imageQwenWeightVariantVar = ImagesWorkspaceBoundVar({ imageQwenWeightVariant }, { imageQwenWeightVariant = it }),
        imageQwenBackendModeVar = ImagesWorkspaceBoundVar({ imageQwenBackendMode }, { imageQwenBackendMode = it }),
        imageInputDimensionsUriVar = ImagesWorkspaceBoundVar({ imageInputDimensionsUri }, { imageInputDimensionsUri = it }),
        imageInputSourceWidthVar = ImagesWorkspaceBoundVar({ imageInputSourceWidth }, { imageInputSourceWidth = it }),
        imageInputSourceHeightVar = ImagesWorkspaceBoundVar({ imageInputSourceHeight }, { imageInputSourceHeight = it }),
        imageInputDimensionsProbingVar = ImagesWorkspaceBoundVar({ imageInputDimensionsProbing }, { imageInputDimensionsProbing = it }),
        imageInputDimensionsProbeFailedVar = ImagesWorkspaceBoundVar({ imageInputDimensionsProbeFailed }, { imageInputDimensionsProbeFailed = it }),
        imageStrengthTextVar = ImagesWorkspaceBoundVar({ imageStrengthText }, { imageStrengthText = it }),
        imageControlStrengthTextVar = ImagesWorkspaceBoundVar({ imageControlStrengthText }, { imageControlStrengthText = it }),
        imageNegativePromptVar = ImagesWorkspaceBoundVar({ imageNegativePrompt }, { imageNegativePrompt = it }),
        imageDisableModelNegativePromptVar = ImagesWorkspaceBoundVar({ imageDisableModelNegativePrompt }, { imageDisableModelNegativePrompt = it }),
        imageClipSkipTextVar = ImagesWorkspaceBoundVar({ imageClipSkipText }, { imageClipSkipText = it }),
        imageVaeTilingEnabledVar = ImagesWorkspaceBoundVar({ imageVaeTilingEnabled }, { imageVaeTilingEnabled = it }),
        imageLivePreviewEnabledVar = ImagesWorkspaceBoundVar({ imageLivePreviewEnabled }, { imageLivePreviewEnabled = it }),
        imageLivePreviewIntervalVar = ImagesWorkspaceBoundVar({ imageLivePreviewInterval }, { imageLivePreviewInterval = it }),
        imageLivePreviewIntervalExplicitVar = ImagesWorkspaceBoundVar({ imageLivePreviewIntervalExplicit }, { imageLivePreviewIntervalExplicit = it }),
        imageBatchCountVar = ImagesWorkspaceBoundVar({ imageBatchCount }, { imageBatchCount = it }),
        imageWidthTextVar = ImagesWorkspaceBoundVar({ imageWidthText }, { imageWidthText = it }),
        imageHeightTextVar = ImagesWorkspaceBoundVar({ imageHeightText }, { imageHeightText = it }),
        imageNormalWidthTextVar = ImagesWorkspaceBoundVar({ imageNormalWidthText }, { imageNormalWidthText = it }),
        imageNormalHeightTextVar = ImagesWorkspaceBoundVar({ imageNormalHeightText }, { imageNormalHeightText = it }),
        imageUltraFixTargetWidthTextVar = ImagesWorkspaceBoundVar({ imageUltraFixTargetWidthText }, { imageUltraFixTargetWidthText = it }),
        imageUltraFixTargetHeightTextVar = ImagesWorkspaceBoundVar({ imageUltraFixTargetHeightText }, { imageUltraFixTargetHeightText = it }),
        imageStepsTextVar = ImagesWorkspaceBoundVar({ imageStepsText }, { imageStepsText = it }),
        imageCfgScaleTextVar = ImagesWorkspaceBoundVar({ imageCfgScaleText }, { imageCfgScaleText = it }),
        imageViggleAutoStepsVar = ImagesWorkspaceBoundVar({ imageViggleAutoSteps }, { imageViggleAutoSteps = it }),
        imageViggleAutoCfgVar = ImagesWorkspaceBoundVar({ imageViggleAutoCfg }, { imageViggleAutoCfg = it }),
        imageStepsEditedByUserVar = ImagesWorkspaceBoundVar({ imageStepsEditedByUser }, { imageStepsEditedByUser = it }),
        imageCfgEditedByUserVar = ImagesWorkspaceBoundVar({ imageCfgEditedByUser }, { imageCfgEditedByUser = it }),
        imageViggleSelectedVar = ImagesWorkspaceBoundVar({ imageViggleSelected }, { imageViggleSelected = it }),
        imageSeedTextVar = ImagesWorkspaceBoundVar({ imageSeedText }, { imageSeedText = it }),
        imageSamplerVar = ImagesWorkspaceBoundVar({ imageSampler }, { imageSampler = it }),
        imageLoraDraftJsonVar = ImagesWorkspaceBoundVar({ imageLoraDraftJson }, { imageLoraDraftJson = it }),
        imageTextualInversionIdsJsonVar = ImagesWorkspaceBoundVar({ imageTextualInversionIdsJson }, { imageTextualInversionIdsJson = it }),
        imageUltraFixEnabledVar = ultraFixVars.enabledVar,
        imageUltraFixStrengthTextVar = ultraFixVars.strengthTextVar,
        imageUltraFixInversionStepsTextVar = ultraFixVars.inversionStepsTextVar,
        imageUltraFixRefinementStepsTextVar = ultraFixVars.refinementStepsTextVar,
        imageUltraFixTileSizeTextVar = ultraFixVars.tileSizeTextVar,
        imageUltraFixTileSizeExplicitVar = ultraFixVars.tileSizeExplicitVar,
        imageUltraFixOverlapTextVar = ultraFixVars.overlapTextVar,
        restoredImageParameterModelIdVar = ImagesWorkspaceBoundVar({ restoredImageParameterModelId }, { restoredImageParameterModelId = it }),
        imageInputRestoreWarningVar = ImagesWorkspaceBoundVar({ imageInputRestoreWarning }, { imageInputRestoreWarning = it }),
        imageLoraRestoreWarningVar = ImagesWorkspaceBoundVar({ imageLoraRestoreWarning }, { imageLoraRestoreWarning = it }),
        pendingGenerationImageRoleVar = ImagesWorkspaceBoundVar({ pendingGenerationImageRole }, { pendingGenerationImageRole = it }),
        pendingUltraFixSubmissionVar = ImagesWorkspaceBoundVar({ pendingUltraFixSubmission }, { pendingUltraFixSubmission = it }),
        imageGenerationStartSignalVar = ImagesWorkspaceBoundVar({ imageGenerationStartSignal }, { imageGenerationStartSignal = it }),
        pendingImagePromptJobVar = ImagesWorkspaceBoundVar({ pendingImagePromptJob }, { pendingImagePromptJob = it }),
        generationImageEditorRequestVar = ImagesWorkspaceBoundVar({ generationImageEditorRequest }, { generationImageEditorRequest = it }),
    )
    ImagesWorkspaceEffectsSection(bindings)
    ImagesWorkspaceProbeEffectsSection(bindings)
    ImagesWorkspaceMainPageSection(bindings)
    ChatImagesWorkspaceOverlayDialogs(bindings)
}

@Composable
private fun rememberImagesWorkspaceUltraFixVars(): ImagesWorkspaceUltraFixVars {
    var enabled by rememberSaveable { mutableStateOf(false) }
    var strengthText by rememberSaveable { mutableStateOf("0.35") }
    var inversionStepsText by rememberSaveable { mutableStateOf("4") }
    var refinementStepsText by rememberSaveable { mutableStateOf("10") }
    var tileSizeText by rememberSaveable { mutableStateOf("512") }
    var tileSizeExplicit by rememberSaveable { mutableStateOf(false) }
    var overlapText by rememberSaveable { mutableStateOf("0.25") }
    return remember {
        ImagesWorkspaceUltraFixVars(
            enabledVar = ImagesWorkspaceBoundVar({ enabled }, { enabled = it }),
            strengthTextVar = ImagesWorkspaceBoundVar({ strengthText }, { strengthText = it }),
            inversionStepsTextVar = ImagesWorkspaceBoundVar({ inversionStepsText }, { inversionStepsText = it }),
            refinementStepsTextVar = ImagesWorkspaceBoundVar({ refinementStepsText }, { refinementStepsText = it }),
            tileSizeTextVar = ImagesWorkspaceBoundVar({ tileSizeText }, { tileSizeText = it }),
            tileSizeExplicitVar = ImagesWorkspaceBoundVar({ tileSizeExplicit }, { tileSizeExplicit = it }),
            overlapTextVar = ImagesWorkspaceBoundVar({ overlapText }, { overlapText = it }),
        )
    }
}

private class ImagesWorkspaceUltraFixVars(
    val enabledVar: ImagesWorkspaceBoundVar<Boolean>,
    val strengthTextVar: ImagesWorkspaceBoundVar<String>,
    val inversionStepsTextVar: ImagesWorkspaceBoundVar<String>,
    val refinementStepsTextVar: ImagesWorkspaceBoundVar<String>,
    val tileSizeTextVar: ImagesWorkspaceBoundVar<String>,
    val tileSizeExplicitVar: ImagesWorkspaceBoundVar<Boolean>,
    val overlapTextVar: ImagesWorkspaceBoundVar<String>,
)

@Composable
private fun ChatImagesWorkspaceOverlayDialogs(
    bindings: ImagesWorkspaceOverlayBindings,
) {
    val ultraFixConfirmTitle = stringResource(R.string.chat_images_workspace_overlay_ultrafix_confirm_title)
    val ultraFixConfirmAction = stringResource(R.string.chat_images_workspace_overlay_ultrafix_confirm_action)
    val dialogCancelLabel = stringResource(R.string.chat_images_workspace_overlay_cancel)
    with(bindings) {
        generationImageEditorRequest?.let { editorRequest ->
            SmoothRightToLeftPage(
                visible = true,
                onDismiss = { generationImageEditorRequest = null }
            ) { pageModifier, closePage ->
                GenerationImageEditorScreen(
                    request = editorRequest,
                    onBack = closePage,
                    onCropConfirmed = { role, ownedUri ->
                        imageInputRestoreWarning = null
                        if (role == "control") {
                            imageControlUri = ownedUri
                        } else {
                            imageInputUri = ownedUri
                            imageMaskUri = null
                        }
                        closePage()
                    },
                    onMaskConfirmed = { ownedUris ->
                        imageInputRestoreWarning = null
                        imageInputUri = ownedUris.inputUri
                        imageMaskUri = ownedUris.maskUri
                        closePage()
                    },
                    modifier = pageModifier
                )
            }
        }

        pendingUltraFixSubmission?.let { (prompt, options) ->
            val ultraFix = requireNotNull(options.ultraFix)
            McaDialog(
                onDismissRequest = { pendingUltraFixSubmission = null },
                title = { Text(ultraFixConfirmTitle) },
                text = {
                    // At 2.0x the two warning paragraphs can exceed the dialog height; keep the
                    // warning scrollable so the confirm/dismiss buttons stay reachable. No
                    // typography, color or default-size change when the content already fits.
                    Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            stringResource(
                                R.string.chat_images_workspace_overlay_ultrafix_confirm_tile_summary,
                                ultraFix.targetWidth,
                                ultraFix.targetHeight
                            )
                        )
                        Text(
                            stringResource(
                                R.string.chat_images_workspace_overlay_ultrafix_confirm_step_ratio,
                                ultraFix.inversionSteps,
                                ultraFix.refinementSteps
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                },
                confirmButton = {
                    McaButton(
                        style = McaButtonStyle.Text,
                        onClick = {
                            pendingUltraFixSubmission = null
                            val admitted = bindings.submitTrackedImagePrompt(prompt, options)
                            if (admitted) {
                                imageGenerationStartSignal++
                            } else {
                                imageGenerationRejectionFallback(imageValidationError)?.let { fallback ->
                                    imageValidationError = fallback
                                }
                            }
                        }
                    ) { Text(ultraFixConfirmAction) }
                },
                dismissButton = {
                    McaButton(style = McaButtonStyle.Text, onClick = { pendingUltraFixSubmission = null }) {
                        Text(dialogCancelLabel)
                    }
                }
            )
        }
    }
}
