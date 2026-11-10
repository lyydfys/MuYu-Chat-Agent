package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentErrorCodes
import com.muyuchat.core.agent.contract.AgentToolCatalog
import com.muyuchat.core.agent.contract.AgentToolContext
import com.muyuchat.core.agent.contract.AgentToolDescriptor
import com.muyuchat.core.agent.contract.AgentToolExecutor
import com.muyuchat.core.agent.contract.AgentToolResult
import com.muyuchat.core.agent.contract.AgentToolResultStatus
import com.muyuchat.core.agent.contract.FrozenToolCommand
import com.muyuchat.core.agent.runtime.journal.InMemoryAgentJournal
import com.muyuchat.core.agent.runtime.testing.AgentRuntimeFixtures
import com.muyuchat.core.agent.runtime.testing.RecordingToolExecutor
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The tool deadline applied in [AgentToolExecutionPipeline.invoke].
 *
 * On a real device a `device.screen` call into the accessibility engine suspended forever. Because
 * `invoke` only converted *throws* into outcomes, the pipeline stayed inside `tool.started` with no
 * `tool.result`, the run kept its `RUNNING` state and the journal stopped advancing. Three separate
 * runs froze that way and each one read to the user as "the app is stuck".
 *
 * `AgentBudget.toolTimeoutMillis` already existed and was persisted, but nothing ever applied it.
 * These tests pin the behaviour so the field cannot silently stay decoration.
 */
class AgentToolTimeoutTest {

    /** Never answers, which is what a wedged binder call looks like from inside the pipeline. */
    private class HangingExecutor(override val descriptor: AgentToolDescriptor) : AgentToolExecutor {
        var invoked = false

        override suspend fun execute(
            command: FrozenToolCommand,
            context: AgentToolContext
        ): AgentToolResult {
            invoked = true
            delay(Long.MAX_VALUE)
            return AgentRuntimeFixtures.successResult()
        }
    }

    private fun pipeline(journal: InMemoryAgentJournal) = AgentToolExecutionPipeline(
        toolLedger = journal,
        clock = { 1_500L },
        // `invoke` never consults the catalog; `begin` does. An empty one keeps this test focused
        // on the deadline rather than on admission, which other suites already cover.
        catalog = object : AgentToolCatalog {
            override fun find(toolKey: String): AgentToolExecutor? = null
            override fun snapshot(): List<AgentToolDescriptor> = emptyList()
        }
    )

    private fun started(executor: AgentToolExecutor) = AgentToolExecutionPipeline.Begin.Started(
        run = AgentRuntimeFixtures.run(),
        command = AgentRuntimeFixtures.frozenCommandFor(),
        executor = executor,
        context = AgentToolContext(
            taskId = AgentRuntimeFixtures.TASK_ID,
            workspaceId = "workspace-1",
            runId = AgentRuntimeFixtures.RUN_ID,
            stepIndex = 0,
            runEpoch = 1L,
            policyVersion = 1L,
            workspaceReadGranted = true
        )
    )

    @Test(timeout = 20_000)
    fun `a tool that never answers becomes a timeout outcome instead of hanging forever`() =
        runBlocking {
            val executor = HangingExecutor(AgentRuntimeFixtures.toolDescriptors().first())
            val result = pipeline(InMemoryAgentJournal())
                .invoke(started(executor), timeoutMillis = 250L)

            assertTrue("the executor must actually have been entered", executor.invoked)
            assertEquals(AgentToolResultStatus.UNKNOWN, result.status)
            assertEquals(AgentErrorCodes.TOOL_TIMEOUT, result.errorCode)
            // The tool ran and did not answer, so it may have touched the phone: never claim safety.
            assertTrue(result.possibleSideEffects)
        }

    @Test(timeout = 20_000)
    fun `a tool that answers in time is unaffected by the bound`() = runBlocking {
        val descriptor = AgentRuntimeFixtures.toolDescriptors().first()
        val executor = RecordingToolExecutor(descriptor)
        val result = pipeline(InMemoryAgentJournal())
            .invoke(started(executor), timeoutMillis = 5_000L)

        assertEquals(1, executor.executeCount)
        assertEquals(AgentToolResultStatus.SUCCEEDED, result.status)
        assertFalse(result.possibleSideEffects)
    }
}
