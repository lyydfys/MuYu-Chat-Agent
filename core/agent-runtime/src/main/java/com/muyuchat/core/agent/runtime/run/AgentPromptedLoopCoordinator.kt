package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentBudget
import com.muyuchat.core.agent.contract.AgentError
import com.muyuchat.core.agent.contract.AgentErrorCategory
import com.muyuchat.core.agent.contract.AgentErrorCodes
import com.muyuchat.core.agent.contract.AgentEvent
import com.muyuchat.core.agent.contract.AgentEventTypes
import com.muyuchat.core.agent.contract.AgentJournal
import com.muyuchat.core.agent.contract.AgentModelAttemptRef
import com.muyuchat.core.agent.contract.AgentModelProgressSink
import com.muyuchat.core.agent.contract.AgentModelRequest
import com.muyuchat.core.agent.contract.AgentModelResult
import com.muyuchat.core.agent.contract.AgentPauseReason

import com.muyuchat.core.agent.contract.AgentRetryability
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentTask
import com.muyuchat.core.agent.contract.AgentToolCatalog
import com.muyuchat.core.agent.contract.AgentToolDescriptor
import com.muyuchat.core.agent.contract.AgentToolExecutor
import com.muyuchat.core.agent.contract.AgentToolSideEffect
import com.muyuchat.core.agent.contract.AppendEventsTransition
import com.muyuchat.core.agent.runtime.AgentArgumentValidation
import com.muyuchat.core.agent.runtime.AgentTurnDecodeResult
import com.muyuchat.core.agent.runtime.AgentTurnDecoder
import com.muyuchat.core.agent.runtime.AgentControlMessage
import com.muyuchat.core.agent.runtime.AgentSystemPromptBuilder
import com.muyuchat.core.agent.runtime.AgentToolSchemaValidator
import com.muyuchat.core.agent.runtime.AgentTranscriptEntry
import com.muyuchat.core.agent.runtime.AgentTranscriptSerializer
import com.muyuchat.core.agent.runtime.StrictJsonCodec
import com.muyuchat.core.agent.runtime.context.AgentContextAssembler
import com.muyuchat.core.agent.runtime.context.AgentContextAssemblyRequest
import com.muyuchat.core.agent.runtime.context.AgentContextAssemblyResult
import com.muyuchat.core.agent.runtime.journal.AgentJournalRejectedException
import com.muyuchat.core.agent.runtime.journal.AgentToolInvocationLedger
import com.muyuchat.core.agent.runtime.journal.AgentToolInvocationRecord
import com.muyuchat.core.agent.runtime.journal.AgentToolInvocationUpdate
import com.muyuchat.core.agent.runtime.journal.AgentToolProposal
import com.muyuchat.core.agent.runtime.protocol.AgentHashes
import com.muyuchat.core.agent.runtime.protocol.AgentTurnExecution
import com.muyuchat.core.agent.runtime.protocol.toExecutionMessage
import com.muyuchat.core.agent.runtime.protocol.AgentProtocolErrorCodes
import com.muyuchat.core.agent.runtime.protocol.StrictAgentJsonCodec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.TimeoutCancellationException

/**
 * Deterministic PROMPTED_V1 step coordinator.
 *
 * One execution consumes one run from RUNNING until it needs the owner (terminal, pause, user
 * question, approval) or the caller cancels it. Tool calls are serial and it never spawns unscoped
 * work; run state transitions and the single terminal write stay with [AgentRunOwner], so there is
 * exactly one run-state writer.
 */
