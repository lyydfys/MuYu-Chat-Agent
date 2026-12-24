package com.muyuchat.feature.chat
import com.muyuchat.core.designsystem.McaIcons

import android.content.Context
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import com.muyuchat.core.designsystem.McaIconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role as SemanticsRole
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlin.math.roundToInt
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.muyuchat.core.designsystem.LocalMcaSoftGlassTheme
import com.muyuchat.core.designsystem.McaMotion
import com.muyuchat.core.designsystem.McaSoftGlassTier
import com.muyuchat.core.designsystem.mcaPressScale
import com.muyuchat.core.designsystem.mcaSoftGlass
import com.muyuchat.core.designsystem.rememberMcaHaptics
import com.muyuchat.core.designsystem.McaIconSize

// P9/S16：从 ChatChromeScreens.kt 等值移出的状态栏与设备状态簇。
// 原样逐字迁移，未做行为改动；无新增提升（入口原即 internal，双向扫描零跨区）。

@Composable
internal fun ChatDeviceStatusOverlay(
    state: ChatUiState,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current.applicationContext
    val haptics = rememberMcaHaptics()
    val preferences = remember(context) {
        context.getSharedPreferences("chat_device_status_overlay", Context.MODE_PRIVATE)
    }
    var horizontalFraction by rememberSaveable {
        mutableStateOf(
            preferences.getFloat("x_fraction", DEFAULT_FLOATING_X_FRACTION)
                .takeIf { it.isFinite() }
                ?.let { stored ->
                    // 历史默认值有两个：0.97（贴右边缘）和 0.82（"修过一次"但仍落在操作列里）。
                    // 两者都会压住右侧操作按钮，统一迁到操作列左侧；用户手动拖到别处的值保留。
                    // 0.5 也一并迁移：那是上一版默认值，落在屏幕中间压正文。
                    if (stored >= 0.5f) {
                        DEFAULT_FLOATING_X_FRACTION
                    } else {
                        stored.coerceIn(0f, 1f)
                    }
                }
                ?: DEFAULT_FLOATING_X_FRACTION
        )
    }
    var verticalFraction by rememberSaveable {
        mutableStateOf(preferences.getFloat("y_fraction", 0.70f).takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0.70f)
    }
    var sizeDp by rememberSaveable {
        mutableStateOf(
            preferences.getFloat("ball_size_dp", DEFAULT_FLOATING_DEVICE_STATUS_SIZE_DP)
                .takeIf { it.isFinite() && it > 0f }
                ?: DEFAULT_FLOATING_DEVICE_STATUS_SIZE_DP
        )
    }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var showTrends by rememberSaveable { mutableStateOf(false) }
    var memorySample by remember { mutableStateOf<ChatDeviceMemorySample?>(null) }
    var temperatureSamples by remember { mutableStateOf(ChatDeviceTemperatureSamples(null, null)) }
    val latestState by rememberUpdatedState(state)
    var usageHistory by remember { mutableStateOf<List<ChatDeviceUsageSample>>(emptyList()) }
    var lastSampleAtMs by remember { mutableStateOf(0L) }
    var clockMs by remember { mutableStateOf(0L) }
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(context, lifecycleOwner, expanded, state.selectedModelId, state.selectedModelIsCloud, state.isGenerating) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val reader = DeviceUsageReader()
            usageHistory = emptyList()
            while (true) {
                // Refresh immediately on every foreground entry, then keep the compact ball's
                // necessary memory indicator current. Page overlays never cancel inference,
                // downloads, Local API, or background persistence.
                val current = latestState
                val (memory, temperatures, usage) = withContext(Dispatchers.IO) {
                    val mem = context.readChatDeviceMemorySample()
                    Triple(mem, readChatDeviceTemperatureSamples(context), if (expanded) reader.sample(mem, current) else null)
                }
                memorySample = memory
                temperatureSamples = temperatures
                if (usage != null) usageHistory = (usageHistory + usage).takeLast(30)
                lastSampleAtMs = System.currentTimeMillis()
                if (expanded) delay(1_000L) else delay(5_000L)
            }
        }
    }
    // Only ticks while the panel is open, and only the panel reads this clock, so the
    // closed ball never re-composes.
    LaunchedEffect(expanded) {
        if (!expanded) return@LaunchedEffect
        clockMs = System.currentTimeMillis()
        while (true) {
            clockMs = System.currentTimeMillis()
            delay(1_000L)
        }
    }
    val items = state.deviceStatusItems(
        memorySample = memorySample,
        temperatureSamples = temperatureSamples
    )
    // 每一行的文案是「资源 id + 参数」，不是拼好的句子：在本函数顶层一次性解析成字符串。
    // 后面要用它的地方（semantics { } 的 lambda、pointerInput 回调）都不是 composable 作用域，
    // 进不到 stringResource，所以解析只能发生在这里。
    val rowTexts = items.map { item ->
        ChatDeviceStatusRowText(
            label = chatDeviceStatusText(item.label),
            value = if (!state.isGenerating && item.active && item.key in listOf("cpu", "gpu", "npu")) {
                stringResource(R.string.chat_device_status_recent)
            } else chatDeviceStatusText(item.value),
            detail = item.detail
                .map { fragment -> chatDeviceStatusText(fragment) }
                .joinToString(CHAT_DEVICE_STATUS_DETAIL_SEPARATOR)
        )
    }
    val memoryItem = items.first { it.key == "memory" }
    // 内存行在面板里有单独的区块，行列表只渲染其余四行；配对保留每行解析后的文案。
    val visibleRows = items.zip(rowTexts).filter { (item, _) -> item.key != "memory" }
    val memoryTotalKb = memorySample?.totalKb?.takeIf { it > 0L } ?: state.stats.totalMemKb
    val memoryAvailableKb = (memorySample?.availableKb ?: state.stats.availMemKb)
        .coerceIn(0L, memoryTotalKb.coerceAtLeast(0L))
    val usedFraction = memoryUsedFraction(memoryTotalKb, memoryAvailableKb)
    val animatedUsedFraction = animateFloatAsState(
        targetValue = usedFraction ?: 0f,
        animationSpec = McaMotion.sizeChange,
        label = "deviceMemoryUsedFraction"
    )
    val panelScale = animateFloatAsState(
        targetValue = if (expanded) 1f else 0.92f,
        animationSpec = McaMotion.sizeChange,
        label = "deviceStatusPanelScale"
    )
    val panelAlpha = animateFloatAsState(
        targetValue = if (expanded) 1f else 0f,
        animationSpec = McaMotion.fade(150),
        label = "deviceStatusPanelAlpha"
    )
    val ballIdleAlpha = animateFloatAsState(
        targetValue = if (expanded) 0.62f else 1f,
        animationSpec = McaMotion.fade(150),
        label = "deviceStatusBallAlpha"
    )
    val ballMemoryLabel = if (memoryTotalKb > 0L) formatMemoryMb(memoryAvailableKb) else "--"
    val ballCompactMemoryLabel = compactMemoryLabel(ballMemoryLabel)
    val hasActive = items.any { it.key != "memory" && it.active }
    val ringTrackColor = MaterialTheme.colorScheme.surfaceVariant
    // The ring and the bar plot *used* memory, so they stay blue in normal conditions and
    // only take a warning tone when the reading is actually remarkable.
    val chatAccent = mcaChatAccent()
    val chatOnAccent = mcaChatOnAccent()
    val memoryAccent = when (memoryItem.tone) {
        ChatDeviceStatusTone.WARN -> McaStatusAmber
        ChatDeviceStatusTone.CRITICAL -> MaterialTheme.colorScheme.error
        else -> chatAccent
    }
    val memoryHeadlineColor = when (memoryItem.tone) {
        ChatDeviceStatusTone.WARN, ChatDeviceStatusTone.CRITICAL -> chatDeviceStatusToneColor(memoryItem.tone)
        else -> MaterialTheme.colorScheme.onSurface
    }
    val headerTone = when {
        items.any { it.tone == ChatDeviceStatusTone.CRITICAL } -> ChatDeviceStatusTone.CRITICAL
        items.any { it.tone == ChatDeviceStatusTone.WARN } -> ChatDeviceStatusTone.WARN
        items.any { it.tone == ChatDeviceStatusTone.ACTIVE } -> ChatDeviceStatusTone.ACTIVE
        else -> ChatDeviceStatusTone.NEUTRAL
    }
    // 下面这批文案在这里一次性解析成字符串：面板、悬浮球和 Modifier.semantics { } 都要用，
    // 而 semantics 的 lambda、事件回调都不是 composable 作用域，进不到 stringResource，
    // 所以只能在本函数顶层取好，再到非 composable 的位置引用。
    val panelTitleLabel = stringResource(R.string.chat_device_status_screens_panel_title)
    val collapsePanelLabel = stringResource(R.string.chat_device_status_screens_collapse_panel)
    val freshnessLabel = if (lastSampleAtMs <= 0L || clockMs <= lastSampleAtMs) {
        stringResource(R.string.chat_device_status_screens_freshness_just_now)
    } else {
        stringResource(
            R.string.chat_device_status_screens_freshness_updated_seconds_ago,
            (clockMs - lastSampleAtMs) / 1000L
        )
    }
    val statusSummarySeparator = stringResource(R.string.chat_device_status_screens_summary_separator)
    // 标签与读数之间的空隙也是可翻译的：中文紧排，英文需要一个空格，所以拼一行的模板是资源。
    val statusSummary = items.indices.map { index ->
        stringResource(
            R.string.chat_device_status_screens_summary_row,
            rowTexts[index].label,
            rowTexts[index].value
        )
    }.joinToString(statusSummarySeparator)
    val memoryRowLabel = stringResource(R.string.chat_device_status_screens_memory)
    val memoryHeadlineLabel = if (memoryTotalKb > 0L) {
        stringResource(R.string.chat_device_status_screens_memory_available_value, ballMemoryLabel)
    } else {
        stringResource(R.string.chat_device_status_screens_memory_pending)
    }
    val memoryUsageLabel = if (memoryTotalKb > 0L) {
        stringResource(
            R.string.chat_device_status_screens_memory_used_of_total,
            formatMemoryMb((memoryTotalKb - memoryAvailableKb).coerceAtLeast(0L)),
            formatMemoryMb(memoryTotalKb)
        )
    } else {
        stringResource(R.string.chat_device_status_screens_memory_not_reported)
    }
    val ballSizeTitleLabel = stringResource(R.string.chat_device_status_screens_ball_size_title)
    val ballMemoryCaption = if (memoryTotalKb > 0L) {
        stringResource(R.string.chat_device_status_screens_ball_available)
    } else {
        memoryRowLabel
    }
    val ballExpandLabel = stringResource(R.string.chat_device_status_screens_action_expand)
    val ballCollapseLabel = stringResource(R.string.chat_device_status_screens_action_collapse)
    val ballContentDescription = stringResource(
        R.string.chat_device_status_screens_ball_content_description,
        ballMemoryLabel,
        if (expanded) ballCollapseLabel else ballExpandLabel,
        statusSummary
    )
    val ballStateLabel = if (expanded) {
        stringResource(R.string.chat_device_status_screens_state_expanded)
    } else {
        stringResource(R.string.chat_device_status_screens_state_collapsed)
    }
    val ballMoveLeftLabel = stringResource(R.string.chat_device_status_screens_move_left)
    val ballMoveRightLabel = stringResource(R.string.chat_device_status_screens_move_right)
    val ballMoveUpLabel = stringResource(R.string.chat_device_status_screens_move_up)
    val ballMoveDownLabel = stringResource(R.string.chat_device_status_screens_move_down)

    BoxWithConstraints(modifier = modifier) {
        val shortSide = minOf(maxWidth, maxHeight)
        val ballSize = floatingDeviceStatusBallSize(sizeDp, shortSide.value)
        val fontScale = LocalDensity.current.fontScale
        val ballTier = floatingDeviceStatusBallTierForFontScale(
            tier = floatingDeviceStatusBallTier(ballSize.value),
            fontScale = fontScale,
        )
        val edge = 12.dp
        if (maxWidth < ballSize + edge * 2 || maxHeight < ballSize + edge * 2) return@BoxWithConstraints
        val density = LocalDensity.current
        val horizontalTravel = (maxWidth - ballSize - edge * 2).coerceAtLeast(0.dp)
        val verticalTravel = (maxHeight - ballSize - edge * 2).coerceAtLeast(0.dp)
        val horizontalTravelPx = with(density) { horizontalTravel.toPx() }
        val verticalTravelPx = with(density) { verticalTravel.toPx() }
        val edgePx = with(density) { edge.toPx() }

        fun savePosition() {
            preferences.edit()
                .putFloat("x_fraction", horizontalFraction)
                .putFloat("y_fraction", verticalFraction)
                .apply()
        }

        fun saveSize() {
            preferences.edit().putFloat("ball_size_dp", sizeDp).apply()
        }

        fun moveBy(x: Float, y: Float): Boolean {
            horizontalFraction = (horizontalFraction + x).coerceIn(0f, 1f)
            verticalFraction = (verticalFraction + y).coerceIn(0f, 1f)
            savePosition()
            return true
        }

        if (expanded) {
            val ballX = edge + horizontalTravel * horizontalFraction
            val ballY = edge + verticalTravel * verticalFraction
            val panelWidth = (maxWidth - edge * 2).coerceAtMost(324.dp)
            val spaceAbove = (ballY - edge - 10.dp).coerceAtLeast(0.dp)
            val spaceBelow = (maxHeight - ballY - ballSize - edge - 10.dp).coerceAtLeast(0.dp)
            val panelBelow = spaceBelow >= spaceAbove
            // Height is content-driven with a cap, instead of the old fixed 236dp that
            // clipped the accelerator rows on every device.
            val panelHeight = maxOf(spaceAbove, spaceBelow).coerceAtMost(560.dp)
            val panelX = (ballX + ballSize - panelWidth)
                .coerceIn(edge, (maxWidth - panelWidth - edge).coerceAtLeast(edge))
            val panelY = if (panelBelow) {
                ballY + ballSize + 10.dp
            } else {
                (ballY - panelHeight - 10.dp).coerceAtLeast(edge)
            }

            val softGlass = LocalMcaSoftGlassTheme.current
            Surface(
                modifier = Modifier
                    .offset(x = panelX, y = panelY)
                    .width(panelWidth)
                    .heightIn(max = panelHeight)
                    .graphicsLayer {
                        val s = panelScale.value
                        scaleX = s
                        scaleY = s
                        alpha = panelAlpha.value
                    }
                    .mcaSoftGlass(RoundedCornerShape(18.dp), McaSoftGlassTier.Elevated)
                    .testTag("chat-device-status-panel"),
                shape = RoundedCornerShape(18.dp),
                color = if (softGlass) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.97f),
                border = BorderStroke(
                    0.5.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (softGlass) 0.30f else 0.72f)
                ),
                shadowElevation = if (softGlass) 0.dp else 6.dp
            ) {
                Column(
                    modifier = Modifier
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 13.dp, vertical = 11.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(chatDeviceStatusToneColor(headerTone))
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(1.dp)
                        ) {
                            Text(
                                panelTitleLabel,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                freshnessLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        UsageTrendToggle(showTrends) { showTrends = !showTrends }
                        McaIconButton(
                            contentDescription = collapsePanelLabel,
                            onClick = {
                                haptics.tick()
                                expanded = false
                            },
                            hapticsEnabled = false,
                            glyphSize = McaIconSize.M
                        ) {
                            Icon(McaIcons.Close, contentDescription = null)
                        }
                    }
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
                    )
                    Column(
                        modifier = Modifier.testTag("chat-device-status-memory"),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text(memoryRowLabel, style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.weight(1f))
                            Text(
                                memoryHeadlineLabel,
                                style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                                fontWeight = FontWeight.SemiBold,
                                color = memoryHeadlineColor
                            )
                        }
                        usedFraction?.let {
                            LinearProgressIndicator(
                                progress = { animatedUsedFraction.value },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .clip(RoundedCornerShape(3.dp)),
                                color = memoryAccent,
                                trackColor = MaterialTheme.colorScheme.surfaceVariant
                            )
                        }
                        // The bar plots *used* memory, so it is captioned in used terms.
                        // Labelling the row "可用" directly above a 68%-filled bar made the
                        // two read as opposites.
                        Text(
                            memoryUsageLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (showTrends) ChatDeviceUsageTrend("memory", usageHistory, memoryAccent, true)
                    }
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
                    )
                    visibleRows.forEach { (item, text) ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("chat-device-status-${item.key}"),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    Modifier.size(6.dp).clip(CircleShape)
                                        .background(chatDeviceStatusToneColor(item.tone))
                                )
                                Spacer(Modifier.width(7.dp))
                                Text(
                                    text.label,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1
                                )
                                Spacer(Modifier.weight(1f))
                                Text(
                                    text.value,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = chatDeviceStatusToneColor(item.tone),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            // Full-width rows give the evidence line roughly 296dp instead of
                            // the ~135dp a two-column cell allowed, so 支持/已选/实际 is no
                            // longer guaranteed to collapse into an ellipsis.
                            Text(
                                text.detail,
                                modifier = Modifier.padding(start = 13.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            ChatDeviceUsageTrend(item.key, usageHistory, chatAccent, showTrends)
                        }
                    }
                    if (usageHistory.lastOrNull()?.let { it.gpuEstimated || it.npuEstimated } == true) {
                        Text(stringResource(R.string.chat_device_status_hint),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
                    )
                    // The size control used to be a continuous screen-fraction slider sitting
                    // in the middle of the readout, with a dead first eighth on 360dp phones.
                    // It is now a labelled absolute-dp preset row at the bottom of the panel.
                    Column(
                        modifier = Modifier.testTag("chat-device-status-size"),
                        verticalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(ballSizeTitleLabel, style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.weight(1f))
                            Text("${ballSize.value.toInt()} dp", style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            FloatingDeviceStatusSize.entries.forEach { preset ->
                                val selected = preset == FloatingDeviceStatusSize.nearest(sizeDp)
                                val presetInteraction = remember(preset) { MutableInteractionSource() }
                                // 预设名不在枚举里：按枚举常量映射到资源，文案在
                                // strings_chat_chat_device_status_screens.xml 与对应的 values-en 文件。
                                val presetLabel = stringResource(
                                    when (preset) {
                                        FloatingDeviceStatusSize.SMALL -> R.string.chat_device_status_screens_size_small
                                        FloatingDeviceStatusSize.MEDIUM -> R.string.chat_device_status_screens_size_medium
                                        FloatingDeviceStatusSize.LARGE -> R.string.chat_device_status_screens_size_large
                                        FloatingDeviceStatusSize.EXTRA_LARGE -> R.string.chat_device_status_screens_size_extra_large
                                    }
                                )
                                Surface(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(40.dp)
                                        .mcaPressScale(presetInteraction)
                                        .clip(RoundedCornerShape(11.dp))
                                        .clickable(
                                            interactionSource = presetInteraction,
                                            indication = ripple(bounded = true)
                                        ) {
                                            haptics.tick()
                                            sizeDp = preset.dp
                                            saveSize()
                                        },
                                    shape = RoundedCornerShape(11.dp),
                                    color = if (selected) chatAccent else MaterialTheme.colorScheme.surface,
                                    border = BorderStroke(
                                        0.5.dp,
                                        if (selected) chatAccent else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)
                                    )
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            "$presetLabel ${preset.dp.toInt()}",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (selected) chatOnAccent else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        val ballSoftGlass = LocalMcaSoftGlassTheme.current
        Surface(
            modifier = Modifier
                // Read drag position during placement so pointer updates do not recompose the overlay.
                .offset {
                    IntOffset(
                        (edgePx + horizontalTravelPx * horizontalFraction).roundToInt(),
                        (edgePx + verticalTravelPx * verticalFraction).roundToInt()
                    )
                }
                .size(ballSize)
                // The open panel already shows these numbers, so the ball steps back
                // instead of competing with it, while staying usable as the drag anchor.
                .graphicsLayer { alpha = ballIdleAlpha.value }
                .mcaSoftGlass(CircleShape, McaSoftGlassTier.Elevated)
                .testTag("chat-device-status-ball")
                .semantics(mergeDescendants = true) {
                    contentDescription = ballContentDescription
                    role = SemanticsRole.Button
                    stateDescription = ballStateLabel
                    customActions = listOf(
                        CustomAccessibilityAction(ballMoveLeftLabel) { moveBy(-0.15f, 0f) },
                        CustomAccessibilityAction(ballMoveRightLabel) { moveBy(0.15f, 0f) },
                        CustomAccessibilityAction(ballMoveUpLabel) { moveBy(0f, -0.15f) },
                        CustomAccessibilityAction(ballMoveDownLabel) { moveBy(0f, 0.15f) }
                    )
                }
                .pointerInput(horizontalTravelPx, verticalTravelPx, ballSize) {
                    // Keep tap and drag in one pointer scope.  A sibling clickable modifier can
                    // consume the initial down event before detectDragGestures reaches touch
                    // slop, which made the ball feel immovable on some Compose/MIUI builds.
                    // This state machine only toggles on a real tap and consumes movement after
                    // a small slop, so every pixel of a drag updates the persisted position.
                    val touchSlopPx = with(density) { 8.dp.toPx() }
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        var dragged = false
                        var distance = 0f
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id }
                                ?: break
                            if (change.changedToUp()) {
                                change.consume()
                                if (!dragged) {
                                    haptics.tick()
                                    expanded = !expanded
                                }
                                savePosition()
                                break
                            }
                            if (!change.pressed) {
                                savePosition()
                                break
                            }
                            val delta = change.positionChange()
                            if (delta != Offset.Zero) {
                                distance += delta.getDistance()
                                if (!dragged && distance >= touchSlopPx) {
                                    dragged = true
                                    // A drag should never leave the details panel open over the
                                    // moving ball.
                                    expanded = false
                                }
                                if (dragged) {
                                    change.consume()
                                    horizontalFraction = moveFloatingDeviceStatusFraction(
                                        horizontalFraction, delta.x, horizontalTravelPx
                                    )
                                    verticalFraction = moveFloatingDeviceStatusFraction(
                                        verticalFraction, delta.y, verticalTravelPx
                                    )
                                }
                            }
                        }
                    }
                },
            color = MaterialTheme.colorScheme.surface,
            shape = CircleShape,
            shadowElevation = if (ballSoftGlass) 0.dp else 5.dp,
            border = BorderStroke(
                0.5.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (ballSoftGlass) 0.30f else 0.72f)
            )
        ) {
            Box(contentAlignment = Alignment.Center) {
                val ringStroke = floatingDeviceStatusRingStrokeDp(ballSize.value).dp
                usedFraction?.let {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .drawWithCache {
                                val strokePx = ringStroke.toPx()
                                val ringStyle = Stroke(width = strokePx, cap = StrokeCap.Round)
                                val inset = strokePx / 2f + 1.dp.toPx()
                                val topLeft = Offset(inset, inset)
                                val arcSize = Size(size.width - inset * 2, size.height - inset * 2)
                                onDrawBehind {
                                    drawArc(
                                        color = ringTrackColor,
                                        startAngle = -90f,
                                        sweepAngle = 360f,
                                        useCenter = false,
                                        topLeft = topLeft,
                                        size = arcSize,
                                        style = ringStyle
                                    )
                                    drawArc(
                                        color = memoryAccent,
                                        startAngle = -90f,
                                        sweepAngle = animatedUsedFraction.value * 360f,
                                        useCenter = false,
                                        topLeft = topLeft,
                                        size = arcSize,
                                        style = ringStyle
                                    )
                                }
                            }
                    )
                }
                // Designed per preset instead of one hard `ballSize >= 32.dp` branch, so
                // resizing adds detail progressively rather than reflowing mid-range.
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    when (ballTier) {
                        FloatingDeviceStatusBallTier.FULL -> {
                            McaLogoMark(size = (ballSize * 0.30f).coerceIn(14.dp, 22.dp), cornerRadius = 6.dp)
                            Text(ballMemoryCaption,
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp, lineHeight = 10.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(ballMemoryLabel,
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, lineHeight = 11.sp, fontFeatureSettings = "tnum"),
                                fontWeight = FontWeight.SemiBold, maxLines = 1,
                                color = MaterialTheme.colorScheme.onSurface)
                        }
                        FloatingDeviceStatusBallTier.STANDARD -> {
                            McaLogoMark(size = (ballSize * 0.28f).coerceIn(12.dp, 18.dp), cornerRadius = 5.dp)
                            Text(ballCompactMemoryLabel,
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp, lineHeight = 10.sp, fontFeatureSettings = "tnum"),
                                fontWeight = FontWeight.SemiBold, maxLines = 1,
                                color = MaterialTheme.colorScheme.onSurface)
                        }
                        FloatingDeviceStatusBallTier.COMPACT -> {
                            // The compact label is what keeps this readable: the full
                            // "4.7 GB" measured wider than the whole ball at 28dp.
                            Text(ballCompactMemoryLabel,
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 8.sp, lineHeight = 9.sp, fontFeatureSettings = "tnum"),
                                fontWeight = FontWeight.SemiBold, maxLines = 1,
                                color = MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
                if (hasActive) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 7.dp, end = 7.dp)
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(chatAccent)
                    )
                }
            }
        }
    }
}

/** One row after resource resolution: the machine-readable item plus the copy it renders. */
private data class ChatDeviceStatusRowText(
    val label: String,
    val value: String,
    val detail: String
)

/**
 * Evidence fragments are separated by a middot in both languages, so the separator is a constant
 * instead of a resource. The row summary separator *is* a resource: Chinese packs the heading and
 * the reading together, English needs a space between them.
 */
private const val CHAT_DEVICE_STATUS_DETAIL_SEPARATOR = " · "

/**
 * Resolves one projected fragment into the current interface language.
 *
 * [ChatDeviceStatusText.Data] is already final text (a reading, a backend id, a native evidence
 * string). A [ChatDeviceStatusText.Res] fragment is looked up with `stringResource`, and its
 * arguments are resolved first, so a temperature band label can sit inside the sensor sentence
 * without either side knowing the locale.
 */
@Composable
private fun chatDeviceStatusText(text: ChatDeviceStatusText): String = when (text) {
    is ChatDeviceStatusText.Data -> text.value
    is ChatDeviceStatusText.Res -> {
        val args = text.args.map { argument -> chatDeviceStatusText(argument) }
        stringResource(text.resId, *args.toTypedArray())
    }
}
