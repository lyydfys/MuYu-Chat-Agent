package com.muyuchat.mca.video.cloud

import com.muyuchat.core.video.contract.CloudVideoConfig
import com.muyuchat.core.video.contract.CloudVideoMode
import com.muyuchat.core.video.contract.CloudVideoModelCapabilities
import com.muyuchat.core.video.contract.CloudVideoProtocol
import com.muyuchat.core.video.contract.CloudVideoRequest
import com.muyuchat.core.video.contract.CloudVideoStage
import org.json.JSONArray
import org.json.JSONObject

/**
 * Multi-provider protocol adapter registry for commercial & gateway async Cloud Video APIs.
 *
 * Pure JVM/org.json logic (no Android Context required) so every protocol's URL building,
 * payload serialization, and response parsing can be thoroughly unit-tested on JVM.
 */
object CloudVideoProtocolRegistry {

    data class HttpSpec(
        val method: String,
        val url: String,
        val headers: Map<String, String>,
        val jsonBody: String? = null,
    )

    data class SubmitParseResult(
        val jobId: String?,
        val immediateVideoUrl: String? = null,
        val errorMessage: String? = null,
    )

    data class PollParseResult(
        val stage: CloudVideoStage,
        val progressFraction: Float = 0f,
        val videoUrl: String? = null,
        val fileId: String? = null,
        val errorMessage: String? = null,
        val rawStatus: String = "",
    )

    fun detectProtocol(baseUrl: String): CloudVideoProtocol {
        val lower = baseUrl.trim().lowercase()
        return when {
            lower.contains("dashscope.aliyuncs.com") -> CloudVideoProtocol.DASHSCOPE_WANX
            lower.contains("volces.com") || lower.contains("volcengine") -> CloudVideoProtocol.VOLCENGINE_ARK
            lower.contains("minimax.chat") || lower.contains("minimaxi.com") -> CloudVideoProtocol.MINIMAX_HAILUO
            lower.contains("klingai.com") -> CloudVideoProtocol.KLING_AI
            lower.contains("siliconflow.cn") || lower.contains("siliconflow.com") -> CloudVideoProtocol.SILICONFLOW
            lower.contains("generativelanguage.googleapis.com") -> CloudVideoProtocol.GEMINI_VEO
            else -> CloudVideoProtocol.OPENAI_COMPATIBLE
        }
    }

