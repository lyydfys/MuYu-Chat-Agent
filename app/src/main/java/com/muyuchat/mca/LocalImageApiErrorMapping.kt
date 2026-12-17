package com.muyuchat.mca

import com.muyuchat.api.local.ImageGenerationProviderException

/** Keeps worker/runtime failures structured when they cross the authenticated Local Images API. */
internal fun Throwable.toLocalImageApiProviderExceptionOrNull(): ImageGenerationProviderException? =
    when (this) {
        is ImageGenerationProviderException -> this
        is LocalImageWorkerRemoteException ->
            ImageGenerationProviderException.fromWorkerFailure(code, message.orEmpty())
        is LocalImageWorkerCancelledException -> ImageGenerationProviderException(
            code = "image_generation_cancelled",
            httpStatus = 409,
            message = message.orEmpty().ifBlank { "Local image generation was cancelled." }
        )
        is LocalImageWorkerDisconnectedException -> ImageGenerationProviderException(
            code = "image_worker_unavailable",
            httpStatus = 503,
            message = "The local image worker exited or disconnected before completion. " +
                "Release other loaded models or memory-heavy apps, verify that the selected " +
                "model bundle is complete and readable, then retry; " +
                "if it persists, re-import the complete model bundle."
        )
        is LocalImageProductContractException ->
            ImageGenerationProviderException.fromWorkerFailure(code, message.orEmpty())
        is ImageNativeExecutionContractException ->
            ImageGenerationProviderException.fromWorkerFailure(code, message.orEmpty())
        is ImageProfileResolutionException -> {
            val errorCode = localImagePublicErrorCode()
            val explicitStepsMessage = validation.issues
                .firstOrNull { it.code == "INVALID_STEPS" }
                ?.message
            ImageGenerationProviderException(
                code = errorCode,
                httpStatus = if (errorCode == "invalid_steps") 400 else 422,
                message = explicitStepsMessage ?: message.orEmpty().ifBlank {
                    "The selected image model has an invalid execution profile."
                }
            )
        }
        is LocalImageWorkerException -> ImageGenerationProviderException(
            code = "invalid_image_worker_response",
            httpStatus = 502,
            message = message.orEmpty().ifBlank { "The local image worker returned an invalid response." }
        )
        else -> null
    }

/** Maps only stable, user-actionable resolution issues to their product error contracts. */
internal fun ImageProfileResolutionException.localImagePublicErrorCode(): String =
    when {
        validation.issues.any { it.code == "ULTRAFIX_EXECUTION_UNSUPPORTED" } ->
            "ultrafix_execution_unsupported"
        validation.issues.any { it.code == "INVALID_STEPS" } ->
            "invalid_steps"
        else -> "invalid_image_execution_profile"
    }
