package com.muyuchat.feature.chat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaSlider
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class UltrafixImportSizePlan(
    val sourceWidth: Int,
    val sourceHeight: Int,
    val clampedSourceWidth: Int,
    val clampedSourceHeight: Int,
    val targetWidth: Int,
    val targetHeight: Int,
    val needsPreUpscale: Boolean,
    val readyForDirectUltrafix: Boolean
)

internal fun computeUltrafixImportSizePlan(
    sourceWidth: Int,
    sourceHeight: Int,
    scaleFraction: Float,
    tileSize: Int = 512,
    minLongEdge: Int = 1024,
    maxLongEdge: Int = 4096
): UltrafixImportSizePlan {
    val safeW = sourceWidth.coerceAtLeast(8)
    val safeH = sourceHeight.coerceAtLeast(8)
    val rawLong = max(safeW, safeH)
    val clampRatio = if (rawLong > maxLongEdge) maxLongEdge.toFloat() / rawLong.toFloat() else 1f
    val clampedW = max(8, (safeW * clampRatio).roundToInt())
    val clampedH = max(8, (safeH * clampRatio).roundToInt())
    val clampedLong = max(clampedW, clampedH)

    fun alignDown8(v: Int): Int = ((v / 8) * 8).coerceAtLeast(8)

    val fraction = scaleFraction.coerceIn(0f, 1f)
    val targetW: Int
    val targetH: Int
    if (clampedLong <= minLongEdge) {
        targetW = alignDown8(clampedW)
        targetH = alignDown8(clampedH)
    } else {
        val desiredLong = minLongEdge.toFloat() + (clampedLong - minLongEdge).toFloat() * fraction
        val ratio = desiredLong / clampedLong.toFloat()
        targetW = alignDown8((clampedW * ratio).roundToInt())
        targetH = alignDown8((clampedH * ratio).roundToInt())
    }
    val targetLong = max(targetW, targetH)
    val targetShort = min(targetW, targetH)
    val minShortRequired = tileSize.coerceIn(128, 1024)
    val needsPreUpscale = clampedLong <= minLongEdge || targetLong <= minLongEdge
    val readyForDirect = !needsPreUpscale && targetLong > minLongEdge && targetShort >= minShortRequired
    return UltrafixImportSizePlan(
        sourceWidth = safeW,
        sourceHeight = safeH,
        clampedSourceWidth = clampedW,
        clampedSourceHeight = clampedH,
        targetWidth = targetW,
        targetHeight = targetH,
        needsPreUpscale = needsPreUpscale,
        readyForDirectUltrafix = readyForDirect
    )
}

