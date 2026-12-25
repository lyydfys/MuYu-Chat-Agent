package com.muyuchat.feature.dsh.workspace.ui

import android.os.SystemClock
import com.muyuchat.core.dsh.contract.DshFailureCode
import com.muyuchat.core.dsh.contract.startup.DshStartupProgress
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle

import com.muyuchat.core.designsystem.mcaGlassCardBorder
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.LocalMcaDarkTheme
import com.muyuchat.core.designsystem.LocalMcaSoftGlassTheme
import com.muyuchat.core.designsystem.McaMotion
import com.muyuchat.core.designsystem.McaShape
import com.muyuchat.core.designsystem.McaSoftGlassPageScope
import com.muyuchat.core.designsystem.McaSoftGlassTier
import com.muyuchat.core.designsystem.mcaEnterReveal
import com.muyuchat.core.designsystem.mcaSoftGlass
import com.muyuchat.core.designsystem.mcaSoftGlassPageCanvas
import com.muyuchat.feature.dsh.workspace.R
import com.muyuchat.feature.dsh.workspace.DshFailureProjection
import com.muyuchat.feature.dsh.workspace.DshPageError
import com.muyuchat.feature.dsh.workspace.DshPageUiState
import com.muyuchat.feature.dsh.workspace.DshWebErrorClassifier
import com.muyuchat.feature.dsh.workspace.DshWorkspaceUiState
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/** Callbacks the stateless shell needs; the Route owns their ViewModel wiring. */
data class DshWorkspaceActions(
    val onRetry: () -> Unit,
    val onReloadPage: () -> Unit,
    val onDismissPageError: () -> Unit,
    val onExit: () -> Unit
)

/**
 * Outer MCA shell for the DSH workspace.
 *
 * Only host-level states are rendered here: starting, start/exited failure and the WebView slot.
 * The official DSH settings, history, approvals, model picker and plugin pages are never
 * re-implemented in Compose; they are rendered unchanged by the WebView in [webContent].
 */
@Composable
fun DshWorkspaceScreen(
    state: DshWorkspaceUiState,
    page: DshPageUiState,
    snackbarHostState: SnackbarHostState,
    actions: DshWorkspaceActions,
    modifier: Modifier = Modifier,
    /**
     * Real startup timeline reported by the runtime owner (via
     * `DshWorkspaceViewModel.startupProgress`).
     * The default means "no stage observed yet"; the Starting shell never advances it by time.
     */
    startupProgress: DshStartupProgress = DshStartupProgress(),
    /**
     * Maintenance console entry for the startup-recovery block. Without it an interrupted trial
     * leaves the workspace on a screen whose only action is "返回", and the pending upgrade can
     * never be resumed or abandoned from inside the app.
     */
    onOpenMaintenanceConsole: (() -> Unit)? = null,
    webContent: @Composable (DshWorkspaceUiState.Web) -> Unit
) {
    McaSoftGlassPageScope {
        val softGlass = LocalMcaSoftGlassTheme.current
        Box(
            modifier = modifier
                .fillMaxSize()
                .then(
                    if (softGlass) {
                        Modifier.mcaSoftGlassPageCanvas()
                    } else {
                        Modifier.background(MaterialTheme.colorScheme.background)
                    }
                )
        ) {
            AnimatedContent(
                targetState = state,
                contentKey = { it::class },
                transitionSpec = {
                    fadeIn(animationSpec = McaMotion.fade(millis = 160)) togetherWith
                        fadeOut(animationSpec = McaMotion.fade(millis = 110))
                },
                label = "dshWorkspaceStateTransition",
                modifier = Modifier.fillMaxSize()
            ) { targetState ->
                when (targetState) {
                    DshWorkspaceUiState.Starting -> DshStartingShell(
                        onExit = actions.onExit,
                        startupProgress = startupProgress
                    )
                    is DshWorkspaceUiState.Failure -> DshFailureShell(
                        projection = targetState.projection,
                        onRetry = actions.onRetry,
                        onExit = actions.onExit,
                        onOpenConsole = onOpenMaintenanceConsole?.takeIf {
                            targetState.projection.code == DshFailureCode.STARTUP_RECOVERY_REQUIRED
                        }
                    )
                    is DshWorkspaceUiState.Web -> Box(
                        modifier = Modifier
                            .fillMaxSize()
                            // Same convention as the chat composer: adjustResize alone is not reliable on
                            // every OEM/edge-to-edge combination, so keep the page above the IME too.
                            .imePadding()
                    ) {
                        webContent(targetState)
                        if (page.loading) {
                            LinearProgressIndicator(
                                progress = { page.progress.coerceIn(0, 100) / 100f },
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .fillMaxWidth()
                                    .height(2.dp)
                            )
                        }
                        page.error?.let { error ->
                            DshPageErrorBanner(
                                error = error,
                                onReload = actions.onReloadPage,
                                onDismiss = actions.onDismissPageError,
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(16.dp)
                            )
                        }
                    }
                }
            }
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 8.dp)
            )
        }
    }
}

