package com.muyuchat.mca

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

/**
 * 通知权限（Android 13+ 的运行时权限）请求。
 *
 * ## 为什么必须补这一步（真机缺陷，2026-11-14）
 *
 * manifest 里声明了 `POST_NOTIFICATIONS`，通知链路的代码也写得完整 ——
 * `AgentAttentionNotifier`（"任务需要你"）、`AgentRunStatusNotifier`（运行状态卡）、
 * 点按路由与停止动作都在 `runObserver` 上接了线，而且每一处都**优雅地容忍没有权限**
 * （从不抛异常，只是安静地不发）。
 *
 * 问题是**没有任何地方请求过这个权限**：真机上 `POST_NOTIFICATIONS: granted=false`。
 * 于是整条通知链在设备上完全是哑的：
 *
 * - Agent 在后台停下来等你审批 —— 手机没有任何提示；
 * - 运行中的任务状态卡 —— 不出现；
 * - 通知上的"停止"动作 —— 无从触发。
 *
 * 用户看不到、也不会知道自己该回来处理，run 就那么悬着（这正是 R313 修的僵尸 run 的一种来源）。
 *
 * ## 为什么在"Agent 模式开启时"才请求
 *
 * 权限请求要有上下文。普通聊天用户不需要后台提醒，冷启动就弹一个通知权限只会被拒；
 * 而打开 Agent 模式意味着委托它在后台做事 —— 那时"任务需要你时会通知你"才是用户能理解的请求。
 *
 * 每个进程最多请求一次：用户拒绝后不再骚扰（系统本身也会在多次拒绝后不再弹窗）。
 */
internal object McaNotificationPermission {

    private const val REQUEST_CODE = 0x5A18

    /** 进程内只请求一次，避免每次回到前台都弹。 */
    private var requestedThisProcess = false

    /**
     * 在 Activity 已 RESUMED 时调用。
     *
     * 直接读 [AgentModePreferenceStore] 而不是 `MainUiState`：Application 拿不到 ViewModel，
     * 而"用户是否开了 Agent 模式"这件事本来就持久化在这份偏好里。
     */
    fun requestOnceIfNeeded(activity: Activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (requestedThisProcess) return
        val granted = ContextCompat.checkSelfPermission(
            activity,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) return
        // 只在用户真的会用到后台提醒时请求。
        if (!AgentModePreferenceStore(activity).read()) return
        requestedThisProcess = true
        runCatching {
            ActivityCompat.requestPermissions(
                activity,
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                REQUEST_CODE
            )
        }
    }

    /**
     * 进入 DSH 工作区时请求。
     *
     * 审批通知只在 DSH 里产生（高风险设备操作要人点「允许」），而 DSH 并不要求先开
     * Agent 模式——所以上面那道 `AgentModePreferenceStore` 的门在这里会把整条审批通知链
     * 挡死：真机上 `POST_NOTIFICATIONS: granted=false`，通知被系统静默丢弃，Agent 停在
     * 审批上而手机一声不响。
     *
     * 其余判据完全相同：只在本进程请求一次，已授权就不弹。
     */
    fun requestOnceForDsh(activity: Activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (requestedThisProcess) return
        val granted = ContextCompat.checkSelfPermission(
            activity,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) return
        requestedThisProcess = true
        runCatching {
            ActivityCompat.requestPermissions(
                activity,
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                REQUEST_CODE
            )
        }
    }
}
