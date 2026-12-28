package com.muyuchat.mca.agent.gui

import com.muyuchat.core.agent.contract.AgentGoalEvidence
import com.muyuchat.core.agent.contract.AgentGoalKind
import com.muyuchat.core.agent.contract.AgentGoalSpec
import com.muyuchat.core.agent.runtime.run.AgentGoalCompletionJudge
import com.muyuchat.core.agent.runtime.run.AgentGoalJudgeInput
import com.muyuchat.mca.agent.tools.ActionVerificationStatus
import com.muyuchat.mca.agent.tools.AgentScreenPageTracker
import com.muyuchat.mca.agent.tools.AgentScreenRegionAnalyzer
import com.muyuchat.mca.agent.tools.AgentScreenTargetResolver
import com.muyuchat.mca.agent.tools.GuiActionOutcome
import com.muyuchat.mca.agent.tools.ScreenMatchKind
import com.muyuchat.mca.agent.tools.ScreenPageSnapshot
import com.muyuchat.mca.agent.tools.ScreenTarget
import com.muyuchat.mca.agent.tools.TargetResolutionResult
import org.json.JSONObject

/**
 * Independent L2 fast GUI autonomous engine running INSIDE the single `AgentRunOwner`.
 *
 * Every action is emitted through [GuiStepDispatcher] so identity, interjection, permission,
 * approval, ledger, and GUI dispatch guard invariants remain identical to the L3 model loop.
 * Never performs blind clicks on ambiguous/sensitive controls, stops repeating after 2 failures,
 * escalates cleanly on the 3rd failure or ambiguity, and handles all 9 [GuiActionOutcome] states.
 * Production should inject `DshA11yController.awaitPageChange` into [pageChangeWaiter] so page
 * transition waits are event-driven rather than relying on a fixed fallback delay.
 */
