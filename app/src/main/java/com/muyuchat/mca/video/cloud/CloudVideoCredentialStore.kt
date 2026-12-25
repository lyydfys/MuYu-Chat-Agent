package com.muyuchat.mca.video.cloud

import android.content.Context
import com.muyuchat.mca.KeystoreCredentialCrypto
import com.muyuchat.core.video.contract.CloudVideoConfig
import com.muyuchat.core.video.contract.CloudVideoProtocol

/**
 * Persists Cloud Video API configuration with strict secret isolation:
 * - Non-secret settings (protocol, baseUrl, modelId, custom paths) live in `mca_video_settings`.
 * - API keys live in an isolated preference file (`mca_video_cloud_secrets`) and are never
 *   written to Room, workflow documents, run snapshots, logs, or share bundles.
 */
internal class CloudVideoCredentialStore(context: Context) {
    private val settingsPrefs = context.applicationContext.getSharedPreferences(
        SETTINGS_PREFS,
        Context.MODE_PRIVATE,
    )
    private val secretPrefs = context.applicationContext.getSharedPreferences(
        SECRETS_PREFS,
        Context.MODE_PRIVATE,
    )

    @Synchronized
    fun load(): CloudVideoConfig {
        val protocol = CloudVideoProtocol.fromIdOrDefault(
            settingsPrefs.getString(KEY_PROTOCOL, CloudVideoProtocol.OPENAI_COMPATIBLE.id),
        )
        val baseUrl = settingsPrefs.getString(KEY_BASE_URL, null)
            ?.takeIf { it.isNotBlank() }
            ?: protocol.defaultBaseUrl
        val modelId = settingsPrefs.getString(KEY_MODEL_ID, null)
            ?.takeIf { it.isNotBlank() }
            ?: protocol.defaultModelId
        val customSubmitPath = settingsPrefs.getString(KEY_CUSTOM_SUBMIT_PATH, null)
            ?.takeIf { it.isNotBlank() }
            ?: "/videos/generations"
        val customStatusPath = settingsPrefs.getString(KEY_CUSTOM_STATUS_PATH, null)
            ?.takeIf { it.isNotBlank() }
            ?: "/videos/generations/{id}"
        val config = CloudVideoConfig(
            protocol = protocol,
            baseUrl = baseUrl,
            modelId = modelId,
            customSubmitPath = customSubmitPath,
            customStatusPathTemplate = customStatusPath,
        )
        val scope = config.credentialScope
        val legacy = secretPrefs.getString(KEY_API_KEY, null)
        if (legacy != null) {
            // Replace the old value atomically. Never associate it with a later endpoint.
            runCatching { writeSecret(scope, legacy) }
            return config.copy(apiKey = legacy)
        }
        val encrypted = secretPrefs.getString("cipher", null) ?: return config
        val iv = secretPrefs.getString("iv", null) ?: return config
        val secret = runCatching {
            KeystoreCredentialCrypto.decrypt(encrypted, iv, ALIAS)
                .takeIf { it.startsWith(scope + "\n") }?.substring(scope.length + 1)
        }.getOrNull()
        return config.copy(apiKey = secret.orEmpty())
    }

    private fun writeSecret(scope: String, value: String) {
        val editor = secretPrefs.edit().remove(KEY_API_KEY)
        if (value.isBlank()) {
            editor.remove("cipher").remove("iv")
        } else {
            val pair = checkNotNull(KeystoreCredentialCrypto.encrypt("$scope\n${value.trim()}", ALIAS))
            editor.putString("cipher", pair.first).putString("iv", pair.second)
        }
        check(editor.commit()) { "Could not save video credential" }
    }

    @Synchronized
    fun save(config: CloudVideoConfig) {
        require(config.baseUrl.none { it.isISOControl() } &&
            '?' !in config.baseUrl && '#' !in config.baseUrl && '@' !in config.baseUrl) {
            "Use the API key field for credentials"
        }
        writeSecret(config.credentialScope, config.apiKey)
        settingsPrefs.edit()
            .putString(KEY_PROTOCOL, config.protocol.id)
            .putString(KEY_BASE_URL, config.baseUrl.trim())
            .putString(KEY_MODEL_ID, config.modelId.trim())
            .putString(KEY_CUSTOM_SUBMIT_PATH, config.customSubmitPath.trim())
            .putString(KEY_CUSTOM_STATUS_PATH, config.customStatusPathTemplate.trim())
            .apply()
    }

    companion object {
        private const val ALIAS = "mca_video_cloud_v1"
        private const val SETTINGS_PREFS = "mca_video_settings"
        private const val SECRETS_PREFS = "mca_video_cloud_secrets"
        private const val KEY_PROTOCOL = "cloud_video_protocol"
        private const val KEY_BASE_URL = "cloud_video_base_url"
        private const val KEY_MODEL_ID = "cloud_video_model_id"
        private const val KEY_CUSTOM_SUBMIT_PATH = "cloud_video_custom_submit_path"
        private const val KEY_CUSTOM_STATUS_PATH = "cloud_video_custom_status_path"
        private const val KEY_API_KEY = "cloud_video_api_key"
    }
}
