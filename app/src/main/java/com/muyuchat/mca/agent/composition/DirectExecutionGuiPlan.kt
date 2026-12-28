package com.muyuchat.mca.agent.composition

import com.muyuchat.core.agent.contract.AgentError
import com.muyuchat.core.agent.contract.AgentErrorCategory
import com.muyuchat.core.agent.contract.AgentErrorCodes
import com.muyuchat.core.agent.contract.AgentEventTypes
import com.muyuchat.core.agent.contract.AgentPauseReason
import com.muyuchat.core.agent.contract.AgentRetryability
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentSpentBudget
import com.muyuchat.core.agent.contract.AgentToolResultStatus
import com.muyuchat.core.agent.contract.AgentToolSideEffect
import com.muyuchat.core.agent.contract.ToolInvocationStatus
import com.muyuchat.core.agent.runtime.AgentTranscriptEntry
import com.muyuchat.core.agent.runtime.run.AgentDirectExecutionContext
import com.muyuchat.core.agent.runtime.run.AgentDirectExecutionOutcome
import com.muyuchat.core.agent.runtime.run.AgentExecutionHandoff
import com.muyuchat.core.agent.runtime.run.AgentInvocationProposalRequest
import com.muyuchat.core.agent.runtime.run.AgentLoopResult
import com.muyuchat.core.agent.runtime.run.AgentLoopTranscript
import com.muyuchat.core.agent.runtime.run.AgentTaskVerificationStatus
import com.muyuchat.core.agent.runtime.run.AgentToolExecutionPipeline
import com.muyuchat.core.agent.runtime.run.AgentToolInvocationPipeline
import com.muyuchat.core.agent.runtime.run.AuthorizedToolCommand
import com.muyuchat.core.agent.runtime.run.GuiControlDirective
import com.muyuchat.core.agent.runtime.run.UnifiedDispatchBlockReason
import com.muyuchat.core.agent.runtime.run.UnifiedPreDispatchDecision
import com.muyuchat.core.agent.runtime.run.UnifiedPreDispatchRequest
import com.muyuchat.mca.agent.gui.AgentCompactObservationFormatter
import com.muyuchat.mca.agent.gui.AgentGuiPathCache
import com.muyuchat.mca.agent.gui.AgentL2GuiEngine
import com.muyuchat.mca.agent.gui.AgentL2GuiPlanner
import com.muyuchat.mca.agent.gui.GuiExecutionResult
import com.muyuchat.mca.agent.gui.GuiObservationSnapshot
import com.muyuchat.mca.agent.gui.GuiReplanRequest
import com.muyuchat.mca.agent.gui.GuiStepDispatcher
import com.muyuchat.mca.agent.gui.GuiStepRequest
import com.muyuchat.mca.agent.gui.GuiStepResponse
import com.muyuchat.mca.agent.gui.GuiTaskPlan
import com.muyuchat.mca.agent.live.AgentLiveController
import com.muyuchat.mca.agent.live.SurfaceMismatchPrompt
import com.muyuchat.mca.agent.tools.GuiActionOutcome
import com.muyuchat.mca.agent.tools.GuiOutcomeMeta
import com.muyuchat.mca.agent.tools.RecoveryDirective
import org.json.JSONObject

/**
 * L2 fast GUI execution and bounded partial-replanning path running inside the single
 * `AgentRunOwner` with unified dispatch guarding, event-driven waits, and exact L3 handoff.
 */
internal object DirectExecutionGuiPlan {

