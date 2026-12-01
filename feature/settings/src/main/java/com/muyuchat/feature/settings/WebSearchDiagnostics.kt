package com.muyuchat.feature.settings

import com.muyuchat.core.designsystem.*
import com.muyuchat.core.designsystem.McaTextField

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings as AndroidSettings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.mcaPressScale
import kotlinx.coroutines.launch
import java.net.URI

/**
 * Machine-readable health band of one diagnostic.
 *
 * The localised health label is display copy only; every branch in this file reads the band (or
 * another typed signal below), so an English build classifies exactly like a Chinese one.
 * [WebSearchHealthBand.UNKNOWN] means the producer did not supply a band (a legacy persisted
 * record); it never means "healthy".
 */
enum class WebSearchHealthBand {
    HEALTHY,
    DEGRADED,
    NEEDS_ATTENTION,
    FAILED,
    UNKNOWN;

    val needsAttention: Boolean
        get() = this == NEEDS_ATTENTION || this == FAILED

    companion object {
        fun fromWireName(value: String?): WebSearchHealthBand =
            entries.firstOrNull { it.name == value } ?: UNKNOWN

        /**
         * Producer-side band for a computed health score. This is the single place the score
         * thresholds live: the app layer derives its display label from this band, so the label and
         * the band can never disagree.
         */
        fun fromScore(score: Int): WebSearchHealthBand = when {
            score >= 82 -> HEALTHY
            score >= 58 -> DEGRADED
            score >= 28 -> NEEDS_ATTENTION
            else -> FAILED
        }

        /**
         * Legacy persisted records predate [WebSearchHealthBand]. Their health score is the stable,
         * non-localised signal the producer already derived the label from, so the band can be
         * restored from it; [hasExplicitLabel] keeps a record without any health information at
         * [UNKNOWN] instead of guessing.
         */
        fun fromLegacyScore(score: Int, hasExplicitLabel: Boolean): WebSearchHealthBand =
            if (hasExplicitLabel) fromScore(score) else UNKNOWN
    }
}

/**
 * Machine-readable diagnostic issue classes. These are the only inputs the troubleshooting advice,
 * the evidence sections and the status panel branch on; the texts a user reads are rendered from
 * resources separately. Never localise the enum names: they are wire identifiers.
 */
enum class WebSearchIssueKind {
    /** Provider rejected the credential (HTTP 401/403). */
    AUTH,

    /** The configured endpoint path does not exist (HTTP 404). */
    ENDPOINT_PATH,

    /** Provider applied a rate limit (HTTP 429). */
    RATE_LIMIT,

    /** Provider rejected the request parameters (HTTP 400). */
    BAD_REQUEST,

    /** Provider failed server-side (HTTP 5xx). */
    SERVER_ERROR,

    /** Device could not resolve the provider host. */
    NETWORK_DNS,

    /** The device/environment reports no usable network for the preflight. */
    NETWORK_UNAVAILABLE,

    /** The request timed out. */
    TIMEOUT,

    /** The connection to the provider could not be established. */
    CONNECTION_FAILED,

    /** TLS negotiation with the provider failed. */
    TLS_FAILURE,

    /** The provider returned no usable sources. */
    EMPTY_RESULTS,

    /** Sources were found but filtered out as insufficiently relevant. */
    LOW_RELEVANCE,

    /** A page read was refused by the restricted-address policy. */
    SECURITY_BLOCKED,

    /** The configured provider is the public JSON protocol self-check source. */
    PUBLIC_CHECK_SOURCE,

    /** The endpoint is blank or malformed. */
    ENDPOINT_INVALID,

    /** The provider requires an API key and none is configured. */
    API_KEY_MISSING,

    /** Web search is disabled, so the request could not run. */
    DISABLED,

    /** A network preflight reported at least one item that needs attention. */
    PREFLIGHT_ATTENTION,

    /** The operation could not start because the configuration was incomplete. */
    CONFIG_INCOMPLETE;

