package com.muyuchat.mca.agent.projection

import com.muyuchat.core.agent.contract.AgentApprovalStatus
import com.muyuchat.core.agent.contract.AgentEvent
import com.muyuchat.core.agent.contract.AgentEventTypes
import com.muyuchat.core.agent.contract.AgentQuestionStatus
import com.muyuchat.core.agent.contract.AgentWorkspaceQueries
import com.muyuchat.core.chat.agent.surface.ChatAgentApprovalUi
import com.muyuchat.core.chat.agent.surface.ChatAgentInteractionLoader
import com.muyuchat.core.chat.agent.surface.ChatAgentInteractionUi
import com.muyuchat.core.chat.agent.surface.ChatAgentQuestionUi
import kotlinx.coroutines.flow.first
import org.json.JSONObject

/**
 * Reads one run's live interaction state (pending question, pending approval) for the transcript.
 *
 * ## Why the parsing lives here and not in `feature:chat`
 *
 * `feature:chat` depends only on `core:engine` and `core:designsystem`; it cannot see
 * `core:agent-contract`, so it has no `AgentEvent` to read. The app owns both, parses the contract
 * shapes once, and hands the chat the flat [ChatAgentInteractionUi] it can actually compile against.
 *
 * The approval's human-readable request is NOT on the frozen `AgentApproval` record (that carries
 * only binding hashes and a principal). The paired `tool.approval_requested` event is the
 * contract-level source, exactly as the independent page's projection documents: a flat JSON object
 * with `tool`/`action`/`read`/`write`/`network`/`args`/`path` keys. An event bound to a different
 * invocation is never used, because showing another call's targets would be a fabricated approval.
 */
class RoomAgentInteractionLoader(
    private val queries: AgentWorkspaceQueries,
    private val pageSize: Int = PAGE_SIZE
) : ChatAgentInteractionLoader {

    override suspend fun load(runId: String): ChatAgentInteractionUi? {
        if (runId.isBlank()) return null
        val snapshot = runCatching { queries.observeRun(runId).first() }.getOrNull() ?: return null

        val question = snapshot.activeQuestion
            ?.takeIf { it.status == AgentQuestionStatus.OPEN }
            ?.let {
                ChatAgentQuestionUi(
                    questionId = it.questionId,
                    text = it.text,
                    options = it.options
                )
            }

        val approval = snapshot.pendingApproval
            ?.takeIf { it.status == AgentApprovalStatus.PENDING }
            ?.let { record ->
                val request = requestFor(runId, record.approvalId)
                ChatAgentApprovalUi(
                    approvalId = record.approvalId,
                    actionLabel = request?.action,
                    toolLabel = request?.tool,
                    targets = request?.targets.orEmpty(),
                    actionable = record.status == AgentApprovalStatus.PENDING,
                    overwrites = request?.hasOverwrite == true
                )
            }

        if (question == null && approval == null) return null
        return ChatAgentInteractionUi(
            runId = runId,
            expectedRunRevision = snapshot.run.revision,
            question = question,
            approval = approval
        )
    }

    /**
     * Finds the `tool.approval_requested` event that produced this approval and reads it.
     *
     * Bounded to the newest page: an approval is created by the step that is running now, so it is
     * always at the tail. Scanning the whole history would re-read a long run for every expand.
     */
    private suspend fun requestFor(runId: String, approvalId: String): ApprovalRequest? {
        // Walk back a page at a time until the request for this approval id appears.
        var before: Long? = null
        repeat(MAX_PAGES) {
            val after = (before ?: Long.MAX_VALUE).let { if (it == Long.MAX_VALUE) 0L else it }
            val page = runCatching { queries.observeEvents(runId, after, pageSize).first() }
                .getOrNull() ?: return null
            val hit = page.events
                .filter { it.type == AgentEventTypes.TOOL_APPROVAL_REQUESTED }
                .lastOrNull { eventApprovalId(it) == approvalId }
            if (hit != null) return parseRequest(hit)
            val next = page.nextSequence ?: return null
            if (page.events.isEmpty() || next <= after) return null
            before = next
        }
        return null
    }

    /** The approval id a request event refers to, or null when it names a different call. */
    private fun eventApprovalId(event: AgentEvent): String? {
        val summary = event.summary.orEmpty()
        val json = runCatching { JSONObject(summary) }.getOrNull() ?: return null
        return json.optString("approvalId").takeIf { it.isNotBlank() }
    }

    private fun parseRequest(event: AgentEvent): ApprovalRequest? {
        val summary = event.summary.orEmpty()
        val json = runCatching { JSONObject(summary) }.getOrNull() ?: return null
        val targets = buildList {
            addAll(json.optJSONArray("write")?.toStringList().orEmpty())
            addAll(json.optJSONArray("read")?.toStringList().orEmpty())
            addAll(json.optJSONArray("network")?.toStringList().orEmpty())
            json.optString("path").takeIf { it.isNotBlank() }?.let { add(it) }
        }.distinct().take(MAX_TARGETS)
        return ApprovalRequest(
            tool = json.optString("tool").takeIf { it.isNotBlank() },
            action = json.optString("action").takeIf { it.isNotBlank() },
            targets = targets,
            hasOverwrite = json.optString("oldHash").isNotBlank()
        )
    }

    private fun org.json.JSONArray.toStringList(): List<String> =
        (0 until length()).mapNotNull { index ->
            optString(index).takeIf { it.isNotBlank() }
        }

    private data class ApprovalRequest(
        val tool: String?,
        val action: String?,
        val targets: List<String>,
        val hasOverwrite: Boolean
    )

    private companion object {
        const val PAGE_SIZE = 100
        const val MAX_PAGES = 3
        const val MAX_TARGETS = 8
    }
}
