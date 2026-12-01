package com.muyuchat.feature.dsh.workspace.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaShape
import com.muyuchat.core.designsystem.McaSwitch
import com.muyuchat.core.dsh.contract.DshOverlayAppearance
import com.muyuchat.feature.dsh.workspace.R

/**
 * The app-outside display settings surface.
 *
 * Opened from the in-app DSH floating ball, so it is a dialog over the official page instead of a new
 * navigation destination. It edits only the window MCA adds — the DSH whale ball — and therefore keeps
 * just the switches that still mean something after the mascot feature was removed: on/off, reply
 * bubbles, live streaming, dragging, and stopping the background keep-alive.
 *
 * Every control writes through [DshOverlayUiPort]; the panel keeps no durable state of its own, so a
 * refused change (missing overlay permission) is reported back and re-read from the port. The same
 * switches are also reachable from the window itself (long press on the ball).
 *
 * All user-visible copy lives in `res/values/strings_dshwor_dsh_overlay_panel.xml` and its `values-en`
 * counterpart. Only the two step glyphs stay in source, because they are typographic symbols rather
 * than words; the refusal messages returned by [DshOverlayUiPort] are app-owned and are not produced
 * here.
 */
@Composable
fun DshOverlayPanel(
    port: DshOverlayUiPort,
    onDismiss: () -> Unit,
    onNotice: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var snapshot by remember { mutableStateOf(port.snapshot()) }
    var appearance by remember { mutableStateOf(snapshot.appearance) }

    // Copy is resolved in the composable scope because the event lambdas below (onCheckedChange,
    // onClick, onDismiss) and openOverlaySettings() cannot call stringResource themselves.
    val titleLabel = stringResource(R.string.dsh_overlay_panel_title)
    val doneLabel = stringResource(R.string.dsh_overlay_panel_done)
    val enableTitle = stringResource(R.string.dsh_overlay_panel_toggle_enable_title)
    val enableDescription = stringResource(R.string.dsh_overlay_panel_toggle_enable_description)
    val backgroundRunningLabel = stringResource(R.string.dsh_overlay_panel_background_running)
    val stopBackgroundLabel = stringResource(R.string.dsh_overlay_panel_stop_background)
    val replyBubbleTitle = stringResource(R.string.dsh_overlay_panel_reply_bubble_title)
    val replyBubbleDescription = stringResource(R.string.dsh_overlay_panel_reply_bubble_description)
    val bubbleLinesTitle = stringResource(R.string.dsh_overlay_panel_bubble_lines_title)
    val bubbleLinesOffLabel = stringResource(R.string.dsh_overlay_panel_bubble_lines_off)
    val streamingTitle = stringResource(R.string.dsh_overlay_panel_streaming_title)
    val streamingDescription = stringResource(R.string.dsh_overlay_panel_streaming_description)
    val stripTitle = stringResource(R.string.dsh_overlay_panel_strip_title)
    val stripDescription = stringResource(R.string.dsh_overlay_panel_strip_description)
    val stripLinesTitle = stringResource(R.string.dsh_overlay_panel_strip_lines_title)
    val stripOpacityTitle = stringResource(R.string.dsh_overlay_panel_strip_opacity_title)
    val stripSafeAreaTitle = stringResource(R.string.dsh_overlay_panel_strip_safe_area_title)
    val stripSafeAreaDescription = stringResource(R.string.dsh_overlay_panel_strip_safe_area_description)
    val draggableTitle = stringResource(R.string.dsh_overlay_panel_draggable_title)
    val draggableDescription = stringResource(R.string.dsh_overlay_panel_draggable_description)
    val commandApprovalTitle = stringResource(R.string.dsh_overlay_panel_command_approval_title)
    val commandApprovalDescription =
        stringResource(R.string.dsh_overlay_panel_command_approval_description)
    val gatewayHint = stringResource(R.string.dsh_overlay_panel_gateway_hint)
    val openSettingsFailedMessage = stringResource(R.string.dsh_overlay_panel_open_settings_failed)

    // Numbers mixed into copy: the rows read "N lines" and "N%", and zero bubble lines mean "off".
    val bubbleLinesValue = if (appearance.bubbleLines == 0) {
        bubbleLinesOffLabel
    } else {
        stringResource(R.string.dsh_overlay_panel_lines_count, appearance.bubbleLines)
    }
    val stripLinesValue = stringResource(
        R.string.dsh_overlay_panel_lines_count,
        snapshot.strip.lines
    )

    fun refresh() {
        snapshot = port.snapshot()
        appearance = snapshot.appearance
    }

    fun commit(next: DshOverlayAppearance) {
        appearance = next.normalized()
        port.saveAppearance(appearance)?.let(onNotice)
    }

    fun commitStrip(next: DshOverlayStripUi) {
        port.saveStripSettings(next.normalized())?.let(onNotice)
        refresh()
    }

    // The overlay grant lives in system settings; re-read it when the user comes back.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) refresh()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = modifier
                .fillMaxWidth()
                .heightIn(max = 620.dp),
            shape = McaShape.Sheet,
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 3.dp
        ) {
            Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = titleLabel,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    McaButton(style = McaButtonStyle.Text, onClick = onDismiss) { Text(doneLabel) }
                }
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    ToggleRow(
                        title = enableTitle,
                        description = enableDescription,
                        checked = snapshot.enabled,
                        onCheckedChange = { enabled ->
                            port.setEnabled(enabled)?.let(onNotice)
                            refresh()
                        }
                    )
                    if (!snapshot.permissionGranted) {
                        PermissionCard(
                            onOpenSettings = {
                                openOverlaySettings(context, openSettingsFailedMessage, onNotice)
                            }
                        )
                    }
                    if (snapshot.backgroundRunning) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = backgroundRunningLabel,
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            McaButton(style = McaButtonStyle.Text, onClick = {
                                port.stopBackground()?.let(onNotice)
                                refresh()
                            }) {
                                Text(stopBackgroundLabel)
                            }
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    ToggleRow(
                        title = replyBubbleTitle,
                        description = replyBubbleDescription,
                        checked = appearance.notifyReplies,
                        onCheckedChange = { commit(appearance.copy(notifyReplies = it)) }
                    )
                    StepRow(
                        title = bubbleLinesTitle,
                        value = bubbleLinesValue,
                        canDecrease = appearance.bubbleLines > 0,
                        canIncrease = appearance.bubbleLines < DshOverlayAppearance.MAX_BUBBLE_LINES,
                        onDecrease = {
                            commit(appearance.copy(bubbleLines = appearance.bubbleLines - 1))
                        },
                        onIncrease = {
                            commit(appearance.copy(bubbleLines = appearance.bubbleLines + 1))
                        }
                    )
                    ToggleRow(
                        title = streamingTitle,
                        description = streamingDescription,
                        checked = snapshot.streamingEnabled,
                        onCheckedChange = { enabled ->
                            port.setStreamingEnabled(enabled)?.let(onNotice)
                            refresh()
                        }
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    ToggleRow(
                        title = stripTitle,
                        description = stripDescription,
                        checked = snapshot.strip.enabled,
                        onCheckedChange = { enabled ->
                            port.setStripEnabled(enabled)?.let(onNotice)
                            refresh()
                        }
                    )
                    if (snapshot.strip.enabled) {
                        StepRow(
                            title = stripLinesTitle,
                            value = stripLinesValue,
                            canDecrease = snapshot.strip.lines > DshOverlayStripUi.MIN_LINES,
                            canIncrease = snapshot.strip.lines < DshOverlayStripUi.MAX_LINES,
                            onDecrease = {
                                commitStrip(snapshot.strip.copy(lines = snapshot.strip.lines - 1))
                            },
                            onIncrease = {
                                commitStrip(snapshot.strip.copy(lines = snapshot.strip.lines + 1))
                            }
                        )
                        StepRow(
                            title = stripOpacityTitle,
                            // A bare number and the percent sign carry no prose, so they stay in code.
                            value = "${snapshot.strip.opacityPercent}%",
                            canDecrease = snapshot.strip.opacityPercent >
                                DshOverlayStripUi.MIN_OPACITY_PERCENT,
                            canIncrease = snapshot.strip.opacityPercent <
                                DshOverlayStripUi.MAX_OPACITY_PERCENT,
                            onDecrease = {
                                commitStrip(
                                    snapshot.strip.copy(
                                        opacityPercent = snapshot.strip.opacityPercent - 5
                                    )
                                )
                            },
                            onIncrease = {
                                commitStrip(
                                    snapshot.strip.copy(
                                        opacityPercent = snapshot.strip.opacityPercent + 5
                                    )
                                )
                            }
                        )
                        StripSurfaceRow(
                            value = snapshot.strip.surface,
                            onSelect = { surface -> commitStrip(snapshot.strip.copy(surface = surface)) }
                        )
                        ToggleRow(
                            title = stripSafeAreaTitle,
                            description = stripSafeAreaDescription,
                            checked = snapshot.strip.safeArea,
                            onCheckedChange = { safeArea ->
                                commitStrip(snapshot.strip.copy(safeArea = safeArea))
                            }
                        )
                    }
                    ToggleRow(
                        title = draggableTitle,
                        description = draggableDescription,
                        checked = appearance.draggable,
                        onCheckedChange = { commit(appearance.copy(draggable = it)) }
                    )
                    ToggleRow(
                        title = commandApprovalTitle,
                        description = commandApprovalDescription,
                        checked = snapshot.commandApprovalEnabled,
                        onCheckedChange = { enabled ->
                            port.setCommandApprovalEnabled(enabled)?.let(onNotice)
                            refresh()
                        }
                    )
                    Text(
                        text = gatewayHint,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = description,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
        McaSwitch(checked = checked, onCheckedChange = onCheckedChange, contentDescription = title)
    }
}

