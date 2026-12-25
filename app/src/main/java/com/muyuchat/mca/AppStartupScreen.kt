package com.muyuchat.mca

import android.content.ClipData
import android.content.ClipboardManager
import com.muyuchat.core.designsystem.mcaGlassCardBorder
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.LocalMcaDarkTheme
import com.muyuchat.core.designsystem.LocalMcaSoftGlassTheme
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaShape
import com.muyuchat.core.designsystem.McaSoftGlassTier
import com.muyuchat.core.designsystem.mcaSoftGlass
import com.muyuchat.feature.chat.McaBrandLogo
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Launch surface shown until the first [MainViewModel] is ready.
 *
 * Performance contract:
 * - The infinite pulse/shimmer/orbit/sweep are held as `State<Float>` and read **inside**
 *   `graphicsLayer`/draw lambdas, so running animations never recompose this screen.
 * - The determinate bar animates through `animateFloatAsState` whose value is read by the
 *   indicator's progress lambda (draw phase), not during composition.
 * - Standard Compose animations are used, so the system animator duration scale applies.
 *
 * Honesty contract:
 * - The phase label and percentage come from real [AppStartupPhase] boundaries published by
 *   [AppStartupViewModel]; there is no synthetic timer.
 */
@Composable
internal fun AppStartupScreen(state: AppStartupState, onRetry: () -> Unit, onSkipScan: () -> Unit) {
    val context = LocalContext.current
    // Read here, not inside the click lambda below: stringResource is composable-only.
    val clipLabel = stringResource(R.string.app_startup_screen_clip_label)
    val colors = MaterialTheme.colorScheme
    val isDark = colors.background.luminance() < 0.5f
    val shimmerHighlight = if (isDark) {
        colors.onSurface.copy(alpha = 0.10f)
    } else {
        Color.White.copy(alpha = 0.70f)
    }

    val entrance = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        entrance.animateTo(1f, spring(dampingRatio = 0.92f, stiffness = 340f))
    }
    val reveal: (Float) -> Float = { delay ->
        ((entrance.value - delay) / (1f - delay)).coerceIn(0f, 1f)
    }

    val ambient = rememberInfiniteTransition(label = "startup-ambient")
    // One looping signal only: the skeleton sweep. The brand mark is static and the progress bar
    // transitions on real phase changes, so the launch surface does not compete with itself.
    val shimmer = ambient.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1500, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "skeleton-sweep",
    )
    val animatedProgress = animateFloatAsState(
        targetValue = state.progress,
        animationSpec = spring(dampingRatio = 1f, stiffness = 90f),
        label = "startup-progress",
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
        contentAlignment = Alignment.Center,
    ) {
        // Ambient brand glow: one static radial, cached once per size change.
        Box(
            Modifier
                .fillMaxSize()
                .drawWithCache {
                    val center = Offset(size.width / 2f, size.height * 0.28f)
                    val radius = size.width * 0.95f
                    val glowBrush = Brush.radialGradient(
                        colors = listOf(
                            colors.primary.copy(alpha = if (isDark) 0.08f else 0.05f),
                            Color.Transparent,
                        ),
                        center = center,
                        radius = radius,
                    )
                    onDrawBehind {
                        drawCircle(brush = glowBrush, radius = radius, center = center)
                    }
                }
        )

        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .widthIn(max = 420.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                // Background stays full-bleed; only the readable content respects the system bars
                // (targetSdk 36 runs edge-to-edge on API 35+).
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 28.dp, vertical = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            BrandBlock(reveal = reveal)
            Spacer(Modifier.height(22.dp))
            Text(
                text = "MCA",
                style = MaterialTheme.typography.headlineMedium,
                color = colors.onBackground,
                modifier = Modifier.graphicsLayer {
                    val p = reveal(0.12f)
                    alpha = p
                    translationY = (1f - p) * 10.dp.toPx()
                },
            )

            if (state.loading) {
                Spacer(Modifier.height(26.dp))
                StartupSkeleton(
                    sweep = { shimmer.value },
                    highlight = shimmerHighlight,
                    reveal = reveal,
                )
                Spacer(Modifier.height(24.dp))
                StartupProgress(
                    progress = { animatedProgress.value },
                    reveal = reveal,
                )
                Spacer(Modifier.height(16.dp))
                StatusLine(
                    reveal = reveal,
                    label = state.phase.label,
                )
                Spacer(Modifier.height(6.dp))
                CaptionLine(
                    reveal = reveal,
                    text = stringResource(R.string.app_startup_screen_scan_continues_in_background),
                )

                if (state.slow) {
                    Spacer(Modifier.height(22.dp))
                    NoticeCard(
                        reveal = reveal,
                        delay = 0.66f,
                        text = stringResource(R.string.app_startup_screen_slow_explanation),
                        primaryLabel = stringResource(R.string.app_startup_screen_skip_scan_enter_app),
                        onPrimary = onSkipScan,
                    )
                }
            } else {
                Spacer(Modifier.height(26.dp))
                NoticeCard(
                    reveal = reveal,
                    delay = 0.2f,
                    text = state.problem.orEmpty(),
                    primaryLabel = stringResource(R.string.app_startup_screen_skip_scan_continue_startup),
                    onPrimary = onSkipScan,
                    secondaryLabel = stringResource(R.string.app_startup_screen_restart),
                    onSecondary = onRetry,
                    tertiaryLabel = stringResource(R.string.app_startup_screen_copy_diagnostics),
                    onTertiary = {
                        context.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText(clipLabel, state.diagnostic))
                    },
                    footnote = stringResource(R.string.app_startup_screen_footnote),
                )
            }
        }
    }
}

