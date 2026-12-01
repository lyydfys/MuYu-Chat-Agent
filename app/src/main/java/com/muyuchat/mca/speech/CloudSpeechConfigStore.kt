package com.muyuchat.mca.speech

import android.content.Context
import com.muyuchat.mca.CredentialSaveResult
import com.muyuchat.mca.CredentialWrite
import com.muyuchat.mca.KeystoreCredentialCrypto
import com.muyuchat.mca.planCredentialWrite

/**
 * The cloud-speech configuration as it is stored, before style resolution.
 *
 * This is the value the independent store reads back. It is deliberately a plain data class with
 * defaults equal to "fresh install": no switch, no address, no key, the conservative
 * audio-interface model/voice names and the default [CloudSpeechStylePreference.AUDIO]. A missing
 * preference key therefore decodes to exactly this value, which is the documented upgrade path:
 * users who never opened this page stay unconfigured and both switches stay off.
 */
internal data class CloudSpeechStoredConfig(
    /** Base URL of the speech gateway; empty means "not configured". */
    val baseUrl: String = "",
    /** Decrypted API key; empty means "missing key". Never logged or rendered as plaintext. */
    val apiKey: String = "",
    val asrEnabled: Boolean = false,
    val asrModel: String = CloudSpeechPreference.DEFAULT_ASR_MODEL,
    val ttsEnabled: Boolean = false,
    val ttsModel: String = CloudSpeechPreference.DEFAULT_TTS_MODEL,
    val ttsVoice: String = CloudSpeechPreference.DEFAULT_TTS_VOICE,
    /**
     * Interface-style choice. The preference key is still `protocol` (rename of the key would lose
     * existing choices); legacy values `auto`/`openai`/`mimo` are accepted on read, see
     * [CloudSpeechStylePreference.fromWire].
     */
    val style: CloudSpeechStylePreference = CloudSpeechStylePreference.default
)

/**
 * Anything that can produce a [CloudSpeechStoredConfig].
 *
 * [CloudSpeechRuntime.configOf] takes this instead of a `CloudApiConfig` + preference pair: the
 * cloud-speech feature must read **only** its own store, and a single narrow source makes that a
 * type-level rule rather than a convention. Tests use a trivial fake source, so the runtime criteria
 * stay JVM-only and never need Robolectric.
 */
internal fun interface CloudSpeechConfigSource {
    fun read(): CloudSpeechStoredConfig
}

/**
 * The storage seam of [CloudSpeechConfigStore].
 *
 * Mirrors the existing preference-store seams (`SpeechVoiceStore` / `SpeechTierStore`): Android
 * types stay in the production adapter, so normalisation, repair and credential policy are
 * testable as plain JVM code. [encrypt]/[decrypt] are separate because they belong to the platform
 * (Keystore) and a fake can model them without pulling in Android.
 */
internal interface CloudSpeechConfigStorage {
    fun read(key: String): String?
    fun write(key: String, value: String?)

    /** Encrypt a non-blank value; `null` when the platform keystore cannot produce a usable pair. */
    fun encrypt(plaintext: String): Pair<String, String>?

    /** Decrypt a stored pair. Throws on unreadable/tampered data; the store treats that as no key. */
    fun decrypt(cipherText: String, iv: String): String
}

/**
 * Production adapter: the **independent** file `mca_cloud_speech.xml`.
 *
 * The file name is an upgrade contract of its own: the cloud-speech credential must never live in
 * `mca_cloud_api.xml` (cloud chat/image) or `mca_speech.xml` (offline voice preferences), because
 * those are different owners with different rotation and different backup/privacy semantics. Writing
 * a dedicated file is what makes "the chat configuration is byte-for-byte unchanged" checkable.
 *
 * The API key is encrypted with the shared [KeystoreCredentialCrypto] (AES/GCM + Android Keystore)
 * under [KeystoreCredentialCrypto.CLOUD_SPEECH_KEYSTORE_ALIAS]. The mechanism is the pre-existing
 * one; only the alias is new, so rotating/clearing this credential cannot touch the chat key.
 */
