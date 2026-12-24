package com.muyuchat.mca.agent.live

import android.content.Context
import android.provider.Settings
import com.muyuchat.core.agent.runtime.run.AgentInterjectionQueues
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
    val activeHighlight: AgentLiveHighlight? = null,
    val virtualScreen: VirtualScreenLiveSession? = null,
    val pipExpanded: Boolean = false,
    val pipLarge: Boolean = false,
    val voiceListening: Boolean = false,
    val voicePartialText: String = "",
    val lastSteeredText: String? = null
)

/**
 * 串联三阶段能力的进程内实时控制总线：
 * - Phase 1：主屏点击涟漪标注 + 悬浮状态/急停条 + 后台虚拟屏帧总线与小窗点击接管；
 * - Phase 2：Fast GUI 极速模式状态读取；
 * - Phase 3：实时语音插话直连 [AgentInterjectionQueues.global] 与口令急停。
 */
internal object AgentLiveController {
    @Volatile private var overlayHost: AgentOverlayHost? = null


    private val highlightSeq = AtomicLong(1L)

    @Volatile
    private var appContext: Context? = null

    private data class StopTarget(val id: String, val chatId: String?, val request: () -> Unit, val pending: Boolean = false)
    private var target: StopTarget? = null

    private val _state = MutableStateFlow(AgentLiveState())
    val state: StateFlow<AgentLiveState> = _state.asStateFlow()

    fun attachContext(context: Context, host: AgentOverlayHost) {
        overlayHost = host
        val app = context.applicationContext
        appContext = app
        AgentLiveConfig.init(app)
    }

    fun hasOverlayPermission(context: Context): Boolean =
        Settings.canDrawOverlays(context)

    @Synchronized
    fun registerCancelHandler(runId: String, chatId: String? = null, onCancel: () -> Unit) {
        if (target?.id == runId && target?.pending == true) return
        target = StopTarget(runId, chatId, onCancel)
        _state.update {
            it.copy(activeRunId = runId, isRunning = true,
                virtualScreen = it.virtualScreen?.takeIf { screen -> screen.sessionKey == runId },
                pipExpanded = it.pipExpanded && it.virtualScreen?.sessionKey == runId,
                statusText = if (it.activeRunId == runId) it.statusText else "任务运行中")
        }
    }

    enum class Steering { OTHER_CHAT, CHANGED, STOPPING, ATTACHMENT, FULL, INVALID, ACCEPTED }

    @Synchronized
    fun runForChat(chatId: String?): String? =
        target?.takeIf { !chatId.isNullOrBlank() && it.chatId == chatId }?.id

    @Synchronized
    fun steerChat(
        chatId: String?,
        text: String,
        hasImages: Boolean,
        expectedRun: String? = runForChat(chatId)
    ): Steering {
        if (runForChat(chatId) != expectedRun) return Steering.CHANGED
        if (expectedRun == null) return Steering.OTHER_CHAT
        val current = target ?: return Steering.CHANGED
        if (hasImages) return Steering.ATTACHMENT
        return offerSteering(current, text)
    }

    private fun offerSteering(current: StopTarget, text: String): Steering {
        if (current.pending) return Steering.STOPPING
        val entry = AgentInterjectionQueues.global.offerEntry(current.id, text, System.currentTimeMillis())
            ?: return Steering.FULL
        if (entry is com.muyuchat.core.agent.runtime.run.AgentInterjectionEnqueue.Rejected) {
            return Steering.INVALID
        }
        _state.update { it.copy(statusText = "插话已排队，等待下一步处理") }
        return Steering.ACCEPTED
    }

    fun clearRun(runId: String?) {
        synchronized(this) {
            if (runId != null && target?.id != runId) return
            target = null
            _state.update {
                it.copy(activeRunId = null, isRunning = false, voiceListening = false,
                    voicePartialText = "", statusText = "任务已结束", activeHighlight = null)
            }
        }
        // 如果没有虚拟屏小窗在展示，自动收起浮层服务
        if (_state.value.virtualScreen == null) {
            appContext?.let { overlayHost?.stop(it) }
        }
    }

    /** 记录主屏或虚拟屏动作说明，并在开启浮层配置且具备悬浮窗权限时自动拉起实时浮层。 */
    fun notifyAgentAction(runId: String?, statusText: String) {
        synchronized(this) {
            if (target?.pending == true || (runId != null && runId != target?.id)) return
            _state.update { it.copy(statusText = statusText) }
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
        _state.update { prev ->
            if (prev.activeRunId != null && prev.activeRunId != sessionKey) return@update prev
            val existing = prev.virtualScreen?.takeIf { it.displayId == displayId && it.sessionKey == sessionKey }
            prev.copy(
                statusText = if (!launchedPackage.isNullOrBlank()) {
                    "虚拟屏运行中 · $launchedPackage"
                } else {
                    "虚拟屏已启动 · ${widthPx}×${heightPx}"
                },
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
     * - 其他语音内容直连 [AgentInterjectionQueues.global]，在下一拍实时纠偏。
     */
    @Synchronized
    fun submitVoiceSteering(transcript: String, expectedRun: String?) {
        if (target?.id != expectedRun) return
        val text = transcript.trim()
        _state.update { it.copy(voiceListening = false, voicePartialText = "") }
        if (text.isBlank()) return

        val normalized = text.lowercase()
        val isEmergencyStop = EMERGENCY_STOP_PHRASES.any { phrase -> normalized.contains(phrase) }
        if (isEmergencyStop) {
            emergencyStop(reason = "语音口令急停")
            return
        }

        val current = target
        val message = when (current?.let { offerSteering(it, text) }) {
            null -> "当前无运行中任务"
            Steering.FULL -> "插话队列已满，请稍后重试"
            Steering.INVALID -> "语音插话过长，请缩短后重试"
            else -> return
        }
        _state.update { it.copy(statusText = message) }
    }

    fun emergencyStop(reason: String = "正在停止任务…") {
        val current = synchronized(this) {
            val active = target ?: return
            if (active.pending) return
            target = active.copy(pending = true)
            _state.update { it.copy(statusText = reason, activeHighlight = null) }
            active
        }
        try {
            current.request()
        } catch (e: Exception) {
            stopUnconfirmed(current.id)
            if (e is kotlinx.coroutines.CancellationException) throw e
        }
    }

    @Synchronized
    fun stopUnconfirmed(runId: String) {
        val active = target?.takeIf { it.id == runId && it.pending } ?: return
        target = active.copy(pending = false)
        _state.update { it.copy(statusText = "未确认停止，请重试") }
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

    private val EMERGENCY_STOP_PHRASES = listOf(
        "停止",
        "停下",
        "别点了",
        "不要点",
        "取消任务",
        "紧急停止",
        "stop",
        "cancel"
    )
}

/** Supplied by the Android UI host. The agent owns no Compose views or service instances. */
internal interface AgentOverlayHost {
    fun start(context: Context)
    fun stop(context: Context)
}
