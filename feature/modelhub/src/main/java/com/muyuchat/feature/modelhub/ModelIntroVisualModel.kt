package com.muyuchat.feature.modelhub

import com.muyuchat.core.download.ImageEngineAccelerator
import com.muyuchat.core.download.ImageEngineBundleRuntime
import com.muyuchat.core.download.ImageEngineTask
import com.muyuchat.core.download.ModelScopeRecommendedKind
import com.muyuchat.core.download.ModelScopeRecommendedModel
import com.muyuchat.core.download.RecommendedChatRuntime
import com.muyuchat.core.download.RecommendedModelSection
import kotlin.math.roundToInt

internal enum class ModelIntroBrandFamily {
    QWEN,
    GEMMA,
    MINICPM,
    ERNIE,
    FLUX,
    STABILITY,
    ANIME_COMMUNITY,
    NVIDIA,
    LIQUID,
    ZHIPU,
    LONGCAT,
    OVIS,
    QUALCOMM,
    MEDIATEK,
    DEFAULT
}

internal enum class ModelIntroMetricMeaning {
    INTELLIGENCE_INDEX,
    GPQA_DIAMOND,
    MMMU_PRO,
    IFBENCH,
    AGENT_TOOL,
    LONG_CONTEXT,
    CODING,
    MATH,
    HALLUCINATION,
    HLE_DIAMOND,
    BRIEFCASE,
    ARENA_TEXT_OVERALL,
    ARENA_TEXT_CHINESE,
    ARENA_VISION_OVERALL,
    ARENA_VISION_CHINESE,
    ARENA_VISION_CAPTION,
    LIVEBENCH_REASONING,
    LIVEBENCH_CODING,
    LIVEBENCH_AGENT,
    IMAGE_T2I_ELO,
    IMAGE_EDIT_ELO,
    GENEVAL,
    DPG_BENCH,
    LONGTEXT_BENCH,
    HPSV3,
    CUSTOM
}

internal enum class ModelIntroMetricScale {
    PERCENT,
    UNIT_ONE,
    ARENA_ELO,
    RANK_OF_TOTAL,
    HPS_SCORE,
    INDEX_SCORE,
    CUSTOM
}

internal data class ModelIntroBenchmarkMeter(
    val benchmark: ModelIntroBenchmark,
    val meaning: ModelIntroMetricMeaning,
    val scale: ModelIntroMetricScale,
    val progress: Float?,
    val headlineValue: String,
    val rank: Int? = null,
    val total: Int? = null,
    val isHeroCandidate: Boolean = false
)

internal data class ModelIntroCapabilityBadge(
    val kind: ModelIntroCapabilityKind,
    val supported: Boolean
)

internal enum class ModelIntroCapabilityKind {
    VISION,
    REASONING,
    TOOLS,
    TEXT_ONLY,
    IMAGE_T2I,
    IMAGE_EDIT,
    CONTROLNET,
    LORA,
    TEXTUAL_INVERSION,
    NEGATIVE_PROMPT,
    ULTRAFIX,
    LIVE_PREVIEW
}

internal data class ModelIntroImageRecipe(
    val width: Int,
    val height: Int,
    val steps: Int,
    val cfgScale: Double,
    val useCfg: Boolean,
    val schedulerName: String
)

internal data class ModelIntroVariantChip(
    val model: ModelScopeRecommendedModel,
    val shortLabel: String
)

