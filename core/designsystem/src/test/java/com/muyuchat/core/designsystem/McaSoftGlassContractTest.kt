package com.muyuchat.core.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import com.muyuchat.core.designsystem.appearance.McaAppearanceThemeChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

/**
 * Verifies the optional **Soft-Light Glass (`柔光玻璃`)** theme contract:
 * 1. Strictly opt-in: [McaAppearanceThemeChoice.Default] remains `SYSTEM`, and
 *    [LocalMcaSoftGlassTheme] defaults to `false`.
 * 2. Classic schemes (`mcaColorScheme(false/true)`) remain untouched and distinct from glass schemes.
 * 3. WCAG 2.x AA contrast (>= 4.5:1) holds for all neutral text/surface pairs in both Day Pearl
 *    Glass and Night Obsidian Glass once translucent surfaces composite over the ambient canvas.
 * 4. Universal device admission: no chipset, brand, or device-model gate hides or blocks glass mode.
 */
class McaSoftGlassContractTest {

    private val dayGlass = mcaSoftGlassColorScheme(darkTheme = false)
    private val nightGlass = mcaSoftGlassColorScheme(darkTheme = true)

    @Test
    fun `soft-light glass stays strictly opt-in and preserves SYSTEM as default`() {
        assertEquals(McaAppearanceThemeChoice.SYSTEM, McaAppearanceThemeChoice.Default)
        assertEquals(McaAppearanceThemeChoice.SOFT_GLASS, McaAppearanceThemeChoice.fromWire("soft_glass"))
        assertEquals("柔光玻璃", McaAppearanceThemeChoice.SOFT_GLASS.label)
        assertNotEquals(mcaColorScheme(darkTheme = false).surface, dayGlass.surface)
        assertNotEquals(mcaColorScheme(darkTheme = true).surface, nightGlass.surface)
    }

    @Test
    fun `day pearl soft-light glass keeps WCAG AA contrast across composited surfaces`() {
        val base = dayGlass.background
        // Also verify over the strongest sapphire ambient bloom (#9EC5FF @ 0.58 over #EEF3FB).
        val bloomBase = Color(0xFF9EC5FF).copy(alpha = 0.58f).compositeOver(base)

        listOf(base, bloomBase).forEach { backdrop ->
            val surfaces = listOf(
                backdrop,
                dayGlass.surface.compositeOver(backdrop),
                dayGlass.surfaceVariant.compositeOver(backdrop),
                dayGlass.surfaceContainer.compositeOver(backdrop),
                dayGlass.surfaceContainerLow.compositeOver(backdrop),
                dayGlass.surfaceContainerHigh.compositeOver(backdrop),
                dayGlass.surfaceContainerHighest.compositeOver(backdrop),
                dayGlass.surfaceBright.compositeOver(backdrop),
                dayGlass.surfaceDim.compositeOver(backdrop)
            )
            surfaces.forEach { bg ->
                assertAtLeast(4.5, dayGlass.onSurface, bg)
                assertAtLeast(4.5, dayGlass.onSurfaceVariant, bg)
            }
            assertAtLeast(4.5, dayGlass.onSecondaryContainer, dayGlass.secondaryContainer.compositeOver(backdrop))
            assertAtLeast(4.5, dayGlass.onErrorContainer, dayGlass.errorContainer.compositeOver(backdrop))
        }
        assertAtLeast(4.5, dayGlass.inverseOnSurface, dayGlass.inverseSurface)
    }

    @Test
    fun `night obsidian soft-light glass keeps WCAG AA contrast across composited surfaces`() {
        val base = nightGlass.background
        // Also verify over the brightest moonlight sapphire bloom (#1F4280 @ 0.62 over #0B0F18).
        val bloomBase = Color(0xFF1F4280).copy(alpha = 0.62f).compositeOver(base)

        listOf(base, bloomBase).forEach { backdrop ->
            val surfaces = listOf(
                backdrop,
                nightGlass.surface.compositeOver(backdrop),
                nightGlass.surfaceVariant.compositeOver(backdrop),
                nightGlass.surfaceContainer.compositeOver(backdrop),
                nightGlass.surfaceContainerLow.compositeOver(backdrop),
                nightGlass.surfaceContainerHigh.compositeOver(backdrop),
                nightGlass.surfaceContainerHighest.compositeOver(backdrop),
                nightGlass.surfaceBright.compositeOver(backdrop)
            )
            surfaces.forEach { bg ->
                assertAtLeast(4.5, nightGlass.onSurface, bg)
                assertAtLeast(4.5, nightGlass.onSurfaceVariant, bg)
            }
            assertAtLeast(4.5, nightGlass.onSecondaryContainer, nightGlass.secondaryContainer.compositeOver(backdrop))
            assertAtLeast(4.5, nightGlass.onErrorContainer, nightGlass.errorContainer.compositeOver(backdrop))
        }
        assertAtLeast(4.5, nightGlass.inverseOnSurface, nightGlass.inverseSurface)
    }

    @Test
    fun `soft-light glass implementation contains zero device or chipset allowlists`() {
        val source = designSystemSource("McaSoftGlass.kt").lowercase()
        listOf("allowlist", "whitelist", "snapdragon", "dimensity", "build.model", "build.manufacturer").forEach { token ->
            assertFalse("McaSoftGlass.kt must never gate glass on $token", source.contains(token))
        }
        assertTrue(
            "McaSoftGlass.kt must keep LocalMcaSoftGlassTheme defaulted to false",
            source.contains("staticcompositionlocalof { false }")
        )
        assertTrue(
            "McaSoftGlass.kt must provide mcaSoftGlassPageCanvas for 100% opaque cross-page isolation",
            source.contains("fun modifier.mcasoftglasspagecanvas()")
        )
        val themeSource = designSystemSource("McaTheme.kt")
        assertFalse(
            "McaTheme must not inject a global Activity-root McaGlassBackdropHost that makes overlay pages transparent",
            themeSource.contains("McaGlassBackdropHost(")
        )
    }

    private fun assertAtLeast(minimum: Double, foreground: Color, background: Color) {
        val ratio = contrastRatio(foreground, background)
        assertTrue(
            "expected >= $minimum:1 but was ${"%.2f".format(ratio)}:1",
            ratio >= minimum
        )
    }

    private fun contrastRatio(first: Color, second: Color): Double {
        val a = relativeLuminance(first)
        val b = relativeLuminance(second)
        return (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)
    }

    private fun relativeLuminance(color: Color): Double {
        fun linear(channel: Float): Double {
            val v = channel.toDouble()
            return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * linear(color.red) +
            0.7152 * linear(color.green) +
            0.0722 * linear(color.blue)
    }
}
