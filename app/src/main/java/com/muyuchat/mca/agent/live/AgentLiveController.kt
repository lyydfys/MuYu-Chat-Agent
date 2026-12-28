package com.muyuchat.mca.agent.live

import android.content.Context
import android.provider.Settings
import com.muyuchat.mca.priv.McaPrivilegedChannelAccess
import com.muyuchat.mca.priv.PrivProtocol
import java.util.Base64
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/**
 * Typed gateway connecting [AgentLiveController] steering intents to the runtime owner
 * (`AgentRunOwner.offerInterjection`), without coupling live UI state to global queues.
 */
internal fun interface AgentSteeringGateway {
    fun offerSteering(
        runId: String,
        chatId: String?,
        commandId: String,
        text: String
    ): AgentLiveController.Steering
}

/** Lightweight snapshot of one registered active run for multi-task switching. */
internal data class RegisteredRunSummary(
    val runId: String,
    val chatId: String?,
    val surfaceLabel: String,
    val statusText: String,
    val isFocused: Boolean,
    val pending: Boolean,
    val taskId: String? = null,
    val epoch: Long? = null,
    val revision: Long? = null,
    val isQueued: Boolean = false
)

/** Real lifecycle status of the latest steering command for a run. */
internal enum class SteeringReceiptStatus {
    SUBMITTING,
    ACCEPTED,
    QUEUED,
    CLAIMED,
    INCLUDED,
    APPLIED,
    WITHDRAWN,
    REJECTED,
    INEFFECTIVE
}

/** Pending execution-surface mismatch requiring explicit user confirmation (never auto-downgraded). */
internal data class SurfaceMismatchPrompt(
    val runId: String,
    val requestedSurface: String,
    val reason: String,
    val canOfferMainScreenSwitch: Boolean
)

internal data class SteeringReceipt(
    val runId: String,
    val commandId: String,
    val status: SteeringReceiptStatus,
    val detail: String = "",
    val atMillis: Long = 0L
)

/** 主屏透明标注层绘制的瞬时高亮图形。 */
internal sealed interface AgentLiveHighlight {
    val id: Long
    val createdAtMs: Long

    data class Tap(
        override val id: Long,
        override val createdAtMs: Long,
        val x: Float,
        val y: Float,
        val label: String? = null
    ) : AgentLiveHighlight

    data class Swipe(
        override val id: Long,
        override val createdAtMs: Long,
        val x1: Float,
        val y1: Float,
        val x2: Float,
        val y2: Float
    ) : AgentLiveHighlight
}

/** 当前活跃的后台虚拟屏会话与最新帧缓存。 */
internal data class VirtualScreenLiveSession(
    val sessionKey: String,
    val displayId: Int,
    val widthPx: Int,
    val heightPx: Int,
    val launchedPackage: String? = null,
    val latestFrameJpeg: ByteArray? = null,
    val frameTimestampMs: Long = 0L,
    val lastTouchNormX: Float? = null,
    val lastTouchNormY: Float? = null,
    val lastTouchAtMs: Long = 0L
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is VirtualScreenLiveSession) return false
        return sessionKey == other.sessionKey &&
            displayId == other.displayId &&
            widthPx == other.widthPx &&
            heightPx == other.heightPx &&
            launchedPackage == other.launchedPackage &&
            frameTimestampMs == other.frameTimestampMs &&
            lastTouchAtMs == other.lastTouchAtMs
    }

    override fun hashCode(): Int {
        var result = sessionKey.hashCode()
        result = 31 * result + displayId
        result = 31 * result + widthPx
        result = 31 * result + heightPx
        result = 31 * result + (launchedPackage?.hashCode() ?: 0)
        result = 31 * result + frameTimestampMs.hashCode()
        result = 31 * result + lastTouchAtMs.hashCode()
        return result
    }
}

/** 实时副驾全局 UI 状态。 */
internal data class AgentLiveState(
    val activeRunId: String? = null,
    val isRunning: Boolean = false,
    val overlayVisible: Boolean = false,
    val statusText: String = "Agent 实时副驾就绪",
    val activeSurfaceLabel: String = "",
    val activeHighlight: AgentLiveHighlight? = null,
    val virtualScreen: VirtualScreenLiveSession? = null,
    val pipExpanded: Boolean = false,
    val pipLarge: Boolean = false,
    val voiceListening: Boolean = false,
    val voicePartialText: String = "",
    val lastSteeredText: String? = null,
    val registeredRuns: List<RegisteredRunSummary> = emptyList(),
    val steeringReceipt: SteeringReceipt? = null,
    val surfaceMismatch: SurfaceMismatchPrompt? = null,
    val taskGoal: String = "",
    val activeApp: String = "",
    val currentSubTask: String = "",
    val waitingReason: String = ""
)

/**
 * 串联三阶段能力的进程内实时控制总线：
 * - Phase 1：主屏点击涟漪标注 + 悬浮状态/急停条 + 后台虚拟屏帧总线与小窗点击接管；
 * - Phase 2：Fast GUI 极速模式状态读取；
 * - Phase 3：实时语音插话经由 [AgentSteeringGateway] 交给运行 owner 排队，并支持口令急停。
 */
internal object AgentLiveController {
    @Volatile private var overlayHost: AgentOverlayHost? = null

    @Volatile private var steeringGateway: AgentSteeringGateway? = null

    /** Optional non-PII `MCA-PAUSE-TIMING` sink for JVM tests; defaults to `android.util.Log.i`. */
    @Volatile internal var pauseTimingSink: ((String) -> Unit)? = null

