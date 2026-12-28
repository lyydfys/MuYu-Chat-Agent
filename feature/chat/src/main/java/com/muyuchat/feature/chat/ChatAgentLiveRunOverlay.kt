package com.muyuchat.feature.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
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
/**
 * Sync lifecycle for loading pending approval/question interaction state on the live run card.
 */
internal enum class AgentInteractionSyncState {
    IDLE,
    SYNCING,
    FAILED
}

internal data class InteractionLoadOutcome(
    val interaction: ChatAgentInteractionUi?,
    val failed: Boolean
)

/**
 * Pure transition rule for interaction polling:
 * - loader errors move straight to [AgentInteractionSyncState.FAILED] so the user gets Retry;
 * - loaded interactions settle to [AgentInteractionSyncState.IDLE];
 * - when idle (`!awaitingUser`), never spin;
 * - when awaiting user with no row yet, keep [AgentInteractionSyncState.SYNCING] only up to
 *   [maxAttempts], then move to [AgentInteractionSyncState.FAILED] so polling terminates cleanly.
 */
internal fun nextInteractionSyncState(
    awaitingUser: Boolean,
    outcome: InteractionLoadOutcome,
    attemptsUsed: Int,
    maxAttempts: Int = OVERLAY_INTERACTION_WAIT_ATTEMPTS
): AgentInteractionSyncState = when {
    outcome.failed -> AgentInteractionSyncState.FAILED
    outcome.interaction != null -> AgentInteractionSyncState.IDLE
    awaitingUser && attemptsUsed < maxAttempts -> AgentInteractionSyncState.SYNCING
    awaitingUser -> AgentInteractionSyncState.FAILED
    else -> AgentInteractionSyncState.IDLE
}

/**
 * Strictly validates that an action targeting [candidateRunId] matches the run currently displayed
 * on the overlay card ([displayedRunId]); never guesses or falls back to a global latest run id.
 */
internal fun resolveStrictDisplayedActionRunId(
    displayedRunId: String,
    candidateRunId: String
): String? = displayedRunId.takeIf { it.isNotBlank() && it == candidateRunId }

/**
 * Validates a focus-switch target against [registeredRuns] when summaries are present so stale
 * chips cannot focus an unregistered run.
 */
internal fun resolveOverlayFocusRunTarget(
    requestedRunId: String,
    registeredRuns: List<ChatAgentLiveRunSummary>
): String? {
    if (requestedRunId.isBlank()) return null
    if (registeredRuns.isNotEmpty() && registeredRuns.none { it.runId == requestedRunId }) {
        return null
    }
    return requestedRunId
}

/**
 * Read-only detection of another registered run while the overlay card displays [displayedRunId].
 * Never alters visual layout or redirects stop/pause/continue away from the displayed card.
 */
