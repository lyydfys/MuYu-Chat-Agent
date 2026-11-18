package com.muyuchat.mca.priv

import java.io.File

/**
 * 内置特权通道的**线协议**（纯函数，不碰 IO）。
 *
 * 服务端见 `priv-server/src/PrivServer.java`：首帧 `AUTH <token>`，之后每行一条命令，
 * 响应为单行 UTF-8。`EXEC` 的参数是 base64(JSON 字符串数组)，响应是 base64(JSON{code,stdout,stderr})。
 *
 * 之所以把编解码单独拆出来：它是这条通道唯一**可被 JVM 单测覆盖**的部分，
 * socket 与文件编排只能靠真机验证，而协议错了真机也跑不通。
 */
internal object PrivProtocol {

    /** 固定回环端口。绑定 127.0.0.1，外部不可达。 */
    const val PORT: Int = 39001

    /** 服务端可以执行的命令（与 PrivServer.ALLOWED 保持一致）。 */
    val ALLOWED_COMMANDS: Set<String> = setOf(
        "input", "screencap", "am", "cmd", "dumpsys", "getprop", "id", "echo", "settings", "wm"
    )

    fun authLine(token: String): String = "AUTH $token"

    fun pingLine(): String = "PING"

    /** 参数里出现控制字符说明上游已经被污染，宁可直接拒绝也不要把它们塞进命令行。 */
    fun execLine(argv: List<String>): String? {
        if (argv.isEmpty()) return null
        if (argv.first() !in ALLOWED_COMMANDS) return null
        if (argv.any { arg -> arg.any { it.isISOControl() } }) return null
        return "EXEC " + java.util.Base64.getEncoder().encodeToString(jsonArray(argv).toByteArray(Charsets.UTF_8))
    }

    fun jsonArray(values: List<String>): String = buildString {
        append('[')
        values.forEachIndexed { index, value ->
            if (index > 0) append(',')
            append('"')
            value.forEach { ch ->
                when (ch) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> if (ch.code < 0x20) append(String.format("\\u%04x", ch.code)) else append(ch)
                }
            }
            append('"')
        }
        append(']')
    }

    /** 服务端对每条命令的响应。 */
    sealed interface Reply {
        /** `OK ...`；[payload] 是 `OK` 之后的内容（可能为空串）。 */
        data class Ok(val payload: String) : Reply

        /** `ERR <reason>`；[reason] 已去掉前缀。 */
        data class Err(val reason: String) : Reply
    }

    fun parseReply(line: String): Reply = when {
        line == "OK" -> Reply.Ok("")
        line.startsWith("OK ") -> Reply.Ok(line.substring(3))
        line == "ERR" -> Reply.Err("")
        line.startsWith("ERR ") -> Reply.Err(line.substring(4))
        else -> Reply.Err("malformed-reply")
    }

    /** `EXEC` 的响应体。 */
    data class ExecResult(val code: Int, val stdout: String, val stderr: String)

    /**
     * 解析 `EXEC` 响应。返回 `null` 表示结构不对 —— 调用方必须把它当成失败，
     * 绝不能把半个 JSON 当成命令输出交给模型。
     */
    fun decodeExec(payload: String): ExecResult? {
        val json = runCatching {
            String(java.util.Base64.getDecoder().decode(payload), Charsets.UTF_8)
        }.getOrNull() ?: return null
        val code = intField(json, "code") ?: return null
        val stdout = stringField(json, "stdout") ?: return null
        val stderr = stringField(json, "stderr") ?: return null
        return ExecResult(code, stdout, stderr)
    }

    private fun intField(json: String, name: String): Int? {
        val key = "\"$name\":"
        val start = json.indexOf(key)
        if (start < 0) return null
        var i = start + key.length
        while (i < json.length && json[i] == ' ') i++
        val begin = i
        if (i < json.length && json[i] == '-') i++
        while (i < json.length && json[i].isDigit()) i++
        return json.substring(begin, i).toIntOrNull()
    }

    private fun stringField(json: String, name: String): String? {
        val key = "\"$name\":\""
        val start = json.indexOf(key)
        if (start < 0) return null
        var i = start + key.length
        val out = StringBuilder()
        while (i < json.length) {
            when (val ch = json[i]) {
                '"' -> return out.toString()
                '\\' -> {
                    i++
                    if (i >= json.length) return null
                    when (val esc = json[i]) {
                        'n' -> out.append('\n'); 'r' -> out.append('\r'); 't' -> out.append('\t')
                        '"' -> out.append('"'); '\\' -> out.append('\\')
                        'u' -> {
                            if (i + 4 >= json.length) return null
                            val hex = json.substring(i + 1, i + 5)
                            out.append(hex.toIntOrNull(16)?.toChar() ?: return null)
                            i += 4
                        }
                        else -> out.append(esc)
                    }
                }
                else -> out.append(ch)
            }
            i++
        }
        return null
    }

    /**
     * 启动脚本：把服务端以 shell 身份拉起来。用户只需执行一次。
     *
     * 用 `nohup ... &` 而不是 `exec`：`exec` 会让服务端**接替 adb 的 shell 会话**，
     * 一旦 USB/无线调试断开，进程会跟着 SIGHUP 死掉。真机上是这么验出来的。
     */
    fun startScript(
        jarPath: String,
        tokenPath: String,
        proofPath: String,
        port: Int = PORT
    ): String = buildString {
        appendLine("#!/system/bin/sh")
        appendLine("# 由 MCA 生成：把内置特权通道以 shell 身份启动（只需执行一次）")
        appendLine("# 重新执行是安全的：旧进程还在时新进程会因端口占用直接退出。")
        appendLine("TOKEN=\$(cat $tokenPath)")
        appendLine("PROOF=\$(cat $proofPath)")
        appendLine("nohup app_process -Djava.class.path=$jarPath /system/bin com.muyuchat.mca.priv.PrivServer " +
            "--token \"\$TOKEN\" --proof \"\$PROOF\" --port $port > /dev/null 2>&1 &")
        appendLine("echo \"MCA 内置特权通道已启动（port $port）\"")
    }

    /**
     * 校验服务端的应答是不是「我们自己那个服务端」。
     *
     * 只校验客户端 token 是**单向**的：本机任何应用都可以抢在服务端之前绑住端口，
     * 我们的 App 一连接就会把 token 交出去。加一条只有读得到 `proof` 文件的进程才答得出的
     * 证明，双向认证才成立 —— 而那个文件只有本 App 与 shell 能读。
     */
    fun isAuthenticServer(reply: String, expectedProof: String): Boolean {
        if (expectedProof.length != 32) return false
        val prefix = "OK "
        if (!reply.startsWith(prefix)) return false
        val proof = reply.substring(prefix.length).trim()
        if (proof.length != expectedProof.length) return false
        var diff = 0
        for (i in proof.indices) diff = diff or (proof[i].code xor expectedProof[i].code)
        return diff == 0
    }

    /** 生成 32 位十六进制 token。 */
    fun newToken(random: java.security.SecureRandom = java.security.SecureRandom()): String {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        val sb = StringBuilder(32)
        bytes.forEach { b -> sb.append(String.format("%02x", b)) }
        return sb.toString()
    }
}