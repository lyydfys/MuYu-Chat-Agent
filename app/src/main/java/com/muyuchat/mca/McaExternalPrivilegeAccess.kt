package com.muyuchat.mca

import android.app.Activity
import android.content.pm.PackageManager
import android.util.Log
import rikka.shizuku.Shizuku

/**
 * 向外部特权服务申请特权授权（一次性）。
 *
 * ## 为什么必须有这一步
 *
 * 真机上依次验证过：
 *
 * 1. 外部特权服务已安装、其服务端进程已运行（`id` 走 rish 能拿到 `uid=2000(shell)`）；
 * 2. 但 MCA 以**自己的 uid** 跑 rish 时被拒绝：
 *    `Request timeout. The connection ... may be blocked by your system.`
 * 3. 只声明 `moe.shizuku.manager.permission.API_V23` 不够 —— 外部特权服务的
 *    「应用管理」页仍然为空，用户**没有地方**打开开关；
 * 4. 注册 `rikka.shizuku.ShizukuProvider`（`dev.rikka.shizuku:provider`）之后 provider 确实出现了，
 *    但列表照样为空 —— 因为外部特权服务只把**真正调用过 `requestPermission`** 的应用登记进去。
 *
 * 所以这一步是必须的：不发起请求，`core:dsh-vscreen` 的外部特权通道永远拿不到授权，
 * 而错误信息看起来像"被系统省电策略拦住"，完全指不到真正原因。
 *
 * ## 为什么放在 Activity 里
 *
 * `requestPermission` 会拉起外部特权服务的授权 Activity，需要一个可见的宿主；
 * 在 `Application` 里调用拿不到这个上下文。
 *
 * ## 失败一律静默降级
 *
 * 没装外部特权服务、旧版本、请求异常 —— 都只记日志。特权通道本来就只是**增强**：
 * 没有它，`device.screen` 的无障碍通道照常可用，功能不会因此不可用。
 */
internal object McaExternalPrivilegeAccess {

    private const val TAG = "MCA-EXTPRIV"
    private const val EXTERNAL_PRIVILEGE_PACKAGE = "moe.shizuku.privileged.api"
    private const val REQUEST_CODE = 0x5A17

    /** 进程内只申请一次，避免用户拒绝后每次进前台都弹。 */
    @Volatile
    private var requestedThisProcess = false

    /** 外部特权通道是否已就绪且本应用已获授权（只读，不打扰用户）。 */
    fun isAuthorized(): Boolean = runCatching {
        Shizuku.pingBinder() &&
            Shizuku.isPreV11() != true &&
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    /** 外部特权服务在跑但本应用没被授权：可以引导用户去授权。 */
    fun isBinderAlive(): Boolean =
        runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    /**
     * 用户在 Agent 配置页主动点「去配置 / 去授权」时的入口。
     *
     * 与 [requestOnceIfAvailable] 的区别：那个是进程内只跑一次的后台尝试，
     * 这个是**用户明确要求**，所以不看 `requestedThisProcess`，再请求一次，并将授权弹窗能否
     * 发出以及用户选择的结果回调给 UI，避免外部服务未启动或拒绝时页面毫无反馈。
     */
    fun requestNow(
        activity: Activity,
        onResult: ((Boolean) -> Unit)? = null
    ): Boolean {
        requestedThisProcess = true
        if (!isBinderAlive()) {
            Log.w(TAG, "manual permission requested while external binder is absent")
            return false
        }
        var listener: Shizuku.OnRequestPermissionResultListener? = null
        return runCatching {
            val createdListener = Shizuku.OnRequestPermissionResultListener { code, result ->
                listener?.let { registered ->
                    runCatching { Shizuku.removeRequestPermissionResultListener(registered) }
                }
                if (code == REQUEST_CODE) {
                    val granted = result == PackageManager.PERMISSION_GRANTED
                    Log.w(TAG, "manual permission result code=$code granted=$granted")
                    onResult?.invoke(granted)
                }
            }
            listener = createdListener
            Shizuku.addRequestPermissionResultListener(createdListener)
            Shizuku.requestPermission(REQUEST_CODE)
            Log.w(TAG, "manual permission request sent")
            true
        }.getOrElse { failure ->
            listener?.let { registered ->
                runCatching { Shizuku.removeRequestPermissionResultListener(registered) }
            }
            Log.w(TAG, "manual permission request failed: ${failure.javaClass.simpleName}")
            false
        }
    }

    fun requestOnceIfAvailable(activity: Activity) {
        if (requestedThisProcess) return
        requestedThisProcess = true

        val available = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!available) {
            Log.w(TAG, "external privileged service binder absent; privileged channel stays unavailable")
            return
        }
        if (runCatching { Shizuku.isPreV11() }.getOrDefault(false)) {
            Log.w(TAG, "external privileged service is pre-v11; refusing legacy path")
            return
        }
        val granted = runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (granted) {
            Log.w(TAG, "external privileged service already authorized for this app")
            return
        }

        runCatching {
            Shizuku.addRequestPermissionResultListener { code, result ->
                Log.w(TAG, "permission result code=$code granted=" + (result == 0))
            }
            val requested = Shizuku.requestPermission(REQUEST_CODE)
            Log.w(TAG, "permission requested sent=$requested")
        }.onFailure { failure ->
            Log.w(
                TAG,
                "permission request failed: " + failure.javaClass.simpleName + " " + failure.message
            )
        }
    }
}
