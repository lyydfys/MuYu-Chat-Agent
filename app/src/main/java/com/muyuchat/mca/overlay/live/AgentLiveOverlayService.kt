package com.muyuchat.mca.overlay.live

import com.muyuchat.mca.agent.live.AgentLiveConfig
import com.muyuchat.mca.agent.live.AgentLiveController
import com.muyuchat.mca.agent.live.AgentLiveState
import com.muyuchat.mca.agent.live.AgentLiveHighlight
import com.muyuchat.mca.agent.live.AgentLiveVoiceSteeringController
import com.muyuchat.mca.agent.live.RegisteredRunSummary
import com.muyuchat.mca.agent.live.SteeringReceiptStatus
import com.muyuchat.mca.agent.live.VirtualScreenLiveSession
import com.muyuchat.mca.agent.live.AgentOverlayHost

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.BitmapFactory
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.muyuchat.mca.R
import com.muyuchat.mca.dsh.overlay.DshOverlayComposeHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Strict identity binding for virtual-screen frames and user touch/key injection (S08).
 */
internal data class VirtualScreenBinding(
    val sessionKey: String,
    val displayId: Int
)

internal fun shouldAcceptVirtualScreenAction(
    rendered: VirtualScreenBinding?,
    live: VirtualScreenBinding?
): Boolean {
    if (rendered == null || live == null) return false
    if (rendered.sessionKey.isBlank() || rendered.displayId <= 0) return false
    return rendered.sessionKey == live.sessionKey && rendered.displayId == live.displayId
}

/**
 * 三层实时浮窗服务：
 * 1. **全屏穿透标注层**（`FLAG_NOT_TOUCHABLE`）：渲染点击涟漪、坐标标签与滑动轨迹，不拦截用户触摸；
 * 2. **顶部可拖拽控制胶囊**：显示当前动作/语音字幕、虚拟屏小窗开关、实时语音插话麦、红色急停键；
 * 3. **虚拟屏画中画小窗**（按需展开）：实时预览后台虚拟屏画面，支持用户直接点击小窗接管操作（如验证码/登录确认）与返回/主页快捷控制。
 */
