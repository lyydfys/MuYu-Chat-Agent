package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentCommandResult
import com.muyuchat.core.agent.contract.AgentErrorCodes
import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.core.agent.contract.EditUserInterjection
import com.muyuchat.core.agent.contract.RetractUserInterjection
import com.muyuchat.core.agent.runtime.testing.AgentOwnerHarness
import com.muyuchat.core.agent.runtime.testing.ScriptedRunExecutor
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Owner-level retract/edit commands for queued interjections (T8).
 *
 * Scope: the command discipline only — ledger replay, the revision guard, typed refusals and the
 * "no journal transition" rule. Actual prompt assembly is covered by AgentContextAssemblerTest, and
 * the buffer's own contract by AgentInterjectionRetractionTest.
 */
class AgentOwnerInterjectionCommandsTest {

    @Before
    fun resetGlobalQueuesBefore() {
        AgentInterjectionQueues.global.resetForTest()
    }

    @After
    fun resetGlobalQueuesAfter() {
        AgentInterjectionQueues.global.resetForTest()
    }

    private suspend fun AgentOwnerHarness.runningRunId(): String {
        val task = createTask()
        val started = start(task)
        assertTrue("start was rejected: $started", started is AgentCommandResult.Accepted)
        return (started as AgentCommandResult.Accepted).runId!!
    }

    @Test
    fun `retract and edit are accepted and keep the run revision unchanged`() = runTest {
        val harness = AgentOwnerHarness(
            backgroundScope,
            ScriptedRunExecutor().apply { suspendForever = true }
        )
        val runId = harness.runningRunId()
        runCurrent()
        val revision = harness.run(runId)!!.revision
        try {
            assertTrue(harness.owner.enqueueInterjection(runId, "先看日志"))
            assertTrue(harness.owner.enqueueInterjection(runId, "别改配置"))
            val entries = harness.owner.pendingInterjectionEntries(runId)
            assertEquals(2, entries.size)

            val retracted = harness.owner.retractInterjection(
                RetractUserInterjection(harness.ids.nextId("cmd"), runId, revision, entries.first().id)
            )
            assertTrue("retract was rejected: $retracted", retracted is AgentCommandResult.Accepted)
            assertEquals(listOf("别改配置"), harness.owner.pendingInterjections(runId))

            val edited = harness.owner.editInterjection(
                EditUserInterjection(
                    harness.ids.nextId("cmd"),
                    runId,
                    revision,
                    entries.last().id,
                    "只改标题"
                )
            )
            assertTrue("edit was rejected: $edited", edited is AgentCommandResult.Accepted)
            assertEquals(listOf("只改标题"), harness.owner.pendingInterjections(runId))

            // The buffer is a side channel: neither command may look like a run state change, so the
            // revision the caller already holds stays current and no journal transition was written.
            assertEquals(revision, harness.run(runId)!!.revision)
            assertEquals(AgentRunState.RUNNING, harness.run(runId)!!.state)
        } finally {
            AgentInterjectionQueues.global.clear(runId)
        }
    }

    @Test
    fun `a stale expected revision is refused before the buffer is touched`() = runTest {
        val harness = AgentOwnerHarness(
            backgroundScope,
            ScriptedRunExecutor().apply { suspendForever = true }
        )
        val runId = harness.runningRunId()
        runCurrent()
        val revision = harness.run(runId)!!.revision
        try {
            assertTrue(harness.owner.enqueueInterjection(runId, "别改配置"))
            val entry = harness.owner.pendingInterjectionEntries(runId).single()

            val staleRetract = harness.owner.retractInterjection(
                RetractUserInterjection(
                    harness.ids.nextId("cmd"),
                    runId,
                    revision + 3,
                    entry.id
                )
            )
            assertEquals(
                AgentErrorCodes.COMMAND_REVISION_CONFLICT,
                (staleRetract as AgentCommandResult.Rejected).error.code
            )
            val staleEdit = harness.owner.editInterjection(
                EditUserInterjection(
                    harness.ids.nextId("cmd"),
                    runId,
                    revision + 3,
                    entry.id,
                    "不该生效"
                )
            )
            assertEquals(
                AgentErrorCodes.COMMAND_REVISION_CONFLICT,
                (staleEdit as AgentCommandResult.Rejected).error.code
            )
            // Neither refusal mutated the queued text.
            assertEquals(listOf("别改配置"), harness.owner.pendingInterjections(runId))
        } finally {
            AgentInterjectionQueues.global.clear(runId)
        }
    }

