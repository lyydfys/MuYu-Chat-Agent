package com.muyuchat.feature.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Pins the consolidated message-action menu:
 * - one delete entry only, the full "本轮对话" rollback;
 * - both roles expose "引用回复";
 * - a user message exposes "编辑并重发", disabled with an explanation while generating.
 *
 * i18n 之后这两份界面文件里已经没有中文字面量，文案搬进了
 * `feature/chat/src/main/res/values/` 下的 `strings_chat_*.xml`，
 * 源码只剩 `stringResource(R.string.xxx)`。
 * 若继续匹配源码里的中文，判据会永远为假（测试红），改成匹配 `R.string.` 又只能证明"取过某条资源"，
 * 丢了"取的是哪句话"。所以这里按优先级 1 做**从资源反查**：
 *
 *  1. 扫描本模块 `values/` 下的全部 strings XML，按「资源原文 == 期望中文」反查资源名；
 *  2. 断言界面文件确实引用了其中一份 `R.string.<名字>`（同一句中文可能有多份资源，
 *     例如"引用回复"在助手行、气泡、用户菜单各有一条，允许命中任意一份）；
 *  3. 反向条目（"删除本条"、"用户菜单不得有整轮删除"）同样反查承载资源，
 *     既禁止中文字面量回来，也禁止引用承载该文案的资源。
 *
 * 结果比原判据更强：文案只能在资源里改，加载不出来的语言集、被整体删掉的资源、
 * 或者"界面改指到另一句话"都会在这里红掉，而旧的源码字面量匹配对前两者无感。
 */
class ChatMessageActionMenuContractTest {

    @Test
    fun `assistant menu keeps exactly one delete entry`() {
        val source = source("ChatAssistantActionViews.kt")
        assertTrue(source.contains("onDeleteLastTurn()"))
        assertEquals(
            "only the whole-turn delete may render a delete icon",
            1,
            Regex("McaIcons\\.Delete").findAll(source).count()
        )
        // 唯一保留的那条删除是整轮回滚，且它的文案必须来自资源，而不是留在源码里的中文。
        assertRendersExactly("ChatAssistantActionViews.kt", "删除本轮对话")
        // 单条删除条目必须保持移除：字面量不许回来，也不许引用任何承载该文案的资源。
        assertDoesNotRender("ChatAssistantActionViews.kt", "删除本条")
    }

    @Test
    fun `assistant menu offers quote reply`() {
        val source = source("ChatAssistantActionViews.kt")
        assertRendersExactly("ChatAssistantActionViews.kt", "引用回复")
        assertTrue(source.contains("onQuote()"))
        // 抽完文案后仍须是真实界面实现：菜单项与文本仍在，不是转发壳。
        assertTrue(source.contains("DropdownMenuItem("))
        assertTrue(source.contains("Text("))
    }

    @Test
    fun `user message menu offers edit and quote but no delete`() {
        val source = source("ChatMessageActionMenus.kt")
        assertRendersExactly("ChatMessageActionMenus.kt", "编辑并重发")
        // "生成中不可用" 是"编辑并重发（生成中不可用）"里的解释片段，不是独立资源原文。
        assertRendersPhrase("ChatMessageActionMenus.kt", "生成中不可用")
        assertRendersExactly("ChatMessageActionMenus.kt", "引用回复")
        assertDoesNotRender("ChatMessageActionMenus.kt", "删除本条")
        assertFalse("the user menu must not duplicate the turn delete", source.contains("McaIcons.Delete"))
        // 用户菜单也不许指到整轮删除那条资源上——否则就成了第二个删除入口。
        assertDoesNotRender("ChatMessageActionMenus.kt", "删除本轮对话")
        assertTrue(source.contains("DropdownMenuItem("))
    }

