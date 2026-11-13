package com.muyuchat.core.dsh.runtime.process

import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The shipped asset must be byte-identical to the built package.
 *
 * This is the drift that is easiest to create and hardest to notice: edit `src/plugin.cjs`, forget to rebuild, and
 * the APK ships a stale bundle whose source looks correct. The package lock catches that on the plugin side; this
 * test catches it on the ASSET side, which is the copy the device actually receives.
 *
 * `lib/client.js` in the package and `assets/dsh-seam/mca-client-slot/client.js` are the same file today. If a future
 * step introduces a transform between them, this test is the place that must be updated deliberately - not silently
 * relaxed.
 */
class DshClientSlotAssetTest {

    private fun repoRoot(): File {
        // Gradle runs unit tests with the module directory as the working dir; walk up to the repo root.
        var candidate: File? = File(System.getProperty("user.dir"))
        repeat(4) {
            if (candidate != null && File(candidate, "third_party/mca-dsh").isDirectory) return candidate!!
            candidate = candidate?.parentFile
        }
        throw IllegalStateException("cannot locate the repo root from " + System.getProperty("user.dir"))
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
        return digest.joinToString("") { "%02x".format(it) }
    }

    @Test
    fun `the asset matches the built package byte for byte`() {
        val root = repoRoot()
        val pkg = File(root, "third_party/mca-dsh/packages/mca-dsh-client-slot")
        val asset = File(root, "core/dsh-runtime/src/main/assets/dsh-seam/mca-client-slot")

        val pairs = listOf(
            File(pkg, "lib/client.js") to File(asset, "client.js"),
            File(pkg, "lib/host.mjs") to File(asset, "host.mjs"),
            File(pkg, "package.json") to File(asset, "package.json")
        )
        for ((built, shipped) in pairs) {
            assertTrue("built file missing: $built", built.isFile)
            assertTrue("shipped asset missing: $shipped", shipped.isFile)
            assertEquals(
                "asset has drifted from the built package (re-copy after building): $shipped",
                sha256(built),
                sha256(shipped)
            )
        }
    }

    @Test
    fun `the shipped bundle names the package and uses the loader wrapper`() {
        val asset = File(repoRoot(), "core/dsh-runtime/src/main/assets/dsh-seam/mca-client-slot")
        val bundle = File(asset, "client.js").readText()
        assertTrue("bundle must use the loader wrapper", bundle.contains("__ModuleLoader__.load("))
        assertTrue(
            "bundle must register under the package name",
            bundle.contains("@mca/dsh-client-slot")
        )
    }

    @Test
    fun `the shipped manifest does NOT inject the non-existent slots service`() {
        val manifest = File(
            File(repoRoot(), "core/dsh-runtime/src/main/assets/dsh-seam/mca-client-slot"),
            "package.json"
        ).readText()
        assertTrue("manifest must declare dsh.client", manifest.contains("\"dsh\""))
        // MEASURED (DSH_PARITY 128): official dsh.client.inject values are PACKAGE NAMES; ZERO packages inject
        // "slots" and nothing provides a slots service. Declaring it makes the entry wait forever, so the
        // shipped manifest must NOT contain it. The earlier assertion demanded the opposite and defended the bug.
        assertFalse(
            "the shipped manifest must not inject the non-existent \"slots\" service",
            manifest.contains("\"slots\"")
        )
        assertTrue("platform must be web", manifest.contains("\"web\""))
    }
}
