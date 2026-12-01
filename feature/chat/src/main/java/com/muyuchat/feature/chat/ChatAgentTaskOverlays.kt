package com.muyuchat.feature.chat

import com.muyuchat.core.chat.agent.surface.ChatAgentTaskLoader
import com.muyuchat.core.chat.agent.surface.ChatAgentTaskActions
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * The in-chat Agent surfaces: the conversation itself, one task's detail, or the task list.
 *
 * These are not app tabs. Agent work happens inside a conversation, so its history and its detail
 * open **in place** over the transcript and return to it. Keeping the three names here means the
 * "which surface is showing" question has one answer, in one type, and [ChatAgentEntryState] can be
 * exercised without composing anything.
 */
internal enum class ChatAgentSurface {
    CONVERSATION,
    TASK_DETAIL,
    TASK_LIST,
}

/**
 * How the chat reaches one Agent task's detail and the task list, as pure data.
 *
 * ## Why a value instead of three booleans in `ChatScreen`
 *
 * The three facts (`openTaskId` / `taskListOpen` / where the detail was opened from) are one
 * navigation decision: the surface shown, and what closing it returns to. Splitting them into
 * independent flags is how "detail closed, list reopens by accident" style bugs happen, and it
 * cannot be unit-tested. Every transition here is total and side-effect free, so the rules below are
 * pinned by a JVM test instead of by a remembered manual check.
 *
 * ## Opening from the list returns to the list
 *
 * The list is the wider surface: a user who taps a row there expects back to put them back on the
 * list, not out to the transcript. A user who taps "查看任务详情" on an agent bubble never opened a
 * list, so closing that detail returns straight to the conversation. [detailOpenedFromList] carries
 * exactly that one bit, and nothing else in the chat has to know about it.
 */
internal data class ChatAgentEntryState(
    /** The task whose detail is open, or null. Never a placeholder: null means "nothing open". */
    val openTaskId: String? = null,
    val taskListOpen: Boolean = false,
    /** True when the open detail was reached from the task list rather than from a bubble. */
    val detailOpenedFromList: Boolean = false,
) {
    /** Which surface replaces the conversation right now. */
    val surface: ChatAgentSurface
        get() = when {
            openTaskId != null -> ChatAgentSurface.TASK_DETAIL
            taskListOpen -> ChatAgentSurface.TASK_LIST
            else -> ChatAgentSurface.CONVERSATION
        }

    /**
     * Opens [taskId]'s detail.
     *
     * A blank id is ignored rather than opening an empty surface: the bubble only offers this
     * affordance when it really resolved a task, and the state must not invent one if a host calls
     * it anyway.
     */
    fun openTask(taskId: String, fromList: Boolean): ChatAgentEntryState {
        if (taskId.isBlank()) return this
        return copy(openTaskId = taskId, detailOpenedFromList = fromList)
    }

    /** Closes the detail and returns to whichever surface it was opened from. */
    fun closeDetail(): ChatAgentEntryState = copy(
        openTaskId = null,
        taskListOpen = detailOpenedFromList,
        detailOpenedFromList = false,
    )

    /** Opens the task list, dropping any open detail: one overlay at a time. */
    fun openTaskList(): ChatAgentEntryState = copy(
        openTaskId = null,
        taskListOpen = true,
        detailOpenedFromList = false,
    )

    /** Closes the task list and returns to the conversation. */
    fun closeTaskList(): ChatAgentEntryState = copy(
        openTaskId = null,
        taskListOpen = false,
        detailOpenedFromList = false,
    )
}

/**
 * Survival across an activity recreation (rotation, process death while stopped).
 *
 * The three fields are saved as a fixed list so a restart reopens the same surface instead of
 * dumping the user back into the transcript mid-task. `""` stands in for the absent task id because
 * a saved list cannot carry nulls portably.
 */
