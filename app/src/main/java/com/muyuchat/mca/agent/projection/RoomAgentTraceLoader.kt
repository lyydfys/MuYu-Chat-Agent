package com.muyuchat.mca.agent.projection

import com.muyuchat.core.agent.contract.AgentWorkspaceQueries
import com.muyuchat.core.chat.agent.surface.ChatAgentArtifactUi
import com.muyuchat.core.chat.agent.surface.ChatAgentStepUi
import com.muyuchat.core.chat.agent.surface.ChatAgentTraceLoader
import com.muyuchat.core.chat.agent.surface.ChatAgentTraceUi
import kotlinx.coroutines.flow.first

/**
 * Loads one agent turn's step timeline for the chat bubble's expand affordance.
 *
 * ## One snapshot, not a live feed
 *
 * The bubble is history: a finished turn's steps do not change, and the user expanded it to see what
 * happened. Subscribing forever would keep a query per expanded message alive; [ChatAgentTraceLoader]
 * is a plain suspend function for exactly that reason.
 *
 * ## Bounded
 *
 * At most [MAX_PAGES] pages are read, oldest-page-first until the cap, so one very long run cannot
 * make a chat scroll stall. When the cap is hit the result reports [ChatAgentTraceUi.truncated] and
 * the bubble says so instead of silently showing a prefix as if it were the whole trace.
 *
 * ## What it deliberately does not read
 *
 * No artifact catalog, no task rows, no payload blobs: the timeline needs
 * `sequence/type/summary/createdAtMillis` only. Artifacts need a `taskId` that a finished
 * `AgentTurnTrace` does not carry (it stores the run id), so listing them is a separate port decision
 * rather than something to guess at here.
 */
