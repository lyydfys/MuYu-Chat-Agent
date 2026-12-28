package com.muyuchat.mca.agent.inference

import com.muyuchat.core.agent.contract.AgentModelResult
import com.muyuchat.core.engine.GenerateEvent
import com.muyuchat.core.engine.RuntimeStats
import com.muyuchat.core.engine.runtime.RuntimeSupervisor
import com.muyuchat.mca.agent.live.AgentLiveController
import com.muyuchat.mca.agent.live.SurfaceMismatchPrompt
import com.muyuchat.mca.facade.ChatExecutionFacade
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies adapter-side pause latency, `T3..T6` / `T9` `MCA-PAUSE-TIMING` telemetry, and that
 * genuinely active native decodes stay fenced until real quiescence proof arrives.
 */
class AgentPauseLatencyTest {

    @Test
    fun idleOrNotDispatchedStopSettlesQuicklyAndEmitsT3ToT6() = runBlocking {
        val timing = CopyOnWriteArrayList<String>()
        val identity = testIdentity()
        val lease = FakeLeaseHandle()
        val engine = FakeEngineSurface(testProfile(identity), testSignatures(identity), lease)
        val started = CompletableDeferred<Unit>()
        val stopSignal = CompletableDeferred<Unit>()
        val body = FakeExecutionBody { _, _ ->
            emit(GenerateEvent.Chunk("partial", RuntimeStats(loaded = true)))
            started.complete(Unit)
            stopSignal.await()
            emit(cancelledErrorEvent())
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val retention = AgentModelLeaseRetention()
        val proof = FixedStopProofSource(
            AgentStopProof.Confirmed(evidence = "native idle (worker refreshed)", waitedMillis = 2L)
        )
        val adapter = McaAgentLocalModelAdapter(
            engine = engine,
            facade = ChatExecutionFacade(RuntimeSupervisor(), body),
            pendingProfiles = AgentPendingProfileGuard { false },
            retention = retention,
            stopProof = proof,
            scope = scope,
            stopProofTimeoutMillis = 5_000L,
            stopGraceMillis = 500L,
            pauseTimingSink = { timing += it }
        )
        try {
            val request = agentRequest(binding = modelBinding(identity.identityHash))
            val inference = async { adapter.infer(request) { } }
            withTimeout(3_000L) { started.await() }

            val t0 = System.nanoTime()
            assertTrue(adapter.requestStop(request.attempt).accepted)
            stopSignal.complete(Unit)
            assertTrue(inference.await() is AgentModelResult.Cancelled)
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L

            assertTrue("idle confirmed stop must settle fast, elapsedMs=$elapsedMs", elapsedMs < 200L)
            assertEquals(AgentLeaseState.RELEASED, retention.snapshot(request.attempt)?.state)
            assertEquals(1, lease.releases)
            assertTrue(timing.any { it.contains("phase=T3") })
            assertTrue(timing.any { it.contains("phase=T4") })
            assertTrue(timing.any { it.contains("phase=T5") && it.contains("proofKind=confirmed") })
            assertTrue(timing.any { it.contains("phase=T6") && it.contains("release=RELEASED") })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun preDispatchCancellationSettlesImmediatelyWithoutWaitingForProof() = runBlocking {
        val timing = CopyOnWriteArrayList<String>()
        val identity = testIdentity()
        val lease = FakeLeaseHandle()
        val engine = FakeEngineSurface(testProfile(identity), testSignatures(identity), lease)
        val body = FakeExecutionBody { _, _ -> emit(doneEvent()) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val retention = AgentModelLeaseRetention()
        val proof = FixedStopProofSource(
            AgentStopProof.TimedOut(waitedMillis = 5_000L, detail = "must not be called", activity = "ACTIVE")
        )
        val adapter = McaAgentLocalModelAdapter(
            engine = engine,
            facade = ChatExecutionFacade(RuntimeSupervisor(), body),
            pendingProfiles = AgentPendingProfileGuard { false },
            retention = retention,
            stopProof = proof,
            scope = scope,
            stopProofTimeoutMillis = 5_000L,
            pauseTimingSink = { timing += it }
        )
        try {
            val request = agentRequest(
                binding = modelBinding(identity.identityHash, modelId = "wrong-model")
            )
            val started = System.nanoTime()
            val result = adapter.infer(request) { }
            val elapsedMs = (System.nanoTime() - started) / 1_000_000L

            assertEquals("MODEL_BINDING_CHANGED", result.failureCode())
            assertEquals(0, proof.calls)
            assertEquals(1, lease.releases)
            assertTrue("pre-dispatch release must be immediate, elapsedMs=$elapsedMs", elapsedMs < 200L)
            assertTrue(timing.any { it.contains("phase=T4") && it.contains("dispatchStarted=false") })
            assertTrue(timing.any { it.contains("phase=T5") && it.contains("proofKind=not_dispatched") })
            assertTrue(timing.any { it.contains("phase=T6") && it.contains("release=RELEASED") })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun activeNativeDecodeWithoutConfirmedProofStaysFenced() = runBlocking {
        val timing = CopyOnWriteArrayList<String>()
        val identity = testIdentity()
        val lease = FakeLeaseHandle()
        val engine = FakeEngineSurface(testProfile(identity), testSignatures(identity), lease)
        val started = CompletableDeferred<Unit>()
        val stopSignal = CompletableDeferred<Unit>()
        val body = FakeExecutionBody { _, _ ->
            emit(GenerateEvent.Chunk("partial", RuntimeStats(loaded = true)))
            started.complete(Unit)
            stopSignal.await()
            emit(cancelledErrorEvent())
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val retention = AgentModelLeaseRetention()
        val proof = FixedStopProofSource(
            AgentStopProof.TimedOut(
                waitedMillis = 200L,
                detail = "native generation is still active",
                activity = "ACTIVE"
            )
        )
        val adapter = McaAgentLocalModelAdapter(
            engine = engine,
            facade = ChatExecutionFacade(RuntimeSupervisor(), body),
            pendingProfiles = AgentPendingProfileGuard { false },
            retention = retention,
            stopProof = proof,
            scope = scope,
            stopProofTimeoutMillis = 200L,
            stopGraceMillis = 200L,
            lateProofWindowMillis = 0L,
            pauseTimingSink = { timing += it }
        )
        try {
            val request = agentRequest(binding = modelBinding(identity.identityHash))
            val inference = async { adapter.infer(request) { } }
            withTimeout(3_000L) { started.await() }
            assertTrue(adapter.requestStop(request.attempt).accepted)
            stopSignal.complete(Unit)
            assertTrue(inference.await() is AgentModelResult.Cancelled)

            assertEquals(AgentLeaseState.FENCE_HELD, retention.snapshot(request.attempt)?.state)
            assertEquals(0, lease.releases)
            assertTrue(timing.any { it.contains("phase=T5") && it.contains("proofKind=timed_out") })
            assertTrue(timing.any { it.contains("phase=T6") && it.contains("release=BLOCKED") })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun liveControllerNotifyPausePhaseEmitsT9AndPreservesSurfaceMismatchOnClear() {
        val timing = CopyOnWriteArrayList<String>()
        val live = AgentLiveController
        live.pauseTimingSink = { timing += it }
        try {
            live.registerCancelHandler("run-pause-ui") {}
            live.publishSurfaceMismatch(
                SurfaceMismatchPrompt(
                    runId = "run-pause-ui",
                    requestedSurface = "virtual_screen",
                    reason = "virtual screen unavailable",
                    canOfferMainScreenSwitch = true
                )
            )
            live.emergencyStop("正在暂停…")
            live.notifyPausePhase(
                runId = "run-pause-ui",
                statusText = "正在等待底层停止确认…",
                detail = "origin=non_cancellable_native_step"
            )
            assertEquals("正在等待底层停止确认…", live.state.value.statusText)
            assertTrue(timing.any { it.contains("phase=T9") && it.contains("run=run-pause-ui") })

            live.clearRun("run-pause-ui", preserveSurfaceMismatch = true)
            assertNotNull(live.state.value.surfaceMismatch)
            assertEquals("run-pause-ui", live.state.value.surfaceMismatch?.runId)
        } finally {
            live.pauseTimingSink = null
            live.clearRun(null)
        }
    }
}
