package com.muyuchat.mca.agent.composition

import com.muyuchat.core.agent.runtime.run.AgentDirectExecutionContext
import com.muyuchat.core.agent.runtime.run.AgentDirectExecutionOutcome
import com.muyuchat.core.agent.runtime.run.AgentExecutionHandoff
import com.muyuchat.core.agent.runtime.run.AgentLoopResult
import com.muyuchat.core.agent.runtime.run.AgentLoopTranscript
import com.muyuchat.mca.agent.data.AGENT_LOCAL_IMAGES
import com.muyuchat.mca.agent.gui.AgentCompactObservationFormatter
import com.muyuchat.mca.agent.gui.AgentGuiPathCache
import com.muyuchat.mca.agent.gui.AgentL2GuiPlanner
import com.muyuchat.mca.agent.gui.AgentL2GuiSkills
import com.muyuchat.mca.agent.gui.GuiObservationSnapshot
import com.muyuchat.mca.agent.gui.GuiPlanParseResult
import com.muyuchat.mca.agent.kernel.AgentKernelOperators
import com.muyuchat.mca.agent.projection.AgentClockQuery
import com.muyuchat.mca.agent.projection.stripChatHistorySeedHint
import com.muyuchat.mca.agent.routing.AgentDirectExecutionPlanner
import com.muyuchat.mca.agent.routing.AgentRouteInput
import com.muyuchat.mca.agent.routing.DirectExecutionPlan
import com.muyuchat.mca.agent.routing.RouteTier
import java.time.Instant
import java.time.ZoneId

/**
 * Facade routing unambiguous L0 (zero-LLM, zero-tool), L1 (zero-LLM, single-tool), L2 known
 * skills, and L2 autonomous structured GUI plans (`AgentL2GuiPlanner`) inside the single
 * `AgentRunOwner`.
 *
 * Execution details live in focused collaborators:
 * - [DirectExecutionSingleTool] (L1 under unified dispatch guard)
 * - [DirectExecutionGuiPlan] (L2 skill / autonomous plan + bounded partial replanning)
 * - [DirectExecutionVerification] (pairing, observation, and eligibility helpers)
 */
internal object AgentDirectExecutionRunner {

    const val EVENT_DIRECT_L0 = "route.direct_l0"
    const val EVENT_DIRECT_L1 = "route.direct_l1"
    const val EVENT_DIRECT_L2 = "route.direct_l2"

    private const val TEMPLATE_BATTERY = "BATTERY"
    private const val REASON_TEMPLATE_GENERAL_PLAN = "template_task_requires_general_plan"
    private const val REASON_COMPOUND_GENERAL_PLAN = "compound_goal_requires_general_plan"

    private val sharedPathCache = AgentGuiPathCache()

