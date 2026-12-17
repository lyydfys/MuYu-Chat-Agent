package com.muyuchat.api.local

import java.net.Socket
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

internal val SD_WEBUI_GENERATION_PATHS: Set<String> = setOf(
    "/sdapi/v1/txt2img",
    "/sdapi/v1/img2img"
)

internal fun McaLoopbackServer.handleSdWebUiModels(socket: Socket) {
    val modelsArray = collectSdWebUiImageModels()
    writeJson(socket, modelsArray.toString())
}

internal fun McaLoopbackServer.handleSdWebUiSamplers(socket: Socket) {
    val samplers = JSONArray().apply {
        SD_WEBUI_SAMPLERS.forEach { (name, aliases) ->
            put(
                JSONObject()
                    .put("name", name)
                    .put("aliases", JSONArray(aliases))
                    .put("options", JSONObject())
            )
        }
    }
    writeJson(socket, samplers.toString())
}

internal fun McaLoopbackServer.handleSdWebUiOptions(socket: Socket) {
    val models = collectSdWebUiImageModels()
    val firstCheckpoint = models.optJSONObject(0)?.optString("title").orEmpty()
    val payload = JSONObject()
        .put("sd_model_checkpoint", firstCheckpoint)
        .put("mca_peer_host", true)
    writeJson(socket, payload.toString())
}

internal fun McaLoopbackServer.handleSdWebUiProgress(socket: Socket) {
    val busy = runCatching { LocalApiRuntime.busyState() }.getOrNull()
    val snapshot = runCatching {
        JSONObject(LocalApiRuntime.currentBindings().imageProgressSnapshotJsonProvider())
    }.getOrNull()
    val step = snapshot?.optInt("step", 0)?.coerceAtLeast(0) ?: 0
    val totalSteps = snapshot?.optInt("total_steps", 0)?.coerceAtLeast(0) ?: 0
    val progress = if (totalSteps > 0) (step.toDouble() / totalSteps.toDouble()).coerceIn(0.0, 1.0) else 0.0
    val phase = snapshot?.optString("phase")?.takeIf(String::isNotBlank)
        ?: if (busy?.busy == true) "sampling" else "idle"
    val previewDataUrl = snapshot?.optString("preview_data_url")
        ?.takeIf { it.isNotBlank() && !snapshot.isNull("preview_data_url") }
    val currentImage: Any = previewDataUrl
        ?.substringAfter("base64,", missingDelimiterValue = "")
        ?.takeIf(String::isNotBlank)
        ?: JSONObject.NULL
    val active = busy?.busy == true || (phase != "idle" && phase.isNotBlank())
    val payload = JSONObject()
        .put("progress", progress)
        .put("eta_relative", 0.0)
        .put(
            "state",
            JSONObject()
                .put("skipped", false)
                .put("interrupted", phase == "cancelling")
                .put("job", if (active) phase else "")
                .put("job_count", if (active) 1 else 0)
                .put("job_timestamp", "")
                .put("job_no", 0)
                .put("sampling_step", step)
                .put("sampling_steps", totalSteps)
        )
        .put("current_image", currentImage)
        .put("textinfo", phase)
    writeJson(socket, payload.toString())
}

internal fun McaLoopbackServer.handleSdWebUiUpscalers(socket: Socket) {
    val raw = runCatching {
        JSONArray(LocalApiRuntime.currentBindings().imageUpscalersJsonProvider())
    }.getOrElse { JSONArray() }
    val upscalers = JSONArray()
    for (index in 0 until raw.length()) {
        val item = raw.optJSONObject(index) ?: continue
        val name = item.optString("name").trim().ifBlank { item.optString("id").trim() }
        if (name.isEmpty()) continue
        upscalers.put(
            JSONObject()
                .put("name", name)
                .put("model_name", name)
                .put("model_path", JSONObject.NULL)
                .put("model_url", JSONObject.NULL)
                .put("scale", 4)
                .put("id", item.optString("id", name))
                .put("selected", item.optBoolean("selected", false))
        )
    }
    writeJson(socket, upscalers.toString())
}

