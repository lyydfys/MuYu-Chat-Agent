package com.muyuchat.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaChip
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaTextField
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class PeerModelChoice(
    val id: String,
    val selected: Boolean
)

internal data class PeerUpscalerChoice(
    val id: String,
    val name: String,
    val selected: Boolean
)

internal data class PeerStatusSnapshot(
    val busy: Boolean,
    val busyCode: String,
    val activeRequests: Int,
    val selectedModel: String?,
    val phase: String = "idle",
    val step: Int = 0,
    val totalSteps: Int = 0
)

internal fun normalizePeerBaseUrl(rawUrl: String): String {
    var base = rawUrl.trim().trimEnd('/')
    if (base.isEmpty()) return ""
    if (base.endsWith("/sdapi/v1")) base = base.removeSuffix("/sdapi/v1")
    if (base.endsWith("/v1")) base = base.removeSuffix("/v1")
    val parsed = runCatching { URI(base) }.getOrNull() ?: return ""
    val scheme = parsed.scheme?.lowercase(Locale.ROOT) ?: return ""
    if (scheme !in setOf("http", "https") || parsed.host.isNullOrBlank()) return ""
    return base.trimEnd('/')
}

internal fun parsePeerModelsResponse(json: String): List<PeerModelChoice> {
    val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyList()
    val data = root.optJSONArray("data") ?: return emptyList()
    return buildList {
        for (index in 0 until data.length()) {
            val item = data.optJSONObject(index) ?: continue
            val id = item.optString("id").trim()
            if (id.isNotEmpty()) {
                add(PeerModelChoice(id = id, selected = item.optBoolean("selected", false)))
            }
        }
    }
}

internal fun parsePeerUpscalersResponse(json: String): List<PeerUpscalerChoice> {
    val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyList()
    val upscalers = root.optJSONArray("upscalers") ?: return emptyList()
    return buildList {
        for (index in 0 until upscalers.length()) {
            val item = upscalers.optJSONObject(index) ?: continue
            val id = item.optString("id").trim()
            if (id.isNotEmpty()) {
                val name = item.optString("name").trim().ifBlank { id }
                add(PeerUpscalerChoice(id = id, name = name, selected = item.optBoolean("selected", false)))
            }
        }
    }
}

