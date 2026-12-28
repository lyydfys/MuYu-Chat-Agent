package com.muyuchat.mca.agent.kernel

import com.muyuchat.core.dsh.a11y.policy.A11yNode
import com.muyuchat.mca.agent.routing.AgentRouteInput
import com.muyuchat.mca.agent.routing.RouteTier
import com.muyuchat.mca.agent.tools.ActionVerificationStatus
import com.muyuchat.mca.agent.tools.AgentScreenPageTracker
import com.muyuchat.mca.agent.tools.ScreenActionCondition
import com.muyuchat.mca.agent.tools.ScreenMatchKind
import com.muyuchat.mca.agent.tools.ScreenMatchRoute
import com.muyuchat.mca.agent.tools.ScreenPageSnapshot
import com.muyuchat.mca.agent.tools.ScreenTarget
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Compact little-endian binary codec for MCAK v2 payloads (including the versioned G01 extension
 * header for `GUI_CANDIDATES` carrying all 12 additive `A11yNode` fields losslessly).
 *
 * Wire layout mirrors `native/agent-kernel/crates/wire/src/binary.rs` byte-for-byte.
 * Every string is stored once inside a trailing UTF-8 string pool referenced by checked
 * `(offset: u32, len: u32)` descriptors. Sensitive (`password` or `redacted`) GUI node text,
 * description, and `stateDescription` are scrubbed before crossing JNI.
 */
internal object AgentKernelBinaryCodec {

    private const val FLAG_CLICKABLE = 1 shl 0
    private const val FLAG_INPUT = 1 shl 1
    private const val FLAG_CHECKED = 1 shl 2
    private const val FLAG_SELECTED = 1 shl 3
    private const val FLAG_SCROLLABLE = 1 shl 4
    private const val FLAG_PASSWORD = 1 shl 5
    private const val FLAG_REDACTED = 1 shl 6

    private const val GUI_NODE_BYTES = 52
    private const val GUI_NODE_G01_BYTES = 108
    private const val GUI_CAND_BYTES = 24
    private const val GUI_CAND_REQ_FIXED_BYTES = 24
    private const val GUI_CAND_REQ_EXT_G01_MASK = 0x8000
    private const val GUI_CAND_REQ_EXT_G01_HEADER_BYTES = 32
    private const val GUI_CAND_REQ_G01_FIXED_BYTES = GUI_CAND_REQ_FIXED_BYTES + GUI_CAND_REQ_EXT_G01_HEADER_BYTES
    private const val GUI_CAND_REQ_G01_EXT_VERSION = 1
    private const val MAX_GUI_ACTION_REFS = 131_072

    private const val GUI_EXT_FLAG_HAS_PREFERRED_DISPLAY_ID = 1 shl 0
    private const val GUI_EXT_FLAG_HAS_TARGET_ROLE = 1 shl 1
    private const val GUI_EXT_FLAG_HAS_PREFERRED_ROW_LABEL = 1 shl 2
    private const val GUI_EXT_FLAG_COLLAPSE_NESTED_DUPLICATES = 1 shl 3
    private const val GUI_EXT_FLAGS_KNOWN_MASK = 0x000F

    private const val TRISTATE_UNKNOWN = 0
    private const val TRISTATE_FALSE = 1
    private const val TRISTATE_TRUE = 2

    private const val G01_VISIBLE_SHIFT = 0
    private const val G01_ENABLED_SHIFT = 2
    private const val G01_CHECKABLE_SHIFT = 4
    private const val G01_FLAG_HAS_RESOURCE_ID = 1 shl 6
    private const val G01_FLAG_HAS_STATE_DESCRIPTION = 1 shl 7
    private const val G01_FLAG_HAS_ROLE = 1 shl 8
    private const val G01_FLAG_HAS_RANGE_MIN = 1 shl 9
    private const val G01_FLAG_HAS_RANGE_MAX = 1 shl 10
    private const val G01_FLAG_HAS_RANGE_CURRENT = 1 shl 11
    private const val G01_RESERVED_MASK = 0x0FFF.inv()

    private const val GUI_CAND_FLAG_UNIQUE = 1 shl 0
    private const val GUI_CAND_FLAG_AMBIGUOUS = 1 shl 1
    private const val GUI_CAND_FLAG_INCOMPLETE = 1 shl 2
    private const val GUI_CAND_FLAG_TRUNCATED = 1 shl 3
    private const val GUI_CAND_FLAG_SENSITIVE_FILTERED = 1 shl 4

    private const val CTX_SEG_BYTES = 68
    private const val PREV_SEG_BYTES = 16
    private const val CTX_SEG_PLAN_BYTES = 24
    private const val CTX_DUP_BYTES = 12
    private const val RETR_CAND_BYTES = 40
    private const val RETR_HIT_BYTES = 24
    private const val STR_REF_BYTES = 8

    private fun encodeTristate(value: Boolean?): Int = when (value) {
        null -> TRISTATE_UNKNOWN
        false -> TRISTATE_FALSE
        true -> TRISTATE_TRUE
    }

    private fun decodeTristate(bits: Int): Pair<Boolean, Boolean?> = when (bits and 0b11) {
        TRISTATE_UNKNOWN -> true to null
        TRISTATE_FALSE -> true to false
        TRISTATE_TRUE -> true to true
        else -> false to null
    }

    // --- Shared UTF-8 string pool builder/reader ---

    private class StringPoolBuilder(initialCap: Int = 256) {
        private var bytes = ByteArray(initialCap.coerceAtLeast(64))
        var size: Int = 0
            private set

        /** Appends UTF-8 bytes and returns packed `(offset << 32) | len`. */
        fun add(value: String?): Long {
            if (value.isNullOrEmpty()) return pack(0, 0)
            val encoded = value.toByteArray(Charsets.UTF_8)
            val off = size
            if (encoded.size > AgentKernelFrameCodec.MAX_PAYLOAD_BYTES - off) {
                throw IllegalArgumentException("string pool exceeds max payload bytes")
            }
            val needed = off + encoded.size
            if (needed > bytes.size) {
                var nextCap = bytes.size * 2
                while (nextCap < needed && nextCap > 0) nextCap *= 2
                if (nextCap < needed) nextCap = needed
                bytes = bytes.copyOf(nextCap)
            }
            System.arraycopy(encoded, 0, bytes, off, encoded.size)
            size = needed
            return pack(off, encoded.size)
        }

        fun writeTo(buf: ByteBuffer) {
            if (size > 0) buf.put(bytes, 0, size)
        }

        fun toByteArray(): ByteArray = bytes.copyOf(size)

        companion object {
            fun pack(off: Int, len: Int): Long = (off.toLong() shl 32) or (len.toLong() and 0xFFFF_FFFFL)
            fun offOf(packed: Long): Int = (packed ushr 32).toInt()
            fun lenOf(packed: Long): Int = packed.toInt()
        }
    }

    private fun readPoolString(
        buf: ByteBuffer,
        poolStart: Int,
        poolLen: Int,
        offU32: Long,
        lenU32: Long
    ): String? {
        if (offU32 < 0L || lenU32 < 0L) return null
        if (lenU32 == 0L) return ""
        val end = offU32 + lenU32
        if (end > poolLen.toLong()) return null
        val start = poolStart + offU32.toInt()
        val len = lenU32.toInt()
        val slice = buf.duplicate()
        slice.position(start)
        slice.limit(start + len)
        return try {
            Charsets.UTF_8.newDecoder().decode(slice).toString()
        } catch (_: CharacterCodingException) {
            null
        }
    }

    private fun u32(buf: ByteBuffer): Long = buf.int.toLong() and 0xFFFF_FFFFL
    private fun u16(buf: ByteBuffer): Int = buf.short.toInt() and 0xFFFF
    private fun u8(buf: ByteBuffer): Int = buf.get().toInt() and 0xFF

    private fun encodeGuiNode(buf: ByteBuffer, pool: StringPoolBuilder, node: A11yNode) {
        val sensitive = node.password || node.redacted
        var flags = 0
        if (node.clickable) flags = flags or FLAG_CLICKABLE
        if (node.input) flags = flags or FLAG_INPUT
        if (node.checked) flags = flags or FLAG_CHECKED
        if (node.selected) flags = flags or FLAG_SELECTED
        if (node.scrollable) flags = flags or FLAG_SCROLLABLE
        if (node.password) flags = flags or FLAG_PASSWORD
        if (node.redacted) flags = flags or FLAG_REDACTED
        val clsRef = pool.add(node.cls)
        val textRef = pool.add(if (sensitive) "" else node.text)
        val descRef = pool.add(if (sensitive) "" else node.desc)
        buf.putInt(node.index)
        buf.putInt(node.depth)
        buf.putInt(flags)
        buf.putInt(node.rect.x)
        buf.putInt(node.rect.y)
        buf.putInt(node.rect.w)
        buf.putInt(node.rect.h)
        buf.putInt(StringPoolBuilder.offOf(clsRef))
        buf.putInt(StringPoolBuilder.lenOf(clsRef))
        buf.putInt(StringPoolBuilder.offOf(textRef))
        buf.putInt(StringPoolBuilder.lenOf(textRef))
        buf.putInt(StringPoolBuilder.offOf(descRef))
        buf.putInt(StringPoolBuilder.lenOf(descRef))
    }

