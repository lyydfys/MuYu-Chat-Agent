package com.muyuchat.core.designsystem.onboarding

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Language-set contract for the first-run guide.
 *
 * Two independent guards, because translation and extraction fail in two different ways:
 *
 *  1. **The two resource files must agree.** A name added to Chinese but not to English ships a
 *     screen that is half-translated for an English user, and nothing in the build catches it: Android
 *     silently falls back to the default resource, so the app compiles and looks *almost* right. This
 *     test compares names, placeholder sets and placeholder types.
 *
 *  2. **The guide's Kotlin must not carry its own copy.** A new page written with a Chinese literal
 *     bypasses both resource files and is invisible to translators. This test scans the package for
 *     CJK literals and fails, with the offending string, so the extraction cannot regress.
 *
 * The scan is deliberately limited to this package: the rest of the design system still holds literals,
 * and pretending otherwise would make the guard fail for work it does not cover yet.
 */
public class McaOnboardingI18nContractTest {

    private val zh = repoFile("core/designsystem/src/main/res/values/strings_onboarding.xml")
    private val en = repoFile("core/designsystem/src/main/res/values-en/strings_onboarding.xml")
    private val packageDir = repoDir("core/designsystem/src/main/java/com/muyuchat/core/designsystem/onboarding")

    @Test
    public fun `两种语言的名字一一对应`() {
        val zhNames = names(zh)
        val enNames = names(en)
        assertEquals(
            "values-en must define exactly the names values defines; a missing name renders Chinese " +
                "to an English user, and an extra name is dead weight no translator can find",
            zhNames,
            enNames
        )
        assertTrue("the guide must define at least one string", zhNames.isNotEmpty())
    }

    @Test
    public fun `占位符集合与类型一致`() {
        val zhPlaceholders = placeholders(zh)
        val enPlaceholders = placeholders(en)
        assertEquals(
            "placeholder tokens must match between languages, otherwise getString() throws at render " +
                "time for one locale only",
            zhPlaceholders,
            enPlaceholders
        )
    }

    @Test
    public fun `引导包内不得残留中文字面量`() {
        val offenders = mutableListOf<String>()
        packageDir.listFiles { file -> file.extension == "kt" }
            ?.sortedBy { it.name }
            ?.forEach { file ->
                file.readLines().forEachIndexed { index, line ->
                    val code = line.trim()
                    // Comments and test files may discuss Chinese prose; only literals in code count.
                    if (code.startsWith("*") || code.startsWith("//") || code.startsWith("/*")) return@forEachIndexed
                    LITERAL.findAll(line).forEach { match ->
                        offenders += "${file.name}:${index + 1}  \"${match.groupValues[1]}\""
                    }
                }
            }
        assertTrue(
            "the guide must read its copy from resources, not from Kotlin literals. Offending lines:\n" +
                offenders.joinToString("\n"),
            offenders.isEmpty()
        )
    }

    private fun names(file: File): List<String> =
        Regex("<string name=\"([^\"]+)\">").findAll(file.readText())
            .map { it.groupValues[1] }
            .sorted()
            .toList()

    /** `%1$s` / `%1$d`, captured whole so a `$s` used where `$d` is needed also fails. */
    private fun placeholders(file: File): Map<String, Set<String>> =
        Regex("<string name=\"([^\"]+)\">([^<]*)</string>").findAll(file.readText())
            .associate { match ->
                match.groupValues[1] to Regex("%\\d+\\$[sd]").findAll(match.groupValues[2])
                    .map { it.value }
                    .toSet()
            }

    private fun repoFile(relative: String): File {
        val file = File(projectRoot(), relative)
        assertTrue("missing resource: $relative", file.isFile)
        return file
    }

    private fun repoDir(relative: String): File {
        val dir = File(projectRoot(), relative)
        assertTrue("missing package dir: $relative", dir.isDirectory)
        return dir
    }

    /**
     * Walks up from the test working directory until the repository root is found.
     *
     * Gradle runs module tests with the module as the working directory, while an IDE may run them
     * from the repository root; resolving against the anchor file keeps both working.
     */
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

    private companion object {
        /** One quoted literal containing any CJK character, single line only. */
        val LITERAL = Regex("\"([^\"\\\\\n]*[\u4e00-\u9fff][^\"\\\\\n]*)\"")
    }
}