    companion object {
        fun fromWireName(value: String): WebSearchIssueKind? = entries.firstOrNull { it.name == value }

        fun fromWireNames(values: Iterable<String>): Set<WebSearchIssueKind> =
            values.mapNotNull(::fromWireName).toSet()
    }
}

/** Machine-readable class of one closed-loop evidence line; used for grouping, not for wording. */
enum class WebSearchCheckKind {
    CLOSED_LOOP,
    CITATION_AUDIT;

    companion object {
        fun fromWireName(value: String): WebSearchCheckKind? = entries.firstOrNull { it.name == value }
    }
}

/** One closed-loop evidence line plus the machine-readable class it belongs to. */
data class WebSearchClosedLoopCheck(
    val kind: WebSearchCheckKind,
    val text: String
)

fun closedLoopChecksOf(vararg texts: String): List<WebSearchClosedLoopCheck> =
    texts.map { WebSearchClosedLoopCheck(WebSearchCheckKind.CLOSED_LOOP, it) }

/** Network problems for which the two "open network settings" shortcuts are the next step. */
private val networkTroubleshootingKinds = setOf(
    WebSearchIssueKind.NETWORK_DNS,
    WebSearchIssueKind.NETWORK_UNAVAILABLE
)

/**
 * Grouped evidence: the UI renders citation-audit lines in their own section and the remaining
 * closed-loop lines in the closed-loop section. Lines without a recorded kind (legacy persisted
 * records) stay in the closed-loop section, which is also where they were shown before.
 */
internal fun WebSearchDiagnosticUiItem.checkTexts(kind: WebSearchCheckKind): List<String> =
    closedLoopChecks.filterIndexed { index, _ ->
        (checkKinds.getOrNull(index) ?: WebSearchCheckKind.CLOSED_LOOP) == kind
    }

/** The preflight network shortcuts only apply to a failed network preflight. */
internal val WebSearchDiagnosticUiItem.needsNetworkTroubleshootingActions: Boolean
    get() = WebSearchIssueKind.PREFLIGHT_ATTENTION in issueKinds &&
        issueKinds.any { it in networkTroubleshootingKinds }

@Composable
internal fun WebSearchTestStatusPanel(
    statusMessage: String?,
    latestDiagnostic: WebSearchDiagnosticUiItem?,
    configured: Boolean,
    busy: Boolean
) {
    val context = LocalContext.current
    val readyMessage = stringResource(R.string.web_search_diagnostics_panel_ready_message)
    val setupMessage = stringResource(R.string.web_search_diagnostics_panel_setup_message)
    val panelTitle = stringResource(R.string.web_search_diagnostics_panel_title)
    val openNetworkSettings = stringResource(R.string.web_search_diagnostics_action_open_network_settings)
    val appNetworkPermission = stringResource(R.string.web_search_diagnostics_action_app_network_permission)
    val statusCompleted = stringResource(R.string.web_search_diagnostics_panel_status_completed)
    val statusIncomplete = stringResource(R.string.web_search_diagnostics_panel_status_incomplete)
    val message = statusMessage
        ?: latestDiagnostic?.message
        ?: if (configured) readyMessage else setupMessage
    // W9-1: the attention state is the structured outcome of the last recorded test, evaluated
    // once per diagnostic value instead of on every recomposition of the settings page. Every test
    // operation records a diagnostic (including the "cannot start yet" paths), so no branch has to
    // match localised status copy.
    val needsAttention = remember(latestDiagnostic?.success) {
        latestDiagnostic?.success == false
    }
    val accent = if (needsAttention) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    val panelShape = RoundedCornerShape(12.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(accent.copy(alpha = 0.08f), panelShape)
            .border(McaHairline.Width, accent.copy(alpha = 0.22f), panelShape)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (busy) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(modifier = Modifier.size(6.dp))
            }
            Text(panelTitle, fontWeight = FontWeight.Bold, color = accent)
        }
        Text(
            message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface
        )
        if (latestDiagnostic != null) {
            val statusLine = stringResource(
                R.string.web_search_diagnostics_panel_status_line,
                latestDiagnostic.providerLabel,
                if (latestDiagnostic.success) statusCompleted else statusIncomplete,
                latestDiagnostic.sourceCount,
                latestDiagnostic.elapsedMs,
                latestDiagnostic.createdAtText
            )
            Text(
                statusLine,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (latestDiagnostic.query.isNotBlank()) {
                Text(
                    stringResource(R.string.web_search_diagnostics_panel_query_line, latestDiagnostic.query),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (latestDiagnostic?.needsNetworkTroubleshootingActions == true) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                McaButton(style = McaButtonStyle.Text,
                    onClick = { context.openMcaNetworkSettings() },
                    modifier = Modifier.weight(1f)
                ) {
                    Text(openNetworkSettings)
                }
                McaButton(style = McaButtonStyle.Text,
                    onClick = { context.openMcaAppSettings() },
                    modifier = Modifier.weight(1f)
                ) {
                    Text(appNetworkPermission)
                }
            }
        }
    }
}

