package com.muyuchat.feature.settings

import com.muyuchat.feature.settings.search.SettingsSearchEntries
import com.muyuchat.feature.settings.search.SettingsSearchGroupKind
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the settings-search UI wiring without Compose: this module's test source set has only JUnit,
 * so there is no `createComposeRule` and no Robolectric.
 *
 * The contract has two halves. Source-level checks assert the dashboard really renders the search
 * entry above the card grid and reuses the shared design-system controls instead of a home-made
 * field. Logic-level checks call the real filter/grouping functions that the page uses, so an empty
 * query or a grouping change fails here instead of silently rendering 54 rows on a phone.
 */
class SettingsSearchUiContractTest {

    @Test
    fun `搜索入口位于分区网格之前`() {
        val source = readSource(HUB_PATH)
        val searchItem = source.indexOf("item(key = \"search\")")
        val gridItem = source.indexOf("item(key = \"sections-grid\")")
        assertTrue(
            "设置首页里找不到搜索入口：期望有一个 item(key = \"search\")，否则搜索没有任何入口",
            searchItem >= 0
        )
        assertTrue(
            "设置首页里找不到分区网格：期望有一个 item(key = \"sections-grid\")",
            gridItem >= 0
        )
        assertTrue(
            "搜索入口必须渲染在分区网格之前（LazyColumn 的源码顺序就是渲染顺序），" +
                "实际 search=$searchItem grid=$gridItem",
            searchItem < gridItem
        )
        val entryField = source.indexOf("SettingsSearchEntryField(")
        assertTrue(
            "搜索入口没有调用 SettingsSearchEntryField：只留一个同名空 item 不算接入",
            entryField > searchItem && entryField < gridItem
        )
    }

    @Test
    fun `搜索页复用既有输入组件`() {
        val page = readSource(SEARCH_PAGE_PATH)
        assertTrue(
            "搜索页必须复用 design system 的 McaTextField，而不是自造输入控件",
            page.contains("McaTextField(")
        )
        assertTrue(
            "搜索页必须复用 McaIconButton 作为返回操作，而不是自造图标按钮",
            page.contains("McaIconButton(")
        )
        // 去掉共享控件的名字之后再找裸 TextField，避免 "McaTextField(" 被当成自造控件误判。
        val withoutSharedField = page.replace("McaTextField(", "")
        assertFalse(
            "搜索页不得直接使用未包装的 TextField/OutlinedTextField/BasicTextField 控件",
            withoutSharedField.contains("TextField(")
        )
        assertFalse(
            "搜索页不得使用 TextFieldDefaults 自造配色与形状",
            page.contains("TextFieldDefaults")
        )
        assertTrue(
            "输入框必须带 placeholder 文案，否则空输入时用户不知道这一格是干什么的",
            page.contains("placeholder = { Text(")
        )
    }

