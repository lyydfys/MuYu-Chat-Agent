package com.muyuchat.feature.dsh.workspace.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The hand-off between "another app shared this" and "the page received it".
 *
 * The property that matters is exactly-once: a share that is read twice retypes the same text into a later conversation, which looks like the app
 * inventing input the person never gave. So the tests pin consumption, and they pin that an empty share is not a share.
 */
class DshShareInboxTest {

    @Before
    fun clear() {
        DshShareInbox.consume()
    }

    @Test
    fun `the share bridge retains failed input and consumes it once after a successful retry`() {
        val calls = mutableListOf<String>()
        val bridge = McaShareInterface { text ->
            calls.add(text)
            when (calls.size) {
                1 -> false
                2 -> error("Input service disconnected")
                else -> true
            }
        }
        assertFalse(bridge.typeIntoComposer())
        DshShareInbox.offer("sample")
        repeat(2) {
            assertFalse(bridge.typeIntoComposer())
            assertEquals("sample", bridge.peek())
        }
        assertTrue(bridge.typeIntoComposer())
        assertFalse(bridge.typeIntoComposer())
        assertEquals(listOf("sample", "sample", "sample"), calls)
        assertFalse(DshShareInbox.hasPending())
    }

    @Test
    fun `a share is delivered exactly once`() {
        DshShareInbox.offer("把这段发到 DSH")
        assertTrue(DshShareInbox.hasPending())
        assertEquals("把这段发到 DSH", DshShareInbox.consume())
        assertNull(DshShareInbox.consume())
        assertFalse(DshShareInbox.hasPending())
    }

    @Test
    fun `blank shares are ignored rather than delivered as empty text`() {
        for (value in listOf(null, "", "   ", "\n\t")) {
            DshShareInbox.offer(value)
            assertFalse("<$value> must not be pending", DshShareInbox.hasPending())
            assertNull(DshShareInbox.consume())
        }
    }

    @Test
    fun `surrounding whitespace is trimmed at the door`() {
        DshShareInbox.offer("   带空格的内容  \n")
        assertEquals("带空格的内容", DshShareInbox.consume())
    }

    @Test
    fun `a second share replaces the first rather than queueing`() {
        DshShareInbox.offer("第一条")
        DshShareInbox.offer("第二条")
        assertEquals("第二条", DshShareInbox.consume())
        assertNull(DshShareInbox.consume())
    }
}
