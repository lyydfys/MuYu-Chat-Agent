package com.muyuchat.mca.agent.kernel

import com.muyuchat.core.dsh.a11y.policy.A11yLimits
import com.muyuchat.core.dsh.a11y.policy.A11yNode
import com.muyuchat.core.dsh.a11y.policy.A11yNodeRef
import com.muyuchat.core.dsh.a11y.policy.A11yRect
import com.muyuchat.mca.agent.tools.AgentScreenPageTracker
import com.muyuchat.mca.agent.tools.ScreenActionCondition
import com.muyuchat.mca.agent.tools.ScreenMatchKind
import com.muyuchat.mca.agent.tools.ScreenMatchRoute
import com.muyuchat.mca.agent.tools.ScreenPageSnapshot
import com.muyuchat.mca.agent.tools.ScreenTarget
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Roundtrip, tri-state, X09, fuzz, and reusable-pair tests for the MCAK v2 G01 wire extension
 * mirroring `native/agent-kernel/crates/wire/src/binary.rs`.
 */
class AgentKernelG01WireParityTest {

    @Test
    fun `G01 GUI_CANDIDATES roundtrips all 12 additive A11yNode fields and ScreenTarget fields`() {
        val nodes = listOf(
            A11yNode(
                index = 10,
                depth = 2,
                text = "音量",
                desc = "媒体音量",
                cls = "android.widget.SeekBar",
                rect = A11yRect(12, 24, 200, 64),
                clickable = true,
                input = false,
                checked = true,
                selected = false,
                scrollable = false,
                password = false,
                redacted = false,
                ref = A11yNodeRef(99L, 10),
                resourceId = "com.android.settings:id/volume_slider",
                parentIndex = 3,
                displayId = 2,
                visible = null,
                enabled = false,
                checkable = true,
                stateDescription = "75%",
                role = "slider",
                actions = listOf("click", "set_progress"),
                rangeMin = 0.0f,
                rangeMax = 100.0f,
                rangeCurrent = 75.5f
            ),
            A11yNode(
                index = 11,
                depth = 1,
                text = "搜索",
                desc = "",
                cls = "android.widget.EditText",
                rect = A11yRect(0, 100, 300, 48),
                clickable = false,
                input = true,
                checked = false,
                selected = true,
                scrollable = true,
                password = false,
                redacted = false,
                ref = A11yNodeRef(99L, 11),
                resourceId = null,
                parentIndex = -1,
                displayId = 0,
                visible = true,
                enabled = null,
                checkable = false,
                stateDescription = null,
                role = null,
                actions = emptyList(),
                rangeMin = null,
                rangeMax = null,
                rangeCurrent = null
            )
        )
        val target = ScreenTarget(
            byText = listOf("音量"),
            byId = listOf("com.android.settings:id/volume_slider"),
            byDescription = listOf("媒体音量"),
            byLegacyClass = listOf("android.widget.SeekBar"),
            targetRole = "slider",
            preferredDisplayId = 2,
            preferredRowLabel = "声音"
        )

        val encoded = AgentKernelBinaryCodec.encodeGuiCandidatesRequestG01(
            generation = 99L,
            maxCandidates = 5,
            target = target,
            nodes = nodes,
            collapseNestedDuplicates = true
        )
        assertNotNull(encoded)
        val decoded = AgentKernelBinaryCodec.decodeGuiCandidatesRequest(encoded!!)
        assertNotNull(decoded)
        assertTrue(decoded!!.isG01Extended)
        assertTrue(decoded.collapseNestedDuplicates)
        assertEquals(99L, decoded.generation)
        assertEquals(5, decoded.maxCandidates)
        assertEquals(target, decoded.target)
        assertEquals(2, decoded.nodes.size)

        val n0 = decoded.nodes[0]
        assertEquals("com.android.settings:id/volume_slider", n0.resourceId)
        assertEquals(3, n0.parentIndex)
        assertEquals(2, n0.displayId)
        assertNull("unknown visible must stay null", n0.visible)
        assertEquals(false, n0.enabled)
        assertEquals(true, n0.checkable)
        assertEquals("75%", n0.stateDescription)
        assertEquals("slider", n0.role)
        assertEquals(listOf("click", "set_progress"), n0.actions)
        assertEquals(0.0f, n0.rangeMin!!, 0.0f)
        assertEquals(100.0f, n0.rangeMax!!, 0.0f)
        assertEquals(75.5f, n0.rangeCurrent!!, 0.0f)

        // X09: absent resourceId stays null, NEVER mapped from cls.
        val n1 = decoded.nodes[1]
        assertNull(n1.resourceId)
        assertEquals("android.widget.EditText", n1.cls)
        assertEquals(-1, n1.parentIndex)
        assertEquals(0, n1.displayId)
        assertEquals(true, n1.visible)
        assertNull("unknown enabled must stay null", n1.enabled)
        assertEquals(false, n1.checkable)
        assertNull(n1.stateDescription)
        assertNull(n1.role)
        assertTrue(n1.actions.isEmpty())
        assertNull(n1.rangeMin)
        assertNull(n1.rangeMax)
        assertNull(n1.rangeCurrent)
    }

