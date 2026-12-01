package com.muyuchat.feature.dsh.workspace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.feature.dsh.workspace.DshConsoleRow
import com.muyuchat.feature.dsh.workspace.DshConsoleTone
import com.muyuchat.feature.dsh.workspace.R
import com.muyuchat.feature.dsh.workspace.container.AndroidDshContainerAssets
import com.muyuchat.feature.dsh.workspace.container.DshContainerHost
import com.muyuchat.feature.dsh.workspace.container.DshContainerInstallUi
import com.muyuchat.feature.dsh.workspace.container.DshContainerInstaller
import com.muyuchat.feature.dsh.workspace.container.DshContainerLayout
import com.muyuchat.feature.dsh.workspace.container.DshContainerProcessRunnerBridge
import com.muyuchat.feature.dsh.workspace.container.DshContainerProbeRun
import com.muyuchat.feature.dsh.workspace.container.DshContainerProbeState
import com.muyuchat.feature.dsh.workspace.container.DshContainerState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * "免 root 容器（proot）" block of the read-only DSH console.
 *
 * The runtime itself (proot + an Ubuntu base rootfs) ships with the release as offline assets,
 * staged outside Git by `scripts/dsh/stage-container.ps1`; this block installs those packaged
 * bytes and reports exactly which step failed when it cannot. It never downloads anything, never
 * accepts a command from the user, and never treats Termux or a SAF tree as a dependency.
 */
@Composable
fun DshContainerSection(modifier: Modifier = Modifier) {
    val context = LocalContext.current.applicationContext
    // One process-level host: the console and any future caller must agree on the same verdict.
    val host = remember(context) { DshContainerHost.of(context) }
    var state by remember(host) { mutableStateOf<DshContainerState?>(null) }
    var probeRun by remember(host) { mutableStateOf<DshContainerProbeRun?>(null) }
    var busy by remember(host) { mutableStateOf(false) }
    // Progress and the job itself belong to the process-level host: a recomposition or a tab
    // switch must not cancel a running install or reset what the user is watching.
    val install by host.installState.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    LaunchedEffect(host) {
        busy = true
        state = host.snapshot()
        busy = false
    }

    DshContainerSectionContent(
        state = state,
        probeRun = probeRun,
        busy = busy,
        install = install,
        onRefresh = {
            scope.launch {
                busy = true
                probeRun = null
                state = host.snapshot()
                busy = false
            }
        },
        onRunProbe = {
            scope.launch {
                busy = true
                probeRun = host.runProbe()
                busy = false
            }
        },
        onInstall = {
            host.installScope.launch {
                host.installState.value = DshContainerInstallUi.installing()
                val layout = DshContainerLayout.forApp(
                    filesDir = context.filesDir.absolutePath,
                    nativeLibraryDir = context.applicationInfo.nativeLibraryDir
                )
                val assets = AndroidDshContainerAssets(context.assets)
                val runner = DshContainerProcessRunnerBridge(
                    extraLibraryDirectory = layout.libraryDir,
                    // The installer's probe is a real proot run, so it needs the same loader and
                    // scratch directory the host uses; otherwise step 6 would fail where the
                    // runtime would have succeeded.
                    prootLoaderPath = "${layout.nativeLibraryDir}/" +
                        DshContainerLayout.PACKAGED_PROOT_LOADER_NAME,
                    prootTmpDirectory = "${layout.containerDir}/tmp"
                )
                val result = withContext(Dispatchers.IO) {
                    DshContainerInstaller.install(assets, layout, runner::invoke) { event ->
                        // Events are emitted sequentially from this single IO coroutine, so a
                        // read-modify-write on the flow cannot interleave.
                        host.installState.value = host.installState.value.reduce(event)
                    }
                }
                host.installState.value = host.installState.value.finished(result)
                state = host.snapshot()
            }
        },
        modifier = modifier
    )
}