    fun defaultCapabilities(
        protocol: CloudVideoProtocol,
        modelId: String,
    ): CloudVideoModelCapabilities {
        val lower = modelId.trim().lowercase()
        if (protocol == CloudVideoProtocol.OPENAI_COMPATIBLE && lower == AgnesFlash.MODEL) {
            return AgnesFlash.capabilities
        }
        return when (protocol) {
            CloudVideoProtocol.GEMINI_VEO -> CloudVideoModelCapabilities(
                supportedModes = setOf(
                    CloudVideoMode.TEXT_TO_VIDEO,
                    CloudVideoMode.IMAGE_TO_VIDEO,
                    CloudVideoMode.FIRST_LAST_FRAME,
                ),
                aspectRatios = listOf("16:9", "9:16"),
                resolutions = listOf("720p", "1080p"),
                durationsSec = listOf(4, 6, 8),
                supportsAudio = lower.contains("veo-3") || lower.contains("veo3") || lower.isBlank(),
                supportsSeed = true,
                supportsNegativePrompt = true,
            )
            CloudVideoProtocol.VOLCENGINE_ARK -> CloudVideoModelCapabilities(
                supportedModes = setOf(
                    CloudVideoMode.TEXT_TO_VIDEO,
                    CloudVideoMode.IMAGE_TO_VIDEO,
                    CloudVideoMode.FIRST_LAST_FRAME,
                ),
                aspectRatios = listOf("16:9", "9:16", "1:1", "4:3", "3:4"),
                resolutions = listOf("480p", "720p", "1080p"),
                durationsSec = listOf(5, 10),
                supportsAudio = lower.contains("1-5") || lower.contains("2-0") || lower.contains("audio"),
                supportsSeed = true,
                supportsNegativePrompt = false,
            )
            CloudVideoProtocol.DASHSCOPE_WANX -> CloudVideoModelCapabilities(
                supportedModes = setOf(
                    CloudVideoMode.TEXT_TO_VIDEO,
                    CloudVideoMode.IMAGE_TO_VIDEO,
                    CloudVideoMode.FIRST_LAST_FRAME,
                ),
                aspectRatios = listOf("16:9", "9:16", "1:1"),
                resolutions = listOf("480p", "720p", "1080p"),
                durationsSec = listOf(5, 10),
                supportsAudio = lower.contains("wan2.6") || lower.contains("audio"),
                supportsSeed = true,
                supportsNegativePrompt = true,
            )
            CloudVideoProtocol.MINIMAX_HAILUO -> CloudVideoModelCapabilities(
                supportedModes = setOf(
                    CloudVideoMode.TEXT_TO_VIDEO,
                    CloudVideoMode.IMAGE_TO_VIDEO,
                    CloudVideoMode.FIRST_LAST_FRAME,
                ),
                aspectRatios = listOf("16:9", "9:16", "1:1"),
                resolutions = listOf("768p", "1080p"),
                durationsSec = listOf(6, 10),
                supportsAudio = false,
                supportsSeed = false,
                supportsNegativePrompt = false,
            )
            CloudVideoProtocol.KLING_AI -> CloudVideoModelCapabilities(
                supportedModes = setOf(
                    CloudVideoMode.TEXT_TO_VIDEO,
                    CloudVideoMode.IMAGE_TO_VIDEO,
                    CloudVideoMode.FIRST_LAST_FRAME,
                ),
                aspectRatios = listOf("16:9", "9:16", "1:1"),
                resolutions = listOf("720p", "1080p"),
                durationsSec = listOf(5, 10),
                supportsAudio = lower.contains("v2") || lower.contains("audio"),
                supportsSeed = false,
                supportsNegativePrompt = true,
            )
            CloudVideoProtocol.SILICONFLOW -> CloudVideoModelCapabilities(
                supportedModes = setOf(
                    CloudVideoMode.TEXT_TO_VIDEO,
                    CloudVideoMode.IMAGE_TO_VIDEO,
                ),
                aspectRatios = listOf("16:9", "9:16", "1:1"),
                resolutions = listOf("720p"),
                durationsSec = listOf(5),
                supportsAudio = false,
                supportsSeed = true,
                supportsNegativePrompt = true,
            )
            CloudVideoProtocol.OPENAI_COMPATIBLE,
            CloudVideoProtocol.CUSTOM_ASYNC_JSON -> CloudVideoModelCapabilities(
                supportedModes = setOf(
                    CloudVideoMode.TEXT_TO_VIDEO,
                    CloudVideoMode.IMAGE_TO_VIDEO,
                    CloudVideoMode.FIRST_LAST_FRAME,
                ),
                aspectRatios = listOf("16:9", "9:16", "1:1"),
                resolutions = listOf("720p", "1080p"),
                durationsSec = listOf(4, 5, 8, 10, 12),
                supportsAudio = lower.contains("sora") || lower.contains("veo") || lower.contains("audio"),
                supportsSeed = true,
                supportsNegativePrompt = true,
            )
        }
    }

    fun normalizeBaseUrl(raw: String): String = raw.trim().trimEnd('/')

    fun buildModelsListSpec(config: CloudVideoConfig): HttpSpec? {
        val base = if (AgnesFlash.matches(config)) AgnesFlash.base(config) else normalizeBaseUrl(config.baseUrl)
        if (base.isEmpty()) return null
        val headers = baseHeaders(config)
        return when (config.protocol) {
            CloudVideoProtocol.GEMINI_VEO -> HttpSpec(
                method = "GET",
                url = "$base/models",
                headers = headers,
            )
            CloudVideoProtocol.OPENAI_COMPATIBLE,
            CloudVideoProtocol.VOLCENGINE_ARK,
            CloudVideoProtocol.SILICONFLOW,
            CloudVideoProtocol.CUSTOM_ASYNC_JSON -> HttpSpec(
                method = "GET",
                url = "$base/models",
                headers = headers,
            )
            CloudVideoProtocol.DASHSCOPE_WANX -> HttpSpec(
                method = "GET",
                url = if (base == config.protocol.defaultBaseUrl)
                    "https://dashscope.aliyuncs.com/compatible-mode/v1/models" else "$base/models",
                headers = headers,
            )
            CloudVideoProtocol.MINIMAX_HAILUO,
            CloudVideoProtocol.KLING_AI -> null
        }
    }

