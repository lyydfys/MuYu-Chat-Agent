package com.muyuchat.mca.speech

import com.muyuchat.feature.settings.SettingsCloudSpeechEntryUiState
import com.muyuchat.feature.settings.SettingsCloudSpeechPageState
import com.muyuchat.feature.settings.SettingsCloudStyleOptionUiState
import com.muyuchat.feature.settings.SettingsCloudVoiceOptionUiState

/**
 * Projects the cloud-speech configuration into the two settings surfaces it owns (SP-CLOUD-SEP,
 * extended by SP-CLOUD-GEN):
 *
 * 1. [projectEntry] — the single row on the「模型与运行」page that opens the dedicated page;
 * 2. [projectPage] — the dedicated「云端语音设置」page (address, encrypted key, interface style,
 *    models, voice + fetch-voices, switches, status, tests, undo actions).
 *
 * The projection lives in `:app` because it reads the real configuration, the runtime criteria
 * ([CloudSpeechRuntime]) and the product decisions. `:feature:settings` only renders the result, so
 * every visible sentence is resolved from `:app` resources and the settings module keeps zero Chinese
 * literals (and therefore no golden fixture change).
 *
 * ## Rules that must not regress
 *
 * 1. **The status line names the concrete reason**: missing address, missing key, invalid model/voice,
 *    disabled, or ready (with the model name). "Failed" alone is never good enough.
 * 2. **The test buttons are gated by the same criteria as a real request** ([CloudSpeechRuntime.canTestAsr]
 *    / [canTestTts]) — plus the busy flag — so a test can never be queued for a configuration that would
 *    be rejected before sending.
 * 3. **The API key is projected as `configured = true/false` only.** No code path in this module ever
 *    puts the plaintext key into a UI state.
 * 4. **Voices are channel-owned**: the chips are the discovered catalog when one was fetched
 *    ([CloudVoiceCatalogUi.voices]), otherwise [CloudSpeechStyles.DEFAULT_VOICES] — an **editable default
 *    suggestion**, never a legality whitelist. The editable field stays free-form for any channel value.
 * 5. **Both switches are always projected** (this is a configuration page, not a card that hides unusable
 *    controls): the status line tells the user what turning one on would still be missing.
 * 6. **Nothing is fabricated**: the catalog line only mirrors what [CloudVoiceCatalogLoader] returned;
 *    a channel without a catalog endpoint reads as "no catalog interface", not as a fake list.
 */
internal object CloudSpeechSettingsProjection {

    /** Default voice chips: suggestions only, editable and replaceable by the channel catalog. */
    val VOICES: List<String> = CloudSpeechStyles.DEFAULT_VOICES

    /** Text for the single runtime-page entry row. */
    fun projectEntry(config: CloudSpeechConfig, copy: EntryCopy): SettingsCloudSpeechEntryUiState {
        val available = CloudSpeechRuntime.isConfigured(config)
        return SettingsCloudSpeechEntryUiState(
            title = copy.title,
            summary = when {
                available -> copy.summaryReadyFormat.format(
                    config.normalizedBaseUrl,
                    styleLabelOf(config.interfaceStyle, copy)
                )
                !config.baseUrl.trim().isEmpty() && config.apiKey.isBlank() -> copy.summaryMissingKey
                else -> copy.summaryMissingAddress
            },
            // The row is a status summary, not a switch: "ready" means "address and key are filled".
            statusReady = available
        )
    }

