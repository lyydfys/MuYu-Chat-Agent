package com.muyuchat.mca.video.worker

import android.content.Context
import android.util.Log
import com.muyuchat.core.sdnative.NativeMiniMaxH3Bridge
import com.muyuchat.core.video.contract.VideoErrorCode
import com.muyuchat.core.video.contract.VideoRunStage
import com.muyuchat.mca.video.codec.RifeOrtFrameSynthesizer
import com.muyuchat.mca.video.codec.StreamingFrameInterpolator
import com.muyuchat.mca.video.codec.VideoAudioMuxer
import com.muyuchat.mca.video.codec.VideoFaceRestorer
import com.muyuchat.mca.video.codec.VideoFrameInterpolationMath
import com.muyuchat.mca.video.codec.VideoMp4Encoder
import com.muyuchat.mca.video.model.HYPERFLOW_8STEP_SIGMAS
import com.muyuchat.mca.video.model.MiniMaxH3ComponentRole
import com.muyuchat.mca.video.model.MiniMaxH3Profiles
import com.muyuchat.mca.video.model.VideoModelAssetVerifier
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Execution helper for the isolated MiniMax-H3 audiovisual engine (`libmca_minimax_h3.so`).
 *
 * Called exclusively from `:local_video`'s [VideoWorkerPipeline] when `engine == "minimax_h3"`.
 * Keeps Wan 2.2 verification, streaming push encoding, and `libmca_sd_native.so` completely isolated.
 */
internal object MiniMaxH3WorkerSupport {

    private const val TAG = "McaMiniMaxH3Worker"
    private const val HEARTBEAT_MS = 15_000L