    fun buildSubmitSpec(
        config: CloudVideoConfig,
        request: CloudVideoRequest,
        firstFramePayload: String? = request.firstFrameUri,
        lastFramePayload: String? = request.lastFrameUri,
    ): HttpSpec {
        val base = normalizeBaseUrl(config.baseUrl)
        val headers = baseHeaders(config).toMutableMap()
        headers["Content-Type"] = "application/json"
        if (AgnesFlash.matches(config)) {
            return AgnesFlash.submit(config, request, headers, firstFramePayload, lastFramePayload)
        }

        return when (config.protocol) {
            CloudVideoProtocol.OPENAI_COMPATIBLE -> {
                val body = JSONObject().apply {
                    put("model", config.modelId.trim())
                    put("prompt", request.prompt)
                    if (request.negativePrompt.isNotBlank()) put("negative_prompt", request.negativePrompt)
                    put("size", aspectRatioToSize(request.aspectRatio, request.resolution))
                    put("aspect_ratio", request.aspectRatio)
                    put("seconds", request.durationSec.toString())
                    put("duration", request.durationSec)
                    if (request.generateAudio) put("generate_audio", true)
                    request.seed?.let { put("seed", it) }
                    if (!firstFramePayload.isNullOrBlank()) {
                        put("image", firstFramePayload)
                        put("input_reference", firstFramePayload)
                    }
                    if (!lastFramePayload.isNullOrBlank()) {
                        put("last_frame_image", lastFramePayload)
                    }
                }
                HttpSpec(
                    method = "POST",
                    url = "$base/videos",
                    headers = headers,
                    jsonBody = body.toString(),
                )
            }

            CloudVideoProtocol.DASHSCOPE_WANX -> {
                headers["X-DashScope-Async"] = "enable"
                val input = JSONObject().apply {
                    put("prompt", request.prompt)
                    if (request.negativePrompt.isNotBlank()) put("negative_prompt", request.negativePrompt)
                    if (!firstFramePayload.isNullOrBlank()) put("img_url", firstFramePayload)
                    if (!lastFramePayload.isNullOrBlank()) put("last_frame_url", lastFramePayload)
                }
                val parameters = JSONObject().apply {
                    put("size", aspectRatioToDashScopeSize(request.aspectRatio, request.resolution))
                    put("duration", request.durationSec)
                    put("prompt_extend", true)
                    if (request.generateAudio) put("audio", true)
                    request.seed?.let { put("seed", it) }
                }
                val body = JSONObject().apply {
                    put("model", config.modelId.trim())
                    put("input", input)
                    put("parameters", parameters)
                }
                val endpoint = if (request.mode == CloudVideoMode.FIRST_LAST_FRAME && !lastFramePayload.isNullOrBlank()) {
                    "$base/services/aigc/image2video/video-synthesis"
                } else {
                    "$base/services/aigc/video-generation/video-synthesis"
                }
                HttpSpec(method = "POST", url = endpoint, headers = headers, jsonBody = body.toString())
            }

            CloudVideoProtocol.VOLCENGINE_ARK -> {
                val promptFlags = buildString {
                    append(request.prompt.trim())
                    append(" --ratio ").append(request.aspectRatio)
                    append(" --dur ").append(request.durationSec)
                    append(" --resolution ").append(request.resolution)
                    if (request.generateAudio) append(" --audio true")
                    request.seed?.let { append(" --seed ").append(it) }
                }
                val content = JSONArray().apply {
                    put(JSONObject().put("type", "text").put("text", promptFlags))
                    if (!firstFramePayload.isNullOrBlank()) {
                        put(
                            JSONObject()
                                .put("type", "image_url")
                                .put("role", "first_frame")
                                .put("image_url", JSONObject().put("url", firstFramePayload)),
                        )
                    }
                    if (!lastFramePayload.isNullOrBlank()) {
                        put(
                            JSONObject()
                                .put("type", "image_url")
                                .put("role", "last_frame")
                                .put("image_url", JSONObject().put("url", lastFramePayload)),
                        )
                    }
                }
                val body = JSONObject().apply {
                    put("model", config.modelId.trim())
                    put("content", content)
                }
                HttpSpec(
                    method = "POST",
                    url = "$base/contents/generations/tasks",
                    headers = headers,
                    jsonBody = body.toString(),
                )
            }

            CloudVideoProtocol.MINIMAX_HAILUO -> {
                val body = JSONObject().apply {
                    put("model", config.modelId.trim())
                    put("prompt", request.prompt)
                    put("duration", request.durationSec)
                    put("resolution", request.resolution.uppercase())
                    if (!firstFramePayload.isNullOrBlank()) put("first_frame_image", firstFramePayload)
                    if (!lastFramePayload.isNullOrBlank()) put("last_frame_image", lastFramePayload)
                }
                HttpSpec(
                    method = "POST",
                    url = "$base/video_generation",
                    headers = headers,
                    jsonBody = body.toString(),
                )
            }

            CloudVideoProtocol.KLING_AI -> {
                val isI2v = !firstFramePayload.isNullOrBlank()
                val body = JSONObject().apply {
                    put("model_name", config.modelId.trim())
                    put("prompt", request.prompt)
                    if (request.negativePrompt.isNotBlank()) put("negative_prompt", request.negativePrompt)
                    put("aspect_ratio", request.aspectRatio)
                    put("duration", request.durationSec.toString())
                    put("mode", if (request.resolution.contains("1080")) "pro" else "std")
                    if (!firstFramePayload.isNullOrBlank()) put("image", stripDataUriPrefix(firstFramePayload))
                    if (!lastFramePayload.isNullOrBlank()) put("image_tail", stripDataUriPrefix(lastFramePayload))
                }
                val path = if (isI2v) "videos/image2video" else "videos/text2video"
                HttpSpec(method = "POST", url = "$base/$path", headers = headers, jsonBody = body.toString())
            }

            CloudVideoProtocol.SILICONFLOW -> {
                val body = JSONObject().apply {
                    put("model", config.modelId.trim())
                    put("prompt", request.prompt)
                    if (request.negativePrompt.isNotBlank()) put("negative_prompt", request.negativePrompt)
                    put("image_size", aspectRatioToSize(request.aspectRatio, request.resolution))
                    request.seed?.let { put("seed", it) }
                    if (!firstFramePayload.isNullOrBlank()) put("image", firstFramePayload)
                }
                HttpSpec(method = "POST", url = "$base/video/submit", headers = headers, jsonBody = body.toString())
            }

            CloudVideoProtocol.GEMINI_VEO -> {
                val instance = JSONObject().apply {
                    put("prompt", request.prompt)
                    if (!firstFramePayload.isNullOrBlank()) {
                        put("image", dataUriToGeminiInlineImage(firstFramePayload))
                    }
                    if (!lastFramePayload.isNullOrBlank()) {
                        put("lastFrame", dataUriToGeminiInlineImage(lastFramePayload))
                    }
                }
                val parameters = JSONObject().apply {
                    put("aspectRatio", request.aspectRatio)
                    put("durationSeconds", request.durationSec)
                    if (request.resolution.contains("1080")) put("resolution", "1080p")
                    if (request.negativePrompt.isNotBlank()) put("negativePrompt", request.negativePrompt)
                    if (request.generateAudio) put("generateAudio", true)
                    request.seed?.let { put("seed", it) }
                }
                val body = JSONObject().apply {
                    put("instances", JSONArray().put(instance))
                    put("parameters", parameters)
                }
                HttpSpec(
                    method = "POST",
                    url = "$base/models/${config.modelId.trim()}:predictLongRunning",
                    headers = headers,
                    jsonBody = body.toString(),
                )
            }

            CloudVideoProtocol.CUSTOM_ASYNC_JSON -> {
                val path = config.customSubmitPath.trim().let { if (it.startsWith("/")) it else "/$it" }
                val body = JSONObject().apply {
                    put("model", config.modelId.trim())
                    put("prompt", request.prompt)
                    if (request.negativePrompt.isNotBlank()) put("negative_prompt", request.negativePrompt)
                    put("aspect_ratio", request.aspectRatio)
                    put("resolution", request.resolution)
                    put("duration", request.durationSec)
                    if (request.generateAudio) put("generate_audio", true)
                    request.seed?.let { put("seed", it) }
                    if (!firstFramePayload.isNullOrBlank()) put("image", firstFramePayload)
                    if (!lastFramePayload.isNullOrBlank()) put("last_frame_image", lastFramePayload)
                    request.extraParams.forEach { (k, v) -> put(k, v) }
                }
                HttpSpec(method = "POST", url = "$base$path", headers = headers, jsonBody = body.toString())
            }
        }
    }

