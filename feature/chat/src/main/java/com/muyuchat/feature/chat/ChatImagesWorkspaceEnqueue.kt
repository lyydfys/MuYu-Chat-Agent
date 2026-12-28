package com.muyuchat.feature.chat

/**
 * Shown when the image submit callback returns false without publishing a specific reason. The
 * chat image path already ends a rejected request with the equivalent wording
 * (SendChatImageRequestOperations); the image workspace used to drop the rejection entirely, which
 * made a fail-closed admission indistinguishable from an unwired button.
 */
internal const val IMAGE_GENERATE_REJECTED_FALLBACK = "无法开始图片生成，请检查已选模型与生成设置。"

/**
 * Returns the fallback to publish for a rejected submit, or null when a more precise validation
 * error is already visible (never overwrite the owner's concrete reason).
 */
internal fun imageGenerationRejectionFallback(currentValidationError: String?): String? =
    if (currentValidationError == null) IMAGE_GENERATE_REJECTED_FALLBACK else null

internal data class ScopedImageInputs(
    val inputUri: String?,
    val maskUri: String?,
    val controlUri: String?,
    val referenceUris: List<String>,
    val increaseRefIndex: Boolean,
)

/** Strips stale inputs left behind when the user switches between task modes (e.g., Edit -> T2I). */
internal fun scopedImageInputsForTaskMode(
    taskMode: ImageGenerationUiTaskMode,
    inputUri: String?,
    maskUri: String?,
    controlUri: String?,
    referenceUris: List<String>,
    supportsMultiReferenceEdit: Boolean,
    increaseRefIndex: Boolean,
): ScopedImageInputs {
    val allowEditRefs = taskMode == ImageGenerationUiTaskMode.EDIT && supportsMultiReferenceEdit
    return ScopedImageInputs(
        inputUri = inputUri.takeIf {
            taskMode in setOf(
                ImageGenerationUiTaskMode.IMG2IMG,
                ImageGenerationUiTaskMode.INPAINT,
                ImageGenerationUiTaskMode.EDIT,
            )
        },
        maskUri = maskUri.takeIf { taskMode == ImageGenerationUiTaskMode.INPAINT },
        controlUri = controlUri.takeIf { taskMode == ImageGenerationUiTaskMode.CONTROL },
        referenceUris = if (allowEditRefs) referenceUris else emptyList(),
        increaseRefIndex = allowEditRefs && increaseRefIndex,
    )
}

