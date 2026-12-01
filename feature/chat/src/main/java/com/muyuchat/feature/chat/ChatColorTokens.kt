package com.muyuchat.feature.chat

// The chat surface colour tokens, moved verbatim out of ChatScreen.kt.
//
// These seven values were private to ChatScreen.kt, so nothing outside that file could see them.
// Splitting the image workspace out of that file made them shared: both ChatScreen.kt and
// ImageWorkspaceScreens.kt read them, and a private top-level declaration is visible only within
// its own file. Kotlin has no package-private visibility: top-level private is file-scoped and
// internal is module-scoped, so sharing these across files requires internal. The values,
//
// McaStatusAmber is included even though the image workspace does not use it: it belongs to the
// same block, and splitting the block would have separated a KDoc from the value it documents.

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import com.muyuchat.core.designsystem.LocalMcaDarkTheme

internal val McaPrimaryBlue = Color(0xFF3F7DE8)

/**
 * Theme-aware brand accent for chat surfaces: preserves [McaPrimaryBlue] (`#3F7DE8`) in light mode
 * and switches to `MaterialTheme.colorScheme.primary` (`#8AB4F8`, 8.2:1 contrast on `#202124`) in
 * dark mode so icons, links, borders, cursors, and primary pills stay crisp and accessible.
 */
@Composable
@ReadOnlyComposable
internal fun mcaChatAccent(): Color =
    if (LocalMcaDarkTheme.current) MaterialTheme.colorScheme.primary else McaPrimaryBlue

/** Foreground content colour sitting directly on an [mcaChatAccent] fill. */
@Composable
@ReadOnlyComposable
internal fun mcaChatOnAccent(): Color =
    if (LocalMcaDarkTheme.current) MaterialTheme.colorScheme.onPrimary else Color.White

/** Thermal / pressure warning tone for the device-status overlay. */
internal val McaStatusAmber = Color(0xFFD98324)
internal val McaInputShell = Color.White
internal val McaInputField = Color(0xFFF1F3F4)
internal val McaInputIconSurface = Color(0xFFEBEEF2)
internal val McaInputText = Color(0xFF202124)
internal val McaInputPlaceholder = Color(0xFF5F6368)
