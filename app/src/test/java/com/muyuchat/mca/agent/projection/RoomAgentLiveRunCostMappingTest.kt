package com.muyuchat.mca.agent.projection

import com.muyuchat.core.chat.agent.surface.ChatAgentLiveRunUi
import com.muyuchat.core.agent.contract.AgentEventPage
import com.muyuchat.core.agent.contract.AgentRun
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 运行卡成本字段（token / 已耗时 / 模型往返 / 估算标志）的映射契约。
 *
 * 为什么单独一个测试文件：这些字段的映射规则比卡片别的字段更"容易出错且错了看不出来"——
 * spentBudget 用 0 表示"还没记过账"，直接把它显示出来就是一行看着很精确、实际是假的成本。
 * 这里逐条钉住"0 → 未知"、"实测优先"、"估算标志原样透传且不被展示层改写"。
 *
 * 只走 JVM：loader 只依赖 AgentWorkspaceQueries 这个契约与一次 snapshot 读取，用 fake queries
 * 即可覆盖，不需要 Android 运行时，也不需要真机跑一轮 Agent。
 */
class RoomAgentLiveRunCostMappingTest {

    /**
     * 夹具 run 的 `updatedAtMillis` 当作"就是现在"。
     *
     * 运行卡会判断"仍标着 RUNNING 但长时间没有 journal 提交 = 可能已没有写入者"
     * （[AgentRunStaleness]）。夹具时间戳是常量，若 loader 取真实墙钟，每个用例都会被判成孤儿；
     * 真正验证陈旧判定的用例在 `AgentRunStalenessTest`。
     */
    private val FIXED_NOW = 2_000L

    @Test
    fun `cost fields come from the run's spent budget`() {
        val live = load(
            spent = AgentSpentBudget(
                modelAttempts = 3,
                toolInvocations = 2,
                modelWallTimeMillis = 9_000L,
                runActiveTimeMillis = 65_000L,
                generatedTokens = 1_234,
                estimated = false
            )
        )

        assertEquals(1_234, live.generatedTokens)
        assertEquals(3, live.modelRoundTrips)
        assertEquals("实测的活动时长优先于时间戳跨度", 65_000L, live.elapsedMillis)
        assertFalse("运行时说精确就不能标估算", live.estimated)
    }

    @Test
    fun `zero counts are unknown instead of measured zeros`() {
        // 刚受理的运行：还没有模型调用，spentBudget 全是默认值。卡片不能因此写"0 个 token"。
        // 时间戳取同一个值，让"跨度也是 0"，这样三条未知一起被验证。
        val live = load(
            spent = AgentSpentBudget(),
            createdAtMillis = 5_000L,
            updatedAtMillis = 5_000L
        )

        assertNull("0 token 表示还没记账，不是测量值", live.generatedTokens)
        assertNull("0 次往返同样不是测量值", live.modelRoundTrips)
        assertNull("没有活动时长也没有时间戳跨度时，用时未知", live.elapsedMillis)
    }

    @Test
    fun `elapsed falls back to the run's committed span`() {
        // 生产链路目前并不给 runActiveTimeMillis 记账，所以真实运行里它仍是 0；此时用运行行
        // 自己的 createdAt→updatedAt 跨度，否则卡片上的"已耗时"永远不出现。
        val live = load(
            spent = AgentSpentBudget(modelAttempts = 1, generatedTokens = 64, estimated = true),
            createdAtMillis = 10_000L,
            updatedAtMillis = 70_000L
        )

        assertEquals("跨度 60 秒", 60_000L, live.elapsedMillis)
    }

    @Test
    fun `a brand new run reports unknown elapsed`() {
        // 已提交事件还没有前移过时间戳：跨度是 0，必须当成未知隐藏，而不是"已耗时 0秒"。
        val live = load(
            spent = AgentSpentBudget(modelAttempts = 1, generatedTokens = 32),
            createdAtMillis = 5_000L,
            updatedAtMillis = 5_000L
        )

        assertNull(live.elapsedMillis)
    }

    @Test
    fun `a missing created timestamp never becomes a huge elapsed`() {
        // 历史记录可能缺 createdAt。此时 updatedAt - 0 会得到一个巨大的假跨度，必须直接放弃。
        val live = load(
            spent = AgentSpentBudget(modelAttempts = 1, generatedTokens = 32),
            createdAtMillis = 0L,
            updatedAtMillis = 70_000L
        )

        assertNull(live.elapsedMillis)
    }

    @Test
    fun `the estimated flag is passed through unchanged`() {
        val estimated = load(
            spent = AgentSpentBudget(modelAttempts = 1, generatedTokens = 128, estimated = true)
        )
        assertTrue("运行时标的估算，展示层不得悄悄改成精确", estimated.estimated)

        val exact = load(
            spent = AgentSpentBudget(modelAttempts = 1, generatedTokens = 128, estimated = false)
        )
        assertFalse(exact.estimated)
    }

    @Test
    fun `steps and state labels keep working beside the cost fields`() {
        // 新字段是附加的：卡片原有的状态行与步数不能因为这次改动退化。
        val live = load(
            spent = AgentSpentBudget(modelAttempts = 1, generatedTokens = 16),
            state = AgentRunState.RUNNING
        )

        assertEquals("RUNNING", live.statusToken)
        println("DIAG running=${live.running} last=${live.lastActivityAtMillis} status=${live.statusToken}")
        assertTrue("运行中的卡片仍然自走", live.running)
    }

    // ---- fixtures ----

    private fun load(
        spent: AgentSpentBudget,
        state: AgentRunState = AgentRunState.RUNNING,
        createdAtMillis: Long = 1_000L,
        updatedAtMillis: Long = 2_000L
    ): ChatAgentLiveRunUi {
        val run: AgentRun = AgentTestFixtures.run(state = state).copy(
            spentBudget = spent,
            createdAtMillis = createdAtMillis,
            updatedAtMillis = updatedAtMillis
        )
        val loader = RoomAgentLiveRunLoader(nowMillis = { FIXED_NOW }, 
            queries = FakeQueries(
                AgentRunSnapshot(
                    run = run,
                    task = AgentTestFixtures.task(),
                    steps = emptyList()
                )
            ),
            runIdFor = { "run-1" }
        )
        return requireNotNull(runBlocking { loader.load("session-1") })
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