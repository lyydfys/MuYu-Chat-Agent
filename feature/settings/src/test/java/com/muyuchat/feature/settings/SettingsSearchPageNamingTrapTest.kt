package com.muyuchat.feature.settings

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the two similarly named settings surfaces against being merged, gutted or dropped together.
 *
 * `SettingsSearchScreen.kt` is the 联网检索 *provider configuration* page (SearxNG / Brave / Tavily
 * keys, trigger mode, diagnostics). `SettingsSearchPage.kt` is the settings *search* page (the query
 * field plus grouped hits). The names differ by one word and mean opposite things; the IA document
 * calls this out as a known trap, and review has already mis-read them once.
 *
 * **Why this is not covered by the other two tests.** Both existing guards are blind to the failure
 * that matters most here:
 * - The golden compares string *sets*. Folding [SEARCH_PAGE]'s copy into [SEARCH_SCREEN] keeps the
 *   union identical, so `lost`/`added` stay empty and the golden passes.
 * - `SettingsAboutSurfaceCoverageTest` enumerates files that exist. Deleting [SEARCH_PAGE] removes it
 *   from that enumeration instead of failing it.
 *
 * So a merge/rename/delete of either page would leave every test green while the product silently
 * lost a settings surface. The assertions below pin the *structure*: both files exist, both are
 * scanned, both still compose a real surface, and each still owns copy that no other scanned file
 * contributes - which a merge or a forwarding stub cannot satisfy.
 *
 * ## What changed after the i18n extraction
 *
 * The copy no longer sits in Kotlin literals: both pages now render `stringResource(R.string.xxx)`
 * and the Chinese lives in the `res/values` XML files. The previous criterion - "this file declares
 * a Chinese literal" - would now be *vacuously strict*: it fails on the correctly migrated page and
 * passes on a page that kept one stray literal, so it pins the wrong thing. The guard therefore
 * reads the same two inventories the screen really renders, and each criterion below is strictly
 * harder to satisfy than "there is some Chinese literal in this file":
 *
 * 1. **Reverse lookup** - for each expected sentence, find the resource(s) declaring that exact
 *    Chinese text in `res/values`, then require the page's source to reference one of them with
 *    `R.string.<name>`. One sentence may be declared more than once (a copy per page), so owning
 *    *any* of them passes; the page still has to be wired to that specific copy.
 * 2. **Ownership** - each page must hold at least one resource *name* no other scanned file
 *    references, and at least one resource *body* no other scanned file renders. Literal
 *    copy-paste could satisfy the old ownership check; a name-plus-body pair cannot be inherited
 *    by a forwarding stub.
 * 3. **Disjointness** - the two pages must share neither a resource nor a rendered sentence.
 * 4. **Real surface** - migrating all copy out of Kotlin is expected, so the "not a stub" check is
 *    structural instead: the file still declares a `@Composable`, still calls `stringResource`, and
 *    still emits a visible control.
 *
 * Editing copy in only one of them is already caught by the golden, so that case needs no extra
 * assertion here.
 */
class SettingsSearchPageNamingTrapTest {

    @Test
    fun `两个相似文件名的设置页都存在且都在金样扫描面内`() {
        val root = projectRoot()
        val scanned = scannedSources()
        listOf(SEARCH_SCREEN, SEARCH_PAGE).forEach { path ->
            assertTrue(
                "设置页 $path 不存在。SettingsSearchScreen.kt（联网检索配置）与 " +
                    "SettingsSearchPage.kt（设置搜索）是两个语义相反的面，任一被删除/改名都必须是显式决定。",
                File(root, path).isFile
            )
            assertTrue(
                "设置页 $path 不在 SettingsSurfaceGoldenTest.SOURCE_FILES 里，其文案不受金样保护。" +
                    "当前扫描面：$scanned",
                path in scanned
            )
            // 文案全部搬进 res/values 是这次 i18n 改造的预期结果，所以这里不再要求源码里有中文字面量；
            // 但仍然要求它"组合界面"，否则这个文件只是转发壳，页面本体已经搬走了。
            val missing = uiMissing(path)
            assertEquals(
                "设置页 $path 已不是真实的界面文件（缺少 $missing）：它应当仍有 @Composable、按资源取文案、" +
                    "并直接发出可见控件；只剩一个转发调用说明这个页面被改成了壳。",
                emptyList<String>(),
                missing
            )
        }
    }

