package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentCommitResult
import com.muyuchat.core.agent.contract.AgentEventTypes
import com.muyuchat.core.agent.contract.AgentJournal
import com.muyuchat.core.agent.contract.AgentTransition
import com.muyuchat.core.agent.runtime.testing.AgentRuntimeFixtures
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 事件提交必须有界，不能永久静默。
 *
 * ## 这条测试对应一个真机故障
 *
 * 2026-11-12：run `run-cbdf2647` 在第 8 次模型尝试前永久停住——诊断日志写到
 * `about to emit attempt_started` 之后再无下文，库里最大事件停在 `seq=26`。
 * 也就是那次 `journal.commit` 从未返回；它经 `withTransaction` 走 Room 事务，
 * 而事务在排队等待时**没有任何上界**。整条 run 因此静默：无错误、无终态、`spentBudget` 不更新。
 *
 * 修复是给这条写入路径加界（30 秒）。这里用一个**永不返回**的 journal 证明：
 * 上限到点后会变成 `AgentJournalAppendTimeout`，而不是让调用方一直挂着。
 *
 * 与工具 30 秒滞留同一个教训：结构化并发路径上的等待必须有上界。
 */
class AgentRunEventWriterTimeoutTest {

    @Test(timeout = 15_000)
    fun `a journal that never returns fails loudly instead of hanging forever`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val journal = object : AgentJournal {
            override suspend fun readRun(runId: String) = null
            override suspend fun listNonTerminalRuns(limit: Int) = emptyList<com.muyuchat.core.agent.contract.AgentRunSnapshot>()
            override suspend fun readEvents(
                runId: String,
                afterSequence: Long,
                limit: Int
            ) = com.muyuchat.core.agent.contract.AgentEventPage(emptyList(), null)
            override suspend fun commit(command: AgentTransition): AgentCommitResult {
                // 模拟"事务排队且永远轮不到"：挂在这里直到测试结束。
                gate.await()
                error("unreachable: the timeout must fire first")
            }
        }
        val writer = AgentRunEventWriter(
            journal = journal,
            clock = AgentMonotonicClock { 1_000L },
            ids = AgentIdGenerator { prefix -> "$prefix-1" },
            commitTimeoutMillis = 250L
        )

        val failure = runCatching {
            writer.append(AgentRuntimeFixtures.run(), AgentEventTypes.MODEL_ATTEMPT_STARTED, "x", null)
        }.exceptionOrNull()

        assertTrue(
            "a wedged commit must surface as a typed timeout, got: $failure",
            failure is AgentJournalAppendTimeout
        )
        assertTrue(
            "the message must name the event and the run so it is diagnosable",
            (failure?.message ?: "").contains(AgentEventTypes.MODEL_ATTEMPT_STARTED) &&
                (failure?.message ?: "").contains(AgentRuntimeFixtures.RUN_ID)
        )
        gate.complete(Unit)
        Unit
    }

    @Test(timeout = 15_000)
    fun `a normal commit is unaffected by the bound`() = runBlocking {
        val journal = object : AgentJournal {
            override suspend fun readRun(runId: String) = null
            override suspend fun listNonTerminalRuns(limit: Int) = emptyList<com.muyuchat.core.agent.contract.AgentRunSnapshot>()
            override suspend fun readEvents(
                runId: String,
                afterSequence: Long,
                limit: Int
            ) = com.muyuchat.core.agent.contract.AgentEventPage(emptyList(), null)
            override suspend fun commit(command: AgentTransition): AgentCommitResult =
                AgentCommitResult(appliedRevision = 1L, taskRevision = 1L, runRevision = 2L)
        }
        val writer = AgentRunEventWriter(
            journal = journal,
            clock = AgentMonotonicClock { 1_000L },
            ids = AgentIdGenerator { prefix -> "$prefix-1" },
            commitTimeoutMillis = 30_000L
        )

        val updated = writer.append(
            AgentRuntimeFixtures.run(),
            AgentEventTypes.MODEL_ATTEMPT_STARTED,
            "attempt starts",
            null
        )

        assertEquals("the committed revision must be adopted", 2L, updated.revision)
        assertEquals("the committed sequence must be adopted", 1L, updated.lastSequence)
    }
}
