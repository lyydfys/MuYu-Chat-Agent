package com.muyuchat.feature.video.workspace

/**
 * Persistence seam for the video-backend switch.
 *
 * The composition root owns the concrete store (SharedPreferences) so the page state holder stays
 * free of Android context, and the default is ON: the external engine is the product path while
 * the built-in MCA engine remains the fallback when the user turns the switch off. The value only
 * decides which engine future submits freeze into their run snapshot; it never rewrites history.
 */
interface VideoExperimentalEnginePreference {
    fun isExternalEngineEnabled(): Boolean

    fun setExternalEngineEnabled(enabled: Boolean)

    /**
     * Full Wan VAE decode (spatial-tiled). On by default: it is the product decode path (~30-40
     * minutes per 480p clip) and the user can switch back to the TAE head (~6 minutes).
     */
    fun isFullVaeEnabled(): Boolean = true

    fun setFullVaeEnabled(enabled: Boolean) {}

    /**
     * Post-decode RIFE frame interpolation multiplier (`1` = off, `2` = 2x, `3` = 3x).
     * Device-local preference; applies only when the verified RIFE ONNX model is installed.
     */
    fun frameInterpolationFactor(): Int = 1

    fun setFrameInterpolationFactor(factor: Int) {}

    /**
     * Optional device-local overrides used for backend/cache tuning experiments without changing
     * frozen workflow documents. Empty / "cpu" / "disabled" preserve baseline behavior.
     */
    fun vaeBackend(): String = "cpu"

    fun setVaeBackend(backend: String) {}

    fun teBackend(): String = "auto"

    fun setTeBackend(backend: String) {}

    fun cacheMode(): String = "disabled"

    fun setCacheMode(mode: String) {}

    fun cachedPromptSha256s(): Set<String> = emptySet()

    fun markPromptCached(sha256: String) {}

    /**
     * Device-local model family selector in Advanced Mode (`"wan22"` default | `"minimax_h3"`).
     * Simple Mode always stays on Wan 2.2 TI2V-5B regardless of this value.
     */
    fun videoModelFamily(): String = "wan22"

    fun setVideoModelFamily(family: String) {}

    /**
     * MiniMax-H3 quality/speed recipe:
     * `"turbo_4step_v13"` | `"turbo_8step_v12"` | `"turbo_4step_r64"` (default) | `"hyperflow_8step"`.
     */
    fun miniMaxH3Recipe(): String = "turbo_4step_r64"

    fun setMiniMaxH3Recipe(recipe: String) {}

    /** MiniMax-H3 VideoVAE decoder mode (`"auto"` default | `"lightvae_12l"` | `"stock_36l"`). */
    fun miniMaxH3VaeMode(): String = "auto"

    fun setMiniMaxH3VaeMode(mode: String) {}

    /** MiniMax-H3 VideoVAE backend (`"htp"` default with runtime CPU fallback | `"cpu"`). */
    fun miniMaxH3VaeBackend(): String = "htp"

    fun setMiniMaxH3VaeBackend(backend: String) {}

    /** Optional synchronized 32 kHz stereo AAC audio track for MiniMax-H3 runs. */
    fun miniMaxH3AudioEnabled(): Boolean = true

    fun setMiniMaxH3AudioEnabled(enabled: Boolean) {}

    fun miniMaxH3Width(): Int = 480

    fun miniMaxH3Height(): Int = 288

    fun setMiniMaxH3Resolution(width: Int, height: Int) {}

    fun miniMaxH3Frames(): Int = 22

    fun setMiniMaxH3Frames(frames: Int) {}

    /** Optional MiniMax-H3 DiT selector (`"q2_k_xl"` default | `"q4_k"` | `"flash_14b"`). */
    fun miniMaxH3DitMode(): String = "q2_k_xl"

    fun setMiniMaxH3DitMode(mode: String) {}

    /** Optional post-decode Real-ESRGAN video upscaler (`"off"` default | `"esrgan_2x"` | `"esrgan_4x"`). */
    fun miniMaxH3UpscaleMode(): String = "off"

    fun setMiniMaxH3UpscaleMode(mode: String) {}

    /** Optional auxiliary MiniMax-H3 style/motion LoRA IDs stacked after the recipe Turbo LoRA. */
    fun miniMaxH3StyleLoras(): Set<String> = emptySet()

    fun setMiniMaxH3StyleLoras(ids: Set<String>) {}

    /** Optional CodeFormer + YuNet face restoration post-pass for MiniMax-H3. */
    fun miniMaxH3FaceRestoreEnabled(): Boolean = false

    fun setMiniMaxH3FaceRestoreEnabled(enabled: Boolean) {}

    /** Optional end-frame content URI / file path for MiniMax-H3 FL2VA interpolation. */
    fun miniMaxH3EndImageUri(): String? = null

    fun setMiniMaxH3EndImageUri(uri: String?) {}

    /** Advisory long-run confirmation dismissal (never blocks execution). */
    fun miniMaxH3LongRunConfirmDismissed(): Boolean = false

    fun setMiniMaxH3LongRunConfirmDismissed(dismissed: Boolean) {}

    /** Ordered custom/imported LoRA selections encoded via VideoLoraSelectionCodec. */
    fun customLoraSelections(): String = ""

    fun setCustomLoraSelections(encoded: String) {}

    /** Wan 2.2 DiT quantization selector (`"q4_0"` default | `"q4_k_m"` higher precision). */
    fun wan22DitQuant(): String = "q4_0"

    fun setWan22DitQuant(quant: String) {}

    /** Lightweight post-decode temporal deflicker + edge-aware sharpen for TAEHV runs. */
    fun videoPostEnhanceEnabled(): Boolean = true

    fun setVideoPostEnhanceEnabled(enabled: Boolean) {}

    /** Prefer HEVC (H.265) hardware MP4 encoding when available, falling back to H.264 High Profile. */
    fun preferHevcEncoding(): Boolean = false

    fun setPreferHevcEncoding(enabled: Boolean) {}
}