@Composable
private fun BrandBlock(
    reveal: (Float) -> Float,
) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .size(124.dp)
            .graphicsLayer {
                val p = reveal(0f)
                alpha = p
                val scale = 0.92f + 0.08f * p
                scaleX = scale
                scaleY = scale
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(124.dp)
                .drawWithCache {
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val radius = size.minDimension / 2f
                    // Static halo: the launch surface keeps one moving signal (the skeleton sweep)
                    // instead of layering breath, orbit and sweep at the same time.
                    val haloBrush = Brush.radialGradient(
                        colors = listOf(
                            colors.primary.copy(alpha = 0.20f),
                            colors.primary.copy(alpha = 0.06f),
                            Color.Transparent,
                        ),
                        center = center,
                        radius = radius,
                    )
                    onDrawBehind {
                        drawCircle(brush = haloBrush, radius = radius, center = center)
                    }
                }
        )
        McaBrandLogo(size = 72.dp, cornerRadius = 18.dp)
    }
}

@Composable
private fun StartupSkeleton(
    sweep: () -> Float,
    highlight: Color,
    reveal: (Float) -> Float,
) {
    val colors = MaterialTheme.colorScheme
    val bubbleShape = RoundedCornerShape(
        topStart = 20.dp,
        topEnd = 20.dp,
        bottomEnd = 6.dp,
        bottomStart = 20.dp,
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clearAndSetSemantics { },
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        SkeletonRow(reveal, sweep, highlight, 0.2f, 0.62f, listOf(0.84f, 0.6f, 0.38f), bubbleShape, colors)
        SkeletonRow(reveal, sweep, highlight, 0.28f, 0.46f, listOf(0.72f, 0.9f, 0.31f), bubbleShape, colors)
        SkeletonRow(reveal, sweep, highlight, 0.36f, 0.56f, listOf(0.66f), bubbleShape, colors)
    }
}

@Composable
private fun SkeletonRow(
    reveal: (Float) -> Float,
    sweep: () -> Float,
    highlight: Color,
    delay: Float,
    bubbleFraction: Float,
    lineFractions: List<Float>,
    bubbleShape: RoundedCornerShape,
    colors: androidx.compose.material3.ColorScheme,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                val p = reveal(delay)
                alpha = p
                translationY = (1f - p) * 12.dp.toPx()
            },
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            SkeletonBar(
                fraction = bubbleFraction,
                heightDp = 34,
                shape = bubbleShape,
                base = colors.surfaceVariant,
                highlight = highlight,
                sweep = sweep,
            )
        }
        lineFractions.forEach { fraction ->
            SkeletonBar(
                fraction = fraction,
                heightDp = 11,
                shape = RoundedCornerShape(6.dp),
                base = colors.surfaceVariant,
                highlight = highlight,
                sweep = sweep,
            )
        }
    }
}

