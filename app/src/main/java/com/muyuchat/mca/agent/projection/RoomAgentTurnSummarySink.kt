package com.muyuchat.mca.agent.projection

import com.muyuchat.core.agent.contract.AgentEvent
import com.muyuchat.core.agent.contract.AgentEventPage
import com.muyuchat.core.agent.contract.AgentJournal
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.engine.ChatMessage
import com.muyuchat.mca.ChatMessageEntity
import com.muyuchat.mca.ChatSessionDao

/**
 * Writes a finished Agent run's summary into the conversation it was started from.
 *
 * The chat thread and the agent loop are one conversation, so the agent's conclusion has to land
 * where the conversation is. This is the production half of [ChatAgentTurnSummarySink]: the sink
 * decides *what* message to build, this decides *where* it goes and makes that durable.
 *
 * ## Why a single-message insert instead of [com.muyuchat.mca.ChatSessionStore.save]
 *
 * `save` replaces the whole session snapshot, so using it here would race the chat UI: any message
 * the user typed between the store's read and its write would be dropped. The DAO's
 * `insertMessages` appends by `(sessionId, position)`, which is the same shape the chat path already
 * uses, so a summary either lands completely or not at all and no concurrent turn is disturbed.
 *
 * ## Idempotency
 *
 * [AgentTurnSummaryWriter] keys on `runId`, and this class re-checks the terminal message before
 * inserting: a recovery path may legitimately report the same run twice, and a duplicate summary
 * bubble in the transcript would be a visible bug.
 */
class RoomAgentTurnSummarySink(
    private val journal: AgentJournal,
    private val dao: ChatSessionDao,
    /** Highest `position` currently used by the session, or -1 when it is empty. */
    private val lastPositionOf: suspend (sessionId: String) -> Int,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    /**
     * 一行总结被写进会话后通知宿主：`sessionId`。
     *
     * ## 为什么需要这条通知
     *
     * 写库本身不会让聊天页重新读。2026-11-13 真机：run 结束瞬间运行卡消失（正确），
     * 但交接消息要**重进会话或重启**才出现——用户当场看不到结论（见
     * `DELIVERY_AGENT_IN_CHAT_2026-11-13.md` §7.14）。
     *
     * 这里只**发出事实**（哪个会话多了消息），不决定谁去重读。订阅方拿到后自行刷新，
     * 因此这条通道可以独立测试，也不会与 `ChatMessageListSection` 的取消语义纠缠。
     *
     * 默认空实现：没有订阅者的宿主（测试、无人值守调度）行为完全不变。
     */
    private val onMessageInserted: (sessionId: String) -> Unit = {}
) : AgentTurnSummarySink {

    override suspend fun onAgentTurnCompleted(runId: String, chatSessionId: String?) {
        if (chatSessionId.isNullOrBlank()) return


        val snapshot = journal.readRun(runId) ?: return
        val run = snapshot.run
        val events = readAllEvents(runId)
        // Two different questions, two different writers: a succeeded run answers "what did it
        // conclude" (and that answer may re-enter later prompts), while a paused run — the user
        // pressed stop — answers "where did it stop, and can I say continue" without ever being fed
        // forward as a conclusion.
        val message = (
            AgentTurnSummaryWriter.messageFor(
                run = run,
                events = events,
                chatSessionId = chatSessionId,
                createdAtMillis = nowMillis()
            ) ?: AgentStopHandoffWriter.messageFor(
                run = run,
                events = events,
                chatSessionId = chatSessionId,
                createdAtMillis = nowMillis()
            ) ?: AgentFailureNoticeWriter.messageFor(
                run = run,
                events = events,
                chatSessionId = chatSessionId,
                createdAtMillis = nowMillis()
            )
        ) ?: return

        // A run reported twice must not produce two bubbles.
        if (alreadyPresent(chatSessionId, run.runId)) return

        // 诊断：这条交接消息落在哪个 position、以什么角色写入。
        //
        // 2026-11-13 真机读到过一条 `role=USER` 的交接消息（`content` 是"已停止：…"，
        // `reasoningContent` 却是 sink 的去重标记），说明**它确实是 sink 写的，但角色变了**。
        // 最可能的机制是两个写者都按 `position` 写 `chat_messages`，而
        // `ChatSessionStoreDao` 的 `@Insert(onConflict = REPLACE)` 会**整行静默覆盖**：
        // sink 用 `lastPosition + 1`，聊天路径的整会话保存用内存列表下标，两者可能撞同一行。
        //
        // 这几行日志是**把推断变成证据**的最小动作：真机跑一轮，对比"插入时的 position"
        // 与"之后被覆盖的 position"是否相同，就能确认或否掉这个机制。
        // 只读不改：日志本身不影响任何写入行为。
        val position = lastPositionOf(chatSessionId) + 1
        android.util.Log.w(
            "MCA-SUMMARY",
            "insert runId=" + run.runId + " session=" + chatSessionId +
                " position=" + position + " role=" + message.role.name +
                " existingCount=" + alreadyPresentCount(chatSessionId)
        )
        dao.insertMessages(listOf(message.toEntity(chatSessionId, position)))
        // 插入后再读一次，把"此刻库里该 position 上的 role"记录下来。
        // 如果后续有 REPLACE 覆盖，这条日志与之后的重读日志会对不上。
        runCatching {
            val after = dao.messages(chatSessionId).lastOrNull()
            android.util.Log.w(
                "MCA-SUMMARY",
                "after runId=" + run.runId + " lastPosition=" + (after?.position ?: -1) +
                    " lastRole=" + after?.role
            )
        }
        // 写完之后才通知：订阅方收到时消息一定已在库里，重读必然看得到。
        onMessageInserted(chatSessionId)
    }

    /**
     * 会话里已有多少条 agent 总结行（同步辅助，仅用于诊断日志）。
     *
     * 与 [alreadyPresent] 用同一个扫描口径（只看带 `agent-run:` 标记的行），
     * 但它不打额外的查询——它复用 [summarizedRunIds] 的同一张表读。
     */
    private suspend fun alreadyPresentCount(sessionId: String): Int = summarizedRunIds(sessionId).size

    /**
     * Reads the run's whole event stream.
     *
     * The summary keys on the terminal event's bounded text, and the terminal event can be anywhere in
     * the stream, so this pages until exhaustion rather than assuming it fits in one page.
     */
    private suspend fun readAllEvents(runId: String): List<AgentEvent> {
        val collected = ArrayList<AgentEvent>()
        var after = 0L
        while (true) {
            val page: AgentEventPage = journal.readEvents(runId, afterSequence = after, limit = PAGE_SIZE)
            if (page.events.isEmpty()) return collected
            collected += page.events
            val next = page.nextSequence ?: return collected
            if (next <= after) return collected
            after = next
        }
    }

    /**
     * True when this session already holds the summary bubble for [runId].
     *
     * 扫描**全部** agent 总结行，而不是只看最后一条 assistant 消息。
     *
     * 只看最后一条会漏掉这种情况：运行 A 写入总结 → 用户又正常聊一轮（末尾变成不带标记的
     * 普通回复）→ 运行 A 的总结再次投递 → 看起来"没写过"，于是写出**重复气泡**。
     */
    private suspend fun alreadyPresent(sessionId: String, runId: String): Boolean =
        summarizedRunIds(sessionId).contains(runId)

    /**
     * Marker carried in the entity's `reasoningContent` column.
     *
     * Reusing an existing column keeps this out of the Room schema: a migration for one internal
     * marker would be a worse trade than a field the chat renderer already ignores for agent turns.
     */
    private suspend fun summarizedRunIds(sessionId: String): Set<String> =
        dao.messages(sessionId)
            .asSequence()
            .filter { it.role == AGENT_ROLE }
            .mapNotNull { row ->
                row.reasoningContent
                    ?.takeIf { it.startsWith(RUN_MARKER_PREFIX) }
                    ?.removePrefix(RUN_MARKER_PREFIX)
                    ?.takeIf { it.isNotBlank() }
            }
            .toSet()

    companion object {
        private const val PAGE_SIZE = 200

        /**
         * 持久层的角色取值。
         *
         * **必须是大写 `ASSISTANT`**：聊天自身写入的是大写，且 `AssistantSessionProvenance`
         * 与 `CharacterLongTermMemory` 都以大写判定 assistant 消息。
         * 2026-11-12 真机上出现过一次不一致：Agent 写入用了协议层的小写 `assistant`，
         * 于是那条消息不被溯源与长期记忆认作 assistant（真机库里 1 条小写 vs 9 条大写）。
         */
        private const val AGENT_ROLE = "ASSISTANT"
        private const val RUN_MARKER_PREFIX = "agent-run:"
        internal const val RUN_MARKER = RUN_MARKER_PREFIX
    }
}

