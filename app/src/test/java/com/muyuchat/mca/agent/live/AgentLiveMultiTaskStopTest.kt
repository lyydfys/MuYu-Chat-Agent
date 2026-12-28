package com.muyuchat.mca.agent.live

import com.muyuchat.core.agent.contract.AgentBudget
import com.muyuchat.core.agent.contract.AgentModelBinding
import com.muyuchat.core.agent.contract.AgentPauseReason
import com.muyuchat.core.agent.contract.AgentProtocolMode
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentRunPolicy
import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.core.agent.contract.AgentSpentBudget
import com.muyuchat.mca.LiveAgentRunSessionCache
import com.muyuchat.mca.composition.AgentLiveSurfaceWiring
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * D97 / ISS-V25-03 regression tests covering:
 * - multi-run-per-session tracking in [LiveAgentRunSessionCache],
 * - identity-checked stop & queued-vs-running focus protection in [AgentLiveController],
 * - `RUNNING`/`QUEUED`/`PAUSING`/`STOPPING` sync and anti-double-tap in [AgentLiveSurfaceWiring].
 */
class AgentLiveMultiTaskStopTest {

    private val timingLines = CopyOnWriteArrayList<String>()

    @Before
    fun setUp() {
        timingLines.clear()
        LiveAgentRunSessionCache.clearForTests()
        AgentLiveSurfaceWiring.resetInFlightForTest()
        AgentLiveController.clearRun(null)
        AgentLiveController.pauseTimingSink = { timingLines += it }
    }

    @After
    fun tearDown() {
        AgentLiveController.pauseTimingSink = null
        AgentLiveController.clearRun(null)
        AgentLiveSurfaceWiring.resetInFlightForTest()
        LiveAgentRunSessionCache.clearForTests()
    }

    private fun testRun(
        runId: String,
        taskId: String,
        state: AgentRunState,
        epoch: Long = 1L,
        revision: Long = 1L
    ): AgentRun = AgentRun(
        runId = runId,
        taskId = taskId,
        runOrdinal = epoch,
        state = state,
        reason = AgentPauseReason.NONE,
        epoch = epoch,
        modelBinding = AgentModelBinding(
            providerId = "local",
            modelId = "qwen3-4b",
            runtime = "MNN_CPU",
            assetFingerprint = "sha256:test",
            protocolMode = AgentProtocolMode.PROMPTED_V1,
            modelDisplayName = "Qwen3"
        ),
        policy = AgentRunPolicy(),
        budget = AgentBudget(),
        spentBudget = AgentSpentBudget(),
        lastSequence = 1L,
        revision = revision,
        createdAtMillis = 1_000L,
        updatedAtMillis = 1_000L
    )

    @Test
    fun `session cache keeps running run ahead of newer queued run and resolves both`() {
        LiveAgentRunSessionCache.record("chat-1", "run-a", priorityBucket = 1, isQueued = false)
        LiveAgentRunSessionCache.record("chat-1", "run-b", priorityBucket = 3, isQueued = true)

        assertEquals("run-a", LiveAgentRunSessionCache.get("chat-1"))
        assertEquals(listOf("run-a", "run-b"), LiveAgentRunSessionCache.runsFor("chat-1"))
        assertEquals("chat-1", LiveAgentRunSessionCache.sessionFor("run-a"))
        assertEquals("chat-1", LiveAgentRunSessionCache.sessionFor("run-b"))

        // State-less legacy submission must not clobber or downgrade actively tracked run-a.
        LiveAgentRunSessionCache.record("chat-1", "run-c")
        LiveAgentRunSessionCache.record("chat-1", "run-a")
        assertEquals("run-a", LiveAgentRunSessionCache.get("chat-1"))
        assertEquals(listOf("run-a", "run-c", "run-b"), LiveAgentRunSessionCache.runsFor("chat-1"))

        // Forgetting queued run-b keeps running run-a intact.
        assertTrue(LiveAgentRunSessionCache.forget("chat-1", "run-b"))
        assertEquals("run-a", LiveAgentRunSessionCache.get("chat-1"))

        // Forgetting running run-a surfaces remaining runs cleanly.
        assertTrue(LiveAgentRunSessionCache.forget("chat-1", "run-a"))
        assertEquals("run-c", LiveAgentRunSessionCache.get("chat-1"))
        assertNull(LiveAgentRunSessionCache.sessionFor("run-a"))
    }

