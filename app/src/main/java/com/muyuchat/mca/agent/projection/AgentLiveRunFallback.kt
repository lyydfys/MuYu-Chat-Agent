package com.muyuchat.mca.agent.projection

/**
 * 当内存里没有"当前 run"时，从数据库找回这个会话正在跑的那一条。
 *
 * ## 为什么需要它
 *
 * 2026-11-12 真机实测：logcat 每秒刷 `MCA-LIVE: no live run id for session='…'`，而同库里明明有
 * 一条 `RUNNING` 的 run。
 *
 * 根因是关联方式本身：`MainViewModel.liveAgentRun` 是一个纯内存 `AtomicReference`，只在
 * "本进程刚发出这一轮"时非空。进程被杀死（用户清后台、系统回收、崩溃重启）后它归 null，
 * 而数据库里的 run 仍是 `RUNNING`。于是运行卡查不到 run —— 卡片不渲染、轨迹入口不出现，
 * 而 run 就那样悬着。
 *
 * 好消息是**反查所需的信息都已持久化**：
 * - `run → taskId`：journal 的 `readRun(runId)`；
 * - `taskId → chatSessionId`：`AgentTaskChatBindingStore`（文件型，原子写，`all()` 可取全表）。
 *
 * 所以不需要新建恢复机制，只需要在这里补一次"内存空了就查库"。
 *
 * ## 为什么不直接改 loader 的同步签名
 *
 * `runIdFor` 原本是同步 lambda，而查库是 suspend。把 loader 的该参数改成 suspend 即可（`load`
 * 本身就是 suspend），调用方无需额外线程模型。语义仍是"给出这个会话当前该显示的 run"。
 *
 * ## 保守口径
 *
 * - 只在内存为空时查库，内存命中优先（同一进程内的实时状态更可信）；
 * - 多条命中时取**最近更新**的那条（与本项目"只有一个活跃槽"的调度事实一致）；
 * - 未绑定会话的 run（定时、intent、workflow 触发）不在候选里，它们本来就不属于任何聊天。
 */
internal object AgentLiveRunFallback {

    /**
     * 从"非终态 run 快照"与"task → 会话映射"里挑出属于 [chatSessionId] 的那一条。
     *
     * 纯函数，便于把口径钉在 JVM 测试里：不做 IO，不猜，只按给定事实选择。
     *
     * @param nonTerminalRuns 非终态 run 的 `(runId, taskId, updatedAtMillis)`，顺序无所谓。
     * @param taskToSession `taskId → chatSessionId` 全表。
     * @return 该会话最近更新的一条 runId，或 null（没有、或无法判断）。
     */
    fun latestForSession(
        nonTerminalRuns: List<NonTerminalRun>,
        taskToSession: Map<String, String>,
        chatSessionId: String,
        nowMillis: Long = 0L,
        staleAfterMillis: Long = AgentRunStaleness.STALE_AFTER_MILLIS,
        preferredRunId: String? = null
    ): String? {
        if (chatSessionId.isBlank()) return null
        val candidates = nonTerminalRuns
            .asSequence()
            .filter { run ->
                run.runId.isNotBlank() &&
                    run.taskId.isNotBlank() &&
                    taskToSession[run.taskId] == chatSessionId
            }
            // 排除"早已没有写入者"的孤儿 run；停在等人的 run 不参与陈旧判定。
            .filterNot { run ->
                !run.awaitingUser &&
                    nowMillis > 0L &&
                    AgentRunStaleness.isStale(
                        active = true,
                        lastActivityAtMillis = run.updatedAtMillis,
                        nowMillis = nowMillis,
                        staleAfterMillis = staleAfterMillis
                    )
            }
            .toList()
        if (candidates.isEmpty()) return null
        // S01 优先级：用户明确选中的有效任务 > 待用户处理 > 运行中 > 可恢复 > 排队；
        // 组内按最近更新时间降序，再按 runId 字典序升序固定平局规则。
        if (!preferredRunId.isNullOrBlank()) {
            candidates.firstOrNull { it.runId == preferredRunId }?.let { return it.runId }
        }
        return candidates
            .sortedWith(
                compareBy<NonTerminalRun> { if (it.awaitingUser) 0 else it.priorityBucket }
                    .thenByDescending { it.updatedAtMillis }
                    .thenBy { it.runId }
            )
            .first()
            .runId
    }

