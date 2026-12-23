package com.muyuchat.core.video.contract

import kotlinx.coroutines.flow.Flow

/**
 * Process-owned acquisition port for the optional MiniMax-H3 advanced audiovisual model pack.
 *
 * Kept separate from [VideoModelAssetPort] so adding/updating MiniMax-H3 never alters the
 * required Wan2.2 TI2V-5B model fingerprint or Simple Mode readiness checks.
 */
enum class MiniMaxH3AssetPhase {
    UNKNOWN,
    CHECKING,
    MISSING,
    DOWNLOADING,
    VERIFYING,
    READY,
    FAILED,
    CANCELLED,
}

data class MiniMaxH3ComponentState(
    val id: String,
    val label: String,
    val relativePath: String,
    val expectedBytes: Long,
    val required: Boolean,
    val present: Boolean = false,
    val verified: Boolean = false,
    val detail: String? = null,
)

data class MiniMaxH3AssetState(
    val phase: MiniMaxH3AssetPhase = MiniMaxH3AssetPhase.UNKNOWN,
    val components: List<MiniMaxH3ComponentState> = emptyList(),
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val message: String? = null,
    val errorCode: String? = null,
) {
    val ready: Boolean get() = phase == MiniMaxH3AssetPhase.READY
    val active: Boolean
        get() = phase == MiniMaxH3AssetPhase.CHECKING ||
            phase == MiniMaxH3AssetPhase.DOWNLOADING ||
            phase == MiniMaxH3AssetPhase.VERIFYING
}

object MiniMaxH3StyleLoraIds {
    const val DANCE_CHOREO: String = "dance_choreo"
    const val REALISM_PEOPLE: String = "realism_people"
    const val TIKTOK_V2: String = "tiktok_v2"

    val ORDERED: List<String> = listOf(DANCE_CHOREO, REALISM_PEOPLE, TIKTOK_V2)

    val DEFAULT_WEIGHTS: Map<String, Double> = mapOf(
        DANCE_CHOREO to 0.75,
        REALISM_PEOPLE to 0.65,
        TIKTOK_V2 to 0.55,
    )
}

interface MiniMaxH3AssetPort {
    fun observe(): Flow<MiniMaxH3AssetState>
    fun refresh()
    fun download()
    fun cancel()
    fun installedLoraPath(recipeId: String): String? = null
    fun installedStyleLoraPath(styleId: String): String? = null
    /** Deletes an optional non-required component file on explicit user request. */
    fun deleteOptionalComponent(componentId: String): Boolean = false
}
