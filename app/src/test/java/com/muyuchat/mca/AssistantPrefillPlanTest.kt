package com.muyuchat.mca

import com.muyuchat.core.engine.ChatMessage
import com.muyuchat.core.engine.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Covers the three ways `assistant_prefill` / `continue_prefill` can resolve. These are the cases a
 * device test cannot see directly: two consecutive assistant turns are silently merged by a chat
 * template, so only an assertion can prove the prefill was not appended.
 */
class AssistantPrefillPlanTest {

    private fun user(text: String) = ChatMessage(Role.USER, text)
    private fun assistant(text: String) = ChatMessage(Role.ASSISTANT, text)

    @Test
    fun `a normal turn keeps the preset prefill as one trailing assistant turn`() {
        val messages = listOf(user("你好"))
        val plan = planAssistantPrefillFor(messages, presetPrefill = "【续写】", continuePrefill = true)

        assertFalse(plan.continuation)
        assertEquals(messages, plan.messages)
        assertEquals("【续写】", plan.trailingPrefill)
    }

    @Test
    fun `a normal turn without a preset prefill appends nothing`() {
        val messages = listOf(user("你好"))
        val plan = planAssistantPrefillFor(messages, presetPrefill = "", continuePrefill = false)

        assertFalse(plan.continuation)
        assertEquals(messages, plan.messages)
        assertEquals("", plan.trailingPrefill)
    }

    @Test
    fun `continuing a non-empty answer never appends a second assistant turn`() {
        val messages = listOf(user("数到 100"), assistant("1, 2, 3"))
        val plan = planAssistantPrefillFor(messages, presetPrefill = "【续写】", continuePrefill = true)

        assertTrue(plan.continuation)
        assertEquals(messages, plan.messages)
        assertEquals("", plan.trailingPrefill)
    }

    @Test
    fun `continuing an empty answer seeds it with the preset prefill when enabled`() {
        val messages = listOf(user("数到 100"), assistant(""))
        val plan = planAssistantPrefillFor(messages, presetPrefill = "【续写】", continuePrefill = true)

        assertTrue(plan.continuation)
        // Compare role/content instead of whole messages: ChatMessage mints a fresh id and
        // timestamp per instance, so object equality can never hold for a rebuilt turn.
        assertEquals(
            listOf(Role.USER to "数到 100", Role.ASSISTANT to "【续写】"),
            plan.messages.map { it.role to it.content }
        )
        assertEquals("", plan.trailingPrefill)
    }

    @Test
    fun `continuing an empty answer leaves it empty when continue_prefill is off`() {
        val messages = listOf(user("数到 100"), assistant(""))
        val plan = planAssistantPrefillFor(messages, presetPrefill = "【续写】", continuePrefill = false)

        assertTrue(plan.continuation)
        assertEquals(messages, plan.messages)
        assertEquals("", plan.trailingPrefill)
    }

    @Test
    fun `an empty request is treated as a normal turn`() {
        val plan = planAssistantPrefillFor(emptyList(), presetPrefill = "【续写】", continuePrefill = true)

        assertFalse(plan.continuation)
        assertTrue(plan.messages.isEmpty())
        assertEquals("【续写】", plan.trailingPrefill)
    }
}
