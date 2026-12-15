package com.muyuchat.feature.settings

import com.muyuchat.core.designsystem.*

import android.content.ClipData
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaIconButton
import kotlinx.coroutines.launch
import com.muyuchat.core.designsystem.McaIconSize

@Composable
fun LocalApiToolScreen(
    state: SettingsUiState,
    onApiToggle: (Boolean) -> Unit,
    onRestToggle: (Boolean) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    peerTakeoverEnabled: Boolean = false,
    peerTakeoverUrl: String = "",
    peerTakeoverApiKey: String = "",
    peerTakeoverModelId: String? = null,
    peerTakeoverUpscalerId: String? = null,
    onPeerTakeoverChange: (
        enabled: Boolean,
        baseUrl: String,
        apiKey: String,
        selectedModel: String?,
        selectedUpscaler: String?
    ) -> Unit = { _, _, _, _, _ -> }
) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    // Copy referenced from non-composable scopes below -- the rememberSaveable initial values, the
    // clipboard labels inside the launch callbacks and the docs/api toggle -- is hoisted here first.
    val backContentDescription = stringResource(R.string.local_api_tool_screen_action_back)
    val selfTestModelsInitial = stringResource(R.string.local_api_tool_screen_self_test_init_models)
    val selfTestChatInitial = stringResource(R.string.local_api_tool_screen_self_test_init_chat)
    val selfTestVisionInitial = stringResource(R.string.local_api_tool_screen_self_test_init_vision)
    val peerEndpointClipLabel = stringResource(R.string.local_api_peer_host_clip_label)
    val defaultOpenBaseAddress = stringResource(R.string.local_api_tool_screen_default_lan_base_url)
    val copyLocalBaseLabel = stringResource(R.string.local_api_tool_screen_clip_label_local_base)
    val copyOpenBaseLabel = stringResource(R.string.local_api_tool_screen_clip_label_lan_base)
    val docsTitle = stringResource(R.string.local_api_tool_screen_title_docs)
    val apiTitle = stringResource(R.string.local_api_tool_screen_title_api)
    val docsSubtitle = stringResource(R.string.local_api_tool_screen_subtitle_docs)
    val apiSubtitle = stringResource(R.string.local_api_tool_screen_subtitle_api)
    val interfaceInfoAction = stringResource(R.string.local_api_tool_screen_action_interface_info)
    var showApiDocs by rememberSaveable { mutableStateOf(false) }
    var modelsSelfTest by rememberSaveable { mutableStateOf(selfTestModelsInitial) }
    var chatSelfTest by rememberSaveable { mutableStateOf(selfTestChatInitial) }
    var visionSelfTest by rememberSaveable { mutableStateOf(selfTestVisionInitial) }
    var selfTestBusy by remember { mutableStateOf(false) }
    val localBaseAddress = state.localApiAddress
        .ifBlank { "http://127.0.0.1:11435/v1" }
        .normalizedApiBase()
    val openBaseAddress = state.openApiAddress
        .ifBlank { defaultOpenBaseAddress }
        .normalizedApiBase()
    val openAddress = "$openBaseAddress/chat/completions"
    val webChatAddress = openBaseAddress.removeSuffix("/v1")
    Column(
        modifier = modifier
            .fillMaxSize()
            .mcaSoftGlassPageCanvas()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                McaIconButton(
                    contentDescription = backContentDescription,
                    onClick = { if (showApiDocs) showApiDocs = false else onBack() },
                    glyphSize = McaIconSize.L,
                    // Preserve the previous IconButton content colour while adding press feedback.
                    tint = LocalContentColor.current
                ) {
                    Icon(McaIcons.Close, contentDescription = null)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(if (showApiDocs) docsTitle else apiTitle, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(
                        if (showApiDocs) docsSubtitle else apiSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            McaButton(style = McaButtonStyle.Text, onClick = { showApiDocs = !showApiDocs }) {
                Text(if (showApiDocs) interfaceInfoAction else docsTitle)
            }
        }
        if (showApiDocs) {
            ApiUsageDocumentContent(
                localBaseAddress = localBaseAddress,
                openBaseAddress = openBaseAddress,
                chatCompletionsAddress = openAddress,
                webChatAddress = webChatAddress,
                apiKey = state.apiKey,
                modifier = Modifier.fillMaxSize()
            )
            return@Column
        }
        val apiListState = rememberLazyListState()
        LazyColumn(
            state = apiListState,
            modifier = Modifier
                .fillMaxSize()
                .mcaSoftGlassCanvas()
                .mcaTopScrollEdgeFade(scrolled = apiListState.canScrollBackward, fadeHeight = 16.dp),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                ApiStatusCard(
                    apiEnabled = state.apiEnabled,
                    restEnabled = state.restEnabled,
                    localBaseAddress = localBaseAddress,
                    openBaseAddress = openBaseAddress,
                    apiKey = state.apiKey,
                    onCopyLocalBase = {
                        scope.launch {
                            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(copyLocalBaseLabel, localBaseAddress)))
                        }
                    },
                    onCopyOpenBase = {
                        scope.launch {
                            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(copyOpenBaseLabel, openBaseAddress)))
                        }
                    },
                    onCopyKey = {
                        scope.launch {
                            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("MCA API Key", state.apiKey)))
                        }
                    }
                )
            }
            item {
                RuntimeSurfaceCard(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                    verticalSpacing = 10.dp
                ) {
                    RuntimeCardHeader(
                        icon = McaIcons.Tune,
                        title = stringResource(R.string.local_api_tool_screen_section_service_switches),
                        tone = if (state.apiEnabled) RuntimeTone.ONLINE else RuntimeTone.ACCENT
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                stringResource(R.string.local_api_tool_screen_label_local_access),
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(Modifier.width(12.dp))
                            McaSwitch(
                                checked = state.apiEnabled,
                                onCheckedChange = onApiToggle,
                                contentDescription = stringResource(R.string.local_api_tool_screen_label_local_access)
                            )
                        }
                        Text(
                            stringResource(R.string.local_api_tool_screen_hint_local_access),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    HorizontalDivider(
                        thickness = McaHairline.Width,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.42f)
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                stringResource(R.string.local_api_tool_screen_label_open_port),
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(Modifier.width(12.dp))
                            McaSwitch(
                                checked = state.restEnabled,
                                onCheckedChange = onRestToggle,
                                contentDescription = stringResource(R.string.local_api_tool_screen_label_open_port)
                            )
                        }
                        Text(
                            stringResource(R.string.local_api_tool_screen_hint_open_port),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        if (state.restEnabled) stringResource(R.string.local_api_tool_screen_status_open_port_on)
                        else if (state.apiEnabled) stringResource(R.string.local_api_tool_screen_status_local_access_only)
                        else stringResource(R.string.local_api_tool_screen_status_api_off),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            item {
                LocalApiPeerImageHostCard(
                    apiEnabled = state.apiEnabled,
                    restEnabled = state.restEnabled,
                    localBaseAddress = localBaseAddress,
                    peerBaseAddress = webChatAddress,
                    apiKey = state.apiKey,
                    onCopyPeerBase = {
                        scope.launch {
                            clipboard.setClipEntry(
                                ClipEntry(ClipData.newPlainText(peerEndpointClipLabel, webChatAddress))
                            )
                        }
                    }
                )
            }
            item {
                LocalApiPeerControllerCard(
                    defaultPeerUrl = localBaseAddress,
                    defaultApiKey = state.apiKey,
                    peerTakeoverEnabled = peerTakeoverEnabled,
                    peerTakeoverUrl = peerTakeoverUrl,
                    peerTakeoverApiKey = peerTakeoverApiKey,
                    peerTakeoverModelId = peerTakeoverModelId,
                    peerTakeoverUpscalerId = peerTakeoverUpscalerId,
                    onPeerTakeoverChange = onPeerTakeoverChange
                )
            }
            item {
                ApiSelfTestCard(
                    modelsResult = modelsSelfTest,
                    chatResult = chatSelfTest,
                    visionResult = visionSelfTest,
                    busy = selfTestBusy,
                    enabled = state.apiEnabled && state.apiKey.isNotBlank(),
                    onTestModels = {
                        scope.launch {
                            modelsSelfTest = withLocalApiSelfTestBusy(
                                updateBusy = { selfTestBusy = it }
                            ) {
                                runLocalApiModelsSelfTest(localBaseAddress, state.apiKey)
                            }
                        }
                    },
                    onTestChat = {
                        scope.launch {
                            chatSelfTest = withLocalApiSelfTestBusy(
                                updateBusy = { selfTestBusy = it }
                            ) {
                                runLocalApiChatSelfTest(
                                    baseUrl = localBaseAddress,
                                    apiKey = state.apiKey,
                                    loadedModelId = state.loadedModelId
                                )
                            }
                        }
                    },
                    onTestVision = {
                        scope.launch {
                            visionSelfTest = withLocalApiSelfTestBusy(
                                updateBusy = { selfTestBusy = it }
                            ) {
                                runLocalApiVisionSelfTest(
                                    baseUrl = localBaseAddress,
                                    apiKey = state.apiKey,
                                    loadedModelId = state.loadedModelId
                                )
                            }
                        }
                    }
                )
            }
            item {
                InfoCard(
                    title = stringResource(R.string.local_api_tool_screen_section_request_example),
                    primary = "POST $openAddress\nAuthorization: Bearer ${state.apiKey.ifBlank { "<api-key>" }}",
                    secondary = stringResource(R.string.local_api_tool_screen_request_example_secondary),
                    icon = McaIcons.Code
                )
            }
        }
    }
}