    @Test
    fun `sensitive nodes scrub text desc and stateDescription in G01 payload`() {
        val secretNode = A11yNode(
            index = 0,
            depth = 1,
            text = "TOP_SECRET_PW",
            desc = "SECRET_HINT",
            cls = "android.widget.EditText",
            rect = A11yRect(0, 0, 200, 48),
            clickable = true,
            input = true,
            checked = false,
            selected = false,
            scrollable = false,
            password = true,
            redacted = false,
            ref = A11yNodeRef(1L, 0),
            resourceId = "com.app:id/password_field",
            stateDescription = "SECRET_STATE_LEN_12"
        )
        val encoded = AgentKernelBinaryCodec.encodeGuiCandidatesRequest(
            generation = 1L,
            maxCandidates = 5,
            target = ScreenTarget(byText = listOf("login")),
            nodes = listOf(secretNode)
        )!!
        val raw = String(encoded, Charsets.UTF_8)
        assertFalse(raw.contains("TOP_SECRET_PW"))
        assertFalse(raw.contains("SECRET_HINT"))
        assertFalse(raw.contains("SECRET_STATE_LEN_12"))
        assertTrue(raw.contains("com.app:id/password_field"))

        val decoded = AgentKernelBinaryCodec.decodeGuiCandidatesRequest(encoded)!!
        assertEquals("", decoded.nodes[0].text)
        assertEquals("", decoded.nodes[0].desc)
        assertNull(decoded.nodes[0].stateDescription)
        assertEquals("com.app:id/password_field", decoded.nodes[0].resourceId)
    }

    @Test
    fun `legacy 52-byte v2 request decodes with unknown tristates and null resourceId`() {
        val node = A11yNode(
            index = 3,
            depth = 2,
            text = "确定",
            desc = "",
            cls = "android.widget.Button",
            rect = A11yRect(10, 20, 120, 48),
            clickable = true,
            input = false,
            checked = false,
            selected = false,
            scrollable = false,
            password = false,
            redacted = false,
            ref = A11yNodeRef(4L, 3),
            resourceId = "com.app:id/ok",
            visible = false,
            enabled = false
        )
        val legacyBytes = AgentKernelBinaryCodec.encodeGuiCandidatesRequestLegacyV2(
            generation = 4L,
            maxCandidates = 5,
            target = ScreenTarget(byText = listOf("确定")),
            nodes = listOf(node)
        )!!
        val decoded = AgentKernelBinaryCodec.decodeGuiCandidatesRequest(legacyBytes)!!
        assertFalse(decoded.isG01Extended)
        assertNull(decoded.nodes[0].resourceId)
        assertNull(decoded.nodes[0].visible)
        assertNull(decoded.nodes[0].enabled)
        assertNull(decoded.nodes[0].checkable)
    }

    @Test
    fun `response decoder accepts LEGACY_CLASS route and SENSITIVE_FILTERED flag`() {
        val needle = "android.widget.Button".toByteArray(Charsets.UTF_8)
        val buf = ByteBuffer.allocate(28 + 24 + needle.size).order(ByteOrder.LITTLE_ENDIAN)
        buf.putLong(12L)
        buf.putInt(1 shl 4) // GUI_CAND_FLAG_SENSITIVE_FILTERED
        buf.putInt(1)
        buf.putInt(1)
        buf.putInt(1)
        buf.putInt(needle.size)
        buf.putInt(5)
        buf.putInt(0)
        buf.put(ScreenMatchKind.EXACT.ordinal.toByte())
        buf.put(ScreenMatchRoute.LEGACY_CLASS.ordinal.toByte()) // 3
        buf.put(0); buf.put(0)
        buf.putInt(0); buf.putInt(needle.size)
        buf.putInt(0)
        buf.put(needle)

        val resp = AgentKernelBinaryCodec.decodeGuiCandidatesResponse(buf.array())
        assertNotNull(resp)
        assertTrue(resp!!.sensitiveFiltered)
        assertEquals(ScreenMatchRoute.LEGACY_CLASS, resp.candidates[0].route)
    }