@Composable
internal fun BackupProviderEditor(
    title: String,
    enabled: Boolean,
    provider: String,
    endpoint: String,
    apiKey: String,
    providerItems: List<Pair<String, String>>,
    onEnabledChange: (Boolean) -> Unit,
    onProviderChange: (String) -> Unit,
    onEndpointChange: (String) -> Unit,
    onApiKeyChange: (String) -> Unit
) {
    val endpointPlaceholder = when (provider) {
        "SEARXNG" -> "https://your-searxng.example"
        "BRAVE" -> "https://api.search.brave.com/res/v1/web/search"
        "TAVILY" -> "https://api.tavily.com/search"
        "JINA" -> "https://s.jina.ai"
        else -> "https://your-search-api.example/search"
    }
    val needsApiKey = provider == "BRAVE" || provider == "TAVILY" || provider == "JINA"
    val enabledNote = stringResource(R.string.web_search_diagnostics_backup_enabled_note)
    val disabledNote = stringResource(R.string.web_search_diagnostics_backup_disabled_note)
    val endpointLabel = stringResource(R.string.web_search_diagnostics_field_endpoint)
    val apiKeyLabel = stringResource(R.string.web_search_diagnostics_field_api_key)
    val apiKeyOptionalLabel = stringResource(R.string.web_search_diagnostics_field_api_key_optional)
    val providerKeyPlaceholder = stringResource(R.string.web_search_diagnostics_placeholder_provider_key)
    val customAuthPlaceholder = stringResource(R.string.web_search_diagnostics_placeholder_custom_auth)
    val editorShape = RoundedCornerShape(12.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.32f), editorShape)
            .border(McaHairline.Width, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.36f), editorShape)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(title, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(12.dp))
                McaSwitch(checked = enabled, onCheckedChange = onEnabledChange, contentDescription = title)
            }
            Text(
                if (enabled) enabledNote else disabledNote,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (enabled) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                providerItems.forEach { item ->
                    McaChip(
                        selected = provider == item.first,
                        onClick = { onProviderChange(item.first) },
                        label = { Text(item.second) }
                    )
                }
            }
            McaTextField(
                value = endpoint,
                onValueChange = onEndpointChange,
                label = { Text(endpointLabel) },
                placeholder = { Text(endpointPlaceholder) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            McaTextField(
                value = apiKey,
                onValueChange = onApiKeyChange,
                label = { Text(if (needsApiKey) apiKeyLabel else apiKeyOptionalLabel) },
                placeholder = { Text(if (needsApiKey) providerKeyPlaceholder else customAuthPlaceholder) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
internal fun WebSearchDiagnosticCard(
    item: WebSearchDiagnosticUiItem,
    onOpenWebPage: (String) -> Unit = {}
) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    // W9-1: group the diagnostic evidence once per item value. Grouping reads the recorded
    // machine-readable check class, not the localised check text, so an English build groups the
    // citation audit exactly like a Chinese one.
    val citationChecks = remember(item) { item.checkTexts(WebSearchCheckKind.CITATION_AUDIT) }
    val closedLoopChecks = remember(item) { item.checkTexts(WebSearchCheckKind.CLOSED_LOOP) }
    val troubleshootingAdvice = remember(item) { item.webSearchTroubleshootingAdvice() }
    val citationWarning = item.citationAuditWarning
    val cardStatusSuccess = stringResource(R.string.web_search_diagnostics_card_status_success)
    val cardStatusIncomplete = stringResource(R.string.web_search_diagnostics_card_status_incomplete)
    val sourceCountText = stringResource(R.string.web_search_diagnostics_card_source_count, item.sourceCount)
    val elapsedMetric = stringResource(R.string.web_search_diagnostics_metric_elapsed, item.elapsedMs)
    val healthMetric = if (item.healthLabel.isNotBlank()) {
        stringResource(R.string.web_search_diagnostics_metric_health, item.healthLabel, item.healthScore)
    } else {
        ""
    }
    val qualityMetric = if (item.qualityLabel.isNotBlank()) {
        stringResource(R.string.web_search_diagnostics_metric_quality, item.qualityLabel, item.qualityScore)
    } else {
        ""
    }
    val sectionQuestion = stringResource(R.string.web_search_diagnostics_section_question)
    val emptyQuery = stringResource(R.string.web_search_diagnostics_empty_query)
    val sectionTrigger = stringResource(R.string.web_search_diagnostics_section_trigger)
    val emptyTrigger = stringResource(R.string.web_search_diagnostics_empty_trigger)
    val sectionSearch = stringResource(R.string.web_search_diagnostics_section_search)
    val emptySearch = stringResource(R.string.web_search_diagnostics_empty_search)
    val sectionHealth = stringResource(R.string.web_search_diagnostics_section_health)
    val emptyHealth = stringResource(R.string.web_search_diagnostics_empty_health)
    val sectionAdvice = stringResource(R.string.web_search_diagnostics_section_advice)
    val sectionQuality = stringResource(R.string.web_search_diagnostics_section_quality)
    val emptyQuality = stringResource(R.string.web_search_diagnostics_empty_quality)
    val sectionResearch = stringResource(R.string.web_search_diagnostics_section_research)
    val emptyResearch = stringResource(R.string.web_search_diagnostics_empty_research)
    val sectionClosedLoop = stringResource(R.string.web_search_diagnostics_section_closed_loop)
    val sectionCitationAudit = stringResource(R.string.web_search_diagnostics_section_citation_audit)
    val copyDiagnostics = stringResource(R.string.web_search_diagnostics_action_copy_diagnostics)
    val evidenceClipLabel = stringResource(R.string.web_search_diagnostics_evidence_clip_label)
    // i18n: the copied report is rendered in the click callback's `scope.launch { }`, which cannot
    // call stringResource. Resolve its labels here, in composition, and hand them to the pure
    // builder; the report then follows the display language instead of always using Chinese.
    val evidenceCopy = webSearchEvidenceCopy()
    val searchedQueriesLine = if (item.searchedQueries.isNotEmpty()) {
        stringResource(
            R.string.web_search_diagnostics_label_searched_queries,
            item.searchedQueries.joinToString(" / ")
        )
    } else {
        ""
    }
    val directUrlsLine = if (item.directUrls.isNotEmpty()) {
        stringResource(
            R.string.web_search_diagnostics_label_direct_urls,
            item.directUrls.joinToString(" / ")
        )
    } else {
        ""
    }
    val warningLines = item.warnings.take(4).map { warning ->
        stringResource(R.string.web_search_diagnostics_label_warning, warning)
    }
    val uncertaintyLines = item.researchConflictWarnings.take(4).map { uncertainty ->
        stringResource(R.string.web_search_diagnostics_label_uncertainty, uncertainty)
    }
    val suggestionLines = item.researchSynthesisGuidance.take(3).map { suggestion ->
        stringResource(R.string.web_search_diagnostics_label_suggestion, suggestion)
    }
    val researchConfidenceMetric = if (item.researchConfidenceLabel.isNotBlank()) {
        stringResource(
            R.string.web_search_diagnostics_metric_research_confidence,
            item.researchConfidenceLabel,
            item.researchConfidenceScore
        )
    } else {
        ""
    }
    RuntimeSurfaceCard(
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        verticalSpacing = 10.dp
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(if (item.success) cardStatusSuccess else cardStatusIncomplete, fontWeight = FontWeight.Bold)
                Text(
                    "${item.providerLabel} · ${item.triggerModeLabel} · ${item.createdAtText}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                sourceCountText,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }
        DiagnosticMetricRow(
            values = buildList {
                add(elapsedMetric)
                if (healthMetric.isNotBlank()) add(healthMetric)
                if (qualityMetric.isNotBlank()) add(qualityMetric)
                if (item.cacheStatus.isNotBlank()) add(item.cacheStatus)
            }
        )
        DiagnosticEvidenceSection(
            title = sectionQuestion,
            values = listOf(item.query.ifBlank { emptyQuery }, item.message)
        )
        DiagnosticEvidenceSection(
            title = sectionTrigger,
            values = item.triggerReasons.take(5),
            emptyText = emptyTrigger
        )
        DiagnosticEvidenceSection(
            title = sectionSearch,
            values = buildList {
                if (searchedQueriesLine.isNotBlank()) add(searchedQueriesLine)
                if (directUrlsLine.isNotBlank()) add(directUrlsLine)
                addAll(warningLines)
            },
            error = item.warnings.isNotEmpty(),
            emptyText = emptySearch
        )
        DiagnosticEvidenceSection(
            title = sectionHealth,
            values = buildList {
                if (item.healthLabel.isNotBlank()) add("${item.healthLabel} · ${item.healthScore}/100")
                addAll(item.healthReasons.take(6))
            },
            // The health section is an error section only when the structured health band says
            // so; the health label itself is display copy rendered from the record.
            error = item.healthBand.needsAttention,
            emptyText = emptyHealth
        )
        if (troubleshootingAdvice.isNotEmpty()) {
            DiagnosticEvidenceSection(
                title = sectionAdvice,
                values = troubleshootingAdvice,
                error = item.healthBand.needsAttention || item.warnings.isNotEmpty()
            )
        }
        DiagnosticEvidenceSection(
            title = sectionQuality,
            values = buildList {
                if (item.qualityLabel.isNotBlank()) add("${item.qualityLabel} · ${item.qualityScore}/100")
                addAll(item.sourceTrustSummary.take(4))
                addAll(item.qualityReasons.take(5))
            },
            emptyText = emptyQuality
        )
        DiagnosticEvidenceSection(
            title = sectionResearch,
            values = buildList {
                if (researchConfidenceMetric.isNotBlank()) add(researchConfidenceMetric)
                addAll(item.researchEvidenceGroups.take(5))
                addAll(uncertaintyLines)
                addAll(suggestionLines)
            },
            error = item.researchConflictWarnings.isNotEmpty(),
            emptyText = emptyResearch
        )
        if (closedLoopChecks.isNotEmpty()) {
            DiagnosticEvidenceSection(
                title = sectionClosedLoop,
                values = closedLoopChecks.take(5)
            )
        }
        if (citationChecks.isNotEmpty()) {
            DiagnosticEvidenceSection(
                title = sectionCitationAudit,
                values = citationChecks.take(4),
                error = citationWarning
            )
        }
        if (item.topSources.isNotEmpty()) {
            HorizontalDivider(
                thickness = McaHairline.Width,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.42f)
            )
            item.topSources.forEach { source ->
                DiagnosticSourceRow(
                    source = source,
                    onOpenWebPage = onOpenWebPage
                )
            }
        }
        McaButton(
            style = McaButtonStyle.Text,
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                scope.launch {
                    clipboard.setClipEntry(
                        ClipEntry(
                            ClipData.newPlainText(
                                evidenceClipLabel,
                                item.toEvidenceText(evidenceCopy)
                            )
                        )
                    )
                }
            }
        ) {
            Icon(McaIcons.ContentCopy, contentDescription = null)
            Text(copyDiagnostics, modifier = Modifier.padding(start = 6.dp))
        }
    }
}

@Composable
private fun DiagnosticMetricRow(values: List<String>) {
    if (values.isEmpty()) return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        values.forEach { value ->
            Text(
                value,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.08f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }
    }
}

@Composable
private fun DiagnosticEvidenceSection(
    title: String,
    values: List<String>,
    emptyText: String = "",
    error: Boolean = false
) {
    val visibleValues = values.filter { it.isNotBlank() }
    if (visibleValues.isEmpty() && emptyText.isBlank()) return
    val textColor = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    val sectionShape = RoundedCornerShape(12.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.32f), sectionShape)
            .border(McaHairline.Width, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.34f), sectionShape)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        if (visibleValues.isEmpty()) {
            Text(emptyText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            visibleValues.forEach { value ->
                Text(value, style = MaterialTheme.typography.bodySmall, color = textColor)
            }
        }
    }
}