internal suspend fun <T> withLocalApiSelfTestBusy(
    updateBusy: (Boolean) -> Unit,
    block: suspend () -> T
): T {
    updateBusy(true)
    try {
        return block()
    } finally {
        updateBusy(false)
    }
}

@Composable
private fun ApiStatusCard(
    apiEnabled: Boolean,
    restEnabled: Boolean,
    localBaseAddress: String,
    openBaseAddress: String,
    apiKey: String,
    onCopyLocalBase: () -> Unit,
    onCopyOpenBase: () -> Unit,
    onCopyKey: () -> Unit
) {
    RuntimeSurfaceCard(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalSpacing = 10.dp
    ) {
        RuntimeCardHeader(
            icon = McaIcons.NetworkWifi,
            title = stringResource(R.string.local_api_tool_screen_section_api_status),
            tone = if (apiEnabled) RuntimeTone.ONLINE else RuntimeTone.ACCENT
        )
        InfoLine(
            label = stringResource(R.string.local_api_tool_screen_label_service_status),
            value = if (apiEnabled) stringResource(R.string.local_api_tool_screen_value_running) else stringResource(R.string.local_api_tool_screen_value_not_enabled)
        )
        InfoLine(
            label = stringResource(R.string.local_api_tool_screen_label_local_base_url),
            value = localBaseAddress
        )
        InfoLine(
            label = stringResource(R.string.local_api_tool_screen_label_lan_base_url),
            value = if (restEnabled) openBaseAddress else stringResource(R.string.local_api_tool_screen_value_lan_base_needs_open_port, openBaseAddress)
        )
        InfoLine(
            label = "API Key",
            value = if (apiKey.isBlank()) stringResource(R.string.local_api_tool_screen_value_api_key_missing) else stringResource(R.string.local_api_tool_screen_value_api_key_ready)
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            McaButton(style = McaButtonStyle.Outlined, onClick = onCopyLocalBase, modifier = Modifier.weight(1f)) {
                Icon(McaIcons.ContentCopy, contentDescription = null)
                Text(stringResource(R.string.local_api_tool_screen_action_copy_local), modifier = Modifier.padding(start = 6.dp))
            }
            McaButton(style = McaButtonStyle.Outlined, onClick = onCopyOpenBase, modifier = Modifier.weight(1f)) {
                Icon(McaIcons.ContentCopy, contentDescription = null)
                Text(stringResource(R.string.local_api_tool_screen_action_copy_lan), modifier = Modifier.padding(start = 6.dp))
            }
        }
        McaButton(style = McaButtonStyle.Primary, onClick = onCopyKey, enabled = apiKey.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
            Icon(McaIcons.ContentCopy, contentDescription = null)
            Text(stringResource(R.string.local_api_tool_screen_action_copy_api_key), modifier = Modifier.padding(start = 6.dp))
        }
    }
}

