// The light and dark schemes moved here from app's com.muyuchat.mca.ui package during P2, and
// are kept as the single colour authority for every module.
//
// The move itself changed nothing: every colour value, the light and dark schemes, the system
// bar behaviour and the visibility of each declaration are as they were. The only edits were
// the package line and this comment.
//
// It lives in a design system module rather than in app because the feature modules do not
// depend on app, so a theme in app can only ever be used by app. Nothing here reads app state;
// the theme is a colour scheme plus the window chrome that has to match it.
//
// V9/V01: the seventeen roles below are unchanged byte for byte. The roles the theme used to
// leave undeclared (outlineVariant, errorContainer, inverse*, surfaceTint, scrim,
// surfaceContainer*) fell back to Material3's lavender-grey baseline, which is not MCA's
// Google-grey language. They are now declared explicitly from the existing palette:
//   * outlineVariant reuses the palette's one neutral border tone in light (#DADCE0) and steps
//     one shade below the dark outline in dark (#3C4043);
//   * errorContainer/onErrorContainer reuse the palette's deep red (#601410) and light red
//     (#F28B82);
//   * surfaceContainer* reuse the existing background/surface/surfaceVariant neutral steps so
//     M3 components (menus, nav bars, sheets) stop falling back to lavender-grey;
//   * tertiary mirrors secondary because MCA has one blue accent and no tertiary surface.
// No brand hex, type, spacing, or shape token is changed. The role values and the contrast of
// the on/container pairs are asserted by McaThemeColorContractTest and
// McaThemeContrastContractTest.
package com.muyuchat.core.designsystem

import android.app.Activity
import android.view.Window
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

private val LightColors = lightColorScheme(
    primary = Color(0xFF1A73E8),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE8F0FE),
    onPrimaryContainer = Color(0xFF185ABC),
    secondary = Color(0xFF185ABC),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD2E3FC),
    onSecondaryContainer = Color(0xFF174EA6),
    // Mirrors secondary: MCA has one blue accent rather than a third hue.
    tertiary = Color(0xFF185ABC),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFD2E3FC),
    onTertiaryContainer = Color(0xFF174EA6),
    background = Color(0xFFF8F9FA),
    onBackground = Color(0xFF202124),
    surface = Color.White,
    onSurface = Color(0xFF202124),
    surfaceVariant = Color(0xFFF1F3F4),
    onSurfaceVariant = Color(0xFF5F6368),
    // Google grey border tone the palette already uses; the light outline is itself a divider.
    outlineVariant = Color(0xFFDADCE0),
    outline = Color(0xFFDADCE0),
    error = Color(0xFFEA4335),
    onError = Color.White,
    // Google red 050 behind the palette's deep red text (11.1:1 contrast).
    errorContainer = Color(0xFFFCE8E6),
    onErrorContainer = Color(0xFF601410),
    inverseSurface = Color(0xFF202124),
    inverseOnSurface = Color(0xFFE8EAED),
    inversePrimary = Color(0xFF8AB4F8),
    surfaceTint = Color(0xFF1A73E8),
    scrim = Color.Black,
    surfaceBright = Color.White,
    surfaceDim = Color(0xFFE8EAED),
    // MCA keeps one raised neutral step (surfaceVariant) rather than lavender containers.
    surfaceContainer = Color(0xFFF1F3F4),
    surfaceContainerLow = Color(0xFFF8F9FA),
    surfaceContainerLowest = Color.White,
    surfaceContainerHigh = Color(0xFFE8EAED),
    surfaceContainerHighest = Color(0xFFE8EAED)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF8AB4F8),
    onPrimary = Color(0xFF002D6B),
    primaryContainer = Color(0xFF1A73E8),
    onPrimaryContainer = Color(0xFFE8F0FE),
    secondary = Color(0xFF89B5F8),
    onSecondary = Color(0xFF002B70),
    secondaryContainer = Color(0xFF185ABC),
    onSecondaryContainer = Color(0xFFD2E3FC),
    // Mirrors secondary: MCA has one blue accent rather than a third hue.
    tertiary = Color(0xFF89B5F8),
    onTertiary = Color(0xFF002B70),
    tertiaryContainer = Color(0xFF185ABC),
    onTertiaryContainer = Color(0xFFD2E3FC),
    background = Color(0xFF121212),
    onBackground = Color(0xFFE8EAED),
    surface = Color(0xFF202124),
    onSurface = Color(0xFFE8EAED),
    surfaceVariant = Color(0xFF303134),
    onSurfaceVariant = Color(0xFF9AA0A6),
    // One neutral step below the dark outline, for dividers and low-emphasis borders. It is
    // not used behind text, so it does not participate in the contrast contract below.
    outlineVariant = Color(0xFF3C4043),
    outline = Color(0xFF5F6368),
    error = Color(0xFFF28B82),
    onError = Color(0xFF601410),
    // Palette deep red as the container, light red as its content (5.5:1 contrast).
    errorContainer = Color(0xFF601410),
    onErrorContainer = Color(0xFFF28B82),
    inverseSurface = Color(0xFFE8EAED),
    inverseOnSurface = Color(0xFF202124),
    inversePrimary = Color(0xFF1A73E8),
    surfaceTint = Color(0xFF8AB4F8),
    scrim = Color.Black,
    surfaceBright = Color(0xFF34363A),
    surfaceDim = Color(0xFF121212),
    // Authorized 4-step Google neutral grey elevation ladder (hue-locked, AA >= 4.5:1 on every
    // tier against onSurfaceVariant #9AA0A6: Lowest #121212 -> Low #1B1C1F -> Surface #202124 ->
    // Container #26282B -> High #2D2F33 -> Variant #303134 -> Highest/Bright #34363A [4.61:1]).
    surfaceContainer = Color(0xFF26282B),
    surfaceContainerLow = Color(0xFF1B1C1F),
    surfaceContainerLowest = Color(0xFF121212),
    surfaceContainerHigh = Color(0xFF2D2F33),
    surfaceContainerHighest = Color(0xFF34363A)
)

