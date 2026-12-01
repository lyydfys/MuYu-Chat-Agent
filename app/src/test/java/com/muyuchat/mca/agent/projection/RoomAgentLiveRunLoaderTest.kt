package com.muyuchat.mca.agent.projection

import com.muyuchat.core.agent.contract.AgentEventPage
import com.muyuchat.core.agent.contract.AgentQuestion
import com.muyuchat.core.agent.contract.AgentQuestionStatus
import com.muyuchat.core.agent.contract.AgentRunSnapshot
import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.core.agent.contract.AgentStepStatus
import com.muyuchat.core.agent.contract.AgentTaskPage
import com.muyuchat.core.agent.contract.AgentTaskQuery
import com.muyuchat.core.agent.contract.AgentWorkspaceQueries
import com.muyuchat.mca.agent.data.AgentTestFixtures
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Contract for the chat's in-flight agent card.
 *
 * The report that started this was "发起 agent 任务，聊天也没有任何反馈，仿佛卡死". What is pinned here
 * is both halves of the answer: a live run must report a state the user can read, and a settled run
 * must report nothing so the finished summary is not duplicated on screen.
 */
class RoomAgentLiveRunLoaderTest {

    /**
     * 夹具 run 的 `updatedAtMillis`（见 `AgentTestFixtures.run`），当作"就是现在"。
     *
     * 运行卡现在会判断"仍标着 RUNNING 但因为长时间没有 journal 提交而可能已经没有写入者"
     * （[com.muyuchat.mca.agent.projection.AgentRunStaleness]）。夹具里的时间戳是常量，
     * 若让 loader 取真实墙钟，每个用例都会立刻被判成孤儿——所以这里把 now 对齐到夹具值，
     * 表达"刚刚活动过"。真正验证陈旧判定的用例在 `AgentRunStalenessTest`。
     */
    private val FIXED_NOW = 2_000L

    @Test
    fun `no tracked run produces no card`() {
        val loader = RoomAgentLiveRunLoader(nowMillis = { FIXED_NOW }, 
            queries = FakeQueries(snapshot(AgentRunState.RUNNING)),
            runIdFor = { null }
        )

        assertNull(runBlocking { loader.load("session-1") })
    }

    @Test
    fun `a running run reports its state and step count`() {
        val loader = loaderFor(state = AgentRunState.RUNNING, steps = 3)

        val live = runBlocking { loader.load("session-1") }

        assertEquals("RUNNING", live?.statusToken)
        assertEquals(3, live?.stepCount)
        assertTrue("a self-propelling run keeps the pulsing dot", live?.running == true)
        assertEquals("run-1", live?.runId)
    }

    @Test
    fun `a pending question wins over the run state token`() {
        val snapshot = snapshot(AgentRunState.WAITING_USER).copy(
            activeQuestion = AgentQuestion(
                questionId = "q-1",
                runId = "run-1",
                stepIndex = 1,
                text = "要写入哪个文件？",
                options = emptyList(),
                status = AgentQuestionStatus.OPEN,
                askedAtMillis = 0L
            )
        )
        val loader = RoomAgentLiveRunLoader(queries = FakeQueries(snapshot), runIdFor = { "run-1" }, nowMillis = { FIXED_NOW })

        val live = runBlocking { loader.load("session-1") }

        assertTrue("waiting on the user must be flagged, not baked into the token", live?.awaitingUser == true)
        assertFalse("waiting on the user is not self-propelling", live?.running == true)
    }

    @Test
    fun `a settled run reports nothing so the summary is not duplicated`() {
        val loader = loaderFor(state = AgentRunState.SUCCEEDED, steps = 4)

        assertNull(runBlocking { loader.load("session-1") })
    }

    @Test
    fun `settling notifies the caller so the run id can be forgotten`() {
        var settledFor: String? = null
        val loader = loaderFor(
            state = AgentRunState.FAILED,
            onSettled = { settledFor = it }
        )

        assertNull(runBlocking { loader.load("session-1") })
        assertEquals("session-1", settledFor)
    }

    @Test
    fun `only the newest few steps are kept for the expanded list`() {
        val loader = loaderFor(state = AgentRunState.RUNNING, steps = 20)

        val live = runBlocking { loader.load("session-1") }

        assertEquals("the counter reports every step", 20, live?.stepCount)
        assertTrue("the expanded list is capped", (live?.recentSteps?.size ?: 0) <= 8)
        assertEquals("newest steps come last", 19, live?.recentSteps?.last()?.sequence?.toInt())
    }

    // ---- fixtures ----

    private fun snapshot(state: AgentRunState): AgentRunSnapshot = AgentRunSnapshot(
        run = AgentTestFixtures.run(state = state),
        task = AgentTestFixtures.task(),
        steps = emptyList()
    )

    private fun loaderFor(
        state: AgentRunState,
        steps: Int = 0,
        onSettled: (String) -> Unit = {},
        queueAhead: (suspend (String) -> Int?)? = null
    ): RoomAgentLiveRunLoader {
        val withSteps = snapshot(state).copy(
            steps = (0 until steps).map { index ->
                AgentTestFixtures.step().copy(
                    index = index,
                    status = AgentStepStatus.SUCCEEDED
                )
            }
        )
        return RoomAgentLiveRunLoader(nowMillis = { FIXED_NOW }, 
            queries = FakeQueries(withSteps),
            runIdFor = { "run-1" },
            onSettled = onSettled,
            queueAheadOf = queueAhead ?: { null }
        )
    }

    @Test
    fun `a queued run reports how many runs are ahead of it`() = runBlocking {
        val loader = loaderFor(state = AgentRunState.QUEUED, queueAhead = { 2 })

        val live = loader.load("session-1")

        // 「排队中，前面还有 N 个」是用户能看见的唯一进度线索：并发上限放开到 2 之后，
        // 第二、第三个任务会真的排队，这个数字比以前更重要。
        assertEquals(2, live?.queueAheadCount)
    }

    @Test
    fun `a non-queued run never spends a queue query`() = runBlocking {
        var asked = 0
        val loader = loaderFor(
            state = AgentRunState.RUNNING,
            queueAhead = {
                asked += 1
                1
            }
        )

        val live = loader.load("session-1")

        assertNull("运行中的卡片不该显示排队位置", live?.queueAheadCount)
        // 这条钉的是性能约束：卡片是轮询路径，多一次 Room 查询就是每秒多一次纯浪费。
        assertEquals("只有 QUEUED 才该查队列位置", 0, asked)
    }

    private class FakeQueries(private val snapshot: AgentRunSnapshot) : AgentWorkspaceQueries {
        override fun observeTasks(query: AgentTaskQuery): Flow<AgentTaskPage> =
            flowOf(AgentTaskPage(emptyList()))

        override fun observeRun(runId: String): Flow<AgentRunSnapshot> = flowOf(snapshot)

        override fun observeEvents(
            runId: String,
            afterSequence: Long,
            limit: Int
        ): Flow<AgentEventPage> = flowOf(AgentEventPage(emptyList()))
    }
}
