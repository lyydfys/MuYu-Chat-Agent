package com.muyuchat.mca.agent

import com.muyuchat.mca.agent.projection.AgentLiveRunFallback
import com.muyuchat.mca.agent.projection.AgentLiveRunFallback.NonTerminalRun
import com.muyuchat.mca.agent.projection.AgentRunStaleness
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * "内存里没有当前 run 时，从库里找回哪一条"的选择口径。
 *
 * ## 为什么这个口径值得钉住
 *
 * 2026-11-12 真机：库里有一条 `RUNNING` 的 run，界面每秒刷
 * `MCA-LIVE: no live run id for session='…'`——因为关联只存在于内存。修法是"内存空了查库"，
 * 而查库必须回答一件事：**同一会话有多条非终态 run 时，给哪一条**。
 *
 * 猜错会让用户看到别的任务在跑。本项目运行时把 run 串行在一个准入槽里，所以"最近更新的那条"
 * 才是当前该显示的那条；这是选择口径的全部依据。
 */
class AgentLiveRunFallbackTest {

    private fun run(runId: String, taskId: String, updated: Long) =
        NonTerminalRun(runId = runId, taskId = taskId, updatedAtMillis = updated)

    @Test
    fun `the bound run of the requested session is returned`() {
        val runs = listOf(run("run-1", "task-1", 10L), run("run-2", "task-2", 20L))
        val bindings = mapOf("task-1" to "session-a", "task-2" to "session-b")

        assertEquals(
            "session-a must resolve to its own run, not the newest overall",
            "run-1",
            AgentLiveRunFallback.latestForSession(runs, bindings, "session-a")
        )
        assertEquals("run-2", AgentLiveRunFallback.latestForSession(runs, bindings, "session-b"))
    }

    @Test
    fun `several runs in one session resolve to the most recently updated one`() {
        // 单槽调度下这才是"当前该显示"的那条；取最早或随机取都会让用户看到别的任务。
        val runs = listOf(
            run("run-old", "task-old", 10L),
            run("run-new", "task-new", 90L),
            run("run-mid", "task-mid", 50L)
        )
        val bindings = mapOf(
            "task-old" to "session-a",
            "task-new" to "session-a",
            "task-mid" to "session-a"
        )

        assertEquals("run-new", AgentLiveRunFallback.latestForSession(runs, bindings, "session-a"))
    }

    @Test
    fun `runs with no conversation binding are never claimed for one`() {
        // 定时、intent、workflow 触发的 run 不属于任何聊天；把它们塞进聊天会让摘要出现在错误的对话里。
        val runs = listOf(run("run-scheduled", "task-unbound", 99L))
        assertNull(AgentLiveRunFallback.latestForSession(runs, emptyMap(), "session-a"))
    }

    @Test
    fun `a blank session id resolves to nothing`() {
        val runs = listOf(run("run-1", "task-1", 10L))
        val bindings = mapOf("task-1" to "")
        assertNull(AgentLiveRunFallback.latestForSession(runs, bindings, ""))
        assertNull(
            "a run bound to the empty session must not answer a blank query",
            AgentLiveRunFallback.latestForSession(runs, bindings, " ")
        )
    }

    @Test
    fun `an unknown session resolves to nothing`() {
        val runs = listOf(run("run-1", "task-1", 10L))
        assertNull(AgentLiveRunFallback.latestForSession(runs, mapOf("task-1" to "session-a"), "session-z"))
    }

    @Test
    fun `an unknown timestamp does not prevent a single match`() {
        // updatedAtMillis 只用于多条命中时排序；单条命中时它没有意义，不能因此把 run 丢掉。
        val runs = listOf(run("run-1", "task-1", 0L))
        assertEquals("run-1", AgentLiveRunFallback.latestForSession(runs, mapOf("task-1" to "session-a"), "session-a"))
    }
}

