package com.muyuchat.core.designsystem.onboarding

import androidx.annotation.StringRes
import java.io.File
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue

/**
 * Resolves first-run guide resource ids to their shipped Chinese text, for tests that run as plain
 * JUnit (these do: they assert on copy and on source shape, never on a composed tree).
 *
 * ## Why parse the XML instead of calling `Context.getString`
 *
 * None of the guide's tests carry Robolectric, and adding it just to read a string would turn a
 * millisecond source check into an Android-runtime test. Reading `values/strings_onboarding.xml`
 * directly is also *stronger* for what these tests are for: it proves the text a user actually
 * receives is present, non-blank and not padded with whitespace, which an id alone cannot.
 *
 * The table is built once per test class load; the file is small and constant for a test run.
 */
internal object McaOnboardingStrings {

    /** Chinese text for [id], or a failure if the resource is missing from the shipped file set. */
    fun text(@StringRes id: Int): String {
        val name = names()[id] ?: error("resource id 0x${Integer.toHexString(id)} is not in strings_onboarding.xml")
        return table()[name] ?: error("string resource '$name' has no <string> entry")
    }

    /** Asserts an enum carried a real resource, not the sentinel `0`. */
    fun assertResolved(@StringRes id: Int, what: String) {
        assertNotEquals("$what has no string resource; the page would render nothing", 0, id)
    }

    /** Every `@StringRes` declared by the guide's enums must exist in the shipped XML. */
    fun assertAllDeclared(ids: List<Int>, what: String) {
        ids.forEach { id ->
            assertResolved(id, what)
            assertTrue("$what references a resource absent from strings_onboarding.xml", names().containsKey(id))
        }
    }

    private fun table(): Map<String, String> = parse().second

    private fun names(): Map<Int, String> = parse().first

    /**
     * Reads both the id→name map and the name→text map from the generated `R` class and the XML.
     *
     * `R.string` fields are read reflectively because the generated class is the only authority on
     * which ids exist for this build; hard-coding integers here would drift silently.
     */
    private fun parse(): Pair<Map<Int, String>, Map<String, String>> {
        cached?.let { return it }
        val rClass = Class.forName("com.muyuchat.core.designsystem.R\$string")
        val fields = rClass.fields.filter { it.name.startsWith("onboarding_") }
        val ids = fields.associate { it.getInt(null) to it.name }

        val xml = repoFile("core/designsystem/src/main/res/values/strings_onboarding.xml").readText()
        val texts = Regex("<string name=\"([^\"]+)\">([^<]*)</string>").findAll(xml)
            .associate { match ->
                // XML entities are restored so a test comparing against a literal sees the same text
                // the resource system will hand to the UI.
                match.groupValues[1] to unescape(match.groupValues[2])
            }
        val result = ids to texts
        cached = result
        return result
    }

    private fun unescape(raw: String): String = raw
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")

    private fun repoFile(relative: String): File {
        val file = File(projectRoot(), relative)
        assertTrue("missing resource: $relative", file.isFile)
        return file
    }

    private fun projectRoot(): File {
        var candidate: File? = File("").absoluteFile
        while (candidate != null) {
            if (File(candidate, "core/designsystem").isDirectory &&
                File(candidate, "settings.gradle.kts").isFile
            ) {
                return candidate
            }
            candidate = candidate.parentFile
        }
        error("could not locate the repository root")
    }

    private var cached: Pair<Map<Int, String>, Map<String, String>>? = null
}
