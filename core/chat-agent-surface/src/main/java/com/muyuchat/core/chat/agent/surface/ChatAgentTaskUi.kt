package com.muyuchat.core.chat.agent.surface

/**
 * One agent task as the chat drawer lists it.
 *
 * Flat on purpose: `feature:chat` cannot see `core:agent-contract`, so the app projects the contract
 * task onto this display type (same boundary as [ChatAgentStepUi]).
 */
data class ChatAgentTaskUi(
    val taskId: String,
    /** The goal the user typed; the identity of the task in the list. */
    val goal: String,
    /**
     * The task's display status as the owner's **wire token** (e.g. `RUNNING`, `SUCCEEDED`).
     *
     * ## 为什么不是已经翻译好的 "进行中"
     *
     * 以前这里是中文文案，由 app 数据层直接拼出来。那让 `RoomAgentTaskLoader`（一个 suspend 数据层，
     * 没有也不该拿 Context）成了唯一无法跟随 i18n 迁移的地方：新写的中文界面全部走资源，这里却
     * 硬编码 14 个中文字面量。
     *
     * 现在数据层只搬运 token，翻译在渲染层完成（`ChatAgentTaskListPage` 用 `stringResource` 把
     * token 映射到资源键）。这样数据层不含用户可见文案，而未知 token 仍可原样显示以便诊断。
     */
    val statusToken: String,
    val updatedAtMillis: Long,
    /** True when the task is archived; the drawer shows archived rows only behind a filter. */
    val archived: Boolean
)

/** One page of agent tasks. */
data class ChatAgentTaskPageUi(
    val tasks: List<ChatAgentTaskUi>,
    val nextCursor: String? = null
)

/**
 * Loads agent task pages for the chat drawer.
 *
 * ## Why the chat carries this at all
 *
 * The chat is the place a user starts agent work, so it must also be where they find the work they
 * started. Keeping the list on a separate page meant "where did that task go?" had an answer the
 * transcript could not give.
 *
 * A page-taking loader rather than a `Flow`: the drawer is opened by an explicit tap, and a live
 * subscription would keep a query running for every conversation that has ever used the agent.
 */
fun interface ChatAgentTaskLoader {
    suspend fun load(cursor: String?, includeArchived: Boolean): ChatAgentTaskPageUi?

    companion object {
        /** No task list: the drawer simply shows no agent section. */
        val Unavailable: ChatAgentTaskLoader = ChatAgentTaskLoader { _, _ -> null }
    }
}

/**
 * Task-level operations the chat list offers per row.
 *
 * Import is a page-level action (it produces new tasks, so it belongs to the list header), while
 * export and delete act on one task. Delete is destructive and the caller must confirm; this surface
 * only expresses the intent.
 */
data class ChatAgentTaskActions(
    /**
     * Opens the system picker and imports one task package.
     *
     * Returns whether a picker was actually started. `false` means this host has no document
     * launcher wired, and the list can say so instead of a tap that visibly does nothing.
     */
    val onImport: () -> Boolean = { false },
    /** Offers the task as a `.zip` package through the host's document launcher. */
    val onExport: (taskId: String) -> Unit = {},
    /** Requests deletion; the host owns the confirmation dialog and the cancel policy. */
    val onRequestDelete: (taskId: String) -> Unit = {}
)
