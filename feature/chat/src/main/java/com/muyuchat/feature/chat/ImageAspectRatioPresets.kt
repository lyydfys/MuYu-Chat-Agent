package com.muyuchat.feature.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaChip
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal data class ImageAspectRatioPreset(
    val id: String,
    val label: String,
    val width: Int,
    val height: Int
)

private val STANDARD_IMAGE_ASPECT_RATIOS: List<Pair<String, Pair<Int, Int>>> = listOf(
    "1:1" to (1 to 1),
    "3:4" to (3 to 4),
    "4:3" to (4 to 3),
    "2:3" to (2 to 3),
    "3:2" to (3 to 2),
    "9:16" to (9 to 16),
    "16:9" to (16 to 9)
)

internal fun computeImageAspectRatioPresets(
    defaultWidth: Int,
    defaultHeight: Int,
    minWidth: Int,
    maxWidth: Int,
    minHeight: Int,
    maxHeight: Int,
    widthMultiple: Int,
    heightMultiple: Int
): List<ImageAspectRatioPreset> {
    if (minWidth >= maxWidth || minHeight >= maxHeight || widthMultiple <= 0 || heightMultiple <= 0) {
        return emptyList()
    }
    val clampedDefaultW = defaultWidth.takeIf { it > 0 }?.coerceIn(minWidth, maxWidth)
        ?: 512.coerceIn(minWidth, maxWidth)
    val clampedDefaultH = defaultHeight.takeIf { it > 0 }?.coerceIn(minHeight, maxHeight)
        ?: 512.coerceIn(minHeight, maxHeight)
    val targetArea = clampedDefaultW.toDouble() * clampedDefaultH.toDouble()

    fun snapAligned(raw: Double, minBound: Int, maxBound: Int, multiple: Int): Int {
        val minStep = (minBound + multiple - 1) / multiple
        val maxStep = maxBound / multiple
        if (minStep > maxStep) return minBound.coerceIn(minBound, maxBound)
        val step = (raw / multiple.toDouble()).roundToInt().coerceIn(minStep, maxStep)
        return step * multiple
    }

    val seen = LinkedHashSet<Pair<Int, Int>>()
    val presets = ArrayList<ImageAspectRatioPreset>(STANDARD_IMAGE_ASPECT_RATIOS.size)
    for ((label, ratio) in STANDARD_IMAGE_ASPECT_RATIOS) {
        val (rw, rh) = ratio
        val snappedW: Int
        val snappedH: Int
        if (rw == rh && clampedDefaultW == clampedDefaultH) {
            snappedW = snapAligned(clampedDefaultW.toDouble(), minWidth, maxWidth, widthMultiple)
            snappedH = snapAligned(clampedDefaultH.toDouble(), minHeight, maxHeight, heightMultiple)
        } else {
            var w = sqrt(targetArea * rw.toDouble() / rh.toDouble())
            var h = sqrt(targetArea * rh.toDouble() / rw.toDouble())
            if (w > maxWidth) {
                val scale = maxWidth.toDouble() / w
                w *= scale
                h *= scale
            }
            if (h > maxHeight) {
                val scale = maxHeight.toDouble() / h
                w *= scale
                h *= scale
            }
            if (w < minWidth) {
                val scale = minWidth.toDouble() / w
                w *= scale
                h *= scale
            }
            if (h < minHeight) {
                val scale = minHeight.toDouble() / h
                w *= scale
                h *= scale
            }
            snappedW = snapAligned(w, minWidth, maxWidth, widthMultiple)
            snappedH = snapAligned(h, minHeight, maxHeight, heightMultiple)
        }
        val orientationMatches = when {
            rw < rh -> snappedW < snappedH
            rw > rh -> snappedW > snappedH
            else -> snappedW == snappedH
        }
        if (!orientationMatches) continue
        if (snappedW !in minWidth..maxWidth || snappedH !in minHeight..maxHeight) continue
        if (snappedW % widthMultiple != 0 || snappedH % heightMultiple != 0) continue
        if (seen.add(snappedW to snappedH)) {
            presets += ImageAspectRatioPreset(
                id = "${label}_${snappedW}x${snappedH}",
                label = label,
                width = snappedW,
                height = snappedH
            )
        }
    }
    return presets
}

@Composable
internal fun ImageAspectRatioPresetsRow(
    defaultWidth: Int,
    defaultHeight: Int,
    minWidth: Int,
    maxWidth: Int,
    minHeight: Int,
    maxHeight: Int,
    widthMultiple: Int,
    heightMultiple: Int,
    currentWidth: Int?,
    currentHeight: Int?,
    onSelectSize: (width: Int, height: Int) -> Unit
) {
    val presets = remember(
        defaultWidth,
        defaultHeight,
        minWidth,
        maxWidth,
        minHeight,
        maxHeight,
        widthMultiple,
        heightMultiple
    ) {
        computeImageAspectRatioPresets(
            defaultWidth = defaultWidth,
            defaultHeight = defaultHeight,
            minWidth = minWidth,
            maxWidth = maxWidth,
            minHeight = minHeight,
            maxHeight = maxHeight,
            widthMultiple = widthMultiple,
            heightMultiple = heightMultiple
        )
    }
    if (presets.isEmpty()) return
    Text(
        stringResource(R.string.image_input_generation_panels_aspect_ratio_presets_label),
        style = MaterialTheme.typography.labelMedium
    )
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(presets, key = { it.id }, contentType = { "aspect_ratio_chip" }) { preset ->
            McaChip(
                selected = currentWidth == preset.width && currentHeight == preset.height,
                onClick = { onSelectSize(preset.width, preset.height) },
                label = { Text("${preset.label} (${preset.width}×${preset.height})") }
            )
        }
    }
}