// 已知缺陷（未修）：本函数返回的排错建议是用户可见长句，但它是非 @Composable 的纯函数，无法调用
// stringResource；签名同时被 SettingsSupport.kt 的 toEvidenceText() 与 WebSearchDiagnosticEvidenceTest
// 直接引用，本轮不能改签名，所以建议长句仍是中文字面量——英文界面下会看到中文建议。本轮只修判据：
// 下面每条建议都由 WebSearchIssueKind 选择，不再匹配任何本地化文案。
internal fun WebSearchDiagnosticUiItem.webSearchTroubleshootingAdvice(): List<String> {
    val kinds = issueKinds
    return buildList {
        if (WebSearchIssueKind.PUBLIC_CHECK_SOURCE in kinds) {
            add("当前是协议自检源，只能验证请求、JSON 解析、上下文注入和来源卡片；正式搜索请切换到自建 SearxNG、Brave、Tavily、Jina 或可信自定义 JSON。")
        }
        if (WebSearchIssueKind.AUTH in kinds) {
            add("重新复制 API Key，确认账号已开通对应搜索接口和额度；Brave 使用 X-Subscription-Token，Tavily/Jina 使用 Bearer Key。")
        }
        if (WebSearchIssueKind.ENDPOINT_PATH in kinds) {
            add(providerLabel.webSearchEndpointAdvice())
        }
        if (WebSearchIssueKind.RATE_LIMIT in kinds) {
            add("当前搜索服务被限流，建议稍后重试、降低结果数量、配置备用搜索源，或改用自建 SearxNG / 付费 Key。")
        }
        if (WebSearchIssueKind.BAD_REQUEST in kinds) {
            add("检查协议类型和 Base URL 是否匹配；自建网关可使用 /search?q={query}&limit={max_results} 这类 URL 模板，返回 results/items/data/hits/organic_results 等常见 JSON 结构。")
        }
        if (WebSearchIssueKind.SERVER_ERROR in kinds) {
            add("搜索服务端暂时异常，先切换备用源或稍后重试；自建服务请检查服务日志和反代状态。")
        }
        if (WebSearchIssueKind.NETWORK_DNS in kinds || WebSearchIssueKind.NETWORK_UNAVAILABLE in kinds) {
            add("先用手机浏览器打开任意公网网页；仍失败时检查应用联网权限、Wi-Fi 登录页、私人 DNS、VPN、代理和系统安全中心。")
        }
        if (WebSearchIssueKind.TIMEOUT in kinds) {
            add("请求超时通常来自移动网络波动、公共实例拥堵或正文抓取过慢；可关闭抓取网页正文、降低结果数量或换更稳定的搜索源。")
        }
        if (WebSearchIssueKind.EMPTY_RESULTS in kinds) {
            add("换更明确的关键词，加入官网/文档/评测等限定词；如果公共 SearxNG 返回空结果，建议自建或切换 Brave/Tavily/Jina。")
        }
        if (WebSearchIssueKind.LOW_RELEVANCE in kinds) {
            add("来源相关性不足时，尝试把问题改成具体产品名、版本号、接口名或错误码，必要时开启研究模式。")
        }
        if (WebSearchIssueKind.SECURITY_BLOCKED in kinds) {
            add("MCA 默认不读取 localhost、局域网、链路本地和保留地址，这是防止网页读取误扫内网的安全策略。")
        }
    }.distinct().take(5)
}

