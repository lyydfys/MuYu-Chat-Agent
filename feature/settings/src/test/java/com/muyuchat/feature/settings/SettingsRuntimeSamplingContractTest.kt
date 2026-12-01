package com.muyuchat.feature.settings

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Source contract for the page-private system-load sampler.
 *
 * This intentionally does not fake lifecycle execution. It pins the production wiring that
 * makes the sampler lifecycle-aware and that keeps its resume path single-owned.
 *
 * i18n note: the copy this contract renders used to be literals in `SettingsRuntimeScreen.kt` and
 * now lives in `src/main/res/values*`. Where a judgement was a literal, the contract now resolves
 * the resource id **by the text it still holds** and then requires the screen to reference that id.
 * That is strictly stronger than pinning the literal: it fails if the wording drifts, and it also
 * fails if the copy is left behind in a resource that nothing renders.
 */
class SettingsRuntimeSamplingContractTest {

    @Test
    fun `runtime sampling is gated to resumed and refreshes before its first delay`() {
        val source = runtimeSource()

        assertTrue(source.contains("val lifecycleOwner = LocalLifecycleOwner.current"))
        assertTrue(source.contains("LaunchedEffect(lifecycleOwner)"))
        assertTrue(source.contains(RESUMED_GATE))
        assertFalse(
            "the unrestricted LaunchedEffect(Unit) sampler must not return",
            source.contains("LaunchedEffect(Unit)")
        )

        val gateIndex = source.indexOf(RESUMED_GATE)
        val loopIndex = source.indexOf("while (true)", gateIndex)
        val readIndex = source.indexOf("reader.read()", loopIndex)
        val delayIndex = source.indexOf("delay(1000L)", readIndex)

        assertTrue("sampling loop must be inside the RESUMED block", loopIndex > gateIndex)
        assertTrue("resume must perform an immediate read", readIndex > loopIndex)
        assertTrue("the poll interval must follow the immediate read", delayIndex > readIndex)
    }

    @Test
    fun `runtime sampling has one owner and one polling loop`() {
        val source = runtimeSource()

        assertEquals(1, occurrences(source, "LaunchedEffect("))
        assertEquals(1, occurrences(source, "SystemLoadReader(context.applicationContext)"))
        assertEquals(1, occurrences(source, "while (true)"))
        assertEquals(1, occurrences(source, "delay(1000L)"))
    }

    @Test
    fun `settings module declares lifecycle sampling dependencies explicitly`() {
        val build = sourceFile(BUILD_PATH)

        assertTrue(build.contains("implementation(libs.androidx.lifecycle.runtime.compose)"))
        assertTrue(build.contains("implementation(libs.androidx.lifecycle.runtime.ktx)"))
    }

    @Test
    fun `runtime load defaults and unavailable presentation remain intact`() {
        val source = runtimeSource()

        assertEquals(1, occurrences(source, "SystemLoadSnapshot()"))

        // The live-load card used to spell the placeholder out five times. The copy is now a
        // resource, so the contract is checked in two steps that together keep the old meaning:
        //   1. the default-locale resource set still holds exactly this sentence, and the screen
        //      references the id that holds it (a resource no source references is dead copy);
        //   2. the resolved value is still rendered at the same five sites — CPU, process CPU,
        //      memory, GPU and NPU — so a dropped fallback cannot hide behind a still-present
        //      resource entry.
        val holders = resourceNamesWithText(UNAVAILABLE_COPY)
        assertTrue(
            "no `res/values` string still holds the \"$UNAVAILABLE_COPY\" placeholder copy; the " +
                "wording changed or the entry was removed",
            holders.isNotEmpty()
        )
        val referenced = holders.filter { name -> source.contains("R.string.$name") }
        assertTrue(
            "the resources holding \"$UNAVAILABLE_COPY\" ($holders) are not referenced from " +
                RUNTIME_SOURCE_PATH.substringAfterLast('/') +
                ", so the placeholder is no longer wired to the live-load card",
            referenced.isNotEmpty()
        )
        assertEquals(
            "the live-load card renders the \"$UNAVAILABLE_COPY\" placeholder at CPU, process " +
                "CPU, memory, GPU and NPU",
            5,
            referenced.maxOf { name -> renderedCopySites(source, name) }
        )
        // A default-locale entry with no `values-en` counterpart falls back silently and shows
        // Chinese to an English user; the i18n migration owes both sets.
        val englishNames = resourceEntries(ENGLISH_RES_DIR).map { it.name }.toSet()
        referenced.forEach { name ->
            assertTrue(
                "values-en must define \"$name\" too, otherwise an English user sees " +
                    "\"$UNAVAILABLE_COPY\"",
                name in englishNames
            )
        }
    }

