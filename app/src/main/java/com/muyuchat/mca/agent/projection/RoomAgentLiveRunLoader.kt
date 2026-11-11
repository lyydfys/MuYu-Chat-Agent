package com.muyuchat.mca.agent.projection

import com.muyuchat.core.agent.contract.AgentRunSnapshot
import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.core.agent.contract.AgentWorkspaceQueries
import com.muyuchat.feature.chat.ChatAgentLiveRunLoader
import com.muyuchat.feature.chat.ChatAgentLiveRunUi
import com.muyuchat.feature.chat.ChatAgentStepUi
import kotlinx.coroutines.flow.first

/**
 * Finds the conversation's in-flight agent run so the transcript can show it while it works.
 *
 * ## How it finds the run without extra state
 *
 * The app already persists a task -> conversation binding (`AgentTaskChatBinding`) so a finished
 * summary can land back in the right thread. This loader reads that same binding backwards: the
 * tasks belonging to this conversation, newest first, and the first one whose last run has not
 * settled is the live one. That avoids threading a run id through the send path and the UI state
 * store, and it still finds a run that was started before a process restart.
 *
 * ## Cost
 *
 * One task page plus one run snapshot, no wide scans: the caller polls once a second while a run is
 * live and stops as soon as this returns null.
 */
class RoomAgentLiveRunLoader(
    private val queries: AgentWorkspaceQueries,
    private val runIdFor: (chatSessionId: String) -> String?,
    private val onSettled: (chatSessionId: String) -> Unit = {},
    /**
     * Tool key per step, so the card can say *what* is running instead of only a step number.
     *
     * A separate lambda rather than a method on [AgentWorkspaceQueries]: that interface lives in
     * `core:agent-contract`, and adding a member would force every implementation and test fake to
     * grow one for a display-only concern. Defaulted to "no keys", which degrades to the step kind.
     */
    private val toolKeysFor: suspend (runId: String) -> Map<String, String> = { emptyMap() }
) : ChatAgentLiveRunLoader {

    override suspend fun load(chatSessionId: String): ChatAgentLiveRunUi? {
        // No session guard: the caller's conversation id can legitimately be empty (a first message
        // in an unsaved conversation), and refusing here is what kept the card from ever appearing.
        // What the run is, is decided by [runIdFor]; the argument is passed through only so the
        // settled callback can hand it back.
        val runId = runIdFor(chatSessionId)
        if (runId == null) {
            // The card never rendering is the difference between "the agent is working" and "the
            // chat is frozen", so the two failure branches say which one happened rather than
            // returning null silently. Android logging is allowed here: this class lives in `app`.
            android.util.Log.w("MCA-LIVE", "no live run id for session='" + chatSessionId + "'")
            return null
        }
        val snapshot = runCatching { queries.observeRun(runId).first() }.getOrNull()
        if (snapshot == null) {
            android.util.Log.w("MCA-LIVE", "run " + runId + " has no readable snapshot")
            return null
        }

        // A settled run is not "live": the finished summary is written back into the conversation by
        // the journal, and showing both would duplicate the turn.
        if (snapshot.run.state.isTerminal) {
            android.util.Log.w("MCA-LIVE", "run " + runId + " is terminal: " + snapshot.run.state)
            onSettled(chatSessionId)
            return null
        }

        // Which tool each step ran, for the one-line title. A failed read must not blank the card:
        // the counter and status alone are still better than nothing.
        val toolKeys = runCatching { toolKeysFor(runId) }.getOrDefault(emptyMap())
        return liveRunOf(snapshot, toolKeys)
    }

    private fun liveRunOf(
        snapshot: AgentRunSnapshot,
        toolKeys: Map<String, String>
    ): ChatAgentLiveRunUi {
        val steps = snapshot.steps
            .sortedBy { it.index }
            .map { step ->
                ChatAgentStepUi(
                    sequence = step.index.toLong(),
                    type = step.kind.name,
                    summary = stepStatusLine(step.status.name, step.index),
                    atMillis = step.startedAtMillis,
                    // The human half: "读取文件" instead of a bare step number.
                    title = AgentStepTitle.of(toolKeys[step.stepId], step.kind.name)
                )
            }
        val waitingOnUser = snapshot.activeQuestion != null || snapshot.pendingApproval != null
        return ChatAgentLiveRunUi(
            runId = snapshot.run.runId,
            statusLabel = liveStatusLabel(snapshot, waitingOnUser),
            // The typed reason already existed on the run; nothing published it, so every stop read
            // as an unexplained "已暂停". BUDGET_LIMIT in particular looks like a failure but is a
            // limit the user can raise or work around.
            reasonLabel = AgentStopReasonText.of(snapshot.run.reason.name),
            stepCount = steps.size,
            recentSteps = steps.takeLast(RECENT_STEPS),
            // The run row's own commit timestamp: it moves on every journaled event, so its distance
            // from now is the honest "has this thing done anything lately" signal.
            lastActivityAtMillis = snapshot.run.updatedAtMillis,
            running = !waitingOnUser
        )
    }

    /**
     * What the card says while the run is going.
     *
     * Prefers the fact the user can act on (a pending question or approval) over the run's own state
     * token: "等待你答复" is actionable, "WAITING_USER" is not.
     */
    private fun liveStatusLabel(snapshot: AgentRunSnapshot, waitingOnUser: Boolean): String = when {
        snapshot.pendingApproval != null -> "等待你授权"
        snapshot.activeQuestion != null -> "等待你答复"
        else -> when (snapshot.run.state) {
            AgentRunState.QUEUED -> "Agent 排队中"
            AgentRunState.RUNNING -> "Agent 正在执行"
            AgentRunState.WAITING_RESOURCE -> "Agent 等待资源"
            AgentRunState.WAITING_APPROVAL -> "等待你授权"
            AgentRunState.WAITING_USER -> "等待你答复"
            AgentRunState.PAUSING -> "Agent 正在暂停"
            AgentRunState.STOPPING -> "Agent 正在停止"
            AgentRunState.PAUSED -> "Agent 已暂停"
            AgentRunState.NEEDS_REVIEW -> "Agent 待确认"
            // Terminal states cannot reach here: a settled run returns null above. They are listed
            // so a new state added to the contract fails to compile rather than showing a stale label.
            AgentRunState.SUCCEEDED -> "Agent 已完成"
            AgentRunState.FAILED -> "Agent 失败"
            AgentRunState.CANCELLED -> "Agent 已取消"
            AgentRunState.SUPERSEDED -> "Agent 已被新任务接替"
            AgentRunState.INTERRUPTED -> "Agent 已中断"
        }
    }

    /** A step's one-line description. `AgentStep` carries no prose, so this is derived, not invented. */
    private fun stepStatusLine(status: String, index: Int): String = when (status) {
        "SUCCEEDED" -> "第 ${index + 1} 步已完成"
        "RUNNING" -> "第 ${index + 1} 步进行中"
        "FAILED" -> "第 ${index + 1} 步失败"
        "CANCELLED" -> "第 ${index + 1} 步已取消"
        else -> "第 ${index + 1} 步"
    }

    private companion object {
        /** Newest few steps; the card shows the last one collapsed. */
        const val RECENT_STEPS = 8
    }
}
