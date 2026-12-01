package com.muyuchat.mca.agent.notify

import com.muyuchat.core.agent.contract.AgentContract
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentRunState

/**
 * 「任务需要你」通知的纯决策层。
 *
 * 为什么把这里做成纯函数而不是直接写在通知构建器里：这一层要回答"发不发 / 刷新还是替换 /
 * 要不要撤"，而它依赖的是状态机语义（哪些状态需要人介入、陈旧通知怎么办、同一 run 是否已有一条）。
 * 纯函数才能在没有 Android 的 JVM 测试里逐条证明这些语义，避免"通知发了但用户点不回来"
 * 或"陈旧通知把新任务停掉"这类只能真机复现的事故。
 */

/** 需要用户介入的两类等待。它们的区别只影响文案，不改变安全规则。 */
enum class AgentAttentionKind { QUESTION, APPROVAL }

/**
 * 状态 → 是否需要人介入。
 *
 * 只有 WAITING_USER（提问）与 WAITING_APPROVAL（审批）值得把用户叫回来：
 * 这两种状态下 run 会一直停在原地看着用户，人不在聊天页就等于永远不动。
 * 其余状态要么在自驱执行（RUNNING/QUEUED/PAUSING/STOPPING），要么已经终止；
 * 尤其 PAUSED / NEEDS_REVIEW 不是"等人"而是"已停"，发通知会变成骚扰。
 */
object AgentAttentionPolicy {
    fun attentionFor(state: AgentRunState): AgentAttentionKind? = when (state) {
        AgentRunState.WAITING_USER -> AgentAttentionKind.QUESTION
        AgentRunState.WAITING_APPROVAL -> AgentAttentionKind.APPROVAL
        else -> null
    }

    /** 进入 RUNNING 或任何终态都必须撤销卡片：卡片描述的时刻已经过去。 */
    fun mustWithdraw(state: AgentRunState): Boolean = attentionFor(state) == null

    /**
     * 用户已经在前台且正好看着这个会话时不要弹：他当场就能看到问题，
     * 再来一条通知只是噪音。会话未知时**不**算"正在看"，宁可多发也不漏发。
     */
    fun shouldSuppress(
        appForeground: Boolean,
        currentSessionId: String?,
        targetSessionId: String?
    ): Boolean = appForeground &&
        !targetSessionId.isNullOrBlank() &&
        currentSessionId == targetSessionId
}

/**
 * 通知携带的最小身份：runId + epoch 绑定，另加可选会话 id 用于导航。
 *
 * 刻意不携带 goal、路径、工具参数、模型输出：通知会显示在锁屏和通知栏，
 * 任何任务内容都会变成"路过的人也能读到"的泄漏面。
 */
data class AgentAttentionTarget(
    val runId: String,
    val epoch: Long,
    val sessionId: String?
) {
    init {
        AgentContract.requireId(runId, "attention runId")
        require(epoch > 0L) { "attention epoch must be positive" }
        require(sessionId == null || sessionId.isNotBlank()) {
            "attention sessionId must be null or non-blank"
        }
    }

    /** 同一个 run、同一代执行才算"还是那条任务"。epoch 递增正是用来区分新一次的。 */
    fun matches(other: AgentAttentionTarget?): Boolean =
        other != null && other.runId == runId && other.epoch == epoch

    companion object {
        fun of(run: AgentRun, sessionId: String?): AgentAttentionTarget =
            AgentAttentionTarget(runId = run.runId, epoch = run.epoch, sessionId = sessionId)
    }
}

/** 通知栏上的一条需要你处理的卡片文案；只由状态与身份派生。 */
data class AgentAttentionCopy(
    val title: String,
    val text: String
)

/**
 * 文案构造器。函数签名里只有 [AgentAttentionKind] 与 [AgentAttentionTarget]，
 * 所以任务内容在类型层面就进不来——脱敏是结构保证，而不是"记得别拼进去"。
 */
object AgentAttentionContent {
    fun copy(kind: AgentAttentionKind, target: AgentAttentionTarget): AgentAttentionCopy {
        val title = when (kind) {
            AgentAttentionKind.QUESTION -> "任务在等你的答复"
            AgentAttentionKind.APPROVAL -> "任务在等你的授权"
        }
        // runId 只保留短尾：足够对照任务列表，又不把完整标识写进锁屏。
        val tail = target.runId.takeLast(RUN_REF_CHARS)
        return AgentAttentionCopy(
            title = title,
            text = "任务 #$tail · 第 ${target.epoch} 次 · 点按打开会话处理"
        )
    }

    private const val RUN_REF_CHARS = 6
}

