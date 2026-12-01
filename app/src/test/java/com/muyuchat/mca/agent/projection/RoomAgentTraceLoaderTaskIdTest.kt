package com.muyuchat.mca.agent.projection

import com.muyuchat.core.chat.agent.surface.ChatAgentTraceUi
import com.muyuchat.core.chat.agent.surface.openableTaskId
import com.muyuchat.core.agent.contract.AgentBudget
import com.muyuchat.core.agent.contract.AgentDisplayStatus
import com.muyuchat.core.agent.contract.AgentEvent
import com.muyuchat.core.agent.contract.AgentEventPage
import com.muyuchat.core.agent.contract.AgentModelBinding
import com.muyuchat.core.agent.contract.AgentProtocolMode
import com.muyuchat.core.agent.contract.AgentPauseReason
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentRunPolicy
import com.muyuchat.core.agent.contract.AgentRunSnapshot
import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.core.agent.contract.AgentSpentBudget
import com.muyuchat.core.agent.contract.AgentTask
import com.muyuchat.core.agent.contract.AgentTaskLifecycle
import com.muyuchat.core.agent.contract.AgentTaskPage
import com.muyuchat.core.agent.contract.AgentTaskQuery
import com.muyuchat.core.agent.contract.AgentWorkspaceQueries
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `runId -> taskId` resolution for the chat's agent trace loader.
 *
 * The transcript only knows a run id (`AgentTurnTrace.turnId`), while the detail affordance needs
 * the run's **task**. That resolution is the one new behaviour in this loader, and its two failure
 * modes are what this class pins:
 *
 * 1. a run whose row is gone must NOT yield a fabricated task id (the button would open nothing);
 * 2. a run with a real task row must carry that exact id through to [ChatAgentTraceUi].
 *
 * The Room-backed happy path cannot be exercised here (no Android database in a JVM unit test), so
 * the behaviour is proven through a fake [AgentWorkspaceQueries]: the loader's contract is the port,
 * not Room.
 */
class RoomAgentTraceLoaderTaskIdTest {

    @Test
    fun resolvesTheRunsTaskIdForTheResultingTrace() = runBlocking {
        val loader = RoomAgentTraceLoader(
            // A trace only exists when the run recorded events; the task id is resolved alongside them.
            queries = FakeQueries(snapshot = snapshot(taskId = "task-alpha"), events = oneEvent()),
            pageSize = 100
        )
        val trace = loader.load("run-1")
        assertEquals("task-alpha", trace?.taskId)
        // The same value the bubble turns into its affordance check.
        assertEquals("task-alpha", trace?.openableTaskId())
    }

    @Test
    fun unknownRunYieldsNoTaskIdRatherThanAFabricatedOne() = runBlocking {
        // No run row at all, but events exist: the steps are still worth showing, so the trace must
        // come back with an empty task id and the bubble must hide the detail entry.
        val loader = RoomAgentTraceLoader(
            queries = FakeQueries(snapshot = null, events = oneEvent()),
            pageSize = 100
        )
        val trace = loader.load("run-1")
        assertTrue("the timeline itself is still readable", trace != null)
        assertEquals("", trace?.taskId)
        assertNull(trace?.openableTaskId())
    }

    @Test
    fun blankRunIdIsNotQueriedAndProducesNoTrace() = runBlocking {
        val queries = FakeQueries(snapshot = snapshot(taskId = "task-alpha"))
        val loader = RoomAgentTraceLoader(queries = queries, pageSize = 100)
        assertNull(loader.load("  "))
        assertEquals("a blank run id must not reach the database", 0, queries.runReads)
        assertEquals(0, queries.eventReads)
    }

    // ---- fixtures ---------------------------------------------------------------------------

    private fun oneEvent() = AgentEventPage(
        events = listOf(
            AgentEvent(
                eventId = "event-1",
                runId = "run-1",
                sequence = 1L,
                type = "run.state_changed",
                createdAtMillis = 10L,
                summary = "run started"
            )
        )
    )

    private fun snapshot(taskId: String): AgentRunSnapshot = AgentRunSnapshot(
        run = AgentRun(
            runId = "run-1",
            taskId = taskId,
            runOrdinal = 1L,
            state = AgentRunState.QUEUED,
            reason = AgentPauseReason.NONE,
            epoch = 1L,
            modelBinding = AgentModelBinding(
                providerId = "local",
                modelId = "model-1",
                runtime = "llama",
                assetFingerprint = "sha-1",
                protocolMode = AgentProtocolMode.NATIVE,
                modelDisplayName = "Model 1"
            ),
            policy = AgentRunPolicy(),
            budget = AgentBudget(),
            spentBudget = AgentSpentBudget(),
            lastSequence = 1L,
            revision = 0L,
            createdAtMillis = 10L,
            updatedAtMillis = 10L
        ),
        task = AgentTask(
            taskId = taskId,
            workspaceId = "workspace-1",
            goal = "整理本周笔记",
            lifecycle = AgentTaskLifecycle.ACTIVE,
            createdAtMillis = 1L,
            updatedAtMillis = 10L,
            displayStatus = AgentDisplayStatus.QUEUED,
            lastRunId = "run-1",
            revision = 0L
        )
    )

    /**
     * The port as the loader sees it. [runReads] / [eventReads] count reads so a test can prove a
     * blank id short-circuits before the database, and a missing run never triggers the event query
     * for a task it does not have.
     */
    private class FakeQueries(
        private val snapshot: AgentRunSnapshot?,
        private val events: AgentEventPage = AgentEventPage(events = emptyList())
    ) : AgentWorkspaceQueries {
        var runReads = 0
        var eventReads = 0

        override fun observeTasks(query: AgentTaskQuery): Flow<AgentTaskPage> =
            emptyFlow()

        override fun observeRun(runId: String): Flow<AgentRunSnapshot> {
            runReads++
            return snapshot?.let { flowOf(it) } ?: emptyFlow()
        }

        override fun observeEvents(runId: String, afterSequence: Long, limit: Int): Flow<AgentEventPage> {
            eventReads++
            return flowOf(events)
        }
    }
}