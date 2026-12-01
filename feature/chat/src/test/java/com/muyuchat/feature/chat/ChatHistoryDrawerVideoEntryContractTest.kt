package com.muyuchat.feature.chat

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the frozen drawer entry order of the feature rail (proposal
 * mca-native-video-workflow-v1 §9.1): 图片 → Agent → DSH → 视频 → 最近. The video entry sits
 * directly below DSH with its own test tag and accessibility label; nothing else moves.
 *
 * i18n 改造把这些入口文案从 Kotlin 字面量搬进了 `res/values`，因此本类不再钉字面量，而是**反查资源**：
 * 扫描本模块 `src/main/res/values` 下的全部 `*.xml`，按「默认文案恰好等于期望的中文」反查出资源名，再断言
 * `ChatHistoryDrawerScreens.kt` 里出现了 `R.string.<该资源名>`。这比原来只钉字面量更强 ——
 * 既要文案仍是那句中文（资源没被删、没被改写），又要它确实由 rail 代码引用。
 *
 * 同一句中文可能在不同页面各有一份资源（例如「图片」既是历史抽屉入口，也是图片结果页的标题），
 * 所以反查结果是候选集合，断言只要求引用了其中任意一份。
 *
 * `Agent` 与 `DSH` 是产品名，i18n 合同明确不建资源条目（见
 * `strings_chat_chat_history_drawer_screens.xml` 顶部注释：「品牌名不建条目」），
 * 因此这两条锚点保持字面量。
 */
class ChatHistoryDrawerVideoEntryContractTest {

    @Test
    fun `feature rail order is image dsh video recent`() {
        val source = source("ChatHistoryDrawerScreens.kt")
        val railStart = entryBlockStart(source)

        val imageEntry = entryAnchor(source, "图片", railStart)
        val dshEntry = source.indexOf("\"DSH\"", railStart)
        val videoEntry = entryAnchor(source, "视频", railStart)
        val recentHeading = entryAnchor(source, "最近", railStart)

        assertTrue(
            "all four rail anchors must exist",
            listOf(imageEntry, dshEntry, videoEntry, recentHeading).all { it >= 0 }
        )
        assertTrue("image must precede dsh", imageEntry < dshEntry)
        assertTrue("dsh must precede video", dshEntry < videoEntry)
        assertTrue("video must precede the recent heading", videoEntry < recentHeading)
    }

    /**
     * 侧栏只承载工作区入口。
     *
     * 产品决定：任务历史与 Agent 配置都不进侧边栏——任务历史是应用菜单里的一个动作，
     * Agent 配置本来就在菜单里。这条断言把"不再加回侧栏"钉死在源码上，避免下次有人
     * 觉得方便又放回来，和菜单里的同一入口互相稀释。
     */
    @Test
    fun `agent task history and agent settings stay out of the feature rail`() {
        val source = source("ChatHistoryDrawerScreens.kt")
        val railStart = entryBlockStart(source)
        val recentHeading = entryAnchor(source, "最近", railStart)

        assertTrue("the recent heading must exist", recentHeading > railStart)
        val rail = source.substring(railStart, recentHeading)
        assertFalse(
            "task history must not be a drawer row",
            rail.contains("drawer.agent_tasks")
        )
        assertFalse(
            "agent configuration must not be a drawer row",
            rail.contains("drawer.agent_settings")
        )
    }

    @Test
    fun `video entry carries its test tag and accessibility label`() {
        val source = source("ChatHistoryDrawerScreens.kt")
        val videoEntry = entryAnchor(source, "视频", entryBlockStart(source))
        assertTrue("video entry must exist", videoEntry >= 0)

        val block = source.substring(videoEntry, source.indexOf("Spacer", videoEntry).let { if (it < 0) source.length else it })
        assertTrue("video entry needs the drawer.video_workflow test tag", block.contains("testTag = \"drawer.video_workflow\""))

        // 无障碍标签资源化后，断言从「字面量 = 打开视频工作区」升级为「引用了默认文案恰好是
        // 打开视频工作区 的那条资源」：文案与引用两个条件都必须成立，少一个都不通过。
        val labelNames = resourceNamesWithText("打开视频工作区")
        assertTrue(
            "\"打开视频工作区\" must stay a res/values string (default resource set)",
            labelNames.isNotEmpty()
        )
        assertTrue(
            "video entry needs its accessibility label",
            labelNames.any { name -> references(block, name) }
        )
        assertEquals("video opens via the dedicated callback", 1, Regex("onClick = onOpenVideoWorkspace").findAll(block).count())
    }

