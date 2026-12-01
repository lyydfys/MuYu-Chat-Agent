package com.muyuchat.feature.settings

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaChip
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaSwitch
import com.muyuchat.core.designsystem.McaTextField
import com.muyuchat.core.designsystem.mcaPressScale
import com.muyuchat.core.designsystem.mcaSoftGlassCanvas
import com.muyuchat.core.designsystem.mcaTopScrollEdgeFade
import com.muyuchat.core.designsystem.rememberMcaHaptics

/**
 * One optionally labelled voice of the cloud speech endpoint.
 *
 * [id] is the stable identifier owned by the host (here: the literal `voice` value): this module
 * neither parses nor persists it, only reports it back to [SettingsCloudSpeechPageActions].
 * The label is the voice name itself, supplied by the host.
 */
data class SettingsCloudVoiceOptionUiState(
    val id: String,
    val label: String,
    val selected: Boolean
)

/**
 * One selectable cloud-speech **interface style** (`audio` / `chat`).
 *
 * [id] is the host-owned stable identifier (`audio`/`chat`). This module only forwards it; what each
 * style means is a host decision and is explained by the host-resolved [SettingsCloudSpeechPageState.styleHint].
 */
data class SettingsCloudStyleOptionUiState(
    val id: String,
    val label: String,
    val selected: Boolean
)

/**
 * The dashboard row that opens the independent cloud-speech page.
 *
 * Defaulted to `null` everywhere it is accepted, so an unwired host, a preview or a golden capture
 * renders the runtime page exactly as before. The row is deliberately **outside** the offline
 * speech-models card: the cloud configuration is a separate owner with its own address, key and
 * interface style, and sharing a card made the two look like one setting with two places to edit it.
 */
data class SettingsCloudSpeechEntryUiState(
    val title: String = "",
    /** One-line summary of the current state (configured address/interface style or what is missing). */
    val summary: String = "",
    val statusReady: Boolean = false
)

/**
 * The full state of the independent cloud-speech settings page.
 *
 * Every string is resolved by the host (`:app`); this module renders text and forwards intents only.
 * The API key is represented by [apiKeyConfigured] — never by its value — so a saved credential
 * cannot leak into a UI state, a screenshot or a log.
 *
 * The state also carries the machine-readable [statusReady]/[statusIsError] flags and the
 * [testAsrEnabled]/[testTtsEnabled] gates, because the host is the only owner of the runtime
 * criteria (`CloudSpeechRuntime`); the screen must not re-derive "is this usable" from the copy.
 */
data class SettingsCloudSpeechPageState(
    val title: String = "",
    val subtitle: String = "",
    val baseUrlLabel: String = "",
    val baseUrlPlaceholder: String = "",
    val baseUrl: String = "",
    val baseUrlHint: String = "",
    val apiKeyLabel: String = "",
    val apiKeyPlaceholder: String = "",
    val apiKeyConfigured: Boolean = false,
    val apiKeyHint: String = "",
    val clearKeyLabel: String = "",
    val styleLabel: String = "",
    val styleOptions: List<SettingsCloudStyleOptionUiState> = emptyList(),
    /** Neutral one-line explanation of what each style posts (resolved by the host). */
    val styleHint: String = "",
    val currentStyleText: String = "",
    val asrModelLabel: String = "",
    val asrModel: String = "",
    val ttsModelLabel: String = "",
    val ttsModel: String = "",
    val voiceFieldLabel: String = "",
    val ttsVoice: String = "",
    val voiceOptions: List<SettingsCloudVoiceOptionUiState> = emptyList(),
    val currentVoiceText: String = "",
    /** Host-resolved note: the voice is editable, and the chips are suggestions or a fetched catalog. */
    val voiceNote: String = "",
    val fetchVoicesLabel: String = "",
    /** The host's criteria say a catalog request is possible (address + key present). */
    val fetchVoicesEnabled: Boolean = false,
    val voiceFetchBusy: Boolean = false,
    /** Last voice-catalog result sentence; empty when nothing was fetched yet. */
    val voiceCatalogText: String = "",
    val voiceCatalogIsError: Boolean = false,
    val asrSwitchLabel: String = "",
    val asrEnabled: Boolean = false,
    val ttsSwitchLabel: String = "",
    val ttsEnabled: Boolean = false,
    val statusText: String = "",
    val statusReady: Boolean = false,
    val statusIsError: Boolean = false,
    val testAsrLabel: String = "",
    val testTtsLabel: String = "",
    val testAsrEnabled: Boolean = false,
    val testTtsEnabled: Boolean = false,
    val testBusy: Boolean = false,
    /**
     * Last feedback sentence (probe result or credential-save failure) and whether it is an error.
     * Machine-readable flag; the sentence itself is copy and is never used as a decision.
     */
    val feedbackText: String = "",
    val feedbackIsError: Boolean = false,
    val testNote: String = "",
    val resetDefaultsLabel: String = "",
    val playbackNote: String = ""
)

