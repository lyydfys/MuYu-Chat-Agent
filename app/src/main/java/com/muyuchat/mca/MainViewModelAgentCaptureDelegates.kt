package com.muyuchat.mca

import android.content.Intent
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 屏幕捕获授权（MediaProjection）在 **Agent 配置页**上的读与写。
 *
 * 为什么单独一个文件：`MainViewModel.kt` 有 1000 行的硬上限（EX-001），
 * 这两件事放进主文件就会顶破它；而它们本来就是"一个入口一对函数"，
 * 挪出来既保住预算，也让"虚拟屏的两项授权"在代码里成组。
 */

/**
 * 当前进程是否真的持有屏幕捕获。
 *
 * 虚拟屏的 `see` 依赖它，而它**每次进程重启都会失效** —— 用户必须能在应用内
 * 看到这个状态并重新授予，而不是等 Agent 报错才发现。
 */
internal fun MainViewModel.isDshScreenCaptureGranted(): Boolean =
    runtimeAssembly.dshHost.isScreenCaptureGranted()

/**
 * 接受**用户从应用内发起**的屏幕捕获授权结果（不是 DSH 桥的请求）。
 *
 * 必须离开主线程：`grantScreenCapture` 会让捕获前台服务在**主线程**收到
 * `startForeground` 回调并等它；在主线程上等会死锁，Android 14+ 会直接杀掉待启动的捕获。
 */
internal fun MainViewModel.onAgentScreenCaptureResult(resultCode: Int, data: Intent?) {
    viewModelScope.launch(Dispatchers.IO) {
        runCatching { runtimeAssembly.dshHost.grantScreenCapture(resultCode, data) }
    }
}

/**
 * 特权通道是否真的可用 —— 与 `device.virtual_screen` 用同一条探测。
 *
 * 会发起一次轻量 shell 探测（约几百毫秒），调用方应在 IO 线程上调用。
 */
internal suspend fun MainViewModel.probeVirtualScreenPrivilege(): Boolean =
    runtimeAssembly.dshHost.virtualScreenPrivilegeReady()
