package com.muyuchat.feature.chat

import com.muyuchat.core.chat.agent.surface.ChatAgentInteractionUi
import com.muyuchat.core.chat.agent.surface.ChatAgentLiveRunUi
import com.muyuchat.core.chat.agent.surface.ChatAgentStepUi
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import androidx.compose.ui.res.pluralStringResource

/**
 * The in-flight agent turn, shown in the transcript the moment it is accepted.
 *
 * ## What it has to communicate
 *
 * Three things, in this order: *something is happening*, *what it is doing*, and *it has done N
 * things so far*. The pulsing dot covers the first (motion is the only honest signal for "waiting on
 * something you cannot see"), the status line covers the second, and the step counter covers the
 * third — a number that keeps rising is what separates "still working" from "wedged".
 *
 * ## Why it is not expandable into a full trace here
 *
 * The steps are shown inline only for the newest few. A live run can produce hundreds of rows, and
 * the finished turn already offers the full timeline through [AgentTraceBubble]; expanding a running
 * run would compete with the scroll position the user is trying to hold.
 */
@Composable
internal fun AgentLiveRunCard(
    run: ChatAgentLiveRunUi,
    modifier: Modifier = Modifier,
    /**
     * 这一轮正在等人回答/审批的交互。
     *
     * ## 为什么卡片必须有它（真机缺陷，2026-11-14）
     *
     * 运行**还没结束时**根本不存在「Agent 总结」消息，所以审批/问答卡片只在完成后的
     * 轨迹气泡里是**看不到**的。而这张 live 卡片恰恰是运行中唯一在屏的东西 ——
     * 结果就是：卡片显示「等待你答复或授权」，却**没有任何按钮**，
     * 需要审批的工具（`device.screen`、`http.get`、`terminal.exec`、写外部）
     * 在聊天里点不到批准，run 永远停在那里。
     */
    interaction: ChatAgentInteractionUi? = null,
    onAnswerQuestion: (runId: String, revision: Long, questionId: String, answer: String) -> Unit =
        { _, _, _, _ -> },
    onResolveApproval: (runId: String, revision: Long, approvalId: String, allow: Boolean) -> Unit =
        { _, _, _, _ -> },
    /** 停止这一轮。null 表示宿主没提供该能力，此时不渲染按钮。 */
    onStop: (() -> Unit)? = null,
    /**
     * 暂停这一轮，把手机交回用户。
     *
     * 这是「接管」的入口：Agent 需要人来做它无权做的事（输密码、点验证码、扫码支付）时，
     * 它先退到一边，用户自己操作完再继续。null 表示宿主没提供该能力。
     */
    onPause: (() -> Unit)? = null,
    /** 从暂停处继续（走 `ContinueAgentTask`，由暂停时的交接摘要重新起步）。 */
    onContinue: (() -> Unit)? = null,
    /** 打开「Agent 任务」列表；null 时队列提示只是文字，不可点。 */
    onOpenTaskList: (() -> Unit)? = null,
) {
    var expanded by remember(run.runId, run.statusToken) { mutableStateOf(false) }
    val accent = MaterialTheme.colorScheme.primary


    // Read once in the composable scope: the counter carries a format argument, and the toggle label
    // depends on `expanded`, so picking a single resource id here keeps both out of the `Text`
    // argument list and out of the `clickable` lambda.
    val stepCountLabel = pluralStringResource(
        R.plurals.agent_live_run_card_step_count_p, run.stepCount, run.stepCount
    )
    val stopLabel = stringResource(R.string.agent_live_run_card_stop)
    val stoppingLabel = stringResource(R.string.agent_live_run_card_stopping)
    val pauseLabel = stringResource(R.string.agent_live_run_card_pause)
    val pausingLabel = stringResource(R.string.agent_live_run_card_pausing)
    val continueLabel = stringResource(R.string.agent_live_run_card_continue)
    val takeoverHint = stringResource(R.string.agent_live_run_card_takeover_hint)
    var stopRequested by remember(run.runId, run.statusToken) { mutableStateOf(false) }
    var pauseRequested by remember(run.runId, run.statusToken) { mutableStateOf(false) }
    // 暂停后 run 会落到 PAUSED；此时卡片改成「接管中」的说明 + 继续按钮。
    val takeover = agentLiveRunActions(run.statusToken, run.running)
    val paused = takeover.showContinue
    val detailsToggleLabel = stringResource(
        if (expanded) {
            R.string.agent_live_run_card_hide_details
        } else {
            R.string.agent_live_run_card_show_details
        }
    )

    // One infinite transition for the whole card rather than per-dot: the dot is the only animated
    // element, and a single driver keeps the card cheap while it is on screen for a long run.

    val liveBridge = LocalChatAgentLiveBridge.current
    val live = liveBridge?.snapshot?.collectAsState()?.value?.takeIf { it.runId == run.runId }
    LaunchedEffect(run.runId, run.statusToken, pauseRequested, stopRequested) {
        if (pauseRequested || stopRequested) {
            kotlinx.coroutines.delay(5_000L)
            pauseRequested = false
            stopRequested = false
        }
    }
    val hasPendingInteraction = interaction?.approval != null || interaction?.question != null
    val canopyShape = RoundedCornerShape(22.dp)
    val pillShape = RoundedCornerShape(999.dp)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            // 不透明底色 + 投影：这张卡是覆盖在聊天记录之上的紧凑停靠浮岛，
            // 防止底下正文透上来影响可读性；等待审批/提问时以琥珀边框强调。
            .shadow(elevation = 10.dp, shape = canopyShape)
            .background(MaterialTheme.colorScheme.surface, canopyShape)
            .border(
                width = if (hasPendingInteraction) 1.25.dp else 0.75.dp,
                color = if (hasPendingInteraction) {
                    Color(0xFFD97706).copy(alpha = 0.7f)
                } else {
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.52f)
                },
                shape = canopyShape
            )
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AgentLivePulseDot(running = run.running, accent = accent)
            Text(
                text = agentLiveRunStatusText(run),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp),
                fontWeight = FontWeight.SemiBold,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = stepCountLabel,
                modifier = Modifier
                    .background(
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                        pillShape
                    )
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (run.recentSteps.isNotEmpty()) {
                Text(
                    text = detailsToggleLabel,
                    modifier = Modifier
                        .clickable { expanded = !expanded }
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    fontWeight = FontWeight.Medium,
                    color = accent
                )
            }
        }

        live?.status?.takeIf { it.isNotBlank() && run.running && !hasPendingInteraction }?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        // 统一药丸动作条：小窗看虚拟屏 / 继续 / 暂停 / 停止。
        // 异步命令在点击后立刻切状态文案，避免用户误判无响应。
        val showPipPill = live?.canOpen(run.runId) == true
        if (showPipPill || onPause != null || onContinue != null || onStop != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (showPipPill) {
                    Text(
                        text = stringResource(R.string.chat_live_pip),
                        modifier = Modifier
                            .background(
                                Color(0xFF10B981).copy(alpha = 0.14f),
                                pillShape
                            )
                            .border(
                                0.75.dp,
                                Color(0xFF10B981).copy(alpha = 0.35f),
                                pillShape
                            )
                            .clickable { liveBridge?.openVirtualScreenPip(run.runId) }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFF059669)
                    )
                }
                if (paused && onContinue != null) {
                    Text(
                        text = continueLabel,
                        modifier = Modifier
                            .background(accent.copy(alpha = 0.12f), pillShape)
                            .clickable { onContinue() }
                            .padding(horizontal = 11.dp, vertical = 5.dp),
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
                        fontWeight = FontWeight.SemiBold,
                        color = accent
                    )
                }
                if (takeover.showPause && onPause != null) {
                    Text(
                        text = if (pauseRequested) pausingLabel else pauseLabel,
                        modifier = Modifier
                            .background(
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
                                pillShape
                            )
                            .clickable(enabled = !stopRequested && !pauseRequested) {
                                pauseRequested = true
                                onPause()
                            }
                            .padding(horizontal = 11.dp, vertical = 5.dp),
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                if (onStop != null) {
                    Text(
                        text = if (stopRequested) stoppingLabel else stopLabel,
                        modifier = Modifier
                            .background(
                                MaterialTheme.colorScheme.error.copy(alpha = 0.12f),
                                pillShape
                            )
                            .clickable(enabled = !stopRequested) {
                                stopRequested = true
                                onStop()
                            }
                            .padding(horizontal = 11.dp, vertical = 5.dp),
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }

        // 接管中：告诉用户"现在手机归你"，否则暂停看起来就是卡住了。
        if (paused) {
            Text(
                text = takeoverHint,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // 运行中唯一的交互入口：等回答 / 等审批。
        interaction?.question?.let { question ->
            AgentQuestionPrompt(
                question = question,
                onAnswer = { answer ->
                    onAnswerQuestion(run.runId, interaction.expectedRunRevision, question.questionId, answer)
                }
            )
        }
        interaction?.approval?.let { approval ->
            AgentApprovalPrompt(
                approval = approval,
                onDecide = { allow ->
                    onResolveApproval(
                        run.runId,
                        interaction.expectedRunRevision,
                        approval.approvalId,
                        allow
                    )
                }
            )
        }

        // The reason leads when there is one: a stopped run whose cause is hidden is what made a
        // user report "打开 QQ 永远失败，也看不到具体原因". It sits in the error colour so it does
        // not read as another progress line.
        val userPause = run.reasonLabel == "reason:USER_REQUESTED" &&
            (run.statusToken == "PAUSING" || paused)
        if (userPause && !paused) {
            Text(text = pausingLabel, style = MaterialTheme.typography.bodySmall)
        } else if (!userPause && run.reasonLabel.isNotBlank()) {
            Text(
                text = agentStopReasonText(run.reasonLabel),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface
            )
        }

        // 「前面还有 N 个任务」：单槽调度下，这一行是"排队"与"卡死"之间唯一可见的区别。
        // 只在确实知道位置、且确实在前面有人时才出现（null 表示未知，0 表示轮到它了），
        // 所以它永远不会退化成"前面还有 0 个任务"这种自相矛盾的文案。
        val queueAhead = run.queueAheadCount
        if (queueAhead != null && queueAhead > 0) {
            Text(
                text = pluralStringResource(
                        R.plurals.agent_live_run_card_queue_ahead_p, queueAhead, queueAhead
                    ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // 「还有 N 个任务在等你」：卡片一次只显示一条 run。真机上出现过三条同时停在
        // `WAITING_APPROVAL`，用户处理完手上这条才发现下面还有两条 —— 中间没有任何提示。
        // 只在确实还有别的在等时才出现，0 就整行隐藏。
        if (run.otherAwaitingCount > 0) {
            val queueLabel = pluralStringResource(
                R.plurals.agent_live_run_card_other_awaiting_p,
                run.otherAwaitingCount,
                run.otherAwaitingCount
            )
            // 知道"还有几个在等"之后，下一步自然是去处理它们 —— 所以这行在有入口时是可点的。
            // 没有入口时保持纯文字，而不是给一个点了没反应的链接。
            Text(
                text = queueLabel,
                modifier = if (onOpenTaskList != null) {
                    Modifier
                        .clickable { onOpenTaskList() }
                        .padding(vertical = 4.dp)
                } else {
                    Modifier
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (onOpenTaskList != null) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }

        // The newest step is always visible: with the card collapsed this is the single line that
        // tells the user the run is moving rather than repeating one long tool call.
        //
        // The title leads and the journal's own line follows it, because the two say different
        // things: "读取文件" is what is happening, "第 2 步已完成" is how far along it got. Showing
        // only the counter — which is what this card did first — reads as an unlabelled progress
        // bar, and the user cannot tell a file read from a tap on a real phone.
        run.recentSteps.lastOrNull()?.let { step ->
            Text(
                text = agentStepHeadline(step),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface
            )
        }

        // How long since the run last committed anything.
        //
        // The step line above proves the run *has* done something; it cannot say whether it is doing
        // anything now. A run waiting minutes on one provider answer shows the same step line as one
        // that has wedged, and that is the exact ambiguity users reported as "仿佛卡死". This line is
        // deliberately quiet below a threshold: an agent that takes twenty seconds per step is
        // normal, and flashing a warning for it would train the user to ignore the warning.
        //
        // The elapsed value is derived from a ticking `nowMillis` rather than computed once: the
        // loader only emits a new state when the run's own fields change, so during a quiet stretch
        // every poll returns a `ChatAgentLiveRunUi` that is `equals` to the last one — Compose
        // stores it as unchanged and never recomposes, which left this line permanently absent. A
        // clock inside the card is what makes "quiet for 3 minutes" appear at three minutes rather
        // than only when some other field happens to move.
        // 「已 N 分钟没有新动静」这一行自带时钟，见 AgentQuietLabel：它的 tick 状态
        // 只影响自己，不会让整张卡（包括表头按钮）每秒重组。
        AgentQuietLabel(run)

        // 一行紧凑成本摘要（token / 用时 / 模型往返），回答"这一轮已经花了多少"。
        //
        // 位置放在静默行之后、展开列表之前：状态行回答"在做什么"，静默行回答"还有没有在动"，
        // 成本行回答"花了多少"——按这个顺序读下来才不抢状态行的信息层级。不新增卡片、不换字号，
        // 只借用卡片已有的 labelSmall 弱化行语言。
        //
        // 槽位顺序与文案模板分开：纯函数 agentCostSummaryOf 只产出"有没有值 + 数字"，文案在
        // res/values(-en)/strings_chat_agent_cost.xml。estimated 只挂在 token 段上——往返次数与
        // 墙钟用时都是实测值，把「估算」标到整行会连准确数字一起说成猜测。
        val cost = agentCostSummaryOf(run)
        val costTokensPart = if (cost.tokens.isEmpty()) {
            ""
        } else if (cost.tokensEstimated) {
            stringResource(R.string.agent_live_run_card_cost_tokens_estimated, cost.tokens)
        } else {
            stringResource(R.string.agent_live_run_card_cost_tokens, cost.tokens)
        }
        val costElapsed = cost.elapsed
        val costElapsedPart = if (costElapsed == null) {
            ""
        } else {
            stringResource(
                R.string.agent_live_run_card_cost_elapsed,
                agentCostElapsedText(costElapsed)
            )
        }
        val costRoundTripsPart = if (cost.roundTrips.isEmpty()) {
            ""
        } else {
            stringResource(
                R.string.agent_live_run_card_cost_model_round_trips,
                cost.roundTrips
            )
        }
        val costLine = joinAgentCostParts(
            listOf(costTokensPart, costElapsedPart, costRoundTripsPart)
        )
        if (costLine.isNotBlank()) {
            Text(
                text = costLine,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (expanded) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                run.recentSteps.forEach { step ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = agentStepTitleText(step.title, step.type),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            color = accent
                        )
                        Text(
                            text = agentStepLineText(step),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

/**
 * 折叠态的一行：标题在前，"做到哪一步"在后，两者用间隔点连接。
 *
 * ## 为什么不再用 `title == summary` 去重
 *
 * 数据层不再产出副行文案（它只有 token），所以 summary 在运行卡里恒为空；沿用旧判断会让
 * 折叠态退化成"标题 · "并留一个空尾巴。这里改成：副行由 [agentStepLineText] 现拼，
 * 标题缺失时只显示副行，副行也缺失时回退到 type，永不产生空行或悬空分隔符。
 */
@Composable
private fun agentStepHeadline(step: ChatAgentStepUi): String {
    val body = agentStepLineText(step).ifBlank { step.type }
    val head = agentStepTitleText(step.title, step.type)
    return if (head.isBlank()) body else "$head · $body"
}

/**
 * 静默行：`quietForMillis` 只回答"静默了多久"，文案在这里翻译。
 *
 * 拆开的理由与成本行一致：数据层不碰 Context，文案必须来自资源（英文界面要换一种说法）。
 * 分三档函数 [agentQuietLabelText] 里做，是因为秒/分/时的读法完全不同，统一成秒会让
 * "已 7200 秒"难以理解。
 */
@Composable
internal fun agentQuietLabelText(run: ChatAgentLiveRunUi, nowMillis: Long): String {
    val quietMillis = run.quietForMillis(nowMillis) ?: return ""
    val seconds = quietMillis / 1_000L
    return when {
        seconds < 60L -> stringResource(R.string.agent_live_run_status_quiet_seconds, seconds.toInt())
        seconds < 3600L -> stringResource(
            R.string.agent_live_run_status_quiet_minutes,
            (seconds / 60L).toInt()
        )
        else -> stringResource(
            R.string.agent_live_run_status_quiet_hours,
            (seconds / 3600L).toInt()
        )
    }
}

/**
 * 静默了多少毫秒，或 null（= 不该说这句）。
 *
 * Only for a still-running card: a paused or settling run explains itself through `reasonLabel`, and
 * an elapsed counter on top of that would be a second, contradictory story.
 *
 * [nowMillis] is supplied by the caller's own ticker rather than read here, so the value can advance
 * while the run's own fields are unchanged. The caller rounds into buckets: a per-frame exact
 * millisecond count would imply live precision the card does not have.
 */
internal fun ChatAgentLiveRunUi.quietForMillis(nowMillis: Long): Long? {
    if (!running || lastActivityAtMillis <= 0L) return null
    val quietMillis = nowMillis - lastActivityAtMillis
    if (quietMillis < QUIET_NOTICE_MILLIS) return null
    // 历史脏时间戳会让"静默"变成几十万小时（真机见过 `498227小时`）。
    // 宁可不显示这句，也不要把荒谬数字摆在卡片上——与步骤间隔、已耗时同一上界口径。
    if (quietMillis > MAX_PLAUSIBLE_QUIET_MILLIS) return null
    return quietMillis
}

/**
 * 成本摘要的结构化形态：三段各自可能为空（= 没测到），整行是否出现只看它是不是全空。
 *
 * 为什么先拆数据再拼句子：数字的分组与时长分解要能被纯 JVM 测试钉住，而"个 token / 已耗时 /
 * 模型往返"这些词必须来自资源文件（英文界面要换中文）。混成一个拼好的字符串，就再也分不清
 * "是数字算错了还是翻译错了"，也测不到"未知必须为空"这条规则。
 */
internal data class AgentCostSummary(
    /** 已分组的 token 数（如 `1,234`）；空串表示未知。 */
    val tokens: String = "",
    /** 用时分解；null 表示未知（0 与负数都按未知处理）。 */
    val elapsed: GenerationElapsed? = null,
    /** 已分组的模型往返次数；空串表示未知。 */
    val roundTrips: String = "",
    /** 是否把 token 段标成估算：只有真的在显示 token 数时才为 true。 */
    val tokensEstimated: Boolean = false
) {
    /**
     * 三段全空时整行不渲染。
     *
     * 这条规则是"诚实"的全部：一个刚开始、还没有模型调用的运行三段都是未知，此时卡片多写一行
     * "0 token · 已耗时 0 秒"就等于凭空造出两个测量值，而用户读到的成本全是假的。
     */
    val visible: Boolean get() = tokens.isNotEmpty() || elapsed != null || roundTrips.isNotEmpty()
}

/**
 * 把运行卡的展示字段折算成成本摘要。纯函数：不读 Context、不读时钟，因此三种状态
 * （未知 / 零 / 正常）都能在 JVM 测试里固定下来。
 *
 * [ChatAgentLiveRunUi.estimated] 只影响 token 段：往返次数是计数、用时是墙钟，二者都不是估算值，
 * 给整行加"估算"会把准确数字一起说成猜测。
 */
internal fun agentCostSummaryOf(run: ChatAgentLiveRunUi): AgentCostSummary {
    val tokens = agentCostCountText(run.generatedTokens)
    return AgentCostSummary(
        tokens = tokens,
        elapsed = agentCostElapsedOf(run.elapsedMillis),
        roundTrips = agentCostCountText(run.modelRoundTrips),
        tokensEstimated = run.estimated && tokens.isNotEmpty()
    )
}

/**
 * 计数文案；null、0、负数一律返回空串。
 *
 * 契约里 AgentSpentBudget 用 0 表示"还没记过账"（刚受理、还没有模型调用时就是 0），所以 0 不是
 * "测到零次"，不该出现在卡片上。分组固定用 `Locale.US`，与同模块 [ChatGenerationMetricsUi] 的
 * token 列一致：数字内部不随界面语言换分隔符，中英文下宽度不变。
 */
internal fun agentCostCountText(value: Int?): String {
    val count = value ?: return ""
    if (count <= 0) return ""
    return String.format(Locale.US, "%,d", count)
}

/**
 * 用时分解；null 表示未知。
 *
 * 复用同模块的 [generationElapsedOf] / [GenerationElapsed]：完成统计行和运行卡对"3 分钟"必须是
 * 同一种写法，单位边界也只维护一处。0 毫秒在成本行里是"没测到"，不是"0 秒"。
 */
internal fun agentCostElapsedOf(millis: Long?): GenerationElapsed? {
    val value = millis ?: return null
    if (value <= 0L) return null
    return generationElapsedOf(value)
}

/**
 * 用同一个分隔符拼三段，并丢掉空段；全空时结果也是空串。
 *
 * 单独成函数是为了让"未知不显示"这条规则可以被断言，而不是藏在 composable 的 if 里。
 */
internal fun joinAgentCostParts(parts: List<String>): String =
    parts.filter { it.isNotBlank() }.joinToString(COST_PART_SEPARATOR)

/**
 * 用时段的单位文案，取自完成统计行同一组资源（`chat_generation_metrics_ui_elapsed_*`）。
 *
 * 不在这里另造一套"秒 / 分 / 时"文案：同一次运行在两张卡上写出两种时长读数，会让用户以为
 * 其中一个是错的。
 */
@Composable
internal fun agentCostElapsedText(elapsed: GenerationElapsed): String = when (elapsed) {
    GenerationElapsed.SubSecond ->
        stringResource(R.string.chat_generation_metrics_ui_elapsed_under_one_second)

    is GenerationElapsed.Seconds ->
        stringResource(R.string.chat_generation_metrics_ui_elapsed_seconds, elapsed.seconds)

    is GenerationElapsed.MinutesSeconds -> stringResource(
        R.string.chat_generation_metrics_ui_elapsed_minutes_seconds,
        elapsed.minutes,
        elapsed.seconds
    )

    is GenerationElapsed.HoursMinutesSeconds -> stringResource(
        R.string.chat_generation_metrics_ui_elapsed_hours_minutes_seconds,
        elapsed.hours,
        elapsed.minutes,
        elapsed.seconds
    )
}

/** 成本三段之间唯一的分隔符；与既有 meta 行一致，只有一个定义处。 */
private const val COST_PART_SEPARATOR = " · "

/** Below this, a quiet run is normal pace rather than something worth reporting. */
private const val QUIET_NOTICE_MILLIS: Long = 20_000L

/** How often the card re-derives the elapsed line while a run is live. */
private const val QUIET_TICK_MILLIS: Long = 5_000L

/** 静默时长的可信上界：与步骤间隔、已耗时一致（24 小时）。 */
internal const val MAX_PLAUSIBLE_QUIET_MILLIS: Long = 24L * 60L * 60L * 1000L

/**
 * 运行指示点。
 *
 * ## 为什么必须是一个独立的 composable（真机缺陷，2026-11-14）
 *
 * 这段动画原来直接写在表头 [Row] 的内容 lambda 里：`val pulseAlpha by pulse.animateFloat(...)`
 * 在 Row 的作用域里被读取。Compose 的读取作用域就是**重组作用域**，于是这个 Row
 * 每帧（900ms 往复，约 60fps）都会重新执行一次。
 *
 * 后果不是性能，而是**点不动**：每次重执行都会重建 `Modifier.clickable { }`，
 * 进行中的手势被取消。表现就是运行中卡片上的「停止」「详情」怎么点都没反应 ——
 * 而同一张卡上、位于该 Row 之外的「允许一次」却正常。这正是真机排查时看到的现象。
 *
 * 把动画状态收进这个子 composable，读取就发生在它自己的作用域里，
 * 表头 Row 不再每帧重组，两个按钮恢复可点。
 */
@Composable
private fun AgentLivePulseDot(running: Boolean, accent: androidx.compose.ui.graphics.Color) {
    val pulse = rememberInfiniteTransition(label = "agentLivePulse")
    val pulseAlpha by pulse.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900),
            repeatMode = RepeatMode.Reverse
        ),
        label = "agentLiveDot"
    )
    androidx.compose.foundation.layout.Box(
        modifier = Modifier
            .size(8.dp)
            .clip(CircleShape)
            .alpha(if (running) pulseAlpha else 1f)
            .background(accent)
    )
}

/**
 * 静默提示行「已 N 分钟没有新动静」。
 *
 * ## 为什么它必须自己持有时钟（真机缺陷，2026-11-14）
 *
 * 这个计时器原先写在卡片主体里：`var nowMillis by remember { ... }` 每秒写一次，
 * 而 `nowMillis` 在 Column 的内容 lambda 里被读取 —— Compose 的读取作用域就是重组作用域，
 * 于是**整张卡每秒重组一次**，表头那两个 `Modifier.clickable { }` 每秒被重建。
 * 进行中的点击随之被取消，表现是「停止」「详情」时灵时不灵（真机上同一个坐标
 * 一分钟内会时而有效、时而完全没反应）。
 *
 * 把时钟收进这个子 composable：读取只发生在它自己的作用域，表头不再被牵连。
 */
@Composable
private fun AgentQuietLabel(run: ChatAgentLiveRunUi) {
    var nowMillis by remember(run.runId) { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(run.runId, run.running) {
        while (run.running) {
            nowMillis = System.currentTimeMillis()
            kotlinx.coroutines.delay(QUIET_TICK_MILLIS)
        }
    }
    val quietLabel = agentQuietLabelText(run, nowMillis)
    if (quietLabel.isNotBlank()) {
        Text(
            text = quietLabel,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
