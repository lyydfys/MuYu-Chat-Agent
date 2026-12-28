package com.muyuchat.mca.agent.projection

import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentRunSnapshot
import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.core.agent.contract.AgentSpentBudget
import com.muyuchat.core.agent.contract.AgentWorkspaceQueries
import com.muyuchat.core.chat.agent.surface.ChatAgentLiveRunLoader
import com.muyuchat.core.chat.agent.surface.ChatAgentLiveRunUi
import com.muyuchat.core.chat.agent.surface.ChatAgentQueuedInterjectionUi
import com.muyuchat.core.chat.agent.surface.ChatAgentStepUi
import kotlinx.coroutines.flow.first

/**
 * Finds the conversation's in-flight agent run so the transcript can show it while it works.
 *
 * ## How it finds the run without extra state
 *
 * The app already persists a task -> conversation binding (`AgentTaskChatBinding`) so a finished
 * summary can land back in the right thread. This loader reads that same binding backwards: the
 * tasks belonging to this conversation, newest first, and the first one whose last run has not
 * settled is the live one. That avoids threading a run id through the send path and the UI state
 * store, and it still finds a run that was started before a process restart.
 *
 * ## Cost
 *
 * One task page plus one run snapshot, no wide scans: the caller polls once a second while a run is
 * live and stops as soon as this returns null.
 */