    /**
     * 同一会话里**另外还有几条**停在等人的 run（不含 [excludeRunId]）。
     *
     * ## 为什么需要
     *
     * 运行卡一次只显示一条（取最近更新的那条，与单槽调度的事实一致）。
     * 真机上出现过三条 run 同时停在 `WAITING_APPROVAL`：用户处理完卡片上这一条，
     * 下一条才会浮出来 —— 而中间没有任何提示告诉过他"后面还排着两条"。
     * 用户会以为自己已经处理完了。
     *
     * 所以这里只做**计数**：卡片上多一行"还有 N 个在等你"，让队列可见。
     * 刻意不做成列表 —— 那是「Agent 任务」页的职责，卡片上再放一份列表会变成两套入口。
     */
    fun othersAwaitingUser(
        nonTerminalRuns: List<NonTerminalRun>,
        taskToSession: Map<String, String>,
        chatSessionId: String,
        excludeRunId: String
    ): Int {
        if (chatSessionId.isBlank()) return 0
        return nonTerminalRuns.count { run ->
            run.awaitingUser &&
                run.runId != excludeRunId &&
                taskToSession[run.taskId] == chatSessionId
        }
    }

    /**
     * 反查所需的最小事实。
     *
     * 用三元组而不是整个 `AgentRunSnapshot`：这个判断只需要身份与"多新"，把快照搬进来会诱使
     * 后续在这里顺手读取无关字段。
     *
     * [updatedAtMillis] 允许为 0（未知）；它只用于在**多条**命中时排序，单条命中时无关。
     */
    data class NonTerminalRun(
        val runId: String,
        val taskId: String,
        val updatedAtMillis: Long,
        /**
         * 这条 run 是不是**停在等人**（等审批 / 等回答）。
         *
         * ## 为什么要单独标出来
         *
         * 2026-11-14 真机：三条 run 停在 `WAITING_APPROVAL`、审批都是 `PENDING`，
         * 审批 5 分钟后过期，但**没有任何东西会终结那条 run** ——
         * `AgentStartupRecovery` 对有有效 park token 的 run 是**故意不动**的
         * （注释写明"它的下一步是 wake/answer/approval 命令，不是恢复器的暂停"），
         * 等着用户来批准。
         *
         * 而这里的陈旧过滤是给"已经死掉、没人写"的孤儿 run 准备的。把两者混为一谈，
         * 结果是：这些 run 既不被终结、也不出现在界面上 —— 用户看不到、批准不了，
         * 连取消都做不到，成为永久僵尸。
         *
         * 所以停在等人的 run **不参与陈旧过滤**：它们不是在跑，是在等你。
         */
        val awaitingUser: Boolean = false,
        /**
         * S01 优先级分组：越小越优先。
         * 0 = 待用户处理（等待审批/问答）
         * 1 = 运行中（RUNNING / PAUSING / STOPPING）
         * 2 = 可恢复（PAUSED / NEEDS_REVIEW / INTERRUPTED）
         * 3 = 排队中（QUEUED / WAITING_RESOURCE）
         */
        val priorityBucket: Int = if (awaitingUser) 0 else 1
    ) {
        companion object {
            fun priorityFor(stateName: String, awaitingUser: Boolean): Int = when {
                awaitingUser || stateName == "WAITING_APPROVAL" || stateName == "WAITING_USER" -> 0
                stateName == "RUNNING" || stateName == "PAUSING" || stateName == "STOPPING" -> 1
                stateName == "PAUSED" || stateName == "NEEDS_REVIEW" || stateName == "INTERRUPTED" -> 2
                else -> 3
            }
        }
    }
}