internal suspend fun McaLoopbackServer.handleSdWebUiGenerate(
    socket: Socket,
    isImg2Img: Boolean,
    body: String,
    clientRequestId: String?
) {
    val cancellationEpoch = synchronized(imageRequestLock) { imageRequestCancellationEpoch }
    val root = try {
        JSONObject(body)
    } catch (_: Exception) {
        writeError(
            socket,
            "400 Bad Request",
            "invalid_json",
            "SD WebUI request body must be valid JSON."
        )
        return
    }

    val prompt = root.optString("prompt").trim()
    if (prompt.isEmpty()) {
        writeError(socket, "400 Bad Request", "invalid_prompt", "prompt is required and must not be blank.")
        return
    }

    val canonicalJson = JSONObject()
    canonicalJson.put("prompt", prompt)
    canonicalJson.put("response_format", "b64_json")

    if (root.has("negative_prompt") && !root.isNull("negative_prompt")) {
        val rawNeg = root.opt("negative_prompt")
        if (rawNeg is String) {
            canonicalJson.put("negative_prompt", rawNeg)
        }
    }

    val width = root.optInt("width", 0)
    val height = root.optInt("height", 0)
    if (width > 0 && height > 0) {
        canonicalJson.put("size", "${width}x${height}")
    }

    val steps = root.optInt("steps", 0)
    if (steps > 0) {
        canonicalJson.put("steps", steps.coerceIn(1, 1_000))
    }

    if (root.has("cfg_scale") && !root.isNull("cfg_scale")) {
        val cfg = root.optDouble("cfg_scale", Double.NaN)
        if (cfg.isFinite()) {
            canonicalJson.put("cfg_scale", cfg.coerceIn(0.0, 30.0))
        }
    }

    if (root.has("seed") && !root.isNull("seed")) {
        val rawSeed = root.optLong("seed", -1L)
        val normalizedSeed = when {
            rawSeed < 0L -> -1
            rawSeed > Int.MAX_VALUE.toLong() -> (rawSeed and Int.MAX_VALUE.toLong()).toInt()
            else -> rawSeed.toInt()
        }
        canonicalJson.put("seed", normalizedSeed)
    }

    val batchSize = root.optInt("batch_size", 1).coerceIn(1, 8)
    canonicalJson.put("n", batchSize)

    val rawSampler = root.optString("sampler_name")
        .ifBlank { root.optString("sampler_index") }
        .trim()
    mapSdWebUiSamplerToMca(rawSampler)?.let { canonicalSampler ->
        canonicalJson.put("sampler", canonicalSampler)
    }

    val overrideSettings = root.optJSONObject("override_settings")
    val explicitCheckpoint = overrideSettings?.optString("sd_model_checkpoint")
        ?.trim()
        ?.takeIf { it.isNotBlank() && !it.equals("default", ignoreCase = true) && it != "null" }
    // A request without its own checkpoint uses the one a peer controller selected through
    // /v1/mca/peer/select; an explicit override_settings checkpoint always wins.
    val checkpoint = explicitCheckpoint ?: peerSelectedModelId
    if (checkpoint != null) {
        canonicalJson.put("model", checkpoint)
    }
    if (overrideSettings != null && overrideSettings.has("CLIP_stop_at_last_layers")) {
        val clipSkip = overrideSettings.optInt("CLIP_stop_at_last_layers", 0)
        if (clipSkip in 1..32) {
            canonicalJson.put("clip_skip", clipSkip)
        }
    }

    if (isImg2Img) {
        val initImages = root.optJSONArray("init_images")
        val rawInit = initImages?.optString(0)?.trim().orEmpty()
        val rawRefs = root.optJSONArray("reference_images")
        val normalizedRefs = JSONArray()
        if (rawRefs != null) {
            for (index in 0 until rawRefs.length()) {
                val item = rawRefs.optString(index).trim()
                if (item.isNotEmpty() && item != "null") {
                    normalizedRefs.put(normalizeSdWebUiImageDataUrl(item))
                }
            }
        }
        if (rawInit.isEmpty() && normalizedRefs.length() == 0) {
            writeError(
                socket,
                "400 Bad Request",
                "invalid_input_image",
                "SD WebUI img2img requires init_images[0] or reference_images."
            )
            return
        }
        if (rawInit.isNotEmpty()) {
            canonicalJson.put("input_image", normalizeSdWebUiImageDataUrl(rawInit))
        }
        if (normalizedRefs.length() > 0) {
            canonicalJson.put("reference_images", normalizedRefs)
        }
        val rawMask = root.optString("mask").trim().takeIf { it.isNotEmpty() && it != "null" }
        when {
            rawMask != null -> {
                canonicalJson.put("mask_image", normalizeSdWebUiImageDataUrl(rawMask))
                canonicalJson.put("task_mode", "inpaint")
            }
            rawInit.isEmpty() && normalizedRefs.length() > 0 -> {
                canonicalJson.put("task_mode", "edit")
            }
            else -> {
                canonicalJson.put("task_mode", "img2img")
            }
        }
        val strength = root.optDouble("denoising_strength", 0.75)
            .let { if (it.isFinite()) it.coerceIn(0.0, 1.0) else 0.75 }
        canonicalJson.put("strength", strength)
    } else {
        canonicalJson.put("task_mode", "text_to_image")
    }
    root.optJSONObject("ultrafix")?.let { uf ->
        canonicalJson.put("ultrafix", uf)
    }

    val canonicalRequest = try {
        ImageGenerationApiContract.parseRequest(canonicalJson.toString())
    } catch (error: ImageGenerationContractException) {
        writeError(socket, "400 Bad Request", error.code, error.message)
        return
    }

    val response = executeValidatedImageRequest(
        socket = socket,
        request = canonicalRequest,
        clientRequestId = clientRequestId,
        cancellationEpoch = cancellationEpoch
    ) ?: return

    val imagesArray = JSONArray()
    var firstSeed = -1L
    var outWidth = width
    var outHeight = height
    for (index in 0 until response.data.length()) {
        val item = response.data.optJSONObject(index) ?: continue
        val b64 = item.optString("b64_json")
        if (b64.isNotBlank()) {
            imagesArray.put(b64)
        }
        if (index == 0) {
            if (item.has("seed") && !item.isNull("seed")) firstSeed = item.optLong("seed", -1L)
            if (item.optInt("width", 0) > 0) outWidth = item.optInt("width")
            if (item.optInt("height", 0) > 0) outHeight = item.optInt("height")
        }
    }

    val info = JSONObject()
        .put("prompt", prompt)
        .put("negative_prompt", root.optString("negative_prompt"))
        .put("seed", firstSeed)
        .put("width", outWidth)
        .put("height", outHeight)
        .put("steps", canonicalRequest.steps ?: response.execution.optInt("steps", 20))
        .put("cfg_scale", canonicalRequest.cfgScale ?: response.execution.optDouble("cfgScale", 7.0))
        .put("sampler_name", rawSampler.ifBlank { canonicalRequest.sampler ?: "DPM++ 2M" })
        .put("sd_model_name", checkpoint ?: response.model ?: response.execution.optString("modelId", ""))
        .put("mca_request_id", response.requestId)

    val webUiResponse = JSONObject()
        .put("images", imagesArray)
        .put("parameters", root)
        .put("info", info.toString())

    writeJson(
        socket,
        webUiResponse.toString(),
        extraHeaders = mapOf("X-MCA-Request-Id" to response.requestId)
    )
}