    suspend fun execute(
        ctx: AgentDirectExecutionContext,
        taskPolicy: AgentRuntimeTaskPolicy,
        selectedTemplateIdProvider: () -> String?,
        screenSnapshotProvider: ((String) -> GuiObservationSnapshot?)? = null,
        pageChangeWaiter: (suspend (afterPackage: String, afterWindowId: Int, timeoutMillis: Long) -> Boolean)? = null,
        guiPlanGenerator: GuiPlanGenerator? = null,
        chatIdProvider: ((String) -> String?)? = null
    ): AgentDirectExecutionOutcome {
        val availableTools = ctx.catalog.snapshot().mapTo(HashSet()) { it.toolKey }
        val hasAttachments = ctx.run.modelBinding.capabilityEvidenceVersion == AGENT_LOCAL_IMAGES
        val cleanGoal = stripChatHistorySeedHint(ctx.task.goal)
        val chatId = chatIdProvider?.invoke(ctx.task.taskId)
        val recordedRoute = taskPolicy.routeForRun(ctx.run.runId) ?: taskPolicy.routeForTask(ctx.task.taskId)
        val selectedTemplateId = if (recordedRoute != null) {
            taskPolicy.templateForRun(ctx.run.runId) ?: taskPolicy.templateForTask(ctx.task.taskId)
        } else {
            selectedTemplateIdProvider()
        }
        val frozenPolicy = taskPolicy.forRun(ctx.run.runId) ?: taskPolicy.forTask(ctx.task.taskId)
        val explicitSurface = frozenPolicy?.let {
            if (it.preferVirtualScreen) "virtual_screen" else "main_screen"
        }
        val routeSurface = if (AgentClockQuery.matches(cleanGoal)) null else explicitSurface
        val decision = recordedRoute
            ?: AgentKernelOperators.routeTask(
                AgentRouteInput(
                    goal = cleanGoal,
                    hasAttachments = hasAttachments,
                    isActiveInterjection = false,
                    hasPendingQuestion = false,
                    selectedTemplateId = selectedTemplateId,
                    explicitSurface = routeSurface,
                    availableToolKeys = availableTools,
                    modelSupportsVision = hasAttachments,
                    offlineForced = ctx.run.policy.offlineForced,
                    isCloud = ctx.run.modelBinding.providerId.startsWith("cloud:")
                )
            )
        val plan = AgentDirectExecutionPlanner.plan(
            goal = cleanGoal,
            decision = decision,
            availableToolKeys = availableTools,
            hasAttachments = hasAttachments,
            selectedTemplateId = selectedTemplateId,
            explicitSurface = explicitSurface,
            nowInstant = Instant.ofEpochMilli(ctx.wallClockMillis()),
            zoneId = ZoneId.systemDefault()
        )
        if (plan != null) {
            android.util.Log.i(
                "MCA-ROUTE-DIRECT",
                "hit tier=${plan.tier} reason=${plan.reason} run=${ctx.run.runId}"
            )
            return when (plan) {
                is DirectExecutionPlan.LocalAnswer -> {
                    val updatedRun = ctx.emitEvent(
                        ctx.run,
                        EVENT_DIRECT_L0,
                        "tier=L0 reason=${plan.reason} llm_calls=0",
                        null
                    )
                    AgentDirectExecutionOutcome.Terminal(
                        AgentLoopResult.Completed(
                            run = updatedRun,
                            transcript = AgentLoopTranscript(
                            entries = emptyList(),
                            nextStepIndex = 0,
                            repairsUsed = 0
                        ),
                            finalText = plan.answer,
                            artifactIds = emptyList()
                        )
                    )
                }
                is DirectExecutionPlan.SingleTool -> DirectExecutionSingleTool.run(ctx, plan, chatId)
            }
        }

        // L2 fast GUI known skills (zero-LLM when matched cleanly).
        val allowBatteryFastGuiTemplate = !hasAttachments &&
            selectedTemplateId == TEMPLATE_BATTERY &&
            decision.tier == RouteTier.L3_GENERAL_PLAN &&
            decision.reason == REASON_TEMPLATE_GENERAL_PLAN
        val allowBatteryCompoundL2 = !hasAttachments &&
            selectedTemplateId.isNullOrBlank() &&
            decision.tier == RouteTier.L3_GENERAL_PLAN &&
            decision.reason == REASON_COMPOUND_GENERAL_PLAN &&
            DirectExecutionVerification.isSimpleBatteryCompoundGoal(cleanGoal)
        if (decision.tier == RouteTier.L2_BOUNDED_GUI ||
            decision.tier == RouteTier.L1_SINGLE_TOOL ||
            allowBatteryFastGuiTemplate ||
            allowBatteryCompoundL2
        ) {
            val l2Plan = AgentL2GuiSkills.matchSkill(
                goal = cleanGoal,
                availableToolKeys = availableTools,
                explicitSurface = explicitSurface,
                hasAttachments = hasAttachments,
                selectedTemplateId = if (allowBatteryFastGuiTemplate) null else selectedTemplateId
            )
            val acceptedPlan = l2Plan?.takeIf {
                !allowBatteryCompoundL2 ||
                    it.skillId == "battery_usage_ranking" ||
                    it.skillId == "open_battery_settings"
            }
            if (acceptedPlan != null) {
                android.util.Log.i(
                    "MCA-ROUTE-DIRECT",
                    "hit tier=L2_BOUNDED_GUI skill=${acceptedPlan.skillId} template=${selectedTemplateId.orEmpty()} run=${ctx.run.runId}"
                )
                return DirectExecutionGuiPlan.run(
                    ctx = ctx,
                    initialRun = ctx.run,
                    initialSpent = ctx.spent,
                    plan = acceptedPlan,
                    pathCache = sharedPathCache,
                    screenSnapshotProvider = screenSnapshotProvider,
                    preferVirtualScreen = frozenPolicy?.preferVirtualScreen == true,
                    explicitSurface = explicitSurface,
                    pageChangeWaiter = pageChangeWaiter,
                    guiPlanGenerator = guiPlanGenerator,
                    chatId = chatId
                )
            }
        }

        // P0-1: Novel medium-complexity GUI task -> one advisory structured plan via AgentL2GuiPlanner.
        if (DirectExecutionVerification.shouldAttemptAutonomousGuiPlan(
                cleanGoal = cleanGoal,
                decision = decision,
                availableTools = availableTools,
                hasAttachments = hasAttachments,
                selectedTemplateId = selectedTemplateId,
                hasPlanGenerator = guiPlanGenerator != null
            )
        ) {
            val obsSnap = screenSnapshotProvider?.invoke(ctx.run.runId)
            val obsText = obsSnap?.let {
                AgentCompactObservationFormatter.formatText(it, targetHints = listOf(cleanGoal))
            }.orEmpty()
            val planningPrompt = AgentL2GuiPlanner.buildCompactPlanningPrompt(
                userGoal = cleanGoal,
                compactObservation = obsText,
                preferredSurface = explicitSurface,
                includeStaticPrefix = false
            )
            val generated = guiPlanGenerator!!.invoke(ctx, ctx.run, ctx.spent, planningPrompt, 0)
            val rawPlanText = generated.rawText
            if (rawPlanText.isNullOrBlank()) {
                val failCode = generated.failureReason ?: "empty_plan_output"
                val escalatedRun = ctx.emitEvent(
                    generated.run,
                    EVENT_DIRECT_L2,
                    "tier=L2_PLAN_UNAVAILABLE reason=$failCode",
                    null
                ).copy(spentBudget = generated.spent)
                return AgentDirectExecutionOutcome.EscalateToModel(
                    AgentExecutionHandoff(
                        run = escalatedRun,
                        spent = generated.spent,
                        entries = emptyList(),
                        nextStepIndex = 0,
                        reason = "gui_plan_unavailable:$failCode",
                        executedStepSummaries = listOf("gui_planner:unavailable:$failCode"),
                        chatId = chatId,
                        failureReason = failCode,
                        remainingModelAttempts = (escalatedRun.budget.modelAttempts - generated.spent.modelAttempts).coerceAtLeast(0),
                        remainingToolCalls = (escalatedRun.budget.toolInvocations - generated.spent.toolInvocations).coerceAtLeast(0)
                    )
                )
            }
            val parseStartNanos = System.nanoTime()
            val parsed = AgentL2GuiPlanner.parseAndValidate(rawPlanText, fallbackGoal = cleanGoal)
            val parseMs = (System.nanoTime() - parseStartNanos) / 1_000_000L
            return when (parsed) {
                is GuiPlanParseResult.Accepted -> {
                    // Strict surface priority: user/frozen explicitSurface always overrides any model hint.
                    val effectivePlan = if (explicitSurface != null && parsed.planned.plan.surfaceHint != explicitSurface) {
                        parsed.planned.plan.copy(surfaceHint = explicitSurface)
                    } else {
                        parsed.planned.plan
                    }
                    android.util.Log.i(
                        "MCA-ROUTE-DIRECT",
                        "hit tier=L2_AUTONOMOUS_PLAN v=${parsed.planned.protocolVersion} " +
                            "steps=${effectivePlan.subGoals.size} more=${effectivePlan.hasMoreSteps} " +
                            "parseMs=$parseMs stripped=${parsed.planned.strippedClaims.size} run=${generated.run.runId}"
                    )
                    val plannedRun = ctx.emitEvent(
                        generated.run,
                        EVENT_DIRECT_L2,
                        "tier=L2_AUTONOMOUS_PLAN v=${parsed.planned.protocolVersion} " +
                            "steps=${effectivePlan.subGoals.size} more=${effectivePlan.hasMoreSteps} " +
                            "parseMs=$parseMs stripped=${parsed.planned.strippedClaims.size}",
                        null
                    ).copy(spentBudget = generated.spent)
                    DirectExecutionGuiPlan.run(
                        ctx = ctx,
                        initialRun = plannedRun,
                        initialSpent = generated.spent,
                        plan = effectivePlan,
                        pathCache = sharedPathCache,
                        screenSnapshotProvider = screenSnapshotProvider,
                        preferVirtualScreen = frozenPolicy?.preferVirtualScreen == true,
                        explicitSurface = explicitSurface,
                        pageChangeWaiter = pageChangeWaiter,
                        guiPlanGenerator = guiPlanGenerator,
                        chatId = chatId
                    )
                }
                is GuiPlanParseResult.Rejected -> {
                    android.util.Log.w(
                        "MCA-ROUTE-DIRECT",
                        "plan_rejected code=${parsed.code} parseMs=$parseMs run=${generated.run.runId}"
                    )
                    val rejectedRun = ctx.emitEvent(
                        generated.run,
                        EVENT_DIRECT_L2,
                        "tier=L2_PLAN_REJECTED code=${parsed.code} parseMs=$parseMs",
                        null
                    ).copy(spentBudget = generated.spent)
                    AgentDirectExecutionOutcome.EscalateToModel(
                        AgentExecutionHandoff(
                            run = rejectedRun,
                            spent = generated.spent,
                            entries = emptyList(),
                            nextStepIndex = 0,
                            reason = "gui_plan_rejected:${parsed.code}",
                            executedStepSummaries = listOf("gui_planner:rejected:${parsed.code}"),
                            chatId = chatId,
                            failureReason = "gui_plan_rejected:${parsed.code}",
                            remainingModelAttempts = (rejectedRun.budget.modelAttempts - generated.spent.modelAttempts).coerceAtLeast(0),
                            remainingToolCalls = (rejectedRun.budget.toolInvocations - generated.spent.toolInvocations).coerceAtLeast(0)
                        )
                    )
                }
            }
        }

        if (decision.tier != RouteTier.L3_GENERAL_PLAN || allowBatteryFastGuiTemplate) {
            android.util.Log.i(
                "MCA-ROUTE-DIRECT",
                "miss tier=${decision.tier} reason=${decision.reason} template=${selectedTemplateId.orEmpty()} run=${ctx.run.runId}"
            )
        }
        return AgentDirectExecutionOutcome.NotApplicable
    }
}
