package com.muyuchat.mca.agent.composition

import com.muyuchat.core.agent.contract.AgentError
import com.muyuchat.core.agent.contract.AgentErrorCategory
import com.muyuchat.core.agent.contract.AgentErrorCodes
import com.muyuchat.core.agent.contract.AgentEventTypes
import com.muyuchat.core.agent.contract.AgentPauseReason
import com.muyuchat.core.agent.contract.AgentRetryability
import com.muyuchat.core.agent.contract.AgentToolResultStatus
import com.muyuchat.core.agent.contract.AgentToolSideEffect
import com.muyuchat.core.agent.contract.ToolInvocationStatus
import com.muyuchat.core.agent.runtime.run.AgentDirectExecutionContext
import com.muyuchat.core.agent.runtime.run.AgentDirectExecutionOutcome
import com.muyuchat.core.agent.runtime.run.AgentExecutionHandoff
import com.muyuchat.core.agent.runtime.run.AgentInvocationProposalRequest
import com.muyuchat.core.agent.runtime.run.AgentLoopResult
import com.muyuchat.core.agent.runtime.run.AgentLoopTranscript
import com.muyuchat.core.agent.runtime.run.AgentTaskVerificationEvaluator
import com.muyuchat.core.agent.runtime.run.AgentTaskVerificationStatus
import com.muyuchat.core.agent.runtime.run.AgentToolExecutionPipeline
import com.muyuchat.core.agent.runtime.run.AgentToolInvocationPipeline
import com.muyuchat.core.agent.runtime.run.AuthorizedToolCommand
import com.muyuchat.core.agent.runtime.run.GuiControlDirective
import com.muyuchat.core.agent.runtime.run.UnifiedDispatchBlockReason
import com.muyuchat.core.agent.runtime.run.UnifiedPreDispatchDecision
import com.muyuchat.core.agent.runtime.run.UnifiedPreDispatchRequest
import com.muyuchat.mca.agent.routing.DirectExecutionPlan
import org.json.JSONObject

/** L1 single-tool execution path sharing the exact same non-bypassable unified dispatch guard. */
internal object DirectExecutionSingleTool {

