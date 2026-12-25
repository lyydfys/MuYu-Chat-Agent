package com.muyuchat.feature.chat

import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatHtmlDocumentTest {
    @Test fun invalidAnimationBranchIsRecoveredOnlyForPreview() {
        val raw = """<html><style>.stage {aspect-ratio: 1; overflow: hidden;}</style>
            <div class="stage"><svg viewBox="0 0 1 1"></svg><svg viewBox="0 0 1 1"><line x1="1" cy="3" y2="5"/></svg></div>
            <script>const reduced = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
            if (!reduced) { /* motion */ .wheel { animation: spin 1s infinite; transform-origin: center; }
            @keyframes spin { to { transform: rotate(360deg); } } }
            else { * { animation: none !important; } }</script></html>"""
        val fixed = requireNotNull(ChatHtmlAnimationRecovery.recover(raw))
        assertTrue(fixed.contains("@media (prefers-reduced-motion:no-preference)"))
        assertTrue(fixed.contains(".stage>svg{grid-area:1/1"))
        assertTrue(fixed.contains("transform-box:fill-box"))
        assertTrue(fixed.contains(" y1=\"3\""))
        assertFalse(fixed.contains("<script>"))
        assertEquals(raw, chatHtmlDocuments(raw).single().source)
        assertEquals(null, ChatHtmlAnimationRecovery.recover(raw.replace(".wheel", "run(); .wheel")))
    }

    private val page = "<!doctype html><html lang=\"zh\"><body>鹈鹕 🚲</body></html>"

    @Test
    fun recognisesRawAndFencedDocumentsWithTheOriginalSource() {
        val raw = " \n$page\n"
        assertEquals(ChatHtmlDocument(raw, "HTML"), chatHtmlDocuments(raw).single())
        val markdown = "代码如下。\n```HTML file=index.html\r\n$page\r\n```\n离线打开即可。"
        assertEquals(ChatHtmlDocument("$page\r\n", "HTML"), chatHtmlDocuments(markdown).single())
    }

    @Test
    fun preservesOrderAndDoesNotCollectOtherLanguages() {
        val text = """
            ~~~svg
            <svg><circle r="8"/></svg>
            ~~~
            ```kotlin
            $page
            ```
            ```html
            <div>Panel</div>
            ```
        """.trimIndent()
        assertEquals(listOf("SVG", "HTML"), chatHtmlDocuments(text).map { it.kind })
    }

    @Test
    fun incompleteAndOrdinaryMessagesStayAsText() {
        for (content in listOf(
            "```html\n<div>\n```", "```html\n<div><span>unfinished</span>\n```",
            "2 < 3", "Hello <div>example</div>", "<html><body>unfinished", "<svg>",
            "```html\n$page\n", "```html\n<!doctype html><html><body>\n```",
            "```js\nconsole.log(123)\n```", "今天\n<details>注释</details>",
            "<html>" + "x".repeat(262144) + "</html>"
        )) {
            assertTrue(content.take(60), chatHtmlDocuments(content).isEmpty())
        }
    }

    @Test
    fun previewUsesFullAnswerEvenWhenTheMessageIsPaged() {
        val body = "<html>" + "汉".repeat(MESSAGE_RENDER_PAGE_CHARS + 1) + "</html>\n"
        assertEquals(body, chatHtmlDocuments("```html\n$body```").single().source)
    }

    @Test
    fun unfencedStreamingPageIsOneCodeBlockButDoesNotRunUntilFinished() {
        val writing = "<!DOCTYPE html>\n<html>\n<!-- heading -->\n\n  <p>Title</p>"
        val full = "$writing\n</html>\n"
        assertEquals(
            MarkdownBlock.Code("html", writing),
            standaloneChatMarkupBlock(writing, writing, streaming = true)
        )
        assertTrue(chatHtmlDocuments(writing).isEmpty())
        assertEquals(
            MarkdownBlock.Code("html", writing, copyCode = full),
            standaloneChatMarkupBlock(writing, full, streaming = false)
        )
        val svg = "\uFEFF<SVG viewBox=\"0 0 40 30\"></SVG>"
        assertEquals(MarkdownBlock.Code("svg", svg), standaloneChatMarkupBlock(svg, svg, false))
        for (text in listOf("# 普通文本", "~~~html\n$page\n~~~", "$page\n清单", "<html5>")) {
            assertEquals(null, standaloneChatMarkupBlock(text, text, streaming = false))
        }
    }

    @Test
    fun webViewCanLoadItsOwnPageAndEmbeddedDataOnly() {
        val encoded = chatPreviewPage(ChatHtmlDocument(page, "HTML"))
        assertTrue(isInlineChatPreviewResource("data:text/html;base64,$encoded", true, encoded))
        assertTrue(isInlineChatPreviewResource("about:srcdoc", false, encoded))
        assertTrue(isInlineChatPreviewResource("data:image/png;base64,AAAA", false, encoded))
        assertFalse(isInlineChatPreviewResource("data:text/html;base64,AAAA", true, encoded))
        for (url in listOf("https://example.org/", "content://example/", "file:///example.html")) {
            assertFalse(isInlineChatPreviewResource(url, true, encoded))
            assertFalse(isInlineChatPreviewResource(url, false, encoded))
        }
    }

    @Test
    fun generatedMarkupRemainsInsideOneOfflineFrame() {
        val source = "<html><body title=\"A &amp; B\"><svg></svg><script>1 < 2</script></body></html>"
        val encoded = chatPreviewPage(ChatHtmlDocument(source, "HTML"))
        val wrapper = Base64.getDecoder().decode(encoded).toString(Charsets.UTF_8)
        assertTrue(wrapper.contains("sandbox=\"allow-scripts\""))
        assertTrue(wrapper.contains("default-src 'none'"))
        assertTrue(wrapper.contains("connect-src 'none'"))
        assertTrue(wrapper.contains("form-action 'none'"))
        assertFalse(wrapper.contains("allow-same-origin"))
        assertFalse(wrapper.contains("<script>"))
        assertTrue(wrapper.contains("&lt;script>1 &lt; 2&lt;/script>"))
        assertTrue(wrapper.contains("title=&quot;A &amp;amp; B&quot;"))
    }
}
