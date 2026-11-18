package com.muyuchat.mca.priv

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket

/**
 * 内置特权通道的客户端：连 127.0.0.1:39001，握手后发命令。
 *
 * 传输被抽成 [PrivTransport] 是为了让「状态机 + 错误映射」能在 JVM 上被测；
 * 真实 socket 只在 [SocketPrivTransport] 里出现，真机验证覆盖它。
 */
internal interface PrivTransport {
    /** 发一行、收一行；连接不可用返回 null。 */
    fun request(line: String): String?

    fun close()
}

private const val DEFAULT_TIMEOUT_MILLIS = 4_000

/**
 * 需要更久才能答复的命令：取帧要等服务端等到新帧（服务端上限 3 秒），建屏要等系统建虚拟屏。
 */
internal fun PrivProtocol.timeoutHintFor(line: String?): Int? = when {
    line == null -> null
    line.startsWith("VFRAME") -> 8_000
    line.startsWith("VCREATE") -> 8_000
    else -> null
}

internal class SocketPrivTransport(
    private val port: Int = PrivProtocol.PORT,
    private var timeoutMillis: Int = DEFAULT_TIMEOUT_MILLIS
) : PrivTransport {

    /**
     * 放宽读超时。
     *
     * 服务端的 `VFRAME` 最多要等 3 秒才有新帧，`VCREATE` 在真机上也要一两秒建屏；
     * 原来固定 1.5 秒会让这些命令**必然**超时，而超时又被上层翻译成「通道没在跑」。
     */
    fun withTimeout(millis: Int): SocketPrivTransport {
        timeoutMillis = millis
        socket?.soTimeout = millis
        return this
    }

    /** 最近一次连接失败的具体原因；`connect` 只返回布尔值，光有它无法排障。 */
    var lastConnectFailure: String? = null
        private set

    private var socket: Socket? = null
    private var reader: BufferedReader? = null
    private var writer: OutputStreamWriter? = null

    /**
     * 建连并完成**双向**握手；失败返回 false（不抛，调用方只需要「可用 / 不可用」）。
     *
     * 服务端必须回传 [expectedProof]，否则说明对面不是我们的服务端 —— 本机任何应用都能抢在
     * 服务端之前绑住这个回环端口；只校验客户端 token 的话，我们的 token 会先被对方拿走。
     */
    fun connect(token: String, expectedProof: String): Boolean {
        close()
        lastConnectFailure = null
        return try {
            val s = Socket()
            s.connect(InetSocketAddress("127.0.0.1", port), timeoutMillis)
            s.soTimeout = timeoutMillis
            val r = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
            val w = OutputStreamWriter(s.getOutputStream(), Charsets.UTF_8)
            w.write(PrivProtocol.authLine(token) + "\n")
            w.flush()
            val reply = r.readLine() ?: run {
                lastConnectFailure = "empty-handshake-reply"
                s.close()
                return false
            }
            if (!PrivProtocol.isAuthenticServer(reply, expectedProof)) {
                lastConnectFailure = "proof-mismatch:" + reply.take(40)
                s.close()
                return false
            }
            socket = s; reader = r; writer = w
            true
        } catch (failure: Throwable) {
            lastConnectFailure = failure.javaClass.simpleName + ":" + failure.message
            close()
            false
        }
    }

    override fun request(line: String): String? = try {
        val w = writer ?: return null
        w.write(line + "\n")
        w.flush()
        reader?.readLine()
    } catch (_: Throwable) {
        null
    }

    override fun close() {
        runCatching { socket?.close() }
        socket = null; reader = null; writer = null
    }
}

/**
 * 通道对外状态。
 *
 * [AwaitingStart] 是**正常且可操作**的状态：文件都就绪，只差用户执行一次启动脚本。
 * 把它跟 [Failed] 分开是刻意的 —— 前者要给「复制命令」按钮，后者要给错误原因。
 */
internal sealed interface PrivChannelState {
    /** 还没探测过。**不是错误**：把 NotStaged 当初始值会让用户先看到一条吓人的「重新安装」。 */
    data object Probing : PrivChannelState
    data object NotStaged : PrivChannelState
    data class AwaitingStart(val scriptPath: String) : PrivChannelState
    data object Ready : PrivChannelState
    data class Failed(val reason: String) : PrivChannelState
}

/** 命令执行结果；失败也带原因，绝不把半截输出当成成功。 */
internal sealed interface PrivExecOutcome {
    data class Ok(val code: Int, val stdout: String, val stderr: String) : PrivExecOutcome
    data class Unavailable(val reason: String) : PrivExecOutcome
    data class Rejected(val reason: String) : PrivExecOutcome
}

internal class EmbeddedPrivChannel(private val transport: PrivTransport) {

    fun status(staged: Boolean, scriptPath: String, token: String?): PrivChannelState {
        if (!staged) return PrivChannelState.NotStaged
        val probe = transport.request(PrivProtocol.pingLine()) ?: return PrivChannelState.AwaitingStart(scriptPath)
        return when (val reply = PrivProtocol.parseReply(probe)) {
            is PrivProtocol.Reply.Ok -> PrivChannelState.Ready
            is PrivProtocol.Reply.Err -> PrivChannelState.Failed(reply.reason)
        }
    }

    fun exec(argv: List<String>): PrivExecOutcome {
        val line = PrivProtocol.execLine(argv)
            ?: return PrivExecOutcome.Rejected("command-not-allowlisted")
        val raw = transport.request(line)
            ?: return PrivExecOutcome.Unavailable("channel-not-running")
        return when (val reply = PrivProtocol.parseReply(raw)) {
            is PrivProtocol.Reply.Err -> PrivExecOutcome.Rejected(reply.reason)
            is PrivProtocol.Reply.Ok -> PrivProtocol.decodeExec(reply.payload)
                ?.let { PrivExecOutcome.Ok(it.code, it.stdout, it.stderr) }
                ?: PrivExecOutcome.Unavailable("malformed-response")
        }
    }
}