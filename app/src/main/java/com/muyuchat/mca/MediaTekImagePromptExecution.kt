package com.muyuchat.mca

import com.muyuchat.api.local.imagePromptTranslationProofFingerprint
import com.muyuchat.feature.settings.OfflineTranslationStatusKind
import kotlinx.coroutines.CancellationException

/**
 * Prompt execution evidence for the MediaTek Neuron pipeline.
 *
 * The Neuron bundle owns its tokenizer and text-conditioning graph, so the SD "profile + language
 * evidence" machinery does not apply: the package's v3/v4 manifest is the authority. Direct callers
 * accept ASCII English prompts; Chinese prompts received at the product boundary are translated to
 * English through the offline Hy-MT2 service before entering the ASCII-only Neuron encoder.
 */
internal fun prepareMediaTekImagePromptExecution(
    model: LocalImageModelRecord,
    prompt: String,
    options: LocalImageGenerationOptions
): LocalImagePromptExecution {
    val contract = model.requireMediaTekImageProductContract()
    val effectiveNegativePrompt = options.negativePrompt.orEmpty()
    if (prompt.length > LocalImagePromptExecution.MAX_EFFECTIVE_PROMPT_CHARS ||
        effectiveNegativePrompt.length > LocalImagePromptExecution.MAX_EFFECTIVE_PROMPT_CHARS
    ) {
        throw LocalImageProductContractException(
            code = "invalid_image_prompt",
            message = "天玑 NPU 提示词超过 ${LocalImagePromptExecution.MAX_EFFECTIVE_PROMPT_CHARS} " +
                "字符上限；本次尚未启动图片生成。"
        )
    }
    if (prompt.containsHanScript() ||
        effectiveNegativePrompt.containsHanScript() ||
        !prompt.isSafeAsciiDiffusionPrompt() ||
        !effectiveNegativePrompt.isSafeAsciiDiffusionPrompt()
    ) {
        throw LocalImageProductContractException(
            code = "unsupported_mediatek_anima_prompt_language",
            message = "天玑 NPU 模型当前只接受英文提示词（ASCII 字母、数字与常见标点）；" +
                "请将正向和负向提示词改写为英文后重试；本次尚未启动图片生成。"
        )
    }
    val bindings = contract.promptExecutionBindings()
    return LocalImagePromptExecution(
        originalPrompt = prompt,
        effectivePrompt = prompt,
        originalNegativePrompt = options.negativePrompt,
        effectiveNegativePrompt = effectiveNegativePrompt,
        negativePromptSource = if (options.negativePrompt != null) {
            LocalImageNegativePromptSource.USER
        } else {
            LocalImageNegativePromptSource.EMPTY
        },
        method = LocalImagePromptTransformationMethod.DIRECT,
        imageProfileBindingFingerprint = bindings.imageProfileFingerprint,
        promptLanguageBindingFingerprint = bindings.promptLanguageFingerprint
    )
}

