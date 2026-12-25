package com.muyuchat.core.video.contract

/**
 * Pure contract for multi-provider async Cloud Video APIs.
 *
 * Keeps zero Android, JSON, OkHttp, or `:app` dependencies so `:feature:video-workspace` and
 * `:app` communicate solely through typed, testable value objects. Secrets (`apiKey`, auth
 * headers) must never be persisted inside workflow documents, run snapshots, logs, or share
 * bundles; use [CloudVideoConfig.sanitizedForLog] for any diagnostic output.
 */
enum class CloudVideoProtocol(
    val id: String,
    val defaultBaseUrl: String,
    val defaultModelId: String,
) {
    OPENAI_COMPATIBLE(
        id = "openai_compatible",
        defaultBaseUrl = "https://api.openai.com/v1",
        defaultModelId = "sora-2",
    ),
    DASHSCOPE_WANX(
        id = "dashscope_wanx",
        defaultBaseUrl = "https://dashscope.aliyuncs.com/api/v1",
        defaultModelId = "wan2.2-t2v-plus",
    ),
    VOLCENGINE_ARK(
        id = "volcengine_ark",
        defaultBaseUrl = "https://ark.cn-beijing.volces.com/api/v3",
        defaultModelId = "doubao-seedance-1-0-pro-250528",
    ),
    MINIMAX_HAILUO(
        id = "minimax_hailuo",
        defaultBaseUrl = "https://api.minimax.chat/v1",
        defaultModelId = "MiniMax-Hailuo-02",
    ),
    KLING_AI(
        id = "kling_ai",
        defaultBaseUrl = "https://api.klingai.com/v1",
        defaultModelId = "kling-v2-master",
    ),
    SILICONFLOW(
        id = "siliconflow",
        defaultBaseUrl = "https://api.siliconflow.cn/v1",
        defaultModelId = "Wan-AI/Wan2.2-T2V-A14B",
    ),
    GEMINI_VEO(
        id = "gemini_veo",
        defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta",
        defaultModelId = "veo-3.0-generate-preview",
    ),
    CUSTOM_ASYNC_JSON(
        id = "custom_async_json",
        defaultBaseUrl = "",
        defaultModelId = "",
    ),
    ;

    companion object {
        fun fromIdOrDefault(id: String?): CloudVideoProtocol =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: OPENAI_COMPATIBLE
    }
}

enum class CloudVideoMode {
    TEXT_TO_VIDEO,
    IMAGE_TO_VIDEO,
    FIRST_LAST_FRAME,
}

data class CloudVideoModelCapabilities(
    val supportedModes: Set<CloudVideoMode> = setOf(
        CloudVideoMode.TEXT_TO_VIDEO,
        CloudVideoMode.IMAGE_TO_VIDEO,
    ),
    val aspectRatios: List<String> = listOf("16:9", "9:16", "1:1"),
    val resolutions: List<String> = listOf("720p", "1080p"),
    val durationsSec: List<Int> = listOf(5, 8, 10),
    val supportsAudio: Boolean = false,
    val supportsSeed: Boolean = true,
    val supportsNegativePrompt: Boolean = true,
)

data class CloudVideoConfig(
    val protocol: CloudVideoProtocol = CloudVideoProtocol.OPENAI_COMPATIBLE,
    val baseUrl: String = protocol.defaultBaseUrl,
    val apiKey: String = "",
    val modelId: String = protocol.defaultModelId,
    /** Relative submit path for [CloudVideoProtocol.CUSTOM_ASYNC_JSON], e.g. `/videos/generations`. */
    val customSubmitPath: String = "/videos/generations",
    /** Relative status path template for custom async APIs, e.g. `/videos/generations/{id}`. */
    val customStatusPathTemplate: String = "/videos/generations/{id}",
    val extraHeaders: Map<String, String> = emptyMap(),
) {
    val credentialScope: String
        get() = protocol.id + "|" + baseUrl.trim().trimEnd('/')

    override fun toString(): String = "CloudVideoConfig(protocol=$protocol)"

    val isConfigured: Boolean
        get() = baseUrl.trim().isNotEmpty() && modelId.trim().isNotEmpty() && apiKey.trim().isNotEmpty()

    /** Safe copy with secrets scrubbed for diagnostics or UI summaries. */
    fun sanitizedForLog(): CloudVideoConfig = copy(
        apiKey = if (apiKey.isBlank()) "" else "***",
        extraHeaders = extraHeaders.mapValues { (k, v) ->
            if (isSensitiveHeader(k)) "***" else v
        },
    )

    companion object {
        private val SENSITIVE_HEADER_KEYS = setOf("authorization", "x-api-key", "api-key", "x-goog-api-key", "cookie")

        fun isSensitiveHeader(name: String): Boolean =
            name.trim().lowercase() in SENSITIVE_HEADER_KEYS
    }
}