/**
 * The intents the independent cloud-speech page forwards.
 *
 * A plain class with defaults (not a data class): the callbacks close over host-owned mutable
 * state, so identity equality is meaningless and would only force unnecessary recomposition.
 */
class SettingsCloudSpeechPageActions(
    /** Commit the Base URL (focus loss / IME done); the host persists and re-projects. */
    val onBaseUrlChange: (String) -> Unit = {},
    /** Commit a new API key; the host encrypts it and never echoes it back. */
    val onApiKeyChange: (String) -> Unit = {},
    val onClearApiKey: () -> Unit = {},
    val onStyleSelect: (String) -> Unit = {},
    val onAsrModelChange: (String) -> Unit = {},
    val onTtsModelChange: (String) -> Unit = {},
    val onVoiceChange: (String) -> Unit = {},
    val onVoiceSelect: (String) -> Unit = {},
    /** Ask the channel for its voice catalog (host runs the network call and reports the outcome). */
    val onFetchVoices: () -> Unit = {},
    val onAsrEnabledChange: (Boolean) -> Unit = {},
    val onTtsEnabledChange: (Boolean) -> Unit = {},
    val onTestAsr: () -> Unit = {},
    val onTestTts: () -> Unit = {},
    val onResetDefaults: () -> Unit = {}
)