@Composable
private fun ApiSelfTestCard(
    modelsResult: String,
    chatResult: String,
    visionResult: String,
    busy: Boolean,
    enabled: Boolean,
    onTestModels: () -> Unit,
    onTestChat: () -> Unit,
    onTestVision: () -> Unit
) {
    RuntimeSurfaceCard(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalSpacing = 10.dp
    ) {
        RuntimeCardHeader(
            icon = McaIcons.Science,
            title = stringResource(R.string.local_api_tool_screen_section_self_test)
        )
        Text(
            if (enabled) stringResource(R.string.local_api_tool_screen_self_test_hint_enabled) else stringResource(R.string.local_api_tool_screen_self_test_hint_disabled),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            McaButton(
                style = McaButtonStyle.Outlined,
                onClick = onTestModels,
                enabled = enabled && !busy,
                modifier = Modifier.weight(1f)
            ) {
                Text(stringResource(R.string.local_api_tool_screen_action_test_models))
            }
            McaButton(
                style = McaButtonStyle.Outlined,
                onClick = onTestChat,
                enabled = enabled && !busy,
                modifier = Modifier.weight(1f)
            ) {
                Text(stringResource(R.string.local_api_tool_screen_action_test_chat))
            }
        }
        McaButton(
            style = McaButtonStyle.Outlined,
            onClick = onTestVision,
            enabled = enabled && !busy,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.local_api_tool_screen_action_test_vision))
        }
        ApiSelfTestResultBlock(
            title = "/v1/models",
            primary = if (busy) stringResource(R.string.local_api_tool_screen_value_testing) else modelsResult,
            secondary = stringResource(R.string.local_api_tool_screen_hint_test_models)
        )
        ApiSelfTestResultBlock(
            title = "/v1/chat/completions",
            primary = if (busy) stringResource(R.string.local_api_tool_screen_value_testing) else chatResult,
            secondary = stringResource(R.string.local_api_tool_screen_hint_test_chat)
        )
        ApiSelfTestResultBlock(
            title = "image_url",
            primary = if (busy) stringResource(R.string.local_api_tool_screen_value_testing) else visionResult,
            secondary = stringResource(R.string.local_api_tool_screen_hint_test_vision)
        )
    }
}

