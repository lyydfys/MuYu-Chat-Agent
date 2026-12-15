package com.muyuchat.mca

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.io.FileOutputStream
import kotlin.math.floor

/**
 * Clean-room RGBA alpha channel preserver for 2x-4x super-resolution pipelines.
 * Both ESRGAN NPU/QNN and CPU/OpenCL native runners operate in 3-channel RGB;
 * when the input image carries non-opaque alpha pixels (e.g. Qwen 2.1 transparent PNGs),
 * we capture the unpremultiplied alpha plane before upscaling, bilinear-scale it to match
 * the upscaled RGB frame, and composite a lossless 4-channel RGBA PNG output.
 */
internal object LocalImageUpscaleAlphaPreserver {

    internal class ExtractedAlphaPlane(
        val width: Int,
        val height: Int,
        val alphaBytes: ByteArray
    )

    internal fun extractAlphaPlaneFromArgbPixels(
        argbPixels: IntArray,
        width: Int,
        height: Int
    ): ExtractedAlphaPlane? {
        if (width <= 0 || height <= 0) return null
        val expected = width.toLong() * height.toLong()
        if (expected <= 0L || argbPixels.size.toLong() != expected) return null
        var hasTransparency = false
        val alphaBytes = ByteArray(argbPixels.size)
        for (i in argbPixels.indices) {
            val a = (argbPixels[i] ushr 24) and 0xFF
            alphaBytes[i] = a.toByte()
            if (a != 0xFF) hasTransparency = true
        }
        return if (hasTransparency) ExtractedAlphaPlane(width, height, alphaBytes) else null
    }

    internal fun bilinearScaleAlphaPlane(
        srcAlpha: ByteArray,
        srcW: Int,
        srcH: Int,
        dstW: Int,
        dstH: Int
    ): ByteArray {
        require(srcW > 0 && srcH > 0 && dstW > 0 && dstH > 0) {
            "Alpha plane scaling dimensions must be positive."
        }
        require(srcAlpha.size == srcW * srcH) {
            "Source alpha plane size mismatch."
        }
        if (srcW == dstW && srcH == dstH) return srcAlpha.copyOf()
        val dst = ByteArray(dstW * dstH)
        val xScale = srcW.toDouble() / dstW.toDouble()
        val yScale = srcH.toDouble() / dstH.toDouble()
        val maxSx = srcW - 1
        val maxSy = srcH - 1
        for (dy in 0 until dstH) {
            val fy = ((dy + 0.5) * yScale - 0.5).coerceIn(0.0, maxSy.toDouble())
            val y0 = floor(fy).toInt().coerceIn(0, maxSy)
            val y1 = (y0 + 1).coerceAtMost(maxSy)
            val wy = fy - y0
            val row0 = y0 * srcW
            val row1 = y1 * srcW
            val dstRow = dy * dstW
            for (dx in 0 until dstW) {
                val fx = ((dx + 0.5) * xScale - 0.5).coerceIn(0.0, maxSx.toDouble())
                val x0 = floor(fx).toInt().coerceAtMost(maxSx)
                val x1 = (x0 + 1).coerceAtMost(maxSx)
                val wx = fx - x0
                val a00 = srcAlpha[row0 + x0].toInt() and 0xFF
                val a10 = srcAlpha[row0 + x1].toInt() and 0xFF
                val a01 = srcAlpha[row1 + x0].toInt() and 0xFF
                val a11 = srcAlpha[row1 + x1].toInt() and 0xFF
                val top = a00 + (a10 - a00) * wx
                val bot = a01 + (a11 - a01) * wx
                val v = (top + (bot - top) * wy + 0.5).toInt().coerceIn(0, 255)
                dst[dstRow + dx] = v.toByte()
            }
        }
        return dst
    }

    internal fun mergeRgbAndAlphaPixels(
        rgbPixels: IntArray,
        scaledAlpha: ByteArray
    ): IntArray {
        require(rgbPixels.size == scaledAlpha.size) {
            "RGB pixel buffer and alpha plane length must match."
        }
        val out = IntArray(rgbPixels.size)
        for (i in rgbPixels.indices) {
            val a = scaledAlpha[i].toInt() and 0xFF
            out[i] = (a shl 24) or (rgbPixels[i] and 0x00FFFFFF)
        }
        return out
    }

    fun extractTransparentAlphaOrNull(inputFile: File): ExtractedAlphaPlane? {
        if (!inputFile.isFile || !inputFile.canRead()) return null
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inPremultiplied = false
        }
        val bitmap = BitmapFactory.decodeFile(inputFile.path, opts) ?: return null
        return try {
            if (!bitmap.hasAlpha() || bitmap.width <= 0 || bitmap.height <= 0) {
                null
            } else {
                val w = bitmap.width
                val h = bitmap.height
                val pixels = IntArray(w * h)
                bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
                extractAlphaPlaneFromArgbPixels(pixels, w, h)
            }
        } finally {
            bitmap.recycle()
        }
    }

    fun reapplyUpscaledAlphaIfPresent(
        rgbPngFile: File,
        extractedAlpha: ExtractedAlphaPlane?,
        outFile: File
    ): File {
        if (extractedAlpha == null) return rgbPngFile
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inPremultiplied = false
        }
        val rgbBitmap = BitmapFactory.decodeFile(rgbPngFile.path, opts)
            ?: error("Unable to decode upscaled RGB PNG for RGBA alpha merge.")
        val actualW: Int
        val actualH: Int
        val rgbPixels: IntArray
        try {
            actualW = rgbBitmap.width
            actualH = rgbBitmap.height
            rgbPixels = IntArray(actualW * actualH)
            rgbBitmap.getPixels(rgbPixels, 0, actualW, 0, 0, actualW, actualH)
        } finally {
            rgbBitmap.recycle()
        }

        val scaledAlpha = bilinearScaleAlphaPlane(
            srcAlpha = extractedAlpha.alphaBytes,
            srcW = extractedAlpha.width,
            srcH = extractedAlpha.height,
            dstW = actualW,
            dstH = actualH
        )
        val mergedPixels = mergeRgbAndAlphaPixels(rgbPixels, scaledAlpha)
        val rgbaBitmap = Bitmap.createBitmap(actualW, actualH, Bitmap.Config.ARGB_8888)
        try {
            rgbaBitmap.setPixels(mergedPixels, 0, actualW, 0, 0, actualW, actualH)
            FileOutputStream(outFile).use { stream ->
                check(rgbaBitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) {
                    "Unable to encode RGBA lossless PNG output."
                }
                stream.fd.sync()
            }
        } finally {
            rgbaBitmap.recycle()
        }
        return outFile
    }
}