// 已知缺陷（未修）：与 webSearchTroubleshootingAdvice() 同一个原因——纯函数，且被
// webSearchProviderSetupGuidance() 的 BRAVE/TAVILY/JINA 分支与测试引用，本轮保持中文原文。
private fun String.webSearchEndpointAdvice(): String =
    when {
        contains("Brave", ignoreCase = true) ->
            "Brave 常规搜索推荐完整 Web Search API 路径 https://api.search.brave.com/res/v1/web/search；填写官方根地址 https://api.search.brave.com 时 MCA 会自动补全到 Web Search，AI grounding/RAG 可手动填写 /res/v1/llm/context。不要填控制台或聊天模型接口。"
        contains("Tavily", ignoreCase = true) ->
            "Tavily 推荐 https://api.tavily.com/search；填写官方根地址 https://api.tavily.com 时 MCA 会自动补全 /search，并使用 POST JSON 调用。"
        contains("Jina", ignoreCase = true) ->
            "Jina Search 推荐填写 https://s.jina.ai；Jina Reader 只用于网页正文增强，不要把 Reader 地址填到搜索服务里。"
        contains("SearxNG", ignoreCase = true) ->
            "SearxNG 通常填写实例根地址即可，MCA 会自动访问 /search?format=json；如果实例禁用 JSON，请换可信实例或自建。"
        else ->
            "检查 Base URL 和协议路径是否是搜索接口，不要把聊天模型接口、控制台页面或网页地址填到联网检索服务里。"
    }