/** A discrete value row with − / + controls; used for the bubble line count. */
@Composable
private fun StepRow(
    title: String,
    value: String,
    canDecrease: Boolean,
    canIncrease: Boolean,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = title,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        StepButton(label = "－", enabled = canDecrease, onClick = onDecrease)
        Text(
            text = value,
            modifier = Modifier.padding(horizontal = 10.dp),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        StepButton(label = "＋", enabled = canIncrease, onClick = onIncrease)
    }
}

/** Three-way background choice for the strip: 浅色 / 深色 / 半透明. */
@Composable
private fun StripSurfaceRow(
    value: DshOverlayStripSurfaceUi,
    onSelect: (DshOverlayStripSurfaceUi) -> Unit
) {
    val surfaceLabel = stringResource(R.string.dsh_overlay_panel_strip_surface_label)
    val lightLabel = stringResource(R.string.dsh_overlay_panel_strip_surface_light)
    val darkLabel = stringResource(R.string.dsh_overlay_panel_strip_surface_dark)
    val translucentLabel = stringResource(R.string.dsh_overlay_panel_strip_surface_translucent)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = surfaceLabel,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        DshOverlayStripSurfaceUi.entries.forEach { surface ->
            val selected = surface == value
            Text(
                text = when (surface) {
                    DshOverlayStripSurfaceUi.LIGHT -> lightLabel
                    DshOverlayStripSurfaceUi.DARK -> darkLabel
                    DshOverlayStripSurfaceUi.TRANSLUCENT -> translucentLabel
                },
                modifier = Modifier
                    .clickable { onSelect(surface) }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelMedium,
                color = if (selected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
    }
}

@Composable
private fun StepButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    Text(
        text = label,
        modifier = Modifier
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        style = MaterialTheme.typography.titleMedium,
        color = if (enabled) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
        }
    )
}

