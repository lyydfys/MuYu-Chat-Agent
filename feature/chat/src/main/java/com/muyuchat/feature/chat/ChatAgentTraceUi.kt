package com.muyuchat.feature.chat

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
     * What this step is doing, in words a person would use ("读取文件", "启动应用").
     *
     * Separate from [summary] on purpose. [summary] is the journal's own line and is often a
     * model-facing token (`第 2 步已完成` or a JSON fragment); this is the human half, derived from
     * the tool key the way IRIDIS' `StepTitle` does it. Defaulted to blank so every existing fixture
     * and loader keeps compiling, and so a caller with no tool key shows the summary alone rather
     * than an invented title.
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
    val artifacts: List<ChatAgentArtifactUi> = emptyList()
)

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