    @Test
    fun `queued registration never steals focus from running run even without explicit focus`() {
        var stopA = 0
        var stopB = 0
        AgentLiveController.registerCancelHandler(
            runId = "run-a",
            chatId = "chat-1",
            taskId = "task-a",
            epoch = 1L,
            revision = 3L,
            isQueued = false
        ) { stopA++ }
        AgentLiveController.registerCancelHandler(
            runId = "run-b",
            chatId = "chat-1",
            taskId = "task-b",
            epoch = 1L,
            revision = 1L,
            isQueued = true
        ) { stopB++ }

        assertEquals("run-a", AgentLiveController.state.value.activeRunId)
        assertEquals("run-a", AgentLiveController.runForChat("chat-1"))
        val summaries = AgentLiveController.registeredRuns()
        assertEquals(2, summaries.size)
        assertFalse(summaries.first { it.runId == "run-a" }.isQueued)
        assertTrue(summaries.first { it.runId == "run-b" }.isQueued)
        assertTrue(summaries.first { it.runId == "run-a" }.isFocused)
        assertFalse(summaries.first { it.runId == "run-b" }.isFocused)

        AgentLiveController.emergencyStop("stop running")
        assertEquals(1, stopA)
        assertEquals(0, stopB)
        assertTrue(timingLines.any { it.contains("phase=T0") && it.contains("action=emergency_stop") && it.contains("run=run-a") })
    }

    @Test
    fun `requestStopForRun validates identity strictly and never falls back to focused run`() {
        var stopA = 0
        var stopB = 0
        AgentLiveController.registerCancelHandler(
            runId = "run-a",
            chatId = "chat-1",
            taskId = "task-a",
            epoch = 2L,
            revision = 5L,
            isQueued = false
        ) { stopA++ }
        AgentLiveController.registerCancelHandler(
            runId = "run-b",
            chatId = "chat-1",
            taskId = "task-b",
            epoch = 1L,
            revision = 1L,
            isQueued = true
        ) { stopB++ }

        // Unknown / blank / mismatched identity must all fail without stopping focused run-a.
        assertFalse(AgentLiveController.requestStopForRun(""))
        assertFalse(AgentLiveController.requestStopForRun("run-missing"))
        assertFalse(AgentLiveController.requestStopForRun("run-a", expectedTaskId = "task-wrong"))
        assertFalse(AgentLiveController.requestStopForRun("run-a", expectedEpoch = 99L))
        assertEquals(0, stopA)
        assertEquals(0, stopB)

        // Stopping queued run-b must not disturb focused run-a's highlight/statusText.
        AgentLiveController.emitScreenTapHighlight(100, 200)
        val statusBefore = AgentLiveController.state.value.statusText
        assertTrue(AgentLiveController.requestStopForRun("run-b", expectedTaskId = "task-b", expectedEpoch = 1L))
        assertEquals(0, stopA)
        assertEquals(1, stopB)
        assertEquals("run-a", AgentLiveController.state.value.activeRunId)
        assertEquals(statusBefore, AgentLiveController.state.value.statusText)
        assertTrue(AgentLiveController.state.value.activeHighlight != null)
        assertTrue(AgentLiveController.registeredRuns().first { it.runId == "run-b" }.pending)
        // Duplicate click while pending is rejected.
        assertFalse(AgentLiveController.requestStopForRun("run-b", expectedTaskId = "task-b", expectedEpoch = 1L))
        assertEquals(1, stopB)
        assertTrue(
            timingLines.any {
                it.contains("phase=T0") &&
                    it.contains("action=cancel_queued") &&
                    it.contains("run=run-b") &&
                    it.contains("queued=true")
            }
        )
        assertTrue(
            timingLines.any {
                it.contains("phase=T1") &&
                    it.contains("action=cancel_queued") &&
                    it.contains("run=run-b") &&
                    it.contains("dispatched=true")
            }
        )

        // Exact stop on running run-a succeeds and emits action=stop.
        assertTrue(AgentLiveController.requestStopForRun("run-a", expectedTaskId = "task-a", expectedEpoch = 2L))
        assertEquals(1, stopA)
        assertTrue(
            timingLines.any {
                it.contains("phase=T0") &&
                    it.contains("action=stop") &&
                    it.contains("run=run-a") &&
                    it.contains("queued=false")
            }
        )
    }

