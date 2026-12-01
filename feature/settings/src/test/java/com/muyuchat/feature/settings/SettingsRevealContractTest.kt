package com.muyuchat.feature.settings

import com.muyuchat.feature.settings.search.SettingsSearchEntries
import com.muyuchat.feature.settings.SettingsSection
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the row-level reveal contract without Compose (this module's unit tests have only JUnit).
 *
 * The reveal itself is visual, but the *contract* is data: which `spotId`s can be located, which ones
 * are deliberately downgraded to "open the section only", and whether the pages and the search hand-off
 * still agree with those tables. Those are exactly the facts that rot silently, so they are asserted
 * here against the real index and the real source files.
 */
class SettingsRevealContractTest {

    @Test
    fun `每个索引项要么可定位要么显式降级`() {
        // 三组真源：运行页/About 页的 item 顺序表、其余页面的行→item 布局表、显式降级表。
        val wired = SettingsRevealOrder.runtime.filterNotNull().toSet() +
            SettingsRevealOrder.about.toSet() +
            SettingsRevealLayouts.rows
        val degraded = SettingsRevealDegradation.keys
        val handled = wired + degraded

        // `hub.*` entries are the dashboard cards themselves: "locating" one means opening that
        // section, which is exactly what a section-level jump already does. They are not rows.
        val unhandled = SettingsSearchEntries
            .map { it.spotId }
            .filter { !it.startsWith("hub.") }
            .filter { it !in handled }
            .sorted()

        assertEquals(
            "以下 spotId 既没有行级 reveal 也没有登记降级理由：搜索会静默地只跳到分区页，" +
                "而调用方以为做到了行级定位。请接线，或在 SettingsRevealDegradation 里写清原因。",
            emptyList<String>(),
            unhandled
        )
    }

    @Test
    fun `降级表里的 spotId 都是真实索引项`() {
        val indexIds = SettingsSearchEntries.map { it.spotId }.toSet()
        val phantom = SettingsRevealDegradation.keys.filter { it !in indexIds }.sorted()
        assertEquals(
            "降级表里出现了索引中不存在的 spotId（改名或删除后忘记同步），会让覆盖统计虚高：",
            emptyList<String>(),
            phantom
        )
    }

    @Test
    fun `降级表不得与真正接线的行重复`() {
        // 顺序表要包含页面的每一个 item 才能算对下标，所以它可能包含「位置已知但本轮未接线」的行
        // （runtime.app_update）。真正的接线证据是页面里的 settingsRevealSpot 标记，不是顺序表。
        val markers = revealMarkers().toSet()
        val both = markers.intersect(SettingsRevealDegradation.keys)
        assertEquals(
            "同一 spotId 既在页面里接了 reveal 又登记为降级，表格自相矛盾：",
            emptySet<String>(),
            both
        )
    }

    @Test
    fun `已接线的行都在运行时页面里有 reveal 标记`() {
        val source = readSource(RUNTIME_PATH)
        SettingsRevealOrder.runtime.filterNotNull()
            .filter { it !in SettingsRevealDegradation.keys }
            .forEach { spotId ->
            assertTrue(
                "SettingsRevealOrder.runtime 声明 $spotId 可定位，但 SettingsRuntimeScreen.kt 里" +
                    "没有对应的 settingsRevealSpot(\"$spotId\", ...) 标记；顺序表已与页面脱节。",
                source.contains("settingsRevealSpot(\"$spotId\"")
            )
        }
    }

    @Test
    fun `运行时顺序表与页面渲染顺序一致`() {
        // 顺序表的下标直接当作 LazyColumn 的 item 下标使用，顺序错位会把用户滚到相邻的行上，
        // 这种错误在界面上看起来「差不多对」，只能靠源码顺序比对发现。
        val source = readSource(RUNTIME_PATH)
        val inSourceOrder = revealMarkers()
        // 声明顺序里可以含未接线的行（它仍占一个 item 位置），比对时两边都取真正接线的子集。
        val declared = SettingsRevealOrder.runtime.filterNotNull()
            .filter { it !in SettingsRevealDegradation.keys }

        assertEquals(
            "运行时顺序表与页面里 reveal 标记的先后顺序必须一致，否则滚动会落到错误的行：",
            declared,
            inSourceOrder
        )
    }

    @Test
    fun `运行时顺序表覆盖页面的每个可定位条目`() {
        val source = readSource(RUNTIME_PATH)
        val declared = SettingsRevealOrder.runtime.filterNotNull().toSet()
        val markers = Regex("settingsRevealSpot\\(\"([a-z_.]+)\"")
            .findAll(source)
            .map { it.groupValues[1] }
            .toSet()
        assertEquals(
            "页面里出现了顺序表未声明的 reveal 标记，滚动索引将无法定位该行：",
            emptySet<String>(),
            markers - declared
        )
    }

    @Test
    fun `可定位的行数不低于四十六`() {
        // 硬下界：47 条行级索引项里，除 runtime.app_update（整卡正在迁往 关于 分区）外全部可定位。
        // 将来若有人把某行退回分区级，这个数字会掉下去并让测试失败，而不是让搜索悄悄退化回「只到分区」。
        val wiredRuntime = SettingsRevealOrder.runtime
            .filterNotNull()
            .filter { it !in SettingsRevealDegradation.keys }
        val wired = (wiredRuntime + SettingsRevealOrder.about).toSet() + SettingsRevealLayouts.rows
        assertTrue("可定位 spotId 应至少 46 个，实际 ${wired.size}：搜索的行级定位退化了", wired.size >= 46)

        val aboutSource = readSource(ABOUT_PATH)
        SettingsRevealOrder.about.forEach { spotId ->
            assertTrue(
                "SettingsRevealOrder.about 声明 $spotId 可定位，但 SettingsAboutScreen.kt 里没有" +
                    "对应的 settingsRevealSpot(\"$spotId\", ...) 标记",
                aboutSource.contains("settingsRevealSpot(\"$spotId\"")
            )
        }
    }

    @Test
    fun `每个布局表声明的行都在所属页面里有 reveal 标记`() {
        // 布局表是「这一行在第几个 item」的唯一来源；页面里的标记是「这一行真的接住了请求」的唯一
        // 证据。两边任何一边漏写，搜索都会静默退化成「只滚动不点题」或「滚到不存在的行」。
        val pages = mapOf(
            SEARCH_SETTINGS_PATH to SettingsRevealLayouts.search,
            PRIVACY_PATH to SettingsRevealLayouts.privacy,
            EXPERIMENTS_PATH to SettingsRevealLayouts.experiments,
            DEVICE_PATH to SettingsRevealLayouts.device
        )
        pages.forEach { (path, layout) ->
            val source = readSource(path)
            layout.spotIds.sorted().forEach { spotId ->
                assertTrue(
                    "$path 里缺少 settingsRevealSpot(\"$spotId\", ...)：布局表声明它可定位，页面却没有锚点",
                    source.contains("settingsRevealSpot(\"$spotId\"")
                )
            }
        }
        // 外观三行由 :core:designsystem 渲染，但行标记必须落在本模块的面板里。断言三个字面量
        // 都存在，而不是断言某一种拼装写法：字面量能证明「每一行都真的挂了标记」，插值只能证明
        // 「有一处按 wireName 拼装」，后者在 wireName 改名时会静默失配。
        val appearanceSource = readSource(APPEARANCE_PANEL_PATH)
        listOf("system", "light", "dark", "soft_glass").forEach { mode ->
            assertTrue(
                "外观页缺少 appearance.theme.$mode 的行标记",
                appearanceSource.contains("settingsRevealSpot(\"appearance.theme.$mode\"")
            )
        }
        assertTrue(
            "外观三行的行 id 必须来自 SettingsSection.APPEARANCE 的 wireName 前缀",
            SettingsRevealLayouts.appearance.spotIds.all { it.startsWith("${SettingsSection.APPEARANCE.wireName}.theme.") }
        )
        // 日志页的行由运行态决定，标记在页面里逐个出现。
        val logsSource = readSource(LOGS_PATH)
        logsRevealRows.sorted().forEach { spotId ->
            assertTrue(
                "$LOGS_PATH 里缺少 settingsRevealSpot(\"$spotId\", ...)：该行声明可定位但没有锚点",
                logsSource.contains("settingsRevealSpot(\"$spotId\"")
            )
        }
    }

    @Test
    fun `折叠组里登记的行都能在索引里找到`() {
        val indexIds = SettingsSearchEntries.map { it.spotId }.toSet()
        val phantom = SettingsRevealGroups.rows.filter { it !in indexIds }
        assertEquals(
            "展开组表里出现了索引中不存在的 spotId（改名后忘记同步），reveal 将永远打不开对应容器：",
            emptyList<String>(),
            phantom.sorted()
        )
        assertTrue(
            "高级设置组必须登记 触发方式/研究模式 两行，否则展开逻辑不会被驱动",
            SettingsRevealGroups.rowsOf(SettingsRevealGroups.SEARCH_ADVANCED).isNotEmpty()
        )
        SettingsRevealGroups.rowsOf(SettingsRevealGroups.SEARCH_ADVANCED).forEach { spotId ->
            assertTrue(
                "搜索页必须对 $spotId 驱动展开：折叠时不组合，滚动定位不到",
                readSource(SEARCH_SETTINGS_PATH).contains("RevealExpandsGroup(")
            )
        }
    }

    @Test
    fun `日志页的 item 顺序随运行态推导`() {
        // 空态：heading / 操作 / 诊断动作 / 空态占位 / 备份 = 5 个 item。
        assertEquals(
            "空态应包含空态占位 item，且诊断报告状态卡不出现",
            listOf<String?>(null, null, "logs.diagnostic_report", null, "logs.backup"),
            logsRevealSlots(runtimeLogCount = 0, agentLogCount = 0, hasDiagnosticReport = false, showsEmptyState = true)
        )
        // 有报告时状态卡占据空态占位的位置，所以仍是 5 个 item；备份卡落在下标 4。
        assertEquals(
            "诊断报告状态卡出现时，备份卡必须落在第 4 个 item",
            listOf<String?>(null, null, "logs.diagnostic_report", null, "logs.backup"),
            logsRevealSlots(runtimeLogCount = 0, agentLogCount = 0, hasDiagnosticReport = true, showsEmptyState = false)
        )
        val withRecords = logsRevealSlots(
            runtimeLogCount = 3,
            agentLogCount = 2,
            hasDiagnosticReport = true,
            showsEmptyState = false
        )
        assertEquals(
            "运行记录标题与调参记录标题必须落在真实 item 位置",
            listOf(
                null, null, "logs.diagnostic_report", null, "logs.backup",
                "logs.runtime_records", null, null, null,
                "logs.agent_records", null, null
            ),
            withRecords
        )
        assertEquals(
            "布局表必须与槽位表一致：备份卡下标 = 4",
            4,
            SettingsRevealLayouts.logs(3, 2, hasDiagnosticReport = true, showsEmptyState = false)
                .itemIndexOf("logs.backup")
        )
        assertEquals(
            "嵌入详情页隐去独立标题时，日志页备份卡下标应平移至 3",
            3,
            SettingsRevealLayouts.logs(
                3,
                2,
                hasDiagnosticReport = true,
                showsEmptyState = false,
                hasStandaloneTitle = false
            ).itemIndexOf("logs.backup")
        )
        assertEquals(0, SettingsRevealLayouts.privacy(hasStandaloneTitle = false).itemIndexOf("privacy.memory"))
        assertEquals(4, SettingsRevealLayouts.privacy(hasStandaloneTitle = false).itemIndexOf("privacy.cleanup"))
        assertEquals(0, SettingsRevealLayouts.device(hasStandaloneTitle = false).itemIndexOf("privacy.device_access"))
        assertEquals(2, SettingsRevealLayouts.search(hasStandaloneTitle = false).itemIndexOf("search.enable"))
        assertEquals(6, SettingsRevealLayouts.experiments(hasStandaloneTitle = false).itemIndexOf("experiments.tools_mcp"))
    }

    @Test
    fun `搜索点结果把整条索引项交给宿主`() {
        val page = readSource(SEARCH_PAGE_PATH)
        assertTrue(
            "搜索页必须把整条 entry 交出去（分区 + spotId），只传 section 就无法再做行级定位",
            page.contains("onOpenSection: (SettingsSearchEntry) -> Unit")
        )
        assertTrue(
            "结果点击必须回传 hit.entry 而不是 hit.entry.section",
            page.contains("onOpenSection(hit.entry)")
        )
        val hub = readSource(HUB_PATH)
        val revealIndex = hub.indexOf("reveal.revealTo(entry.spotId)")
        val openIndex = hub.indexOf("section = entry.section")
        assertTrue("宿主没有在跳转时发出 reveal 请求", revealIndex >= 0)
        assertTrue("宿主没有把结果落到对应分区页", openIndex >= 0)
        assertTrue(
            "必须先发出 reveal 再切换分区：反序会在目标页组合前丢掉请求",
            revealIndex < openIndex
        )
    }

    @Test
    fun `高亮是短暂的且一定会复原`() {
        val source = readSource(REVEAL_PATH)
        assertTrue(
            "高亮时长必须显式常量化，便于审计「短暂」这一要求",
            source.contains("const val HIGHLIGHT_MILLIS")
        )
        val millis = SettingsReveal.HIGHLIGHT_MILLIS
        assertTrue("高亮时长必须为正，实际 $millis", millis > 0)
        assertTrue("高亮必须短暂（不超过 5 秒），实际 ${millis}ms", millis <= 5_000)
        assertTrue(
            "高亮必须淡出到 0 并清除请求，否则会留下持续高亮",
            source.contains("alpha.animateTo(0f")
        )
        assertTrue(
            "淡出结束后必须 consume 请求，恢复到无高亮状态",
            source.contains("reveal.consume(spotId, request.token)")
        )
        assertTrue(
            "consume 必须只清除自己那一次请求，不能打断更新的请求",
            source.contains("if (active.spotId == spotId && active.token == token) request = null")
        )
    }

    @Test
    fun `高亮不只靠颜色`() {
        val source = readSource(REVEAL_PATH)
        assertTrue(
            "定位结果必须有文字提示（不能只靠颜色），当前缺少 banner 文案",
            // The banner copy is a positional template in resources now, so the assertion is on the
            // reference plus the placeholder that carries the row name.
            source.contains("R.string.settings_reveal_located") &&
                resourceText("settings_reveal_located").contains("%1\$s")
        )
        assertTrue(
            "文字提示必须标记为 live region，屏幕阅读器才会播报",
            source.contains("liveRegion = LiveRegionMode.Polite")
        )
        assertTrue(
            "banner 标题必须取自索引，不能另写第二份文案",
            // Still the index, never a local literal: the entry's own resolved title is used, which
            // is the resource text for a hub card and the literal for a row.
            source.contains("SettingsSearchEntries.firstOrNull { it.spotId == request.spotId }") &&
                source.contains("entry.titleRes?.let { stringResource(it) } ?: entry.title")
        )
    }

    @Test
    fun `reveal 状态由宿主持有而不是全局`() {
        val source = readSource(REVEAL_PATH)
        assertTrue(
            "reveal 状态必须是可记忆的页面级对象",
            source.contains("remember { SettingsRevealState() }")
        )
        assertTrue(
            "reveal 状态不得写进全局单例或 MainUiState",
            !source.contains("object SettingsRevealState") &&
                !source.contains("MainUiState")
        )
    }

    /** The spot ids that actually carry a reveal marker in the runtime page, in source order. */
    private fun revealMarkers(): List<String> =
        Regex("settingsRevealSpot\\(\"([a-z_.]+)\"")
            .findAll(readSource(RUNTIME_PATH))
            .map { it.groupValues[1] }
            .toList()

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
        const val DIR = "feature/settings/src/main/java/com/muyuchat/feature/settings"
        const val HUB_PATH = "$DIR/SettingsScreens.kt"
        const val RUNTIME_PATH = "$DIR/SettingsRuntimeScreen.kt"
        const val ABOUT_PATH = "$DIR/SettingsAboutScreen.kt"
        const val SEARCH_PAGE_PATH = "$DIR/SettingsSearchPage.kt"
        const val REVEAL_PATH = "$DIR/SettingsReveal.kt"
        const val SEARCH_SETTINGS_PATH = "$DIR/SettingsSearchScreen.kt"
        const val LOGS_PATH = "$DIR/SettingsLogsPrivacyScreens.kt"
        const val PRIVACY_PATH = "$DIR/SettingsLogsPrivacyScreens.kt"
        const val EXPERIMENTS_PATH = "$DIR/SettingsLogsPrivacyScreens.kt"
        const val APPEARANCE_PANEL_PATH = "$DIR/SettingsAppearancePanel.kt"
        const val DEVICE_PATH = "$DIR/SettingsDeviceScreen.kt"
    }

    /** Shipped Chinese text of a settings resource, read from this module's values file. */
    private fun resourceText(name: String): String {
        val xml = readSource("feature/settings/src/main/res/values/strings_settings_sections.xml")
        val match = Regex("<string name=" + '"' + name + '"' + ">([^<]*)</string>").find(xml)
            ?: error("no <string name=$name> in strings_settings_sections.xml")
        return match.groupValues[1]
    }

}
