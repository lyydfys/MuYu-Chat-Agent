package com.muyuchat.core.agent.runtime.run

/**
 * 多 run 并发的**准入判定**（纯逻辑，不碰执行、不碰数据库）。
 *
 * ## 为什么先只做判定
 *
 * `AgentRunOwner` 的 `active` / `waiting` / `pendingResumes` / `promote*` 是一整套互相咬合的语义，
 * 直接在里面改并发，会把"谁能开始"和"怎么开始"混在一次改动里。这里先把**谁能开始**抽成一个
 * 可单独测试的函数：输入当前活跃集合与排队队列，输出"这一轮该放行哪些"。调度器只是它的调用方。
 *
 * 这也是 [docs/adr/0013-agent-multi-task-concurrency.md] 方案 B 的第一步：
 * 并发上限为 1 时，本类必须与旧的单槽行为**完全一致**（按队列顺序放行一个），
 * 所以接线可以先在 `maxConcurrentRuns = 1` 下保持现有语义，再逐步放开。
 *
 * ## 资源冲突规则
 *
 * 同一 [AgentDeviceResourceLock.ResourceKey] 的两个 run 不能同时跑 —— 它们会互相点同一个 App 的
 * 屏幕，产生"谁也做不成"。冲突判定刻意保守：
 *
 * - `kind` 不同 → 不冲突；
 * - 任一方是 [WILDCARD_TARGET] → 冲突（整块屏幕与任何具体 App 互斥）；
 * - 其余按 `target` 相等判断；
 * - 资源为 `null` → **不参与判定**。这是"这一轮还没声明要操作哪个 App"的诚实表达；
 *   拿不准就不锁，与 [AgentDeviceResourceKeyResolver] 的保守原则一致。
 *
 * ## 为什么按队列顺序而不是"最合适的先上"
 *
 * 排队顺序是用户能看见的承诺（卡片上写着"前面还有 N 个"）。为了塞进更多并发而重排，
 * 会让那个 N 变成假的。所以本类只会**跳过冲突项继续看后面**，绝不把后面的提到前面来。
 */
class AgentAdmissionPlanner(
    /** 允许同时执行的 run 数，至少 1。 */
    val maxConcurrentRuns: Int = 1
) {

    init {
        require(maxConcurrentRuns >= 1) { "maxConcurrentRuns must be at least 1" }
    }

    /** 一个候选：谁 + 它要独占的设备资源（可为 null，表示不参与互斥）。 */
    data class Candidate(
        val runId: String,
        val resource: AgentDeviceResourceLock.ResourceKey? = null
    )

    /**
     * 从 [queued] 里挑出这一轮可以放行的 run（保持队列顺序）。
     *
     * [active] 是当前正在跑的 run；[queued] 是等待队列。返回的 run 调用方按顺序放行，
     * 它们之间已保证互不冲突。
     */
    fun selectAdmissible(
        active: List<Candidate>,
        queued: List<Candidate>
    ): List<Candidate> {
        val free = maxConcurrentRuns - active.size
        if (free <= 0 || queued.isEmpty()) return emptyList()

        val taken = active.mapNotNull { it.resource }.toMutableList()
        val admitted = ArrayList<Candidate>(minOf(free, queued.size))
        for (candidate in queued) {
            if (admitted.size >= free) break
            // 同一个 run 已经在跑（重复入队保护）：跳过，别让它占两个名额。
            if (active.any { it.runId == candidate.runId }) continue
            val resource = candidate.resource
            if (resource != null && taken.any { conflicts(it, resource) }) continue
            admitted += candidate
            if (resource != null) taken += resource
        }
        return admitted
    }

    /** 两个资源键是否互斥。见类注释里的规则。 */
    fun conflicts(
        left: AgentDeviceResourceLock.ResourceKey,
        right: AgentDeviceResourceLock.ResourceKey
    ): Boolean {
        if (left.kind != right.kind) return false
        if (left.target == WILDCARD_TARGET || right.target == WILDCARD_TARGET) return true
        return left.target == right.target
    }

    companion object {
        /** 与 `AgentDeviceResourceKeyResolver` 里的通配目标保持一致：整块屏幕。 */
        const val WILDCARD_TARGET: String = "*"

        /** 默认与旧行为一致：只放行一个。 */
        val SINGLE: AgentAdmissionPlanner = AgentAdmissionPlanner(maxConcurrentRuns = 1)
    }
}
