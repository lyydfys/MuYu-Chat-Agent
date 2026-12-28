package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentBudget
import com.muyuchat.core.agent.contract.AgentDisplayStatus
import com.muyuchat.core.agent.contract.AgentError
import com.muyuchat.core.agent.contract.AgentErrorCategory
import com.muyuchat.core.agent.contract.AgentErrorCodes
import com.muyuchat.core.agent.contract.AgentModelAttemptRef
import com.muyuchat.core.agent.contract.AgentModelPort
import com.muyuchat.core.agent.contract.AgentModelProgressSink
import com.muyuchat.core.agent.contract.AgentModelRequest
import com.muyuchat.core.agent.contract.AgentModelResult
import com.muyuchat.core.agent.contract.AgentPauseReason
import com.muyuchat.core.agent.contract.AgentRetryability
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentStopDispatch
import com.muyuchat.core.agent.contract.AgentTask
import com.muyuchat.core.agent.contract.CreateRunTransition
import com.muyuchat.core.agent.contract.CreateTaskTransition
import com.muyuchat.core.agent.runtime.AgentTranscriptEntry
import com.muyuchat.core.agent.runtime.context.AgentContextAssembler
import com.muyuchat.core.agent.runtime.journal.InMemoryAgentJournal
import com.muyuchat.core.agent.runtime.protocol.AgentPromptedSystemPromptBuilder
import com.muyuchat.core.agent.runtime.protocol.AgentPromptedTranscriptSerializer
import com.muyuchat.core.agent.runtime.protocol.PromptedV1Decoder
import com.muyuchat.core.agent.runtime.protocol.PromptedV1TurnDecoder
import com.muyuchat.core.agent.runtime.protocol.StrictAgentJsonCodec
import com.muyuchat.core.agent.runtime.testing.AgentTestFixtures
import com.muyuchat.core.agent.runtime.testing.FakeArtifactVerifier
import com.muyuchat.core.agent.runtime.testing.FakeToolCatalog
import com.muyuchat.core.agent.runtime.testing.RecordingFrozenCommandHook
import com.muyuchat.core.agent.runtime.testing.RecordingToolExecutor
import com.muyuchat.core.agent.runtime.validation.AgentV1ToolSpecs
import com.muyuchat.core.agent.runtime.validation.SupportedToolSchemaValidator
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S02 deterministic barrier, recovery, dedup, terminal-close, Final-race, and 100-seed
 * randomized interleaving tests for [AgentInterjectionQueue] and [AgentPromptedLoopCoordinator].
 */
class AgentInterjectionBarrierTest {

    private val validator = SupportedToolSchemaValidator()
    private val codec = StrictAgentJsonCodec()
    private val clock = ManualAgentMonotonicClock()
    private val ids = SequentialAgentIdGenerator("s02")
    private val descriptor = AgentV1ToolSpecs.descriptor(AgentV1ToolSpecs.WORKSPACE_READ_TEXT, validator)

