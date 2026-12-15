package com.muyuchat.feature.chat

import java.util.Base64

/** Preview is a disposable projection. Copy always uses the original, complete source. */
internal data class ChatHtmlDocument(val source: String, val kind: String)

private const val MAX_PREVIEW_CHARS = 256 * 1024
private val documentStart = Regex("""^<(?:!doctype\s+html\b|html\b)""", RegexOption.IGNORE_CASE)
private val svgStart = Regex("""^<svg\b""", RegexOption.IGNORE_CASE)
private val htmlExtension = setOf("html", "htm", "html5")
private val fragmentStart = Regex(
    """^<(body|div|main|section|canvas|style|article|header|p|button|h[1-6])(?=[\s>])""",
    RegexOption.IGNORE_CASE
)

internal fun mayContainChatHtml(content: String): Boolean =
    content.length <= MAX_PREVIEW_CHARS && '<' in content

internal fun chatHtmlDocuments(content: String): List<ChatHtmlDocument> {
    if (!mayContainChatHtml(content)) return emptyList()
    val raw = content.trim().removePrefix("\uFEFF").trimStart()
    documentKind(raw)?.let { return listOf(ChatHtmlDocument(content, it)) }
    if ("```" !in content && "~~~" !in content) return emptyList()
    return parseChatMarkdownSource(content).filterIsInstance<ChatMarkdownSource.Code>().mapNotNull { block ->
        if (!block.closed) return@mapNotNull null
        val language = block.language?.lowercase()
        if (!language.isNullOrBlank() && language !in htmlExtension && language != "svg" && language != "xml") {
            return@mapNotNull null
        }
        val body = block.code.trim().removePrefix("\uFEFF").trimStart()
        val kind = documentKind(body) ?: when {
            language in htmlExtension && hasClosedFragment(body) -> "HTML"
            else -> return@mapNotNull null
        }
        ChatHtmlDocument(block.code, kind)
    }
}

private fun hasClosedFragment(body: String): Boolean {
    val root = fragmentStart.find(body)?.groupValues?.get(1) ?: return false
    return body.endsWith('>') && body.contains("</$root>", ignoreCase = true)
}

/** Keep unfenced documents together as code, even before their first closing tag arrives. */
internal fun standaloneChatMarkupBlock(
    visible: String,
    fullContent: String,
    streaming: Boolean
): MarkdownBlock.Code? {
    // This check also runs for normal Markdown. Never scan a growing answer for an end tag.
    val prefix = fullContent.take(96).trimStart().removePrefix("\uFEFF").trimStart()
    val language = when {
        documentStart.containsMatchIn(prefix) -> "html"
        svgStart.containsMatchIn(prefix) -> "svg"
        else -> return null
    }
    if (!streaming && !fullContent.trimEnd().endsWith("</$language>", ignoreCase = true)) return null
    return MarkdownBlock.Code(language, visible, copyCode = fullContent)
}

private fun documentKind(body: String): String? = when {
    documentStart.containsMatchIn(body) && body.endsWith("</html>", ignoreCase = true) -> "HTML"
    svgStart.containsMatchIn(body) && body.endsWith("</svg>", ignoreCase = true) -> "SVG"
    else -> null
}

internal fun isInlineChatPreviewResource(url: String, mainFrame: Boolean, page: String): Boolean {
    if (mainFrame) return url == "data:text/html;base64,$page"
    return url == "about:srcdoc" || url == "about:blank" || url.startsWith("data:")
}

// The frame has an opaque origin. Neither the parent nor the generated document can load
// external resources. Inline code is confined to the frame and has no native bridge.
private const val RESOURCE_POLICY =
    "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; " +
        "img-src data:; font-src data:; media-src data:; base-uri 'none'; form-action 'none'; " +
        "connect-src 'none'; object-src 'none'; worker-src 'none'"

internal fun chatPreviewPage(document: ChatHtmlDocument): String {
    val source = if (document.kind == "SVG") {
        "<style>html,body{margin:0;height:100%}body>svg{width:100%;height:100%;display:block}</style>" +
            document.source
    } else document.source
    val frame = """<!doctype html><meta charset="utf-8"><meta http-equiv="Content-Security-Policy" content="$RESOURCE_POLICY; frame-src 'none'">$source"""
    val escaped = frame.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;")
    val html = """
        <!doctype html><html><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <meta http-equiv="Content-Security-Policy" content="$RESOURCE_POLICY; frame-src 'self' about:">
        <style>html,body,iframe{border:0;margin:0;width:100%;height:100%;display:block}</style>
        </head><body><iframe sandbox="allow-scripts" referrerpolicy="no-referrer"
        title="${document.kind}" srcdoc="$escaped"></iframe></body></html>
    """.trimIndent()
    return Base64.getEncoder().encodeToString(html.toByteArray(Charsets.UTF_8))
}
