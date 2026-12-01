package com.muyuchat.feature.chat
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaIcons

import android.os.SystemClock
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Shader
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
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
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.muyuchat.core.engine.GenerationPhase
import com.muyuchat.core.engine.Role
import com.muyuchat.core.engine.RuntimeStats
import com.muyuchat.core.engine.PersistProgress
import com.muyuchat.core.engine.TokenProgress
import com.muyuchat.core.engine.PromptContextUsage
import com.muyuchat.core.engine.PromptMessageRetention
import com.muyuchat.core.designsystem.McaMotion
import com.muyuchat.core.designsystem.rememberMcaHaptics
import kotlinx.coroutines.delay
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.muyuchat.core.designsystem.McaIconSize

@Composable
private fun rememberReasoningShimmer(
    active: Boolean,
    baseColor: Color,
    highlightColor: Color,
): ReasoningShimmer? {
    if (!active) return null
    val transition = rememberInfiniteTransition(label = "reasoning-shimmer")
    val shimmerX = transition.animateFloat(
        initialValue = -140f,
        targetValue = 420f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1650, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "reasoning-shimmer-x"
    )
    return remember(baseColor, highlightColor, shimmerX) {
        val shader = LinearGradient(
            -110f, 0f, 110f, 0f,
            intArrayOf(
                baseColor.copy(alpha = 0.72f).toArgb(),
                highlightColor.toArgb(),
                baseColor.copy(alpha = 0.72f).toArgb()
            ),
            null,
            Shader.TileMode.CLAMP
        )
        val matrix = Matrix()
        ReasoningShimmer(
            brush = ShaderBrush(shader),
            // Preserve the original gradient and text metrics. Only the shader's translation
            // changes during drawing: no per-frame Brush/style allocation or recomposition,
            // and no extra offscreen layer is needed to mask the text.
            modifier = Modifier.drawWithContent {
                matrix.setTranslate(shimmerX.value, 0f)
                shader.setLocalMatrix(matrix)
                drawContent()
            }
        )
    }
}

private class ReasoningShimmer(val brush: Brush, val modifier: Modifier)