    private fun encodeGuiNodeG01(
        buf: ByteBuffer,
        pool: StringPoolBuilder,
        actionRefs: MutableList<Long>,
        node: A11yNode
    ) {
        encodeGuiNode(buf, pool, node)
        val sensitive = node.password || node.redacted
        var g01Flags = 0
        g01Flags = g01Flags or (encodeTristate(node.visible) shl G01_VISIBLE_SHIFT)
        g01Flags = g01Flags or (encodeTristate(node.enabled) shl G01_ENABLED_SHIFT)
        g01Flags = g01Flags or (encodeTristate(node.checkable) shl G01_CHECKABLE_SHIFT)

        // Real viewIdResourceName only; never fall back to cls!
        val resIdRef = if (node.resourceId != null) {
            g01Flags = g01Flags or G01_FLAG_HAS_RESOURCE_ID
            pool.add(node.resourceId)
        } else {
            0L
        }
        val stateDescRef = if (!sensitive && node.stateDescription != null) {
            g01Flags = g01Flags or G01_FLAG_HAS_STATE_DESCRIPTION
            pool.add(node.stateDescription)
        } else {
            0L
        }
        val roleRef = if (node.role != null) {
            g01Flags = g01Flags or G01_FLAG_HAS_ROLE
            pool.add(node.role)
        } else {
            0L
        }
        val actionsStart = actionRefs.size
        if (node.actions.size > MAX_GUI_ACTION_REFS - actionsStart) {
            throw IllegalArgumentException("node actions exceed MAX_GUI_ACTION_REFS")
        }
        for (act in node.actions) {
            actionRefs += pool.add(act)
        }
        val rangeMinBits = if (node.rangeMin != null) {
            g01Flags = g01Flags or G01_FLAG_HAS_RANGE_MIN
            node.rangeMin!!.toRawBits()
        } else {
            0
        }
        val rangeMaxBits = if (node.rangeMax != null) {
            g01Flags = g01Flags or G01_FLAG_HAS_RANGE_MAX
            node.rangeMax!!.toRawBits()
        } else {
            0
        }
        val rangeCurBits = if (node.rangeCurrent != null) {
            g01Flags = g01Flags or G01_FLAG_HAS_RANGE_CURRENT
            node.rangeCurrent!!.toRawBits()
        } else {
            0
        }

        buf.putInt(StringPoolBuilder.offOf(resIdRef))
        buf.putInt(StringPoolBuilder.lenOf(resIdRef))
        buf.putInt(node.parentIndex)
        buf.putInt(node.displayId)
        buf.putInt(g01Flags)
        buf.putInt(StringPoolBuilder.offOf(stateDescRef))
        buf.putInt(StringPoolBuilder.lenOf(stateDescRef))
        buf.putInt(StringPoolBuilder.offOf(roleRef))
        buf.putInt(StringPoolBuilder.lenOf(roleRef))
        buf.putInt(actionsStart)
        buf.putInt(node.actions.size)
        buf.putInt(rangeMinBits)
        buf.putInt(rangeMaxBits)
        buf.putInt(rangeCurBits)
    }

    private fun newBuf(size: Int): ByteBuffer =
        ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

    // --- Op 1: GUI_CANDIDATES ---

    data class GuiCandidateWire(
        val index: Int,
        val pos: Int,
        val kind: ScreenMatchKind,
        val route: ScreenMatchRoute,
        val conflict: Boolean,
        val needle: String
    )

    data class GuiCandidatesResponse(
        val generation: Long,
        val unique: Boolean,
        val ambiguous: Boolean,
        val incomplete: Boolean,
        val truncated: Boolean,
        val totalMatched: Int,
        val filteredSensitive: Int,
        val candidates: List<GuiCandidateWire>,
        val sensitiveFiltered: Boolean = false
    )

    /** Decoded view of a legacy 52-byte or extended G01 108-byte `GUI_CANDIDATES` node record. */
    data class DecodedGuiNodeWire(
        val index: Int,
        val depth: Int,
        val cls: String,
        val text: String,
        val desc: String,
        val x: Int,
        val y: Int,
        val w: Int,
        val h: Int,
        val clickable: Boolean,
        val input: Boolean,
        val checked: Boolean,
        val selected: Boolean,
        val scrollable: Boolean,
        val password: Boolean,
        val redacted: Boolean,
        val resourceId: String?,
        val parentIndex: Int,
        val displayId: Int,
        val visible: Boolean?,
        val enabled: Boolean?,
        val checkable: Boolean?,
        val stateDescription: String?,
        val role: String?,
        val actions: List<String>,
        val rangeMin: Float?,
        val rangeMax: Float?,
        val rangeCurrent: Float?
    )

    /** Decoded `GUI_CANDIDATES` request payload (supports both legacy 52B and G01 108B formats). */
    data class DecodedGuiCandidatesRequest(
        val generation: Long,
        val maxCandidates: Int,
        val isG01Extended: Boolean,
        val collapseNestedDuplicates: Boolean,
        val target: ScreenTarget,
        val nodes: List<DecodedGuiNodeWire>
    )

    /**
     * Encodes a `GUI_CANDIDATES` request using the versioned G01 extended wire format carrying all
     * 12 additive `A11yNode` fields and all `ScreenTarget` fields without data loss.
     */
    fun encodeGuiCandidatesRequest(
        generation: Long,
        maxCandidates: Int,
        target: ScreenTarget,
        nodes: List<A11yNode>
    ): ByteArray? = encodeGuiCandidatesRequestG01(
        generation = generation,
        maxCandidates = maxCandidates,
        target = target,
        nodes = nodes,
        collapseNestedDuplicates = false
    )

    fun encodeGuiCandidatesRequestG01(
        generation: Long,
        maxCandidates: Int,
        target: ScreenTarget,
        nodes: List<A11yNode>,
        collapseNestedDuplicates: Boolean = false
    ): ByteArray? {
        if (nodes.size > AgentKernelFrameCodec.MAX_GUI_NODES) return null
        if (maxCandidates !in 1..AgentKernelFrameCodec.MAX_CANDIDATES) return null
        if (target.byText.size > 0xFFFF || target.byId.size > 0xFFFF ||
            target.byDescription.size > 0xFFFF || target.byLegacyClass.size > 0xFFFF
        ) {
            return null
        }
        val pool = StringPoolBuilder(nodes.size * 72 + 128)
        var extFlags = 0
        if (target.preferredDisplayId != null) extFlags = extFlags or GUI_EXT_FLAG_HAS_PREFERRED_DISPLAY_ID
        if (collapseNestedDuplicates) extFlags = extFlags or GUI_EXT_FLAG_COLLAPSE_NESTED_DUPLICATES
        val roleRef: Long
        val rowLabelRef: Long
        val textRefs: List<Long>
        val idRefs: List<Long>
        val descRefs: List<Long>
        val legacyClassRefs: List<Long>
        val actionRefs = ArrayList<Long>()
        val nodeBytes = newBuf(nodes.size * GUI_NODE_G01_BYTES)
        try {
            roleRef = if (target.targetRole != null) {
                extFlags = extFlags or GUI_EXT_FLAG_HAS_TARGET_ROLE
                pool.add(target.targetRole)
            } else {
                0L
            }
            rowLabelRef = if (target.preferredRowLabel != null) {
                extFlags = extFlags or GUI_EXT_FLAG_HAS_PREFERRED_ROW_LABEL
                pool.add(target.preferredRowLabel)
            } else {
                0L
            }
            textRefs = target.byText.map(pool::add)
            idRefs = target.byId.map(pool::add)
            descRefs = target.byDescription.map(pool::add)
            legacyClassRefs = target.byLegacyClass.map(pool::add)
            nodes.forEach { encodeGuiNodeG01(nodeBytes, pool, actionRefs, it) }
        } catch (_: IllegalArgumentException) {
            return null
        }
        val refCount = textRefs.size.toLong() + idRefs.size.toLong() +
            descRefs.size.toLong() + legacyClassRefs.size.toLong()
        val totalLong = GUI_CAND_REQ_G01_FIXED_BYTES.toLong() +
            refCount * STR_REF_BYTES +
            nodes.size.toLong() * GUI_NODE_G01_BYTES +
            actionRefs.size.toLong() * STR_REF_BYTES +
            pool.size.toLong()
        if (totalLong > AgentKernelFrameCodec.MAX_PAYLOAD_BYTES.toLong()) return null
        val out = newBuf(totalLong.toInt())
        out.putLong(generation)
        out.putShort((maxCandidates or GUI_CAND_REQ_EXT_G01_MASK).toShort())
        out.putShort(textRefs.size.toShort())
        out.putShort(idRefs.size.toShort())
        out.putShort(descRefs.size.toShort())
        out.putInt(nodes.size)
        out.putInt(pool.size)
        // 32-byte versioned G01 extension header
        out.putShort(GUI_CAND_REQ_G01_EXT_VERSION.toShort())
        out.putShort(extFlags.toShort())
        out.putShort(legacyClassRefs.size.toShort())
        out.putShort(0) // reserved_u16
        out.putInt(target.preferredDisplayId ?: 0)
        out.putInt(actionRefs.size)
        out.putInt(StringPoolBuilder.offOf(roleRef))
        out.putInt(StringPoolBuilder.lenOf(roleRef))
        out.putInt(StringPoolBuilder.offOf(rowLabelRef))
        out.putInt(StringPoolBuilder.lenOf(rowLabelRef))
        for (ref in textRefs) {
            out.putInt(StringPoolBuilder.offOf(ref))
            out.putInt(StringPoolBuilder.lenOf(ref))
        }
        for (ref in idRefs) {
            out.putInt(StringPoolBuilder.offOf(ref))
            out.putInt(StringPoolBuilder.lenOf(ref))
        }
        for (ref in descRefs) {
            out.putInt(StringPoolBuilder.offOf(ref))
            out.putInt(StringPoolBuilder.lenOf(ref))
        }
        for (ref in legacyClassRefs) {
            out.putInt(StringPoolBuilder.offOf(ref))
            out.putInt(StringPoolBuilder.lenOf(ref))
        }
        out.put(nodeBytes.array())
        for (ref in actionRefs) {
            out.putInt(StringPoolBuilder.offOf(ref))
            out.putInt(StringPoolBuilder.lenOf(ref))
        }
        pool.writeTo(out)
        return out.array()
    }

