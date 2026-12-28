package com.muyuchat.feature.chat

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.muyuchat.core.chat.agent.surface.ChatAgentLiveRunUi
import com.muyuchat.core.chat.agent.surface.ChatAgentStepUi
import com.muyuchat.core.chat.agent.surface.ChatAgentTraceUi

/**
 * 运行卡的**全部译文**：状态行、步骤标题、暂停原因、步骤副行。
 *
 * ## 为什么从卡片里拆出来
 *
 * 这些函数是纯"token → 文案"的查表，与卡片的排版、计时、成本计算没有关系。混在
 * `AgentLiveRunCard.kt` 里会让那个文件每加一种文案就长一截（它已从 249 行涨到 545 行，
 * 其中一半是翻译表）。拆开后：卡片只负责布局与动画，文案集中在一处便于中英对照审查。
 *
 * ## 共同边界
 *
 * 全部只做渲染期翻译，输入一律是 app 数据层搬来的 token。数据层（suspend 查询层）没有
 * Context，因此不产出任何用户可见文案——这条边界从任务列表、运行状态一路沿用到这里。
 *//**
 * 运行卡的状态行：把 wire token 翻译成"人的一句话"，未知 token 原样显示。
 *
 * ## 两个维度分开翻译
 *
 * [ChatAgentLiveRunUi.awaitingUser] 优先于 token：不管是提问还是审批，用户要做的都是"回我一句"，
 * 所以先判它在等人；否则再按 token 说"在排队/在执行/在等资源"。
 *
 * ## 为什么不去数据层拼好
 *
 * 数据层是 suspend 查询层，没有也不该拿 Context。译文只能在这里做——这和任务列表
 * （agentTaskStatusText）是同一条边界。
 */
@Composable
internal fun agentLiveRunStatusText(run: ChatAgentLiveRunUi): String = when {
    run.awaitingUser && run.statusToken == "WAITING_APPROVAL" ->
        stringResource(R.string.agent_live_run_status_waiting_approval)
    run.awaitingUser && run.statusToken == "WAITING_TAKEOVER" ->
        stringResource(R.string.agent_live_run_status_waiting_takeover)
    run.awaitingUser -> stringResource(R.string.agent_live_run_status_awaiting_user)
    else -> when (run.statusToken) {
        "QUEUED" -> stringResource(R.string.agent_live_run_status_queued)
        "LOADING" -> stringResource(R.string.agent_live_run_status_loading)
        "REASONING" -> stringResource(R.string.agent_live_run_status_reasoning)
        "OBSERVING_SCREEN" -> stringResource(R.string.agent_live_run_status_observing_screen)
        "EXECUTING_ACTION" -> stringResource(R.string.agent_live_run_status_executing_action)
        "VERIFYING" -> stringResource(R.string.agent_live_run_status_verifying)
        "RUNNING" -> stringResource(R.string.agent_live_run_status_running)
        "WAITING_RESOURCE" -> stringResource(R.string.agent_live_run_status_waiting_resource)
        "PAUSING" -> stringResource(R.string.agent_live_run_status_pausing)
        "STOPPING" -> stringResource(R.string.agent_live_run_status_stopping)
        "PAUSED" -> stringResource(R.string.agent_live_run_status_paused)
        "NEEDS_REVIEW" -> stringResource(R.string.agent_live_run_status_needs_review)
        "WAITING_APPROVAL" -> stringResource(R.string.agent_live_run_status_waiting_approval)
        "WAITING_TAKEOVER" -> stringResource(R.string.agent_live_run_status_waiting_takeover)
        "WAITING_USER" -> stringResource(R.string.agent_live_run_status_awaiting_user)
        "SUCCEEDED" -> stringResource(R.string.agent_live_run_status_succeeded)
        "FAILED" -> stringResource(R.string.agent_live_run_status_failed)
        "CANCELLED" -> stringResource(R.string.agent_live_run_status_cancelled)
        else -> run.statusToken
    }
}