// P9/S15：从 ChatChromeScreens.kt 等值移出的推理面板与生成性能簇。
// 原样逐字迁移，未做行为改动；4 个跨区入口按协议提升 internal。
@Composable
// P9/S15: private→internal（跨文件被 ChatChromeScreens 复合区引用）
internal fun ReasoningPanel(
    content: String,
    durationMs: Long,
    awaitingFinalAnswer: Boolean,
    modifier: Modifier = Modifier
) {
    var visibleCharacters by rememberSaveable { mutableStateOf(MESSAGE_RENDER_PAGE_CHARS) }
    val boundedContent = remember(content, visibleCharacters) {
        content.safePrefix(visibleCharacters)
    }
    val cleaned = remember(boundedContent) { cleanReasoningForDisplay(boundedContent) }
    if (cleaned.isBlank()) return

    val haptics = rememberMcaHaptics()
    var expanded by rememberSaveable { mutableStateOf(true) }
    // One chevron vector, rotated in the layer phase: the previous Up/Down icon swap was a hard
    // cut on every toggle and neither icon needed its own compose pass.
    val arrowRotation = animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = McaMotion.sizeChange,
        label = "reasoning-arrow"
    )
    val seconds = durationMs.div(1000).coerceAtLeast(0)
    // i18n: 四条标题各占一条资源；用时为 0 时不显示秒数，保持原来的两段分支。
    val title = when {
        awaitingFinalAnswer && seconds > 0 ->
            stringResource(R.string.chat_reasoning_performance_screens_thinking_with_elapsed, seconds)
        awaitingFinalAnswer ->
            stringResource(R.string.chat_reasoning_performance_screens_thinking)
        seconds > 0 ->
            stringResource(R.string.chat_reasoning_performance_screens_thought_with_elapsed, seconds)
        else ->
            stringResource(R.string.chat_reasoning_performance_screens_thought)
    }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val shimmer = rememberReasoningShimmer(
        active = awaitingFinalAnswer,
        baseColor = muted,
        highlightColor = MaterialTheme.colorScheme.onSurface
    )
    val displayText = if (expanded) cleaned else reasoningPreview(cleaned)
    val wrappedDisplayText = remember(displayText) { wrapForDisplay(displayText) }
    // i18n: 分页按钮与折叠箭头描述都在 composable 顶层取，图标参数不在 lambda 里现取资源。
    val showMoreLabel = stringResource(
        R.string.chat_reasoning_performance_screens_show_more,
        boundedContent.length,
        content.length
    )
    val collapseThinkingLabel = stringResource(
        R.string.chat_reasoning_performance_screens_collapse_thinking
    )
    val expandThinkingLabel = stringResource(
        R.string.chat_reasoning_performance_screens_expand_thinking
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            // Expand/collapse and "show more" now settle through the shared size spring instead of
            // jumping. This lives inside a message row, so the growing height can surface the
            // ChatScrollCoordinator's ContentGrew while following: the spring is short and the
            // risk is accepted here (alternative was keeping the instant jump); verify no visible
            // scroll jitter while following a streaming reply.
            .animateContentSize(animationSpec = McaMotion.sizeChangePx)
            .padding(top = 2.dp, bottom = 8.dp)
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable {
                    haptics.tick()
                    expanded = !expanded
                }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                modifier = shimmer?.modifier ?: Modifier,
                color = if (shimmer == null) muted else Color.Unspecified,
                style = if (shimmer != null) {
                    MaterialTheme.typography.bodySmall.copy(brush = shimmer.brush, fontFeatureSettings = "tnum")
                } else {
                    MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum")
                },
                fontWeight = FontWeight.Medium
            )
            Spacer(modifier = Modifier.width(4.dp))
            Icon(
                imageVector = McaIcons.KeyboardArrowDown,
                contentDescription = if (expanded) collapseThinkingLabel else expandThinkingLabel,
                tint = muted,
                modifier = Modifier
                    .size(McaIconSize.S)
                    // Layer-phase read: rotating the chevron does not recompose while animating.
                    .graphicsLayer { rotationZ = arrowRotation.value }
            )
        }
        Row(
            modifier = Modifier
                .padding(top = 4.dp)
                .height(IntrinsicSize.Min)
        ) {
            Box(
                modifier = Modifier
                    .width(2.dp)
                    .fillMaxHeight()
                    .background(muted.copy(alpha = 0.16f), RoundedCornerShape(2.dp))
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = wrappedDisplayText,
                    color = muted.copy(alpha = 0.78f),
                    style = ChatTextMetrics.reasoning(),
                    maxLines = if (expanded) Int.MAX_VALUE else REASONING_COLLAPSED_MAX_LINES,
                    overflow = if (expanded) TextOverflow.Clip else TextOverflow.Ellipsis,
                    softWrap = true
                )
                if (expanded && boundedContent.length < content.length) {
                    McaButton(style = McaButtonStyle.Text,
                        onClick = {
                            visibleCharacters = (visibleCharacters + MESSAGE_RENDER_PAGE_CHARS)
                                .coerceAtMost(content.length)
                        }
                    ) {
                        Text(showMoreLabel)
                    }
                }
            }
        }
    }
}

