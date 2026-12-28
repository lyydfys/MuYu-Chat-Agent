package com.muyuchat.feature.chat
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaChip
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaTextField
import com.muyuchat.core.designsystem.McaIconButton

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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

internal class ImageInputOptionsPanelDeleteState(
    private val readPendingLoraDeleteId: () -> String?,
    private val writePendingLoraDeleteId: (String?) -> Unit,
    private val readPendingTextualInversionDeleteId: () -> String?,
    private val writePendingTextualInversionDeleteId: (String?) -> Unit,
    private val readPendingParameterImport: () -> ImageGenerationParameterImportSelection?,
    private val writePendingParameterImport: (ImageGenerationParameterImportSelection?) -> Unit,
    private val applyParameterImportImpl: (ImageGenerationParameterImportApplication) -> Unit,
) {
    var pendingLoraDeleteId: String?
        get() = readPendingLoraDeleteId()
        set(value) = writePendingLoraDeleteId(value)

    var pendingTextualInversionDeleteId: String?
        get() = readPendingTextualInversionDeleteId()
        set(value) = writePendingTextualInversionDeleteId(value)

    var pendingParameterImport: ImageGenerationParameterImportSelection?
        get() = readPendingParameterImport()
        set(value) = writePendingParameterImport(value)

    fun applyParameterImport(application: ImageGenerationParameterImportApplication) {
        applyParameterImportImpl(application)
    }
}