    @Test
    fun `搜索结果按分组呈现`() {
        // 「模型」同时命中首页卡片的检索词与运行页的行标题，因此必然跨至少两个分组。
        val hits = settingsSearchResults("模型")
        assertTrue("查询「模型」应至少命中一条索引项，实际为空：索引或匹配层坏了", hits.isNotEmpty())
        val groups = settingsSearchGroups(hits)
        assertTrue("命中项没有被分成任何组", groups.isNotEmpty())
        assertEquals(
            "分组后条目总数必须与命中数一致：分组不得丢弃或重复任何条目",
            hits.size,
            groups.sumOf { it.hits.size }
        )
        assertEquals(
            "分组不得改变整体命中顺序：把各组合并回去必须与原始命中序列逐条相同",
            hits.map { it.entry.spotId },
            groups.flatMap { it.hits }.map { it.entry.spotId }
        )
        assertEquals(
            "同一分组名不得出现两次：分组是唯一的，否则渲染出重复标题",
            groups.size,
            groups.map { it.group }.distinct().size
        )
        groups.forEach { group ->
            // 分组标题现在来自资源 id（不再是中文字面量），所以「非空」这条改成「标题资源真实存在」，
            // 并在下面单独用两种语言各断言一次：英文界面不会静默回退成中文。
            assertTrue(
                "分组 ${group.group.name} 没有标题资源 id，结果列表会渲染成空标题",
                group.headingRes != 0
            )
            assertTrue("分组 ${group.group.name} 不能是空组", group.hits.isNotEmpty())
            group.hits.forEach { hit ->
                assertEquals(
                    "条目 ${hit.entry.spotId} 出现在错误的组里",
                    group.group,
                    hit.entry.group
                )
                assertTrue(
            "每条结果都必须有可见标题（字面量或资源 id）",
            if (hit.entry.titleRes != null) hit.entry.titleRes != 0 else hit.entry.title.isNotBlank()
        )
                assertTrue("每条结果都必须能显示所属分区名", hit.entry.section.title != 0)
            }
        }
        assertTrue(
            "「模型」命中应跨至少两个分组（配置中心 + 运行状态），实际分组：${groups.map { it.group }}",
            groups.size >= 2
        )
    }

    @Test
    fun `结果分组标题来自资源且在两种语言中都有译文`() {
        // 分组标题过去是五个中文字面量：英文界面照样显示中文，而且那串文案同时充当分组键。
        // 现在每种分组指向一个 `@StringRes`，判据随之从「源码里有这句中文」升级为三条：
        // 1. headingRes 真的能解析到 res/values 里的资源名（否则列表标题渲染成空）；
        // 2. values-en 声明了同名条目 —— Android 缺条目时会静默回退成中文；
        // 3. 每个分组都有匹配词，否则搜索的 GROUP 层永远不会命中。
        val zh = localizedStrings("values")
        val en = localizedStrings("values-en")
        assertTrue("values/ 里没有解析出任何 string，下面的反查会假通过", zh.isNotEmpty())
        assertTrue("values-en/ 里没有解析出任何 string，下面的对照会假通过", en.isNotEmpty())

        val kinds = SettingsSearchGroupKind.entries
        assertTrue("分组枚举不能为空，否则本用例没有扫描面", kinds.isNotEmpty())
        kinds.forEach { kind ->
            val name = stringResourceName(kind.headingRes)
            assertTrue(
                "分组 ${kind.name} 的 headingRes=${kind.headingRes} 解析不到任何 R.string 名字，标题无法渲染",
                name != null
            )
            val resource = requireNotNull(name)
            assertTrue("分组 ${kind.name} 的标题资源 R.string.$resource 不在 values/ 里", zh.containsKey(resource))
            assertTrue(
                "分组 ${kind.name} 的标题资源 R.string.$resource 没有 values-en 译文：英文界面会回退成中文",
                en.containsKey(resource)
            )
            assertTrue("分组 ${kind.name} 的标题在 values/ 里是空文本", zh.getValue(resource).isNotBlank())
            assertTrue(
                "分组 ${kind.name} 没有匹配词，搜索的 GROUP 层永远是死的",
                kind.matchTerms.isNotEmpty()
            )
        }
        assertEquals(
            "分组的 wireName 必须唯一：它是结果列表的 item key，重复会让两组塌成一条",
            kinds.size,
            kinds.map { it.wireName }.toSet().size
        )
    }

    @Test
    fun `空查询不渲染全部条目`() {
        // 这是有意为之的产品决策：空查询显示提示语，而不是把整个索引一次性铺开。
        assertTrue("索引本身不能为空，否则本用例失去意义", SettingsSearchEntries.isNotEmpty())
        assertTrue(
            "空查询必须返回空集合，否则搜索页会一次性渲染 ${SettingsSearchEntries.size} 条记录",
            settingsSearchResults("").isEmpty()
        )
        assertTrue("纯空格查询必须返回空集合", settingsSearchResults("   ").isEmpty())
        assertTrue("全角空格查询必须返回空集合", settingsSearchResults("\u3000\u3000").isEmpty())
        assertTrue("制表符/换行查询必须返回空集合", settingsSearchResults("\t\n").isEmpty())
        assertTrue(
            "空查询的结果数必须严格小于索引总量",
            settingsSearchResults("").size < SettingsSearchEntries.size
        )
        assertTrue(
            "完全匹配不到的关键词必须返回空集合（无结果状态依赖它）",
            settingsSearchResults("zzz-没有这个设置-zzz").isEmpty()
        )
    }