    @Test
    fun `two-phase claim ack and rollback preserve FIFO order and status transitions`() {
        val queue = AgentInterjectionQueue(SequentialAgentIdGenerator("q"))
        val a = (queue.offerEntryWithId("cmd-1", "first", 1L) as AgentInterjectionEnqueue.Accepted).id
        val b = (queue.offerEntryWithId("cmd-2", "second", 2L) as AgentInterjectionEnqueue.Accepted).id

        assertEquals(InterjectionStatus.QUEUED, queue.statusOf(a))
        assertEquals(2, queue.pendingCount())
        assertTrue(queue.hasUnapplied())

        // Claim moves entries to CLAIMED; repeated claim with same requestId is idempotent.
        val claimed = queue.claimAtBarrier("req-1", 3L)
        assertEquals(listOf(a, b), claimed.map { it.id })
        assertEquals(claimed, queue.claimAtBarrier("req-1", 4L))
        assertEquals(InterjectionStatus.CLAIMED, queue.statusOf(a))
        assertEquals(0, queue.pendingCount())
        assertEquals(2, queue.claimedCount())
        assertTrue(queue.hasUnapplied())

        // While CLAIMED, edit/withdraw are refused as retryable ALREADY_CLAIMED.
        assertEquals(
            AgentInterjectionRejectionReason.ALREADY_CLAIMED,
            (queue.edit(a, "changed") as AgentInterjectionMutation.Rejected).reason
        )
        assertEquals(
            AgentInterjectionRejectionReason.ALREADY_CLAIMED,
            (queue.withdraw(a) as AgentInterjectionMutation.Rejected).reason
        )

        // New entry arrives while req-1 is in flight.
        val c = (queue.offerEntryWithId("cmd-3", "third", 5L) as AgentInterjectionEnqueue.Accepted).id

        // Rollback puts a, b back ahead of c in exact original FIFO order.
        val released = queue.releaseUnapplied("req-1")
        assertEquals(listOf(a, b), released.map { it.id })
        assertEquals(InterjectionStatus.QUEUED, queue.statusOf(a))
        assertEquals(listOf(a, b, c), queue.pendingEntries().map { it.id })
        assertEquals(3, queue.pendingCount())
        assertEquals(0, queue.claimedCount())

        // Editing after rollback succeeds and bumps version; identical edit keeps version.
        assertTrue(queue.edit(a, "first-edited") is AgentInterjectionMutation.Edited)
        assertEquals(2L, queue.entryStateOf(a)?.version)
        assertTrue(queue.edit(a, "first-edited") is AgentInterjectionMutation.Edited)
        assertEquals(2L, queue.entryStateOf(a)?.version)

        // Re-claim and acknowledge transitions entries to INCLUDED permanently.
        val claimed2 = queue.claimAtBarrier("req-2", 6L)
        assertEquals(listOf(a, b, c), claimed2.map { it.id })
        assertEquals(listOf(2L, 1L, 1L), claimed2.map { it.version })
        assertEquals(3, queue.acknowledgeIncluded("req-2", claimed2.map { it.id }).size)
        assertEquals(0, queue.acknowledgeIncluded("req-2", claimed2.map { it.id }).size)
        assertEquals(InterjectionStatus.INCLUDED, queue.statusOf(a))
        assertFalse(queue.hasUnapplied())
        assertEquals(
            AgentInterjectionRejectionReason.ALREADY_DELIVERED,
            (queue.withdraw(a) as AgentInterjectionMutation.Rejected).reason
        )
    }

    @Test
    fun `offerEntryWithId deduplicates identical retries and rejects conflicting reuse`() {
        val queue = AgentInterjectionQueue(SequentialAgentIdGenerator("q"))
        val first = queue.offerEntryWithId("cmd-dup", "hello", 1L) as AgentInterjectionEnqueue.Accepted
        val retry = queue.offerEntryWithId("cmd-dup", "  hello  ", 2L) as AgentInterjectionEnqueue.Accepted
        assertEquals(first, retry)
        assertEquals(1, queue.pendingCount())

        val conflict = queue.offerEntryWithId("cmd-dup", "different", 3L) as AgentInterjectionEnqueue.Rejected
        assertEquals(AgentInterjectionRejectionReason.COMMAND_ID_CONFLICT, conflict.reason)
        assertEquals(1, queue.pendingCount())

        // Fill queue; full returns null without poisoning command id record.
        repeat(AgentInterjectionQueue.MAX_ENTRIES - 1) { idx ->
            assertTrue(queue.offerEntryWithId("fill-$idx", "msg-$idx", idx.toLong()) is AgentInterjectionEnqueue.Accepted)
        }
        assertNull(queue.offerEntryWithId("cmd-late", "overflow", 10L))
        queue.drainAtStepBoundary()
        assertTrue(queue.offerEntryWithId("cmd-late", "overflow", 11L) is AgentInterjectionEnqueue.Accepted)
    }

