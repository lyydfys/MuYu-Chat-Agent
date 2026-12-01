package com.muyuchat.core.designsystem

import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidatePlacement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The app-wide motion language.
 *
 * One set of specs for every module so chat, settings, model hub and agent do not drift into
 * different hand-feel. All values are deliberately small and physical: no artificial bounce,
 * no decorative loops, and every animated value is expected to be read in a draw/layer phase
 * (`graphicsLayer`, `drawBehind`) rather than during composition.
 */
public object McaMotion {
    /** Pressed scale for compact micro-controls (<= 56dp icon buttons, FABs, micro pills). */
    public const val PRESS_SCALE_MICRO: Float = 0.92f

    /** Pressed scale for tappable pills and medium controls. Subtle enough to read as weight, not zoom. */
    public const val PRESS_SCALE: Float = 0.97f

    /** Pressed scale for wide cards and full-width rows (> 140dp) so displacement stays ~2-3dp. */
    public const val PRESS_SCALE_SURFACE: Float = 0.985f

    /** Per-item delay used by [mcaEnterReveal] style staggers. */
    public const val STAGGER_MILLIS: Int = 26

    /** Maximum stagger steps; beyond this items share the last delay. */
    public const val MAX_STAGGER_STEPS: Int = 8

    /** Critical-damped: settles without overshoot, ~180 ms. */
    public val press: FiniteAnimationSpec<Float> =
        spring(dampingRatio = 1f, stiffness = 1100f)

    /** Content entrance: slight overshoot is allowed (damping 0.9), ~240 ms. */
    public val contentEnter: FiniteAnimationSpec<Float> =
        spring(dampingRatio = 0.9f, stiffness = 380f)

    /** Row/column height or size changes. */
    public val sizeChange: FiniteAnimationSpec<Float> =
        spring(dampingRatio = 0.86f, stiffness = 420f)

    /**
     * The same spring expressed in pixels: `animateContentSize`, `AnimatedContent` size
     * transforms and `expandVertically/shrinkVertically` animate [IntSize], not [Float].
     */
    public val sizeChangePx: FiniteAnimationSpec<IntSize> =
        spring(
            dampingRatio = 0.86f,
            stiffness = 420f,
            visibilityThreshold = IntSize.VisibilityThreshold,
        )

    /** Horizontal page slide; critical damping keeps it aligned with [McaPageMotion]. */
    public val pageSlide: FiniteAnimationSpec<IntOffset> =
        spring(
            dampingRatio = 1f,
            stiffness = 760f,
            visibilityThreshold = IntOffset.VisibilityThreshold,
        )

    /** Short fade used with entrance/exit alongside a slide. */
    public fun fade(millis: Int = 160): FiniteAnimationSpec<Float> =
        tween(durationMillis = millis)
}

/**
 * Zero-recomposition press feedback for cards, rows, and micro icon surfaces.
 *
 * Implemented as a [ModifierNodeElement] + [LayoutModifierNode]:
 * - Collects [PressInteraction] inside the modifier node without composition-phase state reads, so
 *   holding/releasing a button causes zero recomposition of the host composable.
 * - Lazily allocates an [Animatable] and graphics layer only while actively pressed/settling, so
 *   idle list items pay zero animation or layer memory overhead.
 * - Calibrates physical press displacement automatically by control footprint when [targetScale] is
 *   [Float.NaN]: compact micro-buttons (`<= 56dp`) use [McaMotion.PRESS_SCALE_MICRO] (`0.92f`),
 *   medium pills use [McaMotion.PRESS_SCALE] (`0.97f`), and wide cards (`> 140dp`) use
 *   [McaMotion.PRESS_SCALE_SURFACE] (`0.985f`).
 */
public fun Modifier.mcaPressScale(
    interactionSource: InteractionSource,
    enabled: Boolean = true,
    targetScale: Float = Float.NaN,
): Modifier = this.then(McaPressScaleElement(interactionSource, enabled, targetScale))

private data class McaPressScaleElement(
    private val interactionSource: InteractionSource,
    private val enabled: Boolean,
    private val targetScale: Float,
) : ModifierNodeElement<McaPressScaleNode>() {
    override fun create(): McaPressScaleNode =
        McaPressScaleNode(interactionSource, enabled, targetScale)

    override fun update(node: McaPressScaleNode) {
        node.updateConfig(interactionSource, enabled, targetScale)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "mcaPressScale"
        properties["enabled"] = enabled
        properties["targetScale"] = targetScale
    }
}

