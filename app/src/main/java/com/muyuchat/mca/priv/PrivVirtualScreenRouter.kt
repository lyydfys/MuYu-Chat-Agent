package com.muyuchat.mca.priv

import com.muyuchat.mca.agent.tools.AgentVirtualScreenOutcome
import com.muyuchat.mca.agent.tools.AgentVirtualScreenPort
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 虚拟屏的路由：**内置通道优先，外部特权服务后备**。
 *
 * 两条实现是同一个能力的两条路径，不是两个能力 —— 所以按 [AgentVirtualScreenPort] 的同一组
 * 方法对外，内部记住「这个会话最后落在哪条路径上」，后续的 see/tap/close 必须回到同一条路径，
 * 否则会去操作一块不存在的屏。
 *
 * 只在 `Unavailable` 时切换：`Failed` 说明这条路径**能用但这次没成**，直接换路径会把
 * 「参数错了」伪装成「通道不在」，用户永远看不到真正的错误。
 */
internal class PrivVirtualScreenRouter(
    private val embedded: AgentVirtualScreenPort,
    private val externalPrivilege: AgentVirtualScreenPort
) : AgentVirtualScreenPort {

    private val mutex = Mutex()
    private val backend = HashMap<String, AgentVirtualScreenPort>()

    override suspend fun status(sessionKey: String): AgentVirtualScreenOutcome = mutex.withLock {
        backend[sessionKey]?.status(sessionKey) ?: embedded.status(sessionKey)
    }

    override suspend fun open(
        sessionKey: String,
        packageName: String?,
        width: Int?,
        height: Int?,
        dpi: Int?,
        orientation: String?
    ): AgentVirtualScreenOutcome = mutex.withLock {
        val first = embedded.open(sessionKey, packageName, width, height, dpi, orientation)
        if (first !is AgentVirtualScreenOutcome.Unavailable) {
            backend[sessionKey] = embedded
            return@withLock first
        }
        val fallback = externalPrivilege.open(sessionKey, packageName, width, height, dpi, orientation)
        if (fallback !is AgentVirtualScreenOutcome.Unavailable) {
            backend[sessionKey] = externalPrivilege
            return@withLock fallback
        }
        // 两条都不可用：把内置那条的原因放前面。
        // 只回后备通道的原因会让模型/用户以为问题在外部特权服务，而真正该做的是启动内置通道。
        AgentVirtualScreenOutcome.Unavailable(
            "${first.reason}（作为后备的外部特权服务也不可用：${fallback.reason}）"
        )
    }

    override suspend fun see(sessionKey: String, waitMs: Long): AgentVirtualScreenOutcome =
        dispatch(sessionKey) { it.see(sessionKey, waitMs) }

    override suspend fun tap(sessionKey: String, x: Int, y: Int): AgentVirtualScreenOutcome =
        dispatch(sessionKey) { it.tap(sessionKey, x, y) }

    override suspend fun swipe(
        sessionKey: String,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Int
    ): AgentVirtualScreenOutcome =
        dispatch(sessionKey) { it.swipe(sessionKey, x1, y1, x2, y2, durationMs) }

    override suspend fun key(sessionKey: String, keyName: String): AgentVirtualScreenOutcome =
        dispatch(sessionKey) { it.key(sessionKey, keyName) }

    override suspend fun close(sessionKey: String): AgentVirtualScreenOutcome = mutex.withLock {
        val target = backend.remove(sessionKey)
        target?.close(sessionKey) ?: AgentVirtualScreenOutcome.Done("这个会话本来就没有在跑虚拟屏。")
    }

    private suspend fun dispatch(
        sessionKey: String,
        action: suspend (AgentVirtualScreenPort) -> AgentVirtualScreenOutcome
    ): AgentVirtualScreenOutcome {
        val target = mutex.withLock { backend[sessionKey] } ?: return unavailable()
        return action(target)
    }

    private fun unavailable(): AgentVirtualScreenOutcome =
        AgentVirtualScreenOutcome.Unavailable(
            "这块隐藏屏还没有建立：先 open 一次。内置通道未启动时，到「Agent 配置」里按引导卡" +
                "执行一次启动命令；外部特权服务只是后备。"
        )
}