    @Test
    fun `无查询结果时给出提示文案`() {
        val page = readSource(SEARCH_PAGE_PATH)
        // 两句提示的文案已搬进 res/values。只断言「源码里出现过这行中文」会退化成对着 UI 文件
        // 找字面量（注释里出现也能过），所以改为从资源反查资源名，再断言页面真的取了那条资源、
        // 并且把它交给对应的非列表分支 —— 判据只增不减。
        assertNoticeRendersResource(
            page = page,
            expectedText = "没有找到匹配的设置项，换个关键词试试。",
            branch = "groups.isEmpty() -> SearchNotice(",
            notice = "「无结果」提示"
        )
        assertNoticeRendersResource(
            page = page,
            expectedText = "输入关键词搜索设置项。",
            branch = "query.isBlank() -> SearchNotice(",
            notice = "「空查询」提示"
        )
    }

    @Test
    fun `点结果把整条索引项交给宿主以实现行级定位`() {
        // 第五轮起跳转升级为行级：结果回传整条 entry（section + spotId），宿主先开分区页再请求
        // reveal。分区级跳转仍然存在，但它现在是「该行未接线」时的降级路径，而不是唯一能力。
        val page = readSource(SEARCH_PAGE_PATH)
        assertTrue(
            "结果点击必须回传整条 entry，否则宿主拿不到 spotId、无法行级定位",
            page.contains("onOpenSection(hit.entry)")
        )
        val hub = readSource(HUB_PATH)
        assertTrue(
            "宿主必须把结果分区写入 section 状态，否则点击结果没有反应",
            hub.contains("section = entry.section")
        )
        assertTrue(
            "宿主必须在切换分区前请求 reveal，否则目标页组合时请求已丢失",
            hub.indexOf("reveal.revealTo(entry.spotId)") < hub.indexOf("section = entry.section")
        )
        assertTrue(
            "KDoc 必须如实写明「哪些行只到分区级」的降级边界",
            page.contains("SettingsRevealDegradation")
        )
    }

    @Test
    fun `搜索页是局部状态而不是新分区`() {
        val hub = readSource(HUB_PATH)
        assertTrue(
            "搜索状态必须是页面局部状态（rememberSaveable），不能靠新增分区承载",
            hub.contains("var searchOpen by rememberSaveable")
        )
        assertEquals(
            "搜索不得进入分区枚举：多出一个分区会改变首页卡片数量与冻结顺序",
            8,
            SettingsSection.entries.size
        )
        // 第六轮起分区标题改按用户意图命名（MCA_SETTINGS_IA.md §4），顺序仍是冻结契约：
        // 搜索能力不得插进枚举，也不得让任何一张卡片消失或改名而不更新这里。
        assertEquals(
            "分区的先后顺序与用户意图标题是冻结契约，搜索能力不得插进枚举",
            // The titles are resource ids now, so the frozen contract is the id sequence; the XML
            // names are its stable, readable form and still name the card that moved.
            listOf(
                "settings_section_runtime_title",
                "settings_section_logs_title",
                "settings_section_privacy_title",
                "settings_section_device_title",
                "settings_section_search_title",
                "settings_section_appearance_title",
                "settings_section_experiments_title",
                "settings_section_about_title"
            ),
            SettingsSection.entries.map { sectionName(it.title) }
        )
    }


