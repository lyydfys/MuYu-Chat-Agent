package com.muyuchat.feature.chat

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint as AndroidPaint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal const val SKETCH_MIN_VIEWPORT_SCALE = 1f
internal const val SKETCH_MAX_VIEWPORT_SCALE = 8f

internal data class SketchViewportTransform(
    val scale: Float = 1f,
    val offset: Offset = Offset.Zero
) {
    fun clamped(canvasSize: IntSize): SketchViewportTransform {
        val clampedScale = scale.coerceIn(SKETCH_MIN_VIEWPORT_SCALE, SKETCH_MAX_VIEWPORT_SCALE)
        if (clampedScale <= 1.001f || canvasSize.width <= 0 || canvasSize.height <= 0) {
            return SketchViewportTransform(scale = 1f, offset = Offset.Zero)
        }
        val maxOffsetX = canvasSize.width * (clampedScale - 1f) * 0.75f
        val maxOffsetY = canvasSize.height * (clampedScale - 1f) * 0.75f
        return SketchViewportTransform(
            scale = clampedScale,
            offset = Offset(
                x = offset.x.coerceIn(-maxOffsetX, maxOffsetX),
                y = offset.y.coerceIn(-maxOffsetY, maxOffsetY)
            )
        )
    }
}

internal fun applySketchViewportTransform(
    current: SketchViewportTransform,
    canvasSize: IntSize,
    centroid: Offset,
    zoomChange: Float,
    panChange: Offset
): SketchViewportTransform {
    if (canvasSize.width <= 0 || canvasSize.height <= 0) return current
    val oldScale = current.scale.coerceIn(SKETCH_MIN_VIEWPORT_SCALE, SKETCH_MAX_VIEWPORT_SCALE)
    val newScale = (oldScale * zoomChange).coerceIn(SKETCH_MIN_VIEWPORT_SCALE, SKETCH_MAX_VIEWPORT_SCALE)
    val center = Offset(canvasSize.width / 2f, canvasSize.height / 2f)
    val ratio = if (oldScale > 0f) newScale / oldScale else 1f
    val rawOffset = (centroid - center + panChange) - (centroid - center - current.offset) * ratio
    return SketchViewportTransform(scale = newScale, offset = rawOffset).clamped(canvasSize)
}

internal fun viewPointToSketchBitmap(
    viewPoint: Offset,
    canvasSize: IntSize,
    bitmapWidth: Int,
    bitmapHeight: Int,
    viewport: SketchViewportTransform
): Offset? {
    if (canvasSize.width <= 0 || canvasSize.height <= 0 || bitmapWidth <= 0 || bitmapHeight <= 0) {
        return null
    }
    val fitScale = min(
        canvasSize.width.toFloat() / bitmapWidth.toFloat(),
        canvasSize.height.toFloat() / bitmapHeight.toFloat()
    )
    if (fitScale <= 0f) return null
    val center = Offset(canvasSize.width / 2f, canvasSize.height / 2f)
    val unscaled = (viewPoint - center - viewport.offset) / viewport.scale.coerceAtLeast(1f) + center
    val padX = (canvasSize.width - bitmapWidth * fitScale) / 2f
    val padY = (canvasSize.height - bitmapHeight * fitScale) / 2f
    val bx = ((unscaled.x - padX) / fitScale).coerceIn(0f, (bitmapWidth - 1).toFloat())
    val by = ((unscaled.y - padY) / fitScale).coerceIn(0f, (bitmapHeight - 1).toFloat())
    return Offset(bx, by)
}

internal fun sketchBitmapToViewPoint(
    bmpPoint: Offset,
    canvasSize: IntSize,
    bitmapWidth: Int,
    bitmapHeight: Int,
    viewport: SketchViewportTransform
): Offset {
    if (canvasSize.width <= 0 || canvasSize.height <= 0 || bitmapWidth <= 0 || bitmapHeight <= 0) {
        return Offset.Zero
    }
    val fitScale = min(
        canvasSize.width.toFloat() / bitmapWidth.toFloat(),
        canvasSize.height.toFloat() / bitmapHeight.toFloat()
    )
    val padX = (canvasSize.width - bitmapWidth * fitScale) / 2f
    val padY = (canvasSize.height - bitmapHeight * fitScale) / 2f
    val unscaledX = padX + bmpPoint.x * fitScale
    val unscaledY = padY + bmpPoint.y * fitScale
    val centerX = canvasSize.width / 2f
    val centerY = canvasSize.height / 2f
    return Offset(
        x = centerX + (unscaledX - centerX) * viewport.scale + viewport.offset.x,
        y = centerY + (unscaledY - centerY) * viewport.scale + viewport.offset.y
    )
}

