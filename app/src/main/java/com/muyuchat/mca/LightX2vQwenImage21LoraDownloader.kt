package com.muyuchat.mca

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Publisher-pinned LightX2V 4-step Lightning LoRA definitions for Qwen-Image-2.1.
 *
 * SHA-256 digests and sizes come directly from Hugging Face LFS metadata:
 * - lightx2v/Qwen-Image-2.1-Lightning@6b0a1176327c01522a44276c5da67331a025b6fc
 * - lightx2v/Qwen-Image-2.1-Lightning-v2-RL@682b2529ffb5ae9ba39ceb81a31ce99e602da2ee
 *
 * Downloaded bytes are verified by [LocalImageLoraStore] before activation.
 */
internal enum class LightX2vQwenImage21Variant(
    val id: String,
    val displayName: String,
    val repoId: String,
    val revision: String,
    val expectedSizeBytes: Long,
    val expectedSha256: String,
    val recommendedSteps: Int,
    val dynamicExpShift: Boolean,
    val rawSigmas: List<Double>
) {
    V1_LIGHTNING_4STEP(
        id = "lightx2v_v1_4step",
        displayName = "pytorch_lora_weights.safetensors",
        repoId = "lightx2v/Qwen-Image-2.1-Lightning",
        revision = "6b0a1176327c01522a44276c5da67331a025b6fc",
        expectedSizeBytes = 67_144_280L,
        expectedSha256 = "53c69320d4163da51032f90275074028cb098556039c72b45f8dce9f0f9e34a3",
        recommendedSteps = 4,
        dynamicExpShift = true,
        rawSigmas = listOf(1.0, 0.75, 0.5, 0.25)
    ),
    V2_RL_4STEP(
        id = "lightx2v_v2_rl_4step",
        displayName = "qwen_image_21_lightning_v2_rl_4steps_lora_rank64.safetensors",
        repoId = "lightx2v/Qwen-Image-2.1-Lightning-v2-RL",
        revision = "682b2529ffb5ae9ba39ceb81a31ce99e602da2ee",
        expectedSizeBytes = 688_056_648L,
        expectedSha256 = "02363ec990ef2c908be8be3fc5e757d169830efe09bc03490af8c5ead3b09c6d",
        recommendedSteps = 4,
        dynamicExpShift = false,
        rawSigmas = listOf(1.0, 0.95418, 0.89508, 0.704534)
    );

    val downloadUrl: String
        get() = "https://huggingface.co/$repoId/resolve/$revision/$displayName"

    val candidateUrls: List<String>
        get() = listOf(
            "https://hf-mirror.com/$repoId/resolve/$revision/$displayName",
            downloadUrl
        )

    val storeDisplayName: String
        get() = when (this) {
            V1_LIGHTNING_4STEP -> "Qwen-Image-2.1-LightX2V-Lightning-v1-4step.safetensors"
            V2_RL_4STEP -> displayName
        }

    fun matchesSha256(sha256: String): Boolean =
        sha256.lowercase() == expectedSha256
}

internal object LightX2vQwenImage21LoraDownloader {
    fun download(
        variant: LightX2vQwenImage21Variant,
        store: LocalImageLoraStore,
        onProgress: (Long) -> Unit,
        urls: List<String> = variant.candidateUrls
    ): LocalImageLoraRecord {
        require(urls.isNotEmpty()) { "LightX2V LoRA 缺少可用下载地址" }
        var lastError: Throwable? = null
        for (url in urls.distinct()) {
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                requestMethod = "GET"
                setRequestProperty("Accept", "application/octet-stream")
            }
            try {
                val response = connection.responseCode
                if (response !in 200..299) {
                    throw IOException("LightX2V LoRA 下载请求失败（HTTP $response）")
                }
                val contentLength = connection.contentLengthLong
                if (contentLength > 0L && contentLength != variant.expectedSizeBytes) {
                    throw IOException("LightX2V LoRA 文件大小不符：$contentLength")
                }
                return connection.inputStream.use { input ->
                    store.importVerifiedDownload(
                        displayName = variant.storeDisplayName,
                        expectedSizeBytes = variant.expectedSizeBytes,
                        expectedSha256 = variant.expectedSha256,
                        source = input,
                        onProgress = onProgress
                    )
                }
            } catch (error: Throwable) {
                lastError = error
            } finally {
                connection.disconnect()
            }
        }
        throw lastError ?: IOException("LightX2V LoRA 下载失败")
    }
}

/**
 * Exact schedule contract for LightX2V 4-step Qwen-Image-2.1 distilled adapters.
 * Kept separate from [QwenImage21TurboSchedule] (which strictly enforces Viggle v0.2.1).
 * Both variants execute natively via `sd_schedule_resolver.cpp`: v1 applies dynamic
 * exponential time-shift (`lightx2v_v1_4step`), v2 RL uses its static sigma list
 * (`lightx2v_v2_rl_4step`).
 */
internal object QwenImage21LightningSchedule {
    fun matchOfficialVariant(sha256: String): LightX2vQwenImage21Variant? =
        LightX2vQwenImage21Variant.entries.firstOrNull { it.matchesSha256(sha256) }

    fun findVariantById(id: String): LightX2vQwenImage21Variant? =
        LightX2vQwenImage21Variant.entries.firstOrNull { it.id == id }

    fun acceptsControls(options: LocalImageGenerationOptions): Boolean =
        (options.cfgScale == null || options.cfgScale == 1.0) &&
            options.useCfg != true &&
            options.negativePrompt.isNullOrBlank() &&
            options.flowShift == null &&
            options.distilledGuidance == null

    fun selectedFor(
        profile: ImageExecutionProfile,
        loras: List<LocalImagePreparedLora>,
        steps: Int
    ): LightX2vQwenImage21Variant? {
        if (profile.runtime != LocalImageRuntime.STABLE_DIFFUSION_CPP ||
            profile.profileId != "sdcpp.qwen-image-2.1" ||
            loras.size != 1
        ) return null
        val lora = loras.single()
        if (lora.multiplier != 1.0) return null
        val variant = matchOfficialVariant(lora.sha256) ?: return null
        return variant.takeIf { steps == it.recommendedSteps }
    }
}