/**
 * 孤儿 run 不得被回退认领。
 *
 * ## 这条测试对应一次真实的界面事故
 *
 * 2026-11-12：回退逻辑上线后，界面显示出一张 `Agent 待确认 · 已 18 小时没有新动静` 的卡，
 * 而用户刚发的新一轮早已成功结束——回退把**历史孤儿**当成了"当前在跑的那条"。
 *
 * 口径与运行卡自己的陈旧判定同源（`AgentRunStaleness`）：超过阈值没有 journal 提交就不再认领。
 * `nowMillis <= 0`（调用方没给时钟）时不排除：宁可显示，也不凭不可信的时间藏掉一条活着的 run。
 */
class AgentLiveRunFallbackStalenessTest {

    /** 真实墙钟量级（约 2026 年）：18 小时前仍必须是正数，否则会撞上"时钟倒退"保护。 */
    private val now = 1_794_400_000_000L
    private val stale = AgentRunStaleness.STALE_AFTER_MILLIS

    private fun run(runId: String, updated: Long) =
        NonTerminalRun(runId = runId, taskId = "task-1", updatedAtMillis = updated)

    private val bindings = mapOf("task-1" to "session-a")

    @Test
    fun `an eighteen-hour-old orphan is never claimed as the live run`() {
        // 真机那次的确切形态：一条 18 小时前就没有写入者的 NEEDS_REVIEW run。
        assertNull(
            AgentLiveRunFallback.latestForSession(
                nonTerminalRuns = listOf(run("run-old", now - 18L * 3_600_000L)),
                taskToSession = bindings,
                chatSessionId = "session-a",
                nowMillis = now
            )
        )
    }

    @Test
    fun `a recently active run is claimed`() {
        assertEquals(
            "run-fresh",
            AgentLiveRunFallback.latestForSession(
                nonTerminalRuns = listOf(run("run-fresh", now - 1_000L)),
                taskToSession = bindings,
                chatSessionId = "session-a",
                nowMillis = now
            )
        )
    }

    @Test
    fun `a fresh orphan does not shadow a stale one when both belong to the session`() {
        assertEquals(
            "run-fresh",
            AgentLiveRunFallback.latestForSession(
                nonTerminalRuns = listOf(
                    run("run-stale", now - 18L * 3_600_000L),
                    run("run-fresh", now - 2_000L)
                ),
                taskToSession = bindings,
                chatSessionId = "session-a",
                nowMillis = now
            )
        )
    }

    @Test
    fun `without a clock the fallback still answers instead of hiding a live run`() {
        // 调用方没给时钟时不做排除：保守方向是"显示"，因为藏掉一条真的在跑的 run 更糟。
        assertEquals(
            "run-unknown-time",
            AgentLiveRunFallback.latestForSession(
                nonTerminalRuns = listOf(run("run-unknown-time", 5L)),
                taskToSession = bindings,
                chatSessionId = "session-a",
                nowMillis = 0L
            )
        )
    }

    private fun NonTerminalRun(runId: String, updatedAtMillis: Long) =
        AgentLiveRunFallback.NonTerminalRun(
            runId = runId,
            taskId = "task-1",
            updatedAtMillis = updatedAtMillis
        )
}

/**
 * 停在等人的 run 不该被陈旧过滤吞掉（2026-11-14 真机缺陷）。
 *
 * ## 现场
 *
 * 三条 run 停在 `WAITING_APPROVAL`、审批 `PENDING`。审批 5 分钟后过期，但
 * `AgentStartupRecovery` 对有有效 park token 的 run 是**故意不动**的（等用户批准）。
 * 而这里的陈旧过滤把它们当成"没人写的孤儿"排除掉 —— 结果这些 run
 * **既没被终结、也不出现在界面上**：用户批准不了、取消不了，永久僵尸。
 *
 * 口径修正：`awaitingUser = true`（等审批/等回答）的 run 不参与陈旧判定。
 * 陈旧过滤仍然只针对"标着活跃其实没人写"的真孤儿。
 */
class AgentLiveRunFallbackAwaitingUserTest {

    private val now = 1_794_400_000_000L

    private val bindings = mapOf("task-1" to "session-a")