/** 当前通知栏上实际显示的是哪一条（用于去重与收敛）。 */
data class AgentAttentionShown(
    val runId: String,
    val epoch: Long
) {
    fun matches(target: AgentAttentionTarget): Boolean =
        runId == target.runId && epoch == target.epoch

    companion object {
        fun of(target: AgentAttentionTarget): AgentAttentionShown =
            AgentAttentionShown(target.runId, target.epoch)
    }
}

/** 一次更新要对通知栏做的事。 */
sealed interface AgentAttentionAction {
    /** 新出现一条"需要你"，可以提示（带声/震动由渠道决定）。 */
    data class Show(val target: AgentAttentionTarget, val kind: AgentAttentionKind) :
        AgentAttentionAction

    /** 同一条任务的最新快照：只刷新内容，不再提示第二次。 */
    data class Refresh(val target: AgentAttentionTarget, val kind: AgentAttentionKind) :
        AgentAttentionAction

    /** 撤掉卡片（进入 RUNNING、终态，或用户已经在看）。 */
    data object Clear : AgentAttentionAction

    /** 无事可做。 */
    data object None : AgentAttentionAction
}

/**
 * 唯一的"该不该发"状态机。
 *
 * 输入是：通知栏现状 + 最新 run 快照 + 该 run 绑定的会话 + 前台/当前会话。
 * 输出直接对应通知操作，所以调用方不需要自己再写一套 if，去重与收敛只有一处实现。
 *
 * 收敛规则：全局只有一条"需要你"卡片。换任务时用同一个通知 id 覆盖，
 * 因此"旧任务还挂在通知栏、新任务的通知却排到后面"不会发生。
 */
object AgentAttentionPlanner {
    /**
     * @param state 最新 run 状态；null 表示"现在没有 run"（例如 run 已被清掉）。
     * @param target 该 run 的身份 + 绑定会话；与 [state] 同时为 null 或同时非 null。
     */
    fun plan(
        shown: AgentAttentionShown?,
        state: AgentRunState?,
        target: AgentAttentionTarget?,
        appForeground: Boolean,
        currentSessionId: String?
    ): AgentAttentionAction {
        if (state == null || target == null) {
            return if (shown != null) AgentAttentionAction.Clear else AgentAttentionAction.None
        }
        val kind = AgentAttentionPolicy.attentionFor(state)
        if (kind == null) {
            // RUNNING、终态以及其他"不等人"的状态：既有卡片一律撤销。
            return if (shown != null) AgentAttentionAction.Clear else AgentAttentionAction.None
        }
        if (AgentAttentionPolicy.shouldSuppress(appForeground, currentSessionId, target.sessionId)) {
            // 用户已经在前台看这个会话：不发；若之前发过，也一并撤掉。
            return if (shown != null) AgentAttentionAction.Clear else AgentAttentionAction.None
        }
        if (shown == null) return AgentAttentionAction.Show(target, kind)
        return if (shown.matches(target)) {
            AgentAttentionAction.Refresh(target, kind)
        } else {
            AgentAttentionAction.Show(target, kind)
        }
    }
}

/** 通知点按可能请求的动作。只有"打开会话"是无害的；其余两项必须先通过身份校验。 */
enum class AgentAttentionRequest { OPEN, STOP, APPROVE }

/** 点按的最终决定。 */
sealed interface AgentAttentionTapDecision {
    /** 只打开会话。[stale] 为真表示这条通知已经过期（任务已结束或换了新一次执行）。 */
    data class OpenConversation(val sessionId: String?, val stale: Boolean) :
        AgentAttentionTapDecision

    /** runId + epoch 与当前 run 完全一致，才允许把动作交给真正的 owner 处理。 */
    data class Forward(val request: AgentAttentionRequest) : AgentAttentionTapDecision
}

/**
 * 陈旧通知的防护闸门。
 *
 * 必须遵守：只要 runId 或 epoch 与"当下真实的 run"不一致，就**只**打开会话，
 * 绝不停止、绝不批准。理由：通知是异步到达的，用户可能隔很久才点；
 * 期间任务可能已经结束、可能已经进入新一次执行（epoch+1），
 * 拿旧卡片去执行动作就会停掉/批准一条根本不是它的任务。
 */
object AgentAttentionTapRouter {
    fun decide(
        tap: AgentAttentionTarget,
        active: AgentAttentionTarget?,
        request: AgentAttentionRequest
    ): AgentAttentionTapDecision {
        val exact = tap.matches(active) && active != null
        if (request != AgentAttentionRequest.OPEN && !exact) {
            return AgentAttentionTapDecision.OpenConversation(
                sessionId = tap.sessionId,
                stale = true
            )
        }
        if (request == AgentAttentionRequest.OPEN) {
            return AgentAttentionTapDecision.OpenConversation(
                sessionId = tap.sessionId,
                stale = !exact
            )
        }
        return AgentAttentionTapDecision.Forward(request)
    }
}
