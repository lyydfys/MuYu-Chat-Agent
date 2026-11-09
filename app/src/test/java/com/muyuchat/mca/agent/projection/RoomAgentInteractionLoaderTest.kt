package com.muyuchat.mca.agent.projection

import com.muyuchat.core.agent.contract.AgentApproval
import com.muyuchat.core.agent.contract.AgentApprovalStatus
import com.muyuchat.core.agent.contract.AgentEvent
import com.muyuchat.core.agent.contract.AgentEventPage
import com.muyuchat.core.agent.contract.AgentEventTypes
import com.muyuchat.core.agent.contract.AgentQuestion
import com.muyuchat.core.agent.contract.AgentQuestionStatus
import com.muyuchat.core.agent.contract.AgentRunSnapshot
import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.core.agent.contract.AgentTaskPage
import com.muyuchat.core.agent.contract.AgentTaskQuery
import com.muyuchat.core.agent.contract.AgentWorkspaceQueries
import com.muyuchat.mca.agent.data.AgentTestFixtures
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Contract for the chat's interaction loader.
 *
 * Two properties matter and are pinned here:
 * 1. Only a run that is actually waiting on the user produces a card; a settled run produces null so
 *    the transcript shows nothing extra.
 * 2. The approval card never invents an action or target. The frozen `AgentApproval` record carries
 *    no human-readable request, so when the paired request event is missing the card still appears
 *    (the user must be able to deny) but with no fabricated labels.
 */
class RoomAgentInteractionLoaderTest {

    @Test
    fun `a settled run with nothing pending produces no card`() {
        val loader = RoomAgentInteractionLoader(FakeQueries(snapshot(pendingApproval = null)))

        val card = runBlocking { loader.load("run-1") }

        assertNull(card)
    }

    @Test
    fun `an open question becomes an answerable card carrying the run revision`() {
        val question = AgentQuestion(
            questionId = "q-1",
            runId = "run-1",
            stepIndex = 3,
            text = "要写入哪个文件？",
            options = listOf("summary.md", "notes.md"),
            status = AgentQuestionStatus.OPEN,
            askedAtMillis = 1_000L
        )
        val loader = RoomAgentInteractionLoader(FakeQueries(snapshot(question = question)))

        val card = runBlocking { loader.load("run-1") }

        assertNotNull(card)
        assertEquals("q-1", card!!.question?.questionId)
        assertEquals("要写入哪个文件？", card.question?.text)
        assertEquals(listOf("summary.md", "notes.md"), card.question?.options)
        assertEquals("the revision is what the answer is applied against", 7L, card.expectedRunRevision)
        assertNull("no approval is pending", card.approval)
    }

    @Test
    fun `an answered question no longer renders a card`() {
        val question = AgentQuestion(
            questionId = "q-1",
            runId = "run-1",
            stepIndex = 3,
            text = "要写入哪个文件？",
            options = emptyList(),
            status = AgentQuestionStatus.ANSWERED,
            askedAtMillis = 1_000L,
            answeredAtMillis = 2_000L,
            answer = "summary.md"
        )
        val loader = RoomAgentInteractionLoader(FakeQueries(snapshot(question = question)))

        assertNull(runBlocking { loader.load("run-1") })
    }

    @Test
    fun `a pending approval exposes its targets and overwrite flag from the request event`() {
        val request = """{"tool":"artifact.write_text","action":"写入文件","write":["artifacts/summary.md"],
            "read":["inputs/notes.md"],"oldHash":"abc","approvalId":"ap-1"}""".trimIndent()
        val loader = RoomAgentInteractionLoader(
            FakeQueries(
                snapshot(pendingApproval = approval("ap-1")),
                events = listOf(event(AgentEventTypes.TOOL_APPROVAL_REQUESTED, request))
            )
        )

        val card = runBlocking { loader.load("run-1") }

        assertNotNull(card)
        val approval = card!!.approval
        assertEquals("ap-1", approval?.approvalId)
        assertEquals("写入文件", approval?.actionLabel)
        assertEquals("artifact.write_text", approval?.toolLabel)
        assertEquals(listOf("artifacts/summary.md", "inputs/notes.md"), approval?.targets)
        assertTrue("oldHash present means it overwrites", approval?.overwrites == true)
        assertTrue(approval?.actionable == true)
    }

    @Test
    fun `a missing request event still yields a denyable card without invented labels`() {
        val loader = RoomAgentInteractionLoader(
            FakeQueries(snapshot(pendingApproval = approval("ap-1")), events = emptyList())
        )

        val card = runBlocking { loader.load("run-1") }

        assertNotNull("the user must still be able to deny", card!!.approval)
        assertNull("no invented action", card.approval?.actionLabel)
        assertNull("no invented tool", card.approval?.toolLabel)
        assertTrue("no invented targets", card.approval!!.targets.isEmpty())
        assertFalse("no overwrite claim without a hash", card.approval?.overwrites == true)
    }

    @Test
    fun `a request event bound to another approval is never used`() {
        val other = """{"tool":"terminal.exec","action":"执行命令","write":[],"approvalId":"ap-OTHER"}"""
        val loader = RoomAgentInteractionLoader(
            FakeQueries(
                snapshot(pendingApproval = approval("ap-1")),
                events = listOf(event(AgentEventTypes.TOOL_APPROVAL_REQUESTED, other))
            )
        )

        val card = runBlocking { loader.load("run-1") }

        assertNull(
            "showing another call's targets would be a fabricated approval",
            card?.approval?.actionLabel
        )
        assertTrue(card?.approval?.targets?.isEmpty() == true)
    }

    // ---- fixtures ----

    private fun snapshot(
        question: AgentQuestion? = null,
        pendingApproval: AgentApproval? = null,
        revision: Long = 7L
    ): AgentRunSnapshot = AgentRunSnapshot(
        run = AgentTestFixtures.run(state = AgentRunState.WAITING_USER, revision = revision),
        task = AgentTestFixtures.task(),
        activeQuestion = question,
        pendingApproval = pendingApproval
    )

    private fun approval(id: String) = AgentApproval(
        approvalId = id,
        invocationId = "inv-1",
        principal = "local-user",
        argumentsHash = "a".repeat(64),
        toolSchemaHash = "b".repeat(64),
        resourceFingerprint = "c".repeat(64),
        policyVersion = 1L,
        runEpoch = 1L,
        expiresAtMillis = Long.MAX_VALUE,
        status = AgentApprovalStatus.PENDING,
        createdAtMillis = 0L
    )

    private fun event(type: String, summary: String) = AgentEvent(
        eventId = "ev-" + type,
        runId = "run-1",
        sequence = 1L,
        type = type,
        createdAtMillis = 0L,
        summary = summary
    )

    private class FakeQueries(
        private val snapshot: AgentRunSnapshot,
        private val events: List<AgentEvent> = emptyList()
    ) : AgentWorkspaceQueries {
        override fun observeTasks(query: AgentTaskQuery): Flow<AgentTaskPage> =
            flowOf(AgentTaskPage(emptyList()))

        override fun observeRun(runId: String): Flow<AgentRunSnapshot> = flowOf(snapshot)

        override fun observeEvents(runId: String, afterSequence: Long, limit: Int): Flow<AgentEventPage> =
            flowOf(AgentEventPage(events))
    }
}
