package com.muyuchat.core.designsystem

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * Micro-craft tokens shared by icons, buttons, plates, chips and surfaces.
 *
 * Every value below was already in use as a literal across the chat, menu and agent surfaces.
 * Naming them changes nothing that is drawn; it only stops the next few hundred call sites from
 * drifting apart (17/18/19/20/21dp glyphs, 0.28..0.55 hairline alphas, ad-hoc radii).
 */
public object McaIconSize {
    /** Inline glyph next to small text. */
    public val Xs: Dp = 16.dp

    /** Glyph inside a 32dp plate (message actions). */
    public val S: Dp = 18.dp

    /** Default list/menu glyph. */
    public val M: Dp = 20.dp

    /** Toolbar / header glyph. */
    public val L: Dp = 24.dp

    /** Existing optical exceptions; these names preserve rendered geometry during migration. */
    public object Optical {
        public val Inline: Dp = 17.dp
        public val Compact: Dp = 19.dp
        public val Menu: Dp = 21.dp
        public val Action: Dp = 22.dp
        public val Navigation: Dp = 27.dp
    }
}

/** Visual plate sizes. The touch target stays 48dp; the plate is only what is drawn. */
public object McaPlateSize {
    public val Small: Dp = 28.dp
    public val Medium: Dp = 32.dp
    public val Large: Dp = 40.dp

    /** Equal-value badges used by the existing drawer and application menu rows. */
    public val DrawerBadge: Dp = 29.dp
    public val MenuBadge: Dp = 30.dp
}

public object McaShape {
    /** Squircle icon badge (menu rows, drawer entries). */
    public val Badge: RoundedCornerShape = RoundedCornerShape(10.dp)

    /** In-card secondary action pill. */
    public val CardAction: RoundedCornerShape = RoundedCornerShape(12.dp)

    /** Soft-glass text field corner radius. */
    public val Field: RoundedCornerShape = RoundedCornerShape(16.dp)

    public val Card: RoundedCornerShape = RoundedCornerShape(20.dp)

    /** Opaque docked floating islands (e.g. AgentLiveRunCard). */
    public val Island: RoundedCornerShape = RoundedCornerShape(22.dp)

    /** Modal dialogs. */
    public val Dialog: RoundedCornerShape = RoundedCornerShape(24.dp)

    public val Sheet: RoundedCornerShape = RoundedCornerShape(28.dp)

    /** Floating chat composer single-line vs multi-line capsule. */
    public val ComposerSingle: RoundedCornerShape = RoundedCornerShape(36.dp)
    public val ComposerMulti: RoundedCornerShape = RoundedCornerShape(28.dp)

    /** True capsule at any height. */
    public val Capsule: RoundedCornerShape = RoundedCornerShape(percent = 50)
}

/** Shared Gemini-inspired breathing room and layout rhythm tokens. */
public object McaSpacing {
    public val PageHorizontal: Dp = 16.dp
    public val CardPadding: Dp = 16.dp
    public val SectionGap: Dp = 16.dp
    public val ItemGap: Dp = 10.dp
    public val CompactHorizontal: Dp = 14.dp
    public val CompactVertical: Dp = 11.dp
}

/**
 * Optical hairline: 0.5dp, tinted from the existing `outlineVariant` / `primary` roles. Dark themes
 * need a stronger alpha than light ones for the same perceived edge, so the pair lives here.
 */
public object McaHairline {
    public val Width: Dp = 0.5.dp

    @Composable
    @ReadOnlyComposable
    private fun isDark(): Boolean = MaterialTheme.colorScheme.surface.luminance() < 0.5f

    /** Quiet edge for controls that sit on a tonal fill. */
    @Composable
    @ReadOnlyComposable
    public fun subtle(): Color =
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (isDark()) 0.52f else 0.38f)

    /** Default edge for plates and pills; dark mode compensates for `#3C4043` so disabled outlines stay legible. */
    @Composable
    @ReadOnlyComposable
    public fun default(enabled: Boolean = true): Color =
        MaterialTheme.colorScheme.outlineVariant.copy(
            alpha = when {
                enabled && isDark() -> 0.62f
                enabled -> 0.50f
                isDark() -> 0.52f
                else -> 0.46f
            }
        )

    /** Edge for cards, dialogs, and enabled outlined buttons. */
    @Composable
    @ReadOnlyComposable
    public fun strong(): Color =
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (isDark()) 0.78f else 0.64f)

    /** Edge of a selected / active control, tinted from [accent]. */
    public fun selected(accent: Color): Color = accent.copy(alpha = 0.38f)

    @Composable
    @ReadOnlyComposable
    public fun stroke(enabled: Boolean = true): BorderStroke = BorderStroke(Width, default(enabled))

    /**
     * 指定透明度的那条边。
     *
     * 悬在画布上的圆形按钮需要比卡片更淡的边界（0.55 与 [strong] 同档），但直接抄一个数值会在
     * 明暗主题里各走一遍偏差；这里仍然从主题色出发，只让调用方决定稀释比例。
     */
    @Composable
    @ReadOnlyComposable
    public fun stroke(alpha: Float): BorderStroke =
        BorderStroke(Width, MaterialTheme.colorScheme.outlineVariant.copy(alpha = alpha))
}

public object McaTonal {
    /** Soft neutral fill behind icons and secondary pills. */
    @Composable
    @ReadOnlyComposable
    public fun fill(enabled: Boolean = true): Color =
        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (enabled) 0.45f else 0.22f)

    /** Existing denser supporting badge fill in the drawer and application menu. */
    @Composable
    @ReadOnlyComposable
    public fun badgeFill(): Color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)

    /** Soft accent fill for an active / selected plate. */
    public fun accentFill(accent: Color): Color = accent.copy(alpha = 0.14f)
}

/**
 * Colour motion. [McaMotion.press] is a `FiniteAnimationSpec<Float>` and cannot drive a colour, so
 * state colour changes (selected, copied, menu open) share this one curve instead of each call site
 * inventing its own duration.
 */
public object McaColorMotion {
    public val state: FiniteAnimationSpec<Color> = tween(durationMillis = 160)
}

/**
 * Pixel-snapped hairline border: rounds `0.5dp` to the nearest exact physical pixel (>= 1px) and
 * insets the stroke by `strokePx / 2f` so rounded pill/circle borders render razor-sharp on
 * 420–480dpi screens without blurry sub-pixel anti-aliasing.
 */
public fun Modifier.mcaCrispHairline(
    color: Color,
    shape: Shape,
    width: Dp = McaHairline.Width,
): Modifier {
    if (color.alpha <= 0f) return this
    return this.drawWithCache {
        val strokePx = maxOf(1f, width.toPx().roundToInt().toFloat())
        val half = strokePx / 2f
        val insetW = (size.width - strokePx).coerceAtLeast(0f)
        val insetH = (size.height - strokePx).coerceAtLeast(0f)
        val outline = shape.createOutline(Size(insetW, insetH), layoutDirection, this)
        val stroke = Stroke(width = strokePx)
        onDrawWithContent {
            drawContent()
            translate(left = half, top = half) {
                drawOutline(outline = outline, color = color, style = stroke)
            }
        }
    }
}
