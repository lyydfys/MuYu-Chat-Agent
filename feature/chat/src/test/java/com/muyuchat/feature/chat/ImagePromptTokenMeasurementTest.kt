package com.muyuchat.feature.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ImagePromptTokenMeasurementTest {
    @Test
    fun `exact measurement may publish an overflow offset`() {
        val measurement = ImagePromptTokenMeasurement(
            count = 80,
            maxTokens = 77,
            overflowOffset = 120,
        )

        assertTrue(measurement.exact)
        assertTrue(measurement.overflows)
    }

    @Test
    fun `estimated measurement is explicit and cannot publish an exact offset`() {
        val estimate = ImagePromptTokenMeasurement(
            count = 80,
            maxTokens = 77,
            exact = false,
        )

        assertFalse(estimate.exact)
        assertTrue(estimate.overflows)
        assertThrows(IllegalArgumentException::class.java) {
            ImagePromptTokenMeasurement(
                count = 80,
                maxTokens = 77,
                overflowOffset = 12,
                exact = false,
            )
        }
    }

    @Test
    fun `ui distinguishes estimates and keeps unavailable token state actionable`() {
        // The image workspace moved out of ChatScreen.kt into ImageWorkspaceScreens.kt. The subject
        // of this test is that workspace, so it reads both files rather than one: the assertions
        // below are unchanged, and reading both keeps them meaningful wherever each declaration
        // now lives.
        // P9/S6: 提示栏与 token 测量簇移入 ImagePromptBarScreens.kt（多源拼接随迁）。
        val source = sourceFile(
            "feature/chat/src/main/java/com/muyuchat/feature/chat/ChatScreen.kt",
        ) + sourceFile(
            "feature/chat/src/main/java/com/muyuchat/feature/chat/ImageWorkspaceScreens.kt",
        ) + sourceFile(
            "feature/chat/src/main/java/com/muyuchat/feature/chat/ImagePromptBarScreens.kt",
        )

        // i18n 资源化之后源码里只剩 `R.string.xxx`，原来的「源码里必须出现某句中文」不再成立。
        // 判据没有放宽，只是换了承载位置：下面每条断言都按「文案」反查到 `src/main/res/values/*.xml`
        // 里的 string 资源，再要求源码引用了那一条。于是三件事同时被钉住 —— 文案还是那句、它仍然作为
        // 可翻译资源发布、代码确实用的是它。比只钉源码字面量更强（旧写法在文案搬进资源后照样通过，
        // 却可能根本没人引用）。
        assertSourceReferencesResourceText(
            source = source,
            text = TOKEN_UNAVAILABLE_COPY,
            subject = "Token 统计不可用的状态行",
        )
        // 原断言是子串判据：这句读屏描述（a11y 分支）必须仍然说明「生成前仍会检查」。
        assertSourceReferencesResourceContainingText(
            source = source,
            fragment = A11Y_UNAVAILABLE_FRAGMENT,
            subject = "Token 统计不可用的读屏描述",
        )
        // 原断言是 Kotlin 模板 `"约 ${measurement.count} / ${measurement.maxTokens} Token"`。
        assertEstimatedLabelRendersCountThenCap(source)
        // 退役文案，正反面都查：源码里不许有，资源里也不许有。
        assertRetiredCopyIsGone(source)
    }

    /**
     * 断言 [source] 引用了「默认（中文）资源文本恰好等于 [text]」的某一份 string 资源。
     *
     * 资源化后写死资源名只能证明名字、钉中文字面量又会永远失败；按文本反查把两者重新绑回去：
     * 这句话必须仍然存在于可翻译资源里，并且源码确实引用了它。同一句中文在不同页面各有一份资源时
     * （例如两个页面都有一句「重新查看新手引导」式的文案），引用其中任意一份都算通过。
     */
    private fun assertSourceReferencesResourceText(source: String, text: String, subject: String) {
        val candidates = defaultLocaleStrings()
            .filter { (_, value) -> value == text }
            .map { (name, _) -> name }
        assertTrue(
            "$subject：feature/chat 的 src/main/res/values/*.xml 里找不到文本为「$text」的 string 资源，" +
                "这句文案已从可翻译资源中消失",
            candidates.isNotEmpty(),
        )
        val referenced = candidates.filter { referencesResource(source, it) }
        assertTrue(
            "$subject：源码没有引用文本为「$text」的资源（候选 $candidates 全部未被引用）",
            referenced.isNotEmpty(),
        )
    }

    /**
     * 与 [assertSourceReferencesResourceText] 同构，只是按子串匹配资源文本。
     *
     * 原来的断言本身就是 `contains("生成前仍会检查模型完整性和提示词语言")`，即整句里只需含这个片段；
     * 保留子串语义、把「片段必须还在文案里」加上「源码必须引用这条资源」两道检查。
     */
    private fun assertSourceReferencesResourceContainingText(
        source: String,
        fragment: String,
        subject: String,
    ) {
        val candidates = defaultLocaleStrings()
            .filter { (_, value) -> value.contains(fragment) }
            .map { (name, _) -> name }
        assertTrue(
            "$subject：feature/chat 的 src/main/res/values/*.xml 里找不到含「$fragment」的 string 资源，" +
                "这段说明已从可翻译资源中消失",
            candidates.isNotEmpty(),
        )
        val referenced = candidates.filter { referencesResource(source, it) }
        assertTrue(
            "$subject：源码没有引用含「$fragment」的资源（候选 $candidates 全部未被引用）",
            referenced.isNotEmpty(),
        )
    }

    /**
     * 估算态标签仍必须是「约 <当前 Token 数> / <模型声明上限> Token」。
     *
     * 资源化之前这里是一条 Kotlin 模板字符串；资源 XML 里同一个句子写成位置占位符
     * （`%1$d` = 当前 Token 数，`%2$d` = 模型声明上限，见该资源文件顶部的说明）。
     * 所以断言拆成两步、合起来与原来的模板判据等价：模板文本必须是那句话，且调用点按
     * (measurement.count, measurement.maxTokens) 的顺序把实参交给它 —— 渲染结果仍是同一句。
     * 只钉模板不查顺序会放过「数和上限对调」，那正是原模板断言能抓到的回归。
     */
    private fun assertEstimatedLabelRendersCountThenCap(source: String) {
        val templateNames = defaultLocaleStrings()
            .filter { (_, value) -> value == ESTIMATED_LABEL_TEMPLATE }
            .map { (name, _) -> name }
        assertTrue(
            "feature/chat 的 src/main/res/values/*.xml 里找不到文本为「$ESTIMATED_LABEL_TEMPLATE」" +
                "的 string 资源，估算态标签已不再渲染「约 X / Y Token」",
            templateNames.isNotEmpty(),
        )
        val rendered = templateNames.filter { name ->
            stringResourceCalls(source, name).any { call ->
                val countAt = call.indexOf("measurement.count")
                val capAt = call.indexOf("measurement.maxTokens")
                countAt >= 0 && capAt > countAt
            }
        }
        assertTrue(
            "源码没有按 (measurement.count, measurement.maxTokens) 的顺序引用模板" +
                "「$ESTIMATED_LABEL_TEMPLATE」（候选 $templateNames），估算态的 Token 数与上限顺序被改了",
            rendered.isNotEmpty(),
        )
    }

    /**
     * 退役文案「可直接生成 · 暂不支持 Token 统计」必须彻底消失。
     *
     * 原来只扫源码。资源化之后，「把旧文案搬进资源再引用」会让只扫源码的否定断言假通过，
     * 所以这里同时扫默认资源与源码 —— 比原断言更强，不是放宽。
     */
    private fun assertRetiredCopyIsGone(source: String) {
        assertFalse(
            "退役文案「$RETIRED_COPY」不得再出现在源码里",
            source.contains(RETIRED_COPY),
        )
        val inResources = defaultLocaleStrings()
            .filter { (_, value) -> value.contains(RETIRED_COPY) }
            .map { (name, _) -> name }
        assertFalse(
            "退役文案「$RETIRED_COPY」不得再出现在可翻译资源里，命中 $inResources",
            inResources.isNotEmpty(),
        )
    }

    /**
     * 取源码里对 `R.string.<name>` 的每一处调用实参文本：从资源引用到本次调用的右括号。
     *
     * stringResource 的实参里没有再套括号（只有 `measurement.count` 这类取值），
     * 所以第一个 `)` 就是该调用的结束位置。
     */
    private fun stringResourceCalls(source: String, name: String): List<String> {
        val marker = "R.string.$name"
        val calls = mutableListOf<String>()
        var cursor = resourceReferenceAt(source, name, 0)
        while (cursor >= 0) {
            val end = source.indexOf(')', cursor)
            calls += if (end < 0) source.substring(cursor) else source.substring(cursor, end)
            cursor = resourceReferenceAt(source, name, cursor + marker.length)
        }
        return calls
    }

    /**
     * 源码是否真的引用了 `R.string.<name>`（而不是名字更长的另一条）。
     *
     * `..._token_estimated` 是 `..._token_estimated_overflow` 的前缀，只用 `contains` 会把
     * 「引用了 overflow 那条」误判成「引用了 estimated 这条」，进而让上面的模板判据假通过。
     * 所以命中之后必须再看紧跟其后的字符不是标识符字符（字母 / 数字 / 下划线）。
     */
    private fun referencesResource(source: String, name: String): Boolean =
        resourceReferenceAt(source, name, 0) >= 0

    /** 从 [from] 起找一处带标识符边界的 `R.string.<name>`，返回其下标，找不到返回 -1。 */
    private fun resourceReferenceAt(source: String, name: String, from: Int): Int {
        val marker = "R.string.$name"
        var cursor = source.indexOf(marker, from)
        while (cursor >= 0) {
            val after = cursor + marker.length
            if (after >= source.length || !isIdentifierPart(source[after])) return cursor
            cursor = source.indexOf(marker, after)
        }
        return -1
    }

    private fun isIdentifierPart(character: Char): Boolean =
        character == '_' || character.isLetterOrDigit()

    /**
     * feature/chat 默认（中文）locale 的全部 `<string>`：资源名 → 文本。
     *
     * 只读 `values/`（默认 locale），因为这里断言的对象是用户实际收到的中文；英文集合由
     * `ChatMainSurfaceI18nContractTest` 一类的语言集契约另行约束。不依赖 `chat_` / `sett_` /
     * `app_` 之类前缀：前缀会随迁移变化，文案不会。文本按用户看到的形态比较（解码 XML 实体与
     * Android 转义、去掉资源换行缩进）。
     */
    private fun defaultLocaleStrings(): List<Pair<String, String>> {
        val valuesDir = repoPath("feature/chat/src/main/res/values")
        val files = valuesDir.listFiles { file -> file.isFile && file.name.endsWith(".xml") }
            ?.sortedBy { it.name }
            .orEmpty()
        assertTrue(
            "找不到 ${valuesDir.path} 下的资源 XML，无法按文案反查资源名",
            files.isNotEmpty(),
        )
        return files.flatMap { file ->
            STRING_TAG.findAll(file.readText())
                .map { match -> match.groupValues[1] to unescapeXmlText(match.groupValues[2]).trim() }
                .toList()
        }
    }

    /** Android 资源文本里的 XML 实体与转义，用于让「文本相等」真的按用户看到的文字比较。 */
    private fun unescapeXmlText(raw: String): String = raw
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("\\'", "'")
        .replace("\\\"", "\"")
        .replace("&amp;", "&")

    private fun sourceFile(relativePath: String): String = repoPath(relativePath).readText()

    private fun repoPath(relativePath: String): File {
        var directory: File? = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        while (directory != null) {
            val candidate = File(directory, relativePath)
            if (candidate.exists()) return candidate
            directory = directory.parentFile
        }
        error("Unable to locate repository path: $relativePath")
    }

    private companion object {
        /** 资源化前断言过的不可用提示整句。 */
        const val TOKEN_UNAVAILABLE_COPY = "Token 统计暂不可用 · 生成前仍会检查模型和提示词"

        /** 读屏描述里说明「生成前仍会检查」的片段（与原断言一样是子串判据）。 */
        const val A11Y_UNAVAILABLE_FRAGMENT = "生成前仍会检查模型完整性和提示词语言"

        /** 估算态标签在资源里的形态：`%1$d` = 当前 Token 数，`%2$d` = 模型声明上限。 */
        const val ESTIMATED_LABEL_TEMPLATE = "约 %1\$d / %2\$d Token"

        /** 已退役的错误文案。 */
        const val RETIRED_COPY = "可直接生成 · 暂不支持 Token 统计"

        val STRING_TAG = Regex("<string name=\"([^\"]+)\">([^<]*)</string>")
    }
}
