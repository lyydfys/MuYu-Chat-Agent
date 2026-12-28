package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentEventTypes
import com.muyuchat.core.agent.contract.AgentPauseReason
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentSpentBudget
import com.muyuchat.core.agent.contract.AgentTask
import com.muyuchat.core.agent.contract.AgentToolCatalog
import com.muyuchat.core.agent.contract.AgentToolResultStatus
import com.muyuchat.core.agent.contract.AgentToolSideEffect
import com.muyuchat.core.agent.contract.ToolInvocationStatus
import com.muyuchat.core.agent.runtime.AgentTranscriptEntry
import com.muyuchat.core.agent.runtime.journal.AgentJournalRejectedException
import kotlinx.coroutines.CancellationException

internal sealed interface ApprovalResumeOutcome {
    data class Continue(
        val run: AgentRun,
        val spent: AgentSpentBudget,
        val nextStepIndex: Int
    ) : ApprovalResumeOutcome

    data class Terminal(val result: AgentLoopResult) : ApprovalResumeOutcome
}

/**
 * Executes an already-authorized approval-resume tool command under the exact same non-bypassable
 * pre-/post-dispatch guard, side-effect idempotency set, directive events, and terminal checks as
 * normal single-tool, batch, and L1/L2 execution.
 */
internal suspend fun AgentPromptedLoopCoordinator.executeAuthorizedApprovalResume(
    decision: AgentResumeToolDecision.Authorized,
    catalog: AgentToolCatalog,
    initialRun: AgentRun,
    task: AgentTask,
    entries: MutableList<AgentTranscriptEntry>,
    stepIndex: Int,
    repairs: Int,
    initialSpent: AgentSpentBudget
): ApprovalResumeOutcome {
    var currentRun = initialRun
    var spent = initialSpent
    val command = decision.authorization.command
    // If this exact invocationId was already dispatched/settled durably, delegate straight to the
    // execution pipeline's once-only replay guard so we never overwrite a SUCCEEDED ledger row or
    // misreport an already-dispatched call as NOT_EXECUTED.
    val existingInvocation = try {
        toolLedger.readInvocation(command.invocationId)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Throwable) {
        null
    }
    val alreadyDispatched = existingInvocation != null && existingInvocation.status !in setOf(
        ToolInvocationStatus.PROPOSED,
        ToolInvocationStatus.WAITING_APPROVAL,
        ToolInvocationStatus.APPROVED
    )
    val descriptor = catalog.find(command.toolKey)?.descriptor
    val sideEffecting = dispatchGuard.isMutatingScreenAction(
        command.toolKey,
        command.normalizedArgumentsJson
    ) || (
        !dispatchGuard.isReadOnlyOrNavScreenAction(
            command.toolKey,
            command.normalizedArgumentsJson
        ) && descriptor != null && descriptor.sideEffect != AgentToolSideEffect.READ_ONLY
        )
    val preSig = dispatchGuard.currentPageSignature(currentRun.runId)
    val preDispatch = if (alreadyDispatched) {
        UnifiedPreDispatchDecision.Allow
    } else {
        dispatchGuard.checkPreDispatch(
            request = UnifiedPreDispatchRequest(
                runId = currentRun.runId,
                taskId = task.taskId,
                expectedRevision = currentRun.revision,
                toolKey = command.toolKey,
                normalizedArgumentsJson = command.normalizedArgumentsJson,
                sideEffecting = sideEffecting,
                expectedEpoch = currentRun.epoch
            ),
            readRun = { runId -> journal.readRun(runId)?.run }
        )
    }
    if (preDispatch is UnifiedPreDispatchDecision.Block) {
        val isRunBarrierBlock =
            preDispatch.reason == UnifiedDispatchBlockReason.RUN_NOT_FOUND ||
                preDispatch.reason == UnifiedDispatchBlockReason.RUN_IDENTITY_MISMATCH ||
                preDispatch.reason == UnifiedDispatchBlockReason.RUN_STALE_REVISION ||
                preDispatch.reason == UnifiedDispatchBlockReason.RUN_NOT_DISPATCHABLE
        val shouldEmitBlockedEvent =
            preDispatch.reason != UnifiedDispatchBlockReason.RUN_NOT_FOUND &&
                preDispatch.reason != UnifiedDispatchBlockReason.RUN_IDENTITY_MISMATCH &&
                preDispatch.reason != UnifiedDispatchBlockReason.RUN_STALE_REVISION
        try {
            toolLedger.markTerminal(
                invocationId = command.invocationId,
                status = ToolInvocationStatus.NOT_EXECUTED,
                possibleSideEffects = false,
                resultRef = null,
                atMillis = wallClockMillis()
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            // Best-effort durable close; fail-closed observation still records NOT_EXECUTED.
        }
        if (shouldEmitBlockedEvent) {
            currentRun = try {
                appendEvent(
                    currentRun,
                    AgentEventTypes.TOOL_RESULT,
                    AgentToolLifecycle.notExecutedSummary(
                        codec,
                        command.toolKey,
                        AgentToolResultStatus.NOT_EXECUTED,
                        preDispatch.errorCode
                    ),
                    command.invocationId
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (rejected: AgentJournalRejectedException) {
                if (!isRunBarrierBlock) throw rejected
                currentRun
            }
        }
        val blockedObs = toolObservation(
            status = AgentToolResultStatus.NOT_EXECUTED,
            summary = preDispatch.safeMessage,
            errorCode = preDispatch.errorCode
        )
        entries += AgentTranscriptEntry.ToolResult(
            invocationId = command.invocationId,
            callHash = decision.callHash,
            toolKey = command.toolKey,
            result = command.providerCallId?.let { callId ->
                nativeResultObservation(callId, blockedObs)
            } ?: blockedObs,
            providerCallId = command.providerCallId
        )
        val nextStep = stepIndex + 1
        return if (isRunBarrierBlock) {
            ApprovalResumeOutcome.Terminal(
                AgentLoopResult.Paused(
                    run = currentRun.copy(spentBudget = spent),
                    transcript = transcript(entries, nextStep, repairs),
                    reason = AgentPauseReason.USER_REQUESTED,
                    error = preDispatch.toAgentError(currentRun.runId)
                )
            )
        } else {
            ApprovalResumeOutcome.Continue(currentRun.copy(spentBudget = spent), spent, nextStep)
        }
    }

    if (!alreadyDispatched) {
        spent = budgetPolicy.chargeToolInvocation(spent)
    }
    val outcome = AgentToolExecutionPipeline(
        toolLedger = toolLedger,
        clock = clock,
        codec = codec,
        catalog = catalog,
        deviceResourceKeys = deviceResourceKeys,
        wallClockMillis = wallClockMillis
    ).execute(
        authorization = decision.authorization,
        run = currentRun.copy(spentBudget = spent),
        task = task,
        stepIndex = stepIndex,
        emit = { eventRun, type, summary, invocationId ->
            appendEvent(eventRun, type, summary, invocationId)
        },
        readRun = { runId -> journal.readRun(runId)?.run }
    )
    val post = dispatchGuard.recordPostDispatch(
        runId = outcome.run.runId,
        toolKey = command.toolKey,
        normalizedArgumentsJson = command.normalizedArgumentsJson,
        result = outcome.result,
        sideEffecting = sideEffecting,
        preDispatchPageSignature = preSig
    )
    val runAfterDirective = if (post.shouldEmitDirectiveEvent()) {
        appendEvent(
            outcome.run,
            GUI_CONTROL_DIRECTIVE_EVENT_TYPE,
            directiveEventSummary(codec, command.toolKey, post),
            command.invocationId
        )
    } else {
        outcome.run
    }
    currentRun = runAfterDirective.copy(spentBudget = spent)
    val enrichedObs = enrichObservationWithDirective(toObservation(outcome.result), post)
    val providerCallId = command.providerCallId
    entries += AgentTranscriptEntry.ToolResult(
        invocationId = command.invocationId,
        callHash = decision.callHash,
        toolKey = command.toolKey,
        result = providerCallId?.let { callId ->
            nativeResultObservation(callId, enrichedObs)
        } ?: enrichedObs,
        providerCallId = providerCallId
    )
    val nextStep = stepIndex + 1
    if (alreadyDispatched) {
        return ApprovalResumeOutcome.Continue(currentRun, spent, nextStep)
    }
    return when {
        outcome.result.status == AgentToolResultStatus.UNKNOWN ||
            post.directive == GuiControlDirective.NEEDS_REVIEW ||
            post.verificationReport.status == AgentTaskVerificationStatus.UNKNOWN_SIDE_EFFECT ->
            ApprovalResumeOutcome.Terminal(
                AgentLoopResult.NeedsReview(
                    run = currentRun,
                    transcript = transcript(entries, nextStep, repairs),
                    error = unknownToolResultError(currentRun, outcome.result)
                )
            )
        post.directive == GuiControlDirective.PAUSE_TAKEOVER ->
            ApprovalResumeOutcome.Terminal(
                AgentLoopResult.Paused(
                    run = currentRun,
                    transcript = transcript(entries, nextStep, repairs),
                    reason = AgentPauseReason.USER_REQUESTED,
                    error = takeoverRequiredError(currentRun, outcome.result)
                )
            )
        post.directive == GuiControlDirective.NEEDS_USER_DISAMBIGUATION ->
            ApprovalResumeOutcome.Terminal(
                AgentLoopResult.Paused(
                    run = currentRun,
                    transcript = transcript(entries, nextStep, repairs),
                    reason = AgentPauseReason.USER_REQUESTED,
                    error = targetAmbiguousError(currentRun, outcome.result)
                )
            )
        else -> ApprovalResumeOutcome.Continue(currentRun, spent, nextStep)
    }
}
