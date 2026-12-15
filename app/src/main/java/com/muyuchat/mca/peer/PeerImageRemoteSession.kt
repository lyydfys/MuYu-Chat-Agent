package com.muyuchat.mca.peer

import android.content.Context
import android.content.SharedPreferences
import java.net.URI
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class PeerImageRemoteConfig(
    val enabled: Boolean = false,
    val baseUrl: String = "",
    val apiKey: String = "",
    val remoteModelId: String? = null,
    val remoteUpscalerId: String? = null
) {
    val active: Boolean
        get() = enabled && baseUrl.isNotBlank()

    fun hostLabel(): String = runCatching {
        val uri = URI(baseUrl)
        if (uri.port > 0) "${uri.host}:${uri.port}" else uri.host
    }.getOrNull()?.takeIf(String::isNotBlank) ?: baseUrl
}

/**
 * Persists LAN peer takeover settings inside the existing `mca_api` SharedPreferences file so no
 * extra preference file is introduced. Process-wide singleton keeps UI status chips and
 * LocalImageWorkerClient routing consistent without adding fields to CoordinatorHost/ViewModel.
 */
internal object PeerImageRemoteSession {
    private const val API_PREFERENCES = "mca_api"
    private const val KEY_ENABLED = "peer_remote_image_enabled"
    private const val KEY_BASE_URL = "peer_remote_image_base_url"
    private const val KEY_API_KEY = "peer_remote_image_api_key"
    private const val KEY_REMOTE_MODEL_ID = "peer_remote_image_model_id"
    private const val KEY_REMOTE_UPSCALER_ID = "peer_remote_image_upscaler_id"

    private val lock = Any()
    private val _state = MutableStateFlow(PeerImageRemoteConfig())
    val state: StateFlow<PeerImageRemoteConfig> = _state.asStateFlow()

    @Volatile
    private var initializedFromPrefs: Boolean = false

    fun currentIfInitialized(): PeerImageRemoteConfig? =
        if (initializedFromPrefs) _state.value else null

    fun snapshot(context: Context): PeerImageRemoteConfig {
        ensureLoaded(context.getSharedPreferences(API_PREFERENCES, Context.MODE_PRIVATE))
        return _state.value
    }

    fun snapshotFromPrefs(prefs: SharedPreferences): PeerImageRemoteConfig {
        ensureLoaded(prefs)
        return _state.value
    }

    fun activate(
        context: Context,
        baseUrl: String,
        apiKey: String,
        remoteModelId: String? = null,
        remoteUpscalerId: String? = null
    ): PeerImageRemoteConfig = activateWithPrefs(
        prefs = context.getSharedPreferences(API_PREFERENCES, Context.MODE_PRIVATE),
        baseUrl = baseUrl,
        apiKey = apiKey,
        remoteModelId = remoteModelId,
        remoteUpscalerId = remoteUpscalerId
    )

    internal fun activateWithPrefs(
        prefs: SharedPreferences,
        baseUrl: String,
        apiKey: String,
        remoteModelId: String? = null,
        remoteUpscalerId: String? = null
    ): PeerImageRemoteConfig {
        val cleanUrl = baseUrl.trim().trimEnd('/')
        require(cleanUrl.startsWith("http://") || cleanUrl.startsWith("https://")) {
            "Peer host URL must start with http:// or https://"
        }
        val next = PeerImageRemoteConfig(
            enabled = true,
            baseUrl = cleanUrl,
            apiKey = apiKey.trim(),
            remoteModelId = remoteModelId?.trim()?.takeIf(String::isNotBlank),
            remoteUpscalerId = remoteUpscalerId?.trim()?.takeIf(String::isNotBlank)
        )
        synchronized(lock) {
            writeToPrefs(prefs, next)
            _state.value = next
            initializedFromPrefs = true
        }
        return next
    }

    fun selectRemoteTargets(
        context: Context,
        remoteModelId: String?,
        remoteUpscalerId: String?
    ): PeerImageRemoteConfig {
        val prefs = context.getSharedPreferences(API_PREFERENCES, Context.MODE_PRIVATE)
        synchronized(lock) {
            ensureLoaded(prefs)
            val next = _state.value.copy(
                remoteModelId = remoteModelId?.trim()?.takeIf(String::isNotBlank),
                remoteUpscalerId = remoteUpscalerId?.trim()?.takeIf(String::isNotBlank)
            )
            writeToPrefs(prefs, next)
            _state.value = next
            return next
        }
    }

    fun deactivate(context: Context): PeerImageRemoteConfig =
        deactivateWithPrefs(context.getSharedPreferences(API_PREFERENCES, Context.MODE_PRIVATE))

    internal fun deactivateWithPrefs(prefs: SharedPreferences): PeerImageRemoteConfig {
        synchronized(lock) {
            ensureLoaded(prefs)
            val next = _state.value.copy(enabled = false)
            writeToPrefs(prefs, next)
            _state.value = next
            initializedFromPrefs = true
            return next
        }
    }

    internal fun resetForTest() {
        synchronized(lock) {
            _state.value = PeerImageRemoteConfig()
            initializedFromPrefs = false
        }
    }

    private fun ensureLoaded(prefs: SharedPreferences) {
        if (initializedFromPrefs) return
        synchronized(lock) {
            if (initializedFromPrefs) return
            val enabled = prefs.getBoolean(KEY_ENABLED, false)
            val baseUrl = prefs.getString(KEY_BASE_URL, "").orEmpty().trim().trimEnd('/')
            val apiKey = prefs.getString(KEY_API_KEY, "").orEmpty().trim()
            val modelId = prefs.getString(KEY_REMOTE_MODEL_ID, null)?.trim()?.takeIf(String::isNotBlank)
            val upscalerId = prefs.getString(KEY_REMOTE_UPSCALER_ID, null)?.trim()?.takeIf(String::isNotBlank)
            _state.value = PeerImageRemoteConfig(
                enabled = enabled && baseUrl.isNotBlank(),
                baseUrl = baseUrl,
                apiKey = apiKey,
                remoteModelId = modelId,
                remoteUpscalerId = upscalerId
            )
            initializedFromPrefs = true
        }
    }

    private fun writeToPrefs(prefs: SharedPreferences, cfg: PeerImageRemoteConfig) {
        prefs.edit()
            .putBoolean(KEY_ENABLED, cfg.enabled)
            .putString(KEY_BASE_URL, cfg.baseUrl)
            .putString(KEY_API_KEY, cfg.apiKey)
            .apply {
                if (cfg.remoteModelId != null) putString(KEY_REMOTE_MODEL_ID, cfg.remoteModelId)
                else remove(KEY_REMOTE_MODEL_ID)
                if (cfg.remoteUpscalerId != null) putString(KEY_REMOTE_UPSCALER_ID, cfg.remoteUpscalerId)
                else remove(KEY_REMOTE_UPSCALER_ID)
            }
            .commit()
    }
}
