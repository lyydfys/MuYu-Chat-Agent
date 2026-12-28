package com.muyuchat.mca.agent.gui

import com.muyuchat.core.dsh.a11y.policy.A11yNode
import com.muyuchat.mca.agent.tools.GuiActionOutcome
import com.muyuchat.mca.agent.tools.GuiOutcomeMeta
import com.muyuchat.mca.agent.tools.ScreenActionCondition

/** Lifecycle state for one sub-goal inside a [GuiTaskPlan]. */
enum class GuiSubGoalStatus {
    PENDING,
    IN_PROGRESS,
    VERIFIED,
    UNSATISFIED,
    SKIPPED,
    NEEDS_USER,
    FAILED
}

/** Coarse risk classification governing confirmation, caching, and halt behavior. */
enum class GuiRiskLevel {
    LOW,
    MEDIUM,
    HIGH,
    SENSITIVE
}

/** Recovery strategy chosen when a sub-goal cannot verify on the first attempt. */
enum class GuiRecoveryStrategy {
    RETRY_OBSERVE,
    SCROLL_AND_RETRY,
    ALTERNATE_LABEL,
    ESCALATE_L3,
    ASK_USER
}

/** Structured extraction target for read-only verification/summary sub-goals. */
enum class GuiExtractionKind {
    BATTERY_LEVEL,
    BATTERY_USAGE_RANKING,
    STORAGE_SPACE,
    TARGET_CONTENT,
    WORKSPACE_SUMMARY
}

/** Closed action vocabulary supported by the L2 fast GUI engine. */
sealed interface GuiActionKind {
    data class LaunchApp(val packageOrName: String) : GuiActionKind
    data object ObserveScreen : GuiActionKind
    data class TapTarget(
        val labelHints: List<String>,
        val idHints: List<String> = emptyList(),
        val descHints: List<String> = emptyList()
    ) : GuiActionKind
    data class InputText(val value: String, val isSensitive: Boolean = false) : GuiActionKind
    data class Scroll(val forward: Boolean = true, val maxScrolls: Int = 4) : GuiActionKind
    data object NavigateBack : GuiActionKind
    data object DeviceStatusQuery : GuiActionKind
    data class WorkspaceList(val path: String = "") : GuiActionKind
    data class WorkspaceReadText(val path: String) : GuiActionKind
    data class ExtractData(
        val kind: GuiExtractionKind,
        val hints: List<String> = emptyList(),
        val maxScrolls: Int = 4
    ) : GuiActionKind
}

/** Semantic postcondition evaluated after a GUI or tool step completes. */
sealed interface GuiPostcondition {
    data class ScreenCondition(val condition: ScreenActionCondition) : GuiPostcondition
    data class AnyTextPresent(
        val alternatives: List<String>,
        val requirePageChange: Boolean = false
    ) : GuiPostcondition
    data class BatteryPageReached(
        val alternatives: List<String> = BATTERY_PAGE_HINTS
    ) : GuiPostcondition
    data class UsageRankingVisible(
        val alternatives: List<String> = USAGE_RANKING_HINTS
    ) : GuiPostcondition
    data class StorageInfoVisible(
        val alternatives: List<String> = STORAGE_INFO_HINTS
    ) : GuiPostcondition
    data class InputFieldStateChanged(val expectNonEmpty: Boolean = true) : GuiPostcondition
    data class ExpectedBackPage(
        val previousPackage: String,
        val expectedHints: List<String> = emptyList()
    ) : GuiPostcondition
    data class ScrollProgressedOrFound(val targetHints: List<String>) : GuiPostcondition
    data object ToolSucceeded : GuiPostcondition
    data object EvidenceExtracted : GuiPostcondition

    companion object {
        val BATTERY_PAGE_HINTS: List<String> = listOf(
            "电池", "电量", "耗电", "省电", "充电", "battery", "power usage", "battery health"
        )
        val USAGE_RANKING_HINTS: List<String> = listOf(
            "耗电排行", "应用耗电", "耗电详情", "耗电统计", "电池用量",
            "battery usage", "usage by app", "app usage"
        )
        val STORAGE_INFO_HINTS: List<String> = listOf(
            "存储空间", "存储", "可用", "已用", "storage", "available", "used"
        )
    }
}

/** One verifiable unit of work inside a [GuiTaskPlan]. */
data class GuiSubGoal(
    val id: String,
    val title: String,
    val actionKind: GuiActionKind,
    val targetApp: String? = null,
    val targetHints: List<String> = emptyList(),
    val precondition: String = "",
    val postcondition: GuiPostcondition,
    val expectedEvidence: String,
    val riskLevel: GuiRiskLevel = GuiRiskLevel.LOW,
    val isSideEffecting: Boolean = false,
    val retryBudget: Int = 2,
    val recoveryStrategy: GuiRecoveryStrategy = GuiRecoveryStrategy.ESCALATE_L3,
    val status: GuiSubGoalStatus = GuiSubGoalStatus.PENDING
)

