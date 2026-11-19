package com.muyuchat.mca

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.IBinder
import android.util.Log
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import kotlin.coroutines.resume

/**
 * 绑定 [VscreenShellService]（跑在 shell 进程里的常驻服务）。
 *
 * 为什么是「常驻服务」而不是一次性的 `rish` 命令：虚拟显示的生命周期绑在**创建它的进程**上 ——
 * 探针实测，建屏进程一退出，那块屏立刻从 `dumpsys display` 里消失。所以必须有一个长期活着的
 * shell 进程持有它，这也正是 Mika 用 ShellService、scrcpy 用常驻 server 的原因。
 */
internal object VscreenShellClient {

    private const val TAG = "McaVscreenShell"
    private const val SERVICE_VERSION = 1
    private const val BIND_TIMEOUT_MILLIS = 8_000L
    private const val UNBIND_DELAY_MILLIS = 2_000L

    @Volatile
    private var connected: IVscreenShellService? = null

    @Volatile
    private var connection: ServiceConnection? = null

    @Volatile
    private var args: Shizuku.UserServiceArgs? = null

    /** 绑定一次并返回服务接口；已连上则直接复用。失败返回 null（不抛）。 */
    suspend fun connect(context: Context): IVscreenShellService? {
        connected?.let { service ->
            val alive = runCatching { service.isAlive() }.getOrDefault(false)
            if (alive) return service
            connected = null
        }
        val appContext = context.applicationContext
        val bound = withTimeoutOrNull(BIND_TIMEOUT_MILLIS) {
            suspendCancellableCoroutine { continuation ->
                val serviceConnection = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                        val service = binder?.let {
                            runCatching { IVscreenShellService.Stub.asInterface(it) }.getOrNull()
                        }
                        connected = service
                        if (continuation.isActive) continuation.resume(service)
                    }

                    override fun onServiceDisconnected(name: ComponentName?) {
                        connected = null
                        Log.w(TAG, "user service disconnected")
                    }
                }
                connection = serviceConnection
                val userServiceArgs = Shizuku.UserServiceArgs(
                    ComponentName(appContext.packageName, VscreenShellService::class.java.name)
                )
                    .daemon(false)
                    .processNameSuffix("vscreen")
                    .debuggable(BuildConfig.DEBUG)
                    .version(SERVICE_VERSION)
                args = userServiceArgs
                // bindUserService 是 void：失败通过 onServiceDisconnected / 超时体现。
                runCatching {
                    Shizuku.bindUserService(userServiceArgs, serviceConnection)
                }.onFailure { failure ->
                    Log.w(TAG, "bindUserService threw: ${failure.javaClass.simpleName} $failure")
                    if (continuation.isActive) continuation.resume(null)
                }
            }
        }
        if (bound == null) {
            Log.w(TAG, "user service bind timed out")
            unbind()
        }
        return bound
    }

    /** 当前已连上的服务（调试探针用）。 */
    fun connectedOrNull(): IVscreenShellService? = connected

    fun unbind() {
        val serviceConnection = connection ?: return
        val userServiceArgs = args
        connection = null
        args = null
        connected = null
        if (userServiceArgs == null) return
        runCatching { Shizuku.unbindUserService(userServiceArgs, serviceConnection, true) }
            .onFailure { Log.w(TAG, "unbind failed: ${it.javaClass.simpleName}") }
    }

    /** 进程退出前释放：屏随进程消失，这里只是尽快回收。 */
    suspend fun shutdown() {
        kotlinx.coroutines.delay(UNBIND_DELAY_MILLIS)
        unbind()
    }
}
