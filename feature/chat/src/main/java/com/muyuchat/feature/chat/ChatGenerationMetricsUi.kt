package com.muyuchat.feature.chat

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.muyuchat.core.engine.ChatMessage
import com.muyuchat.core.engine.Role
import java.util.Locale

/** Shown instead of a number the backend did not report: a symbol, not a sentence. */
private const val MissingValue = "—"

/**
 * Which side of a completed turn a token counter belongs to.
 *
 * The enum is the key, never the label: a [GenerationMetricField.Tokens] carries the direction and
 * the number, and [GenerationMetricsRow] resolves the visible words from
 * `strings_chat_chat_generation_metrics_ui.xml` at the Compose edge. Changing the interface
 * language therefore swaps resources only; no branch in this file reads rendered text.
 */
internal enum class GenerationTokenDirection(
    /** Field template for an exact count, e.g. "Up %1$s tokens". */
    @StringRes val fieldRes: Int,
    /** Field template for an estimated count, e.g. "Up about %1$s tokens". */
    @StringRes val estimatedFieldRes: Int
) {
    PROMPT(
        R.string.chat_generation_metrics_ui_prompt_tokens,
        R.string.chat_generation_metrics_ui_prompt_tokens_estimated
    ),
    COMPLETION(
        R.string.chat_generation_metrics_ui_completion_tokens,
        R.string.chat_generation_metrics_ui_completion_tokens_estimated
    )
}

/**
 * One field of the completed-turn metrics row, described as data instead of as a finished sentence.
 *
 * The variants cover exactly what the row shows — prompt tokens, completion tokens, decode rate and
 * elapsed time — and they hold numbers plus flags only. [GenerationMetricsRow] is the single place that
 * turns a variant into words, so this file never needs a locale and an English or Chinese UI shows
 * the same four fields in the same order.
 */
internal sealed interface GenerationMetricField {
    /** [tokens] is null when the backend reported no usable count; [estimated] marks a guess. */
    data class Tokens(
        val direction: GenerationTokenDirection,
        val tokens: Int?,
        val estimated: Boolean
    ) : GenerationMetricField

    /** [tokensPerSecond] is null when no comparable rate exists; [estimated] marks a guess. */
    data class Speed(
        val tokensPerSecond: Double?,
        val estimated: Boolean
    ) : GenerationMetricField

    /** [value] is the unit breakdown; [estimated] means at least one token count was estimated. */
    data class Elapsed(
        val value: GenerationElapsed,
        val estimated: Boolean
    ) : GenerationMetricField
}

/**
 * Wall-clock time of one turn broken into display units.
 *
 * Kept as a sealed value rather than a preformatted string because the clock wording is localized
 * ("1m 12s" in English, a different form in the default resource set): the numbers live here, the
 * words live in resources. Zero stays [Seconds] with `0` — only a non-zero sub-second duration is
 * [SubSecond] — so the row keeps showing a real duration for fast turns.
 */
internal sealed interface GenerationElapsed {
    /** Non-zero but under one second. */
    data object SubSecond : GenerationElapsed

    data class Seconds(val seconds: Long) : GenerationElapsed

    data class MinutesSeconds(val minutes: Long, val seconds: Long) : GenerationElapsed

    data class HoursMinutesSeconds(
        val hours: Long,
        val minutes: Long,
        val seconds: Long
    ) : GenerationElapsed
}

/**
 * Classification of [elapsedMs] into display units, clamped at zero. Pure arithmetic: no copy, no
 * platform types, so the unit boundaries are testable without Android and identical in every
 * locale. The wording for each variant is chosen in [GenerationMetricsRow] from string resources,
 * so adding a locale never touches this function.
 */
internal fun generationElapsedOf(elapsedMs: Long): GenerationElapsed {
    val ms = elapsedMs.coerceAtLeast(0L)
    if (ms in 1..999) return GenerationElapsed.SubSecond
    val seconds = ms / 1000L
    return when {
        seconds >= 3600L -> GenerationElapsed.HoursMinutesSeconds(
            hours = seconds / 3600L,
            minutes = seconds / 60L % 60L,
            seconds = seconds % 60L
        )
        seconds >= 60L -> GenerationElapsed.MinutesSeconds(
            minutes = seconds / 60L,
            seconds = seconds % 60L
        )
        else -> GenerationElapsed.Seconds(seconds)
    }
}

