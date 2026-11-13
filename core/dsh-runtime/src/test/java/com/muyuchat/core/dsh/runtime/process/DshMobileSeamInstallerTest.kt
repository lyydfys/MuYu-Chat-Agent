package com.muyuchat.core.dsh.runtime.process

import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The mobile seam installer is the only writer of its own overlay block.
 *
 * These tests pin the three things that could silently break a boot: touching a home that is not
 * seeded yet (the seeder would classify it as lost data), rewriting rows owned by the seeder or
 * the user, and reporting [DshMobileSeamState.Active] for a plugin whose overlay row is missing
 * (the kernel would never import it).
 */
class DshMobileSeamInstallerTest {

    private val home = tempDirectory("dsh-mobile-seam-home")

    @After
    fun cleanUp() {
        home.walkBottomUp().forEach { it.delete() }
    }

    @Test
    fun itInstallsBothPluginFilesAndOneOwnedOverlayBlock() {
        val overlayBefore = seededOverlay()
        val installer = DshMobileSeamInstaller(home)

        val state = installer.install(MOBILE_JS, MOBILE_CSS)

        assertTrue("expected Active, was $state", state is DshMobileSeamState.Active)
        assertEquals(
            "profiles/web/node_modules/@mca/dsh-mobile/index.mjs",
            (state as DshMobileSeamState.Active).pluginRelativePath
        )
        assertEquals("@mca/dsh-mobile", state.moduleSpecifier)
        assertEquals(64, state.sha256.length)

        // The generated plugin really carries both inlined sources and both markers.
        val plugin = installer.pluginFile().readText()
        assertTrue(plugin.contains("export const name = 'mca-mobile'"))
        assertTrue(plugin.contains("export const inject = ['webServer']"))
        assertTrue(plugin.contains("tapIndex"))
        assertTrue(plugin.contains("data-mca-mobile"))
        assertTrue(plugin.contains("window.__mcaMobile"))

        // The loader resolves a bare package name through this manifest.
        assertTrue(installer.packageJsonFile().readText().contains("\"name\":\"@mca/dsh-mobile\""))

        val overlayAfter = File(home, "cordis.patch.yml").readText()
        // Every seeder-owned byte survives: the previous rows stay a byte-prefix of the new file.
        assertTrue(overlayAfter.startsWith(overlayBefore.trimEnd()))
        assertEquals(1, occurrences(overlayAfter, "id: ${DshMobileSeamInstaller.BLOCK_ID}"))
        assertTrue(overlayAfter.contains("- id: bash-local"))
        assertTrue(overlayAfter.contains("- id: tool-android"))
    }

    @Test
    fun aSecondInstallIsIdempotent() {
        seededOverlay()
        val installer = DshMobileSeamInstaller(home)

        installer.install(MOBILE_JS, MOBILE_CSS)
        val first = File(home, "cordis.patch.yml").readText()
        val second = installer.install(MOBILE_JS, MOBILE_CSS)

        assertTrue(second is DshMobileSeamState.Active)
        assertEquals(first, File(home, "cordis.patch.yml").readText())
        assertEquals(1, occurrences(first, "id: ${DshMobileSeamInstaller.BLOCK_ID}"))
        // One seeder-owned insert block plus exactly one block of ours.
        assertEquals(2, occurrences(first, "- insert:"))
    }

    @Test
    fun anUnseededHomeIsNeverWritten() {
        // No profiles/web/cordis.yml yet: the seeder has not created the home.
        val installer = DshMobileSeamInstaller(home)
        val pending = installer.install(MOBILE_JS, MOBILE_CSS)

        assertTrue("expected Pending, was $pending", pending is DshMobileSeamState.Pending)
        assertEquals(DshMobileSeamState.SkipCode.PROFILE_MISSING, (pending as DshMobileSeamState.Pending).code)
        // Nothing was written anywhere in the home.
        assertEquals(0, home.walkTopDown().count { it.isFile })
    }

    @Test
    fun aMissingOverlayIsPendingNotAFabricatedInstall() {
        File(home, "profiles/web").mkdirs()
        File(File(home, "profiles/web"), "cordis.yml").writeText("[]\n")

        val pending = DshMobileSeamInstaller(home).install(MOBILE_JS, MOBILE_CSS)

        assertTrue(pending is DshMobileSeamState.Pending)
        assertEquals(
            DshMobileSeamState.SkipCode.OVERLAY_MISSING,
            (pending as DshMobileSeamState.Pending).code
        )
        assertFalse(DshMobileSeamInstaller(home).pluginFile().exists())
    }