    /** Legacy 52-byte v2 encoder retained for backward-compatibility tests. */
    fun encodeGuiCandidatesRequestLegacyV2(
        generation: Long,
        maxCandidates: Int,
        target: ScreenTarget,
        nodes: List<A11yNode>
    ): ByteArray? {
        if (nodes.size > AgentKernelFrameCodec.MAX_GUI_NODES) return null
        if (maxCandidates !in 1..AgentKernelFrameCodec.MAX_CANDIDATES) return null
        if (target.byText.size > 0xFFFF || target.byId.size > 0xFFFF || target.byDescription.size > 0xFFFF) {
            return null
        }
        val pool = StringPoolBuilder(nodes.size * 48 + 128)
        val textRefs = try { target.byText.map(pool::add) } catch (_: IllegalArgumentException) { return null }
        val idRefs = try { target.byId.map(pool::add) } catch (_: IllegalArgumentException) { return null }
        val descRefs = try { target.byDescription.map(pool::add) } catch (_: IllegalArgumentException) { return null }
        val nodeBytes = newBuf(nodes.size * GUI_NODE_BYTES)
        try {
            nodes.forEach { encodeGuiNode(nodeBytes, pool, it) }
        } catch (_: IllegalArgumentException) {
            return null
        }
        val refCount = textRefs.size.toLong() + idRefs.size.toLong() + descRefs.size.toLong()
        val totalLong = GUI_CAND_REQ_FIXED_BYTES.toLong() + refCount * STR_REF_BYTES +
            nodes.size.toLong() * GUI_NODE_BYTES + pool.size.toLong()
        if (totalLong > AgentKernelFrameCodec.MAX_PAYLOAD_BYTES.toLong()) return null
        val out = newBuf(totalLong.toInt())
        out.putLong(generation)
        out.putShort(maxCandidates.toShort())
        out.putShort(textRefs.size.toShort())
        out.putShort(idRefs.size.toShort())
        out.putShort(descRefs.size.toShort())
        out.putInt(nodes.size)
        out.putInt(pool.size)
        for (ref in textRefs) {
            out.putInt(StringPoolBuilder.offOf(ref))
            out.putInt(StringPoolBuilder.lenOf(ref))
        }
        for (ref in idRefs) {
            out.putInt(StringPoolBuilder.offOf(ref))
            out.putInt(StringPoolBuilder.lenOf(ref))
        }
        for (ref in descRefs) {
            out.putInt(StringPoolBuilder.offOf(ref))
            out.putInt(StringPoolBuilder.lenOf(ref))
        }
        out.put(nodeBytes.array())
        pool.writeTo(out)
        return out.array()
    }

    /** Decodes either a legacy 52-byte v2 or versioned G01 108-byte `GUI_CANDIDATES` request. */
    fun decodeGuiCandidatesRequest(payload: ByteArray): DecodedGuiCandidatesRequest? {
        if (payload.size < GUI_CAND_REQ_FIXED_BYTES) return null
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val generation = buf.long
        val maxCandRaw = u16(buf)
        val isG01Ext = (maxCandRaw and GUI_CAND_REQ_EXT_G01_MASK) != 0
        val maxCandidates = maxCandRaw and GUI_CAND_REQ_EXT_G01_MASK.inv()
        val byTextCount = u16(buf)
        val byIdCount = u16(buf)
        val byDescCount = u16(buf)
        val nodeCount = u32(buf)
        val poolLen = u32(buf)
        if (maxCandidates !in 1..AgentKernelFrameCodec.MAX_CANDIDATES) return null
        if (nodeCount > AgentKernelFrameCodec.MAX_GUI_NODES.toLong()) return null

        fun readStrList(count: Int, poolStart: Int, poolLenInt: Int): List<String>? {
            val out = ArrayList<String>(count)
            repeat(count) {
                val o = u32(buf)
                val l = u32(buf)
                out += readPoolString(buf, poolStart, poolLenInt, o, l) ?: return null
            }
            return out
        }

        if (!isG01Ext) {
            val totalRefs = byTextCount.toLong() + byIdCount.toLong() + byDescCount.toLong()
            val poolStartLong = GUI_CAND_REQ_FIXED_BYTES.toLong() +
                totalRefs * STR_REF_BYTES +
                nodeCount * GUI_NODE_BYTES
            if (poolStartLong + poolLen != payload.size.toLong()) return null
            val poolStart = poolStartLong.toInt()
            val poolLenInt = poolLen.toInt()
            val byText = readStrList(byTextCount, poolStart, poolLenInt) ?: return null
            val byId = readStrList(byIdCount, poolStart, poolLenInt) ?: return null
            val byDesc = readStrList(byDescCount, poolStart, poolLenInt) ?: return null
            val nodes = ArrayList<DecodedGuiNodeWire>(nodeCount.toInt())
            repeat(nodeCount.toInt()) {
                val idx = buf.int
                val depth = buf.int
                val flags = u32(buf).toInt()
                val x = buf.int; val y = buf.int; val w = buf.int; val h = buf.int
                val cls = readPoolString(buf, poolStart, poolLenInt, u32(buf), u32(buf)) ?: return null
                val text = readPoolString(buf, poolStart, poolLenInt, u32(buf), u32(buf)) ?: return null
                val desc = readPoolString(buf, poolStart, poolLenInt, u32(buf), u32(buf)) ?: return null
                nodes += DecodedGuiNodeWire(
                    index = idx, depth = depth, cls = cls, text = text, desc = desc,
                    x = x, y = y, w = w, h = h,
                    clickable = (flags and FLAG_CLICKABLE) != 0,
                    input = (flags and FLAG_INPUT) != 0,
                    checked = (flags and FLAG_CHECKED) != 0,
                    selected = (flags and FLAG_SELECTED) != 0,
                    scrollable = (flags and FLAG_SCROLLABLE) != 0,
                    password = (flags and FLAG_PASSWORD) != 0,
                    redacted = (flags and FLAG_REDACTED) != 0,
                    resourceId = null, parentIndex = -1, displayId = 0,
                    visible = null, enabled = null, checkable = null,
                    stateDescription = null, role = null, actions = emptyList(),
                    rangeMin = null, rangeMax = null, rangeCurrent = null
                )
            }
            return DecodedGuiCandidatesRequest(
                generation = generation,
                maxCandidates = maxCandidates,
                isG01Extended = false,
                collapseNestedDuplicates = false,
                target = ScreenTarget(byText = byText, byId = byId, byDescription = byDesc),
                nodes = nodes
            )
        }

        if (payload.size < GUI_CAND_REQ_G01_FIXED_BYTES) return null
        val extVersion = u16(buf)
        if (extVersion != GUI_CAND_REQ_G01_EXT_VERSION) return null
        val extFlags = u16(buf)
        if ((extFlags and GUI_EXT_FLAGS_KNOWN_MASK.inv()) != 0) return null
        val byLegacyClassCount = u16(buf)
        val reservedU16 = u16(buf)
        if (reservedU16 != 0) return null
        val prefDisplayRaw = buf.int
        val actionRefCount = u32(buf)
        val roleOff = u32(buf); val roleLen = u32(buf)
        val rowOff = u32(buf); val rowLen = u32(buf)
        if (actionRefCount > MAX_GUI_ACTION_REFS.toLong()) return null
        val hasPrefDisplay = (extFlags and GUI_EXT_FLAG_HAS_PREFERRED_DISPLAY_ID) != 0
        if (!hasPrefDisplay && prefDisplayRaw != 0) return null

        val totalRefs = byTextCount.toLong() + byIdCount.toLong() +
            byDescCount.toLong() + byLegacyClassCount.toLong()
        val actionTableStartLong = GUI_CAND_REQ_G01_FIXED_BYTES.toLong() +
            totalRefs * STR_REF_BYTES +
            nodeCount * GUI_NODE_G01_BYTES
        val poolStartLong = actionTableStartLong + actionRefCount * STR_REF_BYTES
        if (poolStartLong + poolLen != payload.size.toLong()) return null
        val actionTableStart = actionTableStartLong.toInt()
        val poolStart = poolStartLong.toInt()
        val poolLenInt = poolLen.toInt()

        fun readOptStr(present: Boolean, off: Long, len: Long): Pair<Boolean, String?> {
            if (!present) return (off == 0L && len == 0L) to null
            val s = readPoolString(buf, poolStart, poolLenInt, off, len) ?: return false to null
            return true to s
        }
        val (roleOk, targetRole) = readOptStr((extFlags and GUI_EXT_FLAG_HAS_TARGET_ROLE) != 0, roleOff, roleLen)
        if (!roleOk) return null
        val (rowOk, preferredRowLabel) = readOptStr(
            (extFlags and GUI_EXT_FLAG_HAS_PREFERRED_ROW_LABEL) != 0, rowOff, rowLen
        )
        if (!rowOk) return null

        val byText = readStrList(byTextCount, poolStart, poolLenInt) ?: return null
        val byId = readStrList(byIdCount, poolStart, poolLenInt) ?: return null
        val byDesc = readStrList(byDescCount, poolStart, poolLenInt) ?: return null
        val byLegacyClass = readStrList(byLegacyClassCount, poolStart, poolLenInt) ?: return null

        val actionPoolBuf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        actionPoolBuf.position(actionTableStart)
        val actionPool = ArrayList<String>(actionRefCount.toInt())
        repeat(actionRefCount.toInt()) {
            val ao = u32(actionPoolBuf); val al = u32(actionPoolBuf)
            actionPool += readPoolString(actionPoolBuf, poolStart, poolLenInt, ao, al) ?: return null
        }

        val nodes = ArrayList<DecodedGuiNodeWire>(nodeCount.toInt())
        repeat(nodeCount.toInt()) {
            val idx = buf.int
            val depth = buf.int
            val flags = u32(buf).toInt()
            val x = buf.int; val y = buf.int; val w = buf.int; val h = buf.int
            val cls = readPoolString(buf, poolStart, poolLenInt, u32(buf), u32(buf)) ?: return null
            val text = readPoolString(buf, poolStart, poolLenInt, u32(buf), u32(buf)) ?: return null
            val desc = readPoolString(buf, poolStart, poolLenInt, u32(buf), u32(buf)) ?: return null
            val resOff = u32(buf); val resLen = u32(buf)
            val parentIndex = buf.int
            val displayId = buf.int
            val g01Flags = buf.int
            if ((g01Flags and G01_RESERVED_MASK) != 0) return null
            val stateOff = u32(buf); val stateLen = u32(buf)
            val nRoleOff = u32(buf); val nRoleLen = u32(buf)
            val actStart = u32(buf); val actCount = u32(buf)
            val rMinRaw = buf.int; val rMaxRaw = buf.int; val rCurRaw = buf.int
            if (actCount > MAX_GUI_ACTION_REFS.toLong() || actStart + actCount > actionRefCount) return null
            val (visOk, visible) = decodeTristate(g01Flags ushr G01_VISIBLE_SHIFT)
            val (enOk, enabled) = decodeTristate(g01Flags ushr G01_ENABLED_SHIFT)
            val (chkOk, checkable) = decodeTristate(g01Flags ushr G01_CHECKABLE_SHIFT)
            if (!visOk || !enOk || !chkOk) return null
            val (resOk, resourceId) = readOptStr((g01Flags and G01_FLAG_HAS_RESOURCE_ID) != 0, resOff, resLen)
            val (stOk, stateDescription) = readOptStr(
                (g01Flags and G01_FLAG_HAS_STATE_DESCRIPTION) != 0, stateOff, stateLen
            )
            val (nrOk, nodeRole) = readOptStr((g01Flags and G01_FLAG_HAS_ROLE) != 0, nRoleOff, nRoleLen)
            if (!resOk || !stOk || !nrOk) return null
            val hasMin = (g01Flags and G01_FLAG_HAS_RANGE_MIN) != 0
            val hasMax = (g01Flags and G01_FLAG_HAS_RANGE_MAX) != 0
            val hasCur = (g01Flags and G01_FLAG_HAS_RANGE_CURRENT) != 0
            if ((!hasMin && rMinRaw != 0) || (!hasMax && rMaxRaw != 0) || (!hasCur && rCurRaw != 0)) return null
            val actions = if (actCount == 0L) {
                emptyList()
            } else {
                actionPool.subList(actStart.toInt(), (actStart + actCount).toInt()).toList()
            }
            nodes += DecodedGuiNodeWire(
                index = idx, depth = depth, cls = cls, text = text, desc = desc,
                x = x, y = y, w = w, h = h,
                clickable = (flags and FLAG_CLICKABLE) != 0,
                input = (flags and FLAG_INPUT) != 0,
                checked = (flags and FLAG_CHECKED) != 0,
                selected = (flags and FLAG_SELECTED) != 0,
                scrollable = (flags and FLAG_SCROLLABLE) != 0,
                password = (flags and FLAG_PASSWORD) != 0,
                redacted = (flags and FLAG_REDACTED) != 0,
                resourceId = resourceId, parentIndex = parentIndex, displayId = displayId,
                visible = visible, enabled = enabled, checkable = checkable,
                stateDescription = stateDescription, role = nodeRole, actions = actions,
                rangeMin = if (hasMin) java.lang.Float.intBitsToFloat(rMinRaw) else null,
                rangeMax = if (hasMax) java.lang.Float.intBitsToFloat(rMaxRaw) else null,
                rangeCurrent = if (hasCur) java.lang.Float.intBitsToFloat(rCurRaw) else null
            )
        }
        return DecodedGuiCandidatesRequest(
            generation = generation,
            maxCandidates = maxCandidates,
            isG01Extended = true,
            collapseNestedDuplicates = (extFlags and GUI_EXT_FLAG_COLLAPSE_NESTED_DUPLICATES) != 0,
            target = ScreenTarget(
                byText = byText,
                byId = byId,
                byDescription = byDesc,
                byLegacyClass = byLegacyClass,
                targetRole = targetRole,
                preferredDisplayId = if (hasPrefDisplay) prefDisplayRaw else null,
                preferredRowLabel = preferredRowLabel
            ),
            nodes = nodes
        )
    }

