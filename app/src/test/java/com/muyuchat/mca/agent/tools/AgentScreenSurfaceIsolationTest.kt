package com.muyuchat.mca.agent.tools

import com.muyuchat.core.agent.contract.AgentToolContext
import com.muyuchat.core.agent.contract.AgentToolResultStatus
import com.muyuchat.mca.agent.live.AgentExecutionSurfacePreference
import com.muyuchat.mca.agent.live.AgentSurfaceSource
import com.muyuchat.mca.agent.live.AgentTaskExecutionPolicy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentScreenSurfaceIsolationTest {

    @Test
    fun `concurrent runs on same catalog respect independent frozen task policies`() = runBlocking {
        var globalPreferVirtual = false
        val policies = mapOf(
            "run-virtual" to AgentTaskExecutionPolicy(
                fastGuiEnabled = true,
                surfacePreference = AgentExecutionSurfacePreference.VIRTUAL_SCREEN,
                surfaceSource = AgentSurfaceSource.EXPLICIT_USER_CHOICE,
                frozenAtMillis = 1L
            ),
            "run-main" to AgentTaskExecutionPolicy(
                fastGuiEnabled = false,
                surfacePreference = AgentExecutionSurfacePreference.MAIN_SCREEN,
                surfaceSource = AgentSurfaceSource.EXPLICIT_USER_CHOICE,
                frozenAtMillis = 2L
            )
        )
        val mainCalls = mutableListOf<String>()
        val virtualCalls = mutableListOf<String>()
        val mainTool = AgentScreenTool(
            port = AgentScreenPort {
                mainCalls += "read"
                AgentScreenOutcome.Observed("ok")
            },
            preferVirtual = { globalPreferVirtual },
            taskPolicyForRun = { runId -> policies[runId] }
        )
        val virtualTool = AgentVirtualScreenTool(
            port = object : AgentVirtualScreenPort {
                override suspend fun status(sessionKey: String) =
                    AgentVirtualScreenOutcome.Status(false, -1, 0, 0, null)

                override suspend fun open(
                    sessionKey: String,
                    packageName: String?,
                    width: Int?,
                    height: Int?,
                    dpi: Int?,
                    orientation: String?
                ) = AgentVirtualScreenOutcome.Opened(1, 720, 1280, packageName)

                override suspend fun see(sessionKey: String, waitMs: Long): AgentVirtualScreenOutcome {
                    virtualCalls += sessionKey
                    return AgentVirtualScreenOutcome.Seen("ok", null, 720, 1280)
                }

                override suspend fun tap(sessionKey: String, x: Int, y: Int) =
                    AgentVirtualScreenOutcome.Done("ok")

                override suspend fun swipe(
                    sessionKey: String,
                    x1: Int,
                    y1: Int,
                    x2: Int,
                    y2: Int,
                    durationMs: Int
                ) = AgentVirtualScreenOutcome.Done("ok")

                override suspend fun key(sessionKey: String, keyName: String) =
                    AgentVirtualScreenOutcome.Done("ok")

                override suspend fun close(sessionKey: String) =
                    AgentVirtualScreenOutcome.Done("ok")
            },
            preferVirtual = { globalPreferVirtual },
            taskPolicyForRun = { runId -> policies[runId] }
        )

        // Task A (virtual) is blocked from main screen even though global prefers main.
        val virtualOnMain = mainTool.execute(
            toolCommand(AgentScreenTool.DESCRIPTOR, """{"action":"read"}"""),
            contextForRun("run-virtual")
        )
        assertEquals(AgentToolResultStatus.FAILED, virtualOnMain.status)
        assertEquals("EXECUTION_SURFACE_MISMATCH", virtualOnMain.errorCode)
        assertTrue(resultData(virtualOnMain).getBoolean("canOfferMainScreenSwitch"))
        assertEquals("virtual_screen", resultData(virtualOnMain).getString("requestedSurface"))

        // Task B (main) succeeds on main screen even if global flips to virtual mid-flight.
        globalPreferVirtual = true
        val mainOnMain = mainTool.execute(
            toolCommand(AgentScreenTool.DESCRIPTOR, """{"action":"read"}"""),
            contextForRun("run-main")
        )
        assertEquals(AgentToolResultStatus.SUCCEEDED, mainOnMain.status)

        // Task B (main) is blocked from virtual screen.
        val mainOnVirtual = virtualTool.execute(
            toolCommand(AgentVirtualScreenTool.DESCRIPTOR, """{"action":"see"}"""),
            contextForRun("run-main")
        )
        assertEquals("EXECUTION_SURFACE_MISMATCH", mainOnVirtual.errorCode)
        assertFalse(resultData(mainOnVirtual).getBoolean("canOfferMainScreenSwitch"))

        // Task A (virtual) succeeds on virtual screen.
        val virtualOnVirtual = virtualTool.execute(
            toolCommand(AgentVirtualScreenTool.DESCRIPTOR, """{"action":"see"}"""),
            contextForRun("run-virtual")
        )
        assertEquals(AgentToolResultStatus.SUCCEEDED, virtualOnVirtual.status)
        assertEquals(listOf("read"), mainCalls)
        assertEquals(listOf("run-virtual"), virtualCalls)
    }

    @Test
    fun `frozen virtual policy with unavailable channel returns EXECUTION_SURFACE_MISMATCH with metadata`() =
        runBlocking {
            val policy = AgentTaskExecutionPolicy(
                fastGuiEnabled = true,
                surfacePreference = AgentExecutionSurfacePreference.VIRTUAL_SCREEN,
                surfaceSource = AgentSurfaceSource.EXPLICIT_USER_CHOICE,
                frozenAtMillis = 10L
            )
            val tool = AgentVirtualScreenTool(
                port = object : AgentVirtualScreenPort {
                    override suspend fun status(sessionKey: String) =
                        AgentVirtualScreenOutcome.Unavailable("channel offline")

                    override suspend fun open(
                        sessionKey: String,
                        packageName: String?,
                        width: Int?,
                        height: Int?,
                        dpi: Int?,
                        orientation: String?
                    ) = AgentVirtualScreenOutcome.Unavailable("channel offline")

                    override suspend fun see(sessionKey: String, waitMs: Long) =
                        AgentVirtualScreenOutcome.Unavailable("channel offline")

                    override suspend fun tap(sessionKey: String, x: Int, y: Int) =
                        AgentVirtualScreenOutcome.Unavailable("channel offline")

                    override suspend fun swipe(
                        sessionKey: String,
                        x1: Int,
                        y1: Int,
                        x2: Int,
                        y2: Int,
                        durationMs: Int
                    ) = AgentVirtualScreenOutcome.Unavailable("channel offline")

                    override suspend fun key(sessionKey: String, keyName: String) =
                        AgentVirtualScreenOutcome.Unavailable("channel offline")

                    override suspend fun close(sessionKey: String) =
                        AgentVirtualScreenOutcome.Done("closed")
                },
                taskPolicyForRun = { policy },
                mainScreenReady = { true }
            )

            val res = tool.execute(
                toolCommand(AgentVirtualScreenTool.DESCRIPTOR, """{"action":"status"}"""),
                contextForRun("run-v")
            )
            assertEquals("EXECUTION_SURFACE_MISMATCH", res.errorCode)
            val data = resultData(res)
            assertEquals("virtual_screen", data.getString("requestedSurface"))
            assertTrue(data.getBoolean("canOfferMainScreenSwitch"))
            assertTrue(data.getString("reason").contains("channel offline"))
        }

    private fun contextForRun(runId: String): AgentToolContext = AgentToolContext(
        taskId = "task-$runId",
        workspaceId = "workspace-$runId",
        runId = runId,
        stepIndex = 0,
        runEpoch = 1L,
        policyVersion = 1L,
        workspaceReadGranted = true
    )
}