    fun buildPollSpec(
        config: CloudVideoConfig,
        jobId: String,
        isImageToVideo: Boolean = false,
    ): HttpSpec {
        val base = normalizeBaseUrl(config.baseUrl)
        val headers = baseHeaders(config)
        if (AgnesFlash.matches(config)) return AgnesFlash.poll(config, jobId, headers)
        return when (config.protocol) {
            CloudVideoProtocol.OPENAI_COMPATIBLE -> HttpSpec(
                method = "GET",
                url = "$base/videos/$jobId",
                headers = headers,
            )
            CloudVideoProtocol.DASHSCOPE_WANX -> HttpSpec(
                method = "GET",
                url = "$base/tasks/$jobId",
                headers = headers,
            )
            CloudVideoProtocol.VOLCENGINE_ARK -> HttpSpec(
                method = "GET",
                url = "$base/contents/generations/tasks/$jobId",
                headers = headers,
            )
            CloudVideoProtocol.MINIMAX_HAILUO -> HttpSpec(
                method = "GET",
                url = "$base/query/video_generation?task_id=$jobId",
                headers = headers,
            )
            CloudVideoProtocol.KLING_AI -> {
                val path = if (isImageToVideo) "videos/image2video" else "videos/text2video"
                HttpSpec(method = "GET", url = "$base/$path/$jobId", headers = headers)
            }
            CloudVideoProtocol.SILICONFLOW -> HttpSpec(
                method = "POST",
                url = "$base/video/status",
                headers = headers + ("Content-Type" to "application/json"),
                jsonBody = JSONObject().put("requestId", jobId).toString(),
            )
            CloudVideoProtocol.GEMINI_VEO -> {
                val opPath = jobId.trimStart('/')
                HttpSpec(method = "GET", url = "$base/$opPath", headers = headers)
            }
            CloudVideoProtocol.CUSTOM_ASYNC_JSON -> {
                val template = config.customStatusPathTemplate.trim().ifBlank { "/videos/generations/{id}" }
                val resolved = template.replace("{id}", jobId)
                val path = if (resolved.startsWith("/")) resolved else "/$resolved"
                HttpSpec(method = "GET", url = "$base$path", headers = headers)
            }
        }
    }

