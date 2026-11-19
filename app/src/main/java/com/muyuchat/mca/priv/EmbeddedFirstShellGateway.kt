package com.muyuchat.mca.priv

import com.muyuchat.mca.agent.tools.ShellDisplayGateway

/**
 * 把内置特权通道接到虚拟屏端口的**命令通道**上。
 *
 * M1 的边界要写清楚：**建屏仍然走 Shizuku**（createDisplay/startApp/destroyDisplay 需要那个
 * 常驻在 shell 进程里的 AIDL 服务），这里只接管 `runShellCommand` —— 也就是
 * `input -d N tap ...` 这类注入。等到 M2 把建屏也搬到内置服务端，这个装饰器会自然变成主通道。
 *
 * 为什么现在就要接：`input -d` 只有 shell 身份能带 `-d` 参数；App 自己跑的进程即使有虚拟屏，
 * 也无法把输入定向到那块屏。命令通道能走内置通道，就少一个「必须装 Shizuku」的理由。
 */
internal class EmbeddedFirstShellGateway(
    private val shizuku: ShellDisplayGateway,
    private val embeddedAvailable: () -> Boolean,
    private val embeddedRun: (String) -> Int
) : ShellDisplayGateway {

    override fun runShellCommand(command: String): Int {
        if (!embeddedAvailable()) return shizuku.runShellCommand(command)
        val code = embeddedRun(command)
        // 内置通道失败（未启动、被回收）时退回 Shizuku：两条路径是同一能力的两个实现，
        // 不应该因为一条暂时不可用就让整条命令失败。
        return if (code == 0) code else shizuku.runShellCommand(command)
    }

    override fun createDisplay(surface: Any, width: Int, height: Int, dpi: Int): Int =
        shizuku.createDisplay(surface, width, height, dpi)

    override fun startApp(displayId: Int, packageName: String, componentName: String): Int =
        shizuku.startApp(displayId, packageName, componentName)

    override fun destroyDisplay(displayId: Int) = shizuku.destroyDisplay(displayId)

    override fun isAlive(): Boolean = shizuku.isAlive()
}