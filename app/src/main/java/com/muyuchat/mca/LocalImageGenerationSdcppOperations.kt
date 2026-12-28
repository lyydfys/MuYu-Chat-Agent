package com.muyuchat.mca

import android.content.Context
import com.muyuchat.core.sdnative.NativeStableDiffusionBridge
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject

internal suspend fun CoroutineScope.runStableDiffusionCppGeneration(
    port: LocalImageGenerationPort,
    model: LocalImageModelRecord,
    prompt: String,
    options: LocalImageGenerationOptions,
    appContext: Context,
    onProgress: (LocalImageProgress) -> Unit,
    bridgeRef: () -> NativeStableDiffusionBridge,
    textualInversionStoreRef: () -> TextualInversionStore,
    cancellationRequested: AtomicBoolean,
    textualInversionLeaseCell: LocalImageTextualInversionLeaseCell
): LocalImageResult {
    val bridge by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { bridgeRef() }
    val textualInversionStore by lazy(LazyThreadSafetyMode.NONE) { textualInversionStoreRef() }
    var textualInversionLease: TextualInversionSelectionLease? by textualInversionLeaseCell
    val sdcppBody: suspend () -> LocalImageResult = withContext@ {
        require(NativeStableDiffusionBridge.isAvailable) {
            val reason = NativeStableDiffusionBridge.loadError?.message.orEmpty()
            "stable-diffusion.cpp 本地后端加载失败${if (reason.isBlank()) "" else "：$reason"}"
        }
        model.localImageStructuralReadinessMessage()?.let { message -> error(message) }
        val componentSelection = resolveStableDiffusionComponentSelection(model)
        val effectiveFamily = componentSelection.family
        val bundleRoot = File(componentSelection.bundleRoot).takeIf(File::isDirectory)
            ?: error("stable-diffusion.cpp requires a complete model bundle directory.")
        val convRotCompanion = File(bundleRoot, "dit-convrot.safetensors").takeIf(File::isFile)
        val selectedWeightSpec = options.qwenWeightVariant?.let { variantId ->
            QwenImage21WeightCatalog.findById(variantId)
                ?: error("不支持的 Qwen-Image-2.1 权重版本：$variantId")
        }
        val selectedPrimaryPath = when {
            selectedWeightSpec != null -> {
                QwenImage21WeightCatalog.resolveInstalledWeightFile(bundleRoot, selectedWeightSpec)
                    ?.canonicalPath
                    ?: error("尚未下载「${selectedWeightSpec.label}」权重，请先在生图面板下载该单文件权重。")
            }
            options.isConvRot == true && convRotCompanion != null -> convRotCompanion.canonicalPath
            else -> componentSelection.primaryPath
        }
        val effectiveComponentSelection = if (selectedPrimaryPath != componentSelection.primaryPath) {
            componentSelection.copy(primaryPath = selectedPrimaryPath)
        } else {
            componentSelection
        }
        val fallbackSeed = (System.currentTimeMillis() and Int.MAX_VALUE.toLong()).toInt()
        val manifestSupportsNegativePrompt = componentSelection.manifestPath
            ?.let(::File)
            ?.takeIf(File::isFile)
            ?.let { file ->
                runCatching {
                    JSONObject(file.readText(Charsets.UTF_8))
                        .optJSONObject("executionProfile")
                        ?.optJSONObject("capabilities")
                        ?.optBoolean("supportsNegativePrompt", true)
                }.getOrNull()
            } ?: true
        val weightAdjustedOptions = if (selectedWeightSpec != null) {
            val defaultUseCfg = selectedWeightSpec.defaultCfgScale > 1.0 + 1.0e-9
            options.copy(
                steps = options.steps ?: selectedWeightSpec.defaultSteps,
                cfgScale = options.cfgScale ?: selectedWeightSpec.defaultCfgScale,
                useCfg = options.useCfg ?: defaultUseCfg,
                isConvRot = selectedWeightSpec.isConvRot,
                negativePrompt = if (selectedWeightSpec.supportsNegativePrompt && manifestSupportsNegativePrompt) {
                    options.negativePrompt
                } else {
                    ""
                }
            )
        } else {
            options
        }
        var effectiveOptions = weightAdjustedOptions.copy(seed = weightAdjustedOptions.seed ?: fallbackSeed)
            .normalizedForPromptExecutionProfile(LocalImageRuntime.STABLE_DIFFUSION_CPP)
        var profileResolution = resolveLocalImageExecutionProfile(
            model = model,
            options = effectiveOptions,
            bundleRoot = bundleRoot,
            familyOverride = effectiveFamily,
            captureTextualInversionExecutionAssets = true
        )
        // Only the resolved 2.1 GGUF graph may use distilled timetables (Viggle v0.2.1
        // or LightX2V 4-step Lightning). The optional adapter changes recommended defaults,
        // never an explicit step choice.
        val isQwen21Gguf = profileResolution.profile.profileId == "sdcpp.qwen-image-2.1" &&
            options.loras.size == 1
        val singleLora = options.loras.singleOrNull()
        val selectedViggle = isQwen21Gguf && singleLora != null &&
            QwenImage21TurboSchedule.isOfficialV021(singleLora)
        val selectedLightning = if (isQwen21Gguf && singleLora != null && singleLora.multiplier == 1.0) {
            QwenImage21LightningSchedule.matchOfficialVariant(singleLora.sha256)
        } else {
            null
        }
        val distilledSteps = when {
            selectedViggle -> options.steps ?: 6
            selectedLightning != null -> options.steps ?: selectedLightning.recommendedSteps
            else -> options.steps
        }
        val useDistilledTimetable = when {
            selectedViggle ->
                distilledSteps?.let { it in 4..8 } == true &&
                    QwenImage21TurboSchedule.acceptsControls(options)
            selectedLightning != null ->
                distilledSteps == selectedLightning.recommendedSteps &&
                    QwenImage21LightningSchedule.acceptsControls(options)
            else -> false
        }
        if (useDistilledTimetable) {
            effectiveOptions = options.copy(
                seed = effectiveOptions.seed,
                steps = distilledSteps,
                cfgScale = options.cfgScale ?: 1.0,
                useCfg = options.useCfg ?: false,
                negativePrompt = options.negativePrompt ?: ""
            ).normalizedForPromptExecutionProfile(LocalImageRuntime.STABLE_DIFFUSION_CPP)
            profileResolution = resolveLocalImageExecutionProfile(
                model = model,
                options = effectiveOptions,
                bundleRoot = bundleRoot,
                familyOverride = effectiveFamily,
                captureTextualInversionExecutionAssets = true
            )
        }
        val profile = profileResolution.profile
        validateLocalImageProfileProductOptions(profile, effectiveOptions)
        if (profile.profileId in QWEN_IMAGE_21_SDCPP_PROFILE_IDS &&
            effectiveOptions.taskMode == LocalImageTaskMode.EDIT
        ) {
            val hasVisionProjector = effectiveComponentSelection.llmVisionPath
                ?.let(::File)
                ?.isFile == true || File(bundleRoot, "llm_vision.gguf").isFile
            if (!hasVisionProjector) {
                localImageInputReject(
                    "missing_vision_projector",
                    "Qwen-Image-2.1 图像编辑需要同源视觉投影权重 llm_vision.gguf（mmproj），当前模型包尚未安装。"
                )
            }
        }
        textualInversionLease = effectiveOptions.textualInversionIds
            .takeIf(List<String>::isNotEmpty)
            ?.let { ids ->
                require(profile.capabilities.supportsTextualInversion &&
                    profile.tokenizer.supportsTextualInversion
                ) {
                    "The resolved stable-diffusion.cpp profile does not expose textual inversion."
                }
                val executionAssets = requireNotNull(profile.textualInversionExecutionAssets) {
                    "stable-diffusion.cpp textual inversion is missing its exact execution-asset snapshot."
                }
                textualInversionStore.acquireSelectionLease(
                    ids = ids,
                    modelFingerprint = profile.modelFingerprint,
                    tokenizerFingerprint = executionAssets.compositeSha256,
                    profileId = profile.profileId,
                    profileRevision = profile.profileRevision,
                    executionAssetBinding = executionAssets
                ).also { lease ->
                    TextualInversionContract.validateNativeCapability(
                        runtime = LocalImageRuntime.STABLE_DIFFUSION_CPP.name,
                        graphSupportsTextualInversion =
                            profile.capabilities.supportsTextualInversion &&
                                profile.tokenizer.supportsTextualInversion,
                        selection = lease.selection
                    )
                }
            }
        val nativeComponentSelection = effectiveComponentSelection
            .withControlNetPath(resolveProfileControlNetPath(bundleRoot, profile))
            .let { selection ->
                if (profile.textEncoderLanguageCapability() ==
                    LocalImageTextEncoderLanguageCapability.NATIVE_MULTILINGUAL
                ) {
                    selection.requireTextEncoderPath(
                        requireNotNull(resolveProfileTextEncoderPath(bundleRoot, profile)) {
                            "Native multilingual profile is missing its evidence-bound text encoder."
                        }
                    )
                } else {
                    selection
                }
            }
        val resolved = profileResolution.layers.resolved

        val outputDir = canonicalLocalImageOutputDirectory(
            appContext.cacheDir,
            "local_image_outputs"
        )
        pruneStaleStableDiffusionOutputs(outputDir)
        val outputFile = File(
            outputDir,
            "sdcpp-${UUID.randomUUID()}.png"
        ).canonicalFile
        try {
        val (width, height) = resolveStableDiffusionDimensions(
            defaultWidth = resolved.width,
            defaultHeight = resolved.height,
            requestedWidth = resolved.width,
            requestedHeight = resolved.height,
            dimensionMultiple = if (profile.variant == ImageModelVariant.QWEN_IMAGE_21) 32 else 64
        )
        val steps = resolved.steps
        val threads = resolveStableDiffusionThreads(effectiveOptions.threads, defaultLocalImageThreads())
        val seed = resolved.seed
        val cfgScale = resolved.cfgScale
        val distilledGuidance = resolveStableDiffusionFiniteControl(
            name = "distilledGuidance",
            requested = effectiveOptions.distilledGuidance,
            defaultValue = 3.5
        )
        val flowShift = resolveStableDiffusionFiniteControl(
            name = "flowShift",
            requested = effectiveOptions.flowShift,
            defaultValue = defaultStableDiffusionFlowShiftFor(profile)
        )
        val sampleMethod = imageSchedulerProductName(resolved.scheduler)
        val backendMode = resolveStableDiffusionBackendMode(effectiveOptions.backendMode)
        val primaryNameLower = File(nativeComponentSelection.primaryPath).name.lowercase()
        val inferredConvRot = "convrot" in primaryNameLower || "_w4a4" in primaryNameLower
        val effectiveConvRot = selectedWeightSpec?.isConvRot ?: effectiveOptions.isConvRot ?: inferredConvRot
        val effectiveParamsBackend = effectiveOptions.paramsBackend
            ?.trim()
            ?.lowercase()
            ?.takeIf { it.isNotBlank() }
        val effectiveNegativePrompt = resolveLocalImageFinalNegativePromptForExecution(
            finalNegativePrompt = resolveLocalImageFinalNegativePrompt(
                userNegativePrompt = effectiveOptions.negativePrompt,
                modelDefaultNegativePrompt = profile.defaults.defaultNegativePrompt
            ),
            useCfg = resolved.useCfg
        ).value
        requireLocalImagePromptLanguageAdmission(
            profile = profile,
            prompt = prompt.trim(),
            executedNegativePrompt = effectiveNegativePrompt
        )
        requireNativeMultilingualTextEncoderEvidenceAsset(bundleRoot, profile)
        require(effectiveOptions.runner == null) {
            "stable-diffusion.cpp does not support the MNN runner option."
        }
        require(effectiveOptions.tokenEmbeddingMode == null) {
            "stable-diffusion.cpp no longer accepts tokenEmbeddingMode; its native tokenizer owns conditioning storage."
        }
        require(effectiveOptions.memoryMode == null || effectiveOptions.memoryMode == 0) {
            "stable-diffusion.cpp supports only memoryMode=0."
        }
        val params = ImageExecutionProfileNativeContract.toNativeParamsJson(profileResolution)
            .put("prompt", prompt.trim())
            .put("negativePrompt", effectiveNegativePrompt)
            .put("family", effectiveFamily.name)
            .put("variant", profile.variant.name)
            .put("width", width)
            .put("height", height)
            .put("steps", steps)
            .put("threads", threads)
            .put("seed", seed)
            .put("cfgScale", cfgScale)
            .put("distilledGuidance", distilledGuidance)
            .put("distilledGuidanceSpecified", effectiveOptions.distilledGuidance != null)
            .put("flowShift", flowShift)
            .put("flowShiftSpecified", effectiveOptions.flowShift != null)
            .put("sampleMethod", sampleMethod)
            .put("backendMode", backendMode)
        effectiveOptions.putProductInputNativeParams(params)
        val inputVerificationOptions = applyDefaultQwen21VaeTilingIfAbsent(
            options = effectiveOptions,
            params = params,
            variant = profile.variant
        )
        if (!params.has("isConvRot")) {
            params.put("isConvRot", effectiveConvRot)
        }
        if (effectiveFamily == LocalImageModelFamily.CHROMA && !params.has("chromaUseDitMask")) {
            // upstream stable-diffusion.cpp docs warn Chroma with flash_attn enabled requires
            // disabling the DiT attention mask.
            params.put("chromaUseDitMask", false)
        }
        if (profile.variant == ImageModelVariant.QWEN_IMAGE_EDIT && !params.has("qwenImageZeroCondT")) {
            params.put("qwenImageZeroCondT", true)
        }
        if (!params.has("paramsBackend") && effectiveParamsBackend != null) {
            params.put("paramsBackend", effectiveParamsBackend)
        }
        val qwenTurboSchedule = if (useDistilledTimetable) {
            QwenImage21TurboSchedule.selectedDistilledScheduleFor(profile, effectiveOptions.loras, steps)
        } else {
            null
        }
        qwenTurboSchedule?.let { params.put("qwenTurboSchedule", it) }
        textualInversionLease?.let { lease ->
            val nativeTextualInversionParams = TextualInversionContract.run {
                lease.selection.toNativeJson(rootPath = lease.rootPath)
            }
            nativeTextualInversionParams.keys().forEach { key ->
                params.put(key, nativeTextualInversionParams.get(key))
            }
        }
        nativeComponentSelection.putIntoNativeParams(params)

        var attemptBackendMode = backendMode
        var attemptFlashAttn = true
        var retriedOnCpuForSolidColor = false
        var completedResult: LocalImageResult? = null
        while (true) {
        params.put("backendMode", attemptBackendMode)
        params.put("flashAttn", attemptFlashAttn)
        if (retriedOnCpuForSolidColor) {
            cleanupStableDiffusionRequestOutputs(outputFile)
        }
        val progressPoller = launch {
            while (isActive) {
                bridge.currentProgressOrNull()?.let(onProgress)
                delay(500)
            }
        }
        val raw = try {
            bridge.generate(
                nativeComponentSelection.primaryPath,
                effectiveComponentSelection.bundleRoot,
                params.toString(),
                outputFile.canonicalPath
            )
        } finally {
            progressPoller.cancelAndJoin()
            bridge.currentProgressOrNull()?.let(onProgress)
            // stable-diffusion.cpp keeps a process-global context for reuse.
            // The product worker is disposable and must return the model's
            // multi-gigabyte mappings after every terminal outcome instead.
            runCatching { bridge.shutdown() }
            stableDiffusionPreviewCandidates(outputFile).forEach { preview ->
                runCatching { preview.delete() }
            }
        }
        val json = JSONObject(raw)
        if (!json.optBoolean("ok", false)) {
            if (json.optBoolean("cancelled", false) || cancellationRequested.get()) {
                throw LocalImageWorkerCancelledException()
            }
            port.logLocalImageNativeFailure(json, "stable-diffusion.cpp image generation failed.")
            throwLocalImageNativeFailure(json, "stable-diffusion.cpp image generation failed.")
        }
        ImageExecutionProfileNativeContract.parseAndValidate(profileResolution, json)
        if (effectiveFamily == LocalImageModelFamily.ANIMA) {
            requireAnimaSdcppExecutionEvidence(json)
        }
        if (profile.variant == ImageModelVariant.QWEN_IMAGE_21) {
            requireQwenImage21GgufExecutionEvidence(json)
            QwenImage21TurboSchedule.verifyNativeEcho(json, qwenTurboSchedule)
        }
        require(json.optInt("width", -1) == width && json.optInt("height", -1) == height) {
            "stable-diffusion.cpp did not execute the requested ${width}x${height} dimensions."
        }
        require(json.optInt("steps", -1) == steps) {
            "stable-diffusion.cpp did not execute the requested $steps steps."
        }
        require(json.optInt("threads", -1) == threads) {
            "stable-diffusion.cpp did not execute the requested $threads threads."
        }
        require(json.has("seed") && json.getLong("seed") == seed) {
            "stable-diffusion.cpp did not execute the requested seed."
        }
        verifyStableDiffusionResultControl(json, "cfgScale", cfgScale)
        verifyStableDiffusionDistilledGuidanceResult(
            result = json,
            requested = distilledGuidance,
            specified = effectiveOptions.distilledGuidance != null
        )
        verifyStableDiffusionFlowShiftResult(
            result = json,
            requested = flowShift,
            specified = effectiveOptions.flowShift != null,
            expectApplied = resolved.predictionType == ImagePredictionType.FLOW
        )
        require(stableDiffusionNativeSampleMethodMatches(resolved.scheduler, json.optString("sampleMethod"))) {
            "stable-diffusion.cpp did not execute the resolved ${resolved.scheduler} sampler."
        }
        require(
            json.has("negativePrompt") &&
                json.getString("negativePrompt") == effectiveNegativePrompt
        ) {
            "stable-diffusion.cpp did not execute the resolved negative prompt."
        }
        val actualBackendMode = json.optString("backendMode").trim().lowercase()
        val backendModeValid = stableDiffusionBackendModeMatches(attemptBackendMode, actualBackendMode)
        require(backendModeValid) {
            "stable-diffusion.cpp did not execute on backendMode=$attemptBackendMode (actual=$actualBackendMode)."
        }
        require(json.optBoolean("contextReleased", false)) {
            "stable-diffusion.cpp did not confirm native context release."
        }
        val textualInversionEvidence = verifyStableDiffusionTextualInversionEvidence(
            result = json,
            selection = textualInversionLease?.selection
        )
        val componentSelectionAudit = nativeComponentSelection.verifyNativeEcho(json)
        val inputExecutionAudit = verifyAndSanitizeStableDiffusionProductInput(
            json,
            inputVerificationOptions
        )
        val outputs = consumeStableDiffusionOutputs(
            result = json,
            expectedCount = effectiveOptions.batchCount,
            expectedSeed = seed,
            legacyOutputFile = outputFile,
            requireCommittedEvidence = effectiveOptions.ultraFix != null
        )
        verifyStableDiffusionUltraFixEvidence(
            result = json,
            request = effectiveOptions.ultraFix,
            inputImage = effectiveOptions.inputImage,
            requestedUseCfg = resolved.useCfg,
            outputs = outputs
        )
        val first = outputs.first()
        val solidCollapse = detectLocalImageSolidColorCollapse(first.bytes)
        if (solidCollapse?.collapsed == true) {
            val canRetrySafeCpuFallback =
                !retriedOnCpuForSolidColor && (
                    (backendMode == "auto" && actualBackendMode != "cpu") ||
                        (actualBackendMode == "cpu" && attemptFlashAttn)
                    )
            if (canRetrySafeCpuFallback) {
                retriedOnCpuForSolidColor = true
                attemptBackendMode = "cpu"
                attemptFlashAttn = false
                val fallbackMessage = if (actualBackendMode != "cpu") {
                    "检测到硬件后端（$actualBackendMode）输出纯色异常（${solidCollapse.rgbHex}），自动切换 CPU（关闭 FlashAttention）重试…"
                } else {
                    "检测到 CPU 输出纯色异常（${solidCollapse.rgbHex}），自动关闭 FlashAttention 重试…"
                }
                onProgress(
                    LocalImageProgress(
                        phase = "sampling",
                        message = fallbackMessage,
                        step = 0,
                        steps = steps,
                        elapsedMs = 0L,
                        secondsPerStep = 0.0,
                        threads = threads,
                        width = width,
                        height = height,
                        cancelRequested = false
                    )
                )
                continue
            }
            error(
                "本地生图输出异常（纯色 ${solidCollapse.rgbHex}，backend=$actualBackendMode，" +
                    "sampler=$sampleMethod，steps=$steps，cfg=$cfgScale）。" +
                    "请尝试切换 CPU 后端或调整采样器与 CFG 参数后重试。"
            )
        }
        if (retriedOnCpuForSolidColor) {
            json.put("solidColorCpuFallback", true)
            json.put("solidColorFlashAttnDisabled", true)
        }
        val executionMetadataJson = sanitizeNativeExecutionJson(
            json
                .put("componentSelection", componentSelectionAudit)
                .put("imageInput", inputExecutionAudit)
                .putPromptExecutionBinding(
                    profile = profile,
                    prompt = prompt.trim(),
                    negativePrompt = effectiveNegativePrompt
                )
                .toString()
        ).takeIf(String::isNotBlank)
            ?: error("stable-diffusion.cpp execution evidence could not be sanitized.")
        val result = LocalImageResult(
            bytes = first.bytes,
            mimeType = first.mimeType,
            executionMetadataJson = executionMetadataJson,
            seed = first.seed,
            outputs = outputs
        )
        coroutineContext.ensureActive()
        if (cancellationRequested.get()) throw LocalImageWorkerCancelledException()
        textualInversionLease?.let { lease ->
            lease.verifyUnchanged()
            lease.close()
            textualInversionLease = null
            textualInversionStore.commitSuccessfulBindings(
                selection = lease.selection,
                nativeBindingFingerprint = textualInversionEvidence.bindingFingerprint,
                nativeBindingStage = textualInversionEvidence.bindingStage
            )
        }
        completedResult = result
        break
        }
        requireNotNull(completedResult)
        } finally {
            cleanupStableDiffusionRequestOutputs(outputFile)
        }
    }
    return sdcppBody()
}

internal val QWEN_IMAGE_21_DEFAULT_VAE_TILING =
    LocalImageVaeTilingOptions(tileSize = 256, overlap = 0.25)

/**
 * Adreno OpenCL max buffer allocation is 1024 MiB; untiled 512x512 Wan VAE decode allocates
 * 1296 MiB (err=-61) and triggers a slow fallback. Defaulting to 256/0.25 tiling avoids the
 * allocation error on OpenCL and runs cleanly on Hexagon HTP too. Keep verification options in
 * lockstep with the native request so `verifyAndSanitizeStableDiffusionProductInput` accepts
 * the echoed tiling evidence instead of rejecting a completed render.
 */
internal fun applyDefaultQwen21VaeTilingIfAbsent(
    options: LocalImageGenerationOptions,
    params: JSONObject,
    variant: ImageModelVariant
): LocalImageGenerationOptions {
    if (!params.has("vaeTiling") && variant == ImageModelVariant.QWEN_IMAGE_21) {
        val defaultTiling = options.vaeTiling ?: QWEN_IMAGE_21_DEFAULT_VAE_TILING
        params.put("vaeTiling", defaultTiling.toJson())
        return options.copy(vaeTiling = defaultTiling)
    }
    return options
}