// 已知缺陷（未修）：三个字段都是用户可见文案，但这里是设置页搜索卡片调用的非 @Composable 纯函数
// （调用点在 SettingsSearchScreen.kt），并且被 webSearchProviderSetupGuidance 的测试直接断言中文原文，
// 本轮改签名会牵连另一个 .kt 文件与测试，所以按要求跳过、不硬改。
internal data class WebSearchProviderSetupGuidance(
    val title: String,
    val primary: String,
    val secondary: String
)

internal fun webSearchProviderSetupGuidance(
    provider: String,
    endpoint: String,
    apiKey: String,
    publicCheck: Boolean
): WebSearchProviderSetupGuidance {
    if (publicCheck) {
        return WebSearchProviderSetupGuidance(
            title = "当前服务建议",
            primary = "公开 JSON 自检源只适合验证链路",
            secondary = "它能证明 App 可以发起请求、解析 JSON、生成上下文和来源卡片，但覆盖范围有限，不是全网搜索服务。正式搜索请切换到自建 SearxNG、Brave、Tavily、Jina 或可信自定义 JSON。"
        )
    }
    val endpointText = endpoint.trim()
    val path = runCatching { URI(endpointText).path.orEmpty().trimEnd('/') }.getOrDefault("")
    val host = runCatching { URI(endpointText).host.orEmpty() }.getOrDefault("")
    val keyHint = if (apiKey.isBlank()) "当前未填写 API Key。" else "API Key 已填写。"
    return when (provider) {
        "SEARXNG" -> WebSearchProviderSetupGuidance(
            title = "当前服务建议",
            primary = "SearxNG 适合自建或可信实例",
            secondary = "可填写实例根地址，MCA 会自动请求 /search?format=json。公共实例经常限流或关闭 JSON，产品化使用建议自建，必要时再配置带 Key 的备用搜索源。"
        )
        "BRAVE" -> WebSearchProviderSetupGuidance(
            title = "当前服务建议",
            primary = when {
                path == "/res/v1/web/search" -> "Brave Web Search 路径正确"
                path == "/res/v1/llm/context" -> "Brave LLM Context 路径正确"
                host.equals("api.search.brave.com", ignoreCase = true) && path.isBlank() ->
                    "Brave 官方根地址会自动补全为完整 Web Search API 路径"
                else -> "Brave 需要 Search API 路径"
            },
            secondary = "常规搜索推荐：https://api.search.brave.com/res/v1/web/search；直接填写 https://api.search.brave.com 时 MCA 会自动补全到 Web Search。AI grounding/RAG 可填写：https://api.search.brave.com/res/v1/llm/context。MCA 会使用 X-Subscription-Token 发送 Key。$keyHint 如果你使用自建代理并返回兼容 JSON，也可以改用“自定义”。"
        )
        "TAVILY" -> WebSearchProviderSetupGuidance(
            title = "当前服务建议",
            primary = when {
                path.endsWith("/search") -> "Tavily Search 路径正确"
                host.equals("api.tavily.com", ignoreCase = true) && path.isBlank() ->
                    "Tavily 官方根地址会自动补全 /search"
                else -> "Tavily 应填写 Search API 地址"
            },
            secondary = "推荐地址：https://api.tavily.com/search；直接填写 https://api.tavily.com 时 MCA 会自动补全 /search。MCA 会用 POST JSON + Authorization: Bearer Key 调用，并可通过“抓取网页正文”切换 basic/advanced 深度。$keyHint"
        )
        "JINA" -> WebSearchProviderSetupGuidance(
            title = "当前服务建议",
            primary = if (host.equals("s.jina.ai", ignoreCase = true)) {
                "Jina Search 地址正确"
            } else {
                "Jina Search 推荐使用 s.jina.ai"
            },
            secondary = "推荐地址：https://s.jina.ai。MCA 会用 Bearer Key 请求搜索；开启正文抓取时，普通网页正文不足会尝试 Jina Reader 增强摘要。$keyHint"
        )
        else -> WebSearchProviderSetupGuidance(
            title = "当前服务建议",
            primary = "自定义 JSON 适合自建搜索网关",
            secondary = "MCA 支持 {query}/{max_results} URL 模板，也会尝试 q/query/max_results 参数，并解析 results、items、data、hits、organic_results 等常见结构。请确保返回项包含 url/link/href 和 title/snippet，API Key 只会以 Bearer 形式发送。"
        )
    }
}