    private val highlightSeq = AtomicLong(1L)
    private val steeringSeq = AtomicLong(1L)

    @Volatile
    private var appContext: Context? = null

    private data class StopTarget(
        val id: String,
        val chatId: String?,
        val request: () -> Unit,
        val pending: Boolean = false,
        val surfaceLabel: String = "",
        val statusText: String = "任务运行中",
        val taskGoal: String = "",
        val activeApp: String = "",
        val currentSubTask: String = "",
        val waitingReason: String = "",
        val taskId: String? = null,
        val epoch: Long? = null,
        val revision: Long? = null,
        val isQueued: Boolean = false
    )
    private val registeredTargets = LinkedHashMap<String, StopTarget>()
    private val surfaceMismatches = LinkedHashMap<String, SurfaceMismatchPrompt>()
    private var focusedRunId: String? = null
    private var explicitlyFocused: Boolean = false

    private val target: StopTarget?
        get() = focusedRunId?.let { registeredTargets[it] }

    private val _state = MutableStateFlow(AgentLiveState())
    val state: StateFlow<AgentLiveState> = _state.asStateFlow()

    fun attachContext(context: Context, host: AgentOverlayHost) {
        overlayHost = host
        val app = context.applicationContext
        appContext = app
        AgentLiveConfig.init(app)
    }

    /** Wires the runtime-owned steering gateway (never reads global queues directly). */
    fun setSteeringGateway(gateway: AgentSteeringGateway?) {
        steeringGateway = gateway
    }

    fun hasOverlayPermission(context: Context): Boolean =
        Settings.canDrawOverlays(context)

    @Synchronized
    fun registerCancelHandler(
        runId: String,
        chatId: String? = null,
        surfaceLabel: String = "",
        taskId: String? = null,
        epoch: Long? = null,
        revision: Long? = null,
        isQueued: Boolean = false,
        statusText: String? = null,
        onCancel: () -> Unit
    ) {
        val existing = registeredTargets[runId]
        if (existing?.pending == true) return
        // Ignore stale out-of-order observer callbacks carrying an older revision or trying to
        // downgrade an already active run back to QUEUED.
        if (existing != null && existing.revision != null && revision != null && revision < existing.revision) {
            return
        }
        val effectiveQueued = if (existing != null && !existing.isQueued && isQueued) false else isQueued
        val promotedFromQueued = existing?.isQueued == true && !effectiveQueued
        val resolvedSurface = surfaceLabel.ifBlank { existing?.surfaceLabel.orEmpty() }
        val resolvedStatus = when {
            !statusText.isNullOrBlank() -> statusText
            promotedFromQueued -> "任务运行中"
            existing != null -> existing.statusText
            effectiveQueued -> "排队中"
            else -> "任务运行中"
        }
        val newTarget = StopTarget(
            id = runId,
            chatId = chatId,
            request = onCancel,
            pending = false,
            surfaceLabel = resolvedSurface,
            statusText = resolvedStatus,
            taskGoal = existing?.taskGoal.orEmpty(),
            activeApp = existing?.activeApp.orEmpty(),
            currentSubTask = existing?.currentSubTask.orEmpty(),
            waitingReason = existing?.waitingReason.orEmpty(),
            taskId = taskId ?: existing?.taskId,
            epoch = epoch ?: existing?.epoch,
            revision = revision ?: existing?.revision,
            isQueued = effectiveQueued
        )
        registeredTargets[runId] = newTarget
        // 仅在没有显式锁定焦点且不是后台排队任务抢占活跃任务时允许新任务成为当前焦点
        // （防止后台或 QUEUED 任务抢走用户正在控制的语音/急停/小窗）。
        val currentFocused = focusedRunId?.let { registeredTargets[it] }
        val keepExistingFocus = currentFocused != null &&
            focusedRunId != runId &&
            (explicitlyFocused || (effectiveQueued && !currentFocused.isQueued))
        if (!keepExistingFocus) {
            val isSameRun = focusedRunId == runId
            focusedRunId = runId
            if (!isSameRun) explicitlyFocused = false
            val runs = buildRegisteredRunsLocked()
            _state.update {
                it.copy(
                    activeRunId = runId,
                    isRunning = true,
                    activeSurfaceLabel = resolvedSurface,
                    virtualScreen = it.virtualScreen?.takeIf { screen -> screen.sessionKey == runId },
                    pipExpanded = it.pipExpanded && it.virtualScreen?.sessionKey == runId,
                    activeHighlight = if (isSameRun) it.activeHighlight else null,
                    statusText = if (it.activeRunId == runId && statusText.isNullOrBlank() && !promotedFromQueued) {
                        it.statusText
                    } else {
                        resolvedStatus
                    },
                    surfaceMismatch = surfaceMismatches[runId],
                    registeredRuns = runs
                )
            }
        } else {
            val runs = buildRegisteredRunsLocked()
            _state.update { it.copy(registeredRuns = runs) }
        }
    }

    /** 用户显式选择要控制的任务，锁定焦点后新注册的后台任务不会抢占小窗、语音与急停。 */
    @Synchronized
    fun focusRun(runId: String): Boolean {
        val next = registeredTargets[runId] ?: return false
        focusedRunId = runId
        explicitlyFocused = true
        val runs = buildRegisteredRunsLocked()
        _state.update {
            it.copy(
                activeRunId = runId,
                isRunning = true,
                activeSurfaceLabel = next.surfaceLabel,
                statusText = next.statusText,
                activeHighlight = null,
                virtualScreen = it.virtualScreen?.takeIf { screen -> screen.sessionKey == runId },
                pipExpanded = it.pipExpanded && it.virtualScreen?.sessionKey == runId,
                steeringReceipt = it.steeringReceipt?.takeIf { r -> r.runId == runId },
                surfaceMismatch = surfaceMismatches[runId],
                registeredRuns = runs,
                taskGoal = next.taskGoal,
                activeApp = next.activeApp,
                currentSubTask = next.currentSubTask,
                waitingReason = next.waitingReason
            )
        }
        return true
    }

