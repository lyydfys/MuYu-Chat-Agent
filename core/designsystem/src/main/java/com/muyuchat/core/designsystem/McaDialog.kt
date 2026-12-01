package com.muyuchat.core.designsystem

import androidx.compose.foundation.border
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties

/** Shared Material dialog surface with the existing palette, Soft-Light Glass awareness and a 28dp hairline boundary. */
@Composable
public fun McaDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    shape: Shape = McaShape.Sheet,
    containerColor: Color = AlertDialogDefaults.containerColor,
    iconContentColor: Color = AlertDialogDefaults.iconContentColor,
    titleContentColor: Color = AlertDialogDefaults.titleContentColor,
    textContentColor: Color = AlertDialogDefaults.textContentColor,
    tonalElevation: Dp = AlertDialogDefaults.TonalElevation,
    properties: DialogProperties = DialogProperties(),
) {
    val softGlass = LocalMcaSoftGlassTheme.current
    val dark = LocalMcaDarkTheme.current
    val resolvedContainerColor = if (softGlass && containerColor == AlertDialogDefaults.containerColor) {
        MaterialTheme.colorScheme.surface.copy(alpha = if (dark) 0.94f else 0.96f)
    } else {
        containerColor
    }
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = confirmButton,
        modifier = modifier
            .mcaSoftGlass(shape, McaSoftGlassTier.Elevated, sampleBackdrop = false)
            .border(McaHairline.Width, McaHairline.strong(), shape),
        dismissButton = dismissButton,
        icon = icon,
        title = title,
        text = text,
        shape = shape,
        containerColor = resolvedContainerColor,
        iconContentColor = iconContentColor,
        titleContentColor = titleContentColor,
        textContentColor = textContentColor,
        tonalElevation = if (softGlass) 0.dp else tonalElevation,
        properties = properties,
    )
}
