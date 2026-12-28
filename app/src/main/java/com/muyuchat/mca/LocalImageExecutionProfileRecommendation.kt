package com.muyuchat.mca

import java.io.File
import org.json.JSONObject

/**
 * Collects package identity without consulting hardware. Exact catalog
 * matching may select a richer execution profile; unknown evidence remains a
 * normal generic-compatible import.
 */
internal fun localImageRecommendationEvidence(
    model: LocalImageModelRecord,
    bundleRoot: File?,
    manifestJson: JSONObject?
): ImageRecommendationEvidence {
    val manifestEvidence = manifestJson?.let(::localImageManifestRecommendationEvidence)
        ?: ImageRecommendationEvidence()
    val modelArtifactPaths = buildList {
        add(model.displayName)
        add(model.fileName)
        add(model.path)
        model.bundleRoot?.takeIf(String::isNotBlank)?.let(::add)
        bundleRoot?.absolutePath?.takeIf(String::isNotBlank)?.let(::add)
    }
    return ImageRecommendationEvidence(
        aliases = (listOf(model.id) + manifestEvidence.aliases).distinct(),
        sourceRepositories = (
            listOf(model.source).filter(String::isNotBlank) +
                manifestEvidence.sourceRepositories
            ).distinct(),
        artifactPaths = (modelArtifactPaths + manifestEvidence.artifactPaths).distinct()
    )
}

internal fun localImageManifestRecommendationEvidence(
    manifestJson: JSONObject
): ImageRecommendationEvidence {
    val aliases = buildList {
        manifestJson.optString("recommendationId").takeIf(String::isNotBlank)?.let(::add)
        manifestJson.optString("id").takeIf(String::isNotBlank)?.let(::add)
    }
    val sourceRepositories = buildList {
        manifestJson.optString("sourceRepo").takeIf(String::isNotBlank)?.let(::add)
        val components = manifestJson.optJSONArray("components")
        if (components != null) {
            for (index in 0 until components.length()) {
                val component = components.optJSONObject(index) ?: continue
                val role = component.optString("role").trim().uppercase()
                if (role in PRIMARY_IMAGE_COMPONENT_ROLES) {
                    component.optString("sourceRepo").takeIf(String::isNotBlank)?.let(::add)
                }
            }
        }
    }
    val artifactPaths = buildList {
        listOf("title", "recommendedFileName", "primary", "primaryFile").forEach { field ->
            manifestJson.optString(field).takeIf(String::isNotBlank)?.let(::add)
        }
        val components = manifestJson.optJSONArray("components")
        if (components != null) {
            for (index in 0 until components.length()) {
                val component = components.optJSONObject(index) ?: continue
                listOf("path", "fileName", "sourcePath").forEach { field ->
                    component.optString(field).takeIf(String::isNotBlank)?.let(::add)
                }
            }
        }
    }
    return ImageRecommendationEvidence(
        aliases = aliases.distinct(),
        sourceRepositories = sourceRepositories.distinct(),
        artifactPaths = artifactPaths.distinct()
    )
}

private val PRIMARY_IMAGE_COMPONENT_ROLES = setOf("DIFFUSION", "MODEL", "UNET", "TRANSFORMER")
internal val LCM_BUNDLE_HINT_REGEX = Regex("""(^|[^a-z0-9])lcm([^a-z0-9]|$)""")
internal val TURBO_BUNDLE_HINT_REGEX = Regex("""(^|[^a-z0-9])turbo([^a-z0-9]|$)""")
internal val LIGHTNING_BUNDLE_HINT_REGEX = Regex("""(^|[^a-z0-9])lightning([^a-z0-9]|$)""")

