package com.muyuchat.core.designsystem

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Optional accent colour palette override for MCA themes.
 * [DEFAULT] preserves the frozen base schemes (`mcaColorScheme` / `mcaSoftGlassColorScheme`) byte-for-byte.
 */
public enum class McaAccentPreset(
    public val wireName: String,
    public val lightSwatchArgb: Long,
    public val darkSwatchArgb: Long
) {
    DEFAULT("default", 0xFF1A73E8L, 0xFF8AB4F8L),
    EMERALD("emerald", 0xFF137333L, 0xFF81C995L),
    AMBER("amber", 0xFFB06000L, 0xFFFDD663L),
    CORAL("coral", 0xFFC5221FL, 0xFFF28B82L),
    VIOLET("violet", 0xFF7627BBL, 0xFFC58AF9L),
    SLATE("slate", 0xFF3C4043L, 0xFFBDC1C6L);

    public companion object {
        public fun fromWire(raw: String?): McaAccentPreset {
            val normalized = raw?.trim().orEmpty()
            return entries.firstOrNull { it.wireName.equals(normalized, ignoreCase = true) } ?: DEFAULT
        }
    }
}

public val LocalMcaAccentPreset: ProvidableCompositionLocal<McaAccentPreset> =
    staticCompositionLocalOf { McaAccentPreset.DEFAULT }

public val LocalMcaAccentPresetSetter: ProvidableCompositionLocal<((McaAccentPreset) -> Unit)?> =
    staticCompositionLocalOf { null }

/**
 * Applies the selected [McaAccentPreset] accent roles while keeping neutral surface/background/error
 * tokens intact. When [preset] is [McaAccentPreset.DEFAULT], returns `this` unchanged.
 */