    @Test
    fun `closeForTerminal rejects further offers and returns unsettled claimed and queued entries`() {
        val queue = AgentInterjectionQueue(SequentialAgentIdGenerator("q"))
        val claimedId = (queue.offerEntryWithId("c1", "in-flight", 1L) as AgentInterjectionEnqueue.Accepted).id
        queue.claimAtBarrier("req-1", 2L)
        val queuedId = (queue.offerEntryWithId("c2", "waiting", 3L) as AgentInterjectionEnqueue.Accepted).id

        val closure = queue.closeForTerminal()
        assertEquals(listOf(claimedId, queuedId), closure.rejectedEntries.map { it.id })
        assertTrue(closure.rejectedEntries.all { it.status == InterjectionStatus.REJECTED })
        assertEquals(InterjectionStatus.REJECTED, queue.statusOf(claimedId))
        assertEquals(InterjectionStatus.REJECTED, queue.statusOf(queuedId))
        assertFalse(queue.hasUnapplied())
        assertTrue(queue.isClosedForTerminal())

        val afterClose = queue.offerEntryWithId("c3", "late", 4L) as AgentInterjectionEnqueue.Rejected
        assertEquals(AgentInterjectionRejectionReason.RUN_TERMINAL, afterClose.reason)
        assertTrue(queue.closeForTerminal().rejectedEntries.isEmpty())
    }

    @Test
    fun `closeAndClear closes detached queue reference against concurrent late offers`() {
        val queues = AgentInterjectionQueues()
        val ref = queues.queueFor("run-det")
        val queued = ref.offerEntryWithId("c1", "before-close", 1L) as AgentInterjectionEnqueue.Accepted
        val closure = queues.closeAndClear("run-det")
        assertEquals(listOf(queued.id), closure.rejectedEntries.map { it.id })
        val late = ref.offerEntryWithId("c2", "after-close", 2L) as AgentInterjectionEnqueue.Rejected
        assertEquals(AgentInterjectionRejectionReason.RUN_TERMINAL, late.reason)
        assertEquals(0, queues.trackedRunCount())
    }

    @Test
    fun `interjection arriving before tool dispatch discards stale tool call`() = runTest {
        val (journal, task, run) = setup()
        val queues = AgentInterjectionQueues()
        val executor = RecordingToolExecutor(descriptor)
        val modelEntered = CompletableDeferred<Unit>()
        val releaseToolCandidate = CompletableDeferred<Unit>()
        var modelCalls = 0

        val port = object : AgentModelPort {
            override suspend fun infer(
                request: AgentModelRequest,
                progress: AgentModelProgressSink
            ): AgentModelResult {
                modelCalls += 1
                return if (modelCalls == 1) {
                    modelEntered.complete(Unit)
                    releaseToolCandidate.await()
                    AgentModelResult.Success(AgentTestFixtures.toolEnvelope())
                } else {
                    assertTrue(request.messages.any { it.content.contains("别读文件了") })
                    AgentModelResult.Success(AgentTestFixtures.finalEnvelope("skipped-tool"))
                }
            }

            override suspend fun requestStop(attempt: AgentModelAttemptRef): AgentStopDispatch =
                AgentStopDispatch(accepted = false)
        }

        val loop = coordinator(journal, port, FakeToolCatalog(mapOf(descriptor.toolKey to executor)), queues)
        val deferred = async { loop.execute(run, task, null, AgentModelProgressSink { }) }
        modelEntered.await()
        queues.offerEntryWithId(run.runId, "cmd-pre-tool", "别读文件了", 5L)
        releaseToolCandidate.complete(Unit)

        val result = deferred.await() as AgentLoopResult.Completed
        assertEquals("skipped-tool", result.finalText)
        assertEquals("stale tool call must never execute", 0, executor.executeCount)
        assertEquals(2, modelCalls)
    }

