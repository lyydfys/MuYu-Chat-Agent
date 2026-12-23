package com.muyuchat.feature.modelhub

import com.muyuchat.core.download.ImageEngineAccelerator
import com.muyuchat.core.download.ImageEngineBundleRuntime
import com.muyuchat.core.download.MnnModelBundleInstallProfile
import com.muyuchat.core.download.ModelScopeRecommendedKind
import com.muyuchat.core.download.ModelScopeRecommendedModel
import com.muyuchat.core.download.RecommendedChatRuntime
import com.muyuchat.core.download.RecommendedModelStatus
import java.util.Locale

private const val QWEN_IMAGE_21_RECOMMENDATION_ID = "qwen_image_21_mnn_opencl"
private const val QWEN_IMAGE_21_SIZE_LINE =
    "尺寸：MNN 已验证 21 个组合。Standard（7 种比例）：512×512、576×448、448×576、640×416、416×640、672×384、384×672；Fast：384×384、448×320、320×448、480×320、320×480、512×288、288×512；Tiny：320×320、384×288、288×384、384×256、256×384、416×256、256×416。默认 512×512；官方原始模型的 2K 示例需要另一套高分辨率运行包。"

internal fun recommendationSpecificationLine(model: ModelScopeRecommendedModel): String {
    val format = when {
        model.plannedImageAccelerator == ImageEngineAccelerator.MEDIATEK_NPU -> "MCA Anima v4"
        model.plannedImageAccelerator != null -> "MCA Anima v3"
        model.imageEngineBundle?.runtime == ImageEngineBundleRuntime.QNN_HTP -> "QNN"
        model.imageEngineBundle?.runtime == ImageEngineBundleRuntime.MNN_DIFFUSION -> "MNN"
        model.mnnModelBundle != null || model.chatRuntime == RecommendedChatRuntime.MNN -> "MNN"
        model.chatRuntime == RecommendedChatRuntime.GENIEX_LLAMA_CPP -> "QNN"
        model.chatRuntime == RecommendedChatRuntime.GENIEX_QAIRT -> "QNN"
        model.chatRuntime == RecommendedChatRuntime.LITERT_LM -> "LiteRT-LM"
        model.recommendedFileName.endsWith(".safetensors", ignoreCase = true) -> "Safetensors"
        else -> "GGUF"
    }
    return "格式：" + listOf(format, model.parameterScale, model.quant)
        .filter { it.isNotBlank() }.distinct().joinToString(" · ")
}

internal fun recommendationCapabilityLine(model: ModelScopeRecommendedModel): String {
    if (model.status == RecommendedModelStatus.IN_DEVELOPMENT ||
        model.plannedImageAccelerator == ImageEngineAccelerator.MEDIATEK_NPU
    ) {
        return "Anima 文生图"
    }
    if (model.status == RecommendedModelStatus.PENDING_INTEGRATION) {
        return "MCA 暂不支持此模型"
    }
    model.imageEngineBundle?.let { bundle ->
        val profile = bundle.executionProfile
        return listOfNotNull(
            bundle.task.label,
            profile?.defaults?.let { "${it.width}×${it.height}" },
            "LoRA".takeIf { profile?.capabilities?.supportsLora == true }
        ).joinToString(" · ")
    }
    val hasVision = recommendationHasVisionCapability(model)
    return when {
        hasVision && model.visionModelBundle?.downloadProjectorByDefault == false ->
            "文本聊天 · 图片理解需另下视觉组件"
        hasVision -> "文本聊天 · 图片理解"
        else -> "文本聊天"
    }
}

internal fun recommendationHasVisionCapability(model: ModelScopeRecommendedModel): Boolean {
    val mnnBundle = model.mnnModelBundle
    val textOnly = mnnBundle?.installProfile == MnnModelBundleInstallProfile.TEXT_ONLY
    return !textOnly && (
        model.kind == ModelScopeRecommendedKind.VISION ||
            model.visionModelBundle != null ||
            if (model.ggufShards.isNotEmpty()) {
                // Split GGUF cards have no vision until the projector is part of
                // the shard download plan; a stale tag must not claim it.
                model.ggufShardProjector != null
            } else if (mnnBundle != null) {
                // An MNN bundle carries its own vision contract. A merely
                // present-but-optional visual.mnn (or a stale 图文聊天 tag)
                // must not claim an installed vision capability.
                mnnBundle.components.any {
                    it.required && it.fileName.substringAfterLast('/') == "visual.mnn"
                }
            } else {
                "图文聊天" in model.tags
            }
        )
}

