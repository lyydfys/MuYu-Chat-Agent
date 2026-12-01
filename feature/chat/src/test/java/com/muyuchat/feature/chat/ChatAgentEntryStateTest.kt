package com.muyuchat.feature.chat

import com.muyuchat.core.chat.agent.surface.ChatAgentTaskLoader
import com.muyuchat.core.chat.agent.surface.ChatAgentTraceUi
import com.muyuchat.core.chat.agent.surface.openableTaskId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The chat's agent-entry navigation rules, pinned without composing anything.
 *
 * `ChatScreen` used to hold these as ad-hoc flags; the rules that used to be re-checked by hand
 * ("back from a detail opened on the list returns to the list", "no list means no entry") are now
 * value transitions, so they are pinned here instead of in a device walkthrough.
 */
class ChatAgentEntryStateTest {

    // ---- surface selection ------------------------------------------------------------------

    @Test
    fun startsOnTheConversation() {
        assertEquals(ChatAgentSurface.CONVERSATION, ChatAgentEntryState().surface)
    }

    @Test
    fun openTaskListMovesToTheList() {
        assertEquals(
            ChatAgentSurface.TASK_LIST,
            ChatAgentEntryState().openTaskList().surface
        )
    }

    @Test
    fun openingATaskMovesToItsDetail() {
        val state = ChatAgentEntryState().openTask("task-1", fromList = false)
        assertEquals(ChatAgentSurface.TASK_DETAIL, state.surface)
        assertEquals("task-1", state.openTaskId)
    }

    @Test
    fun detailWinsOverTheListWhenBothWouldApply() {
        // Defensive: the transitions never produce this pair, but the surface rule must still be
        // total, so a detail is never hidden behind an open list.
        val state = ChatAgentEntryState(openTaskId = "task-1", taskListOpen = true)
        assertEquals(ChatAgentSurface.TASK_DETAIL, state.surface)
    }

    // ---- opening rules ----------------------------------------------------------------------

    @Test
    fun blankTaskIdIsIgnoredInsteadOfOpeningAnEmptyDetail() {
        val state = ChatAgentEntryState().openTaskList().openTask("   ", fromList = true)
        assertEquals(ChatAgentSurface.TASK_LIST, state.surface)
        assertNull(state.openTaskId)
    }

    @Test
    fun openingTheListDropsAnOpenDetail() {
        // One overlay at a time: the drawer's row must not stack a list behind a detail.
        val state = ChatAgentEntryState()
            .openTask("task-1", fromList = true)
            .openTaskList()
        assertEquals(ChatAgentSurface.TASK_LIST, state.surface)
        assertNull(state.openTaskId)
    }

    // ---- closing rules ----------------------------------------------------------------------

    @Test
    fun closingADetailOpenedFromABubbleReturnsToTheConversation() {
        val state = ChatAgentEntryState().openTask("task-1", fromList = false).closeDetail()
        assertEquals(ChatAgentSurface.CONVERSATION, state.surface)
        assertEquals(ChatAgentEntryState(), state)
    }

    @Test
    fun closingADetailOpenedFromTheListReturnsToTheList() {
        val state = ChatAgentEntryState()
            .openTaskList()
            .openTask("task-1", fromList = true)
            .closeDetail()
        assertEquals(ChatAgentSurface.TASK_LIST, state.surface)
        assertNull(state.openTaskId)
    }

    @Test
    fun closingTheListReturnsToTheConversation() {
        val state = ChatAgentEntryState().openTaskList().closeTaskList()
        assertEquals(ChatAgentSurface.CONVERSATION, state.surface)
    }

    @Test
    fun reopeningAfterACloseStartsFromTheConversationAgain() {
        // The earlier "opened from list" bit must not leak into the next detail: a bubble tap after
        // a list round-trip still closes back to the transcript.
        val state = ChatAgentEntryState()
            .openTaskList()
            .openTask("task-1", fromList = true)
            .closeDetail()
            .closeTaskList()
            .openTask("task-2", fromList = false)
        assertEquals(ChatAgentSurface.TASK_DETAIL, state.surface)
        assertEquals(ChatAgentSurface.CONVERSATION, state.closeDetail().surface)
    }

    // ---- the list entry exists only when a loader does ---------------------------------------

    @Test
    fun taskListEntryIsAbsentWithoutALoader() {
        assertNull(agentTaskListEntry(ChatAgentTaskLoader.Unavailable) {})
    }

    @Test
    fun taskListEntryInvokesTheCallbackWhenALoaderExists() {
        var opened = 0
        val loader = ChatAgentTaskLoader { _, _ -> null }
        val entry = agentTaskListEntry(loader) { opened++ }
        assertNotNull(entry)
        entry?.invoke()
        assertEquals(1, opened)
    }

    // ---- unknown task ids never become a dead affordance ------------------------------------

    @Test
    fun openableTaskIdHidesOnAnUnresolvedRun() {
        assertNull(ChatAgentTraceUi(runId = "run-1", steps = emptyList()).openableTaskId())
        assertNull(
            ChatAgentTraceUi(runId = "run-1", steps = emptyList(), taskId = "   ").openableTaskId()
        )
    }

    @Test
    fun openableTaskIdReturnsTheResolvedTask() {
        val trace = ChatAgentTraceUi(runId = "run-1", steps = emptyList(), taskId = " task-9 ")
        assertEquals("task-9", trace.openableTaskId())
        assertTrue(trace.openableTaskId() != null)
    }
}