    @Test
    fun `两个相似文件名的设置页各自仍拥有独有文案`() {
        val chinese = chineseStringResources()
        assertTrue(
            "settings 模块的中文资源基线只扫到 ${chinese.size} 条：文案已经搬进 res/values，" +
                "扫不到资源就等于整个保护面失效，后面的断言会假通过。",
            chinese.size >= MIN_CHINESE_RESOURCES
        )
        val declared = stringResources().map { it.name }.toSet()
        // 一句中文可能有多份资源（不同页面各一份）：两个方向都要保留全部候选，断言只要求"任意一份"。
        val textsByName = chinese.groupBy({ it.name }, { copyKey(it.text) })
        val resourcesByText = chinese.groupBy { copyKey(it.text) }

        val scanned = scannedSources()
        assertTrue(
            "金样扫描面必须同时包含这两张页，否则下面的独有文案判断没有意义。当前扫描面：$scanned",
            SEARCH_SCREEN in scanned && SEARCH_PAGE in scanned
        )
        val refsByFile = scanned.associateWith { referencedResourceNames(it) }
        val textsByFile = refsByFile.mapValues { (_, names) ->
            names.flatMap { textsByName[it].orEmpty() }.toSet()
        }
        assertTrue(
            "扫描面本身应当（仍然）承载中文文案；为空说明资源目录与源码两边都没扫到东西",
            textsByFile.values.flatten().toSet().isNotEmpty()
        )

        listOf(SEARCH_SCREEN to "联网检索配置页", SEARCH_PAGE to "设置搜索页").forEach { (path, role) ->
            val mine = refsByFile.getValue(path)
            assertTrue(
                "$role（$path）引用不到任何中文资源；它应当仍是真实的界面文件而不是转发壳。" +
                    "资源化之后中文只在 res/values 里，所以这一条按 R.string 引用判断，而不是按字面量。",
                textsByFile.getValue(path).isNotEmpty()
            )
            val dangling = mine.filterNot { it in declared }.sorted()
            assertTrue(
                "$role（$path）引用了 res/values 里不存在的资源（死链，界面上会是空文案）：$dangling",
                dangling.isEmpty()
            )

            val others = scanned.filter { it != path }
            val otherNames = others.flatMap { refsByFile.getValue(it) }.toSet()
            val otherTexts = others.flatMap { textsByFile.getValue(it) }.toSet()
            val ownedNames = mine.filterNot { it in otherNames }.sorted()
            val sharedTexts = (textsByFile.getValue(path) intersect otherTexts).sorted()
            val ownedTexts = (textsByFile.getValue(path) - otherTexts).sorted()

            assertTrue(
                "$role（$path）没有任何一条只属于自己的资源：说明它被合并进别的文件、" +
                    "被改成了转发壳，或文案被整体搬走。请恢复独立页面，或在 IA 层面显式决定合并。" +
                    "当前它引用 ${mine.size} 条资源，其中 ${mine.size - ownedNames.size} 条与其它扫描文件共用。",
                ownedNames.isNotEmpty()
            )
            assertTrue(
                "$role（$path）没有任何一条只属于自己的文案：资源名可以各自独立却从同一句中文抄出来，" +
                    "所以资源名之外还要比对资源正文。它与其它扫描文件共用的文案：$sharedTexts",
                ownedTexts.isNotEmpty()
            )
        }

        // 两个面的文案今天完全不重叠：重叠意味着有人把检索页的配置文案写进了搜索页。
        val nameOverlap = refsByFile.getValue(SEARCH_SCREEN)
            .intersect(refsByFile.getValue(SEARCH_PAGE))
        assertEquals(
            "联网检索配置页与设置搜索页不应引用同一份资源；共享资源说明两个面被混在了一起：$nameOverlap",
            emptySet<String>(),
            nameOverlap
        )
        val textOverlap = textsByFile.getValue(SEARCH_SCREEN)
            .intersect(textsByFile.getValue(SEARCH_PAGE))
        assertEquals(
            "联网检索配置页与设置搜索页渲染的中文文案不应重叠；重叠说明两个面被混在了一起：$textOverlap",
            emptySet<String>(),
            textOverlap
        )

        // 反向查表：期望的文案 → res/values 里承载它的资源名 → 页面源码里的 R.string 引用。
        assertEquals(
            "联网检索配置页的核心文案不在扫描面上：$SCREEN_ANCHORS",
            emptyList<String>(),
            missingAnchors(SEARCH_SCREEN, SCREEN_ANCHORS, refsByFile, resourcesByText)
        )
        assertEquals(
            "设置搜索页的核心文案不在扫描面上：$PAGE_ANCHORS",
            emptyList<String>(),
            missingAnchors(SEARCH_PAGE, PAGE_ANCHORS, refsByFile, resourcesByText)
        )
    }