/**
 * Optional **Day Pearl Soft-Light Glass (`晨雾珠光玻璃`)** scheme.
 *
 * Keeps MCA's signature brand blue (`#1A73E8`) while replacing flat white/grey cards with milky
 * translucent pearl surfaces over a cool alabaster base (`#EEF3FB`). Every neutral text/container
 * pair maintains >= 6.0:1 WCAG AA contrast both standalone and over the ambient soft-light field.
 */
private val SoftGlassLightColors = lightColorScheme(
    primary = Color(0xFF1A73E8),
    onPrimary = Color.White,
    primaryContainer = Color(0xD9E4EEFF),
    onPrimaryContainer = Color(0xFF124BA0),
    secondary = Color(0xFF185ABC),
    onSecondary = Color.White,
    secondaryContainer = Color(0xD9D4E5FF),
    onSecondaryContainer = Color(0xFF10438F),
    tertiary = Color(0xFF185ABC),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xD9D4E5FF),
    onTertiaryContainer = Color(0xFF10438F),
    background = Color(0xFFEEF3FB),
    onBackground = Color(0xFF161B26),
    surface = Color(0xC7FFFFFF),
    onSurface = Color(0xFF161B26),
    surfaceVariant = Color(0xCCE4ECF8),
    onSurfaceVariant = Color(0xFF454F62),
    outlineVariant = Color(0xFFBCC8DC),
    outline = Color(0xFF8C9AB0),
    error = Color(0xFFD93025),
    onError = Color.White,
    errorContainer = Color(0xEBFFE9E7),
    onErrorContainer = Color(0xFF601410),
    inverseSurface = Color(0xFF1B2230),
    inverseOnSurface = Color(0xFFEEF3FC),
    inversePrimary = Color(0xFF8AB4F8),
    surfaceTint = Color(0xFF1A73E8),
    scrim = Color.Black,
    surfaceBright = Color(0xF0FFFFFF),
    surfaceDim = Color(0xFFE0E8F5),
    surfaceContainer = Color(0xD4EDF3FC),
    surfaceContainerLow = Color(0xC7FAFCFF),
    surfaceContainerLowest = Color(0xE0FFFFFF),
    surfaceContainerHigh = Color(0xEBE8EFFA),
    surfaceContainerHighest = Color(0xF0E2EBF8)
)

/**
 * Optional **Night Obsidian Soft-Light Glass (`星夜曜石玻璃`)** scheme.
 *
 * Keeps MCA's dark-mode primary blue (`#8AB4F8`) over a deep midnight-obsidian canvas (`#0B0F18`)
 * and smoked sapphire-obsidian translucent cards. Every neutral text/container pair maintains
 * >= 6.0:1 WCAG AA contrast.
 */
