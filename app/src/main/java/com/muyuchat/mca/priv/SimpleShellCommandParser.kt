package com.muyuchat.mca.priv

/**
 * 把「一条简单 shell 命令」拆成 argv —— 拒绝一切 shell 元字符。
 *
 * ## 为什么需要它
 *
 * 上层（`DshShellInvocation`）传下来的是**一整条命令字符串**，而内置通道只接受 argv
 * （见 `priv-server/src/PrivServer.java` 的白名单设计）。如果在这里直接交给 `sh -c`，
 * 那条通道就退化成了「任意 shell」，白名单也就失去意义。
 *
 * 所以：只支持「引号 + 空白」的命令行语法，遇到 `| & ; < > $ ` ( ) { } * ? ~ \` 一律返回 null。
 * 现有调用方（`input -d N tap x y`、`screencap -p`）全部落在这个子集里。
 */
internal object SimpleShellCommandParser {

    private const val FORBIDDEN = "|&;<>$`(){}*?~\\"

    /** 解析成功返回 argv；含元字符、空命令或引号不闭合时返回 null。 */
    fun split(command: String): List<String>? {
        val trimmed = command.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.any { it in FORBIDDEN }) return null
        // 换行在 shell 里是命令分隔符：放行它就等于允许一次下发两条命令。
        // 其余控制字符同样拒绝；只把空格与制表符当作参数分隔。
        if (trimmed.any { it.isISOControl() && it != '\t' }) return null

        val argv = ArrayList<String>()
        val current = StringBuilder()
        var inSingle = false
        var inDouble = false
        var hasToken = false

        var i = 0
        while (i < trimmed.length) {
            val ch = trimmed[i]
            when {
                inSingle -> {
                    if (ch == '\'') inSingle = false else current.append(ch)
                }
                inDouble -> {
                    if (ch == '"') inDouble = false else current.append(ch)
                }
                ch == '\'' -> { inSingle = true; hasToken = true }
                ch == '"' -> { inDouble = true; hasToken = true }
                ch.isWhitespace() -> {
                    if (hasToken) { argv += current.toString(); current.setLength(0); hasToken = false }
                }
                else -> { current.append(ch); hasToken = true }
            }
            i++
        }
        if (inSingle || inDouble) return null
        if (hasToken) argv += current.toString()
        if (argv.isEmpty()) return null
        if (argv.any { arg -> arg.any { it.isISOControl() } }) return null
        return argv
    }
}