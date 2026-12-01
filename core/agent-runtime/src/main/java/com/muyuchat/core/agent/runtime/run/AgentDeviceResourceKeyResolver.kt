package com.muyuchat.core.agent.runtime.run

/**
 * 从一次已冻结的工具调用推导它要独占的**设备资源键**。
 *
 * ## 屏幕就是一块：键一律是通配
 *
 * `device.screen` 操作的是**同一块物理屏幕**。参数里的包名/应用名只是"这次要点哪个 App"，
 * 真正被争用的是屏幕本身。所以这里始终返回 `(screen, "*")`。
 *
 * 早期版本按包名建键，本意是"不同 App 可以并行"。那条路是错的：
 *
 * - 同一时刻屏幕只显示一个 App，另一个 run 的点击落在谁的界面上完全不可控；
 * - 两条 run 交替切前台，结果是"谁也做不成"，比排队更糟；
 * - 同一 run 内的并行工具批次（`MAX_BATCH_CALLS` ≤ 4）就会踩到它 —— 这是**当前就存在**的问题，
 *   不需要等并发放开。
 *
 * 隐藏虚拟屏不在这个工具集合里：它每个会话一块独立显示（见 `ShellAgentVirtualScreenPort`），
 * 不争物理屏，自然也不该被这里挡。
 *
 * ## 为什么工具名单是可注入的，而不是写死 `device.screen`
 *
 * 运行时（本模块）**不认识** app 层的工具名：`device.screen` 的 descriptor 只存在于 `:app`。
 * 把工具名写死在 runtime 里会让 runtime 的单测无法为它构造夹具，也会让新增屏幕类工具必须改 runtime。
 *
 * ## 保守原则：拿不准就不锁
 *
 * 不在名单里的工具返回 `null`，表示"不参与互斥"。**错误的键比没有键更糟** ——
 * 它会让两个本来无关的工具互相阻塞，把"防干扰"变成"假死"。
 */
class AgentDeviceResourceKeyResolver(
    /**
     * 会争用**物理屏幕**的工具键。
     *
     * 空集合是合法的**关闭**状态：没有声明任何工具时，本层等于不存在（默认不锁）。
     */
    private val screenToolKeys: Set<String> = emptySet()
) {

    /**
     * 一次调用要独占的资源键，或 `null`（不参与互斥）。
     *
     * [normalizedArgumentsJson] 目前不参与推导：物理屏是通配键，点哪个 App 都一样。
     * 参数保留在签名里，是为了让"以后某个工具需要更细粒度"的改动不必再动所有调用点。
     */
    @Suppress("UNUSED_PARAMETER")
    fun resolve(toolKey: String, normalizedArgumentsJson: String): AgentDeviceResourceLock.ResourceKey? =
        if (toolKey in screenToolKeys) {
            AgentDeviceResourceLock.ResourceKey(RESOURCE_KIND_SCREEN, WILDCARD_TARGET)
        } else {
            null
        }

    companion object {
        /** `device.screen` 的屏幕资源类别；同一台设备的屏幕只有一个。 */
        const val RESOURCE_KIND_SCREEN = "screen"

        /** 无目标动作共享的屏幕资源标识。用 `*` 而不是空串，便于日志里一眼看出"整块屏幕"。 */
        const val WILDCARD_TARGET = "*"

        /**
         * 生产默认：**不锁任何工具**。
         *
         * 这里刻意不写 `setOf("device.screen")`。运行时不认识 app 层的工具名，一旦把一个具体
         * 工具键写进这个模块，"工具名单可注入"就只是形式上的——而它的全部理由（见类 KDoc）
         * 正是运行时不该知道 app 的工具名。真正要启用互斥，由组合根显式构造：
         * `AgentDeviceResourceKeyResolver(setOf(AgentV1ToolSpecs.SCREEN))`。
         *
         * 代价是"默认不互斥"。这个取舍是有意的：**默认什么都不做** 比 "默认按一个本模块
         * 不该知道的字符串去锁" 更安全——前者只是少一层保护，后者会在工具重命名时静默失效。
         */
        val DEFAULT = AgentDeviceResourceKeyResolver(emptySet())

        /** 不锁任何工具（与 [DEFAULT] 同义，保留这个名字因为调用方用它表达意图）。 */
        val DISABLED = DEFAULT

    }
}
