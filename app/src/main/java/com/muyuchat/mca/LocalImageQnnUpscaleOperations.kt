package com.muyuchat.mca

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.muyuchat.core.nativebridge.NativeQnnBridge
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private const val QNN_UPSCALE_MAX_NATIVE_PNG_BYTES = 256L * 1_024L * 1_024L
private const val QNN_UPSCALE_MAX_OUTPUT_PNG_BYTES = 64L * 1_024L * 1_024L

/**
 * Executes a QNN HTP 4x tiled hardware upscaler (`.bin`, 192x192 -> 768x768) through
 * [NativeQnnBridge.runUpscaleImage], supporting 2x/3x/4x output targets with filtered post-resize.
 */
internal suspend fun runQnnLocalImageUpscale(
    port: LocalImageUpscalePort,
    input: LocalImagePreparedInput,
    upscaler: LocalImagePreparedUpscaler,
    targetScale: Int,
    onProgress: (LocalImageProgress) -> Unit = {}
): LocalImageResult {
    val appContext = port.appContext
    val cancellationRequested = port.cancellationRequested
    return withContext(Dispatchers.IO) {
        if (port.activeRuntime != LocalImageRuntime.QNN_HTP) {
            port.begin(LocalImageRuntime.QNN_HTP)
        }
        val nativeOutput = File(
            appContext.cacheDir,
            "local-image-qnn-upscale-native-${UUID.randomUUID()}.png"
        ).canonicalFile
        val postprocessedOutput = File(
            appContext.cacheDir,
            "local-image-qnn-upscale-final-${UUID.randomUUID()}.png"
        ).canonicalFile
        val rgbaOutput = File(
            appContext.cacheDir,
            "local-image-qnn-upscale-rgba-${UUID.randomUUID()}.png"
        ).canonicalFile
        try {
            coroutineContext.ensureActive()
            require(NativeQnnBridge.isAvailable && NativeQnnBridge.runnerReady) {
                val reason = NativeQnnBridge.loadError?.message.orEmpty()
                "QNN HTP 超分后端不可用${if (reason.isBlank()) "" else "：$reason"}，可改用通用 Real-ESRGAN (.pth) 模型。"
            }
            val publicationDimensions = validatedLocalImageUpscalePublicationDimensions(
                sourceWidth = input.width,
                sourceHeight = input.height,
                targetScale = targetScale
            )
            if (cancellationRequested.get()) throw LocalImageWorkerCancelledException()
            val extractedAlpha = LocalImageUpscaleAlphaPreserver.extractTransparentAlphaOrNull(File(input.path))
            val upscalerRoot = File(upscaler.path).canonicalFile.parentFile
                ?: error("QNN upscaler model has no app-private root.")
            val runtimeResolution = qnnRuntimeDirectoryResolutionFor(appContext, upscalerRoot)
            val runtimeDirsJson = JSONArray(runtimeResolution.directories).toString()
            val params = JSONObject()
                .put("upscalerId", upscaler.id)
                .put("upscalerSha256", upscaler.sha256)
                .put("upscalerSizeBytes", upscaler.sizeBytes)
                .put("inputImageSha256", input.sha256)
                .put("targetScale", targetScale)

            onProgress(
                LocalImageProgress(
                    phase = "upscaling",
                    message = "正在通过 QNN HTP NPU 进行 4x 分块超分…",
                    step = 0,
                    steps = 1,
                    elapsedMs = 0L,
                    secondsPerStep = 0.0,
                    threads = 1,
                    width = publicationDimensions.width,
                    height = publicationDimensions.height,
                    cancelRequested = false
                )
            )
            val qnnBridge = NativeQnnBridge()
            fun emitQnnProgress() {
                runCatching {
                    val p = localImageProgressFromJson(JSONObject(qnnBridge.getImageGenerationProgressJson()))
                    val steps = p.steps.coerceAtLeast(1)
                    val step = p.step.coerceIn(0, steps)
                    val tileLabel = if (steps > 1) " ($step/$steps)" else ""
                    val normalizedPhase = if (p.phase == "decoding" || p.phase == "sampling" || p.phase == "upscaling") {
                        "upscaling"
                    } else {
                        p.phase.ifBlank { "upscaling" }
                    }
                    onProgress(
                        p.copy(
                            phase = normalizedPhase,
                            message = "正在通过 QNN HTP 分块超分$tileLabel…",
                            step = step,
                            steps = steps,
                            width = publicationDimensions.width,
                            height = publicationDimensions.height
                        )
                    )
                }
            }
            val raw = coroutineScope {
                val poller = launch {
                    while (isActive) {
                        emitQnnProgress()
                        delay(120L)
                    }
                }
                try {
                    qnnBridge.runUpscaleImage(
                        upscalerPath = upscaler.path,
                        runtimeDirsJson = runtimeDirsJson,
                        inputPath = input.path,
                        paramsJson = params.toString(),
                        outputPath = nativeOutput.path
                    )
                } finally {
                    poller.cancelAndJoin()
                    emitQnnProgress()
                }
            }
            coroutineContext.ensureActive()
            if (cancellationRequested.get()) throw LocalImageWorkerCancelledException()
            val json = JSONObject(raw)
            if (!json.optBoolean("ok", false)) {
                if (json.optBoolean("cancelled", false)) throw LocalImageWorkerCancelledException()
                port.logLocalImageNativeFailure(json, "QNN HTP 4x 超分执行失败。")
                throwLocalImageNativeFailure(json, "QNN HTP 4x 超分执行失败。")
            }
            val nativeEffective = json.optJSONObject("nativeEffective")
                ?: error("QNN HTP upscale did not report nativeEffective execution evidence.")
            require(json.optBoolean("nativeExecution", false) &&
                !nativeEffective.optBoolean("fallback", true) &&
                nativeEffective.optString("operation") == "QNN_HTP_UPSCALE" &&
                nativeEffective.optString("runtime") == LocalImageRuntime.QNN_HTP.name
            ) { "QNN HTP upscale did not prove direct NPU execution." }
            val nativeScale = nativeEffective.optInt("nativeScale", -1)
            val sourceWidth = nativeEffective.optInt("sourceWidth", -1)
            val sourceHeight = nativeEffective.optInt("sourceHeight", -1)
            val nativeWidth = nativeEffective.optInt("width", -1)
            val nativeHeight = nativeEffective.optInt("height", -1)
            require(nativeScale in 2..8 && nativeScale >= targetScale &&
                nativeWidth == sourceWidth * nativeScale &&
                nativeHeight == sourceHeight * nativeScale &&
                nativeOutput.isFile &&
                nativeOutput.length() in 1L..QNN_UPSCALE_MAX_NATIVE_PNG_BYTES
            ) { "QNN HTP upscale output dimensions or file size are invalid." }

            val finalWidth = publicationDimensions.width
            val finalHeight = publicationDimensions.height
            var decodeSampleSize = 1
            val resizedOrNative = if (targetScale == nativeScale) {
                nativeOutput
            } else {
                decodeSampleSize = (nativeScale / targetScale).takeIf { ratio ->
                    nativeScale % targetScale == 0 && ratio >= 2 && (ratio and (ratio - 1)) == 0
                } ?: 1
                val decoded = BitmapFactory.decodeFile(
                    nativeOutput.path,
                    BitmapFactory.Options().apply { inSampleSize = decodeSampleSize }
                ) ?: error("Unable to decode QNN HTP upscaled PNG for target-scale resize.")
                try {
                    val resized = Bitmap.createScaledBitmap(decoded, finalWidth, finalHeight, true)
                    try {
                        FileOutputStream(postprocessedOutput).use { out ->
                            check(resized.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                                "Unable to write resized QNN upscaled PNG."
                            }
                            out.fd.sync()
                        }
                    } finally {
                        if (resized !== decoded) resized.recycle()
                    }
                } finally {
                    decoded.recycle()
                }
                postprocessedOutput
            }
            val finalFile = LocalImageUpscaleAlphaPreserver.reapplyUpscaledAlphaIfPresent(
                rgbPngFile = resizedOrNative,
                extractedAlpha = extractedAlpha,
                outFile = rgbaOutput
            )
            require(finalFile.isFile && finalFile.length() in 1L..QNN_UPSCALE_MAX_OUTPUT_PNG_BYTES) {
                "Final QNN upscale PNG exceeds publication limit."
            }
            val finalBytes = finalFile.readBytes()
            val executionMetadata = json
                .put(
                    "productOutput",
                    JSONObject()
                        .put("targetScale", targetScale)
                        .put("nativeFixedScale", nativeScale)
                        .put("postResizeApplied", targetScale != nativeScale)
                        .put("rgbaAlphaPreserved", extractedAlpha != null)
                        .put("sourceWidth", sourceWidth)
                        .put("sourceHeight", sourceHeight)
                        .put("nativeWidth", nativeWidth)
                        .put("nativeHeight", nativeHeight)
                        .put("decodeSampleSize", decodeSampleSize)
                        .put("width", finalWidth)
                        .put("height", finalHeight)
                        .put("mimeType", "image/png")
                )
                .toString()
            LocalImageResult(
                bytes = finalBytes,
                mimeType = "image/png",
                executionMetadataJson = executionMetadata,
                seed = null
            )
        } finally {
            runCatching { nativeOutput.delete() }
            runCatching { postprocessedOutput.delete() }
            runCatching { rgbaOutput.delete() }
            if (port.activeRuntime == LocalImageRuntime.QNN_HTP) {
                port.activeRuntime = null
                cancellationRequested.set(false)
            }
        }
    }
}