internal fun parsePeerStatusResponse(json: String): PeerStatusSnapshot {
    val root = JSONObject(json)
    val selected = root.optString("selected_model")
        .takeIf { !root.isNull("selected_model") && it.isNotBlank() }
    return PeerStatusSnapshot(
        busy = root.optBoolean("busy", false),
        busyCode = root.optString("busy_code", "idle"),
        activeRequests = root.optInt("active_image_requests", 0),
        selectedModel = selected,
        phase = root.optString("phase", if (root.optBoolean("busy", false)) "sampling" else "idle"),
        step = root.optInt("step", 0),
        totalSteps = root.optInt("total_steps", 0)
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LocalApiPeerControllerCard(
    defaultPeerUrl: String,
    defaultApiKey: String,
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
    val scope = rememberCoroutineScope()
    val initHint = stringResource(R.string.local_api_peer_controller_status_idle)
    val badUrlMessage = stringResource(R.string.local_api_peer_controller_bad_url)
    val busyStateBusy = stringResource(R.string.local_api_peer_controller_state_busy)
    val busyStateFree = stringResource(R.string.local_api_peer_controller_state_free)
    var peerUrl by rememberSaveable {
        mutableStateOf(
            normalizePeerBaseUrl(peerTakeoverUrl.ifBlank { defaultPeerUrl })
        )
    }
    var peerKey by rememberSaveable { mutableStateOf(peerTakeoverApiKey.ifBlank { defaultApiKey }) }
    var models by remember { mutableStateOf<List<PeerModelChoice>>(emptyList()) }
    var upscalers by remember { mutableStateOf<List<PeerUpscalerChoice>>(emptyList()) }
    var selectedUpscalerId by rememberSaveable { mutableStateOf(peerTakeoverUpscalerId) }
    var peerStatus by remember { mutableStateOf<PeerStatusSnapshot?>(null) }
    var controllerMessage by rememberSaveable { mutableStateOf(initHint) }
    var busy by remember { mutableStateOf(false) }
    var showStandby by rememberSaveable { mutableStateOf(false) }

    suspend fun refreshPeer(baseUrl: String, apiKey: String) {
        val (modelsCode, modelsBody) = peerHttpRequest("GET", "$baseUrl/v1/mca/peer/models", apiKey)
        val (statusCode, statusBody) = peerHttpRequest("GET", "$baseUrl/v1/mca/peer/status", apiKey)
        if (modelsCode in 200..299) {
            models = parsePeerModelsResponse(modelsBody)
            upscalers = parsePeerUpscalersResponse(modelsBody)
            if (selectedUpscalerId == null) {
                selectedUpscalerId = upscalers.firstOrNull { it.selected }?.id
                    ?: upscalers.firstOrNull()?.id
            }
        }
        if (statusCode in 200..299) {
            val snapshot = parsePeerStatusResponse(statusBody)
            peerStatus = snapshot
            val label = if (snapshot.busy) busyStateBusy else busyStateFree
            val progressTag = if (snapshot.totalSteps > 1) " · ${snapshot.step}/${snapshot.totalSteps}" else ""
            controllerMessage = "$label (${snapshot.activeRequests})$progressTag"
        } else {
            controllerMessage = "HTTP $statusCode"
        }
    }

    RuntimeSurfaceCard(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalSpacing = 10.dp
    ) {
        RuntimeCardHeader(
            icon = McaIcons.NetworkWifi,
            title = stringResource(R.string.local_api_peer_controller_title),
            tone = if (peerStatus != null) RuntimeTone.ONLINE else RuntimeTone.ACCENT
        )
        Text(
            text = stringResource(R.string.local_api_peer_controller_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        McaTextField(
            value = peerUrl,
            onValueChange = { peerUrl = it },
            label = { Text(stringResource(R.string.local_api_peer_controller_url_label)) },
            placeholder = { Text("http://192.168.1.100:11435") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        McaTextField(
            value = peerKey,
            onValueChange = { peerKey = it },
            label = { Text(stringResource(R.string.local_api_peer_controller_key_label)) },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            McaButton(
                style = McaButtonStyle.Outlined,
                onClick = {
                    val base = normalizePeerBaseUrl(peerUrl)
                    if (base.isEmpty()) {
                        controllerMessage = badUrlMessage
                        return@McaButton
                    }
                    scope.launch {
                        busy = true
                        try {
                            refreshPeer(base, peerKey)
                        } catch (error: Throwable) {
                            controllerMessage = error.message ?: "Peer error"
                        } finally {
                            busy = false
                        }
                    }
                },
                enabled = !busy,
                modifier = Modifier.weight(1f)
            ) {
                Icon(McaIcons.Refresh, contentDescription = null)
                Text(
                    text = stringResource(R.string.local_api_peer_controller_refresh),
                    modifier = Modifier.padding(start = 6.dp)
                )
            }
            McaButton(
                style = McaButtonStyle.Outlined,
                onClick = {
                    val base = normalizePeerBaseUrl(peerUrl)
                    if (base.isEmpty()) {
                        controllerMessage = badUrlMessage
                        return@McaButton
                    }
                    scope.launch {
                        busy = true
                        try {
                            val (code, body) = peerHttpRequest("POST", "$base/v1/mca/peer/stop", peerKey, "{}")
                            if (code in 200..299) {
                                refreshPeer(base, peerKey)
                            } else {
                                controllerMessage = "HTTP $code: $body"
                            }
                        } catch (error: Throwable) {
                            controllerMessage = error.message ?: "Stop failed"
                        } finally {
                            busy = false
                        }
                    }
                },
                enabled = !busy,
                modifier = Modifier.weight(1f)
            ) {
                Icon(McaIcons.Stop, contentDescription = null)
                Text(
                    text = stringResource(R.string.local_api_peer_controller_stop),
                    modifier = Modifier.padding(start = 6.dp)
                )
            }
        }
        if (models.isNotEmpty()) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                models.forEach { entry ->
                    McaChip(
                        selected = entry.selected,
                        enabled = !busy,
                        onClick = {
                            val base = normalizePeerBaseUrl(peerUrl)
                            if (base.isEmpty()) {
                                controllerMessage = badUrlMessage
                                return@McaChip
                            }
                            scope.launch {
                                busy = true
                                try {
                                    val payload = JSONObject().put("model", entry.id).toString()
                                    val (code, _) = peerHttpRequest(
                                        "POST",
                                        "$base/v1/mca/peer/select",
                                        peerKey,
                                        payload
                                    )
                                    if (code in 200..299) {
                                        refreshPeer(base, peerKey)
                                        if (peerTakeoverEnabled) {
                                            onPeerTakeoverChange(
                                                true,
                                                base,
                                                peerKey,
                                                entry.id,
                                                selectedUpscalerId ?: peerTakeoverUpscalerId
                                            )
                                        }
                                    } else {
                                        controllerMessage = "HTTP $code"
                                    }
                                } catch (error: Throwable) {
                                    controllerMessage = error.message ?: "Select failed"
                                } finally {
                                    busy = false
                                }
                            }
                        },
                        label = { Text(entry.id) }
                    )
                }
            }
        }
        if (upscalers.isNotEmpty()) {
            Text(
                text = stringResource(R.string.local_api_peer_controller_upscalers_label),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                upscalers.forEach { upscaler ->
                    val chosen = upscaler.id == (selectedUpscalerId ?: peerTakeoverUpscalerId) ||
                        (selectedUpscalerId == null && upscaler.selected)
                    McaChip(
                        selected = chosen,
                        enabled = !busy,
                        onClick = {
                            selectedUpscalerId = upscaler.id
                            val base = normalizePeerBaseUrl(peerUrl)
                            if (peerTakeoverEnabled && base.isNotEmpty()) {
                                onPeerTakeoverChange(
                                    true,
                                    base,
                                    peerKey,
                                    peerStatus?.selectedModel ?: peerTakeoverModelId,
                                    upscaler.id
                                )
                            }
                        },
                        label = { Text(upscaler.name) }
                    )
                }
            }
        }
        McaButton(
            style = if (peerTakeoverEnabled) McaButtonStyle.Tonal else McaButtonStyle.Primary,
            enabled = !busy,
            onClick = {
                val base = normalizePeerBaseUrl(peerUrl)
                if (peerTakeoverEnabled) {
                    onPeerTakeoverChange(false, base, peerKey, null, null)
                } else {
                    if (base.isEmpty()) {
                        controllerMessage = badUrlMessage
                        return@McaButton
                    }
                    scope.launch {
                        busy = true
                        try {
                            val (statusCode, statusBody) = peerHttpRequest(
                                "GET",
                                "$base/v1/mca/peer/status",
                                peerKey
                            )
                            if (statusCode !in 200..299) {
                                controllerMessage = "HTTP $statusCode"
                                return@launch
                            }
                            val snap = parsePeerStatusResponse(statusBody)
                            peerStatus = snap
                            val (modelsCode, modelsBody) = peerHttpRequest(
                                "GET",
                                "$base/v1/mca/peer/models",
                                peerKey
                            )
                            if (modelsCode in 200..299) {
                                models = parsePeerModelsResponse(modelsBody)
                                upscalers = parsePeerUpscalersResponse(modelsBody)
                            }
                            val chosenModel = snap.selectedModel
                                ?: models.firstOrNull { it.selected }?.id
                                ?: models.firstOrNull()?.id
                                ?: peerTakeoverModelId
                            val chosenUpscaler = selectedUpscalerId
                                ?: upscalers.firstOrNull { it.selected }?.id
                                ?: upscalers.firstOrNull()?.id
                                ?: peerTakeoverUpscalerId
                            selectedUpscalerId = chosenUpscaler
                            onPeerTakeoverChange(true, base, peerKey, chosenModel, chosenUpscaler)
                        } catch (error: Throwable) {
                            controllerMessage = error.message ?: "Peer error"
                        } finally {
                            busy = false
                        }
                    }
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = if (peerTakeoverEnabled) {
                    stringResource(R.string.local_api_peer_controller_takeover_disable)
                } else {
                    stringResource(R.string.local_api_peer_controller_takeover_enable)
                }
            )
        }
        if (peerTakeoverEnabled) {
            Text(
                text = stringResource(
                    R.string.local_api_peer_controller_takeover_active_badge,
                    peerTakeoverModelId ?: peerTakeoverUrl.ifBlank { peerUrl }
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Text(
            text = controllerMessage,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        McaButton(
            style = McaButtonStyle.Text,
            onClick = { showStandby = true },
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(McaIcons.Schedule, contentDescription = null)
            Text(
                text = stringResource(R.string.local_api_peer_controller_standby_button),
                modifier = Modifier.padding(start = 6.dp)
            )
        }
    }

    if (showStandby) {
        PeerOledStandbyDialog(
            peerLabel = peerStatus?.selectedModel ?: peerUrl.ifBlank { "MCA Peer" },
            statusText = controllerMessage,
            onDismiss = { showStandby = false }
        )
    }
}

@Composable
private fun PeerOledStandbyDialog(
    peerLabel: String,
    statusText: String,
    onDismiss: () -> Unit
) {
    var clockText by remember { mutableStateOf("") }
    var shiftSlot by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        val formatter = SimpleDateFormat("HH:mm", Locale.getDefault())
        while (true) {
            clockText = formatter.format(Date())
            delay(30_000L)
            shiftSlot = (shiftSlot + 1) % 3
        }
    }
    val alignment = when (shiftSlot) {
        0 -> Alignment.TopCenter
        1 -> Alignment.Center
        else -> Alignment.BottomCenter
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss
                )
                .padding(horizontal = 24.dp, vertical = 48.dp)
        ) {
            Column(
                modifier = Modifier.align(alignment),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = clockText,
                    fontSize = 42.sp,
                    fontWeight = FontWeight.Light,
                    color = Color(0xFF4F545C)
                )
                Text(
                    text = peerLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color(0xFF3E4249)
                )
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF34383E)
                )
                Spacer(Modifier.padding(top = 8.dp))
                Text(
                    text = stringResource(R.string.local_api_peer_controller_standby_exit_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFF2B2E33)
                )
            }
        }
    }
}

private suspend fun peerHttpRequest(
    method: String,
    urlString: String,
    apiKey: String,
    body: String? = null
): Pair<Int, String> = withContext(Dispatchers.IO) {
    val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
        requestMethod = method
        connectTimeout = 5_000
        readTimeout = 8_000
        if (apiKey.isNotBlank()) {
            setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
        }
        if (body != null) {
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }
    }
    try {
        if (body != null) {
            connection.outputStream.use { out ->
                out.write(body.toByteArray(Charsets.UTF_8))
                out.flush()
            }
        }
        val code = connection.responseCode
        val stream = if (code in 200..399) connection.inputStream else connection.errorStream
        val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        code to text
    } finally {
        connection.disconnect()
    }
}