    /**
     * Text for the dedicated page.
     *
     * @param feedback the in-flight/last-message state owned by the host wiring; never a decision.
     * @param voiceCatalog the last「获取音色」result (voices, busy flag, sentence) owned by the wiring.
     */
    fun projectPage(
        config: CloudSpeechConfig,
        copy: PageCopy,
        feedback: CloudSpeechPageFeedback = CloudSpeechPageFeedback(),
        voiceCatalog: CloudVoiceCatalogUi = CloudVoiceCatalogUi()
    ): SettingsCloudSpeechPageState {
        val configured = CloudSpeechRuntime.isConfigured(config)
        val asrAvailability = CloudSpeechRuntime.asrAvailability(config)
        val ttsAvailability = CloudSpeechRuntime.ttsAvailability(config)
        val voices = voiceCatalog.voices ?: VOICES

        return SettingsCloudSpeechPageState(
            title = copy.title,
            subtitle = copy.subtitle,
            baseUrlLabel = copy.baseUrlLabel,
            baseUrlPlaceholder = copy.baseUrlPlaceholder,
            baseUrl = config.baseUrl,
            baseUrlHint = if (config.baseUrl.trim().isEmpty()) copy.baseUrlHintEmpty else copy.baseUrlHint,
            apiKeyLabel = copy.apiKeyLabel,
            apiKeyPlaceholder = if (config.apiKey.isBlank()) {
                copy.apiKeyPlaceholderEmpty
            } else {
                copy.apiKeyPlaceholderSaved
            },
            apiKeyConfigured = config.apiKey.isNotBlank(),
            apiKeyHint = if (config.apiKey.isBlank()) copy.apiKeyHintEmpty else copy.apiKeyHintSaved,
            clearKeyLabel = copy.clearKeyLabel,
            styleLabel = copy.styleLabel,
            styleOptions = CloudSpeechStylePreference.entries.map { preference ->
                SettingsCloudStyleOptionUiState(
                    id = preference.wireName,
                    label = styleLabelOf(preference, copy),
                    selected = preference == config.stylePreference
                )
            },
            styleHint = copy.styleHint,
            currentStyleText = copy.currentStyleFormat.format(
                styleLabelOf(config.interfaceStyle, copy)
            ),
            asrModelLabel = copy.asrModelLabel,
            asrModel = config.asrModel,
            ttsModelLabel = copy.ttsModelLabel,
            ttsModel = config.ttsModel,
            voiceFieldLabel = copy.voiceFieldLabel,
            ttsVoice = config.ttsVoice,
            voiceOptions = voices.map { voice ->
                SettingsCloudVoiceOptionUiState(
                    id = voice,
                    label = voice,
                    selected = voice == config.ttsVoice
                )
            },
            currentVoiceText = copy.currentVoiceFormat.format(config.ttsVoice),
            voiceNote = copy.voiceNote,
            fetchVoicesLabel = copy.fetchVoicesLabel,
            // Fetching needs the same address+key gate as a real request: the button cannot queue a
            // request that would be rejected before sending. A running connectivity probe also keeps
            // the button disabled, because the host refuses a second concurrent request.
            fetchVoicesEnabled = configured && !feedback.busy,
            voiceFetchBusy = voiceCatalog.busy,
            voiceCatalogText = voiceCatalog.text,
            voiceCatalogIsError = voiceCatalog.isError,
            asrSwitchLabel = copy.asrSwitchLabel,
            asrEnabled = config.asrEnabled,
            ttsSwitchLabel = copy.ttsSwitchLabel,
            ttsEnabled = config.ttsEnabled,
            statusText = statusLine(copy, copy.asrSwitchLabel, asrState(copy, asrAvailability, config.asrModel)) +
                "\n" +
                statusLine(copy, copy.ttsSwitchLabel, ttsState(copy, ttsAvailability, config)),
            statusReady = configured &&
                asrAvailability == CloudSpeechAvailability.READY &&
                ttsAvailability == CloudSpeechAvailability.READY,
            statusIsError = (config.asrEnabled && asrAvailability != CloudSpeechAvailability.READY) ||
                (config.ttsEnabled && ttsAvailability != CloudSpeechAvailability.READY),
            testAsrLabel = copy.testAsrLabel,
            testTtsLabel = copy.testTtsLabel,
            testAsrEnabled = CloudSpeechRuntime.canTestAsr(config),
            testTtsEnabled = CloudSpeechRuntime.canTestTts(config),
            testBusy = feedback.busy,
            feedbackText = feedback.text,
            feedbackIsError = feedback.isError,
            testNote = copy.testNote,
            resetDefaultsLabel = copy.resetDefaultsLabel,
            playbackNote = copy.playbackNote
        )
    }

    private fun styleLabelOf(
        preference: CloudSpeechStylePreference,
        copy: EntryCopy
    ): String = styleLabelOf(preference.style, copy)

    private fun styleLabelOf(style: CloudSpeechStyle, copy: EntryCopy): String = when (style) {
        CloudSpeechStyle.AUDIO -> copy.styleAudioLabel
        CloudSpeechStyle.CHAT -> copy.styleChatLabel
    }

    private fun styleLabelOf(
        preference: CloudSpeechStylePreference,
        copy: PageCopy
    ): String = styleLabelOf(preference.style, copy)

    private fun styleLabelOf(style: CloudSpeechStyle, copy: PageCopy): String = when (style) {
        CloudSpeechStyle.AUDIO -> copy.styleAudioLabel
        CloudSpeechStyle.CHAT -> copy.styleChatLabel
    }

    private fun statusLine(copy: EntryCopy, label: String, state: String): String =
        copy.statusLineFormat.format(label, state)

    private fun statusLine(copy: PageCopy, label: String, state: String): String =
        copy.statusLineFormat.format(label, state)

