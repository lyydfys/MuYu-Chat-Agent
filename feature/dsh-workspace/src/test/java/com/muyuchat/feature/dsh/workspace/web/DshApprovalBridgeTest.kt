package com.muyuchat.feature.dsh.workspace.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the hand-off between the page and the notification.
 *
 * The interesting cases are the refusals: a payload without a detail line would produce a notification that says nothing, and an unknown
 * decision must never be turned into a click. Both fail closed here rather than in the shade.
 */
class DshApprovalBridgeTest {

    @Test
    fun `a well formed payload yields the title and detail`() {
        val parsed = DshApprovalBridge.parsePending("""{"title":"需要确认","detail":"android_tap 的目标是高影响界面"}""")
        assertEquals("需要确认" to "android_tap 的目标是高影响界面", parsed)
    }

    @Test
    fun `a missing title falls back to a fixed label`() {
        val parsed = DshApprovalBridge.parsePending("""{"detail":"需要确认的操作"}""")
        assertEquals("需要确认" to "需要确认的操作", parsed)
    }

    @Test
    fun `an absent or empty payload shows nothing`() {
        assertNull(DshApprovalBridge.parsePending(null))
        assertNull(DshApprovalBridge.parsePending(""))
        assertNull(DshApprovalBridge.parsePending("null"))
        assertNull(DshApprovalBridge.parsePending("not json"))
    }

    @Test
    fun `a payload without a detail shows nothing rather than an empty card`() {
        assertNull(DshApprovalBridge.parsePending("""{"title":"需要确认"}"""))
        assertNull(DshApprovalBridge.parsePending("""{"title":"需要确认","detail":"   "}"""))
    }

    @Test
    fun `long text is bounded so the card stays readable`() {
        val parsed = DshApprovalBridge.parsePending(
            """{"title":"${"标".repeat(120)}","detail":"${"细".repeat(400)}"}"""
        )
        assertTrue(parsed != null)
        assertEquals(60, parsed!!.first.length)
        assertEquals(160, parsed.second.length)
    }
}