internal fun inferLocalImageFamilyFromBundleTopology(
    bundleRoot: File,
    fallbackName: String
): LocalImageModelFamily {
    val nameHint = LocalImageModelFamily.infer(fallbackName)
    if (!bundleRoot.isDirectory) return nameHint
    val fileNames = runCatching {
        bundleRoot.walkTopDown()
            .maxDepth(3)
            .filter(File::isFile)
            .map { file -> file.relativeTo(bundleRoot).invariantSeparatorsPath.lowercase() }
            .toList()
    }.getOrDefault(emptyList())
    fun hasFile(name: String): Boolean = fileNames.any { it == name || it.endsWith("/$name") }
    return when {
        (hasFile("unet_part1.bin") && hasFile("unet_part2.bin")) && (hasFile("anima") || hasFile("clip.bin")) ->
            LocalImageModelFamily.ANIMA
        hasFile("clip.mnn") && (hasFile("clip_2.mnn") || hasFile("token_emb_2.bin") || hasFile("pos_emb_2.bin")) ->
            LocalImageModelFamily.SDXL
        hasFile("transformer.mnn") && (hasFile("llm/meta_queries.mnn") || hasFile("meta_queries.mnn")) ->
            LocalImageModelFamily.SANA
        hasFile("dit.mnn") && hasFile("txt_in.mnn") ->
            LocalImageModelFamily.QWEN_IMAGE
        hasFile("clip_v2.mnn") && hasFile("token_emb.bin") ->
            if (nameHint == LocalImageModelFamily.SD21) LocalImageModelFamily.SD21 else LocalImageModelFamily.SD15
        else -> nameHint
    }
}

