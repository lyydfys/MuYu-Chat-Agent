package com.muyuchat.feature.modelhub

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Machine-readable identity of one preset summary fragment.
 *
 * This kind is the branch criterion for the parameter pills instead of a rendered label, so it
 * stays valid in every language: a preset stored as `温度 0.8` and one stored as `T 0.8` both
 * resolve to [TEMPERATURE], and the pill is titled from resources either way. The sampler names
 * ([TOP_P], [TOP_K], [MIN_P]) are protocol tokens rather than copy; they read the same in every
 * locale and are rendered from the constants in the pill composable.
 */
internal enum class PresetParameterKind {
    TEMPERATURE,
    TOP_P,
    TOP_K,
    MIN_P,
    OUTPUT,
    REPEAT_PENALTY
}

/** One compact "label · value" fragment of a preset's parameter summary. */
internal data class PresetParameterSegment(
    /** Known parameter identity, or `null` for a fragment stored under an unrecognized token. */
    val kind: PresetParameterKind?,
    /** Stored token kept verbatim for display when [kind] is `null`; empty when there was none. */
    val storedToken: String,
    val value: String
)

/**
 * Splits the stored summary (`T 0.8 · top_p 0.9 · top_k 40 · 输出 2048`) into kind/value fragments.
 *
 * The projection is pure and tolerant: an unexpected or future segment is kept as a value-only
 * fragment instead of disappearing, so the preset page never hides sampling data it does not know
 * how to label. Only the presentation is derived here; the stored summary string is untouched, and
 * no localized label is produced or compared — the composable titles each fragment from its kind.
 */
internal fun presetParameterSegments(summary: String): List<PresetParameterSegment> {
    if (summary.isBlank()) return emptyList()
    return summary.split('·', '\n')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .mapNotNull { segment ->
            val splitAt = segment.lastIndexOf(' ')
            if (splitAt <= 0) {
                PresetParameterSegment(kind = null, storedToken = "", value = segment)
            } else {
                val token = segment.substring(0, splitAt).trim()
                val value = segment.substring(splitAt + 1).trim()
                if (value.isEmpty()) {
                    null
                } else {
                    PresetParameterSegment(
                        kind = presetParameterKindOf(token),
                        storedToken = token,
                        value = value
                    )
                }
            }
        }
}

/**
 * Maps a persisted summary token to its [PresetParameterKind].
 *
 * Only stored data is matched here: the canonical sampler tokens this app writes, plus the Chinese
 * tokens that older builds and imported presets persisted before the summary was written in
 * canonical form. Those Chinese entries are legacy persisted-data aliases, exactly like the
 * `max_tokens` / `n_predict` wire tokens beside them, and they are never rendered: the pill title
 * comes from `strings_modelh_generation_preset_summary_row.xml` in `res/values` and `res/values-en`,
 * so an English UI shows "Temperature" for a record stored as `温度`. Adding a language cannot
 * break this match, and no localized copy is used as a criterion.
 */
private fun presetParameterKindOf(storedToken: String): PresetParameterKind? =
    when (storedToken.lowercase(Locale.ROOT)) {
        "t", "temp", "temperature", "温度" -> PresetParameterKind.TEMPERATURE
        "top_p", "topp" -> PresetParameterKind.TOP_P
        "top_k", "topk" -> PresetParameterKind.TOP_K
        "min_p", "minp" -> PresetParameterKind.MIN_P
        "输出", "n", "npredict", "n_predict", "max_tokens", "maxtokens" -> PresetParameterKind.OUTPUT
        "repeat_penalty", "repeatpenalty", "重复惩罚" -> PresetParameterKind.REPEAT_PENALTY
        else -> null
    }

/**
 * Language-independent freshness of a preset record.
 *
 * The relative-time wording is chosen from this value at the composable edge, so neither the
 * branches nor their result is a localized string. Buckets are carried as data ([MinutesAgo] and
 * friends hold the count) instead of a pre-formatted sentence.
 */
internal sealed interface PresetFreshness {
    /** No usable timestamp: render nothing rather than a fake 1970 date. */
    data object Unknown : PresetFreshness

    data object JustNow : PresetFreshness

    data class MinutesAgo(val minutes: Long) : PresetFreshness

    data class HoursAgo(val hours: Long) : PresetFreshness

    data class DaysAgo(val days: Long) : PresetFreshness

    /**
     * Older than a week: a locale-formatted calendar date, so an old preset does not show a
     * relative string that keeps growing. The date pattern is data, not copy.
     */
    data class OnDate(val formattedDate: String) : PresetFreshness
}

/**
 * Buckets [updatedAtMillis] against [nowMillis].
 *
 * Pure and resource-free, so the thresholds stay directly unit-testable; the caller renders the
 * resulting value through [presetUpdatedAtLabel].
 */
