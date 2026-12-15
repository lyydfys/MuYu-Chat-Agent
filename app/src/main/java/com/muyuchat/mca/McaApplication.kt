package com.muyuchat.mca

import com.muyuchat.feature.dsh.workspace.web.DshApprovalBridge

import android.app.Activity
import android.app.Application
import android.os.Bundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.muyuchat.mca.composition.McaProcessRuntimeOwner
import com.muyuchat.mca.composition.ProcessRuntimeSettlement
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

internal enum class ProcessUiLifecycleEvent {
    FOREGROUNDED,
    BACKGROUNDED
}

internal class ProcessUiLifecycleEventRelay {
    private val mutableEvents = MutableSharedFlow<ProcessUiLifecycleEvent>(
        replay = 1,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    private var currentEvent: ProcessUiLifecycleEvent? = null
    val events: SharedFlow<ProcessUiLifecycleEvent> = mutableEvents.asSharedFlow()

    @Synchronized
    fun publish(event: ProcessUiLifecycleEvent): Boolean {
        if (currentEvent == event) return false
        currentEvent = event
        check(mutableEvents.tryEmit(event)) { "Unable to publish process UI lifecycle state." }
        return true
    }

    @Synchronized
    fun current(): ProcessUiLifecycleEvent? = currentEvent
}

internal object ProcessUiLifecycleEvents {
    private val relay = ProcessUiLifecycleEventRelay()
    val events: SharedFlow<ProcessUiLifecycleEvent> = relay.events

    fun publish(event: ProcessUiLifecycleEvent) {
        relay.publish(event)
    }

    fun current(): ProcessUiLifecycleEvent? = relay.current()
}

internal object BackgroundDownloadHealth {
    val failure = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
}

class McaApplication : Application(), DefaultLifecycleObserver, androidx.work.Configuration.Provider {
    /**
     * Composition-owned single-flight holder for the application-only container and the one
     * Agent/engine execution root (ADR-0008). The Application only owns this holder; it never
     * names the container type or a second runtime.
     */
    internal val processRuntimeOwner = McaProcessRuntimeOwner(this)
    private val activityTracker = ProcessActivityTracker()
    private val runtimeSettlement = ProcessRuntimeSettlement(
        hasLiveActivities = activityTracker::hasLiveActivities,
        closeRoot = processRuntimeOwner::close,
        hasLiveProcessService = LocalApiForegroundService::isForegroundReady
    )

    /**
     * Settles the process root when the last Activity finishes (user removed the task) or the app
     * process terminates. A plain background transition does not destroy the Activity and keeps the
     * root alive, which is what background Agent work relies on. An active Worker also keeps it.
     */
    internal fun closeProcessRuntimeRoot() = runtimeSettlement.forceClose()

    /** A worker-only process has no page to finish, so it settles its own root after the wake. */
    internal fun beginBackgroundWork() = runtimeSettlement.beginBackgroundWork()

    internal fun finishBackgroundWork() = runtimeSettlement.finishBackgroundWork()

    internal fun closeProcessRuntimeRootIfUnused() = runtimeSettlement.settleIfIdle()

    override val workManagerConfiguration: androidx.work.Configuration
        get() = androidx.work.Configuration.Builder()
            .setInitializationExceptionHandler { error ->
                android.util.Log.e("McaBackgroundDownload", "Download scheduler initialization failed", error)
                BackgroundDownloadHealth.failure.value =
                    "后台下载暂不可用：${error.message.orEmpty()}。请检查剩余存储空间并重新打开应用；模型文件已保留。"
            }
            .build()

    override fun onCreate() {
        super<Application>.onCreate()
        runCatching { com.muyuchat.feature.dsh.workspace.web.DshNotificationPromotion.logFacts(this) }
        // The signer set is process-local and fail-closed if Android cannot expose it.
        ImagePromptLanguageProofTrust.initialize(this)
        // Sticky/cooldown world-book state is a per-chat hint; keep it across process restarts so a
        // sticky entry does not disappear just because Android reclaimed the worker.
        WorldBookActivationStores.initialize(this)
        // 调试自检：验证「常驻 shell 服务建虚拟屏 → 启动应用 → 抓帧」这条链路。
        // 仅在 debug 构建里跑，日志 TAG 为 McaVscreenShell。
        if (BuildConfig.DEBUG) {
            CoroutineScope(Dispatchers.IO).launch {
                runCatching { VscreenShellProbe.run(this@McaApplication) }
            }
        }
        // 把内置特权通道的服务端落到外部私有目录（jar/token/proof/start.sh）。
        // 必须早于用户看到「一条命令」：否则他复制命令去执行时文件还不存在。
        // 只写文件、不建连接，成本是一次 ~17 KB 的复制；失败只记日志，不影响启动。
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { com.muyuchat.mca.priv.McaPrivilegedChannelAccess.prepare(this@McaApplication) }
        }
        ProcessLifecycleOwner.get().lifecycle.addObserver(this)
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                activityTracker.started()
            }

            override fun onActivityStopped(activity: Activity) {
                activityTracker.stopped()
            }

            override fun onActivityDestroyed(activity: Activity) {
                activityTracker.destroyed()
                if (activityTracker.shouldCloseOnDestroyed(
                        isFinishing = activity.isFinishing,
                        isChangingConfigurations = activity.isChangingConfigurations
                    )
                ) {
                    closeProcessRuntimeRootIfUnused()
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                activityTracker.created()
            }

            override fun onActivityResumed(activity: Activity) {
                // 进入 DSH 工作区时由 feature 侧回调：审批通知没有这条权限就不会出现。
                DshApprovalBridge.permissionRequester = { McaNotificationPermission.requestOnceForDsh(it) }
                // 特权通道（后台隐形屏等）需要外部特权服务授权。放在这里而不是 Activity 里：
                // MainViewModel.kt 有 1000 行硬上限、MainActivity.kt 有 800 行硬上限，
                // 两者都已贴顶，不该再为一行调用扩张。这里本来就有生命周期钩子。
                McaExternalPrivilegeAccess.requestOnceIfAvailable(activity)
                // Agent 模式下的"任务需要你"通知是后台协作的关键提示；没有这条权限时
                // 整条通知链是哑的（见 McaNotificationPermission 的说明）。
                McaNotificationPermission.requestOnceIfNeeded(activity)
            }

            override fun onActivityPaused(activity: Activity) = Unit

            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        })
    }

    override fun onTerminate() {
        closeProcessRuntimeRoot()
        super.onTerminate()
    }

    override fun onStart(owner: LifecycleOwner) {
        ProcessUiLifecycleEvents.publish(ProcessUiLifecycleEvent.FOREGROUNDED)
    }

    override fun onStop(owner: LifecycleOwner) {
        ProcessUiLifecycleEvents.publish(ProcessUiLifecycleEvent.BACKGROUNDED)
    }
}