@Composable
private fun ApiSelfTestResultBlock(title: String, primary: String, secondary: String) {
    val blockShape = RoundedCornerShape(12.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.36f), blockShape)
            .border(
                McaHairline.Width,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.38f),
                blockShape
            )
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Text(primary, style = MaterialTheme.typography.bodySmall)
        Text(secondary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ApiUsageDocumentContent(
    localBaseAddress: String,
    openBaseAddress: String,
    chatCompletionsAddress: String,
    webChatAddress: String,
    apiKey: String,
    modifier: Modifier = Modifier
) {
    // ifBlank below is not a composable scope, so the missing-key label is resolved here first.
    val apiKeyMissingValue = stringResource(R.string.local_api_tool_screen_value_api_key_missing)
    val docsListState = rememberLazyListState()
    LazyColumn(
        state = docsListState,
        modifier = modifier
            .mcaSoftGlassCanvas()
            .mcaTopScrollEdgeFade(scrolled = docsListState.canScrollBackward, fadeHeight = 16.dp),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            InfoCard(
                title = stringResource(R.string.local_api_tool_screen_docs_usage_title),
                primary = stringResource(R.string.local_api_tool_screen_docs_usage_primary),
                secondary = stringResource(R.string.local_api_tool_screen_docs_usage_secondary)
            )
        }
        item {
            InfoCard(
                title = stringResource(R.string.local_api_tool_screen_docs_prepare_title),
                primary = stringResource(R.string.local_api_tool_screen_docs_prepare_primary),
                secondary = stringResource(R.string.local_api_tool_screen_docs_prepare_secondary)
            )
        }
        item {
            InfoCard(
                title = stringResource(R.string.local_api_tool_screen_docs_recommended_title),
                primary = stringResource(R.string.local_api_tool_screen_docs_recommended_primary),
                secondary = stringResource(R.string.local_api_tool_screen_docs_recommended_secondary)
            )
        }
        item {
            InfoCard(
                title = stringResource(R.string.local_api_tool_screen_docs_same_device_title),
                primary = localBaseAddress,
                secondary = stringResource(R.string.local_api_tool_screen_docs_same_device_secondary)
            )
        }
        item {
            InfoCard(
                title = stringResource(R.string.local_api_tool_screen_docs_same_lan_title),
                primary = openBaseAddress,
                secondary = stringResource(R.string.local_api_tool_screen_docs_same_lan_secondary)
            )
        }
        item {
            InfoCard(
                title = "API Key",
                primary = apiKey.ifBlank { apiKeyMissingValue },
                secondary = stringResource(R.string.local_api_tool_screen_docs_api_key_secondary)
            )
        }
        item {
            InfoCard(
                title = stringResource(R.string.local_api_tool_screen_docs_endpoints_title),
                primary = "GET /v1/models\nPOST /v1/chat/completions\nGET /health\nGET /",
                secondary = stringResource(R.string.local_api_tool_screen_docs_endpoints_secondary)
            )
        }
        item {
            InfoCard(
                title = stringResource(R.string.local_api_tool_screen_docs_streaming_title),
                primary = stringResource(R.string.local_api_tool_screen_docs_streaming_primary),
                secondary = stringResource(R.string.local_api_tool_screen_docs_streaming_secondary)
            )
        }
        item {
            InfoCard(
                title = stringResource(R.string.local_api_tool_screen_docs_role_title),
                primary = stringResource(R.string.local_api_tool_screen_docs_role_primary),
                secondary = stringResource(R.string.local_api_tool_screen_docs_role_secondary)
            )
        }
        item {
            InfoCard(
                title = stringResource(R.string.local_api_tool_screen_docs_image_title),
                primary = stringResource(R.string.local_api_tool_screen_docs_image_primary),
                secondary = stringResource(R.string.local_api_tool_screen_docs_image_secondary)
            )
        }
        item {
            InfoCard(
                title = stringResource(R.string.local_api_tool_screen_docs_full_chat_title),
                primary = chatCompletionsAddress,
                secondary = stringResource(R.string.local_api_tool_screen_docs_full_chat_secondary)
            )
        }
        item {
            InfoCard(
                title = stringResource(R.string.local_api_tool_screen_docs_web_chat_title),
                primary = webChatAddress,
                secondary = stringResource(R.string.local_api_tool_screen_docs_web_chat_secondary)
            )
        }
        item {
            InfoCard(
                title = stringResource(R.string.local_api_tool_screen_docs_steps_title),
                primary = stringResource(R.string.local_api_tool_screen_docs_steps_primary),
                secondary = stringResource(R.string.local_api_tool_screen_docs_steps_secondary)
            )
        }
        item {
            InfoCard(
                title = stringResource(R.string.local_api_tool_screen_docs_errors_title),
                primary = stringResource(R.string.local_api_tool_screen_docs_errors_primary),
                secondary = stringResource(R.string.local_api_tool_screen_docs_errors_secondary)
            )
        }
    }
}