    @Synchronized
    fun activeChatIdForRun(runId: String?): String? =
        if (runId.isNullOrBlank()) null else registeredTargets[runId]?.chatId

    @Synchronized
    fun registeredRunIds(): Set<String> = registeredTargets.keys.toSet()

    @Synchronized
    fun registeredRuns(): List<RegisteredRunSummary> = buildRegisteredRunsLocked()

    private fun buildRegisteredRunsLocked(): List<RegisteredRunSummary> =
        registeredTargets.values.map { entry ->
            RegisteredRunSummary(
                runId = entry.id,
                chatId = entry.chatId,
                surfaceLabel = entry.surfaceLabel,
                statusText = entry.statusText,
                isFocused = entry.id == focusedRunId,
                pending = entry.pending,
                taskId = entry.taskId,
                epoch = entry.epoch,
                revision = entry.revision,
                isQueued = entry.isQueued
            )
        }

    enum class Steering {
        OTHER_CHAT,
        CHANGED,
        STOPPING,
        ATTACHMENT,
        FULL,
        INVALID,
        ACCEPTED,
        UNAVAILABLE
    }

    @Synchronized
    fun runForChat(chatId: String?): String? {
        if (chatId.isNullOrBlank()) return null
        val focused = target
        if (focused != null && focused.chatId == chatId) return focused.id
        return registeredTargets.values.lastOrNull { it.chatId == chatId && !it.isQueued }?.id
            ?: registeredTargets.values.lastOrNull { it.chatId == chatId }?.id
    }

    fun steerChat(
        chatId: String?,
        text: String,
        hasImages: Boolean,
        expectedRun: String? = runForChat(chatId),
        commandId: String = nextSteeringCommandId()
    ): Steering {
        val currentTarget: StopTarget
        val gateway: AgentSteeringGateway?
        synchronized(this) {
            if (runForChat(chatId) != expectedRun) return Steering.CHANGED
            if (expectedRun == null) return Steering.OTHER_CHAT
            val current = registeredTargets[expectedRun] ?: return Steering.CHANGED
            if (current.chatId.isNullOrBlank() || current.chatId != chatId) return Steering.OTHER_CHAT
            if (hasImages) return Steering.ATTACHMENT
            if (current.pending) {
                recordSteeringReceiptLocked(current.id, commandId, SteeringReceiptStatus.REJECTED, "stopping")
                return Steering.STOPPING
            }
            currentTarget = current
            gateway = steeringGateway
        }
        return dispatchSteering(currentTarget, text, commandId, gateway)
    }

    /** Records an authoritative outcome update reported by the runtime owner for a steering command. */
    @Synchronized
    fun reportSteeringOutcome(
        runId: String,
        commandId: String,
        status: SteeringReceiptStatus,
        detail: String = ""
    ) {
        if (focusedRunId != null && focusedRunId != runId) return
        val statusMsg = when (status) {
            SteeringReceiptStatus.SUBMITTING -> "提交中…"
            SteeringReceiptStatus.ACCEPTED -> "已接收"
            SteeringReceiptStatus.QUEUED -> "已接收（排队中）"
            SteeringReceiptStatus.CLAIMED -> "等待安全点"
            SteeringReceiptStatus.INCLUDED -> "已纳入执行"
            SteeringReceiptStatus.APPLIED -> "已应用"
            SteeringReceiptStatus.WITHDRAWN -> "已撤回"
            SteeringReceiptStatus.INEFFECTIVE -> "未生效"
            SteeringReceiptStatus.REJECTED -> "已拒绝"
        }
        registeredTargets[runId]?.let { existing ->
            registeredTargets[runId] = existing.copy(statusText = statusMsg)
        }
        val runs = buildRegisteredRunsLocked()
        _state.update {
            it.copy(
                statusText = if (it.activeRunId == runId) statusMsg else it.statusText,
                registeredRuns = runs,
                steeringReceipt = SteeringReceipt(
                    runId = runId,
                    commandId = commandId,
                    status = status,
                    detail = detail,
                    atMillis = System.currentTimeMillis()
                )
            )
        }
    }

    private fun dispatchSteering(
        current: StopTarget,
        text: String,
        commandId: String,
        gateway: AgentSteeringGateway?
    ): Steering {
        if (gateway == null) {
            synchronized(this) {
                recordSteeringReceiptLocked(current.id, commandId, SteeringReceiptStatus.REJECTED, "unavailable")
            }
            return Steering.UNAVAILABLE
        }
        val result = gateway.offerSteering(current.id, current.chatId, commandId, text)
        synchronized(this) {
            val stillRegistered = registeredTargets[current.id]
            if (result == Steering.ACCEPTED) {
                if (stillRegistered != null) {
                    val msg = "插话已排队，等待下一步处理"
                    registeredTargets[current.id] = stillRegistered.copy(statusText = msg)
                    val runs = buildRegisteredRunsLocked()
                    if (focusedRunId == current.id) {
                        _state.update {
                            it.copy(
                                statusText = msg,
                                registeredRuns = runs,
                                steeringReceipt = SteeringReceipt(
                                    runId = current.id,
                                    commandId = commandId,
                                    status = SteeringReceiptStatus.QUEUED,
                                    atMillis = System.currentTimeMillis()
                                )
                            )
                        }
                    } else {
                        _state.update { it.copy(registeredRuns = runs) }
                    }
                }
            } else {
                recordSteeringReceiptLocked(
                    current.id,
                    commandId,
                    SteeringReceiptStatus.REJECTED,
                    result.name.lowercase()
                )
            }
        }
        return result
    }