    private fun parked(runId: String, updated: Long) = NonTerminalRun(
        runId = runId,
        taskId = "task-1",
        updatedAtMillis = updated,
        awaitingUser = true
    )

    private fun running(runId: String, updated: Long) = NonTerminalRun(
        runId = runId,
        taskId = "task-1",
        updatedAtMillis = updated,
        awaitingUser = false
    )

    @Test
    fun `a run parked on the user is claimed no matter how old`() {
        assertEquals(
            "run-parked",
            AgentLiveRunFallback.latestForSession(
                nonTerminalRuns = listOf(parked("run-parked", now - 18L * 3_600_000L)),
                taskToSession = bindings,
                chatSessionId = "session-a",
                nowMillis = now
            )
        )
    }

    @Test
    fun `a parked run outranks a newer but abandoned running one`() {
        // 真机上常见：新起的一轮早就死了（孤儿），而更早那一轮还在等审批。
        // 该显示的是"等你"的那条，不是"更新的"那条。
        assertEquals(
            "run-parked",
            AgentLiveRunFallback.latestForSession(
                nonTerminalRuns = listOf(
                    parked("run-parked", now - 5L * 3_600_000L),
                    running("run-dead", now - 18L * 3_600_000L)
                ),
                taskToSession = bindings,
                chatSessionId = "session-a",
                nowMillis = now
            )
        )
    }

    @Test
    fun `two parked runs resolve to the most recently updated one`() {
        assertEquals(
            "run-newer",
            AgentLiveRunFallback.latestForSession(
                nonTerminalRuns = listOf(
                    parked("run-older", now - 9L * 3_600_000L),
                    parked("run-newer", now - 2L * 3_600_000L)
                ),
                taskToSession = bindings,
                chatSessionId = "session-a",
                nowMillis = now
            )
        )
    }

    @Test
    fun `a stale run that is not waiting on a human is still excluded`() {
        assertNull(
            AgentLiveRunFallback.latestForSession(
                nonTerminalRuns = listOf(running("run-orphan", now - 18L * 3_600_000L)),
                taskToSession = bindings,
                chatSessionId = "session-a",
                nowMillis = now
            )
        )
    }
}

/**
 * 「同一会话还有几条在等人」的计数口径。
 *
 * 运行卡一次只显示一条 run。真机上出现过三条同时停在 `WAITING_APPROVAL`：
 * 处理完卡片上这条，下一条才浮出来，中间没有任何提示 —— 用户会以为队列空了。
 * 卡片上的「还有 N 个任务在等你处理」就靠这个计数，所以它必须只数**真的在等人**、
 * **真的属于这个会话**、且**不是当前显示的那一条**。
 */
class AgentLiveRunFallbackOtherAwaitingTest {

    private val bindings = mapOf(
        "task-1" to "session-a",
        "task-2" to "session-b"
    )

    private fun run(
        runId: String,
        taskId: String = "task-1",
        awaitingUser: Boolean = true
    ) = NonTerminalRun(
        runId = runId,
        taskId = taskId,
        updatedAtMillis = 1_794_400_000_000L,
        awaitingUser = awaitingUser
    )

    @Test
    fun `an empty journal counts zero`() {
        assertEquals(
            0,
            AgentLiveRunFallback.othersAwaitingUser(emptyList(), bindings, "session-a", "run-shown")
        )
    }

    @Test
    fun `a second parked run in the same session is counted`() {
        assertEquals(
            1,
            AgentLiveRunFallback.othersAwaitingUser(
                listOf(run("run-other")),
                bindings,
                "session-a",
                "run-shown"
            )
        )
    }

    @Test
    fun `the run already on the card is not counted as another`() {
        assertEquals(
            0,
            AgentLiveRunFallback.othersAwaitingUser(
                listOf(run("run-shown")),
                bindings,
                "session-a",
                "run-shown"
            )
        )
    }

    @Test
    fun `runs belonging to another conversation are not counted`() {
        assertEquals(
            0,
            AgentLiveRunFallback.othersAwaitingUser(
                listOf(run("run-b", taskId = "task-2")),
                bindings,
                "session-a",
                "run-shown"
            )
        )
    }

