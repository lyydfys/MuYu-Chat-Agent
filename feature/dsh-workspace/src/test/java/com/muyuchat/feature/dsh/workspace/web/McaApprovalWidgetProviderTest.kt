package com.muyuchat.feature.dsh.workspace.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The card's decision: ask, or stay idle.
 *
 * What matters here is that the buttons never appear without a question behind them - an 允许 that resolves nothing is worse than no button,
 * because the person taps it and believes they answered something.
 */
class McaApprovalWidgetProviderTest {

    private val idleTitle = "DSH 审批"
    private val idleDetail = "没有待确认的操作"

    @Test
    fun `a pending operation replaces the idle copy`() {
        val (title, detail, pending) =
            McaApprovalWidgetProvider.card("android_tap 的目标是高影响界面（输入：删除）", idleTitle, idleDetail)

        assertTrue(pending)
        assertEquals("DSH 审批", title)
        assertEquals("android_tap 的目标是高影响界面（输入：删除）", detail)
    }

    @Test
    fun `no detail means idle and no buttons`() {
        for (value in listOf(null, "", "   ")) {
            val (title, detail, pending) = McaApprovalWidgetProvider.card(value, idleTitle, idleDetail)
            assertFalse("pending must stay false for <$value>", pending)
            assertEquals(idleTitle, title)
            assertEquals(idleDetail, detail)
        }
    }

    @Test
    fun `surrounding whitespace does not turn an empty detail into a question`() {
        val (_, _, pending) = McaApprovalWidgetProvider.card("\n\t  \n", idleTitle, idleDetail)
        assertFalse(pending)
    }
}
