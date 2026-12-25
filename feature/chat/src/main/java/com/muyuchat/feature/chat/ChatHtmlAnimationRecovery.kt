package com.muyuchat.feature.chat

/** Narrow fallback for a model putting CSS rules directly in a JS reduced-motion branch.
 * Never evaluate the script, edit the message, or load any resources outside the sandbox. */
internal object ChatHtmlAnimationRecovery {
    private val comments = Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL)
    private val motion = Regex("""^const\s+(\w+)\s*=\s*window\.matchMedia\(['"]\(prefers-reduced-motion:\s*reduce\)['"]\)\.matches;\s*if\s*\(!\1\)\s*\{""")
    private val alternative = Regex("""}\s*else\s*\{""")
    private val cssStart = Regex("""^[.#][\w-]+[^{};]*\{\s*animation\s*:""")
    private val layerContainer = Regex("""<div\s+class="([\w-]+)"[^>]*>""")

    fun recover(source: String): String? {
        if ("@keyframes" !in source || "prefers-reduced-motion" !in source) return null
        val start = source.indexOf("<script>")
        if (start < 0 || start != source.lastIndexOf("<script>")) return null
        val end = source.indexOf("</script>", start)
        if (end < 0) return null
        val body = comments.replace(source.substring(start + 8, end), "").trim()
        val branch = motion.find(body) ?: return null
        val parts = alternative.split(body.substring(branch.range.last + 1), limit = 2)
        if (parts.size != 2 || !parts.last().endsWith('}')) return null
        val animation = parts.first().trim()
        val reduced = parts.last().dropLast(1).trim()
        if (!cssStart.containsMatchIn(animation) || "@keyframes" !in animation ||
            !Regex("""\*\s*\{\s*animation\s*:\s*none\s*(!important)?;?\s*}""").matches(reduced) ||
            ('<' in animation || '>' in animation || '\\' in animation) ||
            "url(" in animation.lowercase() || "@import" in animation.lowercase()
        ) return null
        val layers = layerStyle(source.substring(0, start))
        val css = animation.replace(Regex("""transform-origin\s*:\s*center\s*;"""),
            "transform-box:fill-box;transform-origin:center;")
        val style = "<style>$layers@media (prefers-reduced-motion:no-preference){$css}" +
            "@media (prefers-reduced-motion:reduce){$reduced}</style>"
        val fixed = source.replaceRange(start, end + "</script>".length, style)
        // An SVG line uses x1/y1. A stray cx/cy is ignored by browsers and anchors it to zero.
        return Regex("""<line\s+[^<>]+>""").replace(fixed) { match ->
            var line = match.value
            for (axis in listOf("x", "y")) {
                if (" ${axis}1=" !in line && " ${axis}2=" in line) {
                    line = line.replace(" c$axis=", " ${axis}1=")
                }
            }
            line
        }
    }

    private fun layerStyle(page: String): String {
        val div = layerContainer.find(page) ?: return ""
        val name = div.groupValues[1]
        val rules = page.substringAfter(".$name {", "").substringBefore('}')
        if ("aspect-ratio:" !in rules || "overflow: hidden" !in rules || "display:" in rules) return ""
        val inner = page.substring(div.range.last + 1).substringBefore("</div>")
        val views = Regex("""<svg\b[^>]*\bviewBox="([^"]+)"""").findAll(inner).map { it.groupValues[1] }.toList()
        if (views.size != 2 || views[0] != views[1]) return ""
        return ".$name{display:grid;grid-template:100%/100%}.$name>svg{grid-area:1/1;width:100%;height:100%}"
    }
}
