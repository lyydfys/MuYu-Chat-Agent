package com.muyuchat.mca.dsh.overlay

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wiring contract for the top streaming strip.
 *
 * Layout and timing rules are covered by [DshOverlayStripLogicTest]; these cases pin that the optional
 * window is actually created/removed by the existing overlay service, that the strip owns a pending
 * approval before the ball, and that the strip persistence uses its own `dsh_overlay_strip` document.
 *
 * User-visible Chinese copy is pinned through the resource set instead of through source literals:
 * after the i18n pass the panel renders with `stringResource(R.string.…)`, so every expected sentence
 * is reverse-looked-up among the module's default `res/values` XML files (`text == expected`) and the
 * source must reference that `<string>` by id. That is stricter than the previous "the literal appears
 * in the source" anchor — the copy must exist as a resource *and* be consumed through it — while still
 * accepting any resource name that carries the same sentence, because one sentence may be defined once
 * per surface.
 */
class DshOverlayStripWiringTest {

    @Test
    fun `the service owns a second window that follows the strip switch`() {
        val service = source("app/src/main/java/com/muyuchat/mca/dsh/overlay/DshOverlayService.kt")

        assertTrue(service.contains("DshOverlayStripUiState()"))
        assertTrue(service.contains("fun applyStripSettings(next: DshOverlayStripSettings)"))
        assertTrue(service.contains("private fun syncStripWindow()"))
        assertTrue(service.contains("DshOverlayStripContent("))
        assertTrue(service.contains("private fun removeStripWindow()"))
        assertTrue(service.contains("DshOverlayStripLogic.FADE_VISIBLE_MILLIS"))
        assertTrue(service.contains("onTap = { returnToDsh() }"))
    }

    @Test
    fun `the strip wins the approval card and hands it back when switched off`() {
        val service = source("app/src/main/java/com/muyuchat/mca/dsh/overlay/DshOverlayService.kt")
        val host = source("app/src/main/java/com/muyuchat/mca/dsh/overlay/DshOverlayHost.kt")

        assertTrue(service.contains("stripApprovalQueue.present(request.id)"))
        assertTrue(service.contains("stripUi.approval = card"))
        assertTrue(service.contains("ui.approval = null"))
        assertTrue(service.contains("private fun moveApprovalToCurrentOwner()"))
        assertTrue(service.contains("if (stripSettings.enabled)"))
        assertTrue(service.contains("private fun decideStripApproval"))
        assertTrue(host.contains("DshOverlayStripStore(appContext)"))
        assertTrue(host.contains("strip = stripStore.loadSettings().toStripUi()"))
        assertTrue(host.contains("override fun setStripEnabled(enabled: Boolean)"))
        assertTrue(host.contains("DshOverlayService.instance?.applyStripSettings(next)"))
    }

    @Test
    fun `the strip document and the in-app settings surface use the strip key prefix`() {
        val store = source("app/src/main/java/com/muyuchat/mca/dsh/overlay/DshOverlayStripStore.kt")
        assertTrue(store.contains("\"dsh_overlay_strip\""))

        val panel = source(
            "feature/dsh-workspace/src/main/java/com/muyuchat/feature/dsh/workspace/ui/DshOverlayPanel.kt"
        )
        assertUsesResourceText(panel, DSH_WORKSPACE, "顶部流式悬浮条")
        assertTrue(panel.contains("DshOverlayStripSurfaceUi"))
        assertUsesResourceText(panel, DSH_WORKSPACE, "不透明度")
        assertUsesResourceText(panel, DSH_WORKSPACE, "避开状态栏")

        val port = source(
            "feature/dsh-workspace/src/main/java/com/muyuchat/feature/dsh/workspace/ui/DshOverlayUiPort.kt"
        )
        assertTrue(port.contains("val strip: DshOverlayStripUi"))
        assertTrue(port.contains("fun setStripEnabled(enabled: Boolean): String? = null"))
        assertTrue(port.contains("fun saveStripSettings(strip: DshOverlayStripUi): String? = null"))

        val window = source("app/src/main/java/com/muyuchat/mca/dsh/overlay/DshOverlayStripWindow.kt")
        assertFalse(window.contains("WebView("))
        assertTrue(window.contains("StripProgressBar"))
    }

    /**
     * Asserts that [source] renders [text] through a string resource of [module]'s default
     * (`values/`) resource set.
     *
     * All `<string>` entries whose text equals [text] are collected first, then the source must
     * reference at least one of them as `R.string.<name>`. Keeping the sentence as a literal in the
     * composable fails just like deleting the copy, so this is strictly stronger than the previous
     * literal anchor.
     */
    private fun assertUsesResourceText(source: String, module: String, text: String) {
        val names = stringResourceNames(module, text)
        assertTrue(
            "no string resource under $module/src/main/res/values carries the text \"$text\"",
            names.isNotEmpty(),
        )
        assertTrue(
            "$module source must reference one of $names as R.string.<name> for \"$text\", " +
                "but references none",
            names.any { source.contains("R.string.$it") },
        )
    }

    /** Names of the `<string>` entries in [module]'s default `values` XML whose text equals [text]. */
    private fun stringResourceNames(module: String, text: String): List<String> {
        val dir = valuesDir(module)
        val xmlFiles = dir.listFiles { file -> file.isFile && file.extension.equals("xml", true) }
            ?.sortedBy { it.name }
        assertTrue("no string resource XML under ${dir.path}", !xmlFiles.isNullOrEmpty())
        return xmlFiles.orEmpty().flatMap { file ->
            val body = file.readText().replace(XML_COMMENT, "")
            STRING_ENTRY.findAll(body).mapNotNull { entry ->
                val name = NAME_ATTRIBUTE.find(entry.groupValues[1])?.groupValues?.get(1)
                if (name != null && entry.groupValues[2].trim() == text) name else null
            }.toList()
        }
    }

    /**
     * First `module/src/main/res/values` found while walking up from the test working directory.
     * Same lookup shape as [source], so both helpers read the same checkout.
     */
    private fun valuesDir(module: String): File {
        var root: File? = File(System.getProperty("user.dir")).absoluteFile
        while (root != null) {
            val candidate = File(root, "$module/src/main/res/values")
            if (candidate.isDirectory) return candidate
            root = root.parentFile
        }
        error("module values dir not found: $module from ${System.getProperty("user.dir")}")
    }

    private fun source(relative: String): String {
        var root: File? = File(System.getProperty("user.dir")).absoluteFile
        while (root != null) {
            val candidate = File(root, relative)
            if (candidate.isFile) return candidate.readText()
            root = root.parentFile
        }
        error("source not found: $relative from ${System.getProperty("user.dir")}")
    }

    private companion object {
        const val DSH_WORKSPACE = "feature/dsh-workspace"

        /** `<string …>text</string>`: group 1 = attributes, group 2 = raw text. */
        val STRING_ENTRY = Regex(
            "<string\\b([^>]*)>(.*?)</string>",
            setOf(RegexOption.DOT_MATCHES_ALL),
        )

        /** `name="…"` inside a string tag, so attribute order (`translatable`, `formatted`) is free. */
        val NAME_ATTRIBUTE = Regex("\\bname\\s*=\\s*\"([A-Za-z0-9_.]+)\"")

        /** Commented-out entries are not resources and must not satisfy the lookup. */
        val XML_COMMENT = Regex("<!--.*?-->", setOf(RegexOption.DOT_MATCHES_ALL))
    }
}
