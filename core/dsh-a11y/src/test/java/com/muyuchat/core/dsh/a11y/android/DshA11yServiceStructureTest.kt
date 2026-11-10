package com.muyuchat.core.dsh.a11y.android

import android.accessibilityservice.AccessibilityService
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Structural assertions only.
 *
 * The unit-test Android runtime returns default values for framework methods, so a test that
 * "invokes" the service or a node/gesture stub would prove nothing. This test only checks the two
 * things that can be verified without a device: the class is a real `AccessibilityService` subclass
 * and it overrides the lifecycle callbacks the controller depends on. All behaviour lives in the
 * pure policy package, where it is tested with real assertions.
 */
class DshA11yServiceStructureTest {

    @Test
    fun serviceIsAnAccessibilityService() {
        assertTrue(
            "DshA11yService must extend the platform AccessibilityService",
            AccessibilityService::class.java.isAssignableFrom(DshA11yService::class.java)
        )
    }

    @Test
    fun serviceOverridesTheLifecycleCallbacksTheControllerNeeds() {
        val methods = DshA11yService::class.java.declaredMethods.map { it.name }.toSet()
        assertTrue("onServiceConnected", methods.contains("onServiceConnected"))
        assertTrue("onAccessibilityEvent", methods.contains("onAccessibilityEvent"))
        assertTrue("onInterrupt", methods.contains("onInterrupt"))
        assertTrue("onUnbind", methods.contains("onUnbind"))
        assertTrue("onConfigurationChanged", methods.contains("onConfigurationChanged"))
    }

    @Test
    fun controllerSequencesRotationsThroughTheSameEngineEntryPoint() {
        val methods = DshA11yController::class.java.declaredMethods.map { it.name }.toSet()
        assertTrue("execute is the A11yEngine entry point", methods.contains("execute"))
        // Internal Kotlin members may be name-mangled by the compiler; match either form.
        assertTrue(
            "onConfigurationChanged must invalidate held coordinates",
            methods.any { it == "onConfigurationChanged" || it.startsWith("onConfigurationChanged$") }
        )
    }

    /**
     * The capsule must survive a rebind.
     *
     * Android unbinds and rebinds an accessibility service routinely (configuration change, memory
     * pressure, MIUI power policy). A capsule that is only ever created on `show()` therefore
     * disappears mid-run while the agent is still working — the "I cannot see what it is doing"
     * state the overlay exists to prevent. The fix keeps the last content and replays it on
     * `attach`, so these assertions pin both halves of that contract.
     */
    @Test
    fun theAgentOverlayIsRestoredAfterTheServiceRebinds() {
        val methods = DshA11yController::class.java.declaredMethods.map { it.name }.toSet()
        assertTrue(
            "attach must replay the remembered capsule content",
            methods.any { it == "attach" || it.startsWith("attach$") }
        )

        val source = controllerSource()
        assertTrue(
            "could not read DshA11yController.kt from the repo; check user.dir=" +
                System.getProperty("user.dir"),
            source.isNotEmpty()
        )
        assertTrue(
            "attach must re-show the overlay from remembered content",
            source.contains("overlayContent?.let")
        )
        assertTrue(
            "show must remember the content for the next rebind",
            source.contains("overlayContent = OverlayContent(")
        )
        assertTrue(
            "hide must forget it so a stopped run does not come back after a rebind",
            source.contains("overlayContent = null")
        )
    }

    /** The controller source, read from the repository rather than reflected. */
    private fun controllerSource(): String {
        val relative =
            "core/dsh-a11y/src/main/java/com/muyuchat/core/dsh/a11y/android/DshA11yController.kt"
        // Walk up from the working directory until the repo root is found: Gradle runs unit tests
        // from the module directory, and guessing a single `../` prefix made this return "" here,
        // which turned "source not found" into a false negative rather than a clear failure.
        var dir: java.io.File? = java.io.File(System.getProperty("user.dir") ?: ".")
        var guard = 0
        while (dir != null && guard < 8) {
            val candidate = java.io.File(dir, relative)
            if (candidate.isFile) return candidate.readText()
            dir = dir.parentFile
            guard += 1
        }
        return ""
    }
}
