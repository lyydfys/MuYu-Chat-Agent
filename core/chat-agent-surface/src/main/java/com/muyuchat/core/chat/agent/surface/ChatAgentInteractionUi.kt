package com.muyuchat.core.chat.agent.surface

/**
 * A pending clarification question from the agent, shown in the transcript where it was asked.
 *
 * The agent's question is part of the conversation: the user typed the goal in the chat, so the
 * answer belongs there too. Routing it to a separate page is what made the independent workspace
 * necessary in the first place, and an unanswered question leaves the run parked in
 * `WAITING_USER` with no way forward from the chat.
 *
 * Display-only, never written into a `ChatMessage`; see the context-isolation note on
 * [AgentTraceBubble].
 */
data class ChatAgentQuestionUi(
    val questionId: String,
    /** The model's clarification text. Bounded to 4 KiB by the contract, so it renders as-is. */
    val text: String,
    /** Up to three suggested answers; empty means free-text only. */
    val options: List<String>
)

/**
 * A pending tool approval, shown in the transcript.
 *
 * Deliberately the *minimum* a user needs to decide: which action, on what, and whether it is still
 * actionable. The independent page's full approval sheet shows hashes, epochs and policy versions
 * because it is also the audit view; the chat only has to answer "should this run?", and a
 * twenty-field card in a conversation would be read as noise.
 *
 * The security-relevant facts stay: the one-shot nature is stated, and the target list is shown so a
 * write is never approved blind.
 */
data class ChatAgentApprovalUi(
    val approvalId: String,
    /** Human action name, e.g. "写入文件". Null when the runner supplied none — never invented. */
    val actionLabel: String?,
    /** Tool label for the header, e.g. "terminal.exec". Null when unavailable. */
    val toolLabel: String?,
    /** Absolute or logical targets this approval covers. */
    val targets: List<String>,
    /** True while the approval can still be decided; false once it expired or was consumed. */
    val actionable: Boolean,
    /** Whether deciding it will overwrite existing bytes. */
    val overwrites: Boolean
)

/**
 * What the chat needs to render an agent turn's live interaction state.
 *
 * [expectedRunRevision] is not display state: `AnswerAgentQuestion` and `ResolveAgentApproval` are
 * both optimistic-concurrency commands that carry the revision the user decided against. Passing a
 * stale one is rejected by the owner, so the value the snapshot reported has to travel with the card
 * rather than being re-read at submit time (which would race a concurrent step).
 */
data class ChatAgentInteractionUi(
    val runId: String,
    val expectedRunRevision: Long,
    val question: ChatAgentQuestionUi? = null,
    val approval: ChatAgentApprovalUi? = null
)

/**
 * Loads a run's live interaction state for the transcript.
 *
 * Called for the turns currently on screen, not once: a run can start waiting after its summary
 * message was already rendered, and the card has to appear without a page reload.
 */
fun interface ChatAgentInteractionLoader {
    suspend fun load(runId: String): ChatAgentInteractionUi?

    companion object {
        /** No interaction surface: the transcript shows summaries only. */
        val Unavailable: ChatAgentInteractionLoader = ChatAgentInteractionLoader { null }
    }
}
