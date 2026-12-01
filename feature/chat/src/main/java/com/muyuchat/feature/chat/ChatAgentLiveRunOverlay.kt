package com.muyuchat.feature.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.muyuchat.core.chat.agent.surface.ChatAgentInteractionLoader
import com.muyuchat.core.chat.agent.surface.ChatAgentInteractionUi
import com.muyuchat.core.chat.agent.surface.ChatAgentLiveRunUi

/**
 * 运行卡在聊天页上的覆盖层，**连同它自己的交互加载**。
 *
 * ## 为什么要单独一个文件
 *
 * `ChatScreen.kt` 已在 800 行硬上限之上（既有债），任何新增都只会让它更糟。
 * 这里搬进来的是两件本来就只服务这张卡的东西：
 *
 * 1. 覆盖层布局（原先内联 11 行）；
 * 2. "这一轮现在是不是在等我"的加载与有限轮询（原先内联 31 行）。
 *
 * 于是 `ChatScreen` 从 851 行降到 800 出头，而"从聊天里停止 Agent""点进任务队列"
 * 这些能力可以在**不扩张**那个文件的前提下落地。
 *
 * ## 交互加载为什么必须在这里
 *
 * 运行还没结束时不存在「Agent 总结」消息，审批/问答状态只能由 live 卡片承载。
 * 读它的时机是"run 状态 token 变化"（例如 `RUNNING → WAITING_APPROVAL`）；
 * 之后若确认在等人但仍没读到，就做有限轮询 —— 兜住"审批记录比状态晚一步落库"的时序。
 * 这些判断只对这张卡有意义，放在屏幕层只会让屏幕层背着一段与它无关的状态。
 */
@Composable
internal fun ChatAgentLiveRunOverlay(
    run: ChatAgentLiveRunUi,
    interactionLoader: ChatAgentInteractionLoader,
    onAnswerQuestion: (runId: String, revision: Long, questionId: String, answer: String) -> Unit,
    onResolveApproval: (runId: String, revision: Long, approvalId: String, allow: Boolean) -> Unit,
    /**
     * 运行动作（停止 / 暂停 / 继续）走同一个动作包。
     *
     * 传整包而不是三个 lambda：`ChatScreen` 已经贴着 800 行预算，多一个参数就是多一行，
     * 而这三个动作本来就属于「会话能对一轮 run 做的事」。
     */
    conversation: ChatConversationActions,
    /** 打开「Agent 任务」列表；null 表示宿主没有该入口，此时队列提示不可点。 */
    onOpenTaskList: (() -> Unit)?,
    bottomInset: Dp,
    modifier: Modifier = Modifier,
) {
    var interaction by remember(run.runId) {
        mutableStateOf<ChatAgentInteractionUi?>(null)
    }
    LaunchedEffect(run.runId, run.statusToken, interactionLoader) {
        suspend fun read(): ChatAgentInteractionUi? = try {
            interactionLoader.load(run.runId)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        }
        interaction = read()
        var waited = 0
        while (interaction == null && run.awaitingUser && waited < INTERACTION_WAIT_ATTEMPTS) {
            kotlinx.coroutines.delay(INTERACTION_WAIT_POLL_MILLIS)
            interaction = read()
            waited += 1
        }
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.BottomCenter
    ) {
        AgentLiveRunCard(
            run = run,
            interaction = interaction,
            onAnswerQuestion = onAnswerQuestion,
            onResolveApproval = onResolveApproval,
            onStop = { conversation.onStopAgentRun(run.runId) },
            onPause = { conversation.onPauseAgentRun(run.runId) },
            onContinue = { conversation.onContinueAgentRun(run.runId) },
            onOpenTaskList = onOpenTaskList,
            modifier = Modifier.padding(bottom = bottomInset, start = 12.dp, end = 12.dp)
        )
    }
}

/**
 * 等一轮运行转到"等我回答/审批"的上限：2 秒 × 45 次 = 90 秒。
 *
 * 一次工具调用审批从"运行开始"到"发起审批"通常远小于这个窗口；超时后就停止轮询，
 * 避免一条迟迟没有交互的消息永久占着一个协程。
 */
private const val INTERACTION_WAIT_ATTEMPTS = 45
private const val INTERACTION_WAIT_POLL_MILLIS = 2_000L
