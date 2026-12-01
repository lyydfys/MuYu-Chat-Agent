package com.muyuchat.core.designsystem

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Whether the optional **Soft-Light Glass (`柔光玻璃`)** appearance theme is active in this subtree.
 *
 * Defaults to `false` so every classic theme (`SYSTEM`, `LIGHT`, `DARK`) incurs zero glass rendering
 * or backdrop-layer overhead, and switching back to any classic theme immediately restores the exact
 * opaque Google-neutral appearance.
 */
public val LocalMcaSoftGlassTheme: ProvidableCompositionLocal<Boolean> =
    staticCompositionLocalOf { false }

/**
 * Marks that an enclosing full-screen page root in the **same** page has already painted an opaque
 * [mcaSoftGlassPageCanvas] ambient soft-light field, so inner scroll containers stay seamless
 * without creating a second radial-gradient seam under the page header.
 *
 * Reset at every overlay/subpage boundary via [McaSoftGlassPageScope] so stacked pages NEVER mistake
 * an underlying page's canvas for their own.
 */
public val LocalMcaSoftGlassCanvasOwned: ProvidableCompositionLocal<Boolean> =
    staticCompositionLocalOf { false }

/**
 * Optical elevation and translucency tier for [Modifier.mcaSoftGlass].
 */
public enum class McaSoftGlassTier {
    /** Standard grouped settings, list, and information cards. */
    Regular,

    /** Floating chrome shells, composer bar, telemetry panels, and popovers. */
    Elevated,

    /** Compact circular buttons, header capsules, and pill controls. */
    Pill,

    /** Brand-tinted crystal glass for user message bubbles and active accents. */
    TintedAccent,

    /** Selected radio/option row where the outer 1dp primary border remains authoritative. */
    SelectedRow
}

/**
 * Live pre-blurred backdrop texture handle published by [McaGlassBackdropHost] to its foreground
 * subtree within the **same** page.
 *
 * Coordinates are stored in plain fields (never snapshot state) and resolved via
 * [LayoutCoordinates.localPositionOf] during the draw phase so scrolling, dragging, or sliding a page
 * causes zero recompositions and stays invariant under ancestor `graphicsLayer` slide animations.
 */
public class McaGlassBackdropState internal constructor(
    internal val crispLayer: GraphicsLayer,
    internal val blurredLayer: GraphicsLayer?
) {
    internal var hostCoords: LayoutCoordinates? = null
    internal var hostWidth: Int = 0
    internal var hostHeight: Int = 0
}

/** Current [McaGlassBackdropState] available for intra-page floating frosted blur, or `null`. */
public val LocalMcaGlassBackdrop: ProvidableCompositionLocal<McaGlassBackdropState?> =
    staticCompositionLocalOf { null }

private class McaGlassNodeCoords {
    var coords: LayoutCoordinates? = null
}

/**
 * Establishes an isolated full-screen page scope so an underlying screen's [LocalMcaGlassBackdrop]
 * (for example, `ChatScreen`'s message backdrop) never leaks across stacked overlay tabs or subpages.
 */
@Composable
public fun McaSoftGlassPageScope(
    resetBackdrop: Boolean = true,
    canvasOwned: Boolean = false,
    content: @Composable () -> Unit
) {
    if (resetBackdrop) {
        CompositionLocalProvider(
            LocalMcaGlassBackdrop provides null,
            LocalMcaSoftGlassCanvasOwned provides canvasOwned,
            content = content
        )
    } else {
        CompositionLocalProvider(
            LocalMcaSoftGlassCanvasOwned provides canvasOwned,
            content = content
        )
    }
}

/**
 * Records [backdrop] into a crisp [GraphicsLayer] AND (on Android 12+ `API 31+`) a single hardware
 * pre-blurred [GraphicsLayer] (`24.dp` `BlurEffect` with `TileMode.Mirror`), exposing it via
 * [LocalMcaGlassBackdrop] exclusively to [foreground] siblings — never to [backdrop] itself.
 *
 * Because the single blurred layer is recorded synchronously during the [backdrop] draw pass in
 * top-down HWUI `RenderNode` order, foreground floating chrome (`ChatStatusBar`, `ChatInputBar`,
 * action popovers, floating headers) simply clips and draws the pre-blurred layer with zero nested
 * `record` calls and only one GPU blur pass for the entire screen.
 *
 * When [LocalMcaSoftGlassTheme] is `false`, renders a plain [Box] with zero layer allocation.
 */
