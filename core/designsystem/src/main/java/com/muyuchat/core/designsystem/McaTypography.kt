package com.muyuchat.core.designsystem

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Shared typography scale for MCA.
 *
 * Preserves Material 3 font sizes and line heights so existing layout metrics stay stable, while
 * removing Material 3's Latin-oriented positive letter spacing (`0.25sp–0.5sp`) from body and
 * title styles so CJK and mixed-script prose renders crisply without uneven character drift.
 */
private val DefaultM3Typography = Typography()

public val McaTypography: Typography = Typography(
    displayLarge = DefaultM3Typography.displayLarge.copy(letterSpacing = (-0.25).sp),
    displayMedium = DefaultM3Typography.displayMedium.copy(letterSpacing = (-0.2).sp),
    displaySmall = DefaultM3Typography.displaySmall.copy(letterSpacing = 0.sp),
    headlineLarge = DefaultM3Typography.headlineLarge.copy(
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.25).sp
    ),
    headlineMedium = DefaultM3Typography.headlineMedium.copy(
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.2).sp
    ),
    headlineSmall = DefaultM3Typography.headlineSmall.copy(
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.1).sp
    ),
    titleLarge = DefaultM3Typography.titleLarge.copy(letterSpacing = 0.sp),
    titleMedium = DefaultM3Typography.titleMedium.copy(letterSpacing = 0.sp),
    titleSmall = DefaultM3Typography.titleSmall.copy(letterSpacing = 0.sp),
    bodyLarge = DefaultM3Typography.bodyLarge.copy(letterSpacing = 0.sp),
    bodyMedium = DefaultM3Typography.bodyMedium.copy(letterSpacing = 0.sp),
    bodySmall = DefaultM3Typography.bodySmall.copy(letterSpacing = 0.sp),
    labelLarge = DefaultM3Typography.labelLarge.copy(letterSpacing = 0.sp),
    labelMedium = DefaultM3Typography.labelMedium.copy(letterSpacing = 0.1.sp),
    labelSmall = DefaultM3Typography.labelSmall.copy(letterSpacing = 0.1.sp),
)

/**
 * Applies OpenType tabular numerals (`tnum`) so live telemetry, percentages, token speeds, and
 * countdown values keep fixed digit widths without horizontal jitter as values update.
 */
public fun TextStyle.mcaTabularNumbers(): TextStyle = copy(fontFeatureSettings = "tnum")