    @Test
    fun `decoder rejects corrupt tristate reserved bits version truncation and action overflows`() {
        val node = A11yNode(
            index = 0, depth = 1, text = "ok", desc = "", cls = "T",
            rect = A11yRect(0, 0, 100, 40),
            clickable = true, input = false, checked = false, selected = false,
            scrollable = false, password = false, redacted = false,
            ref = A11yNodeRef(1L, 0),
            actions = listOf("click")
        )
        val valid = AgentKernelBinaryCodec.encodeGuiCandidatesRequest(
            generation = 7L,
            maxCandidates = 5,
            target = ScreenTarget(byText = listOf("ok")),
            nodes = listOf(node)
        )!!
        assertNotNull(AgentKernelBinaryCodec.decodeGuiCandidatesRequest(valid))

        for (len in 0 until valid.size) {
            assertNull("truncated at $len", AgentKernelBinaryCodec.decodeGuiCandidatesRequest(valid.copyOf(len)))
        }

        val badVer = valid.copyOf()
        ByteBuffer.wrap(badVer).order(ByteOrder.LITTLE_ENDIAN).putShort(24, 2)
        assertNull(AgentKernelBinaryCodec.decodeGuiCandidatesRequest(badVer))

        val badExtFlag = valid.copyOf()
        ByteBuffer.wrap(badExtFlag).order(ByteOrder.LITTLE_ENDIAN).putShort(26, 0x0010)
        assertNull(AgentKernelBinaryCodec.decodeGuiCandidatesRequest(badExtFlag))

        val badReserved = valid.copyOf()
        ByteBuffer.wrap(badReserved).order(ByteOrder.LITTLE_ENDIAN).putShort(30, 1)
        assertNull(AgentKernelBinaryCodec.decodeGuiCandidatesRequest(badReserved))

        val nodeOff = 56 + 8
        val badTri = valid.copyOf()
        ByteBuffer.wrap(badTri).order(ByteOrder.LITTLE_ENDIAN).putInt(nodeOff + 68, 3)
        assertNull(AgentKernelBinaryCodec.decodeGuiCandidatesRequest(badTri))

        val badG01Res = valid.copyOf()
        ByteBuffer.wrap(badG01Res).order(ByteOrder.LITTLE_ENDIAN).putInt(nodeOff + 68, 1 shl 12)
        assertNull(AgentKernelBinaryCodec.decodeGuiCandidatesRequest(badG01Res))

        val badActRange = valid.copyOf()
        ByteBuffer.wrap(badActRange).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(nodeOff + 88, -1) // u32::MAX
            putInt(nodeOff + 92, 2)
        }
        assertNull(AgentKernelBinaryCodec.decodeGuiCandidatesRequest(badActRange))
    }

    @Test
    fun `EncodedPagePair and EncodedPageSnapshot match direct encoders byte-for-byte and cache signatures`() {
        val before = ScreenPageSnapshot(
            displayId = 0,
            sessionKey = "s1",
            packageName = "com.a",
            generation = 1L,
            nodes = List(4) { i ->
                A11yNode(
                    index = i, depth = 1, text = "row $i", desc = "desc $i",
                    cls = "android.widget.TextView", rect = A11yRect(0, i * 40, 200, 40),
                    clickable = true, input = false, checked = false, selected = false,
                    scrollable = false, password = i == 3, redacted = false,
                    ref = A11yNodeRef(1L, i % A11yLimits.MAX_NODES)
                )
            }
        )
        val after = ScreenPageSnapshot(
            displayId = 0,
            sessionKey = "s1",
            packageName = "com.b",
            generation = 2L,
            nodes = List(3) { i ->
                A11yNode(
                    index = i, depth = 1, text = if (i == 2) "已保存" else "row $i",
                    desc = "after $i", cls = "android.widget.Button",
                    rect = A11yRect(0, i * 48, 220, 48),
                    clickable = true, input = false, checked = i == 2, selected = false,
                    scrollable = false, password = false, redacted = false,
                    ref = A11yNodeRef(2L, i % A11yLimits.MAX_NODES)
                )
            }
        )

        val sharedDirect = AgentKernelBinaryCodec.encodePagePair(before, after)!!
        assertArrayEquals(
            AgentKernelBinaryCodec.encodePageDiffRequest(before, after, false),
            sharedDirect.encodePageDiffRequest(false)
        )
        val cond = ScreenActionCondition.TextPresent("已保存")
        assertArrayEquals(
            AgentKernelBinaryCodec.encodeActionVerifyRequest(before, after, cond, true),
            sharedDirect.encodeActionVerifyRequest(cond, true)
        )

        val encBefore = AgentKernelBinaryCodec.encodePageSnapshot(before)!!
        val encAfter = AgentKernelBinaryCodec.encodePageSnapshot(after)!!
        val sharedMerged = AgentKernelBinaryCodec.encodePagePair(encBefore, encAfter)!!

        // Merged snapshots share the exact same decoded header, node count, flags, and pool strings.
        val directDiff = sharedDirect.encodePageDiffRequest(false)!!
        val mergedDiff = sharedMerged.encodePageDiffRequest(false)!!
        assertEquals(directDiff.size, mergedDiff.size)
        assertPagePairPayloadMatches(directDiff, mergedDiff, before, after, withCondition = false)

        val directVer = sharedDirect.encodeActionVerifyRequest(cond, true)!!
        val mergedVer = sharedMerged.encodeActionVerifyRequest(cond, true)!!
        assertEquals(directVer.size, mergedVer.size)
        assertPagePairPayloadMatches(directVer, mergedVer, before, after, withCondition = true)

        // Cached signature matches AgentScreenPageTracker.pageSignature identically.
        assertEquals(
            AgentScreenPageTracker.pageSignature(before, false),
            sharedMerged.beforeSignature(false)
        )
        assertEquals(
            AgentScreenPageTracker.pageSignature(after, true),
            sharedMerged.afterSignature(true)
        )
    }

    private fun assertPagePairPayloadMatches(
        a: ByteArray,
        b: ByteArray,
        before: ScreenPageSnapshot,
        after: ScreenPageSnapshot,
        withCondition: Boolean
    ) {
        fun readPool(bytes: ByteArray, poolStart: Int, poolLen: Int, off: Int, len: Int): String {
            if (len == 0) return ""
            return String(bytes, poolStart + off, len, Charsets.UTF_8)
        }
        fun verifyOne(bytes: ByteArray) {
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val _flags = buf.int
            assertEquals(before.displayId, buf.int)
            assertEquals(after.displayId, buf.int)
            val bsO = buf.int; val bsL = buf.int
            val asO = buf.int; val asL = buf.int
            val bpO = buf.int; val bpL = buf.int
            val apO = buf.int; val apL = buf.int
            val bCount = buf.int
            val aCount = buf.int
            val poolLen = buf.int
            val fixed = if (withCondition) 72 else 56
            val condOff: Int
            val condLen: Int
            if (withCondition) {
                assertEquals(1, buf.get().toInt())
                buf.get(); buf.short
                condOff = buf.int; condLen = buf.int
                buf.int
            } else {
                condOff = 0; condLen = 0
            }
            val poolStart = fixed + (bCount + aCount) * 52
            assertEquals(bytes.size, poolStart + poolLen)
            assertEquals(before.sessionKey, readPool(bytes, poolStart, poolLen, bsO, bsL))
            assertEquals(after.sessionKey, readPool(bytes, poolStart, poolLen, asO, asL))
            assertEquals(before.packageName, readPool(bytes, poolStart, poolLen, bpO, bpL))
            assertEquals(after.packageName, readPool(bytes, poolStart, poolLen, apO, apL))
            if (withCondition) {
                assertEquals("已保存", readPool(bytes, poolStart, poolLen, condOff, condLen))
            }
            assertEquals(before.nodes.size, bCount)
            assertEquals(after.nodes.size, aCount)
            for (expected in before.nodes + after.nodes) {
                assertEquals(expected.index, buf.int)
                assertEquals(expected.depth, buf.int)
                buf.int // flags
                assertEquals(expected.rect.x, buf.int)
                assertEquals(expected.rect.y, buf.int)
                assertEquals(expected.rect.w, buf.int)
                assertEquals(expected.rect.h, buf.int)
                assertEquals(expected.cls, readPool(bytes, poolStart, poolLen, buf.int, buf.int))
                val text = readPool(bytes, poolStart, poolLen, buf.int, buf.int)
                val desc = readPool(bytes, poolStart, poolLen, buf.int, buf.int)
                if (expected.password || expected.redacted) {
                    assertEquals("", text)
                    assertEquals("", desc)
                } else {
                    assertEquals(expected.text, text)
                    assertEquals(expected.desc, desc)
                }
            }
        }
        verifyOne(a)
        verifyOne(b)
    }
}