    fun buildMiniMaxFileRetrieveSpec(config: CloudVideoConfig, fileId: String): HttpSpec {
        val base = normalizeBaseUrl(config.baseUrl)
        return HttpSpec(
            method = "GET",
            url = "$base/files/retrieve?file_id=$fileId",
            headers = baseHeaders(config),
        )
    }

    fun parseSubmitResponse(rawJson: String, config: CloudVideoConfig? = null): SubmitParseResult {
        val root = runCatching { JSONObject(rawJson) }.getOrNull()
            ?: return SubmitParseResult(jobId = null, errorMessage = "Invalid JSON response")
        val error = extractErrorMessage(root)
        if (config != null && AgnesFlash.matches(config)) return AgnesFlash.parse(root)
        val jobId = firstNonBlank(
            root.optString("id"),
            root.optString("task_id"),
            root.optString("taskId"),
            root.optString("requestId"),
            root.optString("request_id"),
            root.optString("name"),
            root.optJSONObject("output")?.optString("task_id"),
            root.optJSONObject("data")?.optString("task_id"),
            root.optJSONObject("data")?.optString("id"),
        )
        val immediateUrl = extractVideoUrl(root)
        return SubmitParseResult(
            jobId = jobId,
            immediateVideoUrl = immediateUrl,
            errorMessage = if (jobId == null && immediateUrl == null) error ?: "Missing task id" else error,
        )
    }