internal class AgentLiveOverlayService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var windowManager: WindowManager? = null
    private var voiceController: AgentLiveVoiceSteeringController? = null

    private var annotationHost: DshOverlayComposeHost? = null
    private var annotationView: ComposeView? = null

    private var barHost: DshOverlayComposeHost? = null
    private var barView: ComposeView? = null
    private var barParams: WindowManager.LayoutParams? = null

    private var pipHost: DshOverlayComposeHost? = null
    private var pipView: ComposeView? = null
    private var pipParams: WindowManager.LayoutParams? = null

    private var pipWatchJob: Job? = null
    private var framePollJob: Job? = null
    private var highlightCleanerJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        AgentLiveController.attachContext(this, AgentLiveOverlayService)
        windowManager = getSystemService(WindowManager::class.java)
        voiceController = AgentLiveVoiceSteeringController(
            context = this,
            microphone = { enabled ->
                try {
                    startForegroundCompat(buildNotification(), enabled)
                    true
                } catch (_: RuntimeException) {
                    AgentLiveController.notifyAgentAction(null, "无法启动麦克风，请返回应用检查录音权限")
                    false
                }
            },
            currentTargetProvider = {
                val activeRun = AgentLiveController.state.value.activeRunId
                com.muyuchat.mca.agent.live.PinnedVoiceTarget(
                    runId = activeRun,
                    chatId = AgentLiveController.activeChatIdForRun(activeRun)
                )
            },
            onFinalTranscript = { text, target ->
                AgentLiveController.submitVoiceSteering(text, target.runId, target.chatId)
            }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureNotificationChannel()
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!Settings.canDrawOverlays(this)) {
            AgentLiveController.setOverlayVisible(false)
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            startForegroundCompat(buildNotification(), AgentLiveController.state.value.voiceListening)
            attachBaseWindows()
            val bar = barView ?: error("Agent control bar was not added")
            if (bar.isAttachedToWindow) AgentLiveController.setOverlayVisible(true)
            else bar.addOnAttachStateChangeListener(object : android.view.View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: android.view.View) {
                    view.removeOnAttachStateChangeListener(this)
                    if (barView === view) AgentLiveController.setOverlayVisible(true)
                }
                override fun onViewDetachedFromWindow(view: android.view.View) = Unit
            })
        } catch (_: RuntimeException) {
            stopSelf()
            return START_NOT_STICKY
        }
        startWatchers()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        AgentLiveController.setOverlayVisible(false)
        pipWatchJob?.cancel()
        framePollJob?.cancel()
        highlightCleanerJob?.cancel()
        voiceController?.release()
        voiceController = null
        detachPipWindow()
        detachWindow(barView, barHost)
        barView = null
        barHost = null
        detachWindow(annotationView, annotationHost)
        annotationView = null
        annotationHost = null
        scope.cancel()
        super.onDestroy()
    }

    private fun attachBaseWindows() {
        val wm = windowManager ?: return
        val overlayType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

        if (annotationView == null) {
            val host = DshOverlayComposeHost(this)
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            )
            val view = host.createView {
                MaterialTheme {
                    val liveState by AgentLiveController.state.collectAsState()
                    AnnotationOverlayLayer(highlight = liveState.activeHighlight)
                }
            }
            runCatching {
                wm.addView(view, params)
                host.attached()
                annotationHost = host
                annotationView = view
            }.onFailure { host.release() }
        }

        if (barView == null) {
            val host = DshOverlayComposeHost(this)
            val density = resources.displayMetrics.density
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                x = 0
                y = (42 * density).toInt()
            }
            val view = host.createView {
                MaterialTheme {
                    val liveState by AgentLiveController.state.collectAsState()
                    val settings by AgentLiveConfig.settings.collectAsState()
                    LiveControlPill(
                        state = liveState,
                        voiceEnabled = settings.voiceSteeringEnabled,
                        onDrag = { dx, dy ->
                            val p = barParams ?: return@LiveControlPill
                            p.x += dx.toInt()
                            p.y = (p.y + dy.toInt()).coerceAtLeast(0)
                            runCatching { wm.updateViewLayout(barView, p) }
                        },
                        onTogglePip = { AgentLiveController.toggleVirtualScreenPip() },
                        onToggleVoice = { voiceController?.toggle() },
                        onStop = {
                            val id = AgentLiveController.state.value.activeRunId
                            if (id != null) AgentLiveController.requestStopForRun(id)
                        },
                        onFocusRun = { runId -> AgentLiveController.focusRun(runId) }
                    )
                }
            }
            runCatching {
                wm.addView(view, params)
                host.attached()
                barHost = host
                barView = view
                barParams = params
            }.onFailure { host.release() }
        }
    }

    private fun startWatchers() {
        if (pipWatchJob?.isActive != true) {
            pipWatchJob = scope.launch {
                var lastRunId: String? = null
                var lastSessionKey: String? = null
                AgentLiveController.state.collect { state ->
                    if (lastRunId != null && state.activeRunId != lastRunId) {
                        voiceController?.cancel()
                    }
                    lastRunId = state.activeRunId
                    val currentKey = state.virtualScreen?.sessionKey
                    val shouldShowPip = state.virtualScreen != null && state.pipExpanded
                    if (shouldShowPip) {
                        // Drop the composed frame and gesture scopes immediately when sessionKey changes.
                        if (lastSessionKey != null && lastSessionKey != currentKey) {
                            detachPipWindow()
                        }
                        attachPipWindow()
                    } else {
                        detachPipWindow()
                    }
                    lastSessionKey = currentKey
                }
            }
        }
        if (framePollJob?.isActive != true) {
            framePollJob = scope.launch {
                while (isActive) {
                    val state = AgentLiveController.state.value
                    val vs = state.virtualScreen
                    if (vs != null && vs.sessionKey.isNotBlank() && vs.displayId > 0 && state.pipExpanded) {
                        AgentLiveController.refreshVirtualScreenPreviewIfStale(this@AgentLiveOverlayService)
                        delay(300L)
                    } else {
                        delay(600L)
                    }
                }
            }
        }
        if (highlightCleanerJob?.isActive != true) {
            highlightCleanerJob = scope.launch {
                while (isActive) {
                    AgentLiveController.clearExpiredHighlight()
                    delay(250L)
                }
            }
        }
    }

    private fun attachPipWindow() {
        if (pipView != null) return
        val wm = windowManager ?: return
        val host = DshOverlayComposeHost(this)
        val density = resources.displayMetrics.density
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = (12 * density).toInt()
            y = (118 * density).toInt()
        }
        val view = host.createView {
            MaterialTheme {
                val liveState by AgentLiveController.state.collectAsState()
                val session = liveState.virtualScreen
                if (session != null) {
                    VirtualScreenPipWindow(
                        session = session,
                        large = liveState.pipLarge,
                        onDrag = { dx, dy ->
                            val p = pipParams ?: return@VirtualScreenPipWindow
                            p.x -= dx.toInt() // Gravity.END
                            p.y = (p.y + dy.toInt()).coerceAtLeast(0)
                            runCatching { wm.updateViewLayout(pipView, p) }
                        },
                        onToggleSize = { AgentLiveController.togglePipSize() },
                        onCollapse = { AgentLiveController.toggleVirtualScreenPip() },
                        onTapScreen = { bound, normX, normY ->
                            scope.launch {
                                val current = AgentLiveController.state.value.virtualScreen?.let {
                                    VirtualScreenBinding(it.sessionKey, it.displayId)
                                }
                                if (!shouldAcceptVirtualScreenAction(bound, current)) return@launch
                                AgentLiveController.injectUserVirtualScreenTap(
                                    this@AgentLiveOverlayService,
                                    normX,
                                    normY
                                )
                            }
                        },
                        onKey = { bound, keycode ->
                            scope.launch {
                                val current = AgentLiveController.state.value.virtualScreen?.let {
                                    VirtualScreenBinding(it.sessionKey, it.displayId)
                                }
                                if (!shouldAcceptVirtualScreenAction(bound, current)) return@launch
                                AgentLiveController.injectUserVirtualScreenKey(
                                    this@AgentLiveOverlayService,
                                    keycode
                                )
                            }
                        },
                        onRefresh = { bound ->
                            scope.launch {
                                val current = AgentLiveController.state.value.virtualScreen?.let {
                                    VirtualScreenBinding(it.sessionKey, it.displayId)
                                }
                                if (!shouldAcceptVirtualScreenAction(bound, current)) return@launch
                                AgentLiveController.refreshVirtualScreenPreviewIfStale(
                                    this@AgentLiveOverlayService,
                                    staleMs = 0L
                                )
                            }
                        }
                    )
                }
            }
        }
        runCatching {
            wm.addView(view, params)
            host.attached()
            pipHost = host
            pipView = view
            pipParams = params
        }.onFailure { host.release() }
    }

    private fun detachPipWindow() {
        detachWindow(pipView, pipHost)
        pipView = null
        pipHost = null
        pipParams = null
    }

    private fun detachWindow(view: ComposeView?, host: DshOverlayComposeHost?) {
        val wm = windowManager
        if (view != null && wm != null) {
            runCatching { wm.removeView(view) }
        }
        host?.release()
    }

    // ---- Foreground Notification ----

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Agent 实时副驾浮层",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "显示 Agent 屏幕操作标注、语音插话控制条与虚拟屏预览小窗"
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun startForegroundCompat(notification: Notification, microphone: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val overlay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
            val voice = if (microphone) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
            startForeground(NOTIFICATION_ID, notification, overlay or voice)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(): Notification {
        val stopIntent = Intent(this, AgentLiveOverlayService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPi = PendingIntent.getService(
            this,
            201,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Agent 实时副驾运行中")
            .setContentText("屏幕标注、语音插话与虚拟屏小窗已就绪，可随时点击停止")
            .setOngoing(true)
            .addAction(0, "关闭浮层", stopPi)
            .build()
    }

    companion object : AgentOverlayHost {
        private const val CHANNEL_ID = "mca_agent_live_overlay"
        private const val NOTIFICATION_ID = 41095
        private const val ACTION_START = "com.muyuchat.mca.agent.live.ACTION_START"
        private const val ACTION_STOP = "com.muyuchat.mca.agent.live.ACTION_STOP"

        override fun start(context: Context) {
            if (!Settings.canDrawOverlays(context)) return
            val intent = Intent(context, AgentLiveOverlayService::class.java).apply {
                action = ACTION_START
            }
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (_: RuntimeException) {
                AgentLiveController.setOverlayVisible(false)
            }
        }

        override fun stop(context: Context) {
            context.stopService(Intent(context, AgentLiveOverlayService::class.java))
        }
    }
}

@Composable
private fun AnnotationOverlayLayer(highlight: AgentLiveHighlight?) {
    if (highlight == null) return
    val progress = remember(highlight.id) { Animatable(0f) }
    LaunchedEffect(highlight.id) {
        progress.animateTo(1f, animationSpec = tween(durationMillis = 850))
    }
    val alpha = (1f - progress.value).coerceIn(0f, 1f)
    Canvas(modifier = Modifier.fillMaxSize()) {
        when (highlight) {
            is AgentLiveHighlight.Tap -> {
                val center = Offset(highlight.x, highlight.y)
                val outerRadius = 24f + 56f * progress.value
                drawCircle(
                    color = Color(0xFF00D2FF).copy(alpha = alpha * 0.28f),
                    radius = outerRadius,
                    center = center
                )
                drawCircle(
                    color = Color(0xFF00D2FF).copy(alpha = alpha * 0.95f),
                    radius = outerRadius,
                    center = center,
                    style = Stroke(width = 5f)
                )
                drawCircle(
                    color = Color.White.copy(alpha = alpha),
                    radius = 9f,
                    center = center
                )
            }
            is AgentLiveHighlight.Swipe -> {
                val start = Offset(highlight.x1, highlight.y1)
                val end = Offset(highlight.x2, highlight.y2)
                drawLine(
                    color = Color(0xFF00D2FF).copy(alpha = alpha * 0.9f),
                    start = start,
                    end = end,
                    strokeWidth = 8f,
                    cap = StrokeCap.Round
                )
                drawCircle(
                    color = Color(0xFF00D2FF).copy(alpha = alpha),
                    radius = 14f,
                    center = end
                )
            }
        }
    }
}

@Composable
private fun LiveControlPill(
    state: AgentLiveState,
    voiceEnabled: Boolean,
    onDrag: (Float, Float) -> Unit,
    onTogglePip: () -> Unit,
    onToggleVoice: () -> Unit,
    onStop: () -> Unit,
    onFocusRun: (String) -> Unit
) {
    val surfaceBadge = when (state.activeSurfaceLabel) {
        "virtual_screen", "虚拟屏" -> "虚拟屏"
        "main_screen", "主屏" -> "主屏"
        else -> state.activeSurfaceLabel
    }
    val receiptSuffix = state.steeringReceipt?.takeIf { it.runId == state.activeRunId }?.let { r ->
        when (r.status) {
            SteeringReceiptStatus.SUBMITTING -> "发送中"
            SteeringReceiptStatus.ACCEPTED -> "已接收"
            SteeringReceiptStatus.QUEUED -> "已排队"
            SteeringReceiptStatus.CLAIMED -> "等待边界"
            SteeringReceiptStatus.INCLUDED -> "已纳入"
            SteeringReceiptStatus.APPLIED -> "已应用"
            SteeringReceiptStatus.WITHDRAWN -> "已撤回"
            SteeringReceiptStatus.INEFFECTIVE -> "未生效"
            SteeringReceiptStatus.REJECTED -> "被拒绝"
        }
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Surface(
            modifier = Modifier
                .widthIn(min = 210.dp, max = 340.dp)
                .pointerInput(Unit) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        onDrag(dragAmount.x, dragAmount.y)
                    }
                },
            shape = RoundedCornerShape(999.dp),
            color = Color(0xEE141820),
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
            shadowElevation = 8.dp
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                state.voiceListening -> Color(0xFFFF5252)
                                state.isRunning -> Color(0xFF00E5FF)
                                else -> Color(0xFF4CAF50)
                            }
                        )
                )
                Text(
                    text = if (state.voiceListening && state.voicePartialText.isNotBlank()) {
                        "“${state.voicePartialText}”"
                    } else {
                        buildString {
                            if (surfaceBadge.isNotBlank()) append(surfaceBadge).append(" · ")
                            append(state.statusText)
                            if (receiptSuffix != null && !state.statusText.contains(receiptSuffix)) {
                                append(" · ").append(receiptSuffix)
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (state.virtualScreen != null) {
                    PillChipButton(
                        text = if (state.pipExpanded) "收起" else "小窗",
                        container = if (state.pipExpanded) Color(0xFF2B6CB0) else Color(0xFF2D3748),
                        onClick = onTogglePip
                    )
                }
                if (voiceEnabled) {
                    PillChipButton(
                        text = if (state.voiceListening) "说完" else "插话",
                        container = if (state.voiceListening) Color(0xFFD53F8C) else Color(0xFF2D3748),
                        onClick = onToggleVoice
                    )
                }
                PillChipButton(
                    text = "停止",
                    container = Color(0xFFE53E3E),
                    onClick = onStop
                )
            }
        }
        if (state.registeredRuns.size > 1) {
            OverlayRunSwitcherRow(
                runs = state.registeredRuns,
                onFocusRun = onFocusRun
            )
        }
    }
}