    @Test
    fun `a generating edit entry is disabled and explains why`() {
        val source = source("ChatMessageActionMenus.kt")
        // 生成中分支必须落到 unavailable 这条文案上……
        assertTrue(
            "生成中不可用必须是 !canEdit 分支的独立措辞，而不是和可用态共用一句",
            source.contains("!canEdit -> editResendUnavailableLabel")
        )
        // ……并且这条文案由资源提供，其原文仍是完整的一句解释（不只是"编辑并重发"）。
        val unavailableResource = resourceBoundTo(source, "editResendUnavailableLabel")
        assertEquals(
            "生成中不可用的措辞必须完整保留在资源里",
            "编辑并重发（生成中不可用）",
            zhTextOf(unavailableResource)
        )
        // 只读态也必须有自己的解释文案，不能和生成中共用。
        assertTrue(source.contains("readOnly -> editResendReadOnlyLabel"))
        assertTrue(source.contains("enabled = editEnabled"))
        assertTrue(source.contains("val editEnabled = !readOnly && canEdit"))
    }

    /**
     * 断言 [fileName] 通过资源渲染出与 [expected] **完全相等**的那句话。
     *
     * 常用于"这一项就是这句话"的名词性文案（菜单条目、动作名）。
     */
    private fun assertRendersExactly(fileName: String, expected: String) {
        val candidates = resourceTexts.filterValues { it == expected }.keys
        assertTrue(
            "「$expected」必须有一条资源原文与它完全相等，否则 $fileName 无从渲染这句话。",
            candidates.isNotEmpty()
        )
        val referenced = referencedResourceNames(source(fileName))
        assertTrue(
            "$fileName 必须引用承载「$expected」的资源；候选=$candidates，实际引用=$referenced",
            referenced.any { it in candidates }
        )
    }

    /**
     * 断言 [fileName] 引用了**包含** [phrase] 的资源。
     *
     * 用于"解释为什么点不动"这类片段：整句资源是"编辑并重发（生成中不可用）"，
     * 片段"生成中不可用"是判据里被钉住的部分。
     */
    private fun assertRendersPhrase(fileName: String, phrase: String) {
        val candidates = resourceTexts.filterValues { it.contains(phrase) }.keys
        assertTrue(
            "必须有资源承载「$phrase」，否则 $fileName 无从渲染这句解释。",
            candidates.isNotEmpty()
        )
        val referenced = referencedResourceNames(source(fileName))
        assertTrue(
            "$fileName 必须引用承载「$phrase」的资源；候选=$candidates，实际引用=$referenced",
            referenced.any { it in candidates }
        )
    }

    /**
     * 断言 [fileName] 的代码里既不出现 [forbidden] 字面量，也不引用承载它的资源。
     *
     * i18n 之前只查源码文本就够了；现在文案在资源里，只看源码会让"引用一条重新加回来的资源"
     * 偷偷通过，所以两个方向都查。
     *
     * 字面量只查**代码**：注释可以讨论文案（本文件的 KDoc 就写着「删除本轮对话」来解释
     * 为什么用户菜单里不该有删除），但注释渲染不出任何东西，把它算违规只会逼人删掉说明。
     */
    private fun assertDoesNotRender(fileName: String, forbidden: String) {
        val source = source(fileName)
        assertFalse(
            "$fileName 的代码里不得再出现「$forbidden」字面量（注释里讨论这句文案是允许的）",
            codeOnly(source).contains(forbidden)
        )
        val carriers = resourceTexts.filterValues { it.contains(forbidden) }.keys
        val referenced = referencedResourceNames(source)
        assertTrue(
            "$fileName 不得引用承载「$forbidden」的资源；承载资源=$carriers，实际引用=$referenced",
            referenced.none { it in carriers }
        )
    }

    /**
     * 去掉注释后的源码，保留字符串字面量。
     *
     * 处理行注释与块注释（含 KDoc），并跟踪双引号字符串与反斜杠转义，
     * 所以字符串里的 `//`（URL）和注释里的引号都不会误伤。Kotlin 的三引号原始字符串在
     * 本测试涉及的两个 Compose 文件里没有使用。
     */
    private fun codeOnly(source: String): String {
        val result = StringBuilder(source.length)
        var index = 0
        var inBlockComment = false
        var inString = false
        while (index < source.length) {
            val current = source[index]
            val next = source.getOrNull(index + 1) ?: ' '
            if (inBlockComment) {
                if (current == '*' && next == '/') {
                    inBlockComment = false
                    index += 2
                } else {
                    index += 1
                }
                continue
            }
            if (inString) {
                result.append(current)
                when {
                    current == '\\' && index + 1 < source.length -> {
                        result.append(source[index + 1])
                        index += 2
                    }
                    else -> {
                        if (current == '"') inString = false
                        index += 1
                    }
                }
                continue
            }
            when {
                current == '"' -> {
                    inString = true
                    result.append(current)
                    index += 1
                }
                current == '/' && next == '*' -> {
                    inBlockComment = true
                    index += 2
                }
                current == '/' && next == '/' -> {
                    while (index < source.length && source[index] != '\n') index += 1
                }
                else -> {
                    result.append(current)
                    index += 1
                }
            }
        }
        return result.toString()
    }