    @Test
    fun inspectReportsStaleBytesAndMissingRows() {
        seededOverlay()
        val installer = DshMobileSeamInstaller(home)

        installThenStartOver(installer)
        val stale = installer.inspect(MOBILE_JS + "\n// changed\n", MOBILE_CSS)
        assertTrue(stale is DshMobileSeamState.Pending)
        assertEquals(
            DshMobileSeamState.SkipCode.SOURCE_STALE,
            (stale as DshMobileSeamState.Pending).code
        )

        // Remove the owned row: the files are current, but the kernel would never import them.
        val overlay = File(home, "cordis.patch.yml")
        overlay.writeText(
            overlay.readText().replace("- id: ${DshMobileSeamInstaller.BLOCK_ID}", "- id: other-row")
        )
        val missingRow = installer.inspect(MOBILE_JS, MOBILE_CSS)
        assertTrue(missingRow is DshMobileSeamState.Pending)
        assertEquals(
            DshMobileSeamState.SkipCode.OVERLAY_MISSING,
            (missingRow as DshMobileSeamState.Pending).code
        )
    }

    @Test
    fun rejectedSourcesAreTypedFailuresAndWriteNothing() {
        seededOverlay()
        val installer = DshMobileSeamInstaller(home)

        val notTheScript = installer.install("export const name = 'x'\n", MOBILE_CSS)
        assertTrue(notTheScript is DshMobileSeamState.Failed)
        assertEquals(
            DshMobileSeamState.FailureCode.SOURCE_REJECTED,
            (notTheScript as DshMobileSeamState.Failed).code
        )

        val noCss = installer.install(MOBILE_JS, "")
        assertTrue(noCss is DshMobileSeamState.Failed)
        assertFalse(installer.pluginFile().exists())
    }

    private fun installThenStartOver(installer: DshMobileSeamInstaller) {
        installer.install(MOBILE_JS, MOBILE_CSS)
    }

    private fun seededOverlay(): String {
        File(home, "profiles/web").mkdirs()
        File(File(home, "profiles/web"), "cordis.yml").writeText("[]\n")
        val overlay = File(home, "cordis.patch.yml")
        val text = """
            # MCA-owned DSH overlay.
            - id: bash-local
              config:
                cwd: /tmp

            - insert:
                # mca:managed-insert
                - id: bash-local
                  name: '@deepseek-ai/dsh-bash-local'
                - id: tool-android
                  name: '@deepseek-ai/dsh-tool-android'
        """.trimIndent() + "\n"
        overlay.writeText(text)
        return text
    }

    private fun occurrences(text: String, needle: String): Int {
        var count = 0
        var index = text.indexOf(needle)
        while (index >= 0) {
            count += 1
            index = text.indexOf(needle, index + needle.length)
        }
        return count
    }

    private companion object {
        /** Shape of the packaged asset: the installer rejects anything that is not this script. */
        val MOBILE_JS = """
            (function () {
              var config = window.__mcaMobile || {};
              if (window.__mcaMobileInstalled === true) return;
              window.__mcaMobileInstalled = true;
              if (config.keyboard !== false && window.visualViewport) {
                window.visualViewport.addEventListener('resize', function () {});
              }
            })();
        """.trimIndent() + "\n"

        val MOBILE_CSS = """
            /* Mobile adaptation variables only. */
            :root { --mca-kb-height: 0px; }
            body { padding-bottom: var(--mca-kb-height, 0px); }
        """.trimIndent() + "\n"
    }
    @Test
    fun theShippedSeamEnablesEnterRemapBecausePhonesHaveNoShiftKey() {
        // The asset is the thing that actually runs on a device, so assert on the asset text
        // rather than on a copy of its defaults. A device measurement on 2026-11-11 found
        // window.__mcaMobile == {} (all defaults), which meant enterRemap was never installed and
        // the "bare Enter becomes a line break" fix was dead code on every real phone.
        val asset = java.io.File(
            "src/main/assets/dsh-seam/mca-mobile/mobile.js"
        )
        org.junit.Assume.assumeTrue(
            "mobile.js asset not found relative to the module directory",
            asset.isFile
        )
        val text = asset.readText(Charsets.UTF_8)
        val line = Regex("""enterRemap:\s*flag\('enterRemap',\s*(true|false)\)""").find(text)
        org.junit.Assert.assertTrue("enterRemap default must be declared", line != null)
        org.junit.Assert.assertEquals(
            "a phone soft keyboard has no Shift, so enterRemap must default to true",
            "true",
            line!!.groupValues[1]
        )
    }

