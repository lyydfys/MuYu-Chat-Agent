package com.muyuchat.core.dsh.runtime.process

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Tests for [DshClientComposerInstaller].
 *
 * What matters here is not that files appear, but the FAILURE behaviour: an absent package must degrade to the official
 * composer, and a corrupt package is worse than an absent one. So the assertions focus on (a) the package lands where
 * the loader looks, (b) malformed input is rejected before anything is written, (c) inspect() reports the truth rather
 * than a hopeful default.
 */
class DshClientComposerInstallerTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun bundle() = "window.__ModuleLoader__.load({ id: \"@mca/dsh-client-composer\" });\n"

    private fun host() = "export const name = \"mca-dsh-client-composer\";\nexport function apply() {}\n"

    private fun manifest() = """
        |{ "name": "@mca/dsh-client-composer", "version": "0.1.0",
        |  "main": "lib/host.mjs",
        |  "exports": { "./client": "./lib/client.js", ".": "./lib/host.mjs" },
        |  "dsh": { "client": { "platform": "web", "inject": ["slots"], "immediately": true } } }
    """.trimMargin()

    @Test
    fun installsThePackageAtThePathTheLoaderResolves() {
        val home = folder.root
        val installer = DshClientComposerInstaller(home)
        assertNull(installer.install(bundle(), host(), manifest()))

        val dir = File(home, DshClientComposerInstaller.PACKAGE_DIR_RELATIVE)
        assertTrue(File(dir, DshClientComposerInstaller.MANIFEST_NAME).isFile)
        assertTrue(
            File(dir, DshClientComposerInstaller.LIB_DIR_NAME + "/" + DshClientComposerInstaller.BUNDLE_NAME).isFile
        )
        // The directory must be resolvable as a package from the profile's node_modules. The path is
        // node_modules/@mca/dsh-client-composer, so node_modules is the GRANDPARENT, not the parent - and on Windows
        // File.getPath() uses backslashes, so compare by last segments rather than a literal suffix.
        assertEquals("dsh-client-composer", dir.name)
        assertEquals("@mca", dir.parentFile.name)
        assertEquals("node_modules", dir.parentFile.parentFile.name)
    }

    @Test
    fun inspectReportsTheInstalledBytesAndHashes() {
        val home = folder.root
        val installer = DshClientComposerInstaller(home)
        assertNull(installer.install(bundle(), host(), manifest()))
        val inspection = installer.inspect()
        assertTrue(inspection.installed)
        assertNull(inspection.problem)
        assertEquals(bundle().length, inspection.bundleBytes)
        // JUnit4 assertNotNull returns Unit, so unwrap with !! rather than chaining.
        assertEquals(64, inspection.bundleSha256!!.length)
        assertEquals(64, inspection.packageSha256!!.length)
    }

    @Test
    fun inspectOnAnEmptyHomeReportsAbsence() {
        val inspection = DshClientComposerInstaller(folder.root).inspect()
        assertFalse(inspection.installed)
        assertNotNull(inspection.problem)
        assertEquals(0, inspection.bundleBytes)
    }

    @Test
    fun rejectsAnEmptyBundleBeforeWritingAnything() {
        val installer = DshClientComposerInstaller(folder.root)
        assertEquals("composer bundle is empty", installer.install("   ", host(), manifest()))
        assertFalse(installer.inspect().installed)
    }

    @Test
    fun rejectsAnEmptyManifestBeforeWritingAnything() {
        val installer = DshClientComposerInstaller(folder.root)
        assertEquals("composer manifest is empty", installer.install(bundle(), host(), "  "))
        assertFalse(installer.inspect().installed)
    }

    @Test
    fun rejectsAManifestWithoutOurModuleSpecifier() {
        val installer = DshClientComposerInstaller(folder.root)
        val wrong = """{ "name": "@mca/something-else", "dsh": { "client": { "platform": "web" } } }"""
        val failure = installer.install(bundle(), host(), wrong)
        assertNotNull(failure)
        assertTrue("the reason must name the problem: $failure", failure!!.contains("does not declare"))
        assertFalse(installer.inspect().installed)
    }

    @Test
    fun rejectsAManifestWithNoClientEntry() {
        val installer = DshClientComposerInstaller(folder.root)
        val wrong = """{ "name": "@mca/dsh-client-composer" }"""
        val failure = installer.install(bundle(), host(), wrong)
        assertNotNull(failure)
        assertTrue("the reason must name the missing entry: $failure", failure!!.contains("client"))
        assertFalse(installer.inspect().installed)
    }

    @Test
    fun aSecondInstallReplacesTheBytes() {
        val installer = DshClientComposerInstaller(folder.root)
        assertNull(installer.install("old bundle\n", host(), manifest()))
        val first = installer.inspect().bundleSha256!!
        assertNull(installer.install(bundle(), host(), manifest()))
        val second = installer.inspect().bundleSha256!!
        assertTrue("the replace must change the content hash", first != second)
        assertEquals(bundle().length, installer.inspect().bundleBytes)
    }

    @Test
    fun noTemporaryFileSurvivesASuccessfulInstall() {
        val installer = DshClientComposerInstaller(folder.root)
        assertNull(installer.install(bundle(), host(), manifest()))
        val dir = File(folder.root, DshClientComposerInstaller.PACKAGE_DIR_RELATIVE)
        val leftovers = dir.walkTopDown().filter { it.isFile && it.name.endsWith(".mca-tmp") }.toList()
        assertTrue("temp files must not survive: $leftovers", leftovers.isEmpty())
    }
}
