package com.muyuchat.mca.agent.projection

import com.muyuchat.core.agent.contract.AgentSpentBudget

/**
 * 一个 run 的"已耗时"只在该值**可信**时才给出来。
 *
 * ## 为什么要判可信，而不是直接减
 *
 * 2026-11-12 真机实测：运行卡上出现
 *
 * ```
 * 已耗时 498193小时23分38秒
 * ```
 *
 * 约 41 年。原因是这一行原本是 `updatedAtMillis - createdAtMillis`，而这两个字段**不同源**：
 * `createdAt` 由运行时的**单调钟**写入（值约 8.7 亿毫秒，等于开机后经过的时间），
 * `updatedAt` 是**墙钟**（约 1.79 万亿毫秒，2026 年）。两者相减没有任何物理含义。
 *
 * 把"41 年"显示给用户比不显示更糟：它让用户以为时间统计整个坏掉了，进而怀疑其余所有数字。
 * 所以这里的口径是：**算不出可信值就返回 null**，让卡片隐藏这一段。
 *
 * ## 上界取多少
 *
 * `AgentBudget.runActiveTimeMillis` 的上限是 900_000ms（15 分钟），工具超时 30 秒，
 * 模型单轮上限 180 秒。一个 run 正常最多几十分钟；即便把排队与等待用户的时间都算进去，
 * 也不该接近一天。所以用 **24 小时**作为可信上界：它足够宽（不会误杀长任务），
 * 又远小于"41 年"这种时钟错配的量级。
 */
internal object AgentRunElapsed {

    /** 超过这么久就认为两个时间戳不同源，不再采信。 */
    const val MAX_PLAUSIBLE_SPAN_MILLIS: Long = 24L * 60L * 60L * 1_000L

    /**
     * 可信的已耗时，或 null。
     *
     * 优先级与既有实现一致：先看运行时实测的 [AgentSpentBudget.runActiveTimeMillis]（语义最清楚，
     * 不含排队与等待用户），再退回运行行自身的时间跨度——但**只有跨度可信时**才退回。
     */
    fun of(
        runCreatedAtMillis: Long,
        runUpdatedAtMillis: Long,
        spent: AgentSpentBudget,
        liveNowMillis: Long? = null,
        interruptedByRestart: Boolean = false
    ): Long? {
        if (spent.runActiveTimeMillis > 0L) return spent.runActiveTimeMillis
        if (interruptedByRestart) return null
        if (runCreatedAtMillis <= 0L || runUpdatedAtMillis <= 0L) return null
        if (runUpdatedAtMillis < runCreatedAtMillis) return null
        val committedSpan = (runUpdatedAtMillis - runCreatedAtMillis)
            .takeIf { it in 0..MAX_PLAUSIBLE_SPAN_MILLIS }
            ?: return null
        if (liveNowMillis != null && liveNowMillis >= runUpdatedAtMillis) {
            val liveSpan = liveNowMillis - runCreatedAtMillis
            if (liveSpan in 1..MAX_PLAUSIBLE_SPAN_MILLIS) return liveSpan
        }
        return committedSpan.takeIf { it > 0L }
    }
}