    fun decodeGuiCandidatesResponse(payload: ByteArray): GuiCandidatesResponse? {
        if (payload.size < 28) return null
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val generation = buf.long
        val flags = u32(buf).toInt()
        val totalMatched = u32(buf)
        val filteredSensitive = u32(buf)
        val candCount = u32(buf)
        val poolLen = u32(buf)
        if (candCount > AgentKernelFrameCodec.MAX_CANDIDATES.toLong()) return null
        val poolStartLong = 28L + candCount * GUI_CAND_BYTES
        if (poolStartLong + poolLen != payload.size.toLong()) return null
        val poolStart = poolStartLong.toInt()
        val list = ArrayList<GuiCandidateWire>(candCount.toInt())
        repeat(candCount.toInt()) {
            val index = buf.int
            val posLong = u32(buf)
            if (posLong > Int.MAX_VALUE.toLong()) return null
            val kindRaw = u8(buf)
            val routeRaw = u8(buf)
            val conflictRaw = u8(buf)
            buf.get() // reserved
            val needleOff = u32(buf)
            val needleLen = u32(buf)
            buf.int // reserved2
            val kind = when (kindRaw) {
                0 -> ScreenMatchKind.CONTAINS
                1 -> ScreenMatchKind.EXACT
                else -> return null
            }
            val route = when (routeRaw) {
                0 -> ScreenMatchRoute.TEXT
                1 -> ScreenMatchRoute.ID
                2 -> ScreenMatchRoute.DESCRIPTION
                3 -> ScreenMatchRoute.LEGACY_CLASS
                else -> return null
            }
            val needle = readPoolString(buf, poolStart, poolLen.toInt(), needleOff, needleLen) ?: return null
            list += GuiCandidateWire(index, posLong.toInt(), kind, route, conflictRaw != 0, needle)
        }
        return GuiCandidatesResponse(
            generation = generation,
            unique = (flags and GUI_CAND_FLAG_UNIQUE) != 0,
            ambiguous = (flags and GUI_CAND_FLAG_AMBIGUOUS) != 0,
            incomplete = (flags and GUI_CAND_FLAG_INCOMPLETE) != 0,
            truncated = (flags and GUI_CAND_FLAG_TRUNCATED) != 0,
            totalMatched = totalMatched.toInt(),
            filteredSensitive = filteredSensitive.toInt(),
            candidates = list,
            sensitiveFiltered = (flags and GUI_CAND_FLAG_SENSITIVE_FILTERED) != 0
        )
    }

    // --- Op 2: PAGE_DIFF & Op 7: ACTION_VERIFY ---

    /**
     * Reusable immutable pre-encoded single snapshot avoiding re-encoding nodes and strings when
     * `after` of step N becomes `before` of step N+1, and caching canonical FNV-1a signatures.
     */
    class EncodedPageSnapshot internal constructor(
        private val snapshot: ScreenPageSnapshot,
        internal val displayId: Int,
        internal val nodeCount: Int,
        internal val sessionRef: Long,
        internal val packageRef: Long,
        internal val nodesBytes: ByteArray,
        internal val poolBytes: ByteArray
    ) {
        @Volatile
        private var cachedSigDefault: String? = null

        @Volatile
        private var cachedSigPreserve: String? = null

        /** Returns the canonical FNV-1a 64-bit page signature, computed at most once per mode. */
        fun pageSignature(preserveTimeAndNumbers: Boolean): String = if (preserveTimeAndNumbers) {
            cachedSigPreserve ?: AgentScreenPageTracker.pageSignature(snapshot, true).also {
                cachedSigPreserve = it
            }
        } else {
            cachedSigDefault ?: AgentScreenPageTracker.pageSignature(snapshot, false).also {
                cachedSigDefault = it
            }
        }
    }

