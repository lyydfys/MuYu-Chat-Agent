package com.muyuchat.mca.composition

import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.muyuchat.feature.settings.SettingsCloudSpeechEntryUiState
import com.muyuchat.feature.settings.SettingsCloudSpeechPageActions
import com.muyuchat.feature.settings.SettingsCloudSpeechPageState
import com.muyuchat.mca.CredentialSaveResult
import com.muyuchat.mca.R
import com.muyuchat.mca.speech.CloudSpeechConfig
import com.muyuchat.mca.speech.CloudSpeechConfigStore
import com.muyuchat.mca.speech.CloudSpeechConnectionTester
import com.muyuchat.mca.speech.CloudSpeechPageFeedback
import com.muyuchat.mca.speech.CloudSpeechRuntime
import com.muyuchat.mca.speech.CloudSpeechSettingsProjection
import com.muyuchat.mca.speech.CloudSpeechStylePreference
import com.muyuchat.mca.speech.CloudSpeechTestResult
import com.muyuchat.mca.speech.CloudVoiceCatalogLoader
import com.muyuchat.mca.speech.CloudVoiceCatalogUi
import com.muyuchat.mca.speech.VoiceCatalogResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The cloud-speech settings page as the settings host consumes it.
 *
 * [entry] is the single row on「模型与运行」; [page] is the body of the dedicated page. Both are null
 * until the independent store has been read, and [actions] is always usable: the hub only opens the
 * page when [page] exists, so a click can never write into an unloaded state.
 */
internal class McaCloudSpeechSettingsWiring(
    val entry: SettingsCloudSpeechEntryUiState?,
    val page: SettingsCloudSpeechPageState?,
    val actions: SettingsCloudSpeechPageActions
)

/**
 * Wires the independent cloud-speech configuration (`mca_cloud_speech.xml`) to the settings page.
 *
 * ## Ownership (SP-CLOUD-SEP)
 *
 * - The **only** owner of the store is this composable: reads happen in one IO effect (plus a
 *   synchronous re-read after every write), and every write goes through [CloudSpeechConfigStore],
 *   which is also the only component that encrypts the API key.
 * - The cloud chat/image configuration (`CloudApiStore`) is **not** touched here. The speech address
 *   and key are independent, which is exactly what the requirement "互不覆盖" demands.
 * - The runtime criteria stay in `CloudSpeechRuntime` (pure functions). This layer only decides
 *   *when* to call them: before a probe (so a button cannot queue an impossible request) and in the
 *   projection (so the status line explains the concrete reason).
 *
 * ## Voice discovery (SP-CLOUD-GEN)
 *
 * 「获取音色」 runs [CloudVoiceCatalogLoader] on `Dispatchers.IO` and reports exactly what the channel
 * said: a real catalog, "this channel has no catalog endpoint", or a specific failure (401/network/
 * parse/HTTP). A successful catalog replaces the chips and writes the first returned voice into the
 * editable field, so the choice is immediately usable. Nothing is persisted beyond the regular `voice`
 * preference: the catalog itself is channel data, not user configuration.
 *
 * The logging contract for discovery is narrow on purpose: **status codes, source paths and the
 * result kind only**. The API key and the response bodies never reach a log line.
 *
 * ## Tests are real requests, but bounded
 *
 * Both test buttons send one request through the production client
 * ([CloudSpeechConnectionTester]). Nothing is recorded, nothing is played, and the API key never
 * enters a log line. The copy says the transcription probe uses a synthetic tone, not the microphone.
 *
 * ## Threading
 *
 * Store reads/writes are synchronous SharedPreferences operations (memory publish + async disk), the
 * same pattern the rest of the settings wiring uses. Network probes run on `Dispatchers.IO`; the
 * result is written back on the composition scope. Leaving settings cancels the probe coroutine, so
 * no page-scoped work survives the page.
 */
