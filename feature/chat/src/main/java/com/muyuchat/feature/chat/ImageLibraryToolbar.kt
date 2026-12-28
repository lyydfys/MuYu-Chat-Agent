package com.muyuchat.feature.chat
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaChip
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaTextField
import com.muyuchat.core.designsystem.McaIconButton

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaIconSize
import com.muyuchat.feature.chat.R

// P9/S26：从 ImageWorkspaceScreens.kt 等值移出的图库工具栏簇（工具栏 + 日期过滤对话框 + 日期范围格式化）。
// 重新设计：高频筛选前置，技术筛选收敛进可展开的「高级筛选」面板，保留 100% 既有筛选能力。
@OptIn(ExperimentalLayoutApi::class)
@Composable
// P9/S26: private→internal（跨文件被 ImageWorkspaceScreens 复合区引用）
internal fun ImageLibraryToolbar(
    query: String,
    resultCount: Int,
    totalCount: Int,
    favoritesOnly: Boolean,
    selectedModelId: String?,
    selectedTaskMode: String?,
    selectedOperation: String?,
    selectedDateRange: ImageLibraryDateRange?,
    selectedDateStartUtcMillis: Long?,
    selectedDateEndUtcMillis: Long?,
    selectedDimensionsKey: String?,
    selectedScheduler: String?,
    selectedRuntime: String?,
    selectedDevice: String?,
    newestFirst: Boolean,
    models: List<Pair<String, String>>,
    taskModes: List<String>,
    operations: List<String>,
    dimensions: List<ImageLibraryDimensions>,
    schedulers: List<String>,
    runtimes: List<String>,
    devices: List<String>,
    selectionMode: Boolean,
    selectedCount: Int,
    batchSaving: Boolean,
    allVisibleSelected: Boolean,
    onQueryChange: (String) -> Unit,
    onFavoritesOnlyChange: (Boolean) -> Unit,
    onModelChange: (String?) -> Unit,
    onTaskModeChange: (String?) -> Unit,
    onOperationChange: (String?) -> Unit,
    onDateRangeChange: (Long?, Long?) -> Unit,
    onDimensionsChange: (String?) -> Unit,
    onSchedulerChange: (String?) -> Unit,
    onRuntimeChange: (String?) -> Unit,
    onDeviceChange: (String?) -> Unit,
    onNewestFirstChange: (Boolean) -> Unit,
    onClearFilters: () -> Unit,
    onSelectionModeChange: (Boolean) -> Unit,
    onSelectAllVisible: () -> Unit,
    onBatchSave: () -> Unit,
    onBatchDelete: () -> Unit,
    onOpenBackup: () -> Unit
) {
    var showModelMenu by remember { mutableStateOf(false) }
    var showTaskMenu by remember { mutableStateOf(false) }
    var showOperationMenu by remember { mutableStateOf(false) }
    var showDatePicker by remember { mutableStateOf(false) }
    var showDimensionsMenu by remember { mutableStateOf(false) }
    var showSchedulerMenu by remember { mutableStateOf(false) }
    var showRuntimeMenu by remember { mutableStateOf(false) }
    var showDeviceMenu by remember { mutableStateOf(false) }
    var advancedFiltersExpanded by rememberSaveable { mutableStateOf(false) }
    val selectedModelLabel = models.firstOrNull { it.first == selectedModelId }?.second
    val selectedTaskLabel = when (selectedTaskMode) {
        "ultrafix" -> "UltraFix"
        else -> ImageGenerationUiTaskMode.entries
            .firstOrNull { it.wireName == selectedTaskMode }
            ?.label
            ?: selectedTaskMode
    }
    val selectedOperationLabel = ImageLibraryOperationFacet.labelFor(selectedOperation)
    val secondaryActiveCount = listOfNotNull(
        selectedOperation,
        selectedDateRange,
        selectedDimensionsKey,
        selectedScheduler,
        selectedRuntime,
        (!newestFirst).takeIf { it }
    ).size
    val activeFilterCount = listOfNotNull(
        favoritesOnly.takeIf { it },
        selectedModelId,
        selectedTaskMode,
        selectedOperation,
        selectedDateRange,
        selectedDimensionsKey,
        selectedScheduler,
        selectedRuntime,
        selectedDevice,
        query.takeIf(String::isNotBlank)
    ).size
    val searchHint = stringResource(R.string.image_library_toolbar_search_hint)
    val clearSearchLabel = stringResource(R.string.image_library_toolbar_clear_search)
    val favoritesLabel = stringResource(R.string.image_library_toolbar_favorites)
    val modelFallbackLabel = stringResource(R.string.image_library_toolbar_model_fallback)
    val allModelsLabel = stringResource(R.string.image_library_toolbar_all_models)
    val modeFallbackLabel = stringResource(R.string.image_library_toolbar_mode_fallback)
    val allModesLabel = stringResource(R.string.image_library_toolbar_all_modes)
    val operationFallbackLabel = stringResource(R.string.image_library_toolbar_operation_fallback)
    val allOperationsLabel = stringResource(R.string.image_library_toolbar_all_operations)
    val dateFallbackLabel = stringResource(R.string.image_library_toolbar_date_fallback)
    val dimensionsFallbackLabel = stringResource(R.string.image_library_toolbar_dimensions_fallback)
    val allDimensionsLabel = stringResource(R.string.image_library_toolbar_all_dimensions)
    val allSchedulersLabel = stringResource(R.string.image_library_toolbar_all_schedulers)
    val allRuntimesLabel = stringResource(R.string.image_library_toolbar_all_runtimes)
    val deviceFallbackLabel = stringResource(R.string.image_library_toolbar_device_fallback)
    val allDevicesLabel = stringResource(R.string.image_library_toolbar_all_devices)
    val newestFirstLabel = stringResource(R.string.image_library_toolbar_newest_first)
    val oldestFirstLabel = stringResource(R.string.image_library_toolbar_oldest_first)
    val clearFiltersLabel = stringResource(R.string.image_library_toolbar_clear_filters, activeFilterCount)
    val advancedFiltersLabel = if (secondaryActiveCount > 0) {
        stringResource(R.string.image_library_toolbar_advanced_filters_count, secondaryActiveCount)
    } else {
        stringResource(R.string.image_library_toolbar_advanced_filters)
    }
    val finishSelectionLabel = stringResource(R.string.image_library_toolbar_finish_selection)
    val enterSelectionLabel = stringResource(R.string.image_library_toolbar_enter_selection)
    val selectedCountLabel =
        pluralStringResource(R.plurals.image_library_toolbar_selected_count_p, selectedCount, selectedCount)
    val deselectAllLabel = stringResource(R.string.image_library_toolbar_deselect_all)
    val selectAllResultsLabel = stringResource(R.string.image_library_toolbar_select_all_results)
    val savingLabel = stringResource(R.string.image_library_toolbar_saving)
    val saveLabel = stringResource(R.string.image_library_toolbar_save)
    val deleteLabel = stringResource(R.string.image_library_toolbar_delete)
    val totalImageCountLabel =
        pluralStringResource(R.plurals.image_library_toolbar_total_image_count_p, totalCount, totalCount)
    val filteredImageCountLabel = stringResource(
        R.string.image_library_toolbar_filtered_image_count,
        resultCount,
        totalCount
    )
    val backupAndRestoreLabel = stringResource(R.string.image_library_toolbar_backup_and_restore)
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        McaTextField(
            value = query,
            onValueChange = onQueryChange,
            label = { Text(searchHint) },
            leadingIcon = { Icon(McaIcons.Search, contentDescription = null) },
            trailingIcon = if (query.isNotEmpty()) {
                {
                    McaIconButton(
                        contentDescription = clearSearchLabel,
                        onClick = { onQueryChange("") },
                        glyphSize = McaIconSize.L
                    ) {
                        Icon(McaIcons.Close, contentDescription = null)
                    }
                }
            } else {
                null
            },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            McaChip(
                selected = favoritesOnly,
                onClick = { onFavoritesOnlyChange(!favoritesOnly) },
                label = { Text(favoritesLabel) },
                leadingIcon = {
                    Icon(
                        if (favoritesOnly) McaIcons.Favorite else McaIcons.FavoriteBorder,
                        contentDescription = null,
                        modifier = Modifier.size(McaIconSize.S)
                    )
                }
            )
            if (models.isNotEmpty()) {
                Box {
                    McaChip(
                        selected = selectedModelId != null,
                        onClick = { showModelMenu = true },
                        label = { Text(selectedModelLabel ?: modelFallbackLabel) },
                        leadingIcon = {
                            Icon(McaIcons.FilterList, contentDescription = null, modifier = Modifier.size(McaIconSize.S))
                        }
                    )
                    DropdownMenu(
                        expanded = showModelMenu,
                        onDismissRequest = { showModelMenu = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text(allModelsLabel) },
                            onClick = {
                                onModelChange(null)
                                showModelMenu = false
                            }
                        )
                        models.forEach { (id, label) ->
                            DropdownMenuItem(
                                text = { Text(label) },
                                onClick = {
                                    onModelChange(id)
                                    showModelMenu = false
                                }
                            )
                        }
                    }
                }
            }
            if (taskModes.isNotEmpty()) {
                Box {
                    McaChip(
                        selected = selectedTaskMode != null,
                        onClick = { showTaskMenu = true },
                        label = { Text(selectedTaskLabel ?: modeFallbackLabel) }
                    )
                    DropdownMenu(
                        expanded = showTaskMenu,
                        onDismissRequest = { showTaskMenu = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text(allModesLabel) },
                            onClick = {
                                onTaskModeChange(null)
                                showTaskMenu = false
                            }
                        )
                        taskModes.forEach { mode ->
                            val label = when (mode) {
                                "ultrafix" -> "UltraFix"
                                else -> ImageGenerationUiTaskMode.entries
                                    .firstOrNull { it.wireName == mode }
                                    ?.label
                                    ?: mode
                            }
                            DropdownMenuItem(
                                text = { Text(label) },
                                onClick = {
                                    onTaskModeChange(mode)
                                    showTaskMenu = false
                                }
                            )
                        }
                    }
                }
            }
            if (devices.isNotEmpty() || selectedDevice != null) {
                Box {
                    McaChip(
                        selected = selectedDevice != null,
                        onClick = { showDeviceMenu = true },
                        label = { Text(selectedDevice ?: deviceFallbackLabel) }
                    )
                    DropdownMenu(
                        expanded = showDeviceMenu,
                        onDismissRequest = { showDeviceMenu = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text(allDevicesLabel) },
                            onClick = {
                                onDeviceChange(null)
                                showDeviceMenu = false
                            }
                        )
                        devices.forEach { device ->
                            DropdownMenuItem(
                                text = { Text(device) },
                                onClick = {
                                    onDeviceChange(device)
                                    showDeviceMenu = false
                                }
                            )
                        }
                    }
                }
            }
            McaChip(
                selected = advancedFiltersExpanded || secondaryActiveCount > 0,
                onClick = { advancedFiltersExpanded = !advancedFiltersExpanded },
                label = { Text(advancedFiltersLabel) },
                leadingIcon = {
                    Icon(McaIcons.Tune, contentDescription = null, modifier = Modifier.size(McaIconSize.Xs))
                },
                trailingIcon = {
                    Icon(
                        if (advancedFiltersExpanded) McaIcons.KeyboardArrowUp else McaIcons.KeyboardArrowDown,
                        contentDescription = null,
                        modifier = Modifier.size(McaIconSize.Xs)
                    )
                }
            )
            if (activeFilterCount > 0) {
                McaChip(
                    selected = false,
                    onClick = onClearFilters,
                    label = { Text(clearFiltersLabel) },
                    leadingIcon = {
                        Icon(McaIcons.Close, contentDescription = null, modifier = Modifier.size(McaIconSize.S))
                    }
                )
            }
            McaChip(
                selected = selectionMode,
                onClick = { onSelectionModeChange(!selectionMode) },
                label = { Text(if (selectionMode) finishSelectionLabel else enterSelectionLabel) }
            )
        }
        AnimatedVisibility(visible = advancedFiltersExpanded) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f),
                border = McaHairline.stroke()
            ) {
                FlowRow(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (operations.isNotEmpty() || selectedOperation != null) {
                        Box {
                            McaChip(
                                selected = selectedOperation != null,
                                onClick = { showOperationMenu = true },
                                label = { Text(selectedOperationLabel ?: operationFallbackLabel) }
                            )
                            DropdownMenu(
                                expanded = showOperationMenu,
                                onDismissRequest = { showOperationMenu = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text(allOperationsLabel) },
                                    onClick = {
                                        onOperationChange(null)
                                        showOperationMenu = false
                                    }
                                )
                                operations.forEach { operation ->
                                    DropdownMenuItem(
                                        text = { Text(ImageLibraryOperationFacet.labelFor(operation) ?: operation) },
                                        onClick = {
                                            onOperationChange(operation)
                                            showOperationMenu = false
                                        }
                                    )
                                }
                            }
                        }
                    }
                    McaChip(
                        selected = selectedDateRange != null,
                        onClick = { showDatePicker = true },
                        label = {
                            Text(selectedDateRange?.let(::formatImageLibraryDateRange) ?: dateFallbackLabel)
                        }
                    )
                    if (dimensions.isNotEmpty() || selectedDimensionsKey != null) {
                        Box {
                            McaChip(
                                selected = selectedDimensionsKey != null,
                                onClick = { showDimensionsMenu = true },
                                label = {
                                    Text(
                                        dimensions.firstOrNull { it.key == selectedDimensionsKey }?.label
                                            ?: selectedDimensionsKey
                                            ?: dimensionsFallbackLabel
                                    )
                                }
                            )
                            DropdownMenu(
                                expanded = showDimensionsMenu,
                                onDismissRequest = { showDimensionsMenu = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text(allDimensionsLabel) },
                                    onClick = {
                                        onDimensionsChange(null)
                                        showDimensionsMenu = false
                                    }
                                )
                                dimensions.forEach { size ->
                                    DropdownMenuItem(
                                        text = { Text(size.label) },
                                        onClick = {
                                            onDimensionsChange(size.key)
                                            showDimensionsMenu = false
                                        }
                                    )
                                }
                            }
                        }
                    }
                    if (schedulers.isNotEmpty() || selectedScheduler != null) {
                        Box {
                            McaChip(
                                selected = selectedScheduler != null,
                                onClick = { showSchedulerMenu = true },
                                label = { Text(selectedScheduler ?: "Scheduler") }
                            )
                            DropdownMenu(
                                expanded = showSchedulerMenu,
                                onDismissRequest = { showSchedulerMenu = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text(allSchedulersLabel) },
                                    onClick = {
                                        onSchedulerChange(null)
                                        showSchedulerMenu = false
                                    }
                                )
                                schedulers.forEach { scheduler ->
                                    DropdownMenuItem(
                                        text = { Text(scheduler) },
                                        onClick = {
                                            onSchedulerChange(scheduler)
                                            showSchedulerMenu = false
                                        }
                                    )
                                }
                            }
                        }
                    }
                    if (runtimes.isNotEmpty() || selectedRuntime != null) {
                        Box {
                            McaChip(
                                selected = selectedRuntime != null,
                                onClick = { showRuntimeMenu = true },
                                label = { Text(selectedRuntime ?: "Runtime") }
                            )
                            DropdownMenu(
                                expanded = showRuntimeMenu,
                                onDismissRequest = { showRuntimeMenu = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text(allRuntimesLabel) },
                                    onClick = {
                                        onRuntimeChange(null)
                                        showRuntimeMenu = false
                                    }
                                )
                                runtimes.forEach { runtime ->
                                    DropdownMenuItem(
                                        text = { Text(runtime) },
                                        onClick = {
                                            onRuntimeChange(runtime)
                                            showRuntimeMenu = false
                                        }
                                    )
                                }
                            }
                        }
                    }
                    McaChip(
                        selected = !newestFirst,
                        onClick = { onNewestFirstChange(!newestFirst) },
                        label = { Text(if (newestFirst) newestFirstLabel else oldestFirstLabel) }
                    )
                }
            }
        }
        if (selectionMode) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        selectedCountLabel,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    McaButton(
                        style = McaButtonStyle.Text,
                        onClick = onSelectAllVisible,
                        enabled = resultCount > 0 && !batchSaving
                    ) {
                        Text(if (allVisibleSelected) deselectAllLabel else selectAllResultsLabel)
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    McaButton(
                        style = McaButtonStyle.Text,
                        onClick = onBatchSave,
                        enabled = selectedCount > 0 && !batchSaving
                    ) {
                        Text(if (batchSaving) savingLabel else saveLabel)
                    }
                    McaButton(
                        style = McaButtonStyle.Text,
                        onClick = onBatchDelete,
                        enabled = selectedCount > 0 && !batchSaving,
                        contentColor = MaterialTheme.colorScheme.error
                    ) {
                        Text(deleteLabel)
                    }
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                if (resultCount == totalCount) totalImageCountLabel else filteredImageCountLabel,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            McaButton(style = McaButtonStyle.Text, onClick = onOpenBackup) {
                Icon(McaIcons.Download, contentDescription = null, modifier = Modifier.size(McaIconSize.S))
                Spacer(modifier = Modifier.width(6.dp))
                Text(backupAndRestoreLabel)
            }
        }
    }
    if (showDatePicker) {
        ImageLibraryDateFilterDialog(
            selectedStartDateMillis = selectedDateStartUtcMillis,
            selectedEndDateMillis = selectedDateEndUtcMillis,
            onDismiss = { showDatePicker = false },
            onClear = {
                onDateRangeChange(null, null)
                showDatePicker = false
            },
            onConfirm = { start, end ->
                onDateRangeChange(start, end)
                showDatePicker = false
            }
        )
    }
}