internal fun resolveModelIntroBrandFamily(
    model: ModelScopeRecommendedModel,
    intro: ModelIntro?
): ModelIntroBrandFamily {
    val haystack = buildString {
        append(model.id).append(' ')
        append(model.title).append(' ')
        append(intro?.publisher.orEmpty())
    }.lowercase()
    return when {
        "qwen" in haystack || "通义" in haystack -> ModelIntroBrandFamily.QWEN
        "gemma" in haystack || "google" in haystack -> ModelIntroBrandFamily.GEMMA
        "minicpm" in haystack || "bitcpm" in haystack || "openbmb" in haystack || "面壁" in haystack -> ModelIntroBrandFamily.MINICPM
        "ernie" in haystack || "baidu" in haystack || "百度" in haystack -> ModelIntroBrandFamily.ERNIE
        "flux" in haystack || "krea" in haystack || "black forest" in haystack -> ModelIntroBrandFamily.FLUX
        "chroma" in haystack || "sd35" in haystack || "sdxl" in haystack || "sd15" in haystack || "sd_turbo" in haystack || "stability" in haystack -> {
            if (anyCommunityStyleKeyword(haystack)) ModelIntroBrandFamily.ANIME_COMMUNITY
            else ModelIntroBrandFamily.STABILITY
        }
        anyCommunityStyleKeyword(haystack) -> ModelIntroBrandFamily.ANIME_COMMUNITY
        "nvidia" in haystack || "nemotron" in haystack -> ModelIntroBrandFamily.NVIDIA
        "liquid" in haystack || "lfm" in haystack -> ModelIntroBrandFamily.LIQUID
        "glm" in haystack || "智谱" in haystack -> ModelIntroBrandFamily.ZHIPU
        "longcat" in haystack || "美团" in haystack -> ModelIntroBrandFamily.LONGCAT
        "ovis" in haystack -> ModelIntroBrandFamily.OVIS
        "qualcomm" in haystack -> ModelIntroBrandFamily.QUALCOMM
        "mediatek" in haystack || "天玑" in haystack -> ModelIntroBrandFamily.MEDIATEK
        else -> ModelIntroBrandFamily.DEFAULT
    }
}

private fun anyCommunityStyleKeyword(haystack: String): Boolean =
    listOf("anything", "animagine", "illustrious", "meina", "qtea", "cuteyuki", "chillout", "cyberrealistic", "realisticvision", "dreamshaper", "absolutereality")
        .any { it in haystack }

internal fun buildModelIntroBenchmarkMeters(
    benchmarks: List<ModelIntroBenchmark>
): List<ModelIntroBenchmarkMeter> = benchmarks.map(::parseModelIntroBenchmarkMeter)

internal fun selectHeroBenchmarkMeters(
    meters: List<ModelIntroBenchmarkMeter>
): List<ModelIntroBenchmarkMeter> {
    if (meters.isEmpty()) return emptyList()
    val preferred = meters.filter { it.isHeroCandidate }
    return (if (preferred.isNotEmpty()) preferred else meters).take(2)
}

internal fun extractModelIntroImageRecipe(model: ModelScopeRecommendedModel): ModelIntroImageRecipe? {
    val profile = model.imageEngineBundle?.executionProfile ?: return null
    val defaults = profile.defaults
    return ModelIntroImageRecipe(
        width = defaults.width,
        height = defaults.height,
        steps = defaults.steps,
        cfgScale = defaults.cfgScale,
        useCfg = defaults.useCfg,
        schedulerName = profile.scheduler.algorithm.name
    )
}

internal fun extractModelIntroCapabilityBadges(
    model: ModelScopeRecommendedModel,
    intro: ModelIntro?
): List<ModelIntroCapabilityBadge> {
    if (model.kind == ModelScopeRecommendedKind.IMAGE) {
        val bundle = model.imageEngineBundle
        val profile = bundle?.executionProfile
        val supportsEdit = bundle?.task == ImageEngineTask.IMAGE_EDIT ||
            intro?.capabilities.orEmpty().any { "编辑" in it || "修图" in it || "edit" in it.lowercase() }
        val supportsControl = bundle?.task == ImageEngineTask.CONTROL_IMAGE
        return buildList {
            add(ModelIntroCapabilityBadge(ModelIntroCapabilityKind.IMAGE_T2I, !supportsControl))
            add(ModelIntroCapabilityBadge(ModelIntroCapabilityKind.IMAGE_EDIT, supportsEdit))
            if (supportsControl) {
                add(ModelIntroCapabilityBadge(ModelIntroCapabilityKind.CONTROLNET, true))
            }
            if (profile != null) {
                add(ModelIntroCapabilityBadge(ModelIntroCapabilityKind.NEGATIVE_PROMPT, profile.capabilities.supportsNegativePrompt))
                add(ModelIntroCapabilityBadge(ModelIntroCapabilityKind.LORA, profile.capabilities.supportsLora))
                add(ModelIntroCapabilityBadge(ModelIntroCapabilityKind.TEXTUAL_INVERSION, profile.capabilities.supportsTextualInversion))
                add(ModelIntroCapabilityBadge(ModelIntroCapabilityKind.ULTRAFIX, profile.capabilities.supportsUltraFix))
                if (profile.capabilities.supportsLivePreview) {
                    add(ModelIntroCapabilityBadge(ModelIntroCapabilityKind.LIVE_PREVIEW, true))
                }
            }
        }
    }

    val capText = buildString {
        append(model.title).append(' ')
        append(model.description).append(' ')
        append(intro?.summary.orEmpty()).append(' ')
        intro?.capabilities.orEmpty().forEach { append(it).append(' ') }
    }.lowercase()
    val hasReasoning = "thinking" in capText || "思考" in capText || "推理" in capText
    val hasTools = "tool" in capText || "agent" in capText || "工具" in capText || "智能体" in capText
    return buildList {
        add(
            ModelIntroCapabilityBadge(
                kind = if (recommendationHasVisionCapability(model)) {
                    ModelIntroCapabilityKind.VISION
                } else {
                    ModelIntroCapabilityKind.TEXT_ONLY
                },
                supported = true
            )
        )
        add(ModelIntroCapabilityBadge(ModelIntroCapabilityKind.REASONING, hasReasoning))
        add(ModelIntroCapabilityBadge(ModelIntroCapabilityKind.TOOLS, hasTools))
    }
}

