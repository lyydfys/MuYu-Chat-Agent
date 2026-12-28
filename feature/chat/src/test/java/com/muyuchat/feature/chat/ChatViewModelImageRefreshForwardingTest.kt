package com.muyuchat.feature.chat

import com.muyuchat.core.engine.ReasoningMode
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatViewModelImageRefreshForwardingTest {
    private fun minimalActions(onRefresh: () -> Unit): ChatScreenActions = ChatScreenActions(
        conversation = ChatConversationActions(
            onClearHistory = {},
            onDeleteConversation = {},
            onDeleteMessage = {},
            onExportConversation = {},
            onRenameConversation = { _, _ -> },
            onSelectConversation = {},
            onTogglePinConversation = {},
            onCreateConversationForAssistant = {},
            onRegenerate = {},
        ),
        generation = ChatGenerationActions(
            onInputChange = {},
            onSend = {},
            onSendImagePrompt = {},
            onStop = {},
            onReasoningModeChange = { _: ReasoningMode -> },
            onUploadFile = {},
            releaseGenerationImageGrantsIfCoordinatorIdle = { false },
        ),
        content = ChatContentActions(),
        image = ChatImageActions(
            onImportImageModel = {},
            onRefreshLocalImageCapabilities = onRefresh,
        ),
        shell = ChatShellActions(
            onOpenModels = {},
            onOpenRecommendedModels = {},
            onOpenSettings = {},
            onOpenAgent = {},
            onOpenApi = {},
            onImportChatModel = {},
        ),
    )

    @Test
    fun `screenActions forwards onRefreshLocalImageCapabilities to latest host callback`() {
        var firstCalls = 0
        var secondCalls = 0
        val state = ChatUiState()
        val inputs = ChatRouteInputs()
        val viewModel = ChatViewModel(
            state = state,
            inputs = inputs,
            capabilities = minimalActions { firstCalls += 1 },
        )

        viewModel.screenActions.image.onRefreshLocalImageCapabilities()
        assertEquals(1, firstCalls)
        assertEquals(0, secondCalls)

        viewModel.update(
            state = state,
            inputs = inputs,
            capabilities = minimalActions { secondCalls += 1 },
        )
        viewModel.screenActions.image.onRefreshLocalImageCapabilities()
        assertEquals(1, firstCalls)
        assertEquals(1, secondCalls)
    }
}