    private fun recordSteeringReceiptLocked(
        runId: String,
        commandId: String,
        status: SteeringReceiptStatus,
        detail: String
    ) {
        if (focusedRunId != runId) return
        _state.update {
            it.copy(
                steeringReceipt = SteeringReceipt(
                    runId = runId,
                    commandId = commandId,
                    status = status,
                    detail = detail,
                    atMillis = System.currentTimeMillis()
                )
            )
        }
    }

    private fun nextSteeringCommandId(): String =
        "steer-${steeringSeq.getAndIncrement()}"

    /** Publishes an execution-surface mismatch prompt scoped to [SurfaceMismatchPrompt.runId]. */
    @Synchronized
    fun publishSurfaceMismatch(prompt: SurfaceMismatchPrompt) {
        if (prompt.runId.isBlank()) return
        surfaceMismatches[prompt.runId] = prompt
        val active = focusedRunId
        if (active != null && active != prompt.runId) return
        _state.update { state ->
            if (state.activeRunId != null && state.activeRunId != prompt.runId) {
                state
            } else {
                state.copy(
                    statusText = prompt.reason.ifBlank { state.statusText },
                    surfaceMismatch = prompt
                )
            }
        }
    }

    /** Clears the surface-mismatch prompt only if it belongs to [runId]. */
    @Synchronized
    fun clearSurfaceMismatch(runId: String) {
        if (runId.isBlank()) return
        surfaceMismatches.remove(runId)
        _state.update { state ->
            if (state.surfaceMismatch?.runId == runId) {
                state.copy(surfaceMismatch = null)
            } else {
                state
            }
        }
    }

    fun clearRun(runId: String?, preserveSurfaceMismatch: Boolean = false) {
        val stopOverlay: Boolean
        synchronized(this) {
            if (runId == null) {
                registeredTargets.clear()
                surfaceMismatches.clear()
                focusedRunId = null
                explicitlyFocused = false
                _state.update {
                    it.copy(
                        activeRunId = null,
                        isRunning = false,
                        activeSurfaceLabel = "",
                        voiceListening = false,
                        voicePartialText = "",
                        statusText = "任务已结束",
                        activeHighlight = null,
                        registeredRuns = emptyList(),
                        steeringReceipt = null,
                        surfaceMismatch = null,
                        taskGoal = "",
                        activeApp = "",
                        currentSubTask = "",
                        waitingReason = ""
                    )
                }
            } else {
                if (!preserveSurfaceMismatch) surfaceMismatches.remove(runId)
                val removed = registeredTargets.remove(runId) ?: run {
                    _state.update { state ->
                        if (!preserveSurfaceMismatch && state.surfaceMismatch?.runId == runId) {
                            state.copy(surfaceMismatch = null)
                        } else if (preserveSurfaceMismatch) {
                            val kept = surfaceMismatches[runId]
                            if (kept != null && state.surfaceMismatch == null) state.copy(surfaceMismatch = kept) else state
                        } else {
                            state
                        }
                    }
                    return
                }
                if (focusedRunId != removed.id) {
                    val runs = buildRegisteredRunsLocked()
                    _state.update { state ->
                        state.copy(
                            registeredRuns = runs,
                            surfaceMismatch = if (preserveSurfaceMismatch) {
                                state.surfaceMismatch
                            } else {
                                state.surfaceMismatch?.takeUnless { it.runId == runId }
                            }
                        )
                    }
                    return
                }
                val next = registeredTargets.values.lastOrNull { !it.isQueued }
                    ?: registeredTargets.values.lastOrNull()
                focusedRunId = next?.id
                explicitlyFocused = false
                if (next == null) {
                    _state.update {
                        it.copy(
                            activeRunId = null,
                            isRunning = false,
                            activeSurfaceLabel = "",
                            voiceListening = false,
                            voicePartialText = "",
                            statusText = "任务已结束",
                            activeHighlight = null,
                            registeredRuns = emptyList(),
                            steeringReceipt = null,
                            surfaceMismatch = if (preserveSurfaceMismatch) {
                                it.surfaceMismatch?.takeIf { m -> m.runId == runId }
                                    ?: surfaceMismatches[runId]
                            } else {
                                null
                            },
                            taskGoal = "",
                            activeApp = "",
                            currentSubTask = "",
                            waitingReason = ""
                        )
                    }
                } else {
                    val runs = buildRegisteredRunsLocked()
                    _state.update {
                        it.copy(
                            activeRunId = next.id,
                            isRunning = true,
                            activeSurfaceLabel = next.surfaceLabel,
                            statusText = next.statusText,
                            voiceListening = false,
                            voicePartialText = "",
                            activeHighlight = null,
                            virtualScreen = it.virtualScreen?.takeIf { screen -> screen.sessionKey == next.id },
                            pipExpanded = it.pipExpanded && it.virtualScreen?.sessionKey == next.id,
                            steeringReceipt = it.steeringReceipt?.takeIf { r -> r.runId == next.id },
                            surfaceMismatch = surfaceMismatches[next.id],
                            registeredRuns = runs,
                            taskGoal = next.taskGoal,
                            activeApp = next.activeApp,
                            currentSubTask = next.currentSubTask,
                            waitingReason = next.waitingReason
                        )
                    }
                }
            }
            stopOverlay = registeredTargets.isEmpty() && _state.value.virtualScreen == null
        }
        if (stopOverlay) {
            appContext?.let { overlayHost?.stop(it) }
        }
    }