internal fun findSiblingVariantModels(
    current: ModelScopeRecommendedModel,
    allModels: List<ModelScopeRecommendedModel>
): List<ModelIntroVariantChip> {
    if (allModels.size <= 1) return emptyList()
    val currentIntro = modelIntroFor(current.id)
    val currentSeriesKey = canonicalIntroSeriesKey(current.id)
    val siblings = allModels.filter { candidate ->
        candidate.kind == current.kind &&
            candidate.visibleInRecommendations &&
            (
                canonicalIntroSeriesKey(candidate.id) == currentSeriesKey ||
                    (
                        currentIntro != null &&
                            modelIntroFor(candidate.id)?.let { otherIntro ->
                                otherIntro.publisher == currentIntro.publisher &&
                                    otherIntro.releaseDate == currentIntro.releaseDate &&
                                    otherIntro.summary == currentIntro.summary
                            } == true
                        )
                )
    }
    if (siblings.size <= 1) return emptyList()
    return siblings
        .sortedWith(
            compareBy<ModelScopeRecommendedModel> { variantSectionRank(it) }
                .thenBy { it.priority }
                .thenBy { it.id }
        )
        .map { candidate ->
            ModelIntroVariantChip(
                model = candidate,
                shortLabel = compactVariantChipLabel(candidate)
            )
        }
}

private fun variantSectionRank(model: ModelScopeRecommendedModel): Int = when (model.section) {
    RecommendedModelSection.NPU_IMAGE, RecommendedModelSection.NPU_CHAT -> 0
    RecommendedModelSection.GPU_IMAGE -> 1
    RecommendedModelSection.CPU_IMAGE, RecommendedModelSection.CPU_CHAT -> 2
}

internal fun compactVariantChipLabel(model: ModelScopeRecommendedModel): String {
    if (model.kind == ModelScopeRecommendedKind.IMAGE) {
        val bundle = model.imageEngineBundle
        return when {
            bundle?.runtime == ImageEngineBundleRuntime.QNN_HTP && "dmd2" in model.id -> "QNN DMD2"
            bundle?.runtime == ImageEngineBundleRuntime.QNN_HTP -> "NPU QNN"
            bundle?.runtime == ImageEngineBundleRuntime.MEDIATEK_NEURON ||
                model.plannedImageAccelerator == ImageEngineAccelerator.MEDIATEK_NPU -> "天玑 NPU"
            bundle?.runtime == ImageEngineBundleRuntime.MNN_DIFFUSION &&
                model.section == RecommendedModelSection.GPU_IMAGE -> "OpenCL GPU"
            bundle?.runtime == ImageEngineBundleRuntime.MNN_DIFFUSION -> "MNN 全平台"
            "turbo" in model.id && "fp8" in model.id -> "FP8 + ConvRot"
            model.quant.isNotBlank() -> model.quant
            else -> model.parameterScale
        }
    }
    return when {
        model.chatRuntime == RecommendedChatRuntime.GENIEX_QAIRT -> "GenieX NPU"
        model.chatRuntime == RecommendedChatRuntime.LITERT_LM && model.section == RecommendedModelSection.NPU_CHAT -> "LiteRT NPU"
        model.chatRuntime == RecommendedChatRuntime.LITERT_LM -> "LiteRT"
        model.chatRuntime == RecommendedChatRuntime.MNN -> "MNN ${model.quant.ifBlank { "CPU" }}"
        model.quant.isNotBlank() -> model.quant
        else -> model.parameterScale
    }
}