/** Reusable, bounded task plan executed inside the single `AgentRunOwner`. */
data class GuiTaskPlan(
    val skillId: String,
    val goal: String,
    val targetPackage: String? = null,
    val subGoals: List<GuiSubGoal>,
    val maxSteps: Int = 18,
    val maxLlmCalls: Int = 2,
    val surfaceHint: String? = null,
    val hasMoreSteps: Boolean = false
)

/** Normalized observation snapshot passed between the dispatcher and semantic verifier. */
data class GuiObservationSnapshot(
    val displayId: Int = 0,
    val sessionKey: String,
    val packageName: String,
    val appVersionCode: Long = 0L,
    val generation: Long,
    val windowId: Int = 0,
    val nodes: List<A11yNode> = emptyList(),
    val rawText: String = "",
    val hostsTasks: Boolean = true,
    val pageSignature: String = "",
    val widthPx: Int = 0,
    val heightPx: Int = 0
)

/** Final outcome returned by [AgentL2GuiEngine.execute] to `AgentDirectExecutionRunner`. */
sealed interface GuiExecutionResult {
    data class Completed(
        val finalText: String,
        val evidence: List<String>,
        val stepsExecuted: Int,
        val llmCallsUsed: Int
    ) : GuiExecutionResult

    data class EscalateToL3(
        val reason: String,
        val verifiedStepsSummary: String,
        val lastObservation: String,
        val verifiedSubGoalIds: List<String> = emptyList(),
        val executedStepSummaries: List<String> = emptyList(),
        val lastPackageName: String = "",
        val lastPageSignature: String = "",
        val lastNodeSummary: String = "",
        val remainingSubGoals: List<String> = emptyList(),
        val stepsExecuted: Int = 0,
        val llmCallsUsed: Int = 0,
        val hadSideEffects: Boolean = false
    ) : GuiExecutionResult

    data class Paused(
        val reason: String,
        val safeMessage: String
    ) : GuiExecutionResult

    data class NeedsReview(
        val safeMessage: String,
        val possibleSideEffects: Boolean
    ) : GuiExecutionResult

    data class Failed(
        val errorCode: String,
        val safeMessage: String
    ) : GuiExecutionResult
}

/** Narrow request dispatched through the real tool invocation/execution pipeline. */
data class GuiStepRequest(
    val subGoalId: String,
    val toolKey: String,
    val argumentsJson: String,
    val expectedCondition: ScreenActionCondition?,
    val isSideEffecting: Boolean,
    val goalSummary: String,
    val stepIndex: Int
)

/** Typed response from the host's [GuiStepDispatcher]. */
sealed interface GuiStepResponse {
    data class Success(
        val summary: String,
        val dataJson: String,
        val observation: GuiObservationSnapshot? = null,
        val guiMeta: GuiOutcomeMeta? = null
    ) : GuiStepResponse

    data class Interjected(val reason: String = "interjection_arrived") : GuiStepResponse

    data class NeedsUser(
        val reason: String,
        val safeMessage: String,
        val pauseInsteadOfReview: Boolean = true
    ) : GuiStepResponse

    data class UnknownSideEffect(
        val safeMessage: String,
        val possibleSideEffects: Boolean = true
    ) : GuiStepResponse

    data class Failure(
        val errorCode: String,
        val safeMessage: String,
        val guiOutcome: GuiActionOutcome? = null,
        val observation: GuiObservationSnapshot? = null,
        val possibleSideEffects: Boolean = false
    ) : GuiStepResponse
}

/** Context passed to a partial replanning generator after a safe [GuiExecutionResult.EscalateToL3]. */
data class GuiReplanRequest(
    val plan: GuiTaskPlan,
    val verifiedSubGoalIds: List<String>,
    val failedReason: String,
    val latestObservation: GuiObservationSnapshot?,
    val executedStepSummaries: List<String>,
    val hadSideEffects: Boolean,
    val remainingSubGoalIds: List<String>
)

/**
 * Single typed callback invoked by [AgentL2GuiEngine] for every tool action.
 *
 * Main wires this through `AgentToolInvocationPipeline` + `AgentToolExecutionPipeline` + the
 * unified dispatch guard so identity, interjection, permission, approval, ledger, and GUI guard
 * invariants apply identically to L2 and L3 steps.
 */
fun interface GuiStepDispatcher {
    suspend fun dispatch(request: GuiStepRequest): GuiStepResponse
}