internal class SharedPreferencesCloudSpeechConfigStorage(
    context: Context
) : CloudSpeechConfigStorage {

    private val preferences = context.applicationContext
        .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override fun read(key: String): String? = preferences.getString(key, null)

    override fun write(key: String, value: String?) {
        preferences.edit().apply {
            if (value == null) remove(key) else putString(key, value)
        }.apply()
    }

    override fun encrypt(plaintext: String): Pair<String, String>? =
        KeystoreCredentialCrypto.encrypt(plaintext, KeystoreCredentialCrypto.CLOUD_SPEECH_KEYSTORE_ALIAS)

    override fun decrypt(cipherText: String, iv: String): String =
        KeystoreCredentialCrypto.decrypt(
            cipherText,
            iv,
            KeystoreCredentialCrypto.CLOUD_SPEECH_KEYSTORE_ALIAS
        )

    internal companion object {
        /** Dedicated file: never `mca_cloud_api`. */
        const val PREFERENCES_NAME: String = "mca_cloud_speech"
    }
}

/**
 * The **single write entry** for cloud-speech configuration (`mca_cloud_speech.xml`).
 *
 * ## Ownership
 *
 * Base URL, API key, interface style, ASR/TTS model, voice and the two switches live here and
 * nowhere else. `CloudApiStore` (`mca_cloud_api.xml`) is never read or written by this class: the
 * speech credential is independent from the chat/image credential, which is a product requirement.
 * A speech write (including the「获取音色」preference write) therefore cannot change the chat address
 * or the chat key.
 *
 * ## Fault tolerance (same semantics as the other `Speech*` stores)
 *
 * - missing key (fresh install / pre-feature upgrade) → defaults, and **nothing is written back**,
 *   so reading never fabricates a "user chose this" record;
 * - empty/whitespace/unknown values → fall back to the field default; recognised-but-non-canonical
 *   values (`" TRUE "`, `"  CHAT  "`, `"  alloy  "`) are repaired in place exactly once;
 * - legacy interface-style values (`auto`/`openai`/`mimo`) keep the user's intent and are rewritten
 *   to the canonical `audio`/`chat` once, on the first read after the upgrade;
 * - an unreadable credential decrypts to an empty key (treated as "missing key") instead of crashing;
 * - no method throws for bad data; the app must start after an upgrade even with a damaged file.
 *
 * ## Credentials
 *
 * [writeApiKey] routes through [planCredentialWrite]: blank clears every stored form, a failed
 * encryption writes nothing and never degrades to plaintext, and a written pair is read back before
 * the save is reported as durable. The plaintext key never reaches a preference slot, a log or a
 * UI state.
 */
