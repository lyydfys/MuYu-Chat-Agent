package com.muyuchat.core.dsh.runtime.config

import com.muyuchat.core.dsh.runtime.process.DshClientSlotInstaller
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The slot insert row is the only thing that makes the browser bundle load.
 *
 * There was no test over [DshOverlayComposer] output at all before this file, so the row added for
 * `@mca/dsh-client-slot` would have been the kind of change that "looks right in the source" - the same category as
 * the `busyEnter` overlay row that read correctly and reached nothing.
 *
 * Four facts are pinned:
 *
 *   1. the row exists, with the id and name the installer writes the package under - if they disagree the row
 *      resolves to nothing, silently
 *   2. the row appears exactly once, so a reseed cannot duplicate it
 *   3. the row sits inside the MCA-managed insert block
 *   4. the neighbouring MCA rows survive, so adding it displaced nothing
 *
 * The id and name are read from [DshClientSlotInstaller]'s constants rather than repeated as literals, so a rename
 * breaks compilation instead of silently diverging.
 *
 * Scope note: this is a JVM fixture of the composer's text output. It proves the ROW is emitted correctly; it does
 * not prove the official loader resolves it on a device.
 */
class DshClientSlotOverlayRowTest {

    private fun overlay(): String {
        val root = File(System.getProperty("java.io.tmpdir"), "mca-slot-row-" + System.nanoTime())
        // DshRuntimeConfig takes only `dataRoot` as required; every other root is derived from it.
        val config = DshRuntimeConfig(dataRoot = root)
        val models = listOf(
            DshOverlayModel(id = "mca-model", displayName = "MCA", contextWindow = 65536)
        )
        return DshOverlayComposer.compose(
            config = config,
            baseUrl = "http://127.0.0.1:1/v1",
            models = models,
            // A JVM test has no packaged Landlock runner, and the Kotlin branch for `Kernel` requires a non-null
            // `sandboxRunnerFile`. `Advisory` is therefore the only honest shape here - the same one the seeder
            // composes for a build without native staging. The insert rows this test asserts on are emitted in both
            // branches.
            sandbox = DshSandboxEnforcement.Advisory(DshSandboxEnforcement.Reason.RUNNER_MISSING)
        )
    }

    @Test
    fun `the slot row is emitted with the id and name the installer uses`() {
        val text = overlay()
        assertTrue(
            "composer must emit the slot row: " + text,
            text.contains("- id: ${DshClientSlotInstaller.BLOCK_ID}")
        )
        assertTrue(
            "the row name must match the package the installer writes, or it resolves to nothing",
            text.contains("name: '${DshClientSlotInstaller.MODULE_SPECIFIER}'")
        )
    }

    @Test
    fun `the slot row appears exactly once`() {
        val text = overlay()
        val marker = "- id: ${DshClientSlotInstaller.BLOCK_ID}"
        assertEquals(
            "a duplicated row would make the loader reject the patch sequence",
            1,
            Regex(Regex.escape(marker)).findAll(text).count()
        )
    }

    @Test
    fun `the row sits inside the mca-managed insert block`() {
        val text = overlay()
        val insertAt = text.indexOf("- insert:")
        val markerAt = text.indexOf("# mca:managed-insert")
        val rowAt = text.indexOf("- id: ${DshClientSlotInstaller.BLOCK_ID}")
        assertTrue("insert block must exist", insertAt >= 0)
        assertTrue("managed marker must exist", markerAt > insertAt)
        assertTrue("the row must come after the managed marker", rowAt > markerAt)
    }

    @Test
    fun `the other mca rows still exist beside the new one`() {
        val text = overlay()
        assertTrue("shell-env row must survive", text.contains("name: '@mca/dsh-shell-env'"))
        assertTrue(
            "slot row must be present",
            text.contains("name: '${DshClientSlotInstaller.MODULE_SPECIFIER}'")
        )
    }

    @Test
    fun `the slot row is the last insert row, after shell-env`() {
        // Ordering matters only in that the row must be emitted at all; but pinning the current order makes an
        // accidental move visible rather than silent.
        val text = overlay()
        val shellEnvAt = text.indexOf("name: '@mca/dsh-shell-env'")
        val slotAt = text.indexOf("name: '${DshClientSlotInstaller.MODULE_SPECIFIER}'")
        assertTrue("shell-env must be emitted first", shellEnvAt >= 0)
        assertTrue("slot row must follow shell-env", slotAt > shellEnvAt)
    }
}