internal val ChatAgentEntryStateSaver: Saver<ChatAgentEntryState, Any> = listSaver(
    save = { state ->
        listOf(state.openTaskId.orEmpty(), state.taskListOpen, state.detailOpenedFromList)
    },
    restore = { saved ->
        ChatAgentEntryState(
            openTaskId = (saved[0] as String).ifEmpty { null },
            taskListOpen = saved[1] as Boolean,
            detailOpenedFromList = saved[2] as Boolean,
        )
    }
)

/**
 * Compose-facing holder for [ChatAgentEntryState].
 *
 * The rules stay in the pure data class; this only adds the saveable backing and the two intents
 * `ChatScreen` hands out (open the list, open one task's detail). Keeping it a small typed holder —
 * rather than three `rememberSaveable` flags in the screen — is what lets `ChatScreen` name the intent
 * once and pass it to the drawer, the transcript and the overlay unchanged.
 */
internal class ChatAgentTaskEntry internal constructor(initial: ChatAgentEntryState) {
    var state: ChatAgentEntryState by mutableStateOf(initial)
        private set

    fun set(next: ChatAgentEntryState) {
        state = next
    }

    /** Opens the list over the conversation. */
    fun openTaskList() {
        state = state.openTaskList()
    }

    /** Opens one run's task detail from its bubble, which returns to the conversation. */
    fun openTaskDetail(taskId: String) {
        state = state.openTask(taskId, fromList = false)
    }
}

/**
 * Survives activity recreation by saving the one inner value that describes the surface.
 *
 * Written as its own `listSaver` over the three fields rather than derived from
 * [ChatAgentEntryStateSaver]: `Saver` has no `transform` combinator, and nesting one saver inside
 * another would need a make-shift adapter. Flattening keeps the saved form identical to the state
 * saver, so an in-flight rotation cannot disagree with what [ChatAgentEntryStateSaver] would restore.
 */
internal val ChatAgentTaskEntrySaver: Saver<ChatAgentTaskEntry, Any> = listSaver(
    save = { entry ->
        listOf(entry.state.openTaskId.orEmpty(), entry.state.taskListOpen, entry.state.detailOpenedFromList)
    },
    restore = { saved ->
        ChatAgentTaskEntry(
            ChatAgentEntryState(
                openTaskId = (saved[0] as String).ifEmpty { null },
                taskListOpen = saved[1] as Boolean,
                detailOpenedFromList = saved[2] as Boolean,
            )
        )
    }
)

@Composable
internal fun rememberChatAgentTaskEntry(): ChatAgentTaskEntry =
    rememberSaveable(saver = ChatAgentTaskEntrySaver) {
        ChatAgentTaskEntry(ChatAgentEntryState())
    }

/**
 * The bubble's "查看全部任务" entry, or null when this host cannot list tasks.
 *
 * Nullable on purpose: the bubble hides the affordance on null, so a build without a task loader
 * offers two entries out of three instead of one that opens an empty page. The decision lives here
 * rather than in the screen so the availability rule has exactly one spelling.
 */
internal fun agentTaskListEntry(
    loader: ChatAgentTaskLoader,
    onOpen: () -> Unit
): (() -> Unit)? =
    onOpen.takeIf { loader !== ChatAgentTaskLoader.Unavailable }

/**
 * Renders the agent surface named by [state] over the conversation, and routes its exits back into
 * the transcript through [onStateChange].
 *
 * ## Why the detail comes from a slot
 *
 * `AgentTaskDetailScreen` is 699 lines of timeline, approvals, questions and artifact rows and lives
 * in `feature:agent-workspace`, which `feature:chat` may not import. The host injects it exactly like
 * the settings tab, so there is one detail implementation and this module only decides when it is
 * shown.
 *
 * ## Why an unavailable capability renders nothing instead of an empty page
 *
 * A host without the detail slot or without a task loader has no honest content to show here. The
 * overlay then closes itself in an effect rather than painting an empty list or a dead surface, so
 * the user never sees a page that looks broken. The entry points that would set this state are
 * gated on the same capabilities, which is what keeps this branch defensive rather than reachable.
 */
