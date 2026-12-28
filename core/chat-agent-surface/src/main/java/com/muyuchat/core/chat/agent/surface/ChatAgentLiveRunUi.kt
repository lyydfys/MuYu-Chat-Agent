package com.muyuchat.core.chat.agent.surface

/**
 * The agent turn that is running *right now* in this conversation.
 *
 * ## Why this exists
 *
 * Submitting an agent turn creates a task and starts a run, then returns. The chat's next visible
 * thing is the finished summary, which can be a minute or more later. With nothing on screen in
 * between, a working agent and a dead one look identical — the user's report was "仿佛卡死"
 * (feels frozen), and that is the correct read of an empty waiting screen.
 *
 * The running turn is *visible from the moment it is accepted*, with its state and step progress,
 * and the finished summary replaces it. This type is the small, flat window the transcript needs to
 * do that.
 *
 * Display-only; it never enters a `ChatMessage`, same as [ChatAgentStepUi].
 */
data class ChatAgentLiveRunUi(
    val runId: String,
    /**
     * The run's status as a **wire token** (`RUNNING` / `QUEUED` / `WAITING_APPROVAL` / …),
     * plus [awaitingUser] telling whether the wait is on the user rather than on a resource.
     *
     * ## 为什么是 token 而不是"Agent 正在执行"
     *
     * 这个文案以前由 app 数据层（`RoomAgentLiveRunLoader`）直接拼中文。与任务列表同一类问题：
     * 数据层是 suspend 查询层，没有也不该拿 Context，于是它是全仓 i18n 迁移里唯一跟不上的角落。
     * 现在数据层只搬 token，译文在 `AgentLiveRunCard` 里由 `stringResource` 完成。
     *
     * 未知 token 由渲染层原样显示，保留诊断能力。
     */
    val statusToken: String,
    /**
     * True when the run is parked on the user (a pending question or approval) rather than working.
     *
     * 与 [statusToken] 分开：token 说明"卡在哪个状态"，这个布尔说明"是不是在等人"。
     * `WAITING_APPROVAL` 与 `WAITING_USER` 都要显示成"等待你…"，而 `WAITING_RESOURCE` 不是——
     * 把一个布尔折进 token 会逼数据层再编一套复合字符串。
     */
    val awaitingUser: Boolean = false,
    /**
     * Why the run is in this state, as a **token** (`reason:BUDGET_LIMIT` / `reason_raw:<code>`),
     * or empty when there is nothing to explain.
     *
     * 空表示"没什么要解释的"：一个正常工作的运行没有原因行。这个字段存在的原因是
     * 单说「Agent 已暂停」时，用户分不清"自己按的停"与"运行时的限制"，而 `BUDGET_LIMIT`
     * 看起来像故障其实是可调整的上限。运行时一直带着这个 typed reason，只是此前没人发布它。
     *
     * ## 为什么是 token
     *
     * 这是**瞬时投影**（每秒轮询重建、从不落库），所以只搬 token、由渲染层按当前语言翻译。
     * 注意与停止交接摘要的区别：那段文字会被写进 `ChatMessage.content` 并存库，写入即固化语言，
     * 想跟随切换必须改消息格式，不在本类型的范围内。
     *
     * `reason_raw:` 前缀表示"未映射的原因"：渲染层原样显示码，绝不替换成猜测。
     */
    val reasonLabel: String = "",
    /** Steps the run has recorded so far. The counter is the cheapest "it is alive" signal. */
    val stepCount: Int,
    /**
     * When the run last committed anything, in epoch millis; `0` when unknown.
     *
     * The step counter tells the user the run has *done* something, not that it is doing something
     * now. A run waiting minutes on one provider call shows the same step count as a wedged one,
     * which is exactly the "仿佛卡死" ambiguity this card exists to remove. The card renders an
     * elapsed-since-progress line from this, so "quiet for 20s" and "quiet for 3 minutes" stop
     * looking identical.
     */
    val lastActivityAtMillis: Long = 0L,
    /** Newest steps, oldest first, for the expanded view. Bounded by the loader. */
    val recentSteps: List<ChatAgentStepUi> = emptyList(),
    /** True while the run is still able to progress on its own (i.e. not waiting on the user). */
    val running: Boolean = true,
    /**
     * 本次运行到目前为止生成的 token 数；null 表示"没测到"，不是"测到 0"。
     *
     * 为什么用可空类型而不是 0：契约里的 AgentSpentBudget 用 0 表示"还没记过账"，一个刚被受理、
     * 尚未产生模型调用的运行同样是 0。若把 0 当成测量结果，卡片就会在什么都没发生时先写一个
     * "0 token"，把"未知"伪装成"精确的零"。转换责任在 loader（0 → null），渲染侧再把 null
     * 渲染成空：这一层只是把"有没有值"这件事说清楚，不替数据源猜。
     */
    val generatedTokens: Int? = null,
    /**
     * 本次运行已经用掉的时间（毫秒），null 表示未知。
     *
     * 语义是"这次运行已经过去了多久"，不是"模型往返耗时"：等待用户答复、排队等资源的时间同样
     * 计入，因为这个数字要回答用户真正在问的那句"它到底跑多久了"。具体用哪个来源由 loader 决定
     * 并写在 loader 的注释里，本类型只负责搬运，不做单位换算，也不在渲染层四舍五入成"估算值"。
     */
    val elapsedMillis: Long? = null,
    /**
     * 模型往返次数：一次模型调用算一次，与契约里的 AgentSpentBudget.modelAttempts 一一对应。
     *
     * 它是"这次运行问了几次模型"的计数，和步数不同 —— 一步可能包含一次工具调用加一次模型
     * 往返，两者相等时才说明工具是本地完成的。用户用它判断成本花在"算"还是"做"上。
     */
    val modelRoundTrips: Int? = null,
    /**
     * 上面这些数字是不是估算值；true 时卡片必须标出「估算」，不允许显示成精确测量。
     *
     * 默认 false 而不是 true：默认值代表"没有估算声明"，一个还没填成本字段的运行不该凭空获得
     * 一个"估算"标记。真正的估算事实由 loader 从 run snapshot 的 spentBudget.estimated 搬过来。
     */
    val estimated: Boolean = false,
    /**
     * 同一会话里**另外还有几条** run 停在等人（不含本卡这条）。
     *
     * 运行卡一次只显示一条（取最近更新的那条，与单槽调度一致）。真机上出现过三条同时停在
     * `WAITING_APPROVAL`：处理完卡片上这条，下一条才浮出来，而中间没有任何提示告诉用户
     * "后面还排着两条" —— 用户会以为自己已经处理完了。这个计数就是让队列可见。
     *
     * 0 表示没有更多，渲染层据此整行隐藏。
     */
    val otherAwaitingCount: Int = 0,
    /**
     * 这个 run 前面还有几个任务在排队；null 表示"不知道"或"这一轮没有排队"。
     *
     * ## 为什么需要它
     *
     * 单执行槽下，用户在另一个会话发起任务时，那个 run 会停在 `QUEUED` 直到前面的任务结束。
     * 只显示「排队中」和显示「排队中 · 前面还有 2 个任务」是完全不同的两件事：前者和卡死
     * 无法区分（用「Waiting for another task to finish with…」这类提示说明等待原因，解决的正是这个问题），
     * 后者告诉用户「它在等别人，不是我坏了」。
     *
     * ## 为什么是 null 而不是 0
     *
     * 0 是一个测量结果（"前面没人"），null 是"没有这个信息"。渲染层据此隐藏整段，
     * 不会把未知写成「前面还有 0 个任务」。
     */
    val queueAheadCount: Int? = null,
    /**
     * Authoritative run revision carried alongside [queuedInterjections] so edit/retract commands
     * pass optimistic-concurrency validation directly to `AgentRunOwner`.
     */
    val expectedRunRevision: Long = 0L,
    /**
     * Undelivered user interjections currently buffered for this run (live queue and/or durable
     * `PAUSED` store). Empty when nothing is pending; renders no extra chrome when empty.
     */
    val queuedInterjections: List<ChatAgentQueuedInterjectionUi> = emptyList()
)

/** Flat display projection of one queued/claimed user interjection attached to a live run. */
data class ChatAgentQueuedInterjectionUi(
    val interjectionId: String,
    val text: String,
    val version: Long = 1L,
    val statusToken: String = "QUEUED"
)

/**
 * Loads the conversation's in-flight agent run, or null when there is none.
 *
 * Called repeatedly while a run is live, so an implementation must be cheap: one task page read and
 * one run snapshot. Returning null is the normal terminal signal — the caller stops polling.
 */
fun interface ChatAgentLiveRunLoader {
    suspend fun load(chatSessionId: String): ChatAgentLiveRunUi?

    companion object {
        /** No live surface: the transcript shows only finished turns. */
        val Unavailable: ChatAgentLiveRunLoader = ChatAgentLiveRunLoader { null }
    }
}
