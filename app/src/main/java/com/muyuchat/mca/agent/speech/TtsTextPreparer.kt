package com.muyuchat.mca.agent.speech

/**
 * 把一条要朗读的助手回复整理成**适合听**的文本。
 *
 * ## 为什么需要它
 *
 * 模型回复里大量出现 Markdown：围栏代码块、行内代码、链接、表格、列表符号、
 * 标题井号。逐字念出来是这样的：
 *
 * > 井号 井号 用法 反引号 反引号 反引号 kotlin 换行 val x 等于 1 …
 *
 * 听起来毫无意义。朗读前必须把这些符号拿掉，并把"读不出来的东西"替换成
 * 一句**说得出口**的话（例如代码块读作"代码略"）。
 *
 * ## 边界
 *
 * 这是**纯函数、无 Android 依赖**，因此可以在 JVM 单测里逐条验证；
 * 真正调用 `android.speech.tts.TextToSpeech` 的部分在 [ChatTtsSpeaker]。
 */
object TtsTextPreparer {

    /** 朗读文本的上限：超长回复不该让引擎排队几分钟。 */
    const val MAX_SPEAK_CHARS: Int = 2_000

    private val FENCED_CODE = Regex("(?s)```.*?```")
    private val INLINE_CODE = Regex("`([^`\n]{1,200})`")
    private val IMAGE = Regex("!\\[([^\\]]*)]\\([^)]*\\)")
    private val LINK = Regex("\\[([^\\]]+)]\\([^)]*\\)")
    private val BARE_URL = Regex("https?://\\S+")
    private val HEADING = Regex("(?m)^#{1,6}\\s*")
    private val LIST_MARKER = Regex("(?m)^\\s*[-*+]\\s+")
    private val ORDERED_MARKER = Regex("(?m)^\\s*\\d+[.)]\\s+")
    private val TABLE_RULE = Regex("(?m)^\\s*\\|?\\s*:?-{3,}.*$")
    private val TABLE_PIPE = Regex("\\s*\\|\\s*")
    private val EMPHASIS = Regex("(\\*\\*|__|\\*|_|~~)")
    private val BLOCKQUOTE = Regex("(?m)^\\s*>\\s?")
    private val HTML_TAG = Regex("<[^>]{1,120}>")
    private val MULTI_SPACE = Regex("[ \\t]{2,}")
    private val MULTI_NEWLINE = Regex("\n{3,}")

    /**
     * 整理文本。返回值**可能为空字符串**（例如整条回复只有一个代码块），
     * 调用方据此决定是否调用朗读 —— 空串不朗读比朗读空白更合理。
     */
    fun prepare(raw: String, codePlaceholder: String = "代码略"): String {
        if (raw.isBlank()) return ""
        var text = raw

        // 顺序有讲究：先处理围栏代码块（它可能包含看起来像链接/标题的行），
        // 再处理行内元素。
        text = FENCED_CODE.replace(text, " $codePlaceholder ")
        text = IMAGE.replace(text, "$1")
        text = LINK.replace(text, "$1")
        text = BARE_URL.replace(text, "链接")
        text = INLINE_CODE.replace(text, "$1")
        text = TABLE_RULE.replace(text, "")
        text = HEADING.replace(text, "")
        text = BLOCKQUOTE.replace(text, "")
        text = LIST_MARKER.replace(text, "")
        text = ORDERED_MARKER.replace(text, "")
        text = TABLE_PIPE.replace(text, "，")
        text = HTML_TAG.replace(text, "")
        text = EMPHASIS.replace(text, "")

        text = MULTI_SPACE.replace(text, " ")
        text = MULTI_NEWLINE.replace(text, "\n\n")
        text = text.lines().joinToString("\n") { it.trim() }.trim()

        if (text.length > MAX_SPEAK_CHARS) {
            text = text.take(MAX_SPEAK_CHARS).trimEnd() + "…"
        }
        return text
    }
}
