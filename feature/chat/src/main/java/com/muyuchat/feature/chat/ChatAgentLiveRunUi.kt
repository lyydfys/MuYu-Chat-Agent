package com.muyuchat.feature.chat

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
 * Mika and IRIDIS both answer this the same way: the running turn is *visible from the moment it is
 * accepted*, with its state and step progress, and the finished summary replaces it. This type is the
 * small, flat window the transcript needs to do that.
 *
 * Display-only; it never enters a `ChatMessage`, same as [ChatAgentStepUi].
 */
data class ChatAgentLiveRunUi(
    val runId: String,
    /** One short line: "正在执行" / "等待你答复" / "等待授权" / ... Already localised by the app. */
    val statusLabel: String,
    /**
     * Why the run is in this state, when the runtime knows and the user can act on it.
     *
     * Empty means "nothing to explain" — a run that is simply working has no reason line. This
     * exists because "Agent 已暂停" alone left a user unable to tell a stop they caused from a
     * failure they could fix; the runtime already carried the typed reason and nothing published it.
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
    val running: Boolean = true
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
