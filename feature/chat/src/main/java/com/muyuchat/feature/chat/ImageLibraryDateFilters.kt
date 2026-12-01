package com.muyuchat.feature.chat

import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.ui.res.stringResource
import com.muyuchat.feature.chat.R
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ImageLibraryDateFilterDialog(
    selectedStartDateMillis: Long?,
    selectedEndDateMillis: Long?,
    onDismiss: () -> Unit,
    onClear: () -> Unit,
    onConfirm: (Long, Long) -> Unit
) {
    val state = rememberDateRangePickerState(
        initialSelectedStartDateMillis = selectedStartDateMillis,
        initialSelectedEndDateMillis = selectedEndDateMillis
    )
    // i18n: stringResource 只能在 composable 作用域里取值。三个按钮文案都在
    // DatePickerDialog 的 confirmButton/dismissButton 槽位里，先在函数顶层取好再引用。
    val applyLabel = stringResource(R.string.image_library_date_filter_apply)
    val clearLabel = stringResource(R.string.image_library_date_filter_clear)
    val cancelLabel = stringResource(R.string.image_library_date_filter_cancel)
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            val start = state.selectedStartDateMillis
            McaButton(style = McaButtonStyle.Text,
                onClick = { start?.let { onConfirm(it, state.selectedEndDateMillis ?: it) } },
                enabled = start != null
            ) {
                Text(applyLabel)
            }
        },
        dismissButton = {
            if (selectedStartDateMillis != null) {
                McaButton(style = McaButtonStyle.Text,onClick = onClear) { Text(clearLabel) }
            }
            McaButton(style = McaButtonStyle.Text,onClick = onDismiss) { Text(cancelLabel) }
        }
    ) {
        DateRangePicker(
            state = state,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 560.dp),
            showModeToggle = false
        )
    }
}

internal fun formatImageLibraryDateRange(range: ImageLibraryDateRange): String {
    val zoneId = ZoneId.systemDefault()
    val formatter = DateTimeFormatter.ofPattern("MM/dd")
    val start = Instant.ofEpochMilli(range.startInclusiveMillis).atZone(zoneId).toLocalDate()
    val end = Instant.ofEpochMilli(range.endExclusiveMillis - 1L).atZone(zoneId).toLocalDate()
    return if (start == end) formatter.format(start) else "${formatter.format(start)}–${formatter.format(end)}"
}
