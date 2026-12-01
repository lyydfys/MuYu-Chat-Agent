package com.muyuchat.core.agent.runtime.run

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 并发准入判定。
 *
 * 这组断言钉两类事：**上限为 1 时与旧单槽完全一致**（接线才不会改变现有语义），
 * 以及**放开的条件下不会把两个抢同一块屏幕的 run 同时放出去**。
 */
class AgentAdmissionPlannerTest {

    private fun key(target: String) =
        AgentDeviceResourceLock.ResourceKey("screen", target)

    private fun candidate(runId: String, target: String? = null) =
        AgentAdmissionPlanner.Candidate(runId, target?.let(::key))

    @Test
    fun `a single slot admits exactly one and preserves queue order`() {
        val planner = AgentAdmissionPlanner(maxConcurrentRuns = 1)
        val admitted = planner.selectAdmissible(
            active = emptyList(),
            queued = listOf(candidate("a"), candidate("b"), candidate("c"))
        )
        assertEquals(listOf("a"), admitted.map { it.runId })
    }

    @Test
    fun `a full single slot admits nothing`() {
        val planner = AgentAdmissionPlanner.SINGLE
        val admitted = planner.selectAdmissible(
            active = listOf(candidate("running")),
            queued = listOf(candidate("waiting"))
        )
        assertTrue(admitted.isEmpty())
    }

    @Test
    fun `two slots admit two runs that do not fight over the same app`() {
        val planner = AgentAdmissionPlanner(maxConcurrentRuns = 2)
        val admitted = planner.selectAdmissible(
            active = emptyList(),
            queued = listOf(candidate("a", "com.tencent.mm"), candidate("b", "com.android.settings"))
        )
        assertEquals(listOf("a", "b"), admitted.map { it.runId })
    }

    @Test
    fun `two runs that target the same app never run together`() {
        val planner = AgentAdmissionPlanner(maxConcurrentRuns = 2)
        val admitted = planner.selectAdmissible(
            active = emptyList(),
            queued = listOf(
                candidate("a", "com.tencent.mm"),
                candidate("b", "com.tencent.mm"),
                candidate("c", "com.android.settings")
            )
        )
        // 跳过与 a 冲突的 b，继续看 c —— 而不是把 c 提到 b 前面。
        assertEquals(listOf("a", "c"), admitted.map { it.runId })
    }

    @Test
    fun `a wildcard claim blocks any concrete app`() {
        val planner = AgentAdmissionPlanner(maxConcurrentRuns = 2)
        val admitted = planner.selectAdmissible(
            active = listOf(candidate("running", AgentAdmissionPlanner.WILDCARD_TARGET)),
            queued = listOf(candidate("a", "com.tencent.mm"))
        )
        assertTrue(admitted.isEmpty())
    }

    @Test
    fun `runs without a declared resource do not block each other`() {
        val planner = AgentAdmissionPlanner(maxConcurrentRuns = 2)
        val admitted = planner.selectAdmissible(
            active = emptyList(),
            queued = listOf(candidate("a"), candidate("b"))
        )
        assertEquals(listOf("a", "b"), admitted.map { it.runId })
    }

    @Test
    fun `a queued duplicate of the running run never takes a second slot`() {
        val planner = AgentAdmissionPlanner(maxConcurrentRuns = 2)
        val admitted = planner.selectAdmissible(
            active = listOf(candidate("a", "com.tencent.mm")),
            queued = listOf(candidate("a", "com.tencent.mm"), candidate("b"))
        )
        assertEquals(listOf("b"), admitted.map { it.runId })
    }

    @Test
    fun `different resource kinds do not conflict`() {
        val planner = AgentAdmissionPlanner(maxConcurrentRuns = 2)
        assertFalse(
            planner.conflicts(
                AgentDeviceResourceLock.ResourceKey("screen", "com.tencent.mm"),
                AgentDeviceResourceLock.ResourceKey("audio", "com.tencent.mm")
            )
        )
    }

    @Test
    fun `the concurrency limit has to be positive`() {
        val failure = runCatching { AgentAdmissionPlanner(maxConcurrentRuns = 0) }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
    }
}