    fun parsePollResponse(rawJson: String): PollParseResult {
        val root = runCatching { JSONObject(rawJson) }.getOrNull()
            ?: return PollParseResult(stage = CloudVideoStage.FAILED, errorMessage = "Invalid JSON response")

        // Gemini Veo long-running operation: {"name": "...", "done": true, "response": {...}, "error": {...}}
        if (root.has("done")) {
            val done = root.optBoolean("done", false)
            val err = extractErrorMessage(root)
            if (err != null) {
                return PollParseResult(stage = CloudVideoStage.FAILED, errorMessage = err, rawStatus = "error")
            }
            if (!done) {
                return PollParseResult(stage = CloudVideoStage.GENERATING, progressFraction = 0.5f, rawStatus = "running")
            }
            val url = extractVideoUrl(root)
            return if (url != null) {
                PollParseResult(stage = CloudVideoStage.SUCCEEDED, progressFraction = 1f, videoUrl = url, rawStatus = "done")
            } else {
                PollParseResult(stage = CloudVideoStage.FAILED, errorMessage = "Operation completed without video URL", rawStatus = "done")
            }
        }

        val rawStatus = firstNonBlank(
            root.optString("status"),
            root.optJSONObject("output")?.optString("task_status"),
            root.optJSONObject("data")?.optString("task_status"),
            root.optJSONObject("data")?.optString("status"),
        ).orEmpty()
        val normalized = rawStatus.trim().lowercase()
        val videoUrl = extractVideoUrl(root)
        val fileId = firstNonBlank(
            root.optString("file_id"),
            root.optJSONObject("data")?.optString("file_id"),
        )
        val progress = extractProgressFraction(root)
        val error = extractErrorMessage(root)

        val stage = when {
            normalized in setOf("succeeded", "succeed", "success", "completed", "done", "finished") ->
                CloudVideoStage.SUCCEEDED
            normalized in setOf("failed", "fail", "error", "expired", "rejected") ->
                CloudVideoStage.FAILED
            normalized in setOf("canceled", "cancelled", "aborted") ->
                CloudVideoStage.CANCELED
            normalized in setOf("queued", "pending", "submitted", "preparing", "created", "inqueue") ->
                CloudVideoStage.QUEUED
            normalized in setOf("running", "processing", "in_progress", "generating") ->
                CloudVideoStage.GENERATING
            videoUrl != null || fileId != null ->
                CloudVideoStage.SUCCEEDED
            error != null ->
                CloudVideoStage.FAILED
            else ->
                CloudVideoStage.GENERATING
        }
        return PollParseResult(
            stage = stage,
            progressFraction = if (stage == CloudVideoStage.SUCCEEDED) 1f else progress,
            videoUrl = videoUrl,
            fileId = fileId,
            errorMessage = error,
            rawStatus = rawStatus,
        )
    }

