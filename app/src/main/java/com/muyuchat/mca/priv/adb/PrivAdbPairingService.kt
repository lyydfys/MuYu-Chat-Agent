package com.muyuchat.mca.priv.adb

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import com.muyuchat.mca.R
import com.muyuchat.mca.priv.McaPrivilegedChannelAccess
import com.muyuchat.mca.priv.PrivChannelState
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** 机内无线调试一键激活的实时状态，供引导卡与弹窗直接订阅展示。 */
internal sealed interface PrivAdbActivationState {
    data object Idle : PrivAdbActivationState
    data class Searching(val connectPort: Int? = null) : PrivAdbActivationState
    data class PairingPortReady(val pairingPort: Int, val connectPort: Int? = null) : PrivAdbActivationState
    data object Pairing : PrivAdbActivationState
    data object StartingServer : PrivAdbActivationState
    data object Succeeded : PrivAdbActivationState
    data class Failed(val message: String) : PrivAdbActivationState
}

/**
 * 机内无线调试配对与启动前台服务（对标 Shizuku 无线调试激活流）：
 * 1. 启动后通过 [PrivAdbMdnsDiscovery] 监听本机 `_adb-tls-pairing._tcp` 与 `_adb-tls-connect._tcp`；
 * 2. 发现配对端口后，在通知栏弹出带 [RemoteInput] 的高优先级通知，用户无需离开系统的「使用配对码配对设备」弹窗即可直接回填 6 位配对码；
 * 3. 配对成功后自动连上 `_adb-tls-connect._tcp`（STLS TLS 1.3）并执行内置 `start.sh` 拉起 `PrivServer`；
 * 4. 若设备此前已配对过，也可直接通过 [quickStart] 跳过配对码一步拉起。
 */
