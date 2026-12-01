package com.muyuchat.feature.chat

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 聊天主界面文案的语言集契约。
 *
 * 与引导页、设置页同一套两道闸门，用在第三个、也是最常被看到的界面上：
 *
 *  1. **两个资源文件名字必须一一对应。** Android 在缺条目时静默回退到默认资源，所以英文集
 *     漏一条会编译通过、界面看着基本正常，只有比对两个文件才能抓到。
 *  2. **代码里不许再留中文字面量。** 只有资源文件还不够——留一个硬编码就是留一处永远翻不了的字。
 *
 * 第二条只扫本切片动过的三个文件，不扫整个 feature:chat：这个模块还有 1,600 多条未抽取的文案，
 * 假装全模块都没问题会让这条闸门永远红着，反而失去意义。随着切片推进，扫描面应当跟着扩大。
 */
public class ChatMainSurfaceI18nContractTest {

    private val zh = repoFile("feature/chat/src/main/res/values/strings_chat_main.xml")
    private val en = repoFile("feature/chat/src/main/res/values-en/strings_chat_main.xml")

    /** 本次切片已资源化的三个文件。 */
    private val extractedSources = listOf(
        "ChatScreen.kt",
        "ChatMessageListSection.kt",
        "ChatComposerStatusViews.kt",
        "ChatComposerActionMenuViews.kt"
    ).map { repoFile("feature/chat/src/main/java/com/muyuchat/feature/chat/$it") }

    @Test
    public fun `两种语言的名字一一对应`() {
        val zhNames = names(zh)
        val enNames = names(en)
        assertEquals(
            "values-en 必须与 values 定义完全相同的名字；漏一条会让英文用户看到中文，而构建不报错",
            zhNames,
            enNames
        )
        assertTrue("聊天主界面至少应有一条文案", zhNames.isNotEmpty())
    }

    @Test
    public fun `占位符集合与类型一致`() {
        assertEquals(
            "占位符必须两侧一致，否则 getString 只在某一种语言运行时抛异常",
            placeholders(zh),
            placeholders(en)
        )
    }

    @Test
    public fun `译文不得与中文原文相同`() {
        // 逐字相同说明英文集是复制过来没翻的，而上面的名字一致性检查仍然会通过。
        val zhTexts = texts(zh)
        val enTexts = texts(en)
        val identical = zhTexts.keys.filter { zhTexts[it] == enTexts[it] }
        assertTrue("英文集不得有与中文逐字相同的条目：$identical", identical.isEmpty())
    }

    @Test
    public fun `英文集不得残留中文`() {
        val cjk = Regex("[\u4e00-\u9fff]")
        val leftovers = texts(en).filterValues { cjk.containsMatchIn(it) }
        assertTrue("英文集里不应还有中文字符：$leftovers", leftovers.isEmpty())
    }

    @Test
    public fun `本次切片的文件内不得残留中文字面量`() {
        val offenders = mutableListOf<String>()
        extractedSources.forEach { file ->
            val allLines = file.readLines()
            allLines.forEachIndexed { index, line ->
                val code = line.trim()
                // 注释可以讨论中文文案；只有代码里的字面量算违规。
                if (code.startsWith("*") || code.startsWith("//") || code.startsWith("/*")) {
                    return@forEachIndexed
                }
                // i18n-exempt 标记允许中文关键词：那是判据本身（例如"这条消息是否含错误词"），
                // 不是界面文案。豁免写在紧邻上方的注释块里，向上连续扫描到非注释行为止——
                // 只看一行会漏掉多行说明的写法，而按文件整体放行又会让真问题溜过去。
                if (hasI18nExemption(allLines, index)) return@forEachIndexed
                LITERAL.findAll(line).forEach { match ->
                    offenders += "${file.name}:${index + 1}  \"${match.groupValues[1]}\""
                }
            }
        }
        assertTrue(
            "这些文件必须从资源读文案，不能留中文字面量。命中：\n" + offenders.joinToString("\n"),
            offenders.isEmpty()
        )
    }

