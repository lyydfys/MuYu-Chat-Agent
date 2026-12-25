package com.muyuchat.mca.video.cloud

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Base64
import com.muyuchat.core.video.contract.CloudVideoConfig
import com.muyuchat.core.video.contract.CloudVideoExecutionResult
import com.muyuchat.core.video.contract.CloudVideoMode
import com.muyuchat.core.video.contract.CloudVideoModelOption
import com.muyuchat.core.video.contract.CloudVideoPort
import com.muyuchat.core.video.contract.CloudVideoProbeResult
import com.muyuchat.core.video.contract.CloudVideoProgress
import com.muyuchat.core.video.contract.CloudVideoProtocol
import com.muyuchat.core.video.contract.CloudVideoRequest
import com.muyuchat.core.video.contract.CloudVideoStage
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * Multi-provider OkHttp implementation of [CloudVideoPort].
 *
 * - Never silently falls back from local execution to cloud APIs; callers invoke this port only
 *   when the user explicitly chooses Cloud Mode or a `CLOUD_API` DAG node.
 * - Persists non-secret job metadata (`cloud-job.json`) so long-running jobs can be resumed.
 * - Downloads completed MP4s atomically (`.part` -> `.mp4`) into app-private storage.
 */
internal class CloudVideoExecutionAdapter(
    private val context: Context,
    private val credentialStore: CloudVideoCredentialStore = CloudVideoCredentialStore(context),
    httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .build(),
) : CloudVideoPort {

    private val transport = CloudVideoTransport(httpClient)
    private val active = ConcurrentHashMap<String, Job>()

    private val jobsDir: File
        get() = File(context.filesDir, "video_cloud_jobs").apply { mkdirs() }

    override suspend fun pendingJobs(config: CloudVideoConfig): List<String> = withContext(Dispatchers.IO) {
        if (!config.isConfigured) return@withContext emptyList()
        jobsDir.listFiles().orEmpty().asSequence()
            .filter { it.extension == "json" && it.length() in 1..65536 }
            .sortedByDescending { it.lastModified() }
            .mapNotNull { file ->
                try {
                    val json = JSONObject(file.readText())
                    val id = json.getString("providerJobId")
                    id.takeIf { it.isNotBlank() && file == recordFile(it, config) &&
                        matchesJobScope(json, config) }
                } catch (_: java.io.IOException) {
                    null // Another run may have finished during the directory scan.
                } catch (_: org.json.JSONException) {
                    null // Isolate damaged records.
                }
            }.toList()
    }

    override suspend fun forgetJob(config: CloudVideoConfig, providerJobId: String): Boolean =
        withContext(Dispatchers.IO) {
            val owner = currentCoroutineContext().job
            if (active.putIfAbsent(providerJobId, owner) != null) return@withContext false
            try {
                val file = recordFile(providerJobId, config)
                if (!file.exists()) return@withContext true
                readSavedJobIsI2v(providerJobId, config)
                android.util.AtomicFile(file).delete()
                !file.exists()
            } finally {
                active.remove(providerJobId, owner)
            }
        }

    private val outputsDir: File
        get() = File(context.filesDir, "video_cloud_outputs").apply { mkdirs() }

    override fun loadSavedConfig(): CloudVideoConfig = credentialStore.load()

    override fun saveConfig(config: CloudVideoConfig) = credentialStore.save(config)

    override fun detectProtocol(baseUrl: String): CloudVideoProtocol =
        CloudVideoProtocolRegistry.detectProtocol(baseUrl)

    override fun defaultCapabilities(
        protocol: CloudVideoProtocol,
        modelId: String,
    ) = CloudVideoProtocolRegistry.defaultCapabilities(protocol, modelId)

    override suspend fun listModels(config: CloudVideoConfig): Result<List<CloudVideoModelOption>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val spec = CloudVideoProtocolRegistry.buildModelsListSpec(config)
                    ?: return@runCatching curatedFallbackModels(config.protocol)
                val response = executeHttp(spec)
                if (!response.isSuccessful) {
                    error("HTTP ${response.code}")
                }
                val rawIds = CloudVideoProtocolRegistry.parseModelsResponse(response.body)
                val videoFocused = rawIds.filter { isLikelyVideoModel(it) }
                val effective = (if (videoFocused.isNotEmpty()) videoFocused else rawIds).take(60)
                if (effective.isEmpty()) {
                    curatedFallbackModels(config.protocol)
                } else {
                    effective.map { id ->
                        CloudVideoModelOption(
                            id = id,
                            displayName = id,
                            capabilities = defaultCapabilities(config.protocol, id),
                        )
                    }
                }
            }.onFailure { if (it is CancellationException) throw it }
        }

    override suspend fun probe(config: CloudVideoConfig): CloudVideoProbeResult =
        withContext(Dispatchers.IO) {
            val startMs = System.currentTimeMillis()
            val detected = detectProtocol(config.baseUrl)
            if (config.baseUrl.isBlank()) {
                return@withContext CloudVideoProbeResult(
                    reachable = false,
                    detectedProtocol = detected,
                    message = "Base URL is empty",
                )
            }
            if (config.apiKey.isBlank()) {
                return@withContext CloudVideoProbeResult(
                    reachable = false,
                    detectedProtocol = detected,
                    message = "API Key is empty",
                )
            }
            val modelsSpec = CloudVideoProtocolRegistry.buildModelsListSpec(config)
            if (modelsSpec == null) {
                return@withContext CloudVideoProbeResult(
                    reachable = false,
                    detectedProtocol = config.protocol,
                    message = "No model discovery endpoint. Connection not verified.",
                    latencyMs = System.currentTimeMillis() - startMs,
                )
            }
            runCatching {
                val resp = executeHttp(modelsSpec)
                val latency = System.currentTimeMillis() - startMs
                if (resp.isSuccessful) {
                    val models = CloudVideoProtocolRegistry.parseModelsResponse(resp.body)
                    CloudVideoProbeResult(
                        reachable = true,
                        detectedProtocol = config.protocol,
                        message = "Connected (${models.size} models)",
                        latencyMs = latency,
                        modelCount = models.size,
                    )
                } else {
                    CloudVideoProbeResult(
                        reachable = false,
                        detectedProtocol = config.protocol,
                        message = "HTTP ${resp.code}",
                        latencyMs = latency,
                    )
                }
            }.getOrElse { err ->
                if (err is CancellationException) throw err
                CloudVideoProbeResult(
                    reachable = false,
                    detectedProtocol = config.protocol,
                    message = err.javaClass.simpleName,
                    latencyMs = System.currentTimeMillis() - startMs,
                )
            }
        }

    override suspend fun submitAndAwait(
        config: CloudVideoConfig,
        request: CloudVideoRequest,
        onProgress: (CloudVideoProgress) -> Unit,
    ): CloudVideoExecutionResult = withContext(Dispatchers.IO) {
        if (!config.isConfigured) {
            return@withContext CloudVideoExecutionResult.Failed(
                code = "CLOUD_NOT_CONFIGURED",
                message = "Cloud API base URL, API key, and model ID are required",
            )
        }
        val owner = currentCoroutineContext().job
        var registered: String? = null
        try {
            onProgress(CloudVideoProgress(CloudVideoStage.PREPARING, 0.05f, detail = "Preparing payload"))
            executeCloudPipeline(request, ::encodeImageIfLocal) { firstFramePayload, lastFramePayload ->
                owner.ensureActive()
                onProgress(CloudVideoProgress(CloudVideoStage.SUBMITTING, 0.12f, detail = "Submitting job"))
                val submitSpec = CloudVideoProtocolRegistry.buildSubmitSpec(
                    config = config,
                    request = request,
                    firstFramePayload = firstFramePayload,
                    lastFramePayload = lastFramePayload,
                )
                val submitResp = executeHttp(submitSpec)
                if (!submitResp.isSuccessful) {
                    return@executeCloudPipeline CloudVideoExecutionResult.Failed(
                        code = "HTTP_${submitResp.code}",
                        message = "Submit failed with HTTP ${submitResp.code}",
                    )
                }
                val parsed = CloudVideoProtocolRegistry.parseSubmitResponse(submitResp.body, config)
                if (parsed.immediateVideoUrl != null) {
                    val jobId = parsed.jobId ?: "sync-${System.currentTimeMillis()}"
                    return@executeCloudPipeline downloadAndFinalize(config, jobId, parsed.immediateVideoUrl, onProgress)
                }
                val jobId = parsed.jobId ?: return@executeCloudPipeline CloudVideoExecutionResult.Failed(
                    code = "MISSING_JOB_ID",
                    message = parsed.errorMessage ?: "Provider returned no task ID",
                )

                check(active.putIfAbsent(jobId, owner) == null) { "Job already active" }
                registered = jobId
                val isI2v = !request.firstFrameUri.isNullOrBlank()
                persistJobRecord(jobId = jobId, config = config, isImageToVideo = isI2v)
                onProgress(CloudVideoProgress(CloudVideoStage.QUEUED, 0.15f, jobId))

                pollAndDownload(
                    config = config,
                    jobId = jobId,
                    isImageToVideo = isI2v,
                    onProgress = onProgress,
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Exception) {
            CloudVideoExecutionResult.Failed(
                code = "CLOUD_EXCEPTION",
                message = "Cloud video failed (${t.javaClass.simpleName})", providerJobId = registered,
            )
        } finally {
            registered?.let { active.remove(it, owner) }
        }
    }

    override suspend fun resumeJob(
        config: CloudVideoConfig,
        providerJobId: String,
        onProgress: (CloudVideoProgress) -> Unit,
    ): CloudVideoExecutionResult = withContext(Dispatchers.IO) {
        val owner = currentCoroutineContext().job
        check(active.putIfAbsent(providerJobId, owner) == null) { "Job already active" }
        try {
            val isI2v = readSavedJobIsI2v(providerJobId, config)
            pollAndDownload(
                config = config,
                jobId = providerJobId,
                isImageToVideo = isI2v,
                onProgress = onProgress,
            )
        } finally {
            active.remove(providerJobId, owner)
        }
    }

    override fun cancel(providerJobId: String?) {
        // Pending submissions are owned by their caller coroutine. Never cancel unrelated work.
        if (providerJobId != null) active[providerJobId]?.cancel()
    }

    private suspend fun pollAndDownload(
        config: CloudVideoConfig,
        jobId: String,
        isImageToVideo: Boolean,
        onProgress: (CloudVideoProgress) -> Unit,
    ): CloudVideoExecutionResult {
        var attempt = 0
        while (attempt < MAX_POLL_ATTEMPTS) {
            currentCoroutineContext().ensureActive()
            val pollSpec = CloudVideoProtocolRegistry.buildPollSpec(config, jobId, isImageToVideo)
            val pollResp = executeHttp(pollSpec)
            if (!pollResp.isSuccessful) {
                return CloudVideoExecutionResult.Failed(
                    code = "POLL_HTTP_${pollResp.code}",
                    message = "Poll failed with HTTP ${pollResp.code}",
                    providerJobId = jobId,
                )
            }
            val parsed = CloudVideoProtocolRegistry.parsePollResponse(pollResp.body)
            when (parsed.stage) {
                CloudVideoStage.SUCCEEDED -> {
                    val downloadUrl = parsed.videoUrl ?: parsed.fileId?.let { fileId ->
                        resolveMiniMaxDownloadUrl(config, fileId)
                    }
                    if (downloadUrl.isNullOrBlank()) {
                        return CloudVideoExecutionResult.Failed(
                            code = "MISSING_VIDEO_URL",
                            message = "Job succeeded but no downloadable video URL was returned",
                            providerJobId = jobId,
                        )
                    }
                    return downloadAndFinalize(config, jobId, downloadUrl, onProgress)
                }
                CloudVideoStage.FAILED -> {
                    android.util.AtomicFile(recordFile(jobId, config)).delete()
                    return CloudVideoExecutionResult.Failed(
                        code = "PROVIDER_FAILED",
                        message = parsed.errorMessage ?: "Provider reported failure (${parsed.rawStatus})",
                        providerJobId = jobId,
                    )
                }
                CloudVideoStage.CANCELED -> {
                    android.util.AtomicFile(recordFile(jobId, config)).delete()
                    return CloudVideoExecutionResult.Canceled(jobId)
                }
                else -> {
                    val fraction = if (parsed.progressFraction > 0f) {
                        0.15f + parsed.progressFraction * 0.70f
                    } else {
                        (0.18f + (attempt / 60f) * 0.65f).coerceAtMost(0.85f)
                    }
                    onProgress(
                        CloudVideoProgress(
                            stage = parsed.stage,
                            progressFraction = fraction,
                            providerJobId = jobId,
                            detail = parsed.rawStatus.ifBlank { parsed.stage.name },
                        ),
                    )
                }
            }
            attempt++
            delay(POLL_INTERVAL_MS)
        }
        return CloudVideoExecutionResult.Failed(
            code = "POLL_TIMEOUT",
            message = "Cloud video job timed out while polling",
            providerJobId = jobId,
        )
    }

    private suspend fun resolveMiniMaxDownloadUrl(config: CloudVideoConfig, fileId: String): String? {
        val spec = CloudVideoProtocolRegistry.buildMiniMaxFileRetrieveSpec(config, fileId)
        val resp = executeHttp(spec)
        if (!resp.isSuccessful) return null
        val json = runCatching { JSONObject(resp.body) }.getOrNull() ?: return null
        return json.optJSONObject("file")?.optString("download_url")?.takeIf { it.isNotBlank() }
    }

    private suspend fun downloadAndFinalize(
        config: CloudVideoConfig,
        jobId: String,
        videoUrl: String,
        onProgress: (CloudVideoProgress) -> Unit,
    ): CloudVideoExecutionResult {
        onProgress(CloudVideoProgress(CloudVideoStage.DOWNLOADING, 0.88f, providerJobId = jobId, detail = "Downloading MP4"))
        val safeName = "cloud_${UUID.randomUUID()}"
        val partFile = File(outputsDir, "$safeName.mp4.part")
        val finalFile = File(outputsDir, "$safeName.mp4")
        val meta = try {
            transport.download(config, videoUrl, partFile)
            currentCoroutineContext().ensureActive()
            onProgress(CloudVideoProgress(CloudVideoStage.PUBLISHING, 0.96f, jobId, "Reading metadata"))
            val metadata = probeVideoMeta(partFile)
            check(metadata.width > 0 && metadata.height > 0 && metadata.durationMs > 0) { "Invalid video" }
            currentCoroutineContext().ensureActive()
            check(partFile.renameTo(finalFile)) { "Cannot publish video" }
            metadata
        } finally {
            partFile.delete()
        }
        android.util.AtomicFile(recordFile(jobId, config)).delete()
        onProgress(CloudVideoProgress(CloudVideoStage.SUCCEEDED, 1f, providerJobId = jobId, detail = "Completed"))
        return CloudVideoExecutionResult.Succeeded(
            localVideoPath = finalFile.absolutePath,
            mediaAssetId = safeName,
            providerJobId = jobId,
            width = meta.width,
            height = meta.height,
            durationMs = meta.durationMs,
        )
    }

    private fun encodeImageIfLocal(rawUri: String?): String? {
        val trimmed = rawUri?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://") || trimmed.startsWith("data:")) {
            return trimmed
        }
        val bytes = readLocalImageBytes(trimmed) ?: return null
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        require(options.outWidth > 0 && options.outHeight > 0)
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize.coerceAtLeast(1) > MAX_IMAGE_EDGE_PX * 2) {
            options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
        }
        options.inJustDecodeBounds = false
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        val scaled = scaleDownIfNeeded(bitmap, MAX_IMAGE_EDGE_PX)
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 90, out)
        if (scaled !== bitmap) scaled.recycle()
        bitmap.recycle()
        val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        return "data:image/jpeg;base64,$b64"
    }

    private fun readLocalImageBytes(rawUri: String): ByteArray? = runCatching {
        val input = when {
            rawUri.startsWith("content://") -> context.contentResolver.openInputStream(Uri.parse(rawUri))
            rawUri.startsWith("file://") -> Uri.parse(rawUri).path?.let { File(it).inputStream() }
            else -> File(rawUri).inputStream()
        }
        input?.use {
            val out = ByteArrayOutputStream()
            CloudVideoTransport.copyBounded(it, out, 24L * 1024 * 1024)
            out.toByteArray()
        }
    }.getOrNull()

    private fun scaleDownIfNeeded(bitmap: Bitmap, maxEdge: Int): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        val longest = maxOf(w, h)
        if (longest <= maxEdge) return bitmap
        val ratio = maxEdge.toFloat() / longest.toFloat()
        return Bitmap.createScaledBitmap(
            bitmap,
            (w * ratio).toInt().coerceAtLeast(1),
            (h * ratio).toInt().coerceAtLeast(1),
            true,
        )
    }

    private data class VideoMeta(val width: Int, val height: Int, val durationMs: Long)

    private fun probeVideoMeta(file: File): VideoMeta {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val d = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            VideoMeta(w, h, d)
        } catch (_: Throwable) {
            VideoMeta(0, 0, 0L)
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun CloudVideoConfig.jobScope(): String {
        val path = if (protocol == CloudVideoProtocol.CUSTOM_ASYNC_JSON) customStatusPathTemplate else ""
        return UUID.nameUUIDFromBytes("$credentialScope\u0000$path".toByteArray()).toString()
    }

    private fun matchesJobScope(json: JSONObject, config: CloudVideoConfig): Boolean =
        json.optString("protocol") == config.protocol.id && json.optString("modelId") == config.modelId &&
            (!json.has("scope") || json.optString("scope") == config.jobScope())

    private fun recordFile(jobId: String, config: CloudVideoConfig): File {
        val identity = listOf(config.credentialScope, config.modelId, jobId).joinToString("\u0000")
        return File(jobsDir, "${UUID.nameUUIDFromBytes(identity.toByteArray())}.json")
    }

    private fun persistJobRecord(jobId: String, config: CloudVideoConfig, isImageToVideo: Boolean) {
        val file = recordFile(jobId, config)
        val json = JSONObject().apply {
            put("providerJobId", jobId)
            put("protocol", config.protocol.id)
            put("modelId", config.modelId)
            put("isImageToVideo", isImageToVideo)
            put("scope", config.jobScope())
            put("createdAtMs", System.currentTimeMillis())
        }
        val atomic = android.util.AtomicFile(file)
        val stream = atomic.startWrite()
        try {
            stream.write(json.toString().toByteArray())
            atomic.finishWrite(stream)
        } catch (e: Exception) {
            atomic.failWrite(stream)
            throw e
        }
    }

    private fun readSavedJobIsI2v(jobId: String, config: CloudVideoConfig): Boolean {
        val file = recordFile(jobId, config)
        val legacy = File(jobsDir, jobId.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(64) + ".json")
        val record = android.util.AtomicFile(if (file.exists()) file else legacy)
        val json = JSONObject(record.readFully().decodeToString())
        require(json.getString("providerJobId") == jobId && matchesJobScope(json, config)) { "Mismatched cloud video job" }
        return json.getBoolean("isImageToVideo")
    }

    private data class HttpResponseData(val code: Int, val isSuccessful: Boolean, val body: String)

    private suspend fun executeHttp(spec: CloudVideoProtocolRegistry.HttpSpec): HttpResponseData {
        val builder = Request.Builder().url(spec.url)
        require(spec.headers.keys.none { it.equals("Host", ignoreCase = true) })
        spec.headers.forEach { (k, v) -> builder.header(k, v) }
        val jsonType = "application/json; charset=utf-8".toMediaType()
        when (spec.method.uppercase()) {
            "POST" -> builder.post((spec.jsonBody ?: "{}").toRequestBody(jsonType))
            "DELETE" -> builder.delete()
            else -> builder.get()
        }
        return transport.execute(builder.build()) { resp ->
            val bytes = ByteArrayOutputStream()
            resp.body?.byteStream()?.let { CloudVideoTransport.copyBounded(it, bytes, 4L * 1024 * 1024) }
            HttpResponseData(
                code = resp.code,
                isSuccessful = resp.isSuccessful,
                body = bytes.toString("UTF-8"),
            )
        }
    }

    private fun isLikelyVideoModel(id: String): Boolean {
        val lower = id.lowercase()
        return listOf("video", "veo", "sora", "wan", "seedance", "kling", "hailuo", "vidu", "luma", "runway", "cogvideo", "t2v", "i2v")
            .any { lower.contains(it) }
    }

    private fun curatedFallbackModels(protocol: CloudVideoProtocol): List<CloudVideoModelOption> {
        val ids = when (protocol) {
            CloudVideoProtocol.DASHSCOPE_WANX -> listOf("wan2.2-t2v-plus", "wan2.2-i2v-plus", "wan2.1-t2v-turbo")
            CloudVideoProtocol.VOLCENGINE_ARK -> listOf("doubao-seedance-1-0-pro-250528", "doubao-seedance-1-0-lite-t2v-250428")
            CloudVideoProtocol.MINIMAX_HAILUO -> listOf("MiniMax-Hailuo-02", "T2V-01-Director", "I2V-01-Director")
            CloudVideoProtocol.KLING_AI -> listOf("kling-v2-master", "kling-v1-6", "kling-v1-5")
            CloudVideoProtocol.SILICONFLOW -> listOf("Wan-AI/Wan2.2-T2V-A14B", "Wan-AI/Wan2.2-I2V-A14B")
            CloudVideoProtocol.GEMINI_VEO -> listOf("veo-3.0-generate-preview", "veo-2.0-generate-001")
            CloudVideoProtocol.OPENAI_COMPATIBLE,
            CloudVideoProtocol.CUSTOM_ASYNC_JSON -> listOf("sora-2", "veo-3.0-generate-preview", "wan2.2-t2v-plus", "kling-v2-master")
        }
        return ids.map { id ->
            CloudVideoModelOption(
                id = id,
                displayName = id,
                capabilities = defaultCapabilities(protocol, id),
            )
        }
    }

    companion object {
        private const val POLL_INTERVAL_MS = 3_000L
        private const val MAX_POLL_ATTEMPTS = 240 // up to 12 minutes
        private const val MAX_IMAGE_EDGE_PX = 1920
    }
}
