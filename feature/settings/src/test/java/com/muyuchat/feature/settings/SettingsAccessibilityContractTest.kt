package com.muyuchat.feature.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Guards today's accessibility pass: actions that already show a text label must not repeat their
 * name through the leading icon, and the settings header uses the shared icon button. Glyph
 * assertions use the shared semantic catalog so callers cannot select a different icon family.
 */
class SettingsAccessibilityContractTest {

    @Test
    fun `labelled actions keep their icons decorative`() {
        val logs = source("feature/settings/src/main/java/com/muyuchat/feature/settings/SettingsLogsPrivacyScreens.kt")
        assertTrue(logs.contains("Icon(McaIcons.Refresh, contentDescription = null)"))
        assertTrue(logs.contains("Icon(McaIcons.Description, contentDescription = null)"))
        assertTrue(logs.contains("Icon(McaIcons.ContentCopy, contentDescription = null)"))
        assertTrue(logs.contains("Icon(McaIcons.FileDownload, contentDescription = null)"))

        val web = source("feature/settings/src/main/java/com/muyuchat/feature/settings/WebSearchDiagnostics.kt")
        assertTrue(web.contains("Icon(McaIcons.ContentCopy, contentDescription = null)"))

        val api = source("feature/settings/src/main/java/com/muyuchat/feature/settings/LocalApiToolScreen.kt")
        assertFalse(api.contains("contentDescription = \"复制 Key\""))
        assertFalse(api.contains("contentDescription = \"复制本机地址\""))
        assertFalse(api.contains("contentDescription = \"复制局域网地址\""))
        // 上面三条只证明「没有退回中文字面量」；文案搬进资源后仍需证明图标本身保持装饰性。
        // 三个复制动作都有可见文字标签，所以每一个 ContentCopy 图标都必须不带描述。
        val copyIcons = Regex("""Icon\(\s*McaIcons\.ContentCopy,""").findAll(api).count()
        val decorativeCopyIcons = Regex(
            """Icon\(\s*McaIcons\.ContentCopy,\s*contentDescription = null\)"""
        ).findAll(api).count()
        assertTrue("the local API screen must still draw its copy glyphs", copyIcons > 0)
        assertEquals(
            "every local API copy glyph must stay decorative now that its label is a resource",
            copyIcons,
            decorativeCopyIcons
        )
    }

    @Test
    fun `settings header back button uses the shared icon button`() {
        val screen = source("feature/settings/src/main/java/com/muyuchat/feature/settings/SettingsScreens.kt")
        assertTrue(screen.contains("McaIconButton("))
        // 文案已资源化：先按「文本等于 返回聊天」反查资源名，再要求该资源确实作为页头按钮的
        // contentDescription 出现。原来的字面量断言只钉文案，现在同时钉住文案与引用。
        val backToChat = resourceIdsFor(text = "返回聊天")
        assertTrue("no resource carries 「返回聊天」", backToChat.isNotEmpty())
        assertTrue(
            "the hub top bar must still own the settings close/back button",
            screen.contains("private fun SettingsHubTopBar(") &&
                screen.contains("private fun SettingsHubBackdrop(")
        )
        // 截取页头函数体：断言必须落在真正渲染页头按钮的那段代码里，而不是文件里任意一处。
        val topBar = screen.substringAfter("private fun SettingsHubTopBar(")
            .substringBefore("private fun SettingsHubBackdrop(")
        assertTrue("the hub top bar must keep the shared icon button", topBar.contains("McaIconButton("))
        assertTrue(
            "the hub top bar button must describe itself with a resource carrying 「返回聊天」; candidates: $backToChat",
            backToChat.any { id ->
                topBar.contains("contentDescription = stringResource(R.string.$id)")
            }
        )
        // The leading glyph is redundant once the button itself names the action.
        assertTrue(topBar.contains("Icon(McaIcons.Close, contentDescription = null)"))
    }

    @Test
    fun `standalone switches expose their visible action name`() {
        val namedSources = mapOf(
            "LocalApiToolScreen.kt" to listOf("本机调用", "开放端口"),
            "SettingsSearchScreen.kt" to listOf("启用联网检索", "抓取网页正文"),
            "SettingsLogsPrivacyScreens.kt" to listOf("持久化前缀缓存"),
            "SettingsRuntimeScreen.kt" to listOf("应用更新"),
        )
        namedSources.forEach { (file, names) ->
            val code = source("feature/settings/src/main/java/com/muyuchat/feature/settings/$file")
            names.forEach { name ->
                // 文案已资源化：先从 values XML 按文本反查资源名，再断言源码引用了它。
                // 只断言「引用了某个 stringResource」会让引错资源也通过；按文本反查把两者钉在一起。
                val resourceNames = resourceIdsFor(text = name)
                assertTrue(
                    "$file must name the $name switch; no resource carries that text",
                    resourceNames.isNotEmpty()
                )
                // 同一句文案可能有多份资源（搜索索引一份、页面一份），引用其中任意一份都算合规。
                assertTrue(
                    "$file must wire a resource holding 「$name」 into contentDescription; candidates: $resourceNames",
                    contentDescriptionUses(code = code, resourceIds = resourceNames)
                )
            }
        }
        val diagnostics = source("feature/settings/src/main/java/com/muyuchat/feature/settings/WebSearchDiagnostics.kt")
        assertTrue(diagnostics.contains("contentDescription = title"))
    }