/**
 * 步骤标题：把 `ChatAgentStepUi.title` 里的 token 翻译成一句话。
 *
 * ## 三种 token
 *
 * - 具体工具（`read_text` / `launch_app` …）→ `agent_step_title_<token>`；
 * - `family:<族>`（具体工具未注册）→ `agent_step_title_family_<族>`，例如"操作手机"；
 * - `kind:<种类>`（连工具 key 都没有）→ 模型的思考/问答/审批对应文案。
 *
 * token 为空时回退到 step 的原始 `type`：那是 journal 的 wire 值，显示出来虽然生硬，但
 * 比空白好诊断。`raw:<key>` 同理——它意味着"连家族都不认识"，暴露原始 key 是刻意的。
 */
@Composable
internal fun agentStepTitleText(token: String, stepType: String): String {
    if (token.isBlank()) return stepType
    return when {
        token.startsWith("family:") -> familyStepTitle(token.removePrefix("family:")) ?: token
        token.startsWith("kind:") -> kindStepTitle(token.removePrefix("kind:")) ?: token
        token.startsWith("raw:") -> token.removePrefix("raw:")
        else -> toolStepTitle(token) ?: token
    }
}

@Composable
internal fun toolStepTitle(token: String): String? = when (token) {
    "screen" -> stringResource(R.string.agent_step_title_screen)
    "launch_app" -> stringResource(R.string.agent_step_title_launch_app)
    "device_info" -> stringResource(R.string.agent_step_title_device_info)
    "device_status" -> stringResource(R.string.agent_step_title_device_status)
    "notify" -> stringResource(R.string.agent_step_title_notify)
    "clipboard_write" -> stringResource(R.string.agent_step_title_clipboard_write)
    "open_url" -> stringResource(R.string.agent_step_title_open_url)
    "open_notification_settings" -> stringResource(R.string.agent_step_title_open_notification_settings)
    "read_text" -> stringResource(R.string.agent_step_title_read_text)
    "write_text" -> stringResource(R.string.agent_step_title_write_text)
    "edit_text" -> stringResource(R.string.agent_step_title_edit_text)
    "list_dir" -> stringResource(R.string.agent_step_title_list_dir)
    "search_text" -> stringResource(R.string.agent_step_title_search_text)
    "write_artifact" -> stringResource(R.string.agent_step_title_write_artifact)
    "exec_command" -> stringResource(R.string.agent_step_title_exec_command)
    else -> null
}

@Composable
internal fun familyStepTitle(family: String): String? = when (family) {
    "device" -> stringResource(R.string.agent_step_title_family_device)
    "workspace" -> stringResource(R.string.agent_step_title_family_workspace)
    "artifact" -> stringResource(R.string.agent_step_title_family_artifact)
    "terminal" -> stringResource(R.string.agent_step_title_family_terminal)
    "browser" -> stringResource(R.string.agent_step_title_family_browser)
    "memory" -> stringResource(R.string.agent_step_title_family_memory)
    "pkg" -> stringResource(R.string.agent_step_title_family_pkg)
    else -> null
}

@Composable
internal fun kindStepTitle(kind: String): String? = when (kind) {
    "model" -> stringResource(R.string.agent_step_title_kind_model)
    "user_question" -> stringResource(R.string.agent_step_title_kind_user_question)
    "approval" -> stringResource(R.string.agent_step_title_kind_approval)
    "tool" -> stringResource(R.string.agent_step_title_kind_tool)
    "run" -> stringResource(R.string.agent_step_title_kind_run)
    "artifact" -> stringResource(R.string.agent_step_title_kind_artifact)
    "other" -> stringResource(R.string.agent_step_title_kind_other)
    else -> null
}

/**
 * 「为什么停了」：把暂停原因 token 翻译成一句可操作的话。
 *
 * ## token 形态
 *
 * - `reason:<码>` → `agent_stop_reason_<码>`：已知暂停原因，写成"接下来怎么办"而不是内部事实
 *   （`FOREGROUND_SERVICE_UNAVAILABLE` 不是给人看的，"切回 MCA 后可继续"才是）；
 * - `reason_raw:<码>` → 原样显示码：未映射的原因**绝不**替换成猜测，保留诊断价值；
 * - 空 → 空（不渲染，见调用处的 isNotBlank 判断）。
 */
@Composable
internal fun agentStopReasonText(token: String): String = when {
    token.startsWith("reason_raw:") -> token.removePrefix("reason_raw:")
    token.startsWith("reason:") -> reasonTokenText(token.removePrefix("reason:")) ?: token
    else -> token
}

