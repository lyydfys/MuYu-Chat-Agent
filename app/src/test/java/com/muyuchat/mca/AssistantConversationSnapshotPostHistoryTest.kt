package com.muyuchat.mca

import org.junit.Assert.assertEquals
import org.junit.Test

class AssistantConversationSnapshotPostHistoryTest {

    @Test
    fun capturedSnapshotCarriesTheCardsPostHistoryInstructions() {
        val assistant = AssistantRecord(
            id = "card",
            name = "角色",
            systemPrompt = "角色卡提示",
            characterCardJson = """
                {"data":{"post_history_instructions":"保持角色，不要跳出设定。"}}
            """.trimIndent()
        )

        val snapshot = AssistantConversationSnapshot.fromAssistant(assistant)

        assertEquals("保持角色，不要跳出设定。", snapshot.postHistoryInstructions)
    }

    @Test
    fun postHistoryInstructionsSurviveSnapshotJsonRoundTrip() {
        val snapshot = AssistantConversationSnapshot(
            assistantId = "card",
            name = "角色",
            systemPrompt = "角色卡提示",
            memoryEnabled = false,
            webSearchEnabled = false,
            fileContextEnabled = true,
            capturedAt = 1L,
            postHistoryInstructions = "保持角色"
        )

        val restored = AssistantConversationSnapshot.fromJsonOrNull(snapshot.toJsonString())

        assertEquals("保持角色", restored?.postHistoryInstructions)
    }
}