internal fun imagesWorkspaceEnqueueImagePrompt(
    bindings: ImagesWorkspaceOverlayBindings,
    prompt: String,
    notify: (String) -> Unit,
) {
    with(bindings) {
        imageValidationError = null
        val cleanPrompt = prompt.trim()
        fun reject(message: String) {
            imageValidationError = message
            android.util.Log.i("MCA-LocalImage", "workspace rejected mode=$imageTaskMode input=${imageInputUri != null}")
            notify(message)
        }
        if (cleanPrompt.isBlank()) return reject(context.getString(R.string.image_workspace_screens_prompt_required))
        if (imageTaskMode !in selectedImageTaskModes) {
            return reject("当前模型不支持此生成方式")
        }
        val scopedInputs = scopedImageInputsForTaskMode(
            taskMode = imageTaskMode,
            inputUri = imageInputUri,
            maskUri = imageMaskUri,
            controlUri = imageControlUri,
            referenceUris = imageReferenceUrisFromJson(imageReferenceUrisJson),
            supportsMultiReferenceEdit = selectedImageModelChoice?.supportsImageMultiReferenceEdit == true,
            increaseRefIndex = imageIncreaseRefIndex,
        )
        val effectiveInputUri = scopedInputs.inputUri
        val effectiveMaskUri = scopedInputs.maskUri
        val effectiveControlUri = scopedInputs.controlUri
        val referenceUris = scopedInputs.referenceUris
        val requiredInputMissing = when (imageTaskMode) {
            ImageGenerationUiTaskMode.TEXT_TO_IMAGE -> false
            ImageGenerationUiTaskMode.IMG2IMG -> effectiveInputUri == null
            ImageGenerationUiTaskMode.EDIT -> effectiveInputUri == null && referenceUris.isEmpty()
            ImageGenerationUiTaskMode.INPAINT -> effectiveInputUri == null || effectiveMaskUri == null
            ImageGenerationUiTaskMode.CONTROL -> effectiveControlUri == null
        }
        if (requiredInputMissing) {
            return reject("请先选择当前模式需要的图片输入")
        }
        if (selectedImageModelChoice?.isQwenImage21Dmd2 == true &&
            imageTaskMode == ImageGenerationUiTaskMode.EDIT
        ) {
            val totalEditInputs = (if (effectiveInputUri != null) 1 else 0) + referenceUris.size
            if (totalEditInputs > 2) {
                return reject("Qwen-Image-2.1 换装/编辑最多支持 2 张图片（图 1 人物/底图 + 图 2 服装/参考图）")
            }
        }
        // 提交前体检：输入图可能已被删除/权限失效/损坏。必须在这里给出可操作原因并清掉失效引用，
        // 不能等 worker 打开文件时才以 `image_assets/... open failed: ENOENT` 收尾。
        val staleInputs = staleGenerationInputRoles(
            references = mapOf(
                ImageInputRole.INPUT to effectiveInputUri,
                ImageInputRole.MASK to effectiveMaskUri,
                ImageInputRole.CONTROL to effectiveControlUri,
            ),
            reasonOf = { reference -> preflightGenerationImageReference(context, reference) },
        )
        if (staleInputs.isNotEmpty()) {
            clearFailedGenerationInputRoles(this, staleInputs)
            // 体检结论是「资源 id + 角色列表」，文案在 UI 边缘按当前语言渲染。
            val message = staleGenerationInputWarning(staleInputs)?.localizedText(context).orEmpty()
            reject(message)
            return
        }
        if (referenceUris.isNotEmpty()) {
            val validRefs = referenceUris.filter { reference ->
                preflightGenerationImageReference(context, reference) == ImageAssetPreflightReason.OK
            }
            if (validRefs.size != referenceUris.size) {
                imageReferenceUrisJson = imageReferenceUrisToJson(validRefs)
                val staleMsg = staleGenerationInputWarning(listOf(ImageInputRole.INPUT))
                    ?.localizedText(context)
                    .orEmpty()
                reject(staleMsg.ifEmpty { IMAGE_GENERATE_REJECTED_FALLBACK })
                return
            }
        }
        val strengthValue = imageStrengthText.toDoubleOrNull()
        if (imageTaskMode in setOf(
                ImageGenerationUiTaskMode.IMG2IMG,
                ImageGenerationUiTaskMode.INPAINT
            ) && (strengthValue == null || !strengthValue.isFinite() || strengthValue < 0.0 || strengthValue > 1.0)
        ) {
            return reject("重绘强度必须在 [0, 1]")
        }
        val controlStrengthValue = imageControlStrengthText.toDoubleOrNull()
        if (imageTaskMode == ImageGenerationUiTaskMode.CONTROL &&
            (controlStrengthValue == null || !controlStrengthValue.isFinite() || controlStrengthValue < 0.0 || controlStrengthValue > 2.0)
        ) {
            return reject("控制强度必须在 [0, 2]")
        }
        val clipSkipValue = if (supportsImageClipSkip) {
            imageClipSkipText.trim().takeIf(String::isNotEmpty)?.toIntOrNull()
        } else {
            null
        }
        if (supportsImageClipSkip &&
            imageClipSkipText.isNotBlank() &&
            (clipSkipValue == null || clipSkipValue !in -1..32)
        ) {
            return reject("CLIP skip 参数必须为 -1 或 0-32")
        }
        val localControls = selectedImageModelChoice?.takeIf(ChatModelChoice::supportsImageGenerationParameters)
        val widthValue = localControls?.let { imageWidthText.toIntOrNull() }
        val heightValue = localControls?.let { imageHeightText.toIntOrNull() }
        val ultraFixSourceTarget = if (imageUltraFixEnabled &&
            !imageInputDimensionsProbing &&
            imageInputDimensionsUri == imageInputUri &&
            imageInputSourceWidth > 0 && imageInputSourceHeight > 0
        ) {
            localControls?.ultraFixTargetSizeForSourceOrNull(
                imageInputSourceWidth,
                imageInputSourceHeight
            )
        } else {
            null
        }
        val dimensionsValid = if (imageUltraFixEnabled) {
            localControls != null && widthValue != null && heightValue != null &&
                ultraFixSourceTarget != null &&
                widthValue in localControls.imageUltraFixMinWidth..
                    localControls.imageUltraFixMaxWidth &&
                heightValue in localControls.imageUltraFixMinHeight..
                    localControls.imageUltraFixMaxHeight &&
                widthValue >= ultraFixSourceTarget.first &&
                heightValue >= ultraFixSourceTarget.second &&
                widthValue % localControls.imageUltraFixWidthMultiple == 0 &&
                heightValue % localControls.imageUltraFixHeightMultiple == 0 &&
                widthValue.toLong() * heightValue.toLong() <= 64L * 1024L * 1024L
        } else {
            localControls == null || (
                widthValue != null && heightValue != null &&
                    widthValue in localControls.imageMinWidth..localControls.imageMaxWidth &&
                    heightValue in localControls.imageMinHeight..localControls.imageMaxHeight &&
                    widthValue % localControls.imageWidthMultiple == 0 &&
                    heightValue % localControls.imageHeightMultiple == 0
                )
        }
        if (!dimensionsValid) {
            val message = when {
                imageUltraFixEnabled && imageInputDimensionsProbing ->
                    "正在检查 UltraFix 源图尺寸，请稍后重试"
                imageUltraFixEnabled && ultraFixSourceTarget == null ->
                    "无法为当前源图选择不缩小的 UltraFix 目标，请先裁剪图片"
                imageUltraFixEnabled && ultraFixSourceTarget != null &&
                    widthValue != null && heightValue != null &&
                    (widthValue < ultraFixSourceTarget.first || heightValue < ultraFixSourceTarget.second) ->
                    "UltraFix 目标尺寸不能小于源图"
                else -> "图片尺寸不符合当前模型的范围或步进要求"
            }
            reject(message)
            return
        }
        val stepsValue = localControls?.let { imageStepsText.toIntOrNull() }
        if (localControls != null && (
                stepsValue == null ||
                    stepsValue !in localControls.imageMinSteps..localControls.imageMaxSteps
                )
        ) {
            reject(
                if (localControls.imageMinSteps == localControls.imageMaxSteps) {
                    "当前模型只支持 ${localControls.imageMinSteps} 步采样"
                } else {
                    "采样步数必须为 ${localControls.imageMinSteps}-${localControls.imageMaxSteps}"
                }
            )
            return
        }
        val cfgScaleValue = localControls?.let { imageCfgScaleText.toDoubleOrNull() }
        if (localControls != null &&
            (cfgScaleValue == null || !cfgScaleValue.isFinite() ||
                cfgScaleValue < localControls.imageMinCfgScale ||
                cfgScaleValue > localControls.imageMaxCfgScale)
        ) {
            val reason = if (localControls.imageMinCfgScale == localControls.imageMaxCfgScale) {
                "当前模型只支持 CFG ${imageCfgBoundText(localControls.imageMinCfgScale)}"
            } else {
                "CFG 必须为 ${imageCfgBoundText(localControls.imageMinCfgScale)}-" +
                    "${imageCfgBoundText(localControls.imageMaxCfgScale)} 的有限数值"
            }
            return reject(reason)
        }
        val seedValue = localControls?.let {
            imageSeedText.trim().takeIf(String::isNotEmpty)?.toIntOrNull()
        }
        if (localControls != null && imageSeedText.isNotBlank() &&
            (seedValue == null || seedValue < 0)
        ) {
            return reject("Seed 必须为非负 32 位整数")
        }
        val sampleMethodValue = localControls?.let { imageSampler.trim() }
        if (localControls != null && (
                sampleMethodValue.isNullOrBlank() ||
                    sampleMethodValue !in selectedImageSupportedSamplers
                )
        ) {
            return reject("当前采样器不可用，请选择模型支持的采样器")
        }
        val loraSelections = if (supportsImageLora) {
            val availableIds = state.imageLoras.mapTo(mutableSetOf(), ImageLoraUiItem::id)
            val drafts = imageLoraDraftsFromJson(imageLoraDraftJson)
            if (drafts.any { it.id !in availableIds }) {
                reject("所选 LoRA 已删除，请重新选择")
                return
            }
            val invalid = drafts.firstOrNull { draft ->
                val value = draft.multiplierText.toDoubleOrNull()
                value == null || !value.isFinite() || value !in -4.0..4.0 ||
                    kotlin.math.abs(value) < 0.01
            }
            if (invalid != null) {
                reject("LoRA 倍率必须在 [-4, -0.01] 或 [0.01, 4]")
                return
            }
            drafts.map { draft ->
                ImageGenerationUiLoraSelection(
                    id = draft.id,
                    multiplier = requireNotNull(draft.multiplierText.toDoubleOrNull())
                )
            }
        } else {
            emptyList()
        }
        val textualInversionIds = if (supportsImageTextualInversion) {
            val requestedIds = imageTextualInversionIdsFromJson(imageTextualInversionIdsJson)
            if (requestedIds.isNotEmpty() && state.imageTextualInversionImporting) {
                reject("Textual Inversion 库仍在加载或更新，请稍后重试")
                return
            }
            val availableById = state.imageTextualInversions
                .filter { artifact ->
                    artifact.isSupportedBy(supportedImageTextualInversionFormats)
                }
                .associateBy(ImageTextualInversionUiItem::id)
            requestedIds.also { ids ->
                if (ids.size > 8 || ids.any { it !in availableById }) {
                    reject("所选 Textual Inversion 已失效，请重新选择")
                    return
                }
                val missingTriggers = ids.mapNotNull(availableById::get).map { it.trigger }
                    .filterNot { trigger ->
                        imagePromptContainsTextualInversionTrigger(cleanPrompt, trigger) ||
                            imagePromptContainsTextualInversionTrigger(imageNegativePrompt, trigger)
                    }
                if (missingTriggers.isNotEmpty()) {
                    reject("请在提示词中保留触发词：${missingTriggers.take(3).joinToString()}")
                    return
                }
            }
        } else {
            emptyList()
        }
        val ultraFixOptions = if (imageUltraFixEnabled) {
            if (!supportsImageUltraFix || selectedImageModelChoice?.cloud == true ||
                imageTaskMode != ImageGenerationUiTaskMode.IMG2IMG ||
                imageInputUri == null || widthValue == null || heightValue == null ||
                localControls == null
            ) {
                reject("当前输入或模型不能执行 UltraFix")
                return
            }
            val ultraStrength = imageUltraFixStrengthText.toDoubleOrNull()
            val totalSteps = imageUltraFixRefinementStepsText.toIntOrNull()
            val requestedInversionSteps = imageUltraFixInversionStepsText.toIntOrNull()
            val tileSize = imageUltraFixTileSizeText.toIntOrNull()
            val overlap = imageUltraFixOverlapText.toDoubleOrNull()
            val expectedInversionSteps = if (ultraStrength != null && totalSteps != null &&
                ultraStrength.isFinite() && totalSteps > 0
            ) {
                imageGenerationUltraFixDenoisingTailStepCount(totalSteps, ultraStrength)
            } else {
                -1
            }
            if (ultraStrength == null || !ultraStrength.isFinite() || ultraStrength <= 0.0 || ultraStrength > 1.0 ||
                totalSteps == null || totalSteps !in 1..IMAGE_GENERATION_ULTRAFIX_MAX_REFINEMENT_STEPS ||
                requestedInversionSteps == null || requestedInversionSteps !in
                    1..minOf(IMAGE_GENERATION_ULTRAFIX_MAX_DENOISING_STEPS, totalSteps) ||
                requestedInversionSteps != expectedInversionSteps ||
                tileSize == null || tileSize !in 128..2048 ||
                tileSize % localControls.imageUltraFixWidthMultiple != 0 ||
                tileSize % localControls.imageUltraFixHeightMultiple != 0 ||
                (localControls.imageUltraFixRequiredTileSize > 0 &&
                    tileSize != localControls.imageUltraFixRequiredTileSize) ||
                tileSize > minOf(widthValue, heightValue) ||
                overlap == null || !overlap.isFinite() || overlap !in 0.0..0.5
            ) {
                reject("UltraFix 参数不符合执行合同")
                return
            }
            ImageGenerationUiUltraFixOptions(
                targetWidth = widthValue,
                targetHeight = heightValue,
                strength = ultraStrength,
                inversionSteps = expectedInversionSteps,
                refinementSteps = totalSteps,
                tileSize = tileSize,
                overlap = overlap,
            )
        } else {
            null
        }
        val previewRequest = imageGenerationUiPreviewRequestOrNull(
            model = selectedImageModelChoice,
            enabled = imageLivePreviewEnabled && ultraFixOptions == null,
            interval = imageLivePreviewInterval
        )
        val generationOptions = ImageGenerationUiOptions(
                taskMode = imageTaskMode,
                negativePrompt = if (!supportsImageNegativePrompt) {
                    null
                } else {
                    imageNegativePrompt.takeIf(String::isNotBlank)
                        ?: if (imageDisableModelNegativePrompt) "" else null
                },
                inputImageUri = effectiveInputUri,
                maskImageUri = effectiveMaskUri,
                controlImageUri = effectiveControlUri,
                referenceImageUris = referenceUris,
                increaseRefIndex = scopedInputs.increaseRefIndex,
                useConvRotWeight = if (selectedImageModelChoice?.supportsImageConvRotWeight == true) {
                    imageUseConvRotWeight
                } else {
                    null
                },
                qwenWeightVariant = imageQwenWeightVariant?.takeIf { variantId ->
                    selectedImageModelChoice?.qwenWeightVariants?.any { it.id == variantId && it.installed } == true
                },
                strength = if (imageTaskMode in setOf(
                        ImageGenerationUiTaskMode.IMG2IMG,
                        ImageGenerationUiTaskMode.INPAINT
                    )
                ) ultraFixOptions?.strength ?: strengthValue else null,
                controlStrength = if (imageTaskMode == ImageGenerationUiTaskMode.CONTROL) {
                    controlStrengthValue
                } else {
                    null
                },
                clipSkip = clipSkipValue,
                batchCount = if (ultraFixOptions != null) 1 else
                    imageBatchCount.coerceIn(1, maxImageBatchCount),
                loras = loraSelections,
                vaeTileSize = ultraFixOptions?.tileSize
                    ?: if (supportsImageVaeTiling && imageVaeTilingEnabled) {
                        selectedImageModelChoice?.imageDefaultVaeTileSize
                    } else {
                        null
                    },
                vaeTileOverlap = ultraFixOptions?.overlap
                    ?: if (supportsImageVaeTiling && imageVaeTilingEnabled) {
                        selectedImageModelChoice?.imageDefaultVaeTileOverlap
                    } else {
                        null
                    },
                width = widthValue,
                height = heightValue,
                steps = ultraFixOptions?.refinementSteps ?: stepsValue,
                cfgScale = cfgScaleValue,
                seed = seedValue,
                sampleMethod = sampleMethodValue,
                backendMode = if (selectedImageModelChoice?.isQwenImage21Dmd2 == true) {
                    imageQwenBackendMode.takeIf { it.isNotBlank() && it != "auto" }
                } else {
                    null
                },
                previewMode = previewRequest?.mode,
                previewInterval = previewRequest?.interval,
                textualInversionIds = textualInversionIds,
                ultraFix = ultraFixOptions,
            )
        if (ultraFixOptions != null) {
            pendingUltraFixSubmission = cleanPrompt to generationOptions
        } else {
            val admitted = submitTrackedImagePrompt(cleanPrompt, generationOptions)
            android.util.Log.i("MCA-LocalImage", "workspace submit mode=$imageTaskMode input=${effectiveInputUri != null} refs=${referenceUris.size} admitted=$admitted")
            if (admitted) {
                imageGenerationStartSignal++
            } else {
                imageGenerationRejectionFallback(imageValidationError)?.let { fallback ->
                    reject(fallback)
                }
            }
        }
        imagePrompt = cleanPrompt
    }
}

/**
 * 清掉体检/失败后确认不可用的输入引用，并复位尺寸探针，避免下一次提交继续引用失效文件。
 *
 * 只清角色，不动提示词、模型与参数；警告文案由调用方决定（体检用「请重新选择」，失败结算用
 * 「已清除失效的…」）。
 */
internal fun clearFailedGenerationInputRoles(
    bindings: ImagesWorkspaceOverlayBindings,
    roles: List<ImageInputRole>,
) {
    with(bindings) {
        if (ImageInputRole.INPUT in roles) {
            imageInputUri = null
            imageInputDimensionsUri = null
            imageInputSourceWidth = 0
            imageInputSourceHeight = 0
            imageInputDimensionsProbing = false
            imageInputDimensionsProbeFailed = false
        }
        if (ImageInputRole.MASK in roles) imageMaskUri = null
        if (ImageInputRole.CONTROL in roles) imageControlUri = null
    }
}

private fun imageCfgBoundText(value: Double): String =
    value.toString().trimEnd('0').trimEnd('.').ifEmpty { "0" }