internal fun otherActiveRunWhileDisplaying(
    displayedRunId: String,
    registeredRuns: List<ChatAgentLiveRunSummary>
): ChatAgentLiveRunSummary? = registeredRuns.firstOrNull {
    it.runId.isNotBlank() && it.runId != displayedRunId
}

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
    /** Optional host hook triggered alongside the local retry refresh when syncing fails. */
    onRetryInteraction: (() -> Unit)? = null,
    /** Optional typed hooks (defaulting to [LocalChatAgentLiveBridge]) for Agent 2.1 UX. */
    onFocusRun: ((String) -> Unit)? = null,
    onSwitchToMainScreen: ((String) -> Unit)? = null,
    onRetryVirtualScreen: ((String) -> Unit)? = null,
    onEndRunFromMismatch: ((String) -> Unit)? = null,
    onRecoverRun: ((String) -> Unit)? = null,
    onRecoverUnappliedInterjection: ((runId: String, commandId: String) -> Unit)? = null,
) {
    val liveBridge = LocalChatAgentLiveBridge.current
    val liveSnapshot = liveBridge?.snapshot?.collectAsState()?.value
    val displayedRunId = run.runId
    val allRegisteredRuns = liveSnapshot?.registeredRuns.orEmpty()
    // ISS-V26-17: Never render cross-session chips inside a single chat card because the card's
    // Stop/Pause/Continue actions strictly target displayedRunId (which belongs to this session).
    val displayedChatId = allRegisteredRuns.firstOrNull { it.runId == displayedRunId }?.chatId
    val registeredRuns = if (!displayedChatId.isNullOrBlank()) {
        allRegisteredRuns.filter { it.chatId == displayedChatId }
    } else {
        allRegisteredRuns
    }
    var interaction by remember(displayedRunId) {
        mutableStateOf<ChatAgentInteractionUi?>(null)
    }
    var syncState by remember(displayedRunId) {
        mutableStateOf(AgentInteractionSyncState.IDLE)
    }
    var refreshTrigger by remember(displayedRunId) {
        mutableStateOf(0)
    }
    LaunchedEffect(
        displayedRunId,
        run.statusToken,
        run.awaitingUser,
        run.otherAwaitingCount,
        run.lastActivityAtMillis,
        interactionLoader,
        refreshTrigger
    ) {
        suspend fun read(): InteractionLoadOutcome = try {
            InteractionLoadOutcome(interaction = interactionLoader.load(displayedRunId), failed = false)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            InteractionLoadOutcome(interaction = null, failed = true)
        }
        if (run.awaitingUser || interaction != null) {
            syncState = AgentInteractionSyncState.SYNCING
        }
        var outcome = read()
        interaction = outcome.interaction
        var attempts = 1
        syncState = nextInteractionSyncState(run.awaitingUser, outcome, attempts)
        while (
            syncState == AgentInteractionSyncState.SYNCING &&
            run.awaitingUser &&
            attempts < OVERLAY_INTERACTION_WAIT_ATTEMPTS
        ) {
            kotlinx.coroutines.delay(OVERLAY_INTERACTION_WAIT_POLL_MILLIS)
            outcome = read()
            interaction = outcome.interaction
            attempts += 1
            syncState = nextInteractionSyncState(run.awaitingUser, outcome, attempts)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("agent_live_run_overlay:$displayedRunId"),
        contentAlignment = Alignment.BottomCenter
    ) {
        AgentLiveRunCard(
            run = run,
            interaction = interaction,
            onAnswerQuestion = onAnswerQuestion,
            onResolveApproval = onResolveApproval,
            onStop = {
                resolveStrictDisplayedActionRunId(displayedRunId, run.runId)
                    ?.let(conversation.onStopAgentRun)
            },
            onPause = {
                resolveStrictDisplayedActionRunId(displayedRunId, run.runId)
                    ?.let(conversation.onPauseAgentRun)
            },
            onContinue = {
                resolveStrictDisplayedActionRunId(displayedRunId, run.runId)
                    ?.let(conversation.onContinueAgentRun)
            },
            onOpenTaskList = onOpenTaskList,
            modifier = Modifier.padding(bottom = bottomInset, start = 12.dp, end = 12.dp),
            interactionSyncState = syncState,
            onRetryInteraction = {
                refreshTrigger += 1
                onRetryInteraction?.invoke()
            },
            registeredRuns = registeredRuns,
            onFocusRun = { id ->
                val target = resolveOverlayFocusRunTarget(id, registeredRuns) ?: return@AgentLiveRunCard
                onFocusRun?.invoke(target) ?: liveBridge?.onFocusRun(target)
            },
            surfaceMismatch = liveSnapshot?.surfaceMismatch?.takeIf { it.runId == displayedRunId },
            onSwitchToMainScreen = { id ->
                val target = resolveStrictDisplayedActionRunId(displayedRunId, id) ?: return@AgentLiveRunCard
                onSwitchToMainScreen?.invoke(target) ?: liveBridge?.onSwitchRunToMainScreen(target)
            },
            onRetryVirtualScreen = { id ->
                val target = resolveStrictDisplayedActionRunId(displayedRunId, id) ?: return@AgentLiveRunCard
                onRetryVirtualScreen?.invoke(target) ?: liveBridge?.onRetryVirtualScreen(target)
            },
            onEndRunFromMismatch = { id ->
                val target = resolveStrictDisplayedActionRunId(displayedRunId, id) ?: return@AgentLiveRunCard
                when {
                    onEndRunFromMismatch != null -> onEndRunFromMismatch(target)
                    liveBridge != null -> liveBridge.onEndRunFromMismatch(target)
                    else -> conversation.onStopAgentRun(target)
                }
            },
            onRecoverRun = if (onRecoverRun != null || liveBridge != null) {
                { id ->
                    val target = resolveStrictDisplayedActionRunId(displayedRunId, id) ?: return@AgentLiveRunCard
                    onRecoverRun?.invoke(target) ?: liveBridge?.onRecoverRun(target)
                }
            } else {
                null
            },
            steeringReceipt = liveSnapshot?.steeringReceipt?.takeIf { it.runId == displayedRunId },
            surfaceLabel = liveSnapshot?.takeIf { it.runId == displayedRunId }?.surfaceLabel.orEmpty(),
            onRecoverUnappliedInterjection = if (onRecoverUnappliedInterjection != null || liveBridge != null) {
                { runId, commandId ->
                    val target = resolveStrictDisplayedActionRunId(displayedRunId, runId) ?: return@AgentLiveRunCard
                    onRecoverUnappliedInterjection?.invoke(target, commandId)
                        ?: liveBridge?.onRecoverUnappliedInterjection(target, commandId)
                }
            } else {
                null
            },
            onEditQueuedInterjection = liveBridge?.let { bridge ->
                { runId, expectedRevision, interjectionId, text, onResult ->
                    val target = resolveStrictDisplayedActionRunId(displayedRunId, runId)
                    if (target == null) {
                        onResult("run_mismatch")
                    } else {
                        bridge.onEditQueuedInterjection(target, expectedRevision, interjectionId, text, onResult)
                    }
                }
            },
            onRetractQueuedInterjection = liveBridge?.let { bridge ->
                { runId, expectedRevision, interjectionId, onResult ->
                    val target = resolveStrictDisplayedActionRunId(displayedRunId, runId)
                    if (target == null) {
                        onResult("run_mismatch")
                    } else {
                        bridge.onRetractQueuedInterjection(target, expectedRevision, interjectionId, onResult)
                    }
                }
            },
            taskGoal = liveSnapshot?.takeIf { it.runId == displayedRunId }?.taskGoal.orEmpty(),
            activeApp = liveSnapshot?.takeIf { it.runId == displayedRunId }?.activeApp.orEmpty(),
            currentSubTask = liveSnapshot?.takeIf { it.runId == displayedRunId }?.currentSubTask.orEmpty(),
            waitingReason = liveSnapshot?.takeIf { it.runId == displayedRunId }?.waitingReason.orEmpty()
        )
    }
}

/**
 * 等一轮运行转到"等我回答/审批"的上限：2 秒 × 45 次 = 90 秒。
 *
 * 一次工具调用审批从"运行开始"到"发起审批"通常远小于这个窗口；超时后转为 FAILED 并暴露重试入口，
 * 避免一条迟迟没有交互的消息永久占着一个协程。
 */
internal const val OVERLAY_INTERACTION_WAIT_ATTEMPTS = 45
private const val OVERLAY_INTERACTION_WAIT_POLL_MILLIS = 2_000L
