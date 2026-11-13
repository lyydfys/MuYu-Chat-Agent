package com.muyuchat.core.dsh.runtime.process

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Behaviour of the tool-package installer.
 *
 * What these assert, and why each one matters:
 *
 *  - the tree lands exactly at the path the loader resolves (`profiles/web/node_modules/<specifier>`), because a package
 *    written anywhere else is simply not found and the overlay row is skipped invisibly
 *  - an unseeded home is refused rather than partially written, because a package without a profile cannot be loaded and
 *    writing it would leave debris behind
 *  - a missing asset is a typed failure naming the file, because a package missing one of its imports fails inside `apply`
 *    where the reason is much harder to read
 *  - no temp file survives, because a `.mca-tmp` left in `node_modules` is a package with a stray file in it
 */
class DshToolPackageInstallerTest {

    private lateinit var home: File

    @Before
    fun setUp() {
        home = Files.createTempDirectory("dsh-tool-pkg").toFile()
    }

    @After
    fun cleanUp() {
        home.deleteRecursively()
    }

    private fun seedProfile(): String {
        File(home, "profiles/web").mkdirs()
        File(File(home, "profiles/web"), "cordis.yml").writeText("[]\n")
        return "[]\n"
    }

    private fun assets(vararg entries: Pair<String, String>): (String) -> ByteArray? {
        val map = entries.toMap()
        return { path -> map[path]?.toByteArray(Charsets.UTF_8) }
    }

    @Test
    fun itWritesTheTreeAtThePathTheLoaderResolves() {
        seedProfile()
        val installer = DshToolPackageInstaller(home)

        val state = installer.install(
            specifier = "@mca/dsh-tool-a11y",
            files = listOf("package.json", "lib/index.js"),
            readAsset = assets(
                "package.json" to """{"name":"@mca/dsh-tool-a11y"}"""",
                "lib/index.js" to "export const name = 'mca-tool-a11y';"
            )
        )

        assertTrue("expected Active, was $state", state is DshToolPackageInstaller.State.Active)
        state as DshToolPackageInstaller.State.Active
        assertEquals("@mca/dsh-tool-a11y", state.packageSpecifier)
        assertEquals(2, state.fileCount)

        val pkg = File(File(home, DshToolPackageInstaller.NODE_MODULES_RELATIVE), "@mca/dsh-tool-a11y")
        assertTrue("the package must exist where the loader looks", pkg.isDirectory)
        assertTrue(File(pkg, "package.json").isFile)
        assertTrue(File(pkg, "lib/index.js").isFile)
        assertTrue(File(pkg, "lib/index.js").readText().contains("mca-tool-a11y"))
        assertEquals("profiles/web/node_modules/@mca/dsh-tool-a11y", state.relativePath)
    }

    @Test
    fun anUnseededHomeIsPendingAndWritesNothing() {
        // "Not seeded" means the home directory itself is absent - not merely that its profile file is missing, which is a
        // different state with a different remedy. Using the fixture directory here would test PROFILE_MISSING instead.
        val absentHome = File(home, "does-not-exist")
        val installer = DshToolPackageInstaller(absentHome)

        val state = installer.install("@mca/dsh-tool-a11y", listOf("package.json"), assets("package.json" to "{}"))

        assertTrue("expected Pending, was $state", state is DshToolPackageInstaller.State.Pending)
        assertEquals(DshToolPackageInstaller.SkipCode.HOME_NOT_SEEDED,
            (state as DshToolPackageInstaller.State.Pending).code)
        assertFalse(
            "no package directory may be created for an unseeded home",
            File(File(absentHome, DshToolPackageInstaller.NODE_MODULES_RELATIVE), "@mca/dsh-tool-a11y").exists()
        )
    }

    @Test
    fun aMissingProfileIsPendingNotAFabricatedInstall() {
        // Home exists but the profile file does not: the loader has no root to resolve from.
        val installer = DshToolPackageInstaller(home)
        val state = installer.install("@mca/dsh-tool-a11y", listOf("package.json"), assets("package.json" to "{}"))

        assertTrue(state is DshToolPackageInstaller.State.Pending)
        assertEquals(DshToolPackageInstaller.SkipCode.PROFILE_MISSING,
            (state as DshToolPackageInstaller.State.Pending).code)
    }

    @Test
    fun aMissingAssetFailsAndNamesTheFile() {
        seedProfile()
        val installer = DshToolPackageInstaller(home)

        val state = installer.install(
            specifier = "@mca/dsh-tool-a11y",
            files = listOf("package.json", "lib/index.js"),
            readAsset = assets("package.json" to "{}") // lib/index.js deliberately absent
        )

        assertTrue(state is DshToolPackageInstaller.State.Failed)
        val failure = state as DshToolPackageInstaller.State.Failed
        assertEquals(DshToolPackageInstaller.FailureCode.ASSET_UNREADABLE, failure.code)
        assertTrue("the reason must name the missing file", failure.detail.contains("lib/index.js"))
    }

    @Test
    fun noTempFileSurvivesAnInstall() {
        seedProfile()
        val installer = DshToolPackageInstaller(home)
        installer.install("@mca/dsh-tool-a11y", listOf("package.json", "lib/index.js"),
            assets("package.json" to "{}", "lib/index.js" to "x"))

        val pkg = File(File(home, DshToolPackageInstaller.NODE_MODULES_RELATIVE), "@mca/dsh-tool-a11y")
        val strays = pkg.walkTopDown().filter { it.isFile && it.name.endsWith(".mca-tmp") }.toList()
        assertTrue("a stray temp file would ship as part of the package: $strays", strays.isEmpty())
    }

    @Test
    fun aSecondInstallIsIdempotent() {
        seedProfile()
        val installer = DshToolPackageInstaller(home)
        val read = assets("package.json" to """{"name":"@mca/dsh-tool-a11y"}""", "lib/index.js" to "x")

        installer.install("@mca/dsh-tool-a11y", listOf("package.json", "lib/index.js"), read)
        val second = installer.install("@mca/dsh-tool-a11y", listOf("package.json", "lib/index.js"), read)

        assertTrue("re-install must stay Active, was $second", second is DshToolPackageInstaller.State.Active)
        val pkg = File(File(home, DshToolPackageInstaller.NODE_MODULES_RELATIVE), "@mca/dsh-tool-a11y")
        assertEquals(2, pkg.walkTopDown().count { it.isFile })
    }

    @Test
    fun anEmptyFileListIsRefused() {
        seedProfile()
        val installer = DshToolPackageInstaller(home)
        val state = installer.install("@mca/dsh-tool-a11y", emptyList(), { null })
        assertTrue(state is DshToolPackageInstaller.State.Pending)
        assertEquals(DshToolPackageInstaller.SkipCode.NOTHING_TO_INSTALL,
            (state as DshToolPackageInstaller.State.Pending).code)
    }
}