/**
 * Explain the distinction between upstream model examples and the exact
 * executable bundle published in MCA. This is intentionally a separate line
 * from the generic capability summary so other image models keep their compact
 * card presentation.
 */
internal fun recommendationImageSizeLine(model: ModelScopeRecommendedModel): String? =
    QWEN_IMAGE_21_SIZE_LINE.takeIf { model.id == QWEN_IMAGE_21_RECOMMENDATION_ID }

internal fun recommendationDownloadSizeLine(
    model: ModelScopeRecommendedModel,
    sizeBytes: Long?
): String = when {
    model.status == RecommendedModelStatus.IN_DEVELOPMENT -> "下载大小：模型包发布后提供"
    model.remoteImageBundle != null -> "下载大小：固定约 1.8 GB / 动态约 3.3 GB（默认动态包）"
    model.manualImportRequired -> "下载大小：手动导入约 1.8–3.3 GB"
    sizeBytes != null && model.ggufShards.isNotEmpty() ->
        "下载大小：约 %.2f GB".format(Locale.ROOT, sizeBytes / 1_000_000_000.0)
    sizeBytes != null -> "下载大小：约 ${formatBytes(sizeBytes)}"
    else -> "下载大小：见文件列表"
}

/**
 * Explain native-runtime ABI limits before a user starts a large download.
 * Download remains available by product policy, but a known mismatch must be
 * explicit so an x86_64 user does not mistake a successful download for an
 * executable model.
 */
internal fun recommendationRuntimeCompatibilityLine(
    model: ModelScopeRecommendedModel,
    deviceSupportedAbis: List<String>
): String? {
    val required = model.requiredAbis
        .map { it.trim().lowercase(Locale.ROOT) }
        .filter { it.isNotBlank() }
        .toSet()
    if (required.isEmpty()) return null
    val device = deviceSupportedAbis
        .map { it.trim().lowercase(Locale.ROOT) }
        .filter { it.isNotBlank() }
        .toSet()
    if (device.isEmpty() || required.intersect(device).isNotEmpty()) return null
    val requiredLabel = required.joinToString(" / ")
    val deviceLabel = device.joinToString(" / ")
    return "运行库仅支持 $requiredLabel；此设备支持 $deviceLabel，无法在此设备运行。"
}

/** Plain-language copy for an unavailable backend variant. */
internal fun recommendationDownloadBlockLine(reason: String?): String {
    val value = reason?.trim().orEmpty()
    if (value.isBlank()) return "当前没有可下载的模型文件。"
    return when {
        value.contains("没有可确认的 E4B LiteRT-LM Qualcomm") ->
            "当前没有此型号的 Qualcomm NPU 版本，可选择 CPU 或 GPU 版本。"
        value.contains("没有可确认的 Qualcomm LiteRT-LM") ->
            "当前没有此型号的 Qualcomm NPU 版本，可选择 CPU 或 GPU 版本。"
        else -> value
    }
}

internal fun recommendationNpuImageSectionDescription(): String =
    "已接入的骁龙 QNN / HTP 生图模型与待开发的天玑 Anima 模型包。"

/** Only files in the default download plan count; optional add-ons must not inflate the card. */
internal fun recommendationDownloadSizeBytes(model: ModelScopeRecommendedModel): Long? {
    if (model.id == com.muyuchat.core.download.MINICPM5_LCO_HYBRID.id) {
        return com.muyuchat.core.download.MINICPM5_LCO_BYTES
    }
    if (model.ggufShards.isNotEmpty()) {
        val initial = (model.dflash2Draft?.expectedSizeBytes ?: 0L) +
            (model.ggufShardProjector?.expectedSizeBytes ?: 0L)
        return model.ggufShards.fold(initial) { total, shard ->
            val size = shard.expectedSizeBytes?.takeIf { it > 0L } ?: return null
            if (Long.MAX_VALUE - total < size) return null
            total + size
        }
    }
    val components = model.imageEngineBundle?.components?.takeIf { it.isNotEmpty() } ?: return null
    val uniqueComponents = components
        .filter { it.downloadByDefault }
        .distinctBy { listOf(it.provider, it.repoId, it.revision, it.fileName) }
        .takeIf { it.isNotEmpty() }
        ?: return null
    if (uniqueComponents.any { it.expectedSizeBytes?.let { size -> size > 0L } != true }) return null
    return uniqueComponents.fold(0L) { total, component ->
        val size = requireNotNull(component.expectedSizeBytes)
        if (Long.MAX_VALUE - total < size) return null
        total + size
    }
}