    suspend fun execute(execution: VideoWorkerCore.Execution, context: Context? = null) {
        val rootJson = runCatching { JSONObject(execution.payloadJson) }.getOrElse {
            execution.complete(VideoWorkerCore.WorkerOutcome.Failed(VideoErrorCode.INPUT_INVALID, "MiniMax-H3 执行参数无法解析"))
            return
        }
        if (context != null) {
            val enriched = enrichExternalPayloadWithHtpSkelDir(
                rootJson.toString(),
                context.applicationInfo.nativeLibraryDir,
            )
            val skel = runCatching { JSONObject(enriched).optString("htpSkelDir") }.getOrDefault("")
            if (skel.isNotBlank() && !rootJson.has("htpSkelDir")) {
                rootJson.put("htpSkelDir", skel)
            }
            val prefs = context.applicationContext.getSharedPreferences("mca_video_settings", Context.MODE_PRIVATE)
            val backendOverride = prefs.getString("minimax_h3_backend", null)?.trim().orEmpty()
            val vaeBackendPref = prefs.getString("minimax_h3_vae_backend", "htp")?.trim().orEmpty()
            val requestedBackend = if (backendOverride.isNotEmpty()) backendOverride else {
                if (vaeBackendPref.equals("cpu", ignoreCase = true)) "cpu" else "vae_htp"
            }
            val resolvedBackend = when (requestedBackend.lowercase()) {
                "vae_gpu", "vae_opencl" -> "diffusion=cpu,te=cpu,vae=GPUOpenCL"
                "vae_htp", "htp" -> "diffusion=cpu,te=cpu,vae=HTP0"
                "cpu" -> "cpu"
                else -> requestedBackend
            }
            rootJson.put("backend", resolvedBackend)
            val maxVramOverride = prefs.getString("minimax_h3_max_vram", null)?.trim().orEmpty()
            if (maxVramOverride.isNotEmpty()) {
                rootJson.put("maxVram", maxVramOverride)
            } else {
                rootJson.remove("maxVram")
            }
        }
        val runDir = File(rootJson.getString("runDir")).canonicalFile
        val stagingRoot = File(rootJson.getString("stagingRoot")).canonicalFile
        if (!runDir.path.startsWith(stagingRoot.path + File.separator) || !runDir.isDirectory) {
            execution.complete(VideoWorkerCore.WorkerOutcome.Failed(VideoErrorCode.INPUT_INVALID, "运行目录越界或不存在"))
            return
        }
        val modelRoot = File(rootJson.getString("modelRoot")).canonicalFile
        val width = rootJson.getInt("width")
        val height = rootJson.getInt("height")
        val frames = rootJson.getInt("frames")
        val fps = rootJson.getInt("fps")
        val steps = rootJson.getInt("steps")
        val prompt = rootJson.getString("prompt")
        val audioVaePath = rootJson.optString("audioVaePath")
        val initImagePath = rootJson.optString("initImagePath")
        val endImagePath = rootJson.optString("endImagePath")
        for ((key, imgPath) in listOf("initImagePath" to initImagePath, "endImagePath" to endImagePath)) {
            if (imgPath.isNotBlank()) {
                val imgFile = File(imgPath).canonicalFile
                if (!imgFile.isFile || !imgFile.path.startsWith(runDir.path + File.separator)) {
                    execution.complete(
                        VideoWorkerCore.WorkerOutcome.Failed(
                            VideoErrorCode.INPUT_INVALID,
                            "MiniMax-H3 $key 必须是运行目录内的有效文件",
                        ),
                    )
                    return
                }
            }
        }

        execution.reportStage(VideoRunStage.PREPARE_INPUTS)
        val requiredFiles = listOf(
            MiniMaxH3Profiles.component(MiniMaxH3ComponentRole.TEXT_ENCODER) to rootJson.getString("textEncoderPath"),
        )
        val ditPath = rootJson.getString("ditPath")
        val ditFile = File(ditPath)
        val isFlash14bQ6kDit = MiniMaxH3Profiles.isFlash14bQ6kDit(ditFile)
        val isFlash14bDit = MiniMaxH3Profiles.isFlash14bDit(ditFile)
        val isQ4kDit = ditFile.name == MiniMaxH3Profiles.DIT_Q4K_RELATIVE_PATH.substringAfterLast('/')
        val ditExpectedSize = when {
            isFlash14bQ6kDit -> MiniMaxH3Profiles.DIT_FLASH14B_Q6K_SIZE_BYTES
            isFlash14bDit -> MiniMaxH3Profiles.DIT_FLASH14B_Q4KM_SIZE_BYTES
            isQ4kDit -> MiniMaxH3Profiles.DIT_Q4K_SIZE_BYTES
            else -> MiniMaxH3Profiles.component(MiniMaxH3ComponentRole.DIT).sizeBytes
        }
        val ditExpectedSha = when {
            isFlash14bQ6kDit -> MiniMaxH3Profiles.DIT_FLASH14B_Q6K_SHA256
            isFlash14bDit -> MiniMaxH3Profiles.DIT_FLASH14B_Q4KM_SHA256
            isQ4kDit -> MiniMaxH3Profiles.DIT_Q4K_SHA256
            else -> MiniMaxH3Profiles.component(MiniMaxH3ComponentRole.DIT).sha256
        }
        val ditLabel = when {
            isFlash14bQ6kDit -> "DiT 扩散主干 (HyperFlow Flash 14B Q6_K)"
            isFlash14bDit -> "DiT 扩散主干 (HyperFlow Flash 14B Q4_K_M)"
            isQ4kDit -> "DiT 扩散主干 (Q4_K)"
            else -> MiniMaxH3Profiles.component(MiniMaxH3ComponentRole.DIT).label
        }
        if (!ditFile.isFile || ditFile.length() != ditExpectedSize) {
            execution.complete(
                VideoWorkerCore.WorkerOutcome.Failed(
                    VideoErrorCode.MODEL_MISSING,
                    "MiniMax-H3 组件缺失或大小不符：$ditLabel",
                ),
            )
            return
        }
        val ditMarker = File(ditFile.parentFile, ".${ditFile.name}.sha256")
        val ditMarkerOk = ditMarker.isFile &&
            runCatching { ditMarker.readText(Charsets.UTF_8).trim() }.getOrNull()
                .equals(ditExpectedSha, ignoreCase = true)
        if (!ditMarkerOk) {
            val ok = withContext(Dispatchers.IO) {
                VideoModelAssetVerifier.sha256Of(ditFile).equals(ditExpectedSha, ignoreCase = true)
            }
            if (!ok) {
                execution.complete(
                    VideoWorkerCore.WorkerOutcome.Failed(
                        VideoErrorCode.MODEL_CHECKSUM_MISMATCH,
                        "MiniMax-H3 组件 SHA-256 校验失败：$ditLabel",
                    ),
                )
                return
            }
            runCatching { ditMarker.writeText(ditExpectedSha, Charsets.UTF_8) }
        }
        val vaePath = rootJson.getString("vaePath")
        val vaeFile = File(vaePath)
        val isLightVae = vaeFile.name == MiniMaxH3Profiles.LIGHT_VAE_RELATIVE_PATH.substringAfterLast('/')
        if (isLightVae) {
            if (!vaeFile.isFile || vaeFile.length() <= 0L) {
                execution.complete(
                    VideoWorkerCore.WorkerOutcome.Failed(
                        VideoErrorCode.MODEL_MISSING,
                        "MiniMax-H3 LightVAE 12 层文件缺失：${vaeFile.name}",
                    ),
                )
                return
            }
            val lightMarker = File(vaeFile.parentFile, ".${vaeFile.name}.sha256")
            if (lightMarker.isFile) {
                val expected = runCatching { lightMarker.readText(Charsets.UTF_8).trim() }.getOrNull().orEmpty()
                if (expected.length == 64) {
                    val ok = withContext(Dispatchers.IO) {
                        VideoModelAssetVerifier.sha256Of(vaeFile).equals(expected, ignoreCase = true)
                    }
                    if (!ok) {
                        execution.complete(
                            VideoWorkerCore.WorkerOutcome.Failed(
                                VideoErrorCode.MODEL_CHECKSUM_MISMATCH,
                                "MiniMax-H3 LightVAE 12 层 SHA-256 校验失败",
                            ),
                        )
                        return
                    }
                }
            }
        } else {
            val vaeComp = MiniMaxH3Profiles.component(MiniMaxH3ComponentRole.VIDEO_VAE)
            if (!vaeFile.isFile || vaeFile.length() != vaeComp.sizeBytes) {
                execution.complete(
                    VideoWorkerCore.WorkerOutcome.Failed(
                        VideoErrorCode.MODEL_MISSING,
                        "MiniMax-H3 组件缺失或大小不符：${vaeComp.label}",
                    ),
                )
                return
            }
            val marker = File(vaeFile.parentFile, ".${vaeFile.name}.sha256")
            val markerOk = marker.isFile &&
                runCatching { marker.readText(Charsets.UTF_8).trim() }.getOrNull()
                    .equals(vaeComp.sha256, ignoreCase = true)
            if (!markerOk) {
                val ok = withContext(Dispatchers.IO) {
                    VideoModelAssetVerifier.sha256Of(vaeFile).equals(vaeComp.sha256, ignoreCase = true)
                }
                if (!ok) {
                    execution.complete(
                        VideoWorkerCore.WorkerOutcome.Failed(
                            VideoErrorCode.MODEL_CHECKSUM_MISMATCH,
                            "MiniMax-H3 组件 SHA-256 校验失败：${vaeComp.label}",
                        ),
                    )
                    return
                }
                runCatching { marker.writeText(vaeComp.sha256, Charsets.UTF_8) }
            }
        }
        for ((comp, path) in requiredFiles) {
            val file = File(path)
            if (!file.isFile || file.length() != comp.sizeBytes) {
                execution.complete(
                    VideoWorkerCore.WorkerOutcome.Failed(
                        VideoErrorCode.MODEL_MISSING,
                        "MiniMax-H3 组件缺失或大小不符：${comp.label}",
                    ),
                )
                return
            }
            val marker = File(file.parentFile, ".${file.name}.sha256")
            val markerOk = marker.isFile &&
                runCatching { marker.readText(Charsets.UTF_8).trim() }.getOrNull()
                    .equals(comp.sha256, ignoreCase = true)
            if (!markerOk) {
                val ok = withContext(Dispatchers.IO) {
                    VideoModelAssetVerifier.sha256Of(file).equals(comp.sha256, ignoreCase = true)
                }
                if (!ok) {
                    execution.complete(
                        VideoWorkerCore.WorkerOutcome.Failed(
                            VideoErrorCode.MODEL_CHECKSUM_MISMATCH,
                            "MiniMax-H3 组件 SHA-256 校验失败：${comp.label}",
                        ),
                    )
                    return
                }
                runCatching { marker.writeText(comp.sha256, Charsets.UTF_8) }
            }
        }
        val loraArray = rootJson.optJSONArray("loras")
        if (loraArray != null) {
            for (i in 0 until loraArray.length()) {
                val lp = loraArray.optJSONObject(i)?.optString("path").orEmpty()
                if (lp.isNotEmpty() && !File(lp).isFile) {
                    execution.complete(
                        VideoWorkerCore.WorkerOutcome.Failed(VideoErrorCode.MODEL_MISSING, "MiniMax-H3 LoRA 文件不存在：$lp"),
                    )
                    return
                }
            }
        }
        if (audioVaePath.isNotBlank() && !File(audioVaePath).isFile) {
            Log.w(TAG, "optional audio VAE missing at $audioVaePath; proceeding video-only")
            rootJson.remove("audioVaePath")
        }
        val upscaleModelPath = rootJson.optString("upscaleModelPath")
        if (upscaleModelPath.isNotBlank()) {
            val uFile = File(upscaleModelPath)
            val isX2Plus = uFile.name == MiniMaxH3Profiles.UPSCALER_ESRGAN_X2PLUS_RELATIVE_PATH.substringAfterLast('/')
            val expectedBytes = if (isX2Plus) MiniMaxH3Profiles.UPSCALER_ESRGAN_X2PLUS_SIZE_BYTES
            else MiniMaxH3Profiles.UPSCALER_ESRGAN_X4_SIZE_BYTES
            val expectedSha = if (isX2Plus) MiniMaxH3Profiles.UPSCALER_ESRGAN_X2PLUS_SHA256
            else MiniMaxH3Profiles.UPSCALER_ESRGAN_X4_SHA256
            val uSizeOk = uFile.isFile && uFile.length() == expectedBytes
            val uMarker = File(uFile.parentFile, ".${uFile.name}.sha256")
            val uOk = uSizeOk && (
                (uMarker.isFile && runCatching { uMarker.readText(Charsets.UTF_8).trim() }.getOrNull()
                    .equals(expectedSha, ignoreCase = true)) ||
                    withContext(Dispatchers.IO) {
                        VideoModelAssetVerifier.sha256Of(uFile).equals(expectedSha, ignoreCase = true)
                    }.also { verified ->
                        if (verified) runCatching { uMarker.writeText(expectedSha, Charsets.UTF_8) }
                    }
                )
            if (!uOk) {
                Log.w(TAG, "optional ESRGAN upscaler missing or invalid at $upscaleModelPath; skipping upscale")
                rootJson.remove("upscaleModelPath")
                rootJson.remove("upscaleFactor")
            }
        }
        if (execution.cancelRequested()) {
            execution.complete(VideoWorkerCore.WorkerOutcome.Stopped)
            return
        }
        if (!NativeMiniMaxH3Bridge.isAvailable) {
            execution.complete(
                VideoWorkerCore.WorkerOutcome.Failed(
                    VideoErrorCode.BACKEND_UNAVAILABLE,
                    "MiniMax-H3 原生桥接库未加载：${NativeMiniMaxH3Bridge.loadError?.message ?: "unknown"}",
                ),
            )
            return
        }

        execution.reportStage(VideoRunStage.LOAD_MODEL)
        execution.reportStage(VideoRunStage.TEXT_ENCODE)
        val bridge = NativeMiniMaxH3Bridge()
        val nativeJson = coroutineScope {
            val poll = launch(Dispatchers.IO) {
                var lastStep = -1L
                var lastBeat = 0L
                while (isActive && !execution.cancelRequested()) {
                    val raw = runCatching { bridge.getProgress() }.getOrNull()
                    val now = System.currentTimeMillis()
                    if (raw != null) {
                        val parsed = runCatching { JSONObject(raw) }.getOrNull()
                        val phase = parsed?.optString("phase").orEmpty()
                        val step = parsed?.optLong("step", -1L) ?: -1L
                        val total = parsed?.optLong("steps", 0L) ?: 0L
                        if (phase == "sampling" && total == steps.toLong() && step in 0..total && step != lastStep) {
                            lastStep = step
                            lastBeat = now
                            execution.reportStage(VideoRunStage.SAMPLE, step, total)
                        } else if ((phase == "sampling" || phase == "decoding" || phase == "upscaling" || phase == "loading") &&
                            now - lastBeat > HEARTBEAT_MS
                        ) {
                            lastBeat = now
                            val stage = if (phase == "decoding" || phase == "upscaling") VideoRunStage.DECODE else VideoRunStage.SAMPLE
                            execution.reportStage(stage, lastStep.takeIf { it >= 0 }, steps.toLong())
                        }
                    } else if (now - lastBeat > HEARTBEAT_MS) {
                        lastBeat = now
                        execution.reportStage(VideoRunStage.SAMPLE, lastStep.takeIf { it >= 0 }, steps.toLong())
                    }
                    delay(500)
                }
                if (execution.cancelRequested()) {
                    runCatching { bridge.cancel() }
                }
            }
            if (execution.cancelRequested()) runCatching { bridge.cancel() }
            val result = withContext(Dispatchers.IO) {
                runCatching { bridge.generate(rootJson.toString()) }
                    .getOrElse { "{\"status\":\"failed\",\"code\":\"NATIVE_EXECUTION_FAILED\",\"detail\":\"${it.javaClass.simpleName}\"}" }
            }
            poll.cancelAndJoin()
            result
        }

        val native = runCatching { JSONObject(nativeJson) }.getOrElse {
            execution.complete(VideoWorkerCore.WorkerOutcome.Failed(VideoErrorCode.NATIVE_EXECUTION_FAILED, "MiniMax-H3 返回了不可解析结果"))
            return
        }
        when (native.optString("status")) {
            "cancelled" -> {
                runCatching { runDir.deleteRecursively() }
                execution.complete(VideoWorkerCore.WorkerOutcome.Stopped)
                return
            }
            "failed" -> {
                val code = runCatching { VideoErrorCode.valueOf(native.optString("code")) }
                    .getOrDefault(VideoErrorCode.NATIVE_EXECUTION_FAILED)
                execution.complete(VideoWorkerCore.WorkerOutcome.Failed(code, native.optString("detail").takeIf { it.isNotEmpty() }))
                return
            }
            "succeeded" -> Unit
            else -> {
                execution.complete(VideoWorkerCore.WorkerOutcome.Failed(VideoErrorCode.NATIVE_EXECUTION_FAILED, "MiniMax-H3 状态未知"))
                return
            }
        }

        val frameCount = native.optInt("frameCount", 0)
        val frameNames = native.optJSONArray("frames")?.let { arr ->
            (0 until arr.length()).map { arr.getString(it) }
        }.orEmpty()
        if (frameCount != frames || frameNames.size != frameCount) {
            execution.complete(
                VideoWorkerCore.WorkerOutcome.Failed(
                    VideoErrorCode.MEDIA_VERIFY_FAILED,
                    "MiniMax-H3 帧数不符：actual=$frameCount expected=$frames",
                ),
            )
            return
        }
        native.optJSONObject("effective")?.let { eff ->
            File(runDir, "native-effective.json").writeText(eff.toString(), Charsets.UTF_8)
            execution.reportExecutionDetail(
                JSONObject()
                    .put("externalBackend", eff.optString("externalBackend", "cpu"))
                    .put("engine", "minimax_h3")
                    .put("hasAudio", eff.optBoolean("hasAudio", false))
                    .put("upscaled", eff.optBoolean("upscaled", false))
                    .put("upscaleFactor", eff.optInt("upscaleFactor", 1))
                    .put("upscaleBackend", eff.optString("upscaleBackend", ""))
                    .put("promptLen", prompt.length)
                    .toString(),
            )
        }

        if (execution.cancelRequested()) {
            runCatching { runDir.deleteRecursively() }
            execution.complete(VideoWorkerCore.WorkerOutcome.Stopped)
            return
        }

        execution.reportStage(VideoRunStage.DECODE, frameCount.toLong(), frameCount.toLong())
        val frameDir = File(runDir, "frames")
        val wantFaceRestore = rootJson.optBoolean("faceRestoreEnabled", false)
        if (wantFaceRestore && !execution.cancelRequested()) {
            val faceModels = MiniMaxH3Profiles.resolveFaceRestoreFiles(modelRoot)
            if (faceModels != null) {
                val (detFile, cfFile) = faceModels
                val restoredCount = withContext(Dispatchers.IO) {
                    VideoFaceRestorer.restorePpmSequence(
                        frameDir = frameDir,
                        frameNames = frameNames,
                        detectorFile = detFile,
                        codeFormerFile = cfFile,
                        threads = rootJson.optInt("threads", 6),
                        isCancelled = execution::cancelRequested,
                        onProgress = { done, total ->
                            execution.reportStage(VideoRunStage.DECODE, done.toLong(), total.toLong())
                        },
                    )
                }
                Log.i(TAG, "optional face restoration completed restored=$restoredCount/$frameCount")
            } else {
                Log.w(TAG, "optional CodeFormer/YuNet models missing under ${modelRoot.absolutePath}/face_restore; skipping")
            }
        }
        execution.reportStage(VideoRunStage.ENCODE)
        val videoOnly = File(runDir, "video_only.mp4")
        val output = File(runDir, "output.mp4")
        val audioWav = native.optString("audioPath").takeIf { it.isNotBlank() }?.let(::File)
        val hasCandidateAudio = audioWav != null && audioWav.isFile && audioWav.length() > 44L
        val encodeTarget = if (hasCandidateAudio) videoOnly else output

        val outWidth = native.optInt("width", width).takeIf { it > 0 } ?: width
        val outHeight = native.optInt("height", height).takeIf { it > 0 } ?: height
        val settingsPrefs = context?.applicationContext
            ?.getSharedPreferences("mca_video_settings", Context.MODE_PRIVATE)
        val requestedRifeFactor = if (settingsPrefs != null) {
            settingsPrefs.getInt("frame_interpolation_factor", 1)
                .let { VideoFrameInterpolationMath.normalizeFactor(it) }
        } else {
            rootJson.optInt("rifeFactor", 1).let { VideoFrameInterpolationMath.normalizeFactor(it) }
        }
        val preferHevc = settingsPrefs?.getBoolean(
            com.muyuchat.mca.video.settings.VideoEnginePreferenceStore.KEY_PREFER_HEVC,
            false,
        ) ?: rootJson.optBoolean("preferHevc", false)
        val postEnhanceEnabled = settingsPrefs?.getBoolean(
            com.muyuchat.mca.video.settings.VideoEnginePreferenceStore.KEY_VIDEO_POST_ENHANCE,
            true,
        ) ?: rootJson.optBoolean("postEnhanceEnabled", true)
        val wanModelRoot = modelRoot.parentFile?.let { File(it, "wan2.2-ti2v-5b") } ?: modelRoot
        val rifeModelFile = when {
            VideoFrameInterpolationMath.isModelAvailable(modelRoot) ->
                VideoFrameInterpolationMath.modelFileUnder(modelRoot)
            VideoFrameInterpolationMath.isModelAvailable(wanModelRoot) ->
                VideoFrameInterpolationMath.modelFileUnder(wanModelRoot)
            else -> null
        }
        val activeRifeFactor = if (requestedRifeFactor > 1 && rifeModelFile != null) {
            requestedRifeFactor
        } else {
            if (requestedRifeFactor > 1) {
                Log.w(TAG, "RIFE requested (${requestedRifeFactor}x) but model missing; encoding native frames")
            }
            1
        }
        // Scale fps with interpolation factor so total duration stays locked to the native audio track.
        val encodeFps = if (activeRifeFactor > 1) fps * activeRifeFactor else fps
        val frameEnhancer = if (postEnhanceEnabled) {
            com.muyuchat.mca.video.codec.VideoFramePostEnhancer(
                width = outWidth,
                height = outHeight,
                deflickerEnabled = true,
                sharpenEnabled = true,
                sharpenStrength = 0.20f,
            )
        } else {
            null
        }
        val frameTransform: ((ByteArray) -> Unit)? = frameEnhancer?.let { enh -> { rgb -> enh.processInPlace(rgb) } }
        val encoded = withContext(Dispatchers.IO) {
            val encoder = VideoMp4Encoder(isCancelled = execution::cancelRequested)
            if (activeRifeFactor > 1 && rifeModelFile != null) {
                encodeWithRife(
                    encoder = encoder,
                    frameDir = frameDir,
                    frameNames = frameNames,
                    width = outWidth,
                    height = outHeight,
                    fps = encodeFps,
                    output = encodeTarget,
                    rifeModelFile = rifeModelFile,
                    factor = activeRifeFactor,
                    threads = rootJson.optInt("threads", 6).coerceIn(1, 6),
                    isCancelled = execution::cancelRequested,
                    preferHevc = preferHevc,
                    frameTransform = frameTransform,
                )
            } else {
                encoder.encode(
                    frameDir = frameDir,
                    frameNames = frameNames,
                    width = outWidth,
                    height = outHeight,
                    fps = fps,
                    output = encodeTarget,
                    preferHevc = preferHevc,
                    frameTransform = frameTransform,
                )
            }
        }
        when (encoded) {
            is VideoMp4Encoder.Result.Encoded -> {
                runCatching { frameDir.deleteRecursively() }
                if (hasCandidateAudio) {
                    val muxed = withContext(Dispatchers.IO) {
                        VideoAudioMuxer.muxH264WithWavToAac(
                            videoOnlyMp4 = videoOnly,
                            wavFile = requireNotNull(audioWav),
                            outputMp4 = output,
                            maxDurationUs = encoded.durationUs,
                            isCancelled = execution::cancelRequested,
                        )
                    }
                    if (muxed && output.isFile && output.length() > 0L) {
                        videoOnly.delete()
                        audioWav.delete()
                        File(runDir, "audio-meta.json").writeText(
                            JSONObject()
                                .put("hasAudio", true)
                                .put("sampleRate", native.optInt("audioSampleRate", 32000))
                                .put("channels", native.optInt("audioChannels", 2))
                                .toString(),
                            Charsets.UTF_8,
                        )
                    } else {
                        Log.w(TAG, "AAC mux failed; falling back to video-only MP4")
                        audioWav.delete()
                        if (output.exists()) output.delete()
                        if (!videoOnly.renameTo(output)) {
                            videoOnly.copyTo(output, overwrite = true)
                            videoOnly.delete()
                        }
                    }
                }
                if (execution.cancelRequested()) {
                    output.delete()
                    runCatching { runDir.deleteRecursively() }
                    execution.complete(VideoWorkerCore.WorkerOutcome.Stopped)
                } else {
                    execution.complete(VideoWorkerCore.WorkerOutcome.Succeeded)
                }
            }
            VideoMp4Encoder.Result.Cancelled -> {
                videoOnly.delete()
                output.delete()
                audioWav?.delete()
                runCatching { runDir.deleteRecursively() }
                execution.complete(VideoWorkerCore.WorkerOutcome.Stopped)
            }
            is VideoMp4Encoder.Result.Failed -> {
                execution.complete(VideoWorkerCore.WorkerOutcome.Failed(encoded.code, encoded.detail))
            }
        }
    }