    /** Updates per-run semantic progress context without mutating other runs or faking totals. */
    @Synchronized
    fun updateTaskContext(
        runId: String,
        taskGoal: String? = null,
        activeApp: String? = null,
        currentSubTask: String? = null,
        waitingReason: String? = null
    ) {
        if (runId.isBlank()) return
        val existing = registeredTargets[runId] ?: return
        val updated = existing.copy(
            taskGoal = taskGoal ?: existing.taskGoal,
            activeApp = activeApp ?: existing.activeApp,
            currentSubTask = currentSubTask ?: existing.currentSubTask,
            waitingReason = waitingReason ?: existing.waitingReason
        )
        registeredTargets[runId] = updated
        if (focusedRunId == runId) {
            _state.update {
                it.copy(
                    taskGoal = updated.taskGoal,
                    activeApp = updated.activeApp,
                    currentSubTask = updated.currentSubTask,
                    waitingReason = updated.waitingReason
                )
            }
        }
    }

    /** 记录主屏或虚拟屏动作说明，并在开启浮层配置且具备悬浮窗权限时自动拉起实时浮层。 */
    fun notifyAgentAction(runId: String?, statusText: String, surfaceLabel: String? = null) {
        synchronized(this) {
            val active = if (runId != null) registeredTargets[runId] else target
            if (active?.pending == true) return
            if (active != null) {
                val nextSurface = surfaceLabel?.takeIf { it.isNotBlank() } ?: active.surfaceLabel
                registeredTargets[active.id] = active.copy(
                    statusText = statusText,
                    surfaceLabel = nextSurface
                )
            }
            val runs = buildRegisteredRunsLocked()
            if (runId != null && focusedRunId != null && runId != focusedRunId) {
                _state.update { it.copy(registeredRuns = runs) }
                return
            }
            _state.update {
                it.copy(
                    statusText = statusText,
                    activeSurfaceLabel = surfaceLabel?.takeIf { s -> s.isNotBlank() } ?: it.activeSurfaceLabel,
                    registeredRuns = runs
                )
            }
        }
        ensureOverlayRunningIfAllowed()
    }

    /** 在主屏透明标注层发射点击涟漪。 */
    fun emitScreenTapHighlight(x: Int, y: Int, label: String? = null) {
        if (x < 0 || y < 0) return
        val now = System.currentTimeMillis()
        _state.update {
            it.copy(
                activeHighlight = AgentLiveHighlight.Tap(
                    id = highlightSeq.getAndIncrement(),
                    createdAtMs = now,
                    x = x.toFloat(),
                    y = y.toFloat(),
                    label = label?.takeIf { s -> s.isNotBlank() }?.take(20)
                )
            )
        }
        ensureOverlayRunningIfAllowed()
    }

    /** 在主屏透明标注层发射滑动轨迹。 */
    fun emitScreenSwipeHighlight(x1: Int, y1: Int, x2: Int, y2: Int) {
        val now = System.currentTimeMillis()
        _state.update {
            it.copy(
                activeHighlight = AgentLiveHighlight.Swipe(
                    id = highlightSeq.getAndIncrement(),
                    createdAtMs = now,
                    x1 = x1.toFloat(),
                    y1 = y1.toFloat(),
                    x2 = x2.toFloat(),
                    y2 = y2.toFloat()
                )
            )
        }
        ensureOverlayRunningIfAllowed()
    }

    fun clearExpiredHighlight(maxAgeMs: Long = 1_100L) {
        val current = _state.value.activeHighlight ?: return
        if (System.currentTimeMillis() - current.createdAtMs >= maxAgeMs) {
            _state.update { state ->
                if (state.activeHighlight?.id == current.id) state.copy(activeHighlight = null) else state
            }
        }
    }

    // ---- 虚拟屏帧总线与小窗控制 ----

    fun publishVirtualScreenOpened(
        sessionKey: String,
        displayId: Int,
        widthPx: Int,
        heightPx: Int,
        launchedPackage: String?
    ) {
        val autoOpen = AgentLiveConfig.settings.value.virtualScreenPipAutoOpen
        synchronized(this) {
            val statusLine = if (!launchedPackage.isNullOrBlank()) {
                "虚拟屏运行中 · $launchedPackage"
            } else {
                "虚拟屏已启动 · ${widthPx}×${heightPx}"
            }
            registeredTargets[sessionKey]?.let { existingTarget ->
                registeredTargets[sessionKey] = existingTarget.copy(
                    surfaceLabel = "virtual_screen",
                    statusText = statusLine
                )
            }
            val runs = buildRegisteredRunsLocked()
            _state.update { prev ->
                if (prev.activeRunId != null && prev.activeRunId != sessionKey) {
                    return@update prev.copy(registeredRuns = runs)
                }
                val existing = prev.virtualScreen?.takeIf { it.displayId == displayId && it.sessionKey == sessionKey }
                prev.copy(
                    statusText = statusLine,
                    activeSurfaceLabel = "virtual_screen",
                    registeredRuns = runs,
                    virtualScreen = VirtualScreenLiveSession(
                        sessionKey = sessionKey,
                        displayId = displayId,
                        widthPx = widthPx,
                        heightPx = heightPx,
                        launchedPackage = launchedPackage ?: existing?.launchedPackage,
                        latestFrameJpeg = existing?.latestFrameJpeg,
                        frameTimestampMs = existing?.frameTimestampMs ?: 0L
                    ),
                    pipExpanded = (existing != null && prev.pipExpanded) || autoOpen
                )
            }
        }
        ensureOverlayRunningIfAllowed()
    }