@Composable
internal fun ImageInputAdapterOptionsPanel(
    deleteState: ImageInputOptionsPanelDeleteState,
    executionModel: ChatModelChoice?,
    supportsNegativePrompt: Boolean,
    supportsTextualInversion: Boolean,
    supportsLora: Boolean,
    loras: List<ImageLoraUiItem>,
    loraImporting: Boolean,
    loraMessage: String,
    /** [loraMessage] 的机器可读语气；错误色只读它，不解析句子。 */
    loraMessageKind: ImageAdapterNoticeKind,
    textualInversions: List<ImageTextualInversionUiItem>,
    selectedTextualInversionIds: List<String>,
    textualInversionImporting: Boolean,
    textualInversionMessage: String,
    /** [textualInversionMessage] 的机器可读语气，同 [loraMessageKind]。 */
    textualInversionMessageKind: ImageAdapterNoticeKind,
    negativePrompt: String,
    disableModelNegativePrompt: Boolean,
    modelId: String?,
    onMeasureTokens: (suspend ( modelId: String, prompt: String, ) -> ImagePromptTokenMeasurement?)?,
    onNegativePromptChange: (String) -> Unit,
    onDisableModelNegativePromptChange: (Boolean) -> Unit,
    onToggleLora: (String) -> Unit,
    onLoraMultiplierChange: (String, String) -> Unit,
    onImportLora: () -> Unit,
    onDownloadOfficialViggleLora: () -> Unit,
    onDownloadOfficialLightX2vLora: (String) -> Unit = {},
    onToggleTextualInversion: (String) -> Unit,
    onImportTextualInversion: () -> Unit,
    selectedLoraById: Map<String, ImageGenerationUiLoraDraft>,
    loraSelectionLimitReached: Boolean,
    selectedTextualInversionIdSet: Set<String>,
    textualInversionSelectionLimitReached: Boolean,
) {
    with(deleteState) {
            if (supportsNegativePrompt) {
                ImageNegativePromptTagField(
                    value = negativePrompt,
                    onValueChange = onNegativePromptChange,
                    modelId = modelId,
                    onMeasureTokens = onMeasureTokens,
                    modifier = Modifier.fillMaxWidth()
                )
                McaChip(
                    selected = disableModelNegativePrompt,
                    onClick = { onDisableModelNegativePromptChange(!disableModelNegativePrompt) },
                    label = {
                        Text(stringResource(R.string.image_input_adapter_panels_disable_model_negative_prompt))
                    }
                )
            }
            if (supportsLora) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "LoRA",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            stringResource(R.string.image_input_adapter_panels_lora_hint),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    McaButton(style = McaButtonStyle.Text,onClick = onImportLora, enabled = !loraImporting) {
                        Icon(McaIcons.Add, contentDescription = null, modifier = Modifier.size(McaIconSize.S))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            if (loraImporting) {
                                stringResource(R.string.image_input_adapter_panels_importing_with_ellipsis)
                            } else {
                                stringResource(R.string.image_input_adapter_panels_import)
                            }
                        )
                    }
                }
                if (executionModel?.isQwenImage21Gguf == true) {
                    @OptIn(ExperimentalLayoutApi::class)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        McaButton(
                            style = McaButtonStyle.Text,
                            onClick = onDownloadOfficialViggleLora,
                            enabled = !loraImporting
                        ) {
                            Icon(McaIcons.Download, contentDescription = null, modifier = Modifier.size(McaIconSize.S))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(stringResource(R.string.image_input_adapter_panels_download_viggle_v021))
                        }
                        McaButton(
                            style = McaButtonStyle.Text,
                            onClick = { onDownloadOfficialLightX2vLora("lightx2v_v1_4step") },
                            enabled = !loraImporting
                        ) {
                            Icon(McaIcons.Download, contentDescription = null, modifier = Modifier.size(McaIconSize.S))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(stringResource(R.string.image_input_adapter_panels_download_lightx2v_v1))
                        }
                        McaButton(
                            style = McaButtonStyle.Text,
                            onClick = { onDownloadOfficialLightX2vLora("lightx2v_v2_rl_4step") },
                            enabled = !loraImporting
                        ) {
                            Icon(McaIcons.Download, contentDescription = null, modifier = Modifier.size(McaIconSize.S))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(stringResource(R.string.image_input_adapter_panels_download_lightx2v_v2_rl))
                        }
                    }
                }
                if (loraMessage.isNotBlank()) {
                    // 错误色只由生产端写入的结构化 kind 决定。旧实现拿中文
                    // 关键词对整句文案做子串匹配，英文界面下这个判据恒不成立，已删除。
                    Text(
                        loraMessage,
                        color = if (loraMessageKind == ImageAdapterNoticeKind.ERROR) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                if (loras.isEmpty()) {
                    Text(
                        stringResource(R.string.image_input_adapter_panels_no_lora_imported),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall
                    )
                } else {
                    loras.forEachIndexed { index, adapter ->
                        val selection = selectedLoraById[adapter.id]
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                McaChip(
                                    selected = selection != null,
                                    onClick = { onToggleLora(adapter.id) },
                                    enabled = selection != null || !loraSelectionLimitReached,
                                    label = {
                                        Text(
                                            stringResource(
                                                when {
                                                    selection != null -> R.string.image_input_adapter_panels_tag_enabled
                                                    loraSelectionLimitReached -> R.string.image_input_adapter_panels_tag_limit_reached
                                                    else -> R.string.image_input_adapter_panels_tag_enable
                                                }
                                            )
                                        )
                                    }
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        adapter.name,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium
                                    )
                                    if (executionModel?.isQwenImage21Gguf == true &&
                                        (adapter.isQwenImage21ViggleV021 || adapter.isQwenImage21LightX2v)
                                    ) {
                                        Text(
                                            stringResource(
                                                if (adapter.isQwenImage21LightX2v) {
                                                    R.string.image_input_adapter_panels_lightx2v_recommended_steps
                                                } else {
                                                    R.string.image_input_adapter_panels_viggle_recommended_steps
                                                }
                                            ),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    }
                                    Text(
                                        "${adapter.sizeText} · ${adapter.sha256.take(10)}…",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                                McaIconButton(
                                    contentDescription = if (adapter.inUse) {
                                        stringResource(
                                            R.string.image_input_adapter_panels_asset_in_use_cannot_delete,
                                            adapter.name
                                        )
                                    } else {
                                        stringResource(
                                            R.string.image_input_adapter_panels_delete_asset,
                                            adapter.name
                                        )
                                    },
                                    onClick = { pendingLoraDeleteId = adapter.id },
                                    enabled = !adapter.inUse && !loraImporting,
                                    glyphSize = McaIconSize.L,
                                    tint = MaterialTheme.colorScheme.error,
                                ) {
                                    Icon(
                                        McaIcons.Delete,
                                        contentDescription = null,
                                    )
                                }
                            }
                            if (selection != null) {
                                val multiplier = selection.multiplierText.toDoubleOrNull()
                                val multiplierValid = multiplier != null && multiplier.isFinite() &&
                                    multiplier in -4.0..4.0 && kotlin.math.abs(multiplier) >= 0.01
                                McaTextField(
                                    value = selection.multiplierText,
                                    onValueChange = { onLoraMultiplierChange(adapter.id, it) },
                                    label = { Text(stringResource(R.string.image_input_adapter_panels_multiplier_label)) },
                                    supportingText = {
                                        Text(
                                            if (multiplierValid) {
                                                stringResource(R.string.image_input_adapter_panels_multiplier_range_valid)
                                            } else {
                                                stringResource(R.string.image_input_adapter_panels_multiplier_range_invalid)
                                            }
                                        )
                                    },
                                    isError = !multiplierValid,
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            if (adapter.inUse) {
                                Text(
                                    stringResource(R.string.image_input_adapter_panels_lora_in_use_note),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            if (index != loras.lastIndex) HorizontalDivider()
                        }
                    }
                }
            }
            if (supportsTextualInversion) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Textual Inversion",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            "${selectedTextualInversionIds.size.coerceAtMost(8)} / 8",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    McaButton(style = McaButtonStyle.Text,
                        onClick = onImportTextualInversion,
                        enabled = !textualInversionImporting
                    ) {
                        Icon(McaIcons.Add, contentDescription = null, modifier = Modifier.size(McaIconSize.S))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            if (textualInversionImporting) {
                                stringResource(R.string.image_input_adapter_panels_importing)
                            } else {
                                stringResource(R.string.image_input_adapter_panels_import)
                            }
                        )
                    }
                }
                if (textualInversionMessage.isNotBlank()) {
                    // 同上：拿中文关键词对整句文案做子串匹配，英文界面下恒不成立，
                    // 而且把“已删除：名字”这种成功句子也算成错误。现在只读 kind。
                    Text(
                        textualInversionMessage,
                        color = if (textualInversionMessageKind == ImageAdapterNoticeKind.ERROR) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                if (textualInversions.isEmpty()) {
                    Text(
                        stringResource(R.string.image_input_adapter_panels_no_textual_inversion_imported),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall
                    )
                } else {
                    textualInversions.forEachIndexed { index, artifact ->
                        val selected = artifact.id in selectedTextualInversionIdSet
                        val compatible = artifact.compatibleWithSelectedModel
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            McaChip(
                                selected = selected,
                                onClick = { onToggleTextualInversion(artifact.id) },
                                enabled = selected ||
                                    (compatible && !textualInversionSelectionLimitReached),
                                label = {
                                    Text(
                                        stringResource(
                                            when {
                                                selected -> R.string.image_input_adapter_panels_tag_enabled
                                                compatible -> R.string.image_input_adapter_panels_tag_enable
                                                else -> R.string.image_input_adapter_panels_tag_format_incompatible
                                            }
                                        )
                                    )
                                }
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    artifact.name,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    "${artifact.trigger} · ${artifact.format} · ${artifact.sizeText} · ${artifact.sha256.take(10)}…",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            McaIconButton(
                                contentDescription = if (artifact.inUse) {
                                    stringResource(
                                        R.string.image_input_adapter_panels_asset_in_use_cannot_delete,
                                        artifact.name
                                    )
                                } else {
                                    stringResource(
                                        R.string.image_input_adapter_panels_delete_asset,
                                        artifact.name
                                    )
                                },
                                onClick = { pendingTextualInversionDeleteId = artifact.id },
                                enabled = !artifact.inUse && !textualInversionImporting,
                                glyphSize = McaIconSize.L,
                                tint = MaterialTheme.colorScheme.error,
                            ) {
                                Icon(
                                    McaIcons.Delete,
                                    contentDescription = null,
                                )
                            }
                        }
                        if (index != textualInversions.lastIndex) HorizontalDivider()
                    }
                }
            }
    }
}

@Composable
internal fun ImageInputLivePreviewBatchPanel(
    executionModel: ChatModelChoice?,
    supportsVaeTiling: Boolean,
    supportsLora: Boolean,
    supportsLivePreview: Boolean,
    selectedLoras: List<ImageGenerationUiLoraDraft>,
    batchCount: Int,
    maxBatchCount: Int,
    vaeTilingEnabled: Boolean,
    ultraFixEnabled: Boolean,
    livePreviewEnabled: Boolean,
    livePreviewInterval: Int,
    onLivePreviewEnabledChange: (Boolean) -> Unit,
    onLivePreviewIntervalChange: (Int) -> Unit,
    onBatchCountChange: (Int) -> Unit,
) {
            if (supportsLivePreview) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    McaChip(
                        selected = livePreviewEnabled,
                        onClick = { onLivePreviewEnabledChange(!livePreviewEnabled) },
                        enabled = !ultraFixEnabled,
                        label = { Text(stringResource(R.string.image_input_adapter_panels_live_preview)) }
                    )
                    Text(
                        stringResource(R.string.image_input_adapter_panels_live_preview_note),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (livePreviewEnabled) {
                        Text(
                            stringResource(R.string.image_input_adapter_panels_preview_interval_label),
                            style = MaterialTheme.typography.labelMedium
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items((1..10).toList(), key = { it }, contentType = { "interval_chip" }) { interval ->
                                McaChip(
                                    selected = interval == livePreviewInterval.coerceIn(1, 10),
                                    onClick = { onLivePreviewIntervalChange(interval) },
                                    label = { Text(interval.toString()) }
                                )
                            }
                        }
                        val showVaePreviewCostWarning =
                            shouldShowImageGenerationVaePreviewCostWarning(
                                mode = executionModel?.resolvedImagePreviewMode(),
                                enabled = livePreviewEnabled,
                                interval = livePreviewInterval
                            )
                        if (showVaePreviewCostWarning) {
                            // 非 composable 的 semantics lambda 只读这个提前解析好的值。
                            val vaePreviewPerformanceWarning =
                                stringResource(R.string.image_input_adapter_panels_vae_preview_cost_warning)
                            Text(
                                vaePreviewPerformanceWarning,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .semantics {
                                        stateDescription = vaePreviewPerformanceWarning
                                    },
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }
            if (maxBatchCount > 1) {
                Text(
                    stringResource(R.string.image_input_adapter_panels_batch_count_label),
                    style = MaterialTheme.typography.labelMedium
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // Batch is a product-level sequential coordinator feature for QNN/MNN, so
                    // expose every valid count instead of skipping 3/5/6/7.
                    items((1..maxBatchCount.coerceAtLeast(1)).toList(), key = { it }, contentType = { "batch_chip" }) { count ->
                            McaChip(
                                selected = count == batchCount,
                                onClick = { onBatchCountChange(count) },
                                enabled = !ultraFixEnabled,
                                label = { Text(count.toString()) }
                        )
                    }
                }
            }
            // buildString 的 lambda 不是 composable 作用域，所以各段文案先在顶层解析。
            val batchSummarySegment = stringResource(
                R.string.image_input_adapter_panels_batch_summary,
                batchCount.coerceIn(1, maxBatchCount)
            )
            val vaeTilingSummarySegment = if (supportsVaeTiling && vaeTilingEnabled) {
                stringResource(
                    R.string.image_input_adapter_panels_vae_tiling_summary,
                    executionModel?.imageDefaultVaeTileSize ?: 512,
                    (executionModel?.imageDefaultVaeTileOverlap ?: 0.5).toString()
                )
            } else {
                null
            }
            val previewIntervalSummarySegment = if (supportsLivePreview && livePreviewEnabled) {
                stringResource(
                    R.string.image_input_adapter_panels_preview_every_steps_summary,
                    livePreviewInterval.coerceIn(1, 10)
                )
            } else {
                null
            }
            Text(
                buildString {
                    append(batchSummarySegment)
                    if (vaeTilingSummarySegment != null) {
                        append(" · ")
                        append(vaeTilingSummarySegment)
                    }
                    if (previewIntervalSummarySegment != null) {
                        append(" · ")
                        append(previewIntervalSummarySegment)
                    }
                    if (supportsLora && selectedLoras.isNotEmpty()) {
                        append(" · LoRA ")
                        append(selectedLoras.size)
                    }
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall
            )
}

@Composable
internal fun ImageInputDeleteDialogsPanel(
    deleteState: ImageInputOptionsPanelDeleteState,
    taskMode: ImageGenerationUiTaskMode,
    executionModel: ChatModelChoice?,
    loras: List<ImageLoraUiItem>,
    textualInversions: List<ImageTextualInversionUiItem>,
    onDeleteLora: (String) -> Unit,
    onDeleteTextualInversion: (String) -> Unit,
) {
    with(deleteState) {
        pendingLoraDeleteId?.let { adapterId ->
            val adapter = loras.firstOrNull { it.id == adapterId }
            if (adapter != null && !adapter.inUse) {
                AlertDialog(
                    onDismissRequest = { pendingLoraDeleteId = null },
                    title = { Text(stringResource(R.string.image_input_adapter_panels_delete_lora_title)) },
                    text = {
                        Text(
                            stringResource(
                                R.string.image_input_adapter_panels_delete_confirm_message,
                                adapter.name
                            )
                        )
                    },
                    confirmButton = {
                        McaButton(style = McaButtonStyle.Text,
                            onClick = {
                                pendingLoraDeleteId = null
                                onDeleteLora(adapter.id)
                            }
                        ) { Text(stringResource(R.string.image_input_adapter_panels_delete), color = MaterialTheme.colorScheme.error) }
                    },
                    dismissButton = {
                        McaButton(style = McaButtonStyle.Text,onClick = { pendingLoraDeleteId = null }) {
                            Text(stringResource(R.string.image_input_adapter_panels_cancel))
                        }
                    }
                )
            }
        }
        pendingTextualInversionDeleteId?.let { artifactId ->
            val artifact = textualInversions.firstOrNull { it.id == artifactId }
            if (artifact != null && !artifact.inUse) {
                AlertDialog(
                    onDismissRequest = { pendingTextualInversionDeleteId = null },
                    title = { Text(stringResource(R.string.image_input_adapter_panels_delete_textual_inversion_title)) },
                    text = {
                        Text(
                            stringResource(
                                R.string.image_input_adapter_panels_delete_confirm_message,
                                artifact.name
                            )
                        )
                    },
                    confirmButton = {
                        McaButton(style = McaButtonStyle.Text,
                            onClick = {
                                pendingTextualInversionDeleteId = null
                                onDeleteTextualInversion(artifact.id)
                            }
                        ) { Text(stringResource(R.string.image_input_adapter_panels_delete), color = MaterialTheme.colorScheme.error) }
                    },
                    dismissButton = {
                        McaButton(style = McaButtonStyle.Text,onClick = { pendingTextualInversionDeleteId = null }) {
                            Text(stringResource(R.string.image_input_adapter_panels_cancel))
                        }
                    }
                )
            }
        }
        pendingParameterImport?.let { selection ->
            ImageGenerationParameterImportDialog(
                selection = selection,
                currentModelName = executionModel?.displayName.orEmpty(),
                currentTaskMode = taskMode,
                onSelectionChange = { pendingParameterImport = it },
                onDismiss = { pendingParameterImport = null },
                onConfirm = {
                    selection.applicationOrNull(confirm = true)?.let(::applyParameterImport)
                    pendingParameterImport = null
                }
            )
        }
    }
}
