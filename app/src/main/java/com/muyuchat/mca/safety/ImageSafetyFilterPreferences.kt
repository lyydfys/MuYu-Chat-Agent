package com.muyuchat.mca.safety

import android.content.Context
import android.content.SharedPreferences
import com.muyuchat.mca.storage.ModelStorageLocationStore

internal enum class SafetyFilterAction(val wireName: String) {
    BLUR("blur"),
    BLOCK_PLACEHOLDER("block_placeholder");

    companion object {
        fun fromWireName(raw: String?): SafetyFilterAction =
            entries.firstOrNull { it.wireName.equals(raw?.trim(), ignoreCase = true) } ?: BLUR
    }
}

internal data class ImageSafetyFilterConfig(
    val enabled: Boolean = false,
    val threshold: Float = DEFAULT_THRESHOLD,
    val action: SafetyFilterAction = SafetyFilterAction.BLUR,
    val modelPath: String = ""
) {
    companion object {
        const val DEFAULT_THRESHOLD = 0.70f
        const val MIN_THRESHOLD = 0.30f
        const val MAX_THRESHOLD = 0.95f

        fun clampThreshold(value: Float): Float =
            if (!value.isFinite()) DEFAULT_THRESHOLD else value.coerceIn(MIN_THRESHOLD, MAX_THRESHOLD)
    }
}

/**
 * Stores user preferences for the optional Apache-2.0 OpenNSFW2 local image safety filter.
 * Strictly default OFF so normal image generation behavior is unchanged unless opted in.
 */
internal class ImageSafetyFilterPreferences(
    private val appContext: Context?,
    private val prefsOverride: SharedPreferences? = null,
    private val defaultModelPathOverride: String? = null
) {
    constructor(appContext: Context) : this(appContext.applicationContext, null, null)

    @Volatile
    private var fallbackEnabled: Boolean = false

    @Volatile
    private var fallbackThreshold: Float = ImageSafetyFilterConfig.DEFAULT_THRESHOLD

    @Volatile
    private var fallbackAction: SafetyFilterAction = SafetyFilterAction.BLUR

    @Volatile
    private var fallbackCustomModelPath: String = ""

    private val prefs: SharedPreferences?
        get() = prefsOverride
            ?: appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun defaultModelPath(): String {
        defaultModelPathOverride?.let { return it }
        val ctx = appContext ?: return ""
        val managedRoot = ModelStorageLocationStore(ctx).internalImageModelsDir()
        return java.io.File(managedRoot, "safety/open_nsfw2.mnn").absolutePath
    }

    fun load(): ImageSafetyFilterConfig {
        val store = prefs ?: return ImageSafetyFilterConfig(
            enabled = fallbackEnabled,
            threshold = ImageSafetyFilterConfig.clampThreshold(fallbackThreshold),
            action = fallbackAction,
            modelPath = fallbackCustomModelPath.ifBlank { defaultModelPath() }
        )
        return ImageSafetyFilterConfig(
            enabled = store.getBoolean(KEY_ENABLED, false),
            threshold = ImageSafetyFilterConfig.clampThreshold(
                store.getFloat(KEY_THRESHOLD, ImageSafetyFilterConfig.DEFAULT_THRESHOLD)
            ),
            action = SafetyFilterAction.fromWireName(store.getString(KEY_ACTION, SafetyFilterAction.BLUR.wireName)),
            modelPath = store.getString(KEY_MODEL_PATH, null).orEmpty().ifBlank { defaultModelPath() }
        )
    }

    fun setEnabled(enabled: Boolean) {
        fallbackEnabled = enabled
        prefs?.edit()?.putBoolean(KEY_ENABLED, enabled)?.apply()
    }

    fun setThreshold(threshold: Float) {
        val clamped = ImageSafetyFilterConfig.clampThreshold(threshold)
        fallbackThreshold = clamped
        prefs?.edit()?.putFloat(KEY_THRESHOLD, clamped)?.apply()
    }

    fun setAction(action: SafetyFilterAction) {
        fallbackAction = action
        prefs?.edit()?.putString(KEY_ACTION, action.wireName)?.apply()
    }

    fun setModelPath(path: String) {
        val trimmed = path.trim()
        fallbackCustomModelPath = trimmed
        prefs?.edit()?.putString(KEY_MODEL_PATH, trimmed)?.apply()
    }

    companion object {
        internal const val PREFS_NAME = "mca_image_safety_filter_prefs"
        internal const val KEY_ENABLED = "safety_filter_enabled"
        internal const val KEY_THRESHOLD = "safety_filter_threshold"
        internal const val KEY_ACTION = "safety_filter_action"
        internal const val KEY_MODEL_PATH = "safety_filter_model_path"
    }
}
