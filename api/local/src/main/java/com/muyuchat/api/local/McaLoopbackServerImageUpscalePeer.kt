package com.muyuchat.api.local

import java.net.Socket
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Authenticated stand-alone image upscale (`POST /v1/images/upscale`, alias `POST /upscale`) and the
 * LAN peer-control routes under `/v1/mca/peer/`.
 *
 * Neither surface owns execution. Upscale reuses the single app-owned image worker through
 * [LocalApiRuntime.imageUpscaleProvider] and the same request registry, busy-state and client
 * disconnect cancellation as image generation. The peer routes are a thin, key-protected control
 * view over state this listener already owns (the installed image catalog, the request registry),
 * so a controller device can list models, choose the default checkpoint for SD WebUI requests that
 * omit one, observe busy state and stop running image requests. Nothing here consults chipset,
 * device model or any allow-list.
 */
internal const val UPSCALE_MIN_SCALE = 2
internal const val UPSCALE_MAX_SCALE = 4

internal suspend fun McaLoopbackServer.handleImageUpscale(
    socket: Socket,
    body: String,
    clientRequestId: String?
) {
    val cancellationEpoch = synchronized(imageRequestLock) { imageRequestCancellationEpoch }
    val root = try {
        JSONObject(body)
    } catch (_: Exception) {
        writeError(socket, "400 Bad Request", "invalid_json", "Upscale request body must be valid JSON.")
        return
    }
    val image = root.optString("image").trim()
    if (image.isEmpty()) {
        writeError(
            socket,
            "400 Bad Request",
            "invalid_input_image",
            "image is required: a base64 string or an image data URL."
        )
        return
    }
    val scale = if (root.has("scale") && !root.isNull("scale")) root.optInt("scale", -1) else 2
    if (scale !in UPSCALE_MIN_SCALE..UPSCALE_MAX_SCALE) {
        writeError(
            socket,
            "400 Bad Request",
            "unsupported_scale",
            "scale must be an integer from $UPSCALE_MIN_SCALE to $UPSCALE_MAX_SCALE."
        )
        return
    }
    val normalizedImage = normalizeSdWebUiImageDataUrl(image)
    try {
        ImageGenerationApiEvidenceValidation.validateImageReference(normalizedImage)
    } catch (invalid: ImageGenerationContractException) {
        val message = if (invalid.code == "invalid_image_input") {
            invalid.message
        } else {
            "image must be valid base64 or a data:image/*;base64, Content/File/path reference."
        }
        writeError(socket, "400 Bad Request", "invalid_input_image", message)
        return
    }
    val canonical = JSONObject()
        .put("image", normalizedImage)
        .put("scale", scale)
        .apply {
            root.optString("upscaler").trim().takeIf(String::isNotEmpty)?.let { put("upscaler", it) }
        }

    val busy = try {
        LocalApiRuntime.busyState()
    } catch (_: Throwable) {
        writeError(
            socket,
            "503 Service Unavailable",
            "image_control_plane_failed",
            "The local runtime could not report image availability."
        )
        return
    }
    if (busy.busy) {
        writeError(
            socket,
            "409 Conflict",
            "image_generation_busy",
            busy.message.ifBlank { "Another local runtime operation is in progress." },
            detailsJson = busy.detailsJson,
            retryAfterMs = busy.retryAfterMs.coerceAtLeast(0L)
        )
        return
    }

    val requestId = clientRequestId ?: "ups-${UUID.randomUUID()}"
    val requestJob = requireNotNull(currentCoroutineContext()[Job]) {
        "Local API image upscale requires a request coroutine."
    }
    if (!registerImageRequest(requestId, requestJob, cancellationEpoch)) {
        writeError(
            socket,
            "409 Conflict",
            "image_generation_cancelled",
            "Local image upscale was cancelled before provider admission."
        )
        return
    }
    val providerResponse = try {
        withImageClientDisconnectCancellation(socket, requestId, requestJob) {
            LocalApiRuntime.upscaleImage(requestId, canonical.toString())
        }
    } catch (cancelled: CancellationException) {
        writeError(
            socket,
            "409 Conflict",
            "image_generation_cancelled",
            cancelled.message ?: "Local image upscale was cancelled."
        )
        return
    } catch (error: ImageGenerationProviderException) {
        writeError(
            socket,
            error.httpStatus.toHttpStatus(),
            error.code,
            error.message,
            detailsJson = error.detailsJson,
            retryAfterMs = error.retryAfterMs
        )
        return
    } catch (error: Throwable) {
        writeError(
            socket,
            "500 Internal Server Error",
            "image_upscale_failed",
            error.message ?: "Local image upscale failed."
        )
        return
    } finally {
        unregisterImageRequest(requestId, requestJob)
    }
    if (providerResponse == null) {
        writeError(
            socket,
            "503 Service Unavailable",
            "image_runtime_unavailable",
            "The local image upscale runtime is not attached."
        )
        return
    }
    val parsed = runCatching { JSONObject(providerResponse) }.getOrNull()
    if (parsed == null || parsed.optJSONArray("data")?.length().let { it == null || it < 1 }) {
        writeError(
            socket,
            "502 Bad Gateway",
            "invalid_provider_response",
            "The image upscale provider returned no image."
        )
        return
    }
    writeJson(socket, providerResponse, extraHeaders = mapOf("X-MCA-Request-Id" to requestId))
}