@Composable
// P9/S15: private→internal（跨文件被 ChatChromeScreens 复合区引用）
internal fun PendingReasoningPanel(
    ownerCreatedAt: Long,
    phase: GenerationPhase?,
    tokenProgress: TokenProgress?,
    persistProgress: PersistProgress?,
    modifier: Modifier = Modifier
) {
    // UI-visible waiting time is separate from runtime timing and persisted UTC.
    val startedAtElapsedMs = remember(ownerCreatedAt) { SystemClock.elapsedRealtime() }
    var elapsedMs by remember(ownerCreatedAt) { mutableStateOf(0L) }
    LaunchedEffect(startedAtElapsedMs) {
        while (true) {
            elapsedMs = (SystemClock.elapsedRealtime() - startedAtElapsedMs).coerceAtLeast(0L)
            delay(1000)
        }
    }
    val seconds = elapsedMs.div(1000).coerceAtLeast(0)
    val phaseTitle = generationPhaseLabel(phase)
    // i18n: 原来在 let lambda 里拼字符串，改为 composable 顶层按分支取资源。
    val progressText = if (tokenProgress != null) {
        if (phase == GenerationPhase.PREPROCESS) {
            stringResource(
                R.string.chat_reasoning_performance_screens_processed_images,
                tokenProgress.completedTokens,
                tokenProgress.totalTokens
            )
        } else {
            stringResource(
                R.string.chat_reasoning_performance_screens_processed_tokens,
                tokenProgress.completedTokens,
                tokenProgress.totalTokens
            )
        }
    } else {
        null
    }
    val persistEncodingLabel = stringResource(
        R.string.chat_reasoning_performance_screens_persist_encoding
    )
    val persistSerializingLabel = stringResource(
        R.string.chat_reasoning_performance_screens_persist_serializing
    )
    val persist = persistProgress?.takeIf { it.isActive }
    val persistTitle = persist?.let {
        when (it.stage) {
            com.muyuchat.core.engine.PersistStage.ENCODING -> persistEncodingLabel
            com.muyuchat.core.engine.PersistStage.WRITING -> persistSerializingLabel
            else -> phaseTitle
        }
    }
    val displayTitle = if (persistTitle != null) {
        if (seconds > 0) {
            stringResource(
                R.string.chat_reasoning_performance_screens_title_with_elapsed,
                persistTitle,
                seconds
            )
        } else {
            persistTitle
        }
    } else if (seconds > 0) {
        stringResource(
            R.string.chat_reasoning_performance_screens_title_with_elapsed,
            phaseTitle,
            seconds
        )
    } else {
        phaseTitle
    }
    val persistText = if (persist != null) {
        val writtenMb = persist.writtenBytes / 1048576.0
        val totalMb = persist.totalBytes / 1048576.0
        stringResource(
            R.string.chat_reasoning_performance_screens_persist_written,
            "%.1f".format(writtenMb),
            "%.1f".format(totalMb)
        )
    } else {
        null
    }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val shimmer = rememberReasoningShimmer(
        active = true,
        baseColor = muted,
        highlightColor = MaterialTheme.colorScheme.onSurface
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 2.dp, bottom = 8.dp)
    ) {
        Row(
            modifier = Modifier.padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = displayTitle,
                modifier = shimmer?.modifier ?: Modifier,
                style = if (shimmer != null) {
                    MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp, brush = shimmer.brush, fontFeatureSettings = "tnum")
                } else {
                    MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp, fontFeatureSettings = "tnum")
                },
                color = if (shimmer == null) muted else Color.Unspecified,
                fontWeight = FontWeight.Medium
            )
            // No chevron while waiting: this panel has nothing to expand and the glyph would
            // advertise an interaction that does not exist.
        }
        if (phase != null) {
            if (persist != null && persist.totalBytes > 0L) {
                LinearProgressIndicator(
                    progress = {
                        (persist.writtenBytes.toFloat() / persist.totalBytes.toFloat()).coerceIn(0f, 1f)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                        .height(2.dp)
                        .clip(RoundedCornerShape(99.dp))
                )
            } else if (tokenProgress != null) {
                LinearProgressIndicator(
                    progress = {
                        tokenProgress.completedTokens.toFloat() / tokenProgress.totalTokens.toFloat()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                        .height(2.dp)
                        .clip(RoundedCornerShape(99.dp))
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                        .height(2.dp)
                        .clip(RoundedCornerShape(99.dp))
                )
            }
            (persistText ?: progressText)?.let { text ->
                Text(
                    text = text,
                    modifier = Modifier.padding(top = 5.dp),
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = muted
                )
            }
        }
    }
}

