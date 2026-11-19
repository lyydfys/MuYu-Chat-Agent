package com.muyuchat.mca.composition

import com.muyuchat.core.dsh.vscreen.VirtualScreenOwner

/**
 * 虚拟屏能力的**进程级注册表**：DSH 侧发布，Agent 侧取用。
 *
 * ## 为什么不直接把 DSH 注入 Agent
 *
 * `MainRuntimeAssembly` 对这条边界写得很明确：**"DSH and the Agent stay independent;
 * neither creates the other."** 把 `DshCapabilityAssembly` 塞进 `AgentHostAssembly` 会
 * 直接破坏这条约束（也会让两边生命周期互相咬合）。
 *
 * 于是用和 `ProcessUiLifecycleEvents` 同构的做法：DSH 在装配时登记一个**懒解析**的
 * provider，Agent 需要时来取。谁都没有创建谁，只是共享了一个进程级能力入口。
 *
 * ## 为什么 provider 是 suspend
 *
 * 取用时要判断特权通道（Shizuku）是否真的可用：可用性可能还没探测过，
 * 而探测本身是 suspend 的 shell 调用。同步返回一个"大概可用"会在后台起一个必然失败的会话。
 */
internal object ProcessVirtualScreenAccess {

    @Volatile
    private var provider: (suspend () -> VirtualScreenOwner?)? = null

    /** DSH 装配时登记；直到真正被调用才会触发能力装配的懒初始化。 */
    fun publish(provider: suspend () -> VirtualScreenOwner?) {
        this.provider = provider
    }

    /** Agent 侧取用：DSH 尚未装配或特权通道不可用时返回 null（不假装可用）。 */
    suspend fun owner(): VirtualScreenOwner? = provider?.invoke()
}