    @Test
    public fun `错误态必须可以由调用方显式指定`() {
        // composerStatusIsError 靠中文关键词匹配，英文界面下必然返回 false，错误不会标红。
        // 本切片没有在 ViewModel 层加结构化标志（那是更大的改造），但必须留下显式通道，
        // 并且把缺陷写在注释里——否则下一个改英文界面的人会以为已经修好了。
        val statusFile = repoFile(
            "feature/chat/src/main/java/com/muyuchat/feature/chat/ChatComposerStatusViews.kt"
        )
        val source = statusFile.readText()
        assertTrue(
            "ComposerStatusMessage 必须接受显式 isError 参数",
            source.contains("isError: Boolean? = null")
        )
        assertTrue(
            "显式传入时必须优先于关键词兜底",
            source.contains("val isError = isError ?: composerStatusIsError(message)")
        )
        assertTrue(
            "必须把「中文关键词判断在英文下失效」这个缺陷写在代码里",
            source.contains("已知缺陷")
        )
    }


    /**
     * 该行是否被紧邻上方的 `// i18n-exempt:` 注释块豁免。
     *
     * 向上连续扫描注释行；遇到代码行即停止，所以豁免的作用域是"紧邻的一小段"，不是整个文件。
     */
    private fun hasI18nExemption(lines: List<String>, index: Int): Boolean {
        var cursor = index - 1
        while (cursor >= 0) {
            val candidate = lines[cursor].trim()
            if (!candidate.startsWith("//")) return false
            if (candidate.startsWith("// i18n-exempt")) return true
            cursor -= 1
        }
        return false
    }

    private fun names(file: File): List<String> =
        Regex("<string name=\"([^\"]+)\">").findAll(file.readText())
            .map { it.groupValues[1] }
            .sorted()
            .toList()

    private fun texts(file: File): Map<String, String> =
        Regex("<string name=\"([^\"]+)\">([^<]*)</string>").findAll(file.readText())
            .associate { it.groupValues[1] to it.groupValues[2] }

    private fun placeholders(file: File): Map<String, Set<String>> =
        texts(file).mapValues { (_, value) ->
            Regex("%\\d+\\$[sd]").findAll(value).map { it.value }.toSet()
        }

    private fun repoFile(relative: String): File {
        val file = File(projectRoot(), relative)
        assertTrue("缺少文件：$relative", file.isFile)
        return file
    }

    private fun projectRoot(): File {
        var candidate: File? = File("").absoluteFile
        while (candidate != null) {
            if (File(candidate, "settings.gradle.kts").isFile &&
                File(candidate, "feature/chat").isDirectory
            ) {
                return candidate
            }
            candidate = candidate.parentFile
        }
        error("无法定位仓库根目录")
    }

    private companion object {
        /** 单行、含 CJK 的引号字面量。 */
        val LITERAL = Regex("\"([^\"\\\\\n]*[\u4e00-\u9fff][^\"\\\\\n]*)\"")
    }

    @Test
    public fun `联网检索标签必须读结构化信号而不是中文子串`() {
        // 这里原来断言「四处中文判据必须带 i18n-exempt 标记」，用来固化已知缺陷。
        // 缺陷现在已真正修复：provider 是否为公开自检源改用 Boolean 信号，
        // 触发模式改用 ChatWebSearchTriggerMode 枚举。继续要求「必须有标记」会让修好的代码变红，
        // 所以断言改成检查修复本身 —— 这比原来更强：它证明判据已经和文案脱钩。
        val menuFile = repoFile(
            "feature/chat/src/main/java/com/muyuchat/feature/chat/ChatComposerActionMenuViews.kt"
        )
        val source = menuFile.readText()

        assertTrue(
            "provider 是否为公开自检源必须由结构化布尔信号表达",
            source.contains("webSearchIsPublicCheckSource")
        )
        assertTrue(
            "触发模式必须由 ChatWebSearchTriggerMode 枚举表达",
            source.contains("ChatWebSearchTriggerMode")
        )
        listOf("协议自检源", "智能", "始终").forEach { chinese ->
            assertFalse(
                "判断分支不得再依赖中文显示名「$chinese」的子串匹配",
                source.contains("contains(\"$chinese\")")
            )
        }
        assertEquals(
            "本文件不应再有 i18n-exempt 标记 —— 缺陷已修复，标记必须消失",
            0,
            source.lines().count { it.trim().startsWith("// i18n-exempt") }
        )
    }
}
