package com.muyuchat.feature.dsh.workspace.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the properties that keep the theme safe to inject into someone else's page.
 *
 * The layer runs on every page load in an environment MCA does not own, so the failure modes worth guarding are structural, not visual: an unbalanced
 * block would silently swallow the rest of the stylesheet, `!important` would make the console unthetherable by the official code, and a hashed class
 * name would tie the style to one dependency version.
 */
class DshConsoleThemeTest {

    private val css = DshConsoleTheme.css()

    @Test
    fun `every block is balanced`() {
        assertEquals(count('{'), count('}'))
    }

    @Test
    fun `declaration values are balanced`() {
        assertEquals(count('('), count(')'))
    }

    @Test
    fun `it never uses important`() {
        assertFalse("the theme must lose to any more specific official rule", css.contains("!important"))
    }

    @Test
    fun `it never names a hashed module class`() {
        // CSS Modules emit class names like ._3xY9a2 or .abc123; none may appear here.
        val hashed = Regex("""\.[_][A-Za-z0-9_-]{4,}""")
        assertFalse("found a hashed class: " + (hashed.find(css)?.value ?: ""), hashed.containsMatchIn(css))
    }

    @Test
    fun `both palettes are defined`() {
        assertTrue(css.contains("""html[data-mca-theme="${DshConsoleTheme.Scheme.INK.attribute}"]"""))
        assertTrue(css.contains("""html[data-mca-theme="${DshConsoleTheme.Scheme.PAPER.attribute}"]"""))
    }

    @Test
    fun `every rule is gated on the host attribute`() {
        // Every selector list must start with the attribute gate, so the layer is inert until the host marks the page.
        val selectors = Regex("""(?m)^\s*([^@{}/\s][^{}]*)\{""").findAll(css)
            .map { it.groupValues[1].trim() }
            .filterNot { it.startsWith("@") }
            .toList()
        assertTrue("no selectors parsed", selectors.isNotEmpty())
        val ungated = selectors.filterNot { it.contains("html[data-mca-theme") }
        assertTrue("ungated selectors: $ungated", ungated.isEmpty())
    }

    @Test
    fun `the script marks the page and installs one style element`() {
        val script = DshConsoleTheme.scriptFor(DshConsoleTheme.Scheme.INK)
        assertTrue(script.contains(DshConsoleTheme.THEME_ATTRIBUTE))
        assertTrue(script.contains("'ink'"))
        assertTrue(script.contains(DshConsoleTheme.STYLE_ID))
        assertTrue(script.contains("appendChild"))
    }

    @Test
    fun `the css is spliced as a single quoted literal`() {
        val script = DshConsoleTheme.scriptFor(DshConsoleTheme.Scheme.PAPER)
        // The literal must not carry a raw newline; it is escaped for the JS evaluator.
        val literal = script.substringAfter("style.textContent !== ").substringBefore(") style.textContent")
        assertFalse("unescaped newline in the literal", literal.trimStart('"').contains("\n"))
        assertFalse("unescaped quote in the literal", Regex("""[^\\]"""").containsMatchIn(literal.trim().removeSurrounding("\"")))
    }

    @Test
    fun `night mode selects ink and day mode selects paper`() {
        val night = android.content.res.Configuration().apply {
            uiMode = android.content.res.Configuration.UI_MODE_NIGHT_YES
        }
        val day = android.content.res.Configuration().apply {
            uiMode = android.content.res.Configuration.UI_MODE_NIGHT_NO
        }
        assertEquals(DshConsoleTheme.Scheme.INK, DshConsoleTheme.schemeFor(night))
        assertEquals(DshConsoleTheme.Scheme.PAPER, DshConsoleTheme.schemeFor(day))
    }

    @Test
    fun `it overrides the official design tokens rather than only painting boxes`() {
        listOf(
            "--dsw-radius-md",
            "--dsw-radius-panel",
            "--ds-ease-in-out",
            "--ds-transition-duration",
            "--dsw-font-family",
            "--dsh-hairline-width"
        ).forEach { token ->
            assertTrue("missing token override: " + token, css.contains(token + ":"))
        }
    }

    @Test
    fun `it reaches the content surface by structure, not by a hashed class`() {
        // Measured on the device: the element seven levels under #root paints the whole content area.
        assertTrue(css.contains("#root > div:nth-child(1) > div:nth-child(1) > div:nth-child(2)"))
        assertFalse(css.contains("wSkVaW"))
    }

    private fun count(ch: Char): Int = css.count { it == ch }
}
