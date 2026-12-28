package com.muyuchat.mca

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.muyuchat.core.designsystem.rememberMcaNotify
import com.muyuchat.feature.chat.ChatAgentLiveBridge
import com.muyuchat.feature.chat.ChatSkillDistillation
import com.muyuchat.feature.chat.LocalChatAgentLiveBridge
import com.muyuchat.feature.chat.LocalChatSkillDistillation
import com.muyuchat.mca.agent.live.AgentLiveConfig
import com.muyuchat.mca.agent.live.AgentLiveController
import com.muyuchat.mca.overlay.live.AgentLiveOverlayService
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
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
    onSelectedTemplateChanged: (String?) -> Unit = {},
    onSwitchRunToMainScreen: suspend (String) -> Boolean = { false },
    onRetryVirtualScreen: suspend (String) -> Unit = {},
    onEndRunFromMismatch: suspend (String) -> Unit = {},
    onRecoverRun: suspend (String) -> Unit = {},
    onRecoverUnappliedInterjection: suspend (String, String) -> Unit = { _, _ -> },
    onEditQueuedInterjection: suspend (String, Long, String, String) -> String? = { _, _, _, _ -> "unavailable" },
    onRetractQueuedInterjection: suspend (String, Long, String) -> String? = { _, _, _ -> "unavailable" },
    content: @Composable () -> Unit
) {
    val context = LocalContext.current.applicationContext
    val bridgeScope = rememberCoroutineScope()
    val notifyUser = rememberMcaNotify()
    val liveBridge = remember(context, bridgeScope, notifyUser) {
        AgentLiveController.attachContext(context, AgentLiveOverlayService)
        object : ChatAgentLiveBridge {
            override val preferVirtualScreen: StateFlow<Boolean> =
                AgentLiveConfig.settings
                    .map { it.preferVirtualScreen }
                    .stateIn(bridgeScope, SharingStarted.Eagerly, AgentLiveConfig.settings.value.preferVirtualScreen)

            override val snapshot = AgentLiveController.state
                .map { it.chatSnapshot() }
                .stateIn(bridgeScope, SharingStarted.WhileSubscribed(), AgentLiveController.state.value.chatSnapshot())

            override val fastGuiEnabled: StateFlow<Boolean> =
                AgentLiveConfig.settings
                    .map { it.fastGuiModeEnabled }
                    .stateIn(bridgeScope, SharingStarted.Eagerly, AgentLiveConfig.settings.value.fastGuiModeEnabled)

            override fun selectExecutionSurface(virtual: Boolean) {
                AgentLiveConfig.update(context) { it.copy(preferVirtualScreen = virtual) }
            }

            override fun openVirtualScreenPip(runId: String) {
                if (!AgentLiveController.state.value.chatSnapshot().canOpen(runId)) return
                if (!AgentLiveController.hasOverlayPermission(context)) {
                    notifyUser(context.getString(com.muyuchat.feature.chat.R.string.chat_live_permission))
                    return
                }
                if (!AgentLiveController.expandVirtualScreen(runId)) return
                AgentLiveOverlayService.start(context)
            }

            override fun onFocusRun(runId: String) {
                AgentLiveController.focusRun(runId)
            }

            override fun onSwitchRunToMainScreen(runId: String) {
                bridgeScope.launch { onSwitchRunToMainScreen(runId) }
            }

            override fun onRetryVirtualScreen(runId: String) {
                bridgeScope.launch { onRetryVirtualScreen(runId) }
            }

            override fun onEndRunFromMismatch(runId: String) {
                bridgeScope.launch { onEndRunFromMismatch(runId) }
            }

            override fun onRecoverRun(runId: String) {
                bridgeScope.launch { onRecoverRun(runId) }
            }

            override fun onRecoverUnappliedInterjection(runId: String, commandId: String) {
                bridgeScope.launch { onRecoverUnappliedInterjection(runId, commandId) }
            }

            override fun onEditQueuedInterjection(
                runId: String,
                expectedRunRevision: Long,
                interjectionId: String,
                text: String,
                onResult: (String?) -> Unit
            ) {
                bridgeScope.launch {
                    val err = runCatching {
                        onEditQueuedInterjection(runId, expectedRunRevision, interjectionId, text)
                    }.getOrElse { it.message ?: "edit_failed" }
                    onResult(err)
                }
            }

            override fun onRetractQueuedInterjection(
                runId: String,
                expectedRunRevision: Long,
                interjectionId: String,
                onResult: (String?) -> Unit
            ) {
                bridgeScope.launch {
                    val err = runCatching {
                        onRetractQueuedInterjection(runId, expectedRunRevision, interjectionId)
                    }.getOrElse { it.message ?: "retract_failed" }
                    onResult(err)
                }
            }

            override fun onSelectedTemplateChanged(templateId: String?) {
                onSelectedTemplateChanged(templateId)
                AgentLiveController.notifyAgentAction(
                    null,
                    if (templateId.isNullOrBlank()) "Agent 实时副驾就绪" else "已绑定模板：$templateId"
                )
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
    runId = activeRunId.takeIf { isRunning },
    screenOwner = virtualScreen?.sessionKey,
    status = statusText,
    surfaceLabel = activeSurfaceLabel,
    registeredRuns = registeredRuns.map {
        com.muyuchat.feature.chat.ChatAgentLiveRunSummary(
            runId = it.runId,
            chatId = it.chatId,
            surfaceLabel = it.surfaceLabel,
            status = it.statusText,
            isFocused = it.isFocused,
            pending = it.pending
        )
    },
    steeringReceipt = steeringReceipt?.let {
        com.muyuchat.feature.chat.ChatAgentSteeringReceipt(
            runId = it.runId,
            status = it.status.name,
            detail = it.detail,
            commandId = it.commandId
        )
    },
    surfaceMismatch = surfaceMismatch?.let {
        com.muyuchat.feature.chat.ChatAgentSurfaceMismatch(
            runId = it.runId,
            requestedSurface = it.requestedSurface,
            reason = it.reason,
            canOfferMainScreenSwitch = it.canOfferMainScreenSwitch
        )
    },
    taskGoal = taskGoal,
    activeApp = activeApp,
    currentSubTask = currentSubTask,
    waitingReason = waitingReason
)
