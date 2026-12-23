@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.muyuchat.feature.modelhub

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaIconSize
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaMotion

@Composable
internal fun ModelIntroBenchmarkDashboard(
    benchmarks: List<ModelIntroBenchmark>,
    accentColor: Color,
    onOpenSourceInApp: (String) -> Unit
) {
    val benchmarksLabel = stringResource(R.string.model_intro_dialog_section_benchmarks)
    val benchmarksEmpty = stringResource(R.string.model_intro_dialog_benchmarks_empty)
    val snapshotFootnote = stringResource(R.string.model_intro_dialog_snapshot_footnote)
    val showNotesLabel = stringResource(R.string.model_intro_sources_toggle_show)
    val hideNotesLabel = stringResource(R.string.model_intro_sources_toggle_hide)
    var showMethodologyNote by rememberSaveable(benchmarks.size) { mutableStateOf(false) }

    val meters = remember(benchmarks) { buildModelIntroBenchmarkMeters(benchmarks) }
    val heroMeters = remember(meters) { selectHeroBenchmarkMeters(meters) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = benchmarksLabel,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            if (benchmarks.isNotEmpty()) {
                Surface(
                    onClick = { showMethodologyNote = !showMethodologyNote },
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(McaHairline.Width, McaHairline.subtle())
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            if (showMethodologyNote) McaIcons.ExpandLess else McaIcons.Info,
                            contentDescription = null,
                            modifier = Modifier.size(McaIconSize.Xs),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = if (showMethodologyNote) hideNotesLabel else showNotesLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        if (meters.isEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(McaHairline.Width, McaHairline.subtle())
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        McaIcons.Info,
                        contentDescription = null,
                        modifier = Modifier.size(McaIconSize.S),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = benchmarksEmpty,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            if (heroMeters.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    heroMeters.forEach { hero ->
                        BenchmarkHeroTile(
                            meter = hero,
                            accentColor = accentColor,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            AnimatedVisibility(
                visible = showMethodologyNote,
                enter = fadeIn(McaMotion.fade()) + expandVertically(McaMotion.sizeChangePx),
                exit = fadeOut(McaMotion.fade()) + shrinkVertically(McaMotion.sizeChangePx)
            ) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
                    border = BorderStroke(McaHairline.Width, McaHairline.subtle())
                ) {
                    Text(
                        text = snapshotFootnote,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                meters.forEach { meter ->
                    BenchmarkMeterCard(
                        meter = meter,
                        accentColor = accentColor,
                        onOpenSourceInApp = onOpenSourceInApp
                    )
                }
            }
        }
    }
}

@Composable
private fun BenchmarkHeroTile(
    meter: ModelIntroBenchmarkMeter,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    val primaryDisplay = if (meter.rank != null && meter.total != null) {
        stringResource(R.string.model_intro_metric_scale_rank, meter.rank, meter.total)
    } else {
        meter.headlineValue
    }
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = accentColor.copy(alpha = 0.10f),
        border = BorderStroke(McaHairline.Width, accentColor.copy(alpha = 0.28f))
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = meter.benchmark.board,
                style = MaterialTheme.typography.labelSmall,
                color = accentColor,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = primaryDisplay,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = if (meter.rank != null) {
                    "${meter.benchmark.metric} · ${meter.headlineValue}"
                } else {
                    meter.benchmark.metric
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun BenchmarkMeterCard(
    meter: ModelIntroBenchmarkMeter,
    accentColor: Color,
    onOpenSourceInApp: (String) -> Unit
) {
    val benchmark = meter.benchmark
    val sourceLabel = stringResource(R.string.model_intro_dialog_benchmark_source)
    val meaningLabel = meterMeaningText(meter.meaning)
    val scaleLabel = meterScaleText(meter)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(McaHairline.Width, McaHairline.subtle())
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = benchmark.metric,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (meaningLabel != null) {
                        Text(
                            text = meaningLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = benchmark.score,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        color = accentColor
                    )
                    if (scaleLabel != null) {
                        Text(
                            text = scaleLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            meter.progress?.let { fraction ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(7.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(fraction.coerceIn(0.04f, 1f))
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(999.dp))
                            .background(
                                Brush.horizontalGradient(
                                    colors = listOf(
                                        accentColor.copy(alpha = 0.72f),
                                        accentColor
                                    )
                                )
                            )
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                val metaText = buildString {
                    append(benchmark.board)
                    append(" · ")
                    append(benchmark.snapshotDate)
                    benchmark.detail?.takeIf { it.isNotBlank() }?.let { detail ->
                        append(" · ")
                        append(detail)
                    }
                }
                Text(
                    text = metaText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(McaHairline.Width, McaHairline.subtle()),
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable { onOpenSourceInApp(benchmark.sourceUrl) }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            text = sourceLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = accentColor,
                            fontWeight = FontWeight.Medium
                        )
                        Icon(
                            McaIcons.OpenInNew,
                            contentDescription = sourceLabel,
                            modifier = Modifier.size(12.dp),
                            tint = accentColor
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun meterMeaningText(meaning: ModelIntroMetricMeaning): String? = when (meaning) {
    ModelIntroMetricMeaning.INTELLIGENCE_INDEX -> stringResource(R.string.model_intro_metric_meaning_intelligence_index)
    ModelIntroMetricMeaning.GPQA_DIAMOND -> stringResource(R.string.model_intro_metric_meaning_gpqa)
    ModelIntroMetricMeaning.MMMU_PRO -> stringResource(R.string.model_intro_metric_meaning_mmmu)
    ModelIntroMetricMeaning.IFBENCH -> stringResource(R.string.model_intro_metric_meaning_ifbench)
    ModelIntroMetricMeaning.AGENT_TOOL -> stringResource(R.string.model_intro_metric_meaning_agent_tool)
    ModelIntroMetricMeaning.LONG_CONTEXT -> stringResource(R.string.model_intro_metric_meaning_long_context)
    ModelIntroMetricMeaning.CODING -> stringResource(R.string.model_intro_metric_meaning_coding)
    ModelIntroMetricMeaning.MATH -> stringResource(R.string.model_intro_metric_meaning_math)
    ModelIntroMetricMeaning.HALLUCINATION -> stringResource(R.string.model_intro_metric_meaning_hallucination)
    ModelIntroMetricMeaning.HLE_DIAMOND -> stringResource(R.string.model_intro_metric_meaning_hle)
    ModelIntroMetricMeaning.BRIEFCASE -> stringResource(R.string.model_intro_metric_meaning_briefcase)
    ModelIntroMetricMeaning.ARENA_TEXT_OVERALL -> stringResource(R.string.model_intro_metric_meaning_arena_text_overall)
    ModelIntroMetricMeaning.ARENA_TEXT_CHINESE -> stringResource(R.string.model_intro_metric_meaning_arena_text_zh)
    ModelIntroMetricMeaning.ARENA_VISION_OVERALL -> stringResource(R.string.model_intro_metric_meaning_arena_vision_overall)
    ModelIntroMetricMeaning.ARENA_VISION_CHINESE -> stringResource(R.string.model_intro_metric_meaning_arena_vision_zh)
    ModelIntroMetricMeaning.ARENA_VISION_CAPTION -> stringResource(R.string.model_intro_metric_meaning_arena_vision_caption)
    ModelIntroMetricMeaning.LIVEBENCH_REASONING -> stringResource(R.string.model_intro_metric_meaning_livebench_reason)
    ModelIntroMetricMeaning.LIVEBENCH_CODING -> stringResource(R.string.model_intro_metric_meaning_livebench_code)
    ModelIntroMetricMeaning.LIVEBENCH_AGENT -> stringResource(R.string.model_intro_metric_meaning_livebench_agent)
    ModelIntroMetricMeaning.IMAGE_T2I_ELO -> stringResource(R.string.model_intro_metric_meaning_image_t2i)
    ModelIntroMetricMeaning.IMAGE_EDIT_ELO -> stringResource(R.string.model_intro_metric_meaning_image_edit)
    ModelIntroMetricMeaning.GENEVAL -> stringResource(R.string.model_intro_metric_meaning_geneval)
    ModelIntroMetricMeaning.DPG_BENCH -> stringResource(R.string.model_intro_metric_meaning_dpg)
    ModelIntroMetricMeaning.LONGTEXT_BENCH -> stringResource(R.string.model_intro_metric_meaning_longtext)
    ModelIntroMetricMeaning.HPSV3 -> stringResource(R.string.model_intro_metric_meaning_hps)
    ModelIntroMetricMeaning.CUSTOM -> null
}

@Composable
private fun meterScaleText(meter: ModelIntroBenchmarkMeter): String? = when (meter.scale) {
    ModelIntroMetricScale.PERCENT -> stringResource(R.string.model_intro_metric_scale_percent)
    ModelIntroMetricScale.UNIT_ONE -> stringResource(R.string.model_intro_metric_scale_unit)
    ModelIntroMetricScale.ARENA_ELO -> stringResource(R.string.model_intro_metric_scale_elo)
    ModelIntroMetricScale.RANK_OF_TOTAL -> if (meter.rank != null && meter.total != null) {
        stringResource(R.string.model_intro_metric_scale_rank, meter.rank, meter.total)
    } else null
    ModelIntroMetricScale.HPS_SCORE -> stringResource(R.string.model_intro_metric_scale_hps)
    ModelIntroMetricScale.INDEX_SCORE -> stringResource(R.string.model_intro_metric_scale_index)
    ModelIntroMetricScale.CUSTOM -> null
}