@Composable
internal fun PromptContextUsageLine(usage: PromptContextUsage) {
    // i18n: 全部文案在 composable 顶层取；下面的 buildString / buildList / semantics lambda
    // 都不是 composable 作用域，只引用这里的本地量。
    val retainedLabel = stringResource(
        R.string.chat_reasoning_performance_screens_retained_label
    )
    val trimmedLabel = stringResource(
        R.string.chat_reasoning_performance_screens_trimmed_label
    )
    val summaryRetained = stringResource(
        R.string.chat_reasoning_performance_screens_summary_retained,
        usage.retainedMessageCount
    )
    val summaryTrimmed = stringResource(
        R.string.chat_reasoning_performance_screens_summary_trimmed,
        usage.trimmedMessageCount
    )
    val summaryRoles = stringResource(
        R.string.chat_reasoning_performance_screens_summary_roles,
        usage.roleTokens
    )
    val summaryWorldBook = stringResource(
        R.string.chat_reasoning_performance_screens_summary_world_book,
        usage.worldBookTokens
    )
    val summaryKnowledge = stringResource(
        R.string.chat_reasoning_performance_screens_summary_knowledge,
        usage.knowledgeTokens
    )
    val worldBookHitLabel = stringResource(
        R.string.chat_reasoning_performance_screens_source_world_book_hit
    )
    val worldBookSkipLabel = stringResource(
        R.string.chat_reasoning_performance_screens_source_world_book_skip
    )
    val knowledgeHitLabel = stringResource(
        R.string.chat_reasoning_performance_screens_source_knowledge_hit
    )
    val knowledgeSkipLabel = stringResource(
        R.string.chat_reasoning_performance_screens_source_knowledge_skip
    )
    val usageStateDescription = stringResource(
        R.string.chat_reasoning_performance_screens_usage_state_description
    )
    val summary = buildString {
        append(summaryRetained)
        if (usage.trimmedMessageCount > 0) {
            append(" · ").append(summaryTrimmed)
        }
        append(" · ").append(summaryRoles)
        append(" · ").append(summaryWorldBook)
        append(" · ").append(summaryKnowledge)
    }
    val retained = usage.messageRetention.filter { it.retained }
    val trimmed = usage.messageRetention.filterNot { it.retained }
    val historyDetails = buildList {
        if (retained.isNotEmpty()) appendPromptDecision(retainedLabel, retained)
        if (trimmed.isNotEmpty()) appendPromptDecision(trimmedLabel, trimmed)
    }.joinToString(" · ")
    val sourceDetails = buildList {
        appendIdDecision(worldBookHitLabel, usage.selectedWorldBookEntryIds)
        appendIdDecision(worldBookSkipLabel, usage.skippedWorldBookEntryIds)
        appendIdDecision(knowledgeHitLabel, usage.selectedKnowledgeChunkIds)
        appendIdDecision(knowledgeSkipLabel, usage.skippedKnowledgeChunkIds)
    }.joinToString(" · ")
    val summaryTotal = stringResource(
        R.string.chat_reasoning_performance_screens_summary_total,
        summary,
        usage.totalEstimatedTokens
    )
    val details = listOf(
        summaryTotal,
        historyDetails,
        sourceDetails
    ).filter { it.isNotBlank() }.joinToString("\n")
    val hasExtraDetails = historyDetails.isNotBlank() || sourceDetails.isNotBlank()
    var expanded by rememberSaveable { mutableStateOf(false) }
    val chevronRotation = animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = McaMotion.sizeChange,
        label = "contextUsageChevron"
    )
    val pillShape = RoundedCornerShape(10.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 2.dp)
            .clip(pillShape)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f))
            .then(
                if (hasExtraDetails) {
                    Modifier.clickable { expanded = !expanded }
                } else {
                    Modifier
                }
            )
            .animateContentSize(animationSpec = McaMotion.sizeChangePx)
            .padding(horizontal = 10.dp, vertical = 5.dp)
            .semantics {
                stateDescription = usageStateDescription
            },
        verticalAlignment = if (expanded) Alignment.Top else Alignment.CenterVertically
    ) {
        Icon(
            imageVector = McaIcons.Info,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
            modifier = Modifier
                .padding(top = if (expanded) 1.dp else 0.dp)
                .size(13.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = if (expanded) details else summaryTotal,
            maxLines = if (expanded) 6 else 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFeatureSettings = "tnum"
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.84f),
            modifier = Modifier.weight(1f)
        )
        if (hasExtraDetails) {
            Spacer(modifier = Modifier.width(4.dp))
            Icon(
                imageVector = McaIcons.KeyboardArrowDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.64f),
                modifier = Modifier
                    .padding(top = if (expanded) 1.dp else 0.dp)
                    .size(14.dp)
                    .graphicsLayer { rotationZ = chevronRotation.value }
            )
        }
    }
}

