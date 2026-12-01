package com.muyuchat.mca

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The one AES/GCM credential cipher used by every `SharedPreferences`-backed API-key store.
 *
 * ## Why this exists
 *
 * `CloudApiStore` (`mca_cloud_api.xml`) already encrypted its key with an Android Keystore AES/GCM
 * key and stored the ciphertext plus the per-write IV. The cloud-speech configuration is a
 * **separate** store (`mca_cloud_speech.xml`) with its own credential, so it needs the same
 * mechanism without inventing a second scheme and without reading the chat credential. The
 * encryption half of `CloudApiStore` moved here verbatim (same `AES/GCM/NoPadding`, same
 * `setRandomizedEncryptionRequired(true)`, same `Base64.NO_WRAP` ciphertext/IV pair) so the two
 * stores share one implementation; only the Keystore [alias] differs, which keeps their key
 * material and rotation independent.
 *
 * The alias is a parameter rather than a constant because each store owns its own Keystore entry:
 * rotating or invalidating one credential must not make another store unreadable.
 *
 * ## Failure semantics
 *
 * [encrypt] returns `null` when the input is blank or when the platform Keystore cannot produce a
 * usable pair; it never falls back to plaintext. [decrypt] throws on unreadable/tampered data; the
 * callers wrap it in `runCatching` and treat a failed decrypt as "no credential" (the typed
 * `CredentialSaveResult` path reports a failed save instead of claiming success).
 *
 * This object holds no state and does no I/O of its own: an Android Keystore key is created lazily
 * inside `secretKey` on first use, exactly as the previous store-local implementation did.
 */
internal object KeystoreCredentialCrypto {

    /** The Keystore alias `CloudApiStore` has always used for the cloud chat/image credential. */
    const val CLOUD_API_KEYSTORE_ALIAS: String = "mca_cloud_api_key"

    /** The Keystore alias owned by the independent cloud-speech credential store. */
    const val CLOUD_SPEECH_KEYSTORE_ALIAS: String = "mca_cloud_speech_api_key"

    /** The pre-existing web-search credential alias, kept available for the sibling store. */
    const val WEB_SEARCH_KEYSTORE_ALIAS: String = "mca_web_search_api_key"

    /**
     * Encrypt [plaintext] under [keyAlias].
     *
     * @return `cipherText to iv` (both Base64/NO_WRAP) or `null` for a blank input or when the
     *   Keystore is unusable. A non-null result is always a complete pair: the caller must not see
     *   half an encryption.
     */
    fun encrypt(plaintext: String, keyAlias: String): Pair<String, String>? {
        if (plaintext.isBlank()) return null
        val cipher = Cipher.getInstance(AES_MODE)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey(keyAlias))
        val cipherText = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(cipherText, Base64.NO_WRAP) to
            Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
    }

    /**
     * Decrypt a stored `cipherText`/`iv` pair under [keyAlias].
     *
     * Throws when the payload is not a valid GCM ciphertext for this key (wrong alias, tampered
     * bytes, a Keystore entry that was invalidated). Callers must treat that as "no credential"
     * rather than surfacing an exception to the user.
     */
    fun decrypt(cipherText: String, iv: String, keyAlias: String): String {
        val cipher = Cipher.getInstance(AES_MODE)
        cipher.init(
            Cipher.DECRYPT_MODE,
            secretKey(keyAlias),
            GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP))
        )
        return cipher.doFinal(Base64.decode(cipherText, Base64.NO_WRAP)).toString(Charsets.UTF_8)
    }

    private fun secretKey(alias: String): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.secretKey?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val AES_MODE = "AES/GCM/NoPadding"
}