    private fun encodeWithRife(
        encoder: VideoMp4Encoder,
        frameDir: File,
        frameNames: List<String>,
        width: Int,
        height: Int,
        fps: Int,
        output: File,
        rifeModelFile: File,
        factor: Int,
        threads: Int,
        isCancelled: () -> Boolean,
        preferHevc: Boolean = false,
        frameTransform: ((ByteArray) -> Unit)? = null,
    ): VideoMp4Encoder.Result {
        if (frameNames.isEmpty()) {
            return VideoMp4Encoder.Result.Failed(VideoErrorCode.ENCODER_UNAVAILABLE, "没有可编码的视频帧")
        }
        val synth = RifeOrtFrameSynthesizer.open(rifeModelFile, threads = threads)
            ?: run {
                Log.w(TAG, "RIFE ORT failed to open; falling back to native frames without interpolation")
                return encoder.encode(
                    frameDir = frameDir,
                    frameNames = frameNames,
                    width = width,
                    height = height,
                    fps = (fps / factor).coerceAtLeast(1),
                    output = output,
                    preferHevc = preferHevc,
                    frameTransform = frameTransform,
                )
            }
        encoder.open(width, height, fps, output, preferHevc = preferHevc)?.let {
            synth.close()
            return it
        }
        val rgb = ByteArray(width * height * 3)
        var encodeFailed = false
        val interpolator = StreamingFrameInterpolator(
            width = width,
            height = height,
            factor = factor,
            synthesizer = synth,
            isCancelled = isCancelled,
            emitFrame = { outRgb ->
                val ok = encoder.submit(outRgb)
                if (!ok) encodeFailed = true
                ok
            },
        )
        return interpolator.use { interp ->
            try {
                for (name in frameNames) {
                    if (isCancelled()) {
                        encoder.abort()
                        return VideoMp4Encoder.Result.Cancelled
                    }
                    val frame = encoder.readPpm(frameDir, name, rgb, width, height) ?: run {
                        encoder.abort()
                        return VideoMp4Encoder.Result.Failed(
                            VideoErrorCode.MEDIA_VERIFY_FAILED,
                            "帧文件损坏或尺寸不符：$name",
                        )
                    }
                    frameTransform?.invoke(frame)
                    if (!interp.push(frame)) {
                        encoder.abort()
                        return when {
                            isCancelled() -> VideoMp4Encoder.Result.Cancelled
                            interp.synthesisFailed -> VideoMp4Encoder.Result.Failed(
                                VideoErrorCode.NATIVE_EXECUTION_FAILED,
                                "MiniMax-H3 RIFE 补帧推理失败",
                            )
                            encodeFailed -> VideoMp4Encoder.Result.Failed(
                                VideoErrorCode.ENCODER_UNAVAILABLE,
                                "MiniMax-H3 补帧编码失败",
                            )
                            else -> VideoMp4Encoder.Result.Cancelled
                        }
                    }
                    frameDir.resolve(name).delete()
                }
                Log.i(TAG, "MiniMax-H3 RIFE completed factor=${factor}x emitted=${interp.emittedFrames} fps=$fps")
                encoder.close()
            } catch (error: Throwable) {
                encoder.abort()
                VideoMp4Encoder.Result.Failed(
                    VideoErrorCode.NATIVE_EXECUTION_FAILED,
                    "MiniMax-H3 RIFE 异常：${error.javaClass.simpleName}",
                )
            }
        }
    }