    @Test
    fun theShippedSeamMeasuresTheKeyboardInBothHostLayoutModes() {
        // Measured on device 2026-11-11: with windowSoftInputMode=adjustResize the WebView itself
        // is laid out shorter, so innerHeight and visualViewport.height shrink together and the
        // overlay subtraction is a constant 0 (innerHeight walked 689 -> 1115 across 33 values
        // while vv.height matched it every step). A seam that only subtracts therefore reports
        // "no keyboard" on exactly the host this app ships. Both branches must stay.
        val asset = java.io.File("src/main/assets/dsh-seam/mca-mobile/mobile.js")
        org.junit.Assume.assumeTrue("mobile.js asset not found", asset.isFile)
        val text = asset.readText(Charsets.UTF_8)
        org.junit.Assert.assertTrue(
            "the overlay-mode branch must exist",
            text.contains("var overlay = inner - height - top")
        )
        org.junit.Assert.assertTrue(
            "resize mode needs a keyboard-down baseline",
            text.contains("var baseline = 0")
        )
        org.junit.Assert.assertTrue(
            "resize mode must measure shrink against that baseline",
            text.contains("baseline - inner")
        )
        org.junit.Assert.assertTrue(
            "a baseline raised while the keyboard is up can never measure a shrink again",
            text.contains("if (keyboardUp) return baseline")
        )
        org.junit.Assert.assertEquals(
            "the baseline must be declared exactly once",
            1,
            Regex("""var baseline = 0""").findAll(text).count()
        )
        org.junit.Assert.assertTrue(
            "only a real keyboard-sized shrink may be treated as keyboard-up",
            text.contains("if (shrink >= minKeyboard)")
        )
    }

    @Test
    fun aDisabledInstallWritesTheRowWithTheOfficialOffFlag() {
        seededOverlay()
        val installer = DshMobileSeamInstaller(home, disabled = true)

        val state = installer.install(MOBILE_JS, MOBILE_CSS)
        assertTrue("expected Active even when disabled, was $state", state is DshMobileSeamState.Active)

        val overlay = File(home, "cordis.patch.yml").readText()
        // The flag must sit INSIDE the owned block, at the 6-space indentation its siblings use (name:/config:).
        assertTrue(
            "the off flag must be inside the owned block at row-key indentation",
            overlay.contains("- id: ${DshMobileSeamInstaller.BLOCK_ID}\n      name: '@mca/dsh-mobile'\n      disabled: true")
        )
        // Id and name survive, so flipping it back on needs no reinstall.
        assertEquals(1, occurrences(overlay, "id: ${DshMobileSeamInstaller.BLOCK_ID}"))
        assertTrue(overlay.contains("name: '@mca/dsh-mobile'"))
        // Seeder-owned rows are untouched.
        assertTrue(overlay.contains("- id: bash-local"))
    }

    @Test
    fun thePluginFilesAreStillWrittenWhenDisabled() {
        // The flag is the switch, not a removal: deleting the files would force a reinstall to turn the seam back on.
        seededOverlay()
        val installer = DshMobileSeamInstaller(home, disabled = true)
        val state = installer.install(MOBILE_JS, MOBILE_CSS)

        assertTrue("expected Active, was $state", state is DshMobileSeamState.Active)
        assertTrue(installer.pluginFile().isFile)
        assertTrue(installer.packageJsonFile().isFile)
    }

    @Test
    fun flippingTheSwitchReplacesTheBlockInsteadOfAppendingOne() {
        // On -> off -> on, each generation rewriting the same single block.
        seededOverlay()
        DshMobileSeamInstaller(home, disabled = false).install(MOBILE_JS, MOBILE_CSS)
        DshMobileSeamInstaller(home, disabled = true).install(MOBILE_JS, MOBILE_CSS)
        DshMobileSeamInstaller(home, disabled = false).install(MOBILE_JS, MOBILE_CSS)

        val overlay = File(home, "cordis.patch.yml").readText()
        assertEquals(1, occurrences(overlay, "id: ${DshMobileSeamInstaller.BLOCK_ID}"))
        assertEquals("the flag must be gone after flipping back on", 0, occurrences(overlay, "disabled: true"))
        assertTrue(overlay.contains("name: '@mca/dsh-mobile'"))
    }

}