class AgentL2GuiEngine(
    private val dispatcher: GuiStepDispatcher,
    private val pathCache: AgentGuiPathCache = AgentGuiPathCache(),
    private val verifier: AgentSemanticPostconditionVerifier = AgentSemanticPostconditionVerifier,
    private val interjectionCheck: () -> Boolean = { false },
    private val permissionGrantedProvider: () -> Boolean = { true },
    private val optionalExtractFallback: (suspend (goal: String, rawScreenText: String) -> String?)? = null,
    private val onProgress: (subGoal: GuiSubGoal, stepIndex: Int, activeApp: String?) -> Unit = { _, _, _ -> },
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val pageChangeWaiter: (suspend (afterPackage: String, afterWindowId: Int, timeoutMillis: Long) -> Boolean)? = null
) {
    private data class AttemptKey(val subGoalId: String, val targetKey: String, val pageSignature: String)

    private data class InternalOutcome(
        val result: GuiExecutionResult,
        val latestObs: GuiObservationSnapshot?,
        val verifiedSubGoalIds: List<String>,
        val executedStepSummaries: List<String>,
        val hadSideEffects: Boolean,
        val batchAwaitingContinuation: Boolean = false
    )

    private data class NextPlanPrep(
        val nextPlan: GuiTaskPlan,
        val nextObs: GuiObservationSnapshot?
    )

    /**
     * Executes [initialPlan] and optionally performs bounded partial replanning when a safe
     * [GuiExecutionResult.EscalateToL3] occurs without side effects, plus bounded incremental
     * continuation when [isIncompletePlan] reports more sub-goals remain after a batch completes.
     * Verified sub-goals are never replayed, [explicitSurfaceOverride] (or the active plan's
     * surface) is never overridden by model replans, and total steps/LLM calls stay bounded by
     * [initialPlan].
     */
    suspend fun executeWithReplanning(
        initialPlan: GuiTaskPlan,
        replanGenerator: (suspend (GuiReplanRequest) -> GuiPlanParseResult?)? = null,
        maxReplans: Int = 1,
        explicitSurfaceOverride: String? = null,
        continuationGenerator: (suspend (GuiReplanRequest) -> GuiPlanParseResult?)? = null,
        isIncompletePlan: ((GuiTaskPlan, GuiObservationSnapshot?, List<String>) -> Boolean)? = null,
        maxContinuations: Int = DEFAULT_MAX_CONTINUATIONS
    ): GuiExecutionResult {
        val lockedSurface = explicitSurfaceOverride?.trim()?.takeIf { it.isNotEmpty() }
        var currentPlan = if (lockedSurface != null && initialPlan.surfaceHint != lockedSurface) {
            initialPlan.copy(surfaceHint = lockedSurface)
        } else {
            initialPlan
        }
        var carriedObs: GuiObservationSnapshot? = null
        val verifiedIds = LinkedHashSet<String>()
        val executedSummaries = mutableListOf<String>()
        val collectedEvidence = mutableListOf<String>()
        var totalSteps = 0
        var totalLlmCalls = 0
        var anySideEffects = false
        var replansUsed = 0
        var continuationsUsed = 0
        val effectiveSurface = lockedSurface ?: initialPlan.surfaceHint
        val useVirtualRoot = effectiveSurface == "virtual_screen"
        val rootScreenToolKey = if (useVirtualRoot) "device.virtual_screen" else "device.screen"

        while (true) {
            val canReplanBeforeAttempt = replanGenerator != null &&
                replansUsed < maxReplans &&
                !anySideEffects &&
                totalLlmCalls < initialPlan.maxLlmCalls &&
                (initialPlan.maxSteps - totalSteps) > 0
            val outcome = executeInternal(
                plan = currentPlan,
                initialObservation = carriedObs,
                baseStepIndex = totalSteps,
                deferGoalCheckToCaller = (isIncompletePlan != null),
                canReplanOnMiss = canReplanBeforeAttempt
            )
            val latestObs = outcome.latestObs
            when (val result = outcome.result) {
                is GuiExecutionResult.Completed -> {
                    verifiedIds += outcome.verifiedSubGoalIds
                    executedSummaries += outcome.executedStepSummaries
                    collectedEvidence += result.evidence
                    totalSteps += result.stepsExecuted
                    totalLlmCalls += result.llmCallsUsed
                    anySideEffects = anySideEffects || outcome.hadSideEffects

                    val completed = result.copy(
                        evidence = collectedEvidence.distinct(),
                        stepsExecuted = totalSteps,
                        llmCallsUsed = totalLlmCalls
                    )
                    val goalSpec = AgentGoalEvidenceVerifier.inferGoalSpec(
                        goal = initialPlan.goal,
                        expectedSurface = lockedSurface ?: initialPlan.surfaceHint,
                        plan = initialPlan
                    )
                    val (goalVerified, verifiedGoalEvidence) = if (goalSpec != null) {
                        val ev = if (latestObs != null &&
                            (goalSpec.kind == AgentGoalKind.INSPECT || goalSpec.kind == AgentGoalKind.LIST) &&
                            collectedEvidence.isEmpty()
                        ) {
                            AgentL2GuiExtractors.extractReadOnlyDetailEvidence(
                                latestObs,
                                goalSpec,
                                initialPlan.targetPackage,
                                nowMillis()
                            )
                        } else {
                            AgentGoalEvidenceVerifier.extractEvidence(
                                spec = goalSpec,
                                obs = latestObs,
                                extractedEvidence = collectedEvidence,
                                expectedPackage = initialPlan.targetPackage,
                                observedAtMillis = nowMillis()
                            )
                        }
                        val ok = com.muyuchat.core.agent.runtime.run.AgentGoalCompletionJudge.evaluate(
                            com.muyuchat.core.agent.runtime.run.AgentGoalJudgeInput(
                                goal = goalSpec,
                                evidence = ev,
                                unknownEffect = anySideEffects
                            )
                        ).canClaimCompleted
                        ok to ev
                    } else {
                        false to emptyList()
                    }
                    // R03.3: if the user's goal is already verified with no pending side effects,
                    // ignore spurious more=true flags and finish cleanly with grounded readout.
                    if (goalVerified && !anySideEffects) {
                        val groundedText = if (goalSpec != null && verifiedGoalEvidence.isNotEmpty() &&
                            verifiedGoalEvidence.any { !completed.finalText.contains(it.typedValue) }
                        ) {
                            formatVerifiedEvidence(goalSpec, verifiedGoalEvidence, buildNodeSummary(latestObs))
                        } else {
                            completed.finalText
                        }
                        return completed.copy(
                            finalText = groundedText,
                            evidence = (collectedEvidence + verifiedGoalEvidence.map {
                                "${it.subject}.${it.field}=${it.typedValue} (${it.sourceRef})"
                            }).distinct()
                        )
                    }

                    val incomplete = outcome.batchAwaitingContinuation ||
                        isIncompletePlan?.invoke(currentPlan, latestObs, verifiedIds.toList()) == true
                    if (!incomplete) {
                        val endGoalSpec = AgentGoalEvidenceVerifier.inferGoalSpec(
                            goal = initialPlan.goal,
                            expectedSurface = effectiveSurface,
                            plan = initialPlan
                        )
                        // X07: verify the user's goal before returning Completed from any batch.
                        if (endGoalSpec != null && !goalVerified && !anySideEffects) {
                            val postNav = tryBoundedReadOnlyPostNavExtraction(
                                goalSpec = endGoalSpec,
                                screenToolKey = rootScreenToolKey,
                                useVirtual = useVirtualRoot,
                                latestObs = latestObs,
                                expectedPackage = initialPlan.targetPackage,
                                canObserve = totalSteps < initialPlan.maxSteps && !interjectionCheck(),
                                nextStepIdx = totalSteps,
                                executedSummaries = executedSummaries,
                                onStepUsed = { totalSteps += 1 }
                            )
                            if (postNav.verifiedEvidence.isNotEmpty()) {
                                val summaryText = formatVerifiedEvidence(
                                    endGoalSpec,
                                    postNav.verifiedEvidence,
                                    buildNodeSummary(postNav.observation)
                                )
                                return completed.copy(
                                    finalText = summaryText,
                                    evidence = (collectedEvidence + postNav.verifiedEvidence.map {
                                        "${it.subject}.${it.field}=${it.typedValue} (${it.sourceRef})"
                                    }).distinct(),
                                    stepsExecuted = totalSteps,
                                    llmCallsUsed = totalLlmCalls
                                )
                            }
                            if (collectedEvidence.isEmpty() || endGoalSpec.kind == AgentGoalKind.INSPECT || endGoalSpec.kind == AgentGoalKind.LIST) {
                                val obsAfter = postNav.observation ?: latestObs
                                return GuiExecutionResult.EscalateToL3(
                                    reason = "missing_goal_evidence:${postNav.missingFields.ifEmpty { endGoalSpec.requiredFields }.joinToString(",")}",
                                    verifiedStepsSummary = if (verifiedIds.isEmpty()) "none" else verifiedIds.joinToString(" -> "),
                                    lastObservation = obsAfter?.rawText.orEmpty().take(500),
                                    verifiedSubGoalIds = verifiedIds.toList(),
                                    executedStepSummaries = executedSummaries.toList(),
                                    lastPackageName = obsAfter?.packageName.orEmpty(),
                                    lastPageSignature = obsAfter?.let(::sigOf).orEmpty(),
                                    lastNodeSummary = buildNodeSummary(obsAfter),
                                    remainingSubGoals = emptyList(),
                                    stepsExecuted = totalSteps,
                                    llmCallsUsed = totalLlmCalls,
                                    hadSideEffects = anySideEffects
                                )
                            }
                        }
                        return completed
                    }

                    val remainingSteps = initialPlan.maxSteps - totalSteps
                    val blockReason = when {
                        continuationGenerator == null -> "continuation_unavailable"
                        continuationsUsed >= maxContinuations -> "continuation_limit_reached"
                        anySideEffects -> "continuation_blocked_side_effects"
                        totalLlmCalls >= initialPlan.maxLlmCalls -> "continuation_llm_budget_exhausted"
                        remainingSteps <= 0 -> "continuation_step_budget_exhausted"
                        else -> null
                    }
                    if (blockReason != null) {
                        return GuiExecutionResult.EscalateToL3(
                            reason = blockReason,
                            verifiedStepsSummary = if (verifiedIds.isEmpty()) "none" else verifiedIds.joinToString(" -> "),
                            lastObservation = latestObs?.rawText.orEmpty().take(500),
                            verifiedSubGoalIds = verifiedIds.toList(),
                            executedStepSummaries = executedSummaries.toList(),
                            lastPackageName = latestObs?.packageName.orEmpty(),
                            lastPageSignature = latestObs?.let(::sigOf).orEmpty(),
                            lastNodeSummary = buildNodeSummary(latestObs),
                            remainingSubGoals = emptyList(),
                            stepsExecuted = totalSteps,
                            llmCallsUsed = totalLlmCalls,
                            hadSideEffects = anySideEffects
                        )
                    }
                    if (interjectionCheck()) {
                        return GuiExecutionResult.Paused("INTERJECTED", "收到新的用户指令，已暂停快速执行。")
                    }

                    val request = GuiReplanRequest(
                        plan = currentPlan,
                        verifiedSubGoalIds = verifiedIds.toList(),
                        failedReason = "incremental_continuation",
                        latestObservation = latestObs,
                        executedStepSummaries = executedSummaries.toList(),
                        hadSideEffects = anySideEffects,
                        remainingSubGoalIds = emptyList()
                    )
                    val parsed = continuationGenerator?.invoke(request)
                    val prep = parsed?.let {
                        prepareNextPlan(
                            currentPlan = currentPlan,
                            parsed = it,
                            verifiedIds = verifiedIds,
                            lockedSurface = lockedSurface,
                            latestObs = latestObs,
                            failedReason = null,
                            remainingSteps = remainingSteps,
                            nextLlmBudget = (initialPlan.maxLlmCalls - (totalLlmCalls + 1)).coerceAtLeast(0),
                            idPrefix = "ct${continuationsUsed + 1}_"
                        )
                    }
                    if (prep == null) {
                        val failReason = when (parsed) {
                            null -> "continuation_empty"
                            is GuiPlanParseResult.Rejected -> "continuation_rejected:${parsed.code}"
                            is GuiPlanParseResult.Accepted -> "continuation_no_new_steps"
                        }
                        return GuiExecutionResult.EscalateToL3(
                            reason = failReason,
                            verifiedStepsSummary = if (verifiedIds.isEmpty()) "none" else verifiedIds.joinToString(" -> "),
                            lastObservation = latestObs?.rawText.orEmpty().take(500),
                            verifiedSubGoalIds = verifiedIds.toList(),
                            executedStepSummaries = executedSummaries.toList(),
                            lastPackageName = latestObs?.packageName.orEmpty(),
                            lastPageSignature = latestObs?.let(::sigOf).orEmpty(),
                            lastNodeSummary = buildNodeSummary(latestObs),
                            remainingSubGoals = emptyList(),
                            stepsExecuted = totalSteps,
                            llmCallsUsed = totalLlmCalls,
                            hadSideEffects = anySideEffects
                        )
                    }

                    continuationsUsed += 1
                    totalLlmCalls += 1
                    carriedObs = prep.nextObs
                    currentPlan = prep.nextPlan
                }
                is GuiExecutionResult.Paused,
                is GuiExecutionResult.NeedsReview,
                is GuiExecutionResult.Failed -> return result
                is GuiExecutionResult.EscalateToL3 -> {
                    verifiedIds += result.verifiedSubGoalIds
                    executedSummaries += result.executedStepSummaries
                    totalSteps += result.stepsExecuted
                    totalLlmCalls += result.llmCallsUsed
                    anySideEffects = anySideEffects || result.hadSideEffects || outcome.hadSideEffects

                    val escalated = result.copy(
                        verifiedStepsSummary = if (verifiedIds.isEmpty()) "none" else verifiedIds.joinToString(" -> "),
                        verifiedSubGoalIds = verifiedIds.toList(),
                        executedStepSummaries = executedSummaries.toList(),
                        stepsExecuted = totalSteps,
                        llmCallsUsed = totalLlmCalls,
                        hadSideEffects = anySideEffects
                    )
                    val remainingSteps = initialPlan.maxSteps - totalSteps
                    val canReplan = replanGenerator != null &&
                        replansUsed < maxReplans &&
                        !anySideEffects &&
                        totalLlmCalls < initialPlan.maxLlmCalls &&
                        remainingSteps > 0
                    if (!canReplan) return escalated
                    if (interjectionCheck()) {
                        return GuiExecutionResult.Paused("INTERJECTED", "收到新的用户指令，已暂停快速执行。")
                    }

                    val request = GuiReplanRequest(
                        plan = currentPlan,
                        verifiedSubGoalIds = verifiedIds.toList(),
                        failedReason = result.reason,
                        latestObservation = latestObs,
                        executedStepSummaries = executedSummaries.toList(),
                        hadSideEffects = anySideEffects,
                        remainingSubGoalIds = result.remainingSubGoals
                    )
                    val parsed = replanGenerator.invoke(request) ?: return escalated
                    val prep = prepareNextPlan(
                        currentPlan = currentPlan,
                        parsed = parsed,
                        verifiedIds = verifiedIds,
                        lockedSurface = lockedSurface,
                        latestObs = latestObs,
                        failedReason = result.reason,
                        remainingSteps = remainingSteps,
                        nextLlmBudget = (initialPlan.maxLlmCalls - (totalLlmCalls + 1)).coerceAtLeast(0),
                        idPrefix = "rp${replansUsed + 1}_"
                    ) ?: return escalated

                    replansUsed += 1
                    totalLlmCalls += 1
                    carriedObs = prep.nextObs
                    currentPlan = prep.nextPlan
                }
            }
        }
    }

    private fun prepareNextPlan(
        currentPlan: GuiTaskPlan,
        parsed: GuiPlanParseResult,
        verifiedIds: Set<String>,
        lockedSurface: String?,
        latestObs: GuiObservationSnapshot?,
        failedReason: String?,
        remainingSteps: Int,
        nextLlmBudget: Int,
        idPrefix: String = "rp_"
    ): NextPlanPrep? {
        if (parsed !is GuiPlanParseResult.Accepted) return null
        val isCompactReplan = parsed.planned.plan.skillId.startsWith("compact_v2_")
        val currentPkg = latestObs?.packageName.orEmpty()
        val filteredSubGoals = if (isCompactReplan) {
            // Compact v=2 replans always renumber steps s1, s2, ... from scratch; dropping by
            // colliding ID silently discarded accepted replans. Skip only redundant launches to
            // the already-foreground package and assign collision-free prefixed IDs.
            parsed.planned.plan.subGoals.mapNotNull { sg ->
                val redundantLaunch = sg.actionKind is GuiActionKind.LaunchApp &&
                    currentPkg.isNotBlank() &&
                    sg.actionKind.packageOrName.equals(currentPkg, ignoreCase = true)
                if (redundantLaunch) null else sg.copy(id = "$idPrefix${sg.id}".take(48))
            }
        } else {
            parsed.planned.plan.subGoals.filterNot { it.id in verifiedIds }
        }
        if (filteredSubGoals.isEmpty()) return null
        val resolvedSurface = lockedSurface ?: currentPlan.surfaceHint ?: parsed.planned.plan.surfaceHint
        val nextPlan = parsed.planned.plan.copy(
            skillId = parsed.planned.plan.skillId.ifBlank { currentPlan.skillId },
            targetPackage = parsed.planned.plan.targetPackage ?: currentPlan.targetPackage,
            surfaceHint = resolvedSurface,
            subGoals = filteredSubGoals,
            maxSteps = minOf(parsed.planned.plan.maxSteps, remainingSteps),
            maxLlmCalls = nextLlmBudget
        )
        val nextObs = if (isObservationReusable(latestObs, currentPlan, nextPlan, failedReason)) latestObs else null
        return NextPlanPrep(nextPlan = nextPlan, nextObs = nextObs)
    }

    private fun isObservationReusable(
        obs: GuiObservationSnapshot?,
        fromPlan: GuiTaskPlan,
        toPlan: GuiTaskPlan,
        failedReason: String?
    ): Boolean {
        if (obs == null) return false
        if (failedReason != null && failedReason.startsWith("stale_screen")) return false
        val fromVirtual = fromPlan.surfaceHint == "virtual_screen"
        val toVirtual = toPlan.surfaceHint == "virtual_screen"
        if (fromVirtual != toVirtual) return false
        if (!toVirtual && obs.displayId != 0) return false
        if (toVirtual && !obs.hostsTasks) return false
        if (obs.packageName.isBlank() && obs.nodes.isEmpty() && obs.rawText.isBlank()) return false
        return true
    }

    suspend fun execute(plan: GuiTaskPlan): GuiExecutionResult = executeInternal(plan).result

    private suspend fun executeInternal(
        plan: GuiTaskPlan,
        initialObservation: GuiObservationSnapshot? = null,
        baseStepIndex: Int = 0,
        deferGoalCheckToCaller: Boolean = false,
        canReplanOnMiss: Boolean = false
    ): InternalOutcome {
        val useVirtual = plan.surfaceHint == "virtual_screen"
        val screenToolKey = if (useVirtual) "device.virtual_screen" else "device.screen"
        var stepsExecuted = 0
        fun nextStepIndex(): Int = baseStepIndex + stepsExecuted++
        var llmCallsUsed = 0
        var latestObs: GuiObservationSnapshot? = initialObservation
        var latestToolDataJson = ""
        val verifiedSteps = mutableListOf<String>()
        val executedStepSummaries = mutableListOf<String>()
        var hadSideEffects = false
        val collectedEvidence = mutableListOf<String>()
        val noProgressCounts = LinkedHashMap<AttemptKey, Int>()
        val labelTapCounts = LinkedHashMap<Pair<String, String>, Int>()
        val recentSignatures = ArrayDeque<String>()
        var cycleEscalatedOnce = false
        var finalSummaryOverride: String? = null
        fun canReplanNow(): Boolean = canReplanOnMiss && !hadSideEffects

        fun recordSig(sig: String) {
            if (sig.isBlank()) return
            if (recentSignatures.size >= MAX_SIG_HISTORY) recentSignatures.removeFirst()
            recentSignatures.addLast(sig)
        }

        fun updateLatestObs(obs: GuiObservationSnapshot, recordSignature: Boolean = true) {
            val prev = latestObs
            if (prev != null && prev.displayId != obs.displayId) {
                recentSignatures.clear()
            }
            latestObs = obs
            if (recordSignature) recordSig(sigOf(obs))
        }

        initialObservation?.let { recordSig(sigOf(it)) }

        fun hasCycle(beforeSig: String, afterSig: String): Boolean {
            if (beforeSig.isBlank() || afterSig.isBlank() || beforeSig == afterSig) return false
            val dropLast = recentSignatures.size - 1
            return dropLast > 0 && (0 until dropLast).any { recentSignatures[it] == afterSig }
        }

        fun verifiedSummary(): String =
            if (verifiedSteps.isEmpty()) "none" else verifiedSteps.joinToString(" -> ")

        fun escalate(reason: String, obsOverride: GuiObservationSnapshot? = latestObs): GuiExecutionResult.EscalateToL3 {
            val verifiedSet = verifiedSteps.toSet()
            val remaining = plan.subGoals.map { it.id }.filterNot { it in verifiedSet }
            return GuiExecutionResult.EscalateToL3(
                reason = reason,
                verifiedStepsSummary = verifiedSummary(),
                lastObservation = obsOverride?.rawText.orEmpty().take(500),
                verifiedSubGoalIds = verifiedSteps.toList(),
                executedStepSummaries = executedStepSummaries.toList(),
                lastPackageName = obsOverride?.packageName.orEmpty(),
                lastPageSignature = obsOverride?.let(::sigOf).orEmpty(),
                lastNodeSummary = buildNodeSummary(obsOverride),
                remainingSubGoals = remaining,
                stepsExecuted = stepsExecuted,
                llmCallsUsed = llmCallsUsed,
                hadSideEffects = hadSideEffects
            )
        }

        fun terminal(result: GuiExecutionResult, awaitingContinuation: Boolean = false): InternalOutcome = InternalOutcome(
            result = result,
            latestObs = latestObs,
            verifiedSubGoalIds = verifiedSteps.toList(),
            executedStepSummaries = executedStepSummaries.toList(),
            hadSideEffects = hadSideEffects,
            batchAwaitingContinuation = awaitingContinuation
        )

        suspend fun scrollFresh(
            subGoalId: String,
            forward: Boolean,
            beforeObs: GuiObservationSnapshot,
            targetHints: List<String> = emptyList(),
            regionHint: String? = null
        ): ScrollOnceResult {
            val first = scrollOnce(screenToolKey, useVirtual, forward, subGoalId, nextStepIndex(), beforeObs, targetHints, regionHint, ::escalate)
            if (first !is ScrollOnceResult.StaleScreen) return first
            if (stepsExecuted >= plan.maxSteps) {
                return ScrollOnceResult.Terminal(escalate("scroll_failed:${first.errorCode}", beforeObs))
            }
            return when (val o = observe(screenToolKey, useVirtual, "${subGoalId}_reobs", nextStepIndex(), ::escalate)) {
                is ObserveResult.Ok -> {
                    updateLatestObs(o.obs, recordSignature = false)
                    when (val second = scrollOnce(screenToolKey, useVirtual, forward, subGoalId, nextStepIndex(), o.obs, targetHints, regionHint, ::escalate)) {
                        is ScrollOnceResult.StaleScreen ->
                            ScrollOnceResult.Terminal(escalate("scroll_failed:${second.errorCode}", o.obs))
                        else -> second
                    }
                }
                is ObserveResult.Terminal -> ScrollOnceResult.Terminal(o.result)
            }
        }

        for (rawGoal in plan.subGoals) {
            if (interjectionCheck()) {
                return terminal(GuiExecutionResult.Paused("INTERJECTED", "收到新的用户指令，已暂停快速执行。"))
            }
            val subGoal = rawGoal.copy(status = GuiSubGoalStatus.IN_PROGRESS)
            onProgress(subGoal, baseStepIndex + stepsExecuted, latestObs?.packageName ?: plan.targetPackage)
            if (stepsExecuted >= plan.maxSteps) {
                return terminal(escalate("step_budget_exhausted"))
            }

            when (val kind = subGoal.actionKind) {
                is GuiActionKind.DeviceStatusQuery,
                is GuiActionKind.WorkspaceList,
                is GuiActionKind.WorkspaceReadText -> {
                    val (toolKey, args, goalText) = simpleToolCall(kind)
                    executedStepSummaries += "${subGoal.id}:$goalText"
                    val res = dispatcher.dispatch(GuiStepRequest(subGoal.id, toolKey, args, null, false, goalText, nextStepIndex()))
                    when (val mapped = handleDirectOutcome(res, ::escalate)) {
                        is StepDecision.Ok -> {
                            latestToolDataJson = mapped.response.dataJson
                            verifiedSteps += subGoal.id
                            if (kind is GuiActionKind.DeviceStatusQuery) collectedEvidence += mapped.response.summary
                            if (kind is GuiActionKind.WorkspaceReadText) collectedEvidence += kind.path
                        }
                        is StepDecision.Terminal -> return terminal(mapped.result)
                    }
                }

                is GuiActionKind.LaunchApp -> {
                    val args = if (useVirtual) JSONObject().put("action", "open").put("pkg", kind.packageOrName).toString()
                    else JSONObject().put("action", "launch").put("text", kind.packageOrName).toString()
                    val expected = (subGoal.postcondition as? GuiPostcondition.ScreenCondition)?.condition
                    if (subGoal.isSideEffecting) hadSideEffects = true
                    executedStepSummaries += "${subGoal.id}:launch ${kind.packageOrName}"
                    val res = dispatcher.dispatch(GuiStepRequest(subGoal.id, screenToolKey, args, expected, subGoal.isSideEffecting, "launch ${kind.packageOrName}", nextStepIndex()))
                    when (val mapped = handleDirectOutcome(res, ::escalate)) {
                        is StepDecision.Ok -> {
                            val obs = mapped.response.observation
                            if ((obs != null && !obs.hostsTasks) || mapped.response.dataJson.contains("\"hostsTasks\":false")) {
                                return terminal(GuiExecutionResult.Failed("VIRTUAL_SCREEN_NO_TASK_HOSTING", "当前后台虚拟屏不能承载应用任务，请切换到主屏或重新配置虚拟屏。"))
                            }
                            if (obs != null) updateLatestObs(obs)
                            verifiedSteps += subGoal.id
                            if (mapped.response.guiMeta?.outcome == GuiActionOutcome.STALE_SCREEN &&
                                stepsExecuted < plan.maxSteps
                            ) {
                                when (val o = observe(screenToolKey, useVirtual, "${subGoal.id}_post_launch_obs", nextStepIndex(), ::escalate)) {
                                    is ObserveResult.Ok -> {
                                        updateLatestObs(o.obs)
                                        executedStepSummaries += "${subGoal.id}:post_launch_obs"
                                    }
                                    is ObserveResult.Terminal -> return terminal(o.result)
                                }
                            }
                        }
                        is StepDecision.Terminal -> return terminal(mapped.result)
                    }
                }

                is GuiActionKind.ObserveScreen -> when (val o = observe(screenToolKey, useVirtual, subGoal.id, nextStepIndex(), ::escalate)) {
                    is ObserveResult.Ok -> {
                        updateLatestObs(o.obs); verifiedSteps += subGoal.id
                        executedStepSummaries += "${subGoal.id}:observe"
                    }
                    is ObserveResult.Terminal -> return terminal(o.result)
                }

                is GuiActionKind.InputText -> {
                    val safeGoal = if (kind.value.isNotEmpty()) "input text (len=${kind.value.length})" else "input text"
                    val args = JSONObject().put("action", "input").put("text", kind.value).toString()
                    val isMutating = subGoal.isSideEffecting || kind.isSensitive
                    if (isMutating) hadSideEffects = true
                    executedStepSummaries += "${subGoal.id}:$safeGoal"
                    val res = dispatcher.dispatch(GuiStepRequest(subGoal.id, screenToolKey, args, null, isMutating, safeGoal, nextStepIndex()))
                    when (val mapped = handleDirectOutcome(res, ::escalate)) {
                        is StepDecision.Ok -> { mapped.response.observation?.let { updateLatestObs(it, recordSignature = false) }; verifiedSteps += subGoal.id }
                        is StepDecision.Terminal -> return terminal(mapped.result)
                    }
                }

                is GuiActionKind.Scroll -> {
                    val baseObs = latestObs ?: when (val o = observe(screenToolKey, useVirtual, "${subGoal.id}_obs", nextStepIndex(), ::escalate)) {
                        is ObserveResult.Ok -> o.obs.also { updateLatestObs(it, recordSignature = false) }
                        is ObserveResult.Terminal -> return terminal(o.result)
                    }
                    executedStepSummaries += "${subGoal.id}:scroll_${if (kind.forward) "down" else "up"}"
                    when (val out = scrollFresh(subGoal.id, kind.forward, baseObs, subGoal.targetHints, null)) {
                        is ScrollOnceResult.Ok -> { updateLatestObs(out.obs, recordSignature = false); verifiedSteps += subGoal.id }
                        is ScrollOnceResult.NoScrollable -> return terminal(escalate("scroll_not_available:${subGoal.id}", baseObs))
                        is ScrollOnceResult.StaleScreen -> return terminal(escalate("scroll_failed:${out.errorCode}", baseObs))
                        is ScrollOnceResult.Terminal -> return terminal(out.result)
                    }
                }

                is GuiActionKind.NavigateBack -> {
                    val args = if (useVirtual) """{"action":"key","key":"BACK"}""" else """{"action":"back"}"""
                    executedStepSummaries += "${subGoal.id}:back"
                    val res = dispatcher.dispatch(GuiStepRequest(subGoal.id, screenToolKey, args, null, false, "navigate back", nextStepIndex()))
                    when (val mapped = handleDirectOutcome(res, ::escalate)) {
                        is StepDecision.Ok -> { mapped.response.observation?.let { updateLatestObs(it, recordSignature = false) }; verifiedSteps += subGoal.id }
                        is StepDecision.Terminal -> return terminal(mapped.result)
                    }
                }

                is GuiActionKind.TapTarget -> {
                    var currentObs = latestObs ?: when (val o = observe(screenToolKey, useVirtual, "${subGoal.id}_obs", nextStepIndex(), ::escalate)) {
                        is ObserveResult.Ok -> o.obs.also { updateLatestObs(it) }
                        is ObserveResult.Terminal -> return terminal(o.result)
                    }
                    var scrollsUsed = 0
                    var sidebarScrollsUsed = 0
                    var attempts = 0
                    var satisfied = false
                    var staleRefreshed = false
                    var triedSidebarFallback = false
                    var activeRegionHint: String? = null
                    fun isAlreadySatisfied(obs: GuiObservationSnapshot): Boolean = when (val pc = subGoal.postcondition) {
                        is GuiPostcondition.BatteryPageReached -> verifier.isAlreadyOnBatteryPage(obs, pc.alternatives)
                        is GuiPostcondition.UsageRankingVisible,
                        is GuiPostcondition.StorageInfoVisible ->
                            verifier.verify(obs, obs, pc).status == ActionVerificationStatus.SATISFIED
                        else -> false
                    }
                    if (isAlreadySatisfied(currentObs)) {
                        executedStepSummaries += "${subGoal.id}:skipped_already_visible"
                        verifiedSteps += subGoal.id
                        continue
                    }
                    while (!satisfied && attempts <= subGoal.retryBudget && stepsExecuted < plan.maxSteps) {
                        if (interjectionCheck()) {
                            return terminal(GuiExecutionResult.Paused("INTERJECTED", "收到新的用户指令，已暂停快速执行。"))
                        }
                        if (isAlreadySatisfied(currentObs)) {
                            executedStepSummaries += "${subGoal.id}:skipped_already_visible"
                            verifiedSteps += subGoal.id
                            satisfied = true
                            break
                        }
                        attempts += 1
                        val beforeSig = sigOf(currentObs)
                        val intentKey = "${plan.skillId}:${subGoal.id}"
                        val cached = pathCache.lookup(currentObs.packageName, currentObs.appVersionCode, intentKey, beforeSig, currentObs.nodes, permissionGrantedProvider())
                        val rawTarget = if (cached != null) ScreenTarget(listOf(cached.controlSemanticDesc), emptyList(), listOf(cached.controlSemanticDesc))
                        else ScreenTarget(kind.labelHints, kind.idHints, kind.descHints)

                        val candidateNodes = if (subGoal.postcondition is GuiPostcondition.UsageRankingVisible) {
                            currentObs.nodes.filterNot { node ->
                                val combined = node.text + node.desc
                                combined.contains('%') && combined.length > 4
                            }
                        } else {
                            currentObs.nodes
                        }
                        val firstPass = AgentScreenTargetResolver.disambiguate(rawTarget, candidateNodes)
                        val rawResolution = if (firstPass is TargetResolutionResult.NotFound &&
                            cached == null &&
                            subGoal.postcondition !is GuiPostcondition.UsageRankingVisible
                        ) {
                            val expandedTarget = ScreenTarget(
                                expandBilingualHints(kind.labelHints),
                                kind.idHints,
                                expandBilingualHints(kind.descHints)
                            )
                            AgentScreenTargetResolver.disambiguate(expandedTarget, candidateNodes)
                        } else {
                            firstPass
                        }
                        val resolution = if (subGoal.postcondition is GuiPostcondition.UsageRankingVisible &&
                            rawResolution is TargetResolutionResult.Unique
                        ) {
                            val candLabel = rawResolution.candidate.node.text.ifBlank { rawResolution.candidate.node.desc }.trim()
                            val isReverseShortMatch = rawResolution.candidate.kind == ScreenMatchKind.CONTAINS &&
                                candLabel.length < rawResolution.candidate.needle.length &&
                                candLabel.length <= 3
                            if (isReverseShortMatch) TargetResolutionResult.NotFound else rawResolution
                        } else {
                            rawResolution
                        }
                        when (resolution) {
                            is TargetResolutionResult.Ambiguous -> {
                                val labels = resolution.candidates.mapNotNull { it.node.text.ifBlank { it.node.desc }.takeIf(String::isNotBlank) }.take(4)
                                return terminal(GuiExecutionResult.Paused("TARGET_AMBIGUOUS", "屏幕上存在多个匹配控件（${labels.joinToString(" / ")}），为避免误点已暂停，请确认具体目标。"))
                            }
                            is TargetResolutionResult.SensitiveFiltered ->
                                return terminal(GuiExecutionResult.Paused("TAKEOVER_REQUIRED", "目标涉及敏感或密码输入框，已暂停并交由你手动操作。"))
                            TargetResolutionResult.NotFound -> {
                                if (!staleRefreshed &&
                                    stepsExecuted < plan.maxSteps &&
                                    (subGoal.postcondition is GuiPostcondition.UsageRankingVisible ||
                                        subGoal.postcondition is GuiPostcondition.StorageInfoVisible)
                                ) {
                                    // Transition frame guard: re-observe once before scrolling so delayed
                                    // two-pane renders (e.g. HyperOS PowerMainActivity) skip nonexistent taps.
                                    staleRefreshed = true
                                    if (pageChangeWaiter != null) {
                                        pageChangeWaiter.invoke(currentObs.packageName, currentObs.windowId, PAGE_CHANGE_WAIT_TIMEOUT_MS)
                                    } else {
                                        kotlinx.coroutines.delay(FALLBACK_WAIT_DELAY_MS)
                                    }
                                    when (val o = observe(screenToolKey, useVirtual, "${subGoal.id}_reobs", nextStepIndex(), ::escalate)) {
                                        is ObserveResult.Ok -> {
                                            currentObs = o.obs; updateLatestObs(o.obs)
                                            if (isAlreadySatisfied(o.obs)) {
                                                executedStepSummaries += "${subGoal.id}:skipped_already_visible_after_refresh"
                                                verifiedSteps += subGoal.id
                                                satisfied = true
                                                break
                                            }
                                            attempts -= 1
                                            continue
                                        }
                                        is ObserveResult.Terminal -> return terminal(o.result)
                                    }
                                }
                                if (subGoal.recoveryStrategy == GuiRecoveryStrategy.SCROLL_AND_RETRY && scrollsUsed < MAX_FIND_SCROLLS) {
                                    scrollsUsed += 1
                                    val hintsForScroll = if (subGoal.postcondition is GuiPostcondition.UsageRankingVisible) {
                                        (subGoal.targetHints + kind.labelHints).distinct()
                                    } else {
                                        expandBilingualHints((subGoal.targetHints + kind.labelHints).distinct())
                                    }
                                    val isTwoPaneNow = !useVirtual && AgentScreenRegionAnalyzer.analyze(
                                        nodes = currentObs.nodes,
                                        screenWidth = currentObs.widthPx,
                                        screenHeight = currentObs.heightPx
                                    ).isTwoPane
                                    // ISS-V3-12: On dual-pane screens, top-level navigation rows live
                                    // in the left sidebar rather than the larger right detail pane;
                                    // probe sidebar first (bounded), then fall back to main_content.
                                    if (activeRegionHint == null &&
                                        !triedSidebarFallback &&
                                        isTwoPaneNow &&
                                        subGoal.postcondition !is GuiPostcondition.UsageRankingVisible
                                    ) {
                                        triedSidebarFallback = true
                                        activeRegionHint = "sidebar"
                                    } else if (isTwoPaneNow &&
                                        activeRegionHint == "sidebar" &&
                                        sidebarScrollsUsed >= MAX_SIDEBAR_SCROLLS_BEFORE_DETAIL_FALLBACK
                                    ) {
                                        if (canReplanNow()) {
                                            return terminal(escalate("sidebar_scroll_target_not_found:${subGoal.id}", currentObs))
                                        }
                                        activeRegionHint = "main_content"
                                    }
                                    if (activeRegionHint == "sidebar") sidebarScrollsUsed += 1
                                    val regionLabel = activeRegionHint ?: "auto"
                                    executedStepSummaries += "${subGoal.id}:scroll_$regionLabel"
                                    when (val scrollOut = scrollFresh(subGoal.id, true, currentObs, hintsForScroll, activeRegionHint)) {
                                        is ScrollOnceResult.Ok -> {
                                            val afterSig = sigOf(scrollOut.obs)
                                            if (isAlreadySatisfied(scrollOut.obs)) {
                                                currentObs = scrollOut.obs; updateLatestObs(scrollOut.obs)
                                                executedStepSummaries += "${subGoal.id}:satisfied_after_scroll"
                                                verifiedSteps += subGoal.id
                                                satisfied = true
                                                break
                                            }
                                            if (afterSig == beforeSig) {
                                                val twoPane = !useVirtual && AgentScreenRegionAnalyzer.analyze(
                                                    nodes = currentObs.nodes,
                                                    screenWidth = currentObs.widthPx,
                                                    screenHeight = currentObs.heightPx
                                                ).isTwoPane
                                                if (twoPane && activeRegionHint == "sidebar") {
                                                    if (canReplanNow()) {
                                                        updateLatestObs(scrollOut.obs, recordSignature = false)
                                                        return terminal(escalate("sidebar_scroll_target_not_found:${subGoal.id}", scrollOut.obs))
                                                    }
                                                    activeRegionHint = "main_content"
                                                    attempts -= 1
                                                    continue
                                                }
                                                if (twoPane && !triedSidebarFallback) {
                                                    triedSidebarFallback = true
                                                    activeRegionHint = "sidebar"
                                                    attempts -= 1
                                                    continue
                                                }
                                                return terminal(escalate("target_not_found_after_scroll_end", scrollOut.obs))
                                            }
                                            currentObs = scrollOut.obs; updateLatestObs(scrollOut.obs); attempts -= 1; continue
                                        }
                                        is ScrollOnceResult.NoScrollable -> {
                                            val twoPane = !useVirtual && AgentScreenRegionAnalyzer.analyze(
                                                nodes = currentObs.nodes,
                                                screenWidth = currentObs.widthPx,
                                                screenHeight = currentObs.heightPx
                                            ).isTwoPane
                                            if (twoPane && activeRegionHint == "sidebar") {
                                                if (canReplanNow()) {
                                                    return terminal(escalate("sidebar_scroll_target_not_found:${subGoal.id}", currentObs))
                                                }
                                                activeRegionHint = "main_content"
                                                attempts -= 1
                                                continue
                                            }
                                            if (twoPane && !triedSidebarFallback) {
                                                triedSidebarFallback = true
                                                activeRegionHint = "sidebar"
                                                attempts -= 1
                                                continue
                                            }
                                            return terminal(escalate("target_not_found_after_scroll_end", currentObs))
                                        }
                                        is ScrollOnceResult.StaleScreen ->
                                            return terminal(escalate("scroll_failed:${scrollOut.errorCode}", currentObs))
                                        is ScrollOnceResult.Terminal -> return terminal(scrollOut.result)
                                    }
                                }
                                return terminal(escalate("target_not_found:${subGoal.id}", currentObs))
                            }
                            is TargetResolutionResult.Unique -> {
                                val node = resolution.candidate.node
                                val label = node.text.ifBlank { node.desc }.trim()
                                val requiresSemanticVerification =
                                    subGoal.postcondition !is GuiPostcondition.ToolSucceeded &&
                                        subGoal.postcondition !is GuiPostcondition.EvidenceExtracted
                                if (requiresSemanticVerification && !useVirtual && label.isNotEmpty()) {
                                    val preAnalysis = AgentScreenRegionAnalyzer.analyze(
                                        nodes = currentObs.nodes,
                                        screenWidth = currentObs.widthPx,
                                        screenHeight = currentObs.heightPx
                                    )
                                    val inSidebar = preAnalysis.isTwoPane &&
                                        AgentScreenRegionAnalyzer.paneKindForNode(node, preAnalysis) ==
                                            com.muyuchat.mca.agent.tools.ScreenRegionKind.SIDEBAR
                                    if (inSidebar && isRightPaneHeaderMatching(currentObs, label)) {
                                        return terminal(escalate("category_already_selected:${subGoal.id}", currentObs))
                                    }
                                }
                                val args = if (useVirtual || label.isEmpty()) {
                                    JSONObject().put("action", "tap")
                                        .put("x", (node.rect.x + node.rect.w / 2).coerceAtLeast(0))
                                        .put("y", (node.rect.y + node.rect.h / 2).coerceAtLeast(0))
                                        .toString()
                                } else JSONObject().put("action", "tap").put("text", label).toString()
                                if (subGoal.isSideEffecting) hadSideEffects = true
                                executedStepSummaries += "${subGoal.id}:tap ${label.ifEmpty { "coord" }}"
                                val res = dispatcher.dispatch(GuiStepRequest(subGoal.id, screenToolKey, args, null, subGoal.isSideEffecting, "tap ${label.ifEmpty { subGoal.id }}", nextStepIndex()))
                                when (res) {
                                    is GuiStepResponse.Interjected -> return terminal(GuiExecutionResult.Paused("INTERJECTED", "收到新指令，已暂停。"))
                                    is GuiStepResponse.UnknownSideEffect -> return terminal(GuiExecutionResult.NeedsReview(res.safeMessage, res.possibleSideEffects))
                                    is GuiStepResponse.NeedsUser -> return terminal(GuiExecutionResult.Paused(res.reason, res.safeMessage))
                                    is GuiStepResponse.Failure -> {
                                        when (res.guiOutcome) {
                                            GuiActionOutcome.UNKNOWN_SIDE_EFFECT -> return terminal(GuiExecutionResult.NeedsReview(res.safeMessage, res.possibleSideEffects))
                                            GuiActionOutcome.TAKEOVER_REQUIRED -> return terminal(GuiExecutionResult.Paused("TAKEOVER_REQUIRED", res.safeMessage))
                                            GuiActionOutcome.TARGET_AMBIGUOUS -> return terminal(GuiExecutionResult.Paused("TARGET_AMBIGUOUS", res.safeMessage))
                                            GuiActionOutcome.LOOP_DETECTED -> return terminal(if (cycleEscalatedOnce) {
                                                GuiExecutionResult.Paused("TAKEOVER_REQUIRED", res.safeMessage)
                                            } else {
                                                cycleEscalatedOnce = true
                                                escalate("loop_detected:${subGoal.id}", currentObs)
                                            })
                                            GuiActionOutcome.NO_PROGRESS, GuiActionOutcome.REPLAN_REQUIRED ->
                                                return terminal(escalate("${res.guiOutcome.name.lowercase()}:${subGoal.id}", currentObs))
                                            GuiActionOutcome.STALE_SCREEN -> if (!staleRefreshed) {
                                                staleRefreshed = true
                                                when (val o = observe(screenToolKey, useVirtual, "${subGoal.id}_reobs", nextStepIndex(), ::escalate)) {
                                                    is ObserveResult.Ok -> { currentObs = o.obs; latestObs = o.obs; continue }
                                                    is ObserveResult.Terminal -> return terminal(o.result)
                                                }
                                            }
                                            else -> Unit
                                        }
                                        val key = AttemptKey(subGoal.id, label.ifEmpty { "coord" }, beforeSig)
                                        val count = (noProgressCounts[key] ?: 0) + 1
                                        noProgressCounts[key] = count
                                        if (count >= 2) return terminal(escalate("repeated_failure:${subGoal.id}", currentObs))
                                    }
                                    is GuiStepResponse.Success -> {
                                        val metaOutcome = res.guiMeta?.outcome
                                        if (metaOutcome == GuiActionOutcome.UNKNOWN_SIDE_EFFECT) return terminal(GuiExecutionResult.NeedsReview(res.summary, possibleSideEffects = true))
                                        if (metaOutcome == GuiActionOutcome.TAKEOVER_REQUIRED) return terminal(GuiExecutionResult.Paused("TAKEOVER_REQUIRED", res.summary))
                                        if (metaOutcome == GuiActionOutcome.TARGET_AMBIGUOUS) return terminal(GuiExecutionResult.Paused("TARGET_AMBIGUOUS", res.summary))
                                        val afterObs = res.observation ?: when (val o = observe(screenToolKey, useVirtual, "${subGoal.id}_verify", nextStepIndex(), ::escalate)) {
                                            is ObserveResult.Ok -> o.obs
                                            is ObserveResult.Terminal -> return terminal(o.result)
                                        }
                                        val afterSig = sigOf(afterObs)
                                        val cycle = hasCycle(beforeSig, afterSig)
                                        val verif = verifier.verify(currentObs, afterObs, subGoal.postcondition)
                                        updateLatestObs(afterObs)
                                        if (metaOutcome == GuiActionOutcome.STALE_SCREEN && !staleRefreshed) {
                                            staleRefreshed = true; currentObs = afterObs; continue
                                        }
                                        if (cycle || metaOutcome == GuiActionOutcome.LOOP_DETECTED) {
                                            pathCache.invalidateOnLayoutDrift(currentObs.packageName, intentKey, beforeSig)
                                            if (cycleEscalatedOnce) return terminal(GuiExecutionResult.Paused("TAKEOVER_REQUIRED", "检测到界面往返循环，已暂停等待处理。"))
                                            cycleEscalatedOnce = true
                                            return terminal(escalate("loop_detected:${subGoal.id}", afterObs))
                                        }
                                        if (verif.status == ActionVerificationStatus.SATISFIED) {
                                            satisfied = true
                                            verifiedSteps += subGoal.id
                                            pathCache.put(currentObs.packageName, currentObs.appVersionCode, intentKey, beforeSig, label, "tap", afterSig, node, subGoal.isSideEffecting, permissionGrantedProvider(), nowMillis = nowMillis())
                                        } else {
                                            if (!staleRefreshed &&
                                                stepsExecuted < plan.maxSteps &&
                                                (subGoal.postcondition is GuiPostcondition.BatteryPageReached ||
                                                    subGoal.postcondition is GuiPostcondition.UsageRankingVisible)
                                            ) {
                                                staleRefreshed = true
                                                // Cross-process embedded activities (e.g. HyperOS PowerMainActivity)
                                                // can finish rendering ~200-500ms after the tap ack returns; perform
                                                // event-driven wait when pageChangeWaiter is injected instead of double-tapping.
                                                val maxWaitChecks = 2
                                                var settled = false
                                                for (poll in 0 until maxWaitChecks) {
                                                    if (stepsExecuted >= plan.maxSteps) break
                                                    if (subGoal.postcondition is GuiPostcondition.BatteryPageReached ||
                                                        subGoal.postcondition is GuiPostcondition.UsageRankingVisible
                                                    ) {
                                                        if (pageChangeWaiter != null) {
                                                            pageChangeWaiter.invoke(currentObs.packageName, currentObs.windowId, PAGE_CHANGE_WAIT_TIMEOUT_MS)
                                                        } else {
                                                            kotlinx.coroutines.delay(FALLBACK_WAIT_DELAY_MS)
                                                        }
                                                    }
                                                    when (val o = observe(screenToolKey, useVirtual, "${subGoal.id}_reverify", nextStepIndex(), ::escalate)) {
                                                        is ObserveResult.Ok -> {
                                                            val refreshedSig = sigOf(o.obs)
                                                            val recheck = verifier.verify(currentObs, o.obs, subGoal.postcondition)
                                                            updateLatestObs(o.obs)
                                                            if (recheck.status == ActionVerificationStatus.SATISFIED || isAlreadySatisfied(o.obs)) {
                                                                satisfied = true
                                                                verifiedSteps += subGoal.id
                                                                pathCache.put(currentObs.packageName, currentObs.appVersionCode, intentKey, beforeSig, label, "tap", refreshedSig, node, subGoal.isSideEffecting, permissionGrantedProvider(), nowMillis = nowMillis())
                                                                settled = true
                                                                break
                                                            }
                                                            currentObs = o.obs
                                                        }
                                                        is ObserveResult.Terminal -> return terminal(o.result)
                                                    }
                                                }
                                                if (settled) continue
                                                continue
                                            }
                                            if (cached != null) pathCache.invalidateOnLayoutDrift(currentObs.packageName, intentKey, beforeSig)
                                            val labelKey = label.ifEmpty { "coord" }
                                            val normalizedLabelKey = normalizeCategoryLabel(labelKey).ifEmpty { labelKey }
                                            val key = AttemptKey(subGoal.id, labelKey, beforeSig)
                                            val count = (noProgressCounts[key] ?: 0) + 1
                                            noProgressCounts[key] = count
                                            val labelCountKey = subGoal.id to normalizedLabelKey
                                            val sameLabelCount = (labelTapCounts[labelCountKey] ?: 0) + 1
                                            labelTapCounts[labelCountKey] = sameLabelCount
                                            val alreadySelectedCategory = node.selected ||
                                                isRightPaneHeaderMatching(currentObs, label) ||
                                                isRightPaneHeaderMatching(afterObs, label)
                                            val stopOnSemanticMissing = verif.reason == "semantic_text_missing" &&
                                                (alreadySelectedCategory || verif.pageChanged)
                                            currentObs = afterObs
                                            if (stopOnSemanticMissing && !hadSideEffects && !interjectionCheck()) {
                                                // Tapping a category row on a dual-pane screen often navigates
                                                // directly to the target page even when the LLM's literal
                                                // expected text alias differs. Verify the user's actual
                                                // read-only goal spec on afterObs before escalating.
                                                val localGoalSpec = AgentGoalEvidenceVerifier.inferGoalSpec(
                                                    goal = plan.goal,
                                                    expectedSurface = plan.surfaceHint,
                                                    plan = plan
                                                )
                                                if (localGoalSpec != null &&
                                                    (localGoalSpec.kind == AgentGoalKind.INSPECT ||
                                                        localGoalSpec.kind == AgentGoalKind.LIST)
                                                ) {
                                                    var candidateObs = afterObs
                                                    var directEv = AgentL2GuiExtractors.extractReadOnlyDetailEvidence(
                                                        obs = candidateObs,
                                                        spec = localGoalSpec,
                                                        expectedPackage = plan.targetPackage,
                                                        observedAtMillis = nowMillis()
                                                    )
                                                    var directVerdict = AgentGoalCompletionJudge.evaluate(
                                                        AgentGoalJudgeInput(
                                                            goal = localGoalSpec,
                                                            evidence = directEv,
                                                            proofFresh = true
                                                        )
                                                    )
                                                    if (!directVerdict.canClaimCompleted &&
                                                        !staleRefreshed &&
                                                        pageChangeWaiter != null &&
                                                        stepsExecuted < plan.maxSteps
                                                    ) {
                                                        staleRefreshed = true
                                                        pageChangeWaiter.invoke(candidateObs.packageName, candidateObs.windowId, PAGE_CHANGE_WAIT_TIMEOUT_MS)
                                                        val settledObs = observe(screenToolKey, useVirtual, "${subGoal.id}_settle", nextStepIndex(), ::escalate)
                                                        if (settledObs is ObserveResult.Ok) {
                                                            candidateObs = settledObs.obs
                                                            currentObs = candidateObs
                                                            updateLatestObs(candidateObs, recordSignature = false)
                                                            directEv = AgentL2GuiExtractors.extractReadOnlyDetailEvidence(
                                                                obs = candidateObs,
                                                                spec = localGoalSpec,
                                                                expectedPackage = plan.targetPackage,
                                                                observedAtMillis = nowMillis()
                                                            )
                                                            directVerdict = AgentGoalCompletionJudge.evaluate(
                                                                AgentGoalJudgeInput(
                                                                    goal = localGoalSpec,
                                                                    evidence = directEv,
                                                                    proofFresh = true
                                                                )
                                                            )
                                                        }
                                                    }
                                                    if (directVerdict.canClaimCompleted) {
                                                        verifiedSteps += subGoal.id
                                                        val summaryText = formatVerifiedEvidence(
                                                            localGoalSpec,
                                                            directEv,
                                                            buildNodeSummary(candidateObs)
                                                        )
                                                        return terminal(
                                                            GuiExecutionResult.Completed(
                                                                finalText = summaryText,
                                                                evidence = directEv.map {
                                                                    "${it.subject}.${it.field}=${it.typedValue} (${it.sourceRef})"
                                                                },
                                                                stepsExecuted = stepsExecuted,
                                                                llmCallsUsed = llmCallsUsed
                                                            )
                                                        )
                                                    }
                                                }
                                            }
                                            if (count >= 3) return terminal(GuiExecutionResult.Paused("TAKEOVER_REQUIRED", "连续 3 次未取得进展，已暂停等待你接管。"))
                                            if (stopOnSemanticMissing ||
                                                sameLabelCount >= 2 ||
                                                count >= 2 ||
                                                metaOutcome == GuiActionOutcome.NO_PROGRESS ||
                                                metaOutcome == GuiActionOutcome.REPLAN_REQUIRED
                                            ) {
                                                return terminal(escalate("no_progress:${subGoal.id}:${verif.reason}", afterObs))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (!satisfied) return terminal(escalate("unsatisfied:${subGoal.id}"))
                }

                is GuiActionKind.ExtractData -> {
                    val extracted = AgentL2GuiExtractors.run(
                        kind = kind,
                        plan = plan,
                        initialObs = latestObs,
                        latestToolDataJson = latestToolDataJson,
                        verifier = verifier,
                        optionalExtractFallback = optionalExtractFallback,
                        baseStepIndex = baseStepIndex + stepsExecuted,
                        initialLlmCalls = llmCallsUsed,
                        signatureOf = ::sigOf,
                        scrollOnce = { id, _, obs, hints, regionHint ->
                            when (val out = scrollFresh(id, true, obs, hints, regionHint)) {
                                is ScrollOnceResult.Ok -> Result.success(out.obs)
                                is ScrollOnceResult.NoScrollable -> Result.failure(AgentL2GuiExtractors.NoScrollableSignalException())
                                is ScrollOnceResult.StaleScreen -> Result.failure(AgentL2GuiExtractors.TerminalSignalException(escalate("scroll_failed:${out.errorCode}", obs)))
                                is ScrollOnceResult.Terminal -> Result.failure(AgentL2GuiExtractors.TerminalSignalException(out.result))
                            }
                        },
                        onTerminal = { GuiExtractOutcome.Terminal(it) },
                        onScrolled = { obs -> updateLatestObs(obs, recordSignature = false) }
                        // scrollFresh allocates stepIndex via nextStepIndex(), so don't double-count via onStepDispatched.
                    )
                    llmCallsUsed = extracted.llmCallsUsed
                    when (val outcome = extracted.outcome) {
                        is GuiExtractOutcome.Done -> {
                            collectedEvidence += outcome.evidence
                            finalSummaryOverride = outcome.finalText
                            executedStepSummaries += "${subGoal.id}:extracted_${outcome.evidence.size}"
                            verifiedSteps += subGoal.id
                        }
                        is GuiExtractOutcome.Escalate ->
                            return terminal(escalate(outcome.reason))
                        is GuiExtractOutcome.Terminal -> return terminal(outcome.result)
                    }
                }
            }
        }

        val obsFallback = buildNodeSummary(latestObs)
        val goalSpec = AgentGoalEvidenceVerifier.inferGoalSpec(
            goal = plan.goal,
            expectedSurface = plan.surfaceHint,
            plan = plan
        )
        // R03.1: when more steps are pending or caller handles incremental continuation, return an
        // internal batch-done outcome so executeWithReplanning runs continuationGenerator (or
        // escalates with continuation_*).
        if (plan.hasMoreSteps || deferGoalCheckToCaller) {
            return terminal(
                result = GuiExecutionResult.Completed(
                    finalText = finalSummaryOverride ?: collectedEvidence.joinToString("\n"),
                    evidence = collectedEvidence.toList(),
                    stepsExecuted = stepsExecuted,
                    llmCallsUsed = llmCallsUsed
                ),
                awaitingContinuation = plan.hasMoreSteps
            )
        }
        // X07: whenever a goal requires typed evidence, verify even if ExtractData returned text.
        if (goalSpec != null) {
            val ev = AgentGoalEvidenceVerifier.extractEvidence(
                spec = goalSpec,
                obs = latestObs,
                extractedEvidence = collectedEvidence,
                expectedPackage = plan.targetPackage,
                observedAtMillis = nowMillis()
            )
            var verdict = AgentGoalCompletionJudge.evaluate(
                AgentGoalJudgeInput(
                    goal = goalSpec,
                    evidence = ev,
                    identityCurrent = true,
                    goalCurrent = true,
                    scopeMatches = true,
                    proofFresh = latestObs != null || collectedEvidence.isNotEmpty(),
                    cancelled = false,
                    pendingSteer = interjectionCheck(),
                    unknownEffect = false,
                    unresolvedConflict = false
                )
            )
            var finalEv = ev
            if (!verdict.canClaimCompleted && !hadSideEffects && !interjectionCheck()) {
                val postNav = tryBoundedReadOnlyPostNavExtraction(
                    goalSpec = goalSpec,
                    screenToolKey = screenToolKey,
                    useVirtual = useVirtual,
                    latestObs = latestObs,
                    expectedPackage = plan.targetPackage,
                    canObserve = stepsExecuted < plan.maxSteps,
                    nextStepIdx = baseStepIndex + stepsExecuted,
                    executedSummaries = executedStepSummaries,
                    onStepUsed = { stepsExecuted += 1 }
                )
                postNav.observation?.let { updateLatestObs(it, recordSignature = false) }
                if (postNav.verifiedEvidence.isNotEmpty()) {
                    finalEv = postNav.verifiedEvidence
                    verdict = AgentGoalCompletionJudge.evaluate(
                        AgentGoalJudgeInput(goal = goalSpec, evidence = finalEv, proofFresh = true)
                    )
                }
            }
            if (!verdict.canClaimCompleted) {
                return terminal(
                    escalate("missing_goal_evidence:${verdict.missingFields.joinToString(",")}", latestObs)
                )
            }
            val evidenceText = finalSummaryOverride ?: formatVerifiedEvidence(goalSpec, finalEv, obsFallback)
            return terminal(
                GuiExecutionResult.Completed(
                    finalText = evidenceText,
                    evidence = finalEv.map { "${it.subject}.${it.field}=${it.typedValue} (${it.sourceRef})" },
                    stepsExecuted = stepsExecuted,
                    llmCallsUsed = llmCallsUsed
                )
            )
        }
        val finalText = finalSummaryOverride
            ?: collectedEvidence.joinToString("\n").takeIf { it.isNotBlank() }
            ?: if (obsFallback.isNotBlank()) {
                "当前界面可见内容（实测读取）：\n$obsFallback"
            } else {
                return terminal(escalate("missing_goal_evidence", latestObs))
            }
        val finalEvidence = if (collectedEvidence.isNotEmpty() || obsFallback.isBlank()) {
            collectedEvidence
        } else {
            listOf(obsFallback)
        }
        return terminal(GuiExecutionResult.Completed(finalText, finalEvidence, stepsExecuted, llmCallsUsed))
    }

    private data class PostNavExtractionResult(
        val observation: GuiObservationSnapshot?,
        val verifiedEvidence: List<AgentGoalEvidence>,
        val missingFields: List<String>
    )

    private suspend fun tryBoundedReadOnlyPostNavExtraction(
        goalSpec: AgentGoalSpec,
        screenToolKey: String,
        useVirtual: Boolean,
        latestObs: GuiObservationSnapshot?,
        expectedPackage: String?,
        canObserve: Boolean,
        nextStepIdx: Int,
        executedSummaries: MutableList<String>,
        onStepUsed: () -> Unit
    ): PostNavExtractionResult {
        if (goalSpec.kind != AgentGoalKind.INSPECT && goalSpec.kind != AgentGoalKind.LIST) {
            return PostNavExtractionResult(latestObs, emptyList(), goalSpec.requiredFields)
        }
        val firstPass = latestObs?.let {
            AgentL2GuiExtractors.extractReadOnlyDetailEvidence(it, goalSpec, expectedPackage, nowMillis())
        }.orEmpty()
        val firstVerdict = AgentGoalCompletionJudge.evaluate(
            AgentGoalJudgeInput(goal = goalSpec, evidence = firstPass, proofFresh = latestObs != null)
        )
        if (firstVerdict.canClaimCompleted) {
            return PostNavExtractionResult(latestObs, firstPass, emptyList())
        }
        if (!canObserve || interjectionCheck()) {
            return PostNavExtractionResult(latestObs, emptyList(), firstVerdict.missingFields)
        }
        if (latestObs != null && AgentGoalEvidenceVerifier.isSettingsHome(latestObs.nodes) && pageChangeWaiter != null) {
            pageChangeWaiter.invoke(latestObs.packageName, latestObs.windowId, PAGE_CHANGE_WAIT_TIMEOUT_MS)
        }
        onStepUsed()
        val args = if (useVirtual) """{"action":"see"}""" else """{"action":"read"}"""
        val dispatchRes = dispatcher.dispatch(GuiStepRequest("post_nav_observe", screenToolKey, args, null, false, "observe screen", nextStepIdx))
        if (dispatchRes is GuiStepResponse.Interjected || interjectionCheck()) {
            return PostNavExtractionResult(latestObs, emptyList(), firstVerdict.missingFields)
        }
        val obs = (dispatchRes as? GuiStepResponse.Success)?.observation ?: latestObs
        executedSummaries += "post_nav_observe"
        val secondPass = obs?.let {
            AgentL2GuiExtractors.extractReadOnlyDetailEvidence(it, goalSpec, expectedPackage, nowMillis())
        }.orEmpty()
        val secondVerdict = AgentGoalCompletionJudge.evaluate(
            AgentGoalJudgeInput(goal = goalSpec, evidence = secondPass, proofFresh = obs != null)
        )
        return if (secondVerdict.canClaimCompleted) {
            PostNavExtractionResult(obs, secondPass, emptyList())
        } else {
            PostNavExtractionResult(obs, emptyList(), secondVerdict.missingFields)
        }
    }

    internal fun formatVerifiedEvidence(
        spec: AgentGoalSpec,
        evidence: List<AgentGoalEvidence>,
        obsFallback: String
    ): String {
        val first = evidence.firstOrNull() ?: return obsFallback
        val ref = first.sourceRef
        val value = cleanEvidenceValue(first.typedValue)
        val joinedValue = if (evidence.size > 1) {
            evidence.map { cleanEvidenceValue(it.typedValue) }.filter { it.isNotBlank() }.distinct().joinToString("；")
                .ifBlank { value }
        } else {
            value
        }
        return when (spec.subject) {
            "bluetooth.adapter" -> if (first.typedValue == "true") {
                "蓝牙已开启（证据：$ref）。"
            } else {
                "蓝牙已关闭（证据：$ref）。"
            }
            "device.hotspot" -> if (first.typedValue == "true") {
                "个人热点已开启（证据：$ref）。"
            } else {
                "个人热点已关闭（证据：$ref）。"
            }
            "display.dark_mode" -> when (first.typedValue) {
                "true" -> "深色模式已开启（证据：$ref）。"
                "false" -> "深色模式已关闭（证据：$ref）。"
                else -> "当前显示主题：${first.typedValue}（证据：$ref）。"
            }
            "apps.installed" -> if (first.typedValue == "empty_confirmed") {
                "应用列表为空（已确认页面空态，证据：$ref）。"
            } else {
                "已读取应用管理列表（${first.typedValue}，证据：$ref）：\n$obsFallback"
            }
            "app.window" -> "已打开目标应用 ${first.typedValue}（证据：$ref）。"
            "screen.current" -> "当前界面可见内容（实测读取）：\n$obsFallback"
            "task.requested_fact" -> "当前详情页可见内容（实测读取，证据：$ref）：\n${first.typedValue}"
            "device.backup" -> formatBooleanOrLabel("备份", value, ref, "备份状态")
            "input.active_keyboard" -> "当前输入法/键盘：$joinedValue（证据：$ref）。"
            "display.brightness" -> "当前屏幕亮度：$value（证据：$ref）。"
            "sound.ringtone" -> "当前铃声：$value（证据：$ref）。"
            "notifications.rules" -> "通知规则：$joinedValue（证据：$ref）。"
            "accessibility.services" -> if (value == "true" || value == "false") {
                formatBooleanOrLabel("无障碍服务", value, ref, "无障碍服务")
            } else {
                "无障碍服务：$joinedValue（证据：$ref）。"
            }
            "device.dnd" -> formatBooleanOrLabel("勿扰模式", value, ref, "勿扰模式")
            "system.developer_usb_debugging" -> formatBooleanOrLabel("USB调试", value, ref, "开发者选项/USB调试")
            "system.locale" -> "当前系统语言/地区：$joinedValue（证据：$ref）。"
            "device.default_apps" -> "默认应用设置：$joinedValue（证据：$ref）。"
            "display.sleep_timeout" -> "当前锁屏/息屏超时：$value（证据：$ref）。"
            "system.navigation" -> "当前系统导航方式：$value（证据：$ref）。"
            "device.screen_time" -> "屏幕使用时间/数字健康：$joinedValue（证据：$ref）。"
            "device.vpn" -> formatBooleanOrLabel("VPN", value, ref, "VPN 状态")
            "clock.tab" -> "当前时钟页面：$value（证据：$ref）。"
            "device.wifi_connected" -> when (value) {
                "true" -> "WLAN 已连接（证据：$ref）。"
                "false" -> "WLAN 未连接（证据：$ref）。"
                else -> "WLAN 连接状态：$joinedValue（证据：$ref）。"
            }
            "device.privacy_dashboard" -> "隐私与权限使用情况：$joinedValue（证据：$ref）。"
            "device.storage" -> "存储空间：$joinedValue（证据：$ref）。"
            "sound.media_volume" -> "当前媒体音量：$value（证据：$ref）。"
            "display.refresh_rate" -> "当前屏幕刷新率：$value（证据：$ref）。"
            "display.font_size" -> "当前字体/显示大小：$value（证据：$ref）。"
            "device.about" -> "系统版本信息：$joinedValue（证据：$ref）。"
            "device.battery_mode" -> "当前电池模式：$value（证据：$ref）。"
            else -> "$joinedValue（证据：$ref）"
        }
    }

    private fun formatBooleanOrLabel(
        toggleLabel: String,
        value: String,
        ref: String,
        detailLabel: String
    ): String = when (value) {
        "true" -> "${toggleLabel}已开启（证据：$ref）。"
        "false" -> "${toggleLabel}已关闭（证据：$ref）。"
        else -> "$detailLabel：$value（证据：$ref）。"
    }

    private fun cleanEvidenceValue(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            val obj = runCatching { JSONObject(trimmed) }.getOrNull()
            if (obj != null) {
                val parts = mutableListOf<String>()
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val v = obj.opt(key)?.toString()?.trim().orEmpty()
                    if (v.isNotEmpty() && v != "null") {
                        parts += "$key=$v"
                    }
                }
                if (parts.isNotEmpty()) return parts.joinToString("，")
            }
        }
        return trimmed
    }

    private fun isRightPaneHeaderMatching(obs: GuiObservationSnapshot, tappedLabel: String): Boolean {
        val needle = normalizeCategoryLabel(tappedLabel)
        if (needle.length < 2 || obs.nodes.isEmpty()) return false
        val analysis = AgentScreenRegionAnalyzer.analyze(obs.nodes, obs.widthPx, obs.heightPx)
        val nodesByIndex = obs.nodes.associateBy { it.index }
        val sidebarBounds = AgentScreenRegionAnalyzer.sidebarPaneBounds(analysis)
        return obs.nodes.any { node ->
            if (node.password || node.redacted) return@any false
            if (!AgentScreenTargetResolver.isHeaderOrTitleNode(node, nodesByIndex, analysis.screenHeight)) {
                return@any false
            }
            if (analysis.isTwoPane && sidebarBounds != null) {
                val centerX = node.rect.x + node.rect.w / 2
                if (centerX < sidebarBounds.x + sidebarBounds.w - 4) return@any false
            }
            val headerLabel = normalizeCategoryLabel(node.text.ifBlank { node.desc })
            headerLabel.isNotEmpty() && headerLabel == needle
        }
    }

    private fun normalizeCategoryLabel(raw: String): String =
        raw.trim().replace(Regex("\\s+"), " ").lowercase(java.util.Locale.ROOT)

    private fun simpleToolCall(kind: GuiActionKind): Triple<String, String, String> = when (kind) {
        is GuiActionKind.DeviceStatusQuery -> Triple("device.status", "{}", "read device status")
        is GuiActionKind.WorkspaceList -> Triple("workspace.list", if (kind.path.isBlank()) "{}" else JSONObject().put("path", kind.path).toString(), "list workspace files")
        is GuiActionKind.WorkspaceReadText -> Triple("workspace.read_text", JSONObject().put("path", kind.path).toString(), "read workspace file")
        else -> error("unexpected simple action")
    }

    private sealed interface StepDecision {
        data class Ok(val response: GuiStepResponse.Success) : StepDecision
        data class Terminal(val result: GuiExecutionResult) : StepDecision
    }

    private sealed interface ObserveResult {
        data class Ok(val obs: GuiObservationSnapshot) : ObserveResult
        data class Terminal(val result: GuiExecutionResult) : ObserveResult
    }

    private sealed interface ScrollOnceResult {
        data class Ok(val obs: GuiObservationSnapshot) : ScrollOnceResult
        data object NoScrollable : ScrollOnceResult
        data class StaleScreen(val errorCode: String) : ScrollOnceResult
        data class Terminal(val result: GuiExecutionResult) : ScrollOnceResult
    }

    private fun handleDirectOutcome(
        res: GuiStepResponse,
        escalate: (String) -> GuiExecutionResult.EscalateToL3
    ): StepDecision =
        when (res) {
            is GuiStepResponse.Success -> when (res.guiMeta?.outcome) {
                GuiActionOutcome.UNKNOWN_SIDE_EFFECT -> StepDecision.Terminal(GuiExecutionResult.NeedsReview(res.summary, true))
                GuiActionOutcome.TAKEOVER_REQUIRED -> StepDecision.Terminal(GuiExecutionResult.Paused("TAKEOVER_REQUIRED", res.summary))
                GuiActionOutcome.TARGET_AMBIGUOUS -> StepDecision.Terminal(GuiExecutionResult.Paused("TARGET_AMBIGUOUS", res.summary))
                else -> StepDecision.Ok(res)
            }
            is GuiStepResponse.Interjected -> StepDecision.Terminal(GuiExecutionResult.Paused("INTERJECTED", "收到新的用户指令，已暂停。"))
            is GuiStepResponse.UnknownSideEffect -> StepDecision.Terminal(GuiExecutionResult.NeedsReview(res.safeMessage, res.possibleSideEffects))
            is GuiStepResponse.NeedsUser -> StepDecision.Terminal(GuiExecutionResult.Paused(res.reason, res.safeMessage))
            is GuiStepResponse.Failure -> when (res.guiOutcome) {
                GuiActionOutcome.UNKNOWN_SIDE_EFFECT -> StepDecision.Terminal(GuiExecutionResult.NeedsReview(res.safeMessage, res.possibleSideEffects))
                GuiActionOutcome.TAKEOVER_REQUIRED -> StepDecision.Terminal(GuiExecutionResult.Paused("TAKEOVER_REQUIRED", res.safeMessage))
                GuiActionOutcome.TARGET_AMBIGUOUS -> StepDecision.Terminal(GuiExecutionResult.Paused("TARGET_AMBIGUOUS", res.safeMessage))
                GuiActionOutcome.LOOP_DETECTED, GuiActionOutcome.NO_PROGRESS, GuiActionOutcome.REPLAN_REQUIRED ->
                    StepDecision.Terminal(escalate(res.errorCode))
                else -> if (res.errorCode == "APP_NOT_FOUND") {
                    StepDecision.Terminal(escalate("app_not_found:${res.safeMessage}"))
                } else {
                    StepDecision.Terminal(GuiExecutionResult.Failed(res.errorCode, res.safeMessage))
                }
            }
        }

    private suspend fun observe(
        screenToolKey: String,
        useVirtual: Boolean,
        subGoalId: String,
        stepIndex: Int,
        escalate: (String) -> GuiExecutionResult.EscalateToL3
    ): ObserveResult {
        val args = if (useVirtual) """{"action":"see"}""" else """{"action":"read"}"""
        return when (val res = dispatcher.dispatch(GuiStepRequest(subGoalId, screenToolKey, args, null, false, "observe screen", stepIndex))) {
            is GuiStepResponse.Success -> res.observation?.let { ObserveResult.Ok(it) }
                ?: ObserveResult.Terminal(escalate("missing_observation"))
            is GuiStepResponse.Interjected -> ObserveResult.Terminal(GuiExecutionResult.Paused("INTERJECTED", "收到新的用户指令，已暂停。"))
            is GuiStepResponse.UnknownSideEffect -> ObserveResult.Terminal(GuiExecutionResult.NeedsReview(res.safeMessage, res.possibleSideEffects))
            is GuiStepResponse.NeedsUser -> ObserveResult.Terminal(GuiExecutionResult.Paused(res.reason, res.safeMessage))
            is GuiStepResponse.Failure -> ObserveResult.Terminal(GuiExecutionResult.Failed(res.errorCode, res.safeMessage))
        }
    }

    private suspend fun scrollOnce(
        screenToolKey: String,
        useVirtual: Boolean,
        forward: Boolean,
        subGoalId: String,
        stepIndex: Int,
        beforeObs: GuiObservationSnapshot,
        targetHints: List<String> = emptyList(),
        regionHint: String? = null,
        escalate: (String) -> GuiExecutionResult.EscalateToL3
    ): ScrollOnceResult {
        val args = if (useVirtual) {
            if (beforeObs.widthPx <= 0 || beforeObs.heightPx <= 0) {
                return ScrollOnceResult.Terminal(escalate("virtual_screen_dimensions_unknown"))
            }
            val midX = beforeObs.widthPx / 2
            val startY = if (forward) (beforeObs.heightPx * 3) / 4 else beforeObs.heightPx / 4
            val endY = if (forward) beforeObs.heightPx / 4 else (beforeObs.heightPx * 3) / 4
            JSONObject()
                .put("action", "swipe")
                .put("x", midX)
                .put("y", startY)
                .put("x2", midX)
                .put("y2", endY)
                .put("durationMs", 300)
                .toString()
        } else {
            JSONObject()
                .put("action", "scroll")
                .put("forward", forward)
                .also { json ->
                    regionHint?.takeIf { it.isNotBlank() }?.let { json.put("regionHint", it) }
                    val cleanHints = targetHints.map(String::trim).filter(String::isNotEmpty).distinct().take(12)
                    if (cleanHints.isNotEmpty()) {
                        json.put("hints", org.json.JSONArray().apply { cleanHints.forEach(::put) })
                    }
                }
                .toString()
        }
        return when (val res = dispatcher.dispatch(GuiStepRequest("${subGoalId}_scroll", screenToolKey, args, null, false, "scroll", stepIndex))) {
            is GuiStepResponse.Success -> ScrollOnceResult.Ok(res.observation ?: beforeObs)
            is GuiStepResponse.Interjected -> ScrollOnceResult.Terminal(GuiExecutionResult.Paused("INTERJECTED", "收到新的用户指令，已暂停。"))
            is GuiStepResponse.UnknownSideEffect -> ScrollOnceResult.Terminal(GuiExecutionResult.NeedsReview(res.safeMessage, res.possibleSideEffects))
            is GuiStepResponse.NeedsUser -> ScrollOnceResult.Terminal(GuiExecutionResult.Paused(res.reason, res.safeMessage))
            is GuiStepResponse.Failure -> when {
                res.errorCode == "SCROLL_NOT_AVAILABLE" -> ScrollOnceResult.NoScrollable
                res.guiOutcome == GuiActionOutcome.STALE_SCREEN || res.errorCode == "GUI_STALE_SCREEN_BLOCKED" ->
                    ScrollOnceResult.StaleScreen(res.errorCode)
                else -> ScrollOnceResult.Terminal(escalate("scroll_failed:${res.errorCode}"))
            }
        }
    }

    private fun buildNodeSummary(obs: GuiObservationSnapshot?): String {
        if (obs == null) return ""
        val lines = obs.nodes.asSequence()
            .filterNot { it.password || it.redacted }
            .mapNotNull { node ->
                val label = node.text.trim().ifEmpty { node.desc.trim() }
                if (label.isEmpty()) null else "[${node.index}] ${label.take(48)}"
            }
            .take(12)
            .toList()
        return lines.joinToString("; ").take(600)
    }

    private fun sigOf(obs: GuiObservationSnapshot): String =
        obs.pageSignature.ifBlank {
            AgentScreenPageTracker.pageSignature(
                ScreenPageSnapshot(obs.displayId, obs.sessionKey, obs.packageName, obs.generation, obs.nodes, obs.windowId),
                preserveTimeAndNumbers = false
            )
        }

    /**
     * Generic bilingual Android system-category synonym expansion (ISS-V26-09) so English novel
     * `v=2` planner hints resolve cleanly on Chinese/localized system UIs without device whitelists.
     */
    private fun expandBilingualHints(hints: List<String>): List<String> {
        if (hints.isEmpty()) return hints
        val out = LinkedHashSet<String>()
        for (raw in hints) {
            val clean = raw.trim()
            if (clean.isEmpty()) continue
            out += clean
            val lower = clean.lowercase(java.util.Locale.ROOT)
            val exactAliases = BILINGUAL_CATEGORY_ALIASES
                .filter { (triggers, _) -> lower in triggers }
                .flatMap { (_, aliases) -> aliases }
            if (exactAliases.isNotEmpty()) {
                out.addAll(exactAliases)
                continue
            }
            for ((triggers, aliases) in BILINGUAL_CATEGORY_ALIASES) {
                val matched = triggers.any { trig ->
                    trig.all { it.code < 128 } && Regex("\\b${Regex.escape(trig)}\\b").containsMatchIn(lower)
                }
                if (matched) {
                    out.addAll(aliases)
                }
            }
        }
        return out.toList()
    }

    private companion object {
        const val MAX_SIG_HISTORY = 32
        const val MAX_FIND_SCROLLS = 4
        const val MAX_SIDEBAR_SCROLLS_BEFORE_DETAIL_FALLBACK = 2
        const val PAGE_CHANGE_WAIT_TIMEOUT_MS = 900L
        const val FALLBACK_WAIT_DELAY_MS = 150L
        const val DEFAULT_MAX_CONTINUATIONS = 2

        val BILINGUAL_CATEGORY_ALIASES: List<Pair<List<String>, List<String>>> = listOf(
            listOf("wifi", "wi-fi", "wlan", "wireless", "无线") to listOf("WLAN", "Wi-Fi", "无线局域网", "网络与互联网"),
            listOf("bluetooth", "bt adapter", "蓝牙") to listOf("蓝牙", "Bluetooth"),
            listOf("sound", "audio", "volume", "声音", "音量", "振动") to
                listOf("声音与振动", "声音", "振动", "音量", "Sound", "Volume"),
            listOf("ringtone", "铃声") to listOf("铃声", "来电铃声", "通知铃声", "Ringtone"),
            listOf("display", "screen", "显示") to listOf("显示与亮度", "显示", "Display"),
            listOf("brightness", "亮度") to listOf("屏幕亮度", "自动调整亮度", "亮度", "Brightness"),
            listOf("battery", "charging", "power saver", "power management", "电池", "电量", "省电", "电源管理", "电源") to
                listOf("省电与电池", "电池与性能", "电池", "电量", "Battery", "Power"),
            listOf("digital wellbeing", "screen time", "数字健康", "屏幕使用时间", "健康使用平板", "健康使用手机", "健康使用设备") to
                listOf("健康使用平板", "健康使用手机", "健康使用设备", "数字健康", "屏幕使用时间", "Digital Wellbeing", "Screen time"),
            listOf("storage", "free space", "disk", "存储", "储存") to
                listOf("存储空间", "存储", "储存空间", "Storage"),
            listOf("installed app", "app management", "apps", "applications", "应用管理", "应用设置", "已安装应用") to
                listOf("应用设置", "应用管理", "应用", "Apps"),
            listOf("default apps", "default browser", "默认应用", "默认浏览器") to
                listOf("默认应用", "默认浏览器", "Default apps", "Default browser"),
            listOf("notification", "alert", "通知", "提醒") to
                listOf("通知与控制中心", "通知与状态栏", "通知", "Notifications"),
            listOf("privacy", "permission", "隐私", "权限") to
                listOf("隐私与安全", "隐私保护", "隐私", "权限", "Privacy", "Permissions"),
            listOf("accessibility", "无障碍", "辅助功能") to
                listOf("无障碍", "辅助功能", "Accessibility"),
            listOf("languages & input", "language & input", "languages", "language", "locale", "keyboard", "input method", "语言与输入法", "语言", "输入法", "键盘") to
                listOf("语言与输入法", "语言", "输入法", "键盘", "Languages", "Language", "Keyboard", "Input method"),
            listOf("system navigation", "navigation", "系统导航") to
                listOf("系统导航", "导航方式", "System navigation", "Navigation"),
            listOf("backup", "备份", "备份与恢复") to listOf("备份与恢复", "备份", "Backup"),
            listOf("about phone", "about device", "about-device", "about tablet", "关于手机", "关于平板", "关于平板电脑", "关于本机", "我的设备") to
                listOf("关于平板电脑", "关于平板", "关于手机", "关于本机", "我的设备", "About device", "About tablet", "About phone", "About"),
            listOf("android version", "安卓版本") to listOf("Android 版本", "Android version", "安卓版本", "OS版本"),
            listOf("dark mode", "theme", "深色模式", "深色", "暗黑", "主题") to
                listOf("深色模式", "暗黑模式", "Dark mode", "Dark theme"),
            listOf("font size", "display size", "字体大小", "字体", "字号", "显示大小") to
                listOf("字体样式和大小", "字体大小", "字体", "显示大小", "Font size", "Display size"),
            listOf("refresh rate", "刷新率") to listOf("屏幕刷新率", "刷新率", "Refresh rate"),
            listOf("sleep timeout", "screen timeout", "息屏时间", "屏幕超时") to
                listOf("屏幕超时", "息屏时间", "自动锁屏", "锁屏时间", "Screen timeout", "Sleep"),
            listOf("lock screen", "锁屏") to listOf("息屏与锁屏", "锁屏", "Lock screen"),
            listOf("date & time", "date and time", "time zone", "日期和时间", "日期与时间", "日期", "时间") to
                listOf("日期和时间", "日期与时间", "Date & time"),
            listOf("hotspot", "tethering", "个人热点", "便携式热点", "热点") to
                listOf("个人热点", "便携式热点", "热点", "Hotspot", "Tethering"),
            listOf("vpn") to listOf("VPN"),
            listOf("do not disturb", "dnd", "勿扰模式", "勿扰") to
                listOf("勿扰模式", "勿扰", "Do Not Disturb", "DND"),
            listOf("developer options", "usb debugging", "developer", "开发者选项", "开发者", "usb调试") to
                listOf("开发者选项", "USB调试", "Developer options", "USB debugging")
        )
    }
}