data class CloudVideoModelOption(
    val id: String,
    val displayName: String = id,
    val capabilities: CloudVideoModelCapabilities = CloudVideoModelCapabilities(),
)

data class CloudVideoRequest(
    val prompt: String,
    val negativePrompt: String = "",
    val mode: CloudVideoMode = CloudVideoMode.TEXT_TO_VIDEO,
    val aspectRatio: String = "16:9",
    val resolution: String = "720p",
    val durationSec: Int = 5,
    val fps: Int = 24,
    val seed: Long? = null,
    val generateAudio: Boolean = false,
    /** Local file path, `file://`, `content://`, or `https://` URL for I2V / FL2V first frame. */
    val firstFrameUri: String? = null,
    /** Optional last frame for [CloudVideoMode.FIRST_LAST_FRAME]. */
    val lastFrameUri: String? = null,
    val extraParams: Map<String, String> = emptyMap(),
    /** Validated execution topology only. Editor parameters and local paths never enter provider JSON. */
    val workflow: List<VideoDagNodeSpec> = emptyList(),
)

enum class CloudVideoStage {
    IDLE,
    PREPARING,
    SUBMITTING,
    QUEUED,
    GENERATING,
    DOWNLOADING,
    PUBLISHING,
    SUCCEEDED,
    FAILED,
    CANCELED,
}

data class CloudVideoProgress(
    val stage: CloudVideoStage,
    val progressFraction: Float = 0f,
    val providerJobId: String? = null,
    val detail: String = "",
)

data class CloudVideoProbeResult(
    val reachable: Boolean,
    val detectedProtocol: CloudVideoProtocol,
    val message: String,
    val latencyMs: Long = 0L,
    val modelCount: Int = 0,
)

sealed interface CloudVideoExecutionResult {
    data class Succeeded(
        val localVideoPath: String,
        val mediaAssetId: String? = null,
        val providerJobId: String,
        val width: Int = 0,
        val height: Int = 0,
        val durationMs: Long = 0L,
    ) : CloudVideoExecutionResult

    data class Failed(
        val code: String,
        val message: String,
        val providerJobId: String? = null,
    ) : CloudVideoExecutionResult

    data class Canceled(
        val providerJobId: String? = null,
    ) : CloudVideoExecutionResult
}

/**
 * Port exposed by `:app` to `:feature:video-workspace` for cloud video API discovery,
 * connectivity probing, and async job execution with durable recovery.
 */
interface CloudVideoPort {
    /** Local records only. A lookup or removal never submits or cancels a provider job. */
    suspend fun pendingJobs(config: CloudVideoConfig): List<String> = emptyList()
    suspend fun forgetJob(config: CloudVideoConfig, providerJobId: String): Boolean = false

    fun loadSavedConfig(): CloudVideoConfig

    fun saveConfig(config: CloudVideoConfig)

    fun detectProtocol(baseUrl: String): CloudVideoProtocol

    fun defaultCapabilities(
        protocol: CloudVideoProtocol,
        modelId: String,
    ): CloudVideoModelCapabilities

    suspend fun listModels(config: CloudVideoConfig): Result<List<CloudVideoModelOption>>

    suspend fun probe(config: CloudVideoConfig): CloudVideoProbeResult

    suspend fun submitAndAwait(
        config: CloudVideoConfig,
        request: CloudVideoRequest,
        onProgress: (CloudVideoProgress) -> Unit = {},
    ): CloudVideoExecutionResult

    suspend fun resumeJob(
        config: CloudVideoConfig,
        providerJobId: String,
        onProgress: (CloudVideoProgress) -> Unit = {},
    ): CloudVideoExecutionResult

    fun cancel(providerJobId: String? = null)
}
