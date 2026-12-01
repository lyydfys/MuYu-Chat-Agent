package com.muyuchat.mca

import com.muyuchat.core.engine.ChatMessage
import com.muyuchat.core.engine.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WorldBookDepthInjectionTest {

    @Test
    fun emptyInjectionsReturnTheSameList() {
        val messages = conversation()
        assertSame(messages, applyWorldBookDepthInjections(messages, emptyList()))
    }

    @Test
    fun depthIsCountedFromTheNewestMessageAndNeverAfterTheNewestUserTurn() {
        val messages = conversation()
        val injected = applyWorldBookDepthInjections(
            messages,
            listOf(
                WorldBookDepthInjection(
                    entryId = "deep",
                    bookId = "book",
                    content = "深层设定",
                    role = "system",
                    depth = 2
                )
            )
        )

        // conversation: system, u1, a1, u2, a2, u3 -> depth 2 lands before u2.
        assertEquals(
            listOf("system", "u1", "a1", "深层设定", "u2", "a2", "u3"),
            injected.map { it.content }
        )
        assertEquals(Role.USER, injected.last().role)
    }

    @Test
    fun depthZeroIsClampedToBeforeTheNewestUserTurn() {
        val messages = conversation()
        val injected = applyWorldBookDepthInjections(
            messages,
            listOf(
                WorldBookDepthInjection("deep", "book", "深层设定", "user", 0)
            )
        )

        assertEquals("u3", injected.last().content)
        assertEquals("深层设定", injected[injected.lastIndex - 1].content)
        assertEquals(Role.USER, injected[injected.lastIndex - 1].role)
        assertTrue(injected.dropLast(1).any { it.content == "a2" })
    }

    @Test
    fun multipleEntriesAtTheSameDepthKeepTheirOrder() {
        val injected = applyWorldBookDepthInjections(
            conversation(),
            listOf(
                WorldBookDepthInjection("a", "book", "第一条", "system", 1),
                WorldBookDepthInjection("b", "book", "第二条", "system", 1)
            )
        )

        val first = injected.indexOfFirst { it.content == "第一条" }
        val second = injected.indexOfFirst { it.content == "第二条" }
        assertTrue(first in 0 until second)
    }

    private fun conversation(): List<ChatMessage> = listOf(
        ChatMessage(Role.SYSTEM, "system"),
        ChatMessage(Role.USER, "u1"),
        ChatMessage(Role.ASSISTANT, "a1"),
        ChatMessage(Role.USER, "u2"),
        ChatMessage(Role.ASSISTANT, "a2"),
        ChatMessage(Role.USER, "u3")
    )
}
