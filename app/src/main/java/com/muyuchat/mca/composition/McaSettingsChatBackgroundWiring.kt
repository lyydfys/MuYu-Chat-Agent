package com.muyuchat.mca.composition

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.muyuchat.core.designsystem.appearance.McaChatBackgroundScope
import com.muyuchat.core.designsystem.appearance.McaChatBackgroundState
import com.muyuchat.feature.settings.SettingsChatBackgroundUiState
import com.muyuchat.mca.MainUiState
import com.muyuchat.mca.MainViewModel
import com.muyuchat.mca.importChatBackground
import com.muyuchat.mca.presentation.toAppearance
import com.muyuchat.mca.presentation.toAppearanceScope
import com.muyuchat.mca.presentation.toUiState
import com.muyuchat.mca.resolveChatAppearance
import com.muyuchat.mca.setChatAppearance

/**
 * The chat-background wiring the Settings → Appearance card forwards.
 *
 * A2 moved the chat background page out of the app menu and into the appearance panel. The page
 * itself lives in `core:designsystem` and owns no persistence, so the app remains the only writer:
 * the state comes from the same snapshot the chat canvas renders, and every edit goes through the
 * existing `MainViewModel` appearance commands (no second store, no second path into the files).
 *
 * It lives in `composition/` rather than in `MainActivity` because that file is at its hard line
 * ceiling (800); the Activity keeps calling `McaSettingsTab` unchanged and this holder supplies the
 * extra wiring from the same `state`/`viewModel` pair it already receives.
 */
internal class McaSettingsChatBackgroundWiring(
    val uiState: SettingsChatBackgroundUiState,
    val onChooseImage: (McaChatBackgroundScope) -> Unit,
    val onChange: (McaChatBackgroundScope, McaChatBackgroundState?) -> Unit
)

/**
 * Builds [McaSettingsChatBackgroundWiring] from the shared snapshot.
 *
 * The image picker is registered here, next to the callback that consumes it, exactly like the chat
 * composer's pickers: it is an Activity-result launcher, not a persisted grant, so the selected Uri
 * is handed to the existing importer which copies the bytes into app-private storage.
 */
@Composable
internal fun rememberMcaSettingsChatBackgroundWiring(
    state: MainUiState,
    viewModel: MainViewModel
): McaSettingsChatBackgroundWiring {
    val activeSession = state.chatSessions.firstOrNull { it.id == state.activeChatSessionId }
    val selectedAssistant = state.assistants.firstOrNull { it.id == state.selectedAssistantId }
    val assistantAppearance = selectedAssistant?.appearance?.takeUnless { it.isDefault }
    val sessionAppearance = activeSession?.appearanceOverride
    var pendingScope by remember { mutableStateOf(McaChatBackgroundScope.ASSISTANT) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { viewModel.importChatBackground(pendingScope.toAppearanceScope(), it.toString()) }
    }
    val uiState = SettingsChatBackgroundUiState(
        effective = resolveChatAppearance(sessionAppearance, assistantAppearance, state.globalChatAppearance)
            .toUiState(),
        global = state.globalChatAppearance.toUiState(),
        assistant = assistantAppearance?.toUiState(),
        session = sessionAppearance?.toUiState(),
        hasActiveSession = activeSession != null,
        importing = state.chatBackgroundImporting
    )
    return remember(uiState, picker) {
        McaSettingsChatBackgroundWiring(
            uiState = uiState,
            onChooseImage = { scope ->
                pendingScope = scope
                picker.launch(arrayOf("image/*"))
            },
            onChange = { scope, background ->
                viewModel.setChatAppearance(scope.toAppearanceScope(), background?.toAppearance())
            }
        )
    }
}
