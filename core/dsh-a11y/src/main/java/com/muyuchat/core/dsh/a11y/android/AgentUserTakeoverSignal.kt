package com.muyuchat.core.dsh.a11y.android

/**
 * 判断"这次界面变化是不是用户在操作"。
 *
 * ## 为什么需要它
 *
 * Agent 执行工具时会改变界面（点击、输入），这些变化我们**自己知道**。窗口里还有一类
 * 变化来自**用户**（他自己在滑动、在打字）。两者在无障碍事件流里长得一样，所以只能靠
 * **时间关系**区分。
 *
 * ## 为什么不必新增订阅的事件类型
 *
 * `dsh_a11y_service_config.xml` 已经订阅了 `typeWindowContentChanged`，它正是用户操作也会
 * 触发的那一类。所以这套检测**不需要改 manifest、不增加事件量**。
 *
 * ## 判定口径：宁可漏判，不可误停
 *
 * 误停（agent 无故停下）会让用户以为功能坏了；漏判（没检测到用户接管）只是没帮上忙。
 * 所以三个阈值都取得保守：
 *
 * | 判据 | 值 | 理由 |
 * | --- | --- | --- |
 * | 自己的操作冷却期 | 1500 ms | 工具调用到界面稳定通常 < 1 s，低于此值的变化算自己的 |
 * | 连续变化次数 | ≥ 3 | 单次变化可能是动画/刷新；连续 3 次才像人在操作 |
 * | 观察窗口 | 5 s | 超过 5 秒的孤立变化多半不是接管 |
 */
internal object AgentUserTakeoverSignal {

    /** 自己的工具调用之后这段时间内的界面变化，归因于自己。 */
    const val OWN_ACTION_COOLDOWN_MILLIS: Long = 1_500L

    /** 需要连续观察到这么多次变化，才认为"有人在操作"。 */
    const val MIN_CONSECUTIVE_CHANGES: Int = 3

    /** 观察窗口：变化必须集中在这段时间内。 */
    const val OBSERVATION_WINDOW_MILLIS: Long = 5_000L

    /**
     * 一次变化的归因结果。
     *
     * @param ongoingStreak 目前连续观察到的、疑似用户操作的次数（含本次）
     */
    data class Verdict(val isUserTakeover: Boolean, val ongoingStreak: Int)

    /**
     * 记录一次界面变化并给出归因。
     *
     * @param changeAtMillis 本次变化发生的时刻（单调钟，只用于差值）
     * @param ownActionAtMillis 我们最后一次工具调用完成的时刻；从未调用过传 null
     * @param previousStreak 上一次记录的连续次数（新窗口从 0 开始）
     * @param previousAtMillis 上一次变化的时刻；没有则传 null
     */
    fun onContentChanged(
        changeAtMillis: Long,
        ownActionAtMillis: Long?,
        previousStreak: Int,
        previousAtMillis: Long?
    ): Verdict {
        // 冷却期内的变化：就是我们自己刚刚造成的，不计入用户操作。
        val sinceOwnAction = ownActionAtMillis?.let { changeAtMillis - it }
        if (sinceOwnAction != null && sinceOwnAction in 0..OWN_ACTION_COOLDOWN_MILLIS) {
            return Verdict(isUserTakeover = false, ongoingStreak = 0)
        }

        // 距上一次变化太久：这不是连续操作，重新开始计数。
        val sincePrevious = previousAtMillis?.let { changeAtMillis - it }
        val streak = if (sincePrevious != null && sincePrevious in 0..OBSERVATION_WINDOW_MILLIS) {
            previousStreak + 1
        } else {
            1
        }

        return Verdict(
            isUserTakeover = streak >= MIN_CONSECUTIVE_CHANGES,
            ongoingStreak = streak
        )
    }
}
