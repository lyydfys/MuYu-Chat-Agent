package com.muyuchat.core.dsh.runtime.process

import java.io.File
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The client-slot installer writes a real profile package. These tests pin the four properties that matter:
 *
 *   1. it refuses a source that is not a loader-wrapped client bundle (writing an arbitrary file into
 *      `node_modules` would be worse than failing)
 *   2. it writes both files at the contract paths
 *   3. a second install is idempotent - same bytes, no duplicate state
 *   4. a user-supplied manifest without the `slots` declaration is refused, because the loader would reject the row
 *
 * The bundle content here is a minimal shape-valid stand-in, not the real asset: the asset's identity is pinned by
 * the package lock and `DshPayloadManifest`, not by this test.
 */
class DshClientSlotInstallerTest {

    @get:Rule
    val temporary = TemporaryFolder()

    private val validBundle = """
        window.__ModuleLoader__.load({
        	id: "@mca/dsh-client-slot",
        	factory: (require) => {
        		var module = { exports: {} };
        		exports.apply = () => {};
        		return module.exports;
        	}
        });
    """.trimIndent() + "\n"

    private val validHost = "export const name = 'mca-dsh-client-slot';\nexport function apply() {}\n"

    private val validManifest = """
        {
          "name": "@mca/dsh-client-slot",
          "version": "0.1.0",
          "private": true,
          "main": "lib/host.mjs",
          "exports": { "./client": "./lib/client.js", ".": "./lib/host.mjs" },
          "dsh": { "client": { "platform": "web", "inject": ["slots"], "immediately": true } }
        }
    """.trimIndent() + "\n"

    private fun installer(): Pair<DshClientSlotInstaller, File> {
        val home = temporary.newFolder("home")
        return DshClientSlotInstaller(home) to home
    }

    @Test
    fun `installs both files at the contract paths`() {
        val (installer, home) = installer()
        assertNull(installer.install(validBundle, validHost, validManifest))

        val dir = File(home, DshClientSlotInstaller.PACKAGE_DIR_RELATIVE)
        assertTrue("package directory must exist", dir.isDirectory)

        val manifest = File(dir, DshClientSlotInstaller.MANIFEST_NAME)
        val bundle = File(File(dir, DshClientSlotInstaller.LIB_DIR_NAME), DshClientSlotInstaller.BUNDLE_NAME)
        assertTrue("manifest must be written", manifest.isFile)
        assertTrue("bundle must be written", bundle.isFile)

        assertEquals(validManifest, manifest.readText(StandardCharsets.UTF_8))
        assertEquals(validBundle, bundle.readText(StandardCharsets.UTF_8))
    }

    @Test
    fun `inspect reports the installed bytes and their hashes`() {
        val (installer, _) = installer()
        assertNull(installer.install(validBundle, validHost, validManifest))

        val inspection = installer.inspect()
        assertTrue(inspection.installed)
        assertEquals(validManifest.toByteArray(StandardCharsets.UTF_8).size, inspection.packageBytes)
        assertEquals(validBundle.toByteArray(StandardCharsets.UTF_8).size, inspection.bundleBytes)
        assertNotNull(inspection.packageSha256)
        assertNotNull(inspection.bundleSha256)
        assertEquals(64, inspection.packageSha256!!.length)
        assertEquals(64, inspection.bundleSha256!!.length)
        assertNull(inspection.problem)
    }

    @Test
    fun `inspect on a fresh home reports absence rather than a fake success`() {
        val (installer, _) = installer()
        val inspection = installer.inspect()
        assertFalse("must not claim installed", inspection.installed)
        assertEquals(0, inspection.packageBytes)
        assertEquals(0, inspection.bundleBytes)
        assertNotNull("absence must carry a reason", inspection.problem)
    }

    @Test
    fun `a second install is idempotent`() {
        val (installer, home) = installer()
        assertNull(installer.install(validBundle, validHost, validManifest))
        val first = installer.inspect()
        assertNull(installer.install(validBundle, validHost, validManifest))
        val second = installer.inspect()

        assertEquals(first.bundleSha256, second.bundleSha256)
        assertEquals(first.packageSha256, second.packageSha256)
        // No stray temp file left behind by the atomic write.
        val dir = File(home, DshClientSlotInstaller.PACKAGE_DIR_RELATIVE)
        val leftovers = dir.listFiles().orEmpty().filter { it.name.contains(".mca-tmp") }
        assertTrue("atomic write must not leave temp files", leftovers.isEmpty())
    }

    @Test
    fun `a source that is not a loader-wrapped bundle is refused`() {
        val (installer, home) = installer()
        val reason = installer.install("console.log(1)", validHost, validManifest)
        assertNotNull("must refuse", reason)
        assertTrue("reason must be typed: $reason", reason!!.startsWith("SOURCE_REJECTED"))
        assertFalse(
            "nothing may be written on refusal",
            File(home, DshClientSlotInstaller.PACKAGE_DIR_RELATIVE).exists()
        )
    }

    @Test
    fun `a bundle naming another package is refused`() {
        val (installer, _) = installer()
        val wrongId = validBundle.replace("@mca/dsh-client-slot", "@mca/dsh-mobile")
        val reason = installer.install(wrongId, validHost, validManifest)
        assertNotNull(reason)
        assertTrue(reason!!.startsWith("SOURCE_REJECTED"))
    }

    @Test
    fun `a manifest for a different package is refused`() {
        val (installer, _) = installer()
        // The installer no longer polices inject at all: measured behaviour is that inject values are PACKAGE names
        // and this package tolerates any surface being absent (DSH_PARITY 128). What it must still refuse is a manifest
        // that does not identify our package.
        val wrongName = validManifest.replace("@mca/dsh-client-slot", "@mca/some-other-package")
        val reason = installer.install(validBundle, validHost, wrongName)
        assertNotNull("a manifest for a different package must be refused", reason)
        assertTrue(reason!!.startsWith("SOURCE_REJECTED"))
    }

    @Test
    fun `the constants match the overlay row the composer emits`() {
        // The composer writes `- id: <BLOCK_ID>` / `name: '<MODULE_SPECIFIER>'`; these must agree or the row points
        // at nothing.
        assertEquals("mca-client-slot", DshClientSlotInstaller.BLOCK_ID)
        assertEquals("@mca/dsh-client-slot", DshClientSlotInstaller.MODULE_SPECIFIER)
    }
}