private fun Context.openMcaNetworkSettings() {
    startFirstAvailable(
        Intent(AndroidSettings.ACTION_WIRELESS_SETTINGS),
        Intent(AndroidSettings.ACTION_WIFI_SETTINGS),
        Intent(AndroidSettings.ACTION_SETTINGS)
    )
}

private fun Context.openMcaAppSettings() {
    startFirstAvailable(
        Intent(
            AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", packageName, null)
        ),
        Intent(AndroidSettings.ACTION_APPLICATION_SETTINGS),
        Intent(AndroidSettings.ACTION_SETTINGS)
    )
}

private fun Context.startFirstAvailable(vararg intents: Intent) {
    val target = intents.firstOrNull { intent ->
        intent.resolveActivity(packageManager) != null
    } ?: intents.lastOrNull() ?: return
    startActivity(target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/**
 * One clickable source card. The press scale reads the same interaction source the click uses, so
 * the feedback stays draw-phase and adds no layout geometry.
 */
@Composable
private fun DiagnosticSourceRow(
    source: WebSearchDiagnosticSourceUiItem,
    onOpenWebPage: (String) -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val openHint = stringResource(R.string.web_search_diagnostics_source_open_hint)
    val rowShape = RoundedCornerShape(12.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.36f), rowShape)
            .border(McaHairline.Width, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.36f), rowShape)
            // Bounded ripple + button role: same interaction source already drives the press scale.
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(bounded = true)
            ) {
                onOpenWebPage(source.url)
            }
            .semantics { role = Role.Button }
            .mcaPressScale(interactionSource)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(
            listOf(source.trustLabel, source.hostLabel)
                .filter { it.isNotBlank() }
                .joinToString(" · "),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            source.title,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            source.url.removePrefix("https://").removePrefix("http://"),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            openHint,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary
        )
        if (source.provider.isNotBlank()) {
            Text(
                source.provider,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
        if (source.snippet.isNotBlank()) {
            Text(
                source.snippet,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
