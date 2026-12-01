package com.muyuchat.mca

import com.muyuchat.core.engine.ChatMessage
import com.muyuchat.core.engine.ChatRequest
import com.muyuchat.core.engine.GenerationParams
import com.muyuchat.core.engine.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MCA always merges every system part into one system message. This is what makes Tavern's
 * `squash_system_messages` equivalent rather than unsupported; the preset import report must not
 * claim the switch is missing.
 */
class ChatRequestSystemSquashTest {

    @Test
    fun allSystemPartsAreSquashedIntoExactlyOneMessage() {
        val request = ChatRequest(
            messages = listOf(
                ChatMessage(role = Role.SYSTEM, content = "第一条系统消息"),
                ChatMessage(role = Role.SYSTEM, content = "第二条系统消息"),
                ChatMessage(role = Role.USER, content = "你好")
            ),
            params = GenerationParams(systemPrompt = "角色卡"),
            runtimeSystemContext = "运行时上下文"
        )

        val effective = request.messagesWithSystemPrompt()

        assertEquals(1, effective.count { it.role == Role.SYSTEM })
        val system = effective.first { it.role == Role.SYSTEM }.content
        assertTrue(system.contains("第一条系统消息"))
        assertTrue(system.contains("第二条系统消息"))
        assertTrue(system.contains("角色卡") || system.contains("运行时上下文"))
        assertEquals("你好", effective.last().content)
    }
}
