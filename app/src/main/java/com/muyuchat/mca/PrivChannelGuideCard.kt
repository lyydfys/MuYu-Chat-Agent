package com.muyuchat.mca

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.muyuchat.core.designsystem.LocalMcaSoftGlassTheme
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaShape
import com.muyuchat.core.designsystem.McaSoftGlassTier
import com.muyuchat.core.designsystem.McaTonal
import com.muyuchat.core.designsystem.mcaSoftGlass
import com.muyuchat.mca.priv.McaPrivilegedChannelAccess
import com.muyuchat.mca.priv.PrivChannelGuideText
import com.muyuchat.mca.priv.PrivChannelHints
import com.muyuchat.mca.priv.PrivChannelState
import com.muyuchat.mca.priv.adb.PrivAdbActivationState
import com.muyuchat.mca.priv.adb.PrivAdbPairingService
import com.muyuchat.mca.priv.adb.PrivAdbWirelessClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 「内置特权通道」引导卡。
 *
 * 支持三种机内激活路径：
 * 1. Android 11+ 机内无线调试配对与启动（通知栏输入 6 位配对码，免电脑、免装外部 App）；
 * 2. 已配对后一键直连重拉（设备重启后无需重新配对）；
 * 3. Root 一键静默启动（检测到 `su` 时显示）与电脑 ADB 命令兜底。
 */