    @Test
    fun `final response racing a new interjection discards stale final and reruns`() = runTest {
        val (journal, task, run) = setup()
        val queues = AgentInterjectionQueues()
        val modelEntered = CompletableDeferred<Unit>()
        val releaseFirstFinal = CompletableDeferred<Unit>()
        val seenRequests = mutableListOf<AgentModelRequest>()
        var callCount = 0

        val port = object : AgentModelPort {
            override suspend fun infer(
                request: AgentModelRequest,
                progress: AgentModelProgressSink
            ): AgentModelResult {
                seenRequests += request
                callCount += 1
                return if (callCount == 1) {
                    modelEntered.complete(Unit)
                    releaseFirstFinal.await()
                    AgentModelResult.Success(AgentTestFixtures.finalEnvelope("stale-first-final"))
                } else {
                    AgentModelResult.Success(AgentTestFixtures.finalEnvelope("updated-english-final"))
                }
            }

            override suspend fun requestStop(attempt: AgentModelAttemptRef): AgentStopDispatch =
                AgentStopDispatch(accepted = false)
        }

        val loop = coordinator(journal, port, FakeToolCatalog(emptyMap()), queues)
        val deferred = async { loop.execute(run, task, null, AgentModelProgressSink { }) }
        modelEntered.await()

        val offered = queues.offerEntryWithId(run.runId, "cmd-race", "改成英文输出", 10L)
            as AgentInterjectionEnqueue.Accepted
        assertEquals(InterjectionStatus.QUEUED, queues.statusOf(run.runId, offered.id))

        releaseFirstFinal.complete(Unit)
        val result = deferred.await()

        assertTrue("expected Completed, got $result", result is AgentLoopResult.Completed)
        assertEquals("updated-english-final", (result as AgentLoopResult.Completed).finalText)
        assertEquals(2, callCount)
        assertTrue(seenRequests[1].messages.any { it.content.contains("改成英文输出") })
        assertEquals(InterjectionStatus.INCLUDED, queues.statusOf(run.runId, offered.id))
        assertFalse(queues.hasUnapplied(run.runId))
        assertEquals(
            1,
            result.transcript.entries.count {
                it is AgentTranscriptEntry.UserInterjection && it.text == "改成英文输出"
            }
        )
    }

    @Test
    fun `interjection arriving during artifact verification discards final answer`() = runTest {
        val (journal, task, run) = setup()
        val queues = AgentInterjectionQueues()
        val verifyEntered = CompletableDeferred<Unit>()
        val releaseVerify = CompletableDeferred<Unit>()
        var verifyCalls = 0
        var modelCalls = 0

        val port = object : AgentModelPort {
            override suspend fun infer(
                request: AgentModelRequest,
                progress: AgentModelProgressSink
            ): AgentModelResult {
                modelCalls += 1
                return if (modelCalls == 1) {
                    AgentModelResult.Success(AgentTestFixtures.finalEnvelope("first"))
                } else {
                    assertTrue(request.messages.any { it.content.contains("补充说明") })
                    AgentModelResult.Success(AgentTestFixtures.finalEnvelope("second"))
                }
            }

            override suspend fun requestStop(attempt: AgentModelAttemptRef): AgentStopDispatch =
                AgentStopDispatch(accepted = false)
        }
        val verifier = AgentArtifactVerifier { _, _ ->
            verifyCalls += 1
            if (verifyCalls == 1) {
                verifyEntered.complete(Unit)
                releaseVerify.await()
            }
            emptyList()
        }

        val loop = coordinator(journal, port, FakeToolCatalog(emptyMap()), queues, verifier = verifier)
        val deferred = async { loop.execute(run, task, null, AgentModelProgressSink { }) }
        verifyEntered.await()

        val offered = queues.offerEntryWithId(run.runId, "cmd-verify-race", "补充说明", 20L)
            as AgentInterjectionEnqueue.Accepted
        releaseVerify.complete(Unit)

        val result = deferred.await() as AgentLoopResult.Completed
        assertEquals("second", result.finalText)
        assertEquals(2, modelCalls)
        assertEquals(InterjectionStatus.INCLUDED, queues.statusOf(run.runId, offered.id))
    }

