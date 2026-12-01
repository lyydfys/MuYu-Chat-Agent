package com.muyuchat.feature.agent.workspace

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 英文计数文案必须区分单复数。
 *
 * ## 为什么需要这条
 *
 * 中文没有复数变化，所以 `%1$d 轮` 在中文下永远正确。但英文若只写一支 `%1$d rounds`，
 * 数量为 1 时会显示 **"1 rounds"**——这种错误在中文环境测试里永远发现不了。
 *
 * 2026-11-13 Round 128 的扫描发现本项目**完全没有用 plurals**，全部计数文案都是固定单形式。
 * 这条测试钉住 Agent 侧的计数已改为 `plurals`，且英文 `one` 分支不含复数后缀。
 *
 * ## 为什么不在 JVM 单测里直接调 `pluralStringResource`
 *
 * 它是 `@Composable`。资源文本本身可以静态检查，而"数量 1 选哪一支"由 Android 框架保证。
 */
class AgentPluralFormsTest {

    @Test
    fun `agent count copy uses plurals instead of fixed plural strings`() {
        val en = source(EN_LABELS)
        listOf(
            "agent_run_stats_rounds_p",
            "agent_run_stats_steps_p",
            "agent_memory_items_count_p",
            "agent_tool_pkg_count_p",
            "agent_tool_pkg_resource_count_p"
        ).forEach { name ->
            assertTrue(
                "\"$name\" must exist as a plural resource",
                en.contains("<plurals name=\"$name\">")
            )
        }
    }

    @Test
    fun `the english singular branch does not carry a plural suffix`() {
        val en = source(EN_LABELS)
        val oneItems = Regex("<item quantity=\"one\">([^<]*)</item>")
            .findAll(en)
            .map { it.groupValues[1] }
            .toList()
        assertTrue("the file must declare at least one 'one' branch", oneItems.isNotEmpty())

        // 单数分支的最后一个单词不得以 "s" 结尾（"1 rounds" 这种错误就是这样产生的）。
        val pluralWords = setOf("rounds", "steps", "memories", "packages", "resources")
        oneItems.forEach { text ->
            val lastWord = text.trim().trimEnd('.').substringAfterLast(' ').lowercase()
            assertFalse(
                "a singular branch must not read like a plural: \"$text\"",
                lastWord in pluralWords
            )
        }
    }

    @Test
    fun `chinese keeps a single other branch`() {
        val zh = source(ZH_LABELS)
        // 中文无复数变化：只需要 other。
        assertTrue(zh.contains("<plurals name=\"agent_run_stats_rounds_p\">"))
        assertFalse(
            "Chinese does not need a 'one' branch for counts",
            Regex("<plurals name=\"agent_run_stats_rounds_p\">(?s).*?<item quantity=\"one\">")
                .containsMatchIn(zh)
        )
    }

    private fun source(relativePath: String): String =
        File(projectRoot(), relativePath).readText(Charsets.UTF_8)

    private fun projectRoot(): File {
        var directory: File? = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        while (directory != null) {
            if (File(directory, "settings.gradle.kts").isFile) return directory
            directory = directory.parentFile
        }
        error("project root not found from ${System.getProperty("user.dir")}")
    }

    private companion object {
        const val EN_LABELS =
            "feature/agent-workspace/src/main/res/values-en/strings_agentw_agent_labels.xml"
        const val ZH_LABELS =
            "feature/agent-workspace/src/main/res/values/strings_agentw_agent_labels.xml"
    }
}
