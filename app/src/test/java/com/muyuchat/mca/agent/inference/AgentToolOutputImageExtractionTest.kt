package com.muyuchat.mca.agent.inference

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 工具输出里内联截图的提取。
 *
 * 这组断言的来源是 2026-11-14 的真机缺陷：截图被以 base64 文本塞在工具结果里，
 * 模型看到的是**字符**而不是像素 —— 它对一张白底截图回答"深色主题"。
 * 提取之后图走 `ChatImageAttachment`（引擎会拼成 `image_url` 部件），正文只剩一个标记。
 */
class AgentToolOutputImageExtractionTest {

    private val dataUrl = "data:image/jpeg;base64,/9j/4AAQSkZJRgABAQAAAQ=="

    @Test
    fun `a tool result carrying an inline screenshot becomes an attachment`() {
        val content = """{"text":"Screen captured with a screenshot.","imageDataUrl":"$dataUrl"}"""

        val extracted = extractInlineImage(content)

        val attachment = extracted.attachment
        assertNotNull(attachment)
        assertEquals("image/jpeg", attachment!!.mimeType)
        assertEquals(dataUrl, attachment.dataBase64)
        assertTrue("内联数据必须被识别为 inline", attachment.hasInlineData)
        assertTrue(
            "正文里不能再残留 base64",
            !extracted.content.contains("base64,")
        )
        assertTrue(
            "必须留下可读标记，让模型知道图以图片形式给出",
            extracted.content.contains("\"imageAttached\":true")
        )
    }

    @Test
    fun `a tool result without an image is returned unchanged`() {
        val content = """{"text":"WLAN"}"""

        val extracted = extractInlineImage(content)

        assertNull(extracted.attachment)
        assertEquals(content, extracted.content)
    }

    @Test
    fun `a dropped image is reported as not attached`() {
        // 图片因体积被丢弃时，正文里只有 imageDropped:true。
        // 这种结果不能被改写成"有图"，否则模型会凭空描述画面。
        val content = """{"text":"Screen captured.","imageDropped":true}"""

        val extracted = extractInlineImage(content)

        assertNull("没有内联图就不该造出附件", extracted.attachment)
        assertEquals(content, extracted.content)
    }

    @Test
    fun `the embedded field wins over a stale dropped flag`() {
        // 防御：同一条结果里同时出现图与 dropped 标记时，以真实的图为先，
        // 且把标记统一成 imageAttached，避免自相矛盾。
        val content =
            """{"text":"x","imageDropped":true,"imageDataUrl":"$dataUrl"}"""

        val extracted = extractInlineImage(content)

        assertNotNull(extracted.attachment)
        assertTrue(extracted.content.contains("\"imageAttached\":true"))
        assertTrue(!extracted.content.contains("imageDropped"))
    }

    @Test
    fun `stripInlineImageAsStale removes obsolete base64 payload while keeping text`() {
        val content = """{"text":"Settings screen","imageDataUrl":"$dataUrl"}"""

        val stripped = stripInlineImageAsStale(content)

        assertTrue(!stripped.contains("base64,"))
        assertTrue(stripped.contains("\"imageAttached\":false"))
        assertTrue(stripped.contains("\"staleScreenshotOmitted\":true"))
        assertTrue(stripped.contains("Settings screen"))
    }
}
