package com.muyuchat.feature.settings

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Language-set contract for the settings dashboard's eight cards.
 *
 * The same two guards as the first-run guide, applied to the second surface a user meets:
 *
 *  1. **Both resource files define the same names.** Android falls back to the default resource
 *     silently, so a card whose English title is missing compiles cleanly and shows Chinese to an
 *     English user. Nothing but a comparison of the two files catches that.
 *
 *  2. **The enum carries ids, not prose.** `SettingsSection` must not regain Chinese literals: that
 *     is how the titles stayed untranslatable in the first place, and a literal there is invisible
 *     to any translator.
 */
public class SettingsSectionI18nContractTest {

    private val zh = repoFile("feature/settings/src/main/res/values/strings_settings_sections.xml")
    private val en = repoFile("feature/settings/src/main/res/values-en/strings_settings_sections.xml")
    private val screens = repoFile(
        "feature/settings/src/main/java/com/muyuchat/feature/settings/SettingsScreens.kt"
    )

    @Test
    public fun `两种语言的名字一一对应`() {
        assertEquals(
            "values-en must define exactly the names values defines; a missing name renders Chinese " +
                "to an English user and nothing in the build complains",
            names(zh),
            names(en)
        )
    }

    @Test
    public fun `占位符集合与类型一致`() {
        assertEquals(
            "placeholder tokens must match between languages, otherwise getString() throws for one " +
                "locale only",
            placeholders(zh),
            placeholders(en)
        )
    }

    @Test
    public fun `每个分区声明的标题与摘要资源都已落地`() {
        // Read the ids the enum actually references, then require each to exist in BOTH files.
        // Comparing names against the enum rather than hand-listing them means adding a section
        // cannot pass by accident: a new id with no entry fails here.
        val declared = enumSectionIds()
        val zhNames = names(zh).toSet()
        val enNames = names(en).toSet()
        assertTrue("the enum must declare at least one section id", declared.isNotEmpty())
        declared.forEach { id ->
            assertTrue("缺少 <string name=\"$id\"> 在 values/ 中", id in zhNames)
            assertTrue("缺少 <string name=\"$id\"> 在 values-en/ 中", id in enNames)
        }
        assertEquals("八个分区 × 标题+摘要 = 16 个资源 id", 16, declared.size)
    }

    @Test
    public fun `分区枚举不再持有中文字面量`() {
        val enumBlock = screens.readText()
            .substringAfter("internal enum class SettingsSection(")
            .substringBefore("\n}")
        val offenders = Regex("\"([^\"\\\\\n]*[\\u4e00-\\u9fff][^\"\\\\\n]*)\"")
            .findAll(enumBlock)
            .map { it.groupValues[1] }
            .toList()
        assertTrue(
            "SettingsSection 的枚举体里不得再出现中文字面量，标题必须来自资源。命中：$offenders",
            offenders.isEmpty()
        )
    }

    /** Every `settings_section_*` id the enum body references, in source order. */
    private fun enumSectionIds(): List<String> {
        val enumBlock = screens.readText()
            .substringAfter("internal enum class SettingsSection(")
            .substringBefore("\n}")
        return Regex("R\\.string\\.(settings_section_\\w+)")
            .findAll(enumBlock)
            .map { it.groupValues[1] }
            .toList()
    }

    private fun names(file: File): List<String> =
        Regex("<string name=\"([^\"]+)\">").findAll(file.readText())
            .map { it.groupValues[1] }
            .sorted()
            .toList()

    private fun placeholders(file: File): Map<String, Set<String>> =
        Regex("<string name=\"([^\"]+)\">([^<]*)</string>").findAll(file.readText())
            .associate { match ->
                match.groupValues[1] to
                    Regex("%\\d+\\$[sd]").findAll(match.groupValues[2]).map { it.value }.toSet()
            }

    private fun repoFile(relative: String): File {
        var candidate: File? = File("").absoluteFile
        while (candidate != null) {
            if (File(candidate, "settings.gradle.kts").isFile &&
                File(candidate, "feature/settings").isDirectory
            ) {
                val file = File(candidate, relative)
                assertTrue("missing: $relative", file.isFile)
                return file
            }
            candidate = candidate.parentFile
        }
        error("could not locate the repository root")
    }
}