class RoomAgentLiveRunLoader(
    private val queries: AgentWorkspaceQueries,
    /**
     * 这个会话当前该显示的 run。**suspend**：内存里没有时可以回退查库。
     *
     * 曾经的签名是同步 lambda，只读一个内存引用；进程被杀死后它归 null，而库里那条 run 仍是
     * `RUNNING`，于是运行卡永远查不到它（真机上表现为每秒一条 `MCA-LIVE: no live run id`）。
     * `load` 本身就是 suspend，所以这里不需要任何线程模型改动。
     */
    private val runIdFor: suspend (chatSessionId: String) -> String?,
    private val onSettled: (chatSessionId: String) -> Unit = {},
    /**
     * Exact-binding settlement callback: receives both [chatSessionId] and [runId] so a late
     * terminal snapshot for an older run never clears a newer run registered for the same session.
     */
    private val onSettledRun: ((chatSessionId: String, runId: String) -> Unit)? = null,
    /**
     * Tool key per step, so the card can say *what* is running instead of only a step number.
     *
     * A separate lambda rather than a method on [AgentWorkspaceQueries]: that interface lives in
     * `core:agent-contract`, and adding a member would force every implementation and test fake to
     * grow one for a display-only concern. Defaulted to "no keys", which degrades to the step kind.
     */
    private val toolKeysFor: suspend (runId: String) -> Map<String, String> = { emptyMap() },
    /**
     * How many tasks are ahead of this run in the single admission slot, or null when unknown.
     *
     * A lambda for the same reason as [toolKeysFor]: "list the active runs" is a data-layer query that
     * the display contract must not grow a member for. Defaulted to "unknown", which the card renders
     * as nothing — an unknown queue position must never be shown as "no one ahead".
     */
    private val queueAheadOf: suspend (runId: String) -> Int? = { null },
    /**
     * 同一会话里另外还有几条 run 停在等人。
     *
     * 与 [queueAheadOf] 同样的理由用 lambda：这是"这个会话的其它 run"的数据层问题，
     * 不该让 `core:chat-agent-surface` 的展示契约多长一个成员。
     */
    private val otherAwaitingFor: suspend (runId: String, chatSessionId: String) -> Int =
        { _, _ -> 0 },
    /** Read-only queued/claimed user interjections attached to [runId] for inline edit/retract. */
    private val queuedInterjectionsFor: suspend (runId: String) -> List<ChatAgentQueuedInterjectionUi> =
        { emptyList() },
    /**
     * 墙钟，用于识别"仍标着 RUNNING 但其实已经没有写入者"的孤儿 run（见 [AgentRunStaleness]）。
     *
     * 进程被杀死不会给任何 run 写终态，所以这类 run 只能靠时间识别；注入而不是直接取
     * `System.currentTimeMillis()`，是为了让判断本身可被纯 JVM 测试钉住。
     */
    private val nowMillis: () -> Long = { System.currentTimeMillis() }
) : ChatAgentLiveRunLoader {

    override suspend fun load(chatSessionId: String): ChatAgentLiveRunUi? {
        // No session guard: the caller's conversation id can legitimately be empty (a first message
        // in an unsaved conversation), and refusing here is what kept the card from ever appearing.
        // What the run is, is decided by [runIdFor]; the argument is passed through only so the
        // settled callback can hand it back.
        // An idle conversation is the common polling result, not a failed lookup.
        val runId = runIdFor(chatSessionId) ?: return null
        val snapshot = runCatching { queries.observeRun(runId).first() }.getOrNull()
        if (snapshot == null) {
            android.util.Log.w("MCA-LIVE", "run " + runId + " has no readable snapshot")
            return null
        }

        // A settled run is not "live": the finished summary is written back into the conversation by
        // the journal, and showing both would duplicate the turn.
        if (snapshot.run.state.isTerminal) {
            android.util.Log.w("MCA-LIVE", "run " + runId + " is terminal: " + snapshot.run.state)
            if (onSettledRun != null) {
                onSettledRun.invoke(chatSessionId, runId)
            } else {
                onSettled(chatSessionId)
            }
            return null
        }

        // Which tool each step ran, for the one-line title. A failed read must not blank the card:
        // the counter and status alone are still better than nothing.
        val toolKeys = runCatching { toolKeysFor(runId) }.getOrDefault(emptyMap())
        // Queue position is only meaningful while the run is actually waiting for the slot. Asking
        // for it in other states would spend a query to answer a question the card never asks.
        val queueAhead = if (snapshot.run.state == AgentRunState.QUEUED) {
            runCatching { queueAheadOf(runId) }.getOrNull()
        } else {
            null
        }
        // 同一会话还有几条在等：卡片只显示一条，菜单里也没有队列视图，
        // 不给这个数字的话用户处理完一条会以为已经清空（真机出现过三条同时等待）。
        //
        // 只在**真的在等人**时才查：这个数字只在卡片展示"等待你答复或授权"时才有意义，
        // 而调用方是轮询路径。不设这个条件的话，运行中的每一轮询都会多打一次
        // `listNonTerminalRuns` 的 Room 查询 —— 那是纯浪费。
        val awaitingUserNow = snapshot.run.state == AgentRunState.WAITING_APPROVAL ||
            snapshot.run.state == AgentRunState.WAITING_USER
        val otherAwaiting = if (awaitingUserNow) {
            runCatching { otherAwaitingFor(runId, chatSessionId) }.getOrDefault(0)
        } else {
            0
        }
        val queuedInterjections = runCatching { queuedInterjectionsFor(runId) }
            .getOrDefault(emptyList())
        return liveRunOf(snapshot, toolKeys, queueAhead, otherAwaiting, queuedInterjections)
    }

    private fun liveRunOf(
        snapshot: AgentRunSnapshot,
        toolKeys: Map<String, String>,
        queueAheadCount: Int?,
        otherAwaitingCount: Int,
        queuedInterjections: List<ChatAgentQueuedInterjectionUi>
    ): ChatAgentLiveRunUi {
        val steps = snapshot.steps
            .sortedBy { it.index }
            .map { step ->
                ChatAgentStepUi(
                    sequence = step.index.toLong(),
                    type = step.kind.name,
                    // 运行卡日志行没有 journal 原文可用：`summary` 留空，由渲染层用 stepStatus 拼
                    // "第 N 步已完成"。真相在轨迹气泡那边（它读事件 summary 原文）。
                    summary = "",
                    atMillis = step.startedAtMillis,
                    // 只搬 status token，不拼中文——数据层没有 Context。
                    stepStatus = step.status.name,
                    // The human half: "读取文件" instead of a bare step number.
                    title = AgentStepTitle.of(toolKeys[step.stepId], step.kind.name)
                )
            }
        val waitingOnUser = snapshot.activeQuestion != null || snapshot.pendingApproval != null
        val spent = snapshot.run.spentBudget
        val now = nowMillis()
        val isActiveRunning = snapshot.run.state == com.muyuchat.core.agent.contract.AgentRunState.RUNNING
        return ChatAgentLiveRunUi(
            runId = snapshot.run.runId,
            // 只搬 token：这是 suspend 数据层，没有 Context；译文在 AgentLiveRunCard 里完成。
            statusToken = snapshot.run.state.name,
            // 「在等人」与「在等资源」是两张不同的脸，渲染层据此决定说"等待你…"还是"等待资源"。
            awaitingUser = waitingOnUser,
            // The typed reason already existed on the run; nothing published it, so every stop read
            // as an unexplained "已暂停". BUDGET_LIMIT in particular looks like a failure but is a
            // limit the user can raise or work around.
            // 运行卡的"为什么停了"：只搬 token（`reason:BUDGET_LIMIT`），译文在渲染层做。
            // 注意与停止交接摘要不同——那段是写进 ChatMessage 的持久化内容，只能写入期固化。
            reasonLabel = AgentStopReasonText.tokenOf(snapshot.run.reason.name),
            stepCount = steps.size,
            recentSteps = steps.takeLast(RECENT_STEPS),
            // The run row's own commit timestamp: it moves on every journaled event, so its distance
            // from now is the honest "has this thing done anything lately" signal.
            lastActivityAtMillis = snapshot.run.updatedAtMillis,
            // `running` 原本只看状态字段（`running = !waitingOnUser`），于是被系统杀死的 run 会
            // **永远**显示"正在执行"：进程死亡不写终态，状态字段就一直停在 RUNNING。
            // 2026-11-12 真机上有一个 run 的最后事件停在 02:43，两小时后界面仍说它在跑。
            // 现在叠加"最后活动距今"这一条：真的还在跑的 run 几乎每步都会推进 updatedAt，
            // 连续沉默超过阈值就说明写入者已经不在了。
            running = !waitingOnUser && !AgentRunStaleness.isStale(
                active = isActiveRunning,
                lastActivityAtMillis = snapshot.run.updatedAtMillis,
                nowMillis = now
            ),
            // 成本可见：生成 token / 已耗时 / 模型往返。
            //
            // spentBudget 用 0 表示"还没记过账"（刚受理的运行、尚未发生的计数都是 0），所以这里
            // 把 0 与负数统一转成 null，交给渲染层隐藏。若把 0 原样传下去，卡片会在运行刚开始时
            // 就写下 "0 个 token · 模型往返 0 次"，把"未知"伪装成两个精确的测量值。
            generatedTokens = spent.generatedTokens.takeIf { it > 0 },
            elapsedMillis = elapsedMillisOf(
                snapshot.run,
                spent,
                liveNowMillis = now.takeIf { isActiveRunning && !waitingOnUser }
            ),
            // One model attempt is exactly one model round-trip: the loop asks the model once per
            // attempt (callsPerModelResponse is fixed at 1 in V1), so no separate counter is needed.
            modelRoundTrips = spent.modelAttempts.takeIf { it > 0 },
            // 估算标志原样透传：是否估算由运行时决定（它才知道 token 数是实测还是补齐的），
            // 展示层只负责把它标出来，不在这里"猜成精确"。
            estimated = spent.estimated,
            // 排队位置：只有 QUEUED 才可能有值。null 表示"不知道"，渲染层据此整段隐藏。
            queueAheadCount = queueAheadCount,
            otherAwaitingCount = otherAwaitingCount,
            expectedRunRevision = snapshot.run.revision,
            queuedInterjections = queuedInterjections
        )
    }

    /**
     * 本次运行已经过去多久；按可信度取第一个有值的来源，都没有时返回 null。
     *
     * 1. `spentBudget.runActiveTimeMillis` —— 运行时实测的"运行态累计时长"，语义最清楚（不含排队
     *    与等待用户的时间）。注意：当前 `core/agent-runtime` 里 `chargeRunActiveTime` 只有测试在
     *    调用，生产链路尚未记账，所以真实运行里它通常还是 0；等那段记账接线之后，这里会自动换成
     *    实测值，卡片不需要再改。
     * 2. 退回到运行行自己的时间戳跨度 `updatedAtMillis - createdAtMillis`：这是已提交事件能证明的
     *    跨度，每次 journal 事件都会前移，所以运行中它确实会增长（最多滞后当前一个静默段，静默段
     *    由卡片自己的"已 N 秒没有新动静"那一行负责说明）。
     *
     * 两者都不成立（刚创建、还没提交任何事件，或历史记录缺时间戳）时返回 null：卡片隐藏这一段，
     * 而不是写"已耗时 0 秒"。单位换算与文案都在渲染层，本层只回答"有没有一个可信的毫秒数"。
     */
    private fun elapsedMillisOf(
        run: AgentRun,
        spent: AgentSpentBudget,
        liveNowMillis: Long? = null
    ): Long? =
        AgentRunElapsed.of(
            runCreatedAtMillis = run.createdAtMillis,
            runUpdatedAtMillis = run.updatedAtMillis,
            spent = spent,
            liveNowMillis = liveNowMillis,
            interruptedByRestart = run.reason.name == "INTERRUPTED"
        )



    private companion object {
        /** Newest few steps; the card shows the last one collapsed. */
        const val RECENT_STEPS = 8
    }
}