package com.muyuchat.mca

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import org.json.JSONObject

/**
 * Localized crop-region inpaint + 3-4 Chamfer Distance Transform feathered seamless stitch.
 *
 * When a user paints a localized mask on a high-resolution photo, cropping around the masked
 * bounding box (+25% context margin snapped to the model's aspect ratio) dedicates 100% of the
 * diffusion latent resolution to the masked subject, then feathers the generated patch smoothly
 * back onto the untouched full-resolution original with mathematically zero crop-boundary seam.
 */
internal data class InpaintCropRegion(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val sourceWidth: Int,
    val sourceHeight: Int
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top

    fun toAndroidRect(): Rect = Rect(left, top, right, bottom)
}

internal data class CroppedInpaintFiles(
    val region: InpaintCropRegion,
    val croppedSourceFile: File,
    val croppedMaskFile: File,
    val fullSourceFile: File
)

internal object ImageInpaintCropStitch {
    private const val FULL_FRAME_COVERAGE_THRESHOLD = 0.85
    private const val CONTEXT_MARGIN_RATIO = 0.25f
    private const val CHAMFER_INF = 1_000_000

    /**
     * Pure JVM-testable crop region computation over a flat `[sourceWidth * sourceHeight]` grayscale
     * mask array (`> 127` means repaint). Returns `null` if no mask pixels exist or if the padded
     * crop box already covers >= 85% of the source frame.
     */
    fun computeCropRegionFromMaskBytes(
        sourceWidth: Int,
        sourceHeight: Int,
        maskGrayscale: ByteArray,
        targetWidth: Int,
        targetHeight: Int,
        contextMarginRatio: Float = CONTEXT_MARGIN_RATIO
    ): InpaintCropRegion? {
        if (sourceWidth <= 0 || sourceHeight <= 0 || targetWidth <= 0 || targetHeight <= 0) return null
        if (maskGrayscale.size < sourceWidth * sourceHeight) return null

        var minX = sourceWidth
        var minY = sourceHeight
        var maxX = -1
        var maxY = -1
        for (y in 0 until sourceHeight) {
            val rowOffset = y * sourceWidth
            for (x in 0 until sourceWidth) {
                val value = maskGrayscale[rowOffset + x].toInt() and 0xFF
                if (value > 127) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        if (maxX < minX || maxY < minY) return null

        val maskW = (maxX - minX + 1).toFloat()
        val maskH = (maxY - minY + 1).toFloat()
        val padX = max(16f, maskW * contextMarginRatio)
        val padY = max(16f, maskH * contextMarginRatio)

        var desiredW = min(sourceWidth.toFloat(), maskW + 2f * padX)
        var desiredH = min(sourceHeight.toFloat(), maskH + 2f * padY)
        val targetAspect = targetWidth.toFloat() / targetHeight.toFloat()
        val currentAspect = desiredW / desiredH
        if (currentAspect < targetAspect) {
            desiredW = min(sourceWidth.toFloat(), desiredH * targetAspect)
        } else if (currentAspect > targetAspect) {
            desiredH = min(sourceHeight.toFloat(), desiredW / targetAspect)
        }

        val cropW = desiredW.roundToInt().coerceIn(1, sourceWidth)
        val cropH = desiredH.roundToInt().coerceIn(1, sourceHeight)
        val coverage = (cropW.toLong() * cropH.toLong()).toDouble() /
            (sourceWidth.toLong() * sourceHeight.toLong()).toDouble()
        if (coverage >= FULL_FRAME_COVERAGE_THRESHOLD) return null

        val centerX = (minX + maxX + 1) / 2f
        val centerY = (minY + maxY + 1) / 2f
        val left = floor(centerX - cropW / 2f).toInt().coerceIn(0, sourceWidth - cropW)
        val top = floor(centerY - cropH / 2f).toInt().coerceIn(0, sourceHeight - cropH)
        return InpaintCropRegion(
            left = left,
            top = top,
            right = left + cropW,
            bottom = top + cropH,
            sourceWidth = sourceWidth,
            sourceHeight = sourceHeight
        )
    }

    /**
     * Pure JVM-testable 2-pass `3-4` Chamfer distance transform + smoothstep feather alpha map.
     *
     * - Outside the mask (`mask <= 127`): alpha is `0.0f` (100% original full-res pixel preserved).
     * - Inside the mask: distance inward from any non-mask pixel or interior crop border is
     *   measured in `3-4` Chamfer metric (normalized by 3.0) and mapped via cubic smoothstep
     *   `3t^2 - 2t^3` over `featherRadiusPx` so transitions are C1-continuous and interior crop
     *   boundaries always fade smoothly to `0.0f` (zero rectangular seam).
     */
    fun computeChamferFeatherAlpha(
        width: Int,
        height: Int,
        maskGrayscale: ByteArray,
        featherRadiusPx: Int,
        clampLeftBorder: Boolean = false,
        clampTopBorder: Boolean = false,
        clampRightBorder: Boolean = false,
        clampBottomBorder: Boolean = false
    ): FloatArray {
        val total = width * height
        if (width <= 0 || height <= 0 || maskGrayscale.size < total) return FloatArray(0)
        val dist = IntArray(total) { CHAMFER_INF }

        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                val idx = row + x
                val inMask = (maskGrayscale[idx].toInt() and 0xFF) > 127
                val onClampedEdge = (clampLeftBorder && x == 0) ||
                    (clampRightBorder && x == width - 1) ||
                    (clampTopBorder && y == 0) ||
                    (clampBottomBorder && y == height - 1)
                if (!inMask || onClampedEdge) {
                    dist[idx] = 0
                }
            }
        }

        // Forward pass (top-left -> bottom-right)
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                val idx = row + x
                var d = dist[idx]
                if (d == 0) continue
                if (x > 0) d = min(d, dist[idx - 1] + 3)
                if (y > 0) {
                    val up = idx - width
                    d = min(d, dist[up] + 3)
                    if (x > 0) d = min(d, dist[up - 1] + 4)
                    if (x + 1 < width) d = min(d, dist[up + 1] + 4)
                }
                dist[idx] = d
            }
        }

        // Backward pass (bottom-right -> top-left)
        for (y in height - 1 downTo 0) {
            val row = y * width
            for (x in width - 1 downTo 0) {
                val idx = row + x
                var d = dist[idx]
                if (d == 0) continue
                if (x + 1 < width) d = min(d, dist[idx + 1] + 3)
                if (y + 1 < height) {
                    val down = idx + width
                    d = min(d, dist[down] + 3)
                    if (x > 0) d = min(d, dist[down - 1] + 4)
                    if (x + 1 < width) d = min(d, dist[down + 1] + 4)
                }
                dist[idx] = d
            }
        }

        val radiusScaled = max(1f, featherRadiusPx * 3f)
        val alpha = FloatArray(total)
        for (i in 0 until total) {
            val d = dist[i]
            if (d <= 0) {
                alpha[i] = 0f
            } else {
                val t = (d.toFloat() / radiusScaled).coerceIn(0f, 1f)
                alpha[i] = t * t * (3f - 2f * t)
            }
        }
        return alpha
    }

    fun prepareCroppedInpaintFiles(
        outputDir: File,
        requestToken: String,
        fullSourceFile: File,
        fullMaskFile: File,
        targetWidth: Int,
        targetHeight: Int
    ): CroppedInpaintFiles? {
        if (!fullSourceFile.isFile || !fullMaskFile.isFile) return null
        val srcBitmap = BitmapFactory.decodeFile(fullSourceFile.absolutePath) ?: return null
        val maskBitmapRaw = BitmapFactory.decodeFile(fullMaskFile.absolutePath)
        if (maskBitmapRaw == null) {
            srcBitmap.recycle()
            return null
        }
        val maskBitmap = if (maskBitmapRaw.width == srcBitmap.width && maskBitmapRaw.height == srcBitmap.height) {
            maskBitmapRaw
        } else {
            Bitmap.createScaledBitmap(maskBitmapRaw, srcBitmap.width, srcBitmap.height, false).also {
                maskBitmapRaw.recycle()
            }
        }
        try {
            val w = srcBitmap.width
            val h = srcBitmap.height
            val pixels = IntArray(w * h)
            maskBitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            val maskBytes = ByteArray(w * h) { i ->
                val p = pixels[i]
                val lum = (Color.red(p) * 299 + Color.green(p) * 587 + Color.blue(p) * 114) / 1000
                lum.toByte()
            }
            val region = computeCropRegionFromMaskBytes(
                sourceWidth = w,
                sourceHeight = h,
                maskGrayscale = maskBytes,
                targetWidth = targetWidth,
                targetHeight = targetHeight
            ) ?: return null

            outputDir.mkdirs()
            val croppedSrc = Bitmap.createBitmap(srcBitmap, region.left, region.top, region.width, region.height)
            val croppedMask = Bitmap.createBitmap(maskBitmap, region.left, region.top, region.width, region.height)
            try {
                val srcOut = File(outputDir, "$requestToken.crop-src.png")
                val maskOut = File(outputDir, "$requestToken.crop-mask.png")
                FileOutputStream(srcOut).use { croppedSrc.compress(Bitmap.CompressFormat.PNG, 100, it) }
                FileOutputStream(maskOut).use { croppedMask.compress(Bitmap.CompressFormat.PNG, 100, it) }
                return CroppedInpaintFiles(
                    region = region,
                    croppedSourceFile = srcOut,
                    croppedMaskFile = maskOut,
                    fullSourceFile = fullSourceFile
                )
            } finally {
                croppedSrc.recycle()
                croppedMask.recycle()
            }
        } finally {
            srcBitmap.recycle()
            maskBitmap.recycle()
        }
    }

    fun stitchInpaintedPngBytesOntoSource(
        generatedPatchBytes: ByteArray,
        cropped: CroppedInpaintFiles
    ): ByteArray {
        val fullSource = BitmapFactory.decodeFile(cropped.fullSourceFile.absolutePath) ?: return generatedPatchBytes
        val patchRaw = BitmapFactory.decodeByteArray(generatedPatchBytes, 0, generatedPatchBytes.size)
        val croppedMaskRaw = BitmapFactory.decodeFile(cropped.croppedMaskFile.absolutePath)
        if (patchRaw == null || croppedMaskRaw == null) {
            fullSource.recycle()
            patchRaw?.recycle()
            croppedMaskRaw?.recycle()
            return generatedPatchBytes
        }
        val region = cropped.region
        val patch = if (patchRaw.width == region.width && patchRaw.height == region.height) {
            patchRaw
        } else {
            Bitmap.createScaledBitmap(patchRaw, region.width, region.height, true).also { patchRaw.recycle() }
        }
        val mask = if (croppedMaskRaw.width == region.width && croppedMaskRaw.height == region.height) {
            croppedMaskRaw
        } else {
            Bitmap.createScaledBitmap(croppedMaskRaw, region.width, region.height, false).also { croppedMaskRaw.recycle() }
        }
        val stitched = fullSource.copy(Bitmap.Config.ARGB_8888, true)
        try {
            val cw = region.width
            val ch = region.height
            val maskPixels = IntArray(cw * ch)
            val patchPixels = IntArray(cw * ch)
            val dstPixels = IntArray(cw * ch)
            mask.getPixels(maskPixels, 0, cw, 0, 0, cw, ch)
            patch.getPixels(patchPixels, 0, cw, 0, 0, cw, ch)
            stitched.getPixels(dstPixels, 0, cw, region.left, region.top, cw, ch)

            val maskBytes = ByteArray(cw * ch) { i ->
                val p = maskPixels[i]
                ((Color.red(p) * 299 + Color.green(p) * 587 + Color.blue(p) * 114) / 1000).toByte()
            }
            val featherRadius = max(8, min(cw, ch) / 16)
            val alphaMap = computeChamferFeatherAlpha(
                width = cw,
                height = ch,
                maskGrayscale = maskBytes,
                featherRadiusPx = featherRadius,
                clampLeftBorder = region.left > 0,
                clampTopBorder = region.top > 0,
                clampRightBorder = region.right < region.sourceWidth,
                clampBottomBorder = region.bottom < region.sourceHeight
            )
            for (i in 0 until cw * ch) {
                val a = alphaMap[i]
                if (a <= 0f) continue
                val invA = 1f - a
                val sp = patchPixels[i]
                val dp = dstPixels[i]
                val r = (Color.red(sp) * a + Color.red(dp) * invA).roundToInt().coerceIn(0, 255)
                val g = (Color.green(sp) * a + Color.green(dp) * invA).roundToInt().coerceIn(0, 255)
                val b = (Color.blue(sp) * a + Color.blue(dp) * invA).roundToInt().coerceIn(0, 255)
                dstPixels[i] = Color.argb(255, r, g, b)
            }
            stitched.setPixels(dstPixels, 0, cw, region.left, region.top, cw, ch)
            val out = ByteArrayOutputStream()
            stitched.compress(Bitmap.CompressFormat.PNG, 100, out)
            return out.toByteArray()
        } finally {
            stitched.recycle()
            fullSource.recycle()
            patch.recycle()
            mask.recycle()
        }
    }

    fun stitchResultWithMetadata(
        result: LocalImageResult,
        croppedInpaint: CroppedInpaintFiles
    ): LocalImageResult {
        val stitchedOutputs = result.outputs.map { generated ->
            val stitchedBytes = stitchInpaintedPngBytesOntoSource(
                generatedPatchBytes = generated.bytes,
                cropped = croppedInpaint
            )
            generated.copy(bytes = stitchedBytes)
        }
        val updatedMetadataJson = runCatching {
            val meta = JSONObject(result.executionMetadataJson)
            meta.put(
                "inpaintCropRegion",
                JSONObject()
                    .put("left", croppedInpaint.region.left)
                    .put("top", croppedInpaint.region.top)
                    .put("width", croppedInpaint.region.width)
                    .put("height", croppedInpaint.region.height)
                    .put("sourceWidth", croppedInpaint.region.sourceWidth)
                    .put("sourceHeight", croppedInpaint.region.sourceHeight)
            )
            if (stitchedOutputs.size == 1) {
                val stitchedBytes = stitchedOutputs[0].bytes
                val stitchedSha = MessageDigest.getInstance("SHA-256")
                    .digest(stitchedBytes)
                    .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
                meta.optString("outputSha256").takeIf(String::isNotBlank)?.let {
                    meta.put("rawPatchOutputSha256", it)
                }
                meta.put("outputSha256", stitchedSha)
                meta.put("outputBytes", stitchedBytes.size.toLong())
                meta.optJSONObject("nativeEffective")?.apply {
                    if (has("outputSha256")) put("outputSha256", stitchedSha)
                    if (has("outputBytes")) put("outputBytes", stitchedBytes.size.toLong())
                }
            }
            meta.toString()
        }.getOrDefault(result.executionMetadataJson)
        return result.copy(
            bytes = stitchedOutputs.first().bytes,
            outputs = stitchedOutputs,
            executionMetadataJson = updatedMetadataJson
        )
    }
}
