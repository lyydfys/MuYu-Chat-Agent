package com.muyuchat.core.chat.agent.surface

/**
 * One row of an agent turn's step timeline, as the chat shows it when a turn is expanded.
 *
 * ## Why a flat view type instead of a contract event
 *
 * The chat module must not read the agent contract: `feature:chat` is downstream of it, and the
 * transcript needs only four display fields out of a dozen persisted ones. Flattening here keeps the
 * Compose surface decoupled from `AgentEvent`'s shape, so an event-schema change lands in the app
 * adapter instead of every chat file.
 *
 * ## Context isolation
 *
 * This type is **display-only and must never be written into a `ChatMessage`**. `ChatContextComposer`
 * keeps exactly one agent turn per run (`kind == "summary"` with a non-blank `finalSummary`) and
 * drops everything else; a step row entering the prompt would re-teach the model the twenty tool
 * results the projection exists to exclude. [AgentTraceExpansion] lives in Composable state for
 * that reason, and a test pins the projection's output against it.
 */
data class ChatAgentStepUi(
    /** Stable per run; also the Compose list key. */
    val sequence: Long,
    /** Wire event type (`tool.result`, `model.attempt_settled`, ...). */
    val type: String,
    /** One short line: what happened. Already bounded by the journal's 4 KiB event summary cap. */
    val summary: String,
    val atMillis: Long,
    /**
     * 这一步的状态 token（`SUCCEEDED` / `RUNNING` / `FAILED` / `CANCELLED`），空表示未知。
     *
     * ## 为什么单独一个字段，而不是把 [summary] 改成 token
     *
     * [summary] 有两个来源：运行卡里是"第 3 步已完成"这种**派生行**，轨迹气泡里是 journal 的
     * **事件原文**。把 summary 整体 token 化会毁掉后者（它是诊断依据，必须原样显示）。
     *
     * 所以派生行独立出来：运行卡用 [stepStatus] + [sequence] 在渲染期拼"第 N 步已完成"，
     * 轨迹气泡继续显示 [summary] 原文。同一份数据，两条渲染路径各取所需。
     *
     * 默认空串：既有 fixture 与 trace loader 不必知道这个字段，空表示"没有状态可拼"。
     */
    val stepStatus: String = "",
    /**
     * 这一步在做什么，以**稳定 token** 表示（如 `read_text` / `family:device` / `kind:model`）。
     *
     * ## 为什么是 token 不是"读取文件"
     *
     * 这个字段曾经承载中文字面量，由 app 的 suspend 数据层（`AgentStepTitle`）直接拼出来——
     * 与任务状态、运行状态同一类问题：数据层没有也不该拿 `Context`，于是 i18n 迁移跟不上的
     * 角落又多了一处。现在数据层只产出 token，译文在渲染层（`AgentLiveRunCard.agentStepTitleText`）
     * 完成，未知工具也不会显示成空白。
     *
     * 与 [summary] 的分工不变：`summary` 是 journal 自己的行（常是模型侧 token 或 JSON 片段），
     * `title` 是给人看的那一半，只是现在这一半是"标识 + 渲染期翻译"。
     *
     * 默认空串保持既有 fixture 与 loader 编译不变；空表示"没有标题可用"，渲染层回退到 [type]，
     * 而不是编一个不存在的动作。
     */
    val title: String = ""
)

/** A finished agent turn's expandable detail: its step timeline, newest last. */
data class ChatAgentTraceUi(
    val runId: String,
    val steps: List<ChatAgentStepUi>,
    /** True when the run had more events than one page; the list is then the newest page only. */
    val truncated: Boolean = false,
    /**
     * Artifacts this turn committed, in commit order.
     *
     * Defaulted to empty so a loader that only knows the step timeline (or a test fixture) keeps
     * working; the bubble simply renders no artifact section.
     */
    val artifacts: List<ChatAgentArtifactUi> = emptyList(),
    /**
     * The task this run belongs to, when the loader could resolve it.
     *
     * Blank means **unknown**, not "no task": a run whose task row is gone has nothing to open, and
     * [openableTaskId] turns that into "no affordance" rather than a button that does nothing. The
     * default keeps every existing loader and fixture compiling without claiming a task it never
     * read.
     */
    val taskId: String = "",
    /**
     * 这一轮**结束后**仍然值得看到的三项成本：已耗时、生成 token、模型往返次数。
     *
     * ## 为什么放在轨迹里
     *
     * 运行卡只在 run 活着时存在；run 一结算，那张卡就消失，"这轮花了多少"随之消失。
     * Mika / IRIDIS 都会在任务结束后留下这一行——用户在事后才有心情关心成本，而那正是
     * 运行卡已经收起的时刻。轨迹是历史面，它本来就是"事后看"的地方，放在这里最合适。
     *
     * ## 为什么是三个可空值而不是一个格式好的字符串
     *
     * 单位换算与文案属于渲染层（数据层没有 Context）。这里只搬数字；`null` 表示"没有可信值"，
     * 渲染层据此整段不显示——绝不把"未知"写成一个 0。
     *
     * 默认全为 null：既有 loader 与 fixture 不必知道这三个字段，气泡就不渲染成本行。
     */
    val elapsedMillis: Long? = null,
    val generatedTokens: Int? = null,
    val modelRoundTrips: Int? = null,
    /** 上面这些数字是否含估算值（来自 `spentBudget.estimated`）；true 时渲染层必须标出「估算」。 */
    val costEstimated: Boolean = false
)

/**
 * The task id the bubble may offer as "查看任务详情", or null when there is nothing to open.
 *
 * Deliberately a null-returning function instead of a boolean: the caller needs the id to call the
 * host's detail slot, and "unknown" must be indistinguishable from "absent" at that call site. A
 * blank string is the wire-level spelling of unknown here, so it is normalized away exactly once,
 * in one place, instead of at every render of the button.
 */
fun ChatAgentTraceUi.openableTaskId(): String? =
    taskId.trim().takeIf { it.isNotEmpty() }


/**
 * Loads a turn's step timeline on demand.
 *
 * Called only when the user expands a turn: reading the events eagerly would run a query per agent
 * message in every conversation. The app implementation holds the real agent queries port.
 */
fun interface ChatAgentTraceLoader {
    suspend fun load(runId: String): ChatAgentTraceUi?

    companion object {
        /** Nothing to show: the bubble stays a summary line. */
        val Unavailable: ChatAgentTraceLoader = ChatAgentTraceLoader { null }
    }
}