internal fun compositeSketchLayers(baseBitmap: Bitmap, drawingLayer: Bitmap): Bitmap {
    val composite = baseBitmap.copy(Bitmap.Config.ARGB_8888, true)
    AndroidCanvas(composite).drawBitmap(drawingLayer, 0f, 0f, AndroidPaint(AndroidPaint.FILTER_BITMAP_FLAG))
    return composite
}

internal fun sampleCompositePixel(baseBitmap: Bitmap, drawingLayer: Bitmap, x: Int, y: Int): Int {
    val px = x.coerceIn(0, max(0, baseBitmap.width - 1))
    val py = y.coerceIn(0, max(0, baseBitmap.height - 1))
    val top = drawingLayer.getPixel(px, py)
    val topA = AndroidColor.alpha(top)
    if (topA == 255) return top
    val base = baseBitmap.getPixel(px, py)
    if (topA == 0) return base
    val invA = 255 - topA
    val r = (AndroidColor.red(top) * topA + AndroidColor.red(base) * invA) / 255
    val g = (AndroidColor.green(top) * topA + AndroidColor.green(base) * invA) / 255
    val b = (AndroidColor.blue(top) * topA + AndroidColor.blue(base) * invA) / 255
    return AndroidColor.argb(255, r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255))
}

internal fun applyDrawingLayerEraserStroke(
    drawingLayer: Bitmap,
    fromX: Float,
    fromY: Float,
    toX: Float,
    toY: Float,
    radiusPx: Float,
    featherPx: Float
) {
    if (featherPx <= 0.5f) {
        applySketchEraserStroke(
            bitmap = drawingLayer,
            fromX = fromX,
            fromY = fromY,
            toX = toX,
            toY = toY,
            radiusPx = radiusPx
        )
        return
    }
    val canvas = AndroidCanvas(drawingLayer)
    val paint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.BLACK
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
        maskFilter = BlurMaskFilter(featherPx, BlurMaskFilter.Blur.NORMAL)
        strokeWidth = radiusPx * 2f
        style = AndroidPaint.Style.STROKE
        strokeCap = AndroidPaint.Cap.ROUND
        strokeJoin = AndroidPaint.Join.ROUND
    }
    if (fromX == toX && fromY == toY) {
        paint.style = AndroidPaint.Style.FILL
        canvas.drawCircle(toX, toY, radiusPx, paint)
    } else {
        canvas.drawLine(fromX, fromY, toX, toY, paint)
    }
}

internal fun applyCompositeBlurStamp(
    compositeSource: Bitmap,
    drawingLayer: Bitmap,
    cx: Float,
    cy: Float,
    radius: Int
) {
    val r = radius.coerceIn(4, 96)
    val left = (cx.roundToInt() - r).coerceIn(0, compositeSource.width - 1)
    val top = (cy.roundToInt() - r).coerceIn(0, compositeSource.height - 1)
    val right = (cx.roundToInt() + r).coerceIn(left + 1, compositeSource.width)
    val bottom = (cy.roundToInt() + r).coerceIn(top + 1, compositeSource.height)
    val w = right - left
    val h = bottom - top
    if (w < 3 || h < 3) return

    val src = IntArray(w * h)
    val dst = IntArray(w * h)
    compositeSource.getPixels(src, 0, w, left, top, w, h)
    drawingLayer.getPixels(dst, 0, w, left, top, w, h)
    val rSq = (r * r).toFloat()
    val kernel = 2
    for (y in 0 until h) {
        val dy = (top + y) - cy
        for (x in 0 until w) {
            val dx = (left + x) - cx
            val idx = y * w + x
            if (dx * dx + dy * dy > rSq) {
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
    drawingLayer.setPixels(dst, 0, w, left, top, w, h)
}
