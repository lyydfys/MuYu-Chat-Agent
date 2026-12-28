package com.muyuchat.mca.agent.kernel

/**
 * Minimal zero-dependency JSON builder/escaper for MCAK v1 payloads.
 * Never converts 64-bit integer IDs through floating-point numbers.
 */
internal object AgentKernelJson {
    fun quote(value: String): String {
        val sb = StringBuilder(value.length + 2)
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) {
                    sb.append("\\u%04x".format(ch.code))
                } else {
                    sb.append(ch)
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }

    fun stringArray(items: List<String>): String =
        items.joinToString(prefix = "[", postfix = "]", separator = ",") { quote(it) }

    fun encodeGuiNode(
        index: Int,
        depth: Int,
        cls: String,
        text: String,
        desc: String,
        clickable: Boolean,
        input: Boolean,
        scrollable: Boolean,
        password: Boolean,
        redacted: Boolean,
        x: Int,
        y: Int,
        w: Int,
        h: Int
    ): String {
        // Sensitive nodes are redacted at the Kotlin boundary before crossing JNI (R02 / K09).
        val safeText = if (password || redacted) "" else text
        val safeDesc = if (password || redacted) "" else desc
        return buildString {
            append('{')
            append("\"index\":").append(index).append(',')
            append("\"depth\":").append(depth).append(',')
            append("\"cls\":").append(quote(cls)).append(',')
            append("\"text\":").append(quote(safeText)).append(',')
            append("\"desc\":").append(quote(safeDesc)).append(',')
            append("\"clickable\":").append(clickable).append(',')
            append("\"input\":").append(input).append(',')
            append("\"scrollable\":").append(scrollable).append(',')
            append("\"password\":").append(password).append(',')
            append("\"redacted\":").append(redacted).append(',')
            append("\"rect\":{\"x\":").append(x).append(",\"y\":").append(y)
                .append(",\"w\":").append(w).append(",\"h\":").append(h).append('}')
            append('}')
        }
    }
}