@Composable
private fun SkeletonBar(
    fraction: Float,
    heightDp: Int,
    shape: RoundedCornerShape,
    base: Color,
    highlight: Color,
    sweep: () -> Float,
) {
    Box(
        Modifier
            .fillMaxWidth(fraction)
            .height(heightDp.dp)
            .clip(shape)
            .drawBehind {
                drawRect(base)
                // Highlight band travels across the bar; read at draw time only.
                val center = (sweep() * 1.8f - 0.4f) * size.width
                val half = size.width * 0.35f
                drawRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(Color.Transparent, highlight, Color.Transparent),
                        startX = center - half,
                        endX = center + half,
                    ),
                    size = size,
                )
            }
    )
}

@Composable
private fun StartupProgress(progress: () -> Float, reveal: (Float) -> Float) {
    val colors = MaterialTheme.colorScheme
    // Modifier.semantics is not composable scope, so the resource is read up here.
    val progressDescription = stringResource(R.string.app_startup_screen_progress_description)
    Box(
        modifier = Modifier
            .fillMaxWidth(0.86f)
            .height(4.dp)
            .graphicsLayer { alpha = reveal(0.42f) }
            .clip(CircleShape)
            .semantics { contentDescription = progressDescription },
    ) {
        LinearProgressIndicator(
            progress = progress,
            modifier = Modifier.fillMaxSize(),
            color = colors.primary,
            trackColor = colors.surfaceVariant,
            strokeCap = StrokeCap.Round,
            // The default Material stop dot reads as a stray marker on a thin 4dp bar.
            drawStopIndicator = {},
        )
    }
}

@Composable
private fun StatusLine(reveal: (Float) -> Float, label: String) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth(0.86f)
            .graphicsLayer { alpha = reveal(0.5f) },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Box(
            Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(colors.primary)
        )
        // No percentage: the phase weights are fixed and cannot honestly claim "x% of the work".
        Text(text = label, style = MaterialTheme.typography.bodyLarge, color = colors.onBackground)
    }
}

@Composable
private fun CaptionLine(reveal: (Float) -> Float, text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.graphicsLayer { alpha = reveal(0.58f) },
    )
}

@Composable
private fun NoticeCard(
    reveal: (Float) -> Float,
    delay: Float,
    text: String,
    primaryLabel: String,
    onPrimary: () -> Unit,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
    tertiaryLabel: String? = null,
    onTertiary: (() -> Unit)? = null,
    footnote: String? = null,
) {
    val colors = MaterialTheme.colorScheme
    val softGlass = LocalMcaSoftGlassTheme.current
    val isDark = LocalMcaDarkTheme.current
    val cardShape = McaShape.Card
    val containerColor = if (softGlass) {
        colors.surface.copy(alpha = if (isDark) 0.78f else 0.86f)
    } else {
        colors.surface
    }
    val border = if (softGlass) {
        mcaGlassCardBorder()
    } else {
        BorderStroke(1.dp, colors.outlineVariant)
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                val p = reveal(delay)
                alpha = p
                translationY = (1f - p) * 14.dp.toPx()
            }
            .mcaSoftGlass(cardShape, McaSoftGlassTier.Regular, sampleBackdrop = false),
        shape = cardShape,
        color = containerColor,
        border = border,
        tonalElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
            // 三个文字按钮在窄屏（411dp）放不下一行：Row 会把最后一个挤成「每行一个字」的竖条
            // （真机 1440x3200 / 560dpi 复现，见 FINAL_DELIVERY 的 BH 节）。FlowRow 让它在必要时换行，
            // 与 AppMenuScreens / AssistantEditorPage 里同一类大字号问题的修法一致。
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                McaButton(style = McaButtonStyle.Text, onClick = onPrimary, modifier = Modifier.heightIn(min = 44.dp)) {
                    Text(primaryLabel)
                }
                if (secondaryLabel != null && onSecondary != null) {
                    McaButton(style = McaButtonStyle.Text, onClick = onSecondary, modifier = Modifier.heightIn(min = 44.dp)) {
                        Text(secondaryLabel)
                    }
                }
                if (tertiaryLabel != null && onTertiary != null) {
                    McaButton(style = McaButtonStyle.Text, onClick = onTertiary, modifier = Modifier.heightIn(min = 44.dp)) {
                        Text(tertiaryLabel)
                    }
                }
            }
            if (footnote != null) {
                Text(
                    text = footnote,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
}
