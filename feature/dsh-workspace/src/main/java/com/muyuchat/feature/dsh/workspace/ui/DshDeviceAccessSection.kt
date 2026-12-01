package com.muyuchat.feature.dsh.workspace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaDialog
import com.muyuchat.core.designsystem.McaTextField
import com.muyuchat.feature.dsh.workspace.DshConsoleRow
import com.muyuchat.feature.dsh.workspace.DshConsoleTone
import com.muyuchat.feature.dsh.workspace.R
import com.muyuchat.feature.dsh.workspace.device.DshAdbAutoConnectPolicy
import com.muyuchat.feature.dsh.workspace.device.DshAdbProvisioningStepResult
import com.muyuchat.feature.dsh.workspace.device.DshDeviceChannelHost
import com.muyuchat.feature.dsh.workspace.device.DshDeviceChannelKind
import com.muyuchat.feature.dsh.workspace.device.DshDeviceChannelStatus
import com.muyuchat.feature.dsh.workspace.device.DshDeviceCommandFailure

/**
 * "设备权限" block of the read-only DSH console.
 *
 * An additive block inside the existing console column: it adds no destination, no tab and no
 * change to the surrounding layout. It renders what the two device channels really report and
 * offers exactly these intents — probe root, connect/disconnect ADB, refresh the ADB status,
 * toggle auto-reconnect and run the one-tap root provisioning behind a confirmation dialog.
 *
 * Entering the block deliberately does **not** run `su`, open a socket or provision anything: every
 * privileged action needs an explicit tap (provisioning additionally needs the confirmation dialog).
 */
@Composable
fun DshDeviceAccessSection(modifier: Modifier = Modifier) {
    val context = LocalContext.current.applicationContext
    // One process-level host owns the RSA identity, the ADB transport and the endpoint memory, so the
    // console and the agent `/shell` path drive the same session.
    val host = remember(context) { DshDeviceChannelHost.of(context) }
    val factory = remember(host) { DshDeviceAccessViewModel.factory(host) }
    val viewModel: DshDeviceAccessViewModel = viewModel(
        key = "dsh-device-access",
        factory = factory
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) { viewModel.start() }
    DshDeviceAccessSectionContent(
        state = state,
        onProbeRoot = viewModel::probeRoot,
        onProbeAdb = viewModel::probeAdb,
        onConnectAdb = viewModel::connectAdb,
        onDisconnectAdb = viewModel::disconnectAdb,
        onSetAutoReconnect = viewModel::setAutoReconnect,
        onProvisionAdb = viewModel::provisionAdb,
        onAdbEndpointChange = viewModel::updateAdbEndpoint,
        onSetPairingEnabled = viewModel::setPairingEnabled,
        onTogglePairingSection = viewModel::togglePairingSection,
        onPairingEndpointChange = viewModel::updatePairingEndpoint,
        onPairingCodeChange = viewModel::updatePairingCode,
        onStartPairing = viewModel::startPairing,
        onCancelPairing = viewModel::cancelPairing,
        modifier = modifier
    )
}