    @Test
    fun `a run that is working rather than waiting is not counted`() {
        assertEquals(
            0,
            AgentLiveRunFallback.othersAwaitingUser(
                listOf(run("run-busy", awaitingUser = false)),
                bindings,
                "session-a",
                "run-shown"
            )
        )
    }

    @Test
    fun `several parked runs are all counted`() {
        assertEquals(
            2,
            AgentLiveRunFallback.othersAwaitingUser(
                listOf(run("run-two"), run("run-shown"), run("run-three")),
                bindings,
                "session-a",
                "run-shown"
            )
        )
    }

    @Test
    fun `a blank conversation never reports a queue`() {
        assertEquals(
            0,
            AgentLiveRunFallback.othersAwaitingUser(
                listOf(run("run-two")),
                bindings,
                "",
                "run-shown"
            )
        )
    }
}

/**
 * D97 / ISS-V25-03 regression coverage: a newer QUEUED run must never outrank a RUNNING,
 * PAUSING, STOPPING, WAITING_APPROVAL, WAITING_USER, PAUSED, NEEDS_REVIEW, or INTERRUPTED run
 * in the same chat session unless the user explicitly selected `preferredRunId`.
 */
class AgentLiveRunFallbackMultiTaskPriorityTest {

    private val now = 1_794_400_000_000L

    private fun stateRun(
        runId: String,
        taskId: String,
        stateName: String,
        updatedAtMillis: Long,
        awaitingUser: Boolean = stateName == "WAITING_APPROVAL" || stateName == "WAITING_USER"
    ) = NonTerminalRun(
        runId = runId,
        taskId = taskId,
        updatedAtMillis = updatedAtMillis,
        awaitingUser = awaitingUser,
        priorityBucket = NonTerminalRun.priorityFor(stateName, awaitingUser)
    )

    @Test
    fun `priorityFor maps every lifecycle state to the documented bucket`() {
        assertEquals(0, NonTerminalRun.priorityFor("WAITING_APPROVAL", awaitingUser = false))
        assertEquals(0, NonTerminalRun.priorityFor("WAITING_USER", awaitingUser = false))
        assertEquals(0, NonTerminalRun.priorityFor("RUNNING", awaitingUser = true))
        assertEquals(1, NonTerminalRun.priorityFor("RUNNING", awaitingUser = false))
        assertEquals(1, NonTerminalRun.priorityFor("PAUSING", awaitingUser = false))
        assertEquals(1, NonTerminalRun.priorityFor("STOPPING", awaitingUser = false))
        assertEquals(2, NonTerminalRun.priorityFor("PAUSED", awaitingUser = false))
        assertEquals(2, NonTerminalRun.priorityFor("NEEDS_REVIEW", awaitingUser = false))
        assertEquals(2, NonTerminalRun.priorityFor("INTERRUPTED", awaitingUser = false))
        assertEquals(3, NonTerminalRun.priorityFor("QUEUED", awaitingUser = false))
        assertEquals(3, NonTerminalRun.priorityFor("WAITING_RESOURCE", awaitingUser = false))
    }

    @Test
    fun `newer queued run never beats running pausing or stopping runs`() {
        val bindings = mapOf("task-active" to "session-a", "task-queued" to "session-a")
        for (activeState in listOf("RUNNING", "PAUSING", "STOPPING")) {
            val runs = listOf(
                stateRun("run-queued-newer", "task-queued", "QUEUED", now - 500L),
                stateRun("run-active", "task-active", activeState, now - 5_000L)
            )
            assertEquals(
                "newer QUEUED must never shadow $activeState",
                "run-active",
                AgentLiveRunFallback.latestForSession(runs, bindings, "session-a", nowMillis = now)
            )
        }
    }