private fun MutableList<String>.appendPromptDecision(
    label: String,
    decisions: List<PromptMessageRetention>
) {
    val visible = decisions.take(4).joinToString(",") { decision ->
        val role = when (decision.role) {
            Role.SYSTEM -> "S"
            Role.USER -> "U"
            Role.ASSISTANT -> "A"
        }
        "#${decision.originalIndex + 1}$role"
    }
    val remainder = decisions.size - minOf(decisions.size, 4)
    add(buildString {
        append(label).append(' ').append(visible)
        if (remainder > 0) append(" +").append(remainder)
    })
}

private fun MutableList<String>.appendIdDecision(label: String, ids: List<String>) {
    if (ids.isEmpty()) return
    val visible = ids.take(3).joinToString(",") { it.take(8) }
    val remainder = ids.size - minOf(ids.size, 3)
    add(buildString {
        append(label).append(' ').append(visible)
        if (remainder > 0) append(" +").append(remainder)
    })
}

// i18n: 本函数唯一的调用点是 PendingReasoningPanel（composable），没有测试或其它文件引用，
// 因此标成 @Composable 后直接取资源即可，不需要绕到参数化回调。阶段名各自成条，
// 便于英文侧逐个改写。null 阶段的文案与 ReasoningPanel 的 thinking 同字，复用同一条资源。
@Composable
private fun generationPhaseLabel(phase: GenerationPhase?): String = when (phase) {
    GenerationPhase.LOAD ->
        stringResource(R.string.chat_reasoning_performance_screens_phase_loading_runtime)
    GenerationPhase.PREPROCESS ->
        stringResource(R.string.chat_reasoning_performance_screens_phase_preparing_images)
    GenerationPhase.TOKENIZE ->
        stringResource(R.string.chat_reasoning_performance_screens_phase_tokenizing)
    GenerationPhase.PREFILL ->
        stringResource(R.string.chat_reasoning_performance_screens_phase_preprocessing_context)
    GenerationPhase.DECODE ->
        stringResource(R.string.chat_reasoning_performance_screens_phase_generating)
    GenerationPhase.PERSIST ->
        stringResource(R.string.chat_reasoning_performance_screens_phase_persisting)
    null ->
        stringResource(R.string.chat_reasoning_performance_screens_thinking)
}

