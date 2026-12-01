package com.muyuchat.feature.chat

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 富文本块的接线回归：安全解析器必须真的用于助手消息，且默认关闭时既有 Markdown 路径不变。
 *
 * 仅源码锚点（Compose 无法在纯 JVM 组合）；解析规则本身由 [RichBlockSanitizerTest] 覆盖。
 *
 * i18n 资源化之后，界面文案不再以内联中文出现在源码里，而是存在于
 * 模块 `src/main/res/values` 下的 XML 资源里，源码只保留 `R.string.<name>` 引用。涉及文案的判据
 * 因此改为「按文本反查资源名字 + 要求源码引用其中任意一份」：既钉住文案仍是那句中文，
 * 又证明它确实被接线到该组件，比原先只匹配字面量更强。
 */
class RichBlockWiringContractTest {

    @Test
    fun `rich blocks are gated by the state flag and default to off`() {
        val state = source("ChatScreenHeadTypes.kt")
        assertTrue(state.contains("val richBlocksEnabled: Boolean = false"))
        val list = source("ChatMessageListSection.kt")
        assertTrue(list.contains("richBlocksEnabled = state.richBlocksEnabled"))
        val bubble = source("ChatMessageBubbleScreens.kt")
        assertTrue(bubble.contains("richBlocksEnabled = richBlocksEnabled"))
    }

    @Test
    fun `assistant rich path runs sanitizer and renders only the safe block model`() {
        val blocks = source("ChatBubbleMessageBlocks.kt")
        assertTrue(blocks.contains("sanitizeRichBlocks(message.content)"))
        assertTrue(blocks.contains("richBlocksActive && richResult != null && richResult.detected"))
        assertTrue(blocks.contains("RichBlockView("))
        assertCopyWiredThroughStringResource(
            src = blocks,
            srcName = "ChatBubbleMessageBlocks.kt",
            expectedText = "该消息只包含不可显示的 HTML 内容",
        )
        // 关闭或空结果时仍走原 Markdown / 角色卡路径。
        assertTrue(blocks.contains("else if (visibleHtmlPreview != null)"))
        assertTrue(blocks.contains("PagedAssistantRichText("))
    }

    @Test
    fun `the rich view never hosts a webview or executes html`() {
        val view = source("RichBlockView.kt")
        assertFalse(view.contains("WebView("))
        assertFalse(view.contains("android.webkit"))
        assertFalse(view.contains("jsoup"))
        assertTrue(view.contains("RichBlock.Section"))
        assertTrue(view.contains("RichBlock.Table"))
        // 未知块的提示语是句子模板（期望中文 + 位置占位符），因此用「前缀 + 仅占位符/标点」反查。
        assertCopyWiredThroughStringResource(
            src = view,
            srcName = "RichBlockView.kt",
            expectedText = "未识别块",
            match = ResourceTextMatch.PREFIX,
        )
    }

    /**
     * 资源文本的匹配方式。
     *
     * - [EXACT]：纯文案，资源文本必须与期望中文完全相等。
     * - [PREFIX]：句子模板，资源文本以期望中文开头，其后只允许位置占位符与标点
     *   （例如 `未识别块 · %1$s`）。期望中文之后若再出现任何中文字面量即判定文案被改写，
     *   因此不会因为放宽「完全相等」而漏掉改写。
     */
    private enum class ResourceTextMatch(val relation: String) {
        EXACT("文本等于"),
        PREFIX("文本以该句子开头且其后只有占位符/标点"),
    }

