package com.muyuchat.mca.video.settings

import android.content.Context
import com.muyuchat.feature.video.workspace.VideoExperimentalEnginePreference

/**
 * SharedPreferences store for the video-engine switch.
 *
 * Default is ON: a fresh install runs the external stable-diffusion.cpp engine. Turning the switch
 * off persists `false` and falls back to the built-in MCA engine. The switch only decides which
 * engine future submits freeze into their run snapshot.
 */
internal class VideoEnginePreferenceStore(context: Context) : VideoExperimentalEnginePreference {
    private val preferences = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun isExternalEngineEnabled(): Boolean =
        preferences.getBoolean(KEY_EXTERNAL_ENGINE, true)

    override fun setExternalEngineEnabled(enabled: Boolean) {
        preferences.edit().putBoolean(KEY_EXTERNAL_ENGINE, enabled).apply()
    }

    override fun isFullVaeEnabled(): Boolean =
        preferences.getBoolean(KEY_FULL_VAE, false)

    override fun setFullVaeEnabled(enabled: Boolean) {
        preferences.edit().putBoolean(KEY_FULL_VAE, enabled).apply()
    }

    override fun frameInterpolationFactor(): Int =
        preferences.getInt(KEY_INTERPOLATION_FACTOR, 1).let { if (it == 2 || it == 3) it else 1 }

    override fun setFrameInterpolationFactor(factor: Int) {
        val normalized = if (factor == 2 || factor == 3) factor else 1
        preferences.edit().putInt(KEY_INTERPOLATION_FACTOR, normalized).apply()
    }

    override fun vaeBackend(): String =
        normalizeAuxBackend(preferences.getString(KEY_VAE_BACKEND, "cpu"))

    override fun setVaeBackend(backend: String) {
        preferences.edit().putString(KEY_VAE_BACKEND, normalizeAuxBackend(backend)).apply()
    }

    override fun teBackend(): String =
        normalizeTeBackend(preferences.getString(KEY_TE_BACKEND, "auto"))

    override fun setTeBackend(backend: String) {
        preferences.edit().putString(KEY_TE_BACKEND, normalizeTeBackend(backend)).apply()
    }

    override fun cacheMode(): String =
        normalizeCacheMode(preferences.getString(KEY_CACHE_MODE, "disabled"))

    override fun setCacheMode(mode: String) {
        preferences.edit().putString(KEY_CACHE_MODE, normalizeCacheMode(mode)).apply()
    }

    fun cacheThreshold(): Double =
        preferences.getString(KEY_CACHE_THRESHOLD, null)?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.2

    fun setCacheThreshold(value: Double) {
        preferences.edit().putString(KEY_CACHE_THRESHOLD, value.toString()).apply()
    }

    fun cacheWarmup(): Int? =
        preferences.getString(KEY_CACHE_WARMUP, null)?.toIntOrNull()?.takeIf { it >= 0 }

    fun setCacheWarmup(steps: Int?) {
        val editor = preferences.edit()
        if (steps == null) editor.remove(KEY_CACHE_WARMUP) else editor.putString(KEY_CACHE_WARMUP, steps.coerceAtLeast(0).toString())
        editor.apply()
    }

    fun samplerOverride(): String =
        preferences.getString(KEY_SAMPLER_OVERRIDE, "").orEmpty().trim().lowercase()

    fun setSamplerOverride(sampler: String) {
        preferences.edit().putString(KEY_SAMPLER_OVERRIDE, sampler.trim().lowercase()).apply()
    }

    override fun cachedPromptSha256s(): Set<String> =
        preferences.getStringSet(KEY_CACHED_PROMPT_HASHES, emptySet()).orEmpty().toSet()

    override fun markPromptCached(sha256: String) {
        if (sha256.isBlank()) return
        val updated = LinkedHashSet(cachedPromptSha256s()).apply {
            remove(sha256)
            add(sha256)
            while (size > MAX_CACHED_PROMPT_HASHES) {
                val first = iterator().next()
                remove(first)
            }
        }
        preferences.edit().putStringSet(KEY_CACHED_PROMPT_HASHES, updated).apply()
    }

