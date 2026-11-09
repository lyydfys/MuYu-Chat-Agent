package com.muyuchat.feature.chat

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
    /** Human status line, e.g. "进行中" / "已完成" / "已归档". Already projected by the app. */
    val statusLabel: String,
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
