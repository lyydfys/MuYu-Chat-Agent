package com.muyuchat.mca.agent.composition

import com.muyuchat.mca.agent.live.AgentExecutionSurfacePreference
import com.muyuchat.mca.agent.live.AgentSurfaceSource
import com.muyuchat.mca.agent.live.AgentTaskExecutionPolicy
import com.muyuchat.mca.agent.live.InMemoryAgentTaskPolicyStore
import com.muyuchat.mca.agent.routing.AgentRouteInput
import com.muyuchat.mca.agent.routing.AgentTaskRouter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AgentRuntimeTaskPolicyTest {

    @Test
    fun lockFreeRunLookupIsolatesConcurrentTasksAndSwitchesOnlyTarget() = runBlocking {
        val policy = AgentRuntimeTaskPolicy(InMemoryAgentTaskPolicyStore())
        policy.freeze(
            "task-1",
            AgentTaskExecutionPolicy(
                fastGuiEnabled = true,
                surfacePreference = AgentExecutionSurfacePreference.VIRTUAL_SCREEN,
                surfaceSource = AgentSurfaceSource.EXPLICIT_USER_CHOICE,
                frozenAtMillis = 100L
            )
        )
        policy.freeze(
            "task-2",
            AgentTaskExecutionPolicy(
                fastGuiEnabled = true,
                surfacePreference = AgentExecutionSurfacePreference.MAIN_SCREEN,
                surfaceSource = AgentSurfaceSource.GLOBAL_DEFAULT,
                frozenAtMillis = 101L
            )
        )
        policy.bindRun("run-1", "task-1")
        policy.bindRun("run-2", "task-2")

        assertEquals(
            AgentExecutionSurfacePreference.VIRTUAL_SCREEN,
            policy.forRun("run-1")?.surfacePreference
        )
        assertEquals(
            AgentExecutionSurfacePreference.MAIN_SCREEN,
            policy.forRun("run-2")?.surfacePreference
        )

        // Switching task-1 to main screen must not affect task-2 or any future replay freeze.
        policy.switchRunSurfaceToMainScreen("run-1", updatedAtMillis = 200L) { null }
        assertEquals(
            AgentExecutionSurfacePreference.MAIN_SCREEN,
            policy.forRun("run-1")?.surfacePreference
        )
        assertEquals(
            AgentSurfaceSource.EXPLICIT_USER_CHOICE,
            policy.forRun("run-1")?.surfaceSource
        )
        policy.clearRun("run-1")
        assertNull(policy.forRun("run-1"))
        // Task-level policy survives run clearing (so continuation reuses the updated choice).
        assertEquals(
            AgentExecutionSurfacePreference.MAIN_SCREEN,
            policy.forTask("task-1")?.surfacePreference
        )
    }

    @Test
    fun recordsAndResolvesRouteDecisionByRun() {
        val policy = AgentRuntimeTaskPolicy(InMemoryAgentTaskPolicyStore())
        val decision = AgentTaskRouter.route(
            AgentRouteInput(goal = "查询电量", availableToolKeys = setOf("device.status"))
        )
        policy.recordRoute("task-9", decision)
        policy.bindRun("run-9", "task-9")
        assertEquals(decision, policy.routeForRun("run-9"))
        assertEquals(decision, policy.routeForTask("task-9"))
        policy.clearRun("run-9")
        assertNull(policy.routeForRun("run-9"))
    }
}