    override fun videoModelFamily(): String =
        if (preferences.getString(KEY_VIDEO_MODEL_FAMILY, "wan22").equals("minimax_h3", ignoreCase = true)) {
            "minimax_h3"
        } else {
            "wan22"
        }

    override fun setVideoModelFamily(family: String) {
        val normalized = if (family.equals("minimax_h3", ignoreCase = true)) "minimax_h3" else "wan22"
        preferences.edit().putString(KEY_VIDEO_MODEL_FAMILY, normalized).apply()
    }

    override fun miniMaxH3Recipe(): String =
        normalizeMiniMaxH3Recipe(preferences.getString(KEY_MMH3_RECIPE, "turbo_4step_r64"))

    override fun setMiniMaxH3Recipe(recipe: String) {
        preferences.edit().putString(KEY_MMH3_RECIPE, normalizeMiniMaxH3Recipe(recipe)).apply()
    }

    override fun miniMaxH3VaeMode(): String =
        normalizeMiniMaxH3VaeMode(preferences.getString(KEY_MMH3_VAE_MODE, "stock_36l"))

    override fun setMiniMaxH3VaeMode(mode: String) {
        preferences.edit().putString(KEY_MMH3_VAE_MODE, normalizeMiniMaxH3VaeMode(mode)).apply()
    }

    override fun miniMaxH3VaeBackend(): String =
        when (preferences.getString(KEY_MMH3_VAE_BACKEND, "htp")?.trim()?.lowercase()) {
            "cpu" -> "cpu"
            else -> "htp"
        }

    override fun setMiniMaxH3VaeBackend(backend: String) {
        val normalized = if (backend.equals("cpu", ignoreCase = true)) "cpu" else "htp"
        preferences.edit().putString(KEY_MMH3_VAE_BACKEND, normalized).apply()
    }

    private fun normalizeMiniMaxH3Recipe(raw: String?): String = when (raw?.trim()?.lowercase()) {
        "turbo_4step_v13" -> "turbo_4step_v13"
        "turbo_8step_v12" -> "turbo_8step_v12"
        "hyperflow_8step" -> "hyperflow_8step"
        else -> "turbo_4step_r64"
    }

    private fun normalizeMiniMaxH3VaeMode(raw: String?): String = when (raw?.trim()?.lowercase()) {
        "lightvae_12l" -> "lightvae_12l"
        else -> "stock_36l"
    }

    override fun miniMaxH3AudioEnabled(): Boolean =
        preferences.getBoolean(KEY_MMH3_AUDIO, true)

    override fun setMiniMaxH3AudioEnabled(enabled: Boolean) {
        preferences.edit().putBoolean(KEY_MMH3_AUDIO, enabled).apply()
    }

    override fun miniMaxH3Width(): Int =
        preferences.getInt(KEY_MMH3_WIDTH, 480).takeIf { it > 0 && it % 32 == 0 } ?: 480

    override fun miniMaxH3Height(): Int =
        preferences.getInt(KEY_MMH3_HEIGHT, 288).takeIf { it > 0 && it % 32 == 0 } ?: 288

    override fun setMiniMaxH3Resolution(width: Int, height: Int) {
        val w = width.takeIf { it > 0 && it % 32 == 0 } ?: 480
        val h = height.takeIf { it > 0 && it % 32 == 0 } ?: 288
        preferences.edit().putInt(KEY_MMH3_WIDTH, w).putInt(KEY_MMH3_HEIGHT, h).apply()
    }

    override fun miniMaxH3Frames(): Int =
        preferences.getInt(KEY_MMH3_FRAMES, 22).takeIf { it >= 5 && (it - 5) % 17 == 0 } ?: 22

    override fun setMiniMaxH3Frames(frames: Int) {
        val normalized = if (frames >= 5 && (frames - 5) % 17 == 0) frames else 22
        preferences.edit().putInt(KEY_MMH3_FRAMES, normalized).apply()
    }