    /**
     * The XML name of a section resource id, read from the enum's own declarations.
     *
     * `R.string` values are opaque in a plain JUnit run, so the name is recovered by looking up the
     * id's position in the enum body: each entry declares its title then its summary, in order.
     */
    private fun sectionName(id: Int): String {
        val screens = readSource(
            "feature/settings/src/main/java/com/muyuchat/feature/settings/SettingsScreens.kt"
        )
        val names = Regex("R\\.string\\.(settings_section_\\w+)")
            .findAll(
                screens.substringAfter("internal enum class SettingsSection(")
                    .substringBefore("\n}")
            )
            .map { it.groupValues[1] }
            .toList()
        val index = SettingsSection.entries.indexOfFirst { it.title == id || it.summary == id }
        require(index >= 0) { "section id not found on any SettingsSection" }
        val offset = if (SettingsSection.entries[index].title == id) 0 else 1
        return names[index * 2 + offset]
    }

    /**
     * Asserts that [page] renders a hint whose default text is [expectedText] from the module's own
     * resources, through the [branch] of the non-list `when`.
     *
     * This replaces the pre-i18n `page.contains("<chinese literal>")` check and is strictly stronger:
     * 1. the copy must exist as a real `<string>` in `src/main/res/values` with exactly that text;
     * 2. the page must reference that resource (`R.string.<name>`), not re-spell the copy;
     * 3. the branch must render the value resolved from that very resource.
     *
     * One Chinese sentence may be declared more than once (a separate copy per page), so *any*
     * candidate used this way satisfies the assertion.
     */
    private fun assertNoticeRendersResource(
        page: String,
        expectedText: String,
        branch: String,
        notice: String
    ) {
        val candidates = resourceNamesWithText(expectedText)
        assertTrue(
            "$notice：res/values 里找不到文本为「$expectedText」的资源条目，" +
                "说明这条提示既没进资源、也没留在页面里",
            candidates.isNotEmpty()
        )
        assertTrue(
            "$notice 没有被渲染：期望出现在 `$branch` 分支里",
            page.contains(branch)
        )
        val argument = argumentAfter(page, branch)
        assertTrue(
            "$notice：`$branch` 之后找不到配对的实参，页面结构不符合预期",
            argument != null
        )
        val referenced = argument?.let { resourceOfRenderedValue(page, it) }
        assertTrue(
            "$notice：分支实参 `$argument` 解析不到 `stringResource(R.string.<名>)`，" +
                "无法证明这条提示真的来自资源；候选资源：$candidates",
            referenced != null
        )
        assertTrue(
            "$notice：分支渲染的是 `$referenced`，它的默认文本不是「$expectedText」；" +
                "候选资源：$candidates",
            candidates.any { it == referenced }
        )
    }

    /**
     * The source argument passed to the call ending in [call], matched by parenthesis depth so a
     * multi-line or nested argument is read whole instead of guessed from one line.
     */
    private fun argumentAfter(source: String, call: String): String? {
        val start = source.indexOf(call)
        if (start < 0) return null
        var depth = 1
        var index = start + call.length
        val argument = StringBuilder()
        while (index < source.length) {
            val char = source[index]
            if (char == '(') depth++
            if (char == ')') {
                depth--
                if (depth == 0) return argument.toString().trim()
            }
            argument.append(char)
            index++
        }
        return null
    }

    /**
     * Resolves a rendered value back to its resource name: either an inline
     * `stringResource(R.string.x)`, or a local `val hint = stringResource(R.string.x)` binding.
     */
    private fun resourceOfRenderedValue(page: String, argument: String): String? {
        INLINE_STRING_RESOURCE.matchEntire(argument)?.let { return it.groupValues[1] }
        if (!argument.matches(IDENTIFIER)) return null
        return Regex(
            """val\s+${Regex.escape(argument)}\s*=\s*stringResource\(R\.string\.([A-Za-z0-9_]+)\)"""
        ).find(page)?.groupValues?.get(1)
    }