    @Test
    fun `stale lower revision and queued downgrade are ignored while promotion refreshes status`() {
        AgentLiveController.registerCancelHandler(
            runId = "run-q",
            chatId = "chat-1",
            taskId = "task-q",
            epoch = 1L,
            revision = 1L,
            isQueued = true,
            statusText = "排队中"
        ) {}
        assertTrue(AgentLiveController.registeredRuns().single().isQueued)
        assertEquals("排队中", AgentLiveController.state.value.statusText)

        // Promoting QUEUED -> RUNNING clears queued flag and refreshes statusText.
        AgentLiveController.registerCancelHandler(
            runId = "run-q",
            chatId = "chat-1",
            taskId = "task-q",
            epoch = 1L,
            revision = 2L,
            isQueued = false
        ) {}
        assertFalse(AgentLiveController.registeredRuns().single().isQueued)
        assertEquals("任务运行中", AgentLiveController.state.value.statusText)

        // Stale lower-revision callback must not revert state back to queued.
        AgentLiveController.registerCancelHandler(
            runId = "run-q",
            chatId = "chat-1",
            taskId = "task-q",
            epoch = 1L,
            revision = 1L,
            isQueued = true,
            statusText = "排队中"
        ) {}
        assertFalse(AgentLiveController.registeredRuns().single().isQueued)
        assertEquals("任务运行中", AgentLiveController.state.value.statusText)
    }

    @Test
    fun `clearRun prefers remaining active run over queued run and requestStopAll is explicit`() {
        val stopped = CopyOnWriteArrayList<String>()
        AgentLiveController.registerCancelHandler("run-q1", "chat-1", taskId = "t1", epoch = 1L, isQueued = true) {
            stopped += "run-q1"
        }
        AgentLiveController.registerCancelHandler("run-active", "chat-1", taskId = "t2", epoch = 1L, isQueued = false) {
            stopped += "run-active"
        }
        AgentLiveController.registerCancelHandler("run-q2", "chat-1", taskId = "t3", epoch = 1L, isQueued = true) {
            stopped += "run-q2"
        }
        assertTrue(AgentLiveController.focusRun("run-q2"))
        AgentLiveController.clearRun("run-q2")
        assertEquals("run-active", AgentLiveController.state.value.activeRunId)

        val dispatched = AgentLiveController.requestStopAll("stop all test")
        assertEquals(listOf("run-q1", "run-active"), dispatched)
        assertEquals(listOf("run-q1", "run-active"), stopped)
        // Repeating stopAll skips already-pending entries.
        assertTrue(AgentLiveController.requestStopAll("stop all again").isEmpty())
    }

