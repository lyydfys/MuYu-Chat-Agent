package com.muyuchat.mca

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「暂缓模型扫描，继续启动」要不要直接重启一次启动流程。
 *
 * ## 这组用例来自一次真机卡死
 *
 * 设备上出现过「上次启动未完成」的恢复卡片。点「重新启动」有效（进程 pid 变了），
 * 点「暂缓模型扫描，继续启动」**毫无反应**。
 *
 * 根因是两处状态的生命周期不同：`starting` 存在 `startup.json` 里（跨进程保留），
 * `startupJob` 只在内存里。进程重启后 `starting == true` 而 `startupJob == null`，
 * 原实现于是走进 `startupJob ?: return` —— 按钮静默失效，而这一刻恰恰是最需要它的时刻。
 */
class AppStartupSkipDiscoveryTest {
    @Test
    fun repeatedLauncherDoesNotMasqueradeAsAProcessCrash() {
        assertFalse(previousProcessInterrupted(true, "live", "live"))
        assertTrue(previousProcessInterrupted(true, "dead", "live"))
        assertTrue(previousProcessInterrupted(true, "", "live"))
        assertFalse(previousProcessInterrupted(false, "dead", "live"))
    }


    @Test
    fun `a stale persisted starting flag without a job must restart instead of doing nothing`() {
        // 这就是真机上那一次：startup.json 说"还在启动"，但进程是新的，没有 job。
        assertTrue(
            shouldRestartToSkipModelDiscovery(
                starting = true,
                cleared = false,
                hasModel = false,
                hasStartupJob = false
            )
        )
    }

    @Test
    fun `a live startup attempt with a job is cancelled and restarted`() {
        // 真的在启动中：交给取消+重启那条路径，不在这个纯函数里决定。
        assertFalse(
            shouldRestartToSkipModelDiscovery(
                starting = true,
                cleared = false,
                hasModel = false,
                hasStartupJob = true
            )
        )
    }

    /**
     * 光「决定要重启」还不够 —— 重启调用会被 `start()` 自己的早退判断挡住。
     *
     * `start()` 第一行是 `if (starting || cleared || hasModel) return`。在"陈旧 starting + 没有 job"
     * 的场景里 `starting` 恰好是 true，于是 `start()` 立刻返回，界面上表现就是**点了完全没反应**。
     * 所以必须先识别出"这是陈旧标记"并清掉它。
     */
    @Test
    fun `a starting flag with no job behind it must be cleared before restarting`() {
        assertTrue(
            shouldClearStaleStartingFlag(starting = true, hasStartupJob = false)
        )
    }

    @Test
    fun `a starting flag with a live job must not be cleared`() {
        // 真有 job 时清理标记会破坏取消+重启那条路径的状态一致性。
        assertFalse(
            shouldClearStaleStartingFlag(starting = true, hasStartupJob = true)
        )
    }

    @Test
    fun `not starting at all needs no clearing`() {
        assertFalse(shouldClearStaleStartingFlag(starting = false, hasStartupJob = false))
    }

    @Test
    fun `a finished startup, a cleared view model or a ready model all restart directly`() {
        assertTrue(shouldRestartToSkipModelDiscovery(true, false, false, false))
        assertTrue(shouldRestartToSkipModelDiscovery(starting = false, cleared = false, hasModel = false, hasStartupJob = true))
        assertTrue(shouldRestartToSkipModelDiscovery(starting = true, cleared = true, hasModel = false, hasStartupJob = true))
        assertTrue(shouldRestartToSkipModelDiscovery(starting = true, cleared = false, hasModel = true, hasStartupJob = true))
    }
}
