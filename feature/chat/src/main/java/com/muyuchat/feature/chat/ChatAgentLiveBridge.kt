package com.muyuchat.feature.chat

import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.StateFlow

/**
 * 聊天页与 App 级 Agent 实时副驾/虚拟屏控制的轻量跨模块桥接。
 *
 * `feature:chat` 不依赖 `:app`，所以通过 CompositionLocal 在根部注入一次，
 * 底部对话框「任务」胶囊旁的执行屏切换药丸、运行檐的虚拟屏小窗唤起按钮即可直接驱动真实后端状态。
 */
interface ChatAgentLiveBridge {
    /** true = 优先后台虚拟屏，false = 优先当前主屏。 */
    val preferVirtualScreen: StateFlow<Boolean>

    val snapshot: StateFlow<ChatAgentLiveSnapshot>

    /** 在「后台虚拟屏」与「当前主屏」之间切换并持久化。 */
    fun selectExecutionSurface(virtual: Boolean)

    /** 直接展开后台虚拟屏画中画小窗（若悬浮窗尚未启动则一并拉起）。 */
    fun openVirtualScreenPip(runId: String)
}

data class ChatAgentLiveSnapshot(
    val runId: String?,
    val screenOwner: String?,
    val status: String
) {
    fun canOpen(run: String) = run.isNotBlank() && runId == run && screenOwner == run
}

val LocalChatAgentLiveBridge = staticCompositionLocalOf<ChatAgentLiveBridge?> { null }
