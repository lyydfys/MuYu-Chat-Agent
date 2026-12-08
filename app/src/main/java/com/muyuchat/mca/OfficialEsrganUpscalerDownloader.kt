package com.muyuchat.mca

import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

internal enum class RecommendedEsrganUpscalerPreset(
    val presetId: String,
    val displayName: String,
    val fileName: String,
    val mirrorUrls: List<String>
) {
    REALESRGAN_X4PLUS(
        presetId = "realesrgan-x4plus",
        displayName = "RealESRGAN_x4plus",
        fileName = "RealESRGAN_x4plus.pth",
        mirrorUrls = listOf(
            "https://hf-mirror.com/lllyasviel/Annotators/resolve/main/RealESRGAN_x4plus.pth",
            "https://huggingface.co/lllyasviel/Annotators/resolve/main/RealESRGAN_x4plus.pth"
        )
    ),
    REALESRGAN_X4PLUS_ANIME_6B(
        presetId = "realesrgan-x4plus-anime-6b",
        displayName = "RealESRGAN_x4plus_anime_6B",
        fileName = "RealESRGAN_x4plus_anime_6B.pth",
        mirrorUrls = listOf(
            "https://hf-mirror.com/lllyasviel/Annotators/resolve/main/RealESRGAN_x4plus_anime_6B.pth",
            "https://huggingface.co/lllyasviel/Annotators/resolve/main/RealESRGAN_x4plus_anime_6B.pth"
        )
    ),
    QNN_REALESRGAN_X4PLUS_ANIME_6B_8ELITE(
        presetId = "qnn-realesrgan-x4plus-anime-6b-8elite",
        displayName = "RealESRGAN Anime 6B (QNN NPU · 8 Elite)",
        fileName = "realesrgan_x4plus_anime_6b_8gen4.bin",
        mirrorUrls = listOf(
            "https://hf-mirror.com/xororz/upscaler/resolve/main/realesrgan_x4plus_anime_6b/upscaler_8gen4.bin",
            "https://huggingface.co/xororz/upscaler/resolve/main/realesrgan_x4plus_anime_6b/upscaler_8gen4.bin"
        )
    ),
    QNN_REALESRGAN_X4PLUS_ANIME_6B_8GEN3(
        presetId = "qnn-realesrgan-x4plus-anime-6b-8gen3",
        displayName = "RealESRGAN Anime 6B (QNN NPU · 8 Gen 3)",
        fileName = "realesrgan_x4plus_anime_6b_8gen3.bin",
        mirrorUrls = listOf(
            "https://hf-mirror.com/xororz/upscaler/resolve/main/realesrgan_x4plus_anime_6b/upscaler_8gen3.bin",
            "https://huggingface.co/xororz/upscaler/resolve/main/realesrgan_x4plus_anime_6b/upscaler_8gen3.bin"
        )
    ),
    QNN_ULTRASHARP_V2_LITE_8ELITE(
        presetId = "qnn-ultrasharp-v2-lite-8elite",
        displayName = "4x UltraSharpV2 Lite (QNN NPU · 8 Elite)",
        fileName = "4x_UltraSharpV2_Lite_8gen4.bin",
        mirrorUrls = listOf(
            "https://hf-mirror.com/xororz/upscaler/resolve/main/4x_UltraSharpV2_Lite/upscaler_8gen4.bin",
            "https://huggingface.co/xororz/upscaler/resolve/main/4x_UltraSharpV2_Lite/upscaler_8gen4.bin"
        )
    ),
    QNN_ULTRASHARP_V2_LITE_8GEN3(
        presetId = "qnn-ultrasharp-v2-lite-8gen3",
        displayName = "4x UltraSharpV2 Lite (QNN NPU · 8 Gen 3)",
        fileName = "4x_UltraSharpV2_Lite_8gen3.bin",
        mirrorUrls = listOf(
            "https://hf-mirror.com/xororz/upscaler/resolve/main/4x_UltraSharpV2_Lite/upscaler_8gen3.bin",
            "https://huggingface.co/xororz/upscaler/resolve/main/4x_UltraSharpV2_Lite/upscaler_8gen3.bin"
        )
    );

    fun toPresetUri(): String = "${OfficialEsrganUpscalerDownloader.PRESET_URI_SCHEME}://$presetId"
}

/**
 * Advisory community QNN NPU upscaler descriptor (`xororz/upscaler`).
 * Never blocks download on any device — SoC suffix only ranks the suggested file.
 */
internal data class CommunityQnnUpscalerDescriptor(
    val id: String,
    val displayName: String,
    val fileName: String,
    val socSuffix: String,
    val mirrorUrls: List<String>
)