public fun ColorScheme.withMcaAccentPreset(
    preset: McaAccentPreset,
    darkTheme: Boolean
): ColorScheme {
    if (preset == McaAccentPreset.DEFAULT) return this
    return if (!darkTheme) {
        when (preset) {
            McaAccentPreset.EMERALD -> copy(
                primary = Color(0xFF137333),
                onPrimary = Color.White,
                primaryContainer = Color(0xFFE6F4EA),
                onPrimaryContainer = Color(0xFF0D652D),
                secondary = Color(0xFF0D652D),
                onSecondary = Color.White,
                secondaryContainer = Color(0xFFCEEAD6),
                onSecondaryContainer = Color(0xFF0A4D22),
                tertiary = Color(0xFF0D652D),
                onTertiary = Color.White,
                tertiaryContainer = Color(0xFFCEEAD6),
                onTertiaryContainer = Color(0xFF0A4D22)
            )
            McaAccentPreset.AMBER -> copy(
                primary = Color(0xFF9A4D00),
                onPrimary = Color.White,
                primaryContainer = Color(0xFFFEF3E2),
                onPrimaryContainer = Color(0xFF6B3400),
                secondary = Color(0xFF8A4300),
                onSecondary = Color.White,
                secondaryContainer = Color(0xFFFEE4C4),
                onSecondaryContainer = Color(0xFF5F2C00),
                tertiary = Color(0xFF8A4300),
                onTertiary = Color.White,
                tertiaryContainer = Color(0xFFFEE4C4),
                onTertiaryContainer = Color(0xFF5F2C00)
            )
            McaAccentPreset.CORAL -> copy(
                primary = Color(0xFFC5221F),
                onPrimary = Color.White,
                primaryContainer = Color(0xFFFCE8E6),
                onPrimaryContainer = Color(0xFF8C1D18),
                secondary = Color(0xFFA50E0E),
                onSecondary = Color.White,
                secondaryContainer = Color(0xFFFAD2CF),
                onSecondaryContainer = Color(0xFF75120D),
                tertiary = Color(0xFFA50E0E),
                onTertiary = Color.White,
                tertiaryContainer = Color(0xFFFAD2CF),
                onTertiaryContainer = Color(0xFF75120D)
            )
            McaAccentPreset.VIOLET -> copy(
                primary = Color(0xFF7627BB),
                onPrimary = Color.White,
                primaryContainer = Color(0xFFF3E8FD),
                onPrimaryContainer = Color(0xFF52138A),
                secondary = Color(0xFF681DA8),
                onSecondary = Color.White,
                secondaryContainer = Color(0xFFE9D2FD),
                onSecondaryContainer = Color(0xFF430C73),
                tertiary = Color(0xFF681DA8),
                onTertiary = Color.White,
                tertiaryContainer = Color(0xFFE9D2FD),
                onTertiaryContainer = Color(0xFF430C73)
            )
            McaAccentPreset.SLATE -> copy(
                primary = Color(0xFF3C4043),
                onPrimary = Color.White,
                primaryContainer = Color(0xFFE8EAED),
                onPrimaryContainer = Color(0xFF202124),
                secondary = Color(0xFF4A4E52),
                onSecondary = Color.White,
                secondaryContainer = Color(0xFFDADCE0),
                onSecondaryContainer = Color(0xFF202124),
                tertiary = Color(0xFF4A4E52),
                onTertiary = Color.White,
                tertiaryContainer = Color(0xFFDADCE0),
                onTertiaryContainer = Color(0xFF202124)
            )
            McaAccentPreset.DEFAULT -> this
        }
    } else {
        when (preset) {
            McaAccentPreset.EMERALD -> copy(
                primary = Color(0xFF81C995),
                onPrimary = Color(0xFF00391A),
                primaryContainer = Color(0xFF0D5229),
                onPrimaryContainer = Color(0xFFCEEAD6),
                secondary = Color(0xFF81C995),
                onSecondary = Color(0xFF00391A),
                secondaryContainer = Color(0xFF0A4D22),
                onSecondaryContainer = Color(0xFFCEEAD6),
                tertiary = Color(0xFF81C995),
                onTertiary = Color(0xFF00391A),
                tertiaryContainer = Color(0xFF0A4D22),
                onTertiaryContainer = Color(0xFFCEEAD6)
            )
            McaAccentPreset.AMBER -> copy(
                primary = Color(0xFFFDD663),
                onPrimary = Color(0xFF3D2800),
                primaryContainer = Color(0xFF614000),
                onPrimaryContainer = Color(0xFFFEF3C7),
                secondary = Color(0xFFFCC934),
                onSecondary = Color(0xFF3A2500),
                secondaryContainer = Color(0xFF573800),
                onSecondaryContainer = Color(0xFFFEF0BA),
                tertiary = Color(0xFFFCC934),
                onTertiary = Color(0xFF3A2500),
                tertiaryContainer = Color(0xFF573800),
                onTertiaryContainer = Color(0xFFFEF0BA)
            )
            McaAccentPreset.CORAL -> copy(
                primary = Color(0xFFF28B82),
                onPrimary = Color(0xFF5A0B0A),
                primaryContainer = Color(0xFF7D1917),
                onPrimaryContainer = Color(0xFFFCE8E6),
                secondary = Color(0xFFF6AEA9),
                onSecondary = Color(0xFF5A0B0A),
                secondaryContainer = Color(0xFF6B1412),
                onSecondaryContainer = Color(0xFFFAD2CF),
                tertiary = Color(0xFFF6AEA9),
                onTertiary = Color(0xFF5A0B0A),
                tertiaryContainer = Color(0xFF6B1412),
                onTertiaryContainer = Color(0xFFFAD2CF)
            )
            McaAccentPreset.VIOLET -> copy(
                primary = Color(0xFFC58AF9),
                onPrimary = Color(0xFF350564),
                primaryContainer = Color(0xFF511988),
                onPrimaryContainer = Color(0xFFF3E8FD),
                secondary = Color(0xFFD7AEFB),
                onSecondary = Color(0xFF340463),
                secondaryContainer = Color(0xFF47127A),
                onSecondaryContainer = Color(0xFFE9D2FD),
                tertiary = Color(0xFFD7AEFB),
                onTertiary = Color(0xFF340463),
                tertiaryContainer = Color(0xFF47127A),
                onTertiaryContainer = Color(0xFFE9D2FD)
            )
            McaAccentPreset.SLATE -> copy(
                primary = Color(0xFFBDC1C6),
                onPrimary = Color(0xFF1F2225),
                primaryContainer = Color(0xFF3C4043),
                onPrimaryContainer = Color(0xFFE8EAED),
                secondary = Color(0xFF9AA0A6),
                onSecondary = Color(0xFF1B1D1F),
                secondaryContainer = Color(0xFF35383B),
                onSecondaryContainer = Color(0xFFE8EAED),
                tertiary = Color(0xFF9AA0A6),
                onTertiary = Color(0xFF1B1D1F),
                tertiaryContainer = Color(0xFF35383B),
                onTertiaryContainer = Color(0xFFE8EAED)
            )
            McaAccentPreset.DEFAULT -> this
        }
    }
}