    suspend fun run(
        ctx: AgentDirectExecutionContext,
        initialRun: AgentRun,
        initialSpent: AgentSpentBudget,
        plan: GuiTaskPlan,
        pathCache: AgentGuiPathCache,
        screenSnapshotProvider: ((String) -> GuiObservationSnapshot?)?,
        preferVirtualScreen: Boolean = false,
        explicitSurface: String? = null,
        pageChangeWaiter: (suspend (afterPackage: String, afterWindowId: Int, timeoutMillis: Long) -> Boolean)? = null,
        guiPlanGenerator: GuiPlanGenerator? = null,
        chatId: String? = null
    ): AgentDirectExecutionOutcome {
        var currentRun: AgentRun = initialRun
        var currentSpent: AgentSpentBudget = initialSpent
        var terminalResult: AgentLoopResult? = null
        val l2Entries = ArrayList<AgentTranscriptEntry>()
        val sideEffectEvidence = ArrayList<String>()
        var nextStepIdx = 0
        val pipeline = AgentToolInvocationPipeline(
            catalog = ctx.catalog,
            schemaValidator = ctx.schemaValidator,
            toolLedger = ctx.toolLedger,
            commandHook = ctx.commandHook,
            budgetPolicy = ctx.budgetPolicy,
            ids = ctx.ids,
            clock = ctx.clock,
            wallClockMillis = ctx.wallClockMillis
        )

        val dispatcher = GuiStepDispatcher { req: GuiStepRequest ->
            val callHash = "direct-l2:${plan.skillId}:${req.subGoalId}:${req.stepIndex}:${req.argumentsJson.hashCode()}"
            val prepared = pipeline.prepare(
                AgentInvocationProposalRequest(
                    run = currentRun,
                    task = ctx.task,
                    toolName = req.toolKey,
                    argumentsJson = req.argumentsJson,
                    callHash = callHash,
                    stepIndex = req.stepIndex,
                    spent = currentSpent
                )
            ) { runNow, proposal, descriptor, normalizedArgumentsJson ->
                ctx.emitEvent(
                    runNow,
                    AgentEventTypes.TOOL_PROPOSED,
                    JSONObject()
                        .put("tool", descriptor.toolKey)
                        .put("sideEffect", descriptor.sideEffect.name)
                        .put("arguments", normalizedArgumentsJson)
                        .toString(),
                    proposal.invocationId
                )
            }
            when (prepared) {
                is AgentToolInvocationPipeline.Preparation.Waiting -> {
                    currentRun = prepared.run.copy(spentBudget = currentSpent)
                    terminalResult = AgentLoopResult.WaitingApproval(
                        run = currentRun,
                        transcript = AgentLoopTranscript(
                            entries = l2Entries.toList(),
                            nextStepIndex = req.stepIndex + 1,
                            repairsUsed = currentSpent.protocolRepairs
                        ),
                        invocationId = prepared.invocationId,
                        callHash = callHash,
                        approval = prepared.approval
                    )
                    GuiStepResponse.NeedsUser("WAITING_APPROVAL", "等待用户审批后继续。")
                }
                is AgentToolInvocationPipeline.Preparation.BudgetExceeded -> {
                    currentRun = currentRun.copy(spentBudget = currentSpent)
                    terminalResult = AgentLoopResult.Paused(
                        run = currentRun,
                        transcript = AgentLoopTranscript(
                            entries = l2Entries.toList(),
                            nextStepIndex = req.stepIndex,
                            repairsUsed = currentSpent.protocolRepairs
                        ),
                        reason = prepared.decision.pauseReason,
                        error = prepared.decision.error
                    )
                    GuiStepResponse.Failure(prepared.decision.error.code, prepared.decision.error.safeMessage)
                }
                is AgentToolInvocationPipeline.Preparation.Unbound -> {
                    currentRun = prepared.run.copy(spentBudget = currentSpent)
                    GuiStepResponse.Failure(AgentErrorCodes.INTERNAL_INVARIANT, "工具审批未能绑定到冻结命令。")
                }
                is AgentToolInvocationPipeline.Preparation.Rejected -> {
                    val runAfter = (prepared.runAfterProposal ?: currentRun).copy(spentBudget = currentSpent)
                    currentRun = runAfter
                    ctx.toolLedger.markTerminal(
                        invocationId = prepared.invocationId,
                        status = if (prepared.status == AgentToolResultStatus.DENIED) {
                            ToolInvocationStatus.DENIED
                        } else {
                            ToolInvocationStatus.NOT_EXECUTED
                        },
                        possibleSideEffects = prepared.possibleSideEffects,
                        resultRef = null,
                        atMillis = ctx.wallClockMillis()
                    )
                    currentRun = ctx.emitEvent(
                        currentRun,
                        AgentEventTypes.TOOL_RESULT,
                        JSONObject()
                            .put("tool", prepared.toolKey)
                            .put("status", prepared.status.name)
                            .put("errorCode", prepared.errorCode)
                            .put("summary", prepared.safeMessage.take(240))
                            .toString(),
                        prepared.invocationId
                    ).copy(spentBudget = currentSpent)
                    if (prepared.runAfterProposal != null) {
                        l2Entries += DirectExecutionVerification.pairedEntry(
                            ctx = ctx,
                            invocationId = prepared.invocationId,
                            callHash = callHash,
                            toolKey = prepared.toolKey,
                            argumentsJson = req.argumentsJson,
                            status = prepared.status.name,
                            summary = prepared.safeMessage,
                            dataJson = null,
                            errorCode = prepared.errorCode,
                            possibleSideEffects = prepared.possibleSideEffects
                        )
                        nextStepIdx = maxOf(nextStepIdx, req.stepIndex + 1)
                    }
                    GuiStepResponse.Failure(
                        errorCode = prepared.errorCode,
                        safeMessage = prepared.safeMessage,
                        possibleSideEffects = prepared.possibleSideEffects
                    )
                }
                is AgentToolInvocationPipeline.Preparation.Ready -> {
                    currentRun = prepared.run.copy(spentBudget = currentSpent)
                    val isReadOnlyOrNav = ctx.dispatchGuard.isReadOnlyOrNavScreenAction(
                        req.toolKey,
                        prepared.command.normalizedArgumentsJson
                    )
                    val isMutating = ctx.dispatchGuard.isMutatingScreenAction(
                        req.toolKey,
                        prepared.command.normalizedArgumentsJson
                    )
                    val isSideEffecting = req.isSideEffecting || isMutating || (
                        !isReadOnlyOrNav &&
                            ctx.catalog.find(req.toolKey)?.descriptor?.sideEffect !=
                            AgentToolSideEffect.READ_ONLY
                        )
                    val preSig = ctx.dispatchGuard.currentPageSignature(currentRun.runId)
                    val gate = ctx.dispatchGuard.checkPreDispatch(
                        UnifiedPreDispatchRequest(
                            runId = currentRun.runId,
                            taskId = ctx.task.taskId,
                            expectedRevision = currentRun.revision,
                            toolKey = req.toolKey,
                            normalizedArgumentsJson = prepared.command.normalizedArgumentsJson,
                            sideEffecting = isSideEffecting,
                            expectedEpoch = currentRun.epoch
                        ),
                        readRun = { id -> ctx.journal.readRun(id)?.run }
                    )
                    if (gate is UnifiedPreDispatchDecision.Block) {
                        ctx.toolLedger.markTerminal(
                            invocationId = prepared.invocationId,
                            status = ToolInvocationStatus.NOT_EXECUTED,
                            possibleSideEffects = false,
                            resultRef = null,
                            atMillis = ctx.wallClockMillis()
                        )
                        currentRun = ctx.emitEvent(
                            currentRun,
                            AgentEventTypes.TOOL_RESULT,
                            JSONObject()
                                .put("tool", req.toolKey)
                                .put("status", AgentToolResultStatus.NOT_EXECUTED.name)
                                .put("errorCode", gate.errorCode)
                                .put("summary", gate.safeMessage.take(240))
                                .toString(),
                            prepared.invocationId
                        ).copy(spentBudget = currentSpent)
                        l2Entries += DirectExecutionVerification.pairedEntry(
                            ctx = ctx,
                            invocationId = prepared.invocationId,
                            callHash = callHash,
                            toolKey = req.toolKey,
                            argumentsJson = prepared.command.normalizedArgumentsJson,
                            status = AgentToolResultStatus.NOT_EXECUTED.name,
                            summary = gate.safeMessage,
                            dataJson = null,
                            errorCode = gate.errorCode,
                            possibleSideEffects = false
                        )
                        nextStepIdx = maxOf(nextStepIdx, req.stepIndex + 1)
                        return@GuiStepDispatcher when (gate.reason) {
                            UnifiedDispatchBlockReason.INTERJECTED_BEFORE_DISPATCH ->
                                GuiStepResponse.Interjected(gate.errorCode)
                            UnifiedDispatchBlockReason.GUI_STALE_SCREEN_BLOCKED ->
                                GuiStepResponse.Failure(
                                    errorCode = gate.errorCode,
                                    safeMessage = gate.safeMessage,
                                    guiOutcome = GuiActionOutcome.STALE_SCREEN
                                )
                            else -> GuiStepResponse.NeedsUser(gate.errorCode, gate.safeMessage)
                        }
                    }
                    // ISS-V26-11: charge tool invocation strictly AFTER pre-dispatch passes so
                    // blocked/unexecuted calls never inflate toolInvocations.
                    currentSpent = ctx.budgetPolicy.chargeToolInvocation(currentSpent)
                    currentRun = currentRun.copy(spentBudget = currentSpent)
                    val outcome = AgentToolExecutionPipeline(
                        toolLedger = ctx.toolLedger,
                        clock = ctx.clock,
                        codec = ctx.codec,
                        catalog = ctx.catalog,
                        deviceResourceKeys = ctx.deviceResourceKeys,
                        wallClockMillis = ctx.wallClockMillis
                    ).execute(
                        authorization = AuthorizedToolCommand(
                            command = prepared.command,
                            approvalId = null,
                            basis = prepared.basis
                        ),
                        run = currentRun,
                        task = ctx.task,
                        stepIndex = req.stepIndex,
                        emit = ctx.emitEvent,
                        readRun = { runId -> ctx.journal.readRun(runId)?.run }
                    )
                    currentRun = outcome.run.copy(spentBudget = currentSpent)
                    val result = outcome.result
                    if (isSideEffecting || result.possibleSideEffects) {
                        sideEffectEvidence += "${req.toolKey}:${req.subGoalId}:${result.status.name}"
                    }
                    l2Entries += DirectExecutionVerification.pairedEntry(
                        ctx = ctx,
                        invocationId = prepared.invocationId,
                        callHash = callHash,
                        toolKey = req.toolKey,
                        argumentsJson = prepared.command.normalizedArgumentsJson,
                        status = result.status.name,
                        summary = result.summary,
                        dataJson = result.dataJson,
                        errorCode = result.errorCode,
                        possibleSideEffects = result.possibleSideEffects || isSideEffecting
                    )
                    nextStepIdx = maxOf(nextStepIdx, req.stepIndex + 1)
                    val post = ctx.dispatchGuard.recordPostDispatch(
                        runId = currentRun.runId,
                        toolKey = req.toolKey,
                        normalizedArgumentsJson = prepared.command.normalizedArgumentsJson,
                        result = result,
                        sideEffecting = isSideEffecting,
                        expectedOutcome = req.goalSummary,
                        preDispatchPageSignature = preSig
                    )
                    val obs = DirectExecutionVerification.buildObservation(
                        runId = currentRun.runId,
                        dataJson = result.dataJson.orEmpty(),
                        screenSnapshotProvider = screenSnapshotProvider
                    )
                    val meta = post.parsedGuiOutcome?.let { parsed ->
                        GuiOutcomeMeta(
                            outcome = GuiActionOutcome.entries.firstOrNull { it.name == parsed.outcome.name }
                                ?: GuiActionOutcome.UNSATISFIED,
                            directive = RecoveryDirective.CONTINUE,
                            noProgressCount = 0,
                            cycleDetected = parsed.outcome.name == "LOOP_DETECTED",
                            pageChanged = true,
                            pageSignature = parsed.pageSignature.orEmpty(),
                            evidenceIndices = post.verificationReport.evidence.evidenceIndices,
                            reason = post.verificationReport.evidence.reasonCode
                        )
                    }
                    when {
                        post.verificationReport.status == AgentTaskVerificationStatus.UNKNOWN_SIDE_EFFECT ||
                            post.directive == GuiControlDirective.NEEDS_REVIEW ->
                            GuiStepResponse.UnknownSideEffect(post.verificationReport.evidence.safeMessage, true)
                        post.verificationReport.status == AgentTaskVerificationStatus.NEEDS_USER ||
                            post.directive == GuiControlDirective.NEEDS_USER_DISAMBIGUATION ||
                            post.directive == GuiControlDirective.PAUSE_TAKEOVER ->
                            GuiStepResponse.NeedsUser(
                                post.verificationReport.evidence.reasonCode,
                                post.verificationReport.evidence.safeMessage
                            )
                        result.status == AgentToolResultStatus.SUCCEEDED ->
                            GuiStepResponse.Success(
                                summary = result.summary,
                                dataJson = result.dataJson.orEmpty(),
                                observation = obs,
                                guiMeta = meta
                            )
                        else -> GuiStepResponse.Failure(
                            errorCode = result.errorCode ?: AgentErrorCodes.TOOL_FAILED,
                            safeMessage = result.summary,
                            guiOutcome = meta?.outcome,
                            observation = obs,
                            possibleSideEffects = result.possibleSideEffects
                        )
                    }
                }
            }
        }

        val engine = AgentL2GuiEngine(
            dispatcher = dispatcher,
            pathCache = pathCache,
            interjectionCheck = { ctx.interjectionQueues.pendingCount(currentRun.runId) > 0 },
            onProgress = { subGoal, _, activeApp ->
                AgentLiveController.updateTaskContext(
                    runId = currentRun.runId,
                    taskGoal = plan.goal,
                    activeApp = activeApp,
                    currentSubTask = subGoal.title
                )
            },
            pageChangeWaiter = pageChangeWaiter
        )

        val replanCallback: (suspend (GuiReplanRequest) -> com.muyuchat.mca.agent.gui.GuiPlanParseResult?)? =
            guiPlanGenerator?.let { generator ->
                { req: GuiReplanRequest ->
                    val compactObs = req.latestObservation?.let {
                        AgentCompactObservationFormatter.formatText(it, targetHints = listOf(plan.goal))
                    }.orEmpty()
                    val prompt = AgentL2GuiPlanner.buildCompactIncrementalPrompt(
                        userGoal = plan.goal,
                        verifiedSubGoalIds = req.verifiedSubGoalIds,
                        failedReason = req.failedReason,
                        compactObservation = compactObs,
                        executedStepSummaries = req.executedStepSummaries,
                        hadSideEffects = req.hadSideEffects,
                        includeStaticPrefix = false
                    )
                    val gen = generator(ctx, currentRun, currentSpent, prompt, nextStepIdx)
                    currentSpent = gen.spent
                    currentRun = gen.run.copy(spentBudget = currentSpent)
                    val raw = gen.rawText
                    if (raw.isNullOrBlank()) {
                        null
                    } else {
                        val t0 = System.nanoTime()
                        AgentL2GuiPlanner.parseAndValidate(raw, fallbackGoal = plan.goal).also { parsed ->
                            val parseMs = (System.nanoTime() - t0) / 1_000_000L
                            android.util.Log.i(
                                "MCA-GUI-REPLAN",
                                "skill=${plan.skillId} reason=${req.failedReason} result=${parsed::class.simpleName} parseMs=$parseMs run=${currentRun.runId}"
                            )
                        }
                    }
                }
            }

        val lockedSurface = explicitSurface?.trim()?.takeIf { it.isNotEmpty() }
            ?: if (preferVirtualScreen) "virtual_screen" else null
        val l2Result = try {
            engine.executeWithReplanning(
                initialPlan = plan,
                replanGenerator = replanCallback,
                maxReplans = if (replanCallback != null) 2 else 0,
                explicitSurfaceOverride = lockedSurface,
                continuationGenerator = replanCallback,
                isIncompletePlan = { currentPlan, _, _ -> currentPlan.hasMoreSteps },
                maxContinuations = if (replanCallback != null) 2 else 0
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            android.util.Log.e(
                "MCA-ROUTE-DIRECT",
                "direct_l2 threw skill=${plan.skillId} run=${currentRun.runId} step=$nextStepIdx",
                failure
            )
            throw failure
        }
        terminalResult?.let { return AgentDirectExecutionOutcome.Terminal(it) }
        return when (l2Result) {
            is GuiExecutionResult.Completed -> {
                val updatedRun = ctx.emitEvent(
                    currentRun.copy(spentBudget = currentSpent),
                    AgentDirectExecutionRunner.EVENT_DIRECT_L2,
                    "tier=L2 skill=${plan.skillId} steps=${l2Result.stepsExecuted} llm_calls=${currentSpent.modelAttempts}",
                    null
                ).copy(spentBudget = currentSpent)
                AgentDirectExecutionOutcome.Terminal(
                    AgentLoopResult.Completed(
                        run = updatedRun,
                        transcript = AgentLoopTranscript(
                            entries = l2Entries.toList(),
                            nextStepIndex = l2Result.stepsExecuted,
                            repairsUsed = currentSpent.protocolRepairs
                        ),
                        finalText = l2Result.finalText,
                        artifactIds = emptyList()
                    )
                )
            }
            is GuiExecutionResult.NeedsReview -> AgentDirectExecutionOutcome.Terminal(
                AgentLoopResult.NeedsReview(
                    run = currentRun.copy(spentBudget = currentSpent),
                    transcript = AgentLoopTranscript(
                        entries = l2Entries.toList(),
                        nextStepIndex = nextStepIdx,
                        repairsUsed = currentSpent.protocolRepairs
                    ),
                    error = AgentError(
                        code = AgentErrorCodes.TOOL_RESULT_UNKNOWN,
                        category = AgentErrorCategory.TOOL,
                        retryability = AgentRetryability.AFTER_USER_ACTION,
                        safeMessage = l2Result.safeMessage,
                        correlationId = currentRun.runId,
                        possibleSideEffects = l2Result.possibleSideEffects
                    )
                )
            )
            is GuiExecutionResult.Paused -> {
                if (l2Result.reason == "INTERJECTED") {
                    val escalatedRun = ctx.emitEvent(
                        currentRun.copy(spentBudget = currentSpent),
                        AgentDirectExecutionRunner.EVENT_DIRECT_L2,
                        "tier=L2_INTERJECTED skill=${plan.skillId} steps=$nextStepIdx",
                        null
                    ).copy(spentBudget = currentSpent)
                    AgentDirectExecutionOutcome.EscalateToModel(
                        AgentExecutionHandoff(
                            run = escalatedRun,
                            spent = currentSpent,
                            entries = l2Entries.toList(),
                            nextStepIndex = nextStepIdx,
                            repairsUsed = currentSpent.protocolRepairs,
                            reason = "l2_interjected",
                            executedStepSummaries = listOf("${plan.skillId}:interjected_after_$nextStepIdx"),
                            hadSideEffects = sideEffectEvidence.isNotEmpty(),
                            chatId = chatId,
                            sideEffectEvidence = sideEffectEvidence.toList(),
                            failureReason = "INTERJECTED",
                            remainingModelAttempts = (escalatedRun.budget.modelAttempts - currentSpent.modelAttempts).coerceAtLeast(0),
                            remainingToolCalls = (escalatedRun.budget.toolInvocations - currentSpent.toolInvocations).coerceAtLeast(0)
                        )
                    )
                } else {
                    val pausedRun = ctx.emitEvent(
                        currentRun.copy(spentBudget = currentSpent),
                        AgentDirectExecutionRunner.EVENT_DIRECT_L2,
                        "tier=L2_PAUSED skill=${plan.skillId} reason=${l2Result.reason} msg=${l2Result.safeMessage.take(120)}",
                        null
                    ).copy(spentBudget = currentSpent)
                    AgentDirectExecutionOutcome.Terminal(
                        AgentLoopResult.Paused(
                            run = pausedRun,
                            transcript = AgentLoopTranscript(
                                entries = l2Entries.toList(),
                                nextStepIndex = nextStepIdx,
                                repairsUsed = currentSpent.protocolRepairs
                            ),
                            reason = if (l2Result.reason == "USER_REQUESTED") {
                                AgentPauseReason.USER_REQUESTED
                            } else {
                                AgentPauseReason.UNKNOWN
                            },
                            error = AgentError(
                                code = toAgentErrorCode(l2Result.reason),
                                category = AgentErrorCategory.TOOL,
                                retryability = AgentRetryability.AFTER_USER_ACTION,
                                safeMessage = l2Result.safeMessage,
                                correlationId = currentRun.runId
                            )
                        )
                    )
                }
            }
            is GuiExecutionResult.Failed -> {
                val isVirtualScreenUnavailable =
                    (l2Result.errorCode == "DISPLAY_CREATE_FAILED" ||
                        l2Result.errorCode == "VIRTUAL_SCREEN_UNAVAILABLE") &&
                        preferVirtualScreen
                if (isVirtualScreenUnavailable) {
                    AgentLiveController.publishSurfaceMismatch(
                        SurfaceMismatchPrompt(
                            runId = currentRun.runId,
                            requestedSurface = "virtual_screen",
                            reason = l2Result.safeMessage,
                            canOfferMainScreenSwitch = true
                        )
                    )
                    AgentDirectExecutionOutcome.Terminal(
                        AgentLoopResult.Paused(
                            run = currentRun.copy(spentBudget = currentSpent),
                            transcript = AgentLoopTranscript(
                                entries = l2Entries.toList(),
                                nextStepIndex = nextStepIdx,
                                repairsUsed = currentSpent.protocolRepairs
                            ),
                            reason = AgentPauseReason.USER_REQUESTED,
                            error = AgentError(
                                code = toAgentErrorCode(l2Result.errorCode),
                                category = AgentErrorCategory.TOOL,
                                retryability = AgentRetryability.AFTER_USER_ACTION,
                                safeMessage = l2Result.safeMessage,
                                correlationId = currentRun.runId
                            )
                        )
                    )
                } else {
                    AgentDirectExecutionOutcome.Terminal(
                        AgentLoopResult.Failed(
                            run = currentRun.copy(spentBudget = currentSpent),
                            transcript = AgentLoopTranscript(
                                entries = l2Entries.toList(),
                                nextStepIndex = nextStepIdx,
                                repairsUsed = currentSpent.protocolRepairs
                            ),
                            error = AgentError(
                                code = toAgentErrorCode(l2Result.errorCode),
                                category = AgentErrorCategory.TOOL,
                                retryability = AgentRetryability.AFTER_USER_ACTION,
                                safeMessage = l2Result.safeMessage,
                                correlationId = currentRun.runId
                            )
                        )
                    )
                }
            }
            is GuiExecutionResult.EscalateToL3 -> {
                val escalatedRun = ctx.emitEvent(
                    currentRun.copy(spentBudget = currentSpent),
                    AgentDirectExecutionRunner.EVENT_DIRECT_L2,
                    "tier=L2_ESCALATE skill=${plan.skillId} reason=${l2Result.reason} " +
                        "steps=${l2Result.stepsExecuted} verified=${l2Result.verifiedSubGoalIds.joinToString(",").take(120)}",
                    null
                ).copy(spentBudget = currentSpent)
                AgentDirectExecutionOutcome.EscalateToModel(
                    AgentExecutionHandoff(
                        run = escalatedRun,
                        spent = currentSpent,
                        entries = l2Entries.toList(),
                        nextStepIndex = maxOf(nextStepIdx, l2Result.stepsExecuted),
                        repairsUsed = currentSpent.protocolRepairs,
                        reason = l2Result.reason,
                        verifiedSubGoalIds = l2Result.verifiedSubGoalIds,
                        executedStepSummaries = l2Result.executedStepSummaries,
                        lastObservationJson = l2Result.lastObservation.ifBlank { l2Result.lastNodeSummary }.ifBlank { null },
                        hadSideEffects = l2Result.hadSideEffects || sideEffectEvidence.isNotEmpty(),
                        chatId = chatId,
                        sideEffectEvidence = sideEffectEvidence.toList(),
                        failureReason = l2Result.reason,
                        remainingModelAttempts = (escalatedRun.budget.modelAttempts - currentSpent.modelAttempts).coerceAtLeast(0),
                        remainingToolCalls = (escalatedRun.budget.toolInvocations - currentSpent.toolInvocations).coerceAtLeast(0)
                    )
                )
            }
        }
    }

    private fun toAgentErrorCode(raw: String): String {
        val normalized = raw.trim().uppercase(java.util.Locale.ROOT)
            .replace(Regex("[^A-Z0-9]+"), "_")
            .trim('_')
        return if (normalized.isNotEmpty() && normalized.first() in 'A'..'Z') {
            normalized.take(64)
        } else {
            AgentErrorCodes.TOOL_FAILED
        }
    }
}
