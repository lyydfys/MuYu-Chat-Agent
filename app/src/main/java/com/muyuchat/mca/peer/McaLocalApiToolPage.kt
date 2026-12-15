package com.muyuchat.mca.peer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.muyuchat.feature.settings.LocalApiToolScreen
import com.muyuchat.feature.settings.SettingsUiState

internal class McaPeerTakeoverBinding(
    val enabled: Boolean,
    val url: String,
    val apiKey: String,
    val modelId: String?,
    val upscalerId: String?,
    val onChange: (Boolean, String, String, String?, String?) -> Unit
)

@Composable
internal fun rememberMcaPeerTakeoverBinding(
    onStatusMessage: (String) -> Unit
): McaPeerTakeoverBinding {
    val context = LocalContext.current.applicationContext
    LaunchedEffect(context) {
        PeerImageRemoteSession.snapshot(context)
    }
    val peerState by PeerImageRemoteSession.state.collectAsState()
    return McaPeerTakeoverBinding(
        enabled = peerState.active,
        url = peerState.baseUrl,
        apiKey = peerState.apiKey,
        modelId = peerState.remoteModelId,
        upscalerId = peerState.remoteUpscalerId,
        onChange = { enabled, baseUrl, apiKey, selectedModel, selectedUpscaler ->
            if (enabled) {
                val updated = PeerImageRemoteSession.activate(
                    context = context,
                    baseUrl = baseUrl,
                    apiKey = apiKey,
                    remoteModelId = selectedModel,
                    remoteUpscalerId = selectedUpscaler
                )
                onStatusMessage("已开启远程主机生图：${updated.hostLabel()}")
            } else {
                PeerImageRemoteSession.deactivate(context)
                onStatusMessage("已切回本机生图推理")
            }
        }
    )
}

@Composable
internal fun McaLocalApiToolPage(
    state: SettingsUiState,
    onApiToggle: (Boolean) -> Unit,
    onRestToggle: (Boolean) -> Unit,
    onBack: () -> Unit,
    onStatusMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current.applicationContext
    LaunchedEffect(context) {
        PeerImageRemoteSession.snapshot(context)
    }
    val peerState by PeerImageRemoteSession.state.collectAsState()

    LocalApiToolScreen(
        state = state,
        onApiToggle = onApiToggle,
        onRestToggle = onRestToggle,
        onBack = onBack,
        modifier = modifier,
        peerTakeoverEnabled = peerState.active,
        peerTakeoverUrl = peerState.baseUrl,
        peerTakeoverApiKey = peerState.apiKey,
        peerTakeoverModelId = peerState.remoteModelId,
        peerTakeoverUpscalerId = peerState.remoteUpscalerId,
        onPeerTakeoverChange = { enabled, baseUrl, apiKey, selectedModel, selectedUpscaler ->
            if (enabled) {
                val updated = PeerImageRemoteSession.activate(
                    context = context,
                    baseUrl = baseUrl,
                    apiKey = apiKey,
                    remoteModelId = selectedModel,
                    remoteUpscalerId = selectedUpscaler
                )
                onStatusMessage("已开启远程主机生图：${updated.hostLabel()}")
            } else {
                PeerImageRemoteSession.deactivate(context)
                onStatusMessage("已切回本机生图推理")
            }
        }
    )
}