class RoomAgentTraceLoader(
    private val queries: AgentWorkspaceQueries,
    private val pageSize: Int = PAGE_SIZE,
    /**
     * 事件 → 这一步的工具键，用于把左列从 wire type 换成人话。
     *
     * 与 live card 同一手法（注入 lambda 而不是给 `AgentWorkspaceQueries` 加成员）：接口在
     * `core:agent-contract`，为"显示层需要"扩它会强制每个 fake 增长。
     *
     * 实现上是"一次查询取本次 run 的全部 invocation"，再按 `causationId`（即 invocationId）
     * 对上 `toolKey`；拿不到就返回空，渲染层回退到 type——**不猜**。
     */
    private val toolKeyByCausation: suspend (runId: String) -> Map<String, String> = { emptyMap() },
    /**
     * 一次性读取 run 快照，供 `taskId` 与成本使用。
     *
     * ## 为什么不用 `queries.observeRun(...).first()`
     *
     * 2026-11-12 真机：展开轨迹时界面永久停在"正在读取轨迹…"，而这里正是成本与 `taskId`
     * 的来源。`first()` 要等 Room 的 invalidation tracker 首次推送，但**展开是一次性读取**，
     * 不需要订阅变化。所以优先走注入的一次性查询（app 侧 `RoomAgentWorkspaceQueries.snapshotOnce`）；
     * 没有注入时退回 Flow 版，保证只实现契约的 fake 仍可用。
     */
    private val snapshotFor: (suspend (runId: String) -> com.muyuchat.core.agent.contract.AgentRunSnapshot?)? = null
) : ChatAgentTraceLoader {

    override suspend fun load(runId: String): ChatAgentTraceUi? {
        if (runId.isBlank()) return null
        val steps = ArrayList<ChatAgentStepUi>(pageSize)
        val artifacts = ArrayList<ChatAgentArtifactUi>()
        // The task id is what makes "查看任务详情" possible; a finished AgentTurnTrace only stores the
        // run id, so it is resolved here instead of guessed at the render layer. Unknown stays blank
        // (the bubble then hides the affordance) rather than inventing a task that cannot open.
        //
        // 同一次快照顺带取成本：run 结束时运行卡已经消失，"这轮花了多少"只有轨迹这一面还能回答。
        //
        // 加超时：这个 `first()` 等的是 Room 的 invalidation flow 首次发射。2026-11-12 真机上
        // 展开轨迹时界面**永久停在"正在读取轨迹…"**，说明这里没有返回过。等待必须有上界，
        // 否则一次挂起就把整个展开动作变成死界面；超时后退化成"没有 taskId、没有成本"，
        // 时间线本身仍然可以显示。
        // 取消不是失败：调用方（轨迹气泡）在收起卡片或列表回收时会取消这次加载。
        // 把 `CancellationException` 吞成 null 会让"被取消的加载"看起来像"没有快照"。
        val snapshot = try {
            val direct = snapshotFor
            if (direct != null) {
                direct(runId)
            } else {
                kotlinx.coroutines.withTimeout(SNAPSHOT_TIMEOUT_MILLIS) {
                    queries.observeRun(runId).first()
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        }
        val taskId = snapshot?.task?.taskId.orEmpty()
        val spent = snapshot?.run?.spentBudget
        val elapsedMillis = snapshot?.run?.let(::elapsedOf)
        // 一次查询取本 run 的全部调用：轨迹左列要用人话（"读取文件"）而不是 wire type
        // （`tool.result`）。拿不到就空表，渲染层回退 type——不猜工具名。
        val toolKeys = runCatching { toolKeyByCausation(runId) }.getOrDefault(emptyMap())
        var after = 0L
        var pages = 0
        var truncated = false
        while (pages < MAX_PAGES) {
            val page = runCatching { queries.observeEvents(runId, after, pageSize).first() }
                .getOrNull()
                // A missing run is not an error the bubble can act on: it shows its empty state.
                ?: return if (steps.isEmpty()) {
                    null
                } else {
                    ChatAgentTraceUi(
                        runId = runId,
                        steps = steps,
                        truncated = truncated,
                        taskId = taskId,
                        elapsedMillis = elapsedMillis,
                        generatedTokens = spent?.generatedTokens?.takeIf { it > 0 },
                        modelRoundTrips = spent?.modelAttempts?.takeIf { it > 0 },
                        costEstimated = spent?.estimated == true
                    )
                }
            steps += page.events.map { event -> stepOf(event, toolKeys) }
            artifacts += page.events.mapNotNull(::artifactOf)
            pages++
            val next = page.nextSequence ?: break
            if (page.events.isEmpty() || next <= after) break
            after = next
            if (pages == MAX_PAGES) truncated = true
        }
        if (steps.isEmpty()) return null
        return ChatAgentTraceUi(
            runId = runId,
            steps = steps,
            truncated = truncated,
            artifacts = artifacts.distinctBy { it.logicalPath },
            taskId = taskId,
            elapsedMillis = elapsedMillis,
            generatedTokens = spent?.generatedTokens?.takeIf { it > 0 },
            modelRoundTrips = spent?.modelAttempts?.takeIf { it > 0 },
            costEstimated = spent?.estimated == true
        )
    }

    /**
     * 这一轮的可信耗时，或 null。
     *
     * 口径与运行卡一致（`RoomAgentLiveRunLoader`）：优先 `spentBudget.runActiveTimeMillis`
     * （运行时实测的"运行态累计"），否则退回 `updatedAt - createdAt`。**不用墙上时钟差**去
     * 假装精确——那里混了排队时间，而 createdAt 目前由单调时钟写入（见 BACKLOG P1）。
     */
    private fun elapsedOf(run: com.muyuchat.core.agent.contract.AgentRun): Long? =
        AgentRunElapsed.of(
            runCreatedAtMillis = run.createdAtMillis,
            runUpdatedAtMillis = run.updatedAtMillis,
            spent = run.spentBudget
        )

    /**
     * Projects one event onto the display row.
     *
     * The summary is already bounded by the journal's own 4 KiB event-summary cap, and the type is a
     * stable wire token, so no further formatting is done here: the chat must not invent prose about
     * what the agent did.
     */
    private fun stepOf(
        event: com.muyuchat.core.agent.contract.AgentEvent,
        toolKeys: Map<String, String>
    ): ChatAgentStepUi {
        // `causationId` 就是发起这条事件的调用 id；对得上就拿它的工具键，让左列说人话。
        val toolKey = event.causationId?.let { toolKeys[it] }
        return ChatAgentStepUi(
            sequence = event.sequence,
            type = event.type,
            // 摘要为空时**不要**塞 `(event.type)`：那是 wire 值，会把
            // `(model.attempt_settled)` 这样的内部标识直接显示在步骤行上。
            // 留空即可——渲染层 `agentStepLineText` 在 `stepStatus` 为空时会用
            // 已本地化的「第 N 步…」文案兜底。
            summary = event.summary?.takeIf { it.isNotBlank() }.orEmpty(),
            atMillis = event.createdAtMillis,
            // 即使没有 toolKey 也要给标题：`AgentStepTitle.of(null, type)` 会返回
            // `kind:model` / `kind:run` 这类种类兜底。此前这里写 `.orEmpty()`，
            // 于是模型事件与运行事件在界面上直接显示原始事件码
            // （真机实测出现 `model.attempt_started` / `run.terminal`）。
            title = AgentStepTitle.of(toolKey, event.type)
        )
    }

    /**
     * Projects an `artifact.committed` event onto a row, or null for every other event.
     *
     * `AgentArtifactStore` writes the committed logical path into the event summary as
     * `"artifact committed: <path>"`. Reading that is deliberate: the alternative is handing the
     * transcript renderer a workspace file port, and the event is the authoritative record of the
     * commit either way.
     */
    private fun artifactOf(event: com.muyuchat.core.agent.contract.AgentEvent): ChatAgentArtifactUi? {
        if (event.type != com.muyuchat.core.agent.contract.AgentEventTypes.ARTIFACT_COMMITTED) {
            return null
        }
        val prefix = ARTIFACT_EVENT_PREFIX
        val raw = event.summary.orEmpty()
        val path = raw.removePrefix(prefix).trim()
        if (path.isEmpty() || path == raw) return null
        return ChatAgentArtifactUi(
            logicalPath = path,
            displayName = path.substringAfterLast('/').ifBlank { path },
            sequence = event.sequence
        )
    }

    private companion object {
        /**
         * 单次快照查询的上限。
         *
         * 与工具超时、事件提交同一条教训：结构化并发路径上的等待必须有界。5 秒远大于一次本地
         * Room 查询（真机上是毫秒级），又远小于用户会以为"卡死"的时长。
         */
        const val SNAPSHOT_TIMEOUT_MILLIS: Long = 5_000L
        /** One page is 100 events in the workspace feed; match it so the two agree on ordering. */
        const val PAGE_SIZE = 100

        /** Two pages cover a normal multi-step run; beyond that the bubble reports truncation. */
        const val MAX_PAGES = 2

        /** `AgentArtifactStore`'s summary prefix; see [artifactOf]. */
        const val ARTIFACT_EVENT_PREFIX = "artifact committed: "
    }
}