/**
 * The completed-turn metrics as four structured fields in display order, or null when there is
 * nothing to show (a user turn, or a reply persisted before metrics existed).
 *
 * Each element is a [GenerationMetricField], not a sentence: the UI can wrap between fields instead
 * of between a number and its unit, and the copy is resolved later by [GenerationMetricsRow].
 */
internal fun ChatMessage.generationMetricsFields(): List<GenerationMetricField>? {
    if (role != Role.ASSISTANT) return null
    val metrics = generationMetrics ?: return null
    return listOf(
        GenerationMetricField.Tokens(
            direction = GenerationTokenDirection.PROMPT,
            tokens = metrics.promptTokens?.takeIf { it >= 0 },
            estimated = metrics.promptTokensEstimated
        ),
        GenerationMetricField.Tokens(
            direction = GenerationTokenDirection.COMPLETION,
            tokens = metrics.completionTokens?.takeIf { it >= 0 },
            estimated = metrics.completionTokensEstimated
        ),
        GenerationMetricField.Speed(
            tokensPerSecond = metrics.tokensPerSecond?.takeIf { it.isFinite() && it >= 0.0 },
            estimated = metrics.completionTokensEstimated
        ),
        GenerationMetricField.Elapsed(
            value = generationElapsedOf(metrics.elapsedMs),
            estimated = metrics.promptTokensEstimated || metrics.completionTokensEstimated
        )
    )
}

/**
 * Metrics laid out as complete fields with tabular figures. Wrapping happens between fields, so a
 * number never separates from its unit and a continuation line never starts with an orphan "·".
 *
 * The copy of every field is resolved here, inside composition, from resources.
 */
@Composable
internal fun GenerationMetricsRow(fields: List<GenerationMetricField>) {
    if (fields.isEmpty()) return
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        fields.forEach { field ->
            Text(
                text = field.text(),
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** Resolves the visible words of one field. The numeric part is formatted here, not in resources. */
@Composable
private fun GenerationMetricField.text(): String = when (this) {
    is GenerationMetricField.Tokens -> stringResource(
        if (estimated && tokens != null) direction.estimatedFieldRes else direction.fieldRes,
        tokenCountText()
    )
    is GenerationMetricField.Speed -> stringResource(
        if (estimated && tokensPerSecond != null) R.string.chat_generation_metrics_ui_speed_estimated
        else R.string.chat_generation_metrics_ui_speed,
        speedText()
    )
    is GenerationMetricField.Elapsed -> stringResource(
        if (estimated) R.string.chat_generation_metrics_ui_elapsed_estimated
        else R.string.chat_generation_metrics_ui_elapsed,
        value.text()
    )
}

/**
 * Digits only, grouped with `Locale.US` separators on purpose: the token column must not reflow
 * when the interface language changes, so the separator does not follow the device locale.
 */
private fun GenerationMetricField.Tokens.tokenCountText(): String {
    val tokens = tokens ?: return MissingValue
    return String.format(Locale.US, "%,d", tokens)
}

/** One decimal place, same reasoning as [tokenCountText]. */
private fun GenerationMetricField.Speed.speedText(): String {
    val tokensPerSecond = tokensPerSecond ?: return MissingValue
    return String.format(Locale.US, "%.1f", tokensPerSecond)
}

/** Unit wording for a [GenerationElapsed]; exhaustive, so a new variant cannot render blank. */
@Composable
private fun GenerationElapsed.text(): String = when (this) {
    GenerationElapsed.SubSecond ->
        stringResource(R.string.chat_generation_metrics_ui_elapsed_under_one_second)
    is GenerationElapsed.Seconds ->
        stringResource(R.string.chat_generation_metrics_ui_elapsed_seconds, seconds)
    is GenerationElapsed.MinutesSeconds ->
        stringResource(R.string.chat_generation_metrics_ui_elapsed_minutes_seconds, minutes, seconds)
    is GenerationElapsed.HoursMinutesSeconds -> stringResource(
        R.string.chat_generation_metrics_ui_elapsed_hours_minutes_seconds,
        hours,
        minutes,
        seconds
    )
}