@Composable
public fun McaGlassBackdropHost(
    modifier: Modifier = Modifier,
    blurRadius: Dp = 24.dp,
    backdrop: @Composable BoxScope.() -> Unit,
    foreground: @Composable BoxScope.() -> Unit
) {
    if (!LocalMcaSoftGlassTheme.current) {
        Box(modifier = modifier) {
            backdrop()
            foreground()
        }
        return
    }
    val crispLayer = rememberGraphicsLayer()
    val blurredLayer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        rememberGraphicsLayer()
    } else {
        null
    }
    val state = remember(crispLayer, blurredLayer) {
        McaGlassBackdropState(crispLayer = crispLayer, blurredLayer = blurredLayer)
    }
    Box(modifier = modifier) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .onGloballyPositioned { coords ->
                    if (coords.isAttached) {
                        state.hostCoords = coords
                        state.hostWidth = coords.size.width
                        state.hostHeight = coords.size.height
                    }
                }
                .drawWithCache {
                    val blurPx = blurRadius.toPx()
                    if (blurredLayer != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && blurPx > 0.5f) {
                        blurredLayer.renderEffect = BlurEffect(
                            radiusX = blurPx,
                            radiusY = blurPx,
                            edgeTreatment = TileMode.Mirror
                        )
                    }
                    onDrawWithContent {
                        crispLayer.record {
                            this@onDrawWithContent.drawContent()
                        }
                        drawLayer(crispLayer)
                        blurredLayer?.record {
                            drawLayer(crispLayer)
                        }
                    }
                },
            content = backdrop
        )
        CompositionLocalProvider(
            LocalMcaGlassBackdrop provides state,
            LocalMcaSoftGlassCanvasOwned provides true
        ) {
            foreground()
        }
    }
}

/**
 * Multi-pole diffused atmospheric light field inspired by Xiaomi HyperOS 4 (`柔光玻璃`) and iOS 26
 * Liquid Glass backdrops. Always paints a **100% opaque** base (`colorScheme.background`) beneath the
 * cached radial blooms so underlying stacked pages can never bleed through.
 */
@Composable
public fun McaAmbientSoftLightField(modifier: Modifier = Modifier) {
    val dark = LocalMcaDarkTheme.current
    val baseColor = MaterialTheme.colorScheme.background
    Box(modifier = modifier.mcaAmbientSoftLightDraw(dark = dark, baseColor = baseColor))
}

/**
 * Guaranteed **100% opaque** root canvas for any full-screen page, tab overlay, or modal subpage.
 *
 * - Classic themes (`!LocalMcaSoftGlassTheme.current`): `.background(colorScheme.background)` (`alpha = 1f`).
 * - Soft-Light Glass: unconditionally paints opaque `colorScheme.background` (`#EEF3FB` Day / `#0B0F18`
 *   Night) + the 4-pole [McaAmbientSoftLightField] blooms so underlying stacked pages (such as
 *   `ChatScreen` or `McaAppMenuPage`) are 100% occluded with zero text ghosting.
 */
@Composable
public fun Modifier.mcaSoftGlassPageCanvas(): Modifier {
    if (!LocalMcaSoftGlassTheme.current) {
        return this.background(MaterialTheme.colorScheme.background)
    }
    return this.mcaAmbientSoftLightDraw(
        dark = LocalMcaDarkTheme.current,
        baseColor = MaterialTheme.colorScheme.background
    )
}

/**
 * Scroll-body / section canvas modifier.
 *
 * - Classic themes (`!LocalMcaSoftGlassTheme.current`): identical to `.background(colorScheme.background)`.
 * - Soft-Light Glass inside an already-painted same-page root ([LocalMcaSoftGlassCanvasOwned] or
 *   [LocalMcaGlassBackdrop]): stays seamless over the page's own opaque soft-light field so headers
 *   and lists never show a gradient seam.
 * - Soft-Light Glass standalone (e.g. direct component/page tests or standalone screens): paints the
 *   full 100% opaque [mcaSoftGlassPageCanvas] ambient field.
 */
@Composable
public fun Modifier.mcaSoftGlassCanvas(): Modifier {
    if (!LocalMcaSoftGlassTheme.current) {
        return this.background(MaterialTheme.colorScheme.background)
    }
    if (LocalMcaSoftGlassCanvasOwned.current || LocalMcaGlassBackdrop.current != null) {
        return this
    }
    return this.mcaAmbientSoftLightDraw(
        dark = LocalMcaDarkTheme.current,
        baseColor = MaterialTheme.colorScheme.background
    )
}