    @Test
    fun `syncRunCancelRegistration registers running queued pausing and clears paused safely`() {
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        try {
            val runA = testRun("run-a", "task-a", AgentRunState.RUNNING, epoch = 1L, revision = 2L)
            val runB = testRun("run-b", "task-b", AgentRunState.QUEUED, epoch = 1L, revision = 1L)
            val runC = testRun("run-c", "task-c", AgentRunState.PAUSING, epoch = 1L, revision = 4L)

            AgentLiveSurfaceWiring.syncRunCancelRegistration(
                run = runA,
                liveChatId = "chat-1",
                surfaceLabel = "主屏",
                hasActiveProcessGuardRun = true,
                scope = scope,
                runtimeProvider = { null },
                stopById = {}
            )
            AgentLiveSurfaceWiring.syncRunCancelRegistration(
                run = runB,
                liveChatId = "chat-1",
                surfaceLabel = "主屏",
                hasActiveProcessGuardRun = true,
                scope = scope,
                runtimeProvider = { null },
                stopById = {}
            )
            assertEquals("run-a", AgentLiveController.state.value.activeRunId)
            val afterB = AgentLiveController.registeredRuns()
            assertEquals(2, afterB.size)
            assertEquals("task-b", afterB.first { it.runId == "run-b" }.taskId)
            assertTrue(afterB.first { it.runId == "run-b" }.isQueued)

            // PAUSING stays registered so user can still emergency-stop a stalled pause.
            AgentLiveSurfaceWiring.syncRunCancelRegistration(
                run = runC,
                liveChatId = "chat-2",
                surfaceLabel = "虚拟屏",
                hasActiveProcessGuardRun = true,
                scope = scope,
                runtimeProvider = { null },
                stopById = {}
            )
            assertTrue(AgentLiveController.registeredRuns().any { it.runId == "run-c" })

            // STOPPING leaves existing registration untouched.
            AgentLiveSurfaceWiring.syncRunCancelRegistration(
                run = runC.copy(state = AgentRunState.STOPPING, revision = 5L),
                liveChatId = "chat-2",
                surfaceLabel = "虚拟屏",
                hasActiveProcessGuardRun = true,
                scope = scope,
                runtimeProvider = { null },
                stopById = {}
            )
            assertTrue(AgentLiveController.registeredRuns().any { it.runId == "run-c" })

            // PAUSED clears only run-c even while run-a holds the process guard, keeping mismatch prompt.
            AgentLiveController.focusRun("run-c")
            AgentLiveController.publishSurfaceMismatch(
                SurfaceMismatchPrompt("run-c", "virtual_screen", "offline", true)
            )
            AgentLiveSurfaceWiring.syncRunCancelRegistration(
                run = runC.copy(state = AgentRunState.PAUSED, revision = 6L),
                liveChatId = "chat-2",
                surfaceLabel = "虚拟屏",
                hasActiveProcessGuardRun = true,
                scope = scope,
                runtimeProvider = { null },
                stopById = {}
            )
            assertFalse(AgentLiveController.registeredRuns().any { it.runId == "run-c" })
            assertEquals("run-a", AgentLiveController.state.value.activeRunId)
            assertTrue(AgentLiveController.registeredRuns().any { it.runId == "run-b" })

            // Re-registering run-c on resume restores the preserved mismatch prompt until terminal.
            AgentLiveSurfaceWiring.syncRunCancelRegistration(
                run = runC.copy(state = AgentRunState.RUNNING, revision = 7L),
                liveChatId = "chat-2",
                surfaceLabel = "虚拟屏",
                hasActiveProcessGuardRun = true,
                scope = scope,
                runtimeProvider = { null },
                stopById = {}
            )
            assertEquals("run-c", AgentLiveController.state.value.surfaceMismatch?.runId)

            // Terminal state clears both registration and mismatch prompt.
            AgentLiveSurfaceWiring.syncRunCancelRegistration(
                run = runC.copy(state = AgentRunState.CANCELLED, revision = 8L),
                liveChatId = "chat-2",
                surfaceLabel = "虚拟屏",
                hasActiveProcessGuardRun = true,
                scope = scope,
                runtimeProvider = { null },
                stopById = {}
            )
            assertNull(AgentLiveController.state.value.surfaceMismatch)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `endRunFromMismatch deduplicates and preserves mismatch on failure or cancellation`() = runBlocking {
        val calls = AtomicInteger(0)
        AgentLiveController.registerCancelHandler("run-m", "chat-m") {}
        AgentLiveController.publishSurfaceMismatch(
            SurfaceMismatchPrompt("run-m", "virtual_screen", "offline", true)
        )

        var shouldThrow = true
        try {
            AgentLiveSurfaceWiring.endRunFromMismatch("run-m") {
                calls.incrementAndGet()
                if (shouldThrow) throw CancellationException("cancelled-stop")
            }
        } catch (_: CancellationException) {
            // Expected propagation.
        }
        assertEquals(1, calls.get())
        assertEquals("run-m", AgentLiveController.state.value.surfaceMismatch?.runId)

        shouldThrow = false
        AgentLiveSurfaceWiring.endRunFromMismatch("run-m") {
            calls.incrementAndGet()
            // Re-entrant double-tap while stopById is in flight must be ignored.
            AgentLiveSurfaceWiring.endRunFromMismatch("run-m") {
                calls.incrementAndGet()
            }
        }
        assertEquals(2, calls.get())
        assertNull(AgentLiveController.state.value.surfaceMismatch)
    }
}
