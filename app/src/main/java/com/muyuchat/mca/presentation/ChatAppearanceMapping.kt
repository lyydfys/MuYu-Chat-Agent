package com.muyuchat.mca.presentation

import com.muyuchat.core.designsystem.appearance.McaChatBackgroundScope
import com.muyuchat.core.designsystem.appearance.McaChatBackgroundState
import com.muyuchat.mca.ChatAppearance
import com.muyuchat.mca.ChatAppearanceScope
import com.muyuchat.mca.ChatBackgroundScaleMode
import com.muyuchat.core.designsystem.appearance.McaChatBackgroundScaleMode as UiChatBackgroundScaleMode

// Chat background appearance <-> UI state mapping, moved verbatim from MainActivity during P2.
// These convert between the stored appearance and the screen state object; no field, default
// or branch was edited.
//
// A2: the UI side of this pair is now the shared `core:designsystem` type (the settings page that
// edits it lives there), so the import moved module but the mapping did not change shape.

internal fun ChatAppearance.toUiState(): McaChatBackgroundState = McaChatBackgroundState(
    imageUri = backgroundImagePath,
    scrimAlpha = backgroundAlpha,
    blurRadius = backgroundBlur,
    scaleMode = when (backgroundScaleMode) {
        ChatBackgroundScaleMode.CROP -> UiChatBackgroundScaleMode.CROP
        ChatBackgroundScaleMode.FIT -> UiChatBackgroundScaleMode.FIT
        ChatBackgroundScaleMode.CENTER -> UiChatBackgroundScaleMode.CENTER
    }
)

internal fun McaChatBackgroundState.toAppearance(): ChatAppearance = ChatAppearance(
    backgroundImagePath = imageUri,
    backgroundAlpha = scrimAlpha.coerceIn(0f, 1f),
    backgroundBlur = blurRadius.coerceIn(0f, ChatAppearance.MAX_BLUR),
    backgroundScaleMode = when (scaleMode) {
        UiChatBackgroundScaleMode.CROP -> ChatBackgroundScaleMode.CROP
        UiChatBackgroundScaleMode.FIT -> ChatBackgroundScaleMode.FIT
        UiChatBackgroundScaleMode.CENTER -> ChatBackgroundScaleMode.CENTER
    }
)

internal fun McaChatBackgroundScope.toAppearanceScope(): ChatAppearanceScope = when (this) {
    McaChatBackgroundScope.GLOBAL -> ChatAppearanceScope.GLOBAL
    McaChatBackgroundScope.ASSISTANT -> ChatAppearanceScope.ASSISTANT
    McaChatBackgroundScope.SESSION -> ChatAppearanceScope.SESSION
}