    /**
     * The rail lives after the app-menu header and before the LazyColumn of recent sessions.
     * The anchor is the image entry's own test tag (`drawer.images`), walked back to its
     * `AppFeatureButton(` call. It used to be the image label literal, but the i18n pass moved the
     * copy into resources; a test tag is a structural anchor that survives copy changes without
     * narrowing what the ordering assertions below cover.
     */
    private fun entryBlockStart(source: String): Int {
        val imagesTag = source.indexOf("testTag = \"drawer.images\"")
        check(imagesTag >= 0) { "rail head entry (drawer.images test tag) not found" }
        val anchor = source.lastIndexOf("AppFeatureButton(", imagesTag)
        check(anchor >= 0) { "rail head entry not found" }
        return anchor
    }

    /**
     * 一条 rail 入口在源码里的引用位置。
     *
     * 先按期望中文反查候选资源名，再在 [from] 之后找 `R.string.<名字>` 的最早出现点。
     * 反查不到资源直接失败：文案被搬走、被删或被改写都属于契约破坏，不能静默通过。
     */
    private fun entryAnchor(source: String, text: String, from: Int): Int {
        val names = resourceNamesWithText(text)
        check(names.isNotEmpty()) {
            "no default res/values string is exactly \"$text\": the rail copy must live in resources"
        }
        return names.mapNotNull { name -> referenceIndex(source, name, from) }.minOrNull() ?: -1
    }

    /**
     * 反查默认资源集：返回本模块 `src/main/res/values` 目录下所有 XML 里「文本恰好等于 [text]」的全部资源名。
     *
     * 只看默认（简体中文）资源集，因为英文集是译文，不能用来判断中文文案是否还在。
     */
    private fun resourceNamesWithText(text: String): List<String> {
        val stringTag = Regex("<string\\s+name=\"([^\"]+)\"[^>]*>(.*?)</string>", RegexOption.DOT_MATCHES_ALL)
        val xmlComment = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)
        val files = resValuesDir().listFiles().orEmpty().filter { it.isFile && it.extension == "xml" }
        val names = mutableListOf<String>()
        files.sortedBy { it.name }.forEach { file ->
            // 去掉注释，避免匹配到被注释掉的旧条目而放宽断言。
            val xml = xmlComment.replace(file.readText(Charsets.UTF_8), "")
            stringTag.findAll(xml).forEach { match ->
                val name = match.groupValues[1]
                if (stringValue(match.groupValues[2]) == text && name !in names) names.add(name)
            }
        }
        return names
    }

    private fun stringValue(raw: String): String {
        val body = raw.trim()
        return if (body.startsWith("<![CDATA[") && body.endsWith("]]>")) {
            body.removePrefix("<![CDATA[").removeSuffix("]]>").trim()
        } else {
            body
        }
    }

    /** `R.string.<name>` 必须按整词匹配，避免 `..._video` 命中 `..._video_x` 之类的短名。 */
    private fun stringReference(name: String) = Regex("\\bR\\.string\\.${Regex.escape(name)}\\b")

    private fun referenceIndex(source: String, name: String, from: Int): Int? =
        stringReference(name).find(source, from)?.range?.first

    private fun references(block: CharSequence, name: String): Boolean =
        stringReference(name).containsMatchIn(block)

    /**
     * 本模块的默认资源目录。Gradle 以模块目录为工作目录，IDE 可能以仓库根，两种都可能发生；
     * 因此从已定位到的源码文件逐级向上找第一个含 `src/main/res/values` 的目录。
     */
    private fun resValuesDir(): File {
        var dir: File? = sourceFile("ChatHistoryDrawerScreens.kt").absoluteFile.parentFile
        while (true) {
            val current = dir ?: break
            val values = File(current, "src/main/res/values")
            if (values.isDirectory) return values
            dir = current.parentFile
        }
        error("cannot locate feature:chat src/main/res/values from ${File(".").absolutePath}")
    }

    private fun source(fileName: String): String = sourceFile(fileName).readText(Charsets.UTF_8)

    private fun sourceFile(fileName: String): File {
        val candidates = listOf(
            File("src/main/java/com/muyuchat/feature/chat/$fileName"),
            File("feature/chat/src/main/java/com/muyuchat/feature/chat/$fileName"),
        )
        val file = candidates.firstOrNull { it.isFile }
        checkNotNull(file) { "source file not found: $fileName (cwd=${File(".").absolutePath})" }
        return file
    }
}
