package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentRunState

/**
 * Structured predecessor handoff metadata carried into a successor run plan (S03).
 *
 * Pure value object: callers gather these facts from durable journal/queue state without mutating
 * any run row. All fields default so partial handoffs remain explicit and lossless.
 */
data class ContinueHandoffContext(
    val predecessorRunId: String? = null,
    val predecessorEpoch: Long? = null,
    val verifiedActions: List<String> = emptyList(),
    val pendingGoals: List<String> = emptyList(),
    val pendingInterjections: List<String> = emptyList(),
    val activeSurface: String? = null,
    val nextCheck: String? = null
)

/**
 * Where a "continue" request would start from.
 *
 * @property canContinue true only when the previous run stopped in a state the owner accepts.
 * @property seedGoal the goal text a successor run should carry. It is the original goal, extended
 *   with the stop handoff (and optional structured context) when one exists.
 * @property reason a user-facing explanation. Always filled in for both acceptance and refusal.
 */
data class ContinuePlan(
    val canContinue: Boolean,
    val seedGoal: String,
    val reason: String,
    val predecessorRunId: String? = null,
    val predecessorEpoch: Long? = null,
    val verifiedActions: List<String> = emptyList(),
    val pendingGoals: List<String> = emptyList(),
    val pendingInterjections: List<String> = emptyList(),
    val activeSurface: String? = null,
    val nextCheck: String? = null
)

/** Upper bound of [ContinuePlan.seedGoal]; a resumed goal must stay a goal, not a transcript. */
const val AGENT_CONTINUE_MAX_SEED_GOAL_CHARS: Int = 2_000

/** How the previous run's progress is introduced inside [ContinuePlan.seedGoal]. */
const val AGENT_CONTINUE_PROGRESS_PREFIX: String = "上次进度："

/** Appended when the run stopped but produced no usable handoff (stopped before the first step). */
const val AGENT_CONTINUE_INTERRUPTED_SUFFIX: String = "上次被中断，请接着完成原任务。"

/**
 * Source-compatible 3-argument planner: decides whether a stopped run may be continued and what
 * goal the successor starts from.
 *
 * Pure: no clock, no I/O, no state mutation; identical arguments always give an identical plan.
 */
fun planContinue(
    stoppedRun: AgentRunState,
    handoff: AgentStopHandoffSummary?,
    originalGoal: String = ""
): ContinuePlan = planContinue(
    stoppedRun = stoppedRun,
    handoff = handoff,
    originalGoal = originalGoal,
    context = null
)

/**
 * Structured overload (S03) carrying predecessor identity, verified actions, pending goals,
 * pending interjections, active surface, and next verification check.
 *
 * Terminal states ([AgentRunState.SUCCEEDED], [AgentRunState.FAILED], [AgentRunState.CANCELLED],
 * [AgentRunState.SUPERSEDED]) are strictly refused and never leak predecessor handoff metadata.
 */
fun planContinue(
    stoppedRun: AgentRunState,
    handoff: AgentStopHandoffSummary?,
    originalGoal: String = "",
    context: ContinueHandoffContext?
): ContinuePlan {
    if (stoppedRun.isTerminal) {
        return when (stoppedRun) {
            AgentRunState.SUCCEEDED -> refuse("已完成的任务不需要继续。")
            AgentRunState.FAILED -> refuse("上一轮是失败结束，不能直接续跑，请重新开始一个任务。")
            AgentRunState.CANCELLED -> refuse("任务已被取消，被取消的轮次不会续跑，请重新开始一个任务。")
            AgentRunState.SUPERSEDED -> refuse("该轮运行已被后面的运行取代，请从最新的一轮继续。")
            else -> refuse("任务已处于终态（${stoppedRun.name}），不能继续。")
        }
    }
    return when (stoppedRun) {
        AgentRunState.PAUSED -> {
            val normalizedContext = context?.normalized()
            ContinuePlan(
                canContinue = true,
                seedGoal = seedGoalFor(originalGoal, handoff, normalizedContext),
                reason = "上一轮已暂停，可以从停止处继续。",
                predecessorRunId = normalizedContext?.predecessorRunId,
                predecessorEpoch = normalizedContext?.predecessorEpoch,
                verifiedActions = normalizedContext?.verifiedActions.orEmpty(),
                pendingGoals = normalizedContext?.pendingGoals.orEmpty(),
                pendingInterjections = normalizedContext?.pendingInterjections.orEmpty(),
                activeSurface = normalizedContext?.activeSurface,
                nextCheck = normalizedContext?.nextCheck
            )
        }

        AgentRunState.NEEDS_REVIEW -> refuse("上一轮结束时有未决的审批或校验，需要先处理它才能继续。")

        AgentRunState.INTERRUPTED -> refuse("上一轮是被系统中断的，恢复流程会把它变成已暂停，恢复完成前不能继续。")

        // Still holding the active slot: queueing a second execution over it is never allowed.
        AgentRunState.QUEUED,
        AgentRunState.RUNNING,
        AgentRunState.WAITING_RESOURCE,
        AgentRunState.WAITING_APPROVAL,
        AgentRunState.WAITING_USER,
        AgentRunState.PAUSING,
        AgentRunState.STOPPING -> refuse("任务还在运行中（${stoppedRun.name}），请先停止它再继续。")

        AgentRunState.SUCCEEDED,
        AgentRunState.FAILED,
        AgentRunState.CANCELLED,
        AgentRunState.SUPERSEDED -> refuse("任务已处于终态（${stoppedRun.name}），不能继续。")
    }
}