@Composable
private fun OverlayRunSwitcherRow(
    runs: List<RegisteredRunSummary>,
    onFocusRun: (String) -> Unit
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = Color(0xDD141820),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
        shadowElevation = 6.dp
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            runs.take(4).forEach { run ->
                val shortId = run.runId.takeLast(4)
                val label = when (run.surfaceLabel) {
                    "virtual_screen", "虚拟屏" -> "虚拟 $shortId"
                    "main_screen", "主屏" -> "主屏 $shortId"
                    else -> shortId
                }
                PillChipButton(
                    text = label,
                    container = if (run.isFocused) Color(0xFF2B6CB0) else Color(0xFF2D3748),
                    onClick = { onFocusRun(run.runId) }
                )
            }
        }
    }
}

@Composable
private fun PillChipButton(
    text: String,
    container: Color,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .semantics { role = Role.Button }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier.clip(RoundedCornerShape(999.dp)),
            shape = RoundedCornerShape(999.dp),
            color = container
        ) {
            Text(
                text = text,
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun VirtualScreenPipWindow(
    session: VirtualScreenLiveSession,
    large: Boolean,
    onDrag: (Float, Float) -> Unit,
    onToggleSize: () -> Unit,
    onCollapse: () -> Unit,
    onTapScreen: (VirtualScreenBinding, Float, Float) -> Unit,
    onKey: (VirtualScreenBinding, String) -> Unit,
    onRefresh: (VirtualScreenBinding) -> Unit
) {
    val widthDp = if (large) 232.dp else 164.dp
    val aspect = (session.widthPx.toFloat() / session.heightPx.coerceAtLeast(1).toFloat())
        .coerceIn(0.45f, 1.8f)
    val binding = remember(session.sessionKey, session.displayId) {
        VirtualScreenBinding(session.sessionKey, session.displayId)
    }
    val bitmap = remember(
        session.sessionKey,
        session.displayId,
        session.frameTimestampMs,
        session.latestFrameJpeg
    ) {
        if (session.sessionKey.isBlank() || session.displayId <= 0) {
            null
        } else {
            session.latestFrameJpeg?.let { bytes ->
                runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
            }
        }
    }
    val coroutineScope = rememberCoroutineScope()

    Surface(
        modifier = Modifier.width(widthDp),
        shape = RoundedCornerShape(18.dp),
        color = Color(0xF212161F),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
        shadowElevation = 12.dp
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // 顶部拖拽栏 + 缩放/收起按钮
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF1C2230))
                    .pointerInput(Unit) {
                        detectDragGestures { change, dragAmount ->
                            change.consume()
                            onDrag(dragAmount.x, dragAmount.y)
                        }
                    }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = session.launchedPackage?.substringAfterLast('.') ?: "虚拟屏 #${session.displayId}",
                    modifier = Modifier.weight(1f),
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = if (large) "缩小" else "放大",
                    color = Color(0xFF90CDF4),
                    fontSize = 11.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClick = onToggleSize)
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = "收起",
                    color = Color(0xFFCBD5E0),
                    fontSize = 11.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClick = onCollapse)
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                )
            }

            // 实时虚拟屏画面 + 点击接管区域
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(aspect)
                    .background(Color.Black)
                    .pointerInput(binding.sessionKey, binding.displayId, bitmap != null) {
                        if (bitmap == null) return@pointerInput
                        detectTapGestures { offset ->
                            if (size.width > 0 && size.height > 0) {
                                val nx = offset.x / size.width.toFloat()
                                val ny = offset.y / size.height.toFloat()
                                coroutineScope.launch { onTapScreen(binding, nx, ny) }
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap,
                        contentDescription = "后台虚拟屏实时画面",
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Text(
                        text = "等待虚拟屏首帧…",
                        color = Color.White.copy(alpha = 0.7f),
                        fontSize = 11.sp
                    )
                }
                // 人工接管点击反馈点
                val touchX = session.lastTouchNormX
                val touchY = session.lastTouchNormY
                val touchFresh = System.currentTimeMillis() - session.lastTouchAtMs < 700L
                if (touchX != null && touchY != null && touchFresh) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawCircle(
                            color = Color(0xFF00E5FF).copy(alpha = 0.85f),
                            radius = 16f,
                            center = Offset(touchX * size.width, touchY * size.height),
                            style = Stroke(width = 4f)
                        )
                    }
                }
            }

            // 底部快捷接管栏
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF1C2230))
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                PipFooterAction("返回") { onKey(binding, "KEYCODE_BACK") }
                PipFooterAction("主页") { onKey(binding, "KEYCODE_HOME") }
                PipFooterAction("刷新") { onRefresh(binding) }
            }
        }
    }
}

@Composable
private fun PipFooterAction(label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .semantics { role = Role.Button }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = Color(0xFFE2E8F0),
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}