    /** 源码里所有 `R.string.<name>` 引用到的名字。 */
    private fun referencedResourceNames(source: String): Set<String> =
        R_STRING_REFERENCE.findAll(source).map { it.groupValues[1] }.toSet()

    /**
     * 某个局部变量直接绑定的资源名，例如
     * `val editResendUnavailableLabel = stringResource(R.string.x)` → `x`。
     */
    private fun resourceBoundTo(source: String, property: String): String {
        val pattern = Regex(
            "val\\s+" + Regex.escape(property) +
                "\\s*=\\s*stringResource\\(\\s*R\\.string\\.([A-Za-z_][A-Za-z0-9_]*)\\s*\\)"
        )
        val match = pattern.find(source)
        assertTrue(
            "$property 必须直接绑定一条 stringResource(...)，实际没有找到：$property",
            match != null
        )
        return checkNotNull(match).groupValues[1]
    }

    /** 默认资源集（简体中文）里某个名字的原文。 */
    private fun zhTextOf(resourceName: String): String =
        resourceTexts[resourceName]
            ?: error("资源 $resourceName 必须存在于 $CHAT_MODULE/src/main/res/values/ 下")

    /** 本模块默认资源集：资源名 → 原文（已去掉首尾空白与常见转义）。 */
    private val resourceTexts: Map<String, String> by lazy {
        val collected = LinkedHashMap<String, String>()
        val files = valuesDir().listFiles { file -> file.isFile && file.extension == "xml" }
            ?.sortedBy { it.name }
            .orEmpty()
        assertTrue("$CHAT_MODULE 的 values/ 下必须至少有一份 strings XML", files.isNotEmpty())
        files.forEach { file ->
            STRING_ENTRY.findAll(file.readText(Charsets.UTF_8)).forEach { match ->
                collected[match.groupValues[1]] = unescape(match.groupValues[2].trim())
            }
        }
        assertTrue("values/ 下必须至少解析出一条 string 资源", collected.isNotEmpty())
        collected
    }

    private fun unescape(value: String): String = value
        .replace("\\n", "\n")
        .replace("\\'", "'")
        .replace("\\\"", "\"")

    private fun source(name: String): String {
        val candidate = moduleFile("src/main/java/com/muyuchat/feature/chat/$name")
        if (!candidate.isFile) error("Unable to locate $name")
        return candidate.readText(Charsets.UTF_8)
    }

    private fun valuesDir(): File {
        val directory = moduleFile("src/main/res/values")
        if (!directory.isDirectory) error("Unable to locate $CHAT_MODULE/src/main/res/values")
        return directory
    }

    /** 从当前工作目录向上找本模块根目录，再定位 [relative]。 */
    private fun moduleFile(relative: String): File {
        var directory: File? = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        while (directory != null) {
            val module = File(directory, CHAT_MODULE)
            if (module.isDirectory) return File(module, relative)
            directory = directory.parentFile
        }
        error("Unable to locate $CHAT_MODULE")
    }

    private companion object {
        const val CHAT_MODULE = "feature/chat"

        /** `<string name="x">原文</string>`；属性只允许出现在 name 之后。 */
        val STRING_ENTRY = Regex("<string\\s+name=\"([^\"]+)\"[^>]*>([^<]*)</string>")

        /** 源码里的 `R.string.<name>` 引用。 */
        val R_STRING_REFERENCE = Regex("\\bR\\.string\\.([A-Za-z_][A-Za-z0-9_]*)")
    }
}