internal fun discoverLocalImageExecutionCapabilities(
    root: File,
    runtime: LocalImageRuntime,
    family: LocalImageModelFamily,
    nameHints: String = ""
): ImageCapabilityDiscovery? {
    if (runtime != LocalImageRuntime.QNN_HTP && runtime != LocalImageRuntime.MNN_DIFFUSION) return null
    val artifactSet = root.selectImageCapabilityArtifactSet(runtime, family) ?: return null
    val artifactDirectory = artifactSet.directory
    val tokenizerJson = artifactDirectory.findDirectExecutionArtifact("tokenizer.json")
    val tokenEmbedding = artifactDirectory.findDirectExecutionArtifact("token_emb.bin")
    val clip2 = artifactDirectory.findDirectExecutionArtifact("clip_2.mnn")
    val tokenEmbedding2 = artifactDirectory.findDirectExecutionArtifact("token_emb_2.bin")
    val isAnimaQnn = runtime == LocalImageRuntime.QNN_HTP && isQnnSplitDitAnimaDirectory(artifactDirectory)
    val textEncoder = artifactDirectory.findDirectExecutionArtifact(*artifactSet.textEncoderNames)
        ?: if (isAnimaQnn) artifactDirectory.findDirectExecutionArtifact("clip.bin") else null
    val unet = artifactDirectory.findDirectExecutionArtifact("unet.bin", "unet.mnn")
        ?: if (isAnimaQnn) artifactDirectory.findDirectExecutionArtifact("unet_part1.bin") else null
    val vae = artifactDirectory.findDirectExecutionArtifact(
        "vae.bin",
        "vae_decoder.bin",
        "vae_decoder.mnn",
        "vae.mnn"
    )
    val vaeEncoder = artifactDirectory.findDirectExecutionArtifact(
        "vae_encoder.bin",
        "vae_encoder.mnn"
    )
    if (tokenizerJson == null && textEncoder == null && unet == null && vae == null) return null
    val textEncoderName = textEncoder?.name?.lowercase()
    val isSingleClipMnn = textEncoderName == "clip_v2.mnn" ||
        (textEncoderName == "clip.mnn" && clip2 == null && tokenEmbedding2 == null)
    val discoveredFamily = when {
        isAnimaQnn -> LocalImageModelFamily.ANIMA
        clip2 != null && tokenEmbedding2 != null -> LocalImageModelFamily.SDXL
        isSingleClipMnn ->
            if (family == LocalImageModelFamily.SD21) LocalImageModelFamily.SD21 else LocalImageModelFamily.SD15
        family != LocalImageModelFamily.CUSTOM -> family
        else -> inferLocalImageFamilyFromBundleTopology(root, "$nameHints/${root.name}")
            .takeUnless { it == LocalImageModelFamily.CUSTOM }
            ?: LocalImageModelFamily.SD15
    }
    val bundleConfig = readCommunityBundleConfigDefaults(root, artifactDirectory)
    val patchInventory = if (runtime == LocalImageRuntime.QNN_HTP) {
        scanCommunityQnnPatchInventory(root, artifactDirectory, discoveredFamily)
    } else {
        CommunityQnnPatchInventory()
    }
    val bundleHints = "${root.name}/${artifactDirectory.name}/$nameHints".lowercase()
    val isDmd2 = "dmd2" in bundleHints
    val isHyper = !isDmd2 && "hyper" in bundleHints
    val isLcm = !isDmd2 && !isHyper && LCM_BUNDLE_HINT_REGEX.containsMatchIn(bundleHints)
    val isLightning = !isDmd2 && !isHyper && !isLcm && LIGHTNING_BUNDLE_HINT_REGEX.containsMatchIn(bundleHints)
    val isTurbo = !isDmd2 && !isHyper && !isLcm && !isLightning && TURBO_BUNDLE_HINT_REGEX.containsMatchIn(bundleHints)
    val discoveredVariant = when {
        isDmd2 -> ImageModelVariant.DMD2_ALT
        isHyper -> ImageModelVariant.HYPER
        discoveredFamily == LocalImageModelFamily.SDXL -> ImageModelVariant.SDXL_BASE
        else -> ImageModelVariant.STANDARD
    }
    val heuristicDefaultSteps = when {
        isDmd2 || isLightning || isTurbo -> 4
        isLcm -> 6
        isHyper -> 8
        isAnimaQnn -> 20
        discoveredFamily == LocalImageModelFamily.SDXL -> 30
        else -> 20
    }
    val heuristicDefaultCfg = when {
        isDmd2 || isTurbo -> 1.0
        isLcm || isLightning -> 1.5
        isHyper -> 2.0
        isAnimaQnn -> 4.5
        else -> 7.0
    }
    val defaultSteps = bundleConfig?.defaultSteps ?: heuristicDefaultSteps
    val defaultCfg = bundleConfig?.defaultCfg ?: heuristicDefaultCfg
    val useCfg = if (bundleConfig?.defaultCfg != null) defaultCfg > 1.0 else !(isDmd2 || isTurbo)
    val supportsNegativePrompt = useCfg || !(isDmd2 || isTurbo)
    val minSteps = if (isDmd2 || isHyper || isLcm || isLightning || isTurbo || defaultSteps < 10) 1 else 10
    val isSdxl = discoveredFamily == LocalImageModelFamily.SDXL
    val maxLength = when {
        isAnimaQnn -> 512
        isSdxl -> patchInventory.maxSupportedTokens
        else -> 77
    }
    val padId = if (isSdxl) 0 else 49_407
    val supportsTextualInversion = runtime == LocalImageRuntime.QNN_HTP &&
        tokenizerJson != null &&
        tokenEmbedding != null &&
        textEncoderName in setOf("clip.mnn", "clip_v2.mnn")
    val tokenizer = ImageTokenizerContract(
        backend = if (tokenizerJson != null) ImageTokenizerBackend.TOKENIZERS_CPP else ImageTokenizerBackend.MNN_MTOK,
        assets = tokenizerJson?.let { file ->
            listOf(ImageProfileAsset(file.relativeTo(root).invariantSeparatorsPath, file.sha256ForProfile()))
        }.orEmpty(),
        bosId = 49_406,
        eosId = 49_407,
        padId = padId,
        maxLength = maxLength,
        clip1PadRule = ImageClipPadRule.EOS,
        clip2PadRule = if (isSdxl) ImageClipPadRule.ZERO else null,
        supportsPromptWeighting = tokenizerJson != null,
        supportsTextualInversion = supportsTextualInversion,
        separateNegativePrompt = supportsNegativePrompt
    )
    val width = when (discoveredFamily) {
        LocalImageModelFamily.SD21 -> 1_024
        LocalImageModelFamily.SDXL -> 2_048
        else -> 768
    }
    val qnnGraphInternalVae = runtime == LocalImageRuntime.QNN_HTP &&
        textEncoderName == "text_encoder.bin" &&
        vae?.name.equals("vae.bin", ignoreCase = true)
    val mnnGraphInternalConditioning = runtime == LocalImageRuntime.MNN_DIFFUSION &&
        textEncoderName == "text_encoder.mnn"
    val tokenTableDataType = when (tokenEmbedding?.length()) {
        75_890_688L -> ImageEmbeddingDiskDataType.FP16
        151_781_376L -> ImageEmbeddingDiskDataType.FP32
        else -> null
    }
    val conditioningDataType = if (runtime == LocalImageRuntime.MNN_DIFFUSION) {
        resolveMnnConditioningDiskDataType(
            graphInternal = mnnGraphInternalConditioning,
            tokenEmbeddingByteSize = tokenEmbedding?.length()
        )
    } else {
        tokenTableDataType ?: if (qnnGraphInternalVae) {
            ImageEmbeddingDiskDataType.GRAPH_INTERNAL
        } else {
            ImageEmbeddingDiskDataType.RUNTIME_NATIVE
        }
    }
    val conditioningConversion = when (conditioningDataType) {
        ImageEmbeddingDiskDataType.FP16 -> ImageEmbeddingConversionStrategy.NONE
        ImageEmbeddingDiskDataType.FP32 -> ImageEmbeddingConversionStrategy.FP32_TO_FP16_STREAMING
        ImageEmbeddingDiskDataType.GRAPH_INTERNAL -> ImageEmbeddingConversionStrategy.GRAPH_EXECUTION
        else -> ImageEmbeddingConversionStrategy.RUNTIME_NATIVE
    }
    val workerStrategy = when {
        isAnimaQnn && textEncoderName == "clip.bin" -> ImageWorkerStrategy.SHARED_TEXT_UNET_VAE
        isAnimaQnn -> ImageWorkerStrategy.SHARED_UNET_VAE
        runtime == LocalImageRuntime.QNN_HTP &&
            isSdxl &&
            textEncoderName == "clip.mnn" -> ImageWorkerStrategy.SPLIT_UNET_VAE
        runtime == LocalImageRuntime.QNN_HTP &&
            isSingleClipMnn -> ImageWorkerStrategy.SHARED_UNET_VAE
        qnnGraphInternalVae -> ImageWorkerStrategy.SHARED_TEXT_UNET_VAE
        else -> ImageWorkerStrategy.IN_PROCESS
    }
    val sidecarFiles = buildList {
        listOf(
            "clip_2.mnn",
            "clip_2.mnn.weight",
            "clip_v2.mnn.weight",
            "clip.mnn.weight",
            "unet_part2.bin",
            "tokenizer.json",
            "token_emb.bin",
            "token_emb_2.bin",
            "pos_emb.bin",
            "pos_emb_2.bin",
            "config.json",
            "model_info.json",
            "model_config.json"
        ).forEach { fileName ->
            artifactDirectory.findDirectExecutionArtifact(fileName)
                ?.relativeTo(root)
                ?.invariantSeparatorsPath
                ?.let(::add)
        }
        patchInventory.resolutionPatches.values.forEach(::add)
        patchInventory.tokenChunkPatches.values.forEach(::add)
    }.distinct()
    val imageSize = if (isSdxl || isAnimaQnn) 1_024 else 512
    val defaultAlgorithm = when {
        isAnimaQnn -> ImageSchedulerAlgorithm.FLOW_MATCH
        bundleConfig?.defaultScheduler != null -> bundleConfig.defaultScheduler
        isLcm -> ImageSchedulerAlgorithm.LCM
        qnnGraphInternalVae -> ImageSchedulerAlgorithm.PNDM_PLMS
        isSdxl -> ImageSchedulerAlgorithm.EULER
        else -> ImageSchedulerAlgorithm.DPMPP_2M
    }
    val scheduler = when {
        isAnimaQnn -> imageExecutionProfileSchedulerContract(
            algorithm = ImageSchedulerAlgorithm.FLOW_MATCH,
            prediction = ImagePredictionType.FLOW,
            defaultSteps = defaultSteps,
            minSteps = minSteps,
            maxSteps = 50,
            timestepSpacing = ImageTimestepSpacing.LINSPACE,
            scaleModelInput = false,
            order = 1
        )
        defaultAlgorithm == ImageSchedulerAlgorithm.EULER ||
            defaultAlgorithm == ImageSchedulerAlgorithm.EULER_A ->
            imageExecutionProfileSchedulerContract(
                algorithm = defaultAlgorithm,
                prediction = ImagePredictionType.EPSILON,
                defaultSteps = defaultSteps,
                minSteps = minSteps,
                maxSteps = 50,
                timestepSpacing = if (isDmd2) ImageTimestepSpacing.LINSPACE else ImageTimestepSpacing.TRAILING,
                scaleModelInput = true,
                order = 1
            ).copy(useKarrasSigmas = bundleConfig?.useKarrasSigmas == true)
        defaultAlgorithm == ImageSchedulerAlgorithm.LCM ->
            imageExecutionProfileSchedulerContract(
                algorithm = ImageSchedulerAlgorithm.LCM,
                prediction = ImagePredictionType.EPSILON,
                defaultSteps = defaultSteps,
                minSteps = 1,
                maxSteps = 50,
                timestepSpacing = ImageTimestepSpacing.LEADING,
                scaleModelInput = false,
                order = 1
            )
        else -> imageExecutionProfileSchedulerContract(
            algorithm = defaultAlgorithm,
            prediction = ImagePredictionType.EPSILON,
            defaultSteps = defaultSteps,
            minSteps = minSteps,
            maxSteps = 50,
            timestepSpacing = ImageTimestepSpacing.LEADING,
            order = if (defaultAlgorithm == ImageSchedulerAlgorithm.DPMPP_2M ||
                defaultAlgorithm == ImageSchedulerAlgorithm.DPMPP_2M_SDE
            ) 2 else 1
        ).copy(useKarrasSigmas = bundleConfig?.useKarrasSigmas == true)
    }
    val supportedSchedulers = when {
        isAnimaQnn -> setOf(ImageSchedulerAlgorithm.FLOW_MATCH, ImageSchedulerAlgorithm.EULER)
        isSdxl -> setOf(
            ImageSchedulerAlgorithm.EULER,
            ImageSchedulerAlgorithm.EULER_A,
            ImageSchedulerAlgorithm.DPMPP_2M,
            ImageSchedulerAlgorithm.DPMPP_2M_SDE,
            ImageSchedulerAlgorithm.LCM
        )
        else -> setOf(
            ImageSchedulerAlgorithm.DPMPP_2M,
            ImageSchedulerAlgorithm.DPMPP_2M_SDE,
            ImageSchedulerAlgorithm.EULER,
            ImageSchedulerAlgorithm.EULER_A,
            ImageSchedulerAlgorithm.DDIM,
            ImageSchedulerAlgorithm.LCM,
            ImageSchedulerAlgorithm.PNDM_PLMS
        )
    }
    val supportsLivePreview = runtime == LocalImageRuntime.QNN_HTP &&
        workerStrategy in setOf(
            ImageWorkerStrategy.SHARED_UNET_VAE,
            ImageWorkerStrategy.SHARED_TEXT_UNET_VAE
        )
    val supportsUltraFix = runtime == LocalImageRuntime.QNN_HTP && vaeEncoder != null && !isAnimaQnn
    val supportsAspectPadInpaint = runtime == LocalImageRuntime.QNN_HTP &&
        (isSdxl || isAnimaQnn) &&
        vaeEncoder != null
    val patchedDims = patchInventory.supportedPatchedDimensions
    val minWidth = when {
        supportsAspectPadInpaint -> 512
        patchedDims.isNotEmpty() -> minOf(imageSize, patchedDims.minOf { it.first })
        else -> imageSize
    }
    val maxWidth = when {
        supportsAspectPadInpaint -> imageSize
        patchedDims.isNotEmpty() -> maxOf(imageSize, patchedDims.maxOf { it.first })
        else -> imageSize
    }
    val minHeight = when {
        supportsAspectPadInpaint -> 512
        patchedDims.isNotEmpty() -> minOf(imageSize, patchedDims.minOf { it.second })
        else -> imageSize
    }
    val maxHeight = when {
        supportsAspectPadInpaint -> imageSize
        patchedDims.isNotEmpty() -> maxOf(imageSize, patchedDims.maxOf { it.second })
        else -> imageSize
    }
    val capabilities = imageExecutionProfileCapabilities(
        size = imageSize,
        schedulers = supportedSchedulers,
        supportsPromptWeighting = tokenizer.supportsPromptWeighting,
        supportsTextualInversion = supportsTextualInversion,
        supportsNegativePrompt = supportsNegativePrompt,
        supportsLivePreview = supportsLivePreview
    ).copy(
        minWidth = minWidth,
        maxWidth = maxWidth,
        minHeight = minHeight,
        maxHeight = maxHeight,
        widthMultiple = 64,
        heightMultiple = 64,
        supportsUltraFix = supportsUltraFix,
        ultraFixMinWidth = if (supportsUltraFix) imageSize else 0,
        ultraFixMaxWidth = if (supportsUltraFix) 2_048 else 0,
        ultraFixMinHeight = if (supportsUltraFix) imageSize else 0,
        ultraFixMaxHeight = if (supportsUltraFix) 2_048 else 0,
        ultraFixWidthMultiple = if (supportsUltraFix) 64 else 0,
        ultraFixHeightMultiple = if (supportsUltraFix) 64 else 0,
        ultraFixRequiredTileSize = if (supportsUltraFix) imageSize else 0
    )
    return ImageCapabilityDiscovery(
        family = discoveredFamily,
        variant = discoveredVariant,
        tokenizer = tokenizer,
        conditioning = ImageConditioningContract(
            diskDataType = conditioningDataType,
            exactByteSize = tokenEmbedding?.length()?.takeIf {
                conditioningDataType == ImageEmbeddingDiskDataType.FP16 ||
                    conditioningDataType == ImageEmbeddingDiskDataType.FP32
            },
            textEncoderInputShape = listOf(1, maxLength),
            textEncoderOutputShapes = if (isSdxl) {
                listOf(listOf(1, maxLength, 768), listOf(1, maxLength, 1_280))
            } else {
                listOf(listOf(1, maxLength, width))
            },
            conversionStrategy = conditioningConversion,
            dualEncoder = isSdxl,
            pooledOutput = isSdxl,
            concatenationOrder = when {
                isSdxl -> listOf("clip1_hidden", "clip2_hidden", "clip2_pooled")
                supportsNegativePrompt -> listOf("negative", "positive")
                else -> listOf("positive")
            }
        ),
        scheduler = scheduler,
        latent = ImageLatentContract(
            channels = if (isAnimaQnn) 16 else 4,
            downsampleFactor = 8,
            schedulerLayout = ImageTensorLayout.NCHW,
            graphLayout = ImageTensorLayout.NCHW,
            initialShape = listOf(1, if (isAnimaQnn) 16 else 4, imageSize / 8, imageSize / 8)
        ),
        vae = ImageVaeContract(
            scalingLocation = if (qnnGraphInternalVae || isAnimaQnn) {
                ImageVaeScalingLocation.GRAPH_INTERNAL
            } else {
                ImageVaeScalingLocation.HOST_BEFORE_GRAPH
            },
            scalingFactor = if (isAnimaQnn) 1.0 else if (isSdxl) 0.13025 else 0.18215,
            inputShape = listOf(1, if (isAnimaQnn) 16 else 4, imageSize / 8, imageSize / 8),
            outputShape = listOf(1, 3, imageSize, imageSize),
            inputLayout = ImageTensorLayout.NCHW,
            outputLayout = ImageTensorLayout.NCHW,
            outputRange = ImagePixelRange.NEGATIVE_ONE_TO_ONE,
            channelOrder = ImageChannelOrder.RGB
        ),
        graph = ImageGraphContract(
            textEncoder = textEncoder?.toGraphArtifact(root),
            unet = unet?.toGraphArtifact(root),
            vae = vae?.toGraphArtifact(root),
            vaeEncoder = vaeEncoder?.toGraphArtifact(root),
            schedulerSidecar = File(artifactDirectory, "scheduler/scheduler_config.json")
                .takeIf(File::isFile)
                ?.relativeTo(root)
                ?.invariantSeparatorsPath,
            tokenizerSidecar = File(artifactDirectory, "tokenizer/tokenizer_config.json")
                .takeIf(File::isFile)
                ?.relativeTo(root)
                ?.invariantSeparatorsPath,
            configSidecars = sidecarFiles,
            workerStrategy = workerStrategy
        ),
        defaults = imageExecutionProfileDefaults(
            size = imageSize,
            steps = defaultSteps,
            cfg = defaultCfg,
            useCfg = useCfg,
            defaultNegativePrompt = bundleConfig?.defaultNegativePrompt
        ),
        capabilities = capabilities
    )
}

