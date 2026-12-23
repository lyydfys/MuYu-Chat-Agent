package com.muyuchat.feature.video.workspace.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaShape
import com.muyuchat.core.designsystem.McaSoftGlassTier
import com.muyuchat.core.designsystem.McaSwitch
import com.muyuchat.core.designsystem.mcaSoftGlass
import com.muyuchat.core.video.contract.MiniMaxH3AssetState
import com.muyuchat.core.video.contract.MiniMaxH3StyleLoraIds
import com.muyuchat.feature.video.workspace.R
import java.util.Locale

private val MMH3_RESOLUTIONS = listOf(
    320 to 192,
    192 to 320,
    480 to 288,
    288 to 480,
    384 to 576,
    384 to 640,
    576 to 384,
    512 to 288,
    640 to 352,
)
private val MMH3_FRAMES = listOf(5, 22, 39)

/**
 * Advanced-mode-only card for switching between the default Wan 2.2 TI2V-5B pipeline and the
 * optional MiniMax-H3 audiovisual engine. Zero chipset/model gating — universal device admission.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MiniMaxH3AdvancedCard(
    modelFamily: String,
    recipe: String,
    vaeMode: String,
    vaeBackend: String,
    audioEnabled: Boolean,
    width: Int,
    height: Int,
    frames: Int,
    ditMode: String = "q2_k_xl",
    upscaleMode: String = "off",
    faceRestoreEnabled: Boolean = false,
    rifeFactor: Int = 1,
    isImageToVideo: Boolean = false,
    inputImageUri: String? = null,
    endImageUri: String? = null,
    etaSeconds: Int = 0,
    selectedStyleLoras: Set<String> = emptySet(),
    assetState: MiniMaxH3AssetState?,
    assetsWired: Boolean,
    onSelectFamily: (String) -> Unit,
    onSelectRecipe: (String) -> Unit,
    onSelectVaeMode: (String) -> Unit,
    onVaeNpuChange: (Boolean) -> Unit,
    onAudioEnabledChange: (Boolean) -> Unit,
    onSelectResolution: (Int, Int) -> Unit,
    onSelectFrames: (Int) -> Unit,
    onSelectDitMode: (String) -> Unit = {},
    onSelectUpscaleMode: (String) -> Unit = {},
    onFaceRestoreChange: (Boolean) -> Unit = {},
    onSelectRifeFactor: (Int) -> Unit = {},
    onPickStartImage: () -> Unit = {},
    onClearStartImage: () -> Unit = {},
    onPickEndImage: () -> Unit = {},
    onClearEndImage: () -> Unit = {},
    onDeleteOptionalComponent: (String) -> Unit = {},
    onToggleStyleLora: (String) -> Unit = {},
    onRefreshAssets: () -> Unit,
    onDownloadAssets: () -> Unit,
    onCancelAssets: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isH3 = modelFamily == "minimax_h3"
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = McaShape.CardAction,
        border = BorderStroke(McaHairline.Width, McaHairline.default()),
        modifier = modifier
            .fillMaxWidth()
            .mcaSoftGlass(McaShape.CardAction, McaSoftGlassTier.Regular, sampleBackdrop = false)
            .testTag("video.minimax_h3_card"),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.video_mmh3_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    stringResource(R.string.video_mmh3_scope),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SelectablePill(
                    label = stringResource(R.string.video_mmh3_family_wan),
                    selected = !isH3,
                    onClick = { onSelectFamily("wan22") },
                    tag = "video.model_family.wan22",
                )
                SelectablePill(
                    label = stringResource(R.string.video_mmh3_family_h3),
                    selected = isH3,
                    onClick = { onSelectFamily("minimax_h3") },
                    tag = "video.model_family.minimax_h3",
                )
            }
            if (isH3) {
                HorizontalDivider(
                    thickness = McaHairline.Width,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                )
                Text(
                    stringResource(R.string.video_mmh3_dit_label),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SelectablePill(
                        label = stringResource(R.string.video_mmh3_dit_q2),
                        selected = ditMode != "q4_k" && ditMode != "flash_14b" && ditMode != "flash_14b_q6k",
                        onClick = { onSelectDitMode("q2_k_xl") },
                        tag = "video.mmh3.dit.q2_k_xl",
                    )
                    SelectablePill(
                        label = stringResource(R.string.video_mmh3_dit_q4),
                        selected = ditMode == "q4_k",
                        onClick = { onSelectDitMode("q4_k") },
                        tag = "video.mmh3.dit.q4_k",
                    )
                    SelectablePill(
                        label = stringResource(R.string.video_mmh3_dit_flash14b),
                        selected = ditMode == "flash_14b",
                        onClick = { onSelectDitMode("flash_14b") },
                        tag = "video.mmh3.dit.flash_14b",
                    )
                    SelectablePill(
                        label = stringResource(R.string.video_mmh3_dit_flash14b_q6k),
                        selected = ditMode == "flash_14b_q6k",
                        onClick = { onSelectDitMode("flash_14b_q6k") },
                        tag = "video.mmh3.dit.flash_14b_q6k",
                    )
                }
                val isFlash = ditMode == "flash_14b" || ditMode == "flash_14b_q6k"
                if (isFlash) {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                        shape = McaShape.CardAction,
                        modifier = Modifier.fillMaxWidth().testTag("video.mmh3.flash_mutex_banner"),
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                stringResource(R.string.video_mmh3_flash_mutex_hint),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                            A11yLabeledControl(
                                contentDescription = stringResource(R.string.video_mmh3_flash_switch_q4k),
                                onClick = { onSelectDitMode("q4_k") },
                            ) {
                                McaButton(
                                    onClick = { onSelectDitMode("q4_k") },
                                    style = McaButtonStyle.Outlined,
                                    modifier = Modifier.testTag("video.mmh3.switch_q4k"),
                                ) {
                                    Text(stringResource(R.string.video_mmh3_flash_switch_q4k))
                                }
                            }
                        }
                    }
                }
                Text(
                    stringResource(R.string.video_mmh3_frames_slot_label),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                )
                val startPickA11y = stringResource(
                    if (inputImageUri.isNullOrBlank()) R.string.video_mmh3_start_frame_pick_a11y
                    else R.string.video_mmh3_start_frame_change_a11y,
                )
                val startBtnLabel = stringResource(
                    if (inputImageUri.isNullOrBlank()) R.string.video_mmh3_start_frame_add
                    else R.string.video_mmh3_start_frame_selected,
                )
                val startClearLabel = stringResource(R.string.video_mmh3_start_frame_clear)
                val startClearA11y = stringResource(R.string.video_mmh3_start_frame_clear_a11y)
                val endPickA11y = stringResource(
                    if (endImageUri.isNullOrBlank()) R.string.video_mmh3_end_frame_pick_a11y
                    else R.string.video_mmh3_end_frame_change_a11y,
                )
                val endBtnLabel = stringResource(
                    if (endImageUri.isNullOrBlank()) R.string.video_mmh3_end_frame_add
                    else R.string.video_mmh3_end_frame_selected,
                )
                val endClearLabel = stringResource(R.string.video_mmh3_end_frame_clear)
                val endClearA11y = stringResource(R.string.video_mmh3_end_frame_clear_a11y)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    A11yLabeledControl(
                        contentDescription = startPickA11y,
                        onClick = onPickStartImage,
                    ) {
                        McaButton(
                            onClick = onPickStartImage,
                            style = if (!inputImageUri.isNullOrBlank()) McaButtonStyle.Primary else McaButtonStyle.Outlined,
                            modifier = Modifier.testTag("video.mmh3.start_frame_pick"),
                        ) {
                            Text(startBtnLabel)
                        }
                    }
                    if (!inputImageUri.isNullOrBlank()) {
                        A11yLabeledControl(contentDescription = startClearA11y, onClick = onClearStartImage) {
                            McaButton(onClick = onClearStartImage, style = McaButtonStyle.Text) {
                                Text(startClearLabel)
                            }
                        }
                    }
                    A11yLabeledControl(
                        contentDescription = endPickA11y,
                        onClick = onPickEndImage,
                    ) {
                        McaButton(
                            onClick = onPickEndImage,
                            style = if (!endImageUri.isNullOrBlank()) McaButtonStyle.Primary else McaButtonStyle.Outlined,
                            modifier = Modifier.testTag("video.mmh3.end_frame_pick"),
                        ) {
                            Text(endBtnLabel)
                        }
                    }
                    if (!endImageUri.isNullOrBlank()) {
                        A11yLabeledControl(contentDescription = endClearA11y, onClick = onClearEndImage) {
                            McaButton(onClick = onClearEndImage, style = McaButtonStyle.Text) {
                                Text(endClearLabel)
                            }
                        }
                    }
                }
                if (isImageToVideo && frames == 5) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                        shape = McaShape.CardAction,
                        modifier = Modifier.fillMaxWidth().testTag("video.mmh3.i2va_5f_warning"),
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                stringResource(R.string.video_mmh3_i2va_5f_hint),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            A11yLabeledControl(
                                contentDescription = stringResource(R.string.video_mmh3_i2va_switch_22f),
                                onClick = { onSelectFrames(22) },
                            ) {
                                McaButton(
                                    onClick = { onSelectFrames(22) },
                                    style = McaButtonStyle.Outlined,
                                ) {
                                    Text(stringResource(R.string.video_mmh3_i2va_switch_22f))
                                }
                            }
                        }
                    }
                }
                Text(
                    stringResource(R.string.video_mmh3_dit_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    stringResource(R.string.video_mmh3_recipe_label),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SelectablePill(
                        label = stringResource(R.string.video_mmh3_recipe_turbo_v13),
                        selected = recipe == "turbo_4step_v13",
                        onClick = { onSelectRecipe("turbo_4step_v13") },
                        tag = "video.mmh3.recipe.turbo_v13",
                    )
                    SelectablePill(
                        label = stringResource(R.string.video_mmh3_recipe_turbo_8step_v12),
                        selected = recipe == "turbo_8step_v12",
                        onClick = { onSelectRecipe("turbo_8step_v12") },
                        tag = "video.mmh3.recipe.turbo_8step_v12",
                    )
                    SelectablePill(
                        label = stringResource(R.string.video_mmh3_recipe_turbo_r64),
                        selected = recipe == "turbo_4step_r64",
                        onClick = { onSelectRecipe("turbo_4step_r64") },
                        tag = "video.mmh3.recipe.turbo_r64",
                    )
                    SelectablePill(
                        label = stringResource(R.string.video_mmh3_recipe_hyperflow),
                        selected = recipe == "hyperflow_8step",
                        onClick = { onSelectRecipe("hyperflow_8step") },
                        tag = "video.mmh3.recipe.hyperflow",
                    )
                }
                Text(
                    stringResource(R.string.video_mmh3_vae_label),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SelectablePill(
                        label = stringResource(R.string.video_mmh3_vae_stock),
                        selected = vaeMode != "lightvae_12l",
                        onClick = { onSelectVaeMode("stock_36l") },
                        tag = "video.mmh3.vae.stock",
                    )
                    SelectablePill(
                        label = stringResource(R.string.video_mmh3_vae_lightvae),
                        selected = vaeMode == "lightvae_12l",
                        onClick = { onSelectVaeMode("lightvae_12l") },
                        tag = "video.mmh3.vae.lightvae",
                    )
                }
                val vaeNpuEnabled = vaeBackend != "cpu"
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(
                            value = vaeNpuEnabled,
                            role = Role.Switch,
                            onValueChange = onVaeNpuChange,
                        )
                        .padding(vertical = 2.dp)
                        .testTag("video.mmh3.vae_npu_toggle"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.video_mmh3_vae_npu_title),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            stringResource(R.string.video_mmh3_vae_npu_hint),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    McaSwitch(checked = vaeNpuEnabled, onCheckedChange = null)
                }
                Text(
                    stringResource(R.string.video_mmh3_res_label),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    MMH3_RESOLUTIONS.forEach { (w, h) ->
                        SelectablePill(
                            label = "${w}×$h",
                            selected = width == w && height == h,
                            onClick = { onSelectResolution(w, h) },
                            tag = "video.mmh3.res.${w}x$h",
                        )
                    }
                }
                Text(
                    stringResource(R.string.video_mmh3_frames_label),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    MMH3_FRAMES.forEach { f ->
                        SelectablePill(
                            label = stringResource(R.string.video_mmh3_frames_option, f),
                            selected = frames == f,
                            onClick = { onSelectFrames(f) },
                            tag = "video.mmh3.frames.$f",
                        )
                    }
                }
                Text(
                    stringResource(R.string.video_mmh3_style_lora_label),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SelectablePill(
                        label = stringResource(R.string.video_mmh3_style_dance_choreo),
                        selected = MiniMaxH3StyleLoraIds.DANCE_CHOREO in selectedStyleLoras,
                        onClick = { onToggleStyleLora(MiniMaxH3StyleLoraIds.DANCE_CHOREO) },
                        tag = "video.mmh3.style.dance_choreo",
                    )
                    SelectablePill(
                        label = stringResource(R.string.video_mmh3_style_realism_people),
                        selected = MiniMaxH3StyleLoraIds.REALISM_PEOPLE in selectedStyleLoras,
                        onClick = { onToggleStyleLora(MiniMaxH3StyleLoraIds.REALISM_PEOPLE) },
                        tag = "video.mmh3.style.realism_people",
                    )
                    SelectablePill(
                        label = stringResource(R.string.video_mmh3_style_tiktok_v2),
                        selected = MiniMaxH3StyleLoraIds.TIKTOK_V2 in selectedStyleLoras,
                        onClick = { onToggleStyleLora(MiniMaxH3StyleLoraIds.TIKTOK_V2) },
                        tag = "video.mmh3.style.tiktok_v2",
                    )
                }
                Text(
                    stringResource(R.string.video_mmh3_style_lora_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    stringResource(R.string.video_mmh3_upscale_label),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SelectablePill(
                        label = stringResource(R.string.video_mmh3_upscale_off),
                        selected = upscaleMode != "esrgan_2x" && upscaleMode != "esrgan_4x",
                        onClick = { onSelectUpscaleMode("off") },
                        tag = "video.mmh3.upscale.off",
                    )
                    SelectablePill(
                        label = stringResource(R.string.video_mmh3_upscale_2x),
                        selected = upscaleMode == "esrgan_2x",
                        onClick = { onSelectUpscaleMode("esrgan_2x") },
                        tag = "video.mmh3.upscale.esrgan_2x",
                    )
                    SelectablePill(
                        label = stringResource(R.string.video_mmh3_upscale_4x),
                        selected = upscaleMode == "esrgan_4x",
                        onClick = { onSelectUpscaleMode("esrgan_4x") },
                        tag = "video.mmh3.upscale.esrgan_4x",
                    )
                }
                Text(
                    stringResource(R.string.video_mmh3_upscale_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    stringResource(R.string.video_mmh3_rife_label),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                )
                val rifeOffLabel = stringResource(R.string.video_mmh3_rife_off)
                val rife2xLabel = stringResource(R.string.video_mmh3_rife_2x)
                val rife3xLabel = stringResource(R.string.video_mmh3_rife_3x)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf(1 to rifeOffLabel, 2 to rife2xLabel, 3 to rife3xLabel).forEach { (factor, label) ->
                        SelectablePill(
                            label = label,
                            selected = rifeFactor == factor,
                            onClick = { onSelectRifeFactor(factor) },
                            tag = "video.mmh3.rife.${factor}x",
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(
                            value = faceRestoreEnabled,
                            role = Role.Switch,
                            onValueChange = onFaceRestoreChange,
                        )
                        .padding(vertical = 2.dp)
                        .testTag("video.mmh3.face_restore_toggle"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.video_mmh3_face_restore_title),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            stringResource(R.string.video_mmh3_face_restore_hint),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    McaSwitch(checked = faceRestoreEnabled, onCheckedChange = null)
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(
                            value = audioEnabled,
                            role = Role.Switch,
                            onValueChange = onAudioEnabledChange,
                        )
                        .padding(vertical = 2.dp)
                        .testTag("video.mmh3.audio_toggle"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.video_mmh3_audio_title),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            stringResource(R.string.video_mmh3_audio_hint),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    McaSwitch(checked = audioEnabled, onCheckedChange = null)
                }
                if (etaSeconds > 0) {
                    Text(
                        stringResource(
                            R.string.video_mmh3_eta_advisory,
                            com.muyuchat.feature.video.workspace.MiniMaxH3EtaEstimator.formatDuration(etaSeconds),
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.testTag("video.mmh3.eta"),
                    )
                }
                HorizontalDivider(
                    thickness = McaHairline.Width,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                )
                Text(
                    stringResource(R.string.video_mmh3_assets_title),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                )
                if (!assetsWired) {
                    Text(
                        stringResource(R.string.video_mmh3_assets_unwired),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    val state = assetState
                    if (state != null) {
                        val total = state.totalBytes.coerceAtLeast(1L)
                        val progress = (state.downloadedBytes.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                        Text(
                            stringResource(
                                R.string.video_mmh3_assets_progress,
                                formatGb(state.downloadedBytes),
                                formatGb(state.totalBytes),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (state.active) {
                            LinearProgressIndicator(
                                progress = { progress },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        state.message?.let { msg ->
                            Text(
                                msg,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (state.errorCode != null) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        state.components.forEach { comp ->
                            val reqLabel = stringResource(
                                if (comp.required) R.string.video_mmh3_assets_required
                                else R.string.video_mmh3_assets_optional,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "${if (comp.verified) "✓" else "○"} ${comp.label} [$reqLabel · ${formatGb(comp.expectedBytes)}]",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (comp.verified) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                                if (!comp.required && comp.present && !state.active) {
                                    val deleteOptA11y = stringResource(R.string.video_mmh3_optional_delete_a11y, comp.label)
                                    val deleteOptLabel = stringResource(R.string.video_mmh3_optional_delete)
                                    A11yLabeledControl(
                                        contentDescription = deleteOptA11y,
                                        onClick = { onDeleteOptionalComponent(comp.id) },
                                    ) {
                                        McaButton(
                                            onClick = { onDeleteOptionalComponent(comp.id) },
                                            style = McaButtonStyle.Text,
                                        ) {
                                            Text(deleteOptLabel)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (state?.active == true) {
                            McaButton(
                                onClick = onCancelAssets,
                                style = McaButtonStyle.Outlined,
                                modifier = Modifier.testTag("video.mmh3.cancel_assets"),
                            ) {
                                Text(stringResource(R.string.video_mmh3_assets_cancel))
                            }
                        } else {
                            McaButton(
                                onClick = onDownloadAssets,
                                style = McaButtonStyle.Primary,
                                modifier = Modifier.testTag("video.mmh3.download_assets"),
                            ) {
                                Text(stringResource(R.string.video_mmh3_assets_download))
                            }
                            McaButton(
                                onClick = onRefreshAssets,
                                style = McaButtonStyle.Outlined,
                                modifier = Modifier.testTag("video.mmh3.refresh_assets"),
                            ) {
                                Text(stringResource(R.string.video_mmh3_assets_refresh))
                            }
                        }
                    }
                }
                Text(
                    stringResource(R.string.video_mmh3_advisory),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("video.mmh3.advisory"),
                )
            }
        }
    }
}

@Composable
private fun SelectablePill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    tag: String,
) {
    McaButton(
        onClick = onClick,
        style = if (selected) McaButtonStyle.Primary else McaButtonStyle.Tonal,
        modifier = Modifier.testTag(tag),
    ) {
        Text(label)
    }
}

private fun formatGb(bytes: Long): String {
    val gib = bytes / (1024.0 * 1024.0 * 1024.0)
    return if (gib >= 1.0) String.format(Locale.US, "%.2f GB", gib)
    else String.format(Locale.US, "%.0f MB", bytes / (1024.0 * 1024.0))
}
