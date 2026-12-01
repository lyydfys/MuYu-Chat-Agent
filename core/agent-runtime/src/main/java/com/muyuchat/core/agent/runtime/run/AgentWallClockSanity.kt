package com.muyuchat.core.agent.runtime.run

/**
 * 墙钟时间戳的**量级守卫**：低于这个下界就说明拿到的是单调钟，而不是墙钟。
 *
 * 取 2001-09-09（`1_000_000_000_000`）之前的一段时间作为下界：
 *
 * - 真实墙钟毫秒在今天必然远大于 `1.5e12`（约 2017-07）；
 * - 单调钟（开机后毫秒）在手机上是 `1e5`~`1e8` 量级，`1.5e12` 要开机 47 年才到。
 *
 * 所以这个阈值两侧都留有几十年的余量，不会误判。
 */
const val MIN_PLAUSIBLE_WALL_CLOCK_MILLIS: Long = 1_500_000_000_000L

/**
 * 检查一个"本应是墙钟"的时间戳，并在可疑时报告。
 *
 * ## 为什么需要它
 *
 * `AgentRunOwner.wallClockMillis` 的**默认实现**是 `{ clock.nowMillis() }`（单调钟）——
 * 这是为了不改动既有测试夹具的断言而保留的兼容行为。生产接线必须显式传入
 * `System::currentTimeMillis`。
 *
 * 问题在于"漏注入"的后果是**静默**的：2026-11-12 与 2026-11-13 两次在真机数据里看到
 * 同一行 `createdAt` 是开机毫秒、`updatedAt` 是墙钟（`agent_runs.createdAt=899181375`
 * 与 `updatedAt=1794518401840`），差异约 57 年；而单元测试全绿，因为夹具本来就用单调钟。
 *
 * ## 为什么不清洗、只报告
 *
 * 把可疑值**改写成墙钟**会让"这个值本来是什么"永久消失，也会让夹具断言失效。
 * 报告则让漏注入变成**可观测事实**：真机日志里出现一次警告，就能定位到具体路径。
 */
object AgentWallClockSanity {

    /** 报告回调。默认空实现：纯 JVM 模块不得依赖 `android.util.Log`（架构 Rule 1）。 */
    @Volatile
    private var sink: (String) -> Unit = {}

    /** 生产接线注入一个写日志的实现；测试可注入收集器。 */
    fun installSink(reporter: (String) -> Unit) {
        sink = reporter
    }

    /**
     * 重置为空实现，并复位首次调用探针（测试清理用）。
     *
     * 复位探针是必要的：否则第一个用例消费掉"首次"之后，后续用例永远看不到探针输出，
     * 于是"探针存在"这件事无法被测试验证。
     */
    fun clearSink() {
        sink = {}
        firstCallReported.set(false)
    }

    /**
     * 若 [millis] 不像墙钟就报告一次。**不抛异常**：一次可疑时间戳不该让整条 run 失败。
     *
     * ## 为什么报告里带调用栈
     *
     * §7.24 排除了 5 个假设仍没定位根因——因为"谁传了单调钟"在静态阅读里看不出来
     * （生产装配明明注入了墙钟）。带上**前若干帧**以后，真机日志会直接给出调用方，
     * 不需要再从数据反推。
     *
     * 只在**可疑分支**才抓栈（正常路径一次都不抓）：墙钟调用是热路径，不能为此变慢。
     *
     * @return 传入值本身，便于在表达式里链式使用。
     */
    fun check(millis: Long): Long {
        reportFirstCallOnce(millis)
        if (millis in 1..MIN_PLAUSIBLE_WALL_CLOCK_MILLIS) {
            val frames = Thread.currentThread().stackTrace
                .asSequence()
                .drop(2) // 去掉 check 自身与本对象的调用
                .filterNot { frame -> frame.className.startsWith("java.") }
                .take(MAX_REPORTED_FRAMES)
                .joinToString(" <- ") { frame -> "${frame.className}.${frame.methodName}" }
            sink(
                "agent wall clock looks monotonic: $millis (< $MIN_PLAUSIBLE_WALL_CLOCK_MILLIS) via $frames"
            )
        }
        return millis
    }

    /** 报告里保留的栈帧数量：够定位调用方，又不至于把日志撑爆。 */
    private const val MAX_REPORTED_FRAMES = 6

    /**
     * 首次调用探针：**无条件**报告一次"我第一次看到的时间戳是多少量级"。
     *
     * ## 为什么需要它（2026-11-13 真机，Round 215-216）
     *
     * 库里三次 run 的 `createdAt` 分别是 `1794510975871`（墙钟）和
     * `909958701` / `899181375`（单调钟）；**后者本应触发下面那个可疑值警告，
     * 但 logcat 里 `MCA-CLOCK` 零输出**。
     *
     * 而静态检查确认所有 run 创建路径都写 `wallClockMillis()`。于是唯一剩下的解释是
     * **运行期那个 owner 实例的 `wallClockMillis` 没被注入真墙钟**——但"有没有被注入"
     * 这件事在日志里没有任何痕迹。
     *
     * 所以这里补一条**无条件**的一次性探针：它不依赖"值可疑"这个前提，
     * 因此能区分两种情形：
     *
     * - 探针打印了墙钟量级、但仍有单调钟 `createdAt` → 问题不在 `wallClockMillis`；
     * - 探针打印的就是单调钟量级 → **注入确实没生效**，直接定位。
     */
    private val firstCallReported = java.util.concurrent.atomic.AtomicBoolean(false)

    /** 首次调用时报告一次实际值（不重复刷日志）。 */
    private fun reportFirstCallOnce(millis: Long) {
        if (firstCallReported.compareAndSet(false, true)) {
            val kind = if (millis >= MIN_PLAUSIBLE_WALL_CLOCK_MILLIS) "wall" else "monotonic?"
            sink("agent wall clock first call: value=$millis kind=$kind")
        }
    }
}