internal fun canonicalIntroSeriesKey(id: String): String {
    var key = id.lowercase().removePrefix("google_")
    val suffixes = listOf(
        "_qat_q4_0_geniex",
        "_qat_q4_0_gguf",
        "_q4_0_geniex",
        "_geniex",
        "_litertlm_npu",
        "_litertlm_gpu",
        "_litertlm_cpu",
        "_mnn_opencl",
        "_mnn",
        "_qnn228",
        "_qnn",
        "_ud_iq1_s",
        "_ud_iq2_xxs",
        "_iq2_xxs",
        "_iq3_m",
        "_q4_k_m_gguf",
        "_q3_k_m_gguf",
        "_q4_k_m",
        "_q3_gud_lco",
        "_q2_0",
        "_tq1",
        "_tq2",
        "_gguf",
        "_fp8",
        "_q4",
        "_q3",
        "_q2",
        "_iq4"
    )
    var changed: Boolean
    do {
        changed = false
        for (suffix in suffixes) {
            if (key.endsWith(suffix) && key.length > suffix.length + 2) {
                key = key.removeSuffix(suffix)
                changed = true
                break
            }
        }
    } while (changed)
    return key
}

private val FIRST_NUMBER_REGEX = Regex("""\d+(?:\.\d+)?""")
private val RANK_REGEX = Regex("""第\s*(\d+)\s*/\s*(\d+)\s*名""")

