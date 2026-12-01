package com.muyuchat.mca.agent.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 朗读前的 Markdown 清理。
 *
 * 断言的重点是"**听起来**不含朗读符号"，而不是"字符串里没有某个字符"：
 * 逐字念出 `**`、`#`、`|` 会产生无意义的噪音，这正是要避免的。
 */
class TtsTextPreparerTest {

    @Test
    fun `fenced code blocks become a spoken placeholder`() {
        val out = TtsTextPreparer.prepare("看这段：\n```kotlin\nval x = 1\n```\n完成。")
        assertFalse("代码内容不该被念出来", out.contains("val x"))
        assertFalse(out.contains("```"))
        assertTrue(out.contains("代码略"))
        assertTrue(out.contains("完成"))
    }

    @Test
    fun `headings lose their hash marks`() {
        val out = TtsTextPreparer.prepare("## 用法\n打开设置。")
        assertFalse(out.contains("#"))
        assertTrue(out.contains("用法"))
    }

    @Test
    fun `list markers are removed but content stays`() {
        val out = TtsTextPreparer.prepare("- 第一项\n- 第二项\n1. 有序项")
        assertFalse(out.contains("- 第一项"))
        assertFalse(out.contains("1. 有序项"))
        assertTrue(out.contains("第一项"))
        assertTrue(out.contains("有序项"))
    }

    @Test
    fun `links keep their label and drop the url`() {
        val out = TtsTextPreparer.prepare("见[官方文档](https://example.test/a?b=1)。")
        assertTrue(out.contains("官方文档"))
        assertFalse(out.contains("example.test"))
        assertFalse(out.contains("https"))
    }

    @Test
    fun `bare urls become the spoken word for link`() {
        val out = TtsTextPreparer.prepare("地址 https://example.test/x 已过期")
        assertFalse(out.contains("example.test"))
        assertTrue(out.contains("链接"))
    }

    @Test
    fun `inline code keeps its content without backticks`() {
        val out = TtsTextPreparer.prepare("执行 `workspace.list` 即可")
        assertFalse(out.contains("`"))
        assertTrue(out.contains("workspace.list"))
    }

    @Test
    fun `emphasis markers are dropped`() {
        val out = TtsTextPreparer.prepare("这是**重点**和_强调_")
        assertFalse(out.contains("*"))
        assertFalse(out.contains("_"))
        assertTrue(out.contains("重点"))
    }

    @Test
    fun `table syntax becomes punctuation`() {
        val out = TtsTextPreparer.prepare("| 名称 | 值 |\n| --- | --- |\n| a | 1 |")
        assertFalse("竖线不该被念出来", out.contains("|"))
        assertFalse(out.contains("---"))
        assertTrue(out.contains("名称"))
    }

    @Test
    fun `a reply that is only code speaks the placeholder rather than falling silent`() {
        // 设计决定：整条回复只有代码时，念一句「代码略」比**完全沉默**更清楚 ——
        // 用户按了"朗读"，静音会让人以为功能坏了；而"代码略"明确告诉他：
        // 这条消息是代码，没有被朗读。
        assertEquals("代码略", TtsTextPreparer.prepare("```\nconsole.log(1)\n```").trim())
    }

    @Test
    fun `a genuinely empty reply still has nothing to speak`() {
        assertEquals("", TtsTextPreparer.prepare("").trim())
    }

    @Test
    fun `blank input yields an empty string`() {
        assertEquals("", TtsTextPreparer.prepare("   \n\n  "))
    }

    @Test
    fun `very long replies are bounded`() {
        val out = TtsTextPreparer.prepare("字".repeat(5_000))
        assertTrue(
            "must stay bounded but was ${out.length}",
            out.length <= TtsTextPreparer.MAX_SPEAK_CHARS + 1
        )
        assertTrue("truncation must be visible in the text", out.endsWith("…"))
    }

    @Test
    fun `plain prose passes through unchanged`() {
        assertEquals("今天天气不错。", TtsTextPreparer.prepare("今天天气不错。"))
    }
}
