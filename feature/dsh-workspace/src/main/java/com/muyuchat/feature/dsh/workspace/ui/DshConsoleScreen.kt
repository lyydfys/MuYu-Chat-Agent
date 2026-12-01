package com.muyuchat.feature.dsh.workspace.ui

import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.*

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import com.muyuchat.core.dsh.contract.DshRuntimePhase
import com.muyuchat.core.dsh.contract.console.DshConsoleRuntimeProjection
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.muyuchat.core.dsh.contract.capability.DshCapability
import com.muyuchat.core.dsh.contract.console.DshConsoleIntent
import com.muyuchat.feature.dsh.workspace.R
import com.muyuchat.feature.dsh.workspace.DshConsoleRow
import com.muyuchat.feature.dsh.workspace.DshConsoleTone
import com.muyuchat.feature.dsh.workspace.DshConsoleUiState
import com.muyuchat.core.designsystem.McaIconSize

/**
 * Read-only DSH console surface (D20).
 *
 * It renders the projection and submits typed intents to the Route, which forwards them to the
 * injected console port. It owns no runtime/model/session state, performs no writes and never
 * re-implements official DSH settings/session/plugin pages; those are [DshConsoleIntent.OpenOfficialSurface]
 * intents that navigate the official UI. The screen reuses the app Material theme exactly like the
 * workspace shell, so no separate console theme is introduced.
 */
