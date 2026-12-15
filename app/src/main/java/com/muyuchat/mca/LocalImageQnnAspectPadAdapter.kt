package com.muyuchat.mca

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

/**
 * Centered `1024×1024` aspect-ratio padded inpaint adapter for fixed-1024 QNN SDXL / Anima graphs.
 *
 * When a QNN SDXL bundle exposes `vae_encoder.bin`, non-square aspect ratios (e.g. 768×1024,
 * 1024×768, 576×1024, 1024×576, 640×1024, 1024×640) run as a centered repaint box inside the
 * native 1024×1024 latent grid with a neutral mid-gray letterbox preserve border, then auto-crop
 * cleanly back to the exact requested dimensions on both previews and final PNG outputs.
 */
internal data class QnnAspectPadGeometry(
    val canvasSize: Int,
    val targetWidth: Int,
    val targetHeight: Int,
    val offsetX: Int,
    val offsetY: Int
) {
    val activeRect: Rect
        get() = Rect(offsetX, offsetY, offsetX + targetWidth, offsetY + targetHeight)
}

internal data class QnnAspectPaddedFiles(
    val geometry: QnnAspectPadGeometry,
    val paddedSourceFile: File,
    val paddedMaskFile: File
)

internal object LocalImageQnnAspectPadAdapter {
    const val FIXED_SDXL_CANVAS_SIZE = 1_024
    private const val NEUTRAL_GRAY_COLOR = 0xFF7F7F7F.toInt()

    fun computeGeometryOrNull(
        canvasSize: Int,
        requestedWidth: Int,
        requestedHeight: Int
    ): QnnAspectPadGeometry? {
        if (canvasSize <= 0) return null
        if (requestedWidth == canvasSize && requestedHeight == canvasSize) return null
        if (requestedWidth !in 256..canvasSize || requestedHeight !in 256..canvasSize) return null
        if (requestedWidth % 64 != 0 || requestedHeight % 64 != 0) return null
        val offsetX = (canvasSize - requestedWidth) / 2
        val offsetY = (canvasSize - requestedHeight) / 2
        return QnnAspectPadGeometry(
            canvasSize = canvasSize,
            targetWidth = requestedWidth,
            targetHeight = requestedHeight,
            offsetX = offsetX,
            offsetY = offsetY
        )
    }

    /**
     * Fits a non-square source image aspect ratio cleanly inside a fixed square canvas (e.g.
     * `1024×1024`) with multiples of 8 so fixed-graph QNN `IMG2IMG`/`INPAINT` runs letterbox the
     * active region on neutral gray / black-preserved borders and crop back to the source ratio.
     */
    fun computeGeometryFromInputAspectOrNull(
        canvasSize: Int,
        inputWidth: Int,
        inputHeight: Int
    ): QnnAspectPadGeometry? {
        if (canvasSize <= 0 || inputWidth <= 0 || inputHeight <= 0) return null
        if (inputWidth == inputHeight) return null
        val targetWidth: Int
        val targetHeight: Int
        if (inputWidth > inputHeight) {
            targetWidth = canvasSize
            val scaledH = (canvasSize.toDouble() * inputHeight.toDouble() / inputWidth.toDouble()).toInt()
            targetHeight = ((scaledH / 8) * 8).coerceIn(64, canvasSize)
        } else {
            targetHeight = canvasSize
            val scaledW = (canvasSize.toDouble() * inputWidth.toDouble() / inputHeight.toDouble()).toInt()
            targetWidth = ((scaledW / 8) * 8).coerceIn(64, canvasSize)
        }
        if (targetWidth == canvasSize && targetHeight == canvasSize) return null
        val offsetX = (canvasSize - targetWidth) / 2
        val offsetY = (canvasSize - targetHeight) / 2
        return QnnAspectPadGeometry(
            canvasSize = canvasSize,
            targetWidth = targetWidth,
            targetHeight = targetHeight,
            offsetX = offsetX,
            offsetY = offsetY
        )
    }

