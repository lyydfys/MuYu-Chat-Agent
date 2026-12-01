package com.muyuchat.feature.chat

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 成本摘要文案的中英成对契约。
 *
 * 为什么需要这道闸门：Android 在缺条目时**静默回退**到默认资源集。漏一条英文，构建照样通过、
 * 界面看着也基本正常，只有英文用户会在运行卡里读到中文。所以只能直接比对两个文件，并且这是
 * 本切片新建的资源文件，仓库里既有的 strings_chat_main 闸门不会覆盖它。
 *
 * 同时钉住"名字"与"顺序"：顺序一致让中英对照可以逐行审查；占位符集合一致保证
 * `stringResource(id, arg...)` 在两种语言下都不会因为参数个数不同而抛异常。
 *
 * 最后一条断言资源真的被渲染代码引用：只有声明的资源等于死文案，评审时看不出来。
 */
class AgentCostStringsContractTest {

    private val zh = repoFile("feature/chat/src/main/res/values/strings_chat_agent_cost.xml")
    private val en = repoFile("feature/chat/src/main/res/values-en/strings_chat_agent_cost.xml")
    private val card = repoFile(
        "feature/chat/src/main/java/com/muyuchat/feature/chat/AgentLiveRunCard.kt"
    )

    @Test
    fun `两种语言的名字与顺序一一对应`() {
        val zhNames = entries(zh).map { it.first }
        val enNames = entries(en).map { it.first }

        assertTrue("成本摘要至少应有一条文案", zhNames.isNotEmpty())
        assertEquals(
            "values-en 必须以相同顺序定义相同的名字；漏一条会让英文用户看到中文，而构建不报错",
            zhNames,
            enNames
        )
    }

    @Test
    fun `占位符集合一致`() {
        val zhPlaceholders = entries(zh).associate { (name, text) -> name to placeholders(text) }
        val enPlaceholders = entries(en).associate { (name, text) -> name to placeholders(text) }

        assertEquals(
            "占位符必须两侧一致，否则 getString 只在某一种语言运行时抛异常",
            zhPlaceholders,
            enPlaceholders
        )
    }

    @Test
    fun `英文集已翻译且不残留中文`() {
        val zhTexts = entries(zh).toMap()
        val enTexts = entries(en).toMap()

        assertEquals("英文集不得漏条目", zhTexts.keys, enTexts.keys)

        val cjk = Regex("[\u4e00-\u9fff]")
        val leftovers = enTexts.filterValues { cjk.containsMatchIn(it) }
        assertTrue("英文集里不应还有中文字符：$leftovers", leftovers.isEmpty())

        val untranslated = zhTexts.keys.filter { zhTexts[it] == enTexts[it] }
        assertTrue("英文集不得与中文逐字相同（说明照抄没翻）：$untranslated", untranslated.isEmpty())
    }

    @Test
    fun `每条文案都被运行卡引用`() {
        val source = card.readText()
        val unreferenced = entries(zh)
            .map { it.first }
            .filter { name -> "R.string.$name" !in source }
        assertTrue(
            "这些资源没有任何渲染引用，属于死文案：$unreferenced",
            unreferenced.isEmpty()
        )
    }

    @Test
    fun `估算标记必须在文案里可见`() {
        val enTexts = entries(en).toMap()
        val zhTexts = entries(zh).toMap()

        // 标记是可见文案，不是结构信息：只有断言这里，"estimated 必须被标出来"才不只是注释。
        assertTrue(
            "中文的估算条目必须带可见的「估算」标记",
            zhTexts.getValue("agent_live_run_card_cost_tokens_estimated").contains("估算")
        )
        assertTrue(
            "英文的估算条目必须带可见的 estimated 标记",
            enTexts.getValue("agent_live_run_card_cost_tokens_estimated").contains("estimated")
        )
        assertFalse(
            "精确条目不得自称估算",
            zhTexts.getValue("agent_live_run_card_cost_tokens").contains("估算")
        )
    }

    /** `<string name="...">...</string>` 的声明顺序，保留顺序以便比对成对文件。 */
    private fun entries(file: File): List<Pair<String, String>> =
        Regex("<string name=\"([^\"]+)\">([^<]*)</string>").findAll(file.readText())
            .map { it.groupValues[1] to it.groupValues[2] }
            .toList()

    private fun placeholders(text: String): Set<String> =
        Regex("%\\d+\\$[sd]").findAll(text).map { it.value }.toSet()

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
}