@Composable
fun DshConsoleScreen(
    state: DshConsoleUiState,
    onIntent: (DshConsoleIntent) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    maintenanceContent: @Composable ColumnScope.() -> Unit = {}
) {
    // Resolved at the composable top level: the refresh/back handlers are plain lambdas and
    // cannot call stringResource themselves.
    val titleLabel = stringResource(R.string.dsh_console_screen_title)
    val refreshLabel = stringResource(R.string.dsh_console_screen_refresh)
    val backLabel = stringResource(R.string.dsh_console_screen_back)
    McaSoftGlassPageScope {
        val softGlass = LocalMcaSoftGlassTheme.current
        Surface(
            modifier = modifier
                .fillMaxSize()
                .then(if (softGlass) Modifier.mcaSoftGlassPageCanvas() else Modifier),
            color = if (softGlass) Color.Transparent else MaterialTheme.colorScheme.background
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        // A 56dp bar and a titleLarge heading: the page title has to outrank the summary's phase label, which
                        // was titleMedium and read as a peer of the title rather than as something inside the page.
                        .heightIn(min = 56.dp)
                        .padding(start = DshConsoleMetrics.pageGutter, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = titleLabel,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    McaIconButton(
                        contentDescription = refreshLabel,
                        onClick = { onIntent(DshConsoleIntent.Refresh) },
                        glyphSize = McaIconSize.L,
                    ) {
                        Icon(
                            imageVector = McaIcons.Refresh,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    McaButton(style = McaButtonStyle.Text, onClick = onBack) { Text(backLabel) }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                when (val current = state) {
                    DshConsoleUiState.Loading -> DshConsoleLoading()
                    is DshConsoleUiState.Failure -> {
                        DshConsoleFailure(current, onIntent)
                        // Sections that do not depend on a live host stay reachable while the host
                        // snapshot is unavailable: installing the container *needs* a stopped runtime,
                        // the plugin block refuses on its own, and the web-kernel choice is local.
                        // Hiding them behind a host failure made the container unreachable exactly
                        // when it was usable.
                        val failureScrollState = rememberScrollState()
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .mcaTopScrollEdgeFade(
                                    scrolled = failureScrollState.value > 0,
                                    fadeHeight = 16.dp
                                )
                                .verticalScroll(failureScrollState)
                                .padding(horizontal = 16.dp)
                        ) {
                            maintenanceContent()
                        }
                    }
                    is DshConsoleUiState.Ready -> DshConsoleContent(current, onIntent, maintenanceContent)
                }
            }
        }
    }
}

/**
 * One line of host health above the sections.
 *
 * The sections are a detailed projection; this strip answers the question a person opens the console with first - is the host actually running - in
 * one glance. The dot carries the phase colour, the title states it in words (colour alone would fail for a person who cannot distinguish them), and
 * the second line names the generation so a restart is visible without reading the runtime group.
 */
@Composable
private fun DshConsoleSummary(runtime: DshConsoleRuntimeProjection) {
    val phaseLabel = stringResource(runtime.phase.summaryLabel())
    val generationLabel =
        stringResource(R.string.dsh_console_screen_summary_generation, runtime.generation)
    val firstFrameLabel = stringResource(R.string.dsh_console_screen_summary_first_frame)
    val modelBoundLabel = stringResource(R.string.dsh_console_screen_summary_model_bound)
    val dotColor = when (runtime.phase) {
        DshRuntimePhase.READY -> MaterialTheme.colorScheme.primary
        DshRuntimePhase.STARTING, DshRuntimePhase.STOPPING -> MaterialTheme.colorScheme.secondary
        DshRuntimePhase.FAILED -> MaterialTheme.colorScheme.error
        DshRuntimePhase.STOPPED -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = DshConsoleMetrics.groupHorizontal)
            .mcaSoftGlass(MaterialTheme.shapes.medium)
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surface)
            .border(
                width = DshConsoleMetrics.groupBorderWidth,
                color = MaterialTheme.colorScheme.outlineVariant,
                shape = MaterialTheme.shapes.medium
            )
            .padding(
                horizontal = DshConsoleMetrics.inset,
                vertical = DshConsoleMetrics.inset
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(DshConsoleMetrics.summaryDot)
                .clip(CircleShape)
                .background(dotColor)
        )
        Column(modifier = Modifier.weight(1f).padding(start = DshConsoleMetrics.summaryDotGap)) {
            Text(
                text = phaseLabel,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = generationLabel,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        // The phase alone answers "is it running"; these two answer "is it usable". They only appear while true rather
        // than rendering a pair of "no" labels, which would add noise to the state a person is least worried about.
        Column(horizontalAlignment = Alignment.End) {
            if (runtime.firstFrameRendered) {
                Text(
                    text = firstFrameLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            if (runtime.modelBound) {
                Text(
                    text = modelBoundLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

/** String resource for one runtime phase, so the summary never renders an enum name. */
@Composable
private fun DshRuntimePhase.summaryLabel(): Int = when (this) {
    DshRuntimePhase.READY -> R.string.dsh_console_screen_summary_ready
    DshRuntimePhase.STARTING -> R.string.dsh_console_screen_summary_starting
    DshRuntimePhase.STOPPING -> R.string.dsh_console_screen_summary_stopping
    DshRuntimePhase.STOPPED -> R.string.dsh_console_screen_summary_stopped
    DshRuntimePhase.FAILED -> R.string.dsh_console_screen_summary_failed
}

@Composable
private fun DshConsoleLoading() {
    val loadingLabel = stringResource(R.string.dsh_console_screen_loading)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        CircularProgressIndicator()
        Text(
            text = loadingLabel,
            modifier = Modifier.padding(top = 16.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun DshConsoleFailure(
    failure: DshConsoleUiState.Failure,
    onIntent: (DshConsoleIntent) -> Unit
) {
    val failureTitle = stringResource(R.string.dsh_console_screen_failure_title)
    // The failure code is a runtime value, so it is passed as a positional placeholder.
    val failureCodeLabel = stringResource(R.string.dsh_console_screen_failure_code, failure.code)
    val retryLabel = stringResource(R.string.dsh_console_screen_retry)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                horizontal = DshConsoleMetrics.pageGutter,
                vertical = DshConsoleMetrics.sectionHeaderTop
            ),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // A disc and a title make the failure read as a deliberate state rather than as stray text stranded at the
        // top of the page; the disc uses the error container roles so it follows both themes.
        Box(
            modifier = Modifier
                .size(DshConsoleMetrics.failureDisc)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.errorContainer),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = McaIcons.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.size(DshConsoleMetrics.failureGlyph)
            )
        }
        Text(
            text = failureTitle,
            modifier = Modifier.padding(top = DshConsoleMetrics.inset),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center
        )
        Text(
            text = failureCodeLabel,
            modifier = Modifier.padding(top = DshConsoleMetrics.groupHeaderSpacing),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (failure.retryable) {
            McaButton(
                style = McaButtonStyle.Primary,
                onClick = { onIntent(DshConsoleIntent.Refresh) },
                modifier = Modifier.padding(top = DshConsoleMetrics.sectionHeaderTop)
            ) {
                Text(retryLabel)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DshConsoleContent(
    state: DshConsoleUiState.Ready,
    onIntent: (DshConsoleIntent) -> Unit,
    maintenanceContent: @Composable ColumnScope.() -> Unit
) {
    val available = state.availableIntents
    val enabled = !state.busy && !state.refreshing
    // Every literal of this section is resolved here: the label arguments and the disabled hint
    // sit inside composable calls whose own bodies are not composable scopes.
    val officialEntriesLabel = stringResource(R.string.dsh_console_screen_official_entries)
    val officialSurfaceUnavailableHint =
        stringResource(R.string.dsh_console_screen_official_surface_unavailable)
    val hostActionsLabel = stringResource(R.string.dsh_console_screen_host_actions)
    val restartRuntimeLabel = stringResource(R.string.dsh_console_screen_restart_runtime)
    val stopRuntimeLabel = stringResource(R.string.dsh_console_screen_stop_runtime)
    val grantScreenCaptureLabel = stringResource(R.string.dsh_console_screen_grant_screen_capture)
    val acquireMaintenanceBarrierLabel =
        stringResource(R.string.dsh_console_screen_acquire_maintenance_barrier)
    val releaseMaintenanceBarrierLabel =
        stringResource(R.string.dsh_console_screen_release_maintenance_barrier)
    val exportDiagnosticsLabel = stringResource(R.string.dsh_console_screen_export_diagnostics)
    val actionsHint = stringResource(R.string.dsh_console_screen_actions_hint)
    val projectionRevisionLabel =
        stringResource(R.string.dsh_console_screen_projection_revision, state.model.revision)
    val scrollState = rememberScrollState()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .mcaTopScrollEdgeFade(scrolled = scrollState.value > 0, fadeHeight = 16.dp)
            .verticalScroll(scrollState)
            // No horizontal gutter here: DshConsoleGroup owns the side margin (groupHorizontal), and applying the
            // page gutter as well put every section card 16dp further in than the summary strip above it.
            .padding(
                top = DshConsoleMetrics.sectionHeaderTop,
                bottom = 0.dp
            ),
        // The groups own their own bottom rhythm (DshConsoleMetrics.groupSpacing), so stacking
        // them with an extra arrangement gap would double the gutter. Non-zero only for the
        // sections below that are not DshConsoleGroup containers (surfaces/host actions).
        verticalArrangement = Arrangement.spacedBy(DshConsoleMetrics.groupSpacing)
    ) {
        if (state.refreshing) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        DshConsoleSummary(runtime = state.snapshot.runtime)
        state.model.sections.forEach { section ->
            // Rows are rendered through the shared console row component so every section shares
            // one geometry contract (DshConsoleMetrics) instead of ad-hoc padding. The section
            // title stays the group label; nothing about which rows exist changed.
            val hue = DshConsoleGroupHue.entries[
                state.model.sections.indexOf(section) % DshConsoleGroupHue.entries.size
            ]
            DshConsoleGroup(title = section.title, hue = hue) {
                section.rows.forEachIndexed { index, row ->
                    if (index > 0) DshConsoleRowSeparator()
                    DshConsoleTile(
                        title = row.label,
                        value = row.value,
                        valueTone = row.tone.toValueTone()
                    )
                }
            }
        }
        // D23 maintenance surfaces (backups/sessions/safe mode/patch/theme/upgrade). The section
        // owns only its projection and submits typed intents to its own injected port.
        maintenanceContent()
        if (state.model.surfaces.isNotEmpty()) {
            DshConsoleGroup(title = officialEntriesLabel) {
                state.model.surfaces.forEachIndexed { index, surface ->
                    if (index > 0) DshConsoleRowSeparator()
                    val intent = DshConsoleIntent.OpenOfficialSurface(surface.surface)
                    // A row with a chevron: this is navigation to the official page, not an operation performed here.
                    DshConsoleTile(
                        title = surface.label,
                        enabled = enabled && surface.available && intent in available,
                        onClick = { onIntent(intent) }
                    )
                }
                if (state.model.surfaces.any { !it.available }) {
                    // The owner did not advertise a typed route for this surface. The entry stays visible but disabled
                    // instead of pretending the official page was reached.
                    Text(
                        text = officialSurfaceUnavailableHint,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(
                            horizontal = DshConsoleMetrics.inset,
                            vertical = DshConsoleMetrics.rowVertical
                        )
                    )
                }
            }
        }
        DshConsoleGroup(title = hostActionsLabel) {
            // Commands stay buttons, but inside the same card as every other group and sized to their own labels:
            // a column of full-width bars each read as one page-level primary action.
            FlowRow(
                modifier = Modifier.padding(
                    horizontal = DshConsoleMetrics.inset,
                    vertical = DshConsoleMetrics.rowVertical
                ),
                // Two per row, matching the maintenance commands: six single-column commands pushed everything below
                // off a phone screen.
                maxItemsInEachRow = 2,
                horizontalArrangement = Arrangement.spacedBy(DshConsoleMetrics.groupVertical),
                verticalArrangement = Arrangement.spacedBy(DshConsoleMetrics.groupVertical)
            ) {
            DshConsoleAction(
                label = restartRuntimeLabel,
                intent = DshConsoleIntent.RestartRuntime,
                available = available,
                enabled = enabled,
                onIntent = onIntent
            )
            DshConsoleAction(
                label = stopRuntimeLabel,
                intent = DshConsoleIntent.StopRuntime,
                available = available,
                enabled = enabled,
                onIntent = onIntent
            )
            // Real user entry of the virtual-screen consent. It is rendered only when the vscreen
            // family is registered for this generation; the policy disables it while a request is
            // pending or a projection is already granted.
            if (state.snapshot.capabilities.any { it.capability == DshCapability.VIRTUAL_SCREEN }) {
                DshConsoleAction(
                    label = grantScreenCaptureLabel,
                    intent = DshConsoleIntent.RequestScreenCapture,
                    available = available,
                    enabled = enabled,
                    onIntent = onIntent
                )
            }
            DshConsoleAction(
                label = acquireMaintenanceBarrierLabel,
                intent = DshConsoleIntent.AcquireMaintenanceBarrier,
                available = available,
                enabled = enabled,
                onIntent = onIntent
            )
            DshConsoleAction(
                label = releaseMaintenanceBarrierLabel,
                intent = DshConsoleIntent.ReleaseMaintenanceBarrier,
                available = available,
                enabled = enabled,
                onIntent = onIntent
            )
            DshConsoleAction(
                label = exportDiagnosticsLabel,
                intent = DshConsoleIntent.ExportDiagnostics,
                available = available,
                enabled = enabled,
                onIntent = onIntent
            )
                Text(
                    text = actionsHint,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Text(
            text = projectionRevisionLabel,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = DshConsoleMetrics.groupHorizontal)
        )
    }
}

@Composable
internal fun DshConsoleRowView(row: DshConsoleRow) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = row.label,
            modifier = Modifier.weight(0.4f),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = row.value,
            modifier = Modifier.weight(0.6f),
            style = MaterialTheme.typography.bodySmall,
            color = toneColor(row.tone)
        )
    }
}

@Composable
private fun DshConsoleAction(
    label: String,
    intent: DshConsoleIntent,
    available: Set<DshConsoleIntent>,
    enabled: Boolean,
    onIntent: (DshConsoleIntent) -> Unit
) {
    val allowed = intent in available
    McaButton(
        style = McaButtonStyle.Outlined,
        onClick = { onIntent(intent) },
        enabled = enabled && allowed
    ) {
        Text(label)
    }
}

@Composable
private fun toneColor(tone: DshConsoleTone): Color = when (tone) {
    DshConsoleTone.NEUTRAL -> MaterialTheme.colorScheme.onSurface
    DshConsoleTone.POSITIVE -> MaterialTheme.colorScheme.primary
    DshConsoleTone.WARNING -> MaterialTheme.colorScheme.tertiary
    DshConsoleTone.NEGATIVE -> MaterialTheme.colorScheme.error
}

/**
 * Adapts the console projection's tone to the shared row component's tone.
 *
 * Why a mapping instead of renaming the enum: [DshConsoleTone] is part of the frozen projection
 * contract produced by DshConsoleProjector and asserted by its tests. The visual layer must not
 * rename a domain value to fit a widget, so the translation lives here, at the boundary.
 */
internal fun DshConsoleTone.toValueTone(): DshConsoleValueTone = when (this) {
    DshConsoleTone.NEUTRAL -> DshConsoleValueTone.NEUTRAL
    DshConsoleTone.POSITIVE -> DshConsoleValueTone.GOOD
    DshConsoleTone.WARNING -> DshConsoleValueTone.WARN
    DshConsoleTone.NEGATIVE -> DshConsoleValueTone.BAD
}
