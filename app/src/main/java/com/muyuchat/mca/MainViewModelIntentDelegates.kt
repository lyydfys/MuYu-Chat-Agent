package com.muyuchat.mca

import com.muyuchat.feature.chat.ChatMessageIdentity
import com.muyuchat.mca.composition.conversationRegenerationWriter

fun MainViewModel.emitEffect(effect: com.muyuchat.mca.presentation.MainUiEffect) {
    _uiEffects.tryEmit(effect)
}

fun MainViewModel.processIntent(intent: com.muyuchat.mca.presentation.MainUiIntent) {
    when (intent) {
        is com.muyuchat.mca.presentation.MainUiIntent.SelectTab -> selectTab(intent.tab)
        is com.muyuchat.mca.presentation.MainUiIntent.SendChatMessage -> {
            onInputChange(intent.prompt)
            sendMessage()
        }
        is com.muyuchat.mca.presentation.MainUiIntent.CancelGeneration -> stopGeneration()
        is com.muyuchat.mca.presentation.MainUiIntent.StartImageGeneration -> generateImageAsset(intent.prompt)
        is com.muyuchat.mca.presentation.MainUiIntent.SelectModel -> selectChatModel(intent.modelId)
        is com.muyuchat.mca.presentation.MainUiIntent.ClearCurrentChat -> clearChat()
        is com.muyuchat.mca.presentation.MainUiIntent.CheckAppUpdate -> checkForAppUpdate()
        is com.muyuchat.mca.presentation.MainUiIntent.ShowStatusMessage -> showStatus(intent.message)
    }
}

/**
 * "接着上一条未写完的回答继续生成" (Tavern's Continue). Lives in the delegate file so the ViewModel
 * stays under its hard LOC ceiling; the admission transaction itself is
 * [continueConversationResponseFor].
 */
internal fun MainViewModel.continueLastResponse() = continueLastResponseFor(null)

internal fun MainViewModel.continueLastResponseFor(target: ChatMessageIdentity?) =
    continueConversationResponseFor(
        application = getApplication(),
        store = uiStateStore.conversationRegenerationWriter(),
        target = target,
        rejectWhileConversationMutationInProgress = ::rejectWhileConversationMutationInProgress,
        discardPendingAssistantOutput = { discardPendingAssistantOutput() },
        reserveGeneration = ::reserveUiGenerationStart,
        cancelPendingReservation = { chatRuns.cancelPending(it) },
        persistMutation = { sessions, rollback, onCommitted, onCommitFailed ->
            persistConversationMutation(sessions, rollback, onCommitted = onCommitted, onCommitFailed = onCommitFailed)
        },
        startGeneration = { messages, reservation -> startGeneration(messages, reservation) },
    )