class AgentPromptedLoopCoordinator(
    private val decoderFactory: (Set<String>) -> AgentTurnDecoder,
    private val serializer: AgentTranscriptSerializer,
    private val systemPromptBuilder: AgentSystemPromptBuilder,
    internal val catalogProvider: AgentRunToolCatalogProvider,
    internal val schemaValidator: AgentToolSchemaValidator,
    internal val journal: AgentJournal,
    internal val toolLedger: AgentToolInvocationLedger,
    private val modelPort: com.muyuchat.core.agent.contract.AgentModelPort,
    internal val budgetPolicy: AgentBudgetPolicy,
    private val contextAssembler: AgentContextAssembler,
    internal val commandHook: AgentFrozenCommandHook,
    private val artifactVerifier: AgentArtifactVerifier,
    internal val ids: AgentIdGenerator,
    internal val clock: AgentMonotonicClock,
    /** 落库时间戳用的墙钟（默认取 [clock]；见 DEFECT_AGENT_DUAL_CLOCK）。 */
    internal val wallClockMillis: () -> Long = { clock.nowMillis() },
    internal val deviceResourceKeys: AgentDeviceResourceKeyResolver = AgentDeviceResourceKeyResolver.DEFAULT, // 参与设备资源互斥的工具键；默认空集合即不锁，由组合根显式启用
    private val attemptRegistry: AgentActiveAttemptRegistry = AgentActiveAttemptRegistry(),
    /** Bounded read-only batch dispatcher (N06); null keeps the caller's context. */
    internal val parallelDispatcher: kotlinx.coroutines.CoroutineDispatcher? = null,
    /** Interjections typed mid-run, drained at the next step boundary; shared with the owner. */
    internal val interjectionQueues: AgentInterjectionQueues = AgentInterjectionQueues.global,
    /** Optional operation knowledge; [AgentKnowledgePort.NONE] keeps prompts byte-identical. */
    private val knowledgePort: com.muyuchat.core.agent.contract.AgentKnowledgePort =
        com.muyuchat.core.agent.contract.AgentKnowledgePort.NONE,
    /** Optional user preferences; NONE keeps prompts byte-identical. */
    private val preferencePort: com.muyuchat.core.agent.contract.AgentPreferencePort =
        com.muyuchat.core.agent.contract.AgentPreferencePort.NONE,
    /** Per-step watchdog; the loop's calls live in `AgentLoopWatchdogCalls.kt`. */
    internal val stepWatchdog: AgentStepWatchdog = AgentStepWatchdog(),
    private val localClockAnswer: ((AgentTask, AgentRun) -> String?)? = null,
    /** Optional attempt-level steering preemption callback; never cancels the whole run. */
    internal val interruptActiveModelAttempt: ((String) -> Boolean)? = null,
    /** Optional attempt-scoped steering callback; preferred exclusively over the legacy callback. */
    internal val interruptActiveModelAttemptTarget: ((SteeringInterruptTarget) -> Boolean)? = null,
    /** Optional hook invoked outside locks when claimed interjections enter a successful model call. */
    internal val onInterjectionsApplied: ((runId: String, commandIds: List<String>, detail: String) -> Unit)? = null,
    /** Optional L0/L1 direct-execution hook invoked on fresh runs before any model request. */
    internal val directExecutionHook: (suspend (AgentDirectExecutionContext) -> AgentLoopResult?)? = null,
    /** Optional typed L0/L1/L2 outcome hook carrying [AgentExecutionHandoff] on escalation. */
    internal val directExecutionOutcomeHook: (suspend (AgentDirectExecutionContext) -> AgentDirectExecutionOutcome)? = null,
    /** Optional pure tool-selection seam (e.g. `AgentDynamicToolSelector`); null uses default. */
    internal val toolSelector: AgentToolSelector? = null,
    /** Optional shared dispatch guard across model loop and workflow tool gateway. */
    sharedDispatchGuard: AgentUnifiedDispatchGuard? = null,
    /** Optional 3-tier tool discloser; preferred over [toolSelector] when non-null. */
    internal val toolDiscloser: AgentToolDiscloser? = null,
    /** Optional L3 final-turn goal verifier gating `Final` and protocol fallback completion. */
    internal val finalGoalVerifier: AgentFinalGoalVerifier? = null
) : AgentRunExecutor {

    internal val codec: StrictJsonCodec = StrictAgentJsonCodec()
    internal val guiGuard: AgentLoopGuiGuard = sharedDispatchGuard?.guiGuard ?: AgentLoopGuiGuard(codec)
    internal val dispatchGuard: AgentUnifiedDispatchGuard =
        sharedDispatchGuard ?: AgentUnifiedDispatchGuard(interjectionQueues, guiGuard, codec)

    /** One audit-event writer shared with the workflow graph strategy. */
    internal val eventWriter: AgentRunEventSink = AgentRunEventWriter(journal, clock, ids, wallClockMillis)

    /** Canonical transcript v2 records for native calls/results (N05d). */
    internal val transcriptV2 =
        com.muyuchat.core.agent.runtime.protocol.AgentTranscriptV2Codec(codec)

    override suspend fun execute(
        run: AgentRun,
        task: AgentTask,
        resume: AgentLoopResume?,
        progress: AgentModelProgressSink
    ): AgentLoopResult {
        try {
            return executeInternal(run, task, resume, progress)
        } finally {
            releaseRunCatalog(catalogProvider, run)
            dispatchGuard.clear(run.runId)
            // One watchdog serves every run this coordinator executes, and a run can exit leaving
            // steps registered (pause, cancel, exception). Stale entries from a finished run then
            // make the next run look overdue before it does any work: on device that was a single
            // `tool.catalog_resolved` followed by `PAUSED / BUDGET_LIMIT` with an untouched budget.
            stepWatchdog.forgetAll()
        }
    }

    /**
     * S3a prompt-only frame: the same loop with an explicit empty tool catalog, so a frame can
     * never propose or execute a tool. The workflow gateway owns the parent catalog's lifecycle.
     */
    suspend fun executePromptOnlyFrame(
        run: AgentRun,
        task: AgentTask,
        resume: AgentLoopResume?,
        progress: AgentModelProgressSink
    ): AgentLoopResult = executeInternal(
        run = run,
        task = task,
        resume = resume,
        progress = progress,
        catalogOverride = PromptOnlyFrameCatalog
    )

    internal suspend fun executeInternal(
        run: AgentRun,
        task: AgentTask,
        resume: AgentLoopResume?,
        progress: AgentModelProgressSink,
        catalogOverride: AgentToolCatalog? = null
    ): AgentLoopResult {
        // Resolve the run-scoped catalog exactly once, before any resume/decoder work, so every
        // model turn and tool resolution in this execution sees the same immutable snapshot.
        var catalog = if (catalogOverride != null) {
            catalogOverride
        } else {
            try {
                catalogProvider.catalogFor(run, task)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                return catalogUnavailableResult(run, failure)
            }
        }
        // N04: the catalog identity is durable for the run. A resumed execution may only continue
        // with the same hash. When the current surface drifted, the provider may reconstruct the
        // exact recorded surface; otherwise the run fails closed instead of silently changing which
        // tools/approvals it can reach. The first execution records the hash before any model work.
        // A prompt-only frame is deliberately outside the parent's catalog identity: it does not
        // read, record or restore the parent's run-scoped tool surface.
        var currentRun = run
        if (catalogOverride == null) {
            var catalogHash = AgentToolCatalogHashing.hash(catalog)
            val recordedCatalog = readRecordedCatalogHash(run.runId)
            if (recordedCatalog is CatalogIdentity.Recorded && recordedCatalog.hash != catalogHash) {
                val restored = if (recordedCatalog.tools.isEmpty()) {
                    null
                } else {
                    try {
                        catalogProvider.catalogForRecorded(
                            run = run,
                            task = task,
                            recorded = AgentRecordedCatalog(recordedCatalog.hash, recordedCatalog.tools)
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Throwable) {
                        null
                    }
                }
                if (restored == null) {
                    return catalogDriftResult(run, recordedCatalog, catalogHash)
                }
                catalog = restored
                catalogHash = AgentToolCatalogHashing.hash(restored)
                if (catalogHash != recordedCatalog.hash) {
                    return catalogDriftResult(run, recordedCatalog, catalogHash)
                }
                currentRun = appendEvent(
                    currentRun,
                    AgentEventTypes.TOOL_CATALOG_RESTORED,
                    catalogEventSummary(catalogHash, catalog)
                )
            }
            if (recordedCatalog is CatalogIdentity.Unreadable) {
                return catalogDriftResult(run, recordedCatalog, catalogHash)
            }
            if (recordedCatalog is CatalogIdentity.Absent) {
                currentRun = appendEvent(
                    currentRun,
                    AgentEventTypes.TOOL_CATALOG_RESOLVED,
                    catalogEventSummary(catalogHash, catalog)
                )
            }
        }
        val seed = resolveDirectOrResumeSeed(currentRun, task, catalog, run.spentBudget, resume, progress, catalogOverride)
        if (seed is DirectOrResumeSeed.Terminal) return seed.result
        val active = seed as DirectOrResumeSeed.Continue
        currentRun = active.run
        val handoffSummaryBlock = active.handoff?.formatVerifiedSummaryForModel()
        val decoder = decoderFactory(catalog.snapshot().map { it.toolKey }.toSet())
        val entries = active.entries
        var modelRetries = 0
        var stepIndex = active.stepIndex
        var repairs = active.repairs
        var spent = active.spent
        resume?.let { resumeState ->
            resumeState.userAnswer?.let { answer ->
                entries += AgentTranscriptEntry.UserAnswer(
                    questionId = requireNotNull(resumeState.questionId) { "user answer needs questionId" },
                    text = answer
                )
            }
            val decision = resumeState.toolDecision
            if (decision != null) {
                when (decision) {
                    is AgentResumeToolDecision.Authorized -> {
                        when (
                            val resumed = executeAuthorizedApprovalResume(
                                decision = decision,
                                catalog = catalog,
                                initialRun = currentRun,
                                task = task,
                                entries = entries,
                                stepIndex = stepIndex,
                                repairs = repairs,
                                initialSpent = spent
                            )
                        ) {
                            is ApprovalResumeOutcome.Continue -> {
                                currentRun = resumed.run
                                spent = resumed.spent
                                stepIndex = resumed.nextStepIndex
                            }
                            is ApprovalResumeOutcome.Terminal -> return resumed.result
                        }
                    }
                    is AgentResumeToolDecision.NotExecuted -> {
                        currentRun = appendEvent(
                            currentRun,
                            AgentEventTypes.TOOL_APPROVAL_RESOLVED,
                            AgentToolLifecycle.notExecutedSummary(
                                codec,
                                decision.toolKey,
                                decision.status,
                                decision.errorCode
                            ),
                            decision.invocationId
                        )
                        currentRun = appendEvent(
                            currentRun,
                            AgentEventTypes.TOOL_RESULT,
                            AgentToolLifecycle.notExecutedSummary(
                                codec,
                                decision.toolKey,
                                decision.status,
                                decision.errorCode
                            ),
                            decision.invocationId
                        )
                        entries += AgentTranscriptEntry.ToolResult(
                            invocationId = decision.invocationId,
                            callHash = decision.callHash,
                            toolKey = decision.toolKey,
                            result = toolObservation(
                                status = decision.status,
                                summary = decision.safeMessage,
                                errorCode = decision.errorCode
                            )
                        )
                    }
                }
                stepIndex += 1
            }
        }

        val activeSince = clock.nowMillis()
        val interjections = LoopInterjectionTracker(interjectionQueues, currentRun.runId)
        // Checkpoint (e): surface post-approval-resume steering immediately on re-entry.
        var stepBarrierPrefix = if (resume?.toolDecision != null) "post-approval-resume" else "step"
        try {
            modelLoop@ while (true) {
                watchdogBeginStep(currentRun, entries, stepIndex, repairs, spent)?.let {
                    interjections.releaseUnapplied(entries)
                    return it
                }
                budgetPolicy.checkRunActiveTime(activeSince, currentRun.budget)
                    .exceededOrNull()?.let { exceeded ->
                        interjections.releaseUnapplied(entries)
                        return pause(currentRun, entries, stepIndex, repairs, spent, exceeded)
                    }
                budgetPolicy.checkNextModelAttempt(spent, currentRun.budget)
                    .exceededOrNull()?.let { exceeded ->
                        interjections.releaseUnapplied(entries)
                        return pause(currentRun, entries, stepIndex, repairs, spent, exceeded)
                    }
                budgetPolicy.checkGeneratedTokens(spent, currentRun.budget)
                    .exceededOrNull()?.let { exceeded ->
                        interjections.releaseUnapplied(entries)
                        return pause(currentRun, entries, stepIndex, repairs, spent, exceeded)
                    }
                // Step boundary (a) / post-approval-resume (e): claim queued interjections.
                val claimedAtBarrier = interjections.claimAtBarrier(entries, clock.nowMillis(), stepBarrierPrefix)
                stepBarrierPrefix = "step"
                if (resume == null && catalogOverride == null && entries.isEmpty() && stepIndex == 0) {
                    localClockAnswer?.invoke(task, currentRun)?.let { answer ->
                        if (!interjections.claimAtBarrier(entries, clock.nowMillis(), "pre-final")) {
                            return completed(currentRun, spent, transcript(entries, stepIndex, repairs),
                                answer, emptyList())
                        }
                    }
                }
                // Operation knowledge is resolved once per step from the run's own goal, so a
                // retry inside the step cannot see a different fragment than the first attempt.
                val operationKnowledge = knowledgePort.relevantKnowledgeSafely(task.goal)
                val userPreferences = preferencePort.preferenceTextSafely()
                val stepPrompt = resolveStepPromptAndTools(
                    binding = currentRun.modelBinding,
                    goal = task.goal,
                    entries = entries,
                    catalog = catalog.snapshot(),
                    repairs = repairs,
                    interjectionClaimed = claimedAtBarrier || entries.any { it is AgentTranscriptEntry.UserInterjection },
                    toolDiscloser = toolDiscloser,
                    toolSelector = toolSelector,
                    buildStaticPrompt = { tools ->
                        systemPromptBuilder.build(
                            tools, currentRun.policy.policyVersion, budgetSummaryJson(currentRun.budget),
                            currentRun.modelBinding.protocolMode, operationKnowledge, userPreferences
                        )
                    },
                    budgetPressure = budgetPressureOf(spent, currentRun, stepIndex),
                    handoffSummaryBlock = handoffSummaryBlock
                )
                val stepTools = stepPrompt.tools
                val systemPrompt = stepPrompt.systemPrompt
                val assembly = contextAssembler.assemble(
                    AgentContextAssemblyRequest(
                        systemPrompt = systemPrompt,
                        userGoal = task.goal,
                        // Context passes: dedupe repeat observations, then compact large ones.
                        entries = entries.applyContextPasses(),
                        contextWindowTokens = currentRun.modelBinding.contextWindowTokens,
                        reservedOutputTokens = currentRun.budget.textOutputTokens,
                        toolResultToModelBytes = currentRun.budget.toolResultToModelBytes,
                        protocolMode = currentRun.modelBinding.protocolMode,
                        modelId = currentRun.modelBinding.modelId,
                        tokenizerId = "${currentRun.modelBinding.runtime}:${currentRun.modelBinding.assetFingerprint}",
                        scope = currentRun.runId,
                        generation = currentRun.epoch.toString()
                    )
                )
                when (assembly) {
                    is AgentContextAssemblyResult.Overflow -> {
                        interjections.releaseUnapplied(entries)
                        return AgentLoopResult.Paused(
                            run = currentRun.copy(spentBudget = spent),
                            transcript = transcript(entries, stepIndex, repairs),
                            reason = AgentPauseReason.CONTEXT_LIMIT,
                            error = assembly.error
                        )
                    }
                    is AgentContextAssemblyResult.InvalidHistory -> {
                        interjections.releaseUnapplied(entries)
                        return AgentLoopResult.Failed(
                            run = currentRun.copy(spentBudget = spent),
                            transcript = transcript(entries, stepIndex, repairs),
                            error = assembly.error
                        )
                    }
                    is AgentContextAssemblyResult.Ready -> Unit
                }
                val ready = assembly
                val maxOutputTokens = budgetPolicy.maxOutputTokens(spent, currentRun.budget)
                if (maxOutputTokens <= 0) {
                    interjections.releaseUnapplied(entries)
                    val exceeded = budgetPolicy.checkGeneratedTokens(
                        spent,
                        currentRun.budget,
                        additionalTokens = 1
                    ) as AgentBudgetDecision.Exceeded
                    return pause(currentRun, entries, stepIndex, repairs, spent, exceeded)
                }
                // Checkpoint (a.2): re-check right before model attempt starts so late arrivals steer first.
                if (interjections.claimAtBarrier(entries, clock.nowMillis(), "pre-model")) {
                    stepIndex += 1
                    continue@modelLoop
                }
                val attemptOrdinal = spent.modelAttempts + 1
                val attemptId = ids.nextId("attempt")
                val preAttemptArrival = interjectionQueues.arrivalGeneration(currentRun.runId)
                val identity = AgentAttemptIdentity(
                    runId = currentRun.runId,
                    epoch = currentRun.epoch,
                    stepIndex = stepIndex,
                    attemptOrdinal = attemptOrdinal,
                    attemptId = attemptId
                )
                attemptRegistry.start(identity)
                currentRun = appendEvent(
                    currentRun,
                    AgentEventTypes.MODEL_ATTEMPT_STARTED,
                    "attemptOrdinal=$attemptOrdinal step=$stepIndex"
                )
                val request = AgentModelRequest(
                    attempt = AgentModelAttemptRef(
                        attemptId = attemptId,
                        runId = currentRun.runId,
                        stepIndex = stepIndex,
                        ordinal = attemptOrdinal
                    ),
                    binding = currentRun.modelBinding,
                    systemPrompt = ready.context.systemPrompt,
                    messages = ready.serialization.messages,
                    maxOutputTokens = maxOutputTokens,
                    samplingJson = currentRun.modelBinding.samplingJson,
                    // The frozen run catalog, not a live extension map: a native adapter declares
                    // exactly the tools this run resolved (N05c).
                    tools = stepTools
                )
                val modelStartedAt = clock.nowMillis()
                // Bound the call itself, not only the elapsed time afterwards.
                //
                // `budgetPolicy.chargeModelAttempt` + `checkModelWallTime` below can only run once
                // `infer` returns. A provider that never answers (a socket that stops responding,
                // a suspended DNS lookup) therefore never reaches them: the run stays RUNNING on a
                // `model.attempt_started` event that has no successor, and every later turn queues
                // behind the single owner slot. That is the exact wedge a user described as
                // "打开 QQ 永远是失败的" — observed on device as seq stopping at
                // `model.attempt_started` with no follow-up event.
                val modelTimeoutMillis = currentRun.budget.modelWallTimeMillis
                val modelResult = try {
                    withTimeout(modelTimeoutMillis) { modelPort.infer(request, progress) }
                } catch (timeout: TimeoutCancellationException) {
                    interjections.releaseUnapplied(entries)
                    return modelTimeoutPause(currentRun, entries, stepIndex, repairs, spent, modelTimeoutMillis)
                } catch (cancelled: CancellationException) {
                    if (isSteeringAttemptCancellation(currentRun.runId, attemptId)) {
                        AgentModelResult.Cancelled(error = null)
                    } else {
                        throw cancelled
                    }
                } finally {
                    attemptRegistry.clear(currentRun.runId)
                }
                spent = budgetPolicy.chargeModelAttempt(
                    spent,
                    modelStartedAt,
                    generatedTokens = outputTokensOf(modelResult)
                )
                currentRun = currentRun.copy(spentBudget = spent)
                budgetPolicy.checkModelWallTime(modelStartedAt, currentRun.budget)
                    .exceededOrNull()?.let { exceeded ->
                        interjections.releaseUnapplied(entries)
                        return pause(currentRun, entries, stepIndex, repairs, spent, exceeded)
                    }
                budgetPolicy.checkGeneratedTokens(spent, currentRun.budget)
                    .exceededOrNull()?.let { exceeded ->
                        interjections.releaseUnapplied(entries)
                        return pause(currentRun, entries, stepIndex, repairs, spent, exceeded)
                    }
                currentRun = appendEvent(
                    currentRun,
                    AgentEventTypes.MODEL_ATTEMPT_SETTLED,
                    "terminal=${terminalLabel(modelResult)}"
                )
                when (modelResult) {
                    is AgentModelResult.Cancelled -> {
                        if (shouldRecoverSteeringCancel(currentRun.runId, attemptId, preAttemptArrival, modelResult)) {
                            stepIndex = replanAfterSteeringInterrupt(interjections, entries, clock.nowMillis(), stepIndex)
                            continue@modelLoop
                        }
                        interjections.releaseUnapplied(entries)
                        return AgentLoopResult.Cancelled(
                            run = currentRun.copy(spentBudget = spent),
                            transcript = transcript(entries, stepIndex, repairs),
                            error = modelResult.error
                        )
                    }
                    is AgentModelResult.Failure -> {
                        interjections.releaseUnapplied(entries)
                        val error = modelResult.error
                        // A terminal-unverified provider failure is safe to retry within the frozen
                        // budget: the model produced no durable turn, so no tool/result pairing can
                        // be duplicated. Two bounded retries absorb transient cloud resets.
                        if (error.code == AgentErrorCodes.MODEL_TERMINAL_UNVERIFIED &&
                            error.retryability == AgentRetryability.SAFE_RETRY &&
                            modelRetries < MAX_SAFE_MODEL_RETRIES &&
                            spent.modelAttempts < currentRun.budget.modelAttempts
                        ) {
                            modelRetries += 1
                            continue@modelLoop
                        }
                        return mapModelFailureResult(currentRun, entries, stepIndex, repairs, spent, error)
                    }
                    is AgentModelResult.Success -> {
                        interjections.acknowledgeAndNotify(onInterjectionsApplied)
                        // Post-model barrier (b): discard stale candidate if new steering arrived.
                        if (interjections.claimAtBarrier(entries, clock.nowMillis(), "post-model")) {
                            stepIndex += 1
                            continue@modelLoop
                        }
                        val decodedTurn: AgentTurnDecodeResult = modelResult.turn
                            ?.let { turn -> AgentTurnDecodeResult.Accepted(turn) }
                            ?: decoder.decode(modelResult.visibleText)
                        // N06: a native turn may carry a small batch of read-only calls. Only the
                        // executor invocations overlap (鈮?); proposal, events and transcript pairing
                        // stay serial in input ordinal order. Anything else (write call, oversized
                        // batch, missing call id, prompted binding) falls through to the existing
                        // bounded protocol-repair path instead of silently dropping calls.
                        val batchTurn = (decodedTurn as? AgentTurnDecodeResult.Accepted)
                            ?.turn
                            ?.takeIf {
                                it.finish == com.muyuchat.core.agent.contract.AgentTurnFinish.TOOL_CALL &&
                                    it.calls.size > 1
                            }
                        if (batchTurn != null &&
                            batchTurn.protocol == com.muyuchat.core.agent.contract.AgentTurnProtocol.NATIVE &&
                            currentRun.modelBinding.protocolMode ==
                            com.muyuchat.core.agent.contract.AgentProtocolMode.NATIVE &&
                            batchProblem(batchTurn, catalog) == null
                        ) {
                            when (
                                val dispatch = runBatchTurnWithBarrier(
                                    batchTurn, currentRun, task, stepIndex, repairs,
                                    catalog, spent, entries, interjections
                                )
                            ) {
                                is BatchTurnDispatchOutcome.ReenterLoop -> {
                                    currentRun = dispatch.run
                                    spent = dispatch.spent
                                    stepIndex = dispatch.nextStepIndex
                                    continue
                                }
                                is BatchTurnDispatchOutcome.Stop -> return dispatch.result
                            }
                        }
                        var executable: AgentTurnExecution.Executable? = null
                        val failure = when (decodedTurn) {
                            is AgentTurnDecodeResult.Rejected -> decodedTurn
                            is AgentTurnDecodeResult.Accepted ->
                                if (decodedTurn.turn.protocol ==
                                    com.muyuchat.core.agent.contract.AgentTurnProtocol.NATIVE &&
                                    currentRun.modelBinding.protocolMode !=
                                    com.muyuchat.core.agent.contract.AgentProtocolMode.NATIVE
                                ) {
                                    AgentTurnDecodeResult.Rejected(
                                        errorCode = AgentProtocolErrorCodes.TURN_NOT_EXECUTABLE,
                                        safeMessage = "A native turn arrived on a prompted binding.",
                                        repairHintJson = ""
                                    )
                                } else {
                                    when (val execution = decodedTurn.turn.toExecutionMessage()) {
                                        is AgentTurnExecution.Unsupported ->
                                            AgentTurnDecodeResult.Rejected(
                                                errorCode = execution.errorCode,
                                                safeMessage = execution.safeMessage,
                                                repairHintJson = ""
                                            )
                                        is AgentTurnExecution.Executable -> {
                                            executable = execution
                                            null
                                        }
                                    }
                                }
                        }
                        if (failure != null) {
                            entries += AgentTranscriptEntry.ProtocolError(
                                errorCode = failure.errorCode,
                                schemaHintJson = failure.repairHintJson
                            )
                            currentRun = appendEvent(
                                currentRun,
                                AgentEventTypes.PROTOCOL_ERROR,
                                failure.errorCode
                            )
                            if (repairs >= currentRun.budget.protocolRepairs) {
                                if (interjections.claimAtBarrier(entries, clock.nowMillis(), "pre-final")) {
                                    stepIndex += 1
                                    continue@modelLoop
                                }
                                guardedProtocolFallbackCompletion(
                                    currentRun.copy(spentBudget = spent), task, entries,
                                    transcript(entries, stepIndex, repairs), modelResult.visibleText,
                                    active.handoff, interjections
                                )?.let { return it }
                                return AgentLoopResult.Paused(
                                    run = currentRun.copy(spentBudget = spent),
                                    transcript = transcript(entries, stepIndex, repairs),
                                    reason = AgentPauseReason.MODEL_PROTOCOL_ERROR,
                                    error = protocolError(failure.safeMessage)
                                )
                            }
                            repairs += 1
                            spent = budgetPolicy.chargeProtocolRepair(spent)
                            stepIndex += 1
                            continue
                        }
                        when (val message = requireNotNull(executable).message) {
                            is AgentControlMessage.ToolCall -> {
                                // Pre-tool barrier (c): do not dispatch stale action after new steering.
                                if (interjections.claimAtBarrier(entries, clock.nowMillis(), "pre-tool")) {
                                    stepIndex += 1
                                    continue@modelLoop
                                }
                                val nativeTurn = modelResult.turn
                                val nativeCall = nativeTurn?.calls?.singleOrNull()
                                val rawEnvelope = if (nativeCall != null) {
                                    nativeCallEnvelope(nativeCall)
                                } else {
                                    modelResult.visibleText
                                }
                                entries += AgentTranscriptEntry.AssistantEnvelope(
                                    rawEnvelope = rawEnvelope,
                                    providerCallId = nativeCall?.callId
                                )
                                val callHash = AgentHashes.sha256HexUtf8(rawEnvelope)
                                val resultsStart = entries.size
                                val toolOutcome = handleToolCall(
                                    message = message,
                                    rawEnvelope = rawEnvelope,
                                    callHash = callHash,
                                    run = currentRun,
                                    task = task,
                                    stepIndex = stepIndex,
                                    catalog = catalog,
                                    spent = spent,
                                    entries = entries,
                                    progress = progress,
                                    providerCallId = nativeCall?.callId
                                )
                                // Pair this provider call with its own tool result so a native
                                // serializer can emit `function_call_output` with the same id, and
                                // record the result as a v2 output record. (A call that parks for
                                // approval pairs on the resume path.)
                                nativeCall?.callId?.let { callId ->
                                    pairNativeResults(entries, resultsStart, callId)
                                }
                                when (toolOutcome) {
                                    is AgentToolHandling.Continue -> {
                                        spent = toolOutcome.spent
                                        currentRun = toolOutcome.run.copy(spentBudget = spent)
                                        stepIndex += 1
                                    }
                                    is AgentToolHandling.Pause -> return AgentLoopResult.Paused(
                                        run = toolOutcome.run.copy(spentBudget = toolOutcome.spent),
                                        transcript = transcript(entries, stepIndex, repairs),
                                        reason = toolOutcome.reason,
                                        error = toolOutcome.error
                                    )
                                    is AgentToolHandling.NeedsReview -> return AgentLoopResult.NeedsReview(
                                        run = toolOutcome.run.copy(spentBudget = toolOutcome.spent),
                                        transcript = transcript(entries, stepIndex, repairs),
                                        error = toolOutcome.error
                                    )
                                    is AgentToolHandling.WaitApproval -> return AgentLoopResult.WaitingApproval(
                                        run = toolOutcome.run.copy(spentBudget = spent),
                                        transcript = transcript(entries, stepIndex, repairs),
                                        invocationId = toolOutcome.invocationId,
                                        callHash = callHash,
                                        approval = toolOutcome.approval
                                    )
                                }
                            }
                            is AgentControlMessage.AskUser -> {
                                if (interjections.claimAtBarrier(entries, clock.nowMillis(), "pre-ask")) {
                                    stepIndex += 1
                                    continue@modelLoop
                                }
                                entries += AgentTranscriptEntry.AssistantEnvelope(modelResult.visibleText)
                                currentRun = appendEvent(
                                    currentRun,
                                    AgentEventTypes.QUESTION_ASKED,
                                    "questionChars=${message.question.length}"
                                )
                                stepIndex += 1
                                return AgentLoopResult.WaitingUser(
                                    run = currentRun.copy(spentBudget = spent),
                                    transcript = transcript(entries, stepIndex, repairs),
                                    questionText = message.question,
                                    options = message.options
                                )
                            }
                            is AgentControlMessage.Final -> {
                                when (
                                    val finalOutcome = evaluateFinalTurn(
                                        message, modelResult.visibleText, currentRun, task,
                                        entries, stepIndex, repairs, spent, artifactVerifier, interjections,
                                        active.handoff
                                    )
                                ) {
                                    is FinalTurnOutcome.Completed -> return finalOutcome.result
                                    is FinalTurnOutcome.ReenterLoop -> {
                                        currentRun = finalOutcome.run
                                        stepIndex = finalOutcome.nextStepIndex
                                        continue@modelLoop
                                    }
                                    is FinalTurnOutcome.Repair -> {
                                        currentRun = finalOutcome.run
                                        stepIndex = finalOutcome.nextStepIndex
                                        repairs = finalOutcome.nextRepairs
                                        spent = finalOutcome.nextSpent
                                        continue@modelLoop
                                    }
                                    is FinalTurnOutcome.Stop -> return finalOutcome.result
                                }
                            }
                        }
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            interjections.releaseUnapplied(entries)
            attemptRegistry.clear(currentRun.runId)
            throw cancelled
        } catch (lost: AgentJournalRejectedException) {
            interjections.releaseUnapplied(entries)
            val latest = journal.readRun(currentRun.runId)?.run
            val runNow = (latest ?: currentRun).copy(spentBudget = spent)
            return if (runNow.state == com.muyuchat.core.agent.contract.AgentRunState.STOPPING ||
                runNow.state == com.muyuchat.core.agent.contract.AgentRunState.PAUSING
            ) {
                AgentLoopResult.Cancelled(
                    run = runNow,
                    transcript = transcript(entries, stepIndex, repairs),
                    error = null
                )
            } else {
                AgentLoopResult.Failed(
                    run = runNow,
                    transcript = transcript(entries, stepIndex, repairs),
                    error = internalError("The loop lost its journal revision: ${lost.message}")
                )
            }
        }
    }

    /** Best-effort attempt-level steering trigger using the coordinator's active attempt. */
    fun notifySteeringInterjection(run: AgentRun): Boolean =
        dispatchSteeringInterruptIfActive(
            run = run,
            attemptRegistry = attemptRegistry,
            interruptCallback = interruptActiveModelAttempt,
            interruptTargetCallback = interruptActiveModelAttemptTarget,
            taskId = run.taskId
        )

    companion object {
        private const val MAX_SAFE_MODEL_RETRIES: Int = 2

        internal const val CORRELATION_ID = "agent-prompted-loop"

        /** N06: bounded native batch; only the executor calls overlap (≤3), settlement is ordinal. */
        internal const val MAX_BATCH_CALLS = 4

        /** Bounded scan for the run's recorded catalog identity (written at its first step). */
        internal const val CATALOG_EVENT_SCAN_LIMIT = 200
    }
}
