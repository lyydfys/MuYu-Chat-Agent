package com.muyuchat.mca.priv

import android.content.Context

/**
 * 内置特权通道的 Android 入口（薄壳）。
 *
 * 只有三件事是 Android 特有的：asset 读取、外部私有目录、以及一个进程内单例。
 * 其余全部在 [EmbeddedPrivilegeController] 里，并可被 JVM 单测覆盖。
 *
 * 所有方法都**不抛异常**：通道只是增强，没有它 `device.screen` 的无障碍路径照常可用。
 */
internal object McaPrivilegedChannelAccess {

    private const val ASSET_PATH = "priv/mca-priv.jar"
    private const val TAG = "MCA-PRIV"

    @Volatile
    private var controller: EmbeddedPrivilegeController? = null

    /** 最近一次连接失败的原因；排障与「告诉用户为什么」都用它。 */
    @Volatile
    private var lastConnectFailure: String? = null

    @Synchronized
    private fun controller(context: Context): EmbeddedPrivilegeController {
        controller?.let { return it }
        val app = context.applicationContext
        // 外部私有目录：本 App 与 shell 都能读写，正是启动脚本要引用的位置。
        // 拿不到时退回内部目录（此时启动脚本对 shell 不可达，状态会如实停在 AwaitingStart）。
        val base = app.getExternalFilesDir(null) ?: app.filesDir
        val created = EmbeddedPrivilegeController(
            baseDir = base,
            assetBytes = {
                runCatching { app.assets.open(ASSET_PATH).use { it.readBytes() } }.getOrNull()
            },
            transportFactory = {
                val transport = SocketPrivTransport()
                val layout = PrivServerStaging.layout(base)
                val token = runCatching { layout.token.readText().trim() }.getOrNull()
                val proof = runCatching { layout.proof.readText().trim() }.getOrNull()
                if (token == null || proof == null) {
                    lastConnectFailure = "secret-files-missing"
                } else if (!transport.connect(token, proof)) {
                    lastConnectFailure = transport.lastConnectFailure ?: "connect-rejected"
                } else {
                    lastConnectFailure = null
                }
                transport
            }
        )
        controller = created
        return created
    }

    /**
     * 只把服务端文件落到磁盘，**不建连接**。供应用启动时调用。
     *
     * 与 [state] 分开是刻意的：启动阶段没有任何理由去探活（那会尝试连一个还没启动的服务端），
     * 而用户要的只是「命令里的那个文件确实在」。
     */
    fun prepare(context: Context) {
        runCatching { controller(context).ensureStaged() }
    }

    /** 当前状态。必须在 IO 线程调用（会做一次 1.5s 超时的探活）。 */
    fun state(context: Context): PrivChannelState =
        runCatching { controller(context).refresh() }
            .getOrDefault(PrivChannelState.Failed("probe-exception"))

    /** 用户要执行的启动脚本路径；未装配时为 null。 */
    fun startScriptPath(context: Context): String? =
        runCatching { controller(context).startCommandScript() }.getOrNull()

    /** 发一条原始协议命令（虚拟屏端口用）。**主线程调用会被自动挪到 IO**。 */
    fun command(context: Context, line: String): PrivProtocol.Reply = offMain {
        commandOnCallingThread(context, line)
    }

    private fun commandOnCallingThread(context: Context, line: String): PrivProtocol.Reply {
        val reply = runCatching { controller(context).command(line) }
            .getOrElse { failure ->
                lastConnectFailure = failure.javaClass.simpleName + ":" + failure.message
                android.util.Log.w(TAG, "command failed: $line", failure)
                return PrivProtocol.Reply.Err("probe-exception")
            }
        if (reply is PrivProtocol.Reply.Err && reply.reason == "channel-not-running") {
            val detail = lastConnectFailure ?: "connect-rejected"
            android.util.Log.w(TAG, "channel not running: $detail (line=$line)")
            return PrivProtocol.Reply.Err("channel-not-running: $detail")
        }
        return reply
    }

    /** 经内置通道执行一条命令（argv）。**主线程调用会被自动挪到 IO**。 */
    fun exec(context: Context, argv: List<String>): PrivExecOutcome = offMain {
        runCatching { controller(context).exec(argv) }
            .getOrDefault(PrivExecOutcome.Unavailable("probe-exception"))
    }

    /**
     * 主线程护栏。
     *
     * 这条通道全是 socket 调用，而 Android 默认禁止主线程网络访问（StrictMode
     * `NetworkOnMainThreadException`）。工具执行路径里有的地方仍在主线程上调用它，
     * 结果异常被 `runCatching` 吞成一个「通道没在跑」的假象 —— 真机 2026-11-18 上
     * 模型据此判断「特权通道未启动」，用户按提示去开通道也永远不会好。
     * 宁可把最多一次 1.5s 的探活阻塞在主线程，也不要给出错误原因。
     */
    private fun <T> offMain(block: () -> T): T =
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) { block() }
        } else {
            block()
        }
}