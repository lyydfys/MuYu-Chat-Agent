package com.muyuchat.mca

/**
 * The raw main-process input draft and the one task-shape rule it shares with the options
 * contract.
 *
 * Split out of LocalImageInputContract.kt. `validateImageInputShape` was file-private; it becomes
 * `localImageInputValidateShape` because the options contract in another file applies the same
 * rule, in the same order, with unchanged wording.
 */

/** Raw main-process references. These are never serialized into worker IPC. */
data class LocalImageInputDraft(
    val taskMode: LocalImageTaskMode = LocalImageTaskMode.TEXT_TO_IMAGE,
    val inputImageReference: String? = null,
    val maskImageReference: String? = null,
    val controlImageReference: String? = null,
    val strength: Double? = null,
    val controlStrength: Double? = null,
    val referenceImageReferences: List<String> = emptyList(),
    val increaseRefIndex: Boolean = false
) {
    fun validate() {
        val cleanedRefs = referenceImageReferences.map(String::trim).filter(String::isNotEmpty)
        localImageInputValidateShape(
            taskMode = taskMode,
            inputPresent = !inputImageReference.isNullOrBlank(),
            maskPresent = !maskImageReference.isNullOrBlank(),
            controlPresent = !controlImageReference.isNullOrBlank(),
            strength = strength,
            controlStrength = controlStrength,
            referenceImageCount = cleanedRefs.size
        )
        (listOfNotNull(inputImageReference, maskImageReference, controlImageReference) + cleanedRefs).forEach { reference ->
            require(reference.length <= MAX_REFERENCE_CHARS) {
                "Image input reference exceeds the $MAX_REFERENCE_CHARS character limit."
            }
        }
    }

    internal fun validateForHistory() {
        val cleanedRefs = referenceImageReferences.map(String::trim).filter(String::isNotEmpty)
        localImageInputValidateShape(
            taskMode = taskMode,
            inputPresent = !inputImageReference.isNullOrBlank(),
            maskPresent = !maskImageReference.isNullOrBlank(),
            controlPresent = !controlImageReference.isNullOrBlank(),
            strength = strength,
            controlStrength = controlStrength,
            allowMissingRequiredInputs = true,
            referenceImageCount = cleanedRefs.size
        )
        (listOfNotNull(inputImageReference, maskImageReference, controlImageReference) + cleanedRefs).forEach { reference ->
            require(reference.length <= MAX_REFERENCE_CHARS) {
                "Image input reference exceeds the $MAX_REFERENCE_CHARS character limit."
            }
        }
    }

    internal fun hasRequiredInputReferences(): Boolean = when (taskMode) {
        LocalImageTaskMode.TEXT_TO_IMAGE -> true
        LocalImageTaskMode.IMG2IMG -> !inputImageReference.isNullOrBlank()
        LocalImageTaskMode.EDIT ->
            !inputImageReference.isNullOrBlank() || referenceImageReferences.any { it.isNotBlank() }
        LocalImageTaskMode.INPAINT ->
            !inputImageReference.isNullOrBlank() && !maskImageReference.isNullOrBlank()
        LocalImageTaskMode.CONTROL -> !controlImageReference.isNullOrBlank()
    }

    companion object {
        const val MAX_REFERENCE_CHARS: Int = 48 * 1024 * 1024
    }
}

internal fun localImageInputValidateShape(
    taskMode: LocalImageTaskMode,
    inputPresent: Boolean,
    maskPresent: Boolean,
    controlPresent: Boolean,
    strength: Double?,
    controlStrength: Double?,
    allowMissingRequiredInputs: Boolean = false,
    referenceImageCount: Int = 0
) {
    require(referenceImageCount in 0..16) {
        "referenceImages supports at most 16 images."
    }
    strength?.let { value ->
        require(value.isFinite() && value >= 0.0 && value <= 1.0) {
            "strength must be finite and in the interval [0, 1]."
        }
    }
    controlStrength?.let { value ->
        require(value.isFinite() && value >= 0.0 && value <= 2.0) {
            "controlStrength must be finite and in the interval [0, 2]."
        }
    }
    when (taskMode) {
        LocalImageTaskMode.TEXT_TO_IMAGE -> {
            require(!inputPresent && !maskPresent && !controlPresent && referenceImageCount == 0) {
                "text_to_image does not accept input, mask, control, or reference images."
            }
            require(strength == null && controlStrength == null) {
                "text_to_image does not accept strength controls."
            }
        }
        LocalImageTaskMode.IMG2IMG -> {
            require(inputPresent || allowMissingRequiredInputs) { "img2img requires inputImage." }
            require(!maskPresent && !controlPresent && referenceImageCount == 0) {
                "img2img accepts only inputImage."
            }
            require(controlStrength == null) { "img2img does not accept controlStrength." }
        }
        LocalImageTaskMode.INPAINT -> {
            require(inputPresent && maskPresent || allowMissingRequiredInputs) {
                "inpaint requires inputImage and maskImage."
            }
            require(!controlPresent && referenceImageCount == 0) {
                "inpaint does not accept control or reference images."
            }
            require(controlStrength == null) { "inpaint does not accept controlStrength." }
        }
        LocalImageTaskMode.CONTROL -> {
            require(controlPresent || allowMissingRequiredInputs) { "control requires controlImage." }
            require(!inputPresent && !maskPresent && referenceImageCount == 0) {
                "control accepts only controlImage."
            }
            require(strength == null) { "control does not accept img2img strength." }
        }
        LocalImageTaskMode.EDIT -> {
            require(inputPresent || referenceImageCount in 1..16 || allowMissingRequiredInputs) {
                "edit requires inputImage or at least one reference image."
            }
            require(!maskPresent && !controlPresent) {
                "edit does not accept mask or control images."
            }
            require(controlStrength == null) { "edit does not accept controlStrength." }
        }
    }
}
