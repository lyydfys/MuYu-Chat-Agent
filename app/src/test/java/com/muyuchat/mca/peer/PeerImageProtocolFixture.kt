package com.muyuchat.mca.peer

import android.content.Context
import android.net.Uri
import com.muyuchat.mca.LocalImageGenerationOptions
import com.muyuchat.mca.LocalImageInputDraft
import com.muyuchat.mca.LocalImageOutput
import com.muyuchat.mca.LocalImageProgress
import com.muyuchat.mca.LocalImageResult
import com.muyuchat.mca.LocalImageWorkerCancelledException
import com.muyuchat.mca.LocalImageWorkerException
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Explicit loopback consumer to exercise the LAN server independently of local inference. */
internal data class PeerImageRemoteConfig(
    val baseUrl: String,
    val apiKey: String,
    val remoteModelId: String?,
    val remoteUpscalerId: String?,
) {
    fun hostLabel(): String = java.net.URI(baseUrl).authority
}

internal object PeerImageProtocolFixture {
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 45_000
    private const val STATUS_POLL_INTERVAL_MS = 250L
    private const val STATUS_READ_TIMEOUT_MS = 5_000

    fun stop(config: PeerImageRemoteConfig): Int {
        val response = httpPostJson(
            url = "${config.baseUrl}/v1/mca/peer/stop",
            apiKey = config.apiKey,
            requestId = "test-stop",
            body = "{}",
            readTimeoutMs = STATUS_READ_TIMEOUT_MS
        )
        return JSONObject(response).getInt("cancelled_image_requests")
    }

