package com.muyuchat.mca.agent.screen

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 屏幕工具**面向模型的文本**必须保持英文（不得本地化）。
 *
 * ## 为什么这是一条硬规则
 *
 * `AndroidAgentScreenPort` 产出的 `Observed(text)` 会进入工具结果、成为模型的输入。
 * 这类文本一旦随界面语言变化，会造成两个问题：
 *
 * 1. **不可复现**：同一动作在不同语言环境下给模型的提示不同，出问题无法按日志复现；
 * 2. **token 预算漂移**：本项目的工具结果有 16 KiB 上限，中英文的字节数差异会改变截断位置。
 *
 * 这与本项目既有的边界一致：会被持久化或喂给模型的文本**不做本地化**
 * （参见 `AgentStopHandoffWriter` / `ChatHistorySeed` 的同类约定）。
 *
 * ## 这条测试对应一次真实的自伤
 *
 * 2026-11-13 Round 55 我给 OCR 兜底写了一句中文说明
 * `"（以上文字来自截图 OCR：无障碍树没有可读文本）"`，而该文件其余模型面向文本
 * （`"the screenshot did not complete"`、`"The accessibility tree is not readable, …"`）
 * 全是英文。那条中文会让模型收到混合语言的结果。
 */
class AgentScreenPortPayloadLanguageTest {

    @Test
    fun `model-facing text in the screen port stays English`() {
        val source = source(PORT)

        // 允许中文只出现在注释与 KDoc 里——本仓库大量注释是中文，那是给人看的。
        val codeLines = source.lines()
            .filterNot { line ->
                val t = line.trim()
                t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")
            }
        val offending = codeLines.filter { line ->
            // 排除字符串之外的中文（理论上不该有，但注释已先被过滤）
            Regex("\"[^\"]*[\\u4e00-\\u9fff][^\"]*\"").containsMatchIn(line)
        }

        assertTrue(
            "model-facing strings must not contain CJK, found:\n" +
                offending.joinToString("\n") { "  " + it.trim() },
            offending.isEmpty()
        )
    }

    @Test
    fun `the OCR fallback note is present and English`() {
        val source = source(PORT)
        assertTrue(
            "the OCR fallback must tell the model where the text came from",
            source.contains("these lines come from screenshot OCR")
        )
        assertFalse(
            "the note must not be localized",
            source.contains("以上文字来自截图")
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
        const val PORT = "app/src/main/java/com/muyuchat/mca/agent/tools/AndroidAgentScreenPort.kt"
    }
}
