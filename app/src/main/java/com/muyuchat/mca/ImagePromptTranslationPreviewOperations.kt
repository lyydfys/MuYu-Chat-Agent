package com.muyuchat.mca

import androidx.annotation.StringRes
import com.muyuchat.feature.settings.OfflineTranslationStatusKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * What translating an image prompt offline needs from its owner.
 *
 * Five members: the published state and its two routes, the translation service, the verified
 * bundle lookup that the service is fed, and the resource lookup that renders this file's copy.
 * The `LOCAL_IMAGE_PROMPT_TRANSLATION_*` declarations stay direct references: they are owned by
 * `LocalImageFailureMessages.kt` and shared with the prompt-preparation path.
 */
internal interface ImagePromptTranslationPreviewPort {

    fun uiState(): MainUiState

    fun updateUiState(transform: (ImageTranslationFields) -> ImageTranslationFields)

    /** The offline translation service, lazily owned by the ViewModel. */
    val offlinePromptTranslationService: OfflinePromptTranslationService

    /** Resolves (and verifies) the installed offline translation bundle, or null when unusable. */
    suspend fun verifiedOfflineTranslationBundle(): VerifiedOfflinePromptTranslationBundle?

    /**
     * Resolves one localized string in the current app locale.
     *
     * The status fields this file publishes are plain `String`s, so the copy has to be resolved
     * before it is written into state; a `@StringRes` id on its own would reach the UI unrendered.
     */
    fun localizedString(@StringRes id: Int, vararg args: Any): String
}

/** Positive-prompt preview. Same wording, same worker, same status messages as before the move. */
internal suspend fun translateImagePromptPreview(
    port: ImagePromptTranslationPreviewPort,
    prompt: String
): String = translateImagePromptTextPreview(
    port = port,
    prompt = prompt,
    fieldLabelRes = R.string.image_prompt_translation_preview_field_positive
)

/** Negative-prompt preview. */
internal suspend fun translateImageNegativePromptPreview(
    port: ImagePromptTranslationPreviewPort,
    prompt: String
): String = translateImagePromptTextPreview(
    port = port,
    prompt = prompt,
    fieldLabelRes = R.string.image_prompt_translation_preview_field_negative
)

/**
 * Translates one prompt field through the offline Hy-MT2 bundle and publishes the draft.
 *
 * Moved out of `MainViewModel` whole (59 lines). The body is the original, line for line: the same
 * `withContext(Dispatchers.IO)` hop, the same three `require` guards, the same cleanup/cancellation
 * handling (including rethrowing `CancellationException`), the same translated/fallback branches and
 * the same five status publications. Only the owner interactions became [port] calls.
 *
 * [fieldLabelRes] is the prompt field this call translates. It is a resource id rather than a
 * rendered label so the sentence around it comes from `res/values` / `res/values-en`; the localized
 * text is resolved through [ImagePromptTranslationPreviewPort.localizedString] before it is written
 * into the `String` status fields.
 */
internal suspend fun translateImagePromptTextPreview(
    port: ImagePromptTranslationPreviewPort,
    prompt: String,
    @StringRes fieldLabelRes: Int
): String = withContext(Dispatchers.IO) {
        val source = prompt.trim()
        require(source.isNotBlank()) {
            port.localizedString(R.string.image_prompt_translation_preview_require_blank_prompt)
        }
        require(source.containsHanScript()) {
            port.localizedString(R.string.image_prompt_translation_preview_require_no_chinese)
        }
        require(source.length <= OfflinePromptTranslationContract.MAX_SOURCE_TEXT_CHARS) {
            port.localizedString(R.string.image_prompt_translation_preview_require_too_long)
        }
        val request = try {
            offlineImagePromptTranslationRequest(prompt = source, finalNegativePrompt = "")
        } catch (error: IllegalArgumentException) {
            throw IllegalArgumentException(
                port.localizedString(
                    R.string.image_prompt_translation_preview_require_unsupported_format
                ),
                error
            )
        }
        val fieldLabel = port.localizedString(fieldLabelRes)
        port.updateUiState {
            it.copy(
                offlineTranslationStatus = port.localizedString(
                    R.string.image_prompt_translation_preview_translating,
                    fieldLabel
                ),
                offlineTranslationStatusKind = OfflineTranslationStatusKind.NEUTRAL
            )
        }
        val translationResolution = try {
            port.offlinePromptTranslationService.translate(
                port.verifiedOfflineTranslationBundle(),
                request
            )
        } catch (error: OfflinePromptTranslationCleanupException) {
            port.updateUiState {
                it.copy(
                    offlineTranslationStatus = LOCAL_IMAGE_PROMPT_TRANSLATION_RELEASE_UNCONFIRMED_STATUS,
                    offlineTranslationStatusKind = OfflineTranslationStatusKind.NEUTRAL,
                    statusMessage = LOCAL_IMAGE_PROMPT_TRANSLATION_RELEASE_UNCONFIRMED_MESSAGE
                )
            }
            throw IllegalStateException(LOCAL_IMAGE_PROMPT_TRANSLATION_RELEASE_UNCONFIRMED_MESSAGE, error)
        } catch (error: CancellationException) {
            port.updateUiState {
                it.copy(
                    offlineTranslationStatus = LOCAL_IMAGE_PROMPT_TRANSLATION_CANCELLED_STATUS,
                    offlineTranslationStatusKind = OfflineTranslationStatusKind.NEUTRAL,
                    statusMessage = LOCAL_IMAGE_PROMPT_TRANSLATION_CANCELLED_STATUS
                )
            }
            throw error
        }
        when (val resolution = translationResolution) {
            is OfflinePromptTranslationResolution.Translated -> {
                val translated = resolution.translatedPrompt
                val preview = translated.replace('\n', ' ').replace('\r', ' ').trim().take(96)
                port.updateUiState {
                    it.copy(
                        offlineTranslationStatus = port.localizedString(
                            R.string.image_prompt_translation_preview_translated,
                            fieldLabel,
                            preview,
                            if (translated.length > 96) "..." else ""
                        ),
                        offlineTranslationStatusKind = OfflineTranslationStatusKind.NEUTRAL,
                        statusMessage = port.localizedString(
                            R.string.image_prompt_translation_preview_completed,
                            fieldLabel
                        )
                    )
                }
                translated
            }
            is OfflinePromptTranslationResolution.Fallback -> {
                val failureMessage = port.localizedString(
                    R.string.image_prompt_translation_preview_failed,
                    resolution.message
                )
                port.updateUiState {
                    it.copy(
                        offlineTranslationStatus = failureMessage,
                        offlineTranslationStatusKind = OfflineTranslationStatusKind.FAILED,
                        statusMessage = failureMessage
                    )
                }
                throw IllegalStateException(failureMessage)
            }
        }
}