/**
 * Smoothly feathers the top edge of a scrolling list (`BlendMode.DstIn`) once [scrolled] is `true`,
 * preventing scrolled icons and glyphs from being sliced in half along a harsh horizontal line
 * underneath fixed/floating top bars — across **all** themes (`跟随系统`, `浅色`, `深色`, `柔光玻璃`).
 *
 * Strictly a zero-overhead no-op when [scrolled] is `false` (at scroll top).
 */
public fun Modifier.mcaTopScrollEdgeFade(
    scrolled: Boolean,
    fadeHeight: Dp = 20.dp
): Modifier {
    if (!scrolled) return this
    return this
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithCache {
            val hPx = min(fadeHeight.toPx(), size.height)
            val fadeMask = Brush.verticalGradient(
                0.0f to Color.Transparent,
                1.0f to Color.Black,
                startY = 0f,
                endY = max(hPx, 1f)
            )
            onDrawWithContent {
                drawContent()
                if (hPx > 0.5f) {
                    drawRect(
                        brush = fadeMask,
                        topLeft = Offset.Zero,
                        size = Size(size.width, hPx),
                        blendMode = BlendMode.DstIn
                    )
                }
            }
        }
}

private fun Modifier.mcaAmbientSoftLightDraw(dark: Boolean, baseColor: Color): Modifier =
    this.drawWithCache {
        val w = max(size.width, 1f)
        val h = max(size.height, 1f)
        val span = max(w, h)

        val c1 = Offset(w * 0.10f, h * 0.06f)
        val r1 = span * 0.78f
        val b1 = Brush.radialGradient(
            colors = listOf(
                if (dark) Color(0xFF1F4280).copy(alpha = 0.62f) else Color(0xFF9EC5FF).copy(alpha = 0.58f),
                Color.Transparent
            ),
            center = c1,
            radius = r1
        )

        val c2 = Offset(w * 0.94f, h * 0.22f)
        val r2 = span * 0.68f
        val b2 = Brush.radialGradient(
            colors = listOf(
                if (dark) Color(0xFF134563).copy(alpha = 0.48f) else Color(0xFFA2E6F7).copy(alpha = 0.46f),
                Color.Transparent
            ),
            center = c2,
            radius = r2
        )

        val c3 = Offset(w * 0.06f, h * 0.58f)
        val r3 = span * 0.64f
        val b3 = Brush.radialGradient(
            colors = listOf(
                if (dark) Color(0xFF2B245C).copy(alpha = 0.40f) else Color(0xFFD5CAFA).copy(alpha = 0.38f),
                Color.Transparent
            ),
            center = c3,
            radius = r3
        )

        val c4 = Offset(w * 0.90f, h * 0.90f)
        val r4 = span * 0.74f
        val b4 = Brush.radialGradient(
            colors = listOf(
                if (dark) Color(0xFF183668).copy(alpha = 0.52f) else Color(0xFFB3D3FF).copy(alpha = 0.50f),
                Color.Transparent
            ),
            center = c4,
            radius = r4
        )

        onDrawBehind {
            drawRect(color = baseColor)
            drawCircle(brush = b1, radius = r1, center = c1)
            drawCircle(brush = b2, radius = r2, center = c2)
            drawCircle(brush = b3, radius = r3, center = c3)
            drawCircle(brush = b4, radius = r4, center = c4)
        }
    }

/**
 * Applies the 5-layer flagship **Soft-Light Glass (`柔光玻璃`)** optical stack to a surface:
 * 1. Exterior-clipped soft sapphire contact shadow (`ClipOp.Difference` — zero interior darkening).
 * 2. Intra-page floating frosted blur sampling from [McaGlassBackdropHost]'s single pre-blurred
 *    hardware layer (`API 31+`) over a protective milky occlusion base (universal graceful fallback
 *    on `API 26–30`, ensuring underlying chat text never bleeds through floating controls).
 * 3. Top-lit milky soft-light diffusion gradient + soft-box corner luminance bloom.
 * 4. 135° anisotropic specular rim bevel (top-left diamond catchlight -> grazing side fade ->
 *    bottom-right sky bounce).
 * 5. Inner top `1px` specular thickness highlight.
 *
 * Strictly a no-op when [LocalMcaSoftGlassTheme] is `false` or [enabled] is `false`.
 */