    override fun miniMaxH3DitMode(): String = when (
        preferences.getString(KEY_MMH3_DIT_MODE, "q2_k_xl")?.trim()?.lowercase()
    ) {
        "flash_14b_q6k" -> "flash_14b_q6k"
        "flash_14b" -> "flash_14b"
        "q4_k" -> "q4_k"
        else -> "q2_k_xl"
    }

    override fun setMiniMaxH3DitMode(mode: String) {
        val normalized = when (mode.trim().lowercase()) {
            "flash_14b_q6k" -> "flash_14b_q6k"
            "flash_14b" -> "flash_14b"
            "q4_k" -> "q4_k"
            else -> "q2_k_xl"
        }
        preferences.edit().putString(KEY_MMH3_DIT_MODE, normalized).apply()
    }

    override fun miniMaxH3UpscaleMode(): String = when (
        preferences.getString(KEY_MMH3_UPSCALE_MODE, "off")?.trim()?.lowercase()
    ) {
        "esrgan_2x" -> "esrgan_2x"
        "esrgan_4x" -> "esrgan_4x"
        else -> "off"
    }

    override fun setMiniMaxH3UpscaleMode(mode: String) {
        val normalized = when (mode.trim().lowercase()) {
            "esrgan_2x" -> "esrgan_2x"
            "esrgan_4x" -> "esrgan_4x"
            else -> "off"
        }
        preferences.edit().putString(KEY_MMH3_UPSCALE_MODE, normalized).apply()
    }

    override fun miniMaxH3StyleLoras(): Set<String> =
        preferences.getStringSet(KEY_MMH3_STYLE_LORAS, emptySet()).orEmpty()
            .filterTo(mutableSetOf()) { it in com.muyuchat.core.video.contract.MiniMaxH3StyleLoraIds.DEFAULT_WEIGHTS }

    override fun setMiniMaxH3StyleLoras(ids: Set<String>) {
        val filtered = ids.filterTo(mutableSetOf()) {
            it in com.muyuchat.core.video.contract.MiniMaxH3StyleLoraIds.DEFAULT_WEIGHTS
        }
        preferences.edit().putStringSet(KEY_MMH3_STYLE_LORAS, filtered).apply()
    }

    override fun miniMaxH3FaceRestoreEnabled(): Boolean =
        preferences.getBoolean(KEY_MMH3_FACE_RESTORE, false)

    override fun setMiniMaxH3FaceRestoreEnabled(enabled: Boolean) {
        preferences.edit().putBoolean(KEY_MMH3_FACE_RESTORE, enabled).apply()
    }

    override fun miniMaxH3EndImageUri(): String? =
        preferences.getString(KEY_MMH3_END_IMAGE_URI, null)?.takeIf { it.isNotBlank() }

    override fun setMiniMaxH3EndImageUri(uri: String?) {
        val editor = preferences.edit()
        if (uri.isNullOrBlank()) editor.remove(KEY_MMH3_END_IMAGE_URI)
        else editor.putString(KEY_MMH3_END_IMAGE_URI, uri)
        editor.apply()
    }

    override fun miniMaxH3LongRunConfirmDismissed(): Boolean =
        preferences.getBoolean(KEY_MMH3_LONG_RUN_CONFIRM_DISMISSED, false)

    override fun setMiniMaxH3LongRunConfirmDismissed(dismissed: Boolean) {
        preferences.edit().putBoolean(KEY_MMH3_LONG_RUN_CONFIRM_DISMISSED, dismissed).apply()
    }

    override fun customLoraSelections(): String =
        preferences.getString(KEY_CUSTOM_LORA_SELECTIONS, "").orEmpty()

    override fun setCustomLoraSelections(encoded: String) {
        preferences.edit().putString(KEY_CUSTOM_LORA_SELECTIONS, encoded).apply()
    }

    override fun wan22DitQuant(): String =
        if (preferences.getString(KEY_WAN22_DIT_QUANT, "q4_0").equals("q4_k_m", ignoreCase = true)) {
            "q4_k_m"
        } else {
            "q4_0"
        }

    override fun setWan22DitQuant(quant: String) {
        val normalized = if (quant.trim().equals("q4_k_m", ignoreCase = true)) "q4_k_m" else "q4_0"
        preferences.edit().putString(KEY_WAN22_DIT_QUANT, normalized).apply()
    }