internal suspend fun prepareMediaTekImagePromptExecution(
    port: ImagePromptTranslationPort,
    model: LocalImageModelRecord,
    prompt: String,
    options: LocalImageGenerationOptions,
    captured: LocalImagePromptExecution?
): LocalImagePromptExecution {
    val contract = model.requireMediaTekImageProductContract()
    val negativePromptText = if (contract.supportsNegativePrompt) {
        options.negativePrompt.orEmpty()
    } else {
        options.negativePrompt.orEmpty()
    }
    val positiveContainsHan = prompt.containsHanScript()
    val negativeContainsHan = contract.supportsNegativePrompt && negativePromptText.containsHanScript()
    if (!positiveContainsHan && !negativeContainsHan) {
        return prepareMediaTekImagePromptExecution(model, prompt, options)
    }
    if (!contract.supportsNegativePrompt && negativePromptText.containsHanScript()) {
        throw LocalImageProductContractException(
            code = "unsupported_mediatek_anima_negative_prompt",
            message = "天玑 NPU 生成参数不可用：该模型不执行负向提示词，请清空负向提示词后重试。"
        )
    }
    val trimmedPrompt = prompt.trim()
    val trimmedNegative = negativePromptText.trim()
    val translationRequest = runCatching {
        offlineImagePromptTranslationRequest(
            prompt = trimmedPrompt,
            finalNegativePrompt = trimmedNegative
        )
    }.getOrElse { error ->
        throw LocalImageProductContractException(
            code = "image_prompt_translation_input_too_large",
            message = error.message ?: "离线翻译输入无效，尚未启动图片生成。"
        )
    }
    val bindings = contract.promptExecutionBindings()
    captured?.let { execution ->
        require(
            execution.originalPrompt == prompt &&
                execution.originalNegativePrompt == options.negativePrompt
        ) { "Captured MediaTek image prompt execution does not match the request." }
        if (execution.promptLanguageBindingFingerprint == bindings.promptLanguageFingerprint &&
            execution.method == LocalImagePromptTransformationMethod.OFFLINE_HY_MT3_ZH_TO_EN &&
            execution.translationPlanSha256 == translationRequest.fingerprint
        ) {
            return execution.copy(imageProfileBindingFingerprint = bindings.imageProfileFingerprint)
        }
    }

    port.publishTranslationStatus(
        status = "Hy-MT3 正在真实翻译中文提示词",
        taskMessage = "正在使用 Hy-MT3 将中文提示词翻译为英文（天玑 NPU）；图片生成尚未开始。",
        statusKind = OfflineTranslationStatusKind.NEUTRAL
    )
    val translationResolution = try {
        port.translate(port.verifiedBundle(), translationRequest)
    } catch (error: OfflinePromptTranslationCleanupException) {
        port.publishTranslationStatus(
            status = LOCAL_IMAGE_PROMPT_TRANSLATION_RELEASE_UNCONFIRMED_STATUS,
            taskMessage = LOCAL_IMAGE_PROMPT_TRANSLATION_RELEASE_UNCONFIRMED_MESSAGE,
            statusKind = OfflineTranslationStatusKind.NEUTRAL
        )
        throw LocalImageProductContractException(
            code = LOCAL_IMAGE_PROMPT_TRANSLATION_RELEASE_UNCONFIRMED_CODE,
            message = LOCAL_IMAGE_PROMPT_TRANSLATION_RELEASE_UNCONFIRMED_MESSAGE
        )
    } catch (error: CancellationException) {
        port.publishTranslationStatus(
            status = LOCAL_IMAGE_PROMPT_TRANSLATION_CANCELLED_STATUS,
            taskMessage = LOCAL_IMAGE_PROMPT_TRANSLATION_CANCELLED_STATUS,
            statusKind = OfflineTranslationStatusKind.NEUTRAL
        )
        throw error
    }
    val translation = when (translationResolution) {
        is OfflinePromptTranslationResolution.Translated -> translationResolution
        is OfflinePromptTranslationResolution.Fallback -> {
            val failureCode = when (translationResolution.reason) {
                OfflinePromptTranslationFallbackReason.RUNTIME_BUSY -> "image_prompt_translation_busy"
                OfflinePromptTranslationFallbackReason.TIMEOUT -> "image_prompt_translation_timeout"
                OfflinePromptTranslationFallbackReason.INVALID_OUTPUT,
                OfflinePromptTranslationFallbackReason.PROTECTED_SYNTAX_LOST -> "image_prompt_translation_invalid"
                OfflinePromptTranslationFallbackReason.BUNDLE_UNAVAILABLE,
                OfflinePromptTranslationFallbackReason.NATIVE_LIBRARY_NOT_PACKAGED,
                OfflinePromptTranslationFallbackReason.NATIVE_RUNTIME_NOT_INITIALIZED,
                OfflinePromptTranslationFallbackReason.NATIVE_RUNTIME_UNSUPPORTED -> "image_prompt_translation_unavailable"
                OfflinePromptTranslationFallbackReason.RUNTIME_FAILED -> "image_prompt_translation_failed"
            }
            val failureMessage = "Hy-MT3 离线翻译未能完成（${translationResolution.reason.name}），原始提示词已保留，" +
                "尚未启动图片生成。请检查翻译模型，或直接输入英文提示词后重试。"
            port.publishTranslationStatus(
                status = "Hy-MT3 翻译失败：${translationResolution.reason.name}",
                taskMessage = failureMessage,
                statusKind = OfflineTranslationStatusKind.FAILED
            )
            throw LocalImageProductContractException(code = failureCode, message = failureMessage)
        }
    }
    val effectivePrompt = if (positiveContainsHan) translation.translatedPrompt else trimmedPrompt
    val effectiveNegative = if (negativeContainsHan) {
        if (positiveContainsHan) translation.effectiveNegativePrompt else translation.translatedPrompt
    } else {
        negativePromptText
    }
    if (effectivePrompt.length > LocalImagePromptExecution.MAX_EFFECTIVE_PROMPT_CHARS ||
        effectiveNegative.length > LocalImagePromptExecution.MAX_EFFECTIVE_PROMPT_CHARS
    ) {
        throw LocalImageProductContractException(
            code = "image_prompt_translation_invalid",
            message = "Hy-MT3 翻译结果超过图片模型长度限制，尚未启动图片生成。"
        )
    }
    if (effectivePrompt.containsHanScript() ||
        effectiveNegative.containsHanScript() ||
        !effectivePrompt.isSafeAsciiDiffusionPrompt() ||
        !effectiveNegative.isSafeAsciiDiffusionPrompt()
    ) {
        throw LocalImageProductContractException(
            code = "unsupported_mediatek_anima_prompt_language",
            message = "Hy-MT3 翻译结果仍包含天玑 NPU 无法编码的非英文字符；请改写为英文后重试。"
        )
    }
    val negativeSource = if (options.negativePrompt != null) {
        LocalImageNegativePromptSource.USER
    } else {
        LocalImageNegativePromptSource.EMPTY
    }
    val translationProof = imagePromptTranslationProofFingerprint(
        contractVersion = 5,
        originalPrompt = prompt,
        effectivePrompt = effectivePrompt,
        originalNegativePrompt = options.negativePrompt,
        effectiveNegativePrompt = effectiveNegative,
        negativePromptSource = negativeSource.name,
        translationPlanSha256 = translation.result.requestFingerprint,
        verificationReceiptSha256 = translation.result.bundleFingerprint,
        translationPhaseSystemPromptSha256 = promptFingerprint(HyMt2PromptTranslationContract.TRANSLATION_PHASE_PROMPT_ID),
        verificationPhaseSystemPromptSha256 = promptFingerprint(HyMt2PromptTranslationContract.VERIFICATION_PHASE_PROMPT_ID),
        translatorRuntime = "llama.cpp/offline_translation",
        translatorModelSha256 = HyMt2PromptTranslationContract.MODEL_SHA256,
        promptLanguageBindingFingerprint = bindings.promptLanguageFingerprint
    )
    val translatedDisplay = if (positiveContainsHan) effectivePrompt else effectiveNegative
    val preview = translatedDisplay.replace('\n', ' ').replace('\r', ' ').trim().take(96)
    val suffix = if (translatedDisplay.length > 96) "..." else ""
    port.publishTranslationStatus(
        status = "英文译文：$preview$suffix",
        taskMessage = "中文提示词已转换为英文并用于天玑 NPU 生图：$preview$suffix",
        statusKind = OfflineTranslationStatusKind.NEUTRAL
    )
    return LocalImagePromptExecution(
        originalPrompt = prompt,
        effectivePrompt = effectivePrompt,
        originalNegativePrompt = options.negativePrompt,
        effectiveNegativePrompt = effectiveNegative,
        negativePromptSource = negativeSource,
        method = LocalImagePromptTransformationMethod.OFFLINE_HY_MT3_ZH_TO_EN,
        translationContractVersion = CURRENT_OFFLINE_IMAGE_PROMPT_TRANSLATION_CONTRACT_VERSION,
        imageProfileBindingFingerprint = bindings.imageProfileFingerprint,
        promptLanguageBindingFingerprint = bindings.promptLanguageFingerprint,
        translatorModelId = HyMt2PromptTranslationContract.SOURCE_ID,
        translatorModelName = HyMt2PromptTranslationContract.MODEL_DISPLAY_NAME,
        translatorRuntime = "llama.cpp/offline_translation",
        translatorModelSha256 = HyMt2PromptTranslationContract.MODEL_SHA256,
        translationPlanSha256 = translation.result.requestFingerprint,
        verificationReceiptSha256 = translation.result.bundleFingerprint,
        translationPhaseSystemPromptSha256 = promptFingerprint(HyMt2PromptTranslationContract.TRANSLATION_PHASE_PROMPT_ID),
        verificationPhaseSystemPromptSha256 = promptFingerprint(HyMt2PromptTranslationContract.VERIFICATION_PHASE_PROMPT_ID),
        translationProofFingerprint = translationProof
    )
}
