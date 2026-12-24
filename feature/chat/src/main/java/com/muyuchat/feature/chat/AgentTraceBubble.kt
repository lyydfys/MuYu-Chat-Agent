package com.muyuchat.feature.chat

import com.muyuchat.core.chat.agent.surface.openableTaskId
import com.muyuchat.core.chat.agent.surface.ChatAgentApprovalUi
import com.muyuchat.core.chat.agent.surface.ChatAgentInteractionUi
import com.muyuchat.core.chat.agent.surface.ChatAgentQuestionUi
import com.muyuchat.core.chat.agent.surface.ChatAgentTraceLoader
import com.muyuchat.core.chat.agent.surface.ChatAgentTraceUi
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.engine.AgentTurnTrace

/**
 * One agent turn, rendered inside the chat transcript.
 *
 * The chat thread and the agent loop are the same conversation: asking the agent to "tidy up what we
 * just wrote" only works if the agent's work appears where that conversation lives. This component is
 * what the user sees of that work — a summary line, labelled as agent output so it is never mistaken
 * for the character speaking.
 *
 * ## Collapsed by default, expandable on demand
 *
 * The summary is the answer; the step timeline is the evidence. Showing twenty tool rows inline by
 * default would bury the conversation, so the timeline is behind an explicit "expand" affordance and
 * is loaded **only when tapped** (one query per expanded turn, not per message).
 *
 * ## Context isolation (unchanged, and load-bearing)
 *
 * The expanded rows are Composable state and are **never written into a `ChatMessage`**.
 * `ChatContextComposer.agentContextProjection()` keeps exactly one agent turn per run — the
 * `kind == "summary"` message with a non-blank `finalSummary` — and drops every other agent-tagged
 * message. Putting a step row into the transcript would re-teach the model the twenty tool results
 * that projection exists to exclude, which is the whole point of the isolation.
 */