internal class CloudSpeechConfigStore(
    private val storage: CloudSpeechConfigStorage
) : CloudSpeechConfigSource {

    constructor(context: Context) : this(SharedPreferencesCloudSpeechConfigStorage(context))

    override fun read(): CloudSpeechStoredConfig {
        val rawAsrEnabled = storage.read(KEY_ASR_ENABLED)
        val rawTtsEnabled = storage.read(KEY_TTS_ENABLED)
        val rawAsrModel = storage.read(KEY_ASR_MODEL)
        val rawTtsModel = storage.read(KEY_TTS_MODEL)
        val rawVoice = storage.read(KEY_VOICE)
        val rawProtocol = storage.read(KEY_PROTOCOL)
        val rawBaseUrl = storage.read(KEY_BASE_URL)

        val snapshot = CloudSpeechStoredConfig(
            baseUrl = normalizeBaseUrl(rawBaseUrl),
            apiKey = readApiKey(),
            asrEnabled = CloudSpeechPreference.parseSwitch(rawAsrEnabled),
            asrModel = CloudSpeechPreference.normalizeField(
                rawAsrModel,
                CloudSpeechPreference.DEFAULT_ASR_MODEL
            ),
            ttsEnabled = CloudSpeechPreference.parseSwitch(rawTtsEnabled),
            ttsModel = CloudSpeechPreference.normalizeField(
                rawTtsModel,
                CloudSpeechPreference.DEFAULT_TTS_MODEL
            ),
            ttsVoice = CloudSpeechPreference.normalizeField(
                rawVoice,
                CloudSpeechPreference.DEFAULT_TTS_VOICE
            ),
            style = CloudSpeechStylePreference.fromWire(rawProtocol)
        )

        // Missing key = fresh install: never write. A present but non-canonical value is repaired
        // once, so the next read parses a clean file instead of re-decoding the same bad value.
        if (rawBaseUrl != null && rawBaseUrl != snapshot.baseUrl) writeBaseUrl(snapshot.baseUrl)
        if (rawAsrEnabled != null &&
            rawAsrEnabled != CloudSpeechPreference.encodeSwitch(snapshot.asrEnabled)
        ) {
            writeAsrEnabled(snapshot.asrEnabled)
        }
        if (rawTtsEnabled != null &&
            rawTtsEnabled != CloudSpeechPreference.encodeSwitch(snapshot.ttsEnabled)
        ) {
            writeTtsEnabled(snapshot.ttsEnabled)
        }
        if (rawAsrModel != null && rawAsrModel != snapshot.asrModel) writeAsrModel(snapshot.asrModel)
        if (rawTtsModel != null && rawTtsModel != snapshot.ttsModel) writeTtsModel(snapshot.ttsModel)
        if (rawVoice != null && rawVoice != snapshot.ttsVoice) writeVoice(snapshot.ttsVoice)
        val canonicalStyle = CloudSpeechStylePreference.toWire(snapshot.style)
        if (rawProtocol != null && rawProtocol != canonicalStyle) writeStyle(snapshot.style)
        return snapshot
    }

    /** Replace the gateway Base URL. Empty/blank is stored as empty ("not configured"). */
    fun writeBaseUrl(baseUrl: String) {
        storage.write(KEY_BASE_URL, normalizeBaseUrl(baseUrl))
    }

    /**
     * Persist the API key, encrypted, and report a typed outcome.
     *
     * Never writes plaintext: a blank key clears the cipher/iv pair, an encryption failure writes
     * nothing, and a stored pair is read back and compared before [CredentialSaveResult.Stored] is
     * returned.
     */
    fun writeApiKey(apiKey: String): CredentialSaveResult =
        when (val write = planCredentialWrite(apiKey.trim(), storage::encrypt)) {
            CredentialWrite.Clear -> {
                clearApiKey()
                CredentialSaveResult.Cleared
            }

            is CredentialWrite.Store -> {
                storage.write(KEY_API_KEY_CIPHER, write.cipherText)
                storage.write(KEY_API_KEY_IV, write.iv)
                // The storage publishes synchronously, so this read observes the stored bytes.
                val readable = runCatching { storage.decrypt(write.cipherText, write.iv) }.getOrNull()
                if (readable != apiKey.trim()) {
                    CredentialSaveResult.VerificationFailed
                } else {
                    CredentialSaveResult.Stored
                }
            }

            CredentialWrite.Unavailable -> CredentialSaveResult.EncryptionUnavailable
        }

    /** Remove the stored credential. The next [read] reports an empty key ("missing key"). */
    fun clearApiKey() {
        storage.write(KEY_API_KEY_CIPHER, null)
        storage.write(KEY_API_KEY_IV, null)
    }

    fun writeAsrEnabled(enabled: Boolean) {
        storage.write(KEY_ASR_ENABLED, CloudSpeechPreference.encodeSwitch(enabled))
    }

    fun writeTtsEnabled(enabled: Boolean) {
        storage.write(KEY_TTS_ENABLED, CloudSpeechPreference.encodeSwitch(enabled))
    }

    fun writeAsrModel(model: String) {
        storage.write(
            KEY_ASR_MODEL,
            CloudSpeechPreference.normalizeField(model, CloudSpeechPreference.DEFAULT_ASR_MODEL)
        )
    }

    fun writeTtsModel(model: String) {
        storage.write(
            KEY_TTS_MODEL,
            CloudSpeechPreference.normalizeField(model, CloudSpeechPreference.DEFAULT_TTS_MODEL)
        )
    }

    fun writeVoice(voice: String) {
        storage.write(
            KEY_VOICE,
            CloudSpeechPreference.normalizeField(voice, CloudSpeechPreference.DEFAULT_TTS_VOICE)
        )
    }

    /** Write the interface-style **choice** only; request shape resolution happens on read. */
    fun writeStyle(style: CloudSpeechStylePreference) {
        storage.write(KEY_PROTOCOL, CloudSpeechStylePreference.toWire(style))
    }

    /**
     * Restore the shipped defaults of the non-sensitive fields and switch both paths off.
     *
     * The credential is intentionally kept: "reset" is the reversible undo of a bad address/model
     * choice, while removing the key is a separate, explicit action ([clearApiKey]). Keeping the
     * key also means a reset cannot silently discard something the user cannot retype until they
     * find the original token again.
     */
    fun resetDefaults() {
        writeBaseUrl("")
        writeStyle(CloudSpeechStylePreference.default)
        writeAsrModel(CloudSpeechPreference.DEFAULT_ASR_MODEL)
        writeTtsModel(CloudSpeechPreference.DEFAULT_TTS_MODEL)
        writeVoice(CloudSpeechPreference.DEFAULT_TTS_VOICE)
        writeAsrEnabled(false)
        writeTtsEnabled(false)
    }

    /**
     * Canonical Base URL: no surrounding whitespace and no trailing `/`.
     *
     * The request builder appends `/{endpoint}`, so a trailing slash would produce `//audio/...`;
     * trimming it once here keeps the persisted value and the runtime's `normalizedBaseUrl`
     * identical, and a stored `"…/v1///"` is repaired exactly once.
     */
    private fun normalizeBaseUrl(raw: String?): String =
        raw?.trim()?.trimEnd('/').orEmpty()

    /**
     * Decrypt the stored credential.
     *
     * Both halves must exist; a partial pair or a failed decrypt is "no key" rather than an
     * exception, because an upgraded build must not crash on a key written by another keystore
     * generation.
     */
    private fun readApiKey(): String {
        val cipherText = storage.read(KEY_API_KEY_CIPHER)
        val iv = storage.read(KEY_API_KEY_IV)
        if (cipherText.isNullOrBlank() || iv.isNullOrBlank()) return ""
        return runCatching { storage.decrypt(cipherText, iv) }.getOrDefault("")
    }

    internal companion object {
        /** Gateway address (`mca_cloud_speech.xml`). */
        const val KEY_BASE_URL: String = "base_url"

        /** Base64 AES/GCM ciphertext of the speech API key. */
        const val KEY_API_KEY_CIPHER: String = "api_key_cipher"

        /** Base64 GCM IV for [KEY_API_KEY_CIPHER]. */
        const val KEY_API_KEY_IV: String = "api_key_iv"

        /**
         * Interface-style choice. Key spelled `protocol` deliberately: renaming a persisted key
         * would drop existing choices on upgrade, so only the values evolve
         * (`audio`/`chat` today, legacy `auto`/`openai`/`mimo` still accepted).
         */
        const val KEY_PROTOCOL: String = "protocol"

        const val KEY_ASR_MODEL: String = "asr_model"
        const val KEY_TTS_MODEL: String = "tts_model"

        /** `voice` field of the speech endpoint. */
        const val KEY_VOICE: String = "voice"
        const val KEY_ASR_ENABLED: String = "asr_enabled"
        const val KEY_TTS_ENABLED: String = "tts_enabled"
    }
}
