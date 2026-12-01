package com.muyuchat.feature.agent.workspace

import java.io.File
import org.junit.Assert.assertTrue

/**
 * Resource text lookups for the static source contracts in this package.
 *
 * The Agent workspace copy moved out of the Kotlin files into `res/values*` behind
 * `stringResource`, so a guard that still pinned a literal would only prove the test was stale.
 * These helpers keep those guards resource-independent: they read the XML files as text (a local
 * unit test has no Android resource loader) and prove that the key the UI asks for is really
 * declared, in both the default and the English set.
 */
internal object AgentStringResourceSource {

    const val DEFAULT_LOCALE = "values"
    const val ENGLISH_LOCALE = "values-en"

    private const val RES_BASE = "feature/agent-workspace/src/main/res"

    /** `name -> value` for every `<string>` declared in one locale directory. */
    fun strings(locale: String): Map<String, String> {
        val directory = File(projectRoot(), "$RES_BASE/$locale")
        assertTrue("resource directory is missing: $directory", directory.isDirectory)
        val files = directory
            .listFiles { file -> file.isFile && file.name.endsWith(".xml") }
            .orEmpty()
        assertTrue("no string resource files under: $directory", files.isNotEmpty())
        return files
            .toList()
            .sortedBy { it.name }
            .flatMap { file ->
                STRING_ENTRY.findAll(file.readText(Charsets.UTF_8))
                    .map { match -> match.groupValues[NAME] to match.groupValues[VALUE].trim() }
                    .toList()
            }
            .toMap()
    }

    /** The one declared value of [key] in [locale]; fails when the key is absent or blank. */
    fun text(key: String, locale: String = DEFAULT_LOCALE): String {
        val value = strings(locale)[key]
            ?: error("string resource $key is not declared in $RES_BASE/$locale")
        assertTrue("string resource $key is blank in $RES_BASE/$locale", value.isNotBlank())
        return value
    }

    /**
     * The key is declared with real copy in both resource sets. Returns the default (Simplified
     * Chinese) text so the caller can pin the wording that surface has always rendered.
     */
    fun declaredInBothLocales(key: String): String {
        text(key, ENGLISH_LOCALE)
        return text(key, DEFAULT_LOCALE)
    }

    /** Raw XML of one resource file, for "this copy must never promise X" scans. */
    fun rawXml(locale: String, fileName: String): String {
        val file = File(projectRoot(), "$RES_BASE/$locale/$fileName")
        assertTrue("resource file is missing: $file", file.isFile)
        return file.readText(Charsets.UTF_8)
    }

    private fun projectRoot(): File {
        var directory: File? = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        while (directory != null) {
            if (File(directory, "settings.gradle.kts").isFile) return directory
            directory = directory.parentFile
        }
        error("project root not found from ${System.getProperty("user.dir")}")
    }

    private val STRING_ENTRY =
        Regex("""<string\s+name="([^"]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)

    private const val NAME = 1
    private const val VALUE = 2
}
