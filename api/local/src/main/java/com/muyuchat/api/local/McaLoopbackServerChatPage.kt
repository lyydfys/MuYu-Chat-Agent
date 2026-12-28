package com.muyuchat.api.local

/** One offline, same-origin page. Only the fixed resources below can be served. */
internal fun mcaLocalApiChatPageHtml(): String = ChatPage.html

private object ChatPage {
    private fun resource(name: String): String =
        requireNotNull(javaClass.getResourceAsStream("/mca-web/$name")) { "Missing Web Chat resource: $name" }
            .bufferedReader(Charsets.UTF_8).use { it.readText() }

    val html by lazy {
        val libraries = listOf("markdown", "math", "highlight")
        val notices = libraries.joinToString("\n") { resource("vendor/$it.txt") }
            .replace("&", "&amp;").replace("<", "&lt;")
        val scripts = libraries.map { "vendor/$it.js" } + listOf("render.js", "chat.js")
        resource("index.html")
            .replace("<!--styles-->", "<style>" + resource("chat.css") + "</style>")
            .replace("<!--licenses-->", notices)
            .replace("<!--scripts-->", scripts.joinToString("\n") { "<script>" + resource(it) + "</script>" })
    }
}
