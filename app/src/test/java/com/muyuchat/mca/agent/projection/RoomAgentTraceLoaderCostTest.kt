package com.muyuchat.mca.agent.projection

import com.muyuchat.core.agent.contract.AgentEventPage
import com.muyuchat.core.agent.contract.AgentRunSnapshot
import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.core.agent.contract.AgentSpentBudget
import com.muyuchat.core.agent.contract.AgentTaskPage
import com.muyuchat.core.agent.contract.AgentTaskQuery
import com.muyuchat.core.agent.contract.AgentWorkspaceQueries
import com.muyuchat.mca.agent.data.AgentTestFixtures
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 轨迹气泡的成本字段来自一次性快照。
 *
 * ## 为什么值得单独钉住
 *
 * 2026-11-12 真机：轨迹展开后步骤与人话标题都正常，唯独**成本行不出现**
 * （`498193小时` 那类假数字已被 Round 38 挡掉，但连"210 个 token"也没有）。
 *
 * 成本三个字段全部由 `snapshot?.run?.spentBudget` 派生，所以"整行不出现"只有两种可能：
 * 快照为 null，或 spent 里的计数为 0。这条测试用一份**明确有值**的快照证明 loader 侧没问题，
 * 从而把排查范围收窄到"生产为什么拿不到快照"。
 */
class RoomAgentTraceLoaderCostTest {

    @Test
    fun `diagnostic - the injected snapshot lambda returns the snapshot`() = runBlocking {
        val snap = AgentRunSnapshot(
            run = AgentTestFixtures.run(state = AgentRunState.SUCCEEDED),
            task = AgentTestFixtures.task(),
            steps = emptyList()
        )
        val probe: suspend (String) -> AgentRunSnapshot? = { snap }
        assertEquals("probe must return the snapshot", snap.run.runId, probe("x")?.run?.runId)
        Unit
    }

    @Test
    fun `cost fields are filled from the one-shot snapshot`() = runBlocking {
        val snapshot = AgentRunSnapshot(
            run = AgentTestFixtures.run(state = AgentRunState.SUCCEEDED).copy(
                spentBudget = AgentSpentBudget(
                    modelAttempts = 3,
                    generatedTokens = 210,
                    estimated = true
                )
            ),
            task = AgentTestFixtures.task(),
            steps = emptyList()
        )
        val loader = RoomAgentTraceLoader(
            queries = FakeQueries(snapshot),
            snapshotFor = { snapshot },
            toolKeyByCausation = { emptyMap() }
        )

        val trace = loader.load(snapshot.run.runId)

        assertEquals("tokens must reach the trace", 210, trace?.generatedTokens)
        assertEquals("round trips must reach the trace", 3, trace?.modelRoundTrips)
        assertEquals("the estimate flag travels unchanged", true, trace?.costEstimated)
    }

    @Test
    fun `zero counters stay unknown rather than becoming measured zeros`() = runBlocking {
        // spentBudget 用 0 表示"还没记过账"，所以 0 必须退化成 null，让卡片隐藏那一段。
        val snapshot = AgentRunSnapshot(
            run = AgentTestFixtures.run(state = AgentRunState.SUCCEEDED).copy(
                spentBudget = AgentSpentBudget()
            ),
            task = AgentTestFixtures.task(),
            steps = emptyList()
        )
        val loader = RoomAgentTraceLoader(
            queries = FakeQueries(snapshot),
            snapshotFor = { snapshot },
            toolKeyByCausation = { emptyMap() }
        )

        val trace = loader.load(snapshot.run.runId)

        assertNull(trace?.generatedTokens)
        assertNull(trace?.modelRoundTrips)
    }

    @Test
    fun `a missing snapshot leaves the cost unknown instead of inventing it`() = runBlocking {
        val loader = RoomAgentTraceLoader(
            queries = FakeQueries(null),
            snapshotFor = { null },
            toolKeyByCausation = { emptyMap() }
        )

        val trace = loader.load("run-without-snapshot")

        assertNull("no snapshot means no cost", trace?.generatedTokens)
        assertNull(trace?.modelRoundTrips)
    }

    private class FakeQueries(private val snapshot: AgentRunSnapshot?) : AgentWorkspaceQueries {
        override fun observeTasks(query: AgentTaskQuery): Flow<AgentTaskPage> =
            flowOf(AgentTaskPage(emptyList()))

        override fun observeRun(runId: String): Flow<AgentRunSnapshot> =
            snapshot?.let { flowOf(it) } ?: flowOf()

        override fun observeEvents(
            runId: String,
            afterSequence: Long,
            limit: Int
        ): Flow<AgentEventPage> =
            // 至少一条事件：`load` 在 steps 为空时返回 null（"这一轮没有可显示的步骤"），
            // 那样就测不到成本字段，断言会错误地归因于成本。
            if (afterSequence == 0L) {
                flowOf(
                    AgentEventPage(
                        events = listOf(
                            com.muyuchat.core.agent.contract.AgentEvent(
                                eventId = "event-1",
                                runId = runId,
                                sequence = 1L,
                                type = "tool.result",
                                createdAtMillis = 1_000L
                            )
                        ),
                        nextSequence = null
                    )
                )
            } else {
                flowOf(AgentEventPage(emptyList(), null))
            }
    }
}
