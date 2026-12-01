package com.muyuchat.mca.agent.data

import com.muyuchat.core.agent.contract.AgentEventPage
import com.muyuchat.core.agent.contract.AgentRunSnapshot
import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.core.agent.contract.AgentTaskPage
import com.muyuchat.core.agent.contract.AgentTaskQuery
import com.muyuchat.core.agent.contract.AgentWorkspaceQueries
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map

/**
 * Read-only Room projection for the Agent page.
 *
 * Every observation is derived from persisted rows and never starts/retries model work. Queries are
 * bounded by [AgentDataLimits]; task paging fetches `limit + 1` rows only to compute the next cursor.
 */
class RoomAgentWorkspaceQueries(
    private val taskDao: AgentTaskDao,
    private val runDao: AgentRunDao,
    private val eventDao: AgentEventDao,
    private val stepDao: AgentStepDao,
    private val approvalDao: AgentApprovalDao,
    private val questionDao: AgentQuestionDao,
    private val artifactDao: AgentArtifactDao,
    /**
     * Tool key per step, for the live card's one-line "what is it doing".
     *
     * Null by default so every existing construction site (including tests) keeps compiling and
     * simply reports no tool key; the live card then falls back to the step kind instead of
     * printing an invented tool name.
     */
    private val invocationDao: AgentInvocationDao? = null
) : AgentWorkspaceQueries {
    override fun observeTasks(query: AgentTaskQuery): Flow<AgentTaskPage> {
        require(query.limit in 1..AgentDataLimits.MAX_TASK_PAGE_LIMIT) {
            "task page limit must be in 1..${AgentDataLimits.MAX_TASK_PAGE_LIMIT}"
        }
        val cursor = query.cursor?.let { raw ->
            AgentTaskCursor.decode(raw)
                ?: throw IllegalArgumentException("task cursor is not a valid page key")
        }
        val fetchLimit = query.limit + 1
        val daoFlow = if (cursor == null) {
            taskDao.observePage(
                includeArchived = query.includeArchived,
                cursorUpdatedAt = null,
                cursorTaskId = null,
                limit = fetchLimit
            )
        } else {
            taskDao.observePage(
                includeArchived = query.includeArchived,
                cursorUpdatedAt = cursor.first,
                cursorTaskId = cursor.second,
                limit = fetchLimit
            )
        }
        return daoFlow.map { entities -> entities.toTaskPage(query.limit) }
    }

    override fun observeRun(runId: String): Flow<AgentRunSnapshot> =
        runDao.observe(runId).map { runEntity -> snapshotOf(runEntity, runId) }.filterNotNull()

    /**
     * 一次性读取 run 快照（不走 Flow）。
     *
     * ## 为什么需要它
     *
     * 2026-11-12 真机：展开轨迹气泡时界面永久停在"正在读取轨迹…"，而轨迹的 `taskId` 与
     * 成本（token / 往返 / 耗时）全部来自 `observeRun(...).first()`。那个 Flow 在展开路径上
     * 没有按时发射，于是整段成本为空。
     *
     * `first()` 需要等 Room 的 invalidation tracker 首次推送；一次性展开是**读当前值**，
     * 不需要订阅变化，所以直接查 DAO 更直接，也没有等待。给 Flow 版加 5 秒上限只是止血，
     * 真正该做的是在展开路径上不做订阅。
     */
    suspend fun snapshotOnce(runId: String): AgentRunSnapshot? =
        snapshotOf(runDao.find(runId), runId)

    private suspend fun snapshotOf(
        runEntity: AgentRunEntity?,
        runId: String
    ): AgentRunSnapshot? {
        if (runEntity == null) return null
        val task = taskDao.find(runEntity.taskId) ?: return null
        return AgentRunSnapshot(
            run = AgentEntityMappers.toContract(runEntity),
            task = AgentEntityMappers.toContract(task),
            activeQuestion = questionDao.findOpenForRun(runId)
                ?.let(AgentEntityMappers::toContract),
            pendingApproval = approvalDao.findPendingForRun(runId)
                ?.let(AgentEntityMappers::toContract),
            steps = stepDao.listByRun(runId, AgentDataLimits.MAX_STEP_PAGE_LIMIT)
                .map(AgentEntityMappers::toContract),
            artifacts = artifactDao
                .listByRun(runId, AgentDataLimits.MAX_ARTIFACT_PAGE_LIMIT)
                .map { AgentEntityMappers.toStoredArtifact(it).artifact }
        )
    }

    /**
     * Tool key for each of this run's steps, keyed by `stepId`.
     *
     * One query per call, on the live-card poll path only. The card needs "which tool is running"
     * to say something a person understands; the step row itself carries no tool key, and reading
     * the frozen arguments payload would be far more expensive for a line that only needs the
     * verb. Returns an empty map when no invocation DAO was supplied.
     */
    suspend fun toolKeysByStep(runId: String): Map<String, String> {
        val dao = invocationDao ?: return emptyMap()
        return dao.listByRun(runId, AgentDataLimits.MAX_STEP_PAGE_LIMIT)
            .associate { it.stepId to it.toolKey }
    }

    /**
     * 本次 run 每个调用 id（`invocationId`）对应的工具键，供**轨迹展开**的左列说人话。
     *
     * 与 [toolKeysByStep] 的区别只是键：运行卡按 stepId 对（它手里是 step），而轨迹气泡手里是
     * **事件**，事件的 `causationId` 就是发起它的 invocationId。
     *
     * 一次查询、有界：展开是用户显式动作，不是轮询路径。没有 invocation DAO 时返回空表，
     * 渲染层据此回退到 wire type——**不猜工具名**。
     */
    suspend fun invocationToolKeysByInvocation(runId: String): Map<String, String> {
        val dao = invocationDao ?: return emptyMap()
        return dao.listByRun(runId, AgentDataLimits.MAX_STEP_PAGE_LIMIT)
            .associate { it.invocationId to it.toolKey }
    }

    /**
     * 这个 run 前面还有几个没结束的任务在等同一个执行槽；无法判断时返回 null。
     *
     * ## 为什么需要一次扫描
     *
     * 单槽调度下，"排队中"和"卡死"在界面上长得一样。要区分它们，唯一诚实的依据是
     * "前面还有几个 run 没结束"——那个数字会随着前面的任务完成而减少，用户看得到进展。
     *
     * ## 口径
     *
     * 只看**非终态** run（运行中的那个本身也算一个等待者，这正是用户想知道的"还要等谁"），
     * 并且只数 `createdAt` 严格早于本 run 的：同一个 `createdAt` 是竞态下的正常现象，一律排除
     * 以免把本 run 自己数进去。
     *
     * ## 已知失真
     *
     * `agent_runs.createdAt` 目前由运行时用**单调时钟**写入（不是墙上时钟），所以它的绝对值
     * 没有"日期"含义；这里只用它做**同一进程内的先后比较**，这恰好是可比的部分。跨进程重启后
     * 时间基准会变，排序可能失真——那种情况下卡片会显示一个可能偏大的位置，但绝不会把未知
     * 说成"前面没人"。真正的修法是让日期字段改用墙上时钟（见 BACKLOG P1），届时本方法无需改动。
     */
    suspend fun activeRunsAheadOf(runId: String): Int? {
        val self = runDao.find(runId) ?: return null
        val states = AgentRunState.entries.filterNot { it.isTerminal }.map { it.name }
        val active = runCatching {
            runDao.listNonTerminalActive(states, AgentDataLimits.MAX_CHILD_PAGE_LIMIT)
        }.getOrNull() ?: return null
        return queuedAheadCount(self.runId, self.createdAt, active.map { it.runId to it.createdAt })
    }

    override fun observeEvents(runId: String, afterSequence: Long, limit: Int): Flow<AgentEventPage> {
        require(afterSequence >= 0L) { "afterSequence must not be negative" }
        require(limit in 1..AgentDataLimits.MAX_EVENT_PAGE_LIMIT) {
            "event page limit must be in 1..${AgentDataLimits.MAX_EVENT_PAGE_LIMIT}"
        }
        return eventDao.observePage(runId, afterSequence, limit).map { entities ->
            val events = entities.map(AgentEntityMappers::toContract)
            AgentEventPage(events = events, nextSequence = events.lastOrNull()?.sequence)
        }
    }
}

/**
 * 数出排在 `self` 前面的未结束 run；纯函数，便于把"排队位置"的口径钉成测试。
 *
 * 规则：
 * - 排除自己（同一 `runId`）；
 * - 只数 `createdAt` **严格早于** 自己的：同一时间戳是竞态下的正常现象，一律不计，
 *   否则会把同批创建的兄弟任务误算成"前面还有"；
 * - 输入是"活跃 run 的 (runId, createdAt) 列表"，不含终态（调用方已经筛过）。
 *
 * 返回 0 表示"轮到它了"，这与"不知道"（null，由调用方决定）是两件事。
 */
internal fun queuedAheadCount(
    selfRunId: String,
    selfCreatedAt: Long,
    activeRuns: List<Pair<String, Long>>
): Int = activeRuns.count { (runId, createdAt) ->
    runId != selfRunId && createdAt < selfCreatedAt
}