/**
 * Maps the projection's [ChatMessage] onto the persisted row shape.
 *
 * ## 为什么这里必须也写 `agentTraceJson`
 *
 * 这个 sink 有自己的 `toEntity`（同文件优先于 `ChatSessionPersistenceMapping` 里的那个），
 * 早先只把 `agent-run:<turnId>` 写进 `reasoningContent` 作为"这条摘要属于哪个 run"的标记。
 *
 * 2026-11-12 真机：run 成功后聊天里没有"查看轨迹"入口——消息写进去了，但**这条映射没有写
 * `agentTraceJson`**，而轨迹气泡的入口条件正是 `message.agentTrace != null`。于是聊天页把这条
 * agent 摘要当成普通回复，永远不提供轨迹。
 *
 * 标记仍保留：`alreadyPresent` 用它判重（同一 run 报告两次不能产生两个气泡）。
 * `agentTraceJson` 与标记**不是重复信息**：标记是给去重用的内部值，trace 是给渲染层用的投影。
 */
internal fun ChatMessage.toEntity(sessionId: String, position: Int): ChatMessageEntity =
    ChatMessageEntity(
        sessionId = sessionId,
        position = position,
        // 必须与 `ChatSessionPersistenceMapping.toEntity` 同一约定（`Role.name`，即大写）。
        // 这里曾经写 `.lowercase()`，于是聊天持久层读回时 `Role.valueOf("assistant")` 抛异常、
        // `getOrDefault(Role.USER)` 把 Agent 的总结**当成用户消息**渲染
        // （2026-11-13 真机库中 pos=154 就是一条 role='assistant' 但显示为用户的 Agent 总结）。
        role = role.name,
        content = content,
        createdAt = createdAt,
        tokenCount = tokenCount,
        reasoningContent = agentTrace?.let { "agent-run:${it.turnId}" }.orEmpty(),
        agentTraceJson = com.muyuchat.mca.ChatAgentTraceJson.encode(agentTrace)
    )

/** Convenience for callers that only have the run and want the marker value. */
internal fun AgentRun.summaryMarker(): String = "agent-run:$runId"