    suspend fun generateRemote(
        appContext: Context,
        config: PeerImageRemoteConfig,
        prompt: String,
        options: LocalImageGenerationOptions,
        inputDraft: LocalImageInputDraft = LocalImageInputDraft(),
        requestId: String,
        onProgress: (LocalImageProgress) -> Unit = {}
    ): LocalImageResult = withContext(Dispatchers.IO) {
        val baseUrl = config.baseUrl.trimEnd('/')
        require(baseUrl.isNotBlank()) { "Remote peer host URL is empty." }
        val initB64 = readReferenceBase64(appContext, inputDraft.inputImageReference)
            ?: options.inputImage?.path?.let { readFileBase64(File(it)) }
        val maskB64 = readReferenceBase64(appContext, inputDraft.maskImageReference)
            ?: options.maskImage?.path?.let { readFileBase64(File(it)) }
        val refB64List = buildList {
            inputDraft.referenceImageReferences.forEach { ref ->
                readReferenceBase64(appContext, ref)?.let(::add)
            }
            if (isEmpty()) {
                options.referenceImages.forEach { prep ->
                    readFileBase64(File(prep.path))?.let(::add)
                }
            }
        }

        val useImg2Img = initB64 != null || maskB64 != null || refB64List.isNotEmpty()
        val endpoint = if (useImg2Img) "$baseUrl/sdapi/v1/img2img" else "$baseUrl/sdapi/v1/txt2img"
        val payload = JSONObject().apply {
            put("prompt", prompt)
            options.negativePrompt?.let { put("negative_prompt", it) }
            options.width?.let { put("width", it) }
            options.height?.let { put("height", it) }
            options.steps?.let { put("steps", it) }
            options.cfgScale?.let { put("cfg_scale", it) }
            options.seed?.let { put("seed", it) }
            options.sampleMethod?.takeIf(String::isNotBlank)?.let { put("sampler_name", it) }
            put("batch_size", options.batchCount.coerceAtLeast(1))
            options.strength?.let { put("denoising_strength", it) }
            config.remoteModelId?.takeIf(String::isNotBlank)?.let { modelId ->
                put("model", modelId)
                val overrideSettings = JSONObject().put("sd_model_checkpoint", modelId)
                options.clipSkip?.let { skip ->
                    overrideSettings.put("CLIP_stop_at_last_layers", skip)
                }
                put("override_settings", overrideSettings)
            } ?: options.clipSkip?.let { skip ->
                put("override_settings", JSONObject().put("CLIP_stop_at_last_layers", skip))
            }
            if (initB64 != null) put("init_images", JSONArray().put(initB64))
            if (maskB64 != null) put("mask", maskB64)
            if (refB64List.isNotEmpty()) {
                put("reference_images", JSONArray().apply { refB64List.forEach(::put) })
            }
            options.ultraFix?.let { uf ->
                put(
                    "ultrafix",
                    JSONObject()
                        .put("enabled", true)
                        .put("target_width", uf.targetWidth)
                        .put("target_height", uf.targetHeight)
                        .put("strength", uf.strength)
                        .put("inversion_steps", uf.inversionSteps)
                        .put("refinement_steps", uf.refinementSteps)
                        .put("tile_size", uf.tileSize)
                        .put("overlap", uf.overlap)
                )
            }
        }

        val previewCacheFile = File(
            appContext.cacheDir,
            "peer-preview-${UUID.randomUUID()}.png"
        ).canonicalFile
        onProgress(
            LocalImageProgress(
                phase = "loading",
                message = "正在向远程主机 ${config.hostLabel()} 提交生图任务…",
                step = 0,
                steps = (options.steps ?: 1).coerceAtLeast(1),
                elapsedMs = 0L,
                secondsPerStep = 0.0,
                threads = 1,
                width = options.width ?: 0,
                height = options.height ?: 0,
                cancelRequested = false
            )
        )

        val startedMs = System.currentTimeMillis()
        try {
            val rawResponse = coroutineScope {
                val poller = launch {
                    while (isActive) {
                        pollPeerStatus(
                            baseUrl = baseUrl,
                            apiKey = config.apiKey,
                            startedMs = startedMs,
                            defaultSteps = (options.steps ?: 1).coerceAtLeast(1),
                            defaultWidth = options.width ?: 0,
                            defaultHeight = options.height ?: 0,
                            previewFile = previewCacheFile,
                            isUpscale = false,
                            onProgress = onProgress
                        )
                        delay(STATUS_POLL_INTERVAL_MS)
                    }
                }
                try {
                    httpPostJson(
                        url = endpoint,
                        apiKey = config.apiKey,
                        requestId = requestId,
                        body = payload.toString()
                    )
                } finally {
                    poller.cancelAndJoin()
                }
            }

            val responseJson = JSONObject(rawResponse)
            val images = responseJson.optJSONArray("images")
                ?: throw LocalImageWorkerException("Remote peer response did not include an images array.")
            if (images.length() <= 0) {
                throw LocalImageWorkerException("Remote peer returned zero generated images.")
            }
            val parsedInfo = runCatching { JSONObject(responseJson.optString("info")) }.getOrNull()
            val allSeeds = parsedInfo?.optJSONArray("all_seeds")
            val outputs = buildList {
                for (index in 0 until images.length()) {
                    val encoded = images.optString(index).trim()
                    val bytes = decodeBase64Image(encoded)
                    val seed = options.seed?.let { it.toLong() + index.toLong() }
                        ?: allSeeds?.optLong(index, -1L)?.takeIf { it >= 0L }
                        ?: parsedInfo?.optLong("seed", -1L)?.takeIf { it >= 0L }
                    add(
                        LocalImageOutput(
                            bytes = bytes,
                            mimeType = "image/png",
                            seed = seed,
                            index = index
                        )
                    )
                }
            }
            val metadataJson = JSONObject()
                .put("remotePeerExecution", true)
                .put("remoteHost", config.hostLabel())
                .put("remoteBaseUrl", config.baseUrl)
                .put("remoteModelId", config.remoteModelId ?: "")
                .put("remoteInfo", responseJson.optString("info"))
                .toString()
            LocalImageResult(
                bytes = outputs.first().bytes,
                mimeType = "image/png",
                executionMetadataJson = metadataJson,
                seed = outputs.first().seed,
                outputs = outputs
            )
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                runCatching {
                    httpPostJson(
                        url = "$baseUrl/v1/mca/peer/stop",
                        apiKey = config.apiKey,
                        requestId = requestId,
                        body = "{}",
                        readTimeoutMs = STATUS_READ_TIMEOUT_MS
                    )
                }
            }
            throw LocalImageWorkerCancelledException()
        } finally {
            runCatching { previewCacheFile.delete() }
        }
    }

    suspend fun upscaleRemote(
        appContext: Context,
        config: PeerImageRemoteConfig,
        inputImageReference: String,
        targetScale: Int,
        requestId: String,
        onProgress: (LocalImageProgress) -> Unit = {}
    ): LocalImageResult = withContext(Dispatchers.IO) {
        val baseUrl = config.baseUrl.trimEnd('/')
        require(baseUrl.isNotBlank()) { "Remote peer host URL is empty." }
        val inputB64 = readReferenceBase64(appContext, inputImageReference)
            ?: throw LocalImageWorkerException("Unable to read source image for remote peer upscale.")
        val payload = JSONObject().apply {
            put("image", inputB64)
            put("scale", targetScale)
            config.remoteUpscalerId?.takeIf(String::isNotBlank)?.let { put("upscaler", it) }
        }
        onProgress(
            LocalImageProgress(
                phase = "upscaling",
                message = "正在通过远程主机 ${config.hostLabel()} 执行超分…",
                step = 0,
                steps = 1,
                elapsedMs = 0L,
                secondsPerStep = 0.0,
                threads = 1,
                width = 0,
                height = 0,
                cancelRequested = false
            )
        )
        val startedMs = System.currentTimeMillis()
        try {
            val rawResponse = coroutineScope {
                val poller = launch {
                    while (isActive) {
                        pollPeerStatus(
                            baseUrl = baseUrl,
                            apiKey = config.apiKey,
                            startedMs = startedMs,
                            defaultSteps = 1,
                            defaultWidth = 0,
                            defaultHeight = 0,
                            previewFile = null,
                            isUpscale = true,
                            onProgress = onProgress
                        )
                        delay(STATUS_POLL_INTERVAL_MS)
                    }
                }
                try {
                    httpPostJson(
                        url = "$baseUrl/v1/images/upscale",
                        apiKey = config.apiKey,
                        requestId = requestId,
                        body = payload.toString()
                    )
                } finally {
                    poller.cancelAndJoin()
                }
            }
            val root = JSONObject(rawResponse)
            val firstData = root.optJSONArray("data")?.optJSONObject(0)
                ?: throw LocalImageWorkerException("Remote peer upscale returned empty data.")
            val bytes = decodeBase64Image(firstData.optString("b64_json"))
            val metadataJson = JSONObject()
                .put("remotePeerExecution", true)
                .put("remoteHost", config.hostLabel())
                .put("remoteBaseUrl", config.baseUrl)
                .put("remoteUpscaler", firstData.optString("upscaler"))
                .put("scale", firstData.optInt("scale", targetScale))
                .toString()
            LocalImageResult(
                bytes = bytes,
                mimeType = "image/png",
                executionMetadataJson = metadataJson,
                seed = null
            )
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                runCatching {
                    httpPostJson(
                        url = "$baseUrl/v1/mca/peer/stop",
                        apiKey = config.apiKey,
                        requestId = requestId,
                        body = "{}",
                        readTimeoutMs = STATUS_READ_TIMEOUT_MS
                    )
                }
            }
            throw LocalImageWorkerCancelledException()
        }
    }

    private fun pollPeerStatus(
        baseUrl: String,
        apiKey: String,
        startedMs: Long,
        defaultSteps: Int,
        defaultWidth: Int,
        defaultHeight: Int,
        previewFile: File?,
        isUpscale: Boolean,
        onProgress: (LocalImageProgress) -> Unit
    ) {
        val (code, body) = runCatching {
            httpGetJson("$baseUrl/v1/mca/peer/status", apiKey)
        }.getOrNull() ?: return
        if (code !in 200..299 || body.isBlank()) return
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return
        val phase = json.optString("phase").takeIf(String::isNotBlank)
            ?: if (isUpscale) "upscaling" else "sampling"
        if (phase == "idle" && !json.optBoolean("busy", false)) return
        val step = json.optInt("step", 0).coerceAtLeast(0)
        val totalSteps = json.optInt("total_steps", defaultSteps).coerceAtLeast(1)
        val previewDataUrl = json.optString("preview_data_url")
            .takeIf { it.isNotBlank() && !json.isNull("preview_data_url") }
        var previewPath = ""
        if (previewDataUrl != null && previewFile != null) {
            val decodedPreview = runCatching { decodeBase64Image(previewDataUrl) }.getOrNull()
            if (decodedPreview != null && decodedPreview.isNotEmpty()) {
                runCatching {
                    val tmp = File(previewFile.parentFile, "${previewFile.name}.tmp")
                    FileOutputStream(tmp).use { it.write(decodedPreview) }
                    if (previewFile.exists()) previewFile.delete()
                    if (tmp.renameTo(previewFile)) {
                        previewPath = previewFile.absolutePath
                    }
                }
            }
        }
        val elapsedMs = (System.currentTimeMillis() - startedMs).coerceAtLeast(0L)
        onProgress(
            LocalImageProgress(
                phase = if (isUpscale) "upscaling" else phase,
                message = "远程主机计算中 ($step/$totalSteps)",
                step = step,
                steps = totalSteps,
                elapsedMs = elapsedMs,
                secondsPerStep = if (step > 0) elapsedMs / 1000.0 / step else 0.0,
                threads = 1,
                width = defaultWidth,
                height = defaultHeight,
                cancelRequested = false,
                previewPath = previewPath,
                previewMimeType = if (previewPath.isNotEmpty()) "image/png" else "",
                previewMode = if (previewPath.isNotEmpty()) "remote_peer" else "",
                previewStep = if (previewPath.isNotEmpty()) step else 0
            )
        )
    }

    private fun readReferenceBase64(context: Context, ref: String?): String? {
        val raw = ref?.trim()?.takeIf(String::isNotEmpty) ?: return null
        if (raw.startsWith("data:image/")) {
            val comma = raw.indexOf(',')
            if (comma in 0 until raw.length - 1) return raw.substring(comma + 1)
        }
        val bytes = when {
            raw.startsWith("content://") ->
                context.contentResolver.openInputStream(Uri.parse(raw))?.use { it.readBytes() }
            raw.startsWith("file://") ->
                runCatching { File(Uri.parse(raw).path ?: "").takeIf(File::isFile)?.readBytes() }.getOrNull()
            else -> File(raw).takeIf(File::isFile)?.readBytes()
        } ?: return null
        if (bytes.isEmpty()) return null
        return Base64.getEncoder().encodeToString(bytes)
    }

    private fun readFileBase64(file: File): String? =
        file.takeIf(File::isFile)?.readBytes()?.takeIf(ByteArray::isNotEmpty)?.let {
            Base64.getEncoder().encodeToString(it)
        }

    private fun decodeBase64Image(raw: String): ByteArray {
        val trimmed = raw.trim()
        val payload = if (trimmed.startsWith("data:", ignoreCase = true)) {
            val comma = trimmed.indexOf(',')
            if (comma >= 0) trimmed.substring(comma + 1) else trimmed
        } else {
            trimmed
        }
        return Base64.getMimeDecoder().decode(payload)
    }

    private fun httpGetJson(url: String, apiKey: String): Pair<Int, String> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = STATUS_READ_TIMEOUT_MS
            readTimeout = STATUS_READ_TIMEOUT_MS
            if (apiKey.isNotBlank()) {
                setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
            }
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..399) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            code to body
        } finally {
            conn.disconnect()
        }
    }

    private fun httpPostJson(
        url: String,
        apiKey: String,
        requestId: String,
        body: String,
        readTimeoutMs: Int = READ_TIMEOUT_MS
    ): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = readTimeoutMs
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("X-Client-Request-Id", requestId)
            if (apiKey.isNotBlank()) {
                setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
            }
        }
        return try {
            conn.outputStream.use { out ->
                out.write(body.toByteArray(Charsets.UTF_8))
                out.flush()
            }
            val code = conn.responseCode
            val stream = if (code in 200..399) conn.inputStream else conn.errorStream
            val responseText = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                throw LocalImageWorkerException("Remote peer HTTP $code: ${responseText.take(256)}")
            }
            responseText
        } finally {
            conn.disconnect()
        }
    }
}
