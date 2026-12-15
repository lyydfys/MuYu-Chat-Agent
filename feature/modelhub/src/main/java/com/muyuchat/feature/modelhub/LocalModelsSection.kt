@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.muyuchat.feature.modelhub

import com.muyuchat.core.designsystem.*

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaMotion
import com.muyuchat.core.modelstore.ChatModelRuntime
import com.muyuchat.core.modelstore.ModelManifest
import com.muyuchat.core.designsystem.McaIconSize
import com.muyuchat.feature.modelhub.R

val LocalModelHubImageRename =
    staticCompositionLocalOf<((modelId: String, newDisplayName: String) -> Boolean)?> { null }

private enum class LocalModelPendingAction {
    UNLOAD,
    DELETE
}

private data class PendingLocalModelAction(
    val modelId: String,
    val action: LocalModelPendingAction,
    val statusAtStart: String?
)

@Composable
internal fun LocalModelsSection(
    state: ModelHubUiState,
    onImportClick: () -> Unit,
    onPauseImport: (String) -> Unit,
    onResumeImport: (String) -> Unit,
    onLoad: (ModelManifest) -> Unit,
    onUnload: (ModelManifest) -> Unit,
    onVerify: (ModelManifest) -> Unit,
    onDelete: (ModelManifest) -> Unit,
    onAttachVisionProjector: (ModelManifest) -> Unit,
    onImportLocalImageModel: () -> Unit,
    onSelectLocalImageModel: (String) -> Unit,
    onVerifyLocalImageModel: (String) -> Unit,
    onDeleteLocalImageModel: (String) -> Unit,
    onRemoveLocalImageModelRecord: (String) -> Unit,
    onRefreshLocal: () -> Unit = {},
    modifier: Modifier
) {
    // 非 composable 局部函数（submitLocalModelAction）里不能调 stringResource，所以文案在 composable
    // 顶层取好；异常消息统一走下面捕获的 context，用带 %1$s 占位符的资源 local_models_section_action_failed 拼装。
    val context = LocalContext.current
    val chatTabLabel = stringResource(R.string.local_models_section_tab_chat, state.localModels.size)
    val imageTabLabel = stringResource(R.string.local_models_section_tab_image, state.localImageModels.size)
    var imageOnly by rememberSaveable { mutableStateOf(false) }
    var pendingAction by remember { mutableStateOf<PendingLocalModelAction?>(null) }
    var pendingObservedBusy by remember { mutableStateOf(false) }
    var localActionError by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val canScrollBackward by remember(listState) {
        derivedStateOf { listState.canScrollBackward }
    }
    val converterPort = LocalModelHubSafeTensorsConverter.current
    val renameImageModel = LocalModelHubImageRename.current
    LaunchedEffect(converterPort?.state?.statusMessage) {
        val conv = converterPort?.state ?: return@LaunchedEffect
        if (!conv.converting && !conv.statusIsError && !conv.statusMessage.isNullOrBlank()) {
            onRefreshLocal()
        }
    }

    LaunchedEffect(
        state.isBusy,
        state.loadedModelId,
        state.localModels,
        state.statusMessage,
        pendingAction
    ) {
        val pending = pendingAction ?: return@LaunchedEffect
        if (state.isBusy) pendingObservedBusy = true
        val actionCompleted = when (pending.action) {
            LocalModelPendingAction.UNLOAD -> state.loadedModelId != pending.modelId
            LocalModelPendingAction.DELETE -> state.localModels.none { it.id == pending.modelId }
        }
        val statusCompleted = state.statusMessage != pending.statusAtStart && !state.isBusy
        val busyCompleted = pendingObservedBusy && !state.isBusy
        if (actionCompleted || statusCompleted || busyCompleted) {
            pendingAction = null
            pendingObservedBusy = false
        }
    }

    fun submitLocalModelAction(
        model: ModelManifest,
        action: LocalModelPendingAction,
        callback: () -> Unit
    ) {
        if (state.isBusy || pendingAction != null) return
        localActionError = null
        pendingObservedBusy = false
        pendingAction = PendingLocalModelAction(
            modelId = model.id,
            action = action,
            statusAtStart = state.statusMessage
        )
        runCatching(callback).onFailure { error ->
            pendingAction = null
            localActionError = context.getString(
                R.string.local_models_section_action_failed,
                error.message ?: error::class.java.simpleName
            )
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        FlowRow(
            modifier = Modifier.padding(bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            McaChip(selected = !imageOnly, onClick = { imageOnly = false }, label = { Text(chatTabLabel) })
            McaChip(selected = imageOnly, onClick = { imageOnly = true }, label = { Text(imageTabLabel) })
        }
    LazyColumn(
        state = listState,
        modifier = Modifier
            .weight(1f)
            .fillMaxWidth()
            .mcaTopScrollEdgeFade(scrolled = canScrollBackward, fadeHeight = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(state.importTasks, key = { "import-${it.id}" }) { task ->
            ModelImportProgressCard(
                task = task,
                onPause = onPauseImport,
                onResume = onResumeImport,
                modifier = Modifier.animateItem(McaMotion.fade(), McaMotion.pageSlide, McaMotion.fade())
            )
        }
        if (!imageOnly) {
            item {
                CardBox {
                val compactForLargeText = LocalDensity.current.fontScale >= 1.5f
                Text(stringResource(R.string.local_models_section_engine_title), fontWeight = FontWeight.Bold)
                Text(stringResource(R.string.local_models_section_engine_description), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                localActionError?.let { StatusMessageCard(message = it, isError = true) }
                McaButton(style = McaButtonStyle.Primary,
                    onClick = onImportClick,
                    enabled = !state.isBusy,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Icon(McaIcons.UploadFile, contentDescription = null, modifier = Modifier.size(McaIconSize.S))
                    Spacer(Modifier.width(6.dp))
                    // The long engine list does not fit on one line at 2.0x; keep the action and
                    // its icon readable and leave the engine list to the description above.
                    Text(
                        text = if (compactForLargeText) {
                            stringResource(R.string.local_models_section_import_short)
                        } else {
                            stringResource(R.string.local_models_section_import_long)
                        },
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                    if (state.localModels.isEmpty()) Text(stringResource(R.string.local_models_section_engine_empty))
                }
            }
            items(state.localModels, key = { "chat-${it.id}-${it.path}" }) { model ->
                        LocalModelCard(
                            model = model,
                            isLoaded = localChatModelCardIsLoaded(state, model.id),
                            mnnRuntimeAvailable = state.mnnRuntimeAvailable,
                            enabled = !state.isBusy && pendingAction == null,
                            pendingAction = pendingAction
                                ?.takeIf { it.modelId == model.id }
                                ?.action,
                            onLoad = { onLoad(model) },
                            onUnload = {
                                submitLocalModelAction(model, LocalModelPendingAction.UNLOAD) {
                                    onUnload(model)
                                }
                            },
                            onVerify = { onVerify(model) },
                            onDelete = {
                                submitLocalModelAction(model, LocalModelPendingAction.DELETE) {
                                    onDelete(model)
                                }
                            },
                            onAttachVisionProjector = { onAttachVisionProjector(model) },
                            modifier = Modifier.animateItem(McaMotion.fade(), McaMotion.pageSlide, McaMotion.fade())
                        )
            }
        } else {
            item {
                CardBox {
                    Text(stringResource(R.string.local_models_section_image_engine_title), fontWeight = FontWeight.Bold)
                    Text(stringResource(R.string.local_models_section_image_engine_description))
                    if (state.localImageModels.isEmpty()) Text(stringResource(R.string.local_models_section_image_engine_empty))
                McaButton(style = McaButtonStyle.Outlined,
                    onClick = onImportLocalImageModel,
                    enabled = !state.isBusy,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Icon(McaIcons.Image, contentDescription = null, modifier = Modifier.size(McaIconSize.S))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.local_models_section_import_image_engine), fontWeight = FontWeight.Bold)
                }
                }
            }
            items(state.localImageModels, key = { "image-${it.id}-${it.storagePath}" }) { model ->
                        LocalImageModelCard(
                            model = model,
                            enabled = !state.isBusy,
                            onSelect = { onSelectLocalImageModel(model.id) },
                            onVerify = { onVerifyLocalImageModel(model.id) },
                            onDelete = { onDeleteLocalImageModel(model.id) },
                            onRemoveRecord = { onRemoveLocalImageModelRecord(model.id) },
                            onRename = renameImageModel,
                            onRenamed = onRefreshLocal,
                            modifier = Modifier.animateItem(McaMotion.fade(), McaMotion.pageSlide, McaMotion.fade())
                        )
            }
            if (converterPort != null) {
                item(key = "safetensors-converter") {
                    SafeTensorsConverterSection(
                        port = converterPort,
                        modifier = Modifier.animateItem(McaMotion.fade(), McaMotion.pageSlide, McaMotion.fade())
                    )
                }
            }
        }
    }
    }
}

/**
 * 删除动作目标的稳定标识：界面语言改不动它，判据也就不会随语言漂移。
 *
 * 动作短语一律按这个枚举在 composable 边缘从资源取，代码里不再出现「删除本地模型：」这类
 * 本地化字面量——英文界面下不会退化成中文名，也不会因为文案改写而落到 else 分支。
 */
private enum class LocalDeleteActionTarget(val phraseRes: Int) {
    CHAT_MODEL(R.string.local_models_section_delete_model_action),
    IMAGE_MODEL(R.string.local_models_section_delete_image_action)
}

/**
 * 删除动作里唯一非本地化的目标成分：用户看到的模型名。
 *
 * 只返回 trim 后的名字（没有名字时返回空串，由调用方用 stringResource 补「未命名模型」）；
 * 动作短语同样在 composable 边缘拼装，所以这个函数不需要 composable 作用域，也不依赖界面语言。
 * ModelHubStatusAccessibilityContractTest 用普通 JUnit 单参数直接调用它，签名保持稳定。
 */
internal fun localModelDeleteActionLabel(displayName: String): String = displayName.trim()

/** 本地生图引擎卡片用的同名入口：同样只取目标名，短语在资源里。 */
internal fun localImageModelDeleteActionLabel(displayName: String): String =
    localModelDeleteActionLabel(displayName)

@Composable
private fun localDeleteActionDescription(
    target: LocalDeleteActionTarget,
    displayName: String
): String {
    val targetName = when (target) {
        LocalDeleteActionTarget.CHAT_MODEL -> localModelDeleteActionLabel(displayName)
        LocalDeleteActionTarget.IMAGE_MODEL -> localImageModelDeleteActionLabel(displayName)
    }.ifBlank { stringResource(R.string.local_models_section_unnamed_model) }
    return stringResource(target.phraseRes, targetName)
}

@Composable
private fun LocalModelCard(
    model: ModelManifest,
    isLoaded: Boolean,
    mnnRuntimeAvailable: Boolean,
    enabled: Boolean,
    pendingAction: LocalModelPendingAction?,
    onLoad: () -> Unit,
    onUnload: () -> Unit,
    onVerify: () -> Unit,
    onDelete: () -> Unit,
    onAttachVisionProjector: () -> Unit,
    modifier: Modifier = Modifier
) {
    var confirmDelete by rememberSaveable(model.id) { mutableStateOf(false) }
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(10.dp),
        border = if (isLoaded) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else McaHairline.stroke()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val isMnnRuntime = model.runtime == ChatModelRuntime.MNN
            val isQairtRuntime = model.runtime == ChatModelRuntime.GENIEX_QAIRT
            val canLoadRuntime = !isMnnRuntime || mnnRuntimeAvailable
            val canNormalLoad = canLoadRuntime
            val unknownArchitecture = stringResource(R.string.local_models_section_unknown_architecture)
            val unknownQuantization = stringResource(R.string.local_models_section_unknown_quantization)
            ModelStoragePath(model.path)
            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    shortName(model.displayName),
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (isLoaded) {
                    // primary + onPrimary clears 4.5:1 in both themes (primary text on a light container did not).
                    Surface(color = MaterialTheme.colorScheme.primary, shape = RoundedCornerShape(999.dp)) {
                        Text(
                            stringResource(R.string.local_models_section_loaded_badge),
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                    }
                }
            }
            Text(
                "${model.runtime.label} · ${model.architecture ?: unknownArchitecture} · ${model.quant ?: unknownQuantization} · ${formatBytes(model.sizeBytes)} · ${sourceLabel(model.source.name)}",
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                stringResource(R.string.local_models_section_saved_to_directory),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                when {
                    isMnnRuntime -> "MNN · CPU / OpenCL GPU"
                    isQairtRuntime -> "GenieX QAIRT · Qualcomm NPU"
                    model.runtime == ChatModelRuntime.LITERT_LM -> stringResource(R.string.local_models_section_runtime_litert_description)
                    else -> "GGUF · llama.cpp"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                localVisionStatusText(model, isLoaded),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = if (model.hasVisionProjector) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
            if (isMnnRuntime && !mnnRuntimeAvailable) {
                Text(
                    stringResource(R.string.local_models_section_mnn_unavailable_hint),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            } else if (isMnnRuntime) {
                Text(
                    stringResource(R.string.local_models_section_mnn_preferred_hint),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            if (pendingAction != null) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    text = when (pendingAction) {
                        LocalModelPendingAction.UNLOAD -> stringResource(
                            R.string.local_models_section_unloading,
                            shortName(model.displayName)
                        )
                        LocalModelPendingAction.DELETE -> if (isLoaded) {
                            stringResource(
                                R.string.local_models_section_unloading_and_deleting,
                                shortName(model.displayName)
                            )
                        } else {
                            stringResource(
                                R.string.local_models_section_deleting,
                                shortName(model.displayName)
                            )
                        }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            // 2.0x 下三按钮+删除同排会裁标签：大字号隐藏装饰图标、允许两行并改用最小高度
            val largeTextActions = LocalDensity.current.fontScale >= 1.5f
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                McaButton(style = McaButtonStyle.Primary,
                    onClick = { if (isLoaded) onUnload() else onLoad() },
                    enabled = enabled && (isLoaded || canNormalLoad),
                    modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                    shape = RoundedCornerShape(999.dp),
                    contentPadding = PaddingValues(
                        horizontal = if (largeTextActions) 4.dp else 8.dp,
                        vertical = 0.dp
                    )
                ) {
                    if (!largeTextActions) {
                        Icon(
                            imageVector = if (isLoaded) McaIcons.Close else McaIcons.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(McaIconSize.S)
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                    if (isLoaded) {
                        Text(stringResource(R.string.local_models_section_action_unload), maxLines = if (largeTextActions) 2 else 1, overflow = TextOverflow.Ellipsis)
                    } else if (!canLoadRuntime) {
                        Text(stringResource(R.string.local_models_section_engine_disabled), maxLines = if (largeTextActions) 2 else 1, overflow = TextOverflow.Ellipsis)
                    } else {
                        Text(stringResource(R.string.local_models_section_action_load), maxLines = if (largeTextActions) 2 else 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                McaButton(style = McaButtonStyle.Outlined,
                    onClick = onVerify,
                    enabled = enabled,
                    modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                    shape = RoundedCornerShape(999.dp),
                    contentPadding = PaddingValues(
                        horizontal = if (largeTextActions) 4.dp else 8.dp,
                        vertical = 0.dp
                    )
                ) {
                    if (!largeTextActions) {
                        Icon(McaIcons.CheckCircle, contentDescription = null, modifier = Modifier.size(McaIconSize.S))
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        if (isQairtRuntime) {
                            stringResource(R.string.local_models_section_reverify)
                        } else {
                            stringResource(R.string.local_models_section_verify)
                        },
                        maxLines = if (largeTextActions) 2 else 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                McaButton(style = McaButtonStyle.Outlined,
                    onClick = onAttachVisionProjector,
                    enabled = enabled,
                    modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                    shape = RoundedCornerShape(999.dp),
                    contentPadding = PaddingValues(
                        horizontal = if (largeTextActions) 4.dp else 8.dp,
                        vertical = 0.dp
                    )
                ) {
                    if (!largeTextActions) {
                        Icon(McaIcons.Visibility, contentDescription = null, modifier = Modifier.size(McaIconSize.S))
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        if (model.hasVisionProjector) {
                            stringResource(R.string.local_models_section_replace)
                        } else {
                            stringResource(R.string.local_models_section_bind)
                        },
                        maxLines = if (largeTextActions) 2 else 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                McaIconButton(
                    contentDescription = localDeleteActionDescription(LocalDeleteActionTarget.CHAT_MODEL, model.displayName),
                    onClick = { confirmDelete = true },
                    enabled = enabled,
                    modifier = Modifier.size(48.dp),
                    glyphSize = McaIconSize.S,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                ) {
                    // Same 18dp glyph box and muted tint as the sibling action icons; the trash was
                    // the only 24dp, full-contrast mark in the row.
                    Icon(
                        McaIcons.Delete,
                        contentDescription = null,
                        modifier = Modifier.size(McaIconSize.S)
                    )
                }
            }
        }
    }
    if (confirmDelete) {
        LocalModelDeleteDialog(
            model = model,
            isLoaded = isLoaded,
            enabled = enabled,
            onDismiss = { confirmDelete = false },
            onUnload = {
                confirmDelete = false
                onUnload()
            },
            onDelete = {
                confirmDelete = false
                onDelete()
            }
        )
    }
}

@Composable
private fun LocalModelDeleteDialog(
    model: ModelManifest,
    isLoaded: Boolean,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onUnload: () -> Unit,
    onDelete: () -> Unit
) {
    McaDialog(
        onDismissRequest = { if (enabled) onDismiss() },
        title = {
            Text(
                text = if (isLoaded) {
                    stringResource(R.string.local_models_section_unload_or_delete_title)
                } else {
                    stringResource(R.string.local_models_section_delete_model_title)
                },
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Text(
                if (isLoaded) {
                    stringResource(
                        R.string.local_models_section_delete_confirm_running,
                        shortName(model.displayName)
                    )
                } else {
                    stringResource(
                        R.string.local_models_section_delete_confirm_idle,
                        shortName(model.displayName)
                    )
                }
            )
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (isLoaded) {
                    McaButton(style = McaButtonStyle.Text, onClick = onUnload, enabled = enabled) {
                        Text(stringResource(R.string.local_models_section_unload_only))
                    }
                }
                McaButton(style = McaButtonStyle.Text,
                    onClick = onDelete,
                    enabled = enabled,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) {
                    Text(
                        if (isLoaded) {
                            stringResource(R.string.local_models_section_unload_and_delete)
                        } else {
                            stringResource(R.string.local_models_section_delete)
                        }
                    )
                }
            }
        },
        dismissButton = {
            McaButton(style = McaButtonStyle.Text, onClick = onDismiss, enabled = enabled) {
                Text(stringResource(R.string.local_models_section_cancel))
            }
        }
    )
}

@Composable
private fun LocalImageModelCard(
    model: LocalImageModelUiItem,
    enabled: Boolean,
    onSelect: () -> Unit,
    onVerify: () -> Unit,
    onDelete: () -> Unit,
    onRemoveRecord: () -> Unit,
    onRename: ((modelId: String, newDisplayName: String) -> Boolean)? = null,
    onRenamed: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var confirmRemoval by remember { mutableStateOf(false) }
    var renameDialogOpen by remember { mutableStateOf(false) }
    var renameDraft by remember(model.displayName) { mutableStateOf(model.displayName) }
    if (renameDialogOpen && onRename != null) {
        val trimmedDraft = renameDraft.trim()
        McaDialog(
            onDismissRequest = { renameDialogOpen = false },
            title = { Text(stringResource(R.string.local_models_section_rename_title)) },
            text = {
                McaTextField(
                    value = renameDraft,
                    onValueChange = { renameDraft = it },
                    label = { Text(stringResource(R.string.local_models_section_rename_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                McaButton(
                    style = McaButtonStyle.Text,
                    enabled = trimmedDraft.isNotEmpty() && trimmedDraft.length <= 80,
                    onClick = {
                        if (onRename(model.id, trimmedDraft)) {
                            renameDialogOpen = false
                            onRenamed()
                        }
                    }
                ) {
                    Text(stringResource(R.string.local_models_section_rename_confirm))
                }
            },
            dismissButton = {
                McaButton(style = McaButtonStyle.Text, onClick = { renameDialogOpen = false }) {
                    Text(stringResource(R.string.local_models_section_cancel))
                }
            }
        )
    }
    if (confirmRemoval) {
        McaDialog(
            onDismissRequest = { confirmRemoval = false },
            title = { Text(stringResource(R.string.local_models_section_remove_image_model_title)) },
            text = { Text(model.displayName) },
            confirmButton = {
                McaButton(style = McaButtonStyle.Text, onClick = { confirmRemoval = false; onRemoveRecord() }) {
                    Text(stringResource(R.string.local_models_section_remove_record_only))
                }
            },
            dismissButton = {
                Row {
                    McaButton(style = McaButtonStyle.Text, onClick = { confirmRemoval = false; onDelete() }) {
                        Text(stringResource(R.string.local_models_section_delete_files))
                    }
                    McaButton(style = McaButtonStyle.Text, onClick = { confirmRemoval = false }) { Text(stringResource(R.string.local_models_section_cancel)) }
                }
            }
        )
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(10.dp),
        border = if (model.selected) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else McaHairline.stroke()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val unavailableLabel = stringResource(R.string.local_models_section_unavailable)
            val componentCountLabel = stringResource(
                R.string.local_models_section_image_component_count,
                model.componentCount
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    model.displayName,
                    modifier = Modifier.weight(1f),
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (model.selected) {
                    // “当前”与“已加载”统一用 primary/onPrimary 配对（≥4.5:1）；原 primaryContainer 底在暗色仅约 2.1:1
                    Surface(color = MaterialTheme.colorScheme.primary, shape = RoundedCornerShape(999.dp)) {
                        Text(stringResource(R.string.local_models_section_selected_badge), modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimary)
                    }
                }
            }
            Text(
                "${model.familyLabel} · ${model.runtimeLabel} · ${model.imageSize} · ${formatBytes(model.sizeBytes)}",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                buildString {
                    append(model.fileName)
                    if (model.componentCount > 1) append(" · ").append(componentCountLabel)
                    if (!model.readyForGeneration) append(" · ").append(model.readinessLabel.ifBlank { unavailableLabel })
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            ModelStoragePath(model.storagePath)
            if (!model.readyForGeneration) {
                Text(
                    model.readinessMessage ?: stringResource(R.string.local_models_section_image_missing_components),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            Text(
                localImageExecutionLabel(model.runtimeLabel),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                McaButton(style = McaButtonStyle.Primary,
                    onClick = onSelect,
                    enabled = enabled && !model.selected && model.readyForGeneration,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Icon(McaIcons.Image, contentDescription = null, modifier = Modifier.size(McaIconSize.S))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        when {
                            model.selected -> stringResource(R.string.local_models_section_selected_badge)
                            !model.readyForGeneration -> model.readinessLabel.ifBlank { unavailableLabel }
                            else -> stringResource(R.string.local_models_section_set_as_image)
                        },
                        maxLines = 1
                    )
                }
                McaButton(style = McaButtonStyle.Outlined,
                    onClick = onVerify,
                    enabled = enabled,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Icon(McaIcons.CheckCircle, contentDescription = null, modifier = Modifier.size(McaIconSize.S))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.local_models_section_verify), maxLines = 1)
                }
                // 与本地聊天卡删除按钮统一：48dp 触达 + 18dp muted 字形
                if (onRename != null) {
                    McaIconButton(
                        contentDescription = stringResource(
                            R.string.local_models_section_rename_action,
                            model.displayName
                        ),
                        onClick = {
                            renameDraft = model.displayName
                            renameDialogOpen = true
                        },
                        enabled = enabled,
                        modifier = Modifier.size(48.dp),
                        glyphSize = McaIconSize.S,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    ) {
                        Icon(
                            McaIcons.Edit,
                            contentDescription = null,
                            modifier = Modifier.size(McaIconSize.S)
                        )
                    }
                }
                McaIconButton(
                    contentDescription = localDeleteActionDescription(LocalDeleteActionTarget.IMAGE_MODEL, model.displayName),
                    onClick = { confirmRemoval = true },
                    enabled = enabled,
                    modifier = Modifier.size(48.dp),
                    glyphSize = McaIconSize.S,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                ) {
                    Icon(
                        McaIcons.Delete,
                        contentDescription = null,
                        modifier = Modifier.size(McaIconSize.S)
                    )
                }
            }
        }
    }
}

@Composable
private fun localImageExecutionLabel(runtimeLabel: String): String {
    // 分支判据是 runtime 标识符（qnn / npu / htp / mnn / onnx），不是中文文案，所以判据留在代码里。
    val lower = runtimeLabel.lowercase()
    return when {
        "qnn" in lower || "npu" in lower || "htp" in lower ->
            stringResource(R.string.local_models_section_image_exec_npu)
        "mnn" in lower -> stringResource(R.string.local_models_section_image_exec_mnn)
        "onnx" in lower -> stringResource(R.string.local_models_section_image_exec_onnx)
        else -> stringResource(R.string.local_models_section_image_exec_cpu)
    }
}