@Composable
internal fun reasonTokenText(code: String): String? = when (code) {
    "RESOURCE_BUSY" -> stringResource(R.string.agent_stop_reason_resource_busy)
    "APPROVAL_EXPIRED" -> stringResource(R.string.agent_stop_reason_approval_expired)
    "APPROVAL_STALE" -> stringResource(R.string.agent_stop_reason_approval_stale)
    "MODEL_PROTOCOL_ERROR" -> stringResource(R.string.agent_stop_reason_model_protocol_error)
    "MODEL_BINDING_CHANGED" -> stringResource(R.string.agent_stop_reason_model_binding_changed)
    "CONTEXT_LIMIT" -> stringResource(R.string.agent_stop_reason_context_limit)
    "PERMISSION_DENIED_LOOP" -> stringResource(R.string.agent_stop_reason_permission_denied_loop)
    "BUDGET_LIMIT" -> stringResource(R.string.agent_stop_reason_budget_limit)
    "FOREGROUND_SERVICE_UNAVAILABLE" -> stringResource(R.string.agent_stop_reason_foreground_service_unavailable)
    "USER_REQUESTED" -> stringResource(R.string.agent_stop_reason_user_requested)
    "INTERRUPTED" -> stringResource(R.string.agent_stop_reason_interrupted)
    "UNKNOWN" -> stringResource(R.string.agent_stop_reason_unknown)
    else -> null
}

/**
 * 运行卡的步骤副行：优先拼"第 N 步已完成"，没有状态就用 journal 原文。
 *
 * ## 为什么不是直接用 summary
 *
 * `ChatAgentStepUi.summary` 有两个来源：轨迹气泡里是事件原文（诊断依据，必须原样显示），
 * 运行卡里以前是数据层拼好的中文。现在数据层只给 `stepStatus` token，所以这条派生行在渲染期拼，
 * 而 `summary` 仍留给轨迹气泡。
 *
 * 状态 token 未知（空）时回退到 `summary`：宁可显示原文，也不要拼一个"第 N 步"的空壳。
 */
@Composable
internal fun agentStepLineText(step: ChatAgentStepUi): String {
    val ordinal = step.sequence + 1
    // `run.terminal` 与 `protocol.error` 的 summary 是 wire 值或模型输出残片
    // （真机见过 ```jsonjson" 与 ```json_object_escaped_json:{"artifactIds":[...]}），
    // 直接显示等于把内部细节和半截围栏丢给用户。这里按**事件类型**改写成固定文案——
    // 判据是稳定枚举，不存在"这段 summary 脏不脏"的模糊判断，
    // 因此历史脏数据也一并被拦住。
    val typedLine = eventTypedStepLineText(step.type)
    return when {
        typedLine != null -> typedLine
        step.stepStatus.isBlank() -> step.summary
        step.stepStatus == "SUCCEEDED" ->
            stringResource(R.string.agent_step_line_succeeded, ordinal.toInt())
        step.stepStatus == "RUNNING" ->
            stringResource(R.string.agent_step_line_running, ordinal.toInt())
        step.stepStatus == "FAILED" ->
            stringResource(R.string.agent_step_line_failed, ordinal.toInt())
        step.stepStatus == "CANCELLED" ->
            stringResource(R.string.agent_step_line_cancelled, ordinal.toInt())
        else -> stringResource(R.string.agent_step_line_plain, ordinal.toInt())
    }
}

/**
 * 轨迹气泡右列的正文：与 [agentStepLineText] 共用同一套类型分流。
 *
 * ## 为什么必须是一个共享函数
 *
 * 轨迹气泡里有两处独立渲染：运行卡走 [agentStepLineText]（含状态分行），
 * 展开的轨迹走 `AgentTraceBubble` 的 `step.summary`。R179 只改了前者，
 * 结果是**同一份数据在展开视图里照样显示 wire 值**（真机 2026-11-13：
 * `terminal=SUCCEEDED`、`PROTOCOL_INVALID_JSON`、`attemptOrdinal=1 step=0` 全部原样可见）。
 * 把"右列正文"收敛成一个函数，两处都调它，就不会再出现"改了一处漏另一处"。
 */