@Composable
internal fun ImageUltrafixImportDialog(
    requiredTileSize: Int,
    onDismiss: () -> Unit,
    onConfirmUltrafixSource: (ownedUri: String, targetWidth: Int, targetHeight: Int) -> Unit,
    onPreUpscale2x: (ownedUri: String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember(context) { GenerationImageOwnedInputStore(context) }

    var pickedBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var rawDimensions by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var scaleFraction by remember { mutableFloatStateOf(1f) }
    var busy by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            pickedBitmap?.let { if (!it.isRecycled) it.recycle() }
        }
    }

    val pickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        errorMessage = null
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching { decodeExifAwareBoundedBitmap(context, uri, maxEdgePx = 4096) }
            }
            busy = false
            loaded.fold(
                onSuccess = { (bmp, rawSize) ->
                    pickedBitmap?.let { if (!it.isRecycled) it.recycle() }
                    pickedBitmap = bmp
                    rawDimensions = rawSize
                    scaleFraction = 1f
                },
                onFailure = { err ->
                    errorMessage = err.message ?: err.javaClass.simpleName
                }
            )
        }
    }

    val plan = pickedBitmap?.let { bmp ->
        val raw = rawDimensions ?: (bmp.width to bmp.height)
        computeUltrafixImportSizePlan(
            sourceWidth = raw.first,
            sourceHeight = raw.second,
            scaleFraction = scaleFraction,
            tileSize = requiredTileSize.coerceAtLeast(256)
        )
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.image_ultrafix_import_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = stringResource(R.string.image_ultrafix_import_dialog_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                McaButton(
                    style = McaButtonStyle.Outlined,
                    enabled = !busy,
                    onClick = { pickerLauncher.launch("image/*") },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.image_ultrafix_import_pick_photo))
                }
                val bmp = pickedBitmap
                if (bmp != null && plan != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(160.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerLow),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            bitmap = remember(bmp) { bmp.asImageBitmap() },
                            contentDescription = null,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(4.dp)
                        )
                    }
                    Text(
                        text = stringResource(
                            R.string.image_ultrafix_import_size_summary,
                            plan.sourceWidth,
                            plan.sourceHeight,
                            plan.targetWidth,
                            plan.targetHeight
                        ),
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.Medium
                    )
                    if (max(plan.clampedSourceWidth, plan.clampedSourceHeight) > 1024) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = stringResource(R.string.image_ultrafix_import_scale_label),
                                style = MaterialTheme.typography.labelSmall
                            )
                            McaSlider(
                                value = scaleFraction,
                                onValueChange = { scaleFraction = it },
                                valueRange = 0f..1f
                            )
                        }
                    }
                    if (plan.needsPreUpscale) {
                        Text(
                            text = stringResource(R.string.image_ultrafix_import_small_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                errorMessage?.takeIf { it.isNotBlank() }?.let { err ->
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        dismissButton = {
            McaButton(
                style = McaButtonStyle.Text,
                enabled = !busy,
                onClick = onDismiss
            ) {
                Text(stringResource(R.string.image_ultrafix_import_cancel))
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val bmp = pickedBitmap
                if (bmp != null && plan != null) {
                    if (plan.needsPreUpscale) {
                        McaButton(
                            style = McaButtonStyle.Primary,
                            enabled = !busy,
                            onClick = {
                                busy = true
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) {
                                        runCatching { store.writeBitmap(bmp) }
                                    }
                                    busy = false
                                    result.fold(
                                        onSuccess = { ownedUri ->
                                            onDismiss()
                                            onPreUpscale2x(ownedUri)
                                        },
                                        onFailure = { err ->
                                            errorMessage = err.message ?: err.javaClass.simpleName
                                        }
                                    )
                                }
                            }
                        ) {
                            Text(stringResource(R.string.image_ultrafix_import_pre_upscale_action))
                        }
                    } else if (plan.readyForDirectUltrafix) {
                        McaButton(
                            style = McaButtonStyle.Primary,
                            enabled = !busy,
                            onClick = {
                                busy = true
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) {
                                        runCatching {
                                            val outBmp = if (bmp.width == plan.targetWidth && bmp.height == plan.targetHeight) {
                                                bmp
                                            } else {
                                                Bitmap.createScaledBitmap(bmp, plan.targetWidth, plan.targetHeight, true)
                                            }
                                            try {
                                                store.writeBitmap(outBmp)
                                            } finally {
                                                if (outBmp !== bmp && !outBmp.isRecycled) outBmp.recycle()
                                            }
                                        }
                                    }
                                    busy = false
                                    result.fold(
                                        onSuccess = { ownedUri ->
                                            onDismiss()
                                            onConfirmUltrafixSource(ownedUri, plan.targetWidth, plan.targetHeight)
                                        },
                                        onFailure = { err ->
                                            errorMessage = err.message ?: err.javaClass.simpleName
                                        }
                                    )
                                }
                            }
                        ) {
                            Text(stringResource(R.string.image_ultrafix_import_confirm_action))
                        }
                    }
                }
                Spacer(Modifier)
            }
        }
    )
}

private fun decodeExifAwareBoundedBitmap(
    context: Context,
    uri: Uri,
    maxEdgePx: Int
): Pair<Bitmap, Pair<Int, Int>> {
    val resolver = context.contentResolver
    val orientation = resolver.openInputStream(uri)?.use { exifStream ->
        runCatching {
            ExifInterface(exifStream).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
    } ?: ExifInterface.ORIENTATION_NORMAL

    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { stream ->
        BitmapFactory.decodeStream(stream, null, bounds)
    }
    val rawW = bounds.outWidth
    val rawH = bounds.outHeight
    require(rawW > 0 && rawH > 0) { "无法读取所选图片的尺寸信息" }

    var sampleSize = 1
    while (max(rawW / sampleSize, rawH / sampleSize) > maxEdgePx * 2) {
        sampleSize *= 2
    }
    val opts = BitmapFactory.Options().apply {
        inSampleSize = sampleSize
        inPreferredConfig = Bitmap.Config.ARGB_8888
        inMutable = false
    }
    val decoded = resolver.openInputStream(uri)?.use { stream ->
        BitmapFactory.decodeStream(stream, null, opts)
    } ?: error("无法解码所选图片")

    val oriented = applyExifOrientation(decoded, orientation)
    val orientedRawSize = if (orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
        orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
        orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
        orientation == ExifInterface.ORIENTATION_TRANSVERSE
    ) {
        rawH to rawW
    } else {
        rawW to rawH
    }
    val longEdge = max(oriented.width, oriented.height)
    val bounded = if (longEdge > maxEdgePx) {
        val ratio = maxEdgePx.toFloat() / longEdge.toFloat()
        val bw = max(8, (oriented.width * ratio).roundToInt())
        val bh = max(8, (oriented.height * ratio).roundToInt())
        Bitmap.createScaledBitmap(oriented, bw, bh, true).also {
            if (it !== oriented && !oriented.isRecycled) oriented.recycle()
        }
    } else {
        oriented
    }
    return bounded to orientedRawSize
}

private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
    val matrix = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
        ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> {
            matrix.setRotate(90f)
            matrix.postScale(-1f, 1f)
        }
        ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
        ExifInterface.ORIENTATION_TRANSVERSE -> {
            matrix.setRotate(-90f)
            matrix.postScale(-1f, 1f)
        }
        ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
        else -> return bitmap
    }
    val transformed = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    if (transformed !== bitmap && !bitmap.isRecycled) bitmap.recycle()
    return transformed
}