@Composable
internal fun AgentTraceBubble(
    trace: AgentTurnTrace,
    content: String,
    modifier: Modifier = Modifier,
    traceLoader: ChatAgentTraceLoader = ChatAgentTraceLoader.Unavailable,
    interaction: ChatAgentInteractionUi? = null,
    onAnswerQuestion: (runId: String, revision: Long, questionId: String, answer: String) -> Unit =
        { _, _, _, _ -> },
    onResolveApproval: (runId: String, revision: Long, approvalId: String, allow: Boolean) -> Unit =
        { _, _, _, _ -> },
    /**
     * Opens this run's task detail in place.
     *
     * Offered only when the loader resolved the run's task: a trace with no known task shows no
     * affordance, because a button that cannot open anything is worse than no button.
     */
    onOpenTask: (taskId: String) -> Unit = {},
    /**
     * Opens the in-chat task list; `null` when this host has none, which hides that entry.
     *
     * Nullable rather than a defaulted no-op on purpose: the difference between "no list on this
     * build" and "a list that does nothing when tapped" has to be visible in the type, since only
     * the caller knows whether a task loader exists.
     */
    onOpenTaskList: (() -> Unit)? = null
) {
    val accent = MaterialTheme.colorScheme.primary
    var expanded by remember(trace.turnId) { mutableStateOf(false) }
    // Loaded once per expansion; `remember` keyed by run id so a re-expansion does not re-query
    // while the same turn is on screen.
    var loaded by remember(trace.turnId) { mutableStateOf<ChatAgentTraceUi?>(null) }
    var loading by remember(trace.turnId) { mutableStateOf(false) }
    val canExpand = traceLoader !== ChatAgentTraceLoader.Unavailable

    // 展开轨迹后，返回键应当**收起轨迹**，而不是退出聊天/整页。
    //
    // 2026-11-13 真机：展开轨迹再按返回，`ChatScreen` 那个 `BackHandler` 只接管抽屉，
    // 于是 back 落到 Activity 上；回到前台后界面是一片空白（进程还活着、无 FATAL，
    // 但 `uiautomator` 连续三次拿不到任何 text 节点），只能 force-stop 重启才恢复。
    //
    // `enabled = expanded` 是关键：不展开时不注册，绝不会抢走"返回退出/回列表"的正常手势。
    androidx.activity.compose.BackHandler(enabled = expanded) {
        expanded = false
    }

    // Read once in the composable scope: the toggle label depends on `expanded`, and the empty-body
    // fallback feeds an `ifBlank` lambda, which is not a place to call `stringResource`.
    val expandToggleLabel = stringResource(
        if (expanded) {
            R.string.agent_trace_bubble_collapse_trace
        } else {
            R.string.agent_trace_bubble_expand_trace
        }
    )
    // 朗读这张总结卡的回答。
    //
    // 2026-11-13 真机观察：Agent 模式打开时，**所有回复都渲染成「Agent 总结」卡片**，
    // 走的是这个 composable，而不是普通助手气泡。所以把「朗读」只加在 `AssistantActionRow`
    // 上，在主路径上根本点不到 —— 这里才是真正需要它的地方。
    // 宿主没提供朗读实现时（`LocalChatSpeech == null`）整个入口不出现。
    val chatSpeech = LocalChatSpeech.current
    val readAloudLabel = stringResource(R.string.chat_assistant_action_views_read_aloud)
    val stopReadAloudLabel = stringResource(R.string.chat_assistant_action_views_stop_read_aloud)
    val canReadAloud = chatSpeech != null && content.isNotBlank()
    // 朗读进行中：同一行切换成「停止朗读」，点击立刻停掉三级中正在念的那一级。
    // 播完后宿主的 speaking 状态落回 false，这里自动变回「朗读回答」。
    val isReadingAloud = chatSpeech?.speaking?.value == true


    // 沉淀为技能：把这次运行**真实执行过**的工具序列提炼成一个可复用技能。
    //
    // 只在「总结」卡片上出现 —— 中间步骤与审批行没有完整的工具序列，提炼出来是残缺的。
    // 宿主没提供实现时（`LocalChatSkillDistillation == null`）整个入口不出现。
    val skillDistillation = LocalChatSkillDistillation.current
    val canDistill = skillDistillation != null && trace.kind == AgentTurnTrace.SUMMARY
    val distillLabel = stringResource(R.string.chat_assistant_action_views_distill_skill)
    val distilledLabel = stringResource(R.string.chat_assistant_action_views_distilled)
    val distilledDisabledLabel =
        stringResource(R.string.chat_assistant_action_views_distilled_disabled)
    val distillNotApplicableLabel =
        stringResource(R.string.chat_assistant_action_views_distill_not_applicable)
    val distillFailedLabel = stringResource(R.string.chat_assistant_action_views_distill_failed)
    var distillResult by remember(trace.turnId) { mutableStateOf<ChatSkillDistillResult?>(null) }
    var distilling by remember(trace.turnId) { mutableStateOf(false) }
    val distillScope = androidx.compose.runtime.rememberCoroutineScope()
    val emptySummaryLabel = stringResource(R.string.agent_trace_bubble_summary_empty)

    // 加载由 `expanded` 驱动，而不是在组合里"先写 loading 再声明 LaunchedEffect"。
    //
    // 2026-11-12 真机：展开后界面**永久停在"正在读取轨迹…"**。原因是旧写法在 if 块内部
    // 直接写 `loading = true` 并同时声明 `LaunchedEffect`：那次写状态会让本轮组合失效，
    // 而 effect 恰好挂在同一个条件分支里，于是它被取消/重启，`load` 永远跑不完。
    // 把 effect 放在组合的稳定位置、以 `expanded`/`trace.turnId` 为 key，加载才会真正落地。
    LaunchedEffect(expanded, trace.turnId, traceLoader) {
        if (!expanded) {
            loading = false
            return@LaunchedEffect
        }
        if (loaded != null) return@LaunchedEffect
        loading = true
        // 即便 loader 自己挂住，这里也保证 loading 一定会结束：宁可显示"没有可显示的步骤"，
        // 也不要把展开动作变成死界面。
        //
        // **取消不是失败**：`runCatching` 会把 `CancellationException` 一并吞掉，
        // 那会让卡片在作用域已取消的情况下继续写 `loaded`/`loading`。项目其余协程
        // 调用点都显式区分了取消（见 `AssistantMemoryManagerDialog`），这里同样处理。
        loaded = try {
            kotlinx.coroutines.withTimeout(TRACE_LOAD_TIMEOUT_MILLIS) {
                traceLoader.load(trace.turnId)
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            // 作用域被取消：不要写任何状态，让它随组合一起结束。
            throw cancelled
        } catch (_: Throwable) {
            null
        }
        loading = false
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize()
            .padding(vertical = 6.dp)
            .background(
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.28f),
                RoundedCornerShape(18.dp)
            )
            .border(
                width = 0.75.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                shape = RoundedCornerShape(18.dp)
            )
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 成果优先头部：克制的任务徽章，不堆砌杂乱链接与原始 ID
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = McaIcons.Build,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = agentTraceLabel(trace.kind),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = accent
            )
        }
        // 最终回答置顶突出展示
        val body = content.ifBlank { trace.finalSummary }
        Text(
            text = body.ifBlank { emptySummaryLabel },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        // 底部轻操作栏：过程折叠在左下角，朗读与「存为常用技能」胶囊收在右侧
        if (canExpand || canReadAloud || canDistill) {
            HorizontalDivider(thickness = McaHairline.Width, color = McaHairline.default())
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (canExpand) {
                    Text(
                        text = expandToggleLabel,
                        modifier = Modifier
                            .clickable { expanded = !expanded }
                            .padding(vertical = 4.dp),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                if (canReadAloud) {
                    Text(
                        text = if (isReadingAloud) stopReadAloudLabel else readAloudLabel,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                            .clickable {
                                if (isReadingAloud) chatSpeech?.stop() else chatSpeech?.speak(content)
                            }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                if (canDistill) {
                    val installed = distillResult is ChatSkillDistillResult.Installed
                    Text(
                        text = when {
                            installed -> if ((distillResult as ChatSkillDistillResult.Installed).enabled) {
                                distilledLabel
                            } else {
                                distilledDisabledLabel
                            }
                            distillResult is ChatSkillDistillResult.NotApplicable -> distillNotApplicableLabel
                            distillResult is ChatSkillDistillResult.Failed -> distillFailedLabel
                            else -> distillLabel
                        },
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(
                                if (installed) {
                                    Color(0xFF10B981).copy(alpha = 0.14f)
                                } else {
                                    accent.copy(alpha = 0.13f)
                                }
                            )
                            .clickable(enabled = !distilling && !installed) {
                                distilling = true
                                distillScope.launch {
                                    val result = runCatching {
                                        skillDistillation?.distill(trace.turnId)
                                    }.getOrNull()
                                    distillResult = result ?: ChatSkillDistillResult.Failed
                                    distilling = false
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (installed) Color(0xFF059669) else accent
                    )
                }
            }
        }
        if (expanded) {
            AgentTurnTimeline(loaded = loaded, loading = loading)
            // The entries live in the expanded area, next to the evidence they act on: the summary
            // line stays a summary, and nothing is added to the collapsed bubble the user reads as
            // the answer. Both affordances are conditional on a real destination.
            AgentTaskEntryFooter(
                openableTaskId = loaded?.openableTaskId(),
                onOpenTask = onOpenTask,
                onOpenTaskList = onOpenTaskList
            )
        }
        // The run is waiting on the user: this is the one thing that must not be hidden behind an
        // expand, because nothing else in the conversation can make progress until it is answered.
        interaction?.question?.let { question ->
            AgentQuestionPrompt(
                question = question,
                onAnswer = { answer ->
                    onAnswerQuestion(trace.turnId, interaction.expectedRunRevision, question.questionId, answer)
                }
            )
        }
        interaction?.approval?.let { approval ->
            AgentApprovalPrompt(
                approval = approval,
                onDecide = { allow ->
                    onResolveApproval(trace.turnId, interaction.expectedRunRevision, approval.approvalId, allow)
                }
            )
        }
    }
}

/**
 * The run's clarification question, answered in place.
 *
 * Options are offered as one-tap answers when the model supplied them (the contract caps it at
 * three), and a free-text field is always present because a model that asked in prose may not have
 * enumerated the acceptable answers.
 */
@Composable
internal fun AgentQuestionPrompt(
    question: ChatAgentQuestionUi,
    onAnswer: (String) -> Unit
) {
    var draft by remember(question.questionId) { mutableStateOf("") }
    val questionTitleLabel = stringResource(R.string.agent_trace_bubble_question_title)
    val questionPlaceholderLabel = stringResource(R.string.agent_trace_bubble_question_placeholder)
    val questionSendLabel = stringResource(R.string.agent_trace_bubble_question_send)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = questionTitleLabel,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            text = question.text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface
        )
        question.options.forEach { option ->
            Text(
                text = option,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onAnswer(option) }
                    .padding(vertical = 6.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
        BasicTextField(
            value = draft,
            onValueChange = { draft = it },
            textStyle = MaterialTheme.typography.bodySmall.copy(
                color = MaterialTheme.colorScheme.onSurface
            ),
            modifier = Modifier.fillMaxWidth(),
            decorationBox = { inner ->
                if (draft.isEmpty()) {
                    Text(
                        text = questionPlaceholderLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                inner()
            }
        )
        Text(
            text = questionSendLabel,
            modifier = Modifier
                .clickable(enabled = draft.isNotBlank()) { onAnswer(draft.trim()) }
                .padding(vertical = 6.dp),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = if (draft.isNotBlank()) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
    }
}

/**
 * The run's pending one-shot approval.
 *
 * Shows only what a decision needs: the action, the targets it will touch, and whether it overwrites.
 * Approving is one-shot and bound to the exact frozen invocation, so this is a yes/no, not a
 * configuration step.
 */
@Composable
internal fun AgentApprovalPrompt(
    approval: ChatAgentApprovalUi,
    onDecide: (Boolean) -> Unit
) {
    val approvalActionLabel = approval.actionLabel
    val approvalTitleLabel = if (approvalActionLabel == null) {
        stringResource(R.string.agent_trace_bubble_approval_title)
    } else {
        stringResource(R.string.agent_trace_bubble_approval_title_with_action, approvalActionLabel)
    }
    val allowOnceLabel = stringResource(R.string.agent_trace_bubble_approval_allow_once)
    val denyLabel = stringResource(R.string.agent_trace_bubble_approval_deny)
    val overwritesLabel = stringResource(R.string.agent_trace_bubble_approval_overwrites)
    val expiredLabel = stringResource(R.string.agent_trace_bubble_approval_expired)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                color = Color(0xFFF59E0B).copy(alpha = 0.09f),
                shape = RoundedCornerShape(14.dp)
            )
            .border(
                width = 0.75.dp,
                color = Color(0xFFF59E0B).copy(alpha = 0.35f),
                shape = RoundedCornerShape(14.dp)
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = approvalTitleLabel,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = Color(0xFFB45309)
        )
        approval.toolLabel?.let { tool ->
            Text(
                text = tool,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        approval.targets.forEach { target ->
            Text(
                text = stringResource(R.string.agent_trace_bubble_bullet_item, target),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        if (approval.overwrites) {
            Text(
                text = overwritesLabel,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.error
            )
        }
        Row(
            modifier = Modifier.padding(top = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = allowOnceLabel,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        if (approval.actionable) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        }
                    )
                    .clickable(enabled = approval.actionable) { onDecide(true) }
                    .padding(horizontal = 14.dp, vertical = 7.dp),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (approval.actionable) {
                    MaterialTheme.colorScheme.onPrimary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
            Text(
                text = denyLabel,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.8f))
                    .clickable(enabled = approval.actionable) { onDecide(false) }
                    .padding(horizontal = 14.dp, vertical = 7.dp),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (!approval.actionable) {
            Text(
                text = expiredLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * The expanded area's two ways out of a turn: this run's task detail, and the whole task list.
 *
 * Renders nothing when there is no destination, which is what keeps "unknown task" from becoming a
 * dead tap. The row is one line of label-sized actions, the same treatment the approval prompt uses
 * for its decision row, so it reads as part of the existing bubble rather than a new card.
 */
@Composable
private fun AgentTaskEntryFooter(
    openableTaskId: String?,
    onOpenTask: (taskId: String) -> Unit,
    onOpenTaskList: (() -> Unit)?
) {
    if (openableTaskId == null && onOpenTaskList == null) return
    val openDetailLabel = stringResource(R.string.chat_agent_task_entry_open_detail)
    val openListLabel = stringResource(R.string.chat_agent_task_entry_open_list)
    HorizontalDivider(thickness = McaHairline.Width, color = McaHairline.default())
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        if (openableTaskId != null) {
            Text(
                text = openDetailLabel,
                modifier = Modifier
                    .clickable { onOpenTask(openableTaskId) }
                    .padding(vertical = 6.dp),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary
            )
        }
        if (onOpenTaskList != null) {
            Text(
                text = openListLabel,
                modifier = Modifier
                    .clickable(onClick = onOpenTaskList)
                    .padding(vertical = 6.dp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** The expanded step timeline. Display-only state; see the KDoc on [AgentTraceBubble]. */
@Composable
private fun AgentTurnTimeline(loaded: ChatAgentTraceUi?, loading: Boolean) {
    val loadingLabel = stringResource(R.string.agent_trace_bubble_trace_loading)
    val emptyLabel = stringResource(R.string.agent_trace_bubble_trace_empty)
    val artifactsLabel = stringResource(R.string.agent_trace_bubble_trace_artifacts)
    val truncatedLabel = stringResource(R.string.agent_trace_bubble_trace_truncated)
    HorizontalDivider(thickness = McaHairline.Width, color = McaHairline.default())
    when {
        loading -> Text(
            text = loadingLabel,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        loaded == null || loaded.steps.isEmpty() -> Text(
            text = emptyLabel,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        else -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {

            // Artifacts first: they are the turn's deliverable, while the steps are how it got there.
            if (loaded.artifacts.isNotEmpty()) {
                Text(
                    text = artifactsLabel,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                loaded.artifacts.forEach { artifact ->
                    Text(
                        text = stringResource(
                            R.string.agent_trace_bubble_bullet_item,
                            artifact.displayName
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                HorizontalDivider(thickness = McaHairline.Width, color = McaHairline.default())
            }
            loaded.steps.withIndex().forEach { (index, step) ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        // 左列优先说人话（"读取文件"）；拿不到工具键时回退 wire type，
                        // 而不是编一个动作——与运行卡同一套 token 翻译。
                        text = agentStepTitleText(step.title, step.type),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.width(120.dp)
                    )
                    Text(
                        // 与 `agentStepLineText` 同一套分流：`run.terminal` / `protocol.error` 的
                        // summary 是 wire 值或模型输出残片（真机出现过 `terminal=SUCCEEDED`、
                        // `PROTOCOL_INVALID_JSON`、`\u0060\u0060\u0060jsonjson"`），
                        // 不能原样显示。这里此前直接写 `text = step.summary`，绕过了类型分流。
                        text = agentStepBodyText(step),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    // 这一步花了多久：只在 >=1 秒时显示（短步骤全是 "0.2s" 只是噪音），
                    // 但长耗时恰恰是"工具卡了 30 秒"这类问题的唯一可见证据。
                    agentStepGapMillis(loaded.steps, index)?.let { gap ->
                        agentCostElapsedOf(gap)?.let { elapsed ->
                            if (gap >= MIN_STEP_GAP_FOR_LABEL_MILLIS) {
                                Text(
                                    text = agentCostElapsedText(elapsed),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
            if (loaded.truncated) {
                Text(
                    text = truncatedLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            // 成本行：这一轮花了多少。
            //
            // ## 为什么放在**末尾**而不是开头
            //
            // 2026-11-12 真机 + 像素级验证：这段内容放在 `Column` 首行时**既不在语义树、也没被绘制**
            // （探针用 `colorScheme.error` 涂成红色，整屏红色像素数为 0；而同层后面的步骤行正常）。
            // 换位置是唯一确定有效的验证手段，所以先把它挪到末尾——位置本身也是产品决定：
            // 成本是"事后总结"，读在步骤之后比压在最上面更自然。
            val costLine = completedCostLine(loaded)
            if (costLine.isNotBlank()) {
                Text(
                    text = costLine,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/**
 * Human label for the transcript kind; unknown kinds fall back to a neutral word.
 *
 * The known kinds are resources, so this reads them in composition; its only caller is
 * [AgentTraceBubble], which renders the label in the collapsed header. The fallback is the product's
 * own name and reads the same in both locales, so it stays a literal instead of an identical-valued
 * resource pair.
 */
@Composable
internal fun agentTraceLabel(kind: String): String = when (kind) {
    "step" -> stringResource(R.string.agent_trace_bubble_label_step)
    "approval" -> stringResource(R.string.agent_trace_bubble_label_approval)
    "question" -> stringResource(R.string.agent_trace_bubble_label_question)
    "artifact" -> stringResource(R.string.agent_trace_bubble_label_artifact)
    "summary" -> stringResource(R.string.agent_trace_bubble_label_summary)
    else -> "Agent"
}

/**
 * Fixed-width gap between the label and the turn id.
 *
 * A `Spacer` with `weight` would push the id to the far edge; a small fixed gap keeps the header
 * together when the label is long ("Agent 待审批").
 */
@Composable
private fun Spacer0() {
    androidx.compose.foundation.layout.Spacer(Modifier.width(2.dp))
}

/**
 * 轨迹加载的上限。
 *
 * 与工具超时、事件提交、轨迹快照同一条教训：**结构化并发路径上的等待必须有界**。
 * 8 秒远大于一次本地 Room 查询（真机上是毫秒级），又远小于用户会以为"卡死"的时长。
 */
private const val TRACE_LOAD_TIMEOUT_MILLIS: Long = 8_000L
