@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.muyuchat.feature.chat
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaChip
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaIconButton

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import com.muyuchat.core.designsystem.McaDialog
import com.muyuchat.core.designsystem.McaChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import com.muyuchat.core.designsystem.McaIconSize

@Composable
internal fun PositionedMaskDrawingDialog(
    cursor: NormalizedImagePoint,
    mode: ImageMaskStrokeMode,
    radius: Double,
    stepFraction: Double,
    error: String?,
    onStepFractionChange: (Double) -> Unit,
    onMove: (horizontalDirection: Int, verticalDirection: Int) -> Unit,
    onApply: () -> Unit,
    onDismiss: () -> Unit
) {
    // 文案在 composable 顶层取一次，供下面的标题、状态行、按钮和无障碍描述复用。
    val dialogTitle = stringResource(R.string.image_editor_mask_overlays_dialog_title)
    val cursorPositionText = stringResource(
        R.string.image_editor_mask_overlays_cursor_position,
        (cursor.x * 100).roundToInt(),
        (cursor.y * 100).roundToInt()
    )
    val strokeModeLabel = stringResource(
        if (mode == ImageMaskStrokeMode.BRUSH) {
            R.string.image_editor_mask_overlays_mode_brush
        } else {
            R.string.image_editor_mask_overlays_mode_eraser
        }
    )
    val strokeStatusText = stringResource(
        R.string.image_editor_mask_overlays_stroke_status,
        strokeModeLabel,
        (radius * 100).roundToInt()
    )
    val stepOptions = listOf(
        0.05 to stringResource(R.string.image_editor_mask_overlays_step_label, 5),
        0.10 to stringResource(R.string.image_editor_mask_overlays_step_label, 10)
    )
    val moveUpDescription = stringResource(R.string.image_editor_mask_overlays_move_up)
    val moveLeftDescription = stringResource(R.string.image_editor_mask_overlays_move_left)
    val moveRightDescription = stringResource(R.string.image_editor_mask_overlays_move_right)
    val moveDownDescription = stringResource(R.string.image_editor_mask_overlays_move_down)
    val applyAtCursorLabel = stringResource(R.string.image_editor_mask_overlays_apply_at_cursor)
    val closeLabel = stringResource(R.string.image_editor_mask_overlays_close)

    McaDialog(
        onDismissRequest = onDismiss,
        title = { Text(dialogTitle) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    cursorPositionText,
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    strokeStatusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    stepOptions.forEach { (step, label) ->
                        McaChip(
                            selected = stepFraction == step,
                            onClick = { onStepFractionChange(step) },
                            label = { Text(label) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center
                ) {
                    McaIconButton(
                        contentDescription = moveUpDescription,
                        onClick = { onMove(0, -1) },
                        modifier = Modifier.size(48.dp),
                        glyphSize = McaIconSize.L
                    ) { Icon(McaIcons.KeyboardArrowUp, contentDescription = null) }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    McaIconButton(
                        contentDescription = moveLeftDescription,
                        onClick = { onMove(-1, 0) },
                        modifier = Modifier.size(48.dp),
                        glyphSize = McaIconSize.L
                    ) {
                        Icon(McaIcons.Previous, contentDescription = null)
                    }
                    Spacer(Modifier.size(48.dp))
                    McaIconButton(
                        contentDescription = moveRightDescription,
                        onClick = { onMove(1, 0) },
                        modifier = Modifier.size(48.dp),
                        glyphSize = McaIconSize.L
                    ) {
                        Icon(McaIcons.Forward, contentDescription = null)
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center
                ) {
                    McaIconButton(
                        contentDescription = moveDownDescription,
                        onClick = { onMove(0, 1) },
                        modifier = Modifier.size(48.dp),
                        glyphSize = McaIconSize.L
                    ) { Icon(McaIcons.KeyboardArrowDown, contentDescription = null) }
                }
                error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            McaButton(style = McaButtonStyle.Primary,
                onClick = onApply,
                modifier = Modifier.heightIn(min = 48.dp)
            ) { Text(applyAtCursorLabel) }
        },
        dismissButton = {
            McaButton(style = McaButtonStyle.Text,
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp)
            ) { Text(closeLabel) }
        }
    )
}
