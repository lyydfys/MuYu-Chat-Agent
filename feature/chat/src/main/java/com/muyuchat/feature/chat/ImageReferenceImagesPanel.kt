package com.muyuchat.feature.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaChip
import org.json.JSONArray

internal const val MAX_IMAGE_EDIT_REFERENCE_COUNT = 16

internal fun imageReferenceUrisFromJson(raw: String): List<String> = try {
    val array = JSONArray(raw)
    buildList {
        for (index in 0 until minOf(array.length(), MAX_IMAGE_EDIT_REFERENCE_COUNT)) {
            array.optString(index).trim().takeIf(String::isNotEmpty)?.let(::add)
        }
    }
} catch (_: Exception) {
    emptyList()
}

internal fun imageReferenceUrisToJson(uris: List<String>): String = JSONArray().apply {
    uris.asSequence()
        .map(String::trim)
        .filter(String::isNotEmpty)
        .take(MAX_IMAGE_EDIT_REFERENCE_COUNT)
        .forEach(::put)
}.toString()

internal fun imageReferenceUrisWithSlotUpdated(
    current: List<String>,
    slotIndex: Int,
    newUri: String?,
): List<String> {
    if (slotIndex !in 0 until MAX_IMAGE_EDIT_REFERENCE_COUNT) return current
    val mutable = current.toMutableList()
    if (newUri.isNullOrBlank()) {
        if (slotIndex < mutable.size) mutable.removeAt(slotIndex)
    } else if (slotIndex < mutable.size) {
        mutable[slotIndex] = newUri
    } else if (mutable.size < MAX_IMAGE_EDIT_REFERENCE_COUNT) {
        mutable.add(newUri)
    }
    return mutable.take(MAX_IMAGE_EDIT_REFERENCE_COUNT)
}

@Composable
internal fun ImageReferenceImagesPanel(
    referenceImageUris: List<String>,
    increaseRefIndex: Boolean,
    onPickImageRole: (String) -> Unit,
    onClearImageRole: (String) -> Unit,
    onIncreaseRefIndexChange: (Boolean) -> Unit,
    maxReferenceCount: Int = MAX_IMAGE_EDIT_REFERENCE_COUNT,
    showIncreaseRefIndex: Boolean = true,
    titleOverride: String? = null,
    slotLabelRes: Int = R.string.image_input_generation_panels_reference_image_slot_label,
    slotHintOverride: String? = null,
    slotNumberOffset: Int = 0,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (slotHintOverride == null) {
            Text(
                text = titleOverride ?: stringResource(R.string.image_input_generation_panels_reference_images_title),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val effectiveMaxSlots = maxReferenceCount.coerceIn(0, MAX_IMAGE_EDIT_REFERENCE_COUNT)
        val slotCount = (referenceImageUris.size + 1).coerceAtMost(effectiveMaxSlots)
        for (slot in 0 until slotCount) {
            val uri = referenceImageUris.getOrNull(slot)
            val label = stringResource(slotLabelRes, slot + 1 + slotNumberOffset)
            ImageInputRoleRow(
                label = label,
                role = "ref_$slot",
                uri = uri,
                onPick = onPickImageRole,
                onClear = onClearImageRole,
                hint = slotHintOverride,
            )
        }
        if (showIncreaseRefIndex && referenceImageUris.size >= 2) {
            McaChip(
                selected = increaseRefIndex,
                onClick = { onIncreaseRefIndexChange(!increaseRefIndex) },
                label = {
                    Text(stringResource(R.string.image_input_generation_panels_increase_ref_index_label))
                },
            )
        }
    }
}
