package com.muyuchat.mca.agent.projection

import com.muyuchat.core.agent.contract.AgentTask
import com.muyuchat.core.agent.contract.AgentTaskLifecycle
import com.muyuchat.core.agent.contract.AgentTaskQuery
import com.muyuchat.core.agent.contract.AgentWorkspaceQueries
import com.muyuchat.core.chat.agent.surface.ChatAgentTaskLoader
import com.muyuchat.core.chat.agent.surface.ChatAgentTaskPageUi
import com.muyuchat.core.chat.agent.surface.ChatAgentTaskUi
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
        // 只搬运 token，不产出文案：这是 suspend 数据层，没有也不该拿 Context，翻译属于渲染层。
        statusToken = task.displayStatus.name,
        updatedAtMillis = task.updatedAtMillis,
        archived = task.lifecycle == AgentTaskLifecycle.IMPORTED_ARCHIVED
    )

    private companion object {
        /** The workspace list uses 50; match it so the two views page identically. */
        const val PAGE_SIZE = 50
    }
}