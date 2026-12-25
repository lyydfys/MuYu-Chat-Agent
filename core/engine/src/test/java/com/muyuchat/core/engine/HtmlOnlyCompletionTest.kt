package com.muyuchat.core.engine

import org.junit.Assert.*
import org.junit.Test

class HtmlOnlyCompletionTest {
    @Test fun closesOnlyRequestedPageAcrossAnyChunkBoundary() {
        val body = """<html><script>const x="</body></html>"</script><body>正文</body></html>"""
        for (split in 1 until body.length) {
            val guard = HtmlOnlyCompletion.forPrompt("生成动画，只输出完整 HTML 代码。")!!
            assertEquals(body, guard.accept(body.take(split)) + guard.accept(body.drop(split) + "额外说明"))
            assertTrue(guard.complete)
            assertEquals("", guard.accept("tail"))
        }
        assertNull(HtmlOnlyCompletion.forPrompt("请不要只输出 HTML 代码"))
        assertNull(HtmlOnlyCompletion.forPrompt("输出 HTML 和额外解释"))
    }

    @Test fun fencedDocumentKeepsClosingFence() {
        val guard = HtmlOnlyCompletion.forPrompt("output HTML only")!!
        val fence = "\u0060".repeat(3)
        val first = fence + "html\n<html><body>ok</body></html>\n"
        assertEquals(first, guard.accept(first))
        assertFalse(guard.complete)
        assertEquals(fence, guard.accept(fence + "\nNotes"))
        assertTrue(guard.complete)
    }
}