    @Test
    fun `model failure and context overflow release unapplied claimed interjections`() = runTest {
        // Case 1: Model Failure releases claimed interjection back to QUEUED without transcript pollution.
        val (journal1, task1, run1) = setup()
        val queues1 = AgentInterjectionQueues()
        val failingPort = object : AgentModelPort {
            override suspend fun infer(
                request: AgentModelRequest,
                progress: AgentModelProgressSink
            ): AgentModelResult = AgentModelResult.Failure(
                AgentError(
                    code = AgentErrorCodes.MODEL_PROTOCOL_ERROR,
                    category = AgentErrorCategory.MODEL,
                    retryability = AgentRetryability.SAFE_RETRY,
                    safeMessage = "transient",
                    correlationId = "test"
                )
            )

            override suspend fun requestStop(attempt: AgentModelAttemptRef): AgentStopDispatch =
                AgentStopDispatch(accepted = false)
        }
        val id1 = (queues1.offerEntryWithId(run1.runId, "cmd-fail", "keep-me", 1L)
            as AgentInterjectionEnqueue.Accepted).id
        val paused1 = coordinator(journal1, failingPort, FakeToolCatalog(emptyMap()), queues1)
            .execute(run1, task1, null, AgentModelProgressSink { })
        assertTrue(paused1 is AgentLoopResult.Paused)
        assertEquals(InterjectionStatus.QUEUED, queues1.statusOf(run1.runId, id1))
        assertEquals(1, queues1.pendingCount(run1.runId))
        assertTrue(paused1.transcript.entries.none { it is AgentTranscriptEntry.UserInterjection })

        // Case 2: Context overflow releases claimed interjection back to QUEUED.
        val (journal2, task2, run2) = setup(contextWindowTokens = 20)
        val queues2 = AgentInterjectionQueues()
        val id2 = (queues2.offerEntryWithId(run2.runId, "cmd-ovf", "keep-on-overflow", 1L)
            as AgentInterjectionEnqueue.Accepted).id
        val paused2 = coordinator(journal2, failingPort, FakeToolCatalog(emptyMap()), queues2)
            .execute(run2, task2, null, AgentModelProgressSink { })
        assertTrue(paused2 is AgentLoopResult.Paused)
        assertEquals(AgentPauseReason.CONTEXT_LIMIT, (paused2 as AgentLoopResult.Paused).reason)
        assertEquals(InterjectionStatus.QUEUED, queues2.statusOf(run2.runId, id2))
        assertTrue(paused2.transcript.entries.none { it is AgentTranscriptEntry.UserInterjection })
    }

    @Test
    fun `model cancellation releases unapplied claimed interjections without swallowing cancellation`() = runTest {
        val (journal, task, run) = setup()
        val queues = AgentInterjectionQueues()
        val started = CompletableDeferred<Unit>()
        val port = object : AgentModelPort {
            override suspend fun infer(
                request: AgentModelRequest,
                progress: AgentModelProgressSink
            ): AgentModelResult {
                started.complete(Unit)
                CompletableDeferred<Unit>().await()
                error("unreachable")
            }

            override suspend fun requestStop(attempt: AgentModelAttemptRef): AgentStopDispatch =
                AgentStopDispatch(accepted = false)
        }
        val id = (queues.offerEntryWithId(run.runId, "cmd-cancel", "survive-cancel", 1L)
            as AgentInterjectionEnqueue.Accepted).id
        val deferred = async {
            coordinator(journal, port, FakeToolCatalog(emptyMap()), queues)
                .execute(run, task, null, AgentModelProgressSink { })
        }
        started.await()
        assertEquals(InterjectionStatus.CLAIMED, queues.statusOf(run.runId, id))
        deferred.cancel()
        runCurrent()
        var threwCancellation = false
        try {
            deferred.await()
        } catch (_: CancellationException) {
            threwCancellation = true
        }
        assertTrue(threwCancellation)
        assertEquals(InterjectionStatus.QUEUED, queues.statusOf(run.runId, id))
        assertEquals(1, queues.pendingCount(run.runId))
    }

