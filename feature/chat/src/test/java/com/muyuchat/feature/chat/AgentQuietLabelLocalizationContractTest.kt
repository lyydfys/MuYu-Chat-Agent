package com.muyuchat.feature.chat

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 静默行（"已 N 秒没有新动静"）的 i18n 契约。
 *
 * ## 为什么单独钉它
 *
 * R11–R16 把 Agent 的瞬时文案都迁到了资源文件，唯独这一行被漏掉：它写在一个**非 Composable**
 * 的私有函数里（`quietForLabel`），静态扫描"找 `stringResource`"根本看不见它，于是三轮迁移
 * 都没有触到。英文界面下它会直接显示中文。
 *
 * 修法不是把它硬塞进 Composable，而是按既有边界拆分：纯逻辑只回答"静默了多少毫秒"，文案在
 * Composable 里翻译。这条契约同时钉住那个**结构性**原因——只要有人把文案塞回纯函数里，就红。
 */
class AgentQuietLabelLocalizationContractTest {

    @Test
    fun `the quiet label comes from resources, not literals`() {
        val card = source(CARD)
        listOf(
            "R.string.agent_live_run_status_quiet_seconds",
            "R.string.agent_live_run_status_quiet_minutes",
            "R.string.agent_live_run_status_quiet_hours"
        ).forEach { key ->
            assertTrue("the quiet row must use $key", card.contains(key))
        }
        // 曾经的三句字面量一个都不许回来。
        assertFalse(
            "no Chinese literal may return to the quiet row",
            card.contains("\"已 \$seconds 秒没有新动静\"")
        )
    }

    @Test
    fun `the pure helper returns a duration, never a sentence`() {
        val card = source(CARD)
        assertTrue(
            "the pure helper must expose the duration for translation downstream",
            card.contains("internal fun ChatAgentLiveRunUi.quietForMillis(nowMillis: Long): Long?")
        )
        assertTrue(
            "a non-running card must say nothing at all",
            card.contains("if (!running || lastActivityAtMillis <= 0L) return null")
        )
    }

    @Test
    fun `both locales carry every quiet bucket`() {
        val zh = source(RES_ZH)
        val en = source(RES_EN)
        listOf("quiet_seconds", "quiet_minutes", "quiet_hours").forEach { name ->
            assertTrue("zh must define $name", zh.contains("agent_live_run_status_$name"))
            assertTrue("en must define $name", en.contains("agent_live_run_status_$name"))
        }
        // 英文本地化不能用中文占位，否则这次迁移只是换了个文件放同样的错。
        //
        // 只检查 `<string>` 的**内容**，不检查整份文件：文件头的说明性注释本来就可以是中文
        // （这个仓库的资源文件都用中文注释解释"为什么这么分档"）。第一版把整份文件当检查对象，
        // 于是被自己的注释判红——判据必须落在真正会显示给用户的那部分文本上。
        val chineseInValues = Regex("<string[^>]*>([^<]*)</string>")
            .findAll(en)
            .map { it.groupValues[1] }
            .filter { text -> Regex("[\\u4e00-\\u9fff]").containsMatchIn(text) }
            .toList()
        assertTrue(
            "English resource values must not contain Chinese: $chineseInValues",
            chineseInValues.isEmpty()
        )
    }

    private fun source(relativePath: String): String =
        File(projectRoot(), relativePath).readText(Charsets.UTF_8)

    private fun projectRoot(): File {
        var directory: File? = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        while (directory != null) {
            if (File(directory, "settings.gradle.kts").isFile) return directory
            directory = directory.parentFile
        }
        error("project root not found from ${System.getProperty("user.dir")}")
    }

    private companion object {
        const val CARD = "feature/chat/src/main/java/com/muyuchat/feature/chat/AgentLiveRunCard.kt"
        const val RES_ZH = "feature/chat/src/main/res/values/strings_agent_live_run_status.xml"
        const val RES_EN = "feature/chat/src/main/res/values-en/strings_agent_live_run_status.xml"
    }
}
