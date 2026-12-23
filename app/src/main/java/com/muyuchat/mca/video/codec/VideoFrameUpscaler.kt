package com.muyuchat.mca.video.codec

import android.graphics.BitmapFactory
import android.util.Log
import com.muyuchat.core.sdnative.NativeStableDiffusionBridge
import com.muyuchat.mca.video.model.MiniMaxH3Profiles
import com.muyuchat.mca.video.model.VideoModelAssetVerifier
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream

/**
 * Reuses the verified `RealESRGAN_x2plus.safetensors` model via `NativeStableDiffusionBridge.upscale`
 * to perform a 2x spatial upscale pass over a Wan 2.2 PPM P6 frame spool before face restoration
 * and MP4 encoding.
 *
 * Runs strictly in-place per frame via atomic temp replacement and writes `upscale-meta.json` so
 * `VideoMediaPublisher` validates the 2x output dimensions cleanly. Any missing model or native
 * failure degrades gracefully without corrupting the original frames.
 */
internal object VideoFrameUpscaler {
    private const val TAG = "McaVideoUpscaler"
    private const val DEFAULT_TILE_SIZE = 256

    data class UpscaleResult(
        val upscaledFrames: Int,
        val outputWidth: Int,
        val outputHeight: Int,
        val factor: Int,
    )

    /** Resolves `RealESRGAN_x2plus.safetensors` from the active model root or sibling MiniMax-H3 root. */
    fun resolveX2PlusFile(primaryModelRoot: File): File? {
        MiniMaxH3Profiles.resolveUpscalerFile(primaryModelRoot, upscaleFactor = 2)?.let { return it }
        val siblingH3 = primaryModelRoot.parentFile?.let { File(it, "minimax-h3") }
        if (siblingH3 != null && siblingH3 != primaryModelRoot) {
            MiniMaxH3Profiles.resolveUpscalerFile(siblingH3, upscaleFactor = 2)?.let { return it }
        }
        return null
    }

    /** Resolves YuNet + CodeFormer face-restore ONNX pair from active model root or sibling MiniMax-H3 root. */
    fun resolveFaceRestoreFiles(primaryModelRoot: File): Pair<File, File>? {
        MiniMaxH3Profiles.resolveFaceRestoreFiles(primaryModelRoot)?.let { return it }
        val siblingH3 = primaryModelRoot.parentFile?.let { File(it, "minimax-h3") }
        if (siblingH3 != null && siblingH3 != primaryModelRoot) {
            MiniMaxH3Profiles.resolveFaceRestoreFiles(siblingH3)?.let { return it }
        }
        return null
    }

    fun upscalePpmSequence2x(
        bridge: NativeStableDiffusionBridge,
        frameDir: File,
        runDir: File,
        frameNames: List<String>,
        upscalerFile: File,
        sourceWidth: Int,
        sourceHeight: Int,
        threads: Int,
        isCancelled: () -> Boolean = { false },
        onProgress: (Int, Int) -> Unit = { _, _ -> },
    ): UpscaleResult? {
        if (frameNames.isEmpty() || !upscalerFile.isFile || !NativeStableDiffusionBridge.isAvailable) {
            return null
        }
        val upscalerRoot = upscalerFile.canonicalFile.parentFile ?: return null
        val upscalerSha = MiniMaxH3Profiles.UPSCALER_ESRGAN_X2PLUS_SHA256
        val upscalerSize = upscalerFile.length()
        val expectedWidth = sourceWidth * 2
        val expectedHeight = sourceHeight * 2
        val tempPng = File(frameDir, ".esrgan_2x_tmp.png")
        var upscaledCount = 0

        try {
            frameNames.forEachIndexed { idx, name ->
                if (isCancelled()) return null
                val frameFile = File(frameDir, name)
                if (!frameFile.isFile) return null
                val inputSha = VideoModelAssetVerifier.sha256Of(frameFile)
                val params = JSONObject()
                    .put("upscalerId", "realesrgan-x2plus")
                    .put("upscalerSha256", upscalerSha)
                    .put("upscalerSizeBytes", upscalerSize)
                    .put("inputImageSha256", inputSha)
                    .put("targetScale", 2)
                    .put("tileSize", DEFAULT_TILE_SIZE)
                    .put("threads", threads.coerceIn(1, 8))
                if (tempPng.exists()) tempPng.delete()
                val raw = runCatching {
                    bridge.upscale(
                        upscalerPath = upscalerFile.absolutePath,
                        upscalerRoot = upscalerRoot.absolutePath,
                        inputPath = frameFile.absolutePath,
                        paramsJson = params.toString(),
                        outputPath = tempPng.absolutePath,
                    )
                }.getOrElse { error ->
                    Log.w(TAG, "ESRGAN 2x native call failed on $name: ${error.message}")
                    return null
                }
                val json = runCatching { JSONObject(raw) }.getOrNull()
                if (json == null || !json.optBoolean("ok", false) || !tempPng.isFile) {
                    Log.w(TAG, "ESRGAN 2x rejected frame $name: ${json?.optString("error").orEmpty()}")
                    return null
                }
                val bitmap = BitmapFactory.decodeFile(tempPng.absolutePath) ?: return null
                try {
                    val outW = bitmap.width
                    val outH = bitmap.height
                    if (outW != expectedWidth || outH != expectedHeight) {
                        Log.w(TAG, "ESRGAN 2x unexpected output ${outW}x$outH != ${expectedWidth}x$expectedHeight")
                        return null
                    }
                    val pixels = IntArray(outW * outH)
                    bitmap.getPixels(pixels, 0, outW, 0, 0, outW, outH)
                    val rgb = ByteArray(outW * outH * 3)
                    var outIdx = 0
                    for (px in pixels) {
                        rgb[outIdx++] = ((px ushr 16) and 0xff).toByte()
                        rgb[outIdx++] = ((px ushr 8) and 0xff).toByte()
                        rgb[outIdx++] = (px and 0xff).toByte()
                    }
                    val tmpPpm = File(frameDir, ".$name.up.tmp")
                    if (!writePpmP6(tmpPpm, outW, outH, rgb) || !tmpPpm.renameTo(frameFile)) {
                        tmpPpm.delete()
                        return null
                    }
                    upscaledCount += 1
                } finally {
                    bitmap.recycle()
                }
                onProgress(idx + 1, frameNames.size)
            }
        } finally {
            if (tempPng.exists()) tempPng.delete()
        }

        if (upscaledCount != frameNames.size) return null
        val meta = JSONObject()
            .put("upscaled", true)
            .put("upscaleFactor", 2)
            .put("width", expectedWidth)
            .put("height", expectedHeight)
            .put("upscaler", "RealESRGAN_x2plus")
        runCatching {
            File(runDir, "upscale-meta.json").writeText(meta.toString(), Charsets.UTF_8)
        }
        Log.i(TAG, "ESRGAN 2x upscaled $upscaledCount frames to ${expectedWidth}x$expectedHeight")
        return UpscaleResult(
            upscaledFrames = upscaledCount,
            outputWidth = expectedWidth,
            outputHeight = expectedHeight,
            factor = 2,
        )
    }

    private fun writePpmP6(file: File, width: Int, height: Int, rgb: ByteArray): Boolean = runCatching {
        BufferedOutputStream(FileOutputStream(file), 64 * 1024).use { out ->
            out.write("P6\n$width $height\n255\n".toByteArray(Charsets.US_ASCII))
            out.write(rgb)
            out.flush()
        }
        true
    }.getOrDefault(false)
}