private fun parseModelIntroBenchmarkMeter(benchmark: ModelIntroBenchmark): ModelIntroBenchmarkMeter {
    val metricLower = benchmark.metric.lowercase()
    val boardLower = benchmark.board.lowercase()
    val numeric = FIRST_NUMBER_REGEX.find(benchmark.score)?.value?.toFloatOrNull()
    val rankMatch = RANK_REGEX.find(benchmark.score)

    if ("lmarena" in boardLower && rankMatch != null) {
        val rank = rankMatch.groupValues[1].toIntOrNull()
        val total = rankMatch.groupValues[2].toIntOrNull()?.takeIf { it > 0 }
        val progress = if (rank != null && total != null) {
            ((total - rank + 1).toFloat() / total.toFloat()).coerceIn(0.05f, 1f)
        } else {
            null
        }
        val meaning = when {
            "vision" in boardLower && "caption" in metricLower -> ModelIntroMetricMeaning.ARENA_VISION_CAPTION
            "vision" in boardLower && "中文" in metricLower -> ModelIntroMetricMeaning.ARENA_VISION_CHINESE
            "vision" in boardLower -> ModelIntroMetricMeaning.ARENA_VISION_OVERALL
            "中文" in metricLower -> ModelIntroMetricMeaning.ARENA_TEXT_CHINESE
            else -> ModelIntroMetricMeaning.ARENA_TEXT_OVERALL
        }
        val eloLabel = numeric?.let { "${it.roundToInt()} Elo" } ?: benchmark.score
        return ModelIntroBenchmarkMeter(
            benchmark = benchmark,
            meaning = meaning,
            scale = ModelIntroMetricScale.RANK_OF_TOTAL,
            progress = progress,
            headlineValue = eloLabel,
            rank = rank,
            total = total,
            isHeroCandidate = "overall" in metricLower
        )
    }

    if ("artificial analysis image edit" in boardLower) {
        return ModelIntroBenchmarkMeter(
            benchmark = benchmark,
            meaning = ModelIntroMetricMeaning.IMAGE_EDIT_ELO,
            scale = ModelIntroMetricScale.ARENA_ELO,
            progress = numeric?.let { ((it - 750f) / 450f).coerceIn(0.12f, 1f) },
            headlineValue = benchmark.score,
            isHeroCandidate = true
        )
    }
    if ("artificial analysis image" in boardLower) {
        return ModelIntroBenchmarkMeter(
            benchmark = benchmark,
            meaning = ModelIntroMetricMeaning.IMAGE_T2I_ELO,
            scale = ModelIntroMetricScale.ARENA_ELO,
            progress = numeric?.let { ((it - 750f) / 450f).coerceIn(0.12f, 1f) },
            headlineValue = benchmark.score,
            isHeroCandidate = true
        )
    }
    if ("geneval" in boardLower) {
        return ModelIntroBenchmarkMeter(
            benchmark = benchmark,
            meaning = ModelIntroMetricMeaning.GENEVAL,
            scale = ModelIntroMetricScale.UNIT_ONE,
            progress = numeric?.coerceIn(0f, 1f),
            headlineValue = benchmark.score,
            isHeroCandidate = true
        )
    }
    if ("dpg" in boardLower) {
        return ModelIntroBenchmarkMeter(
            benchmark = benchmark,
            meaning = ModelIntroMetricMeaning.DPG_BENCH,
            scale = ModelIntroMetricScale.PERCENT,
            progress = numeric?.let { (it / 100f).coerceIn(0f, 1f) },
            headlineValue = benchmark.score,
            isHeroCandidate = true
        )
    }
    if ("longtext" in boardLower) {
        return ModelIntroBenchmarkMeter(
            benchmark = benchmark,
            meaning = ModelIntroMetricMeaning.LONGTEXT_BENCH,
            scale = ModelIntroMetricScale.UNIT_ONE,
            progress = numeric?.coerceIn(0f, 1f),
            headlineValue = benchmark.score,
            isHeroCandidate = false
        )
    }
    if ("hpsv3" in boardLower) {
        return ModelIntroBenchmarkMeter(
            benchmark = benchmark,
            meaning = ModelIntroMetricMeaning.HPSV3,
            scale = ModelIntroMetricScale.HPS_SCORE,
            progress = numeric?.let { ((it - 6f) / 6f).coerceIn(0.1f, 1f) },
            headlineValue = benchmark.score,
            isHeroCandidate = false
        )
    }
    if ("intelligence index" in metricLower) {
        return ModelIntroBenchmarkMeter(
            benchmark = benchmark,
            meaning = ModelIntroMetricMeaning.INTELLIGENCE_INDEX,
            scale = ModelIntroMetricScale.INDEX_SCORE,
            progress = numeric?.let { (it / 60f).coerceIn(0.08f, 1f) },
            headlineValue = benchmark.score,
            isHeroCandidate = true
        )
    }
    if ("briefcase" in metricLower) {
        return ModelIntroBenchmarkMeter(
            benchmark = benchmark,
            meaning = ModelIntroMetricMeaning.BRIEFCASE,
            scale = ModelIntroMetricScale.INDEX_SCORE,
            progress = numeric?.let { (it / 2000f).coerceIn(0.08f, 1f) },
            headlineValue = benchmark.score,
            isHeroCandidate = false
        )
    }
    if ("livebench" in boardLower) {
        val meaning = when {
            "code" in metricLower || "编程" in metricLower -> ModelIntroMetricMeaning.LIVEBENCH_CODING
            "agent" in metricLower || "智能体" in metricLower -> ModelIntroMetricMeaning.LIVEBENCH_AGENT
            else -> ModelIntroMetricMeaning.LIVEBENCH_REASONING
        }
        return ModelIntroBenchmarkMeter(
            benchmark = benchmark,
            meaning = meaning,
            scale = ModelIntroMetricScale.PERCENT,
            progress = numeric?.let { (it / 100f).coerceIn(0f, 1f) },
            headlineValue = benchmark.score,
            isHeroCandidate = false
        )
    }

    val meaning = when {
        "gpqa" in metricLower -> ModelIntroMetricMeaning.GPQA_DIAMOND
        "mmmu" in metricLower -> ModelIntroMetricMeaning.MMMU_PRO
        "ifbench" in metricLower -> ModelIntroMetricMeaning.IFBENCH
        "τ" in metricLower || "terminal-bench" in metricLower -> ModelIntroMetricMeaning.AGENT_TOOL
        "aa-lcr" in metricLower -> ModelIntroMetricMeaning.LONG_CONTEXT
        "code" in metricLower || "scicode" in metricLower -> ModelIntroMetricMeaning.CODING
        "aime" in metricLower -> ModelIntroMetricMeaning.MATH
        "omniscience" in metricLower -> ModelIntroMetricMeaning.HALLUCINATION
        "hle" in metricLower -> ModelIntroMetricMeaning.HLE_DIAMOND
        else -> ModelIntroMetricMeaning.CUSTOM
    }
    val isPercent = "%" in benchmark.score
    val progress = if (isPercent) numeric?.let { (it / 100f).coerceIn(0f, 1f) } else null
    return ModelIntroBenchmarkMeter(
        benchmark = benchmark,
        meaning = meaning,
        scale = if (isPercent) ModelIntroMetricScale.PERCENT else ModelIntroMetricScale.CUSTOM,
        progress = progress,
        headlineValue = benchmark.score,
        isHeroCandidate = meaning == ModelIntroMetricMeaning.GPQA_DIAMOND || meaning == ModelIntroMetricMeaning.MMMU_PRO
    )
}
