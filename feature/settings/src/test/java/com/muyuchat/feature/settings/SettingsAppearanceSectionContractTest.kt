package com.muyuchat.feature.settings

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the settings-appearance wiring without Compose: this module's test source set has only JUnit,
 * so there is no `createComposeRule` and no Robolectric. Everything below either reads the real
 * `SettingsSection` enum (now `internal`, so a same-module test can) or asserts on the source text of
 * the two surfaces that carry the wiring.
 *
 * The enum assertions are deliberately not source-parsed: the enum is the single source of truth for
 * section order, and a text test would keep passing after the enum itself changed meaning.
 */
class SettingsAppearanceSectionContractTest {

    @Test
    fun `外观段出现在设置首页枚举中`() {
        assertTrue(
            "设置首页分区枚举里缺少 APPEARANCE，外观设置将没有任何入口",
            SettingsSection.entries.contains(SettingsSection.APPEARANCE)
        )
    }

    @Test
    fun `外观段位于联网检索之后实验功能之前`() {
        // 这是契约而不是巧合：外观是高频、即时可见的通用设置，应排在运行/日志/隐私/检索这些
        // 「排障与配置」分区之后；实验功能只放仍在打磨的能力，必须留在外观之后。顺序由 enum
        // 声明顺序直接决定（SettingsSectionGrid 遍历 entries），因此改动顺序就是改动产品。
        val order = SettingsSection.entries.map { it.name }
        val appearance = order.indexOf(SettingsSection.APPEARANCE.name)
        assertTrue(
            "外观分区必须排在联网检索之后，实际顺序：$order",
            order.indexOf(SettingsSection.SEARCH.name) < appearance
        )
        assertTrue(
            "外观分区必须排在实验功能之前，实际顺序：$order",
            appearance < order.indexOf(SettingsSection.EXPERIMENTS.name)
        )
        assertTrue("外观分区必须排在关于之前，实际顺序：$order", appearance < order.indexOf(SettingsSection.ABOUT.name))
    }

    @Test
    fun `外观段的标题与摘要非空`() {
        // The copy moved into resources, so "non-blank" and "still says 外观" are asserted on the
        // shipped Chinese text rather than on an enum field. Reading the XML also keeps the
        // assertion honest: a blank or renamed entry fails here exactly as a blank literal used to.
        val sectionTitle = sectionString(SettingsSection.APPEARANCE.title)
        val sectionSummary = sectionString(SettingsSection.APPEARANCE.summary)
        assertTrue("外观分区缺少用户可见标题，卡片会渲染成空白", sectionTitle.isNotBlank())
        assertTrue("外观分区缺少摘要，用户看不到这段设置的作用", sectionSummary.isNotBlank())
        assertEquals(
            "外观分区标题应保持为「外观」，它同时出现在卡片和详情页标题里",
            "外观",
            sectionTitle
        )
    }

    @Test
    fun `每个 Section 都有对应图标`() {
        // `SettingsSection.icon()` 是文件私有函数，纯 JVM 测试无法调用它，所以这里锚定它的映射块：
        // 只截取 icon() 到 hubStatus() 之间的正文，避免「分发 when 里有这一项」造成的误判通过。
        val iconBlock = iconMappingBlock()
        SettingsSection.entries.forEach { section ->
            assertTrue(
                "分区 ${section.name} 在 SettingsSection.icon() 映射里没有分支，卡片会缺少图标",
                iconBlock.contains("SettingsSection.${section.name} ->")
            )
        }
    }

    @Test
    fun `重看引导入口的标签存在于源码`() {
        val aboutSource = readSource(ABOUT_PATH)
        val hubSource = readSource(HUB_PATH)
        // 文案已资源化，源码里只剩 `R.string.xxx`，所以判据从「钉中文字面量」换成「按文本反查资源，
        // 再要求源码引用它」：文案仍必须是这句话，且必须作为资源发布，且确实被引用 —— 三项一起成立
        // 比原来只钉字面量更强。
        assertSourceReferencesText(
            source = aboutSource,
            text = REPLAY_ONBOARDING_LABEL,
            message = "关于页缺少「重新查看新手引导」入口文案"
        )
        // 反过来说，这个入口不允许再留一份裸中文字面量：那样英文 locale 下会重新漏出中文，
        // 等于这次资源化改造在该入口回退了。
        assertFalse(
            "关于页不得重新硬编码「$REPLAY_ONBOARDING_LABEL」字面量，用户可见文案只能来自 stringResource",
            aboutSource.contains("\"$REPLAY_ONBOARDING_LABEL\"")
        )
        assertTrue(
            "「重新查看新手引导」没有接到 onReplayOnboarding 回调，点击将没有任何效果",
            aboutSource.contains("onClick = onReplayOnboarding")
        )
        assertTrue(
            "SettingsHubScreen 没有把 onReplayOnboarding 传给关于页",
            hubSource.contains("onReplayOnboarding = onReplayOnboarding")
        )
        // 这里是硬约束的代码化：UI 只表达意图，重置持久化标志属于 :app 的 OnboardingPreferences。
        assertFalse(
            "关于页不得自行重置新手引导持久化状态；重置应留给 :app 的 OnboardingPreferences.reset()",
            aboutSource.contains("OnboardingPreferences")
        )
    }

