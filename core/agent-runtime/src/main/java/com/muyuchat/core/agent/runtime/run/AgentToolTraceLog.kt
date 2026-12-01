package com.muyuchat.core.agent.runtime.run

/**
 * 工具执行阶段的诊断探针。
 *
 * ## 为什么需要它（2026-11-13 真机）
 *
 * 有一个 run 停在 `tool.started` 达 **15 分钟**、`state` 仍是 `RUNNING`，
 * 而 `logcat` 里**没有任何工具错误、也没有异常** —— 从用户视角就是"一直在跑"。
 *
 * 现有的 `MCA-*` 诊断都集中在**云端流**（`MCA-CLOUD`）与 **run 终态**（`MCA-SUMMARY`），
 * **工具执行阶段是空的**。于是无法区分这两种完全不同的故障：
 *
 * - 工具本身没返回（执行器卡住）；
 * - 工具返回了，但结果没被写回/settle（流水线卡住）。
 *
 * 这里在 `invoke` 的开始与结束各打一行（含 `invocationId` 与 `toolKey`），就能分开它们。
 *
 * ## 为什么是 sink 而不是 `android.util.Log`
 *
 * `core:agent-runtime` 是**纯 JVM 模块**（架构 Rule 1），不得引用 Android 类型。
 * 这与 `AgentWallClockSanity` 采用同一形态：默认空实现，生产侧注入真正的日志实现。
 */
object AgentToolTraceLog {

    /** 报告回调。默认空实现，避免纯 JVM 模块依赖 Android 日志。 */
    @Volatile
    private var sink: (String) -> Unit = {}

    /** 由组合根注入；测试可注入收集器。 */
    fun installSink(reporter: (String) -> Unit) {
        sink = reporter
    }

    /** 重置为空实现（测试清理用）。 */
    fun clearSink() {
        sink = {}
    }

    /** 工具开始执行。 */
    fun begin(invocationId: String, toolKey: String, timeoutMillis: Long) {
        sink("tool begin invocation=$invocationId tool=$toolKey timeoutMs=$timeoutMillis")
    }

    /**
     * 工具结束。[outcome] 是结果状态（`SUCCEEDED` / `FAILED` / `UNKNOWN`），
     * 或诊断专用值 `TIMEOUT`（竞速超时）、`THREW`（异常出口）。
     *
     * **只有 `begin` 而没有对应的 `end`，就说明这一次调用悬挂了** ——
     * 这正是要观测的情形。
     */
    fun end(invocationId: String, outcome: String) {
        sink("tool end invocation=$invocationId outcome=$outcome")
    }
}
