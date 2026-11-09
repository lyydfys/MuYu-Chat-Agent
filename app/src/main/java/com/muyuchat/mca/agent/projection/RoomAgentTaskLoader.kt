package com.muyuchat.mca.agent.projection

import com.muyuchat.core.agent.contract.AgentDisplayStatus
import com.muyuchat.core.agent.contract.AgentTask
import com.muyuchat.core.agent.contract.AgentTaskLifecycle
import com.muyuchat.core.agent.contract.AgentTaskQuery
import com.muyuchat.core.agent.contract.AgentWorkspaceQueries
import com.muyuchat.feature.chat.ChatAgentTaskLoader
import com.muyuchat.feature.chat.ChatAgentTaskPageUi
import com.muyuchat.feature.chat.ChatAgentTaskUi
import kotlinx.coroutines.flow.first

/**
 * Projects agent task pages for the chat drawer.
 *
 * ## Display status comes from the contract, not from this class
 *
 * `AgentTask.displayStatus` is already the owner's projection of "what is this task doing right now"
 * (it folds run state, lifecycle and the archived flag). This loader only translates it to a Chinese
 * label; inventing a second status model here would let the drawer and the workspace disagree about
 * the same task.
 */
class RoomAgentTaskLoader(
    private val queries: AgentWorkspaceQueries,
    private val pageSize: Int = PAGE_SIZE
) : ChatAgentTaskLoader {

    override suspend fun load(cursor: String?, includeArchived: Boolean): ChatAgentTaskPageUi? {
        val page = runCatching {
            queries.observeTasks(
                AgentTaskQuery(limit = pageSize, cursor = cursor, includeArchived = includeArchived)
            ).first()
        }.getOrNull() ?: return null
        return ChatAgentTaskPageUi(
            tasks = page.tasks.map(::taskOf),
            nextCursor = page.nextCursor
        )
    }

    private fun taskOf(task: AgentTask): ChatAgentTaskUi = ChatAgentTaskUi(
        taskId = task.taskId,
        goal = task.goal,
        statusLabel = statusLabelOf(task),
        updatedAtMillis = task.updatedAtMillis,
        archived = task.lifecycle == AgentTaskLifecycle.IMPORTED_ARCHIVED
    )

    /**
     * The human status line.
     *
     * `AgentDisplayStatus` is a wire token; the drawer shows it in Chinese like the rest of the
     * transcript. An unknown token falls back to the raw value instead of "未知", so a new status
     * stays diagnosable rather than silently collapsing.
     */
    private fun statusLabelOf(task: AgentTask): String = when (task.displayStatus) {
        AgentDisplayStatus.IDLE -> "空闲"
        AgentDisplayStatus.QUEUED -> "排队中"
        AgentDisplayStatus.RUNNING -> "进行中"
        AgentDisplayStatus.WAITING_RESOURCE -> "等待资源"
        AgentDisplayStatus.WAITING_APPROVAL -> "等待你授权"
        AgentDisplayStatus.WAITING_USER -> "等待你答复"
        AgentDisplayStatus.PAUSING -> "正在暂停"
        AgentDisplayStatus.STOPPING -> "正在停止"
        AgentDisplayStatus.PAUSED -> "已暂停"
        AgentDisplayStatus.NEEDS_REVIEW -> "待确认"
        AgentDisplayStatus.SUCCEEDED -> "已完成"
        AgentDisplayStatus.FAILED -> "失败"
        AgentDisplayStatus.CANCELLED -> "已取消"
        AgentDisplayStatus.INTERRUPTED -> "已中断"
    }

    private companion object {
        /** The workspace list uses 50; match it so the two views page identically. */
        const val PAGE_SIZE = 50
    }
}