    private fun runtimeSource(): String = sourceFile(RUNTIME_SOURCE_PATH)

    private fun occurrences(source: String, value: String): Int =
        Regex(Regex.escape(value)).findAll(source).count()

    private fun identifierOccurrences(source: String, identifier: String): Int =
        Regex("(?<![A-Za-z0-9_])" + Regex.escape(identifier) + "(?![A-Za-z0-9_])")
            .findAll(source)
            .count()

    /**
     * How many places [source] renders the copy held by [resourceName].
     *
     * Both post-i18n wiring styles count: reading `stringResource(...)` at each render site, and
     * resolving the resource once into a local `val` that the render sites reuse (the live-load card
     * does the latter). Counting both keeps the literal-era meaning of the number — "sites that show
     * this copy" — instead of collapsing to "one `stringResource` call".
     */
    private fun renderedCopySites(source: String, resourceName: String): Int {
        val reference = "R.string.$resourceName"
        val references = occurrences(source, reference)
        if (references == 0) return 0
        val holder = Regex(
            "\\bval\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*(?::\\s*String\\s*)?=\\s*stringResource\\(\\s*" +
                Regex.escape(reference) + "\\s*\\)"
        ).find(source)?.groupValues?.get(1) ?: return references
        // The declaration itself is not a render site.
        return identifierOccurrences(source, holder) - 1
    }

    /** One `<string name="…">value</string>` entry of a resource file. */
    private class ResourceEntry(val name: String, val text: String)

    /**
     * Every string entry of the `res/<localeDir>` folder, in file order.
     *
     * The module is read from disk on purpose: these contracts must fail on the source tree, not on
     * what a previous build happened to merge.
     */
    private fun resourceEntries(localeDir: String): List<ResourceEntry> {
        val directory = File(projectRoot(), "$RES_DIR/$localeDir")
        val files = directory.listFiles { file -> file.isFile && file.name.endsWith(".xml") }
            ?: error("missing resource directory ${directory.absolutePath}")
        val element = Regex(
            "<string\\s+name=\"([^\"]+)\"[^>]*>(.*?)</string>",
            setOf(RegexOption.DOT_MATCHES_ALL)
        )
        return files.sortedBy { it.name }.flatMap { file ->
            element.findAll(file.readText()).map { match ->
                ResourceEntry(match.groupValues[1], unescapeResourceText(match.groupValues[2]).trim())
            }.toList()
        }
    }

    /**
     * Resource names whose default-locale text is exactly [text].
     *
     * Looked up by value, never by id prefix: i18n ids carry page prefixes (`sett_`, `chat_`,
     * `app_`…) that a contract must not depend on, and the same sentence can legitimately be declared
     * once per page, so every holder counts.
     */
    private fun resourceNamesWithText(text: String): List<String> =
        resourceEntries(CHINESE_RES_DIR).filter { it.text == text }.map { it.name }.distinct().sorted()

    private fun unescapeResourceText(raw: String): String = raw
        .replace("\\'", "'")
        .replace("\\\"", "\"")
        .replace("\\n", "\n")
        .replace("\\t", "\t")
        .replace("\\\\", "\\")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")

    private fun sourceFile(relativePath: String): String = File(projectRoot(), relativePath).readText()

    private fun projectRoot(): File {
        var directory: File? = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        while (directory != null) {
            if (File(directory, "settings.gradle.kts").isFile) return directory
            directory = directory.parentFile
        }
        error("Unable to locate the project root from ${System.getProperty("user.dir")}")
    }

    private companion object {
        const val BUILD_PATH = "feature/settings/build.gradle.kts"
        const val RUNTIME_SOURCE_PATH =
            "feature/settings/src/main/java/com/muyuchat/feature/settings/SettingsRuntimeScreen.kt"
        const val RESUMED_GATE =
            "lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED)"
        const val RES_DIR = "feature/settings/src/main/res"
        const val CHINESE_RES_DIR = "values"
        const val ENGLISH_RES_DIR = "values-en"

        /** Placeholder copy of the live-load card, pinned as text and resolved to its id at test time. */
        const val UNAVAILABLE_COPY = "不可用"
    }
}