    /**
     * Pre-encoded immutable `(before, after)` page pair shared by `PAGE_DIFF` and `ACTION_VERIFY`
     * so calling both never re-encodes nodes/strings or re-hashes snapshots.
     */
    class EncodedPagePair internal constructor(
        private val beforeDisplayId: Int,
        private val afterDisplayId: Int,
        private val beforeNodeCount: Int,
        private val afterNodeCount: Int,
        private val beforeSessRef: Long,
        private val afterSessRef: Long,
        private val beforePkgRef: Long,
        private val afterPkgRef: Long,
        private val nodesBytes: ByteArray,
        private val basePoolBytes: ByteArray,
        private val beforeSnapshot: EncodedPageSnapshot? = null,
        private val afterSnapshot: EncodedPageSnapshot? = null
    ) {
        fun beforeSignature(preserveTimeAndNumbers: Boolean): String? =
            beforeSnapshot?.pageSignature(preserveTimeAndNumbers)

        fun afterSignature(preserveTimeAndNumbers: Boolean): String? =
            afterSnapshot?.pageSignature(preserveTimeAndNumbers)

        /** Builds a fresh `PAGE_DIFF` request frame payload without re-encoding any node. */
        fun encodePageDiffRequest(preserveTimeAndNumbers: Boolean): ByteArray? =
            assemble(preserveTimeAndNumbers, null)

        /** Builds a fresh `ACTION_VERIFY` request payload encoding only the single condition string. */
        fun encodeActionVerifyRequest(
            condition: ScreenActionCondition,
            preserveTimeAndNumbers: Boolean
        ): ByteArray? = assemble(preserveTimeAndNumbers, condition)

        private fun assemble(
            preserveTimeAndNumbers: Boolean,
            condition: ScreenActionCondition?
        ): ByteArray? {
            var condType = 0
            var condFlags = 0
            var condTextBytes = EMPTY_BYTES
            var condTextOff = 0
            if (condition != null) {
                val rawText: String? = when (condition) {
                    is ScreenActionCondition.AppForeground -> {
                        condType = 0
                        condition.packageName
                    }
                    is ScreenActionCondition.TextPresent -> {
                        condType = 1
                        condition.text
                    }
                    is ScreenActionCondition.TextAbsent -> {
                        condType = 2
                        condition.text
                    }
                    is ScreenActionCondition.CheckedState -> {
                        condType = 3
                        if (condition.expectedChecked) condFlags = 1
                        condition.targetText
                    }
                    is ScreenActionCondition.PageChanged -> {
                        condType = 4
                        condition.targetText
                    }
                }
                if (!rawText.isNullOrEmpty()) {
                    condTextBytes = rawText.toByteArray(Charsets.UTF_8)
                    condTextOff = basePoolBytes.size
                }
            }
            val poolSizeLong = basePoolBytes.size.toLong() + condTextBytes.size.toLong()
            val headerSize = if (condition == null) 56 else 72
            val totalLong = headerSize.toLong() + nodesBytes.size.toLong() + poolSizeLong
            if (totalLong > AgentKernelFrameCodec.MAX_PAYLOAD_BYTES.toLong()) return null
            val out = newBuf(totalLong.toInt())
            out.putInt(if (preserveTimeAndNumbers) 1 else 0)
            out.putInt(beforeDisplayId)
            out.putInt(afterDisplayId)
            out.putInt(StringPoolBuilder.offOf(beforeSessRef))
            out.putInt(StringPoolBuilder.lenOf(beforeSessRef))
            out.putInt(StringPoolBuilder.offOf(afterSessRef))
            out.putInt(StringPoolBuilder.lenOf(afterSessRef))
            out.putInt(StringPoolBuilder.offOf(beforePkgRef))
            out.putInt(StringPoolBuilder.lenOf(beforePkgRef))
            out.putInt(StringPoolBuilder.offOf(afterPkgRef))
            out.putInt(StringPoolBuilder.lenOf(afterPkgRef))
            out.putInt(beforeNodeCount)
            out.putInt(afterNodeCount)
            out.putInt(poolSizeLong.toInt())
            if (condition != null) {
                out.put(condType.toByte())
                out.put(condFlags.toByte())
                out.putShort(0)
                out.putInt(condTextOff)
                out.putInt(condTextBytes.size)
                out.putInt(0)
            }
            out.put(nodesBytes)
            out.put(basePoolBytes)
            if (condTextBytes.isNotEmpty()) out.put(condTextBytes)
            return out.array()
        }
    }

    private val EMPTY_BYTES = ByteArray(0)

    private fun shiftStrRef(ref: Long, delta: Int): Long {
        val len = StringPoolBuilder.lenOf(ref)
        if (len == 0) return 0L
        return StringPoolBuilder.pack(StringPoolBuilder.offOf(ref) + delta, len)
    }

    /** Encodes one snapshot once for reuse across consecutive diffs/verifications. */
    fun encodePageSnapshot(snapshot: ScreenPageSnapshot): EncodedPageSnapshot? {
        if (snapshot.nodes.size > AgentKernelFrameCodec.MAX_GUI_NODES) return null
        val pool = StringPoolBuilder(snapshot.nodes.size * 48 + 64)
        val nodesBuf = newBuf(snapshot.nodes.size * GUI_NODE_BYTES)
        val sessRef: Long
        val pkgRef: Long
        try {
            sessRef = pool.add(snapshot.sessionKey)
            pkgRef = pool.add(snapshot.packageName)
            snapshot.nodes.forEach { encodeGuiNode(nodesBuf, pool, it) }
        } catch (_: IllegalArgumentException) {
            return null
        }
        return EncodedPageSnapshot(
            snapshot = snapshot,
            displayId = snapshot.displayId,
            nodeCount = snapshot.nodes.size,
            sessionRef = sessRef,
            packageRef = pkgRef,
            nodesBytes = nodesBuf.array(),
            poolBytes = pool.toByteArray()
        )
    }

