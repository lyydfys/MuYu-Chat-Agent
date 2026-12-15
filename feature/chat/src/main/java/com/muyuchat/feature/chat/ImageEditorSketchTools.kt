@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.muyuchat.feature.chat

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlurMaskFilter
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Matrix
import android.graphics.Paint as AndroidPaint
import android.graphics.Shader
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.LocalMcaDarkTheme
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
    CLONE_STAMP,
    ERASER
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

    val immutableBaseBitmap = remember(baseBitmap) {
        if (baseBitmap.config == Bitmap.Config.ARGB_8888) baseBitmap else baseBitmap.copy(Bitmap.Config.ARGB_8888, false)
    }
    val drawingLayer = remember(baseBitmap) {
        Bitmap.createBitmap(
            max(1, baseBitmap.width),
            max(1, baseBitmap.height),
            Bitmap.Config.ARGB_8888
        ).apply { eraseColor(AndroidColor.TRANSPARENT) }
    }
    var undoStack by remember(baseBitmap) { mutableStateOf(emptyList<Bitmap>()) }
    var redoStack by remember(baseBitmap) { mutableStateOf(emptyList<Bitmap>()) }
    var renderVersion by remember(baseBitmap) { mutableIntStateOf(0) }

    var toolMode by remember { mutableStateOf(SketchToolMode.BRUSH) }
    var activeColor by remember { mutableStateOf(SKETCH_DESIGNER_SWATCHES.first()) }
    var hueDegrees by remember { mutableFloatStateOf(0f) }
    var brushRadiusPx by remember { mutableFloatStateOf(28f) }
    var brushOpacity by remember { mutableFloatStateOf(1.0f) }
    var brushFeatherPx by remember { mutableFloatStateOf(0f) }
    var viewport by remember(baseBitmap) { mutableStateOf(SketchViewportTransform()) }
    var touchpadMode by remember { mutableStateOf(false) }
    var touchpadCursor by remember(baseBitmap) {
        mutableStateOf(Offset(drawingLayer.width / 2f, drawingLayer.height / 2f))
    }
    var cloneAnchor by remember(baseBitmap) { mutableStateOf<Offset?>(null) }
    var cloneStrokeDelta by remember { mutableStateOf<Offset?>(null) }
    var strokeComposite by remember(baseBitmap) { mutableStateOf<Bitmap?>(null) }

    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmDiscard by remember { mutableStateOf(false) }

    DisposableEffect(baseBitmap) {
        onDispose {
            undoStack.forEach { if (!it.isRecycled) it.recycle() }
            redoStack.forEach { if (!it.isRecycled) it.recycle() }
            strokeComposite?.let { if (!it.isRecycled) it.recycle() }
            if (immutableBaseBitmap !== baseBitmap && !immutableBaseBitmap.isRecycled) {
                immutableBaseBitmap.recycle()
            }
            if (!drawingLayer.isRecycled) drawingLayer.recycle()
        }
    }

    val title = stringResource(R.string.image_editor_sketch_title)
    val subtitle = stringResource(
        R.string.image_editor_sketch_subtitle,
        drawingLayer.width,
        drawingLayer.height
    )
    val confirmLabel = stringResource(R.string.image_editor_sketch_confirm)
    val saveFailedFallback = stringResource(R.string.image_editor_sketch_save_failed)
    val canvasDescription = stringResource(R.string.image_editor_sketch_canvas_description)

    fun pushUndoSnapshot() {
        val snapshot = drawingLayer.copy(Bitmap.Config.ARGB_8888, false)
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

    fun revertAccidentalInitialStroke() {
        val previous = undoStack.lastOrNull() ?: return
        undoStack = undoStack.dropLast(1)
        drawingLayer.eraseColor(AndroidColor.TRANSPARENT)
        AndroidCanvas(drawingLayer).drawBitmap(previous, 0f, 0f, null)
        if (!previous.isRecycled) previous.recycle()
        renderVersion++
    }

    fun undo() {
        val previous = undoStack.lastOrNull() ?: return
        val currentCopy = drawingLayer.copy(Bitmap.Config.ARGB_8888, false)
        redoStack = (redoStack + currentCopy).takeLast(MAX_SKETCH_HISTORY)
        undoStack = undoStack.dropLast(1)
        drawingLayer.eraseColor(AndroidColor.TRANSPARENT)
        AndroidCanvas(drawingLayer).drawBitmap(previous, 0f, 0f, null)
        if (!previous.isRecycled) previous.recycle()
        renderVersion++
    }

    fun redo() {
        val next = redoStack.lastOrNull() ?: return
        val currentCopy = drawingLayer.copy(Bitmap.Config.ARGB_8888, false)
        undoStack = (undoStack + currentCopy).takeLast(MAX_SKETCH_HISTORY)
        redoStack = redoStack.dropLast(1)
        drawingLayer.eraseColor(AndroidColor.TRANSPARENT)
        AndroidCanvas(drawingLayer).drawBitmap(next, 0f, 0f, null)
        if (!next.isRecycled) next.recycle()
        renderVersion++
    }

    fun resetCanvas() {
        pushUndoSnapshot()
        drawingLayer.eraseColor(AndroidColor.TRANSPARENT)
        cloneAnchor = null
        renderVersion++
    }

    fun beginStrokeCompositeIfNeeded() {
        if (toolMode == SketchToolMode.BLUR || toolMode == SketchToolMode.CLONE_STAMP) {
            strokeComposite?.takeUnless(Bitmap::isRecycled)?.recycle()
            strokeComposite = compositeSketchLayers(immutableBaseBitmap, drawingLayer)
        }
    }

    fun endStrokeCleanup() {
        cloneStrokeDelta = null
        strokeComposite?.takeUnless(Bitmap::isRecycled)?.recycle()
        strokeComposite = null
    }

    fun sampleEyedropperAt(bmpPoint: Offset) {
        val px = bmpPoint.x.roundToInt().coerceIn(0, drawingLayer.width - 1)
        val py = bmpPoint.y.roundToInt().coerceIn(0, drawingLayer.height - 1)
        val sampled = sampleCompositePixel(immutableBaseBitmap, drawingLayer, px, py)
        activeColor = Color(sampled)
        val hsv = FloatArray(3)
        AndroidColor.colorToHSV(sampled, hsv)
        hueDegrees = hsv[0]
    }

    fun paintSegment(from: Offset, to: Offset) {
        val canvas = AndroidCanvas(drawingLayer)
        when (toolMode) {
            SketchToolMode.BRUSH -> {
                val paint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
                    color = activeColor.toArgb()
                    alpha = (brushOpacity * 255f).roundToInt().coerceIn(1, 255)
                    strokeWidth = brushRadiusPx * 2f
                    style = AndroidPaint.Style.STROKE
                    strokeCap = AndroidPaint.Cap.ROUND
                    strokeJoin = AndroidPaint.Join.ROUND
                    if (brushFeatherPx > 0.5f) {
                        maskFilter = BlurMaskFilter(brushFeatherPx, BlurMaskFilter.Blur.NORMAL)
                    }
                }
                if (from == to) {
                    paint.style = AndroidPaint.Style.FILL
                    canvas.drawCircle(to.x, to.y, brushRadiusPx, paint)
                } else {
                    canvas.drawLine(from.x, from.y, to.x, to.y, paint)
                }
            }
            SketchToolMode.BLUR -> {
                val composite = strokeComposite ?: compositeSketchLayers(immutableBaseBitmap, drawingLayer)
                try {
                    applyCompositeBlurStamp(
                        compositeSource = composite,
                        drawingLayer = drawingLayer,
                        cx = to.x,
                        cy = to.y,
                        radius = brushRadiusPx.roundToInt()
                    )
                } finally {
                    if (composite !== strokeComposite && !composite.isRecycled) {
                        composite.recycle()
                    }
                }
            }
            SketchToolMode.CLONE_STAMP -> {
                val delta = cloneStrokeDelta ?: return
                val sourceBmp = strokeComposite ?: compositeSketchLayers(immutableBaseBitmap, drawingLayer)
                try {
                    val shader = BitmapShader(sourceBmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                    val matrix = Matrix().apply { setTranslate(-delta.x, -delta.y) }
                    shader.setLocalMatrix(matrix)
                    val paint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
                        this.shader = shader
                        alpha = (brushOpacity * 255f).roundToInt().coerceIn(1, 255)
                        strokeWidth = brushRadiusPx * 2f
                        style = AndroidPaint.Style.STROKE
                        strokeCap = AndroidPaint.Cap.ROUND
                        if (brushFeatherPx > 0.5f) {
                            maskFilter = BlurMaskFilter(brushFeatherPx, BlurMaskFilter.Blur.NORMAL)
                        }
                    }
                    if (from == to) {
                        paint.style = AndroidPaint.Style.FILL
                        canvas.drawCircle(to.x, to.y, brushRadiusPx, paint)
                    } else {
                        canvas.drawLine(from.x, from.y, to.x, to.y, paint)
                    }
                } finally {
                    if (sourceBmp !== strokeComposite && !sourceBmp.isRecycled) {
                        sourceBmp.recycle()
                    }
                }
            }
            SketchToolMode.ERASER -> {
                applyDrawingLayerEraserStroke(
                    drawingLayer = drawingLayer,
                    fromX = from.x,
                    fromY = from.y,
                    toX = to.x,
                    toY = to.y,
                    radiusPx = brushRadiusPx,
                    featherPx = brushFeatherPx
                )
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
                    val snapshot = compositeSketchLayers(immutableBaseBitmap, drawingLayer)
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
                        selected = toolMode == SketchToolMode.ERASER,
                        onClick = { toolMode = SketchToolMode.ERASER },
                        label = { Text(stringResource(R.string.image_editor_sketch_tool_eraser)) }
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
                } else if (toolMode == SketchToolMode.ERASER) {
                    Text(
                        stringResource(R.string.image_editor_sketch_eraser_hint),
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
                    if (toolMode == SketchToolMode.BRUSH ||
                        toolMode == SketchToolMode.ERASER ||
                        toolMode == SketchToolMode.CLONE_STAMP
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                stringResource(
                                    R.string.image_editor_sketch_brush_feather,
                                    brushFeatherPx.roundToInt()
                                ),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFeatureSettings = "tnum"
                                ),
                                fontWeight = FontWeight.Medium
                            )
                            McaSlider(
                                value = brushFeatherPx,
                                onValueChange = { brushFeatherPx = it },
                                valueRange = 0f..24f
                            )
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
                    if (viewport.scale > 1.01f || viewport.offset != Offset.Zero) {
                        McaButton(
                            style = McaButtonStyle.Text,
                            onClick = { viewport = SketchViewportTransform() },
                            enabled = !saving,
                            modifier = Modifier.heightIn(min = 44.dp)
                        ) {
                            Text(stringResource(R.string.image_editor_sketch_reset_view))
                        }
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
                .clipToBounds()
                .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                .onSizeChanged { canvasSize = it }
                .semantics { contentDescription = canvasDescription }
                .pointerInput(
                    toolMode,
                    touchpadMode,
                    canvasSize,
                    brushRadiusPx,
                    brushOpacity,
                    brushFeatherPx,
                    activeColor,
                    cloneAnchor
                ) {
                    awaitEachGesture {
                        val firstDown = awaitFirstDown(requireUnconsumed = false)
                        val downTimeMs = SystemClock.uptimeMillis()
                        var activePointerId = firstDown.id
                        var movedPastSlop = false
                        var strokeUndoPushed = false
                        var inTransformGesture = false
                        var lastStrokePoint: Offset? = null
                        var prevTouchpadPos = firstDown.position
                        val strokeStartPos = firstDown.position

                        fun undoAccidentalInitialDotIfNeeded() {
                            val elapsed = SystemClock.uptimeMillis() - downTimeMs
                            if (strokeUndoPushed && !movedPastSlop && elapsed < 100L) {
                                revertAccidentalInitialStroke()
                                strokeUndoPushed = false
                            }
                        }

                        val startBmp = if (touchpadMode) {
                            touchpadCursor
                        } else {
                            viewPointToSketchBitmap(
                                firstDown.position,
                                canvasSize,
                                drawingLayer.width,
                                drawingLayer.height,
                                viewport
                            )
                        }

                        when {
                            touchpadMode -> {
                                when (toolMode) {
                                    SketchToolMode.EYEDROPPER -> sampleEyedropperAt(touchpadCursor)
                                    SketchToolMode.CLONE_STAMP -> {
                                        val anchor = cloneAnchor
                                        if (anchor == null) {
                                            cloneAnchor = touchpadCursor
                                        } else {
                                            beginStrokeCompositeIfNeeded()
                                            cloneStrokeDelta = Offset(anchor.x - touchpadCursor.x, anchor.y - touchpadCursor.y)
                                            pushUndoSnapshot()
                                            strokeUndoPushed = true
                                            lastStrokePoint = touchpadCursor
                                            paintSegment(touchpadCursor, touchpadCursor)
                                        }
                                    }
                                    else -> {
                                        beginStrokeCompositeIfNeeded()
                                        pushUndoSnapshot()
                                        strokeUndoPushed = true
                                        lastStrokePoint = touchpadCursor
                                        paintSegment(touchpadCursor, touchpadCursor)
                                    }
                                }
                            }
                            startBmp != null -> {
                                when (toolMode) {
                                    SketchToolMode.EYEDROPPER -> sampleEyedropperAt(startBmp)
                                    SketchToolMode.CLONE_STAMP -> Unit
                                    else -> {
                                        beginStrokeCompositeIfNeeded()
                                        pushUndoSnapshot()
                                        strokeUndoPushed = true
                                        lastStrokePoint = startBmp
                                        paintSegment(startBmp, startBmp)
                                    }
                                }
                            }
                        }

                        while (true) {
                            val event = awaitPointerEvent()
                            val pressedChanges = event.changes.filter { it.pressed }
                            if (pressedChanges.isEmpty()) {
                                if (!inTransformGesture && !touchpadMode &&
                                    toolMode == SketchToolMode.CLONE_STAMP && !movedPastSlop && startBmp != null
                                ) {
                                    cloneAnchor = startBmp
                                    cloneStrokeDelta = null
                                }
                                break
                            }
                            if (pressedChanges.size >= 2) {
                                if (!inTransformGesture) {
                                    inTransformGesture = true
                                    undoAccidentalInitialDotIfNeeded()
                                    lastStrokePoint = null
                                    cloneStrokeDelta = null
                                }
                                val zoomChange = event.calculateZoom()
                                val panChange = event.calculatePan()
                                val centroid = event.calculateCentroid(useCurrent = false)
                                viewport = applySketchViewportTransform(
                                    current = viewport,
                                    canvasSize = canvasSize,
                                    centroid = centroid,
                                    zoomChange = zoomChange,
                                    panChange = panChange
                                )
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                                continue
                            }
                            if (inTransformGesture) {
                                continue
                            }
                            val primary = event.changes.firstOrNull { it.id == activePointerId }
                                ?: pressedChanges.first().also {
                                    activePointerId = it.id
                                    prevTouchpadPos = it.position
                                }
                            if ((primary.position - strokeStartPos).getDistance() >= 10f) {
                                movedPastSlop = true
                            }
                            if (primary.positionChanged()) {
                                val currentPt = if (touchpadMode) {
                                    val delta = primary.position - prevTouchpadPos
                                    prevTouchpadPos = primary.position
                                    val fitScale = (min(
                                        canvasSize.width.toFloat() / max(1, drawingLayer.width).toFloat(),
                                        canvasSize.height.toFloat() / max(1, drawingLayer.height).toFloat()
                                    ).coerceAtLeast(0.01f)) * viewport.scale
                                    val next = Offset(
                                        (touchpadCursor.x + delta.x / fitScale)
                                            .coerceIn(0f, (drawingLayer.width - 1).toFloat()),
                                        (touchpadCursor.y + delta.y / fitScale)
                                            .coerceIn(0f, (drawingLayer.height - 1).toFloat())
                                    )
                                    touchpadCursor = next
                                    next
                                } else {
                                    viewPointToSketchBitmap(
                                        primary.position,
                                        canvasSize,
                                        drawingLayer.width,
                                        drawingLayer.height,
                                        viewport
                                    )
                                }
                                if (currentPt != null) {
                                    if (toolMode == SketchToolMode.EYEDROPPER) {
                                        sampleEyedropperAt(currentPt)
                                    } else {
                                        if (toolMode == SketchToolMode.CLONE_STAMP && !strokeUndoPushed) {
                                            val anchor = cloneAnchor
                                            if (anchor != null) {
                                                beginStrokeCompositeIfNeeded()
                                                cloneStrokeDelta = Offset(
                                                    anchor.x - (startBmp?.x ?: currentPt.x),
                                                    anchor.y - (startBmp?.y ?: currentPt.y)
                                                )
                                                pushUndoSnapshot()
                                                strokeUndoPushed = true
                                                lastStrokePoint = startBmp ?: currentPt
                                            }
                                        }
                                        val prev = lastStrokePoint ?: currentPt
                                        paintSegment(prev, currentPt)
                                        lastStrokePoint = currentPt
                                    }
                                }
                                primary.consume()
                            }
                        }
                        endStrokeCleanup()
                    }
                }
        ) {
            val darkTheme = LocalMcaDarkTheme.current
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = viewport.scale
                        scaleY = viewport.scale
                        translationX = viewport.offset.x
                        translationY = viewport.offset.y
                    }
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val scale = min(
                        size.width / max(1, drawingLayer.width).toFloat(),
                        size.height / max(1, drawingLayer.height).toFloat()
                    )
                    val drawnW = drawingLayer.width * scale
                    val drawnH = drawingLayer.height * scale
                    val padX = (size.width - drawnW) / 2f
                    val padY = (size.height - drawnH) / 2f
                    val tilePx = 12.dp.toPx().coerceAtLeast(8f)
                    val lightTile = if (darkTheme) Color(0xFF282C34) else Color(0xFFF3F4F6)
                    val darkTile = if (darkTheme) Color(0xFF1E222A) else Color(0xFFE1E4E8)
                    val cols = (drawnW / tilePx).toInt() + 1
                    val rows = (drawnH / tilePx).toInt() + 1
                    for (r in 0 until rows) {
                        val y = padY + r * tilePx
                        val h = min(tilePx, padY + drawnH - y)
                        if (h <= 0f) continue
                        for (c in 0 until cols) {
                            val x = padX + c * tilePx
                            val w = min(tilePx, padX + drawnW - x)
                            if (w <= 0f) continue
                            drawRect(
                                color = if ((r + c) % 2 == 0) lightTile else darkTile,
                                topLeft = Offset(x, y),
                                size = Size(w, h)
                            )
                        }
                    }
                }
                val baseImageBitmap = remember(immutableBaseBitmap) {
                    immutableBaseBitmap.asImageBitmap()
                }
                Image(
                    bitmap = baseImageBitmap,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
                val frameTick = renderVersion
                val layerImageBitmap = remember(drawingLayer, frameTick) {
                    drawingLayer.asImageBitmap()
                }
                Image(
                    bitmap = layerImageBitmap,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
            }
            Canvas(modifier = Modifier.fillMaxSize()) {
                val scale = (min(
                    size.width / max(1, drawingLayer.width).toFloat(),
                    size.height / max(1, drawingLayer.height).toFloat()
                )) * viewport.scale
                cloneAnchor?.let { anchor ->
                    val v = sketchBitmapToViewPoint(
                        bmpPoint = anchor,
                        canvasSize = canvasSize,
                        bitmapWidth = drawingLayer.width,
                        bitmapHeight = drawingLayer.height,
                        viewport = viewport
                    )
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
                    val v = sketchBitmapToViewPoint(
                        bmpPoint = touchpadCursor,
                        canvasSize = canvasSize,
                        bitmapWidth = drawingLayer.width,
                        bitmapHeight = drawingLayer.height,
                        viewport = viewport
                    )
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

internal fun applySketchEraserStroke(
    bitmap: Bitmap,
    fromX: Float,
    fromY: Float,
    toX: Float,
    toY: Float,
    radiusPx: Float
) {
    val r = radiusPx.coerceAtLeast(1f)
    val left = (min(fromX, toX) - r).toInt().coerceIn(0, bitmap.width - 1)
    val top = (min(fromY, toY) - r).toInt().coerceIn(0, bitmap.height - 1)
    val right = (max(fromX, toX) + r).toInt().coerceIn(left, bitmap.width - 1) + 1
    val bottom = (max(fromY, toY) + r).toInt().coerceIn(top, bitmap.height - 1) + 1
    val w = (right - left).coerceAtMost(bitmap.width - left)
    val h = (bottom - top).coerceAtMost(bitmap.height - top)
    if (w <= 0 || h <= 0) return

    val pixels = IntArray(w * h)
    bitmap.getPixels(pixels, 0, w, left, top, w, h)
    val dx = toX - fromX
    val dy = toY - fromY
    val segLenSq = dx * dx + dy * dy
    val rSq = r * r

    for (py in 0 until h) {
        val y = (top + py).toFloat()
        val rowOffset = py * w
        for (px in 0 until w) {
            val x = (left + px).toFloat()
            val distSq = if (segLenSq <= 1e-6f) {
                val ox = x - toX
                val oy = y - toY
                ox * ox + oy * oy
            } else {
                val t = (((x - fromX) * dx + (y - fromY) * dy) / segLenSq).coerceIn(0f, 1f)
                val cx = fromX + t * dx
                val cy = fromY + t * dy
                val ox = x - cx
                val oy = y - cy
                ox * ox + oy * oy
            }
            if (distSq <= rSq) {
                pixels[rowOffset + px] = AndroidColor.TRANSPARENT
            }
        }
    }
    bitmap.setPixels(pixels, 0, w, left, top, w, h)
}
