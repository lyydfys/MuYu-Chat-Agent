package com.muyuchat.mca.agent.projection

/**
 * 一个仍标着 `RUNNING` 的 run 是否已经不可能还在动。
 *
 * ## 为什么必须判这个
 *
 * 2026-11-12 真机直读：`run-e94ac00b` 的最后事件停在 **02:43**（`model.attempt_settled`
 * attemptOrdinal=3），之后什么都没有；到 04:00 重启 App 时它仍是 `RUNNING`。
 * 而界面上的判据是 `running = !awaitingUser`——只看状态字段、不看时间，于是这个早已死掉的 run
 * 会**永远显示"正在执行"**。用户看到的是"卡住了"，而不是"它已经不在了"。
 *
 * 进程被杀死不会给任何 run 写终态（那不是崩溃，没有可捕获的异常），所以"孤儿 run"是启动时
 * 必然存在的形态，只能靠时间判定识别。
 *
 * ## 为什么用一个宽松阈值
 *
 * 误判的代价不对称：
 * - **假阳性**（运行其实还活着，却被判陈旧）：界面过早说"可能已中断"，用户可能误以为需要重试；
 * - **假阴性**（已经死了，仍显示在跑）：用户无限等待、什么也做不了。
 *
 * 后者更糟，但两者都不该靠猜。因此阈值取得足够宽（远大于单步耗时上界），并配合
 * "最后活动时间"这一**由 journal 每次提交都推进**的信号：一个真的还在跑的 run 几乎每秒都会
 * 推进它，不可能连续沉默这么久。
 *
 * 阈值取 90 秒的理由：工具超时上限是 30 秒（`AgentBudget.toolTimeoutMillis`），模型单轮也有
 * 自己的上界；连续三个超时时长没有任何 journal 提交，说明写入者已经不在。
 */
internal object AgentRunStaleness {

    /** 连续这么久没有任何 journal 提交，就认为这个 RUNNING 已经没有写入者。 */
    const val STALE_AFTER_MILLIS: Long = 90_000L

    /**
     * 这个 run 是否已经"没有写入者了"。
     *
     * 只有同时满足以下几条才算陈旧，避免把任何正常情况判死：
     * - 状态仍是活着的（[active] 为真，由调用方按 state/awaiting 判定）；
     * - 最后活动时间**已知**（`<=0` 表示未知，不做判断）；
     * - 距最后活动已超过 [STALE_AFTER_MILLIS]；
     * - [nowMillis] 本身是有效墙钟（`<=0` 直接放弃判断）。
     */
    fun isStale(
        active: Boolean,
        lastActivityAtMillis: Long,
        nowMillis: Long,
        staleAfterMillis: Long = STALE_AFTER_MILLIS
    ): Boolean {
        if (!active) return false
        if (lastActivityAtMillis <= 0L || nowMillis <= 0L) return false
        // 时钟倒退（跨进程恢复后的陈旧行）不做判断：宁可继续显示"在跑"，也不凭不可信的时间判死。
        if (nowMillis < lastActivityAtMillis) return false
        return nowMillis - lastActivityAtMillis > staleAfterMillis
    }
}