internal fun communityQnnUpscalerDescriptorsForSoc(socName: String?): List<CommunityQnnUpscalerDescriptor> {
    val normalized = socName.orEmpty().lowercase()
    val preferredSuffix = when {
        "8850" in normalized ||
            "8750" in normalized ||
            "8elite" in normalized ||
            "8 elite" in normalized ||
            "8gen4" in normalized ||
            "8gen5" in normalized ||
            "elite gen 5" in normalized -> "8gen4"
        "8650" in normalized || "8635" in normalized || "8gen3" in normalized || "8 gen 3" in normalized -> "8gen3"
        "8550" in normalized || "8gen2" in normalized || "8 gen 2" in normalized -> "8gen2"
        "8450" in normalized || "8475" in normalized || "8gen1" in normalized || "8 gen 1" in normalized -> "8gen1"
        else -> "min"
    }
    return listOf(
        CommunityQnnUpscalerDescriptor(
            id = "qnn-ultrasharp-v2-lite-$preferredSuffix",
            displayName = "4x UltraSharpV2 Lite (QNN $preferredSuffix)",
            fileName = "4x_UltraSharpV2_Lite_$preferredSuffix.bin",
            socSuffix = preferredSuffix,
            mirrorUrls = listOf(
                "https://hf-mirror.com/xororz/upscaler/resolve/main/4x_UltraSharpV2_Lite/upscaler_$preferredSuffix.bin",
                "https://huggingface.co/xororz/upscaler/resolve/main/4x_UltraSharpV2_Lite/upscaler_$preferredSuffix.bin"
            )
        ),
        CommunityQnnUpscalerDescriptor(
            id = "qnn-realesrgan-anime-6b-$preferredSuffix",
            displayName = "RealESRGAN Anime 6B (QNN $preferredSuffix)",
            fileName = "realesrgan_x4plus_anime_6b_$preferredSuffix.bin",
            socSuffix = preferredSuffix,
            mirrorUrls = listOf(
                "https://hf-mirror.com/xororz/upscaler/resolve/main/realesrgan_x4plus_anime_6b/upscaler_$preferredSuffix.bin",
                "https://huggingface.co/xororz/upscaler/resolve/main/realesrgan_x4plus_anime_6b/upscaler_$preferredSuffix.bin"
            )
        )
    )
}

/**
 * One-click downloader for recommended Real-ESRGAN `.pth` weights with automatic mirror fallback
 * (`hf-mirror.com` -> `huggingface.co`). The downloaded stream is validated and atomically
 * committed through [LocalImageUpscalerStore.importDownloadedStream].
 */
internal object OfficialEsrganUpscalerDownloader {
    const val PRESET_URI_SCHEME = "mca-upscaler-preset"
    private const val PRESET_URI_PREFIX = "$PRESET_URI_SCHEME://"
    private const val CONNECT_TIMEOUT_MS = 20_000
    private const val READ_TIMEOUT_MS = 30_000

    fun fromPresetUriOrNull(uriString: String): RecommendedEsrganUpscalerPreset? {
        val trimmed = uriString.trim()
        if (!trimmed.startsWith(PRESET_URI_PREFIX, ignoreCase = true)) return null
        val id = trimmed.substring(PRESET_URI_PREFIX.length).trim().trim('/')
        return RecommendedEsrganUpscalerPreset.entries.firstOrNull {
            it.presetId.equals(id, ignoreCase = true)
        }
    }

    fun download(
        preset: RecommendedEsrganUpscalerPreset,
        store: LocalImageUpscalerStore,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit = { _, _ -> }
    ): LocalImageUpscalerRecord = downloadInto(
        preset = preset,
        openConnection = ::defaultOpenConnection,
        commitStream = { fileNameHint, displayName, source, bytesProgress ->
            store.importDownloadedStream(
                fileNameHint = fileNameHint,
                displayName = displayName,
                source = source,
                onProgress = bytesProgress
            )
        },
        onProgress = onProgress
    )

    internal fun <T> downloadInto(
        preset: RecommendedEsrganUpscalerPreset,
        openConnection: (String) -> HttpURLConnection = ::defaultOpenConnection,
        commitStream: (
            fileNameHint: String,
            displayName: String,
            source: InputStream,
            onProgress: (Long) -> Unit
        ) -> T,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit = { _, _ -> }
    ): T {
        var lastError: Throwable? = null
        for (url in preset.mirrorUrls) {
            val connection = runCatching { openConnection(url) }.getOrElse { error ->
                lastError = error
                continue
            }
            try {
                val responseCode = connection.responseCode
                if (responseCode !in 200..299) {
                    lastError = IOException("镜像下载失败（HTTP $responseCode）")
                    continue
                }
                val totalBytes = connection.contentLengthLong.takeIf { it > 0L }
                return connection.inputStream.use { source ->
                    commitStream(preset.fileName, preset.displayName, source) { downloaded ->
                        onProgress(downloaded, totalBytes)
                    }
                }
            } catch (error: Throwable) {
                lastError = error
            } finally {
                runCatching { connection.disconnect() }
            }
        }
        throw IOException(
            "推荐放大模型 ${preset.displayName} 下载失败：${lastError?.message ?: "所有镜像均不可用"}",
            lastError
        )
    }

    private fun defaultOpenConnection(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = true
            requestMethod = "GET"
            setRequestProperty("Accept", "application/octet-stream")
        }
}