    private fun asrState(
        copy: PageCopy,
        availability: CloudSpeechAvailability,
        model: String
    ): String = when (availability) {
        CloudSpeechAvailability.READY -> copy.stateReadyFormat.format(model)
        CloudSpeechAvailability.DISABLED -> copy.stateDisabled
        CloudSpeechAvailability.MISSING_BASE_URL -> copy.stateMissingBaseUrl
        CloudSpeechAvailability.MISSING_API_KEY -> copy.stateMissingApiKey
        CloudSpeechAvailability.INVALID_MODEL -> copy.stateInvalidModel
        CloudSpeechAvailability.INVALID_VOICE -> copy.stateInvalidVoice
    }

    private fun ttsState(
        copy: PageCopy,
        availability: CloudSpeechAvailability,
        config: CloudSpeechConfig
    ): String = when (availability) {
        CloudSpeechAvailability.READY -> copy.stateReadyFormat.format(config.ttsModel)
        CloudSpeechAvailability.DISABLED -> copy.stateDisabled
        CloudSpeechAvailability.MISSING_BASE_URL -> copy.stateMissingBaseUrl
        CloudSpeechAvailability.MISSING_API_KEY -> copy.stateMissingApiKey
        CloudSpeechAvailability.INVALID_MODEL -> copy.stateInvalidModel
        CloudSpeechAvailability.INVALID_VOICE -> copy.stateInvalidVoice
    }

    /**
     * Copy of the entry row. A data class so a missing sentence is a compile error instead of a blank
     * line; every value comes from `:app` resources (Chinese + English).
     */
    data class EntryCopy(
        val title: String,
        /** `%1$s` = Base URL, `%2$s` = interface-style label. */
        val summaryReadyFormat: String,
        val summaryMissingAddress: String,
        val summaryMissingKey: String,
        val styleAudioLabel: String,
        val styleChatLabel: String,
        /** `%1$s` = label, `%2$s` = state. */
        val statusLineFormat: String
    )

    /**
     * Copy of the dedicated page. Same rule as [EntryCopy]: all text is resolved by the host.
     *
     * Formats:
     * - [currentStyleFormat] `%1$s` = interface-style label;
     * - [currentVoiceFormat] `%1$s` = voice id;
     * - [statusLineFormat] `%1$s` = path label, `%2$s` = state;
     * - [stateReadyFormat] `%1$s` = model name.
     */
    data class PageCopy(
        val title: String,
        val subtitle: String,
        val baseUrlLabel: String,
        val baseUrlPlaceholder: String,
        val baseUrlHint: String,
        val baseUrlHintEmpty: String,
        val apiKeyLabel: String,
        val apiKeyPlaceholderEmpty: String,
        val apiKeyPlaceholderSaved: String,
        val apiKeyHintEmpty: String,
        val apiKeyHintSaved: String,
        val clearKeyLabel: String,
        val styleLabel: String,
        val styleAudioLabel: String,
        val styleChatLabel: String,
        val styleHint: String,
        val currentStyleFormat: String,
        val asrModelLabel: String,
        val ttsModelLabel: String,
        val voiceFieldLabel: String,
        val currentVoiceFormat: String,
        val voiceNote: String,
        val fetchVoicesLabel: String,
        val asrSwitchLabel: String,
        val ttsSwitchLabel: String,
        val statusLineFormat: String,
        val stateReadyFormat: String,
        val stateDisabled: String,
        val stateMissingBaseUrl: String,
        val stateMissingApiKey: String,
        val stateInvalidModel: String,
        val stateInvalidVoice: String,
        val testAsrLabel: String,
        val testTtsLabel: String,
        val testNote: String,
        val resetDefaultsLabel: String,
        val playbackNote: String
    )
}

/**
 * The in-flight / last-message state shared by the connectivity tests and credential writes.
 *
 * Owned by the host wiring (network probes run on IO and write back on the UI scope, credential
 * writes report their typed result); the projection only forwards it, so the page cannot mistake a
 * stale success for a fresh one. The message is copy, never a decision.
 */
internal data class CloudSpeechPageFeedback(
    val busy: Boolean = false,
    val text: String = "",
    val isError: Boolean = false
)

/**
 * The last「获取音色」result as the page renders it.
 *
 * [voices] is null until a catalog was fetched; the projection then falls back to the default
 * suggestions. The string in [text] is resolved by the host (which also owns the source path list), so
 * the page never invents a catalog sentence of its own. [isError] is the machine-readable flag; the
 * sentence is copy and is never used as a decision.
 */
internal data class CloudVoiceCatalogUi(
    val voices: List<String>? = null,
    val busy: Boolean = false,
    val text: String = "",
    val isError: Boolean = false
)