    /**
     * Reverse lookup for [anchors] of [path]: expected Chinese copy → the resource(s) declaring it →
     * an `R.string.<name>` reference in the page. Returns one explanation per anchor that could not
     * be resolved; empty means every anchor is both declared and wired.
     *
     * A sentence may be declared by several resources (one per page that shows it), so referencing
     * *any* of them satisfies the anchor - but unresolved copy is still a failure.
     */
    private fun missingAnchors(
        path: String,
        anchors: List<String>,
        refsByFile: Map<String, Set<String>>,
        resourcesByText: Map<String, List<StringResource>>
    ): List<String> {
        val mine = refsByFile.getValue(path)
        return anchors.mapNotNull { expected ->
            val owners = resourcesByText[copyKey(expected)].orEmpty()
            when {
                owners.isEmpty() ->
                    "「$expected」在 $RESOURCE_VALUES_DIR 里找不到任何资源（文案可能被改写或丢失）"
                owners.none { it.name in mine } ->
                    "「$expected」由 ${owners.map { "${it.name}（${it.file}）" }} 承载，但 $path 一条都没引用"
                else -> null
            }
        }
    }

    /** The paths `SettingsSurfaceGoldenTest` reads, parsed from its own source (single source of truth). */
    private fun scannedSources(): List<String> {
        val source = File(projectRoot(), GOLDEN_TEST_PATH)
        assertTrue("找不到金样测试源文件：$GOLDEN_TEST_PATH", source.isFile)
        return SCANNED_PATH_LITERAL.findAll(source.readText())
            .map { it.groupValues[1] }
            .distinct()
            .sorted()
            .toList()
    }

    /** One `<string>` declaration in the module's Chinese baseline, i.e. one user-visible message. */
    private class StringResource(val file: String, val name: String, val text: String)

    /** Every `<string>` the settings module declares under `src/main/res/values`. */
    private fun stringResources(): List<StringResource> {
        val directory = File(projectRoot(), RESOURCE_VALUES_DIR)
        assertTrue(
            "settings 模块的中文资源基线不存在：$RESOURCE_VALUES_DIR（文案已迁到这里，目录消失等于文案消失）",
            directory.isDirectory
        )
        return directory.listFiles().orEmpty()
            .filter { it.isFile && it.name.endsWith(".xml") }
            .sortedBy { it.name }
            .flatMap { file ->
                XML_STRING.findAll(file.readText()).map { match ->
                    StringResource(file.name, match.groupValues[1], match.groupValues[2])
                }.toList()
            }
    }

    private fun chineseStringResources(): List<StringResource> =
        stringResources().filter { CJK_CHAR.containsMatchIn(it.text) }

    /** Every `R.string.<name>` [path] is wired to; empty when the file is missing. */
    private fun referencedResourceNames(path: String): Set<String> {
        val file = File(projectRoot(), path)
        if (!file.isFile) return emptySet()
        return R_STRING_REF.findAll(file.readText()).map { it.groupValues[1] }.toSet()
    }

