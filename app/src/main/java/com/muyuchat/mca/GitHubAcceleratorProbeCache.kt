package com.muyuchat.mca

import android.content.SharedPreferences

/**
 * Measurement cache seam (SP-UPDATE-ACCEL): production backs it with the `mca_app_updates_v1`
 * preferences file, tests use an in-memory fake. The encoded format is owned by
 * `GitHubAcceleratorProbeCacheCodec.kt`; this file only provides the storage boundary so the
 * prober never depends on Android preferences directly.
 */
internal interface GitHubAcceleratorProbeCache {
    fun read(key: String): String?
    fun write(key: String, value: String)
}

internal object NoOpGitHubAcceleratorProbeCache : GitHubAcceleratorProbeCache {
    override fun read(key: String): String? = null
    override fun write(key: String, value: String) = Unit
}

internal class SharedPreferencesGitHubAcceleratorProbeCache(
    private val preferences: SharedPreferences
) : GitHubAcceleratorProbeCache {
    override fun read(key: String): String? = preferences.getString(key, null)

    override fun write(key: String, value: String) {
        preferences.edit().putString(key, value).apply()
    }
}