    /**
     * Prepares `1024×1024` padded source + mask PNGs for a centered non-square QNN SDXL run.
     *
     * - For `TEXT_TO_IMAGE`: fills source with neutral mid-gray (`0x7F7F7F`) and mask with black
     *   border + white centered `targetWidth × targetHeight` repaint box.
     * - For `IMG2IMG` / `INPAINT`: places `existingSourceFile` (scaled to `targetWidth × targetHeight`)
     *   centered on the gray canvas, and merges any `existingMaskFile` inside the active box while
     *   keeping the outer border black (preserve).
     */
    fun preparePaddedInpaintFiles(
        outputDir: File,
        requestToken: String,
        geometry: QnnAspectPadGeometry,
        existingSourceFile: File? = null,
        existingMaskFile: File? = null
    ): QnnAspectPaddedFiles {
        outputDir.mkdirs()
        val canvasSize = geometry.canvasSize
        val paddedSource = Bitmap.createBitmap(canvasSize, canvasSize, Bitmap.Config.ARGB_8888)
        val paddedMask = Bitmap.createBitmap(canvasSize, canvasSize, Bitmap.Config.ARGB_8888)
        try {
            val sourceCanvas = Canvas(paddedSource)
            sourceCanvas.drawColor(NEUTRAL_GRAY_COLOR)
            if (existingSourceFile != null && existingSourceFile.isFile) {
                val decoded = BitmapFactory.decodeFile(existingSourceFile.absolutePath)
                if (decoded != null) {
                    try {
                        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
                        sourceCanvas.drawBitmap(decoded, null, geometry.activeRect, paint)
                    } finally {
                        if (!decoded.isRecycled) decoded.recycle()
                    }
                }
            }

            val maskCanvas = Canvas(paddedMask)
            maskCanvas.drawColor(Color.BLACK)
            if (existingMaskFile != null && existingMaskFile.isFile) {
                val decodedMask = BitmapFactory.decodeFile(existingMaskFile.absolutePath)
                if (decodedMask != null) {
                    try {
                        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
                        maskCanvas.drawBitmap(decodedMask, null, geometry.activeRect, paint)
                    } finally {
                        if (!decodedMask.isRecycled) decodedMask.recycle()
                    }
                }
            } else {
                val whitePaint = Paint().apply { color = Color.WHITE }
                maskCanvas.drawRect(geometry.activeRect, whitePaint)
            }

            val sourceOut = File(outputDir, "$requestToken.aspect-pad-src.png")
            val maskOut = File(outputDir, "$requestToken.aspect-pad-mask.png")
            FileOutputStream(sourceOut).use { stream ->
                paddedSource.compress(Bitmap.CompressFormat.PNG, 100, stream)
            }
            FileOutputStream(maskOut).use { stream ->
                paddedMask.compress(Bitmap.CompressFormat.PNG, 100, stream)
            }
            return QnnAspectPaddedFiles(
                geometry = geometry,
                paddedSourceFile = sourceOut,
                paddedMaskFile = maskOut
            )
        } finally {
            if (!paddedSource.isRecycled) paddedSource.recycle()
            if (!paddedMask.isRecycled) paddedMask.recycle()
        }
    }

    /**
     * Crops a generated `1024×1024` PNG byte buffer to the exact centered `targetWidth × targetHeight`
     * frame, returning lossless PNG bytes.
     */
    fun cropPngBytes(
        pngBytes: ByteArray,
        geometry: QnnAspectPadGeometry
    ): ByteArray {
        val decoded = BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.size)
            ?: return pngBytes
        try {
            if (decoded.width < geometry.offsetX + geometry.targetWidth ||
                decoded.height < geometry.offsetY + geometry.targetHeight
            ) {
                return pngBytes
            }
            val cropped = Bitmap.createBitmap(
                decoded,
                geometry.offsetX,
                geometry.offsetY,
                geometry.targetWidth,
                geometry.targetHeight
            )
            try {
                val out = ByteArrayOutputStream()
                cropped.compress(Bitmap.CompressFormat.PNG, 100, out)
                return out.toByteArray()
            } finally {
                if (!cropped.isRecycled) cropped.recycle()
            }
        } finally {
            if (!decoded.isRecycled) decoded.recycle()
        }
    }
}
