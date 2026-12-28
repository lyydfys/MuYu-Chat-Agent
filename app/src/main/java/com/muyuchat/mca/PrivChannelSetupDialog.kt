package com.muyuchat.mca

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaDialog
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaTextField
import com.muyuchat.core.designsystem.McaTonal
import com.muyuchat.mca.priv.PrivChannelGuideText
import com.muyuchat.mca.priv.PrivChannelHints
import com.muyuchat.mca.priv.PrivChannelState
import com.muyuchat.mca.priv.adb.PrivAdbActivationState
import com.muyuchat.mca.priv.adb.PrivAdbPairingService

/**
 * Interactive configuration dialog for the privileged channel.
 *
 * Replaces the silent `startActivity(null)` path so users without an external privileged service
 * immediately see the built-in ADB setup command, can re-probe status in one tap, or invoke the
 * external service when it is actually installed/running.
 */
@Composable
internal fun PrivChannelSetupDialog(
    embeddedState: PrivChannelState,
    scriptPath: String?,
    packageName: String,
    privilegeReady: Boolean,
    externalBinderAlive: Boolean,
    externalAuthorized: Boolean,
    externalLaunchIntent: Intent?,
    hostActivity: Activity?,
    initialFeedback: String?,
    checking: Boolean,
    onRecheck: () -> Unit,
    onRequestExternal: () -> Unit,
    onLaunchExternalError: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val hint = remember(embeddedState) { PrivChannelHints.of(embeddedState) }
    val command = remember(packageName, scriptPath) {
        PrivChannelGuideText.commandFor(scriptPath, packageName)
    }
    var copied by remember(command) { mutableStateOf(false) }
    val activationState by PrivAdbPairingService.activationState.collectAsState()
    var manualPort by remember { mutableStateOf("") }
    var manualCode by remember { mutableStateOf("") }
    LaunchedEffect(activationState) {
        if (activationState is PrivAdbActivationState.PairingPortReady && manualPort.isBlank()) {
            manualPort = (activationState as PrivAdbActivationState.PairingPortReady).pairingPort.toString()
        }
        if (activationState is PrivAdbActivationState.Succeeded) {
            onRecheck()
        }
    }

    McaDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.agent_privilege_dialog_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (!initialFeedback.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = McaTonal.accentFill(
                            if (privilegeReady) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.error
                            }
                        )
                    ) {
                        Text(
                            text = initialFeedback,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (privilegeReady) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.error
                            }
                        )
                    }
                }

                Text(
                    text = stringResource(R.string.agent_privilege_dialog_builtin_title),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = when (hint.action) {
                        PrivChannelHints.Action.NONE ->
                            if (embeddedState == PrivChannelState.Probing) {
                                stringResource(R.string.priv_channel_probing)
                            } else {
                                stringResource(R.string.priv_channel_ready)
                            }
                        PrivChannelHints.Action.RUN_SCRIPT ->
                            stringResource(R.string.priv_channel_awaiting)
                        PrivChannelHints.Action.REPORT_ASSET_MISSING ->
                            stringResource(R.string.priv_channel_asset_missing)
                        PrivChannelHints.Action.RETRY_OR_CHECK ->
                            stringResource(R.string.priv_channel_failed, hint.reasonCode)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !privilegeReady) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        McaButton(
                            style = McaButtonStyle.Primary,
                            onClick = {
                                PrivAdbPairingService.startSearching(context)
                                openDeveloperOptions(context)
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(stringResource(R.string.priv_pair_button))
                        }
                        McaButton(
                            style = McaButtonStyle.Outlined,
                            onClick = { PrivAdbPairingService.quickStart(context) }
                        ) {
                            Text(stringResource(R.string.priv_quick))
                        }
                    }
                    ActivationStatusBanner(
                        state = activationState,
                        onCancel = { PrivAdbPairingService.stop(context) }
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        McaTextField(
                            value = manualPort,
                            onValueChange = { manualPort = it.filter { ch -> ch in '0'..'9' }.take(5) },
                            label = { Text(stringResource(R.string.priv_port)) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        McaTextField(
                            value = manualCode,
                            onValueChange = { manualCode = it.filter { ch -> ch in '0'..'9' }.take(6) },
                            label = { Text(stringResource(R.string.priv_code)) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    McaButton(
                        style = McaButtonStyle.Tonal,
                        enabled = (manualPort.toIntOrNull() ?: -1) in 1..65_535 && manualCode.length == 6,
                        onClick = {
                            val port = manualPort.toIntOrNull() ?: return@McaButton
                            PrivAdbPairingService.submitManualPairing(context, port, manualCode)
                            manualCode = ""
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.priv_submit))
                    }
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    border = androidx.compose.foundation.BorderStroke(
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

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    McaButton(
                        style = McaButtonStyle.Tonal,
                        onClick = {
                            val clipboard = context.getSystemService(ClipboardManager::class.java)
                            clipboard?.setPrimaryClip(
                                ClipData.newPlainText("MCA privileged channel", command)
                            )
                            copied = true
                        }
                    ) {
                        Text(
                            stringResource(
                                if (copied) R.string.priv_channel_copied else R.string.priv_channel_copy
                            )
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    McaButton(
                        style = McaButtonStyle.Outlined,
                        enabled = !checking,
                        onClick = onRecheck
                    ) {
                        Text(
                            stringResource(
                                if (checking) {
                                    R.string.agent_privilege_dialog_checking
                                } else {
                                    R.string.agent_privilege_dialog_recheck
                                }
                            )
                        )
                    }
                }

                HorizontalDivider(
                    thickness = McaHairline.Width,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                )

                Text(
                    text = stringResource(R.string.agent_privilege_dialog_external_title),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                when {
                    externalBinderAlive && !externalAuthorized && hostActivity != null -> {
                        McaButton(
                            style = McaButtonStyle.Outlined,
                            onClick = onRequestExternal
                        ) {
                            Text(stringResource(R.string.agent_privilege_dialog_external_authorize))
                        }
                    }
                    externalAuthorized && !privilegeReady -> {
                        Text(
                            text = stringResource(R.string.agent_privilege_dialog_external_stalled_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (externalLaunchIntent != null && hostActivity != null) {
                            Spacer(Modifier.height(2.dp))
                            McaButton(
                                style = McaButtonStyle.Text,
                                onClick = {
                                    runCatching { hostActivity.startActivity(externalLaunchIntent) }
                                        .onFailure {
                                            onLaunchExternalError(
                                                resources.getString(
                                                    R.string.agent_privilege_dialog_external_request_failed
                                                )
                                            )
                                        }
                                }
                            ) {
                                Text(stringResource(R.string.agent_privilege_dialog_external_open_app))
                            }
                        }
                    }
                    externalLaunchIntent != null && hostActivity != null -> {
                        McaButton(
                            style = McaButtonStyle.Outlined,
                            onClick = {
                                runCatching { hostActivity.startActivity(externalLaunchIntent) }
                                    .onFailure {
                                        onLaunchExternalError(
                                            resources.getString(
                                                R.string.agent_privilege_dialog_external_request_failed
                                            )
                                        )
                                    }
                            }
                        ) {
                            Text(stringResource(R.string.agent_privilege_dialog_external_open_app))
                        }
                    }
                    else -> {
                        Text(
                            text = stringResource(R.string.agent_privilege_dialog_external_absent),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        },
        confirmButton = {
            McaButton(style = McaButtonStyle.Text, onClick = onDismiss) {
                Text(stringResource(R.string.agent_privilege_dialog_close))
            }
        }
    )
}