internal fun collectSdWebUiImageModels(): JSONArray {
    val result = JSONArray()
    val catalogRoot = runCatching { JSONObject(LocalApiRuntime.modelsJson()) }.getOrNull()
    val data = catalogRoot?.optJSONArray("data") ?: return result
    for (index in 0 until data.length()) {
        val item = data.optJSONObject(index) ?: continue
        if (!item.isImageGenerationCatalogEntry()) continue
        val publicId = item.optString("id").trim()
        val internalId = item.optString("internal_id").trim().ifBlank { publicId }
        if (publicId.isBlank()) continue
        result.put(
            JSONObject()
                .put("title", publicId)
                .put("model_name", internalId)
                .put("hash", item.optString("sha256").take(10))
                .put("sha256", item.optString("sha256"))
                .put("filename", publicId)
                .put("config", JSONObject.NULL)
        )
    }
    return result
}

internal fun mapSdWebUiSamplerToMca(rawSampler: String): String? {
    val clean = rawSampler.trim().lowercase(Locale.ROOT)
    if (clean.isEmpty()) return null
    val normalized = clean
        .replace("karras", "")
        .replace("exponential", "")
        .replace("sgm uniform", "")
        .replace(Regex("[\\s_-]+"), " ")
        .trim()
    return when {
        normalized == "euler a" || normalized == "euler ancestral" -> "euler_a"
        normalized == "euler" -> "euler"
        normalized.contains("sde") && (normalized.startsWith("dpm++") || normalized.startsWith("dpmpp") || normalized.startsWith("dpm")) -> "dpmpp_2m_sde"
        normalized.startsWith("dpm++") || normalized.startsWith("dpmpp") || normalized.startsWith("dpm solver") -> "dpmpp_2m"
        normalized == "ddim" -> "ddim"
        normalized == "lcm" -> "lcm"
        normalized == "plms" || normalized == "pndm" -> "pndm"
        normalized.contains("flow") -> "flow_match"
        else -> null
    }
}

internal fun normalizeSdWebUiImageDataUrl(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.startsWith("data:", ignoreCase = true)) {
        return trimmed
    }
    val compact = trimmed.replace("\n", "").replace("\r", "")
    val mime = when {
        compact.startsWith("/9j/") -> "image/jpeg"
        compact.startsWith("UklGR") -> "image/webp"
        else -> "image/png"
    }
    return "data:$mime;base64,$compact"
}

private val SD_WEBUI_SAMPLERS: List<Pair<String, List<String>>> = listOf(
    "DPM++ 2M" to listOf("dpmpp_2m", "dpm_solver"),
    "DPM++ 2M Karras" to listOf("dpmpp_2m_karras"),
    "DPM++ 2M SDE" to listOf("dpmpp_2m_sde", "dpm_sde"),
    "DPM++ 2M SDE Karras" to listOf("dpmpp_2m_sde_karras", "dpm_sde_karras"),
    "Euler a" to listOf("euler_a", "euler_ancestral"),
    "Euler" to listOf("euler"),
    "DDIM" to listOf("ddim"),
    "LCM" to listOf("lcm"),
    "PLMS" to listOf("pndm", "plms"),
    "Flow Match Euler" to listOf("flow_match")
)
