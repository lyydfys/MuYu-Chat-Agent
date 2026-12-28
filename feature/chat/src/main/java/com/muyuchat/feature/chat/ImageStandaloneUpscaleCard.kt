package com.muyuchat.feature.chat

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaChip
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaShape
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ImageStandaloneUpscaleCard(
    upscalers: List<ImageUpscalerUiItem>,
    selectedUpscalerId: String?,
    upscalerImporting: Boolean,
    upscalerMessage: String,
    upscaleJob: ImageUpscaleUiJob?,
    resultImageUri: String? = null,
    onImportUpscaler: () -> Unit,
    onSelectUpscaler: (String) -> Unit,
    onUpscaleExternalPhoto: (String, Int) -> Unit,
    onCancelUpscale: () -> Unit
) {
    var selectedPhotoUri by rememberSaveable { mutableStateOf<String?>(null) }
    var targetScale by rememberSaveable { mutableIntStateOf(2) }
    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            selectedPhotoUri = uri.toString()
        }
    }
    val activeUpscaler = upscalers.firstOrNull { it.id == selectedUpscalerId } ?: upscalers.firstOrNull()
    val running = upscaleJob?.running == true

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        shape = McaShape.Card,
        border = McaHairline.stroke()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = McaIcons.AutoFixHigh,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = stringResource(R.string.image_standalone_upscale_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
            activeUpscaler?.let { item ->
                Surface(
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.08f),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = item.name,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
            Text(
                text = stringResource(R.string.image_standalone_upscale_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (upscalers.size > 1) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    upscalers.forEach { upscaler ->
                        McaChip(
                            selected = upscaler.id == activeUpscaler?.id,
                            enabled = !running,
                            onClick = { onSelectUpscaler(upscaler.id) },
                            label = { Text(upscaler.name) }
                        )
                    }
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FlowRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    IMAGE_UPSCALE_TARGET_SCALES.forEach { scale ->
                        McaChip(
                            selected = targetScale == scale,
                            enabled = !running,
                            onClick = { targetScale = scale },
                            label = { Text("${scale}x") }
                        )
                    }
                }
                McaButton(
                    style = McaButtonStyle.Outlined,
                    onClick = { photoPicker.launch(arrayOf("image/*")) },
                    enabled = !running,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Icon(McaIcons.PhotoLibrary, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.size(6.dp))
                    Text(
                        text = if (selectedPhotoUri == null) {
                            stringResource(R.string.image_standalone_upscale_pick_photo)
                        } else {
                            stringResource(R.string.image_standalone_upscale_change_photo)
                        }
                    )
                }
            }
            selectedPhotoUri?.let { uriText ->
                Text(
                    text = stringResource(
                        R.string.image_standalone_upscale_selected_photo,
                        uriText.substringAfterLast('/')
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (upscalers.isEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.image_standalone_upscale_no_model),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    McaButton(
                        style = McaButtonStyle.Outlined,
                        onClick = onImportUpscaler,
                        enabled = !upscalerImporting && !running,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(stringResource(R.string.image_standalone_upscale_import_model))
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (running) {
                        McaButton(
                            style = McaButtonStyle.Outlined,
                            onClick = onCancelUpscale,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(McaIcons.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.size(6.dp))
                            Text(stringResource(R.string.image_standalone_upscale_cancel))
                        }
                    } else {
                        McaButton(
                            style = McaButtonStyle.Primary,
                            onClick = {
                                selectedPhotoUri?.let { uri -> onUpscaleExternalPhoto(uri, targetScale) }
                            },
                            enabled = selectedPhotoUri != null,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(McaIcons.AutoFixHigh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.size(6.dp))
                            Text(stringResource(R.string.image_standalone_upscale_run, targetScale))
                        }
                    }
                }
            }
            if (running && upscaleJob != null) {
                val totalTiles = upscaleJob.totalSteps
                if (totalTiles > 1) {
                    val clampedStep = upscaleJob.step.coerceIn(0, totalTiles)
                    val fraction = (clampedStep.toFloat() / totalTiles.toFloat()).coerceIn(0f, 1f)
                    val pct = (fraction * 100f).roundToInt().coerceIn(0, 100)
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = stringResource(
                            R.string.image_standalone_upscale_tile_progress,
                            clampedStep,
                            totalTiles,
                            pct
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
            val statusLine = upscaleJob?.message?.takeIf(String::isNotBlank)
                ?: upscalerMessage.takeIf(String::isNotBlank)
            if (statusLine != null) {
                Text(
                    text = statusLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (upscaleJob?.failed == true) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
            val srcUri = selectedPhotoUri
            val dstUri = resultImageUri?.takeIf { upscaleJob?.failed == false && !running }
            if (srcUri != null && dstUri != null) {
                UpscaleDualPaneZoomCompare(
                    beforeUri = srcUri,
                    afterUri = dstUri
                )
            }
        }
    }
}

@Composable
private fun UpscaleDualPaneZoomCompare(
    beforeUri: String,
    afterUri: String
) {
    val context = LocalContext.current
    var beforeBitmap by remember(beforeUri) { mutableStateOf<Bitmap?>(null) }
    var afterBitmap by remember(afterUri) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(beforeUri) {
        beforeBitmap = ChatImageBitmapStore.load(context, beforeUri, 1536, null)
    }
    LaunchedEffect(afterUri) {
        afterBitmap = ChatImageBitmapStore.load(context, afterUri, 1536, null)
    }
    var sharedScale by rememberSaveable { mutableFloatStateOf(1f) }
    var sharedOffset by remember { mutableStateOf(Offset.Zero) }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = stringResource(R.string.image_standalone_upscale_compare_title),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            if (sharedScale > 1.01f) {
                McaChip(
                    selected = false,
                    onClick = {
                        sharedScale = 1f
                        sharedOffset = Offset.Zero
                    },
                    label = { Text(stringResource(R.string.image_standalone_upscale_compare_reset)) }
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            UpscaleZoomPane(
                label = stringResource(R.string.image_standalone_upscale_compare_before),
                bitmap = beforeBitmap,
                sharedScale = sharedScale,
                sharedOffset = sharedOffset,
                onGesture = { scaleDelta, panDelta, paneSize ->
                    val nextScale = (sharedScale * scaleDelta).coerceIn(1f, 6f)
                    val maxX = ((nextScale - 1f) * paneSize.width) / 2f
                    val maxY = ((nextScale - 1f) * paneSize.height) / 2f
                    sharedScale = nextScale
                    sharedOffset = if (nextScale <= 1.01f) {
                        Offset.Zero
                    } else {
                        Offset(
                            x = (sharedOffset.x + panDelta.x).coerceIn(-maxX, maxX),
                            y = (sharedOffset.y + panDelta.y).coerceIn(-maxY, maxY)
                        )
                    }
                },
                onReset = {
                    sharedScale = 1f
                    sharedOffset = Offset.Zero
                },
                modifier = Modifier.weight(1f)
            )
            UpscaleZoomPane(
                label = stringResource(R.string.image_standalone_upscale_compare_after),
                bitmap = afterBitmap,
                sharedScale = sharedScale,
                sharedOffset = sharedOffset,
                onGesture = { scaleDelta, panDelta, paneSize ->
                    val nextScale = (sharedScale * scaleDelta).coerceIn(1f, 6f)
                    val maxX = ((nextScale - 1f) * paneSize.width) / 2f
                    val maxY = ((nextScale - 1f) * paneSize.height) / 2f
                    sharedScale = nextScale
                    sharedOffset = if (nextScale <= 1.01f) {
                        Offset.Zero
                    } else {
                        Offset(
                            x = (sharedOffset.x + panDelta.x).coerceIn(-maxX, maxX),
                            y = (sharedOffset.y + panDelta.y).coerceIn(-maxY, maxY)
                        )
                    }
                },
                onReset = {
                    sharedScale = 1f
                    sharedOffset = Offset.Zero
                },
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun UpscaleZoomPane(
    label: String,
    bitmap: Bitmap?,
    sharedScale: Float,
    sharedOffset: Offset,
    onGesture: (scaleDelta: Float, panDelta: Offset, paneSize: IntSize) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier
) {
    var paneSize by remember { mutableStateOf(IntSize.Zero) }
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = modifier
            .aspectRatio(1f)
            .clip(shape)
            .clipToBounds()
            .border(McaHairline.stroke(), shape)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f))
            .onSizeChanged { paneSize = it }
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = { onReset() })
            }
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    onGesture(zoom, pan, paneSize)
                }
            }
    ) {
        val loaded = bitmap
        if (loaded != null) {
            Image(
                bitmap = loaded.asImageBitmap(),
                contentDescription = label,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = sharedScale
                        scaleY = sharedScale
                        translationX = sharedOffset.x
                        translationY = sharedOffset.y
                    }
            )
        }
        Surface(
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.82f),
            shape = RoundedCornerShape(6.dp),
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(6.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
            )
        }
    }
}
