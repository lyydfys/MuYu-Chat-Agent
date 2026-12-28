package com.muyuchat.mca

import com.muyuchat.core.download.ImageEngineBundleComponentSpec
import com.muyuchat.core.download.ModelRepositoryProvider
import com.muyuchat.core.download.ModelScopeClient
import java.io.File

internal const val QWEN_IMAGE_21_TURBO_RECOMMENDATION_ID = "qwen_image_21_turbo"
internal const val QWEN_IMAGE_21_FP8_RECOMMENDATION_ID = "qwen_image_21_fp8"
internal const val QWEN_IMAGE_21_Q4_K_M_RECOMMENDATION_ID = "qwen_image_21_q4_k_m"

internal val QWEN_IMAGE_21_SDCPP_PROFILE_IDS = setOf(
    "sdcpp.qwen-image-2.1",
    "sdcpp.qwen-image-2.1-turbo",
    "sdcpp.qwen-image-2.1-fp8"
)

/**
 * Swappable single-file DiT weights that run inside any installed Qwen-Image-2.1
 * `stable-diffusion.cpp` bundle (sharing the ~6.62 GB VAE + Qwen3-VL-8B + mmproj companions).
 */
internal data class QwenImage21WeightSpec(
    val id: String,
    val label: String,
    val shortLabel: String,
    val targetFileName: String,
    val legacyAliasFileName: String? = null,
    val provider: ModelRepositoryProvider,
    val repoId: String,
    val revision: String,
    val remoteFileName: String,
    val expectedSizeBytes: Long,
    val sha256: String,
    val isConvRot: Boolean,
    val defaultSteps: Int,
    val defaultCfgScale: Double,
    val supportsNegativePrompt: Boolean,
    val note: String
)

internal data class QwenImage21WeightOption(
    val spec: QwenImage21WeightSpec,
    val installed: Boolean,
    val canReuseLocally: Boolean,
    val resolvedFile: File?
)

internal object QwenImage21WeightCatalog {
    const val VARIANT_TURBO_CONVROT = "turbo_convrot"
    const val VARIANT_BASE_CONVROT = "base_convrot"
    const val VARIANT_BASE_Q4_0 = "base_q4_0"

    private const val BASE_Q4_0_REPO = "leejet/Qwen-Image-2.1-GGUF"
    private const val BASE_Q4_0_REVISION = "master"
    private const val BASE_Q4_0_FILE = "qwen_image_2.1-Q4_0.gguf"
    private const val BASE_Q4_0_BYTES = 4_197_494_816L
    private const val BASE_Q4_0_SHA256 =
        "8d992dc95dcbf13196a4aca893697fb56a5c9263e19e7b40c898be2cf29e9147"

    private val cachedSpecs: List<QwenImage21WeightSpec> by lazy {
        val recommended = ModelScopeClient().recommendedModels()
        val turboConvRot = extractOptionalConvRotSpec(
            recommendedModels = recommended,
            recommendationId = QWEN_IMAGE_21_TURBO_RECOMMENDATION_ID,
            variantId = VARIANT_TURBO_CONVROT,
            label = "Turbo · INT4 ConvRot（8步 NPU）",
            shortLabel = "Turbo ConvRot",
            targetFileName = "dit-turbo-convrot.safetensors",
            defaultSteps = 8,
            defaultCfgScale = 1.0,
            supportsNegativePrompt = false,
            note = "推荐主力：8 步出图与换装，v73/v79 均可走 HTP NPU（无需重下 VAE/TE）。"
        )
        val baseConvRot = extractOptionalConvRotSpec(
            recommendedModels = recommended,
            recommendationId = QWEN_IMAGE_21_FP8_RECOMMENDATION_ID,
            variantId = VARIANT_BASE_CONVROT,
            label = "Base · INT4 ConvRot（20步 CFG）",
            shortLabel = "Base ConvRot",
            targetFileName = "dit-base-convrot.safetensors",
            defaultSteps = 20,
            defaultCfgScale = 4.0,
            supportsNegativePrompt = true,
            note = "非蒸馏原版 20 步，支持 CFG 与负面提示词，兼容 HTP NPU。"
        )
        val baseQ4_0 = QwenImage21WeightSpec(
            id = VARIANT_BASE_Q4_0,
            label = "Base · Q4_0 GGUF（20步 CFG）",
            shortLabel = "Base Q4_0",
            targetFileName = "dit-base-q4_0.gguf",
            legacyAliasFileName = null,
            provider = ModelRepositoryProvider.MODELSCOPE,
            repoId = BASE_Q4_0_REPO,
            revision = BASE_Q4_0_REVISION,
            remoteFileName = BASE_Q4_0_FILE,
            expectedSizeBytes = BASE_Q4_0_BYTES,
            sha256 = BASE_Q4_0_SHA256,
            isConvRot = false,
            defaultSteps = 20,
            defaultCfgScale = 4.0,
            supportsNegativePrompt = true,
            note = "ModelScope 国内源纯 Q4_0（无 K-quant），v79 已实测 NPU 20 步 CFG=4.0；非 NPU 自动兼容回退。"
        )
        listOf(turboConvRot, baseConvRot, baseQ4_0)
    }