private class McaPressScaleNode(
    private var interactionSource: InteractionSource,
    private var enabled: Boolean,
    private var explicitTargetScale: Float,
) : Modifier.Node(), LayoutModifierNode {
    private var collectorJob: Job? = null
    private var animJob: Job? = null
    private var pressCount: Int = 0
    private var scaleAnimatable: Animatable<Float, AnimationVector1D>? = null
    private var lastMeasuredMaxPx: Int = 0
    private var compactThresholdPx: Int = 0
    private var surfaceThresholdPx: Int = 0

    override fun onAttach() {
        startCollecting()
    }

    override fun onDetach() {
        collectorJob?.cancel()
        collectorJob = null
        animJob?.cancel()
        animJob = null
        pressCount = 0
        scaleAnimatable = null
    }

    fun updateConfig(
        interactionSource: InteractionSource,
        enabled: Boolean,
        explicitTargetScale: Float,
    ) {
        val sourceChanged = this.interactionSource !== interactionSource
        val enabledChanged = this.enabled != enabled
        this.interactionSource = interactionSource
        this.enabled = enabled
        this.explicitTargetScale = explicitTargetScale
        if (sourceChanged) {
            pressCount = 0
            if (isAttached) {
                startCollecting()
                animatePress(pressed = false)
            }
        } else if (enabledChanged && isAttached) {
            animatePress(pressed = pressCount > 0)
        }
    }

    private fun startCollecting() {
        collectorJob?.cancel()
        collectorJob = coroutineScope.launch {
            interactionSource.interactions.collect { interaction ->
                when (interaction) {
                    is PressInteraction.Press -> {
                        val wasPressed = pressCount > 0
                        pressCount += 1
                        if (!wasPressed) animatePress(pressed = true)
                    }
                    is PressInteraction.Release,
                    is PressInteraction.Cancel -> {
                        if (pressCount > 0) {
                            pressCount -= 1
                            if (pressCount == 0) animatePress(pressed = false)
                        }
                    }
                }
            }
        }
    }

    private fun resolvedTargetScale(): Float {
        if (!explicitTargetScale.isNaN()) return explicitTargetScale
        return when {
            compactThresholdPx > 0 && lastMeasuredMaxPx in 1..compactThresholdPx ->
                McaMotion.PRESS_SCALE_MICRO
            surfaceThresholdPx > 0 && lastMeasuredMaxPx > surfaceThresholdPx ->
                McaMotion.PRESS_SCALE_SURFACE
            else -> McaMotion.PRESS_SCALE
        }
    }

    private fun animatePress(pressed: Boolean) {
        if (!isAttached) return
        val target = if (pressed && enabled) resolvedTargetScale() else 1f
        val existing = scaleAnimatable
        if (existing == null && target == 1f) return
        val anim = existing ?: Animatable(1f).also {
            scaleAnimatable = it
            invalidatePlacement()
        }
        animJob?.cancel()
        animJob = coroutineScope.launch {
            try {
                anim.animateTo(target, McaMotion.press)
            } finally {
                if (pressCount == 0 && anim.value == 1f && scaleAnimatable === anim) {
                    scaleAnimatable = null
                    if (isAttached) invalidatePlacement()
                }
            }
        }
    }

    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints,
    ): MeasureResult {
        val placeable = measurable.measure(constraints)
        lastMeasuredMaxPx = maxOf(placeable.width, placeable.height)
        compactThresholdPx = 56.dp.roundToPx()
        surfaceThresholdPx = 140.dp.roundToPx()
        return layout(placeable.width, placeable.height) {
            val anim = scaleAnimatable
            if (anim == null) {
                placeable.placeRelative(0, 0)
            } else {
                placeable.placeRelativeWithLayer(0, 0) {
                    val s = anim.value
                    scaleX = s
                    scaleY = s
                }
            }
        }
    }
}

/**
 * Staggered entrance for a list item or a stacked block.
 *
 * [index] only affects the delay; [animate] lets an owner replay the entrance deliberately.
 * As with [mcaPressScale], the value is read in `graphicsLayer` so the follow-up animation does
 * not recompose the row.
 *
 * When the system animator duration scale is 0 (animations disabled), the reveal snaps to its
 * final state immediately: the stagger delay is skipped instead of leaving the row invisible
 * for up to [McaMotion.MAX_STAGGER_STEPS] * [McaMotion.STAGGER_MILLIS] ms.
 */
@Composable
public fun Modifier.mcaEnterReveal(
    index: Int = 0,
    animate: Boolean = true,
    travelDp: Int = 12,
): Modifier {
    val progress = remember { Animatable(if (animate) 0f else 1f) }
    LaunchedEffect(animate) {
        animateEnterReveal(progress = progress, index = index, animate = animate)
    }
    return this.graphicsLayer {
        alpha = progress.value
        translationY = (1f - progress.value) * travelDp.dp.toPx()
    }
}

/**
 * The suspend half of [mcaEnterReveal], split out so the reduced-motion branch is testable
 * without composing a UI.
 *
 * The delay is [kotlinx.coroutines.delay], which Compose's MotionDurationScale does not scale;
 * reading the scale from the coroutine context is therefore required to stop the row from
 * staying invisible when animations are turned off. A missing scale (previews, plain JVM
 * callers) falls back to the normal animated path.
 */
internal suspend fun animateEnterReveal(
    progress: Animatable<Float, AnimationVector1D>,
    index: Int,
    animate: Boolean,
) {
    val durationScale = currentCoroutineContext()[MotionDurationScale]?.scaleFactor ?: 1f
    if (!animate || durationScale == 0f) {
        progress.snapTo(1f)
        return
    }
    delay(enterRevealDelayMillis(index))
    progress.animateTo(1f, McaMotion.contentEnter)
}

/** Stagger delay for [index], clamped to [McaMotion.MAX_STAGGER_STEPS] steps. */
internal fun enterRevealDelayMillis(index: Int): Long =
    index.coerceIn(0, McaMotion.MAX_STAGGER_STEPS) * McaMotion.STAGGER_MILLIS.toLong()

/**
 * Hidden-first visibility used by pages that may be composed while already visible.
 *
 * `AnimatedVisibility(visible = true)` never plays `enter` on its first composition because the
 * initial and target states are equal. Starting from `false` and setting the target explicitly
 * makes conditionally-composed pages animate in as intended.
 */
@Composable
public fun rememberEnterVisibility(visible: Boolean): MutableTransitionState<Boolean> =
    remember { MutableTransitionState(false) }.also { it.targetState = visible }
