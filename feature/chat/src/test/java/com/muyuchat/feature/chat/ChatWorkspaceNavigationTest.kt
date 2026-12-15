package com.muyuchat.feature.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatWorkspaceNavigationTest {
    @Test
    fun screenDshActionOpensDshWithoutInvokingOtherAgentModes() {
        val calls = mutableListOf<String>()
        val model = ChatViewModel(ChatUiState(), ChatRouteInputs(), actions(calls, "initial"))

        model.screenActions.shell.onOpenDshWorkspace()
        assertEquals(listOf("initial:dsh"), calls)

        model.screenActions.shell.onOpenAgent()
        model.screenActions.shell.onOpenVideoWorkspace()
        assertEquals(
            listOf("initial:dsh", "initial:tuning", "initial:video"),
            calls,
        )
    }

    @Test
    fun retainedDshActionUsesCurrentCapabilitiesAfterRouteUpdate() {
        val calls = mutableListOf<String>()
        val model = ChatViewModel(ChatUiState(), ChatRouteInputs(), actions(calls, "old"))
        val retainedAction = model.screenActions.shell.onOpenDshWorkspace

        model.update(ChatUiState(), ChatRouteInputs(), actions(calls, "new"))
        retainedAction()
        model.screenActions.shell.onOpenDshWorkspace()

        assertEquals(listOf("new:dsh", "new:dsh"), calls)
    }

    @Test
    fun upscaleExternalPhotoForwardsThroughInitialAndRetainedLambdas() {
        val calls = mutableListOf<String>()
        val model = ChatViewModel(ChatUiState(), ChatRouteInputs(), actions(calls, "initial"))
        val retainedAction = model.screenActions.image.onUpscaleExternalPhoto

        model.screenActions.image.onUpscaleExternalPhoto("content://test/alpha.png", 2)
        model.update(ChatUiState(), ChatRouteInputs(), actions(calls, "updated"))
        retainedAction("content://test/alpha2.png", 4)

        assertEquals(
            listOf(
                "initial:upscaleExternal:content://test/alpha.png:2",
                "updated:upscaleExternal:content://test/alpha2.png:4",
            ),
            calls,
        )
    }

    private fun actions(calls: MutableList<String>, owner: String) = ChatScreenActions(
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
            onReasoningModeChange = {},
            onUploadFile = {},
            releaseGenerationImageGrantsIfCoordinatorIdle = { false },
        ),
        content = ChatContentActions(),
        image = ChatImageActions(
            onImportImageModel = {},
            onUpscaleExternalPhoto = { uri, scale ->
                calls += "$owner:upscaleExternal:$uri:$scale"
            },
        ),
        shell = ChatShellActions(
            onOpenModels = {},
            onOpenRecommendedModels = {},
            onOpenSettings = {},
            onOpenAgent = { calls += "$owner:tuning" },
            onOpenDshWorkspace = { calls += "$owner:dsh" },
            onOpenVideoWorkspace = { calls += "$owner:video" },
            onOpenApi = {},
            onImportChatModel = {},
        ),
    )
}
