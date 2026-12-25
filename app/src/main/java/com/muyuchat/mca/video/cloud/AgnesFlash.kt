package com.muyuchat.mca.video.cloud

import com.muyuchat.core.video.contract.CloudVideoConfig
import com.muyuchat.core.video.contract.CloudVideoMode
import com.muyuchat.core.video.contract.CloudVideoModelCapabilities
import com.muyuchat.core.video.contract.CloudVideoProtocol
import com.muyuchat.core.video.contract.CloudVideoRequest
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject

/** https://www.agnes-ai.cn/zh-Hans/docs/agnes-video-25-flash */
internal object AgnesFlash {
    const val MODEL = "agnes-video-2.5-flash"
    val capabilities = CloudVideoModelCapabilities(
        supportedModes = CloudVideoMode.entries.toSet(),
        aspectRatios = listOf("16:9", "9:16", "1:1", "3:4", "4:3", "21:9"),
        resolutions = listOf("720p"),
        durationsSec = (4..12).toList(),
        supportsNegativePrompt = false,
    )

    fun matches(config: CloudVideoConfig) = config.protocol == CloudVideoProtocol.OPENAI_COMPATIBLE &&
        config.modelId.trim().equals(MODEL, ignoreCase = true)

    fun base(config: CloudVideoConfig) = config.baseUrl.trim().trimEnd('/').removeSuffix("/videos")

    fun submit(
        config: CloudVideoConfig,
        request: CloudVideoRequest,
        headers: Map<String, String>,
        first: String?,
        last: String?,
    ): CloudVideoProtocolRegistry.HttpSpec {
        require(request.durationSec in capabilities.durationsSec && request.resolution.equals("720p", true))
        require(request.prompt.isNotBlank())
        val body = JSONObject().apply {
            put("model", MODEL)
            put("prompt", request.prompt)
            put("seconds", request.durationSec.toString())
            put("size", "720P")
            request.seed?.let { put("seed", it) }
            if (request.mode == CloudVideoMode.TEXT_TO_VIDEO) {
                put("mode", "text")
                put("aspect_ratio", request.aspectRatio)
            } else {
                // Keyframe mode derives aspect ratio from the first image.
                put("mode", "keyframe")
                put("first_frame", requireNotNull(first))
                if (request.mode == CloudVideoMode.FIRST_LAST_FRAME) put("last_frame", requireNotNull(last))
            }
        }
        return CloudVideoProtocolRegistry.HttpSpec("POST", "${base(config)}/videos", headers, body.toString())
    }

    fun parse(root: JSONObject): CloudVideoProtocolRegistry.SubmitParseResult {
        val id = root.optString("video_id").takeIf { it.isNotBlank() && it != "null" }
        return CloudVideoProtocolRegistry.SubmitParseResult(id,
            errorMessage = if (id == null) "Missing Agnes video_id" else null)
    }

    fun poll(config: CloudVideoConfig, id: String, headers: Map<String, String>): CloudVideoProtocolRegistry.HttpSpec {
        val endpoint = base(config).toHttpUrl().newBuilder()
            .encodedPath("/agnesapi").query(null).fragment(null)
            .addQueryParameter("video_id", id)
            .addQueryParameter("model_name", MODEL)
            .build()
        return CloudVideoProtocolRegistry.HttpSpec("GET", endpoint.toString(), headers)
    }
}
