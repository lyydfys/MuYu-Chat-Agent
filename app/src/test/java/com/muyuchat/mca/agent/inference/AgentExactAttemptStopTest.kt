package com.muyuchat.mca.agent.inference

import com.muyuchat.core.agent.contract.AgentModelAttemptRef
import com.muyuchat.core.agent.contract.AgentModelPort
import com.muyuchat.core.agent.contract.AgentModelProgressSink
import com.muyuchat.core.agent.contract.AgentModelRequest
import com.muyuchat.core.agent.contract.AgentModelResult
import com.muyuchat.core.agent.contract.AgentModelUsage
import com.muyuchat.core.agent.contract.AgentProtocolMode
import com.muyuchat.core.agent.contract.AgentStopDispatch
import com.muyuchat.core.engine.GenerateEvent
import com.muyuchat.core.engine.runtime.RuntimeSupervisor
import com.muyuchat.mca.CloudApiConfig
import com.muyuchat.mca.CloudApiFormat
import com.muyuchat.mca.facade.ChatExecutionFacade
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies exact attempt-scoped steering interrupts across local, cloud, and routing model ports:
 * a late stop targeting attempt 1 must never cancel or affect attempt 2 of the same run.
 */
class AgentExactAttemptStopTest {

    @Test
    fun localAdapterLateStopForAttempt1NeverAffectsAttempt2() = runBlocking {
        val identity = testIdentity()
        val lease = FakeLeaseHandle()
        val engine = FakeEngineSurface(testProfile(identity), testSignatures(identity), lease)
        val firstStarted = CompletableDeferred<Unit>()
        val firstFinish = CompletableDeferred<Unit>()
        val secondStarted = CompletableDeferred<Unit>()
        val secondFinish = CompletableDeferred<Unit>()
        val callCount = java.util.concurrent.atomic.AtomicInteger(0)
        val body = FakeExecutionBody { _, _ ->
            if (callCount.incrementAndGet() == 1) {
                firstStarted.complete(Unit)
                firstFinish.await()
                emit(doneEvent())
            } else {
                secondStarted.complete(Unit)
                secondFinish.await()
                emit(doneEvent())
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val adapter = McaAgentLocalModelAdapter(
            engine = engine,
            facade = ChatExecutionFacade(RuntimeSupervisor(), body),
            pendingProfiles = AgentPendingProfileGuard { false },
            retention = AgentModelLeaseRetention(),
            stopProof = FixedStopProofSource(),
            scope = scope,
            stopProofTimeoutMillis = 200,
            stopGraceMillis = 500
        )
        try {
            val binding = modelBinding(identity.identityHash)
            val attempt1 = AgentModelAttemptRef(attemptId = "att-1", runId = "run-1", stepIndex = 0, ordinal = 1)
            val job1 = async { adapter.infer(agentRequest(attempt = attempt1, binding = binding)) { } }
            withTimeout(3_000) { firstStarted.await() }
            assertTrue(adapter.hasActiveAttempt("run-1", "att-1"))
            assertFalse(adapter.hasActiveAttempt("run-other", "att-1"))
            assertFalse(adapter.stopAttempt("run-other", "att-1"))
            firstFinish.complete(Unit)
            assertTrue(job1.await() is AgentModelResult.Success)
            assertFalse(adapter.hasActiveAttempt("run-1", "att-1"))

            // Start attempt 2 on the same runId; late stop for attempt 1 must return false and leave attempt 2 intact.
            val attempt2 = AgentModelAttemptRef(attemptId = "att-2", runId = "run-1", stepIndex = 1, ordinal = 1)
            val job2 = async { adapter.infer(agentRequest(attempt = attempt2, binding = binding)) { } }
            withTimeout(3_000) { secondStarted.await() }
            assertFalse(adapter.stopAttempt("run-1", "att-1"))
            assertTrue(adapter.hasActiveAttempt("run-1", "att-2"))
            secondFinish.complete(Unit)
            assertTrue(job2.await() is AgentModelResult.Success)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun cloudAdapterAndRouterStopOnlyMatchingAttemptId() = runBlocking {
        val started2 = CompletableDeferred<Unit>()
        val cancelled2 = CompletableDeferred<Unit>()
        val cloudTransport = object : AgentCloudStreamTransport {
            var calls = 0
            override suspend fun stream(
                request: AgentCloudStreamRequest,
                onCall: (AgentCloudCallHandle) -> Unit,
                onVisibleDelta: (String) -> Unit
            ): AgentCloudStreamTerminal {
                calls += 1
                return if (calls == 1) {
                    onCall(AgentCloudCallHandle {})
                    AgentCloudStreamTerminal.Completed("done-1", AgentModelUsage(1, 1, false))
                } else {
                    onCall(AgentCloudCallHandle { cancelled2.complete(Unit) })
                    started2.complete(Unit)
                    try {
                        awaitCancellation()
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        AgentCloudStreamTerminal.Cancelled
                    }
                }
            }
        }
        val config = CloudApiConfig(
            enabled = true,
            apiFormat = CloudApiFormat.OPENAI_RESPONSES,
            baseUrl = "https://example.test/v1",
            chatModel = "gpt-test",
            supportsTools = true
        )
        val cloud = AgentCloudModelAdapter(configSource = { config }, transport = cloudTransport)
        val local = RecordingModelPort()
        val router = AgentRoutingModelPort(local = local, cloud = cloud)
        val binding = com.muyuchat.core.agent.contract.AgentModelBinding(
            providerId = "cloud:rec-1",
            modelId = "gpt-test",
            runtime = "CLOUD_OPENAI_RESPONSES",
            assetFingerprint = "cloud-fp",
            protocolMode = AgentProtocolMode.NATIVE,
            modelDisplayName = "Cloud Test"
        )
        val a1 = AgentModelAttemptRef(attemptId = "c-att-1", runId = "run-c", stepIndex = 0, ordinal = 1)
        assertTrue(router.infer(agentRequest(attempt = a1, binding = binding)) { } is AgentModelResult.Success)

        val a2 = AgentModelAttemptRef(attemptId = "c-att-2", runId = "run-c", stepIndex = 1, ordinal = 1)
        val job2 = async { router.infer(agentRequest(attempt = a2, binding = binding)) { } }
        withTimeout(3_000) { started2.await() }

        // Late stop for c-att-1 or wrong runId must not touch c-att-2.
        assertFalse(router.stopAttempt("run-c", "c-att-1"))
        assertFalse(router.stopAttempt("wrong-run", "c-att-2"))
        assertFalse(cancelled2.isCompleted)
        assertTrue(router.hasActiveAttempt("run-c", "c-att-2"))

        // Exact stop for c-att-2 cancels only c-att-2.
        assertTrue(router.stopAttempt("run-c", "c-att-2"))
        withTimeout(3_000) { cancelled2.await() }
        assertTrue(job2.await() is AgentModelResult.Cancelled)
        assertEquals(0, local.stopAttempts.size)
    }

    private class RecordingModelPort : AgentModelPort {
        val stopAttempts = mutableListOf<AgentModelAttemptRef>()
        override suspend fun infer(
            request: AgentModelRequest,
            progress: AgentModelProgressSink
        ): AgentModelResult = AgentModelResult.Success("ok")

        override suspend fun requestStop(attempt: AgentModelAttemptRef): AgentStopDispatch {
            stopAttempts += attempt
            return AgentStopDispatch(true, "fake")
        }
    }
}