    /**
     * What [path] still lacks to be a real compose surface instead of a forwarding stub.
     *
     * Empty for a healthy page; the call sites report the missing pieces by name.
     */
    private fun uiMissing(path: String): List<String> {
        val source = File(projectRoot(), path).readText()
        return UI_MARKERS.filterNot { (marker, _) -> marker.containsMatchIn(source) }
            .map { (_, label) -> label }
    }

    /**
     * Entity-decoded, trimmed form of one resource body, so an XML escape (`&lt;`) never hides a
     * match and a leading/trailing newline in the XML never splits one sentence into two entries.
     */
    private fun copyKey(text: String): String = text
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&amp;", "&")
        .trim()

    private fun projectRoot(): File {
        var directory: File? = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        while (directory != null) {
            if (File(directory, "settings.gradle.kts").isFile) return directory
            directory = directory.parentFile
        }
        error("Unable to locate the project root from ${System.getProperty("user.dir")}")
    }

    private companion object {
        const val SETTINGS_DIR = "feature/settings/src/main/java/com/muyuchat/feature/settings"

        /** 联网检索配置页（provider / trigger / research / diagnostics）。 */
        const val SEARCH_SCREEN = "$SETTINGS_DIR/SettingsSearchScreen.kt"

        /** 设置搜索页（query field + grouped hits）。 */
        const val SEARCH_PAGE = "$SETTINGS_DIR/SettingsSearchPage.kt"

        const val GOLDEN_TEST_PATH =
            "feature/settings/src/test/java/com/muyuchat/feature/settings/SettingsSurfaceGoldenTest.kt"

        /** 中文默认资源目录，与金样同一目录；`values-en/` 由 SettingsSectionI18nContractTest 逐条对齐。 */
        const val RESOURCE_VALUES_DIR = "feature/settings/src/main/res/values"

        /** 与金样同一数量级的下限，用于挡住"目录扫空 → 后面全部假通过"。 */
        const val MIN_CHINESE_RESOURCES = 300

        /** 联网检索配置页的核心文案：页面标题、启用开关、触发方式、研究模式、高级设置。 */
        val SCREEN_ANCHORS = listOf("联网检索", "启用联网检索", "触发方式", "研究模式", "高级设置")

        /** 设置搜索页的核心文案：标题、输入提示、空查询提示、无结果提示、打开动作。 */
        val PAGE_ANCHORS = listOf(
            "搜索设置",
            "输入关键词搜索设置项。",
            "输入关键词，例如 模型、缓存、外观",
            "没有找到匹配的设置项，换个关键词试试。",
            "打开%1\$s"
        )

        /** Body of an Android `<string>` element. `(?:\s+[^>]*)?` keeps `<string .../>` from swallowing. */
        val XML_STRING = Regex(
            "<string\\s+name=\"([^\"]+)\"(?:\\s+[^>]*)?>(.*?)</string>",
            setOf(RegexOption.DOT_MATCHES_ALL)
        )

        /** Any CJK character, used to keep untranslated resource entries out of the copy surface. */
        val CJK_CHAR = Regex("[\u4e00-\u9fff]")

        /** `R.string.some_name` -- a settings source wired to a resource. */
        val R_STRING_REF = Regex("R\\.string\\.([A-Za-z0-9_]+)")

        val SCANNED_PATH_LITERAL = Regex("\"($SETTINGS_DIR/[^\"]*\\.kt)\"")

        /**
         * 结构锚点：资源化把一个页面的文案全部搬走之后，仍然必须留在文件里的 Compose 组成。
         */
        val UI_MARKERS = listOf(
            Regex("@Composable") to "@Composable",
            Regex("stringResource\\s*\\(") to "stringResource(...)",
            Regex("\\b(?:Text|McaTextField|McaSwitch|McaChip|Icon)\\s*\\(") to "可见控件（Text/输入框/开关…）"
        )
    }
}