@Composable
internal fun agentStepBodyText(step: ChatAgentStepUi): String {
    eventTypedStepLineText(step.type)?.let { return it }
    // 以下三类 summary 同样是机器值，不适合直接给用户看。
    return when {
        step.type == "model.attempt_started" -> stringResource(R.string.agent_step_line_model_started)
        step.type == "model.attempt_settled" -> stringResource(R.string.agent_step_line_model_settled)
        step.type.startsWith("protocol.") -> stringResource(R.string.agent_step_line_protocol_error)
        else -> step.summary
    }
}

/**
 * 事件类型专属的正文；返回 null 表示"该类型没有专属文案，按原来的规则渲染"。
 *
 * 只覆盖那两类 summary **本来就是机器值**的事件。其他事件（工具结果、产物提交等）
 * 的 summary 是运行时的**人话摘要**，继续显示它们才有信息量。
 */
@Composable
internal fun eventTypedStepLineText(type: String): String? = when {
    type == "run.terminal" -> stringResource(R.string.agent_step_line_run_terminal)
    type == "protocol.error" -> stringResource(R.string.agent_step_line_protocol_error)
    else -> null
}

/**
 * 已完成一轮的成本行：「12 个 token · 已耗时 3分10秒 · 模型往返 4 次」。
 *
 * ## 为什么在轨迹里补这一行
 *
 * 运行卡只在 run 活着时存在，一结算就消失——"这轮花了多少"随之消失。而用户恰恰是**事后**
 * 才关心成本。轨迹是历史面，它本来就是事后看的地方。
 *
 * ## 复用既有文案与格式，不另造一套
 *
 * 三条文案与运行卡完全一致（`agent_live_run_card_cost_*`），数字格式化也用同一批纯函数
 * （`agentCostCountText` / `agentCostElapsedOf`）。同一次运行在两处必须读出同一种口径，
 * 另造一套只会让用户怀疑其中一个数字是错的。
 *
 * 全部为 null 时返回空串（不渲染）；`costEstimated` 为真时只标在 token 段上——模型往返是计数、
 * 用时是墙钟，都是实测值。
 */
@Composable
internal fun completedCostLine(trace: ChatAgentTraceUi): String {
    // 先落成局部变量：跨模块的 public 属性无法 smart cast，直接判空后取值会编译失败。
    val tokens = trace.generatedTokens?.takeIf { it > 0 }
    val tokensPart = if (tokens == null) {
        ""
    } else if (trace.costEstimated) {
        stringResource(R.string.agent_live_run_card_cost_tokens_estimated, agentCostCountText(tokens))
    } else {
        stringResource(R.string.agent_live_run_card_cost_tokens, agentCostCountText(tokens))
    }
    val elapsedPart = agentCostElapsedOf(trace.elapsedMillis)?.let { elapsed ->
        stringResource(R.string.agent_live_run_card_cost_elapsed, agentCostElapsedText(elapsed))
    }.orEmpty()
    val roundTrips = trace.modelRoundTrips?.takeIf { it > 0 }
    val roundTripsPart = if (roundTrips == null) {
        ""
    } else {
        stringResource(
            R.string.agent_live_run_card_cost_model_round_trips,
            agentCostCountText(roundTrips)
        )
    }
    return joinAgentCostParts(listOf(tokensPart, elapsedPart, roundTripsPart))
}

/**
 * 这一步距离上一步过了多久（毫秒），无法判断时返回 null。
 *
 * ## 为什么差值可信、绝对时间不可信
 *
 * `ChatAgentStepUi.atMillis` 来自运行时的**单调时钟**（`AgentSystemMonotonicClock` =
 * `nanoTime()/1e6`），所以它的绝对值没有"日期"含义，但**同一次运行内两点之差**恰好是单调钟
 * 唯一可靠的用法。这也是我们不去显示"发生于 14:03"的原因——那个值本来就是错的（见 BACKLOG P1）。
 *
 * ## 为什么首步不给值
 *
 * 第一步没有前驱；用 run 的起点来算会混入排队时间，读起来像"第一步特别慢"。
 * 宁可空着，也不给一个会误导人的数字。
 *
 * 返回 null 也覆盖：时间戳缺失（<=0）、顺序倒退（负数）。
 */
