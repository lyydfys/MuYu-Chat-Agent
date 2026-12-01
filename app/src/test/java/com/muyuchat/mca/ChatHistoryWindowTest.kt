package com.muyuchat.mca

import com.muyuchat.core.engine.ChatMessage
import com.muyuchat.core.engine.GenerationParams
import com.muyuchat.core.engine.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ChatHistoryWindowTest {

    @Test
    fun zeroOrNegativeLimitKeepsTheWholeConversation() {
        val messages = conversation(12)
        assertSame(messages, applyChatHistoryLimit(messages, 0))
        assertSame(messages, applyChatHistoryLimit(messages, -1))
    }

    @Test
    fun shortConversationIsReturnedUnchanged() {
        val messages = conversation(4)
        assertSame(messages, applyChatHistoryLimit(messages, 8))
    }

    @Test
    fun keepsTheNewestHistoryPlusTheLatestUserTurn() {
        val messages = conversation(10)
        val limited = applyChatHistoryLimit(messages, 3)

        // Newest assistant, newest user and two older messages fit in the window.
        assertEquals(
            listOf(messages[6].id, messages[7].id, messages[8].id, messages[9].id),
            limited.map { it.id }
        )
    }

    @Test
    fun extendsBackToTheUserMessageBeforeAnOrphanAssistantReply() {
        val messages = conversation(6)
        // limit 1 keeps only the newest assistant; the extension must add the user turn before it.
        val limited = applyChatHistoryLimit(messages, 1)
        assertEquals(
            listOf(messages[4].id, messages[5].id),
            limited.map { it.id }
        )
        assertEquals(Role.USER, limited.first().role)
    }

    @Test
    fun pinnedAndDurableMemoryMessagesAreNeverDropped() {
        val messages = listOf(
            message("system", Role.SYSTEM, "系统提示"),
            message("pinned", Role.ASSISTANT, "置顶回答", pinned = true),
            message("memory", Role.USER, "【长期记忆】角色怕水"),
            message("u1", Role.USER, "第一问"),
            message("a1", Role.ASSISTANT, "第一答"),
            message("u2", Role.USER, "第二问"),
            message("a2", Role.ASSISTANT, "第二答"),
            message("u3", Role.USER, "最新一问")
        )

        val limited = applyChatHistoryLimit(messages, 1)
        val ids = limited.map { it.id }.toSet()

        assertEquals(listOf("system", "pinned", "memory", "a2", "u3"), limited.map { it.id })
        assertEquals(5, limited.size)
        // Ordering is preserved.
        assertEquals(ids.size, limited.size)
    }

    @Test
    fun historyLimitRoundTripsThroughGenerationParamsJson() {
        val params = GenerationParams(historyLimit = 16)

        val parsed = GenerationParams.fromJson(params.toJson())

        assertEquals(16, parsed.historyLimit)
        assertEquals(0, GenerationParams.fromJson(GenerationParams().toJson()).historyLimit)
        assertEquals(
            512,
            GenerationParams.fromJson("""{"history_limit":9999}""").historyLimit
        )
        assertEquals(
            0,
            GenerationParams.fromJson("""{"history_limit":-3}""").historyLimit
        )
    }

    private fun conversation(count: Int): List<ChatMessage> = List(count) { index ->
        message(
            id = "m$index",
            role = if (index % 2 == 0) Role.USER else Role.ASSISTANT,
            content = "消息 $index"
        )
    }

    private fun message(
        id: String,
        role: Role,
        content: String,
        pinned: Boolean = false
    ): ChatMessage = ChatMessage(
        id = id,
        role = role,
        content = content,
        pinned = pinned
    )
}