@Composable
internal fun rememberMcaCloudSpeechSettingsWiring(): McaCloudSpeechSettingsWiring {
    val context = LocalContext.current.applicationContext
    // The independent store, the single write entry for the speech address/key/style/models.
    val store = remember(context) { CloudSpeechConfigStore(context) }
    val tester = remember { CloudSpeechConnectionTester() }
    // Voice discovery: same store, same address/key, its own loader with short per-path timeouts.
    val catalogLoader = remember { CloudVoiceCatalogLoader() }
    val scope = rememberCoroutineScope()

    val entryCopy = cloudSpeechEntryCopy()
    val pageCopy = cloudSpeechPageCopy()
    val testUtterance = stringResource(R.string.speech_cloud_test_utterance)
    val testTranscribeSuccess = stringResource(R.string.speech_cloud_test_transcribe_success)
    val testTranscribeEmpty = stringResource(R.string.speech_cloud_test_transcribe_empty)
    val testSpeakSuccess = stringResource(R.string.speech_cloud_test_speak_success)
    val testFailure = stringResource(R.string.speech_cloud_test_failure)
    val keySaveUnavailable = stringResource(R.string.speech_cloud_key_save_encryption_unavailable)
    val keySaveVerificationFailed = stringResource(R.string.speech_cloud_key_save_verification_failed)
    val voiceCatalogSuccess = stringResource(R.string.speech_cloud_voice_catalog_success)
    val voiceCatalogUnsupported = stringResource(R.string.speech_cloud_voice_catalog_unsupported)
    val voiceCatalogFailure = stringResource(R.string.speech_cloud_voice_catalog_failure)

    // null = store not read yet. First read happens on IO so the composition itself does no disk I/O.
    var config by remember { mutableStateOf<CloudSpeechConfig?>(null) }
    var feedback by remember { mutableStateOf(CloudSpeechPageFeedback()) }
    var voiceCatalog by remember { mutableStateOf(CloudVoiceCatalogUi()) }

    LaunchedEffect(store) {
        config = withContext(Dispatchers.IO) { CloudSpeechRuntime.configOf(store) }
    }

    // Re-read after a write. SharedPreferences.apply() publishes the new values synchronously, so this
    // observes exactly what was just written; the disk flush stays asynchronous.
    fun refresh() {
        config = runCatching { CloudSpeechRuntime.configOf(store) }.getOrNull()
    }

    fun clearFeedback() {
        if (feedback.text.isNotEmpty() || feedback.busy) feedback = CloudSpeechPageFeedback()
    }

    /** Formats one probe outcome into the page's single feedback line. */
    fun feedbackOf(result: CloudSpeechTestResult): CloudSpeechPageFeedback = when (result) {
        is CloudSpeechTestResult.Transcribed -> CloudSpeechPageFeedback(
            text = if (result.recognizedChars > 0) {
                testTranscribeSuccess.format(result.recognizedChars)
            } else {
                testTranscribeEmpty
            },
            isError = false
        )

        is CloudSpeechTestResult.Synthesized -> CloudSpeechPageFeedback(
            text = testSpeakSuccess.format("%.1f".format(result.seconds)),
            isError = false
        )

        is CloudSpeechTestResult.Failed -> CloudSpeechPageFeedback(
            text = testFailure.format(result.detail),
            isError = true
        )
    }

    fun feedbackOf(result: CredentialSaveResult): CloudSpeechPageFeedback = when (result) {
        CredentialSaveResult.Stored -> CloudSpeechPageFeedback()
        CredentialSaveResult.Cleared -> CloudSpeechPageFeedback()
        CredentialSaveResult.EncryptionUnavailable -> CloudSpeechPageFeedback(
            text = keySaveUnavailable,
            isError = true
        )

        CredentialSaveResult.VerificationFailed -> CloudSpeechPageFeedback(
            text = keySaveVerificationFailed,
            isError = true
        )
    }

    val entryState: SettingsCloudSpeechEntryUiState? = config?.let { current ->
        CloudSpeechSettingsProjection.projectEntry(current, entryCopy)
    }
    val pageState: SettingsCloudSpeechPageState? = config?.let { current ->
        CloudSpeechSettingsProjection.projectPage(current, pageCopy, feedback, voiceCatalog)
    }

    val actions = SettingsCloudSpeechPageActions(
        onBaseUrlChange = { baseUrl ->
            store.writeBaseUrl(baseUrl)
            // The discovered catalog belongs to the previous address: never show it for a new one.
            voiceCatalog = CloudVoiceCatalogUi()
            clearFeedback()
            refresh()
            Log.i(TAG, "base url -> ${config?.normalizedBaseUrl.orEmpty()}")
        },
        onApiKeyChange = { apiKey ->
            // writeApiKey encrypts before storing; the plaintext never leaves this call.
            val result = store.writeApiKey(apiKey)
            feedback = feedbackOf(result)
            refresh()
            Log.i(TAG, "api key write -> $result")
        },
        onClearApiKey = {
            store.clearApiKey()
            feedback = CloudSpeechPageFeedback()
            refresh()
            Log.i(TAG, "api key cleared")
        },
        onStyleSelect = { id ->
            val next = CloudSpeechStylePreference.fromWire(id)
            store.writeStyle(next)
            clearFeedback()
            refresh()
            Log.i(TAG, "interface style -> ${next.wireName}")
        },
        onAsrModelChange = { model ->
            store.writeAsrModel(model)
            clearFeedback()
            refresh()
            Log.i(TAG, "asr model -> ${config?.asrModel.orEmpty()}")
        },
        onTtsModelChange = { model ->
            store.writeTtsModel(model)
            clearFeedback()
            refresh()
            Log.i(TAG, "tts model -> ${config?.ttsModel.orEmpty()}")
        },
        onVoiceChange = { voice ->
            store.writeVoice(voice)
            clearFeedback()
            refresh()
        },
        onVoiceSelect = { voice ->
            store.writeVoice(voice)
            clearFeedback()
            refresh()
            Log.i(TAG, "voice -> ${config?.ttsVoice.orEmpty()}")
        },
        onFetchVoices = {
            val snapshot = config
            when {
                snapshot == null -> Log.w(TAG, "voice catalog skipped: config unreadable")
                feedback.busy || voiceCatalog.busy ->
                    Log.i(TAG, "voice catalog skipped: another request is running")

                !CloudSpeechRuntime.isConfigured(snapshot) ->
                    Log.i(TAG, "voice catalog skipped: address or key missing")

                else -> {
                    voiceCatalog = CloudVoiceCatalogUi(busy = true)
                    scope.launch {
                        // Blocking loader on IO; only status/path/kind are logged below.
                        val result = withContext(Dispatchers.IO) {
                            catalogLoader.load(snapshot.normalizedBaseUrl, snapshot.apiKey)
                        }
                        voiceCatalog = when (result) {
                            is VoiceCatalogResult.Success -> {
                                // Sync the first returned voice into the editable field so the fetched
                                // catalog is immediately actionable instead of a dead list.
                                store.writeVoice(result.voices.first())
                                refresh()
                                Log.i(
                                    TAG,
                                    "voice catalog -> ok path=${result.source.endpointPath} " +
                                        "count=${result.voices.size}"
                                )
                                CloudVoiceCatalogUi(
                                    voices = result.voices,
                                    text = voiceCatalogSuccess.format(
                                        result.source.endpointPath,
                                        result.voices.size
                                    )
                                )
                            }

                            is VoiceCatalogResult.Unsupported -> {
                                val tried = result.attempts.joinToString(PATH_SEPARATOR) { attempt ->
                                    "${attempt.source.endpointPath}(${attempt.statusCode ?: "-"})"
                                }
                                Log.i(
                                    TAG,
                                    "voice catalog -> unsupported attempts=$tried"
                                )
                                CloudVoiceCatalogUi(
                                    text = voiceCatalogUnsupported.format(
                                        result.attempts.joinToString(PATH_SEPARATOR) {
                                            it.source.endpointPath
                                        }
                                    ),
                                    isError = true
                                )
                            }

                            is VoiceCatalogResult.Failure -> {
                                // `detail` is built from status codes and paths only: no key, no body.
                                Log.i(
                                    TAG,
                                    "voice catalog -> ${result.kind} detail=${result.detail}"
                                )
                                CloudVoiceCatalogUi(
                                    text = voiceCatalogFailure.format(result.detail),
                                    isError = true
                                )
                            }
                        }
                    }
                }
            }
        },
        onAsrEnabledChange = { enabled ->
            store.writeAsrEnabled(enabled)
            clearFeedback()
            refresh()
            Log.i(TAG, "asr enabled -> $enabled")
        },
        onTtsEnabledChange = { enabled ->
            store.writeTtsEnabled(enabled)
            clearFeedback()
            refresh()
            Log.i(TAG, "tts enabled -> $enabled")
        },
        onTestAsr = {
            val snapshot = config
            when {
                snapshot == null -> Log.w(TAG, "test asr skipped: config unreadable")
                feedback.busy -> Log.i(TAG, "test asr skipped: another probe is running")
                !CloudSpeechRuntime.canTestAsr(snapshot) -> {
                    Log.i(TAG, "test asr skipped: not testable")
                    feedback = feedbackOf(CloudSpeechTestResult.Failed("configuration is not testable"))
                }

                else -> {
                    feedback = CloudSpeechPageFeedback(busy = true)
                    Log.i(
                        TAG,
                        "test asr endpoint=${CloudSpeechRuntime.transcriptionUrl(snapshot)} " +
                            "style=${snapshot.interfaceStyle.wireName} model=${snapshot.asrModel}"
                    )
                    scope.launch {
                        val result = withContext(Dispatchers.IO) { tester.testTranscribe(snapshot) }
                        feedback = feedbackOf(result)
                        Log.i(TAG, "test asr -> ${result.javaClass.simpleName}")
                    }
                }
            }
        },
        onTestTts = {
            val snapshot = config
            when {
                snapshot == null -> Log.w(TAG, "test tts skipped: config unreadable")
                feedback.busy -> Log.i(TAG, "test tts skipped: another probe is running")
                !CloudSpeechRuntime.canTestTts(snapshot) -> {
                    Log.i(TAG, "test tts skipped: not testable")
                    feedback = feedbackOf(CloudSpeechTestResult.Failed("configuration is not testable"))
                }

                else -> {
                    feedback = CloudSpeechPageFeedback(busy = true)
                    Log.i(
                        TAG,
                        "test tts endpoint=${CloudSpeechRuntime.speechUrl(snapshot)} " +
                            "style=${snapshot.interfaceStyle.wireName} model=${snapshot.ttsModel} " +
                            "voice=${snapshot.ttsVoice}"
                    )
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            tester.testSynthesize(snapshot, testUtterance)
                        }
                        feedback = feedbackOf(result)
                        Log.i(TAG, "test tts -> ${result.javaClass.simpleName}")
                    }
                }
            }
        },
        onResetDefaults = {
            store.resetDefaults()
            feedback = CloudSpeechPageFeedback()
            voiceCatalog = CloudVoiceCatalogUi()
            refresh()
            Log.i(TAG, "reset defaults (key untouched)")
        }
    )

    return McaCloudSpeechSettingsWiring(
        entry = entryState,
        page = pageState,
        actions = actions
    )
}

