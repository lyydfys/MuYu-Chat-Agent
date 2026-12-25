package com.muyuchat.core.engine

/** Only explicit single-page requests may stop on markup. Never inspect hidden reasoning. */
internal class HtmlOnlyCompletion private constructor() {
    private val output = StringBuilder()
    private var disabled = false
    var complete = false
        private set

    fun accept(delta: String): String {
        if (complete) return ""
        if (disabled || delta.isEmpty()) return delta
        val before = output.length
        if (before + delta.length > 262144) {
            disabled = true
            return delta
        }
        output.append(delta)
        if ('>' !in delta && '\u0060' !in delta) return delta
        val tail = output.substring((before - 50).coerceAtLeast(0))
        if (!end.containsMatchIn(tail)) return delta
        val opening = start.find(output) ?: return delta
        val fenced = opening.groupValues[1].isNotEmpty()
        val closing = (if (fenced) fenceEnd else end).findAll(output, opening.range.last + 1)
            .firstOrNull { match ->
                val prefix = output.substring(0, match.range.first)
                rawTextTags.none { (open, close) ->
                    prefix.lastIndexOf(open, ignoreCase = true) > prefix.lastIndexOf(close, ignoreCase = true)
                }
            } ?: return delta
        val finish = closing.range.last + 1
        if (finish <= before) return delta
        complete = true
        return delta.take(finish - before)
    }

    companion object {
        private val rawTextTags = listOf("<script" to "</script", "<style" to "</style",
            "<textarea" to "</textarea", "<!--" to "-->")
        private val instruction = Regex(
            """(?:^|[\s，。；,;！!])(?:只(?:需|要)?(?:输出|返回|给出)\s*(?:完整的?)?\s*html\s*(?:代码)?|(?:return|output)\s+(?:only\s+(?:the\s+)?(?:complete\s+)?html|html\s+only))[。.!！\s]*$""",
            RegexOption.IGNORE_CASE
        )
        private val start = Regex("""^\s*(\u0060{3}(?:html)?\s+)?(?:<!doctype\s+html\b|<html\b)""", RegexOption.IGNORE_CASE)
        private val end = Regex("""</body\s*>\s*</html\s*>""", RegexOption.IGNORE_CASE)
        private val fenceEnd = Regex(end.pattern + """\s*\u0060{3}""", RegexOption.IGNORE_CASE)

        fun forPrompt(text: String): HtmlOnlyCompletion? =
            if (instruction.containsMatchIn(text))
                HtmlOnlyCompletion() else null
    }
}
