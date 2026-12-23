package com.muyuchat.feature.video.workspace.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaDialog
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaShape
import com.muyuchat.core.designsystem.McaSoftGlassTier
import com.muyuchat.core.designsystem.McaSwitch
import com.muyuchat.core.designsystem.McaTextField
import com.muyuchat.core.designsystem.mcaSoftGlass
import com.muyuchat.core.video.contract.VideoLoraEntry
import com.muyuchat.core.video.contract.VideoLoraFamily
import com.muyuchat.core.video.contract.VideoLoraSelection
import com.muyuchat.feature.video.workspace.R

/**
 * Custom & built-in LoRA stack manager card supporting SAF file import, folder scan,
 * HTTP/HTTPS download, header-sniffed family badge, per-LoRA enable/weight slider, trigger-word
 * insertion, and safe deletion of user-imported files.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VideoLoraManagerCard(
    entries: List<VideoLoraEntry>,
    selections: List<VideoLoraSelection>,
    activeFamily: String,
    isFlash14b: Boolean,
    statusMessage: String?,
    onImportFile: () -> Unit,
    onScanDirectory: () -> Unit,
    onDownloadUrl: (String) -> Unit,
    onToggleEntry: (VideoLoraEntry) -> Unit,
    onWeightChange: (String, Double) -> Unit,
    onInsertTriggerWords: (String) -> Unit,
    onUpdateTriggerWords: (String, String) -> Unit,
    onDeleteCustom: (String) -> Unit,
    onSwitchToQ4k31b: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var showUrlDialog by remember { mutableStateOf(false) }
    var deleteCandidate by remember { mutableStateOf<VideoLoraEntry?>(null) }
    var editingTriggerEntry by remember { mutableStateOf<VideoLoraEntry?>(null) }
    val selById = selections.associateBy { it.id }

    val titleText = stringResource(R.string.video_lora_manager_title)
    val availableCountText = stringResource(R.string.video_lora_manager_available_count, entries.size)
    val importFileLabel = stringResource(R.string.video_lora_manager_import_file)
    val importFileA11y = stringResource(R.string.video_lora_manager_import_file_a11y)
    val scanDirLabel = stringResource(R.string.video_lora_manager_scan_dir)
    val scanDirA11y = stringResource(R.string.video_lora_manager_scan_dir_a11y)
    val importUrlLabel = stringResource(R.string.video_lora_manager_import_url)
    val importUrlA11y = stringResource(R.string.video_lora_manager_import_url_a11y)
    val flashMutexHint = stringResource(R.string.video_lora_manager_flash_mutex_hint)
    val switchQ4kLabel = stringResource(R.string.video_lora_manager_flash_switch_q4k)
    val switchQ4kA11y = stringResource(R.string.video_lora_manager_flash_switch_q4k_a11y)
    val emptyText = stringResource(R.string.video_lora_manager_empty)
    val unknownFamilyBadge = stringResource(R.string.video_lora_manager_family_unknown)
    val insertTriggerLabel = stringResource(R.string.video_lora_manager_insert_trigger)
    val editTriggerLabel = stringResource(R.string.video_lora_manager_edit_trigger)
    val deleteLabel = stringResource(R.string.video_lora_manager_delete)
    val cancelLabel = stringResource(R.string.video_lora_manager_cancel)

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = McaShape.CardAction,
        border = BorderStroke(McaHairline.Width, McaHairline.default()),
        modifier = modifier
            .fillMaxWidth()
            .mcaSoftGlass(McaShape.CardAction, McaSoftGlassTier.Regular, sampleBackdrop = false)
            .testTag("video.lora_manager"),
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
                    titleText,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    availableCountText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                A11yLabeledControl(contentDescription = importFileA11y, onClick = onImportFile) {
                    McaButton(
                        onClick = onImportFile,
                        style = McaButtonStyle.Primary,
                        modifier = Modifier.testTag("video.lora.import_file"),
                    ) { Text(importFileLabel) }
                }
                A11yLabeledControl(contentDescription = scanDirA11y, onClick = onScanDirectory) {
                    McaButton(
                        onClick = onScanDirectory,
                        style = McaButtonStyle.Outlined,
                        modifier = Modifier.testTag("video.lora.scan_dir"),
                    ) { Text(scanDirLabel) }
                }
                A11yLabeledControl(contentDescription = importUrlA11y, onClick = { showUrlDialog = true }) {
                    McaButton(
                        onClick = { showUrlDialog = true },
                        style = McaButtonStyle.Outlined,
                        modifier = Modifier.testTag("video.lora.import_url"),
                    ) { Text(importUrlLabel) }
                }
            }
            if (isFlash14b && activeFamily == "minimax_h3") {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                    shape = McaShape.CardAction,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("video.lora.flash_mutex_banner"),
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            flashMutexHint,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        A11yLabeledControl(
                            contentDescription = switchQ4kA11y,
                            onClick = onSwitchToQ4k31b,
                        ) {
                            McaButton(
                                onClick = onSwitchToQ4k31b,
                                style = McaButtonStyle.Outlined,
                                modifier = Modifier.testTag("video.lora.switch_q4k"),
                            ) {
                                Text(switchQ4kLabel)
                            }
                        }
                    }
                }
            }
            statusMessage?.takeIf { it.isNotBlank() }?.let { msg ->
                Text(
                    msg,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("video.lora.status"),
                )
            }
            if (entries.isEmpty()) {
                Text(
                    emptyText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                entries.forEachIndexed { idx, entry ->
                    if (idx > 0) {
                        HorizontalDivider(
                            thickness = McaHairline.Width,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                        )
                    }
                    val sel = selById[entry.id]
                    val enabled = sel?.enabled == true
                    val weight = sel?.clampedWeight ?: entry.defaultWeight
                    val badge = when (entry.family) {
                        VideoLoraFamily.MINIMAX_H3 -> "MiniMax-H3"
                        VideoLoraFamily.WAN22 -> "Wan 2.2"
                        VideoLoraFamily.UNKNOWN -> unknownFamilyBadge
                    }
                    val meta = buildString {
                        append(badge)
                        append(" · ").append(formatVideoBytes(entry.sizeBytes))
                        if (entry.tensorCount > 0) append(" · ").append(entry.tensorCount).append(" tensors")
                        if (entry.sha256.isNotBlank()) append(" · ").append(entry.sha256.take(8))
                        if (entry.hasAdalnProj) append(" · adaln")
                    }
                    val weightLabel = stringResource(R.string.video_lora_manager_weight_label, weight)
                    val insertTriggerA11y = stringResource(
                        R.string.video_lora_manager_insert_trigger_a11y,
                        entry.triggerWords,
                    )
                    val editTriggerA11y = stringResource(
                        R.string.video_lora_manager_edit_trigger_a11y,
                        entry.displayName,
                    )
                    val deleteA11y = stringResource(
                        R.string.video_lora_manager_delete_a11y,
                        entry.displayName,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    entry.displayName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    meta,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            McaSwitch(
                                checked = enabled,
                                onCheckedChange = { onToggleEntry(entry) },
                            )
                        }
                        if (enabled) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    weightLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(end = 8.dp),
                                )
                                Slider(
                                    value = weight.toFloat().coerceIn(0f, 1.5f),
                                    onValueChange = { v -> onWeightChange(entry.id, v.toDouble()) },
                                    valueRange = 0f..1.5f,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            if (entry.triggerWords.isNotBlank()) {
                                A11yLabeledControl(
                                    contentDescription = insertTriggerA11y,
                                    onClick = { onInsertTriggerWords(entry.triggerWords) },
                                ) {
                                    McaButton(
                                        onClick = { onInsertTriggerWords(entry.triggerWords) },
                                        style = McaButtonStyle.Text,
                                    ) { Text(insertTriggerLabel) }
                                }
                            }
                            if (!entry.isBuiltIn) {
                                A11yLabeledControl(
                                    contentDescription = editTriggerA11y,
                                    onClick = { editingTriggerEntry = entry },
                                ) {
                                    McaButton(
                                        onClick = { editingTriggerEntry = entry },
                                        style = McaButtonStyle.Text,
                                    ) { Text(editTriggerLabel) }
                                }
                                A11yLabeledControl(
                                    contentDescription = deleteA11y,
                                    onClick = { deleteCandidate = entry },
                                ) {
                                    McaButton(
                                        onClick = { deleteCandidate = entry },
                                        style = McaButtonStyle.Text,
                                        contentColor = MaterialTheme.colorScheme.error,
                                    ) { Text(deleteLabel) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showUrlDialog) {
        var urlText by remember { mutableStateOf("") }
        val urlDialogTitle = stringResource(R.string.video_lora_manager_url_dialog_title)
        val urlDialogDesc = stringResource(R.string.video_lora_manager_url_dialog_desc)
        val urlDialogPlaceholder = stringResource(R.string.video_lora_manager_url_dialog_placeholder)
        val urlDialogConfirm = stringResource(R.string.video_lora_manager_url_dialog_confirm)
        val urlDialogConfirmA11y = stringResource(R.string.video_lora_manager_url_dialog_confirm_a11y)
        McaDialog(
            onDismissRequest = { showUrlDialog = false },
            title = { Text(urlDialogTitle) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        urlDialogDesc,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    McaTextField(
                        value = urlText,
                        onValueChange = { urlText = it },
                        placeholder = { Text(urlDialogPlaceholder) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                A11yLabeledControl(contentDescription = urlDialogConfirmA11y, onClick = {
                    if (urlText.isNotBlank()) {
                        onDownloadUrl(urlText.trim())
                        showUrlDialog = false
                    }
                }) {
                    McaButton(
                        onClick = {
                            if (urlText.isNotBlank()) {
                                onDownloadUrl(urlText.trim())
                                showUrlDialog = false
                            }
                        },
                        style = McaButtonStyle.Primary,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(urlDialogConfirm) }
                }
            },
            dismissButton = {
                A11yLabeledControl(contentDescription = cancelLabel, onClick = { showUrlDialog = false }) {
                    McaButton(onClick = { showUrlDialog = false }, style = McaButtonStyle.Text) {
                        Text(cancelLabel)
                    }
                }
            },
        )
    }

    editingTriggerEntry?.let { entry ->
        var text by remember(entry.id) { mutableStateOf(entry.triggerWords) }
        val triggerDialogTitle = stringResource(R.string.video_lora_manager_trigger_dialog_title, entry.displayName)
        val triggerPlaceholder = stringResource(R.string.video_lora_manager_trigger_dialog_placeholder)
        val triggerSaveLabel = stringResource(R.string.video_lora_manager_trigger_dialog_save)
        val triggerSaveA11y = stringResource(R.string.video_lora_manager_trigger_dialog_save_a11y)
        McaDialog(
            onDismissRequest = { editingTriggerEntry = null },
            title = { Text(triggerDialogTitle) },
            text = {
                McaTextField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = { Text(triggerPlaceholder) },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                A11yLabeledControl(contentDescription = triggerSaveA11y, onClick = {
                    onUpdateTriggerWords(entry.id, text)
                    editingTriggerEntry = null
                }) {
                    McaButton(
                        onClick = {
                            onUpdateTriggerWords(entry.id, text)
                            editingTriggerEntry = null
                        },
                        style = McaButtonStyle.Primary,
                    ) { Text(triggerSaveLabel) }
                }
            },
            dismissButton = {
                A11yLabeledControl(contentDescription = cancelLabel, onClick = { editingTriggerEntry = null }) {
                    McaButton(onClick = { editingTriggerEntry = null }, style = McaButtonStyle.Text) {
                        Text(cancelLabel)
                    }
                }
            },
        )
    }

    deleteCandidate?.let { entry ->
        val deleteTitle = stringResource(R.string.video_lora_manager_delete_dialog_title)
        val deleteBody = stringResource(R.string.video_lora_manager_delete_dialog_body, entry.displayName)
        val deleteConfirmA11y = stringResource(R.string.video_lora_manager_delete_dialog_confirm_a11y)
        val deleteCancelA11y = stringResource(R.string.video_lora_manager_delete_dialog_cancel_a11y)
        McaDialog(
            onDismissRequest = { deleteCandidate = null },
            title = { Text(deleteTitle) },
            text = { Text(deleteBody) },
            confirmButton = {
                A11yLabeledControl(contentDescription = deleteConfirmA11y, onClick = {
                    onDeleteCustom(entry.id)
                    deleteCandidate = null
                }) {
                    McaButton(
                        onClick = {
                            onDeleteCustom(entry.id)
                            deleteCandidate = null
                        },
                        style = McaButtonStyle.Text,
                        contentColor = MaterialTheme.colorScheme.error,
                    ) { Text(deleteLabel) }
                }
            },
            dismissButton = {
                A11yLabeledControl(contentDescription = deleteCancelA11y, onClick = { deleteCandidate = null }) {
                    McaButton(onClick = { deleteCandidate = null }, style = McaButtonStyle.Text) {
                        Text(cancelLabel)
                    }
                }
            },
        )
    }
}
