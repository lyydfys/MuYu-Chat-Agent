package com.muyuchat.mca

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 模型下载失败提示的句子化处理。
 *
 * ## 真机背景（2026-11-13）
 *
 * 下载 9B 模型时被 ModelScope 的 HTTP 503 挡住，失败提示在界面上显示成：
 *
 * ```
 * 下载或导入未完成：…稍后重试通常可恢复。。已保留可恢复进度，请检查网络和存储空间后重试。
 * ```
 *
 * 两个问题：**「。。」连写**，以及「已保留可恢复进度」与底层消息里的
 * 「已保留临时文件…重新点击下载会从已下载位置续传」**语义重复**。
 *
 * 根因是拼接模板无条件追加「。」，而底层消息本身已经是完整句子。
 */
class ModelDownloadMessageSentenceTest {

    @Test
    fun `a message that already ends with a full stop is not doubled`() {
        val message = "下载未完成，已保留临时文件（0.0 MB）。原因：ModelScope 服务端临时异常。稍后重试通常可恢复。"
        val rendered = sentenceOf(message)
        assertFalse("must not produce a doubled full stop: $rendered", rendered.contains("。。"))
        assertTrue("the original sentence must survive intact", rendered.endsWith("可恢复。"))
    }

    @Test
    fun `a message without a full stop gets exactly one`() {
        assertEquals("模型下载失败：HTTP 503。", sentenceOf("模型下载失败：HTTP 503"))
    }

    @Test
    fun `a blank message still yields a usable sentence`() {
        assertEquals("未知原因。", sentenceOf(null))
        assertEquals("未知原因。", sentenceOf("   "))
    }

    @Test
    fun `other terminal punctuation is respected`() {
        assertEquals("取消了吗？", sentenceOf("取消了吗？"))
        assertEquals("失败了！", sentenceOf("失败了！"))
        assertEquals("Download failed.", sentenceOf("Download failed."))
    }

    @Test
    fun `the message is bounded`() {
        val long = "错".repeat(1200)
        assertTrue("must stay within the cap", sentenceOf(long).length <= 901)
    }
}
