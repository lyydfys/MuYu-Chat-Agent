package com.muyuchat.mca

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression pins for the 2026-12-23 local-runtime wedge:
 * - local video/image execution holds the exclusive chat-lifecycle lease while it
 *   unloaded the chat model (MiniMax-H3 can keep it for hours);
 * - chat model switching must explain that lease instead of queueing forever on
 *   "正在释放当前模型内存";
 * - a previous wedged generation/load must not hold the replacement wait forever;
 * - durable conversation saves must release their UI mutation barrier even when
 *   native context invalidation cannot reach the engine.
 */
class RuntimeLeaseRecoveryContractTest {
    @Test
    fun modelReplacementRejectsAnActiveMediaLeaseAndBoundsTheStopWait() {
        val load = SourceTextFixtures.sourceOf("internal suspend fun CoroutineScope.runLoadModelBody(")
        val leaseCheck = load.indexOf("if (engine.hasActiveLifecycleLease()) {")
        val cancel = load.indexOf("cancelGeneration()")

        assertTrue("load must check the media lifecycle lease", leaseCheck >= 0)
        assertTrue("lease rejection must run before generation cancellation", cancel > leaseCheck)
        val leaseRejection = load.substring(leaseCheck, cancel)
        assertTrue(leaseRejection.contains("busy = false"))
        assertTrue(leaseRejection.contains("modelLoadStage = null"))
        assertTrue(leaseRejection.contains("LOCAL_RUNTIME_LEASE_BUSY_MESSAGE"))

        val boundedWait = load.indexOf("engine.awaitLifecycleIdle(10_000L)")
        val unload = load.indexOf("unloadResult.complete(runCatching { engine.unloadModel() })")
        assertTrue("replacement must bound its wait for a wedged prior operation", boundedWait >= 0)
        assertTrue("the bounded wait must precede the native unload", unload > boundedWait)
        assertTrue(load.substring(boundedWait, unload).contains("failBeforeNativeReplacement("))
        val timeout = load.indexOf("withTimeoutOrNull(REPLACEMENT_UNLOAD_TIMEOUT_MS)", unload)
        assertTrue("native unload must have its own deadline", timeout > unload)
        val timeoutBranch = load.indexOf("if (boundedUnload == null)", timeout)
        assertTrue(timeoutBranch > timeout)
        assertTrue(load.substring(timeout, timeoutBranch).contains("unloadResult.await()"))
        val recovery = load.substring(timeoutBranch).substringBefore("val unloadError = boundedUnload")
        assertTrue(recovery.contains("unloadJob.cancel()"))
        assertTrue(recovery.contains("engine.recycleIsolatedWorkerAfterUnload()"))
        assertTrue(
            SourceTextFixtures.sourceOf("internal const val LOCAL_RUNTIME_LEASE_BUSY_MESSAGE")
                .contains("本地视频或生图任务正在占用推理资源")
        )
    }

    @Test
    fun unloadAndDeleteDoNotQueueNativeReleaseBehindAMediaLease() {
        val lifecycle = SourceTextFixtures.sourceOf("fun unloadModelFor(")
        val unload = lifecycle.substringAfter("internal fun unloadModelFor(")
        val unloadGuard = unload.indexOf("if (engine.hasActiveLifecycleLease()) {")
        val unloadCancel = unload.indexOf("cancelGeneration()")
        assertTrue(unloadGuard >= 0)
        assertTrue(unloadCancel > unloadGuard)

        val delete = lifecycle.substringAfter("internal fun deleteModelFor(")
        val deleteGuard = delete.indexOf("if (wasLoaded && engine.hasActiveLifecycleLease()) {")
        val deleteNative = delete.indexOf("engine.unloadModel()")
        assertTrue(deleteGuard >= 0)
        assertTrue(deleteNative > deleteGuard)
    }

    @Test
    fun durableConversationSaveBoundsContextInvalidationAndReleasesItsBarrier() {
        val persistence = SourceTextFixtures.sourceOf("fun runPersistConversationMutation(")
        val timeout = persistence.indexOf("withTimeout(CONVERSATION_CONTEXT_INVALIDATION_TIMEOUT_MS)")
        val invalidate = persistence.indexOf("engine.invalidateConversationContext()")
        assertTrue("invalidation must be bounded", timeout >= 0)
        assertTrue("the actual engine invalidation stays inside the timeout", invalidate > timeout)
        assertTrue(SourceTextFixtures.sourceOf("CONVERSATION_CONTEXT_INVALIDATION_TIMEOUT_MS")
            .contains("CONVERSATION_CONTEXT_INVALIDATION_TIMEOUT_MS = 2_000L"))
        // The barrier is still installed on the real mutation job, and the
        // failure branch only reports "next generation will retry" without
        // leaving the barrier non-terminal.
        assertTrue(persistence.contains("port.conversationMutationBarrier = mutation"))
        assertTrue(persistence.contains("localConversationContextNeedsInvalidation"))
    }
}
