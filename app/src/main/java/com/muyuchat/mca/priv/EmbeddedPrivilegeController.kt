package com.muyuchat.mca.priv

import java.io.File

/**
 * 内置特权通道的**控制器**：把「落盘 → 连上 → 执行」这三步收在一个可测对象里。
 *
 * 分工刻意保持清晰：
 * - [PrivServerStaging] 只负责文件（纯函数）；
 * - [EmbeddedPrivChannel] 只负责协议与结果映射（吃 [PrivTransport]）；
 * - 本类只负责**生命周期与懒连接**：第一次真正需要执行时才去连，连不上时把「该执行启动脚本」
 *   这件事原样告诉上层，而不是伪装成执行失败。
 *
 * `assetBytes` 与 `transportFactory` 都是注入的：前者让单测不必碰 Android 资源，
 * 后者让单测可以用假连接覆盖「已就绪 / 未启动 / 掉线重连」三种路径。
 *
 * ## 并发
 *
 * 所有公开方法都是 `@Synchronized`：设置页每 2 秒轮询一次状态，而 Agent 的一次 run 可能同时在
 * 下发命令；如果两个线程同时走「探活 → 重连」，会各自建一条连接并且互相覆盖 `connected`，
 * 留下一条没人关的 socket。串行化之后这条通道的行为是可预测的（每次只可能有一条活跃连接）。
 * 这条通道上的命令都是短命的小请求，串行化带来的开销可以忽略。
 */
internal class EmbeddedPrivilegeController(
    private val baseDir: File,
    private val assetBytes: () -> ByteArray?,
    private val transportFactory: () -> PrivTransport,
    private val reconnect: () -> PrivTransport? = { null }
) {

    @Volatile
    private var layout: PrivServerStaging.Layout? = null

    @Volatile
    private var connected: PrivTransport? = null

    /** 把服务端落到磁盘（幂等）。asset 缺失时返回 null，由上层报「安装包不完整」。 */
    @Synchronized
    fun ensureStaged(): PrivServerStaging.Layout? {
        layout?.let { if (PrivServerStaging.isStaged(it)) return it }
        val bytes = assetBytes() ?: return null
        val staged = PrivServerStaging.stage(baseDir, bytes)
        layout = staged
        return staged
    }

    /** 当前状态；不会抛异常。 */
    @Synchronized
    fun refresh(): PrivChannelState {
        val staged = ensureStaged() ?: return PrivChannelState.NotStaged
        val transport = connected ?: transportFactory()
        connected = transport
        val state = EmbeddedPrivChannel(transport).status(
            staged = PrivServerStaging.isStaged(staged),
            scriptPath = staged.script.absolutePath,
            token = staged.token.readText().trim()
        )
        if (state !is PrivChannelState.Ready) {
            runCatching { transport.close() }
            connected = null
        }
        return state
    }

    /** 用户要执行的那条命令（M3 的「复制命令」按钮读它）。 */
    @Synchronized
    fun startCommandScript(): String? = ensureStaged()?.script?.absolutePath

    @Synchronized
    fun exec(argv: List<String>): PrivExecOutcome {
        if (ensureStaged() == null) return PrivExecOutcome.Unavailable("asset-missing")
        // 连接可能在上一次调用之后死掉（用户手动杀掉服务端、被系统回收）。
        // 探活与「重连一次」统一放在 ensureConnected 里，避免两处各写一份。
        val transport = ensureConnected()
            ?: return PrivExecOutcome.Unavailable("channel-not-running")
        val outcome = EmbeddedPrivChannel(transport).exec(argv)
        if (outcome is PrivExecOutcome.Unavailable) {
            runCatching { transport.close() }
            connected = null
        }
        return outcome
    }

    /**
     * 发一条**原始协议命令**（`VCREATE` / `VFRAME` 之类），返回服务端的响应。
     *
     * 与 [exec] 分开：`exec` 走的是「argv + 白名单」那条更窄的路，这里给需要自定义命令的
     * 调用方（虚拟屏端口）用。连接不可用时返回 `ERR channel-not-running`，而不是抛异常。
     */
    @Synchronized
    fun command(line: String): PrivProtocol.Reply {
        if (ensureStaged() == null) return PrivProtocol.Reply.Err("asset-missing")
        val hint = PrivProtocol.timeoutHintFor(line)

        // 先复用现有连接**直接发**：探测（PING）只是给状态页用的，命令不该为它多付一次往返
        // （真机上正是这次多余的探测在负载高时超时，把「命令能跑」误报成「通道没在跑」）。
        connected?.let { existing ->
            (existing as? SocketPrivTransport)?.let { if (hint != null) it.withTimeout(hint) }
            val raw = existing.request(line)
            if (raw != null) return PrivProtocol.parseReply(raw)
            runCatching { existing.close() }
            connected = null
        }

        // 再新建一条连接重试一次
        val fresh = transportFactory()
        connected = fresh
        (fresh as? SocketPrivTransport)?.let { if (hint != null) it.withTimeout(hint) }
        val raw = fresh.request(line)
        if (raw != null) return PrivProtocol.parseReply(raw)
        runCatching { fresh.close() }
        connected = null
        return PrivProtocol.Reply.Err("channel-not-running: probe-timeout-or-closed")
    }

    /** 复用探活 + 重连一次的逻辑；拿不到可用连接时返回 null。 */
    private fun ensureConnected(): PrivTransport? {
        val staged = ensureStaged() ?: return null
        val token = staged.token.readText().trim()
        connected?.let { existing ->
            val probe = EmbeddedPrivChannel(existing).status(true, staged.script.absolutePath, token)
            if (probe == PrivChannelState.Ready) return existing
            runCatching { existing.close() }
            connected = null
        }
        val fresh = transportFactory()
        connected = fresh
        val probe = EmbeddedPrivChannel(fresh).status(true, staged.script.absolutePath, token)
        if (probe == PrivChannelState.Ready) return fresh
        runCatching { fresh.close() }
        connected = null
        return null
    }

    @Synchronized
    fun close() {
        runCatching { connected?.close() }
        connected = null
    }
}