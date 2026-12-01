package com.muyuchat.feature.settings

import com.muyuchat.core.designsystem.LocalMcaDarkTheme
import com.muyuchat.core.designsystem.LocalMcaSoftGlassTheme
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.mcaSoftGlass
import com.muyuchat.core.designsystem.mcaTabularNumbers
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaMotion
import com.muyuchat.core.designsystem.mcaPressScale

@Composable
internal fun ExpandableSettingsCard(
    title: String,
    summary: String,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    content: @Composable () -> Unit
) {
    RuntimeSurfaceCard(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalSpacing = 10.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .animateContentSize(McaMotion.sizeChangePx),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            ExpandableSettingsHeader(
                title = title,
                summary = summary,
                expanded = expanded,
                icon = icon,
                onClick = { onExpandedChange(!expanded) }
            )
            // Size is owned by animateContentSize above; this only fades the expanded content.
            AnimatedVisibility(
                visible = expanded,
                enter = fadeIn(animationSpec = McaMotion.fade()),
                exit = fadeOut(animationSpec = McaMotion.fade())
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    HorizontalDivider(
                        thickness = McaHairline.Width,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                    )
                    content()
                }
            }
        }
    }
}

@Composable
internal fun ExpandableSettingsInlineSection(
    title: String,
    summary: String,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val sectionShape = RoundedCornerShape(12.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.36f), sectionShape)
            .border(
                McaHairline.Width,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.38f),
                sectionShape
            )
            .animateContentSize(McaMotion.sizeChangePx)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        ExpandableSettingsHeader(
            title = title,
            summary = summary,
            expanded = expanded,
            onClick = { onExpandedChange(!expanded) }
        )
        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(animationSpec = McaMotion.fade()),
            exit = fadeOut(animationSpec = McaMotion.fade())
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                content()
            }
        }
    }
}

@Composable
private fun ExpandableSettingsHeader(
    title: String,
    summary: String,
    expanded: Boolean,
    onClick: () -> Unit,
    icon: ImageVector? = null
) {
    val interactionSource = remember { MutableInteractionSource() }
    // i18n: Modifier.semantics { } is not a composable scope, so both state labels are read here at
    // the composable top level and only referenced inside the lambda below.
    val collapseStateDescription = stringResource(R.string.settings_support_action_collapse)
    val expandStateDescription = stringResource(R.string.settings_support_action_expand)
    // Draw-phase rotation: the arrow never re-composes while the spring runs.
    val rotation = animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = McaMotion.sizeChange,
        label = "settings-expand-arrow"
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // Accessibility: the two-line header makes this row a full-width click target; keep it
            // at least 44dp tall without changing typography or horizontal density.
            .heightIn(min = 44.dp)
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(bounded = true),
                onClick = onClick
            )
            .semantics {
                // The clickable row, not the decorative chevron, announces the expand state.
                role = Role.Button
                stateDescription = if (expanded) collapseStateDescription else expandStateDescription
            }
            .mcaPressScale(interactionSource),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            RuntimeIconPlate(icon = icon)
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(
                summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        // Decorative: the header row above already announces expanded/collapsed.
        Icon(
            imageVector = McaIcons.KeyboardArrowDown,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.graphicsLayer { rotationZ = rotation.value }
        )
    }
}

