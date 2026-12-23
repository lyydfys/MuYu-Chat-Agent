package com.muyuchat.mca

/** T2B22-T4: runtime-generic compatibility profile builder; moved verbatim from ImageExecutionProfileTemplates.kt. */

private val stableDiffusionCppSchedulers = setOf(
    ImageSchedulerAlgorithm.EULER,
    ImageSchedulerAlgorithm.EULER_A,
    ImageSchedulerAlgorithm.DDIM,
    ImageSchedulerAlgorithm.DPMPP_2M,
    ImageSchedulerAlgorithm.DPMPP_2M_SDE,
    ImageSchedulerAlgorithm.LCM,
    ImageSchedulerAlgorithm.FLOW_MATCH
)

internal fun genericProfile(
    runtime: LocalImageRuntime,
    family: LocalImageModelFamily,
    fingerprint: String,
    modelHints: String = ""
): ImageExecutionProfile {
    require(runtime != LocalImageRuntime.MEDIATEK_NEURON) {
        "MediaTek Anima profiles must be projected from the validated v3 bundle manifest."
    }
    if (runtime == LocalImageRuntime.STABLE_DIFFUSION_CPP && family == LocalImageModelFamily.ANIMA) {
        return animaSdcppProfile("generic.compat.sdcpp.anima", fingerprint).copy(
            provenance = ImageProfileProvenance(
                primarySource = ImageProfileSource.GENERIC_FALLBACK,
                sources = listOf(ImageProfileSource.GENERIC_FALLBACK)
            )
        )
    }
    val flowFamily = family in setOf(
        LocalImageModelFamily.Z_IMAGE,
        LocalImageModelFamily.QWEN_IMAGE,
        LocalImageModelFamily.GLM_IMAGE,
        LocalImageModelFamily.LONGCAT_IMAGE,
        LocalImageModelFamily.ERNIE_IMAGE,
        LocalImageModelFamily.HIDREAM_O1,
        LocalImageModelFamily.OVIS_IMAGE,
        LocalImageModelFamily.DREAMLITE,
        LocalImageModelFamily.FLUX,
        LocalImageModelFamily.CHROMA,
        LocalImageModelFamily.SD3
    )
    val hintsLower = modelHints.lowercase()
    val distilledEligible = !flowFamily && family != LocalImageModelFamily.SD_TURBO
    val isDmd2 = distilledEligible && "dmd2" in hintsLower
    val isHyper = distilledEligible && !isDmd2 && "hyper" in hintsLower
    val isLcm = distilledEligible && !isDmd2 && !isHyper && LCM_BUNDLE_HINT_REGEX.containsMatchIn(hintsLower)
    val isLightning = distilledEligible && !isDmd2 && !isHyper && !isLcm &&
        LIGHTNING_BUNDLE_HINT_REGEX.containsMatchIn(hintsLower)
    val isTurbo = distilledEligible && !isDmd2 && !isHyper && !isLcm && !isLightning &&
        TURBO_BUNDLE_HINT_REGEX.containsMatchIn(hintsLower)
    val size = if (family == LocalImageModelFamily.SDXL || flowFamily) 1024 else 512
    val conditionalOnly = family in setOf(
        LocalImageModelFamily.SD_TURBO,
        LocalImageModelFamily.Z_IMAGE,
        LocalImageModelFamily.FLUX
    ) || isDmd2 || isTurbo
    val genericSteps = when {
        family == LocalImageModelFamily.SD_TURBO || family == LocalImageModelFamily.FLUX -> 4
        family == LocalImageModelFamily.Z_IMAGE || family == LocalImageModelFamily.ERNIE_IMAGE -> 8
        family == LocalImageModelFamily.CHROMA || family == LocalImageModelFamily.SD3 -> 28
        family == LocalImageModelFamily.HIDREAM_O1 -> 50
        family == LocalImageModelFamily.QWEN_IMAGE -> 40
        isDmd2 || isLightning || isTurbo -> 4
        isLcm -> 6
        isHyper -> 8
        else -> 20
    }
    val genericCfg = when {
        family == LocalImageModelFamily.QWEN_IMAGE -> 2.5
        family == LocalImageModelFamily.CHROMA -> 4.0
        family == LocalImageModelFamily.SD3 -> 4.5
        family in setOf(
            LocalImageModelFamily.LONGCAT_IMAGE,
            LocalImageModelFamily.HIDREAM_O1,
            LocalImageModelFamily.OVIS_IMAGE,
            LocalImageModelFamily.ERNIE_IMAGE
        ) -> 5.0
        isDmd2 || isTurbo || conditionalOnly -> 1.0
        isLcm || isLightning -> 1.5
        isHyper -> 2.0
        else -> 7.0
    }
    val algorithm = when (runtime) {
        LocalImageRuntime.STABLE_DIFFUSION_CPP -> when {
            flowFamily -> ImageSchedulerAlgorithm.FLOW_MATCH
            isLcm -> ImageSchedulerAlgorithm.LCM
            else -> ImageSchedulerAlgorithm.EULER_A
        }
        LocalImageRuntime.QNN_HTP, LocalImageRuntime.MNN_DIFFUSION -> when {
            isLcm -> ImageSchedulerAlgorithm.LCM
            else -> ImageSchedulerAlgorithm.PNDM_PLMS
        }
        else -> ImageSchedulerAlgorithm.EULER
    }
    val graph = when (runtime) {
        LocalImageRuntime.QNN_HTP -> imageExecutionProfileQnnGraphContract(
            "text_encoder.bin",
            "unet.bin",
            "vae.bin",
            null,
            null,
            strategy = ImageWorkerStrategy.IN_PROCESS
        )
        LocalImageRuntime.MNN_DIFFUSION -> ImageGraphContract(
            textEncoder = ImageGraphArtifactContract("text_encoder.mnn"),
            unet = ImageGraphArtifactContract("unet.mnn"),
            vae = ImageGraphArtifactContract("vae_decoder.mnn"),
            workerStrategy = ImageWorkerStrategy.IN_PROCESS
        )
        else -> ImageGraphContract(workerStrategy = ImageWorkerStrategy.IN_PROCESS)
    }
    return imageExecutionProfileContract(
        profileId = "generic.compat.${runtime.name.lowercase()}.${family.name.lowercase()}",
        fingerprint = fingerprint,
        runtime = runtime,
        family = family,
        variant = when {
            isDmd2 -> ImageModelVariant.DMD2_ALT
            isHyper -> ImageModelVariant.HYPER
            else -> ImageModelVariant.GENERIC_COMPATIBLE
        },
        scheduler = imageExecutionProfileSchedulerContract(
            algorithm,
            if (algorithm == ImageSchedulerAlgorithm.FLOW_MATCH) {
                ImagePredictionType.FLOW
            } else {
                ImagePredictionType.EPSILON
            },
            genericSteps,
            1,
            100,
            skipPrk = algorithm == ImageSchedulerAlgorithm.PNDM_PLMS
        ),
        tokenizer = imageExecutionProfileClipTokenizerContract(
            if (runtime == LocalImageRuntime.STABLE_DIFFUSION_CPP) {
                ImageTokenizerBackend.SDCPP_NATIVE
            } else {
                ImageTokenizerBackend.MNN_MTOK
            },
            separateNegativePrompt = !conditionalOnly,
            supportsTextualInversion = runtime == LocalImageRuntime.STABLE_DIFFUSION_CPP &&
                family.imageExecutionProfileFamilySupportsTextualInversion()
        ),
        conditioning = imageExecutionProfileConditioningContract(
            ImageEmbeddingDiskDataType.RUNTIME_NATIVE,
            ImageEmbeddingConversionStrategy.RUNTIME_NATIVE,
            1,
            separateNegativePrompt = !conditionalOnly
        ),
        vae = imageExecutionProfileVaeContract(ImageVaeScalingLocation.RUNTIME_NATIVE, 1.0, size),
        graph = graph,
        defaults = imageExecutionProfileDefaults(
            size,
            genericSteps,
            genericCfg,
            useCfg = !conditionalOnly
        ),
        capabilities = if (runtime == LocalImageRuntime.STABLE_DIFFUSION_CPP) {
            imageExecutionProfileStableDiffusionCapabilities(
                if (flowFamily) {
                    setOf(ImageSchedulerAlgorithm.FLOW_MATCH)
                } else {
                    stableDiffusionCppSchedulers
                },
                family = family,
                supportsNegativePrompt = !conditionalOnly
            )
        } else {
            imageExecutionProfileCapabilities(
                size,
                ImageSchedulerAlgorithm.entries.toSet(),
                supportsPromptWeighting = false,
                supportsNegativePrompt = !conditionalOnly
            )
        }
    ).copy(
        provenance = ImageProfileProvenance(
            primarySource = ImageProfileSource.GENERIC_FALLBACK,
            sources = listOf(ImageProfileSource.GENERIC_FALLBACK)
        )
    )
}