/** Stateless body of the block; the host owns every fact this row set renders. */
@Composable
internal fun DshContainerSectionContent(
    state: DshContainerState?,
    probeRun: DshContainerProbeRun?,
    busy: Boolean,
    install: DshContainerInstallUi,
    onRefresh: () -> Unit,
    onRunProbe: () -> Unit,
    onInstall: () -> Unit,
    modifier: Modifier = Modifier
) {
    val probe = state?.probe
    // Copy is resolved here because only a composable scope may call stringResource; the row
    // constructors and button slots below only capture the resulting values.
    val sectionTitle = stringResource(R.string.dsh_container_section_title)
    val sectionDescription = stringResource(R.string.dsh_container_section_description)
    val statusRowLabel = stringResource(R.string.dsh_container_section_row_status)
    val probingLabel = stringResource(R.string.dsh_container_section_status_probing)
    val reasonRowLabel = stringResource(R.string.dsh_container_section_row_reason)
    val refreshLabel = stringResource(R.string.dsh_container_section_action_refresh)
    val reinstallLabel = stringResource(R.string.dsh_container_section_action_reinstall)
    val installLabel = stringResource(R.string.dsh_container_section_action_install)
    val runProbeLabel = stringResource(R.string.dsh_container_section_action_run_probe)
    val pipelineNote = stringResource(R.string.dsh_container_section_pipeline_note)
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(DshConsoleMetrics.groupSpacing)
    ) {
        Text(
            text = sectionTitle,
            // A block heading owns everything below it, so it outranks the row titles inside the card.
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
        DshConsoleGroup(title = null) {
            Column(
                modifier = Modifier.padding(
                    horizontal = DshConsoleMetrics.inset,
                    vertical = DshConsoleMetrics.rowVertical
                ),
                verticalArrangement = Arrangement.spacedBy(DshConsoleMetrics.groupHeaderSpacing)
            ) {
                DshConsoleTile(
                    title = statusRowLabel,
                    value = when {
                        probe == null -> probingLabel
                        else -> dshContainerStatusLabel(probe.state)
                    },
                    valueTone = (if (probe == null) DshConsoleTone.NEUTRAL else dshContainerTone(probe.state))
                        .toValueTone()
                )
                if (probe != null) {
                    // Separators, like every card the console draws itself: without them the four rows read as one
                    // block of text on a wide screen.
                    DshConsoleRowSeparator()
                    DshConsoleTile(title = reasonRowLabel, value = probe.reason)
                    Text(
                        text = probe.detail,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    state?.spec?.let { spec ->
                        DshConsoleRowSeparator()
                        DshConsoleTile(title = "proot", value = spec.prootPath)
                        DshConsoleRowSeparator()
                        DshConsoleTile(title = "rootfs", value = spec.rootfsPath)
                    }
                }
        if (install.running || install.lines.isNotEmpty()) {
            DshContainerInstallRows(install)
        }
        probeRun?.let { run -> DshContainerProbeRunRows(run) }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            McaButton(
                style = McaButtonStyle.Outlined,
                enabled = !busy && !install.running,
                onClick = onRefresh
            ) {
                Text(refreshLabel)
            }
            McaButton(
                style = McaButtonStyle.Primary,
                enabled = !busy && !install.running,
                loading = install.running,
                onClick = onInstall
            ) {
                Text(if (install.done) reinstallLabel else installLabel)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            McaButton(
                style = McaButtonStyle.Outlined,
                enabled = !busy && !install.running && probe?.state == DshContainerProbeState.SUPPORTED,
                onClick = onRunProbe
            ) {
                Text(runProbeLabel)
            }
        }
                Text(
                    text = pipelineNote,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** Six-step progress of the install pipeline: one row per step that has something to say. */
@Composable
private fun DshContainerInstallRows(install: DshContainerInstallUi) {
    if (install.running) {
        LinearProgressIndicator(
            progress = { install.fraction ?: 0f },
            modifier = Modifier.fillMaxWidth()
        )
    }
    install.lines.takeLast(6).forEach { line ->
        Text(
            text = line.text,
            style = MaterialTheme.typography.labelSmall,
            color = when (line.tone) {
                DshConsoleTone.NEGATIVE -> MaterialTheme.colorScheme.error
                DshConsoleTone.POSITIVE -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
    }
}

/** Outcome rows of the fixed probe; a failure stays visible instead of looking like a fresh state. */
@Composable
private fun DshContainerProbeRunRows(run: DshContainerProbeRun) {
    val notRunLabel = stringResource(R.string.dsh_container_section_probe_not_run)
    val resultLabel = stringResource(R.string.dsh_container_section_probe_result)
    val succeededText = stringResource(R.string.dsh_container_section_probe_succeeded)
    val timeoutText = stringResource(R.string.dsh_container_section_probe_timeout)
    when (run) {
        is DshContainerProbeRun.NotRunnable -> DshConsoleRowView(
            DshConsoleRow(
                label = notRunLabel,
                value = run.detail,
                tone = DshConsoleTone.WARNING
            )
        )

        is DshContainerProbeRun.Finished -> {
            val exitCode = run.exitCode
            DshConsoleRowView(
                DshConsoleRow(
                    label = resultLabel,
                    value = when {
                        run.succeeded -> succeededText
                        run.timedOut -> timeoutText
                        exitCode != null -> stringResource(
                            R.string.dsh_container_section_probe_exit_code,
                            exitCode
                        )
                        else -> run.failure.orEmpty()
                    },
                    tone = if (run.succeeded) DshConsoleTone.POSITIVE else DshConsoleTone.NEGATIVE
                )
            )
            run.output.trim().takeIf { it.isNotEmpty() }?.let { output ->
                Text(
                    text = output,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/**
 * Locale-aware verdict copy for the probe rows. Composable because a plain function has no access to
 * Android resources; the tone mapping below stays pure since it maps to a non-text value.
 */
@Composable
internal fun dshContainerStatusLabel(state: DshContainerProbeState): String = stringResource(
    when (state) {
        DshContainerProbeState.SUPPORTED -> R.string.dsh_container_section_status_supported
        DshContainerProbeState.MISSING_PROOT -> R.string.dsh_container_section_status_missing_proot
        DshContainerProbeState.MISSING_ROOTFS -> R.string.dsh_container_section_status_missing_rootfs
        DshContainerProbeState.NOT_PERMITTED -> R.string.dsh_container_section_status_not_permitted
    }
)

private fun dshContainerTone(state: DshContainerProbeState): DshConsoleTone = when (state) {
    DshContainerProbeState.SUPPORTED -> DshConsoleTone.POSITIVE
    DshContainerProbeState.NOT_PERMITTED -> DshConsoleTone.WARNING
    DshContainerProbeState.MISSING_PROOT,
    DshContainerProbeState.MISSING_ROOTFS -> DshConsoleTone.NEUTRAL
}
