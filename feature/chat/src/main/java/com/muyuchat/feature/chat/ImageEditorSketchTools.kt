@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.muyuchat.feature.chat

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Matrix
import android.graphics.Paint as AndroidPaint
import android.graphics.Shader
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaChip
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaIconSize
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaSlider
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class SketchToolMode {
    BRUSH,
    EYEDROPPER,
    BLUR,
    CLONE_STAMP
}

private val SKETCH_DESIGNER_SWATCHES = listOf(
    Color(0xFF18181B),
    Color(0xFFFFFFFF),
    Color(0xFFE11D48),
    Color(0xFFF97316),
    Color(0xFFFACC15),
    Color(0xFF22C55E),
    Color(0xFF06B6D4),
    Color(0xFF2563EB),
    Color(0xFF7C3AED),
    Color(0xFFEC4899),
    Color(0xFFA16207),
    Color(0xFF94A3B8)
)

private const val MAX_SKETCH_HISTORY = 16

@Composable
internal fun SketchEditor(
    baseBitmap: Bitmap,
    onBack: () -> Unit,
    onConfirmed: (ownedUri: String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember(context) { GenerationImageOwnedInputStore(context) }

    val workingBitmap = remember(baseBitmap) {
        baseBitmap.copy(Bitmap.Config.ARGB_8888, true)
    }
    var undoStack by remember(baseBitmap) { mutableStateOf(emptyList<Bitmap>()) }
    var redoStack by remember(baseBitmap) { mutableStateOf(emptyList<Bitmap>()) }
    var renderVersion by remember(baseBitmap) { mutableIntStateOf(0) }

    var toolMode by remember { mutableStateOf(SketchToolMode.BRUSH) }
    var activeColor by remember { mutableStateOf(SKETCH_DESIGNER_SWATCHES.first()) }
    var hueDegrees by remember { mutableFloatStateOf(0f) }
    var brushRadiusPx by remember { mutableFloatStateOf(28f) }
    var brushOpacity by remember { mutableFloatStateOf(1.0f) }
    var touchpadMode by remember { mutableStateOf(false) }
    var touchpadCursor by remember(baseBitmap) {
        mutableStateOf(Offset(workingBitmap.width / 2f, workingBitmap.height / 2f))
    }
    var cloneAnchor by remember(baseBitmap) { mutableStateOf<Offset?>(null) }
    var cloneStrokeDelta by remember { mutableStateOf<Offset?>(null) }
    var lastStrokePoint by remember { mutableStateOf<Offset?>(null) }

    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmDiscard by remember { mutableStateOf(false) }

    DisposableEffect(baseBitmap) {
        onDispose {
            undoStack.forEach { if (!it.isRecycled) it.recycle() }
            redoStack.forEach { if (!it.isRecycled) it.recycle() }
            if (!workingBitmap.isRecycled) workingBitmap.recycle()
        }
    }

    val title = stringResource(R.string.image_editor_sketch_title)
    val subtitle = stringResource(
        R.string.image_editor_sketch_subtitle,
        workingBitmap.width,
        workingBitmap.height
    )
    val confirmLabel = stringResource(R.string.image_editor_sketch_confirm)
    val saveFailedFallback = stringResource(R.string.image_editor_sketch_save_failed)
    val canvasDescription = stringResource(R.string.image_editor_sketch_canvas_description)

    fun pushUndoSnapshot() {
        val snapshot = workingBitmap.copy(Bitmap.Config.ARGB_8888, false)
        val trimmed = if (undoStack.size >= MAX_SKETCH_HISTORY) {
            undoStack.firstOrNull()?.takeUnless(Bitmap::isRecycled)?.recycle()
            undoStack.drop(1)
        } else {
            undoStack
        }
        redoStack.forEach { if (!it.isRecycled) it.recycle() }
        redoStack = emptyList()
        undoStack = trimmed + snapshot
    }

    fun undo() {
        val previous = undoStack.lastOrNull() ?: return
        val currentCopy = workingBitmap.copy(Bitmap.Config.ARGB_8888, false)
        redoStack = (redoStack + currentCopy).takeLast(MAX_SKETCH_HISTORY)
        undoStack = undoStack.dropLast(1)
        AndroidCanvas(workingBitmap).drawBitmap(previous, 0f, 0f, null)
        if (!previous.isRecycled) previous.recycle()
        renderVersion++
    }

    fun redo() {
        val next = redoStack.lastOrNull() ?: return
        val currentCopy = workingBitmap.copy(Bitmap.Config.ARGB_8888, false)
        undoStack = (undoStack + currentCopy).takeLast(MAX_SKETCH_HISTORY)
        redoStack = redoStack.dropLast(1)
        AndroidCanvas(workingBitmap).drawBitmap(next, 0f, 0f, null)
        if (!next.isRecycled) next.recycle()
        renderVersion++
    }

    fun resetCanvas() {
        pushUndoSnapshot()
        AndroidCanvas(workingBitmap).drawBitmap(baseBitmap, 0f, 0f, null)
        cloneAnchor = null
        renderVersion++
    }

    fun viewOffsetToBitmap(offset: Offset): Offset? {
        if (canvasSize.width <= 0 || canvasSize.height <= 0) return null
        val scale = min(
            canvasSize.width.toFloat() / workingBitmap.width.toFloat(),
            canvasSize.height.toFloat() / workingBitmap.height.toFloat()
        )
        if (scale <= 0f) return null
        val drawnW = workingBitmap.width * scale
        val drawnH = workingBitmap.height * scale
        val padX = (canvasSize.width - drawnW) / 2f
        val padY = (canvasSize.height - drawnH) / 2f
        val bx = ((offset.x - padX) / scale).coerceIn(0f, (workingBitmap.width - 1).toFloat())
        val by = ((offset.y - padY) / scale).coerceIn(0f, (workingBitmap.height - 1).toFloat())
        return Offset(bx, by)
    }

    fun bitmapToViewOffset(point: Offset): Offset {
        if (canvasSize.width <= 0 || canvasSize.height <= 0) return Offset.Zero
        val scale = min(
            canvasSize.width.toFloat() / workingBitmap.width.toFloat(),
            canvasSize.height.toFloat() / workingBitmap.height.toFloat()
        )
        val padX = (canvasSize.width - workingBitmap.width * scale) / 2f
        val padY = (canvasSize.height - workingBitmap.height * scale) / 2f
        return Offset(padX + point.x * scale, padY + point.y * scale)
    }

    fun sampleEyedropperAt(bmpPoint: Offset) {
        val px = bmpPoint.x.roundToInt().coerceIn(0, workingBitmap.width - 1)
        val py = bmpPoint.y.roundToInt().coerceIn(0, workingBitmap.height - 1)
        val sampled = workingBitmap.getPixel(px, py)
        activeColor = Color(sampled)
        val hsv = FloatArray(3)
        AndroidColor.colorToHSV(sampled, hsv)
        hueDegrees = hsv[0]
    }

    fun paintSegment(from: Offset, to: Offset) {
        val canvas = AndroidCanvas(workingBitmap)
        when (toolMode) {
            SketchToolMode.BRUSH -> {
                val paint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
                    color = activeColor.toArgb()
                    alpha = (brushOpacity * 255f).roundToInt().coerceIn(1, 255)
                    strokeWidth = brushRadiusPx * 2f
                    style = AndroidPaint.Style.STROKE
                    strokeCap = AndroidPaint.Cap.ROUND
                    strokeJoin = AndroidPaint.Join.ROUND
                }
                if (from == to) {
                    paint.style = AndroidPaint.Style.FILL
                    canvas.drawCircle(to.x, to.y, brushRadiusPx, paint)
                } else {
                    canvas.drawLine(from.x, from.y, to.x, to.y, paint)
                }
            }
            SketchToolMode.BLUR -> {
                applyLocalSoftBlurStamp(workingBitmap, to.x, to.y, brushRadiusPx.roundToInt())
            }
            SketchToolMode.CLONE_STAMP -> {
                val delta = cloneStrokeDelta ?: return
                val shader = BitmapShader(workingBitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                val matrix = Matrix().apply { setTranslate(-delta.x, -delta.y) }
                shader.setLocalMatrix(matrix)
                val paint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
                    this.shader = shader
                    alpha = (brushOpacity * 255f).roundToInt().coerceIn(1, 255)
                    strokeWidth = brushRadiusPx * 2f
                    style = AndroidPaint.Style.STROKE
                    strokeCap = AndroidPaint.Cap.ROUND
                }
                if (from == to) {
                    paint.style = AndroidPaint.Style.FILL
                    canvas.drawCircle(to.x, to.y, brushRadiusPx, paint)
                } else {
                    canvas.drawLine(from.x, from.y, to.x, to.y, paint)
                }
            }
            SketchToolMode.EYEDROPPER -> sampleEyedropperAt(to)
        }
        renderVersion++
    }

    fun requestBack() {
        if (saving) return
        if (undoStack.isNotEmpty()) confirmDiscard = true else onBack()
    }
    BackHandler(enabled = !WindowInsets.isImeVisible, onBack = ::requestBack)

    ImageEditorScaffold(
        title = title,
        subtitle = subtitle,
        saving = saving,
        confirmEnabled = !saving,
        confirmLabel = confirmLabel,
        onBack = ::requestBack,
        onConfirm = {
            if (saving) return@ImageEditorScaffold
            saving = true
            error = null
            scope.launch {
                try {
                    val snapshot = workingBitmap.copy(Bitmap.Config.ARGB_8888, false)
                    val ownedUri = try {
                        withContext(Dispatchers.IO) { store.writeBitmap(snapshot) }
                    } finally {
                        if (!snapshot.isRecycled) snapshot.recycle()
                    }
                    onConfirmed(ownedUri)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    error = failure.userFacingEditingMessage(context, saveFailedFallback)
                } finally {
                    saving = false
                }
            }
        },
        error = error,
        controls = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    McaChip(
                        selected = toolMode == SketchToolMode.BRUSH,
                        onClick = { toolMode = SketchToolMode.BRUSH },
                        label = { Text(stringResource(R.string.image_editor_sketch_tool_brush)) }
                    )
                    McaChip(
                        selected = toolMode == SketchToolMode.EYEDROPPER,
                        onClick = { toolMode = SketchToolMode.EYEDROPPER },
                        label = { Text(stringResource(R.string.image_editor_sketch_tool_eyedropper)) }
                    )
                    McaChip(
                        selected = toolMode == SketchToolMode.BLUR,
                        onClick = { toolMode = SketchToolMode.BLUR },
                        label = { Text(stringResource(R.string.image_editor_sketch_tool_blur)) }
                    )
                    McaChip(
                        selected = toolMode == SketchToolMode.CLONE_STAMP,
                        onClick = { toolMode = SketchToolMode.CLONE_STAMP },
                        label = { Text(stringResource(R.string.image_editor_sketch_tool_clone)) }
                    )
                    McaChip(
                        selected = touchpadMode,
                        onClick = { touchpadMode = !touchpadMode },
                        label = { Text(stringResource(R.string.image_editor_sketch_touchpad_toggle)) }
                    )
                }

                if (toolMode == SketchToolMode.CLONE_STAMP) {
                    Text(
                        stringResource(R.string.image_editor_sketch_clone_anchor_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else if (toolMode == SketchToolMode.EYEDROPPER) {
                    Text(
                        stringResource(R.string.image_editor_sketch_eyedropper_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else if (touchpadMode) {
                    Text(
                        stringResource(R.string.image_editor_sketch_touchpad_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (toolMode == SketchToolMode.BRUSH || toolMode == SketchToolMode.EYEDROPPER) {
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        items(SKETCH_DESIGNER_SWATCHES) { swatch ->
                            val selected = swatch.toArgb() == activeColor.toArgb()
                            Box(
                                modifier = Modifier
                                    .size(if (selected) 34.dp else 28.dp)
                                    .clip(CircleShape)
                                    .background(swatch)
                                    .border(
                                        width = if (selected) 2.5.dp else McaHairline.Width,
                                        color = if (selected) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.outlineVariant
                                        },
                                        shape = CircleShape
                                    )
                                    .clickable {
                                        activeColor = swatch
                                        val hsv = FloatArray(3)
                                        AndroidColor.colorToHSV(swatch.toArgb(), hsv)
                                        hueDegrees = hsv[0]
                                    }
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(activeColor)
                                .border(McaHairline.Width, MaterialTheme.colorScheme.outline, CircleShape)
                        )
                        Text(
                            stringResource(R.string.image_editor_sketch_hue_label),
                            style = MaterialTheme.typography.labelMedium
                        )
                        McaSlider(
                            value = hueDegrees,
                            onValueChange = { nextHue ->
                                hueDegrees = nextHue
                                activeColor = Color(
                                    AndroidColor.HSVToColor(floatArrayOf(nextHue, 0.85f, 0.95f))
                                )
                            },
                            valueRange = 0f..360f,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                if (toolMode != SketchToolMode.EYEDROPPER) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                stringResource(
                                    R.string.image_editor_sketch_brush_size,
                                    (brushRadiusPx * 2f).roundToInt()
                                ),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFeatureSettings = "tnum"
                                ),
                                fontWeight = FontWeight.Medium
                            )
                            McaSlider(
                                value = brushRadiusPx,
                                onValueChange = { brushRadiusPx = it },
                                valueRange = 4f..120f
                            )
                        }
                        if (toolMode != SketchToolMode.BLUR) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    stringResource(
                                        R.string.image_editor_sketch_brush_opacity,
                                        (brushOpacity * 100f).roundToInt()
                                    ),
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFeatureSettings = "tnum"
                                    ),
                                    fontWeight = FontWeight.Medium
                                )
                                McaSlider(
                                    value = brushOpacity,
                                    onValueChange = { brushOpacity = it },
                                    valueRange = 0.1f..1.0f
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    McaButton(
                        style = McaButtonStyle.Text,
                        onClick = ::undo,
                        enabled = undoStack.isNotEmpty() && !saving,
                        modifier = Modifier.heightIn(min = 44.dp)
                    ) {
                        Text(stringResource(R.string.image_editor_sketch_undo))
                    }
                    McaButton(
                        style = McaButtonStyle.Text,
                        onClick = ::redo,
                        enabled = redoStack.isNotEmpty() && !saving,
                        modifier = Modifier.heightIn(min = 44.dp)
                    ) {
                        Text(stringResource(R.string.image_editor_sketch_redo))
                    }
                    Spacer(Modifier.weight(1f))
                    McaButton(
                        style = McaButtonStyle.Text,
                        onClick = ::resetCanvas,
                        enabled = undoStack.isNotEmpty() && !saving,
                        modifier = Modifier.heightIn(min = 44.dp)
                    ) {
                        Icon(McaIcons.Replay, contentDescription = null, modifier = Modifier.size(McaIconSize.S))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.image_editor_sketch_reset))
                    }
                }
            }
        }
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                .onSizeChanged { canvasSize = it }
                .semantics { contentDescription = canvasDescription }
                .pointerInput(toolMode, touchpadMode, canvasSize, brushRadiusPx, brushOpacity, activeColor) {
                    detectTapGestures { tapOffset ->
                        val bmpPt = viewOffsetToBitmap(tapOffset) ?: return@detectTapGestures
                        when (toolMode) {
                            SketchToolMode.EYEDROPPER -> sampleEyedropperAt(bmpPt)
                            SketchToolMode.CLONE_STAMP -> {
                                cloneAnchor = bmpPt
                                cloneStrokeDelta = null
                            }
                            else -> {
                                pushUndoSnapshot()
                                paintSegment(bmpPt, bmpPt)
                            }
                        }
                    }
                }
                .pointerInput(toolMode, touchpadMode, canvasSize, brushRadiusPx, brushOpacity, activeColor, cloneAnchor) {
                    detectDragGestures(
                        onDragStart = { startOffset ->
                            val bmpPt = if (touchpadMode) {
                                touchpadCursor
                            } else {
                                viewOffsetToBitmap(startOffset) ?: return@detectDragGestures
                            }
                            if (toolMode == SketchToolMode.EYEDROPPER) {
                                sampleEyedropperAt(bmpPt)
                                return@detectDragGestures
                            }
                            if (toolMode == SketchToolMode.CLONE_STAMP) {
                                val anchor = cloneAnchor
                                if (anchor == null) {
                                    cloneAnchor = bmpPt
                                    return@detectDragGestures
                                }
                                cloneStrokeDelta = Offset(anchor.x - bmpPt.x, anchor.y - bmpPt.y)
                            }
                            pushUndoSnapshot()
                            lastStrokePoint = bmpPt
                            paintSegment(bmpPt, bmpPt)
                        },
                        onDragEnd = {
                            lastStrokePoint = null
                            cloneStrokeDelta = null
                        },
                        onDragCancel = {
                            lastStrokePoint = null
                            cloneStrokeDelta = null
                        }
                    ) { change, dragAmount ->
                        change.consume()
                        val currentPt = if (touchpadMode) {
                            val scale = min(
                                canvasSize.width.toFloat() / max(1, workingBitmap.width).toFloat(),
                                canvasSize.height.toFloat() / max(1, workingBitmap.height).toFloat()
                            ).coerceAtLeast(0.01f)
                            val next = Offset(
                                (touchpadCursor.x + dragAmount.x / scale)
                                    .coerceIn(0f, (workingBitmap.width - 1).toFloat()),
                                (touchpadCursor.y + dragAmount.y / scale)
                                    .coerceIn(0f, (workingBitmap.height - 1).toFloat())
                            )
                            touchpadCursor = next
                            next
                        } else {
                            viewOffsetToBitmap(change.position) ?: return@detectDragGestures
                        }
                        if (toolMode == SketchToolMode.EYEDROPPER) {
                            sampleEyedropperAt(currentPt)
                            return@detectDragGestures
                        }
                        val prev = lastStrokePoint ?: currentPt
                        paintSegment(prev, currentPt)
                        lastStrokePoint = currentPt
                    }
                }
        ) {
            val frameTick = renderVersion
            val imageBitmap = remember(workingBitmap, frameTick) {
                workingBitmap.asImageBitmap()
            }
            Image(
                bitmap = imageBitmap,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
            Canvas(modifier = Modifier.fillMaxSize()) {
                val scale = min(
                    size.width / max(1, workingBitmap.width).toFloat(),
                    size.height / max(1, workingBitmap.height).toFloat()
                )
                cloneAnchor?.let { anchor ->
                    val v = bitmapToViewOffset(anchor)
                    drawCircle(
                        color = Color(0xFF06B6D4),
                        radius = max(10f, brushRadiusPx * scale),
                        center = v,
                        style = Stroke(width = 2.5f)
                    )
                    drawLine(Color(0xFF06B6D4), Offset(v.x - 10f, v.y), Offset(v.x + 10f, v.y), 2.5f)
                    drawLine(Color(0xFF06B6D4), Offset(v.x, v.y - 10f), Offset(v.x, v.y + 10f), 2.5f)
                }
                if (touchpadMode) {
                    val v = bitmapToViewOffset(touchpadCursor)
                    drawCircle(
                        color = Color.White,
                        radius = max(8f, brushRadiusPx * scale),
                        center = v,
                        style = Stroke(width = 3f)
                    )
                    drawCircle(
                        color = activeColor,
                        radius = max(6f, brushRadiusPx * scale),
                        center = v,
                        style = Stroke(width = 1.5f)
                    )
                }
            }
        }
    }

    if (confirmDiscard) {
        DiscardImageEditsDialog(
            onDiscard = onBack,
            onKeepEditing = { confirmDiscard = false }
        )
    }
}

private fun applyLocalSoftBlurStamp(bitmap: Bitmap, cx: Float, cy: Float, radius: Int) {
    val r = radius.coerceIn(4, 96)
    val left = (cx.roundToInt() - r).coerceIn(0, bitmap.width - 1)
    val top = (cy.roundToInt() - r).coerceIn(0, bitmap.height - 1)
    val right = (cx.roundToInt() + r).coerceIn(left + 1, bitmap.width)
    val bottom = (cy.roundToInt() + r).coerceIn(top + 1, bitmap.height)
    val w = right - left
    val h = bottom - top
    if (w < 3 || h < 3) return

    val src = IntArray(w * h)
    val dst = IntArray(w * h)
    bitmap.getPixels(src, 0, w, left, top, w, h)
    val rSq = (r * r).toFloat()
    val kernel = 2
    for (y in 0 until h) {
        val dy = (top + y) - cy
        for (x in 0 until w) {
            val dx = (left + x) - cx
            val idx = y * w + x
            if (dx * dx + dy * dy > rSq) {
                dst[idx] = src[idx]
                continue
            }
            var sumR = 0
            var sumG = 0
            var sumB = 0
            var count = 0
            for (ky in -kernel..kernel) {
                val sy = (y + ky).coerceIn(0, h - 1)
                val row = sy * w
                for (kx in -kernel..kernel) {
                    val sx = (x + kx).coerceIn(0, w - 1)
                    val p = src[row + sx]
                    sumR += AndroidColor.red(p)
                    sumG += AndroidColor.green(p)
                    sumB += AndroidColor.blue(p)
                    count++
                }
            }
            dst[idx] = AndroidColor.argb(255, sumR / count, sumG / count, sumB / count)
        }
    }
    bitmap.setPixels(dst, 0, w, left, top, w, h)
}