    fun publishVirtualScreenFrame(sessionKey: String, jpegBytes: ByteArray) {
        val now = System.currentTimeMillis()
        _state.update { prev ->
            val current = prev.virtualScreen ?: return@update prev
            if (current.sessionKey != sessionKey) return@update prev
            prev.copy(
                virtualScreen = current.copy(
                    latestFrameJpeg = jpegBytes,
                    frameTimestampMs = now
                )
            )
        }
    }

    fun publishVirtualScreenClosed(sessionKey: String) {
        _state.update { prev ->
            val current = prev.virtualScreen
            if (current == null || current.sessionKey == sessionKey) {
                prev.copy(virtualScreen = null, pipExpanded = false)
            } else {
                prev
            }
        }
    }

    fun expandVirtualScreen(runId: String): Boolean {
        while (true) {
            val current = _state.value
            if (!current.isRunning || current.activeRunId != runId ||
                current.virtualScreen?.sessionKey != runId) return false
            if (_state.compareAndSet(current, current.copy(pipExpanded = true))) return true
        }
    }

    fun toggleVirtualScreenPip() {
        _state.update { it.copy(pipExpanded = !it.pipExpanded) }
    }

    fun togglePipSize() {
        _state.update { it.copy(pipLarge = !it.pipLarge) }
    }

    /** 小窗展开期间的按需补帧（约 3–4 FPS，且在刚收到 Agent 帧后自动跳过以零竞争）。 */
    suspend fun refreshVirtualScreenPreviewIfStale(context: Context, staleMs: Long = 280L) {
        val session = _state.value.virtualScreen ?: return
        if (!_state.value.pipExpanded) return
        if (System.currentTimeMillis() - session.frameTimestampMs < staleMs) return
        val bytes = withContext(Dispatchers.IO) {
            val reply = McaPrivilegedChannelAccess.command(context, "VFRAME ${session.displayId} 55")
            val payload = (reply as? PrivProtocol.Reply.Ok)?.payload?.trim() ?: return@withContext null
            runCatching { Base64.getDecoder().decode(payload) }.getOrNull()
        } ?: return
        publishVirtualScreenFrame(session.sessionKey, bytes)
    }

    /** 小窗内用户点击人工接管：将归一化坐标映射到虚拟屏真实像素并注入 `input -d <id> tap`。 */
    suspend fun injectUserVirtualScreenTap(context: Context, normX: Float, normY: Float) {
        val session = _state.value.virtualScreen ?: return
        if (session.displayId <= 0 || session.widthPx < 2 || session.heightPx < 2 ||
            !normX.isFinite() || !normY.isFinite()) return
        val clampedX = normX.coerceIn(0f, 1f)
        val clampedY = normY.coerceIn(0f, 1f)
        val px = (clampedX * session.widthPx).toInt().coerceIn(1, session.widthPx - 1)
        val py = (clampedY * session.heightPx).toInt().coerceIn(1, session.heightPx - 1)
        _state.update { prev ->
            val vs = prev.virtualScreen ?: return@update prev
            prev.copy(
                statusText = "人工接管点击 ($px, $py)",
                virtualScreen = vs.copy(
                    lastTouchNormX = clampedX,
                    lastTouchNormY = clampedY,
                    lastTouchAtMs = System.currentTimeMillis()
                )
            )
        }
        withContext(Dispatchers.IO) {
            val latest = _state.value.virtualScreen
            if (latest?.sessionKey != session.sessionKey || latest.displayId != session.displayId) return@withContext
            McaPrivilegedChannelAccess.exec(
                context,
                listOf("input", "-d", session.displayId.toString(), "tap", px.toString(), py.toString())
            )
        }
        refreshVirtualScreenPreviewIfStale(context, staleMs = 0L)
    }

    /** 小窗底部快捷按键接管（BACK / HOME）。 */
    suspend fun injectUserVirtualScreenKey(context: Context, keycode: String) {
        val session = _state.value.virtualScreen ?: return
        if (session.displayId <= 0 || keycode !in setOf("KEYCODE_BACK", "KEYCODE_HOME")) return
        withContext(Dispatchers.IO) {
            val latest = _state.value.virtualScreen
            if (latest?.sessionKey != session.sessionKey || latest.displayId != session.displayId) return@withContext
            McaPrivilegedChannelAccess.exec(
                context,
                listOf("input", "-d", session.displayId.toString(), "keyevent", keycode)
            )
        }
        refreshVirtualScreenPreviewIfStale(context, staleMs = 0L)
    }

    // ---- 实时语音插话与急停 ----

    fun updateVoiceListening(listening: Boolean, partialText: String = "") {
        _state.update {
            it.copy(
                voiceListening = listening,
                voicePartialText = partialText
            )
        }
    }