internal fun generationPerformanceSummary(stats: RuntimeStats?): String? {
    val activeStats = stats ?: return null
    return buildList {
        activeStats.prefillTps.takeIf { it.isFinite() && it > 0.0 }?.let { rate ->
            add("预填充 ${formatGenerationRate(rate)} token/s")
        }
        activeStats.effectivePromptTps
            .takeIf {
                it.isFinite() && it > 0.0 &&
                    activeStats.cacheReusedTokens > 0 &&
                    it > activeStats.prefillTps * 1.05
            }
            ?.let { rate ->
                add("缓存有效 ${formatGenerationRate(rate)} token/s")
            }
        activeStats.decodeTps.takeIf { it.isFinite() && it > 0.0 }?.let { rate ->
            add("输出 ${formatGenerationRate(rate)} token/s")
        }
    }.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

private fun formatGenerationRate(rate: Double): String =
    "%.1f".format(java.util.Locale.US, rate)

@Composable
// P9/S15: private→internal（跨文件被 ChatChromeScreens 复合区引用）
internal fun GenerationPerformanceLine(stats: RuntimeStats?) {
    val summary = generationPerformanceSummary(stats) ?: return
    // 真机实测（手机 560dpi）：这一行是回复区里最小的一档（h=44 对正文 h=61~64），
    // 且额外乘了 0.78 的透明度 —— `onSurfaceVariant` 本身已表达"次级"，
    // 再折减 alpha 就是"低对比"的实际来源。此处提到 labelMedium 并去掉多余折减。
    Text(
        text = summary,
        modifier = Modifier.padding(top = 1.dp),
        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

// P9/S15: private→internal（跨文件被 ChatStatusBarHeader 复合区引用）
// i18n: 缓存证据行。唯一调用点是 ChatStatusBarHeader 的 composable 顶层，因此直接标成
// @Composable 取资源即可，调用点无需改动；运行时成因串用 %1$s、命中数为 %1$d，由这里传入。
@Composable
internal fun cacheEvidenceLabel(stats: RuntimeStats): String? {
    val persistentReason = stats.persistentPrefixCacheReason
        ?.takeUnless { it in setOf("not_requested", "not_attempted", "model_unloaded") }
    val inMemoryReason = stats.cacheReuseReason
        ?.takeUnless { it in setOf("not_attempted", "model_unloaded") }
    return when {
        stats.persistentPrefixCacheHit && stats.cacheReuseReason == "persistent_session_hit" ->
            stringResource(
                R.string.chat_reasoning_performance_screens_cache_snapshot_hit,
                stats.persistentPrefixCacheTokens
            )
        persistentReason == "session_state_saved" ->
            stringResource(
                R.string.chat_reasoning_performance_screens_cache_snapshot_saved,
                stats.persistentPrefixCacheTokens
            )
        stats.persistentPrefixCacheHit ->
            stringResource(
                R.string.chat_reasoning_performance_screens_cache_prefix_hit,
                stats.persistentPrefixCacheTokens
            )
        persistentReason != null && persistentReason.startsWith("session_") ->
            stringResource(
                R.string.chat_reasoning_performance_screens_cache_snapshot_miss,
                persistentReason
            )
        persistentReason != null ->
            stringResource(
                R.string.chat_reasoning_performance_screens_cache_prefix_miss,
                persistentReason
            )
        stats.cacheReuseReason == "unknown" ->
            stringResource(R.string.chat_reasoning_performance_screens_cache_context_unknown)
        stats.cacheReuseHit ->
            stringResource(
                R.string.chat_reasoning_performance_screens_cache_context_hit,
                stats.cacheReusedTokens
            )
        stats.cacheReusedTokens > 0 ->
            stringResource(
                R.string.chat_reasoning_performance_screens_cache_context_reused,
                stats.cacheReusedTokens
            )
        inMemoryReason != null ->
            stringResource(
                R.string.chat_reasoning_performance_screens_cache_context_miss,
                inMemoryReason
            )
        else -> null
    }
}

/** Never attribute stale local throughput/KV evidence to a retained or cloud model selection. */
internal fun ChatUiState.hasReadyLocalModelForHeader(): Boolean =
    !selectedModelIsCloud && stats.loaded && selectedModelId != null &&
        localModels.any { it.id == selectedModelId && !it.cloud && it.loaded }

internal fun ChatUiState.modelHeaderSubtitle(): String {
    modelLoadMessage?.takeIf { it.isNotBlank() }?.let { return it }
    return listOfNotNull(
        modelReadinessLabel?.takeIf { it.isNotBlank() },
        selectedModelRuntimeLabel?.takeIf { it.isNotBlank() },
        generationPerformanceSummary(stats).takeIf { hasReadyLocalModelForHeader() }
    ).joinToString(" · ").ifBlank {
        if (selectedModelIsCloud && selectedModelName != null) "云端 API" else "待加载 · 点击选择模型"
    }
}
