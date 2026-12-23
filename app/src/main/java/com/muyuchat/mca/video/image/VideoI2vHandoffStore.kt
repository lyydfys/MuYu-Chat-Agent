package com.muyuchat.mca.video.image

import com.muyuchat.core.video.contract.VideoI2vHandoff
import com.muyuchat.core.video.contract.VideoI2vHandoffPort
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate

/**
 * Process-scoped one-shot handoff store owned by [com.muyuchat.mca.composition.VideoHostAssembly].
 *
 * Keeps T2I → I2V jump state completely out of `MainViewModel` and `MainCoordinatorHost`.
 */
internal class VideoI2vHandoffStore(
    private val clockMs: () -> Long = System::currentTimeMillis,
) : VideoI2vHandoffPort {

    private val _pending = MutableStateFlow<VideoI2vHandoff?>(null)
    override val pending: StateFlow<VideoI2vHandoff?> = _pending.asStateFlow()

    /**
     * Stages an image + optional prompt for the video workspace to consume once.
     * Returns `true` if a valid reference was staged; `false` if [imageReference] was blank/invalid.
     */
    fun stage(imageReference: String, prompt: String = ""): Boolean {
        val normalized = normalizeImageReferenceForVideo(imageReference) ?: return false
        _pending.value = VideoI2vHandoff(
            imageReference = normalized,
            prompt = prompt.trim(),
            createdAtMs = clockMs(),
        )
        return true
    }

    override fun consume(): VideoI2vHandoff? = _pending.getAndUpdate { null }
}
