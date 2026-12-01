package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentCommitResult
import com.muyuchat.core.agent.contract.AgentEventPage
import com.muyuchat.core.agent.contract.AgentEventTypes
import com.muyuchat.core.agent.contract.AgentJournal
import com.muyuchat.core.agent.contract.AgentRunSnapshot
import com.muyuchat.core.agent.contract.AgentTransition
import com.muyuchat.core.agent.contract.AppendEventsTransition
import com.muyuchat.core.agent.runtime.testing.AgentRuntimeFixtures
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 事件行的时间戳必须来自墙钟。
 *
 * 事件会被持久化并由界面读取；用单调钟写会让它与同一次运行里 run 的墙钟时间列失去可比性
 * （见 `docs/verification/DEFECT_AGENT_DUAL_CLOCK_2026-11-12.md`）。
 * 这组用**明显不同**的两个时钟，任何一个拿错都能立刻看见。
 */
class AgentEventWallClockTest {

    private val wallClock = 1_794_800_000_000L
    private val monotonic = 1_500L

    @Test
    fun `an appended event carries the wall clock instead of the monotonic clock`() = runBlocking {
        var committed: AgentTransition? = null
        val journal = object : AgentJournal {
            override suspend fun readRun(runId: String): AgentRunSnapshot? = null

            override suspend fun listNonTerminalRuns(limit: Int): List<AgentRunSnapshot> = emptyList()

            override suspend fun readEvents(
                runId: String,
                afterSequence: Long,
                limit: Int
            ): AgentEventPage = AgentEventPage(emptyList(), null)

            override suspend fun commit(command: AgentTransition): AgentCommitResult {
                committed = command
                return AgentCommitResult(appliedRevision = 1L, runRevision = 1L)
            }
        }
        val writer = AgentRunEventWriter(
            journal = journal,
            clock = AgentMonotonicClock { monotonic },
            ids = AgentIdGenerator { prefix -> "$prefix-1" },
            wallClockMillis = { wallClock }
        )

        writer.append(AgentRuntimeFixtures.run(), AgentEventTypes.MODEL_ATTEMPT_STARTED, "x", null)

        val event = (committed as? AppendEventsTransition)?.events?.singleOrNull()
            ?: error("the writer must commit an event transition, got: $committed")
        assertEquals("事件时间戳必须来自墙钟", wallClock, event.createdAtMillis)
    }

    @Test
    fun `without an injected wall clock the writer keeps the legacy monotonic value`() = runBlocking {
        var committed: AgentTransition? = null
        val journal = object : AgentJournal {
            override suspend fun readRun(runId: String): AgentRunSnapshot? = null

            override suspend fun listNonTerminalRuns(limit: Int): List<AgentRunSnapshot> = emptyList()

            override suspend fun readEvents(
                runId: String,
                afterSequence: Long,
                limit: Int
            ): AgentEventPage = AgentEventPage(emptyList(), null)

            override suspend fun commit(command: AgentTransition): AgentCommitResult {
                committed = command
                return AgentCommitResult(appliedRevision = 1L, runRevision = 1L)
            }
        }
        // 默认值取 clock：既有夹具不注入墙钟时必须保持原值，否则几百条用例的时间断言会一起漂移。
        val writer = AgentRunEventWriter(
            journal = journal,
            clock = AgentMonotonicClock { monotonic },
            ids = AgentIdGenerator { prefix -> "$prefix-1" }
        )

        writer.append(AgentRuntimeFixtures.run(), AgentEventTypes.MODEL_ATTEMPT_STARTED, "x", null)

        val event = (committed as? AppendEventsTransition)?.events?.singleOrNull() ?: error("no event committed")
        assertEquals(monotonic, event.createdAtMillis)
    }
}