@Composable
private fun PermissionCard(onOpenSettings: () -> Unit) {
    val permissionTitle = stringResource(R.string.dsh_overlay_panel_permission_missing_title)
    val permissionDescription =
        stringResource(R.string.dsh_overlay_panel_permission_missing_description)
    val grantLabel = stringResource(R.string.dsh_overlay_panel_grant_permission)
    Surface(
        shape = McaShape.Card,
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = permissionTitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            Text(
                text = permissionDescription,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.padding(top = 2.dp)
            )
            McaButton(style = McaButtonStyle.Text, onClick = onOpenSettings) { Text(grantLabel) }
        }
    }
}

/**
 * Opens the system "display over other apps" screen for this package. Both the per-app deep link and the
 * list fallback are attempted; a device without either leaves the panel's explanation in place rather
 * than pretending the grant was requested.
 *
 * [failureMessage] is passed in by the caller because this function is not composable and cannot read
 * string resources itself.
 */
internal fun openOverlaySettings(
    context: Context,
    failureMessage: String,
    onFailure: (String) -> Unit = {}
) {
    val appIntent = Intent(
        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
        Uri.parse("package:${context.packageName}")
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val fallback = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val started = runCatching { context.startActivity(appIntent) }.isSuccess ||
        runCatching { context.startActivity(fallback) }.isSuccess
    if (!started) onFailure(failureMessage)
}
