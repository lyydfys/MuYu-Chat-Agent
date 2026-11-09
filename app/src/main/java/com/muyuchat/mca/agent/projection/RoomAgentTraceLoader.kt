package com.muyuchat.mca.agent.projection

import com.muyuchat.core.agent.contract.AgentWorkspaceQueries
import com.muyuchat.feature.chat.ChatAgentArtifactUi
import com.muyuchat.feature.chat.ChatAgentStepUi
import com.muyuchat.feature.chat.ChatAgentTraceLoader
import com.muyuchat.feature.chat.ChatAgentTraceUi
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
    private val pageSize: Int = PAGE_SIZE
) : ChatAgentTraceLoader {

    override suspend fun load(runId: String): ChatAgentTraceUi? {
        if (runId.isBlank()) return null
        val steps = ArrayList<ChatAgentStepUi>(pageSize)
        val artifacts = ArrayList<ChatAgentArtifactUi>()
        var after = 0L
        var pages = 0
        var truncated = false
        while (pages < MAX_PAGES) {
            val page = runCatching { queries.observeEvents(runId, after, pageSize).first() }
                .getOrNull()
                // A missing run is not an error the bubble can act on: it shows its empty state.
                ?: return if (steps.isEmpty()) null else ChatAgentTraceUi(runId, steps, truncated)
            steps += page.events.map(::stepOf)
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
            artifacts = artifacts.distinctBy { it.logicalPath }
        )
    }

    /**
     * Projects one event onto the display row.
     *
     * The summary is already bounded by the journal's own 4 KiB event-summary cap, and the type is a
     * stable wire token, so no further formatting is done here: the chat must not invent prose about
     * what the agent did.
     */
    private fun stepOf(event: com.muyuchat.core.agent.contract.AgentEvent): ChatAgentStepUi =
        ChatAgentStepUi(
            sequence = event.sequence,
            type = event.type,
            summary = event.summary?.takeIf { it.isNotBlank() } ?: "(${event.type})",
            atMillis = event.createdAtMillis
        )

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
        /** One page is 100 events in the workspace feed; match it so the two agree on ordering. */
        const val PAGE_SIZE = 100

        /** Two pages cover a normal multi-step run; beyond that the bubble reports truncation. */
        const val MAX_PAGES = 2

        /** `AgentArtifactStore`'s summary prefix; see [artifactOf]. */
        const val ARTIFACT_EVENT_PREFIX = "artifact committed: "
    }
}