internal class PrivAdbPairingService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var discovery: PrivAdbMdnsDiscovery? = null
    private var watchJob: Job? = null
    private val activation = ActivationRun(scope)
    private var latestStart = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStart = startId
        activation.cancel()
        watchJob?.cancel()
        watchJob = null
        ensureNotificationChannel()
        when (intent?.action) {
            ACTION_STOP -> {
                stopAndReset(clearState = true)
                return START_NOT_STICKY
            }
            ACTION_REPLY -> {
                val replyCode = RemoteInput.getResultsFromIntent(intent)
                    ?.getCharSequence(KEY_PAIRING_CODE)
                    ?.toString()
                    ?.trim()
                    ?: intent.getStringExtra(EXTRA_PAIRING_CODE)?.trim()
                val explicitPort = intent.getIntExtra(EXTRA_PAIRING_PORT, -1)
                val port = if (explicitPort in 1..65_535) {
                    explicitPort
                } else {
                    discovery?.pairingPort?.value ?: -1
                }
                startForegroundCompat(buildWorkingNotification(getString(R.string.priv_pairing)))
                if (replyCode == null || !validPairingInput(port, replyCode)) {
                    emitFailed(getString(R.string.priv_invalid))
                } else {
                    activate(port, replyCode)
                }
                return START_NOT_STICKY
            }
            ACTION_QUICK_CONNECT -> {
                startForegroundCompat(buildWorkingNotification(getString(R.string.priv_connecting)))
                activate()
                return START_NOT_STICKY
            }
            else -> {
                // ACTION_START
                _state.value = PrivAdbActivationState.Searching(discovery?.connectPort?.value)
                startForegroundCompat(buildSearchingNotification())
                watchDiscovery()
                return START_NOT_STICKY
            }
        }
    }

    override fun onDestroy() {
        discovery?.stop()
        discovery = null
        scope.cancel()
        if (_state.value !is PrivAdbActivationState.Failed && _state.value !is PrivAdbActivationState.Succeeded) {
            _state.value = PrivAdbActivationState.Idle
        }
        super.onDestroy()
    }

    private fun discoveryForRun(): PrivAdbMdnsDiscovery =
        discovery ?: PrivAdbMdnsDiscovery(this).also {
            discovery = it
            it.start()
        }

    private fun watchDiscovery() {
        val mdns = try {
            discoveryForRun()
        } catch (_: Exception) {
            emitFailed(getString(R.string.priv_activation_error))
            return
        }
        watchJob = scope.launch {
            combine(mdns.pairingPort, mdns.connectPort) { p, c -> p to c }.collect { (pPort, cPort) ->
                if (pPort != null) {
                    _state.value = PrivAdbActivationState.PairingPortReady(pPort, cPort)
                    notifyUpdate(buildPairingInputNotification(pPort))
                } else {
                    _state.value = PrivAdbActivationState.Searching(cPort)
                    notifyUpdate(buildSearchingNotification())
                }
            }
        }
    }

    private fun activate(port: Int? = null, code: String? = null) {
        activation.start(
            discover = ::discoveryForRun,
            failure = { emitFailed(getString(R.string.priv_activation_error)) }
        ) { mdns ->
            _state.value = if (port == null) PrivAdbActivationState.StartingServer else PrivAdbActivationState.Pairing
            val identity = withContext(Dispatchers.IO) {
                McaPrivilegedChannelAccess.prepare(this@PrivAdbPairingService)
                PrivAdbIdentity.loadOrCreate(File(filesDir, "priv_adb"))
            }
            if (port != null) {
                val result = withContext(Dispatchers.IO) {
                    PrivAdbWirelessClient.pair("127.0.0.1", port, requireNotNull(code), identity)
                }
                if (result is PrivAdbWirelessClient.PairResult.Failure) {
                    emitFailed(getString(R.string.priv_pair_failed, result.reason))
                    return@start
                }
                _state.value = PrivAdbActivationState.StartingServer
                notifyUpdate(buildWorkingNotification(getString(R.string.priv_starting)))
            }
            connectAndStartServer(identity, mdns)
        }
    }

    private suspend fun connectAndStartServer(identity: PrivAdbIdentity, mdns: PrivAdbMdnsDiscovery) {
        val scriptPath = withContext(Dispatchers.IO) { McaPrivilegedChannelAccess.startScriptPath(this@PrivAdbPairingService) }
        if (scriptPath.isNullOrBlank()) {
            emitFailed(getString(R.string.priv_missing))
            return
        }

        // 等待 mDNS 发现无线调试连接端口（最多 5 秒）
        val connectPort = mdns.connectPort.value ?: withTimeoutOrNull(5_000L) {
            mdns.connectPort.firstOrNull { it != null }
        }
        if (connectPort == null) {
            emitFailed(getString(R.string.priv_no_port))
            return
        }

        val shellResult = withContext(Dispatchers.IO) {
            PrivAdbWirelessClient.connectAndRunShell(
                host = "127.0.0.1",
                port = connectPort,
                command = "sh $scriptPath",
                identity = identity
            )
        }
        if (shellResult is PrivAdbWirelessClient.ShellResult.Failure) {
            emitFailed(getString(R.string.priv_start_error, shellResult.reason))
            return
        }

        // 给 PrivServer 留出短暂启动时间并探活确认
        val ready = (1..5).any {
            delay(400L)
            withContext(Dispatchers.IO) {
                McaPrivilegedChannelAccess.state(this@PrivAdbPairingService) == PrivChannelState.Ready
            }
        }
        if (ready) {
            _state.value = PrivAdbActivationState.Succeeded
            notifyUpdate(buildResultNotification(getString(R.string.priv_ready), getString(R.string.priv_ready_body), ongoing = false))
            delay(2_500L)
            stopAndReset(clearState = false)
        } else {
            emitFailed(getString(R.string.priv_no_response))
        }
    }

    private fun emitFailed(message: String) {
        _state.value = PrivAdbActivationState.Failed(message)
        notifyUpdate(buildResultNotification(getString(R.string.priv_activation_failed), message, ongoing = false))
        stopForeground(STOP_FOREGROUND_DETACH)
        watchJob?.cancel()
        discovery?.stop()
        discovery = null
        stopSelfResult(latestStart)
    }

    private fun stopAndReset(clearState: Boolean) {
        activation.cancel()
        watchJob?.cancel()
        discovery?.stop()
        discovery = null
        if (clearState) {
            _state.value = PrivAdbActivationState.Idle
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelfResult(latestStart)
    }

    // ---- Notifications ----

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.priv_channel),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = getString(R.string.priv_channel_info)
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun notifyUpdate(notification: Notification) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        runCatching { nm.notify(NOTIFICATION_ID, notification) }
    }

    private fun buildSearchingNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.priv_search))
            .setContentText(getString(R.string.priv_search_hint))
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    getString(R.string.priv_search_detail)
                )
            )
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .addAction(0, getString(R.string.priv_cancel), stopPendingIntent())
            .build()

    private fun buildPairingInputNotification(pairingPort: Int): Notification {
        val remoteInput = RemoteInput.Builder(KEY_PAIRING_CODE)
            .setLabel(getString(R.string.priv_enter))
            .build()
        val replyIntent = Intent(this, PrivAdbPairingService::class.java).apply {
            action = ACTION_REPLY
            putExtra(EXTRA_PAIRING_PORT, pairingPort)
        }
        val replyPendingIntent = PendingIntent.getService(
            this,
            101,
            replyIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )
        val replyAction = NotificationCompat.Action.Builder(
            0,
            getString(R.string.priv_reply),
            replyPendingIntent
        ).addRemoteInput(remoteInput).build()

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.priv_port_found, pairingPort.toString()))
            .setContentText(getString(R.string.priv_reply_hint))
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .addAction(replyAction)
            .addAction(0, getString(R.string.priv_cancel), stopPendingIntent())
            .build()
    }

    private fun buildWorkingNotification(message: String): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.priv_activating))
            .setContentText(message)
            .setProgress(0, 0, true)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()

    private fun buildResultNotification(title: String, message: String, ongoing: Boolean): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()

    private fun stopPendingIntent(): PendingIntent {
        val intent = Intent(this, PrivAdbPairingService::class.java).apply {
            action = ACTION_STOP
        }
        return PendingIntent.getService(
            this,
            102,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    companion object {
        private const val CHANNEL_ID = "mca_priv_adb_pairing"
        private const val NOTIFICATION_ID = 41092
        private const val KEY_PAIRING_CODE = "priv_adb_pairing_code"
        private const val EXTRA_PAIRING_PORT = "priv_adb_pairing_port"
        private const val EXTRA_PAIRING_CODE = "priv_adb_pairing_code_extra"

        const val ACTION_START = "com.muyuchat.mca.priv.adb.ACTION_START"
        const val ACTION_REPLY = "com.muyuchat.mca.priv.adb.ACTION_REPLY"
        const val ACTION_QUICK_CONNECT = "com.muyuchat.mca.priv.adb.ACTION_QUICK_CONNECT"
        const val ACTION_STOP = "com.muyuchat.mca.priv.adb.ACTION_STOP"

        private val _state = MutableStateFlow<PrivAdbActivationState>(PrivAdbActivationState.Idle)
        val activationState: StateFlow<PrivAdbActivationState> = _state.asStateFlow()

        fun startSearching(context: Context) {
            val intent = Intent(context, PrivAdbPairingService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun submitManualPairing(context: Context, port: Int, pairingCode: String) {
            val intent = Intent(context, PrivAdbPairingService::class.java).apply {
                action = ACTION_REPLY
                putExtra(EXTRA_PAIRING_PORT, port)
                putExtra(EXTRA_PAIRING_CODE, pairingCode)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun quickStart(context: Context) {
            val intent = Intent(context, PrivAdbPairingService::class.java).apply {
                action = ACTION_QUICK_CONNECT
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, PrivAdbPairingService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.startService(intent) }
        }

        fun clearFeedback() {
            if (_state.value is PrivAdbActivationState.Failed || _state.value is PrivAdbActivationState.Succeeded) {
                _state.value = PrivAdbActivationState.Idle
            }
        }
    }
}