@Composable
private fun DshStartingShell(
    onExit: () -> Unit,
    startupProgress: DshStartupProgress = DshStartupProgress()
) {
    val exitInteraction = remember { MutableInteractionSource() }
    // Resolved at the composable top level so the button content stays a plain reference.
    val startingTitle = stringResource(R.string.dsh_workspace_screen_starting_title)
    val startingHint = stringResource(R.string.dsh_workspace_screen_starting_hint)
    val slowStartHint = stringResource(R.string.dsh_workspace_screen_starting_slow_hint)
    val backLabel = stringResource(R.string.dsh_workspace_screen_back)
    val stageLabel = stringResource(DshStartingProgress.stageLabelRes(startupProgress.stage))
    // The target fraction changes only when the runtime reports a new boundary; the value is read
    // by the indicator's progress lambda (draw phase), so the animation never recomposes the shell.
    val animatedProgress = animateFloatAsState(
        targetValue = DshStartingProgress.fraction(startupProgress.stage),
        animationSpec = spring(dampingRatio = 1f, stiffness = 90f),
        label = "dsh-startup-progress"
    )
    // Waiting time is informational only: it never advances a stage, the bar or a failure.
    var elapsedSeconds by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        val startedAt = SystemClock.elapsedRealtime()
        while (isActive) {
            delay(250L)
            elapsedSeconds = ((SystemClock.elapsedRealtime() - startedAt) / 1_000L).toInt()
        }
    }
    val elapsedLabel = stringResource(
        R.string.dsh_workspace_screen_starting_elapsed,
        elapsedSeconds
    )
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp, vertical = 24.dp)
            .mcaEnterReveal(index = 0, travelDp = 10),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = startingTitle,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground
        )
        DshStartingProgressBar(progress = { animatedProgress.value })
        Text(
            text = stageLabel,
            modifier = Modifier.padding(top = 14.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center
        )
        Text(
            text = startingHint,
            modifier = Modifier.padding(top = 8.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        if (DshStartingProgress.elapsedVisible(elapsedSeconds)) {
            Text(
                text = elapsedLabel,
                modifier = Modifier.padding(top = 10.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (DshStartingProgress.slowStartHintVisible(elapsedSeconds)) {
            Text(
                text = slowStartHint,
                modifier = Modifier.padding(top = 6.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
        McaButton(
            style = McaButtonStyle.Text,
            onClick = onExit,
            interactionSource = exitInteraction,
            modifier = Modifier.padding(top = 12.dp)
        ) {
            Text(backLabel)
        }
    }
}

/**
 * Determinate startup bar, styled like the app launch surface (thin rounded track, no stop dot).
 * [progress] is a lambda so the animated value is read in the draw phase.
 */
@Composable
private fun DshStartingProgressBar(progress: () -> Float) {
    val colors = MaterialTheme.colorScheme
    // Modifier.semantics is not composable scope, so the resource is read up here.
    val progressDescription = stringResource(
        R.string.dsh_workspace_screen_starting_progress_description
    )
    Box(
        modifier = Modifier
            .padding(top = 20.dp)
            .widthIn(max = 360.dp)
            .fillMaxWidth(0.86f)
            .height(4.dp)
            .clip(CircleShape)
            .semantics { contentDescription = progressDescription }
    ) {
        LinearProgressIndicator(
            progress = progress,
            modifier = Modifier.fillMaxSize(),
            color = colors.primary,
            trackColor = colors.surfaceVariant,
            strokeCap = StrokeCap.Round,
            // The default Material stop dot reads as a stray marker on a thin 4dp bar.
            drawStopIndicator = {}
        )
    }
}

@Composable
private fun DshFailureShell(
    projection: DshFailureProjection,
    onRetry: () -> Unit,
    onExit: () -> Unit,
    onOpenConsole: (() -> Unit)? = null
) {
    val retryInteraction = remember { MutableInteractionSource() }
    val exitInteraction = remember { MutableInteractionSource() }
    // The failure code is a runtime value, so it is passed as a positional placeholder.
    val failureCodeLabel =
        stringResource(R.string.dsh_workspace_screen_failure_code, projection.code.name)
    val openConsoleLabel = stringResource(R.string.dsh_workspace_screen_open_maintenance_console)
    val backLabel = stringResource(R.string.dsh_workspace_screen_back)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp, vertical = 24.dp)
            .mcaEnterReveal(index = 0, travelDp = 10),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = McaIcons.ErrorOutline,
            contentDescription = null,
            modifier = Modifier.size(44.dp),
            tint = MaterialTheme.colorScheme.error
        )
        Text(
            text = projection.title,
            modifier = Modifier.padding(top = 16.dp),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center
        )
        Text(
            text = projection.message,
            modifier = Modifier.padding(top = 8.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Text(
            text = failureCodeLabel,
            modifier = Modifier.padding(top = 12.dp),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(
            modifier = Modifier.padding(top = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (projection.retryable) {
                McaButton(
                    style = McaButtonStyle.Primary,
                    onClick = onRetry,
                    interactionSource = retryInteraction,
                ) {
                    Text(projection.primaryActionLabel)
                }
            }
            if (onOpenConsole != null) {
                McaButton(
                    style = McaButtonStyle.Text,
                    onClick = onOpenConsole,
                ) {
                    Text(openConsoleLabel)
                }
            }
            McaButton(
                style = McaButtonStyle.Text,
                onClick = onExit,
                interactionSource = exitInteraction,
            ) {
                Text(backLabel)
            }
        }
    }
}

@Composable
private fun DshPageErrorBanner(
    error: DshPageError,
    onReload: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val dismissInteraction = remember { MutableInteractionSource() }
    val reloadInteraction = remember { MutableInteractionSource() }
    val dismissLabel = stringResource(R.string.dsh_workspace_screen_page_error_dismiss)
    val reloadLabel = stringResource(R.string.dsh_workspace_screen_page_error_reload)
    // The HTTP branch carries a runtime status code, so it comes from a positional-placeholder
    // resource; the previous pure-extension helper could not call stringResource itself.
    val errorMessage = when (error) {
        is DshPageError.Network -> DshWebErrorClassifier.messageFor(error.kind)
        is DshPageError.Http -> stringResource(
            R.string.dsh_workspace_screen_page_http_error,
            error.statusCode
        )
    }
    val softGlass = LocalMcaSoftGlassTheme.current
    val isDark = LocalMcaDarkTheme.current
    val bannerShape = if (softGlass) McaShape.Card else MaterialTheme.shapes.medium
    val containerColor = if (softGlass) {
        MaterialTheme.colorScheme.surface.copy(alpha = if (isDark) 0.86f else 0.92f)
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val border = if (softGlass) {
        mcaGlassCardBorder(darkAlpha = 0.36f)
    } else {
        BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
    }
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .mcaSoftGlass(bannerShape, McaSoftGlassTier.Elevated, sampleBackdrop = false),
        shape = bannerShape,
        color = containerColor,
        border = border,
        tonalElevation = if (softGlass) 0.dp else 3.dp
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = errorMessage,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                McaButton(
                    style = McaButtonStyle.Text,
                    onClick = onDismiss,
                    interactionSource = dismissInteraction,
                ) {
                    Text(dismissLabel)
                }
                McaButton(
                    style = McaButtonStyle.Primary,
                    onClick = onReload,
                    interactionSource = reloadInteraction,
                ) {
                    Text(reloadLabel)
                }
            }
        }
    }
}