    /**
     * 断言 [src] 通过 `R.string.<name>` 引用了期望中文所在的 string 资源。
     *
     * 同一句中文可能在不同页面各有一份资源（名字前缀各不相同），因此按文本反查后只要
     * 引用其中任意一份即通过；但「资源文本仍是那句中文」和「源码确实引用它」两个条件
     * 都必须成立，避免文案被改写或引用被删除而测试静默通过。
     */
    private fun assertCopyWiredThroughStringResource(
        src: String,
        srcName: String,
        expectedText: String,
        match: ResourceTextMatch = ResourceTextMatch.EXACT,
    ) {
        val resourceNames = resourceNamesWithText(expectedText, match)
        assertTrue(
            "res/values/*.xml 中找不到${match.relation}「$expectedText」的 string 资源" +
                " (cwd=${File(".").canonicalPath})",
            resourceNames.isNotEmpty(),
        )
        val referenced = resourceNames.filter { name -> src.contains("R.string.$name") }
        assertTrue(
            "$srcName 未通过 R.string 引用文案「$expectedText」的任一资源；" +
                "候选资源=$resourceNames",
            referenced.isNotEmpty(),
        )
    }

    /** 扫描模块默认资源集目录 `src/main/res/values` 下的 XML，返回按 [match] 命中 [expectedText] 的资源名。 */
    private fun resourceNamesWithText(
        expectedText: String,
        match: ResourceTextMatch = ResourceTextMatch.EXACT,
    ): List<String> {
        val valueDirs = listOf(
            File("src/main/res/values"),
            File("feature/chat/src/main/res/values"),
        ).filter { it.isDirectory }
        check(valueDirs.isNotEmpty()) {
            "res/values not found (cwd=${File(".").canonicalPath})"
        }
        val stringEntry = Regex(
            """<string\s+name="([^"]+)"[^>]*>(.*?)</string>""",
            setOf(RegexOption.DOT_MATCHES_ALL),
        )
        return valueDirs
            .flatMap { dir ->
                dir.listFiles()
                    ?.filter { file -> file.isFile && file.extension == "xml" }
                    .orEmpty()
            }
            .sortedBy { file -> file.name }
            .flatMap { file ->
                stringEntry.findAll(file.readText())
                    .filter { entry ->
                        resourceTextMatches(
                            decoded = decodeStringResourceText(entry.groupValues[2]),
                            expectedText = expectedText,
                            match = match,
                        )
                    }
                    .map { entry -> entry.groupValues[1] }
                    .toList()
            }
            .distinct()
            .sorted()
    }

    /** 判断解码后的资源文本是否命中期望中文；[ResourceTextMatch.PREFIX] 仍禁止期望中文之后出现新的中文。 */
    private fun resourceTextMatches(
        decoded: String,
        expectedText: String,
        match: ResourceTextMatch,
    ): Boolean = when (match) {
        ResourceTextMatch.EXACT -> decoded == expectedText
        ResourceTextMatch.PREFIX -> decoded.startsWith(expectedText) &&
            decoded.removePrefix(expectedText).none { char -> char in '\u4e00'..'\u9fff' }
    }

    /**
     * 还原默认资源集 XML 中 `<string>` 的文本到运行时字符串：去掉注释与首尾空白，
     * 处理 XML 实体和 Android 的 `\n`、`\t`、`\'` 等反斜杠转义。
     */
    private fun decodeStringResourceText(raw: String): String {
        val withoutComments = raw.replace(Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL), "")
        val unescapedXml = withoutComments
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&amp;", "&")
        val decoded = StringBuilder(unescapedXml.length)
        var index = 0
        while (index < unescapedXml.length) {
            val current = unescapedXml[index]
            if (current == '\\' && index + 1 < unescapedXml.length) {
                when (val next = unescapedXml[index + 1]) {
                    'n' -> decoded.append('\n')
                    't' -> decoded.append('\t')
                    else -> decoded.append(next)
                }
                index += 2
            } else {
                decoded.append(current)
                index += 1
            }
        }
        return decoded.toString().trim()
    }

    private fun source(name: String): String {
        val candidates = listOf(
            File("src/main/java/com/muyuchat/feature/chat/$name"),
            File("feature/chat/src/main/java/com/muyuchat/feature/chat/$name"),
        )
        val file = candidates.firstOrNull { it.isFile }
        checkNotNull(file) { "source not found: $name (cwd=${File(".").canonicalPath})" }
        return file.readText()
    }
}