    suspend fun run(
        ctx: AgentDirectExecutionContext,
        plan: DirectExecutionPlan.SingleTool,
        chatId: String? = null
    ): AgentDirectExecutionOutcome {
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
        val callHash = "direct-l1:${plan.toolKey}:${plan.argumentsJson.hashCode()}"
        val prepared = pipeline.prepare(
            AgentInvocationProposalRequest(
                run = ctx.run,
                task = ctx.task,
                toolName = plan.toolKey,
                argumentsJson = plan.argumentsJson,
                callHash = callHash,
                stepIndex = 0,
                spent = ctx.spent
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
        return when (prepared) {
            is AgentToolInvocationPipeline.Preparation.Waiting -> AgentDirectExecutionOutcome.Terminal(
                AgentLoopResult.WaitingApproval(
                    run = prepared.run.copy(spentBudget = ctx.spent),
                    transcript = AgentLoopTranscript(
                        entries = emptyList(),
                        nextStepIndex = 1,
                        repairsUsed = ctx.spent.protocolRepairs
                    ),
                    invocationId = prepared.invocationId,
                    callHash = callHash,
                    approval = prepared.approval
                )
            )
            is AgentToolInvocationPipeline.Preparation.BudgetExceeded -> AgentDirectExecutionOutcome.Terminal(
                AgentLoopResult.Paused(
                    run = ctx.run.copy(spentBudget = ctx.spent),
                    transcript = AgentLoopTranscript(
                        entries = emptyList(),
                        nextStepIndex = 0,
                        repairsUsed = ctx.spent.protocolRepairs
                    ),
                    reason = prepared.decision.pauseReason,
                    error = prepared.decision.error
                )
            )
            is AgentToolInvocationPipeline.Preparation.Unbound -> AgentDirectExecutionOutcome.Terminal(
                AgentLoopResult.Failed(
                    run = prepared.run.copy(spentBudget = ctx.spent),
                    transcript = AgentLoopTranscript(
                        entries = emptyList(),
                        nextStepIndex = 1,
                        repairsUsed = ctx.spent.protocolRepairs
                    ),
                    error = AgentError(
                        code = AgentErrorCodes.INTERNAL_INVARIANT,
                        category = AgentErrorCategory.INTERNAL,
                        retryability = AgentRetryability.NEVER,
                        safeMessage = "工具审批未能绑定到冻结命令。",
                        correlationId = ctx.run.runId
                    )
                )
            )
            is AgentToolInvocationPipeline.Preparation.Rejected -> {
                val runAfter = prepared.runAfterProposal ?: return AgentDirectExecutionOutcome.NotApplicable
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
                val updatedRun = ctx.emitEvent(
                    runAfter.copy(spentBudget = ctx.spent),
                    AgentEventTypes.TOOL_RESULT,
                    JSONObject()
                        .put("tool", prepared.toolKey)
                        .put("status", prepared.status.name)
                        .put("errorCode", prepared.errorCode)
                        .put("summary", prepared.safeMessage.take(240))
                        .toString(),
                    prepared.invocationId
                ).copy(spentBudget = ctx.spent)
                AgentDirectExecutionOutcome.Terminal(
                    AgentLoopResult.Failed(
                        run = updatedRun,
                        transcript = AgentLoopTranscript(
                            entries = emptyList(),
                            nextStepIndex = 1,
                            repairsUsed = ctx.spent.protocolRepairs
                        ),
                        error = AgentError(
                            code = prepared.errorCode,
                            category = AgentErrorCategory.POLICY,
                            retryability = AgentRetryability.AFTER_USER_ACTION,
                            safeMessage = prepared.safeMessage,
                            correlationId = ctx.run.runId,
                            possibleSideEffects = prepared.possibleSideEffects
                        )
                    )
                )
            }
            is AgentToolInvocationPipeline.Preparation.Ready -> {
                val preparedRun = prepared.run.copy(spentBudget = ctx.spent)
                val isReadOnlyOrNav = ctx.dispatchGuard.isReadOnlyOrNavScreenAction(
                    plan.toolKey,
                    prepared.command.normalizedArgumentsJson
                )
                val isMutating = ctx.dispatchGuard.isMutatingScreenAction(
                    plan.toolKey,
                    prepared.command.normalizedArgumentsJson
                )
                val isSideEffecting = isMutating || (
                    !isReadOnlyOrNav &&
                        ctx.catalog.find(plan.toolKey)?.descriptor?.sideEffect !=
                        AgentToolSideEffect.READ_ONLY
                    )
                val preSig = ctx.dispatchGuard.currentPageSignature(preparedRun.runId)
                val gate = ctx.dispatchGuard.checkPreDispatch(
                    UnifiedPreDispatchRequest(
                        runId = preparedRun.runId,
                        taskId = ctx.task.taskId,
                        expectedRevision = preparedRun.revision,
                        toolKey = plan.toolKey,
                        normalizedArgumentsJson = prepared.command.normalizedArgumentsJson,
                        sideEffecting = isSideEffecting,
                        expectedEpoch = preparedRun.epoch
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
                    val blockedRun = ctx.emitEvent(
                        preparedRun,
                        AgentEventTypes.TOOL_RESULT,
                        JSONObject()
                            .put("tool", plan.toolKey)
                            .put("status", AgentToolResultStatus.NOT_EXECUTED.name)
                            .put("errorCode", gate.errorCode)
                            .put("summary", gate.safeMessage.take(240))
                            .toString(),
                        prepared.invocationId
                    ).copy(spentBudget = ctx.spent)
                    return when (gate.reason) {
                        UnifiedDispatchBlockReason.INTERJECTED_BEFORE_DISPATCH ->
                            AgentDirectExecutionOutcome.EscalateToModel(
                                AgentExecutionHandoff(
                                    run = blockedRun,
                                    spent = ctx.spent,
                                    entries = DirectExecutionVerification.pairedEntry(
                                        ctx = ctx,
                                        invocationId = prepared.invocationId,
                                        callHash = callHash,
                                        toolKey = plan.toolKey,
                                        argumentsJson = prepared.command.normalizedArgumentsJson,
                                        status = AgentToolResultStatus.NOT_EXECUTED.name,
                                        summary = gate.safeMessage,
                                        dataJson = null,
                                        errorCode = gate.errorCode,
                                        possibleSideEffects = false
                                    ),
                                    nextStepIndex = 1,
                                    repairsUsed = ctx.spent.protocolRepairs,
                                    reason = "l1_interjected_before_dispatch",
                                    executedStepSummaries = listOf("${plan.toolKey}:interjected_before_dispatch"),
                                    chatId = chatId,
                                    failureReason = gate.errorCode,
                                    remainingModelAttempts = (blockedRun.budget.modelAttempts - ctx.spent.modelAttempts).coerceAtLeast(0),
                                    remainingToolCalls = (blockedRun.budget.toolInvocations - ctx.spent.toolInvocations).coerceAtLeast(0)
                                )
                            )
                        UnifiedDispatchBlockReason.RUN_NOT_DISPATCHABLE,
                        UnifiedDispatchBlockReason.RUN_STALE_REVISION,
                        UnifiedDispatchBlockReason.RUN_IDENTITY_MISMATCH,
                        UnifiedDispatchBlockReason.RUN_NOT_FOUND -> AgentDirectExecutionOutcome.Terminal(
                            AgentLoopResult.Paused(
                                run = blockedRun,
                                transcript = AgentLoopTranscript(
                                    entries = emptyList(),
                                    nextStepIndex = 1,
                                    repairsUsed = ctx.spent.protocolRepairs
                                ),
                                reason = AgentPauseReason.USER_REQUESTED,
                                error = AgentError(
                                    code = gate.errorCode,
                                    category = AgentErrorCategory.POLICY,
                                    retryability = AgentRetryability.AFTER_USER_ACTION,
                                    safeMessage = gate.safeMessage,
                                    correlationId = ctx.run.runId
                                )
                            )
                        )
                        else -> AgentDirectExecutionOutcome.Terminal(
                            AgentLoopResult.Paused(
                                run = blockedRun,
                                transcript = AgentLoopTranscript(
                                    entries = emptyList(),
                                    nextStepIndex = 1,
                                    repairsUsed = ctx.spent.protocolRepairs
                                ),
                                reason = AgentPauseReason.USER_REQUESTED,
                                error = AgentError(
                                    code = gate.errorCode,
                                    category = AgentErrorCategory.TOOL,
                                    retryability = AgentRetryability.AFTER_USER_ACTION,
                                    safeMessage = gate.safeMessage,
                                    correlationId = ctx.run.runId
                                )
                            )
                        )
                    }
                }
                val chargedSpent = ctx.budgetPolicy.chargeToolInvocation(ctx.spent)
                val dispatchRun = preparedRun.copy(spentBudget = chargedSpent)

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
                    run = dispatchRun,
                    task = ctx.task,
                    stepIndex = 0,
                    emit = ctx.emitEvent,
                    readRun = { runId -> ctx.journal.readRun(runId)?.run }
                )
                val settledRun = outcome.run.copy(spentBudget = chargedSpent)
                val result = outcome.result
                val post = ctx.dispatchGuard.recordPostDispatch(
                    runId = ctx.run.runId,
                    toolKey = plan.toolKey,
                    normalizedArgumentsJson = prepared.command.normalizedArgumentsJson,
                    result = result,
                    sideEffecting = isSideEffecting,
                    expectedOutcome = plan.expectedOutcome,
                    requireForegroundMatch = plan.expectedOutcome ==
                        AgentTaskVerificationEvaluator.EXPECTED_TARGET_APP_FOREGROUND,
                    preDispatchPageSignature = preSig
                )
                val report = post.verificationReport
                when {
                    report.status == AgentTaskVerificationStatus.UNKNOWN_SIDE_EFFECT ||
                        post.directive == GuiControlDirective.NEEDS_REVIEW -> AgentDirectExecutionOutcome.Terminal(
                        AgentLoopResult.NeedsReview(
                            run = settledRun,
                            transcript = AgentLoopTranscript(
                                entries = emptyList(),
                                nextStepIndex = 1,
                                repairsUsed = chargedSpent.protocolRepairs
                            ),
                            error = AgentError(
                                code = AgentErrorCodes.TOOL_RESULT_UNKNOWN,
                                category = AgentErrorCategory.TOOL,
                                retryability = AgentRetryability.AFTER_USER_ACTION,
                                safeMessage = report.evidence.safeMessage.ifBlank { "操作结果未知，需要人工核对。" },
                                correlationId = ctx.run.runId,
                                possibleSideEffects = true
                            )
                        )
                    )
                    report.status == AgentTaskVerificationStatus.NEEDS_USER ||
                        post.directive == GuiControlDirective.NEEDS_USER_DISAMBIGUATION ||
                        post.directive == GuiControlDirective.PAUSE_TAKEOVER -> AgentDirectExecutionOutcome.Terminal(
                        AgentLoopResult.Paused(
                            run = settledRun,
                            transcript = AgentLoopTranscript(
                                entries = emptyList(),
                                nextStepIndex = 1,
                                repairsUsed = chargedSpent.protocolRepairs
                            ),
                            reason = AgentPauseReason.USER_REQUESTED,
                            error = AgentError(
                                code = AgentErrorCodes.TOOL_FAILED,
                                category = AgentErrorCategory.TOOL,
                                retryability = AgentRetryability.AFTER_USER_ACTION,
                                safeMessage = report.evidence.safeMessage.ifBlank { "需要用户接管当前操作后继续。" },
                                correlationId = ctx.run.runId,
                                possibleSideEffects = report.evidence.possibleSideEffects
                            )
                        )
                    )
                    report.canClaimCompleted -> {
                        val updatedRun = ctx.emitEvent(
                            settledRun,
                            AgentDirectExecutionRunner.EVENT_DIRECT_L1,
                            "tier=L1 tool=${plan.toolKey} reason=${plan.reason} status=VERIFIED llm_calls=0",
                            prepared.invocationId
                        ).copy(spentBudget = chargedSpent)
                        AgentDirectExecutionOutcome.Terminal(
                            AgentLoopResult.Completed(
                                run = updatedRun,
                                transcript = AgentLoopTranscript(
                                    entries = emptyList(),
                                    nextStepIndex = 1,
                                    repairsUsed = chargedSpent.protocolRepairs
                                ),
                                finalText = plan.formatSuccess(result.summary, result.dataJson.orEmpty()),
                                artifactIds = result.artifactIds
                            )
                        )
                    }
                    report.evidence.reasonCode == "virtual_screen_cannot_host_tasks" -> AgentDirectExecutionOutcome.Terminal(
                        AgentLoopResult.Failed(
                            run = settledRun,
                            transcript = AgentLoopTranscript(
                                entries = emptyList(),
                                nextStepIndex = 1,
                                repairsUsed = chargedSpent.protocolRepairs
                            ),
                            error = AgentError(
                                code = "VIRTUAL_SCREEN_NO_TASK_HOSTING",
                                category = AgentErrorCategory.TOOL,
                                retryability = AgentRetryability.AFTER_USER_ACTION,
                                safeMessage = "当前后台虚拟屏不支持承载应用任务，未能确认目标应用已在虚拟屏打开。",
                                correlationId = ctx.run.runId,
                                possibleSideEffects = report.evidence.possibleSideEffects
                            )
                        )
                    )
                    report.status == AgentTaskVerificationStatus.FAILED -> AgentDirectExecutionOutcome.Terminal(
                        AgentLoopResult.Failed(
                            run = settledRun,
                            transcript = AgentLoopTranscript(
                                entries = emptyList(),
                                nextStepIndex = 1,
                                repairsUsed = chargedSpent.protocolRepairs
                            ),
                            error = AgentError(
                                code = result.errorCode ?: AgentErrorCodes.TOOL_FAILED,
                                category = AgentErrorCategory.TOOL,
                                retryability = AgentRetryability.AFTER_USER_ACTION,
                                safeMessage = report.evidence.safeMessage.ifBlank { "工具执行失败：${plan.toolKey}" },
                                correlationId = ctx.run.runId,
                                possibleSideEffects = report.evidence.possibleSideEffects
                            )
                        )
                    )
                    else -> {
                        val escalatedRun = ctx.emitEvent(
                            settledRun,
                            AgentDirectExecutionRunner.EVENT_DIRECT_L1,
                            "tier=L1_ESCALATE tool=${plan.toolKey} status=${report.status.name} reason=${report.evidence.reasonCode}",
                            prepared.invocationId
                        ).copy(spentBudget = chargedSpent)
                        val sideEffectFlag = isSideEffecting || report.evidence.possibleSideEffects
                        AgentDirectExecutionOutcome.EscalateToModel(
                            AgentExecutionHandoff(
                                run = escalatedRun,
                                spent = chargedSpent,
                                entries = DirectExecutionVerification.pairedEntry(
                                    ctx = ctx,
                                    invocationId = prepared.invocationId,
                                    callHash = callHash,
                                    toolKey = plan.toolKey,
                                    argumentsJson = prepared.command.normalizedArgumentsJson,
                                    status = result.status.name,
                                    summary = result.summary,
                                    dataJson = result.dataJson,
                                    errorCode = result.errorCode,
                                    possibleSideEffects = sideEffectFlag
                                ),
                                nextStepIndex = 1,
                                repairsUsed = chargedSpent.protocolRepairs,
                                reason = "l1_${report.status.name.lowercase()}",
                                executedStepSummaries = listOf("${plan.toolKey}:${report.status.name}"),
                                lastObservationJson = result.dataJson,
                                hadSideEffects = sideEffectFlag,
                                chatId = chatId,
                                sideEffectEvidence = if (sideEffectFlag) listOf("${plan.toolKey}:${result.status.name}") else emptyList(),
                                failureReason = report.evidence.reasonCode,
                                remainingModelAttempts = (escalatedRun.budget.modelAttempts - chargedSpent.modelAttempts).coerceAtLeast(0),
                                remainingToolCalls = (escalatedRun.budget.toolInvocations - chargedSpent.toolInvocations).coerceAtLeast(0)
                            )
                        )
                    }
                }
            }
        }
    }
}
