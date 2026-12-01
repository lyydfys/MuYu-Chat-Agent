package com.muyuchat.core.agent.runtime.run

/**
 * 设备资源互斥锁的纯逻辑原语：按**资源键**串行化。
 *
 * ## 为什么需要它
 *
 * 单执行槽只能保证"同一时刻只跑一个 run"，但**一个 run 内部**仍可能并发触碰同一块设备资源
 * （批量工具调用会重叠执行，`AgentPromptedLoopCoordinator.MAX_BATCH_CALLS` 允许 ≤4 个并行）。
 * 两个并发调用同时点同一屏幕，会互相打断对方 —— 这是 Mika 用 per-App 排队解决的问题，
 * 也是将来放开多 run 并发的前置条件（见 `docs/adr/0013-agent-multi-task-concurrency.md` §6）。
 *
 * ## 为什么先只做原语、不接线
 *
 * 接线要动 `AgentToolExecutionPipeline`、审批冻结链路与取消路径，并且必须回答"run 被停止时
 * 锁如何释放"。在没有真机验证窗口时把这层接到执行链上，风险远大于收益。所以本类只提供
 * 可单独测试的语义，接线是独立切片。
 *
 * ## 语义
 *
 * - **键级互斥**：同一 [ResourceKey] 同时只允许一个持有者；
 * - **可重入**：同一 `ownerId` 再次申请同一键不需要排自己，直接计数 +1；
 * - **幂等释放**：重复释放不抛异常；释放不持有的键是无副作用的空操作（调用方可能在
 *   `finally` 里统一释放，不能因此中断清理）；
 * - **可解释的失败**：拿不到锁返回 [Acquire.Busy] 并给出当前持有者，而不是静默排队——
 *   调用方据此把 run 转成 `WAITING_RESOURCE`（该状态与 `RESOURCE_BUSY` 事件都已存在）。
 *
 * 线程安全：所有读写在同一把 monitor 上，与运行时其余 owner 状态一致。**不阻塞等待**：
 * 这是纯判定原语，"等一等再试"由调用方按自己的超时策略决定（`RESOURCE_WAIT_TIMEOUT` 已存在）。
 */
class AgentDeviceResourceLock {

    /** 一次设备资源申请：键 + 谁在申请。 */
    data class ResourceKey(val kind: String, val target: String)

    /** 申请结果。Busy 携带持有者，便于日志与"谁在用它"的用户文案。 */
    sealed interface Acquire {
        data class Granted(val reentrant: Boolean) : Acquire
        data class Busy(val heldBy: String) : Acquire
    }

    private data class Holder(val ownerId: String, var depth: Int)

    private val lock = Any()
    private val holders = HashMap<ResourceKey, Holder>()

    /**
     * 申请 [key]；成功返回 [Acquire.Granted]（可重入时 `reentrant = true`）。
     *
     * 不阻塞、不排队：拿不到就如实说"被谁占着"。
     */
    fun acquire(key: ResourceKey, ownerId: String): Acquire = synchronized(lock) {
        val holder = holders[key]
        when {
            holder == null -> {
                holders[key] = Holder(ownerId, 1)
                Acquire.Granted(reentrant = false)
            }
            // 同一 owner 重入：计数 +1，不把自己挡在外面。
            holder.ownerId == ownerId -> {
                holder.depth += 1
                Acquire.Granted(reentrant = true)
            }
            else -> Acquire.Busy(heldBy = holder.ownerId)
        }
    }

    /**
     * 释放 [key]（[ownerId] 必须与申请者一致）。
     *
     * 幂等且静默：不持有、键不存在、持有者是别人 —— 全部是无副作用的空操作。理由很实际：
     * 调用方通常在 `finally` 里释放，此时锁可能已被 run 终止路径释放过；抛异常会把清理本身
     * 变成新的失败点。
     */
    fun release(key: ResourceKey, ownerId: String) = synchronized(lock) {
        val holder = holders[key] ?: return@synchronized
        if (holder.ownerId != ownerId) return@synchronized
        holder.depth -= 1
        if (holder.depth <= 0) holders.remove(key)
    }

    /** 该键当前是否被持有（诊断与测试用；不参与判定）。 */
    fun isHeld(key: ResourceKey): Boolean = synchronized(lock) { holders.containsKey(key) }

    /** 当前持有者，未被持有则 null。 */
    fun holderOf(key: ResourceKey): String? = synchronized(lock) { holders[key]?.ownerId }

    /** 持有键的数量（测试与诊断用）。 */
    fun size(): Int = synchronized(lock) { holders.size }
}