    /**
     * Every `<string>` of the module's default resource set (`src/main/res/values`), name to text.
     *
     * `values-en` is the translated mirror and holds no Chinese, so it is not part of the reverse
     * lookup: the expected text is the Chinese default. The scan asserts non-emptiness so a moved or
     * emptied resource directory fails loudly instead of silently matching nothing.
     */
    private fun defaultStrings(): Map<String, String> = localizedStrings("values")

    /**
     * Every `<string>` of one module resource directory (`values`, `values-en`), name to text.
     *
     * Comments are stripped before scanning so a file header quoting sample markup is not counted as
     * a declaration. Empty results are reported by the callers that need a non-empty surface.
     */
    private fun localizedStrings(directoryName: String): Map<String, String> {
        val directory = File(projectRoot(), "feature/settings/src/main/res/$directoryName")
        assertTrue("找不到资源目录 ${directory.path}，反查资源名会永远失败", directory.isDirectory)
        val files = directory.listFiles()?.filter { it.isFile && it.name.endsWith(".xml") }.orEmpty()
        assertTrue("资源目录 ${directory.path} 里没有任何 xml，测试扫描面不能为空", files.isNotEmpty())
        val strings = LinkedHashMap<String, String>()
        files.sortedBy { it.name }.forEach { file ->
            STRING_ENTRY.findAll(XML_COMMENT.replace(file.readText(), "")).forEach { match ->
                strings[match.groupValues[1]] = unescapeXml(match.groupValues[2].trim())
            }
        }
        assertTrue(
            "资源目录 ${directory.path} 里没有解析出任何 <string>，解析正则或文件结构变了",
            strings.isNotEmpty()
        )
        return strings
    }

    /**
     * The XML name behind one `R.string` id, or null when no declared string owns that id.
     *
     * `R.string` values are opaque in a plain JUnit run, so the id is resolved through the generated
     * class the same way `SettingsSearchMatcherTest` resolves its title ids.
     */
    private fun stringResourceName(id: Int): String? {
        val stringClass = Class.forName("com.muyuchat.feature.settings.R\$string")
        return stringClass.fields.firstOrNull { it.getInt(null) == id }?.name
    }

    /** Names of the default resources whose text is exactly [text]. */
    private fun resourceNamesWithText(text: String): List<String> =
        defaultStrings().filterValues { it == text }.keys.toList()

    /** Turns XML entities back into the characters a user actually reads. */
    private fun unescapeXml(value: String): String =
        value.replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&amp;", "&")

    private fun readSource(relativePath: String): String =
        File(projectRoot(), relativePath).readText()

    private fun projectRoot(): File {
        var directory: File? = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        while (directory != null) {
            if (File(directory, "settings.gradle.kts").isFile) return directory
            directory = directory.parentFile
        }
        error("无法从 ${System.getProperty("user.dir")} 定位项目根目录")
    }

    private companion object {
        const val HUB_PATH =
            "feature/settings/src/main/java/com/muyuchat/feature/settings/SettingsScreens.kt"
        const val SEARCH_PAGE_PATH =
            "feature/settings/src/main/java/com/muyuchat/feature/settings/SettingsSearchPage.kt"

        /** `<string name="…">…</string>`; long values may wrap onto several lines. */
        val STRING_ENTRY =
            Regex("""<string\s+name="([A-Za-z0-9_.]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)

        /** XML comment, stripped before scanning so a header's sample markup is not a resource. */
        val XML_COMMENT = Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL)

        /** A fully inlined `stringResource(R.string.x)` expression. */
        val INLINE_STRING_RESOURCE = Regex("""stringResource\(R\.string\.([A-Za-z0-9_]+)\)""")

        /** A Kotlin local-variable name, used to recognise a resolved-value binding. */
        val IDENTIFIER = Regex("[A-Za-z_][A-Za-z0-9_]*")
    }
}