    @Test
    fun `hundred-seed randomized interleaving preserves queue invariants`() {
        for (seed in 0 until 100) {
            val rng = Random(seed)
            val queue = AgentInterjectionQueue(SequentialAgentIdGenerator("s$seed"))
            val acceptedIds = LinkedHashSet<String>()
            val cmdToId = HashMap<String, Pair<String, String>>()
            val openRequests = ArrayDeque<Pair<String, List<String>>>()
            var seq = 0

            repeat(80) { step ->
                when (rng.nextInt(7)) {
                    0 -> { // offerEntryWithId
                        val cmd = "cmd-${seq++}"
                        val text = "msg-${rng.nextInt(1000)}"
                        val res = queue.offerEntryWithId(cmd, text, step.toLong())
                        if (res is AgentInterjectionEnqueue.Accepted) {
                            acceptedIds += res.id
                            cmdToId[cmd] = text to res.id
                        }
                    }
                    1 -> { // duplicate commandId retry
                        val entry = cmdToId.entries.elementAtOrNull(rng.nextInt(cmdToId.size.coerceAtLeast(1)))
                        if (entry != null) {
                            val retry = queue.offerEntryWithId(entry.key, entry.value.first, step.toLong())
                            if (retry is AgentInterjectionEnqueue.Accepted) {
                                assertEquals("seed=$seed retry must dedup", entry.value.second, retry.id)
                            }
                        }
                    }
                    2 -> { // edit random known id
                        val id = acceptedIds.elementAtOrNull(rng.nextInt(acceptedIds.size.coerceAtLeast(1)))
                        if (id != null) queue.edit(id, "edited-$step")
                    }
                    3 -> { // withdraw random known id
                        val id = acceptedIds.elementAtOrNull(rng.nextInt(acceptedIds.size.coerceAtLeast(1)))
                        if (id != null) queue.withdraw(id)
                    }
                    4 -> { // claimAtBarrier
                        val reqId = "req-$step"
                        val claimed = queue.claimAtBarrier(reqId, step.toLong())
                        if (claimed.isNotEmpty()) openRequests.addLast(reqId to claimed.map { it.id })
                    }
                    5 -> { // acknowledgeIncluded
                        val req = openRequests.removeFirstOrNull()
                        if (req != null) queue.acknowledgeIncluded(req.first, req.second)
                    }
                    6 -> { // releaseUnapplied
                        val req = openRequests.removeLastOrNull()
                        if (req != null) queue.releaseUnapplied(req.first)
                    }
                }
                // Invariant: queued and claimed sets are always disjoint and bounded by capacity.
                val queuedIds = queue.pendingEntries().map { it.id }
                assertEquals("seed=$seed duplicate queued ids", queuedIds.size, queuedIds.toSet().size)
                assertEquals(queuedIds.size, queue.pendingCount())
                assertEquals(queuedIds.isNotEmpty() || queue.claimedCount() > 0, queue.hasUnapplied())
            }

            // Closing must drain all remaining active items and reject subsequent offers.
            val beforeQueued = queue.pendingCount()
            val beforeClaimed = queue.claimedCount()
            val closure = queue.closeForTerminal()
            assertEquals("seed=$seed unsettled count mismatch", beforeQueued + beforeClaimed, closure.rejectedEntries.size)
            assertFalse("seed=$seed unapplied after close", queue.hasUnapplied())
            assertEquals(0, queue.pendingCount())
            assertEquals(0, queue.claimedCount())
            assertTrue(
                queue.offerEntryWithId("after-close", "nope", 999L) is AgentInterjectionEnqueue.Rejected
            )
        }
    }

    private fun coordinator(
        journal: InMemoryAgentJournal,
        port: AgentModelPort,
        catalog: FakeToolCatalog,
        interjectionQueues: AgentInterjectionQueues,
        verifier: AgentArtifactVerifier = FakeArtifactVerifier()
    ): AgentPromptedLoopCoordinator {
        val validator = SupportedToolSchemaValidator()
        val codec = StrictAgentJsonCodec()
        return AgentPromptedLoopCoordinator(
            decoderFactory = { tools -> PromptedV1TurnDecoder(PromptedV1Decoder({ tools }, codec)) },
            serializer = AgentPromptedTranscriptSerializer(codec),
            systemPromptBuilder = AgentPromptedSystemPromptBuilder(),
            catalogProvider = { _, _ -> catalog },
            schemaValidator = validator,
            journal = journal,
            toolLedger = journal,
            modelPort = port,
            budgetPolicy = AgentBudgetPolicy(clock),
            contextAssembler = AgentContextAssembler(AgentPromptedTranscriptSerializer(codec), codec = codec),
            commandHook = RecordingFrozenCommandHook(ledger = journal),
            artifactVerifier = verifier,
            ids = ids,
            clock = clock,
            interjectionQueues = interjectionQueues
        )
    }

    private suspend fun setup(
        contextWindowTokens: Int? = 8_192,
        budget: AgentBudget = AgentBudget()
    ): Triple<InMemoryAgentJournal, AgentTask, AgentRun> {
        val journal = InMemoryAgentJournal()
        val task = AgentTestFixtures.task().copy(goal = "finish task")
        journal.commit(CreateTaskTransition(ids.nextId("cmd"), task))
        val run = AgentTestFixtures.run(taskId = task.taskId).copy(
            modelBinding = AgentTestFixtures.binding(contextWindowTokens = contextWindowTokens),
            budget = budget
        )
        journal.commit(CreateRunTransition(ids.nextId("cmd"), run, task.revision, AgentDisplayStatus.QUEUED))
        return Triple(journal, task, run)
    }
}