    /** Combines two pre-encoded snapshots without re-encoding UTF-8 strings or reading `A11yNode`. */
    fun encodePagePair(
        before: EncodedPageSnapshot,
        after: EncodedPageSnapshot
    ): EncodedPagePair? {
        val poolDelta = before.poolBytes.size
        val totalNodesBytes = before.nodesBytes.size.toLong() + after.nodesBytes.size.toLong()
        val totalPoolBytes = poolDelta.toLong() + after.poolBytes.size.toLong()
        if (56L + totalNodesBytes + totalPoolBytes > AgentKernelFrameCodec.MAX_PAYLOAD_BYTES.toLong()) {
            return null
        }
        val mergedNodes = ByteArray(totalNodesBytes.toInt())
        System.arraycopy(before.nodesBytes, 0, mergedNodes, 0, before.nodesBytes.size)
        System.arraycopy(after.nodesBytes, 0, mergedNodes, before.nodesBytes.size, after.nodesBytes.size)
        if (poolDelta > 0 && after.nodeCount > 0) {
            val view = ByteBuffer.wrap(mergedNodes).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until after.nodeCount) {
                val base = before.nodesBytes.size + i * GUI_NODE_BYTES
                for (strOff in intArrayOf(28, 36, 44)) {
                    val len = view.getInt(base + strOff + 4)
                    if (len > 0) {
                        view.putInt(base + strOff, view.getInt(base + strOff) + poolDelta)
                    }
                }
            }
        }
        val mergedPool = ByteArray(totalPoolBytes.toInt())
        System.arraycopy(before.poolBytes, 0, mergedPool, 0, poolDelta)
        System.arraycopy(after.poolBytes, 0, mergedPool, poolDelta, after.poolBytes.size)
        return EncodedPagePair(
            beforeDisplayId = before.displayId,
            afterDisplayId = after.displayId,
            beforeNodeCount = before.nodeCount,
            afterNodeCount = after.nodeCount,
            beforeSessRef = before.sessionRef,
            afterSessRef = shiftStrRef(after.sessionRef, poolDelta),
            beforePkgRef = before.packageRef,
            afterPkgRef = shiftStrRef(after.packageRef, poolDelta),
            nodesBytes = mergedNodes,
            basePoolBytes = mergedPool,
            beforeSnapshot = before,
            afterSnapshot = after
        )
    }

    /** Encodes a `(before, after)` page pair once for reuse by both `PAGE_DIFF` and `ACTION_VERIFY`. */
    fun encodePagePair(
        before: ScreenPageSnapshot,
        after: ScreenPageSnapshot
    ): EncodedPagePair? {
        if (before.nodes.size > AgentKernelFrameCodec.MAX_GUI_NODES ||
            after.nodes.size > AgentKernelFrameCodec.MAX_GUI_NODES
        ) return null
        val pool = StringPoolBuilder((before.nodes.size + after.nodes.size) * 48 + 128)
        val beforeSess: Long
        val afterSess: Long
        val beforePkg: Long
        val afterPkg: Long
        val nodesBuf = newBuf((before.nodes.size + after.nodes.size) * GUI_NODE_BYTES)
        try {
            beforeSess = pool.add(before.sessionKey)
            afterSess = pool.add(after.sessionKey)
            beforePkg = pool.add(before.packageName)
            afterPkg = pool.add(after.packageName)
            before.nodes.forEach { encodeGuiNode(nodesBuf, pool, it) }
            after.nodes.forEach { encodeGuiNode(nodesBuf, pool, it) }
        } catch (_: IllegalArgumentException) {
            return null
        }
        val poolBytes = pool.toByteArray()
        if (56L + nodesBuf.capacity().toLong() + poolBytes.size.toLong() >
            AgentKernelFrameCodec.MAX_PAYLOAD_BYTES.toLong()
        ) {
            return null
        }
        return EncodedPagePair(
            beforeDisplayId = before.displayId,
            afterDisplayId = after.displayId,
            beforeNodeCount = before.nodes.size,
            afterNodeCount = after.nodes.size,
            beforeSessRef = beforeSess,
            afterSessRef = afterSess,
            beforePkgRef = beforePkg,
            afterPkgRef = afterPkg,
            nodesBytes = nodesBuf.array(),
            basePoolBytes = poolBytes
        )
    }

    data class PageDiffResponse(
        val pageChanged: Boolean,
        val packageChanged: Boolean,
        val layoutChanged: Boolean,
        val sessionMismatch: Boolean,
        val beforeSignature: String,
        val afterSignature: String,
        val addedIndices: List<Int>,
        val removedIndices: List<Int>,
        val changedIndices: List<Int>
    )

    fun encodePageDiffRequest(
        before: ScreenPageSnapshot,
        after: ScreenPageSnapshot,
        preserveTimeAndNumbers: Boolean
    ): ByteArray? = encodePagePair(before, after, preserveTimeAndNumbers, null)

    private fun encodePagePair(
        before: ScreenPageSnapshot,
        after: ScreenPageSnapshot,
        preserveTimeAndNumbers: Boolean,
        condition: ScreenActionCondition?
    ): ByteArray? {
        if (before.nodes.size > AgentKernelFrameCodec.MAX_GUI_NODES ||
            after.nodes.size > AgentKernelFrameCodec.MAX_GUI_NODES
        ) return null
        val pool = StringPoolBuilder((before.nodes.size + after.nodes.size) * 48 + 128)
        val beforeSess: Long
        val afterSess: Long
        val beforePkg: Long
        val afterPkg: Long
        var condType = 0
        var condFlags = 0
        var condTextRef = 0L
        val nodesBuf = newBuf((before.nodes.size + after.nodes.size) * GUI_NODE_BYTES)
        try {
            beforeSess = pool.add(before.sessionKey)
            afterSess = pool.add(after.sessionKey)
            beforePkg = pool.add(before.packageName)
            afterPkg = pool.add(after.packageName)
            before.nodes.forEach { encodeGuiNode(nodesBuf, pool, it) }
            after.nodes.forEach { encodeGuiNode(nodesBuf, pool, it) }
            if (condition != null) {
                when (condition) {
                    is ScreenActionCondition.AppForeground -> {
                        condType = 0
                        condTextRef = pool.add(condition.packageName)
                    }
                    is ScreenActionCondition.TextPresent -> {
                        condType = 1
                        condTextRef = pool.add(condition.text)
                    }
                    is ScreenActionCondition.TextAbsent -> {
                        condType = 2
                        condTextRef = pool.add(condition.text)
                    }
                    is ScreenActionCondition.CheckedState -> {
                        condType = 3
                        if (condition.expectedChecked) condFlags = 1
                        condTextRef = pool.add(condition.targetText)
                    }
                    is ScreenActionCondition.PageChanged -> {
                        condType = 4
                        condTextRef = pool.add(condition.targetText)
                    }
                }
            }
        } catch (_: IllegalArgumentException) {
            return null
        }
        val headerSize = if (condition == null) 56 else 72
        val totalLong = headerSize.toLong() + nodesBuf.capacity().toLong() + pool.size.toLong()
        if (totalLong > AgentKernelFrameCodec.MAX_PAYLOAD_BYTES.toLong()) return null
        val out = newBuf(totalLong.toInt())
        out.putInt(if (preserveTimeAndNumbers) 1 else 0)
        out.putInt(before.displayId)
        out.putInt(after.displayId)
        out.putInt(StringPoolBuilder.offOf(beforeSess))
        out.putInt(StringPoolBuilder.lenOf(beforeSess))
        out.putInt(StringPoolBuilder.offOf(afterSess))
        out.putInt(StringPoolBuilder.lenOf(afterSess))
        out.putInt(StringPoolBuilder.offOf(beforePkg))
        out.putInt(StringPoolBuilder.lenOf(beforePkg))
        out.putInt(StringPoolBuilder.offOf(afterPkg))
        out.putInt(StringPoolBuilder.lenOf(afterPkg))
        out.putInt(before.nodes.size)
        out.putInt(after.nodes.size)
        out.putInt(pool.size)
        if (condition != null) {
            out.put(condType.toByte())
            out.put(condFlags.toByte())
            out.putShort(0)
            out.putInt(StringPoolBuilder.offOf(condTextRef))
            out.putInt(StringPoolBuilder.lenOf(condTextRef))
            out.putInt(0)
        }
        out.put(nodesBuf.array())
        pool.writeTo(out)
        return out.array()
    }

    fun decodePageDiffResponse(payload: ByteArray): PageDiffResponse? {
        if (payload.size < 32) return null
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val flags = u32(buf).toInt()
        val beforeSig = java.lang.Long.toUnsignedString(buf.long, 16).padStart(16, '0')
        val afterSig = java.lang.Long.toUnsignedString(buf.long, 16).padStart(16, '0')
        val addedCount = u32(buf)
        val removedCount = u32(buf)
        val changedCount = u32(buf)
        val expected = 32L + (addedCount + removedCount + changedCount) * 4L
        if (expected != payload.size.toLong()) return null
        val added = IntArray(addedCount.toInt()) { buf.int }.toList()
        val removed = IntArray(removedCount.toInt()) { buf.int }.toList()
        val changed = IntArray(changedCount.toInt()) { buf.int }.toList()
        return PageDiffResponse(
            pageChanged = (flags and 1) != 0,
            packageChanged = (flags and 2) != 0,
            layoutChanged = (flags and 4) != 0,
            sessionMismatch = (flags and 8) != 0,
            beforeSignature = beforeSig,
            afterSignature = afterSig,
            addedIndices = added,
            removedIndices = removed,
            changedIndices = changed
        )
    }

    // --- Op 7: ACTION_VERIFY ---

    data class ActionVerifyResponse(
        val status: ActionVerificationStatus,
        val pageChanged: Boolean,
        val evidenceIndices: List<Int>,
        val reason: String,
        val beforeSignature: String,
        val afterSignature: String
    )

    fun encodeActionVerifyRequest(
        before: ScreenPageSnapshot,
        after: ScreenPageSnapshot,
        condition: ScreenActionCondition,
        preserveTimeAndNumbers: Boolean
    ): ByteArray? = encodePagePair(before, after, preserveTimeAndNumbers, condition)

    fun decodeActionVerifyResponse(payload: ByteArray): ActionVerifyResponse? {
        if (payload.size < 32) return null
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val statusRaw = u8(buf)
        val pageChangedRaw = u8(buf)
        buf.short // reserved
        val evCount = u32(buf)
        val reasonOff = u32(buf)
        val reasonLen = u32(buf)
        val beforeSig = java.lang.Long.toUnsignedString(buf.long, 16).padStart(16, '0')
        val afterSig = java.lang.Long.toUnsignedString(buf.long, 16).padStart(16, '0')
        val evEnd = 32L + evCount * 4L
        if (evEnd > payload.size.toLong()) return null
        val poolStart = evEnd.toInt()
        val poolLen = payload.size - poolStart
        val ev = IntArray(evCount.toInt()) { buf.int }.toList()
        val reason = readPoolString(buf, poolStart, poolLen, reasonOff, reasonLen) ?: return null
        val status = when (statusRaw) {
            0 -> ActionVerificationStatus.SATISFIED
            1 -> ActionVerificationStatus.NOT_SATISFIED
            2 -> ActionVerificationStatus.UNKNOWN
            else -> return null
        }
        return ActionVerifyResponse(status, pageChangedRaw != 0, ev, reason, beforeSig, afterSig)
    }

    // --- Op 3: CONTEXT_PLAN ---

    data class ContextSegmentInput(
        val id: String,
        val role: String,
        val text: String,
        val invocationId: String? = null,
        val callHash: String? = null,
        val questionId: String? = null,
        val errorCode: String? = null,
        val explicitProtected: Boolean = false,
        val maxBytes: Long? = null
    )

    data class PreviousSegmentInput(val role: String, val text: String)

    data class ContextPlanRequest(
        val systemPrompt: String,
        val userGoal: String,
        val modelId: String? = null,
        val tokenizerId: String? = null,
        val scope: String? = null,
        val generation: String? = null,
        val contextWindowTokens: Long? = null,
        val reservedOutputTokens: Long = 0L,
        val toolResultToModelBytes: Long = 16_384L,
        val segments: List<ContextSegmentInput>,
        val previousSystemPrompt: String? = null,
        val previousModelId: String? = null,
        val previousTokenizerId: String? = null,
        val previousScope: String? = null,
        val previousGeneration: String? = null,
        val previousSegments: List<PreviousSegmentInput>? = null
    )

    data class ContextSegmentPlan(
        val index: Int,
        val utf8Bytes: Int,
        val safeTruncateBytes: Int,
        val truncated: Boolean,
        val isProtected: Boolean,
        val estimatedTokens: Long
    )

    data class ContextDuplicate(val index: Int, val firstIndex: Int, val utf8Bytes: Int)

    data class ContextPlanResponse(
        val status: String,
        val paired: Boolean,
        val overflow: Boolean,
        val prefixInvalidated: Boolean,
        val estimatedTokens: Long,
        val rawEstimatedTokens: Long,
        val rawTotalBytes: Long,
        val plannedTotalBytes: Long,
        val truncatedCount: Int,
        val sharedPrefixSegments: Int,
        val sharedPrefixBytes: Long,
        val sharedPrefixSystemBytes: Long,
        val pairingError: String?,
        val prefixInvalidationReason: String?,
        val segments: List<ContextSegmentPlan>,
        val duplicates: List<ContextDuplicate>
    )

    fun encodeContextPlanRequest(req: ContextPlanRequest): ByteArray? {
        if (req.segments.size > AgentKernelFrameCodec.MAX_GUI_NODES) return null
        val prevSegs = req.previousSegments.orEmpty()
        if (prevSegs.size > AgentKernelFrameCodec.MAX_GUI_NODES) return null
        val hasPrev = req.previousSegments != null || req.previousSystemPrompt != null ||
            req.previousModelId != null || req.previousTokenizerId != null ||
            req.previousScope != null || req.previousGeneration != null
        var flags = 0
        if (req.contextWindowTokens != null) flags = flags or 1
        if (hasPrev) flags = flags or 2
        val pool = StringPoolBuilder(req.segments.size * 64 + 256)
        val sysRef: Long
        val goalRef: Long
        val modelRef: Long
        val tokRef: Long
        val scopeRef: Long
        val genRef: Long
        val pSysRef: Long
        val pModelRef: Long
        val pTokRef: Long
        val pScopeRef: Long
        val pGenRef: Long
        val segBuf = newBuf(req.segments.size * CTX_SEG_BYTES)
        val prevBuf = newBuf(prevSegs.size * PREV_SEG_BYTES)
        try {
            sysRef = pool.add(req.systemPrompt)
            goalRef = pool.add(req.userGoal)
            modelRef = pool.add(req.modelId)
            tokRef = pool.add(req.tokenizerId)
            scopeRef = pool.add(req.scope)
            genRef = pool.add(req.generation)
            pSysRef = pool.add(req.previousSystemPrompt)
            pModelRef = pool.add(req.previousModelId)
            pTokRef = pool.add(req.previousTokenizerId)
            pScopeRef = pool.add(req.previousScope)
            pGenRef = pool.add(req.previousGeneration)
            req.segments.forEach { seg ->
                var sFlags = 0
                if (seg.explicitProtected) sFlags = sFlags or 1
                if (seg.maxBytes != null) sFlags = sFlags or 2
                val idRef = pool.add(seg.id)
                val roleRef = pool.add(seg.role)
                val textRef = pool.add(seg.text)
                val invRef = pool.add(seg.invocationId)
                val chRef = pool.add(seg.callHash)
                val qRef = pool.add(seg.questionId)
                val errRef = pool.add(seg.errorCode)
                segBuf.putInt(sFlags)
                segBuf.putLong(seg.maxBytes ?: 0L)
                segBuf.putInt(StringPoolBuilder.offOf(idRef)); segBuf.putInt(StringPoolBuilder.lenOf(idRef))
                segBuf.putInt(StringPoolBuilder.offOf(roleRef)); segBuf.putInt(StringPoolBuilder.lenOf(roleRef))
                segBuf.putInt(StringPoolBuilder.offOf(textRef)); segBuf.putInt(StringPoolBuilder.lenOf(textRef))
                segBuf.putInt(StringPoolBuilder.offOf(invRef)); segBuf.putInt(StringPoolBuilder.lenOf(invRef))
                segBuf.putInt(StringPoolBuilder.offOf(chRef)); segBuf.putInt(StringPoolBuilder.lenOf(chRef))
                segBuf.putInt(StringPoolBuilder.offOf(qRef)); segBuf.putInt(StringPoolBuilder.lenOf(qRef))
                segBuf.putInt(StringPoolBuilder.offOf(errRef)); segBuf.putInt(StringPoolBuilder.lenOf(errRef))
            }
            prevSegs.forEach { p ->
                val rRef = pool.add(p.role)
                val tRef = pool.add(p.text)
                prevBuf.putInt(StringPoolBuilder.offOf(rRef)); prevBuf.putInt(StringPoolBuilder.lenOf(rRef))
                prevBuf.putInt(StringPoolBuilder.offOf(tRef)); prevBuf.putInt(StringPoolBuilder.lenOf(tRef))
            }
        } catch (_: IllegalArgumentException) {
            return null
        }
        val total = 128 + segBuf.capacity() + prevBuf.capacity() + pool.size
        if (total > AgentKernelFrameCodec.MAX_PAYLOAD_BYTES) return null
        val out = newBuf(total)
        out.putInt(flags)
        out.putLong(req.contextWindowTokens ?: 0L)
        out.putLong(req.reservedOutputTokens)
        out.putLong(req.toolResultToModelBytes)
        out.putInt(StringPoolBuilder.offOf(sysRef)); out.putInt(StringPoolBuilder.lenOf(sysRef))
        out.putInt(StringPoolBuilder.offOf(goalRef)); out.putInt(StringPoolBuilder.lenOf(goalRef))
        out.putInt(StringPoolBuilder.offOf(modelRef)); out.putInt(StringPoolBuilder.lenOf(modelRef))
        out.putInt(StringPoolBuilder.offOf(tokRef)); out.putInt(StringPoolBuilder.lenOf(tokRef))
        out.putInt(StringPoolBuilder.offOf(scopeRef)); out.putInt(StringPoolBuilder.lenOf(scopeRef))
        out.putInt(StringPoolBuilder.offOf(genRef)); out.putInt(StringPoolBuilder.lenOf(genRef))
        out.putInt(StringPoolBuilder.offOf(pSysRef)); out.putInt(StringPoolBuilder.lenOf(pSysRef))
        out.putInt(StringPoolBuilder.offOf(pModelRef)); out.putInt(StringPoolBuilder.lenOf(pModelRef))
        out.putInt(StringPoolBuilder.offOf(pTokRef)); out.putInt(StringPoolBuilder.lenOf(pTokRef))
        out.putInt(StringPoolBuilder.offOf(pScopeRef)); out.putInt(StringPoolBuilder.lenOf(pScopeRef))
        out.putInt(StringPoolBuilder.offOf(pGenRef)); out.putInt(StringPoolBuilder.lenOf(pGenRef))
        out.putInt(req.segments.size)
        out.putInt(prevSegs.size)
        out.putInt(pool.size)
        out.put(segBuf.array())
        out.put(prevBuf.array())
        pool.writeTo(out)
        return out.array()
    }

    fun decodeContextPlanResponse(payload: ByteArray): ContextPlanResponse? {
        if (payload.size < 88) return null
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val statusRaw = u8(buf)
        val flags = u8(buf)
        buf.short // reserved
        val estTokens = buf.long
        val rawEstTokens = buf.long
        val rawTotalBytes = buf.long
        val plannedTotalBytes = buf.long
        val truncatedCount = u32(buf)
        val sharedSegs = u32(buf)
        val sharedBytes = buf.long
        val sharedSysBytes = buf.long
        val segCount = u32(buf)
        val dupCount = u32(buf)
        val pairErrOff = u32(buf); val pairErrLen = u32(buf)
        val prefErrOff = u32(buf); val prefErrLen = u32(buf)
        val poolLen = u32(buf)
        val poolStartLong = 88L + segCount * CTX_SEG_PLAN_BYTES + dupCount * CTX_DUP_BYTES
        if (poolStartLong + poolLen != payload.size.toLong()) return null
        val poolStart = poolStartLong.toInt()
        val segs = ArrayList<ContextSegmentPlan>(segCount.toInt())
        repeat(segCount.toInt()) {
            val idx = u32(buf).toInt()
            val utf8 = u32(buf).toInt()
            val safe = u32(buf).toInt()
            val sf = u32(buf).toInt()
            val tok = buf.long
            segs += ContextSegmentPlan(idx, utf8, safe, (sf and 1) != 0, (sf and 2) != 0, tok)
        }
        val dups = ArrayList<ContextDuplicate>(dupCount.toInt())
        repeat(dupCount.toInt()) {
            dups += ContextDuplicate(u32(buf).toInt(), u32(buf).toInt(), u32(buf).toInt())
        }
        val pairErr = readPoolString(buf, poolStart, poolLen.toInt(), pairErrOff, pairErrLen) ?: return null
        val prefErr = readPoolString(buf, poolStart, poolLen.toInt(), prefErrOff, prefErrLen) ?: return null
        val status = when (statusRaw) {
            0 -> "ready"
            1 -> "overflow"
            2 -> "invalid_history"
            else -> return null
        }
        return ContextPlanResponse(
            status = status,
            paired = (flags and 1) != 0,
            overflow = (flags and 2) != 0,
            prefixInvalidated = (flags and 4) != 0,
            estimatedTokens = estTokens,
            rawEstimatedTokens = rawEstTokens,
            rawTotalBytes = rawTotalBytes,
            plannedTotalBytes = plannedTotalBytes,
            truncatedCount = truncatedCount.toInt(),
            sharedPrefixSegments = sharedSegs.toInt(),
            sharedPrefixBytes = sharedBytes,
            sharedPrefixSystemBytes = sharedSysBytes,
            pairingError = pairErr.ifEmpty { null },
            prefixInvalidationReason = prefErr.ifEmpty { null },
            segments = segs,
            duplicates = dups
        )
    }

    // --- Op 4: ROUTE_SUGGEST ---

    data class RouteSuggestResponse(
        val tier: RouteTier,
        val fallbackAllowed: Boolean,
        val needsDisambiguation: Boolean,
        val clockMatched: Boolean,
        val reason: String,
        val suggestedToolKeys: List<String>,
        val exclusions: List<String>
    )

    fun encodeRouteSuggestRequest(input: AgentRouteInput): ByteArray? {
        var flags = 0
        if (input.hasAttachments) flags = flags or 1
        if (input.isActiveInterjection) flags = flags or 2
        if (input.hasPendingQuestion) flags = flags or 4
        if (input.modelSupportsVision) flags = flags or 8
        if (input.offlineForced) flags = flags or 16
        if (input.isCloud) flags = flags or 32
        val pool = StringPoolBuilder(256)
        val sortedTools = input.availableToolKeys.sorted()
        val goalRef: Long
        val tplRef: Long
        val surfRef: Long
        val toolRefs: List<Long>
        try {
            goalRef = pool.add(input.goal)
            tplRef = pool.add(input.selectedTemplateId)
            surfRef = pool.add(input.explicitSurface)
            toolRefs = sortedTools.map(pool::add)
        } catch (_: IllegalArgumentException) {
            return null
        }
        val total = 36 + toolRefs.size * STR_REF_BYTES + pool.size
        if (total > AgentKernelFrameCodec.MAX_PAYLOAD_BYTES) return null
        val out = newBuf(total)
        out.putInt(flags)
        out.putInt(StringPoolBuilder.offOf(goalRef)); out.putInt(StringPoolBuilder.lenOf(goalRef))
        out.putInt(StringPoolBuilder.offOf(tplRef)); out.putInt(StringPoolBuilder.lenOf(tplRef))
        out.putInt(StringPoolBuilder.offOf(surfRef)); out.putInt(StringPoolBuilder.lenOf(surfRef))
        out.putInt(toolRefs.size)
        out.putInt(pool.size)
        toolRefs.forEach { ref ->
            out.putInt(StringPoolBuilder.offOf(ref))
            out.putInt(StringPoolBuilder.lenOf(ref))
        }
        pool.writeTo(out)
        return out.array()
    }

    fun decodeRouteSuggestResponse(payload: ByteArray): RouteSuggestResponse? {
        if (payload.size < 24) return null
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val tierRaw = u8(buf)
        val flags = u8(buf)
        buf.short // reserved
        val reasonOff = u32(buf); val reasonLen = u32(buf)
        val toolCount = u32(buf)
        val exclCount = u32(buf)
        val poolLen = u32(buf)
        val poolStartLong = 24L + (toolCount + exclCount) * STR_REF_BYTES
        if (poolStartLong + poolLen != payload.size.toLong()) return null
        val poolStart = poolStartLong.toInt()
        val tools = ArrayList<String>(toolCount.toInt())
        repeat(toolCount.toInt()) {
            val o = u32(buf); val l = u32(buf)
            tools += readPoolString(buf, poolStart, poolLen.toInt(), o, l) ?: return null
        }
        val excls = ArrayList<String>(exclCount.toInt())
        repeat(exclCount.toInt()) {
            val o = u32(buf); val l = u32(buf)
            excls += readPoolString(buf, poolStart, poolLen.toInt(), o, l) ?: return null
        }
        val reason = readPoolString(buf, poolStart, poolLen.toInt(), reasonOff, reasonLen) ?: return null
        val tier = when (tierRaw) {
            0 -> RouteTier.L0_DETERMINISTIC
            1 -> RouteTier.L1_SINGLE_TOOL
            2 -> RouteTier.L2_BOUNDED_GUI
            3 -> RouteTier.L3_GENERAL_PLAN
            else -> return null
        }
        return RouteSuggestResponse(
            tier = tier,
            fallbackAllowed = (flags and 1) != 0,
            needsDisambiguation = (flags and 2) != 0,
            clockMatched = (flags and 4) != 0,
            reason = reason,
            suggestedToolKeys = tools,
            exclusions = excls
        )
    }

    // --- Op 5: PROTOCOL_SCAN ---

    data class ProtocolScanResponse(
        val status: String,
        val complete: Boolean,
        val hasDuplicateKeys: Boolean,
        val candidateStart: Int?,
        val candidateEnd: Int?,
        val maxDepth: Int,
        val openDepth: Int,
        val byteLength: Int,
        val errorCode: String?
    )

    fun encodeProtocolScanRequest(data: ByteArray, ended: Boolean): ByteArray? {
        val total = 8 + data.size
        if (total > AgentKernelFrameCodec.MAX_PAYLOAD_BYTES) return null
        val out = newBuf(total)
        out.put(if (ended) 1 else 0)
        out.put(0); out.put(0); out.put(0)
        out.putInt(data.size)
        out.put(data)
        return out.array()
    }

    fun decodeProtocolScanResponse(payload: ByteArray): ProtocolScanResponse? {
        if (payload.size < 28) return null
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val statusRaw = u8(buf)
        val flags = u8(buf)
        buf.short // reserved
        val start = u32(buf).toInt()
        val end = u32(buf).toInt()
        val maxDepth = u32(buf).toInt()
        val openDepth = u32(buf).toInt()
        val byteLen = u32(buf).toInt()
        val errLen = u32(buf)
        if (28L + errLen != payload.size.toLong()) return null
        val errText = if (errLen == 0L) null else {
            readPoolString(buf, 28, errLen.toInt(), 0L, errLen) ?: return null
        }
        val status = when (statusRaw) {
            0 -> "complete"
            1 -> "incomplete"
            2 -> "invalid"
            else -> return null
        }
        val hasRange = (flags and 4) != 0
        return ProtocolScanResponse(
            status = status,
            complete = (flags and 1) != 0,
            hasDuplicateKeys = (flags and 2) != 0,
            candidateStart = if (hasRange) start else null,
            candidateEnd = if (hasRange) end else null,
            maxDepth = maxDepth,
            openDepth = openDepth,
            byteLength = byteLen,
            errorCode = errText
        )
    }

    // --- Op 6: RETRIEVAL_RANK ---

    data class RetrievalCandidateInput(
        val id: String,
        val scopeToken: String,
        val text: String,
        val authorized: Boolean,
        val deleted: Boolean = false,
        val recencyScore: Float? = null,
        val vector: FloatArray? = null
    )

    data class RetrievalHitWire(val id: String, val scoreMicros: Long, val lexicalRawScore: Long)

    data class RetrievalRankResponse(
        val eligibleCandidates: Int,
        val filteredUnauthorized: Int,
        val filteredDeleted: Int,
        val filteredRevoked: Int,
        val dimensionMismatches: Int,
        val invalidVectors: Int,
        val results: List<RetrievalHitWire>
    )

    fun encodeRetrievalRankRequest(
        scopeToken: String,
        query: String,
        topK: Int,
        revokedIds: List<String>,
        candidates: List<RetrievalCandidateInput>,
        queryVector: FloatArray? = null
    ): ByteArray? {
        if (candidates.size > AgentKernelFrameCodec.MAX_RETRIEVAL_CANDIDATES) return null
        val pool = StringPoolBuilder(candidates.size * 48 + 128)
        val qVec = queryVector ?: FloatArray(0)
        var floatCountLong = 0L
        for (c in candidates) {
            val vec = c.vector ?: continue
            floatCountLong += vec.size.toLong()
            if (floatCountLong * 4L > AgentKernelFrameCodec.MAX_PAYLOAD_BYTES.toLong()) return null
        }
        val floatCount = floatCountLong.toInt()
        val scopeRef: Long
        val queryRef: Long
        val revokedRefs: List<Long>
        val candBuf = newBuf(candidates.size * RETR_CAND_BYTES)
        val floatBuf = newBuf(floatCount * 4)
        var floatOff = 0
        try {
            scopeRef = pool.add(scopeToken)
            queryRef = pool.add(query)
            revokedRefs = revokedIds.map(pool::add)
            for (c in candidates) {
                var flags = 0
                if (c.authorized) flags = flags or 1
                if (c.deleted) flags = flags or 2
                if (c.recencyScore != null) flags = flags or 4
                var vOff = 0
                var vLen = 0
                val vec = c.vector
                if (vec != null) {
                    flags = flags or 8
                    vOff = floatOff
                    vLen = vec.size
                    for (j in vec.indices) floatBuf.putFloat(vec[j])
                    floatOff += vLen
                }
                val idRef = pool.add(c.id)
                val scRef = pool.add(c.scopeToken)
                val txRef = pool.add(c.text)
                candBuf.putInt(flags)
                candBuf.putFloat(c.recencyScore ?: 0f)
                candBuf.putInt(StringPoolBuilder.offOf(idRef)); candBuf.putInt(StringPoolBuilder.lenOf(idRef))
                candBuf.putInt(StringPoolBuilder.offOf(scRef)); candBuf.putInt(StringPoolBuilder.lenOf(scRef))
                candBuf.putInt(StringPoolBuilder.offOf(txRef)); candBuf.putInt(StringPoolBuilder.lenOf(txRef))
                candBuf.putInt(vOff)
                candBuf.putInt(vLen)
            }
        } catch (_: IllegalArgumentException) {
            return null
        }
        val totalLong = 40L + qVec.size.toLong() * 4L + floatBuf.capacity().toLong() +
            revokedRefs.size.toLong() * STR_REF_BYTES + candBuf.capacity().toLong() + pool.size.toLong()
        if (totalLong > AgentKernelFrameCodec.MAX_PAYLOAD_BYTES.toLong()) return null
        val out = newBuf(totalLong.toInt())
        out.putInt(topK.coerceAtLeast(0))
        out.putInt(qVec.size)
        out.putInt(StringPoolBuilder.offOf(scopeRef)); out.putInt(StringPoolBuilder.lenOf(scopeRef))
        out.putInt(StringPoolBuilder.offOf(queryRef)); out.putInt(StringPoolBuilder.lenOf(queryRef))
        out.putInt(revokedRefs.size)
        out.putInt(candidates.size)
        out.putInt(pool.size)
        out.putInt(floatCount)
        for (j in qVec.indices) out.putFloat(qVec[j])
        out.put(floatBuf.array())
        for (ref in revokedRefs) {
            out.putInt(StringPoolBuilder.offOf(ref))
            out.putInt(StringPoolBuilder.lenOf(ref))
        }
        out.put(candBuf.array())
        pool.writeTo(out)
        return out.array()
    }

    fun decodeRetrievalRankResponse(payload: ByteArray): RetrievalRankResponse? {
        if (payload.size < 32) return null
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val eligible = u32(buf).toInt()
        val fUnauth = u32(buf).toInt()
        val fDel = u32(buf).toInt()
        val fRev = u32(buf).toInt()
        val dimMis = u32(buf).toInt()
        val invVec = u32(buf).toInt()
        val resCount = u32(buf)
        val poolLen = u32(buf)
        if (resCount > AgentKernelFrameCodec.MAX_CANDIDATES.toLong()) return null
        val poolStartLong = 32L + resCount * RETR_HIT_BYTES
        if (poolStartLong + poolLen != payload.size.toLong()) return null
        val poolStart = poolStartLong.toInt()
        val hits = ArrayList<RetrievalHitWire>(resCount.toInt())
        repeat(resCount.toInt()) {
            val idOff = u32(buf); val idLen = u32(buf)
            val scoreMicros = buf.long
            val lexRaw = buf.long
            val id = readPoolString(buf, poolStart, poolLen.toInt(), idOff, idLen) ?: return null
            hits += RetrievalHitWire(id, scoreMicros, lexRaw)
        }
        return RetrievalRankResponse(eligible, fUnauth, fDel, fRev, dimMis, invVec, hits)
    }

    // --- Op 8: STATE_REPLAY ---

    data class StateReplayResponse(
        val suggestedStateCode: Int?,
        val suggestedPauseReasonCode: Int?,
        val allowed: Boolean,
        val matchesActual: Boolean?
    )

    fun encodeStateReplayRequest(
        currentStateCode: Int,
        eventCode: Int,
        pauseReasonCode: Int,
        actualNextStateCode: Int? = null
    ): ByteArray = byteArrayOf(
        currentStateCode.toByte(),
        eventCode.toByte(),
        pauseReasonCode.toByte(),
        (actualNextStateCode ?: 255).toByte()
    )

    fun decodeStateReplayResponse(payload: ByteArray): StateReplayResponse? {
        if (payload.size != 4) return null
        val s = payload[0].toInt() and 0xFF
        val p = payload[1].toInt() and 0xFF
        val flags = payload[2].toInt() and 0xFF
        return StateReplayResponse(
            suggestedStateCode = if (s == 255) null else s,
            suggestedPauseReasonCode = if (p == 255) null else p,
            allowed = (flags and 1) != 0,
            matchesActual = if ((flags and 2) != 0) (flags and 4) != 0 else null
        )
    }
}
