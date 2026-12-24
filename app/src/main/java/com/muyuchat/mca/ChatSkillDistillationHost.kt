package com.muyuchat.mca

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.muyuchat.feature.chat.ChatAgentLiveBridge
import com.muyuchat.feature.chat.ChatSkillDistillation
import com.muyuchat.feature.chat.LocalChatAgentLiveBridge
import com.muyuchat.feature.chat.LocalChatSkillDistillation
import com.muyuchat.mca.agent.live.AgentLiveConfig
import com.muyuchat.mca.agent.live.AgentLiveController
import com.muyuchat.mca.overlay.live.AgentLiveOverlayService
import androidx.compose.runtime.rememberCoroutineScope
import com.muyuchat.feature.chat.ChatAgentLiveSnapshot
import com.muyuchat.mca.agent.live.AgentLiveState
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * 把「沉淀为技能」与「Agent 实时副驾/虚拟屏桥接」接到聊天页。
 *
 * 与 [ChatSpeechHost] 同一套做法：`feature:chat` 不能依赖 `app`，
 * 所以实现在根部注入一次，底栏胶囊、运行檐、总结气泡自己取 —— 中间层一行都不用改。
 */
@Composable
internal fun ChatSkillDistillationHost(
    distillation: ChatSkillDistillation,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current.applicationContext
    val bridgeScope = rememberCoroutineScope()
    val liveBridge = remember(context, bridgeScope) {
        AgentLiveController.attachContext(context, AgentLiveOverlayService)
        object : ChatAgentLiveBridge {
            override val preferVirtualScreen: StateFlow<Boolean> =
                AgentLiveConfig.settings
                    .map { it.preferVirtualScreen }
                    .stateIn(bridgeScope, SharingStarted.Eagerly, AgentLiveConfig.settings.value.preferVirtualScreen)

            override val snapshot = AgentLiveController.state
                .map { it.chatSnapshot() }
                .stateIn(bridgeScope, SharingStarted.WhileSubscribed(), AgentLiveController.state.value.chatSnapshot())

            override fun selectExecutionSurface(virtual: Boolean) {
                AgentLiveConfig.update(context) { it.copy(preferVirtualScreen = virtual) }
            }

            override fun openVirtualScreenPip(runId: String) {
                if (!AgentLiveController.state.value.chatSnapshot().canOpen(runId)) return
                if (!AgentLiveController.hasOverlayPermission(context)) {
                    android.widget.Toast.makeText(
                        context, com.muyuchat.feature.chat.R.string.chat_live_permission,
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                    return
                }
                if (!AgentLiveController.expandVirtualScreen(runId)) return
                AgentLiveOverlayService.start(context)
            }
        }
    }
    CompositionLocalProvider(
        LocalChatSkillDistillation provides distillation,
        LocalChatAgentLiveBridge provides liveBridge
    ) {
        content()
    }
}

private fun AgentLiveState.chatSnapshot() = ChatAgentLiveSnapshot(
    activeRunId.takeIf { isRunning }, virtualScreen?.sessionKey, statusText
)
