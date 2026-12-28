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
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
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
import com.muyuchat.core.designsystem.LocalMcaDarkTheme
import com.muyuchat.core.designsystem.McaIconSize

@OptIn(ExperimentalLayoutApi::class)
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
    isQwenImage21Model: Boolean = false,
    isQwenImage21Dmd2: Boolean = false,
    isQwenImage21Gguf: Boolean = false,
    hasQwenDmd2EditComponents: Boolean = false,
    qwenWeightVariants: List<ChatQwenWeightVariantChoice> = emptyList(),
    qwenWeightVariant: String? = null,
    onQwenWeightVariantChange: (String?) -> Unit = {},
    onDownloadQwenWeightVariant: (String) -> Unit = {},
    qwenBackendMode: String = "auto",
    onQwenBackendModeChange: (String) -> Unit = {},
    onDownloadQwenEditPack: () -> Unit = {},
    widthText: String = "",
    heightText: String = "",
    stepsText: String = "",
    onWidthTextChange: (String) -> Unit = {},
    onHeightTextChange: (String) -> Unit = {},
    onStepsTextChange: (String) -> Unit = {},
    qwenVersionModels: List<ChatModelChoice> = emptyList(),
    selectedModelId: String? = null,
    onSelectModel: (String) -> Unit = {},
    onOpenModels: () -> Unit = {},
    loras: List<ImageLoraUiItem> = emptyList(),
    selectedLoras: List<ImageGenerationUiLoraDraft> = emptyList(),
    loraImporting: Boolean = false,
    onToggleLora: (String) -> Unit = {},
    onDownloadOfficialViggleLora: () -> Unit = {},
    onDownloadOfficialLightX2vLora: (String) -> Unit = {},
    inputRestoreWarning: String?,
    strengthText: String,
    controlStrengthText: String,
    clipSkipText: String,
    vaeTilingEnabled: Boolean,
    onTaskModeChange: (ImageGenerationUiTaskMode) -> Unit,
    onPromptChange: (String) -> Unit = {},
    currentPrompt: String = "",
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
            val darkTheme = LocalMcaDarkTheme.current
            val scheme = MaterialTheme.colorScheme
            val segmentBg: (Boolean) -> Color = { isSelected ->
                when {
                    !isSelected -> Color.Transparent
                    darkTheme -> scheme.primary.copy(alpha = 0.20f)
                    else -> scheme.primaryContainer
                }
            }
            val segmentBorder: (Boolean) -> BorderStroke? = { isSelected ->
                if (isSelected && darkTheme) {
                    BorderStroke(0.6.dp, scheme.primary.copy(alpha = 0.48f))
                } else {
                    null
                }
            }
            val segmentTextColor: (Boolean) -> Color = { isSelected ->
                when {
                    !isSelected -> scheme.onSurfaceVariant
                    darkTheme -> scheme.onSurface
                    else -> scheme.onPrimaryContainer
                }
            }
            val availableModes = ImageGenerationUiTaskMode.entries.filter(supportedTaskModes::contains)
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = if (darkTheme) MaterialTheme.colorScheme.surfaceContainerLow else MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(14.dp),
                border = McaHairline.stroke(),
            ) {
                if (availableModes.size <= 4) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        availableModes.forEach { mode ->
                            val selected = mode == taskMode
                            Surface(
                                onClick = { onTaskModeChange(mode) },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 38.dp),
                                shape = RoundedCornerShape(10.dp),
                                color = segmentBg(selected),
                                border = segmentBorder(selected),
                                shadowElevation = if (selected && !darkTheme) 1.dp else 0.dp,
                            ) {
                                Box(
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = mode.label,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                        color = segmentTextColor(selected),
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        availableModes.forEach { mode ->
                            val selected = mode == taskMode
                            Surface(
                                onClick = { onTaskModeChange(mode) },
                                modifier = Modifier.heightIn(min = 38.dp),
                                shape = RoundedCornerShape(10.dp),
                                color = segmentBg(selected),
                                border = segmentBorder(selected),
                                shadowElevation = if (selected && !darkTheme) 1.dp else 0.dp,
                            ) {
                                Box(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = mode.label,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                        color = segmentTextColor(selected),
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (isQwenImage21Model) {
                val qualityOptions = listOf(
                    512 to stringResource(R.string.image_input_generation_panels_qwen_quality_512),
                    768 to stringResource(R.string.image_input_generation_panels_qwen_quality_768),
                    1024 to stringResource(R.string.image_input_generation_panels_qwen_quality_1024),
                )
                val currentW = widthText.toIntOrNull()
                val currentH = heightText.toIntOrNull()
                Text(
                    text = stringResource(R.string.image_input_generation_panels_qwen_quality_label),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = if (darkTheme) MaterialTheme.colorScheme.surfaceContainerLow else MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(14.dp),
                    border = McaHairline.stroke(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        qualityOptions.forEach { (dim, label) ->
                            val selected = currentW == dim && currentH == dim
                            Surface(
                                onClick = {
                                    onWidthTextChange(dim.toString())
                                    onHeightTextChange(dim.toString())
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 36.dp),
                                shape = RoundedCornerShape(10.dp),
                                color = segmentBg(selected),
                                border = segmentBorder(selected),
                                shadowElevation = if (selected && !darkTheme) 1.dp else 0.dp,
                            ) {
                                Box(
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 7.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                        color = segmentTextColor(selected),
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
                if (!isQwenImage21Dmd2) {
                    val stepOptions = listOf(4, 6, 8, 20)
                    val curSteps = stepsText.toIntOrNull()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.image_input_generation_panels_qwen_steps_preset_label),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(
                            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            stepOptions.forEach { step ->
                                McaChip(
                                    selected = curSteps == step,
                                    onClick = { onStepsTextChange(step.toString()) },
                                    label = { Text("${step}S") },
                                )
                            }
                        }
                    }
                }
            }
            if (isQwenImage21Dmd2) {
                val backendOptions = listOf(
                    "auto" to stringResource(R.string.image_input_generation_panels_qwen_backend_auto),
                    "htp_streaming" to stringResource(R.string.image_input_generation_panels_qwen_backend_htp),
                    "vulkan_streaming" to stringResource(R.string.image_input_generation_panels_qwen_backend_vulkan),
                    "opencl_streaming" to stringResource(R.string.image_input_generation_panels_qwen_backend_opencl),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.image_input_generation_panels_qwen_backend_short_label),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f),
                        shape = CircleShape,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Icon(
                                McaIcons.Bolt,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(12.dp),
                            )
                            Text(
                                text = stringResource(R.string.image_input_generation_panels_qwen_backend_priority_badge),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = if (darkTheme) MaterialTheme.colorScheme.surfaceContainerLow else MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(14.dp),
                    border = McaHairline.stroke(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        backendOptions.forEach { (modeKey, modeLabel) ->
                            val selected = qwenBackendMode == modeKey
                            Surface(
                                onClick = { onQwenBackendModeChange(modeKey) },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 36.dp),
                                shape = RoundedCornerShape(10.dp),
                                color = segmentBg(selected),
                                border = segmentBorder(selected),
                                shadowElevation = if (selected && !darkTheme) 1.dp else 0.dp,
                            ) {
                                Box(
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 7.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = modeLabel,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                        color = segmentTextColor(selected),
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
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
                    val canUseQwenOutfitSwap = isQwenImage21Model
                    val primaryEditLabel = if (canUseQwenOutfitSwap) {
                        stringResource(R.string.image_input_generation_panels_qwen_edit_primary_role_label)
                    } else {
                        inputImageLabel
                    }
                    if (isQwenImage21Dmd2 && !hasQwenDmd2EditComponents) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.42f),
                            shape = RoundedCornerShape(14.dp),
                            border = McaHairline.stroke(),
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = stringResource(
                                        R.string.image_input_generation_panels_qwen_edit_components_missing
                                    ),
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                McaButton(
                                    style = McaButtonStyle.Primary,
                                    onClick = onDownloadQwenEditPack,
                                    modifier = Modifier.heightIn(min = 44.dp)
                                ) {
                                    Icon(
                                        McaIcons.Download,
                                        contentDescription = null,
                                        modifier = Modifier.size(McaIconSize.S)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        stringResource(
                                            R.string.image_input_generation_panels_qwen_edit_download_pack_action
                                        ),
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                    }
                    if (canUseQwenOutfitSwap) {
                        val quickTemplates = listOf(
                            "outfit_swap" to (
                                stringResource(R.string.image_input_generation_panels_qwen_outfit_swap_template_action) to
                                    stringResource(R.string.image_input_generation_panels_qwen_outfit_swap_template_prompt)
                                ),
                            "swap_bg" to (
                                stringResource(R.string.image_input_generation_panels_qwen_swap_bg_template_action) to
                                    stringResource(R.string.image_input_generation_panels_qwen_swap_bg_template_prompt)
                                ),
                            "recolor" to (
                                stringResource(R.string.image_input_generation_panels_qwen_recolor_template_action) to
                                    stringResource(R.string.image_input_generation_panels_qwen_recolor_template_prompt)
                                ),
                            "relight" to (
                                stringResource(R.string.image_input_generation_panels_qwen_relight_template_action) to
                                    stringResource(R.string.image_input_generation_panels_qwen_relight_template_prompt)
                                ),
                        )
                        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                            val compact = maxWidth < 460.dp
                            val rows = if (compact) quickTemplates.chunked(2) else listOf(quickTemplates)
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                rows.forEach { rowItems ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        rowItems.forEach { (key, entry) ->
                                            val (chipLabel, promptText) = entry
                                            val icon = when (key) {
                                                "outfit_swap" -> McaIcons.AutoAwesome
                                                "swap_bg" -> McaIcons.Layers
                                                "recolor" -> McaIcons.AutoFixHigh
                                                else -> McaIcons.LightMode
                                            }
                                            val isTemplateActive = currentPrompt.trim().isNotEmpty() &&
                                                currentPrompt.trim() == promptText.trim()
                                            Surface(
                                                onClick = { onPromptChange(promptText) },
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .heightIn(min = 42.dp),
                                                shape = RoundedCornerShape(12.dp),
                                                color = when {
                                                    isTemplateActive && darkTheme -> MaterialTheme.colorScheme.primary.copy(alpha = 0.20f)
                                                    isTemplateActive -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)
                                                    darkTheme -> MaterialTheme.colorScheme.surfaceContainerHigh
                                                    else -> MaterialTheme.colorScheme.surface
                                                },
                                                border = if (isTemplateActive) {
                                                    BorderStroke(0.8.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.56f))
                                                } else {
                                                    McaHairline.stroke()
                                                },
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.Center,
                                                ) {
                                                    Icon(
                                                        icon,
                                                        contentDescription = null,
                                                        tint = MaterialTheme.colorScheme.primary,
                                                        modifier = Modifier.size(15.dp),
                                                    )
                                                    Spacer(Modifier.width(6.dp))
                                                    Text(
                                                        chipLabel,
                                                        style = MaterialTheme.typography.labelMedium,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = if (isTemplateActive && !darkTheme) {
                                                            MaterialTheme.colorScheme.onPrimaryContainer
                                                        } else {
                                                            MaterialTheme.colorScheme.onSurface
                                                        },
                                                        maxLines = 1,
                                                        softWrap = false,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ImageInputRoleRow(
                            primaryEditLabel,
                            "input",
                            inputImageUri,
                            onPickImageRole,
                            onClearImageRole,
                            onEdit = onCropImageRole,
                            hint = if (canUseQwenOutfitSwap) {
                                stringResource(R.string.image_input_generation_panels_qwen_edit_primary_role_hint)
                            } else {
                                null
                            },
                            onSketch = if (canUseQwenOutfitSwap) onSketchImage else null,
                        )
                        if (!canUseQwenOutfitSwap) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                McaButton(
                                    style = McaButtonStyle.Text,
                                    onClick = onSketchImage,
                                    modifier = Modifier.heightIn(min = 44.dp)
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
                        }
                        if (supportsMultiReferenceEdit) {
                            ImageReferenceImagesPanel(
                                referenceImageUris = referenceImageUris,
                                increaseRefIndex = increaseRefIndex,
                                onPickImageRole = onPickImageRole,
                                onClearImageRole = onClearImageRole,
                                onIncreaseRefIndexChange = onIncreaseRefIndexChange,
                                maxReferenceCount = if (isQwenImage21Dmd2) {
                                    1
                                } else {
                                    MAX_IMAGE_EDIT_REFERENCE_COUNT
                                },
                                showIncreaseRefIndex = !isQwenImage21Dmd2,
                                titleOverride = if (canUseQwenOutfitSwap) {
                                    stringResource(R.string.image_input_generation_panels_qwen_edit_ref_title)
                                } else {
                                    null
                                },
                                slotLabelRes = if (canUseQwenOutfitSwap) {
                                    R.string.image_input_generation_panels_qwen_edit_ref_slot_label
                                } else {
                                    R.string.image_input_generation_panels_reference_image_slot_label
                                },
                                slotNumberOffset = if (canUseQwenOutfitSwap) 1 else 0,
                                slotHintOverride = if (canUseQwenOutfitSwap) {
                                    stringResource(R.string.image_input_generation_panels_qwen_edit_ref_hint)
                                } else {
                                    null
                                },
                            )
                        }
                    }
                    if (isQwenImage21Dmd2) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                McaIcons.Info,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = stringResource(R.string.image_input_generation_panels_qwen_edit_size_hint),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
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
            if (isQwenImage21Model) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = if (darkTheme) MaterialTheme.colorScheme.surfaceContainerLow else MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(14.dp),
                    border = McaHairline.stroke(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(R.string.image_input_generation_panels_qwen_version_lora_label),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = stringResource(R.string.image_input_generation_panels_qwen_version_browse_models),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .clickable { onOpenModels() }
                                    .padding(horizontal = 4.dp, vertical = 2.dp),
                            )
                        }
                        if (qwenVersionModels.size > 1) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                qwenVersionModels.forEach { variant ->
                                    McaChip(
                                        selected = variant.id == selectedModelId,
                                        onClick = { onSelectModel(variant.id) },
                                        label = { Text(compactImageModelPillLabel(variant.displayName)) },
                                    )
                                }
                            }
                        }
                        if (!selectedModelIsCloud && qwenWeightVariants.isNotEmpty()) {
                            QwenWeightVariantSwitcher(
                                modelKey = selectedModelId.orEmpty(),
                                variants = qwenWeightVariants,
                                qwenWeightVariant = qwenWeightVariant,
                                onQwenWeightVariantChange = onQwenWeightVariantChange,
                                onDownloadQwenWeightVariant = onDownloadQwenWeightVariant,
                            )
                        }
                        if (isQwenImage21Gguf && supportsLora) {
                            Text(
                                text = stringResource(R.string.image_input_generation_panels_qwen_gguf_lora_title),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            val selectedLoraIds = selectedLoras.mapTo(mutableSetOf(), ImageGenerationUiLoraDraft::id)
                            val hasViggle = loras.any { it.isQwenImage21ViggleV021 }
                            val hasLightX2vV1 = loras.any { it.isQwenImage21LightX2vV1 }
                            val hasLightX2vV2Rl = loras.any { it.isQwenImage21LightX2vV2Rl }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (!hasViggle) {
                                    McaChip(
                                        selected = false,
                                        enabled = !loraImporting,
                                        onClick = onDownloadOfficialViggleLora,
                                        leadingIcon = {
                                            Icon(
                                                McaIcons.Download,
                                                contentDescription = null,
                                                modifier = Modifier.size(14.dp),
                                            )
                                        },
                                        label = {
                                            Text(
                                                stringResource(
                                                    R.string.image_input_generation_panels_qwen_gguf_viggle_action
                                                )
                                            )
                                        },
                                    )
                                }
                                if (!hasLightX2vV1) {
                                    McaChip(
                                        selected = false,
                                        enabled = !loraImporting,
                                        onClick = { onDownloadOfficialLightX2vLora("lightx2v_v1_4step") },
                                        leadingIcon = {
                                            Icon(
                                                McaIcons.Download,
                                                contentDescription = null,
                                                modifier = Modifier.size(14.dp),
                                            )
                                        },
                                        label = {
                                            Text(
                                                stringResource(
                                                    R.string.image_input_generation_panels_qwen_gguf_lightx2v_v1_action
                                                )
                                            )
                                        },
                                    )
                                }
                                if (!hasLightX2vV2Rl) {
                                    McaChip(
                                        selected = false,
                                        enabled = !loraImporting,
                                        onClick = { onDownloadOfficialLightX2vLora("lightx2v_v2_rl_4step") },
                                        leadingIcon = {
                                            Icon(
                                                McaIcons.Download,
                                                contentDescription = null,
                                                modifier = Modifier.size(14.dp),
                                            )
                                        },
                                        label = {
                                            Text(
                                                stringResource(
                                                    R.string.image_input_generation_panels_qwen_gguf_lightx2v_v2_rl_action
                                                )
                                            )
                                        },
                                    )
                                }
                                loras.forEach { adapter ->
                                    val enabled = adapter.id in selectedLoraIds
                                    McaChip(
                                        selected = enabled,
                                        onClick = { onToggleLora(adapter.id) },
                                        label = {
                                            Text(
                                                text = when {
                                                    adapter.isQwenImage21ViggleV021 -> "Viggle v0.2.1 (6S)"
                                                    adapter.isQwenImage21LightX2vV1 -> "LightX2V v1 (4S)"
                                                    adapter.isQwenImage21LightX2vV2Rl -> "LightX2V v2 RL (4S)"
                                                    else -> adapter.name
                                                },
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        },
                                    )
                                }
                            }
                            Text(
                                text = stringResource(R.string.image_input_generation_panels_qwen_gguf_lora_note),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else if (isQwenImage21Dmd2) {
                            Text(
                                text = stringResource(R.string.image_input_generation_panels_qwen_dmd2_quality_note),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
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
    qwenWeightVariant: String? = null,
    onQwenWeightVariantChange: (String?) -> Unit = {},
    onDownloadQwenWeightVariant: (String) -> Unit = {},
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
                    val activeQwenWeightInstalled = qwenWeightVariant != null &&
                        executionModel.qwenWeightVariants.any { it.id == qwenWeightVariant && it.installed }
                    val viggleIncluded = selectedLoras.any { selection ->
                        loras.any { adapter ->
                            adapter.id == selection.id && adapter.isQwenImage21ViggleV021
                        }
                    }
                    val viggleSelected = viggleIncluded && selectedLoras.size == 1 &&
                        selectedLoras.single().multiplierText.toDoubleOrNull() == 1.0
                    val lightningIncluded = selectedLoras.any { selection ->
                        loras.any { adapter ->
                            adapter.id == selection.id && adapter.isQwenImage21LightX2v
                        }
                    }
                    val lightningSelected = lightningIncluded && selectedLoras.size == 1 &&
                        selectedLoras.single().multiplierText.toDoubleOrNull() == 1.0
                    val qwenLoraHint = when {
                        lightningIncluded && !lightningSelected ->
                            stringResource(
                                R.string.image_input_generation_panels_lightx2v_needs_single_selection_hint
                            )
                        lightningSelected && cfgScaleText.toDoubleOrNull() != 1.0 ->
                            stringResource(
                                R.string.image_input_generation_panels_lightx2v_requires_cfg_one_hint
                            )
                        lightningSelected && stepsText.toIntOrNull() == 4 ->
                            stringResource(R.string.image_input_generation_panels_lightx2v_four_step_hint)
                        lightningSelected ->
                            stringResource(
                                R.string.image_input_generation_panels_lightx2v_native_scheduler_hint
                            )
                        !viggleIncluded && activeQwenWeightInstalled -> null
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
                    }
                    if (qwenLoraHint != null) {
                        Text(
                            qwenLoraHint,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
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
                if (!executionModel.cloud &&
                    executionModel.qwenWeightVariants.isEmpty() &&
                    executionModel.supportsImageConvRotWeight
                ) {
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QwenWeightVariantSwitcher(
    modelKey: String,
    variants: List<ChatQwenWeightVariantChoice>,
    qwenWeightVariant: String?,
    onQwenWeightVariantChange: (String?) -> Unit,
    onDownloadQwenWeightVariant: (String) -> Unit,
) {
    var pendingDownloadVariantId by rememberSaveable(modelKey) {
        mutableStateOf<String?>(null)
    }
    val pendingVariant = pendingDownloadVariantId?.let { id ->
        variants.firstOrNull { it.id == id && !it.installed }
    }
    val activeVariant = qwenWeightVariant?.let { id ->
        variants.firstOrNull { it.id == id && it.installed }
    }
    Text(
        stringResource(R.string.image_input_generation_panels_qwen_weight_switcher_title),
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        McaChip(
            selected = activeVariant == null && pendingVariant == null,
            onClick = {
                pendingDownloadVariantId = null
                onQwenWeightVariantChange(null)
            },
            label = {
                Text(stringResource(R.string.image_input_generation_panels_qwen_weight_default_label))
            }
        )
        for (variant in variants) {
            val sizeGb = String.format(java.util.Locale.US, "%.2f", variant.sizeBytes / 1_000_000_000.0)
            val badge = when {
                variant.installed -> " · " + stringResource(R.string.image_input_generation_panels_qwen_weight_installed_suffix)
                variant.canReuseLocally -> " · " + stringResource(R.string.image_input_generation_panels_qwen_weight_reuse_suffix)
                else -> " · $sizeGb GB"
            }
            McaChip(
                selected = activeVariant?.id == variant.id || pendingVariant?.id == variant.id,
                onClick = {
                    if (variant.installed) {
                        pendingDownloadVariantId = null
                        onQwenWeightVariantChange(variant.id)
                    } else {
                        pendingDownloadVariantId = variant.id
                    }
                },
                label = { Text("${variant.shortLabel}$badge") }
            )
        }
    }
    if (pendingVariant != null) {
        val sizeGb = String.format(java.util.Locale.US, "%.2f", pendingVariant.sizeBytes / 1_000_000_000.0)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = McaTonal.fill(),
            shape = McaShape.CardAction,
            border = McaHairline.stroke()
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = pendingVariant.note,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall
                )
                McaButton(
                    style = McaButtonStyle.Primary,
                    onClick = { onDownloadQwenWeightVariant(pendingVariant.id) },
                    modifier = Modifier.heightIn(min = 42.dp)
                ) {
                    Icon(
                        McaIcons.Download,
                        contentDescription = null,
                        modifier = Modifier.size(McaIconSize.S)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (pendingVariant.canReuseLocally) {
                            stringResource(R.string.image_input_generation_panels_qwen_weight_reuse_action)
                        } else {
                            stringResource(
                                R.string.image_input_generation_panels_qwen_weight_download_action,
                                sizeGb
                            )
                        },
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    } else {
        Text(
            text = activeVariant?.note
                ?: stringResource(R.string.image_input_generation_panels_qwen_weight_switcher_hint),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelSmall,
        )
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