    fun buildPayload(
        runDir: String,
        stagingRoot: String,
        modelRoot: File,
        ditPath: String,
        textEncoderPath: String,
        vaePath: String,
        audioVaePath: String,
        prompt: String,
        negativePrompt: String,
        width: Int,
        height: Int,
        frames: Int,
        fps: Int,
        steps: Int,
        seed: Long,
        guidance: Double,
        flowShift: Double = 0.0,
        sampler: String,
        threads: Int,
        loras: List<Pair<String, Double>>,
        customSigmas: List<Float>,
        upscaleModelPath: String = "",
        upscaleFactor: Int = 0,
        upscaleBackend: String = "htp",
        faceRestoreEnabled: Boolean = false,
        initImagePath: String = "",
        endImagePath: String = "",
    ): JSONObject = JSONObject().apply {
        put("engine", com.muyuchat.core.video.contract.VideoLocalEngine.MINIMAX_H3)
        put("runDir", runDir)
        put("stagingRoot", stagingRoot)
        put("modelRoot", modelRoot.absolutePath)
        put("ditPath", ditPath)
        put("textEncoderPath", textEncoderPath)
        put("vaePath", vaePath)
        if (audioVaePath.isNotBlank()) put("audioVaePath", audioVaePath)
        put("prompt", prompt)
        put("negativePrompt", negativePrompt)
        put("width", width)
        put("height", height)
        put("frames", frames)
        put("fps", fps)
        put("steps", steps)
        put("seed", seed)
        put("guidance", guidance)
        if (flowShift > 0.0) put("flowShift", flowShift)
        put("sampler", sampler)
        put("scheduler", if (customSigmas.size >= 2) "discrete" else "discrete")
        put("threads", threads)
        put("vaeTiling", true)
        put("backend", "cpu")
        put("paramsBackend", "disk")
        put("maxVram", "3.0")
        put("disablePrefetch", true)
        put("enableMmap", false)
        if (loras.isNotEmpty()) {
            put(
                "loras",
                JSONArray().apply {
                    loras.forEach { (path, weight) -> put(JSONObject().put("path", path).put("weight", weight)) }
                },
            )
        }
        if (customSigmas.size >= 2) {
            put("customSigmas", JSONArray().apply { customSigmas.forEach { put(it.toDouble()) } })
        }
        if (upscaleModelPath.isNotBlank() && (upscaleFactor == 2 || upscaleFactor == 4)) {
            val isX2Plus = upscaleModelPath.endsWith(
                MiniMaxH3Profiles.UPSCALER_ESRGAN_X2PLUS_RELATIVE_PATH.substringAfterLast('/'),
            )
            put("upscaleModelPath", upscaleModelPath)
            put("upscaleFactor", upscaleFactor)
            put("upscaleBackend", upscaleBackend)
            // x2plus pixel_unshuffle(2) runs 23 RRDB blocks at 1/4 area, so tile=512 fits in
            // 170 MB CPU / 270 MB HTP0 VRAM (1 single tile at 288x480, zero seams, 18.98s/frame).
            put("upscaleTileSize", if (isX2Plus) 512 else 256)
        }
        if (faceRestoreEnabled) {
            put("faceRestoreEnabled", true)
        }
        if (initImagePath.isNotBlank()) {
            put("initImagePath", initImagePath)
        }
        if (endImagePath.isNotBlank()) {
            put("endImagePath", endImagePath)
        }
    }

    fun sigmasForLoras(loraPaths: List<String>, requestedRecipe: String?): List<Float> {
        val hyperflowName = MiniMaxH3Profiles.component(MiniMaxH3ComponentRole.LORA_HYPERFLOW_8STEP)
            .relativePath.substringAfterLast('/')
        return when {
            loraPaths.any { it.endsWith(hyperflowName) } -> HYPERFLOW_8STEP_SIGMAS
            requestedRecipe.equals("hyperflow_8step", ignoreCase = true) -> HYPERFLOW_8STEP_SIGMAS
            else -> emptyList()
        }
    }
}