private fun ContinueHandoffContext.normalized(): ContinueHandoffContext = copy(
    predecessorRunId = predecessorRunId?.trim()?.takeIf { it.isNotEmpty() },
    predecessorEpoch = predecessorEpoch?.takeIf { it > 0L },
    verifiedActions = verifiedActions.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
    pendingGoals = pendingGoals.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
    pendingInterjections = pendingInterjections.map { it.trim() }.filter { it.isNotEmpty() },
    activeSurface = activeSurface?.trim()?.takeIf { it.isNotEmpty() },
    nextCheck = nextCheck?.trim()?.takeIf { it.isNotEmpty() }
)

/**
 * Builds the successor goal. When [context] is null, output is byte-identical to the legacy
 * 3-argument planner.
 */
private fun seedGoalFor(
    originalGoal: String,
    handoff: AgentStopHandoffSummary?,
    context: ContinueHandoffContext?
): String {
    val goal = originalGoal.trim()
    val progress = handoff?.leftToDo
        ?.trim()
        ?.takeIf { it.isNotEmpty() && it != AGENT_STOP_HANDOFF_NONE }
    val base = if (progress == null) {
        if (goal.isEmpty()) {
            AGENT_CONTINUE_INTERRUPTED_SUFFIX
        } else {
            "$goal\n\n$AGENT_CONTINUE_INTERRUPTED_SUFFIX"
        }
    } else {
        val suffix = "$AGENT_CONTINUE_PROGRESS_PREFIX$progress"
        if (goal.isEmpty()) suffix else "$goal\n\n$suffix"
    }
    if (context == null) return capSeedGoal(base)
    val extras = ArrayList<String>(5)
    if (context.verifiedActions.isNotEmpty()) {
        extras += "已验证：${context.verifiedActions.joinToString("；")}"
    }
    if (context.pendingGoals.isNotEmpty()) {
        extras += "待完成：${context.pendingGoals.joinToString("；")}"
    }
    if (context.pendingInterjections.isNotEmpty()) {
        extras += "待处理插话：${context.pendingInterjections.joinToString("；")}"
    }
    context.activeSurface?.let { surface ->
        extras += "当前载体：$surface"
    }
    context.nextCheck?.let { check ->
        extras += "下一检查：$check"
    }
    return capSeedGoal(if (extras.isEmpty()) base else "$base\n${extras.joinToString("\n")}")
}

/** Hard cap with an ellipsis, so a long goal plus handoff can never exceed the budget. */
private fun capSeedGoal(text: String): String =
    if (text.length <= AGENT_CONTINUE_MAX_SEED_GOAL_CHARS) {
        text
    } else {
        text.take(AGENT_CONTINUE_MAX_SEED_GOAL_CHARS - 1) + "…"
    }

/** A refusal carries no goal or handoff context: seeding one would look like an offer to run. */
private fun refuse(reason: String): ContinuePlan =
    ContinuePlan(canContinue = false, seedGoal = "", reason = reason)