    /**
     * 处理实时语音识别结果：
     * - 命中急停口令（“停下/停止/别点了/stop”）立即中止当前 Agent 运行；
     * - 其他语音内容经由 [AgentSteeringGateway] 交给运行 owner 排队纠偏。
     */
    fun submitVoiceSteering(
        transcript: String,
        expectedRun: String?,
        expectedChatId: String? = null,
        commandId: String = nextSteeringCommandId()
    ) {
        val activeTarget: StopTarget
        val gateway: AgentSteeringGateway?
        val text = transcript.trim()
        synchronized(this) {
            if (expectedRun == null || focusedRunId != expectedRun) return
            val current = registeredTargets[expectedRun] ?: return
            if (expectedChatId != null && current.chatId != expectedChatId) return
            _state.update { it.copy(voiceListening = false, voicePartialText = "") }
            if (text.isBlank()) return
            if (isEmergencyStopPhrase(text)) {
                activeTarget = current
                gateway = null
            } else if (current.pending) {
                recordSteeringReceiptLocked(current.id, commandId, SteeringReceiptStatus.REJECTED, "stopping")
                _state.update { it.copy(statusText = "任务正在停止，已忽略插话") }
                return
            } else {
                activeTarget = current
                gateway = steeringGateway
            }
        }

        if (isEmergencyStopPhrase(text)) {
            emergencyStop(reason = "语音口令急停")
            return
        }

        val message = when (dispatchSteering(activeTarget, text, commandId, gateway)) {
            Steering.FULL -> "插话队列已满，请稍后重试"
            Steering.INVALID -> "语音插话过长，请缩短后重试"
            Steering.STOPPING -> "任务正在停止，已忽略插话"
            Steering.UNAVAILABLE -> "实时插话通道暂不可用"
            else -> return
        }
        _state.update { it.copy(statusText = message) }
    }

    /** 区分真正急停口令与否定/暂缓/引用/误伤语句，统一复用 Interaction Line 的分类器。 */
    internal fun isEmergencyStopPhrase(raw: String): Boolean =
        classifyEmergencyStopIntent(raw)

    /**
     * Explicit, identity-checked stop request for one exact [runId].
     *
     * Never falls back to [focusedRunId] or the latest registered run. When [expectedTaskId] or
     * [expectedEpoch] is provided, a mismatch rejects the stop without mutating any state.
     */
    fun requestStopForRun(
        runId: String,
        expectedTaskId: String? = null,
        expectedEpoch: Long? = null,
        reason: String? = null
    ): Boolean {
        if (runId.isBlank()) return false
        val targetEntry: StopTarget
        val wasFocused: Boolean
        val rejectReason: String?
        synchronized(this) {
            val entry = registeredTargets[runId]
            when {
                entry == null -> {
                    emitPauseTiming(
                        "MCA-PAUSE-TIMING phase=T0 action=stop run=$runId accepted=false rejected=not_registered"
                    )
                    return false
                }
                expectedTaskId != null && entry.taskId != expectedTaskId -> {
                    rejectReason = "task_mismatch"
                    targetEntry = entry
                    wasFocused = focusedRunId == runId
                }
                expectedEpoch != null && entry.epoch != expectedEpoch -> {
                    rejectReason = "epoch_mismatch"
                    targetEntry = entry
                    wasFocused = focusedRunId == runId
                }
                entry.pending -> {
                    rejectReason = "already_pending"
                    targetEntry = entry
                    wasFocused = focusedRunId == runId
                }
                else -> {
                    rejectReason = null
                    val stopReason = reason?.takeIf { it.isNotBlank() }
                        ?: if (entry.isQueued) "正在取消排队任务…" else "正在停止任务…"
                    val updated = entry.copy(pending = true, statusText = stopReason)
                    registeredTargets[runId] = updated
                    wasFocused = focusedRunId == runId
                    val runs = buildRegisteredRunsLocked()
                    _state.update { state ->
                        if (wasFocused) {
                            state.copy(
                                statusText = stopReason,
                                activeHighlight = null,
                                registeredRuns = runs
                            )
                        } else {
                            state.copy(registeredRuns = runs)
                        }
                    }
                    targetEntry = updated
                }
            }
        }
        val action = if (targetEntry.isQueued) "cancel_queued" else "stop"
        if (rejectReason != null) {
            emitPauseTiming(
                "MCA-PAUSE-TIMING phase=T0 action=$action run=$runId " +
                    "task=${targetEntry.taskId ?: "unknown"} epoch=${targetEntry.epoch ?: -1L} " +
                    "rev=${targetEntry.revision ?: -1L} queued=${targetEntry.isQueued} " +
                    "focused=$wasFocused accepted=false rejected=$rejectReason"
            )
            return false
        }
        emitPauseTiming(
            "MCA-PAUSE-TIMING phase=T0 action=$action run=$runId " +
                "task=${targetEntry.taskId ?: "unknown"} epoch=${targetEntry.epoch ?: -1L} " +
                "rev=${targetEntry.revision ?: -1L} queued=${targetEntry.isQueued} " +
                "focused=$wasFocused accepted=true"
        )
        return try {
            targetEntry.request()
            emitPauseTiming(
                "MCA-PAUSE-TIMING phase=T1 action=$action run=$runId dispatched=true"
            )
            true
        } catch (e: Exception) {
            stopUnconfirmed(targetEntry.id)
            emitPauseTiming(
                "MCA-PAUSE-TIMING phase=T1 action=$action run=$runId " +
                    "dispatched=false error=${e.javaClass.simpleName}"
            )
            if (e is kotlinx.coroutines.CancellationException) throw e
            false
        }
    }