@Composable
internal fun PrivChannelGuideCard(
    state: PrivChannelState,
    packageName: String,
    /** 实际落盘的脚本路径；为 null 时退回按包名推算的规范路径。 */
    scriptPath: String? = null,
    onActivated: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val scope = rememberCoroutineScope()
    val hint = remember(state) { PrivChannelHints.of(state) }
    var copied by remember(state) { mutableStateOf(false) }
    var showAdbCommand by remember { mutableStateOf(false) }
    var rootStarting by remember { mutableStateOf(false) }
    var rootFeedback by remember { mutableStateOf<String?>(null) }
    val hasRoot = remember { PrivAdbWirelessClient.hasSuBinary() }
    val supportsWirelessAdb = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
    val activationState by PrivAdbPairingService.activationState.collectAsState()
    val command = remember(packageName, scriptPath) {
        PrivChannelGuideText.commandFor(scriptPath, packageName)
    }

    LaunchedEffect(activationState) {
        if (activationState is PrivAdbActivationState.Succeeded) {
            onActivated()
        }
    }

    fun startWirelessActivation() {
        PrivAdbPairingService.startSearching(context)
        openDeveloperOptions(context)
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        // 无论是否授权通知，都启动 mDNS 搜索并跳转开发者选项；未授权时用户仍可在弹窗手动填码。
        startWirelessActivation()
    }

    val softGlass = LocalMcaSoftGlassTheme.current
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .mcaSoftGlass(McaShape.Card, McaSoftGlassTier.Regular, sampleBackdrop = false),
        shape = McaShape.Card,
        color = if (softGlass) MaterialTheme.colorScheme.surface else McaTonal.fill(),
        border = BorderStroke(
            McaHairline.Width,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (softGlass) 0.34f else 0.6f)
        )
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Text(
                text = stringResource(R.string.priv_channel_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = when (hint.action) {
                    PrivChannelHints.Action.NONE ->
                        if (state == PrivChannelState.Probing) {
                            stringResource(R.string.priv_channel_probing)
                        } else {
                            stringResource(R.string.priv_channel_ready)
                        }
                    PrivChannelHints.Action.RUN_SCRIPT -> stringResource(R.string.priv_channel_awaiting)
                    PrivChannelHints.Action.REPORT_ASSET_MISSING ->
                        stringResource(R.string.priv_channel_asset_missing)
                    PrivChannelHints.Action.RETRY_OR_CHECK ->
                        stringResource(R.string.priv_channel_failed, hint.reasonCode)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (hint.action == PrivChannelHints.Action.RUN_SCRIPT) {
                if (supportsWirelessAdb) {
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val busy = activationState is PrivAdbActivationState.Pairing ||
                            activationState is PrivAdbActivationState.StartingServer
                        McaButton(
                            style = McaButtonStyle.Primary,
                            enabled = !busy,
                            onClick = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                    ContextCompat.checkSelfPermission(
                                        context,
                                        Manifest.permission.POST_NOTIFICATIONS
                                    ) != PackageManager.PERMISSION_GRANTED
                                ) {
                                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                } else {
                                    startWirelessActivation()
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(stringResource(R.string.priv_pair_action))
                        }
                        McaButton(
                            style = McaButtonStyle.Outlined,
                            enabled = !busy,
                            onClick = { PrivAdbPairingService.quickStart(context) }
                        ) {
                            Text(stringResource(R.string.priv_quick))
                        }
                    }
                    ActivationStatusBanner(
                        state = activationState,
                        onCancel = { PrivAdbPairingService.stop(context) }
                    )
                }

                if (hasRoot) {
                    Spacer(Modifier.height(8.dp))
                    McaButton(
                        style = McaButtonStyle.Tonal,
                        enabled = !rootStarting,
                        onClick = {
                            rootStarting = true
                            rootFeedback = null
                            scope.launch {
                                val ok = try {
                                    withContext(Dispatchers.IO) {
                                        McaPrivilegedChannelAccess.prepare(context)
                                        val script = McaPrivilegedChannelAccess.startScriptPath(context)
                                        if (script.isNullOrBlank() || !PrivAdbWirelessClient.tryStartViaRoot(script)) {
                                            return@withContext false
                                        }
                                        delay(450L)
                                        McaPrivilegedChannelAccess.state(context) == PrivChannelState.Ready
                                    }
                                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    false
                                } finally {
                                    rootStarting = false
                                }
                                if (ok) {
                                    rootFeedback = resources.getString(R.string.priv_root_ok)
                                    onActivated()
                                } else {
                                    rootFeedback = resources.getString(R.string.priv_root_failed)
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (rootStarting) stringResource(R.string.priv_root_wait) else stringResource(R.string.priv_root_start))
                    }
                    rootFeedback?.let { fb ->
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = fb,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    McaButton(
                        style = McaButtonStyle.Text,
                        onClick = { showAdbCommand = !showAdbCommand }
                    ) {
                        Text(if (showAdbCommand) stringResource(R.string.priv_collapse) else stringResource(R.string.priv_fallback))
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.priv_channel_why),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                }

                if (showAdbCommand || !supportsWirelessAdb) {
                    Spacer(Modifier.height(6.dp))
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        border = BorderStroke(
                            McaHairline.Width,
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.40f)
                        )
                    ) {
                        Text(
                            text = command,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    McaButton(
                        style = McaButtonStyle.Text,
                        onClick = {
                            val clipboard = context.getSystemService(ClipboardManager::class.java)
                            clipboard?.setPrimaryClip(
                                ClipData.newPlainText("MCA privileged channel", command)
                            )
                            copied = true
                        }
                    ) {
                        Text(stringResource(if (copied) R.string.priv_channel_copied else R.string.priv_channel_copy))
                    }
                }
            }
        }
    }
}

@Composable
internal fun ActivationStatusBanner(
    state: PrivAdbActivationState,
    onCancel: () -> Unit
) {
    if (state is PrivAdbActivationState.Idle) return
    val isError = state is PrivAdbActivationState.Failed
    val isSuccess = state is PrivAdbActivationState.Succeeded
    val message = when (state) {
        PrivAdbActivationState.Idle -> return
        is PrivAdbActivationState.Searching ->
            stringResource(R.string.priv_searching)
        is PrivAdbActivationState.PairingPortReady ->
            stringResource(R.string.priv_found, state.pairingPort)
        PrivAdbActivationState.Pairing -> stringResource(R.string.priv_pairing)
        PrivAdbActivationState.StartingServer -> stringResource(R.string.priv_starting)
        PrivAdbActivationState.Succeeded -> stringResource(R.string.priv_ready)
        is PrivAdbActivationState.Failed -> state.message
    }
    Spacer(Modifier.height(8.dp))
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = when {
            isError -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f)
            isSuccess -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
            else -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)
        }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = message,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = when {
                    isError -> MaterialTheme.colorScheme.onErrorContainer
                    isSuccess -> MaterialTheme.colorScheme.onPrimaryContainer
                    else -> MaterialTheme.colorScheme.onSecondaryContainer
                }
            )
            if (state is PrivAdbActivationState.Searching || state is PrivAdbActivationState.PairingPortReady) {
                McaButton(style = McaButtonStyle.Text, onClick = onCancel) {
                    Text(stringResource(R.string.priv_cancel))
                }
            }
        }
    }
}

internal fun openDeveloperOptions(context: Context) {
    val devIntent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    val launched = runCatching { context.startActivity(devIntent) }.isSuccess
    if (!launched) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}