    @Test
    fun `cleanup actions delegate busy feedback to the stable shared button`() {
        val logs = source("feature/settings/src/main/java/com/muyuchat/feature/settings/SettingsLogsPrivacyScreens.kt")
        listOf("busy", "chatHistoryBusy", "imageLibraryBusy", "fileLibraryBusy").forEach { busy ->
            assertTrue(
                "the $busy action must preserve its previous primary spinner color",
                Regex("""loading = $busy,\s*loadingIndicatorColor = MaterialTheme\.colorScheme\.primary,""")
                    .containsMatchIn(logs)
            )
        }
        assertFalse("inline spinners must not grow cleanup button content", logs.contains("CircularProgressIndicator("))
        // The clear button used to be gated on `!busy` alone. The owner serializes cleanups into a
        // single-flight slot, so the gate is now `interactive` = not busy AND no other cleanup
        // holds the slot; that is stricter, not looser.
        assertTrue(logs.contains("enabled = interactive,"))
        assertTrue(logs.contains("enabled = entryCount > 0 && interactive,"))
        assertTrue(logs.contains("val interactive = !busy && !blockedByCleanup"))
    }

    @Test
    fun `section selection has one tactile owner and does not tick for a reselected tab`() {
        // The chip strip became a dashboard grid: the grid ticks once per opened section and the
        // back gesture stays silent, so no path can fire two tactile events for one navigation.
        val screen = source("feature/settings/src/main/java/com/muyuchat/feature/settings/SettingsScreens.kt")
        val hub = screen.substringAfter("private fun SettingsHubContent(")
            .substringBefore("private fun SettingsHubTopBar(")
        // The dashboard has two entry points that are each a navigation choice, so each owns exactly
        // one tick: opening a section from the grid, and opening settings search. The invariant being
        // pinned is "one tick per navigation action", not "one tick in the function" -- the search
        // entry is a user choice like any card, and leaving it silent would make it the only
        // tappable dashboard row with no tactile feedback.
        assertEquals(2, Regex("haptics\\.tick\\(\\)").findAll(hub).count())
        val searchEntry = hub.substringAfter("item(key = \"search\")")
            .substringBefore("item(key = \"sections-title\")")
        assertEquals(
            "the search entry is a navigation choice and must tick exactly once",
            1,
            Regex("haptics\\.tick\\(\\)").findAll(searchEntry).count()
        )
        val sectionGrid = hub.substringAfter("SettingsSectionGrid(")
        assertEquals(
            "the section grid must tick exactly once per opened section",
            1,
            Regex("haptics\\.tick\\(\\)").findAll(sectionGrid).count()
        )
        assertFalse(hub.contains("if (section != item)"))
        // Returning to the dashboard is navigation, not a selection change.
        val back = screen.substringAfter("val navigateBackToHub = {").substringBefore("}\n")
        assertFalse(back.contains("haptics.tick()"))
    }

    private fun source(relativePath: String): String =
        File(projectRoot(), relativePath).readText(Charsets.UTF_8)

    private fun projectRoot(): File {
        var directory: File? = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        while (directory != null) {
            if (File(directory, "settings.gradle.kts").isFile) return directory
            directory = directory.parentFile
        }
        error("project root not found")
    }

    /**
     * 在模块的默认（中文）资源里按「文本相等」反查资源名。
     *
     * 资源化后测试不能再钉源码里的中文字面量，但也不能退化成「随便引个资源就行」。
     * 按文本反查把「源码引用的资源」与「期望的文案」重新绑定，判据不降级。
     */
    private fun resourceIdsFor(text: String): List<String> {
        // 从仓库根固定到本模块资源，避免测试 JVM 工作目录不同时扫到别的模块。
        val dir = File(projectRoot(), "feature/settings/src/main/res/values")
        check(dir.isDirectory) { "settings string resources not found at $dir" }

        val pattern = Regex("<string name=" + '"' + "([^" + '"' + "]+)" + '"' + ">([^<]*)</string>")
        val found = mutableListOf<String>()
        dir.listFiles { file -> file.isFile && file.name.endsWith(".xml") }
            ?.sortedBy { it.name }
            ?.forEach { file ->
                pattern.findAll(file.readText(Charsets.UTF_8)).forEach { match ->
                    if (match.groupValues[2] == text) found += match.groupValues[1]
                }
            }
        return found
    }

    /**
     * 源码是否把某个「文本等于期望中文」的资源真正接入了 `contentDescription`。
     *
     * 比「文件里提到过这个资源 id」更强：既要求资源承载那句文案（调用方已按文本反查），
     * 又要求它没有被挪去别处或漏接，避免改错资源也通过。
     *
     * 允许两种写法：直接 `contentDescription = stringResource(R.string.xxx)`，
     * 以及页面为避免重复取串而先存局部变量 `val title = stringResource(R.string.xxx)` 再
     * `contentDescription = title`（例如应用更新卡片的标题同时用于可见文本）。
     */
    private fun contentDescriptionUses(code: String, resourceIds: List<String>): Boolean {
        return resourceIds.any { id ->
            val escaped = Regex.escape(id)
            val direct = Regex(
                "contentDescription\\s*=\\s*stringResource\\(\\s*R\\.string\\.$escaped(?![\\w])"
            )
            if (direct.containsMatchIn(code)) return@any true
            val aliases = Regex(
                "val\\s+(\\w+)\\s*=\\s*stringResource\\(\\s*R\\.string\\.$escaped\\s*\\)"
            ).findAll(code).map { it.groupValues[1] }.toList()
            aliases.any { alias ->
                Regex("contentDescription\\s*=\\s*" + Regex.escape(alias) + "(?![\\w])")
                    .containsMatchIn(code)
            }
        }
    }

}