    fun parseModelsResponse(rawJson: String): List<String> {
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return emptyList()
        val array = root.optJSONArray("data") ?: root.optJSONArray("models") ?: return emptyList()
        val result = mutableListOf<String>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val id = firstNonBlank(item.optString("id"), item.optString("name"))
                ?.removePrefix("models/")
                ?: continue
            result.add(id)
        }
        return result.distinct()
    }

    internal fun baseHeaders(config: CloudVideoConfig): Map<String, String> {
        val headers = linkedMapOf<String, String>()
        val key = config.apiKey.trim()
        if (key.isNotEmpty()) {
            when (config.protocol) {
                CloudVideoProtocol.GEMINI_VEO -> headers["x-goog-api-key"] = key
                else -> headers["Authorization"] = "Bearer $key"
            }
        }
        config.extraHeaders.forEach { (k, v) ->
            if (k.isNotBlank() && v.isNotBlank()) headers[k.trim()] = v.trim()
        }
        return headers
    }

    private fun extractVideoUrl(root: JSONObject): String? {
        val direct = firstNonBlank(
            root.optString("video_url"),
            root.optString("url"),
            root.optJSONObject("output")?.optString("video_url"),
            root.optJSONObject("content")?.optString("video_url"),
            root.optJSONObject("file")?.optString("download_url"),
            root.optJSONObject("data")?.optString("video_url"),
            root.optJSONObject("results")?.optJSONArray("videos")?.optJSONObject(0)?.optString("url"),
            root.optJSONArray("videos")?.optJSONObject(0)?.optString("url"),
            root.optJSONObject("data")?.optJSONObject("task_result")
                ?.optJSONArray("videos")?.optJSONObject(0)?.optString("url"),
            root.optJSONObject("response")?.optJSONObject("generateVideoResponse")
                ?.optJSONArray("generatedSamples")?.optJSONObject(0)
                ?.optJSONObject("video")?.optString("uri"),
        )
        return direct?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
    }

    private fun extractErrorMessage(root: JSONObject): String? {
        val errObj = root.optJSONObject("error")
        if (errObj != null) {
            return firstNonBlank(errObj.optString("message"), errObj.optString("code"), errObj.toString())
        }
        val errStr = root.optString("error").takeIf { it.isNotBlank() && it != "null" }
        if (errStr != null) return errStr
        val baseResp = root.optJSONObject("base_resp")
        if (baseResp != null && baseResp.optInt("status_code", 0) != 0) {
            return firstNonBlank(baseResp.optString("status_msg"), "status_code=${baseResp.optInt("status_code")}")
        }
        val outputMsg = root.optJSONObject("output")?.optString("message")
        val outputCode = root.optJSONObject("output")?.optString("code")
        if (!outputCode.isNullOrBlank()) return firstNonBlank(outputMsg, outputCode)
        return null
    }

    private fun extractProgressFraction(root: JSONObject): Float {
        val raw = when {
            root.has("progress") -> root.optDouble("progress", -1.0)
            root.optJSONObject("data")?.has("progress") == true ->
                root.optJSONObject("data")!!.optDouble("progress", -1.0)
            else -> -1.0
        }
        if (raw < 0.0 || !raw.isFinite()) return 0f
        return (if (raw > 1.0) raw / 100.0 else raw).toFloat().coerceIn(0f, 0.99f)
    }

    private fun aspectRatioToSize(aspectRatio: String, resolution: String): String {
        val is1080 = resolution.contains("1080")
        return when (aspectRatio.trim()) {
            "9:16" -> if (is1080) "1080x1920" else "720x1280"
            "1:1" -> if (is1080) "1080x1080" else "720x720"
            "4:3" -> if (is1080) "1440x1080" else "960x720"
            "3:4" -> if (is1080) "1080x1440" else "720x960"
            else -> if (is1080) "1920x1080" else "1280x720"
        }
    }

    private fun aspectRatioToDashScopeSize(aspectRatio: String, resolution: String): String =
        aspectRatioToSize(aspectRatio, resolution).replace('x', '*')

    private fun stripDataUriPrefix(value: String): String {
        val marker = "base64,"
        val idx = value.indexOf(marker)
        return if (idx >= 0) value.substring(idx + marker.length) else value
    }

    private fun dataUriToGeminiInlineImage(value: String): JSONObject {
        val obj = JSONObject()
        val marker = "base64,"
        val idx = value.indexOf(marker)
        if (idx >= 0 && value.startsWith("data:")) {
            val mime = value.substring(5, value.indexOf(';').coerceAtLeast(5))
            obj.put("bytesBase64Encoded", value.substring(idx + marker.length))
            obj.put("mimeType", mime)
        } else {
            obj.put("gcsUri", value)
        }
        return obj
    }

    private fun firstNonBlank(vararg values: String?): String? =
        values.firstOrNull { !it.isNullOrBlank() && it != "null" }?.trim()
}