    @Test
    fun `newer queued run never beats paused needs_review or interrupted runs`() {
        val bindings = mapOf("task-resumable" to "session-a", "task-queued" to "session-a")
        for (resumableState in listOf("PAUSED", "NEEDS_REVIEW", "INTERRUPTED")) {
            val runs = listOf(
                stateRun("run-queued-newer", "task-queued", "QUEUED", now - 500L),
                stateRun("run-resumable", "task-resumable", resumableState, now - 5_000L)
            )
            assertEquals(
                "newer QUEUED must never shadow $resumableState",
                "run-resumable",
                AgentLiveRunFallback.latestForSession(runs, bindings, "session-a", nowMillis = now)
            )
        }
    }

    @Test
    fun `awaiting user outranks running and queued even if caller passed a lower priority bucket`() {
        val bindings = mapOf(
            "task-await" to "session-a",
            "task-run" to "session-a",
            "task-queued" to "session-a"
        )
        val runs = listOf(
            NonTerminalRun("run-await", "task-await", now - 10_000L, awaitingUser = true, priorityBucket = 3),
            stateRun("run-running", "task-run", "RUNNING", now - 2_000L),
            stateRun("run-queued", "task-queued", "QUEUED", now - 500L)
        )
        assertEquals(
            "run-await",
            AgentLiveRunFallback.latestForSession(runs, bindings, "session-a", nowMillis = now)
        )
    }

    @Test
    fun `multi-session isolation keeps each sessions running and queued runs separate`() {
        val bindings = mapOf(
            "task-a-run" to "session-a",
            "task-a-q" to "session-a",
            "task-b-run" to "session-b",
            "task-b-q" to "session-b"
        )
        val runs = listOf(
            stateRun("run-a-q", "task-a-q", "QUEUED", now - 100L),
            stateRun("run-a-run", "task-a-run", "RUNNING", now - 4_000L),
            stateRun("run-b-q", "task-b-q", "QUEUED", now - 50L),
            stateRun("run-b-run", "task-b-run", "RUNNING", now - 6_000L)
        )
        assertEquals("run-a-run", AgentLiveRunFallback.latestForSession(runs, bindings, "session-a", nowMillis = now))
        assertEquals("run-b-run", AgentLiveRunFallback.latestForSession(runs, bindings, "session-b", nowMillis = now))
        // Foreign preferredRunId must never leak across sessions.
        assertEquals(
            "run-a-run",
            AgentLiveRunFallback.latestForSession(
                runs, bindings, "session-a", nowMillis = now, preferredRunId = "run-b-q"
            )
        )
    }

    @Test
    fun `stale running run is excluded while fresh queued run survives and vice versa`() {
        val bindings = mapOf("task-1" to "session-a", "task-2" to "session-a")
        val staleRunning = listOf(
            stateRun("run-stale-run", "task-1", "RUNNING", now - 18L * 3_600_000L),
            stateRun("run-fresh-q", "task-2", "QUEUED", now - 1_000L)
        )
        assertEquals(
            "run-fresh-q",
            AgentLiveRunFallback.latestForSession(
                staleRunning, bindings, "session-a", nowMillis = now, preferredRunId = "run-stale-run"
            )
        )
        val staleQueued = listOf(
            stateRun("run-fresh-run", "task-1", "RUNNING", now - 2_000L),
            stateRun("run-stale-q", "task-2", "QUEUED", now - 18L * 3_600_000L)
        )
        assertEquals(
            "run-fresh-run",
            AgentLiveRunFallback.latestForSession(
                staleQueued, bindings, "session-a", nowMillis = now, preferredRunId = "run-stale-q"
            )
        )
    }

    @Test
    fun `blank runId or taskId entries are ignored`() {
        val bindings = mapOf("" to "session-a", "task-valid" to "session-a")
        val runs = listOf(
            stateRun("", "task-valid", "WAITING_APPROVAL", now - 100L),
            stateRun("run-bad-task", "", "RUNNING", now - 100L),
            stateRun("run-valid", "task-valid", "QUEUED", now - 1_000L)
        )
        assertEquals(
            "run-valid",
            AgentLiveRunFallback.latestForSession(runs, bindings, "session-a", nowMillis = now)
        )
    }
}