    @Test
    fun `SettingsHubScreen 的新增参数有默认值`() {
        // 默认值是接入契约：:app 侧分两步接线期间，既有 60+ 参数的调用点必须继续编译。
        val signature = hubSignature()
        assertTrue(
            "appearanceThemeChoice 缺少默认值，既有调用点会编译失败",
            signature.contains("appearanceThemeChoice: McaAppearanceThemeChoice = McaAppearanceThemeChoice.Default")
        )
        assertTrue(
            "onAppearanceThemeChoiceChange 缺少默认值，既有调用点会编译失败",
            signature.contains("onAppearanceThemeChoiceChange: (McaAppearanceThemeChoice) -> Unit = {}")
        )
        assertTrue(
            "onReplayOnboarding 缺少默认值，既有调用点会编译失败",
            signature.contains("onReplayOnboarding: () -> Unit = {}")
        )
    }

    private fun iconMappingBlock(): String {
        val source = readSource(HUB_PATH)
        val start = source.indexOf(ICON_MAPPING_ANCHOR)
        assertTrue("SettingsScreens.kt 里找不到 SettingsSection.icon() 的映射起点", start >= 0)
        val end = source.indexOf("private fun SettingsSection.hubStatus", start)
        assertTrue("无法确定 SettingsSection.icon() 映射块的结束位置", end > start)
        return source.substring(start, end)
    }

    private fun hubSignature(): String {
        val source = readSource(HUB_PATH)
        val start = source.indexOf("fun SettingsHubScreen(")
        assertTrue("SettingsScreens.kt 里找不到 SettingsHubScreen 的签名", start >= 0)
        val end = source.indexOf("\n) {", start)
        assertTrue("无法确定 SettingsHubScreen 签名的结束位置", end > start)
        return source.substring(start, end)
    }

    /**
     * Resolves a section resource id to its shipped Chinese text.
     *
     * The dashboard copy lives in `strings_settings_sections.xml`, so an assertion about what a card
     * says has to read that file: an id alone proves nothing about the words a user receives. These
     * are plain JUnit tests, so `R.string` is not resolvable here; the name is derived from the
     * enum's declaration order (each entry declares title, then summary) and looked up in the XML.
     */
    private fun sectionString(id: Int): String {
        val screens = readSource(
            "feature/settings/src/main/java/com/muyuchat/feature/settings/SettingsScreens.kt"
        )
        val declared = Regex("R\\.string\\.(settings_section_\\w+)")
            .findAll(
                screens.substringAfter("internal enum class SettingsSection(")
                    .substringBefore("\n}")
            )
            .map { it.groupValues[1] }
            .toList()

        val sectionIndex = SettingsSection.entries.indexOfFirst { it.title == id || it.summary == id }
        require(sectionIndex >= 0) { "section id not found on any SettingsSection" }
        val offset = if (SettingsSection.entries[sectionIndex].title == id) 0 else 1
        val name = declared[sectionIndex * 2 + offset]

        val xml = readSource("feature/settings/src/main/res/values/strings_settings_sections.xml")
        val match = Regex("<string name=\"" + Regex.escape(name) + "\">([^<]*)</string>").find(xml)
            ?: error("no <string name=$name> in strings_settings_sections.xml")
        return match.groupValues[1]
    }

    /**
     * 断言 [source] 引用了「默认（中文）资源文本恰好等于 [text]」的某一份 string 资源。
     *
     * 资源化之后源码里只剩下 `R.string.xxx`：写死一个资源名只能证明名字，钉中文字面量又会永远失败。
     * 按文本反查把三者重新绑在一起 —— 这句话必须仍然作为可翻译资源发布、必须仍然是这句话、
     * 并且源码确实引用了它。同一句中文在不同页面各有一份资源时（例如关于页与外观页各有一份
     * 「重新查看新手引导」），引用其中任意一份都算通过。
     */
    private fun assertSourceReferencesText(source: String, text: String, message: String) {
        val candidates = resourceNamesForText(text)
        assertTrue(
            "$message：feature/settings 的 src/main/res/values/*.xml 里找不到文本为「$text」的 string 资源，" +
                "这句文案已从可翻译资源中消失",
            candidates.isNotEmpty()
        )
        val referenced = candidates.filter { source.contains("R.string.$it") }
        assertTrue(
            "$message：源码没有引用文本为「$text」的资源（候选 $candidates 全部未被引用）",
            referenced.isNotEmpty()
        )
    }

    /**
     * 在模块的默认（中文）资源集合里按「文本相等」反查资源名。
     *
     * 不依赖 `sett_` / `chat_` / `app_` 之类前缀：迁移时前缀会变，文案不会。只读 `values/`（默认
     * locale，即中文），因为断言的对象是用户实际收到的中文；英文集合由 `SettingsSectionI18nContractTest`
     * 另行约束两份资源同名。
     */
    private fun resourceNamesForText(text: String): List<String> {
        val valuesDir = File(projectRoot(), "feature/settings/src/main/res/values")
        val files = valuesDir.listFiles { file -> file.isFile && file.name.endsWith(".xml") }
            ?.sortedBy { it.name }
            .orEmpty()
        require(files.isNotEmpty()) { "找不到 ${valuesDir.path} 下的资源 XML，无法按文案反查资源名" }
        val stringTag = Regex("<string name=\"([^\"]+)\">([^<]*)</string>")
        return files.flatMap { file ->
            stringTag.findAll(file.readText())
                .filter { unescapeXmlText(it.groupValues[2]) == text }
                .map { it.groupValues[1] }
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
        const val ABOUT_PATH =
            "feature/settings/src/main/java/com/muyuchat/feature/settings/SettingsAboutScreen.kt"
        const val REPLAY_ONBOARDING_LABEL = "重新查看新手引导"
        const val ICON_MAPPING_ANCHOR = "private fun SettingsSection.icon(): ImageVector = when (this) {"
    }
}
