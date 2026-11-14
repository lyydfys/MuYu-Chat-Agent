package com.muyuchat.core.dsh.runtime.nativeslot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the Android half of the native-slot contract.
 *
 * The web side has its own suite and a parity test; this one covers the same rules from this side, because the two halves are the only
 * thing keeping the feature coherent and neither can import the other.
 */
class NativeSlotContractTest {

    private fun slots(vararg entries: Pair<String, Pair<String, Int>>): String {
        val array = entries.joinToString(",") { (id, rest) ->
            val (title, order) = rest
            """{"id":"$id","title":"$title","surface":"conversation.input.dock","order":$order}"""
        }
        return """{"v":1,"slots":[$array]}"""
    }

    @Test
    fun `a published list parses into ordered slots`() {
        val parsed = NativeSlotContract.parseSlots(
            slots("beta" to ("B" to 20), "alpha" to ("A" to 10))
        )
        assertTrue(parsed is NativeSlotContract.Parsed.Ok)
        val values = (parsed as NativeSlotContract.Parsed.Ok).value
        assertEquals(listOf("alpha", "beta"), values.map { it.id })
    }

    @Test
    fun `ids unsafe in a view tag or JSON are refused`() {
        for (id in listOf("Share", "share card", "share_card", "1share", "", "分享")) {
            val parsed = NativeSlotContract.normaliseSlot(id, "T", "s", 0)
            assertTrue("should refuse " + id, parsed is NativeSlotContract.Parsed.Rejected)
        }
    }

    @Test
    fun `a missing title or surface is refused rather than defaulted`() {
        assertTrue(NativeSlotContract.normaliseSlot("ok-id", "  ", "s", 0) is NativeSlotContract.Parsed.Rejected)
        assertTrue(NativeSlotContract.normaliseSlot("ok-id", "T", "", 0) is NativeSlotContract.Parsed.Rejected)
    }

    @Test
    fun `duplicates are refused instead of letting one renderer win`() {
        val parsed = NativeSlotContract.parseSlots(slots("same" to ("A" to 1), "same" to ("B" to 2)))
        assertTrue(parsed is NativeSlotContract.Parsed.Rejected)
        assertEquals("DUPLICATE", (parsed as NativeSlotContract.Parsed.Rejected).failure.code)
    }

    @Test
    fun `a version mismatch or junk payload is refused`() {
        assertTrue(
            NativeSlotContract.parseSlots("""{"v":999,"slots":[]}""") is NativeSlotContract.Parsed.Rejected
        )
        assertTrue(NativeSlotContract.parseSlots("not json") is NativeSlotContract.Parsed.Rejected)
        assertTrue(NativeSlotContract.parseSlots(null) is NativeSlotContract.Parsed.Rejected)
    }

    @Test
    fun `serialisation is canonical and round trips`() {
        val parsed = NativeSlotContract.parseSlots(slots("a" to ("A" to 2), "b" to ("B" to 1)))
        val values = (parsed as NativeSlotContract.Parsed.Ok).value
        val serialised = NativeSlotContract.serialiseSlots(values)
        val again = (NativeSlotContract.parseSlots(serialised) as NativeSlotContract.Parsed.Ok).value
        assertEquals(values, again)
        assertEquals(serialised, NativeSlotContract.serialiseSlots(again))
    }

    @Test
    fun `only an activation callback can be built`() {
        val built = NativeSlotContract.buildCallback("share-card", """{"turns":2}""")
        assertTrue(built is NativeSlotContract.Parsed.Ok)
        val text = (built as NativeSlotContract.Parsed.Ok).value
        assertTrue(text.contains("\"action\":\"activate\""))

        assertTrue(
            NativeSlotContract.buildCallback("bad id") is NativeSlotContract.Parsed.Rejected
        )
        assertTrue(
            NativeSlotContract.buildCallback("ok-id", "not json") is NativeSlotContract.Parsed.Rejected
        )
    }

    @Test
    fun `a callback from the native side is validated with the same rules`() {
        val parsed = NativeSlotContract.parseCallback("""{"v":1,"id":"share-card","action":"activate","payload":{"turns":2}}""")
        assertTrue(parsed is NativeSlotContract.Parsed.Ok)
        assertEquals("share-card", (parsed as NativeSlotContract.Parsed.Ok).value.id)

        assertTrue(
            NativeSlotContract.parseCallback("""{"v":1,"id":"share-card","action":"open"}""")
                is NativeSlotContract.Parsed.Rejected
        )
        assertTrue(
            NativeSlotContract.parseCallback("""{"v":1,"id":"share-card","action":"activate","payload":"text"}""")
                is NativeSlotContract.Parsed.Rejected
        )
    }
}