internal fun agentStepGapMillis(steps: List<ChatAgentStepUi>, index: Int): Long? {
    if (index <= 0 || index >= steps.size) return null
    val previous = steps[index - 1].atMillis
    val current = steps[index].atMillis
    if (previous <= 0L || current <= 0L) return null
    val gap = current - previous
    // 上界与前端的"已耗时"同一口径：超过 24 小时的间隔不可能是真实的步间耗时，
    // 只会是**历史脏时间戳**造成的（2026-11-13 真机在旧 run 上显示过
    // `498227小时33分20秒`——那条 run 的 createdAt 是早期单调钟写入的）。
    // 宁可不显示，也不要把一个荒谬的数字摆在用户眼前。
    return gap.takeIf { it > 0L && it <= MAX_STEP_GAP_MILLIS }
}

/** 步间耗时的可信上界：与 `AgentRunElapsed.MAX_PLAUSIBLE_SPAN_MILLIS` 一致（24 小时）。 */
internal const val MAX_STEP_GAP_MILLIS: Long = 24L * 60L * 60L * 1000L

/**
 * 步间耗时低于这个值时**不显示**。
 *
 * 阈值放在这里而不是渲染处：它是"多久才算值得说"的口径，属于展示策略的一部分，
 * 与 `agentStepGapMillis` 的口径相邻，便于一起审阅。1 秒以下全是"0.2s"级噪音，
 * 会把一屏几十步淹掉；而长耗时正是"工具卡了 30 秒"这类问题的唯一可见证据。
 */
internal const val MIN_STEP_GAP_FOR_LABEL_MILLIS: Long = 1_000L

/** Localized short execution-surface badge label, or blank when the run has no screen surface. */
@Composable
internal fun agentSurfaceBadgeText(surfaceLabel: String): String = when (surfaceLabel.trim()) {
    "virtual_screen", "虚拟屏", "后台虚拟屏" -> stringResource(R.string.chat_live_background)
    "main_screen", "主屏", "当前主屏" -> stringResource(R.string.chat_live_surface_main_short)
    else -> surfaceLabel.trim()
}

/** Localized receipt label for the latest steering command; never echoes private prompt text. */
@Composable
internal fun agentSteeringReceiptText(receipt: ChatAgentSteeringReceipt): String = when (receipt.status) {
    "SUBMITTING" -> stringResource(R.string.agent_live_run_card_steering_submitting)
    "ACCEPTED" -> stringResource(R.string.agent_live_run_card_steering_accepted)
    "QUEUED" -> stringResource(R.string.agent_live_run_card_steering_queued)
    "CLAIMED" -> stringResource(R.string.agent_live_run_card_steering_claimed)
    "INCLUDED" -> stringResource(R.string.agent_live_run_card_steering_included)
    "APPLIED" -> stringResource(R.string.agent_live_run_card_steering_applied)
    "WITHDRAWN" -> stringResource(R.string.agent_live_run_card_steering_withdrawn)
    "INEFFECTIVE" -> stringResource(R.string.agent_live_run_card_steering_ineffective)
    "REJECTED" -> stringResource(R.string.agent_live_run_card_steering_rejected)
    else -> ""
}

/** Honest unconfirmed message per action so a 5s timeout never masquerades as success. */
@Composable
internal fun agentPendingActionUnconfirmedText(action: AgentPendingRunAction): String = when (action) {
    AgentPendingRunAction.STOP -> stringResource(R.string.agent_live_run_card_stop_unconfirmed)
    AgentPendingRunAction.PAUSE -> stringResource(R.string.agent_live_run_card_pause_unconfirmed)
    AgentPendingRunAction.CONTINUE -> stringResource(R.string.agent_live_run_card_continue_unconfirmed)
    AgentPendingRunAction.SWITCH_MAIN -> stringResource(R.string.agent_live_run_card_action_unconfirmed)
    AgentPendingRunAction.RETRY_VIRTUAL -> stringResource(R.string.agent_live_run_card_action_unconfirmed)
    AgentPendingRunAction.RECOVER_INTERJECTION -> stringResource(R.string.agent_live_run_card_action_unconfirmed)
    AgentPendingRunAction.SUBMIT_INTERACTION -> stringResource(R.string.agent_live_run_card_submit_unconfirmed)
}
