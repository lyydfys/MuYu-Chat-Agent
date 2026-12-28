package com.muyuchat.mca

import com.muyuchat.core.download.RecommendedImageDefaults

/**
 * P5/S43: the built-in execution-profile template builders, moved verbatim out of the
 * ImageExecutionProfileResolver object together with the revision constants, runtime-asset
 * list and sdcpp scheduler set that only they use. `genericProfile` and `profileTemplate`
 * stay `internal` because the resolver object still calls them; every other builder is
 * file-private. Behavior is unchanged.
 */

internal const val QNN_SD15_EXECUTION_PROFILE_REVISION = 5
private const val QNN_DREAMSHAPER_SD15_EXECUTION_PROFILE_REVISION = 7
private const val QNN_REALISTICVISIONHYPER_SD15_EXECUTION_PROFILE_REVISION = 6

internal fun profileTemplate(
    target: BuiltInImageProfileTarget,
    fingerprint: String
): ImageExecutionProfile = when (val profileId = target.profileId) {
    "community.sd15.qnn228" -> qnnSd15Profile(
        profileId,
        fingerprint,
        profileRevision = if (target.recommendationId == "dreamshaper_sd15_qnn228") {
            QNN_DREAMSHAPER_SD15_EXECUTION_PROFILE_REVISION
        } else {
            QNN_SD15_EXECUTION_PROFILE_REVISION
        },
        defaultNegativePrompt = when (target.recommendationId) {
            "cyberrealistic_sd15_qnn228",
            "absolutereality_qnn228",
            "chilloutmix_qnn228" -> RecommendedImageDefaults.PHOTO_NEGATIVE_PROMPT
            "anythingv5_qnn228",
            "qteamix_qnn228",
            "cuteyukimix_qnn228" -> RecommendedImageDefaults.ANIME_NEGATIVE_PROMPT
            else -> RecommendedImageDefaults.SD15_NEGATIVE_PROMPT
        }
    )
    "community.sd15.hyper.qnn228" -> qnnSd15Profile(
        profileId,
        fingerprint,
        ImageModelVariant.HYPER,
        8,
        2.0,
        defaultNegativePrompt = RecommendedImageDefaults.PHOTO_NEGATIVE_PROMPT,
        profileRevision = QNN_REALISTICVISIONHYPER_SD15_EXECUTION_PROFILE_REVISION
    )
    "community.sd15.legacy-fp32.qnn228" -> qnnSd15Profile(
        profileId,
        fingerprint,
        ImageModelVariant.LEGACY_FP32,
        conditioningType = ImageEmbeddingDiskDataType.FP32,
        conversion = ImageEmbeddingConversionStrategy.FP32_TO_FP16_STREAMING,
        defaultNegativePrompt = if (target.recommendationId == "dreamshaper_sd15_qnn228") {
            RecommendedImageDefaults.SD15_NEGATIVE_PROMPT
        } else {
            RecommendedImageDefaults.ANIME_NEGATIVE_PROMPT
        },
        profileRevision = if (target.recommendationId == "dreamshaper_sd15_qnn228") {
            QNN_DREAMSHAPER_SD15_EXECUTION_PROFILE_REVISION
        } else {
            QNN_SD15_EXECUTION_PROFILE_REVISION
        }
    )
    "community.sdxl.base.qnn228" -> qnnSdxlProfile(
        profileId = profileId,
        fingerprint = fingerprint,
        steps = when (target.recommendationId) {
            "animagine_xl_v4_qnn228" -> RecommendedImageDefaults.ANIMAGINE_XL_STEPS
            "cyberrealisticxl_qnn228" -> RecommendedImageDefaults.CYBERREALISTIC_XL_STEPS
            else -> 30
        },
        cfg = when (target.recommendationId) {
            "animagine_xl_v4_qnn228" -> RecommendedImageDefaults.ANIMAGINE_XL_CFG
            "cyberrealisticxl_qnn228" -> RecommendedImageDefaults.CYBERREALISTIC_XL_CFG
            else -> 7.0
        },
        defaultNegativePrompt = when (target.recommendationId) {
            "animagine_xl_v4_qnn228",
            "illustrious_v16_qnn228" -> RecommendedImageDefaults.ANIMAGINE_XL_NEGATIVE_PROMPT
            "cyberrealisticxl_qnn228" -> RecommendedImageDefaults.CYBERREALISTIC_XL_NEGATIVE_PROMPT
            else -> RecommendedImageDefaults.SDXL_NEGATIVE_PROMPT
        }
    )
    "community.sdxl.dmd2-alt.qnn228" -> qnnSdxlProfile(
        profileId,
        fingerprint,
        variant = ImageModelVariant.DMD2_ALT,
        steps = 4,
        cfg = 1.0,
        useCfg = false,
        timestepSpacing = ImageTimestepSpacing.LINSPACE,
        defaultNegativePrompt = null,
        supportsNegativePrompt = false
    )
    "community.sdxl.dmd2-lcm.qnn228" -> qnnSdxlProfile(
        profileId,
        fingerprint,
        variant = ImageModelVariant.DMD2_ALT,
        steps = 8,
        cfg = 1.0,
        useCfg = false,
        algorithm = ImageSchedulerAlgorithm.LCM,
        timestepSpacing = ImageTimestepSpacing.LEADING,
        defaultNegativePrompt = null,
        supportsNegativePrompt = false,
        supportedSchedulers = setOf(
            ImageSchedulerAlgorithm.LCM,
            ImageSchedulerAlgorithm.DPMPP_2M,
            ImageSchedulerAlgorithm.DPMPP_2M_SDE,
            ImageSchedulerAlgorithm.EULER
        )
    )
    "qualcomm.sd15.gen5.qnn245" -> qnnGen5Profile(profileId, fingerprint, sd21 = false)
    "qualcomm.sd21.gen5.qnn245" -> qnnGen5Profile(profileId, fingerprint, sd21 = true)
    "qualcomm.controlnet-canny.gen5.qnn245" -> qnnControlNetProfile(profileId, fingerprint)
    "mnn.sd15.official.512" -> mnnSd15Profile(profileId, fingerprint)
    "mnn.sd15.community.512" -> mnnSd15CommunityProfile(
        profileId = profileId,
        fingerprint = fingerprint,
        defaultNegativePrompt = when (target.recommendationId) {
            "anythingv5_mnn",
            "qteamix_mnn",
            "cuteyukimix_mnn" -> RecommendedImageDefaults.ANIME_NEGATIVE_PROMPT
            else -> RecommendedImageDefaults.PHOTO_NEGATIVE_PROMPT
        }
    )
    "mnn.sana-edit.v2" -> sanaEditProfile(profileId, fingerprint)
    "mnn.qwen-image-2.1.opencl" -> qwenImage21MnnProfile(profileId, fingerprint)
    "qi21.qwen-image-2.1.dmd2.q4" -> qwenImage21Dmd2Profile(profileId, fingerprint, "dit_dmd2_2step.qi21")
    "qi21.qwen-image-2.1.dmd2.q8" -> qwenImage21Dmd2Profile(profileId, fingerprint, "dit_dmd2_2step_q8.qi21")
    "sdcpp.sd-turbo" -> sdcppProfile(profileId, fingerprint, LocalImageModelFamily.SD_TURBO, ImageModelVariant.SD_TURBO, 4, 1.0, ImageSchedulerAlgorithm.EULER_A, supportsNegativePrompt = false)
    "sdcpp.z-image-turbo" -> sdcppProfile(profileId, fingerprint, LocalImageModelFamily.Z_IMAGE, ImageModelVariant.Z_IMAGE_TURBO, 8, 1.0, ImageSchedulerAlgorithm.FLOW_MATCH, supportsNegativePrompt = false, maxPromptTokens = 512)
    "sdcpp.z-image-turbo-fp8" -> sdcppProfile(profileId, fingerprint, LocalImageModelFamily.Z_IMAGE, ImageModelVariant.Z_IMAGE_TURBO, 8, 1.0, ImageSchedulerAlgorithm.FLOW_MATCH, 1024, supportsNegativePrompt = false, maxPromptTokens = 512)
    "sdcpp.flux2-klein" -> sdcppProfile(profileId, fingerprint, LocalImageModelFamily.FLUX, ImageModelVariant.FLUX2_KLEIN, 4, 1.0, ImageSchedulerAlgorithm.FLOW_MATCH, 1024, supportsNegativePrompt = false, maxPromptTokens = 512)
    "sdcpp.flux2-klein-9b" -> sdcppProfile(profileId, fingerprint, LocalImageModelFamily.FLUX, ImageModelVariant.FLUX2_KLEIN, 4, 1.0, ImageSchedulerAlgorithm.FLOW_MATCH, 1024, supportsNegativePrompt = false, maxPromptTokens = 512)
    "sdcpp.flux3-klein" -> sdcppProfile(profileId, fingerprint, LocalImageModelFamily.FLUX, ImageModelVariant.FLUX3_KLEIN, 4, 1.0, ImageSchedulerAlgorithm.FLOW_MATCH, 1024, supportsNegativePrompt = false, maxPromptTokens = 512)
    "sdcpp.krea2-turbo" -> sdcppProfile(profileId, fingerprint, LocalImageModelFamily.FLUX, ImageModelVariant.KREA_2, 4, 1.0, ImageSchedulerAlgorithm.FLOW_MATCH, 1024, supportsNegativePrompt = false, maxPromptTokens = 512)
    "sdcpp.qwen-image" -> sdcppProfile(profileId, fingerprint, LocalImageModelFamily.QWEN_IMAGE, ImageModelVariant.QWEN_IMAGE, 40, 2.5, ImageSchedulerAlgorithm.FLOW_MATCH, 1024, RecommendedImageDefaults.QWEN_IMAGE_2512_NEGATIVE_PROMPT, maxPromptTokens = 512)
    "sdcpp.qwen-image-2.1" -> qwenImage21GgufProfile(profileId, fingerprint)
    "sdcpp.qwen-image-2.1-turbo" -> qwenImage21GgufProfile(
        profileId = profileId,
        fingerprint = fingerprint,
        steps = 8,
        cfgScale = 1.0,
        supportsNegativePrompt = false,
        defaultNegativePrompt = null,
        size = 1024,
        textEncoder = "Qwen_Qwen3-VL-8B-Instruct-Q4_0.gguf",
        unet = "dit.safetensors",
        supportsLivePreview = false
    )
    "sdcpp.qwen-image-2.1-fp8" -> qwenImage21GgufProfile(
        profileId = profileId,
        fingerprint = fingerprint,
        steps = 20,
        cfgScale = 4.0,
        supportsNegativePrompt = true,
        defaultNegativePrompt = "",
        size = 1024,
        textEncoder = "Qwen_Qwen3-VL-8B-Instruct-Q4_0.gguf",
        unet = "dit.safetensors",
        supportsLivePreview = false
    )
    "sdcpp.longcat-image" -> sdcppProfile(profileId, fingerprint, LocalImageModelFamily.LONGCAT_IMAGE, ImageModelVariant.LONGCAT_IMAGE, 20, 5.0, ImageSchedulerAlgorithm.FLOW_MATCH, 1024, RecommendedImageDefaults.LONGCAT_IMAGE_NEGATIVE_PROMPT, maxPromptTokens = 512)
    "sdcpp.ernie-image-turbo" -> sdcppProfile(profileId, fingerprint, LocalImageModelFamily.ERNIE_IMAGE, ImageModelVariant.ERNIE_IMAGE_TURBO, 8, 1.0, ImageSchedulerAlgorithm.FLOW_MATCH, 1024, supportsNegativePrompt = false, maxPromptTokens = 512)
    "sdcpp.ernie-image" -> sdcppProfile(profileId, fingerprint, LocalImageModelFamily.ERNIE_IMAGE, ImageModelVariant.ERNIE_IMAGE, 28, 5.0, ImageSchedulerAlgorithm.FLOW_MATCH, 1024, "", maxPromptTokens = 512)
    "sdcpp.hidream-o1-image" -> sdcppProfile(profileId, fingerprint, LocalImageModelFamily.HIDREAM_O1, ImageModelVariant.HIDREAM_O1, 50, 5.0, ImageSchedulerAlgorithm.FLOW_MATCH, 1024, "", maxPromptTokens = 512).let { base ->
        base.copy(capabilities = base.capabilities.copy(supportsVaeTiling = false))
    }
    "sdcpp.ovis-image-7b" -> sdcppProfile(profileId, fingerprint, LocalImageModelFamily.OVIS_IMAGE, ImageModelVariant.OVIS_IMAGE, 20, 5.0, ImageSchedulerAlgorithm.FLOW_MATCH, 1024, "", maxPromptTokens = 512)
    "sdcpp.chroma1-hd" -> sdcppProfile(profileId, fingerprint, LocalImageModelFamily.CHROMA, ImageModelVariant.CHROMA1_HD, 28, 4.0, ImageSchedulerAlgorithm.FLOW_MATCH, 1024, "", maxPromptTokens = 512)
    "sdcpp.chroma1-radiance" -> sdcppProfile(profileId, fingerprint, LocalImageModelFamily.CHROMA, ImageModelVariant.CHROMA1_RADIANCE, 28, 4.0, ImageSchedulerAlgorithm.FLOW_MATCH, 1024, "", maxPromptTokens = 512).let { base ->
        base.copy(capabilities = base.capabilities.copy(supportsVaeTiling = false))
    }
    "sdcpp.z-image-base" -> sdcppProfile(profileId, fingerprint, LocalImageModelFamily.Z_IMAGE, ImageModelVariant.Z_IMAGE_BASE, 30, 4.0, ImageSchedulerAlgorithm.FLOW_MATCH, 1024, "", maxPromptTokens = 512)
    "sdcpp.qwen-image-edit-2511" -> sdcppProfile(profileId, fingerprint, LocalImageModelFamily.QWEN_IMAGE, ImageModelVariant.QWEN_IMAGE_EDIT, 20, 2.5, ImageSchedulerAlgorithm.FLOW_MATCH, 1024, RecommendedImageDefaults.QWEN_IMAGE_2512_NEGATIVE_PROMPT, maxPromptTokens = 512)
    "sdcpp.flux1-schnell" -> sdcppProfile(profileId, fingerprint, LocalImageModelFamily.FLUX, ImageModelVariant.FLUX1_SCHNELL, 4, 1.0, ImageSchedulerAlgorithm.FLOW_MATCH, 1024, supportsNegativePrompt = false, maxPromptTokens = 512)
    "sdcpp.flux1-dev" -> sdcppProfile(profileId, fingerprint, LocalImageModelFamily.FLUX, ImageModelVariant.FLUX1_DEV, 20, 1.0, ImageSchedulerAlgorithm.FLOW_MATCH, 1024, supportsNegativePrompt = false, maxPromptTokens = 512)
    "sdcpp.flux1-krea-dev" -> sdcppProfile(profileId, fingerprint, LocalImageModelFamily.FLUX, ImageModelVariant.FLUX1_KREA, 28, 1.0, ImageSchedulerAlgorithm.FLOW_MATCH, 1024, supportsNegativePrompt = false, maxPromptTokens = 512)
    "sdcpp.flux1-kontext-dev" -> sdcppProfile(profileId, fingerprint, LocalImageModelFamily.FLUX, ImageModelVariant.FLUX1_KONTEXT, 20, 1.0, ImageSchedulerAlgorithm.FLOW_MATCH, 1024, supportsNegativePrompt = false, maxPromptTokens = 512)
    "sdcpp.sd35-medium" -> sdcppProfile(profileId, fingerprint, LocalImageModelFamily.SD3, ImageModelVariant.SD35_MEDIUM, 28, 4.5, ImageSchedulerAlgorithm.FLOW_MATCH, 1024, RecommendedImageDefaults.SDXL_NEGATIVE_PROMPT, maxPromptTokens = 512)
    "sdcpp.sd35-large-turbo" -> sdcppProfile(profileId, fingerprint, LocalImageModelFamily.SD3, ImageModelVariant.SD35_LARGE_TURBO, 4, 1.0, ImageSchedulerAlgorithm.FLOW_MATCH, 1024, supportsNegativePrompt = false, maxPromptTokens = 512)
    "sdcpp.anima-preview" -> animaCatalogProfile(profileId, fingerprint)
    else -> error("Unknown built-in image profile target: $profileId")
}
