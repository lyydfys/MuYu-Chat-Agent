package com.muyuchat.feature.chat
import com.muyuchat.core.designsystem.LocalMcaDarkTheme
import com.muyuchat.core.designsystem.LocalMcaSoftGlassTheme
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaSoftGlassTier
import com.muyuchat.core.designsystem.mcaSoftGlass

import android.content.ClipData
import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import com.muyuchat.core.designsystem.McaIconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.muyuchat.core.engine.ChatSourceReference
import com.muyuchat.core.engine.ChatWebSearchTrace
import com.muyuchat.core.designsystem.rememberMcaNotify
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.muyuchat.core.designsystem.McaIconSize
import androidx.compose.ui.res.pluralStringResource

// P9/S7：从 ChatChromeScreens.kt 等值移出的 Web 搜索追踪/来源展示簇。
// 原样逐字迁移，未做行为改动；跨区复用的私有 UI/文案/颜色助手按协议提升为 internal。
@Composable
// P9/S7: private→internal（跨文件被 ChatChromeScreens 复合区引用的 UI 助手）
internal fun WebSearchTraceSection(
    title: String,
    values: List<String>,
    error: Boolean = false
) {
    if (values.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            title,
            style = MaterialTheme.typography.labelSmall,
            color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.SemiBold
        )
        values.forEach { value ->
            Text(
                "• $value",
                style = MaterialTheme.typography.labelSmall.copy(lineHeight = 17.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
// P9/S7: private→internal（跨文件被 ChatChromeScreens 复合区引用的 UI 助手）
internal fun ChatWebSearchTrace.webSearchTraceColor(): Color {
    val dark = LocalMcaDarkTheme.current
    return when {
        running -> mcaChatAccent()
        success && qualityScore >= 72 -> mcaChatAccent()
        success -> if (dark) Color(0xFF81C995) else Color(0xFF188038)
        warnings.isNotEmpty() || conflictWarnings.isNotEmpty() -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
}

// P9/S7: private→internal（跨文件被 ChatChromeScreens 复合区引用的 UI 助手）
/**
 * 追踪摘要的文案包。
 *
 * 摘要的拼接逻辑留在纯函数 [summaryLineText] 里（纯函数不在 composable 作用域，不能调
 * `stringResource`）；六条句子由 [summaryLine] 在 composable 顶层解析后传进来，格式化逻辑
 * 因此不依赖 Android 资源，就绪文案与数值插值分开管理。
 */
private data class WebSearchSummaryCopy(
    val plannedTargets: String,
    val targets: String,
    val sources: String,
    val quality: String,
    val confidence: String,
    val recorded: String
)

/** 计划目标数：搜索词、直链与实际来源数取最大值。摘要的 `计划 N 个目标` 用它插值。 */
private val ChatWebSearchTrace.searchTargetCount: Int
    get() = (searchedQueries.size + directUrls.size).coerceAtLeast(sourceCount)

/**
 * 追踪卡片的单行摘要，例如 `Exa · 计划 3 个目标 · 2 个来源 · 1.2s · 质量 高 82/100`。
 *
 * 文案在 composable 顶层解析：唯一调用方（ChatWebSearchMessageViews.kt 的 WebSearchTraceCard）
 * 是 @Composable，资源在这里取好后交给纯函数拼接。检索进行中与结束是两条独立资源，不把
 * if 分支塞进句子模板。
 */
@Composable
internal fun ChatWebSearchTrace.summaryLine(): String {
    val targetCount = searchTargetCount
    val copy = WebSearchSummaryCopy(
        plannedTargets = stringResource(R.string.chat_web_search_trace_screens_planned_targets, targetCount),
        targets = pluralStringResource(R.plurals.chat_web_search_trace_screens_targets_p, targetCount, targetCount),
        sources = pluralStringResource(R.plurals.chat_web_search_trace_screens_sources_p, sourceCount, sourceCount),
        quality = stringResource(
            R.string.chat_web_search_trace_screens_quality,
            qualityLabel,
            qualityScore
        ),
        confidence = stringResource(
            R.string.chat_web_search_trace_screens_confidence,
            researchConfidenceLabel,
            researchConfidenceScore
        ),
        recorded = stringResource(R.string.chat_web_search_trace_screens_recorded)
    )
    return summaryLineText(copy, targetCount)
}

private fun ChatWebSearchTrace.summaryLineText(copy: WebSearchSummaryCopy, targetCount: Int): String =
    buildList {
        if (providerLabel.isNotBlank()) add(providerLabel)
        if (targetCount > 0) add(if (running) copy.plannedTargets else copy.targets)
        if (sourceCount > 0) add(copy.sources)
        if (elapsedMs > 0) add(formatWebSearchElapsed(elapsedMs))
        if (qualityLabel.isNotBlank()) add(copy.quality)
        if (researchConfidenceLabel.isNotBlank()) add(copy.confidence)
    }.ifEmpty {
        listOf(message.ifBlank { query.ifBlank { copy.recorded } })
    }.joinToString(" · ")

private fun formatWebSearchElapsed(elapsedMs: Long): String =
    if (elapsedMs >= 1000L) {
        "${"%.1f".format(elapsedMs / 1000.0)}s"
    } else {
        "${elapsedMs}ms"
    }

@Composable
// P9/S7: private→internal（跨文件被 ChatChromeScreens 复合区引用的 UI 助手）
internal fun WebSearchSourceDetailCard(
    source: ChatSourceReference,
    onOpen: () -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val notify = rememberMcaNotify()
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    // i18n: 文案不能写在事件回调、修饰符和 ClipData 参数里，先在本 composable 顶层取好。
    val closeDetailLabel = stringResource(R.string.chat_web_search_trace_screens_close_detail)
    val clipboardLabel = stringResource(R.string.chat_web_search_trace_screens_clipboard_label)
    val linkCopiedToast = stringResource(R.string.chat_web_search_trace_screens_link_copied)
    val copyLinkLabel = stringResource(R.string.chat_web_search_trace_screens_copy_link)
    val openInAppLabel = stringResource(R.string.chat_web_search_trace_screens_open_in_app)
    val dark = LocalMcaDarkTheme.current
    val softGlass = LocalMcaSoftGlassTheme.current
    val detailShape = RoundedCornerShape(18.dp)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .mcaSoftGlass(detailShape, McaSoftGlassTier.Regular, sampleBackdrop = false),
        color = if (dark && !softGlass) {
            MaterialTheme.colorScheme.surfaceContainer
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.48f)
        },
        shape = detailShape,
        border = BorderStroke(McaHairline.Width, McaHairline.default())
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    color = source.webSearchTrustColor().copy(alpha = 0.14f),
                    shape = CircleShape
                ) {
                    Text(
                        source.displayTrustLabel(),
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = source.webSearchTrustColor(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    source.displayHostLabel(),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                McaIconButton(
                    contentDescription = closeDetailLabel,
                    onClick = onClose,
                    modifier = Modifier.size(48.dp),
                    glyphSize = McaIconSize.Xs
                ) {
                    Icon(
                        McaIcons.Close,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Text(
                source.title.ifBlank { source.url },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.SemiBold,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
            val reason = source.displayTrustReason()
            if (reason.isNotBlank() || source.provider.isNotBlank()) {
                Text(
                    listOf(source.provider, reason)
                        .filter { it.isNotBlank() }
                        .distinct()
                        .joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (source.snippet.isNotBlank()) {
                Text(
                    source.snippet,
                    style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 5,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                source.url,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                McaButton(style = McaButtonStyle.Text,
                    onClick = {
                        scope.launch {
                            clipboard.setClipEntry(
                                ClipEntry(ClipData.newPlainText(clipboardLabel, source.url))
                            )
                            notify(linkCopiedToast)
                        }
                    }
                ) {
                    Text(copyLinkLabel)
                }
                McaButton(style = McaButtonStyle.Primary,onClick = onOpen) {
                    Text(openInAppLabel)
                }
            }
        }
    }
}

// P9/S7: private→internal（跨文件被 ChatChromeScreens 复合区引用的 UI 助手）
/**
 * 来源区的标题行，例如 `联网来源 · 3 个 · 代码仓库 2 · 普通网页 1`。
 *
 * 文案在 composable 顶层解析（调用方 ChatWebSearchMessageViews.kt 是 @Composable），
 * 再交给纯函数拼接。`联网来源` 与带数量的 `联网来源 · %1$d 个` 是两条资源。
 *
 * 末尾的信任标签统计按稳定类别 [WebSearchSourceTrustKind] 分组（上游集外标签按其原始
 * wire 值单独分组），展示标签在 composable 边缘用资源解析；计数与并列排序不依赖本地化文案。
 */
@Composable
internal fun List<ChatSourceReference>.webSearchSourceSummaryLabel(): String {
    val sourcesLabel = stringResource(R.string.chat_web_search_trace_screens_sources_label)
    val sourcesSummary = stringResource(
        R.string.chat_web_search_trace_screens_sources_summary,
        size
    )
    // 分组键是稳定类别名（集外标签用原始 wire 值），标签只在 Compose 边缘按资源解析：
    // 计数与并列排序都不再看本地化文案。
    val trustGroups = ArrayList<Pair<String, String>>(size)
    for (source in this) {
        val kind = source.webSearchTrustKind()
        val groupKey = if (kind == WebSearchSourceTrustKind.UNKNOWN) {
            "raw:${source.trustLabel}"
        } else {
            kind.name
        }
        trustGroups += groupKey to source.displayTrustLabel()
    }
    return webSearchSourceSummaryText(sourcesLabel, sourcesSummary, trustGroups)
}

private fun webSearchSourceSummaryText(
    sourcesLabel: String,
    sourcesSummary: String,
    trustGroups: List<Pair<String, String>>
): String {
    if (trustGroups.isEmpty()) return sourcesLabel
    // 同一分组键在一次组合内必然对应同一展示标签，按 (键, 标签) 分组等价于按稳定键分组；
    // 并列时沿用展示标签排序，保持原有中文界面的先后顺序。标签只用于输出，不作判据。
    val summary = trustGroups
        .filter { it.second.isNotBlank() }
        .groupingBy { it }
        .eachCount()
        .entries
        .sortedWith(
            compareByDescending<Map.Entry<Pair<String, String>, Int>> { it.value }
                .thenBy { it.key.second }
        )
        .take(2)
        .joinToString(" · ") { "${it.key.second} ${it.value}" }
    return if (summary.isBlank()) sourcesSummary else "$sourcesSummary · $summary"
}

// P9/S7: private→internal（跨文件被 ChatChromeScreens 复合区引用的 UI 助手）
internal fun ChatSourceReference.displayHostLabel(): String =
    hostLabel.ifBlank {
        runCatching { Uri.parse(url).host?.removePrefix("www.").orEmpty() }
            .getOrDefault("")
            .ifBlank { url.removePrefix("https://").removePrefix("http://").substringBefore("/") }
    }

/**
 * 来源信任类别的稳定键。
 *
 * 配色、说明文案和来源区统计一律按本枚举分支，不再用 [ChatSourceReference.trustLabel] 的中文
 * 文案当判据——文案切到英文后那些 `when` 会全部落空。类别只在 [webSearchTrustKind] 里解析
 * 一次，给人看的标签与说明则在 Compose 边缘由 [displayTrustLabel] / [displayTrustReason]
 * 用资源解析，因此换界面语言不需要改任何分支。
 *
 * 上游把类别写在 `trustLabel` 里（`app` 模块 `WebSearchScoringOperations.kt` 的
 * `WebSearchSourceTrustClass`）。集外标签落 [UNKNOWN]：展示原样透传上游 wire 值，
 * 配色与说明按「未知」处理，不猜类别。
 */
internal enum class WebSearchSourceTrustKind(
    /** 标签文案资源；null 表示该类没有本地化文案，展示时沿用上游 wire 值。 */
    @StringRes val labelRes: Int?,
    /** 说明文案资源；null 同上。 */
    @StringRes val reasonRes: Int?
) {
    /** 受限地址：网页正文没有读取。 */
    BLOCKED(
        R.string.chat_web_search_trace_screens_trust_label_blocked,
        R.string.chat_web_search_trace_screens_trust_reason_blocked
    ),

    /** 上游自报「未知来源」。 */
    UNKNOWN_SOURCE(
        R.string.chat_web_search_trace_screens_trust_label_unknown_source,
        R.string.chat_web_search_trace_screens_trust_reason_unknown_source
    ),

    /** 代码仓库（GitHub 等）。 */
    REPOSITORY(
        R.string.chat_web_search_trace_screens_trust_label_repository,
        R.string.chat_web_search_trace_screens_trust_reason_repository
    ),

    /** 模型托管与下载站点。 */
    MODEL_HUB(
        R.string.chat_web_search_trace_screens_trust_label_model_hub,
        R.string.chat_web_search_trace_screens_trust_reason_model_hub
    ),

    /** 论文或预印本。 */
    ACADEMIC(
        R.string.chat_web_search_trace_screens_trust_label_academic,
        R.string.chat_web_search_trace_screens_trust_reason_academic
    ),

    /** 官方 / 一手来源。 */
    OFFICIAL(
        R.string.chat_web_search_trace_screens_trust_label_official,
        R.string.chat_web_search_trace_screens_trust_reason_official
    ),

    /** 开发者文档、指南。 */
    DEVELOPER_DOCS(
        R.string.chat_web_search_trace_screens_trust_label_developer_docs,
        R.string.chat_web_search_trace_screens_trust_reason_developer_docs
    ),

    /** 论坛、问答与社区讨论。 */
    COMMUNITY(
        R.string.chat_web_search_trace_screens_trust_label_community,
        R.string.chat_web_search_trace_screens_trust_reason_community
    ),

    /** 新闻、评测与媒体报道。 */
    MEDIA(
        R.string.chat_web_search_trace_screens_trust_label_media,
        R.string.chat_web_search_trace_screens_trust_reason_media
    ),

    /** 未命中以上分类的普通网页。 */
    GENERAL(
        R.string.chat_web_search_trace_screens_trust_label_general,
        R.string.chat_web_search_trace_screens_trust_reason_general
    ),

    /** 集外标签：没有对应的本地化文案。 */
    UNKNOWN(null, null)
}

/**
 * 生产端写在 [ChatSourceReference] 上的 wire 值。
 *
 * `app` 模块的 `WebSearchSourceTrustClass` 目前把类别写成展示标签（`trustLabel`），拦截结果则
 * 用 provider 标记（`WebSearchProviderSupport` 的 `WEB_SEARCH_BLOCKED_PROVIDER_LABEL`）。
 * 这些取值是跨模块数据契约里的机器可读标识，不是可翻译文案：本文件只在
 * [webSearchTrustKind] 解析它们一次，其余逻辑一律按 [WebSearchSourceTrustKind] 分支。
 * 生产端换词时这里同步换；换不动时解析退化成 [WebSearchSourceTrustKind.UNKNOWN]，
 * 界面按「未知」展示，不会误判成别的类别。
 */
private object WebSearchTrustWire {
    /** 拦截结果的 provider 标记，与 `WEB_SEARCH_BLOCKED_PROVIDER_LABEL` 同值。 */
    const val PROVIDER_BLOCKED: String = "安全拦截"

    /** 上游标签 → 稳定类别。 */
    val LABEL_KINDS: Map<String, WebSearchSourceTrustKind> = mapOf(
        "安全拦截" to WebSearchSourceTrustKind.BLOCKED,
        "未知来源" to WebSearchSourceTrustKind.UNKNOWN_SOURCE,
        "代码仓库" to WebSearchSourceTrustKind.REPOSITORY,
        "模型社区" to WebSearchSourceTrustKind.MODEL_HUB,
        "学术论文" to WebSearchSourceTrustKind.ACADEMIC,
        "官方/一手" to WebSearchSourceTrustKind.OFFICIAL,
        "开发者文档" to WebSearchSourceTrustKind.DEVELOPER_DOCS,
        "社区讨论" to WebSearchSourceTrustKind.COMMUNITY,
        "媒体报道" to WebSearchSourceTrustKind.MEDIA,
        "普通网页" to WebSearchSourceTrustKind.GENERAL
    )
}

/**
 * 该来源的稳定信任类别。
 *
 * 判据优先级：上游 wire 标签 → 拦截 provider 标记 → 站点结构（host 与 URL 路径）。三者都是
 * 机器可读信号，切换界面语言不会改变判据；集外标签落
 * [WebSearchSourceTrustKind.UNKNOWN]，调用方按「未知」处理。
 */
internal fun ChatSourceReference.webSearchTrustKind(): WebSearchSourceTrustKind {
    WebSearchTrustWire.LABEL_KINDS[trustLabel]?.let { return it }
    if (provider == WebSearchTrustWire.PROVIDER_BLOCKED) {
        return WebSearchSourceTrustKind.BLOCKED
    }
    return webSearchTrustKindFromSite()
}

/**
 * 没有上游标签时的兜底分类：只看 host 与 URL 路径。
 *
 * 分支条件与原 `displayTrustLabel()` 兜底 `when` 逐条一致（GitHub / 模型社区 / 论文 /
 * 文档路径 / 社区站点 / 其余普通网页），只把返回值从中文文案换成稳定类别。
 */
private fun ChatSourceReference.webSearchTrustKindFromSite(): WebSearchSourceTrustKind {
    val host = displayHostLabel().lowercase()
    return when {
        host == "github.com" || host.endsWith(".github.com") ->
            WebSearchSourceTrustKind.REPOSITORY
        host == "huggingface.co" || host == "modelscope.cn" ->
            WebSearchSourceTrustKind.MODEL_HUB
        host == "arxiv.org" || host.endsWith(".arxiv.org") ->
            WebSearchSourceTrustKind.ACADEMIC
        host.contains("docs") ||
            url.contains("/docs", ignoreCase = true) ||
            url.contains("/developer", ignoreCase = true) ->
            WebSearchSourceTrustKind.DEVELOPER_DOCS
        host.contains("reddit") || host.contains("stackoverflow") || host.contains("zhihu") ->
            WebSearchSourceTrustKind.COMMUNITY
        else -> WebSearchSourceTrustKind.GENERAL
    }
}

// P9/S7: private→internal（跨文件被 ChatChromeScreens 复合区引用的 UI 助手）
/**
 * 来源卡片的信任标签，例如 `代码仓库`。
 *
 * 类别来自 [webSearchTrustKind]，文案在这里用资源解析，所以英文界面显示英文标签。
 * 集外标签（[WebSearchSourceTrustKind.UNKNOWN]）没有资源，沿用上游 wire 值原样展示。
 */
@Composable
internal fun ChatSourceReference.displayTrustLabel(): String {
    val labelRes = webSearchTrustKind().labelRes ?: return trustLabel
    return stringResource(labelRes)
}

/**
 * 信任标签旁的说明，例如 `GitHub 或开发者仓库`。
 *
 * 与 [displayTrustLabel] 共用同一套类别键；文案来自资源，集外标签透传上游说明。
 */
@Composable
internal fun ChatSourceReference.displayTrustReason(): String {
    val reasonRes = webSearchTrustKind().reasonRes ?: return trustReason
    return stringResource(reasonRes)
}

// P9/S7: private→internal（跨文件被 ChatChromeScreens 复合区引用的 UI 助手）
/**
 * 信任标签的配色。
 *
 * 判据是 [WebSearchSourceTrustKind]；`when` 穷举全部类别，新增类别时编译器会要求补上配色，
 * 不会悄悄落进兜底分支。
 */
@Composable
internal fun ChatSourceReference.webSearchTrustColor(): Color {
    val dark = LocalMcaDarkTheme.current
    return when (webSearchTrustKind()) {
        WebSearchSourceTrustKind.OFFICIAL,
        WebSearchSourceTrustKind.DEVELOPER_DOCS,
        WebSearchSourceTrustKind.MODEL_HUB,
        WebSearchSourceTrustKind.REPOSITORY -> mcaChatAccent()
        WebSearchSourceTrustKind.ACADEMIC -> if (dark) Color(0xFFA8B1FF) else Color(0xFF4F5BD5)
        WebSearchSourceTrustKind.COMMUNITY,
        WebSearchSourceTrustKind.MEDIA -> if (dark) Color(0xFF81C995) else Color(0xFF188038)
        WebSearchSourceTrustKind.BLOCKED -> MaterialTheme.colorScheme.error
        WebSearchSourceTrustKind.GENERAL,
        WebSearchSourceTrustKind.UNKNOWN_SOURCE,
        WebSearchSourceTrustKind.UNKNOWN -> MaterialTheme.colorScheme.onSurfaceVariant
    }
}
// 信任类别的判据固定在 WebSearchSourceTrustKind；标签与说明只是它在 UI 边缘的资源渲染。
