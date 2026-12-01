@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.muyuchat.feature.modelhub

import com.muyuchat.core.designsystem.*

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaIconSize
import com.muyuchat.core.designsystem.McaTextField
import kotlinx.coroutines.launch

/**
 * Stable code returned when no fetch callback was wired into this editor (previews/test hosts).
 *
 * It is compared by equality and mapped to localized copy at the composable edge, so the failure
 * path never stores or renders a language-dependent sentence.
 */
private const val CLOUD_MODEL_FETCH_NOT_WIRED_CODE = "cloud-model-fetch-not-wired"

@Composable
internal fun CloudModelsSection(
    state: ModelHubUiState,
    onBeginAddCloudModel: (String) -> Unit,
    onEditCloudModel: (String) -> Unit,
    onSelectCloudChat: (String) -> Unit,
    onSelectCloudImage: (String) -> Unit,
    onDeleteCloudModel: (String) -> Unit,
    modifier: Modifier
) {
    val chatModels = state.cloudApi.connectedModels.filter { it.kind == "CHAT" }
    val imageModels = state.cloudApi.connectedModels.filter { it.kind == "IMAGE" }
    // 与本地/推荐一致：busy 时禁用云端写操作，避免和保存/测试并发
    val enabled = !state.isBusy
    val listState = rememberLazyListState()
    val canScrollBackward by remember(listState) {
        derivedStateOf { listState.canScrollBackward }
    }
    val chatEngineTitle = stringResource(R.string.cloud_models_section_chat_engine_title)
    val chatEngineSubtitle =
        stringResource(R.string.cloud_models_section_chat_engine_subtitle, chatModels.size)
    val chatEngineEmptyTitle = stringResource(R.string.cloud_models_section_chat_engine_empty_title)
    val chatEngineEmptyBody = stringResource(R.string.cloud_models_section_chat_engine_empty_body)
    val chatEngineLoad = stringResource(R.string.cloud_models_section_chat_engine_load)
    val chatEngineAdd = stringResource(R.string.cloud_models_section_chat_engine_add)
    val imageEngineTitle = stringResource(R.string.cloud_models_section_image_engine_title)
    val imageEngineSubtitle = stringResource(R.string.cloud_models_section_image_engine_subtitle)
    val imageEngineEmptyTitle = stringResource(R.string.cloud_models_section_image_engine_empty_title)
    val imageEngineEmptyBody = stringResource(R.string.cloud_models_section_image_engine_empty_body)
    val imageEngineSetCurrent = stringResource(R.string.cloud_models_section_image_engine_set_current)
    val imageEngineAdd = stringResource(R.string.cloud_models_section_image_engine_add)

    LazyColumn(
        state = listState,
        modifier = modifier
            .fillMaxWidth()
            .mcaTopScrollEdgeFade(scrolled = canScrollBackward, fadeHeight = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            CloudModelGroupCard(
                title = chatEngineTitle,
                subtitle = chatEngineSubtitle,
                emptyTitle = chatEngineEmptyTitle,
                emptyBody = chatEngineEmptyBody,
                models = chatModels,
                enabled = enabled,
                primaryAction = chatEngineLoad,
                addAction = chatEngineAdd,
                onAdd = { onBeginAddCloudModel("CHAT") },
                onPrimaryAction = onSelectCloudChat,
                onEdit = onEditCloudModel,
                onDelete = onDeleteCloudModel
            )
        }
        item {
            CloudModelGroupCard(
                title = imageEngineTitle,
                subtitle = imageEngineSubtitle,
                emptyTitle = imageEngineEmptyTitle,
                emptyBody = imageEngineEmptyBody,
                models = imageModels,
                enabled = enabled,
                primaryAction = imageEngineSetCurrent,
                addAction = imageEngineAdd,
                onAdd = { onBeginAddCloudModel("IMAGE") },
                onPrimaryAction = onSelectCloudImage,
                onEdit = onEditCloudModel,
                onDelete = onDeleteCloudModel
            )
        }
    }
}

