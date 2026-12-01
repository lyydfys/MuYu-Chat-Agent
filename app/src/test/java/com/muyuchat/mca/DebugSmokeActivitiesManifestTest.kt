package com.muyuchat.mca

import java.io.File
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The device-smoke harnesses (`tools/device/run-qnn-chat-smoke.ps1`,
 * `run-qairt-vlm-smoke.ps1`, `run-mnn-chat-smoke.ps1`, `run-litertlm-chat-smoke.ps1`) launch
 * these components by explicit name from the app under test. A debug APK is only usable by them
 * when the debug manifest declares the activity, so this contract pins the declaration instead of
 * leaving it to memory.
 */
class DebugSmokeActivitiesManifestTest {
    private fun debugManifest(): String {
        val manifest = sequenceOf(
            File("app/src/debug/AndroidManifest.xml"),
            File("src/debug/AndroidManifest.xml")
        ).firstOrNull(File::isFile)
        assertNotNull("Unable to locate app/src/debug/AndroidManifest.xml", manifest)
        return requireNotNull(manifest).readText()
    }

    private fun declaration(manifest: String, activity: String): String? = Regex(
        "<activity[^>]*android:name=\\\"${Regex.escape(activity)}\\\"[^>]*/>",
        setOf(RegexOption.DOT_MATCHES_ALL)
    ).find(manifest)?.value

    private fun requireDeclaration(activity: String, message: String): String =
        requireNotNull(declaration(debugManifest(), activity)) { message }

    @Test
    fun localChatSmokeActivityIsStartableByExplicitComponent() {
        val declaration = requireDeclaration(
            ".debug.LocalChatSmokeActivity",
            "LocalChatSmokeActivity must be declared in the debug manifest for the smoke harness"
        )
        assertTrue(declaration.contains("android:exported=\"true\""))
    }

    @Test
    fun qairtDryRunSmokeActivityRunsInTheSmokeProcess() {
        val declaration = requireDeclaration(
            ".debug.QairtDryRunSmokeActivity",
            "QairtDryRunSmokeActivity must be declared in the debug manifest"
        )
        assertTrue(declaration.contains("android:exported=\"true\""))
        assertTrue(
            "The QAIRT dry-run activity must not share the UI process",
            declaration.contains("android:process=\":qairt_smoke\"")
        )
    }

    @Test
    fun qairtDryRunWorkerSmokeActivityIsStartable() {
        val declaration = requireDeclaration(
            ".debug.QairtDryRunWorkerSmokeActivity",
            "QairtDryRunWorkerSmokeActivity must be declared in the debug manifest"
        )
        assertTrue(declaration.contains("android:exported=\"true\""))
    }

    @Test
    fun smokeActivitiesStayOutOfTheProductManifest() {
        val product = sequenceOf(
            File("app/src/main/AndroidManifest.xml"),
            File("src/main/AndroidManifest.xml")
        ).firstOrNull(File::isFile) ?: return
        val text = product.readText()
        assertTrue(
            "Smoke activities must never ship in the product manifest",
            !text.contains("debug.LocalChatSmokeActivity")
        )
        assertTrue(!text.contains("debug.QairtDryRunSmokeActivity"))
        assertTrue(!text.contains("debug.QairtDryRunWorkerSmokeActivity"))
    }
}