@Composable
internal fun HelpTextBlock(
    title: String,
    primary: String,
    secondary: String
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, fontWeight = FontWeight.Bold)
        Text(primary, style = MaterialTheme.typography.bodySmall)
        Text(
            secondary,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * Resolved labels for [toEvidenceText].
 *
 * The copied report used to be assembled from Chinese literals inside a pure function invoked by
 * the copy button's `scope.launch { }`. A callback is not a composable scope, so the text stayed
 * Chinese even in an English UI. [webSearchEvidenceCopy] resolves every label from
 * `strings_sett_settings_support.xml` in composition; the pure builder below only lays the values
 * out. Its decisions still read structured fields only (`success`, list emptiness, scores) and
 * never a user-visible sentence, so an English diagnostic is laid out exactly like a Chinese one.
 */
internal data class WebSearchEvidenceCopy(
    val title: String,
    val status: String,
    val statusSuccess: String,
    val statusIncomplete: String,
    val service: String,
    val trigger: String,
    val time: String,
    val elapsed: String,
    val sourceCount: String,
    val cache: String,
    val closedLoopEvidence: String,
    val triggerReasons: String,
    val warnings: String,
    val health: String,
    val healthReasons: String,
    val advice: String,
    val quality: String,
    val sourceTypes: String,
    val qualityReasons: String,
    val researchConfidence: String,
    val evidenceGroups: String,
    val conflicts: String,
    val synthesis: String,
    val question: String,
    val emptyQuestion: String,
    val result: String,
    val searchedQueries: String,
    val directUrls: String,
    val sources: String,
    val sourceKind: String,
    val snippet: String,
    val listSeparator: String
)

/**
 * Resolves the evidence-report labels once per card, in composition. The copy button callback
 * cannot call `stringResource`, so it captures this resolved value instead.
 */
@Composable
internal fun webSearchEvidenceCopy(): WebSearchEvidenceCopy = WebSearchEvidenceCopy(
    title = stringResource(R.string.settings_support_evidence_title),
    status = stringResource(R.string.settings_support_evidence_status),
    statusSuccess = stringResource(R.string.settings_support_evidence_status_success),
    statusIncomplete = stringResource(R.string.settings_support_evidence_status_incomplete),
    service = stringResource(R.string.settings_support_evidence_service),
    trigger = stringResource(R.string.settings_support_evidence_trigger),
    time = stringResource(R.string.settings_support_evidence_time),
    elapsed = stringResource(R.string.settings_support_evidence_elapsed),
    sourceCount = stringResource(R.string.settings_support_evidence_source_count),
    cache = stringResource(R.string.settings_support_evidence_cache),
    closedLoopEvidence = stringResource(R.string.settings_support_evidence_closed_loop),
    triggerReasons = stringResource(R.string.settings_support_evidence_trigger_reasons),
    warnings = stringResource(R.string.settings_support_evidence_warnings),
    health = stringResource(R.string.settings_support_evidence_health),
    healthReasons = stringResource(R.string.settings_support_evidence_health_reasons),
    advice = stringResource(R.string.settings_support_evidence_advice),
    quality = stringResource(R.string.settings_support_evidence_quality),
    sourceTypes = stringResource(R.string.settings_support_evidence_source_types),
    qualityReasons = stringResource(R.string.settings_support_evidence_quality_reasons),
    researchConfidence = stringResource(R.string.settings_support_evidence_research_confidence),
    evidenceGroups = stringResource(R.string.settings_support_evidence_groups),
    conflicts = stringResource(R.string.settings_support_evidence_conflicts),
    synthesis = stringResource(R.string.settings_support_evidence_synthesis),
    question = stringResource(R.string.settings_support_evidence_question),
    emptyQuestion = stringResource(R.string.settings_support_evidence_empty_question),
    result = stringResource(R.string.settings_support_evidence_result),
    searchedQueries = stringResource(R.string.settings_support_evidence_queries),
    directUrls = stringResource(R.string.settings_support_evidence_pages),
    sources = stringResource(R.string.settings_support_evidence_sources),
    sourceKind = stringResource(R.string.settings_support_evidence_source_kind),
    snippet = stringResource(R.string.settings_support_evidence_snippet),
    listSeparator = stringResource(R.string.settings_support_evidence_list_separator)
)

internal fun WebSearchDiagnosticUiItem.toEvidenceText(copy: WebSearchEvidenceCopy): String =
    buildString {
        appendLine(copy.title)
        appendLine("${copy.status}: ${if (success) copy.statusSuccess else copy.statusIncomplete}")
        appendLine("${copy.service}: $providerLabel")
        appendLine("${copy.trigger}: $triggerModeLabel")
        appendLine("${copy.time}: $createdAtText")
        appendLine("${copy.elapsed}: ${elapsedMs}ms")
        appendLine("${copy.sourceCount}: $sourceCount")
        if (cacheStatus.isNotBlank()) {
            appendLine("${copy.cache}: $cacheStatus")
        }
        if (closedLoopChecks.isNotEmpty()) {
            appendLine("${copy.closedLoopEvidence}:")
            closedLoopChecks.forEachIndexed { index, value ->
                appendLine("${index + 1}. $value")
            }
        }
        if (triggerReasons.isNotEmpty()) {
            appendLine("${copy.triggerReasons}:")
            triggerReasons.forEachIndexed { index, value ->
                appendLine("${index + 1}. $value")
            }
        }
        if (warnings.isNotEmpty()) {
            appendLine("${copy.warnings}:")
            warnings.forEachIndexed { index, value ->
                appendLine("${index + 1}. $value")
            }
        }
        if (healthLabel.isNotBlank()) {
            appendLine("${copy.health}: $healthLabel ($healthScore/100)")
            if (healthReasons.isNotEmpty()) {
                appendLine("${copy.healthReasons}: ${healthReasons.joinToString(copy.listSeparator)}")
            }
        }
        val troubleshootingAdvice = webSearchTroubleshootingAdvice()
        if (troubleshootingAdvice.isNotEmpty()) {
            appendLine("${copy.advice}:")
            troubleshootingAdvice.forEachIndexed { index, value ->
                appendLine("${index + 1}. $value")
            }
        }
        if (qualityLabel.isNotBlank()) {
            appendLine("${copy.quality}: $qualityLabel ($qualityScore/100)")
            if (sourceTrustSummary.isNotEmpty()) {
                appendLine("${copy.sourceTypes}: ${sourceTrustSummary.joinToString(copy.listSeparator)}")
            }
            if (qualityReasons.isNotEmpty()) {
                appendLine("${copy.qualityReasons}: ${qualityReasons.joinToString(copy.listSeparator)}")
            }
        }
        if (researchConfidenceLabel.isNotBlank()) {
            appendLine("${copy.researchConfidence}: $researchConfidenceLabel ($researchConfidenceScore/100)")
            if (researchEvidenceGroups.isNotEmpty()) {
                appendLine("${copy.evidenceGroups}: ${researchEvidenceGroups.joinToString(copy.listSeparator)}")
            }
            if (researchConflictWarnings.isNotEmpty()) {
                appendLine("${copy.conflicts}: ${researchConflictWarnings.joinToString(copy.listSeparator)}")
            }
            if (researchSynthesisGuidance.isNotEmpty()) {
                appendLine("${copy.synthesis}: ${researchSynthesisGuidance.joinToString(copy.listSeparator)}")
            }
        }
        appendLine("${copy.question}: ${query.ifBlank { copy.emptyQuestion }}")
        appendLine("${copy.result}: $message")
        if (searchedQueries.isNotEmpty()) {
            appendLine("${copy.searchedQueries}:")
            searchedQueries.forEachIndexed { index, value ->
                appendLine("${index + 1}. $value")
            }
        }
        if (directUrls.isNotEmpty()) {
            appendLine("${copy.directUrls}:")
            directUrls.forEachIndexed { index, value ->
                appendLine("${index + 1}. $value")
            }
        }
        if (topSources.isNotEmpty()) {
            appendLine("${copy.sources}:")
            topSources.forEachIndexed { index, source ->
                appendLine("${index + 1}. ${source.title.ifBlank { source.url }}")
                appendLine("   URL: ${source.url}")
                if (source.trustLabel.isNotBlank() || source.hostLabel.isNotBlank()) {
                    appendLine("   ${copy.sourceKind}: ${listOf(source.trustLabel, source.hostLabel).filter { it.isNotBlank() }.joinToString(" · ")}")
                }
                if (source.provider.isNotBlank()) appendLine("   Provider: ${source.provider}")
                if (source.snippet.isNotBlank()) appendLine("   ${copy.snippet}: ${source.snippet}")
            }
        }
    }.trim()

@Composable
internal fun InfoCard(
    title: String,
    primary: String,
    secondary: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    tone: RuntimeTone = RuntimeTone.ACCENT
) {
    RuntimeSurfaceCard(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalSpacing = 8.dp
    ) {
        if (icon != null) {
            RuntimeCardHeader(icon = icon, title = title, tone = tone)
        } else {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        Text(
            text = primary,
            style = MaterialTheme.typography.bodyMedium.mcaTabularNumbers(),
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface
        )
        if (secondary.isNotBlank()) {
            Text(
                text = secondary,
                style = MaterialTheme.typography.bodySmall.mcaTabularNumbers(),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
internal fun InfoLine(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodySmall)
    }
}

// i18n：formatKb / formatBytes / formatTokenCount 只输出 GB / MB / KB / B / M / k 这类与语言无关的
// 单位缩写，中英文写法一致，保持不抽取。
internal fun formatKb(kb: Long): String {
    val gb = kb / 1024.0 / 1024.0
    val mb = kb / 1024.0
    return if (gb >= 1.0) "%.2f GB".format(gb) else "%.0f MB".format(mb)
}

internal fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val units = listOf("B", "KB", "MB", "GB")
    var value = bytes.toDouble()
    var unitIndex = 0
    while (value >= 1024.0 && unitIndex < units.lastIndex) {
        value /= 1024.0
        unitIndex += 1
    }
    return if (unitIndex == 0) {
        "${value.toLong()} ${units[unitIndex]}"
    } else {
        "%.1f %s".format(value, units[unitIndex])
    }
}

/** Token counts are read at a glance, so keep them short instead of printing every digit. */
internal fun formatTokenCount(tokens: Long): String = when {
    tokens <= 0L -> "0"
    tokens >= 1_000_000L -> "%.1fM".format(tokens / 1_000_000.0)
    tokens >= 1_000L -> "%.1fk".format(tokens / 1_000.0)
    else -> tokens.toString()
}

internal fun shortName(value: String): String =
    value.substringAfterLast('/')
        .substringAfterLast('\\')
        .ifBlank { value }
        .let { if (it.length > 32) it.take(29) + "..." else it }

/**
 * Stable, non-localized class of a runtime statistics error.
 *
 * [com.muyuchat.core.engine.RuntimeStats.lastError] is written by the engine/native layer and by
 * `error.message`: those are developer-facing English wire strings (`no backends are loaded`,
 * `connection abort`, ...) that are never localized. The settings card used to scan that text
 * inline and then return a Chinese sentence from the same function. The scan now happens once here
 * and callers switch on this enum; the user-visible sentence lives in
 * `strings_sett_settings_support.xml` and is resolved by the composable through
 * [RuntimeFailureCopy].
 */
internal enum class RuntimeFailureKind {
    NO_BACKEND_LOADED,
    CONNECTION_ABORTED,
    OUT_OF_MEMORY,
    NOT_GGUF,
    UNSPECIFIED
}

/** Resolved, localized sentences for [RuntimeFailureKind]; resolved with `stringResource`. */
internal data class RuntimeFailureCopy(
    val noBackendLoaded: String,
    val connectionAborted: String,
    val outOfMemory: String,
    val notGguf: String
)

private const val NO_BACKEND_WIRE_TEXT = "no backends are loaded"
private const val CONNECTION_ABORT_WIRE_TEXT = "connection abort"
private const val OUT_OF_MEMORY_WIRE_TEXT = "out of memory"
private const val OOM_WIRE_TEXT = "oom"
private const val NOT_GGUF_WIRE_TEXT = "not gguf"

/** Classifies a runtime error without reading any localized copy. */
internal fun runtimeFailureKind(error: String): RuntimeFailureKind {
    val lower = error.lowercase()
    return when {
        NO_BACKEND_WIRE_TEXT in error -> RuntimeFailureKind.NO_BACKEND_LOADED
        CONNECTION_ABORT_WIRE_TEXT in lower -> RuntimeFailureKind.CONNECTION_ABORTED
        OUT_OF_MEMORY_WIRE_TEXT in lower || OOM_WIRE_TEXT in lower -> RuntimeFailureKind.OUT_OF_MEMORY
        NOT_GGUF_WIRE_TEXT in lower -> RuntimeFailureKind.NOT_GGUF
        else -> RuntimeFailureKind.UNSPECIFIED
    }
}

internal fun friendlyError(error: String, copy: RuntimeFailureCopy): String =
    when (runtimeFailureKind(error)) {
        RuntimeFailureKind.NO_BACKEND_LOADED -> copy.noBackendLoaded
        RuntimeFailureKind.CONNECTION_ABORTED -> copy.connectionAborted
        RuntimeFailureKind.OUT_OF_MEMORY -> copy.outOfMemory
        RuntimeFailureKind.NOT_GGUF -> copy.notGguf
        RuntimeFailureKind.UNSPECIFIED ->
            error.lineSequence().firstOrNull().orEmpty().let { if (it.length > 80) it.take(77) + "..." else it }
    }
