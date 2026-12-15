package com.muyuchat.feature.chat
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaChip
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaShape
import com.muyuchat.core.designsystem.McaTextField
import com.muyuchat.core.designsystem.McaTonal

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll


import com.muyuchat.feature.chat.ImeAwareAlertDialog as AlertDialog
import com.muyuchat.core.designsystem.McaChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape






import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.muyuchat.feature.chat.R
import androidx.compose.ui.semantics.Role as SemanticsRole
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import com.muyuchat.core.designsystem.McaIconSize

@Composable
internal fun ImageInputTaskModePanel(
    taskMode: ImageGenerationUiTaskMode,
    selectedModelIsCloud: Boolean,
    supportedTaskModes: Set<ImageGenerationUiTaskMode>,
    supportsClipSkip: Boolean = false,
    supportsVaeTiling: Boolean = false,
    supportsLora: Boolean,
    loraRestoreWarning: String?,
    onAcceptLoraRestore: () -> Unit,
    inputImageUri: String?,
    maskImageUri: String?,
    controlImageUri: String?,
    referenceImageUris: List<String> = emptyList(),
    increaseRefIndex: Boolean = false,
    supportsMultiReferenceEdit: Boolean = false,
    inputRestoreWarning: String?,
    strengthText: String,
    controlStrengthText: String,
    clipSkipText: String,
    vaeTilingEnabled: Boolean,
    onTaskModeChange: (ImageGenerationUiTaskMode) -> Unit,
    onPickImageRole: (String) -> Unit,
    onCropImageRole: (String) -> Unit,
    onDrawImageMask: () -> Unit,
    onSketchImage: () -> Unit = {},
    onClearImageRole: (String) -> Unit,
    onStrengthTextChange: (String) -> Unit,
    onControlStrengthTextChange: (String) -> Unit,
    onIncreaseRefIndexChange: (Boolean) -> Unit = {},
) {
    // i18n: stringResource 只能在 composable 作用域里取。下面几个角色标题与强度标签在多个
    // 任务模式分支里复用，统一在面板顶层取好再引用。
    val inputImageLabel = stringResource(R.string.image_input_generation_panels_input_image_role_label)
    val maskLabel = stringResource(R.string.image_input_generation_panels_mask_role_label)
    val controlImageLabel = stringResource(R.string.image_input_generation_panels_control_image_role_label)
    val redrawStrengthLabel = stringResource(R.string.image_input_generation_panels_redraw_strength_label)
    val controlStrengthLabel = stringResource(R.string.image_input_generation_panels_control_strength_label)
            Text(
                stringResource(R.string.image_input_generation_panels_task_mode_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            inputRestoreWarning?.let { warning ->
                Text(
                    warning,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            loraRestoreWarning?.let { warning ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        warning,
                        modifier = Modifier.weight(1f),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                    McaButton(style = McaButtonStyle.Text,onClick = onAcceptLoraRestore) {
                        Text(
                            if (supportsLora) {
                                stringResource(R.string.image_input_generation_panels_continue_with_current_selection)
                            } else {
                                stringResource(R.string.image_input_generation_panels_continue_without_lora)
                            }
                        )
                    }
                }
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(
                    ImageGenerationUiTaskMode.entries.filter(supportedTaskModes::contains),
                    key = { it.name }
                ) { mode ->
                    McaChip(
                        selected = mode == taskMode,
                        onClick = { onTaskModeChange(mode) },
                        label = { Text(mode.label) }
                    )
                }
            }
            if (selectedModelIsCloud && (
                    taskMode !in supportedTaskModes ||
                        (!supportsClipSkip && clipSkipText.isNotBlank()) ||
                        (!supportsVaeTiling && vaeTilingEnabled)
                    )
            ) {
                Text(
                    stringResource(R.string.image_input_generation_panels_cloud_connector_limitation_notice),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            when (taskMode) {
                ImageGenerationUiTaskMode.TEXT_TO_IMAGE -> Unit
                ImageGenerationUiTaskMode.IMG2IMG -> {
                    ImageInputRoleRow(
                        inputImageLabel,
                        "input",
                        inputImageUri,
                        onPickImageRole,
                        onClearImageRole,
                        onEdit = onCropImageRole
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        McaButton(
                            style = McaButtonStyle.Text,
                            onClick = onSketchImage,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(
                                McaIcons.Edit,
                                contentDescription = null,
                                modifier = Modifier.size(McaIconSize.S)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                stringResource(
                                    if (inputImageUri == null) {
                                        R.string.image_editor_sketch_open_blank_action
                                    } else {
                                        R.string.image_editor_sketch_edit_action
                                    }
                                )
                            )
                        }
                    }
                    ImageStrengthField(redrawStrengthLabel, strengthText, onStrengthTextChange)
                }
                ImageGenerationUiTaskMode.EDIT -> {
                    ImageInputRoleRow(
                        inputImageLabel,
                        "input",
                        inputImageUri,
                        onPickImageRole,
                        onClearImageRole,
                        onEdit = onCropImageRole
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        McaButton(
                            style = McaButtonStyle.Text,
                            onClick = onSketchImage,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(
                                McaIcons.Edit,
                                contentDescription = null,
                                modifier = Modifier.size(McaIconSize.S)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                stringResource(
                                    if (inputImageUri == null) {
                                        R.string.image_editor_sketch_open_blank_action
                                    } else {
                                        R.string.image_editor_sketch_edit_action
                                    }
                                )
                            )
                        }
                    }
                    if (supportsMultiReferenceEdit) {
                        ImageReferenceImagesPanel(
                            referenceImageUris = referenceImageUris,
                            increaseRefIndex = increaseRefIndex,
                            onPickImageRole = onPickImageRole,
                            onClearImageRole = onClearImageRole,
                            onIncreaseRefIndexChange = onIncreaseRefIndexChange,
                        )
                    }
                }
                ImageGenerationUiTaskMode.INPAINT -> {
                    ImageInputRoleRow(
                        inputImageLabel,
                        "input",
                        inputImageUri,
                        onPickImageRole,
                        onClearImageRole,
                        onEdit = onCropImageRole
                    )
                    ImageInputRoleRow(maskLabel, "mask", maskImageUri, onPickImageRole, onClearImageRole)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
                    ) {
                        McaButton(
                            style = McaButtonStyle.Text,
                            onClick = onSketchImage,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(
                                McaIcons.Edit,
                                contentDescription = null,
                                modifier = Modifier.size(McaIconSize.S)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                stringResource(
                                    if (inputImageUri == null) {
                                        R.string.image_editor_sketch_open_blank_action
                                    } else {
                                        R.string.image_editor_sketch_edit_action
                                    }
                                )
                            )
                        }
                        McaButton(style = McaButtonStyle.Text,
                            onClick = onDrawImageMask,
                            enabled = inputImageUri != null,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(
                                McaIcons.Edit,
                                contentDescription = null,
                                modifier = Modifier.size(McaIconSize.S)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.image_input_generation_panels_draw_mask_action))
                        }
                    }
                    ImageStrengthField(redrawStrengthLabel, strengthText, onStrengthTextChange)
                }
                ImageGenerationUiTaskMode.CONTROL -> {
                    ImageInputRoleRow(
                        controlImageLabel,
                        "control",
                        controlImageUri,
                        onPickImageRole,
                        onClearImageRole,
                        onEdit = onCropImageRole
                    )
                    ImageStrengthField(controlStrengthLabel, controlStrengthText, onControlStrengthTextChange)
                }
            }
}

@Composable
internal fun ImageInputGenerationParametersPanel(
    taskMode: ImageGenerationUiTaskMode,
    selectedModelIsCloud: Boolean,
    executionModel: ChatModelChoice?,
    loras: List<ImageLoraUiItem>,
    selectedLoras: List<ImageGenerationUiLoraDraft>,
    ultraFixEnabled: Boolean,
    widthText: String,
    heightText: String,
    stepsText: String,
    cfgScaleText: String,
    seedText: String,
    sampler: String,
    onWidthTextChange: (String) -> Unit,
    onHeightTextChange: (String) -> Unit,
    onStepsTextChange: (String) -> Unit,
    onCfgScaleTextChange: (String) -> Unit,
    onSeedTextChange: (String) -> Unit,
    onSamplerChange: (String) -> Unit,
    useConvRotWeight: Boolean? = null,
    onUseConvRotWeightChange: (Boolean?) -> Unit = {},
) {
    // i18n: 宽高输入框的支撑文案在宽、高两处各用一次，先在 composable 顶层取好。
    val runtimeSizeCombinationHint =
        stringResource(R.string.image_input_generation_panels_runtime_size_combination_hint)
    val modelFixedSizeHint = stringResource(R.string.image_input_generation_panels_model_fixed_size_hint)
            if (executionModel?.supportsImageGenerationParameters == true) {
                if (executionModel.cloud) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = McaTonal.fill(),
                        shape = McaShape.CardAction,
                        border = McaHairline.stroke()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = McaIcons.Tune,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(McaIconSize.Xs)
                            )
                            Text(
                                text = stringResource(R.string.image_input_generation_panels_remote_full_controls_badge),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                val isQwenImage21Model = executionModel.isQwenImage21Model()
                val displayedMinWidth = if (ultraFixEnabled) {
                    executionModel.imageUltraFixMinWidth
                } else {
                    executionModel.imageMinWidth
                }
                val displayedMaxWidth = if (ultraFixEnabled) {
                    executionModel.imageUltraFixMaxWidth
                } else {
                    executionModel.imageMaxWidth
                }
                val displayedMinHeight = if (ultraFixEnabled) {
                    executionModel.imageUltraFixMinHeight
                } else {
                    executionModel.imageMinHeight
                }
                val displayedMaxHeight = if (ultraFixEnabled) {
                    executionModel.imageUltraFixMaxHeight
                } else {
                    executionModel.imageMaxHeight
                }
                val displayedWidthMultiple = if (ultraFixEnabled) {
                    executionModel.imageUltraFixWidthMultiple
                } else {
                    executionModel.imageWidthMultiple
                }
                val displayedHeightMultiple = if (ultraFixEnabled) {
                    executionModel.imageUltraFixHeightMultiple
                } else {
                    executionModel.imageHeightMultiple
                }
                val fixedWidth = displayedMinWidth == displayedMaxWidth
                val fixedHeight = displayedMinHeight == displayedMaxHeight
                if (isQwenImage21Model) {
                    Text(
                        stringResource(R.string.image_input_generation_panels_qwen_image_21_preset_sizes_hint),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (!fixedWidth && !fixedHeight && !isQwenImage21Model && !ultraFixEnabled) {
                    ImageAspectRatioPresetsRow(
                        defaultWidth = executionModel.imageDefaultWidth,
                        defaultHeight = executionModel.imageDefaultHeight,
                        minWidth = displayedMinWidth,
                        maxWidth = displayedMaxWidth,
                        minHeight = displayedMinHeight,
                        maxHeight = displayedMaxHeight,
                        widthMultiple = displayedWidthMultiple,
                        heightMultiple = displayedHeightMultiple,
                        currentWidth = widthText.toIntOrNull(),
                        currentHeight = heightText.toIntOrNull(),
                        onSelectSize = { width, height ->
                            onWidthTextChange(width.toString())
                            onHeightTextChange(height.toString())
                        }
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    McaTextField(
                        value = widthText,
                        onValueChange = { value -> if (!fixedWidth) onWidthTextChange(value) },
                        label = { Text(stringResource(R.string.image_input_generation_panels_width_label)) },
                        supportingText = {
                            Text(
                                if (isQwenImage21Model) {
                                    runtimeSizeCombinationHint
                                } else if (fixedWidth) {
                                    modelFixedSizeHint
                                } else {
                                    "$displayedMinWidth-$displayedMaxWidth / $displayedWidthMultiple"
                                }
                            )
                        },
                        singleLine = true,
                        readOnly = fixedWidth,
                        modifier = Modifier.weight(1f).testTag("image.width")
                    )
                    McaTextField(
                        value = heightText,
                        onValueChange = { value -> if (!fixedHeight) onHeightTextChange(value) },
                        label = { Text(stringResource(R.string.image_input_generation_panels_height_label)) },
                        supportingText = {
                            Text(
                                if (isQwenImage21Model) {
                                    runtimeSizeCombinationHint
                                } else if (fixedHeight) {
                                    modelFixedSizeHint
                                } else {
                                    "$displayedMinHeight-$displayedMaxHeight / $displayedHeightMultiple"
                                }
                            )
                        },
                        singleLine = true,
                        readOnly = fixedHeight,
                        modifier = Modifier.weight(1f).testTag("image.height")
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    McaTextField(
                        value = stepsText,
                        onValueChange = onStepsTextChange,
                        label = { Text(stringResource(R.string.image_input_generation_panels_steps_label)) },
                        supportingText = {
                            Text("${executionModel.imageMinSteps}-${executionModel.imageMaxSteps}")
                        },
                        singleLine = true,
                        modifier = Modifier.weight(1f).testTag("image.steps")
                    )
                    McaTextField(
                        value = cfgScaleText,
                        onValueChange = onCfgScaleTextChange,
                        label = { Text("CFG") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    McaTextField(
                        value = seedText,
                        onValueChange = onSeedTextChange,
                        label = { Text("Seed") },
                        placeholder = { Text(stringResource(R.string.image_input_generation_panels_seed_random_placeholder)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f).testTag("image.seed")
                    )
                }
                if (executionModel.isQwenImage21Gguf) {
                    val viggleIncluded = selectedLoras.any { selection ->
                        loras.any { adapter ->
                            adapter.id == selection.id && adapter.isQwenImage21ViggleV021
                        }
                    }
                    val viggleSelected = viggleIncluded && selectedLoras.size == 1 &&
                        selectedLoras.single().multiplierText.toDoubleOrNull() == 1.0
                    Text(
                        when {
                            !viggleIncluded ->
                                stringResource(R.string.image_input_generation_panels_viggle_lora_not_enabled_hint)
                            !viggleSelected ->
                                stringResource(
                                    R.string.image_input_generation_panels_viggle_lora_needs_single_selection_hint
                                )
                            cfgScaleText.toDoubleOrNull() != 1.0 ->
                                stringResource(R.string.image_input_generation_panels_viggle_lora_requires_cfg_one_hint)
                            stepsText.toIntOrNull() == 4 ->
                                stringResource(R.string.image_input_generation_panels_viggle_lora_four_step_hint)
                            stepsText.toIntOrNull()?.let { it in 5..8 } == true ->
                                stringResource(
                                    R.string.image_input_generation_panels_viggle_lora_distilled_schedule_hint
                                )
                            else ->
                                stringResource(
                                    R.string.image_input_generation_panels_viggle_lora_native_scheduler_hint
                                )
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Text(
                    stringResource(R.string.image_input_generation_panels_sampler_label),
                    style = MaterialTheme.typography.labelMedium
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(executionModel.imageSupportedSamplersForTask(taskMode), key = { it }, contentType = { "sampler_chip" }) { method ->
                        McaChip(
                            selected = method == sampler,
                            onClick = { onSamplerChange(method) },
                            label = { Text(method) }
                        )
                    }
                }
                if (!executionModel.cloud && executionModel.supportsImageConvRotWeight) {
                    val convRotSelected = useConvRotWeight == true
                    McaChip(
                        selected = convRotSelected,
                        onClick = { onUseConvRotWeightChange(if (convRotSelected) null else true) },
                        label = { Text(stringResource(R.string.image_input_generation_panels_convrot_npu_weight_label)) }
                    )
                    Text(
                        stringResource(R.string.image_input_generation_panels_convrot_npu_weight_hint),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
}

@Composable
internal fun ImageInputUltraFixPanel(
    taskMode: ImageGenerationUiTaskMode,
    executionModel: ChatModelChoice?,
    supportsClipSkip: Boolean,
    supportsVaeTiling: Boolean,
    supportsUltraFix: Boolean,
    inputImageUri: String?,
    inputImageWidth: Int,
    inputImageHeight: Int,
    clipSkipText: String,
    vaeTilingEnabled: Boolean,
    ultraFixEnabled: Boolean,
    ultraFixStrengthText: String,
    ultraFixInversionStepsText: String,
    ultraFixRefinementStepsText: String,
    ultraFixTileSizeText: String,
    ultraFixOverlapText: String,
    onClipSkipTextChange: (String) -> Unit,
    onVaeTilingEnabledChange: (Boolean) -> Unit,
    onUltraFixEnabledChange: (Boolean) -> Boolean,
    onResetUltraFix: () -> Unit,
    onUltraFixDenoisingStepsTextChange: (String) -> Unit,
    onUltraFixRefinementStepsTextChange: (String) -> Unit,
    onUltraFixTileSizeTextChange: (String) -> Unit,
    onUltraFixOverlapTextChange: (String) -> Unit,
    ultraFixInputReady: Boolean,
    onImportExternalUltrafixPhoto: ((ownedUri: String, targetWidth: Int, targetHeight: Int) -> Unit)? = null,
    onPreUpscaleExternalUltrafixPhoto: ((ownedUri: String) -> Unit)? = null,
) {
            var showUltrafixImportDialog by rememberSaveable { mutableStateOf(false) }
            if (supportsClipSkip || supportsVaeTiling) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (supportsClipSkip) {
                        McaTextField(
                            value = clipSkipText,
                            onValueChange = onClipSkipTextChange,
                            label = { Text("CLIP skip") },
                            placeholder = { Text(stringResource(R.string.image_input_generation_panels_model_default_placeholder)) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (supportsVaeTiling) {
                        McaChip(
                            selected = vaeTilingEnabled,
                            onClick = { onVaeTilingEnabledChange(!vaeTilingEnabled) },
                            enabled = !ultraFixEnabled,
                            label = { Text(stringResource(R.string.image_input_generation_panels_vae_tiling_label)) }
                        )
                    }
                }
            }
            if (supportsUltraFix &&
                onImportExternalUltrafixPhoto != null &&
                (taskMode == ImageGenerationUiTaskMode.TEXT_TO_IMAGE || taskMode == ImageGenerationUiTaskMode.IMG2IMG)
            ) {
                McaButton(
                    style = McaButtonStyle.Outlined,
                    onClick = { showUltrafixImportDialog = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.image_input_generation_panels_ultrafix_import_action))
                }
            }
            if (showUltrafixImportDialog && onImportExternalUltrafixPhoto != null) {
                ImageUltrafixImportDialog(
                    requiredTileSize = executionModel?.imageUltraFixRequiredTileSize ?: 512,
                    onDismiss = { showUltrafixImportDialog = false },
                    onConfirmUltrafixSource = onImportExternalUltrafixPhoto,
                    onPreUpscale2x = { ownedUri -> onPreUpscaleExternalUltrafixPhoto?.invoke(ownedUri) }
                )
            }
            if (supportsUltraFix && taskMode == ImageGenerationUiTaskMode.IMG2IMG) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    McaChip(
                        selected = ultraFixEnabled,
                        onClick = { onUltraFixEnabledChange(!ultraFixEnabled) },
                        enabled = ultraFixEnabled || ultraFixInputReady,
                        label = { Text("UltraFix") }
                    )
                    if (!ultraFixEnabled && !ultraFixInputReady) {
                        Text(
                            when {
                                inputImageUri == null ->
                                    stringResource(
                                        R.string.image_input_generation_panels_ultra_fix_need_source_image_hint
                                    )
                                inputImageWidth <= 0 || inputImageHeight <= 0 ->
                                    stringResource(
                                        R.string.image_input_generation_panels_ultra_fix_waiting_for_size_hint
                                    )
                                else ->
                                    stringResource(
                                        R.string.image_input_generation_panels_ultra_fix_source_out_of_range_hint
                                    )
                            },
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    if (ultraFixEnabled) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            McaTextField(
                                value = ultraFixRefinementStepsText,
                                onValueChange = onUltraFixRefinementStepsTextChange,
                                label = { Text(stringResource(R.string.image_input_generation_panels_total_refinement_steps_label)) },
                                supportingText = { Text("1-20") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            McaTextField(
                                value = ultraFixInversionStepsText,
                                onValueChange = onUltraFixDenoisingStepsTextChange,
                                label = { Text(stringResource(R.string.image_input_generation_panels_actual_denoising_steps_label)) },
                                supportingText = {
                                    val maximum = ultraFixRefinementStepsText.toIntOrNull()
                                        ?.coerceIn(1, IMAGE_GENERATION_ULTRAFIX_MAX_REFINEMENT_STEPS)
                                        ?.let { steps ->
                                            minOf(
                                                IMAGE_GENERATION_ULTRAFIX_MAX_DENOISING_STEPS,
                                                steps,
                                            )
                                        }
                                        ?: IMAGE_GENERATION_ULTRAFIX_MAX_DENOISING_STEPS
                                    Text("1-$maximum · strength $ultraFixStrengthText")
                                },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            McaTextField(
                                value = ultraFixTileSizeText,
                                onValueChange = onUltraFixTileSizeTextChange,
                                label = { Text(stringResource(R.string.image_input_generation_panels_tile_size_label)) },
                                supportingText = {
                                    // i18n: `?.let {}` 不是 composable 作用域，取值先完成，
                                    // 再在 Text 的参数位置取 stringResource。
                                    val requiredTileSize = executionModel?.imageUltraFixRequiredTileSize
                                        ?.takeIf { it > 0 }
                                    Text(
                                        if (requiredTileSize != null) {
                                            stringResource(
                                                R.string.image_input_generation_panels_tile_size_fixed_by_model,
                                                requiredTileSize,
                                            )
                                        } else {
                                            "128-2048 / 8"
                                        }
                                    )
                                },
                                readOnly = executionModel?.imageUltraFixRequiredTileSize
                                    ?.let { it > 0 } == true,
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            McaTextField(
                                value = ultraFixOverlapText,
                                onValueChange = onUltraFixOverlapTextChange,
                                label = { Text(stringResource(R.string.image_input_generation_panels_overlap_ratio_label)) },
                                supportingText = { Text("0-0.5") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        McaButton(style = McaButtonStyle.Text,
                            onClick = onResetUltraFix
                        ) {
                            Icon(
                                McaIcons.Replay,
                                contentDescription = null,
                                modifier = Modifier.size(McaIconSize.S)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(stringResource(R.string.image_input_generation_panels_restore_defaults_action))
                        }
                    }
                }
            }
}
