package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentRun

/**
 * 准入：一条 run 能不能马上开始执行。
 *
 * ## 两重判断
 *
 * 1. **容量** —— `activeCount < maxConcurrentRuns`（ADR 0013 方案 B 的并发上限）；
 * 2. **模型争用** —— 本地模型是**有争用**的资源：两条 run 用同一份本地权重并行，只会把对方
 *    挤到 `RESOURCE_BUSY`（ADR 0013 §7.2 的实测结论）。云端绑定不争用本机模型，照常并行。
 *
 * 从 `AgentOwnerExecution.kt` 拆出来是因为那个文件贴着 800 行硬上限（Rule 4），
 * 而准入是一块边界清晰、可以独立阅读的逻辑。
 */
/** Run scheduling, settlement and the single terminal write; serialized by [AgentRunOwner]. */
internal suspend fun AgentRunOwner.schedule(run: AgentRun) {
        // 容量之外还要看模型争用：本地模型是**有争用**的资源，两条 run 用同一份本地权重并行，
        // 只会把对方挤到 RESOURCE_BUSY（ADR 0013 §7.2）。云端绑定不争用本机模型，照常并行。
        if (activeCount < maxConcurrentRuns && !modelResourceConflictsWithActive(run)) {
            promote(run)
        } else {
            waiting.addLast(run.runId)
        }
}

/**
 * 这条 run 的模型资源是否与当前在跑的某条 run 冲突。
 *
 * 只看已记录的资源键：拿不准（没有绑定、云端）一律不阻塞 —— 错误的阻塞比不阻塞更糟。
 */
internal fun AgentRunOwner.modelResourceConflictsWithActive(run: AgentRun): Boolean {
    val mine = modelResources.resolve(run.modelBinding) ?: return false
    val planner = AgentAdmissionPlanner(maxConcurrentRuns)
    return activeExecutions.values.any { other ->
        val otherKey = other.modelKey ?: return@any false
        planner.conflicts(mine, otherKey)
    }
}