@Composable
internal fun CloudModelEditorPage(
    kind: String,
    cloud: CloudApiUiState,
    enabled: Boolean,
    statusMessage: String?,
    onBack: () -> Unit,
    onEnabledChange: (Boolean) -> Unit,
    onFormatChange: (String) -> Unit,
    onImageFormatChange: (String) -> Unit,
    onBaseUrlChange: (String) -> Unit,
    onApiKeyChange: (String) -> Unit,
    onChatModelChange: (String) -> Unit,
    onSupportsVisionChange: (Boolean) -> Unit,
    onSupportsToolsChange: (Boolean) -> Unit,
    onResponsesReasoningChange: (Boolean) -> Unit = {},
    onStreamingChange: (Boolean) -> Unit = {},
    onImageModelChange: (String) -> Unit,
    onImageSizeChange: (String) -> Unit,
    onImageEndpointPathChange: (String) -> Unit,
    onDisplayNameChange: (String) -> Unit,
    onSaveChat: () -> Unit,
    onSaveImage: () -> Unit,
    onTest: () -> Unit,
    // 默认回调只服务预览/测试宿主：未接入时抛出稳定错误码，由 composable 层映射成本地化文案。
    onFetchModels: suspend () -> Result<List<String>> = {
        Result.failure(UnsupportedOperationException(CLOUD_MODEL_FETCH_NOT_WIRED_CODE))
    },
    onFetchImageModels: suspend () -> Result<List<String>> = {
        Result.failure(UnsupportedOperationException(CLOUD_MODEL_FETCH_NOT_WIRED_CODE))
    },
    modifier: Modifier = Modifier
) {
    val isImage = kind == "IMAGE"
    val title = if (isImage) {
        stringResource(R.string.cloud_models_section_editor_title_image)
    } else {
        stringResource(R.string.cloud_models_section_editor_title_chat)
    }
    val subtitle = if (isImage) {
        stringResource(R.string.cloud_models_section_editor_subtitle_image)
    } else {
        stringResource(R.string.cloud_models_section_editor_subtitle_chat)
    }
    val fetchScope = rememberCoroutineScope()
    var fetchingModels by rememberSaveable { mutableStateOf(false) }
    var fetchModelsError by rememberSaveable { mutableStateOf<String?>(null) }
    var fetchedModels by remember { mutableStateOf<List<String>>(emptyList()) }
    var modelsDialogOpen by rememberSaveable { mutableStateOf(false) }
    val editorListState = rememberLazyListState()
    val editorCanScrollBackward by remember(editorListState) {
        derivedStateOf { editorListState.canScrollBackward }
    }
    // Chat and image engines keep separate protocol fields, so the editor asks each one with its
    // own callback but shares one in-progress flag, one error slot and one result dialog.
    val fetchModelsFor: suspend () -> Result<List<String>> =
        if (isImage) onFetchImageModels else onFetchModels

    // 事件/局部函数里不能直接调 stringResource，先在 composable 顶层取好再捕获。
    val requestFailedMessage = stringResource(R.string.cloud_models_section_request_failed)

    fun fetchModels() {
        if (fetchingModels) return
        fetchingModels = true
        fetchModelsError = null
        fetchScope.launch {
            fetchModelsFor()
                .onSuccess { models ->
                    fetchedModels = models
                    modelsDialogOpen = true
                }
                .onFailure { error ->
                    fetchModelsError = error.message ?: requestFailedMessage
                }
            fetchingModels = false
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .mcaSoftGlassCanvas()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 2.0x 大字号下给标题列限宽，长副标题省略而不是越界裁切
            Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                McaIconButton(
                    contentDescription = stringResource(R.string.cloud_models_section_back_to_cloud_models),
                    onClick = onBack,
                    glyphSize = McaIconSize.L,
                ) {
                    Icon(McaIcons.Back, contentDescription = null)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        if (!enabled) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        LazyColumn(
            state = editorListState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .mcaTopScrollEdgeFade(scrolled = editorCanScrollBackward, fadeHeight = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                CardBox {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.cloud_models_section_basic_info_title), fontWeight = FontWeight.Bold)
                            Text(
                                if (isImage) {
                                    stringResource(R.string.cloud_models_section_basic_info_image_hint)
                                } else {
                                    stringResource(R.string.cloud_models_section_basic_info_chat_hint)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        McaSwitch(checked = cloud.enabled, onCheckedChange = onEnabledChange, enabled = enabled, contentDescription = stringResource(R.string.cloud_models_section_enable_cloud_model))
                    }
                    McaTextField(
                        value = cloud.displayName,
                        onValueChange = onDisplayNameChange,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        enabled = enabled,
                        label = { Text(stringResource(R.string.cloud_models_section_display_name_label)) },
                        placeholder = { Text(stringResource(R.string.cloud_models_section_display_name_placeholder)) }
                    )
                    McaTextField(
                        value = if (isImage) cloud.imageModel else cloud.chatModel,
                        onValueChange = if (isImage) onImageModelChange else onChatModelChange,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        enabled = enabled && (!isImage || cloud.imageSupported),
                        label = {
                            Text(
                                if (isImage) stringResource(R.string.cloud_models_section_image_model_label)
                                else stringResource(R.string.cloud_models_section_chat_model_label)
                            )
                        },
                        placeholder = {
                            Text(
                                if (isImage) {
                                    imageModelPlaceholder(cloud.imageApiFormat)
                                } else {
                                    chatModelPlaceholder(cloud.apiFormat)
                                }
                            )
                        }
                    )
                    if (!isImage) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            McaButton(
                                style = McaButtonStyle.Outlined,
                                onClick = ::fetchModels,
                                enabled = enabled && !fetchingModels,
                                shape = RoundedCornerShape(999.dp)
                            ) {
                                if (fetchingModels) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                    Spacer(Modifier.width(6.dp))
                                }
                                Text(
                                    if (fetchingModels) stringResource(R.string.cloud_models_section_fetching)
                                    else stringResource(R.string.cloud_models_section_fetch_models)
                                )
                            }
                            Text(
                                stringResource(R.string.cloud_models_section_fetch_models_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        fetchModelsError?.let { error ->
                            Text(
                                if (error == CLOUD_MODEL_FETCH_NOT_WIRED_CODE) {
                                    stringResource(R.string.cloud_models_section_fetch_models_not_wired)
                                } else {
                                    stringResource(R.string.cloud_models_section_fetch_models_failed, error)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    } else {
                        // Image engines have their own protocol fields, so they ask the provider
                        // through a separate callback; the button, spinner, error slot and picker
                        // dialog are shared with the chat editor above.
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            McaButton(
                                style = McaButtonStyle.Outlined,
                                onClick = ::fetchModels,
                                enabled = enabled && !fetchingModels && cloud.imageSupported,
                                shape = RoundedCornerShape(999.dp)
                            ) {
                                if (fetchingModels) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                    Spacer(Modifier.width(6.dp))
                                }
                                Text(
                                    if (fetchingModels) stringResource(R.string.cloud_models_section_fetching)
                                    else stringResource(R.string.cloud_models_section_fetch_image_models)
                                )
                            }
                            Text(
                                stringResource(R.string.cloud_models_section_fetch_image_models_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        fetchModelsError?.let { error ->
                            Text(
                                if (error == CLOUD_MODEL_FETCH_NOT_WIRED_CODE) {
                                    stringResource(R.string.cloud_models_section_fetch_models_not_wired)
                                } else {
                                    stringResource(R.string.cloud_models_section_fetch_image_models_failed, error)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                    if (!isImage) {
                        if (cloud.apiFormat == "OPENAI_RESPONSES") {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(stringResource(R.string.cloud_models_section_supports_tools), fontWeight = FontWeight.SemiBold)
                                    Text(
                                        stringResource(R.string.cloud_models_section_supports_tools_hint),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                McaSwitch(
                                    checked = cloud.supportsTools,
                                    onCheckedChange = onSupportsToolsChange,
                                    contentDescription = stringResource(R.string.cloud_models_section_supports_tools),
                                    enabled = enabled
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(stringResource(R.string.cloud_models_section_reasoning_model), fontWeight = FontWeight.SemiBold)
                                    Text(stringResource(R.string.cloud_models_section_reasoning_model_hint),
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                McaSwitch(checked = cloud.responsesReasoningEnabled,
                                    onCheckedChange = onResponsesReasoningChange, enabled = enabled, contentDescription = stringResource(R.string.cloud_models_section_reasoning_model))
                            }
                        }
Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(stringResource(R.string.cloud_models_section_streaming), fontWeight = FontWeight.SemiBold)
                                    Text(
                                        stringResource(R.string.cloud_models_section_streaming_hint),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                McaSwitch(
                                    checked = cloud.streaming,
                                    onCheckedChange = onStreamingChange,
                                    contentDescription = stringResource(R.string.cloud_models_section_streaming),
                                    enabled = enabled
                                )
                            }
                                                    Surface(
                            modifier = Modifier.fillMaxWidth(),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.34f),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(stringResource(R.string.cloud_models_section_supports_vision), fontWeight = FontWeight.SemiBold)
                                    Text(
                                        stringResource(R.string.cloud_models_section_supports_vision_hint),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                McaSwitch(
                                    checked = cloud.supportsVision,
                                    onCheckedChange = onSupportsVisionChange,
                                    contentDescription = stringResource(R.string.cloud_models_section_supports_vision),
                                    enabled = enabled
                                )
                            }
                        }
                    }
                }
            }

            item {
                CardBox {
                    Text(stringResource(R.string.cloud_models_section_protocol_title), fontWeight = FontWeight.Bold)
                    Text(
                        if (isImage) {
                            stringResource(R.string.cloud_models_section_protocol_hint_image)
                        } else {
                            stringResource(R.string.cloud_models_section_protocol_hint_chat)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (isImage) {
                            items(cloud.availableImageFormats, key = { it.first }) { format ->
                                McaChip(
                                    selected = cloud.imageApiFormat == format.first,
                                    onClick = { onImageFormatChange(format.first) },
                                    label = { Text(format.second) },
                                    enabled = enabled
                                )
                            }
                        } else {
                            items(cloud.availableFormats, key = { it.first }) { format ->
                                McaChip(
                                    selected = cloud.apiFormat == format.first,
                                    onClick = { onFormatChange(format.first) },
                                    label = { Text(format.second) },
                                    enabled = enabled
                                )
                            }
                        }
                    }
                }
            }

            item {
                CardBox {
                    Text(stringResource(R.string.cloud_models_section_endpoint_title), fontWeight = FontWeight.Bold)
                    Text(
                        stringResource(R.string.cloud_models_section_endpoint_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    McaTextField(
                        value = cloud.baseUrl,
                        onValueChange = onBaseUrlChange,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        enabled = enabled,
                        label = { Text("Base URL") },
                        placeholder = {
                            Text(
                                if (isImage) imageBaseUrlPlaceholder(cloud.imageApiFormat) else chatBaseUrlPlaceholder(cloud.apiFormat)
                            )
                        }
                    )
                    if (isImage) {
                        McaTextField(
                            value = cloud.imageEndpointPath,
                            onValueChange = onImageEndpointPathChange,
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            enabled = enabled && cloud.imageSupported,
                            label = { Text(stringResource(R.string.cloud_models_section_image_path_label)) },
                            placeholder = { Text(imageEndpointPlaceholder(cloud.imageApiFormat)) },
                            supportingText = { Text(stringResource(R.string.cloud_models_section_image_path_hint)) }
                        )
                        McaTextField(
                            value = cloud.imageSize,
                            onValueChange = onImageSizeChange,
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            enabled = enabled && cloud.imageSupported,
                            label = { Text(stringResource(R.string.cloud_models_section_image_size_label)) },
                            placeholder = { Text(imageSizePlaceholder(cloud.imageApiFormat)) },
                            supportingText = { Text(stringResource(R.string.cloud_models_section_image_size_hint)) }
                        )
                    }
                    McaTextField(
                        value = cloud.apiKey,
                        onValueChange = onApiKeyChange,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        enabled = enabled,
                        visualTransformation = PasswordVisualTransformation(),
                        label = { Text("API Key") },
                        placeholder = { Text(stringResource(R.string.cloud_models_section_api_key_placeholder)) }
                    )
                }
            }

            item {
                // 结构化信号：severity 由生产端随文案一起发布。只有当前 statusMessage 仍等于
                // 结构化状态携带的文案时才显示，迟到的全局状态不会继承旧 severity。
                val editorStatus = cloud.editorStatus?.takeIf { it.message == statusMessage }
                if (editorStatus != null) {
                    StatusMessageCard(
                        message = editorStatus.message,
                        isError = editorStatus.kind == CloudEditorStatusKind.ERROR
                    )
                } else {
                    CardBox {
                        Text(stringResource(R.string.cloud_models_section_status_title), fontWeight = FontWeight.Bold)
                        Text(
                            if (isImage) {
                                stringResource(R.string.cloud_models_section_status_hint_image)
                            } else {
                                stringResource(R.string.cloud_models_section_status_hint_chat)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            item {
                Spacer(Modifier.height(78.dp))
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(24.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            // 2.0x 大字号下固定 48dp 会裁切按钮文字，改为最小高度并让保存按钮省略
            Row(
                modifier = Modifier.padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isImage) {
                    McaButton(style = McaButtonStyle.Outlined,
                        onClick = onBack,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        shape = RoundedCornerShape(999.dp)
                    ) {
                        Text(stringResource(R.string.cloud_models_section_cancel))
                    }
                    McaButton(style = McaButtonStyle.Primary,
                        onClick = onSaveImage,
                        enabled = enabled && cloud.imageConfigured,
                        modifier = Modifier.weight(1.45f).heightIn(min = 48.dp),
                        shape = RoundedCornerShape(999.dp)
                    ) {
                        Text(
                            stringResource(R.string.cloud_models_section_save_image),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                } else {
                    McaButton(style = McaButtonStyle.Outlined,
                        onClick = onTest,
                        enabled = enabled && cloud.configured,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        shape = RoundedCornerShape(999.dp)
                    ) {
                        Text(stringResource(R.string.cloud_models_section_test))
                    }
                    McaButton(style = McaButtonStyle.Primary,
                        onClick = onSaveChat,
                        enabled = enabled && cloud.configured,
                        modifier = Modifier.weight(1.45f).heightIn(min = 48.dp),
                        shape = RoundedCornerShape(999.dp)
                    ) {
                        Text(
                            stringResource(R.string.cloud_models_section_save_chat),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
        if (modelsDialogOpen && fetchedModels.isNotEmpty()) {
            McaDialog(
                onDismissRequest = { modelsDialogOpen = false },
                title = {
                    Text(
                        if (isImage) stringResource(R.string.cloud_models_section_pick_image_model)
                        else stringResource(R.string.cloud_models_section_pick_chat_model),
                        fontWeight = FontWeight.Bold
                    )
                },
                text = {
                    LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                        items(
                            count = fetchedModels.size,
                            key = { index -> "$index:${fetchedModels[index]}" },
                            contentType = { "cloud_model_option" }
                        ) { index ->
                            val modelId = fetchedModels[index]
                            val currentModel = if (isImage) cloud.imageModel else cloud.chatModel
                            Text(
                                modelId,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (modelId == currentModel) FontWeight.Bold else FontWeight.Normal,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        if (isImage) onImageModelChange(modelId) else onChatModelChange(modelId)
                                        modelsDialogOpen = false
                                    }
                                    .padding(vertical = 10.dp, horizontal = 4.dp)
                            )
                        }
                    }
                },
                confirmButton = {
                    McaButton(style = McaButtonStyle.Text, onClick = { modelsDialogOpen = false }) {
                        Text(stringResource(R.string.cloud_models_section_cancel))
                    }
                }
            )
        }
    }
}

@Composable
private fun CloudModelGroupCard(
    title: String,
    subtitle: String,
    emptyTitle: String,
    emptyBody: String,
    models: List<CloudModelUiItem>,
    enabled: Boolean,
    primaryAction: String,
    addAction: String,
    onAdd: () -> Unit,
    onPrimaryAction: (String) -> Unit,
    onEdit: (String) -> Unit,
    onDelete: (String) -> Unit
) {
    CardBox {
        Text(title, fontWeight = FontWeight.Bold)
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (models.isEmpty()) {
            Text(emptyTitle, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(emptyBody, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            models.forEach { model ->
                CloudModelRow(
                    model = model,
                    enabled = enabled,
                    primaryAction = primaryAction,
                    onPrimaryAction = onPrimaryAction,
                    onEdit = onEdit,
                    onDelete = onDelete
                )
            }
        }
        McaButton(style = McaButtonStyle.Outlined,
            onClick = onAdd,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp)
        ) {
            Text(addAction, fontWeight = FontWeight.Bold)
        }
    }
}

/**
 * Pure, non-localized target component of the delete action: the model name shown to the user.
 *
 * Returns only the target name (blank when the item has neither display name nor model name); the
 * localized action phrase and the unnamed fallback are applied in [CloudModelRow] with
 * `stringResource`, so this function needs no composable scope and no language-dependent copy.
 */
internal fun cloudModelDeleteActionLabel(model: CloudModelUiItem): String =
    model.displayName.trim().ifBlank { model.modelName.trim() }

@Composable
private fun CloudModelRow(
    model: CloudModelUiItem,
    enabled: Boolean,
    primaryAction: String,
    onPrimaryAction: (String) -> Unit,
    onEdit: (String) -> Unit,
    onDelete: (String) -> Unit
) {
    var confirmDelete by rememberSaveable(model.id) { mutableStateOf(false) }
    // 2.0x 下动作按钮只有一半宽：隐藏装饰图标并允许两行，避免“设为当前”被硬裁
    val largeText = LocalDensity.current.fontScale >= 1.5f
    // 动作名在 composable 边缘渲染：纯函数只提供稳定的目标名，文案从资源取。
    val deleteActionDescription = stringResource(
        R.string.cloud_models_section_delete_action,
        cloudModelDeleteActionLabel(model).ifBlank {
            stringResource(R.string.cloud_models_section_unnamed_model)
        }
    )
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        stringResource(R.string.cloud_models_section_model_label, model.modelName),
                        modifier = Modifier.weight(1f),
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (model.selected) {
                        // 与本地“已加载/当前”一致：primary/onPrimary 配对在明暗主题都 ≥4.5:1
                        Surface(color = MaterialTheme.colorScheme.primary, shape = RoundedCornerShape(999.dp)) {
                            Text(stringResource(R.string.cloud_models_section_current), modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimary)
                        }
                    }
                }
                val metaProtocol = stringResource(R.string.cloud_models_section_meta_protocol, model.protocolLabel)
                val metaSize = stringResource(R.string.cloud_models_section_meta_size, model.imageSize)
                val metaVision = stringResource(R.string.cloud_models_section_meta_vision)
                val metaTools = stringResource(R.string.cloud_models_section_meta_tools)
                // 「 · 」是排版分隔符，两种语言写法相同，按仓库约定由代码拼接，不进资源。
                val meta = buildString {
                    append(metaProtocol)
                    if (model.imageSize.isNotBlank()) append(" · ").append(metaSize)
                    if (model.kind == "CHAT" && model.supportsVision) append(" · ").append(metaVision)
                    if (model.kind == "CHAT" && model.protocolLabel == "OpenAI Responses" && model.supportsTools) {
                        append(" · ").append(metaTools)
                    }
                }
                Text(meta, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(model.baseUrl, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    McaButton(style = McaButtonStyle.Primary,
                        onClick = { onPrimaryAction(model.id) },
                        enabled = enabled && !model.selected,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(999.dp)
                    ) {
                        if (!largeText) {
                            Icon(
                                imageVector = if (model.kind == "IMAGE") McaIcons.Image else McaIcons.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(McaIconSize.S)
                            )
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(
                            if (model.selected) stringResource(R.string.cloud_models_section_current) else primaryAction,
                            maxLines = if (largeText) 2 else 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    McaButton(style = McaButtonStyle.Outlined,
                        onClick = { onEdit(model.id) },
                        enabled = enabled,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(999.dp)
                    ) {
                        if (!largeText) {
                            Icon(McaIcons.Edit, contentDescription = null, modifier = Modifier.size(McaIconSize.S))
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(
                            stringResource(R.string.cloud_models_section_edit),
                            maxLines = if (largeText) 2 else 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    // 与本地模型卡删除按钮统一：48dp 触达 + 18dp muted 字形
                    McaIconButton(
                        contentDescription = deleteActionDescription,
                        onClick = { confirmDelete = true },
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
    if (confirmDelete) {
        McaDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.cloud_models_section_delete_dialog_title), fontWeight = FontWeight.Bold) },
            text = {
                Text(stringResource(R.string.cloud_models_section_delete_dialog_body, model.modelName))
            },
            confirmButton = {
                McaButton(style = McaButtonStyle.Text,
                    onClick = {
                        confirmDelete = false
                        onDelete(model.id)
                    }
                ) {
                    Text(stringResource(R.string.cloud_models_section_delete))
                }
            },
            dismissButton = {
                McaButton(style = McaButtonStyle.Text, onClick = { confirmDelete = false }) {
                    Text(stringResource(R.string.cloud_models_section_cancel))
                }
            }
        )
    }
}
