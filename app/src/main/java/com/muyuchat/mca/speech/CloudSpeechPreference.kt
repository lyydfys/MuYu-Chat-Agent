package com.muyuchat.mca.speech

/**
 * Value semantics shared by the cloud-speech configuration store.
 *
 * This object holds **no storage**: the keys, the encrypted credential and the switches live in
 * [CloudSpeechConfigStore] (`mca_cloud_speech.xml`), which is the single read/write owner. Keeping
 * the parsing/normalisation helpers here lets both the store and the runtime criteria share one
 * definition without a second preference file.
 *
 * ## Why everything is stored as a string
 *
 * Same contract as `SpeechTierPreference` / `SpeechLanguagePreference` / `SpeechVoicePreference`:
 * one file with one value type, and a bad value must be **decidable** instead of silently coerced by
 * a type conversion. Switches are encoded as `"true"`/`"false"` so the tolerance rules below are
 * written exactly once.
 *
 * ## Fault tolerance (each item required)
 *
 * - missing key (fresh install / pre-feature upgrade) → default value, and **no write back**
 *   (never fabricate a "user chose this" record);
 * - empty string, whitespace, unknown value (`"yes"`, `"on"`, enum name) → fall back to the default;
 * - case and surrounding whitespace are normalised (`"TRUE"` → `true`, `"  alloy  "` → `alloy`) and
 *   a bad-but-recognisable value is repaired in place, otherwise every start re-parses the same
 *   damaged value;
 * - **never throws**: the first launch after an upgrade must not fail because of one bad value.
 *
 * ## Defaults
 *
 * [DEFAULT_ASR_MODEL] / [DEFAULT_TTS_MODEL] / [DEFAULT_TTS_VOICE] are the most conservative names
 * of the audio-interface style (`whisper-1` / `tts-1` / `alloy`). A gateway with different names is
 * handled by the settings inputs; the code never guesses a model name, and every default is editable.
 */
internal object CloudSpeechPreference {

    /** OpenAI-compatible transcription model name; a gateway with another name edits this field. */
    const val DEFAULT_ASR_MODEL: String = "whisper-1"

    /** OpenAI-compatible speech model name; same rule as [DEFAULT_ASR_MODEL]. */
    const val DEFAULT_TTS_MODEL: String = "tts-1"

    /** The most common OpenAI voice; a default value, never a legality whitelist. */
    const val DEFAULT_TTS_VOICE: String = "alloy"

    /**
     * Maximum length of a model name / voice.
     *
     * Not a protocol limit (gateways differ), but a local defence: a badly pasted value must not
     * become a tens-of-kilobytes request body or stretch the settings input into a long URL.
     */
    const val MAX_FIELD_LENGTH: Int = 96

    /**
     * Switch decoding: only `"true"`/`"false"` (case-insensitive) and `"1"`/`"0"`.
     *
     * Everything else (`"yes"`, `"on"`, `""`, `null`, garbage) means **off**: cloud speech is off by
     * default, and no fuzzy value may make the app silently reach the network.
     */
    fun parseSwitch(raw: String?): Boolean = when (raw?.trim()?.lowercase()) {
        "true", "1" -> true
        "false", "0" -> false
        else -> false
    }

    /** Switch encoding: only `"true"`/`"false"` is ever written. */
    fun encodeSwitch(enabled: Boolean): String = if (enabled) "true" else "false"

    /**
     * Normalise a model name / voice: a bad value falls back to [fallback], never throws and never
     * "guesses something similar".
     *
     * The rule is the same as [isFieldLegal]: non-blank after trimming, within [MAX_FIELD_LENGTH]
     * and free of control characters. A wrong guess costs a guaranteed 404, so the default is
     * preferable and the original value is rewritten in place.
     */
    fun normalizeField(raw: String?, fallback: String): String {
        val text = raw?.trim().orEmpty()
        return if (isFieldLegal(text)) text else fallback
    }

    /**
     * Whether a model name / voice is locally acceptable.
     *
     * Only checks what is locally decidable; it never hardcodes a vendor whitelist, because both
     * the model names and the voices of an OpenAI-compatible gateway are provider-defined.
     *
     * Two rules:
     * - surrounding whitespace is normalisable input (`"  alloy  "` is legal and is trimmed on write);
     * - **control characters are always illegal**, even at the edges: `"tts-1\n"` inside a
     *   multipart/JSON field changes the field semantics (line break, split part) and has no
     *   legitimate use. Therefore the check sees the **raw** value, not a trimmed copy.
     */
    fun isFieldLegal(value: String): Boolean {
        val trimmed = value.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_FIELD_LENGTH) return false
        return value.none { it.isISOControl() }
    }
}
