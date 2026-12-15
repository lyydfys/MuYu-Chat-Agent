package com.muyuchat.feature.settings

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaIcons
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun LocalApiPeerImageHostCard(
    apiEnabled: Boolean,
    restEnabled: Boolean,
    localBaseAddress: String,
    peerBaseAddress: String,
    apiKey: String,
    onCopyPeerBase: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val selfTestInit = stringResource(R.string.local_api_peer_host_test_init)
    var selfTestResult by rememberSaveable { mutableStateOf(selfTestInit) }
    var busy by remember { mutableStateOf(false) }
    var showOledShield by rememberSaveable { mutableStateOf(false) }
    val apiKeyAvailable = apiKey.isNotBlank()
    val statusTone = when {
        apiEnabled && restEnabled -> RuntimeTone.ONLINE
        apiEnabled -> RuntimeTone.ACCENT
        else -> RuntimeTone.NEUTRAL
    }
    val statusText = when {
        apiEnabled && restEnabled -> stringResource(R.string.local_api_peer_host_status_lan_ready)
        apiEnabled -> stringResource(R.string.local_api_peer_host_status_local_only)
        else -> stringResource(R.string.local_api_peer_host_status_off)
    }

    RuntimeSurfaceCard(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalSpacing = 10.dp
    ) {
        RuntimeCardHeader(
            icon = McaIcons.AutoAwesome,
            title = stringResource(R.string.local_api_peer_host_title),
            tone = statusTone
        )
        Text(
            text = stringResource(R.string.local_api_peer_host_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        InfoLine(
            label = stringResource(R.string.local_api_tool_screen_label_service_status),
            value = statusText
        )
        InfoLine(
            label = stringResource(R.string.local_api_peer_host_endpoint_label),
            value = peerBaseAddress
        )
        Text(
            text = stringResource(R.string.local_api_peer_host_endpoints_value),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            text = stringResource(R.string.local_api_peer_host_pairing_guide),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            McaButton(
                style = McaButtonStyle.Outlined,
                onClick = onCopyPeerBase,
                modifier = Modifier.weight(1f)
            ) {
                Icon(McaIcons.ContentCopy, contentDescription = null)
                Text(
                    text = stringResource(R.string.local_api_peer_host_copy_endpoint),
                    modifier = Modifier.padding(start = 6.dp)
                )
            }
            McaButton(
                style = McaButtonStyle.Tonal,
                onClick = {
                    scope.launch {
                        selfTestResult = withLocalApiSelfTestBusy(updateBusy = { busy = it }) {
                            runLocalApiPeerSdModelsSelfTest(localBaseAddress, apiKey)
                        }
                    }
                },
                enabled = apiEnabled && apiKeyAvailable && !busy,
                modifier = Modifier.weight(1f)
            ) {
                Text(text = stringResource(R.string.local_api_peer_host_test_action))
            }
        }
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
            Text(
                text = "/sdapi/v1/sd-models",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = if (busy) stringResource(R.string.local_api_peer_host_testing) else selfTestResult,
                style = MaterialTheme.typography.bodySmall
            )
        }
        if (apiEnabled && restEnabled) {
            McaButton(
                style = McaButtonStyle.Outlined,
                onClick = { showOledShield = true },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(McaIcons.Schedule, contentDescription = null)
                Text(
                    text = stringResource(R.string.local_api_peer_host_oled_shield_button),
                    modifier = Modifier.padding(start = 6.dp)
                )
            }
        }
    }

    if (showOledShield) {
        HostZeroPixelOledShieldDialog(
            peerAddress = peerBaseAddress,
            onDismiss = { showOledShield = false }
        )
    }
}

@Composable
private fun HostZeroPixelOledShieldDialog(
    peerAddress: String,
    onDismiss: () -> Unit
) {
    var wakeNonce by remember { mutableIntStateOf(0) }
    var overlayVisible by remember { mutableStateOf(true) }
    LaunchedEffect(wakeNonce) {
        overlayVisible = true
        delay(5_000L)
        overlayVisible = false
    }
    val textAlpha by animateFloatAsState(
        targetValue = if (overlayVisible) 0.45f else 0f,
        animationSpec = tween(durationMillis = 450),
        label = "hostOledShieldAlpha"
    )
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        val view = LocalView.current
        val dialogWindow = (view.parent as? DialogWindowProvider)?.window
        DisposableEffect(dialogWindow, view) {
            val prevKeepScreenOn = view.keepScreenOn
            view.keepScreenOn = true
            val controller = dialogWindow?.let { WindowInsetsControllerCompat(it, view) }
            controller?.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller?.hide(WindowInsetsCompat.Type.systemBars())
            onDispose {
                controller?.show(WindowInsetsCompat.Type.systemBars())
                view.keepScreenOn = prevKeepScreenOn
            }
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { wakeNonce++ },
                        onDoubleTap = { onDismiss() }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            if (textAlpha > 0.001f) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(24.dp)
                ) {
                    Text(
                        text = peerAddress,
                        style = MaterialTheme.typography.titleSmall,
                        color = Color.White.copy(alpha = textAlpha)
                    )
                    Text(
                        text = stringResource(R.string.local_api_peer_host_oled_shield_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = textAlpha)
                    )
                }
            }
        }
    }
}
