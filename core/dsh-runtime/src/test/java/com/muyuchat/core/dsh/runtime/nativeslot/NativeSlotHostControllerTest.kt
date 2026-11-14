package com.muyuchat.core.dsh.runtime.nativeslot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the host controller's decisions rather than its drawing.
 *
 * The cases that matter are the awkward ones: a payload that arrives late, one that is malformed after a good one, and a double tap.
 * Each of those is a way a native host either shows the wrong thing or sends a callback nobody asked for.
 */
class NativeSlotHostControllerTest {

    private val good = """{"v":1,"slots":[{"id":"share-card","title":"分享","surface":"conversation.input.dock","order":1}]}"""

    @Test
    fun `before any publication the model is empty and says why`() {
        val model = NativeSlotHostController().model()
        assertTrue(model.items.isEmpty())
        assertEquals("awaiting-publication", model.reason)
    }

    @Test
    fun `a valid payload produces renderable items`() {
        val controller = NativeSlotHostController()
        val model = controller.applyPublished(good)
        assertEquals(1, model.items.size)
        assertEquals("share-card", model.items[0].id)
        assertEquals("分享", model.items[0].title)
        assertTrue(model.items[0].enabled)
        assertNull(model.reason)
        assertTrue(controller.hasSlots)
    }

    @Test
    fun `a malformed payload leaves the previous list in place and reports the reason`() {
        val controller = NativeSlotHostController()
        controller.applyPublished(good)
        val model = controller.applyPublished("not json")
        assertEquals("a broken payload must not clear a good list", 1, model.items.size)
        assertEquals("SHAPE", controller.lastFailureCode())
    }

    @Test
    fun `an explicit empty list does clear the items`() {
        val controller = NativeSlotHostController()
        controller.applyPublished(good)
        val model = controller.applyPublished("""{"v":1,"slots":[]}""")
        assertTrue(model.items.isEmpty())
        assertEquals("awaiting-publication", model.reason)
    }

    @Test
    fun `a slot in flight is disabled so a double tap cannot double-fire`() {
        val controller = NativeSlotHostController()
        controller.applyPublished(good)
        assertTrue(controller.beginActivation("share-card"))
        assertFalse(controller.beginActivation("share-card"))
        assertFalse(controller.model().items[0].enabled)

        controller.endActivation("share-card")
        assertTrue(controller.model().items[0].enabled)
        assertTrue(controller.beginActivation("share-card"))
    }

    @Test
    fun `activation for an unknown slot is refused`() {
        val controller = NativeSlotHostController()
        controller.applyPublished(good)
        assertFalse(controller.beginActivation("nope"))
    }

    @Test
    fun `a callback is only produced for a valid id`() {
        val controller = NativeSlotHostController()
        controller.applyPublished(good)
        assertNotNull(controller.callbackFor("share-card"))
        assertNull(controller.callbackFor("bad id"))
        assertEquals("ID", controller.lastFailureCode())
    }

    @Test
    fun `the callback carries the activation action the web half requires`() {
        val controller = NativeSlotHostController()
        controller.applyPublished(good)
        val json = controller.callbackFor("share-card", """{"turns":3}""")
        assertNotNull(json)
        assertTrue(json!!.contains("\"action\":\"activate\""))
        assertTrue(json.contains("\"turns\":3"))

        val parsed = NativeSlotContract.parseCallback(json)
        assertTrue(parsed is NativeSlotContract.Parsed.Ok)
        assertEquals("share-card", (parsed as NativeSlotContract.Parsed.Ok).value.id)
    }
}