    /**
     * Explicit opt-in stop-all helper. Never invoked implicitly by single-run stop controls.
     *
     * Returns the run IDs for which stop handlers were marked pending and dispatched.
     */
    fun requestStopAll(reason: String = "正在停止全部任务…"): List<String> {
        val targets = synchronized(this) {
            val selected = registeredTargets.values.filterNot { it.pending }
            if (selected.isEmpty()) return emptyList()
            selected.forEach { entry ->
                registeredTargets[entry.id] = entry.copy(pending = true, statusText = reason)
            }
            val runs = buildRegisteredRunsLocked()
            _state.update { state ->
                val activeChanged = selected.any { it.id == focusedRunId }
                if (activeChanged) {
                    state.copy(statusText = reason, activeHighlight = null, registeredRuns = runs)
                } else {
                    state.copy(registeredRuns = runs)
                }
            }
            selected
        }
        emitPauseTiming(
            "MCA-PAUSE-TIMING phase=T0 action=stop_all count=${targets.size}"
        )
        val dispatched = ArrayList<String>(targets.size)
        for (entry in targets) {
            try {
                entry.request()
                dispatched += entry.id
            } catch (e: Exception) {
                stopUnconfirmed(entry.id)
                emitPauseTiming(
                    "MCA-PAUSE-TIMING phase=T1 action=stop_all run=${entry.id} " +
                        "dispatched=false error=${e.javaClass.simpleName}"
                )
                if (e is kotlinx.coroutines.CancellationException) throw e
            }
        }
        emitPauseTiming(
            "MCA-PAUSE-TIMING phase=T1 action=stop_all dispatched=${dispatched.size}"
        )
        return dispatched
    }

    fun emergencyStop(reason: String = "正在停止任务…") {
        val current = synchronized(this) {
            val active = target ?: return
            if (active.pending) return
            registeredTargets[active.id] = active.copy(pending = true, statusText = reason)
            val runs = buildRegisteredRunsLocked()
            _state.update { it.copy(statusText = reason, activeHighlight = null, registeredRuns = runs) }
            active
        }
        emitPauseTiming(
            "MCA-PAUSE-TIMING phase=T0 action=emergency_stop run=${current.id} " +
                "task=${current.taskId ?: "unknown"} epoch=${current.epoch ?: -1L} " +
                "rev=${current.revision ?: -1L} queued=${current.isQueued}"
        )
        try {
            current.request()
            emitPauseTiming(
                "MCA-PAUSE-TIMING phase=T1 action=emergency_stop run=${current.id} dispatched=true"
            )
        } catch (e: Exception) {
            stopUnconfirmed(current.id)
            emitPauseTiming(
                "MCA-PAUSE-TIMING phase=T1 action=emergency_stop run=${current.id} " +
                    "dispatched=false error=${e.javaClass.simpleName}"
            )
            if (e is kotlinx.coroutines.CancellationException) throw e
        }
    }

    @Synchronized
    fun stopUnconfirmed(runId: String) {
        val active = registeredTargets[runId]?.takeIf { it.pending } ?: return
        val msg = "未确认停止，请重试"
        registeredTargets[runId] = active.copy(pending = false, statusText = msg)
        val runs = buildRegisteredRunsLocked()
        if (focusedRunId == runId) {
            _state.update { it.copy(statusText = msg, registeredRuns = runs) }
        } else {
            _state.update { it.copy(registeredRuns = runs) }
        }
    }

    /**
     * Publishes a non-PII pause-phase status update (including while `pending == true`) and emits
     * `MCA-PAUSE-TIMING phase=T9` so UI feedback distinguishes idle, running, awaiting-approval
     * and non-cancellable native steps.
     */
    fun notifyPausePhase(runId: String, statusText: String, detail: String = "") {
        synchronized(this) {
            val active = registeredTargets[runId]
            if (active != null) {
                registeredTargets[runId] = active.copy(statusText = statusText)
            }
            val runs = buildRegisteredRunsLocked()
            if (focusedRunId == null || focusedRunId == runId) {
                _state.update { it.copy(statusText = statusText, registeredRuns = runs) }
            } else {
                _state.update { it.copy(registeredRuns = runs) }
            }
        }
        val line = "MCA-PAUSE-TIMING phase=T9 run=$runId" +
            if (detail.isNotBlank()) " $detail" else ""
        emitPauseTiming(line)
    }

    private fun emitPauseTiming(line: String) {
        val sink = pauseTimingSink
        if (sink != null) {
            runCatching { sink(line) }
        } else {
            runCatching { android.util.Log.i("MCA-PAUSE-TIMING", line) }
        }
    }

    fun highlightScroll(forward: Boolean) {
        val metrics = appContext?.resources?.displayMetrics ?: return
        val x = metrics.widthPixels / 2
        val y = metrics.heightPixels / 2
        emitScreenSwipeHighlight(x, y, x, y + (if (forward) -1 else 1) * metrics.heightPixels / 5)
    }

    fun setOverlayVisible(visible: Boolean) {
        _state.update { it.copy(overlayVisible = visible) }
    }

    fun showOverlayPreview(context: Context) {
        if (!hasOverlayPermission(context)) return
        _state.update {
            it.copy(
                statusText = if (it.isRunning) it.statusText else "实时副驾已就绪 · 可随时语音插话或急停"
            )
        }
        overlayHost?.start(context)
    }

    private fun ensureOverlayRunningIfAllowed() {
        val ctx = appContext ?: return
        if (!AgentLiveConfig.settings.value.liveOverlayEnabled) return
        if (!hasOverlayPermission(ctx)) return
        if (!_state.value.overlayVisible) {
            overlayHost?.start(ctx)
        }
    }

}

/** Supplied by the Android UI host. The agent owns no Compose views or service instances. */
internal interface AgentOverlayHost {
    fun start(context: Context)
    fun stop(context: Context)
}