/** Stateless body of the block; the Route/ViewModel owns the channel objects. */
@Composable
internal fun DshDeviceAccessSectionContent(
    state: DshDeviceAccessUiState,
    onProbeRoot: () -> Unit,
    onProbeAdb: () -> Unit,
    onConnectAdb: () -> Unit,
    onDisconnectAdb: () -> Unit,
    onSetAutoReconnect: (Boolean) -> Unit,
    onProvisionAdb: () -> Unit,
    onAdbEndpointChange: (String) -> Unit,
    onSetPairingEnabled: (Boolean) -> Unit = {},
    onTogglePairingSection: () -> Unit = {},
    onPairingEndpointChange: (String) -> Unit = {},
    onPairingCodeChange: (String) -> Unit = {},
    onStartPairing: () -> Unit = {},
    onCancelPairing: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var showProvisionConfirm by remember { mutableStateOf(false) }
    val rootReady = state.root.status == DshDeviceChannelStatus.READY
    val provisioningRunning = state.provisioning?.running == true

    // Copy is resolved here because only a composable scope may call stringResource; the lambdas
    // below (dialog slots, trailing ColumnScope content) only capture the resulting values.
    val sectionTitle = stringResource(R.string.dsh_device_access_section_title)
    val sectionDescription = stringResource(R.string.dsh_device_access_section_description)
    val rootChannelTitle = stringResource(R.string.dsh_device_access_section_root_channel_title)
    val probeRootLabel = stringResource(R.string.dsh_device_access_section_probe_root)
    val adbChannelTitle = stringResource(R.string.dsh_device_access_section_adb_channel_title)
    val adbEndpointLabel = stringResource(R.string.dsh_device_access_section_adb_endpoint_label)
    val connectAdbLabel = stringResource(R.string.dsh_device_access_section_connect_adb)
    val refreshStatusLabel = stringResource(R.string.dsh_device_access_section_refresh_status)
    val disconnectLabel = stringResource(R.string.dsh_device_access_section_disconnect)
    val provisionViaRootLabel = stringResource(R.string.dsh_device_access_section_provision_via_root)
    val provisionNeedsRootText =
        stringResource(R.string.dsh_device_access_section_provision_requires_root)
    val autoReconnectText = stringResource(
        R.string.dsh_device_access_section_auto_reconnect,
        DshAdbAutoConnectPolicy.MAX_ATTEMPTS
    )
    val readOnlyDiagnosticsText =
        stringResource(R.string.dsh_device_access_section_read_only_diagnostics)
    val provisionDialogTitle =
        stringResource(R.string.dsh_device_access_section_provision_dialog_title)
    val provisionDialogBody =
        stringResource(R.string.dsh_device_access_section_provision_dialog_body)
    val provisionDialogSteps =
        stringResource(R.string.dsh_device_access_section_provision_dialog_steps)
    val confirmProvisionLabel =
        stringResource(R.string.dsh_device_access_section_confirm_provision)
    val cancelConfirmedLabel = stringResource(R.string.dsh_device_access_section_cancel)

    Column(
        modifier = modifier.fillMaxWidth(),
        // groupSpacing, matching the console's own rhythm; the channel cards own the side inset themselves.
        verticalArrangement = Arrangement.spacedBy(DshConsoleMetrics.groupSpacing)
    ) {
        Text(
            text = sectionTitle,
            // A block heading owns everything below it, so it outranks the channel headings inside it.
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = DshConsoleMetrics.groupHorizontal)
        )
        Text(
            text = sectionDescription,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = DshConsoleMetrics.groupHorizontal)
        )
        DshDeviceChannelBlock(
            title = rootChannelTitle,
            view = state.root
        ) {
            DshDeviceActionButton(
                label = probeRootLabel,
                busy = state.busy == DshDeviceChannelKind.ROOT && !provisioningRunning,
                enabled = state.busy == null,
                onClick = onProbeRoot,
                modifier = Modifier.fillMaxWidth()
            )
        }
        DshDeviceChannelBlock(
            title = adbChannelTitle,
            view = state.adb
        ) {
            val endpointError = state.adbEndpointError
            McaTextField(
                value = state.adbEndpoint,
                onValueChange = onAdbEndpointChange,
                label = { Text(adbEndpointLabel) },
                singleLine = true,
                isError = endpointError != null,
                modifier = Modifier.fillMaxWidth()
            )
            if (endpointError != null) {
                Text(
                    text = endpointError,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DshDeviceActionButton(
                    label = connectAdbLabel,
                    busy = state.busy == DshDeviceChannelKind.ADB && state.retryNote == null,
                    enabled = state.busy == null,
                    onClick = onConnectAdb,
                    modifier = Modifier.weight(1f)
                )
                DshDeviceActionButton(
                    label = refreshStatusLabel,
                    busy = false,
                    enabled = state.busy == null,
                    onClick = onProbeAdb,
                    modifier = Modifier.weight(1f)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DshDeviceActionButton(
                    label = disconnectLabel,
                    busy = false,
                    enabled = state.busy == null,
                    onClick = onDisconnectAdb,
                    modifier = Modifier.weight(1f)
                )
                // The root-based one-tap path: enabled only with proven root, never a blind attempt.
                DshDeviceActionButton(
                    label = provisionViaRootLabel,
                    busy = provisioningRunning,
                    enabled = state.busy == null && rootReady,
                    onClick = { showProvisionConfirm = true },
                    modifier = Modifier.weight(1.6f)
                )
            }
            if (!rootReady) {
                Text(
                    text = provisionNeedsRootText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Switch(
                    checked = state.autoConnect.enabled,
                    onCheckedChange = onSetAutoReconnect,
                    enabled = state.busy == null
                )
                Text(
                    text = autoReconnectText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            state.retryNote?.let { note ->
                Text(
                    text = note,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }
            DshAdbPairingControls(
                state = state,
                onSetPairingEnabled = onSetPairingEnabled,
                onTogglePairingSection = onTogglePairingSection,
                onPairingEndpointChange = onPairingEndpointChange,
                onPairingCodeChange = onPairingCodeChange,
                onStartPairing = onStartPairing,
                onCancelPairing = onCancelPairing
            )
        }
        state.provisioning?.let { provisioning ->
            DshAdbProvisioningResult(provisioning)
        }
        Text(
            text = readOnlyDiagnosticsText,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    if (showProvisionConfirm) {
        McaDialog(
            onDismissRequest = { showProvisionConfirm = false },
            title = { Text(provisionDialogTitle) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        provisionDialogBody,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        provisionDialogSteps,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                McaButton(
                    style = McaButtonStyle.Primary,
                    onClick = {
                        showProvisionConfirm = false
                        onProvisionAdb()
                    }
                ) {
                    Text(confirmProvisionLabel)
                }
            },
            dismissButton = {
                McaButton(style = McaButtonStyle.Text, onClick = { showProvisionConfirm = false }) {
                    Text(cancelConfirmedLabel)
                }
            }
        )
    }
}

/** Step-by-step rendering of the last provisioning run, including what to do after a failure. */
@Composable
private fun DshAdbProvisioningResult(provisioning: DshAdbProvisioningUiState) {
    val title = when {
        provisioning.running ->
            stringResource(R.string.dsh_device_access_section_provisioning_running)

        provisioning.connected ->
            stringResource(R.string.dsh_device_access_section_provisioning_succeeded)

        else -> stringResource(R.string.dsh_device_access_section_provisioning_incomplete)
    }
    val titleTone = when {
        provisioning.running -> MaterialTheme.colorScheme.onSurfaceVariant
        provisioning.connected -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.error
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = titleTone
        )
        provisioning.steps.forEach { step -> DshAdbProvisioningStepRow(step) }
        val failure = provisioning.failure
        if (!provisioning.running && failure != null) {
            Text(
                text = stringResource(
                    R.string.dsh_device_access_section_next_step,
                    dshAdbProvisioningNextStepHint(failure)
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun DshAdbProvisioningStepRow(step: DshAdbProvisioningStepResult) {
    DshConsoleRowView(
        DshConsoleRow(
            label = step.step.label,
            value = step.detail,
            tone = if (step.succeeded) DshConsoleTone.POSITIVE else DshConsoleTone.NEGATIVE
        )
    )
}

/**
 * What the user can do after a failed provisioning step.
 *
 * Composable because the advice is locale-aware copy and a plain function has no access to Android
 * resources; every branch resolves exactly one `advice_*` string, so the advice stays a single data
 * table and is never invented ad hoc in the layout. Only composable callers may use it.
 */
@Composable
fun dshAdbProvisioningNextStepHint(failure: DshDeviceCommandFailure): String = stringResource(
    when (failure) {
        DshDeviceCommandFailure.SELINUX_DENIED ->
            R.string.dsh_device_access_section_advice_selinux_denied

        DshDeviceCommandFailure.NOT_GRANTED ->
            R.string.dsh_device_access_section_advice_not_granted

        DshDeviceCommandFailure.TIMEOUT ->
            R.string.dsh_device_access_section_advice_timeout

        DshDeviceCommandFailure.POLICY_BLOCKED ->
            R.string.dsh_device_access_section_advice_policy_blocked

        DshDeviceCommandFailure.PAIRING_REQUIRED ->
            R.string.dsh_device_access_section_advice_pairing_required

        DshDeviceCommandFailure.CONNECT_FAILED ->
            R.string.dsh_device_access_section_advice_connect_failed

        DshDeviceCommandFailure.HANDSHAKE_FAILED ->
            R.string.dsh_device_access_section_advice_handshake_failed

        DshDeviceCommandFailure.PROTOCOL_ERROR ->
            R.string.dsh_device_access_section_advice_protocol_error

        DshDeviceCommandFailure.OUTPUT_LIMIT ->
            R.string.dsh_device_access_section_advice_output_limit

        DshDeviceCommandFailure.NOT_INTEGRATED ->
            R.string.dsh_device_access_section_advice_not_integrated

        DshDeviceCommandFailure.EXEC_FAILED ->
            R.string.dsh_device_access_section_advice_exec_failed
    }
)

/**
 * Experimental wireless pairing: opt-in, collapsed by default, honest about what is unverified.
 *
 * The switch is the gate. While it is off this only explains how to enable it; the channel rejects any
 * attempt without opening a socket. The warning is deliberately loud because the four wire-format
 * assumptions have not been confirmed against a real adbd yet, so failures are expected.
 */
@Composable
private fun DshAdbPairingControls(
    state: DshDeviceAccessUiState,
    onSetPairingEnabled: (Boolean) -> Unit,
    onTogglePairingSection: () -> Unit,
    onPairingEndpointChange: (String) -> Unit,
    onPairingCodeChange: (String) -> Unit,
    onStartPairing: () -> Unit,
    onCancelPairing: () -> Unit
) {
    val allowPairingLabel = stringResource(R.string.dsh_device_access_section_allow_experimental_pairing)
    val pairingNeedsSwitchText =
        stringResource(R.string.dsh_device_access_section_pairing_needs_switch)
    val pairingExpandLabel = stringResource(R.string.dsh_device_access_section_pairing_expand)
    val pairingCollapseLabel = stringResource(R.string.dsh_device_access_section_pairing_collapse)
    val pairingWarningText = stringResource(R.string.dsh_device_access_section_pairing_warning)
    val pairingEndpointLabel =
        stringResource(R.string.dsh_device_access_section_pairing_endpoint_label)
    val pairingCodeLabel = stringResource(R.string.dsh_device_access_section_pairing_code_label)
    val startPairingLabel = stringResource(R.string.dsh_device_access_section_start_pairing)
    val cancelPairingLabel = stringResource(R.string.dsh_device_access_section_cancel)

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            com.muyuchat.core.designsystem.McaSwitch(
                checked = state.pairingEnabled,
                onCheckedChange = onSetPairingEnabled,
                enabled = state.busy == null && !state.pairingBusy,
                contentDescription = allowPairingLabel
            )
            Text(
                text = allowPairingLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (!state.pairingEnabled) {
            Text(
                text = pairingNeedsSwitchText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            return@Column
        }
        McaButton(
            style = McaButtonStyle.Text,
            onClick = onTogglePairingSection,
            enabled = !state.pairingBusy
        ) {
            Text(if (state.pairingExpanded) pairingCollapseLabel else pairingExpandLabel)
        }
        if (!state.pairingExpanded) return@Column

        Text(
            text = pairingWarningText,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.error
        )
        McaTextField(
            value = state.pairingEndpoint,
            onValueChange = onPairingEndpointChange,
            label = { Text(pairingEndpointLabel) },
            singleLine = true,
            enabled = !state.pairingBusy,
            textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
            modifier = Modifier.fillMaxWidth()
        )
        McaTextField(
            value = state.pairingCode,
            onValueChange = onPairingCodeChange,
            label = { Text(pairingCodeLabel) },
            singleLine = true,
            enabled = !state.pairingBusy,
            textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DshDeviceActionButton(
                label = startPairingLabel,
                busy = state.pairingBusy,
                enabled = !state.pairingBusy,
                onClick = onStartPairing,
                modifier = Modifier.weight(1f)
            )
            if (state.pairingBusy) {
                DshDeviceActionButton(
                    label = cancelPairingLabel,
                    busy = false,
                    enabled = true,
                    onClick = onCancelPairing,
                    modifier = Modifier.weight(1f)
                )
            }
        }
        state.pairingResult?.let { line ->
            Text(
                text = line,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
        state.pairingFailure?.let { line ->
            Text(
                text = line,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error
            )
        }
    }
}

@Composable
private fun DshDeviceChannelBlock(
    title: String,
    view: DshDeviceChannelView,
    actions: @Composable ColumnScope.() -> Unit
) {
    val statusRowLabel = stringResource(R.string.dsh_device_access_section_row_status)
    val lastResultRowLabel = stringResource(R.string.dsh_device_access_section_row_last_result)
    DshConsoleGroup(title = title) {
        DshConsoleTile(
            title = statusRowLabel,
            // Unprobed channels are labelled "未探测" (and stay neutral) by the projection.
            value = view.statusLabel,
            valueTone = view.tone.toValueTone()
        )
        DshConsoleRowSeparator()
        DshConsoleTile(title = lastResultRowLabel, value = view.resultSummary)
        Text(
            text = view.grantHint,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(
                horizontal = DshConsoleMetrics.inset,
                vertical = DshConsoleMetrics.rowVertical
            )
        )
        Column(
            modifier = Modifier.padding(
                start = DshConsoleMetrics.inset,
                end = DshConsoleMetrics.inset,
                bottom = DshConsoleMetrics.groupVertical
            )
        ) {
            actions()
        }
    }
}

@Composable
private fun DshDeviceActionButton(
    label: String,
    busy: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    McaButton(
        style = McaButtonStyle.Outlined,
        onClick = onClick,
        enabled = enabled,
        loading = busy,
        modifier = modifier
    ) {
        Text(label)
    }
}