internal fun McaLoopbackServer.handlePeerModels(socket: Socket) {
    val bindings = LocalApiRuntime.currentBindings()
    val models = collectSdWebUiImageModels()
    val data = JSONArray()
    for (index in 0 until models.length()) {
        val item = models.optJSONObject(index) ?: continue
        data.put(
            JSONObject()
                .put("id", item.optString("title"))
                .put("selected", item.optString("title") == peerSelectedModelId)
        )
    }
    val upscalers = runCatching { JSONArray(bindings.imageUpscalersJsonProvider()) }.getOrElse { JSONArray() }
    writeJson(
        socket,
        JSONObject()
            .put("object", "list")
            .put("data", data)
            .put("upscalers", upscalers)
            .put("selected_model", peerSelectedModelId ?: JSONObject.NULL)
            .toString()
    )
}

internal fun McaLoopbackServer.handlePeerSelect(socket: Socket, body: String) {
    val root = try {
        JSONObject(body.ifBlank { "{}" })
    } catch (_: Exception) {
        writeError(socket, "400 Bad Request", "invalid_json", "Peer select body must be valid JSON.")
        return
    }
    val requested = root.optString("model").trim()
    if (requested.isEmpty()) {
        peerSelectedModelId = null
    } else {
        val models = collectSdWebUiImageModels()
        val known = (0 until models.length()).any { index ->
            models.optJSONObject(index)?.optString("title") == requested
        }
        if (!known) {
            writeError(
                socket,
                "404 Not Found",
                "model_not_found",
                "No installed image model matches the requested peer checkpoint."
            )
            return
        }
        peerSelectedModelId = requested
    }
    writeJson(
        socket,
        JSONObject()
            .put("object", "mca.peer.select")
            .put("selected_model", peerSelectedModelId ?: JSONObject.NULL)
            .toString()
    )
}

internal fun McaLoopbackServer.handlePeerStatus(socket: Socket) {
    val busy = try {
        LocalApiRuntime.busyState()
    } catch (_: Throwable) {
        writeError(
            socket,
            "503 Service Unavailable",
            "image_control_plane_failed",
            "The local runtime could not report its busy state."
        )
        return
    }
    val snapshot = runCatching {
        JSONObject(LocalApiRuntime.currentBindings().imageProgressSnapshotJsonProvider())
    }.getOrNull()
    val phase = snapshot?.optString("phase")?.takeIf(String::isNotBlank)
        ?: if (busy.busy) "sampling" else "idle"
    val step = snapshot?.optInt("step", 0) ?: 0
    val totalSteps = snapshot?.optInt("total_steps", 0) ?: 0
    val previewDataUrl: Any = snapshot?.optString("preview_data_url")
        ?.takeIf { it.isNotBlank() && !snapshot.isNull("preview_data_url") }
        ?: JSONObject.NULL
    val activeRequests = synchronized(imageRequestLock) { activeImageRequestJobs.size }
    writeJson(
        socket,
        JSONObject()
            .put("object", "mca.peer.status")
            .put("busy", busy.busy)
            .put("busy_code", busy.code)
            .put("retry_after_ms", busy.retryAfterMs.coerceAtLeast(0L))
            .put("active_image_requests", activeRequests)
            .put("selected_model", peerSelectedModelId ?: JSONObject.NULL)
            .put("phase", phase)
            .put("step", step)
            .put("total_steps", totalSteps)
            .put("preview_data_url", previewDataUrl)
            .toString()
    )
}

internal fun McaLoopbackServer.handlePeerStop(socket: Socket) {
    val cancelled = cancelActiveImageRequestsKeepingAdmission("Local API peer controller stopped the image request.")
    writeJson(
        socket,
        JSONObject()
            .put("object", "mca.peer.stop")
            .put("cancelled_image_requests", cancelled)
            .toString()
    )
}