private data class ImageCapabilityArtifactSet(
    val directory: File,
    val textEncoderNames: Array<out String>
)

/**
 * Capability discovery must describe one physical graph bundle. Walking the root independently
 * for every component can splice unrelated or partially extracted directories into a profile
 * that no native process could load.
 */
private fun File.selectImageCapabilityArtifactSet(
    runtime: LocalImageRuntime,
    family: LocalImageModelFamily
): ImageCapabilityArtifactSet? {
    val animaQnnBundle = if (runtime == LocalImageRuntime.QNN_HTP &&
        family in setOf(LocalImageModelFamily.ANIMA, LocalImageModelFamily.CUSTOM)
    ) {
        findCompleteExecutionArtifactDirectory(
            requiredNames = arrayOf("unet_part1.bin", "unet_part2.bin"),
            additionalRequirement = { directory -> isQnnSplitDitAnimaDirectory(directory) }
        )?.let { directory ->
            ImageCapabilityArtifactSet(directory, arrayOf("clip.bin"))
        }
    } else {
        null
    }
    if (animaQnnBundle != null) return animaQnnBundle

    val sdxlClipBundle = if (runtime == LocalImageRuntime.QNN_HTP &&
        family !in setOf(LocalImageModelFamily.SD15, LocalImageModelFamily.SD21)
    ) {
        findCompleteExecutionArtifactDirectory(
            requiredNames = arrayOf(
                "clip.mnn",
                "clip_2.mnn",
                "clip_2.mnn.weight",
                "tokenizer.json",
                "token_emb.bin",
                "token_emb_2.bin",
                "pos_emb.bin",
                "pos_emb_2.bin"
            ),
            additionalRequirement = { directory ->
                directory.hasCompleteDirectDiffusionGraph(runtime)
            }
        )?.let { directory ->
            ImageCapabilityArtifactSet(directory, arrayOf("clip.mnn"))
        }
    } else {
        null
    }
    if (sdxlClipBundle != null) return sdxlClipBundle

    val singleClipBundle = if (family in setOf(
            LocalImageModelFamily.SD15,
            LocalImageModelFamily.SD21,
            LocalImageModelFamily.CUSTOM
        )
    ) {
        findCompleteExecutionArtifactDirectory(
            requiredNames = arrayOf(
                "clip_v2.mnn",
                "tokenizer.json",
                "token_emb.bin",
                "pos_emb.bin"
            ),
            additionalRequirement = { directory ->
                directory.hasCompleteDirectDiffusionGraph(runtime)
            }
        )?.let { directory ->
            ImageCapabilityArtifactSet(directory, arrayOf("clip_v2.mnn"))
        } ?: findCompleteExecutionArtifactDirectory(
            requiredNames = arrayOf(
                "clip.mnn",
                "tokenizer.json",
                "token_emb.bin",
                "pos_emb.bin"
            ),
            additionalRequirement = { directory ->
                directory.findDirectExecutionArtifact("clip_2.mnn") == null &&
                    directory.hasCompleteDirectDiffusionGraph(runtime)
            }
        )?.let { directory ->
            ImageCapabilityArtifactSet(directory, arrayOf("clip.mnn"))
        }
    } else {
        null
    }
    if (singleClipBundle != null) return singleClipBundle

    val fallbackTextEncoderNames = if (runtime == LocalImageRuntime.QNN_HTP) {
        arrayOf("text_encoder.bin", "text_encoder.mnn")
    } else {
        arrayOf("text_encoder.mnn", "text_encoder.bin")
    }
    findExecutionArtifact(*fallbackTextEncoderNames)?.parentFile?.let { directory ->
        return ImageCapabilityArtifactSet(directory, fallbackTextEncoderNames)
    }
    val graphAnchor = findExecutionArtifact("unet.bin", "unet.mnn", "vae.bin", "vae_decoder.bin", "vae_decoder.mnn")
        ?: return null
    val graphDirectory = graphAnchor.parentFile ?: return null
    return ImageCapabilityArtifactSet(graphDirectory, fallbackTextEncoderNames)
}