@Composable
public fun Modifier.mcaSoftGlass(
    shape: Shape,
    tier: McaSoftGlassTier = McaSoftGlassTier.Regular,
    enabled: Boolean = true,
    sampleBackdrop: Boolean = true
): Modifier {
    if (!enabled || !LocalMcaSoftGlassTheme.current) return this
    val dark = LocalMcaDarkTheme.current
    val scheme = MaterialTheme.colorScheme
    val backdrop = if (sampleBackdrop) LocalMcaGlassBackdrop.current else null
    val nodeCoords = remember { McaGlassNodeCoords() }

    val positionedModifier = if (backdrop != null) {
        Modifier.onGloballyPositioned { coords ->
            if (coords.isAttached) {
                nodeCoords.coords = coords
            }
        }
    } else {
        Modifier
    }

    val fallbackBaseColor = scheme.background.copy(
        alpha = if (backdrop?.blurredLayer != null) {
            if (dark) 0.42f else 0.46f
        } else {
            if (dark) 0.88f else 0.90f
        }
    )

    return this
        .then(positionedModifier)
        .drawWithCache {
            val w = size.width
            val h = size.height
            if (w <= 1f || h <= 1f) {
                return@drawWithCache onDrawWithContent { drawContent() }
            }

            val outline = shape.createOutline(size, layoutDirection, this)
            val outlinePath = Path().apply { addOutline(outline) }

            // Exterior-clipped soft contact halo (never darkens the translucent interior).
            val drawContactShadow = tier != McaSoftGlassTier.TintedAccent
            val haloColorOuter = if (dark) {
                Color(0xFF020610).copy(alpha = if (tier == McaSoftGlassTier.Elevated) 0.28f else 0.16f)
            } else {
                Color(0xFF1B458F).copy(alpha = if (tier == McaSoftGlassTier.Elevated) 0.085f else 0.052f)
            }
            val haloColorInner = if (dark) {
                Color(0xFF020610).copy(alpha = if (tier == McaSoftGlassTier.Elevated) 0.18f else 0.10f)
            } else {
                Color(0xFF1B458F).copy(alpha = if (tier == McaSoftGlassTier.Elevated) 0.055f else 0.032f)
            }
            val haloStrokeOuter = Stroke(width = (if (tier == McaSoftGlassTier.Elevated) 7.dp else 4.dp).toPx())
            val haloStrokeInner = Stroke(width = (if (tier == McaSoftGlassTier.Elevated) 3.dp else 1.8.dp).toPx())
            val haloOffsetY = (if (tier == McaSoftGlassTier.Elevated) 2.2.dp else 1.2.dp).toPx()

            // Under-fill milky soft-light luminosity boost (shines through translucent surface fill).
            val floatingOverLiveBackdrop = backdrop != null
            val underGlowBrush = Brush.linearGradient(
                colors = if (dark) {
                    when (tier) {
                        McaSoftGlassTier.TintedAccent -> listOf(
                            Color(0xFF5C9DFF).copy(alpha = 0.28f),
                            Color(0xFF1A3A70).copy(alpha = 0.14f)
                        )
                        McaSoftGlassTier.SelectedRow -> listOf(
                            Color(0xFF6EA8FF).copy(alpha = 0.30f),
                            Color(0xFF1D3E78).copy(alpha = 0.12f)
                        )
                        else -> listOf(
                            Color(0xFF8AB8FF).copy(alpha = if (floatingOverLiveBackdrop) 0.26f else 0.22f),
                            Color(0xFF141D2E).copy(alpha = if (floatingOverLiveBackdrop) 0.16f else 0.06f)
                        )
                    }
                } else {
                    when (tier) {
                        McaSoftGlassTier.TintedAccent -> listOf(
                            Color.White.copy(alpha = 0.62f),
                            Color(0xFFD6E7FF).copy(alpha = 0.28f)
                        )
                        McaSoftGlassTier.SelectedRow -> listOf(
                            Color.White.copy(alpha = 0.58f),
                            Color(0xFFD8E8FF).copy(alpha = 0.26f)
                        )
                        else -> listOf(
                            Color.White.copy(alpha = if (floatingOverLiveBackdrop) 0.64f else 0.50f),
                            Color(0xFFE4F0FF).copy(alpha = if (floatingOverLiveBackdrop) 0.30f else 0.16f)
                        )
                    }
                },
                start = Offset.Zero,
                end = Offset(w * 0.48f, h)
            )

            // Whisper-light surface sheen over the top third of the glass (preserves >= 6:1 text AA).
            val surfaceSheenHeight = max(h * 0.34f, 1f)
            val surfaceSheenBrush = Brush.verticalGradient(
                colors = listOf(
                    if (dark) {
                        Color(0xFFDCEBFF).copy(alpha = if (tier == McaSoftGlassTier.Elevated) 0.08f else 0.055f)
                    } else {
                        Color.White.copy(alpha = if (tier == McaSoftGlassTier.Elevated) 0.22f else 0.14f)
                    },
                    Color.Transparent
                ),
                startY = 0f,
                endY = surfaceSheenHeight
            )

            // 135-degree anisotropic specular rim bevel.
            val rimStrokePx = max(1f, 0.85.dp.toPx().roundToInt().toFloat())
            val rimInset = if (tier == McaSoftGlassTier.SelectedRow) {
                // Keep the outer 1dp primary selection border crisp; kiss right inside it.
                1.dp.toPx() + rimStrokePx * 0.5f
            } else {
                rimStrokePx * 0.5f
            }
            val rimOutline = shape.createOutline(
                Size((w - rimInset * 2f).coerceAtLeast(0f), (h - rimInset * 2f).coerceAtLeast(0f)),
                layoutDirection,
                this
            )
            val rimStroke = Stroke(width = rimStrokePx)
            val rimBrush = Brush.linearGradient(
                colorStops = if (dark) {
                    arrayOf(
                        0.00f to Color(0xFFEAF3FF).copy(alpha = if (tier == McaSoftGlassTier.Elevated) 0.64f else 0.52f),
                        0.30f to Color(0xFF8AB4F8).copy(alpha = 0.18f),
                        0.66f to Color(0xFF3E5075).copy(alpha = 0.09f),
                        1.00f to Color(0xFF6EA8FF).copy(alpha = 0.34f)
                    )
                } else {
                    arrayOf(
                        0.00f to Color.White.copy(alpha = 0.98f),
                        0.34f to Color(0xFFEAF2FF).copy(alpha = 0.62f),
                        0.68f to Color(0xFFBCCEE8).copy(alpha = 0.30f),
                        1.00f to Color(0xFF7CAEFF).copy(alpha = 0.54f)
                    )
                },
                start = Offset.Zero,
                end = Offset(w, h)
            )

            // Top 1px inner specular thickness kiss.
            val innerKissInset = rimInset + rimStrokePx
            val innerKissOutline = shape.createOutline(
                Size((w - innerKissInset * 2f).coerceAtLeast(0f), (h - innerKissInset * 2f).coerceAtLeast(0f)),
                layoutDirection,
                this
            )
            val innerKissBrush = Brush.verticalGradient(
                colors = listOf(
                    if (dark) Color.White.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.62f),
                    Color.Transparent
                ),
                startY = 0f,
                endY = min(h * 0.22f, 18.dp.toPx())
            )
            val innerKissStroke = Stroke(width = 1f)

            onDrawWithContent {
                if (drawContactShadow) {
                    clipPath(outlinePath, clipOp = ClipOp.Difference) {
                        translate(left = 0f, top = haloOffsetY) {
                            drawOutline(outline = outline, color = haloColorOuter, style = haloStrokeOuter)
                            drawOutline(outline = outline, color = haloColorInner, style = haloStrokeInner)
                        }
                    }
                }

                clipPath(outlinePath) {
                    if (backdrop != null && tier != McaSoftGlassTier.TintedAccent) {
                        drawRect(color = fallbackBaseColor)
                        val blurred = backdrop.blurredLayer
                        val host = backdrop.hostCoords
                        val child = nodeCoords.coords
                        if (blurred != null && host != null && child != null &&
                            host.isAttached && child.isAttached &&
                            backdrop.hostWidth > 0 && backdrop.hostHeight > 0
                        ) {
                            val rel = host.localPositionOf(child, Offset.Zero)
                            translate(left = -rel.x, top = -rel.y) {
                                drawLayer(blurred)
                            }
                        }
                    }
                    drawRect(brush = underGlowBrush)
                }

                drawContent()

                clipPath(outlinePath) {
                    drawRect(
                        brush = surfaceSheenBrush,
                        topLeft = Offset.Zero,
                        size = Size(w, surfaceSheenHeight)
                    )
                }

                translate(left = rimInset, top = rimInset) {
                    drawOutline(outline = rimOutline, brush = rimBrush, style = rimStroke)
                }
                translate(left = innerKissInset, top = innerKissInset) {
                    drawOutline(outline = innerKissOutline, brush = innerKissBrush, style = innerKissStroke)
                }
            }
        }
}