/** Entry-row copy resolved from `:app` resources. */
@Composable
private fun cloudSpeechEntryCopy(): CloudSpeechSettingsProjection.EntryCopy =
    CloudSpeechSettingsProjection.EntryCopy(
        title = stringResource(R.string.speech_cloud_settings_title),
        summaryReadyFormat = stringResource(R.string.speech_cloud_entry_summary_ready),
        summaryMissingAddress = stringResource(R.string.speech_cloud_entry_missing_address),
        summaryMissingKey = stringResource(R.string.speech_cloud_entry_missing_key),
        styleAudioLabel = stringResource(R.string.speech_cloud_style_audio),
        styleChatLabel = stringResource(R.string.speech_cloud_style_chat),
        statusLineFormat = stringResource(R.string.speech_cloud_status_line)
    )

/** Dedicated-page copy resolved from `:app` resources; the settings module adds no literals. */
@Composable
private fun cloudSpeechPageCopy(): CloudSpeechSettingsProjection.PageCopy =
    CloudSpeechSettingsProjection.PageCopy(
        title = stringResource(R.string.speech_cloud_settings_title),
        subtitle = stringResource(R.string.speech_cloud_settings_subtitle),
        baseUrlLabel = stringResource(R.string.speech_cloud_base_url_label),
        baseUrlPlaceholder = stringResource(R.string.speech_cloud_base_url_placeholder),
        baseUrlHint = stringResource(R.string.speech_cloud_base_url_hint),
        baseUrlHintEmpty = stringResource(R.string.speech_cloud_base_url_hint_empty),
        apiKeyLabel = stringResource(R.string.speech_cloud_api_key_label),
        apiKeyPlaceholderEmpty = stringResource(R.string.speech_cloud_api_key_placeholder_empty),
        apiKeyPlaceholderSaved = stringResource(R.string.speech_cloud_api_key_placeholder_saved),
        apiKeyHintEmpty = stringResource(R.string.speech_cloud_api_key_hint_empty),
        apiKeyHintSaved = stringResource(R.string.speech_cloud_api_key_hint_saved),
        clearKeyLabel = stringResource(R.string.speech_cloud_clear_key),
        styleLabel = stringResource(R.string.speech_cloud_style_label),
        styleAudioLabel = stringResource(R.string.speech_cloud_style_audio),
        styleChatLabel = stringResource(R.string.speech_cloud_style_chat),
        styleHint = stringResource(R.string.speech_cloud_style_hint),
        currentStyleFormat = stringResource(R.string.speech_cloud_style_current),
        asrModelLabel = stringResource(R.string.speech_cloud_asr_model_label),
        ttsModelLabel = stringResource(R.string.speech_cloud_tts_model_label),
        voiceFieldLabel = stringResource(R.string.speech_cloud_voice_field_label),
        currentVoiceFormat = stringResource(R.string.speech_cloud_current_voice),
        voiceNote = stringResource(R.string.speech_cloud_voice_note),
        fetchVoicesLabel = stringResource(R.string.speech_cloud_fetch_voices),
        asrSwitchLabel = stringResource(R.string.speech_cloud_asr_label),
        ttsSwitchLabel = stringResource(R.string.speech_cloud_tts_label),
        statusLineFormat = stringResource(R.string.speech_cloud_status_line),
        stateReadyFormat = stringResource(R.string.speech_cloud_state_ready),
        stateDisabled = stringResource(R.string.speech_cloud_state_disabled),
        stateMissingBaseUrl = stringResource(R.string.speech_cloud_state_missing_base_url),
        stateMissingApiKey = stringResource(R.string.speech_cloud_state_missing_api_key),
        stateInvalidModel = stringResource(R.string.speech_cloud_state_invalid_model),
        stateInvalidVoice = stringResource(R.string.speech_cloud_state_invalid_voice),
        testAsrLabel = stringResource(R.string.speech_cloud_test_asr),
        testTtsLabel = stringResource(R.string.speech_cloud_test_tts),
        testNote = stringResource(R.string.speech_cloud_test_note),
        resetDefaultsLabel = stringResource(R.string.speech_cloud_reset_defaults),
        playbackNote = stringResource(R.string.speech_cloud_playback_note)
    )

private const val TAG = "MCA-CloudSpeechSettings"

/** Attempt-list separator in the “no catalog” sentence; a path joiner, not user copy. */
private const val PATH_SEPARATOR = " / "
