package com.muyuchat.feature.video.workspace.ui

import android.app.ActivityManager
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.StatFs
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaIconSize
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaShape
import com.muyuchat.core.designsystem.McaSoftGlassTier
import com.muyuchat.core.designsystem.McaTextField
import com.muyuchat.core.designsystem.mcaSoftGlass
import com.muyuchat.core.video.contract.VideoLoraEntry
import com.muyuchat.core.video.contract.VideoLoraSelection
import com.muyuchat.feature.video.workspace.MiniMaxH3EtaEstimator
import com.muyuchat.feature.video.workspace.R
import com.muyuchat.feature.video.workspace.SimpleVideoSceneTemplate
import com.muyuchat.feature.video.workspace.SimpleVideoSceneTemplates
import java.io.File
import java.io.FileInputStream
import java.util.Locale

@Composable
internal fun SimpleSceneTemplatesRow(
    onApplyTemplate: (SimpleVideoSceneTemplate) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            stringResource(R.string.video_simple_scene_templates_label),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SimpleVideoSceneTemplates.ALL.forEach { template ->
                val shape = RoundedCornerShape(999.dp)
                val title = localizedSceneTemplateTitle(template)
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                    shape = shape,
                    border = BorderStroke(
                        McaHairline.Width,
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.35f),
                    ),
                    modifier = Modifier
                        .heightIn(min = 36.dp)
                        .clip(shape)
                        .clickable(role = Role.Button) { onApplyTemplate(template) }
                        .testTag("video.simple_scene_${template.id}"),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text(
                            title,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun localizedSceneTemplateTitle(template: SimpleVideoSceneTemplate): String {
    val resId = when (template.id) {
        "portrait_dance" -> R.string.video_simple_scene_portrait_dance
        "landscape_cam" -> R.string.video_simple_scene_landscape_cam
        "product_showcase" -> R.string.video_simple_scene_product_showcase
        "cinema_closeup" -> R.string.video_simple_scene_cinema_closeup
        "anime_remake" -> R.string.video_simple_scene_anime_remake
        "neon_night" -> R.string.video_simple_scene_neon_night
        else -> null
    }
    return if (resId != null) stringResource(resId) else template.title
}

@Composable
internal fun SimpleNegativePromptDrawer(
    negativePrompt: String,
    onNegativePromptChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(negativePrompt.isNotBlank()) }
    val drawerLabel = stringResource(
        if (negativePrompt.isBlank()) R.string.video_simple_negative_prompt_empty
        else R.string.video_simple_negative_prompt_filled,
    )
    val placeholderText = stringResource(R.string.video_simple_negative_prompt_placeholder)
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .clickable(role = Role.Button) { expanded = !expanded }
                .padding(vertical = 6.dp)
                .testTag("video.simple_negative_toggle"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                drawerLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Icon(
                if (expanded) McaIcons.ExpandLess else McaIcons.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(McaIconSize.S),
            )
        }
        AnimatedVisibility(visible = expanded) {
            McaTextField(
                value = negativePrompt,
                onValueChange = onNegativePromptChange,
                placeholder = { Text(placeholderText) },
                minLines = 1,
                maxLines = 3,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("video.simple_negative_input"),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SimpleLoraAndPostProcessCard(
    modelFamily: String,
    ditMode: String,
    loraEntries: List<VideoLoraEntry>,
    loraSelections: List<VideoLoraSelection>,
    rifeFactor: Int,
    upscaleMode: String,
    faceRestoreEnabled: Boolean,
    audioEnabled: Boolean,
    wan22DitQuant: String = "q4_0",
    postEnhanceEnabled: Boolean = true,
    preferHevc: Boolean = false,
    etaSeconds: Int,
    endImageUri: String?,
    isImageToVideo: Boolean,
    onToggleLora: (VideoLoraEntry) -> Unit,
    onLoraWeightChange: (String, Double) -> Unit,
    onImportLora: () -> Unit,
    onSelectRifeFactor: (Int) -> Unit,
    onToggleUpscale2x: () -> Unit,
    onToggleFaceRestore: () -> Unit,
    onToggleAudio: () -> Unit,
    onToggleWan22DitQuant: () -> Unit = {},
    onTogglePostEnhance: () -> Unit = {},
    onTogglePreferHevc: () -> Unit = {},
    onPickEndFrame: () -> Unit,
    onClearEndFrame: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isH3 = modelFamily == "minimax_h3"
    val isFlash14b = ditMode == "flash_14b" || ditMode == "flash_14b_q6k"
    val selById = loraSelections.associateBy { it.id }
    val activeSel = loraSelections.firstOrNull { it.enabled }
    val context = LocalContext.current
    val (ramGb, diskGb) = remember { readAvailRamAndDiskGb(context) }
    val memDiskLine = stringResource(R.string.video_simple_avail_ram_disk, ramGb, diskGb)
    val h3EtaPrefix = if (isH3) {
        stringResource(R.string.video_simple_h3_eta_prefix, MiniMaxH3EtaEstimator.formatDuration(etaSeconds))
    } else {
        ""
    }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = McaShape.Card,
        border = BorderStroke(McaHairline.Width, McaHairline.default()),
        modifier = modifier
            .fillMaxWidth()
            .mcaSoftGlass(McaShape.Card, McaSoftGlassTier.Regular, sampleBackdrop = false)
            .testTag("video.simple_extras_card"),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (isH3 && isImageToVideo) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        stringResource(R.string.video_simple_end_frame_label),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f),
                    )
                    McaButton(
                        onClick = onPickEndFrame,
                        style = if (!endImageUri.isNullOrBlank()) McaButtonStyle.Primary else McaButtonStyle.Outlined,
                        modifier = Modifier.testTag("video.simple_end_frame_pick"),
                    ) {
                        Text(
                            stringResource(
                                if (endImageUri.isNullOrBlank()) R.string.video_simple_end_frame_add
                                else R.string.video_simple_end_frame_selected,
                            ),
                        )
                    }
                    if (!endImageUri.isNullOrBlank()) {
                        McaButton(onClick = onClearEndFrame, style = McaButtonStyle.Text) {
                            Text(stringResource(R.string.video_simple_end_frame_clear))
                        }
                    }
                }
                HorizontalDivider(
                    thickness = McaHairline.Width,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.video_simple_lora_quick_label),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f),
                )
                McaButton(
                    onClick = onImportLora,
                    style = McaButtonStyle.Text,
                    modifier = Modifier.testTag("video.simple_import_lora"),
                ) {
                    Text(stringResource(R.string.video_simple_lora_import_btn))
                }
            }
            if (isH3 && isFlash14b) {
                Text(
                    stringResource(R.string.video_simple_lora_flash_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (loraEntries.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    loraEntries.take(8).forEach { entry ->
                        val selected = selById[entry.id]?.enabled == true
                        McaButton(
                            onClick = { onToggleLora(entry) },
                            style = if (selected) McaButtonStyle.Primary else McaButtonStyle.Tonal,
                        ) {
                            Text(entry.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                if (activeSel != null) {
                    val activeEntry = loraEntries.firstOrNull { it.id == activeSel.id }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            String.format(
                                Locale.US,
                                "%s · %.2f",
                                activeEntry?.displayName ?: activeSel.id,
                                activeSel.clampedWeight,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(0.42f),
                        )
                        Slider(
                            value = activeSel.clampedWeight.toFloat().coerceIn(0f, 1.5f),
                            onValueChange = { onLoraWeightChange(activeSel.id, it.toDouble()) },
                            valueRange = 0f..1.5f,
                            modifier = Modifier.weight(0.58f),
                        )
                    }
                }
            }

            HorizontalDivider(
                thickness = McaHairline.Width,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
            )
            Text(
                stringResource(R.string.video_simple_post_process_label),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                McaButton(
                    onClick = { onSelectRifeFactor(if (rifeFactor == 2) 1 else 2) },
                    style = if (rifeFactor == 2) McaButtonStyle.Primary else McaButtonStyle.Tonal,
                    modifier = Modifier.testTag("video.simple_post_rife2"),
                ) { Text(stringResource(R.string.video_simple_post_rife2)) }
                McaButton(
                    onClick = { onSelectRifeFactor(if (rifeFactor == 3) 1 else 3) },
                    style = if (rifeFactor == 3) McaButtonStyle.Primary else McaButtonStyle.Tonal,
                    modifier = Modifier.testTag("video.simple_post_rife3"),
                ) { Text(stringResource(R.string.video_simple_post_rife3)) }
                McaButton(
                    onClick = onToggleUpscale2x,
                    style = if (upscaleMode == "esrgan_2x") McaButtonStyle.Primary else McaButtonStyle.Tonal,
                    modifier = Modifier.testTag("video.simple_post_x2plus"),
                ) { Text(stringResource(R.string.video_simple_post_x2plus)) }
                McaButton(
                    onClick = onToggleFaceRestore,
                    style = if (faceRestoreEnabled) McaButtonStyle.Primary else McaButtonStyle.Tonal,
                    modifier = Modifier.testTag("video.simple_post_codeformer"),
                ) { Text(stringResource(R.string.video_simple_post_codeformer)) }
                McaButton(
                    onClick = onTogglePostEnhance,
                    style = if (postEnhanceEnabled) McaButtonStyle.Primary else McaButtonStyle.Tonal,
                    modifier = Modifier.testTag("video.simple_post_enhance"),
                ) { Text(stringResource(R.string.video_simple_post_enhance)) }
                if (!isH3) {
                    McaButton(
                        onClick = onToggleWan22DitQuant,
                        style = if (wan22DitQuant == "q4_k_m") McaButtonStyle.Primary else McaButtonStyle.Tonal,
                        modifier = Modifier.testTag("video.simple_post_q4km"),
                    ) { Text(stringResource(R.string.video_simple_post_q4km)) }
                }
                McaButton(
                    onClick = onTogglePreferHevc,
                    style = if (preferHevc) McaButtonStyle.Primary else McaButtonStyle.Tonal,
                    modifier = Modifier.testTag("video.simple_post_hevc"),
                ) { Text(stringResource(R.string.video_simple_post_hevc)) }
                if (isH3) {
                    McaButton(
                        onClick = onToggleAudio,
                        style = if (audioEnabled) McaButtonStyle.Primary else McaButtonStyle.Tonal,
                        modifier = Modifier.testTag("video.simple_post_audio"),
                    ) { Text(stringResource(R.string.video_simple_post_audio)) }
                }
            }

            HorizontalDivider(
                thickness = McaHairline.Width,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    McaIcons.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    h3EtaPrefix + memDiskLine,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("video.simple_resource_bar"),
                )
            }
        }
    }
}

internal fun readImageAspectRatio(context: Context, uriString: String): Pair<Int, Int>? = runCatching {
    val stream = if (uriString.startsWith("/")) {
        File(uriString).takeIf { it.isFile }?.let(::FileInputStream)
    } else {
        context.contentResolver.openInputStream(Uri.parse(uriString))
    } ?: return@runCatching null
    stream.use { input ->
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeStream(input, null, opts)
        if (opts.outWidth > 0 && opts.outHeight > 0) opts.outWidth to opts.outHeight else null
    }
}.getOrNull()

private fun readAvailRamAndDiskGb(context: Context): Pair<Double, Double> {
    val ramGb = runCatching {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val info = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(info)
        info.availMem / (1024.0 * 1024.0 * 1024.0)
    }.getOrDefault(0.0)
    val diskGb = runCatching {
        val stat = StatFs(context.filesDir.absolutePath)
        stat.availableBytes / (1024.0 * 1024.0 * 1024.0)
    }.getOrDefault(0.0)
    return ramGb to diskGb
}
