package com.muyuchat.core.designsystem

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class McaAccentPresetContractTest {

    @Test
    fun `default preset preserves classic and soft glass schemes byte for byte`() {
        val classicLight = mcaColorScheme(darkTheme = false)
        val classicDark = mcaColorScheme(darkTheme = true)
        val glassLight = mcaSoftGlassColorScheme(darkTheme = false)
        val glassDark = mcaSoftGlassColorScheme(darkTheme = true)

        assertEquals(classicLight, classicLight.withMcaAccentPreset(McaAccentPreset.DEFAULT, darkTheme = false))
        assertEquals(classicDark, classicDark.withMcaAccentPreset(McaAccentPreset.DEFAULT, darkTheme = true))
        assertEquals(glassLight, glassLight.withMcaAccentPreset(McaAccentPreset.DEFAULT, darkTheme = false))
        assertEquals(glassDark, glassDark.withMcaAccentPreset(McaAccentPreset.DEFAULT, darkTheme = true))
    }

    @Test
    fun `all custom accent presets maintain WCAG AA contrast in light and dark modes`() {
        for (preset in McaAccentPreset.entries) {
            if (preset == McaAccentPreset.DEFAULT) continue
            for (darkTheme in listOf(false, true)) {
                val base = mcaColorScheme(darkTheme = darkTheme)
                val themed = base.withMcaAccentPreset(preset, darkTheme = darkTheme)
                assertAtLeast(4.5, themed.onPrimary, themed.primary, "${preset.wireName}/primary/dark=$darkTheme")
                assertAtLeast(
                    4.5,
                    themed.onPrimaryContainer,
                    themed.primaryContainer,
                    "${preset.wireName}/primaryContainer/dark=$darkTheme"
                )
                assertAtLeast(4.5, themed.onSecondary, themed.secondary, "${preset.wireName}/secondary/dark=$darkTheme")
                assertAtLeast(
                    4.5,
                    themed.onSecondaryContainer,
                    themed.secondaryContainer,
                    "${preset.wireName}/secondaryContainer/dark=$darkTheme"
                )
            }
        }
    }

    private fun assertAtLeast(minRatio: Double, fg: Color, bg: Color, label: String) {
        val l1 = luminance(fg)
        val l2 = luminance(bg)
        val ratio = (maxOf(l1, l2) + 0.05) / (minOf(l1, l2) + 0.05)
        assertTrue("$label contrast $ratio < $minRatio", ratio >= minRatio)
    }

    private fun luminance(c: Color): Double {
        fun ch(v: Float): Double = if (v <= 0.03928f) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        return 0.2126 * ch(c.red) + 0.7152 * ch(c.green) + 0.0722 * ch(c.blue)
    }
}