    @Test
    fun `retracting after the step boundary returns a typed reason instead of throwing`() = runTest {
        val harness = AgentOwnerHarness(
            backgroundScope,
            ScriptedRunExecutor().apply { suspendForever = true }
        )
        val runId = harness.runningRunId()
        runCurrent()
        val revision = harness.run(runId)!!.revision
        try {
            assertTrue(harness.owner.enqueueInterjection(runId, "模型已经读走了"))
            val entry = harness.owner.pendingInterjectionEntries(runId).single()

            // Exactly the call the loop makes at a step boundary.
            assertEquals(listOf("模型已经读走了"), AgentInterjectionQueues.global.drain(runId))

            val retract = harness.owner.retractInterjection(
                RetractUserInterjection(harness.ids.nextId("cmd"), runId, revision, entry.id)
            )
            assertTrue(retract is AgentCommandResult.Rejected)
            assertEquals(
                AgentErrorCodes.INTERJECTION_ALREADY_DELIVERED,
                (retract as AgentCommandResult.Rejected).error.code
            )
            val edit = harness.owner.editInterjection(
                EditUserInterjection(harness.ids.nextId("cmd"), runId, revision, entry.id, "改也来不及")
            )
            assertEquals(
                AgentErrorCodes.INTERJECTION_ALREADY_DELIVERED,
                (edit as AgentCommandResult.Rejected).error.code
            )
            // A refusal never resurrects the delivered message into the buffer.
            assertTrue(harness.owner.pendingInterjectionEntries(runId).isEmpty())
        } finally {
            AgentInterjectionQueues.global.clear(runId)
        }
    }

    @Test
    fun `a repeated retract command is an idempotent replay`() = runTest {
        val harness = AgentOwnerHarness(
            backgroundScope,
            ScriptedRunExecutor().apply { suspendForever = true }
        )
        val runId = harness.runningRunId()
        runCurrent()
        val revision = harness.run(runId)!!.revision
        try {
            assertTrue(harness.owner.enqueueInterjection(runId, "撤回我"))
            val entry = harness.owner.pendingInterjectionEntries(runId).single()
            val command = RetractUserInterjection("cmd-retract-fixed", runId, revision, entry.id)

            val first = harness.owner.retractInterjection(command) as AgentCommandResult.Accepted
            assertFalse(first.idempotentReplay)
            val replay = harness.owner.retractInterjection(command) as AgentCommandResult.Accepted
            assertTrue(replay.idempotentReplay)
            assertEquals(first.appliedRevision, replay.appliedRevision)

            // A different commandId withdrawing an already-withdrawn id is also a success: the
            // buffer's withdraw is idempotent, so a second UI path cannot surface a spurious error.
            val second = harness.owner.retractInterjection(
                RetractUserInterjection(harness.ids.nextId("cmd"), runId, revision, entry.id)
            )
            assertTrue("second withdraw must stay idempotent: $second", second is AgentCommandResult.Accepted)
        } finally {
            AgentInterjectionQueues.global.clear(runId)
        }
    }

    @Test
    fun `a terminal run refuses retraction`() = runTest {
        // The default scripted executor completes immediately, so the run is terminal after one turn.
        val harness = AgentOwnerHarness(backgroundScope)
        val runId = harness.runningRunId()
        runCurrent()
        val run = harness.run(runId)!!
        assertTrue("expected a terminal run, got ${run.state}", run.state.isTerminal)

        val retract = harness.owner.retractInterjection(
            RetractUserInterjection(harness.ids.nextId("cmd"), runId, run.revision, "ij-never-queued")
        )
        assertEquals(
            AgentErrorCodes.COMMAND_INVALID_STATE,
            (retract as AgentCommandResult.Rejected).error.code
        )
        AgentInterjectionQueues.global.clear(runId)
    }

    @Test
    fun `an id that was never queued is refused as not found`() = runTest {
        val harness = AgentOwnerHarness(
            backgroundScope,
            ScriptedRunExecutor().apply { suspendForever = true }
        )
        val runId = harness.runningRunId()
        runCurrent()
        val revision = harness.run(runId)!!.revision
        try {
            val retract = harness.owner.retractInterjection(
                RetractUserInterjection(harness.ids.nextId("cmd"), runId, revision, "ij-nonexistent")
            )
            assertEquals(
                AgentErrorCodes.COMMAND_NOT_FOUND,
                (retract as AgentCommandResult.Rejected).error.code
            )
        } finally {
            AgentInterjectionQueues.global.clear(runId)
        }
    }

    @Test
    fun `an over-long edit is refused with the existing limit`() = runTest {
        val harness = AgentOwnerHarness(
            backgroundScope,
            ScriptedRunExecutor().apply { suspendForever = true }
        )
        val runId = harness.runningRunId()
        runCurrent()
        val revision = harness.run(runId)!!.revision
        try {
            assertTrue(harness.owner.enqueueInterjection(runId, "原始文案"))
            val entry = harness.owner.pendingInterjectionEntries(runId).single()
            val edit = harness.owner.editInterjection(
                EditUserInterjection(
                    harness.ids.nextId("cmd"),
                    runId,
                    revision,
                    entry.id,
                    "x".repeat(AgentInterjectionQueue.MAX_CHARS + 1)
                )
            )
            assertEquals(
                AgentErrorCodes.INTERJECTION_TEXT_TOO_LONG,
                (edit as AgentCommandResult.Rejected).error.code
            )
            // Rejected rather than truncated, so the model never receives a half sentence.
            assertEquals(listOf("原始文案"), harness.owner.pendingInterjections(runId))
        } finally {
            AgentInterjectionQueues.global.clear(runId)
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun `edit command rejects blank text before reaching the owner`() {
        EditUserInterjection("cmd-edit-blank", "run-1", 0L, "ij-1", "   ")
    }
}