/**
 * The independent "cloud speech" settings page (SP-CLOUD-SEP, extended by SP-CLOUD-GEN).
 *
 * This is a **separate screen**, not a block inside the offline speech card, and it owns a
 * **separate** Base URL + API key from cloud chat/image. The page contains, in order:
 *
 * - the gateway connection: Base URL, masked API key, interface-style choice, clear-key undo;
 * - model names, the editable voice plus its chips and the「fetch voices」action;
 * - the two path switches and the truthful status line ("missing address/key/invalid field");
 * - the two connectivity tests (transcribe / speak) and their last result;
 * - the non-sensitive "reset defaults" undo.
 *
 * Both interface styles are generic: any channel that implements the request shape works, and no
 * control on this page names a vendor. The voice chips are host-supplied suggestions until the
 * host's catalog request succeeds; then they are the channel's own list.
 *
 * The API key input uses [PasswordVisualTransformation]; a saved key is only described by
 * [SettingsCloudSpeechPageState.apiKeyConfigured] and [SettingsCloudSpeechPageState.apiKeyHint],
 * so plaintext never appears on screen. The draft is cleared right after a commit.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsCloudSpeechScreen(
    state: SettingsCloudSpeechPageState,
    actions: SettingsCloudSpeechPageActions,
    modifier: Modifier = Modifier,
    /**
     * False when hosted inside [SettingsDetailScreen], whose header already renders [state.title]
     * via `titleOverride`; true for standalone captures and unit tests.
     */
    showStandaloneTitle: Boolean = true
) {
    val listState = rememberLazyListState()
    LazyColumn(
        state = listState,
        modifier = modifier
            .fillMaxSize()
            .mcaSoftGlassCanvas()
            .mcaTopScrollEdgeFade(scrolled = listState.canScrollBackward, fadeHeight = 16.dp),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if ((showStandaloneTitle && state.title.isNotBlank()) || state.subtitle.isNotBlank()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (showStandaloneTitle && state.title.isNotBlank()) {
                        Text(
                            text = state.title,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    if (state.subtitle.isNotBlank()) {
                        Text(
                            text = state.subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
        item {
            SettingsCard {
                CommitTextField(
                    label = state.baseUrlLabel,
                    value = state.baseUrl,
                    placeholder = state.baseUrlPlaceholder,
                    keyboardType = KeyboardType.Uri,
                    onCommit = actions.onBaseUrlChange
                )
                if (state.baseUrlHint.isNotBlank()) {
                    HintText(state.baseUrlHint)
                }
                var apiKeyDraft by rememberSaveable { mutableStateOf("") }
                var apiKeyCommitted by rememberSaveable { mutableStateOf(false) }
                val focusManager = LocalFocusManager.current
                val commitKey = {
                    val next = apiKeyDraft.trim()
                    if (next.isNotEmpty()) {
                        actions.onApiKeyChange(next)
                        apiKeyCommitted = true
                        apiKeyDraft = ""
                    }
                }
                McaTextField(
                    value = apiKeyDraft,
                    onValueChange = {
                        apiKeyDraft = it
                        apiKeyCommitted = false
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        // Password semantics as well as the visual mask: accessibility services must
                        // treat this field as a password instead of reading the credential aloud.
                        .semantics { password() }
                        .onFocusChanged { focusState ->
                            if (!focusState.isFocused && apiKeyDraft.isNotBlank()) commitKey()
                        },
                    label = { Text(state.apiKeyLabel) },
                    placeholder = { Text(state.apiKeyPlaceholder) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            commitKey()
                            focusManager.clearFocus()
                        }
                    )
                )
                if (state.apiKeyHint.isNotBlank()) {
                    Text(
                        text = state.apiKeyHint,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (apiKeyCommitted || state.apiKeyConfigured) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
                if (state.styleOptions.isNotEmpty()) {
                    if (state.styleLabel.isNotBlank()) {
                        Text(state.styleLabel, fontWeight = FontWeight.SemiBold)
                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        state.styleOptions.forEach { option ->
                            McaChip(
                                selected = option.selected,
                                onClick = { actions.onStyleSelect(option.id) },
                                label = { Text(option.label) }
                            )
                        }
                    }
                    if (state.styleHint.isNotBlank()) {
                        HintText(state.styleHint)
                    }
                    if (state.currentStyleText.isNotBlank()) {
                        HintText(state.currentStyleText)
                    }
                }
                if (state.clearKeyLabel.isNotBlank()) {
                    McaButton(style = McaButtonStyle.Text, onClick = actions.onClearApiKey) {
                        Text(state.clearKeyLabel)
                    }
                }
            }
        }
        item {
            SettingsCard {
                CommitTextField(
                    label = state.asrModelLabel,
                    value = state.asrModel,
                    onCommit = actions.onAsrModelChange
                )
                CommitTextField(
                    label = state.ttsModelLabel,
                    value = state.ttsModel,
                    onCommit = actions.onTtsModelChange
                )
                CommitTextField(
                    label = state.voiceFieldLabel,
                    value = state.ttsVoice,
                    onCommit = actions.onVoiceChange
                )
                if (state.voiceOptions.isNotEmpty()) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        state.voiceOptions.forEach { voice ->
                            McaChip(
                                selected = voice.selected,
                                onClick = { actions.onVoiceSelect(voice.id) },
                                label = { Text(voice.label) }
                            )
                        }
                    }
                }
                if (state.currentVoiceText.isNotBlank()) {
                    HintText(state.currentVoiceText)
                }
                if (state.voiceNote.isNotBlank()) {
                    HintText(state.voiceNote)
                }
                if (state.fetchVoicesLabel.isNotBlank()) {
                    McaButton(
                        style = McaButtonStyle.Outlined,
                        onClick = actions.onFetchVoices,
                        enabled = state.fetchVoicesEnabled && !state.voiceFetchBusy,
                        loading = state.voiceFetchBusy
                    ) { Text(state.fetchVoicesLabel) }
                }
                if (state.voiceCatalogText.isNotBlank()) {
                    Text(
                        text = state.voiceCatalogText,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.voiceCatalogIsError) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        }
                    )
                }
            }
        }
        item {
            SettingsCard {
                SwitchRow(
                    label = state.asrSwitchLabel,
                    checked = state.asrEnabled,
                    onCheckedChange = actions.onAsrEnabledChange
                )
                SwitchRow(
                    label = state.ttsSwitchLabel,
                    checked = state.ttsEnabled,
                    onCheckedChange = actions.onTtsEnabledChange
                )
                if (state.statusText.isNotBlank()) {
                    Text(
                        text = state.statusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = when {
                            state.statusIsError -> MaterialTheme.colorScheme.error
                            state.statusReady -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
                if (state.playbackNote.isNotBlank()) {
                    HintText(state.playbackNote)
                }
            }
        }
        item {
            SettingsCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    McaButton(
                        style = McaButtonStyle.Primary,
                        onClick = actions.onTestAsr,
                        enabled = state.testAsrEnabled && !state.testBusy,
                        loading = state.testBusy,
                        modifier = Modifier.weight(1f)
                    ) { Text(state.testAsrLabel) }
                    McaButton(
                        style = McaButtonStyle.Primary,
                        onClick = actions.onTestTts,
                        enabled = state.testTtsEnabled && !state.testBusy,
                        loading = state.testBusy,
                        modifier = Modifier.weight(1f)
                    ) { Text(state.testTtsLabel) }
                }
                if (state.testNote.isNotBlank()) {
                    HintText(state.testNote)
                }
                if (state.feedbackText.isNotBlank()) {
                    Text(
                        text = state.feedbackText,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.feedbackIsError) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        }
                    )
                }
            }
        }
        item {
            SettingsCard {
                McaButton(
                    style = McaButtonStyle.Outlined,
                    onClick = actions.onResetDefaults
                ) {
                    Icon(McaIcons.Refresh, contentDescription = null)
                    Text(state.resetDefaultsLabel, modifier = Modifier.padding(start = 6.dp))
                }
            }
        }
    }
}

/**
 * The entry row on the runtime page. It only exists when the host supplies an entry state, so an
 * unwired host (preview, golden, older caller) keeps the page byte-identical.
 */
@Composable
internal fun SettingsCloudSpeechEntryRow(
    state: SettingsCloudSpeechEntryUiState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptics = rememberMcaHaptics()
    val interaction = remember { MutableInteractionSource() }
    SettingsCard(
        modifier = modifier
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                role = Role.Button,
                onClickLabel = state.title,
                onClick = {
                    haptics.tick()
                    onClick()
                }
            )
            .mcaPressScale(interaction)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            RuntimeIconPlate(
                icon = McaIcons.VolumeUp,
                tone = if (state.statusReady) RuntimeTone.ONLINE else RuntimeTone.ACCENT
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = state.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                if (state.summary.isNotBlank()) {
                    Text(
                        text = state.summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.statusReady) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
            }
            Icon(
                imageVector = McaIcons.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * Shares the unified `McaShape.Card` + hairline + soft-glass card craft of [RuntimeSurfaceCard].
 */
@Composable
private fun SettingsCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    RuntimeSurfaceCard(modifier = modifier) {
        content()
    }
}

/**
 * A single-line input whose draft stays local until the user commits (focus loss / IME done).
 *
 * Committing only on commit — the same contract as the offline speech card's model field — is what
 * lets the user clear the field and type a new value: keying the draft on the persisted value and
 * writing every keystroke would snap back to the default after the first character.
 */
@Composable
private fun CommitTextField(
    label: String,
    value: String,
    placeholder: String? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    onCommit: (String) -> Unit
) {
    var draft by rememberSaveable(value) { mutableStateOf(value) }
    var committed by rememberSaveable(value) { mutableStateOf(value) }
    val focusManager = LocalFocusManager.current
    val commit = {
        val next = draft.trim()
        if (next != committed.trim()) {
            committed = next
            onCommit(next)
        }
    }
    val placeholderContent: (@Composable () -> Unit)? =
        placeholder?.takeIf { it.isNotBlank() }?.let { text -> { Text(text) } }
    McaTextField(
        value = draft,
        onValueChange = { draft = it },
        modifier = Modifier
            .fillMaxWidth()
            .onFocusChanged { focusState -> if (!focusState.isFocused) commit() },
        label = { Text(label) },
        placeholder = placeholderContent,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(
            onDone = {
                commit()
                focusManager.clearFocus()
            }
        )
    )
}

@Composable
private fun SwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        McaSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            contentDescription = label
        )
    }
}

@Composable
private fun HintText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}