    override fun videoPostEnhanceEnabled(): Boolean =
        preferences.getBoolean(KEY_VIDEO_POST_ENHANCE, true)

    override fun setVideoPostEnhanceEnabled(enabled: Boolean) {
        preferences.edit().putBoolean(KEY_VIDEO_POST_ENHANCE, enabled).apply()
    }

    override fun preferHevcEncoding(): Boolean =
        preferences.getBoolean(KEY_PREFER_HEVC, false)

    override fun setPreferHevcEncoding(enabled: Boolean) {
        preferences.edit().putBoolean(KEY_PREFER_HEVC, enabled).apply()
    }

    private fun normalizeTeBackend(raw: String?): String = when (raw?.trim()?.lowercase()) {
        "cpu" -> "cpu"
        "htp" -> "htp"
        "gpu", "opencl" -> "gpu"
        else -> "auto"
    }

    private fun normalizeAuxBackend(raw: String?): String = when (raw?.trim()?.lowercase()) {
        "htp" -> "htp"
        "gpu", "opencl" -> "gpu"
        else -> "cpu"
    }

    private fun normalizeCacheMode(raw: String?): String = when (raw?.trim()?.lowercase()) {
        "easycache", "dbcache", "cachedit", "spectrum" -> raw.trim().lowercase()
        else -> "disabled"
    }

    companion object {
        const val PREFS_NAME: String = "mca_video_settings"
        const val KEY_EXTERNAL_ENGINE: String = "external_engine_enabled"
        const val KEY_FULL_VAE: String = "full_vae_enabled"
        const val KEY_INTERPOLATION_FACTOR: String = "frame_interpolation_factor"
        const val KEY_VAE_BACKEND: String = "vae_backend"
        const val KEY_TE_BACKEND: String = "te_backend"
        const val KEY_CACHE_MODE: String = "cache_mode"
        const val KEY_CACHE_THRESHOLD: String = "cache_threshold"
        const val KEY_CACHE_WARMUP: String = "cache_warmup"
        const val KEY_SAMPLER_OVERRIDE: String = "sampler_override"
        const val KEY_CACHED_PROMPT_HASHES: String = "cached_prompt_hashes"
        const val KEY_VIDEO_MODEL_FAMILY: String = "video_model_family"
        const val KEY_MMH3_RECIPE: String = "minimax_h3_recipe"
        const val KEY_MMH3_VAE_MODE: String = "minimax_h3_vae_mode"
        const val KEY_MMH3_VAE_BACKEND: String = "minimax_h3_vae_backend"
        const val KEY_MMH3_AUDIO: String = "minimax_h3_audio_enabled"
        const val KEY_MMH3_WIDTH: String = "minimax_h3_width"
        const val KEY_MMH3_HEIGHT: String = "minimax_h3_height"
        const val KEY_MMH3_FRAMES: String = "minimax_h3_frames"
        const val KEY_MMH3_DIT_MODE: String = "minimax_h3_dit_mode"
        const val KEY_MMH3_UPSCALE_MODE: String = "minimax_h3_upscale_mode"
        const val KEY_MMH3_STYLE_LORAS: String = "minimax_h3_style_loras"
        const val KEY_MMH3_FACE_RESTORE: String = "minimax_h3_face_restore"
        const val KEY_MMH3_END_IMAGE_URI: String = "minimax_h3_end_image_uri"
        const val KEY_MMH3_LONG_RUN_CONFIRM_DISMISSED: String = "minimax_h3_long_run_confirm_dismissed"
        const val KEY_CUSTOM_LORA_SELECTIONS: String = "custom_lora_selections"
        const val KEY_WAN22_DIT_QUANT: String = "wan22_dit_quant"
        const val KEY_VIDEO_POST_ENHANCE: String = "video_post_enhance_enabled"
        const val KEY_PREFER_HEVC: String = "video_prefer_hevc"
        private const val MAX_CACHED_PROMPT_HASHES = 64
    }
}