private val SoftGlassDarkColors = darkColorScheme(
    primary = Color(0xFF8AB4F8),
    onPrimary = Color(0xFF002D6B),
    primaryContainer = Color(0xCC1A58B8),
    onPrimaryContainer = Color(0xFFE8F0FE),
    secondary = Color(0xFF89B5F8),
    onSecondary = Color(0xFF002B70),
    secondaryContainer = Color(0xCC1A4688),
    onSecondaryContainer = Color(0xFFE2EEFF),
    tertiary = Color(0xFF89B5F8),
    onTertiary = Color(0xFF002B70),
    tertiaryContainer = Color(0xCC1A4688),
    onTertiaryContainer = Color(0xFFE2EEFF),
    background = Color(0xFF0B0F18),
    onBackground = Color(0xFFEEF3FC),
    surface = Color(0xBD172032),
    onSurface = Color(0xFFEEF3FC),
    surfaceVariant = Color(0xCC232E44),
    onSurfaceVariant = Color(0xFFAAB6CA),
    outlineVariant = Color(0xFF465570),
    outline = Color(0xFF6B7B96),
    error = Color(0xFFF28B82),
    onError = Color(0xFF601410),
    errorContainer = Color(0xEB601410),
    onErrorContainer = Color(0xFFF28B82),
    inverseSurface = Color(0xFFEEF3FC),
    inverseOnSurface = Color(0xFF161B26),
    inversePrimary = Color(0xFF1A73E8),
    surfaceTint = Color(0xFF8AB4F8),
    scrim = Color.Black,
    surfaceBright = Color(0xF028334A),
    surfaceDim = Color(0xFF0B0F18),
    surfaceContainer = Color(0xCC1B2436),
    surfaceContainerLow = Color(0xB8151E30),
    surfaceContainerLowest = Color(0xFF0B0F18),
    surfaceContainerHigh = Color(0xEB212B40),
    surfaceContainerHighest = Color(0xF028334A)
)

/**
 * Effective dark-theme flag for the current [McaTheme] subtree.
 *
 * UI surfaces must read `LocalMcaDarkTheme.current` instead of `isSystemInDarkTheme()` so an
 * explicit in-app Light or Dark theme selection always takes precedence over the OS setting.
 */
public val LocalMcaDarkTheme: ProvidableCompositionLocal<Boolean> =
    staticCompositionLocalOf { false }

/**
 * The classic scheme for [darkTheme]; exposed to unit tests so the colour contract is checked
 * against the same values the app composes with.
 */
internal fun mcaColorScheme(darkTheme: Boolean): ColorScheme =
    if (darkTheme) DarkColors else LightColors

/**
 * The optional Soft-Light Glass scheme for [darkTheme]; exposed to unit tests so contrast and
 * role invariants are verified on the exact production tokens.
 */
internal fun mcaSoftGlassColorScheme(darkTheme: Boolean): ColorScheme =
    if (darkTheme) SoftGlassDarkColors else SoftGlassLightColors

@Composable
fun McaTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    softGlass: Boolean = LocalMcaSoftGlassTheme.current,
    accentPreset: McaAccentPreset = LocalMcaAccentPreset.current,
    content: @Composable () -> Unit
) {
    val baseScheme = if (softGlass) mcaSoftGlassColorScheme(darkTheme) else mcaColorScheme(darkTheme)
    val colorScheme = baseScheme.withMcaAccentPreset(accentPreset, darkTheme)
    val view = LocalView.current
    if (!view.isInEditMode) {
        // System-bar writes touch the window layout params, so apply them when the theme actually
        // changes instead of on every recomposition of the host (streaming chat recomposes often).
        androidx.compose.runtime.key(softGlass) {
            DisposableEffect(darkTheme) {
                val window = (view.context as Activity).window
                window.applySystemBarColors(
                    statusBarColor = colorScheme.background.toArgb(),
                    navigationBarColor = colorScheme.surface.toArgb()
                )
                WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = !darkTheme
                WindowCompat.getInsetsController(window, view).isAppearanceLightNavigationBars = !darkTheme
                onDispose { }
            }
        }
    }

    CompositionLocalProvider(
        LocalMcaDarkTheme provides darkTheme,
        LocalMcaSoftGlassTheme provides softGlass,
        LocalMcaAccentPreset provides accentPreset
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = McaTypography
        ) {
            // MaterialTheme does not install LocalContentColor (only Surface does), leaving bare
            // Box/Column text on Color.Black in dark mode. Default to onBackground here; every
            // nested Surface still overrides LocalContentColor with contentColorFor(container).
            CompositionLocalProvider(LocalContentColor provides colorScheme.onBackground) {
                content()
            }
        }
    }
}

@Suppress("DEPRECATION")
private fun Window.applySystemBarColors(statusBarColor: Int, navigationBarColor: Int) {
    this.statusBarColor = statusBarColor
    this.navigationBarColor = navigationBarColor
}