@Composable
internal fun ChatAgentTaskEntryHost(
    state: ChatAgentEntryState,
    onStateChange: (ChatAgentEntryState) -> Unit,
    detailHost: (@Composable (taskId: String, onClose: () -> Unit) -> Unit)?,
    taskListLoader: ChatAgentTaskLoader,
    taskListActions: ChatAgentTaskActions = ChatAgentTaskActions(),
    /** The shell's document-launcher capability; the list header's import action resolves it. */
    onImportTaskPackage: () -> Boolean = { false },
) {
    when (state.surface) {
        ChatAgentSurface.CONVERSATION -> Unit

        ChatAgentSurface.TASK_DETAIL -> {
            val host = detailHost
            val taskId = state.openTaskId
            if (host != null && taskId != null) {
                host(taskId) { onStateChange(state.closeDetail()) }
            } else {
                // Nothing can draw this detail on this host: leave instead of leaving the chat
                // hidden behind a blank overlay.
                LaunchedEffect(state) { onStateChange(state.closeDetail()) }
            }
        }

        ChatAgentSurface.TASK_LIST -> {
            if (taskListLoader === ChatAgentTaskLoader.Unavailable) {
                LaunchedEffect(state) { onStateChange(state.closeTaskList()) }
            } else {
                AgentTaskListOverlay(
                    state = state,
                    onStateChange = onStateChange,
                    loader = taskListLoader,
                    actions = taskListActions,
                    onImportTaskPackage = onImportTaskPackage,
                )
            }
        }
    }
}

/**
 * Joins the shell's import capability onto the row actions the task list receives.
 *
 * [ChatAgentTaskActions] carries import together with export/delete, but only the shell can own it:
 * starting the SAF picker needs an `ActivityResultLauncher`, which `feature:chat` cannot create.
 * The merge happens here, once, at the surface that shows the header action — instead of either
 * dropping import (a header tap that silently does nothing) or duplicating it on the shell.
 *
 * Pure so the empty/blank cases stay testable without a composition: an absent capability keeps
 * returning `false`, which is what makes [ChatAgentTaskListPage] show its "no picker" note.
 */
internal fun taskListActionsWithImport(
    actions: ChatAgentTaskActions,
    onImportTaskPackage: () -> Boolean,
): ChatAgentTaskActions = actions.copy(onImport = onImportTaskPackage)

/**
 * The task list, opened in place and dismissed with the system back gesture.
 *
 * [SwipeBackPage] is the shell's established overlay motion (predictive back plus its own horizontal
 * dismissal), so this page leaves exactly like the other in-chat subpages instead of adding a fourth
 * way to close a page. The list itself is [ChatAgentTaskListPage]; the only chrome added here is the
 * "返回聊天" row, because that page never grew a back control of its own.
 */
@Composable
private fun AgentTaskListOverlay(
    state: ChatAgentEntryState,
    onStateChange: (ChatAgentEntryState) -> Unit,
    loader: ChatAgentTaskLoader,
    actions: ChatAgentTaskActions,
    onImportTaskPackage: () -> Boolean,
) {
    val backLabel = stringResource(R.string.chat_agent_task_entry_back_to_chat)
    // The import capability lives on the shell (it needs an ActivityResultLauncher that only the
    // host Activity can create), while export/delete come from the task actions. The page takes one
    // action set, so the two are joined here, at the surface that actually shows them.
    val effectiveActions = taskListActionsWithImport(actions, onImportTaskPackage)
    SwipeBackPage(
        visible = true,
        onDismiss = { onStateChange(state.closeTaskList()) }
    ) { pageModifier, dismissPage ->
        Box(
            modifier = pageModifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Text(
                    text = backLabel,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = dismissPage)
                        .padding(horizontal = 18.dp, vertical = 12.dp),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
                ChatAgentTaskListPage(
                    loader = loader,
                    // A tap on a row opens the detail and remembers that back returns here.
                    onOpenTask = { taskId ->
                        onStateChange(state.openTask(taskId, fromList = true))
                    },
                    modifier = Modifier.weight(1f),
                    actions = effectiveActions
                )
            }
        }
    }
}
