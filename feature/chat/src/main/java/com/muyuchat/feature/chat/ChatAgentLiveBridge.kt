package com.muyuchat.feature.chat

import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.StateFlow

/**
 * 聊天页与 App 级 Agent 实时副驾/虚拟屏控制的轻量跨模块桥接。
 *
 * `feature:chat` 不依赖 `:app`，所以通过 CompositionLocal 在根部注入一次，
 * 底部对话框「任务」胶囊旁的执行屏切换药丸、运行檐的虚拟屏小窗唤起按钮即可直接驱动真实后端状态。
 */
interface ChatAgentLiveBridge {
    /** true = 优先后台虚拟屏，false = 优先当前主屏。 */
    val preferVirtualScreen: StateFlow<Boolean>

    val snapshot: StateFlow<ChatAgentLiveSnapshot>

    /** true when Fast GUI mode is enabled so task templates only advertise it honestly. */
    val fastGuiEnabled: StateFlow<Boolean>?
        get() = null

    /** 在「后台虚拟屏」与「当前主屏」之间切换并持久化。 */
    fun selectExecutionSurface(virtual: Boolean)

    /** 直接展开后台虚拟屏画中画小窗（若悬浮窗尚未启动则一并拉起）。 */
    fun openVirtualScreenPip(runId: String)

    /** Switches live focus between multiple active runs. */
    fun onFocusRun(runId: String) {}

    /** User explicitly confirms switching this mismatched run to the main screen once. */
    fun onSwitchRunToMainScreen(runId: String) {}

    /** User requests retrying the background virtual screen for this run. */
    fun onRetryVirtualScreen(runId: String) {}

    /** User chooses to end a run from the surface-mismatch prompt. */
    fun onEndRunFromMismatch(runId: String) {}

    /** Reports the currently valid template id after composer text re-evaluation. */
    fun onSelectedTemplateChanged(templateId: String?) {}

    /** Requests recovery/retry for a paused or failed run with a recoverable cause. */
    fun onRecoverRun(runId: String) {}

    /** Re-queues/recovers an interjection whose receipt reported INEFFECTIVE. */
    fun onRecoverUnappliedInterjection(runId: String, commandId: String) {}

    /** Edits a queued interjection via `AgentRunOwner`; invokes [onResult] with null on success or error text. */
    fun onEditQueuedInterjection(
        runId: String,
        expectedRunRevision: Long,
        interjectionId: String,
        text: String,
        onResult: (String?) -> Unit = {}
    ) {
        onResult("unavailable")
    }

    /** Withdraws a queued interjection via `AgentRunOwner`; invokes [onResult] with null on success or error text. */
    fun onRetractQueuedInterjection(
        runId: String,
        expectedRunRevision: Long,
        interjectionId: String,
        onResult: (String?) -> Unit = {}
    ) {
        onResult("unavailable")
    }
}

/** Compact summary of one active run for multi-task switching inside the live card. */
data class ChatAgentLiveRunSummary(
    val runId: String,
    val chatId: String?,
    val surfaceLabel: String,
    val status: String,
    val isFocused: Boolean,
    val pending: Boolean
)

/** Real lifecycle status of the latest steering command for a run. */
data class ChatAgentSteeringReceipt(
    val runId: String,
    val status: String,
    val detail: String = "",
    val commandId: String = ""
)

/** Pending execution-surface mismatch requiring explicit user confirmation (never auto-downgraded). */
data class ChatAgentSurfaceMismatch(
    val runId: String,
    val requestedSurface: String,
    val reason: String,
    val canOfferMainScreenSwitch: Boolean
)

data class ChatAgentLiveSnapshot(
    val runId: String?,
    val screenOwner: String?,
    val status: String,
    val surfaceLabel: String = "",
    val registeredRuns: List<ChatAgentLiveRunSummary> = emptyList(),
    val steeringReceipt: ChatAgentSteeringReceipt? = null,
    val surfaceMismatch: ChatAgentSurfaceMismatch? = null,
    val taskGoal: String = "",
    val activeApp: String = "",
    val currentSubTask: String = "",
    val waitingReason: String = ""
) {
    fun canOpen(run: String) = run.isNotBlank() && runId == run && screenOwner == run
}

val LocalChatAgentLiveBridge = staticCompositionLocalOf<ChatAgentLiveBridge?> { null }