private fun File.findCompleteExecutionArtifactDirectory(
    requiredNames: Array<out String>,
    additionalRequirement: (File) -> Boolean
): File? {
    val anchorName = requiredNames.first().lowercase()
    return walkTopDown()
        .filter { file -> file.isFile && file.name.lowercase() == anchorName }
        .mapNotNull(File::getParentFile)
        .distinctBy { directory -> runCatching { directory.canonicalPath }.getOrElse { directory.absolutePath } }
        .sortedBy { directory -> runCatching { directory.relativeTo(this).invariantSeparatorsPath }.getOrElse { directory.path } }
        .firstOrNull { directory ->
            requiredNames.all { name -> directory.findDirectExecutionArtifact(name) != null } &&
                additionalRequirement(directory)
        }
}

private fun File.hasCompleteDirectDiffusionGraph(runtime: LocalImageRuntime): Boolean =
    when (runtime) {
        LocalImageRuntime.QNN_HTP ->
            findDirectExecutionArtifact("unet.bin") != null &&
                findDirectExecutionArtifact("vae_decoder.bin", "vae.bin") != null
        LocalImageRuntime.MNN_DIFFUSION ->
            findDirectExecutionArtifact("unet.mnn") != null &&
                findDirectExecutionArtifact("vae_decoder.mnn", "vae.mnn") != null
        else -> false
    }

private fun File.findDirectExecutionArtifact(vararg names: String): File? {
    val expected = names.map(String::lowercase)
    val filesByName = listFiles()
        ?.asSequence()
        ?.filter(File::isFile)
        ?.associateBy { file -> file.name.lowercase() }
        .orEmpty()
    return expected.firstNotNullOfOrNull(filesByName::get)
}

private fun File.toGraphArtifact(root: File): ImageGraphArtifactContract =
    ImageGraphArtifactContract(relativeTo(root).invariantSeparatorsPath)

private fun File.findExecutionArtifact(vararg names: String): File? {
    // Directory enumeration order varies by filesystem. Prefer the requested graph
    // (UNet before a standalone decoder), then a stable path for equal names.
    val priority = names.map(String::lowercase).withIndex().associate { it.value to it.index }
    return walkTopDown()
        .filter { it.isFile && it.name.lowercase() in priority }
        .minWithOrNull(compareBy<File> { priority.getValue(it.name.lowercase()) }
            .thenBy { it.relativeTo(this).invariantSeparatorsPath })
}
