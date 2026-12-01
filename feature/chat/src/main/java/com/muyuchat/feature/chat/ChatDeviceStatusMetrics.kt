package com.muyuchat.feature.chat

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
internal fun chatDeviceStatusToneColor(tone: ChatDeviceStatusTone): Color = when (tone) {
    ChatDeviceStatusTone.ACTIVE -> mcaChatAccent()
    ChatDeviceStatusTone.WARN -> McaStatusAmber
    ChatDeviceStatusTone.CRITICAL -> MaterialTheme.colorScheme.error
    ChatDeviceStatusTone.UNKNOWN -> MaterialTheme.colorScheme.outline
    ChatDeviceStatusTone.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant
}

/** Ceiling on how much of the short side the ball may take on an unusually small host. */
private const val MAX_FLOATING_DEVICE_STATUS_SHORT_SIDE_SHARE = 0.16f
private const val MIN_FLOATING_DEVICE_STATUS_SIZE_DP = 16f

/**
 * Resolves the drawn size from the user's absolute choice.
 *
 * The available area only acts as a safety clamp for very small or split-screen hosts.
 * There is deliberately no fixed lower/upper bound inside the selectable range: the old
 * `coerceIn(18f, 56f)` around a screen fraction made the first 12.5% of the slider dead
 * on a 360dp phone and left the 56dp ceiling unreachable on every phone.
 */
internal fun floatingDeviceStatusBallSize(
    chosenDp: Float,
    availableShortSideDp: Float
): Dp {
    val ceiling = (availableShortSideDp * MAX_FLOATING_DEVICE_STATUS_SHORT_SIDE_SHARE)
        .takeIf { it.isFinite() && it > 0f }
        ?: chosenDp
    return chosenDp.coerceAtMost(ceiling).coerceAtLeast(MIN_FLOATING_DEVICE_STATUS_SIZE_DP).dp
}

internal fun floatingDeviceStatusBallTier(ballDp: Float): FloatingDeviceStatusBallTier = when {
    ballDp < 40f -> FloatingDeviceStatusBallTier.COMPACT
    ballDp < 48f -> FloatingDeviceStatusBallTier.STANDARD
    else -> FloatingDeviceStatusBallTier.FULL
}

/**
 * The ball's size is user-controlled, while accessibility font scale can still double the text.
 * Keep the essential memory value inside the ring by reducing detail instead of disabling font
 * scaling or clipping the label.
 */
internal fun floatingDeviceStatusBallTierForFontScale(
    tier: FloatingDeviceStatusBallTier,
    fontScale: Float
): FloatingDeviceStatusBallTier = when {
    fontScale >= 2f -> FloatingDeviceStatusBallTier.COMPACT
    fontScale >= 1.5f && tier == FloatingDeviceStatusBallTier.FULL ->
        FloatingDeviceStatusBallTier.STANDARD
    else -> tier
}

/**
 * Ring weight scales with the ball so the small presets stay legible and the large ones
 * stay elegant.  The old fixed 2.5dp stroke was invisible on a 52dp ball.
 */
internal fun floatingDeviceStatusRingStrokeDp(ballDp: Float): Float =
    (ballDp * 0.085f).coerceIn(2.5f, 4.5f)

/**
 * "4.7 GB" -> "4.7G".  The compact form is what lets the 28dp and 36dp presets render the
 * value inside the ring without clipping; the full form measured ~24dp against ~21.6dp of
 * available width at the old default size.
 */
internal fun compactMemoryLabel(label: String): String =
    label.replace(" ", "").replace("GB", "G").replace("MB", "M")

/**
 * Which temperature band a reading falls into.
 *
 * The band is the machine-readable signal; [labelRes] is only its key into `values` /
 * `values-en`, and the panel resolves the words with `stringResource`. The classification is
 * therefore locale-independent: no function below returns or compares rendered copy.
 */
internal enum class TemperatureBand(@StringRes val labelRes: Int) {
    /** Below the first warning threshold. */
    NORMAL(R.string.chat_device_status_temperature_band_normal),

    /** Hot enough to warn, not yet at the throttling boundary. */
    WARM(R.string.chat_device_status_temperature_band_warm),

    /** At or above the threshold where throttling becomes plausible. */
    HOT(R.string.chat_device_status_temperature_band_hot)
}

/**
 * Classifies a reading into its [TemperatureBand].
 *
 * The thresholds are the single source of truth: [chatTemperatureTone] derives its tone from this
 * classification, so the panel can never pair a "normal" band with a warning colour.
 */
internal fun chatTemperatureBand(celsius: Float): TemperatureBand = when {
    celsius >= 65f -> TemperatureBand.HOT
    celsius >= 45f -> TemperatureBand.WARM
    else -> TemperatureBand.NORMAL
}

internal fun chatTemperatureTone(celsius: Float): ChatDeviceStatusTone =
    when (chatTemperatureBand(celsius)) {
        TemperatureBand.HOT -> ChatDeviceStatusTone.CRITICAL
        TemperatureBand.WARM -> ChatDeviceStatusTone.WARN
        TemperatureBand.NORMAL -> ChatDeviceStatusTone.NEUTRAL
    }

internal fun memoryUsedFraction(totalKb: Long, availableKb: Long): Float? =
    if (totalKb > 0L) {
        (1f - availableKb.coerceIn(0L, totalKb).toFloat() / totalKb.toFloat()).coerceIn(0f, 1f)
    } else {
        null
    }

internal fun formatMemoryMb(kb: Long): String {
    val mb = kb / 1024.0
    return if (mb >= 1024.0) {
        "%.1f GB".format(java.util.Locale.US, mb / 1024.0)
    } else {
        "%.0f MB".format(java.util.Locale.US, mb)
    }
}