internal fun presetFreshnessOf(
    updatedAtMillis: Long,
    nowMillis: Long = System.currentTimeMillis()
): PresetFreshness {
    if (updatedAtMillis <= 0L) return PresetFreshness.Unknown
    val elapsed = (nowMillis - updatedAtMillis).coerceAtLeast(0L)
    val minute = 60_000L
    val hour = 60 * minute
    val day = 24 * hour
    return when {
        elapsed < minute -> PresetFreshness.JustNow
        elapsed < hour -> PresetFreshness.MinutesAgo(elapsed / minute)
        elapsed < day -> PresetFreshness.HoursAgo(elapsed / hour)
        elapsed < 7 * day -> PresetFreshness.DaysAgo(elapsed / day)
        else -> {
            val updated = Calendar.getInstance().apply { timeInMillis = updatedAtMillis }
            val now = Calendar.getInstance().apply { timeInMillis = nowMillis }
            val pattern = if (updated.get(Calendar.YEAR) == now.get(Calendar.YEAR)) {
                "MM-dd"
            } else {
                "yyyy-MM-dd"
            }
            PresetFreshness.OnDate(
                SimpleDateFormat(pattern, Locale.getDefault()).format(Date(updatedAtMillis))
            )
        }
    }
}

/**
 * Short, right-aligned freshness label for a preset card.
 *
 * Returns an empty string for a record without a timestamp, so a legacy/imported record does not
 * render a fake "1970" date. "Now" is sampled once per record, so the relative wording keeps the
 * previous frozen-label behaviour: it does not creep while the card stays composed.
 */
@Composable
internal fun presetUpdatedAtLabel(updatedAtMillis: Long): String {
    val nowMillis = remember(updatedAtMillis) { System.currentTimeMillis() }
    val freshness = remember(updatedAtMillis, nowMillis) {
        presetFreshnessOf(updatedAtMillis, nowMillis)
    }
    return when (freshness) {
        PresetFreshness.Unknown -> ""
        PresetFreshness.JustNow -> {
            stringResource(R.string.generation_preset_summary_row_updated_just_now)
        }
        is PresetFreshness.MinutesAgo -> {
            stringResource(
                R.string.generation_preset_summary_row_updated_minutes_ago,
                freshness.minutes
            )
        }
        is PresetFreshness.HoursAgo -> {
            stringResource(R.string.generation_preset_summary_row_updated_hours_ago, freshness.hours)
        }
        is PresetFreshness.DaysAgo -> {
            stringResource(R.string.generation_preset_summary_row_updated_days_ago, freshness.days)
        }
        is PresetFreshness.OnDate -> freshness.formattedDate
    }
}

/**
 * Secondary line of a preset card: which models currently receive its sampling parameters.
 *
 * The binding state is a branch on [boundNames] itself, and the wording plus the list separator are
 * resolved from resources here at the UI edge, so an English card reads "Bound: A, B" instead of
 * receiving a hardcoded Chinese sentence.
 */
@Composable
internal fun presetBoundModelsLabel(boundNames: List<String>): String {
    if (boundNames.isEmpty()) {
        return stringResource(R.string.generation_preset_summary_row_models_unbound)
    }
    val separator = stringResource(R.string.generation_preset_summary_row_models_separator)
    return stringResource(
        R.string.generation_preset_summary_row_models_bound,
        boundNames.joinToString(separator)
    )
}

/**
 * Parameter summary as compact label/value pills instead of one long sentence.
 *
 * Wraps with [FlowRow], so four fragments read as a tidy two-line block on a narrow screen and a
 * single line on a wide one without a nested horizontal scroller.
 */
@Composable
internal fun PresetParameterSummaryRow(
    summary: String,
    modifier: Modifier = Modifier
) {
    val segments = remember(summary) { presetParameterSegments(summary) }
    if (segments.isEmpty()) return
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        segments.forEach { segment ->
            PresetParameterPill(segment)
        }
    }
}

/**
 * Title of one pill, resolved from the fragment's [PresetParameterKind].
 *
 * Recognized kinds map to UI copy (or to the locale-invariant sampler name); an unrecognized
 * fragment keeps the token exactly as it was stored.
 */
@Composable
private fun presetParameterPillLabel(segment: PresetParameterSegment): String =
    when (segment.kind) {
        null -> segment.storedToken
        PresetParameterKind.TEMPERATURE -> {
            stringResource(R.string.generation_preset_summary_row_label_temperature)
        }
        PresetParameterKind.TOP_P -> "top_p"
        PresetParameterKind.TOP_K -> "top_k"
        PresetParameterKind.MIN_P -> "min_p"
        PresetParameterKind.OUTPUT -> {
            stringResource(R.string.generation_preset_summary_row_label_output)
        }
        PresetParameterKind.REPEAT_PENALTY -> {
            stringResource(R.string.generation_preset_summary_row_label_repeat_penalty)
        }
    }

@Composable
private fun PresetParameterPill(segment: PresetParameterSegment) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(6.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            val label = presetParameterPillLabel(segment)
            if (label.isNotBlank()) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = segment.value,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium
            )
        }
    }
}