    fun allSpecs(): List<QwenImage21WeightSpec> = cachedSpecs

    fun findById(id: String?): QwenImage21WeightSpec? {
        val normalized = id?.trim()?.lowercase()?.takeIf(String::isNotEmpty) ?: return null
        return cachedSpecs.firstOrNull { it.id == normalized }
    }

    fun isKnownVariantId(id: String?): Boolean = findById(id) != null

    /**
     * Resolves an installed weight file inside [bundleRoot] using O(1) exact byte-size matching so
     * UI recomposition never hashes multi-GB weights. Legacy `dit-convrot.safetensors` is accepted
     * only when its exact byte size matches the requested variant (Turbo = 3,666,512,176 B vs Base
     * = 3,666,512,184 B).
     */
    internal fun matchesCandidateFile(
        fileName: String,
        fileSizeBytes: Long,
        spec: QwenImage21WeightSpec
    ): Boolean =
        fileSizeBytes == spec.expectedSizeBytes &&
            (fileName == spec.targetFileName ||
                (spec.legacyAliasFileName != null && fileName == spec.legacyAliasFileName))

    fun resolveInstalledWeightFile(bundleRoot: File?, spec: QwenImage21WeightSpec): File? {
        val root = bundleRoot?.let { runCatching { it.canonicalFile }.getOrNull() }
            ?.takeIf(File::isDirectory)
            ?: return null
        val candidates = listOfNotNull(spec.targetFileName, spec.legacyAliasFileName)
        for (name in candidates) {
            val file = File(root, name).canonicalFile
            if (file.path.startsWith(root.path + File.separator) &&
                file.isFile &&
                file.canRead() &&
                matchesCandidateFile(name, file.length(), spec)
            ) {
                return file
            }
        }
        return null
    }

    fun optionsForBundle(
        bundleRoot: File?,
        reuseCandidateRoots: List<File> = emptyList()
    ): List<QwenImage21WeightOption> = cachedSpecs.map { spec ->
        val installedFile = resolveInstalledWeightFile(bundleRoot, spec)
        val canReuse = installedFile == null &&
            reuseCandidateRoots.isNotEmpty() &&
            ManagedImageComponentReuse.hasReusableCandidate(
                bundleRoots = reuseCandidateRoots,
                expectedSizeBytes = spec.expectedSizeBytes,
                expectedSha256 = spec.sha256
            )
        QwenImage21WeightOption(
            spec = spec,
            installed = installedFile != null,
            canReuseLocally = canReuse,
            resolvedFile = installedFile
        )
    }

    private fun extractOptionalConvRotSpec(
        recommendedModels: List<com.muyuchat.core.download.ModelScopeRecommendedModel>,
        recommendationId: String,
        variantId: String,
        label: String,
        shortLabel: String,
        targetFileName: String,
        defaultSteps: Int,
        defaultCfgScale: Double,
        supportsNegativePrompt: Boolean,
        note: String
    ): QwenImage21WeightSpec {
        val bundle = recommendedModels.firstOrNull { it.id == recommendationId }?.imageEngineBundle
            ?: error("推荐目录缺少 $recommendationId 引擎包定义。")
        val component: ImageEngineBundleComponentSpec = bundle.components.firstOrNull {
            !it.downloadByDefault && it.relativePath == "dit-convrot.safetensors"
        } ?: error("推荐目录 $recommendationId 缺少 dit-convrot.safetensors 可选组件。")
        val size = requireNotNull(component.expectedSizeBytes) {
            "$recommendationId optional ConvRot component missing expectedSizeBytes."
        }
        val sha = requireNotNull(component.sha256) {
            "$recommendationId optional ConvRot component missing sha256."
        }.lowercase()
        return QwenImage21WeightSpec(
            id = variantId,
            label = label,
            shortLabel = shortLabel,
            targetFileName = targetFileName,
            legacyAliasFileName = component.relativePath,
            provider = component.provider,
            repoId = component.repoId,
            revision = component.revision,
            remoteFileName = component.fileName,
            expectedSizeBytes = size,
            sha256 = sha,
            isConvRot = true,
            defaultSteps = defaultSteps,
            defaultCfgScale = defaultCfgScale,
            supportsNegativePrompt = supportsNegativePrompt,
            note = note
        )
    }
}
