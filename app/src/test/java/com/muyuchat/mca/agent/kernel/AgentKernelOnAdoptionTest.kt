package com.muyuchat.mca.agent.kernel

import com.muyuchat.core.dsh.a11y.policy.A11yLimits
import com.muyuchat.core.dsh.a11y.policy.A11yNode
import com.muyuchat.core.dsh.a11y.policy.A11yNodeRef
import com.muyuchat.core.dsh.a11y.policy.A11yRect
import com.muyuchat.mca.agent.routing.AgentRouteInput
import com.muyuchat.mca.agent.routing.RouteTier
import com.muyuchat.mca.agent.tools.ActionVerificationStatus
import com.muyuchat.mca.agent.tools.ScreenActionCondition
import com.muyuchat.mca.agent.tools.ScreenMatchKind
import com.muyuchat.mca.agent.tools.ScreenMatchRoute
import com.muyuchat.mca.agent.tools.ScreenPageDiffResult
import com.muyuchat.mca.agent.tools.ScreenPageSnapshot
import com.muyuchat.mca.agent.tools.ScreenTarget
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Verifies Agent 2.2 real ON-mode adoption (returning validated Rust results without substituting
 * Kotlin), strict rejection/fallback guards, ALL_OFF defaults, and thread-safe KernelOperatorStats.
 */
class AgentKernelOnAdoptionTest {

    @Before
    fun setUp() {
        AgentKernelOperators.resetStats()
    }

    private fun node(
        index: Int,
        text: String = "row $index",
        password: Boolean = false,
        redacted: Boolean = false,
        clickable: Boolean = true
    ): A11yNode = A11yNode(
        index = index,
        depth = 1,
        text = text,
        desc = "",
        cls = "android.widget.TextView",
        rect = A11yRect(0, index * 40, 200, 40),
        clickable = clickable,
        input = false,
        checked = false,
        selected = false,
        scrollable = false,
        password = password,
        redacted = redacted,
        ref = A11yNodeRef(1L, index % A11yLimits.MAX_NODES)
    )

    private fun v2Frame(op: AgentKernelOp, seq: Long, payload: ByteArray): ByteArray {
        val buf = ByteBuffer.allocate(AgentKernelFrameCodec.HEADER_LEN + payload.size)
            .order(ByteOrder.LITTLE_ENDIAN)
        AgentKernelFrameCodec.writeHeader(
            buf = buf,
            major = AgentKernelFrameCodec.PROTOCOL_MAJOR_V2,
            minor = AgentKernelFrameCodec.PROTOCOL_MINOR,
            opCodeRaw = op.wireCode,
            flagsOrStatus = 0,
            payloadLen = payload.size,
            seq = seq
        )
        buf.put(payload)
        return buf.array()
    }

    private fun mockRuntime(
        config: AgentKernelConfig,
        respond: (op: AgentKernelOp, input: ByteBuffer) -> ByteArray
    ): AgentKernelRuntime = AgentKernelRuntime(
        transport = object : AgentKernelNativeTransport {
            override fun ensureLoaded() = true
            override fun apiVersion() = 1
            override fun compute(frame: ByteArray): ByteArray {
                val dup = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN)
                val op = AgentKernelOp.fromWireCode(dup.getShort(8).toInt() and 0xFFFF)!!
                val seq = dup.getLong(16)
                return v2Frame(op, seq, respond(op, dup))
            }

            override fun computeBuffer(input: ByteBuffer, inputLen: Int, output: ByteBuffer): Int {
                val dup = input.duplicate().order(ByteOrder.LITTLE_ENDIAN)
                val op = AgentKernelOp.fromWireCode(dup.getShort(8).toInt() and 0xFFFF)!!
                val seq = dup.getLong(16)
                val frame = v2Frame(op, seq, respond(op, dup))
                output.clear()
                output.put(frame)
                output.flip()
                return frame.size
            }
        },
        config = config
    )

    private fun encodePageDiffResp(
        flags: Int,
        beforeSig: Long,
        afterSig: Long,
        added: List<Int>,
        removed: List<Int>,
        changed: List<Int>
    ): ByteArray {
        val buf = ByteBuffer.allocate(32 + (added.size + removed.size + changed.size) * 4)
            .order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(flags)
        buf.putLong(beforeSig)
        buf.putLong(afterSig)
        buf.putInt(added.size)
        buf.putInt(removed.size)
        buf.putInt(changed.size)
        added.forEach(buf::putInt)
        removed.forEach(buf::putInt)
        changed.forEach(buf::putInt)
        return buf.array()
    }

    private fun encodeActionVerifyResp(
        status: ActionVerificationStatus,
        pageChanged: Boolean,
        evidence: List<Int>,
        reason: String,
        beforeSig: Long = 0x1111L,
        afterSig: Long = 0x2222L
    ): ByteArray {
        val reasonBytes = reason.toByteArray(Charsets.UTF_8)
        val buf = ByteBuffer.allocate(32 + evidence.size * 4 + reasonBytes.size)
            .order(ByteOrder.LITTLE_ENDIAN)
        buf.put(status.ordinal.toByte())
        buf.put(if (pageChanged) 1 else 0)
        buf.putShort(0)
        buf.putInt(evidence.size)
        buf.putInt(0)
        buf.putInt(reasonBytes.size)
        buf.putLong(beforeSig)
        buf.putLong(afterSig)
        evidence.forEach(buf::putInt)
        buf.put(reasonBytes)
        return buf.array()
    }

    private fun encodeRouteResp(
        tier: RouteTier,
        reason: String,
        suggestedTools: List<String>,
        exclusions: List<String> = emptyList(),
        fallbackAllowed: Boolean = true,
        needsDisambiguation: Boolean = false,
        clockMatched: Boolean = false
    ): ByteArray {
        val pool = mutableListOf<Byte>()
        fun addStr(s: String): Pair<Int, Int> {
            val b = s.toByteArray(Charsets.UTF_8)
            val off = pool.size
            b.forEach(pool::add)
            return off to b.size
        }
        val reasonRef = addStr(reason)
        val toolRefs = suggestedTools.map(::addStr)
        val exclRefs = exclusions.map(::addStr)
        val buf = ByteBuffer.allocate(24 + (toolRefs.size + exclRefs.size) * 8 + pool.size)
            .order(ByteOrder.LITTLE_ENDIAN)
        var flags = 0
        if (fallbackAllowed) flags = flags or 1
        if (needsDisambiguation) flags = flags or 2
        if (clockMatched) flags = flags or 4
        buf.put(tier.ordinal.toByte())
        buf.put(flags.toByte())
        buf.putShort(0)
        buf.putInt(reasonRef.first); buf.putInt(reasonRef.second)
        buf.putInt(toolRefs.size)
        buf.putInt(exclRefs.size)
        buf.putInt(pool.size)
        toolRefs.forEach { (o, l) -> buf.putInt(o); buf.putInt(l) }
        exclRefs.forEach { (o, l) -> buf.putInt(o); buf.putInt(l) }
        buf.put(pool.toByteArray())
        return buf.array()
    }

    private fun encodeRetrievalResp(hits: List<Triple<String, Long, Long>>): ByteArray {
        val pool = mutableListOf<Byte>()
        val refs = hits.map { (id, _, _) ->
            val b = id.toByteArray(Charsets.UTF_8)
            val off = pool.size
            b.forEach(pool::add)
            off to b.size
        }
        val buf = ByteBuffer.allocate(32 + hits.size * 24 + pool.size).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(hits.size)
        buf.putInt(0); buf.putInt(0); buf.putInt(0); buf.putInt(0); buf.putInt(0)
        buf.putInt(hits.size)
        buf.putInt(pool.size)
        hits.forEachIndexed { i, (_, score, lex) ->
            buf.putInt(refs[i].first)
            buf.putInt(refs[i].second)
            buf.putLong(score)
            buf.putLong(lex)
        }
        buf.put(pool.toByteArray())
        return buf.array()
    }

    private fun encodeContextPlanResp(
        segments: List<AgentKernelBinaryCodec.ContextSegmentPlan>,
        duplicates: List<AgentKernelBinaryCodec.ContextDuplicate> = emptyList(),
        status: Int = 0,
        flags: Int = 1 // paired
    ): ByteArray {
        val buf = ByteBuffer.allocate(88 + segments.size * 24 + duplicates.size * 12)
            .order(ByteOrder.LITTLE_ENDIAN)
        buf.put(status.toByte())
        buf.put(flags.toByte())
        buf.putShort(0)
        buf.putLong(10L)
        buf.putLong(10L)
        buf.putLong(16L)
        buf.putLong(10L)
        buf.putInt(segments.count { it.truncated })
        buf.putInt(0)
        buf.putLong(0L)
        buf.putLong(0L)
        buf.putInt(segments.size)
        buf.putInt(duplicates.size)
        buf.putInt(0); buf.putInt(0)
        buf.putInt(0); buf.putInt(0)
        buf.putInt(0)
        for (seg in segments) {
            var sf = 0
            if (seg.truncated) sf = sf or 1
            if (seg.isProtected) sf = sf or 2
            buf.putInt(seg.index)
            buf.putInt(seg.utf8Bytes)
            buf.putInt(seg.safeTruncateBytes)
            buf.putInt(sf)
            buf.putLong(seg.estimatedTokens)
        }
        for (dup in duplicates) {
            buf.putInt(dup.index)
            buf.putInt(dup.firstIndex)
            buf.putInt(dup.utf8Bytes)
        }
        return buf.array()
    }

    private fun encodeProtocolScanResp(
        statusRaw: Int,
        byteLen: Int,
        start: Int? = null,
        end: Int? = null,
        errorCode: String? = null
    ): ByteArray {
        val errBytes = errorCode?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)
        val buf = ByteBuffer.allocate(28 + errBytes.size).order(ByteOrder.LITTLE_ENDIAN)
        var flags = 0
        if (statusRaw == 0) flags = flags or 1
        if (start != null && end != null) flags = flags or 4
        buf.put(statusRaw.toByte())
        buf.put(flags.toByte())
        buf.putShort(0)
        buf.putInt(start ?: 0)
        buf.putInt(end ?: 0)
        buf.putInt(1)
        buf.putInt(0)
        buf.putInt(byteLen)
        buf.putInt(errBytes.size)
        if (errBytes.isNotEmpty()) buf.put(errBytes)
        return buf.array()
    }

    @Test
    fun `default kernel config stays ALL_OFF`() {
        val cfg = AgentKernelConfig.ALL_OFF
        for (op in AgentKernelOp.entries) {
            assertEquals(AgentKernelMode.OFF, cfg.modeFor(op))
        }
    }

    @Test
    fun `page_diff ON returns validated Rust result and rejects invalid indices or session mismatch`() {
        val before = ScreenPageSnapshot(0, "s1", "pkg.a", 1L, listOf(node(0, "old"), node(1, "gone")))
        val after = ScreenPageSnapshot(0, "s1", "pkg.b", 2L, listOf(node(0, "new"), node(2, "added")))

        val validRt = mockRuntime(AgentKernelConfig(pageDiffAndVerify = AgentKernelMode.ON, minGuiNodesForNative = 0)) { _, _ ->
            // Distinct signatures prove Rust's result was returned directly instead of Kotlin's FNV hash.
            encodePageDiffResp(
                flags = 1 or 2 or 4, // pageChanged | packageChanged | layoutChanged
                beforeSig = 0x0000_0000_0000_00AAL,
                afterSig = 0x0000_0000_0000_00BBL,
                added = listOf(2),
                removed = listOf(1),
                changed = listOf(0)
            )
        }
        val badIdxRt = mockRuntime(AgentKernelConfig(pageDiffAndVerify = AgentKernelMode.ON, minGuiNodesForNative = 0)) { _, _ ->
            encodePageDiffResp(1 or 2 or 4, 0xAA, 0xBB, added = listOf(999), removed = emptyList(), changed = emptyList())
        }
        val mismatchAfter = ScreenPageSnapshot(2, "s1", "pkg.b", 2L, listOf(node(0, "new")))
        val badMismatchRt = mockRuntime(AgentKernelConfig(pageDiffAndVerify = AgentKernelMode.ON, minGuiNodesForNative = 0)) { _, _ ->
            encodePageDiffResp(0, 0, 0, emptyList(), emptyList(), emptyList()) // failed to set sessionMismatch
        }
        try {
            val adopted = AgentKernelOperators.diffPages(before, after, runtime = validRt)
            assertTrue(adopted is ScreenPageDiffResult.Diff)
            val d = adopted as ScreenPageDiffResult.Diff
            assertEquals("00000000000000aa", d.beforeSignature)
            assertEquals("00000000000000bb", d.afterSignature)
            assertEquals(listOf(2), d.addedIndices)
            assertEquals(listOf(1), d.removedIndices)
            assertEquals(listOf(0), d.changedIndices)
            assertEquals("package_changed added=1 removed=1 changed=1 layoutChanged=true", d.summary)

            val fallbackIdx = AgentKernelOperators.diffPages(before, after, runtime = badIdxRt)
            assertTrue(fallbackIdx is ScreenPageDiffResult.Diff)
            assertTrue((fallbackIdx as ScreenPageDiffResult.Diff).beforeSignature != "00000000000000aa")

            val fallbackMismatch = AgentKernelOperators.diffPages(before, mismatchAfter, runtime = badMismatchRt)
            assertTrue(fallbackMismatch is ScreenPageDiffResult.SessionMismatch)

            val stats = AgentKernelOperators.statsSnapshot().getValue(AgentKernelOp.PAGE_DIFF)
            assertEquals(3L, stats.totalCalls)
            assertEquals(1L, stats.rustOnAdopted)
            assertEquals(2L, stats.rustFallback)
        } finally {
            validRt.shutdown()
            badIdxRt.shutdown()
            badMismatchRt.shutdown()
        }
    }

    @Test
    fun `action_verify ON returns Rust kernel_reason and rejects sensitive evidence index`() {
        val before = ScreenPageSnapshot(0, "s1", "pkg.a", 1L, listOf(node(0, "before")))
        val after = ScreenPageSnapshot(
            0, "s1", "pkg.a", 2L,
            listOf(node(0, "public"), node(1, "secret", password = true), node(2, "otp", redacted = true))
        )

        val validRt = mockRuntime(AgentKernelConfig(pageDiffAndVerify = AgentKernelMode.ON, minGuiNodesForNative = 0)) { _, _ ->
            encodeActionVerifyResp(ActionVerificationStatus.SATISFIED, true, listOf(0), "kernel_reason")
        }
        val sensitiveRt = mockRuntime(AgentKernelConfig(pageDiffAndVerify = AgentKernelMode.ON, minGuiNodesForNative = 0)) { _, _ ->
            encodeActionVerifyResp(ActionVerificationStatus.SATISFIED, true, listOf(1), "kernel_reason")
        }
        try {
            val adopted = AgentKernelOperators.verifyAction(
                before, after, ScreenActionCondition.TextPresent("missing_in_kotlin"), runtime = validRt
            )
            assertEquals(ActionVerificationStatus.SATISFIED, adopted.status)
            assertEquals(listOf(0), adopted.evidenceIndices)
            assertEquals("kernel_reason", adopted.reason)

            val safeFallback = AgentKernelOperators.verifyAction(
                before, after, ScreenActionCondition.TextPresent("secret"), runtime = sensitiveRt
            )
            assertEquals(ActionVerificationStatus.NOT_SATISFIED, safeFallback.status)
            assertTrue(safeFallback.reason != "kernel_reason")

            val stats = AgentKernelOperators.statsSnapshot().getValue(AgentKernelOp.ACTION_VERIFY)
            assertEquals(2L, stats.totalCalls)
            assertEquals(1L, stats.rustOnAdopted)
            assertEquals(1L, stats.rustFallback)
        } finally {
            validRt.shutdown()
            sensitiveRt.shutdown()
        }
    }

    @Test
    fun `route_suggest ON adopts safe Rust decision and blocks unsafe L0 on compound query`() {
        val okRt = mockRuntime(AgentKernelConfig(routeSuggest = AgentKernelMode.ON)) { _, _ ->
            encodeRouteResp(
                tier = RouteTier.L0_DETERMINISTIC,
                reason = "unambiguous_local_clock_query",
                suggestedTools = emptyList(),
                clockMatched = true
            )
        }
        val unsafeToolRt = mockRuntime(AgentKernelConfig(routeSuggest = AgentKernelMode.ON)) { _, _ ->
            encodeRouteResp(
                tier = RouteTier.L1_SINGLE_TOOL,
                reason = "single_tool_device_status",
                suggestedTools = listOf("shell.exec")
            )
        }
        try {
            val safeClock = AgentKernelOperators.routeTask(AgentRouteInput(goal = "现在几点了？"), okRt)
            assertEquals(RouteTier.L0_DETERMINISTIC, safeClock.tier)
            assertEquals("local_clock_or_date_answer", safeClock.expectedOutcome)
            assertTrue(safeClock.clockMatched)

            val compound = AgentKernelOperators.routeTask(
                AgentRouteInput(goal = "现在几点了，帮我明早设置闹钟"),
                okRt
            )
            assertEquals(RouteTier.L3_GENERAL_PLAN, compound.tier)

            val badTool = AgentKernelOperators.routeTask(
                AgentRouteInput(goal = "电量", availableToolKeys = setOf("device.status")),
                unsafeToolRt
            )
            assertEquals(RouteTier.L1_SINGLE_TOOL, badTool.tier)
            assertEquals(listOf("device.status"), badTool.suggestedToolKeys)

            val interj = AgentKernelOperators.routeTask(
                AgentRouteInput(goal = "现在几点了", isActiveInterjection = true),
                okRt
            )
            assertEquals(RouteTier.L3_GENERAL_PLAN, interj.tier)

            val stats = AgentKernelOperators.statsSnapshot().getValue(AgentKernelOp.ROUTE_SUGGEST)
            assertEquals(4L, stats.totalCalls)
            assertEquals(1L, stats.rustOnAdopted)
            assertEquals(3L, stats.rustFallback)
        } finally {
            okRt.shutdown()
            unsafeToolRt.shutdown()
        }
    }

    @Test
    fun `retrieval_rank ON rejects unauthorized revoked duplicate and non-monotonic scores`() {
        val candidates = listOf(
            AgentKernelBinaryCodec.RetrievalCandidateInput("a", "s1", "battery", authorized = true),
            AgentKernelBinaryCodec.RetrievalCandidateInput("b", "s1", "battery", authorized = true),
            AgentKernelBinaryCodec.RetrievalCandidateInput("unauth", "s1", "battery", authorized = false),
            AgentKernelBinaryCodec.RetrievalCandidateInput("other", "s2", "battery", authorized = true),
            AgentKernelBinaryCodec.RetrievalCandidateInput("deleted", "s1", "battery", authorized = true, deleted = true),
            AgentKernelBinaryCodec.RetrievalCandidateInput("revoked", "s1", "battery", authorized = true)
        )
        val cfg = AgentKernelConfig(retrievalRank = AgentKernelMode.ON, minRetrievalCandidatesForNative = 0)
        val okRt = mockRuntime(cfg) { _, _ ->
            encodeRetrievalResp(listOf(Triple("b", 900_000L, 6L), Triple("a", 800_000L, 3L)))
        }
        val badCases = listOf(
            "unauth" to listOf(Triple("unauth", 900_000L, 6L)),
            "other" to listOf(Triple("other", 900_000L, 6L)),
            "deleted" to listOf(Triple("deleted", 900_000L, 6L)),
            "revoked" to listOf(Triple("revoked", 900_000L, 6L)),
            "dup" to listOf(Triple("a", 900_000L, 6L), Triple("a", 800_000L, 6L)),
            "non_mono" to listOf(Triple("a", 500_000L, 3L), Triple("b", 900_000L, 6L)),
            "over_topk" to listOf(Triple("a", 9L, 1L), Triple("b", 8L, 1L))
        )
        try {
            val ok = AgentKernelOperators.rankRetrieval("s1", "battery", 2, listOf("revoked"), candidates, runtime = okRt)
            assertNotNull(ok)
            assertEquals(listOf("b", "a"), ok!!.results.map { it.id })

            for ((label, payload) in badCases) {
                val rt = mockRuntime(cfg) { _, _ -> encodeRetrievalResp(payload) }
                val topK = if (label == "over_topk") 1 else 5
                try {
                    assertNull("case=$label must reject", AgentKernelOperators.rankRetrieval("s1", "battery", topK, listOf("revoked"), candidates, runtime = rt))
                } finally {
                    rt.shutdown()
                }
            }
            val stats = AgentKernelOperators.statsSnapshot().getValue(AgentKernelOp.RETRIEVAL_RANK)
            assertEquals(8L, stats.totalCalls)
            assertEquals(1L, stats.rustOnAdopted)
            assertEquals(7L, stats.rustFallback)
        } finally {
            okRt.shutdown()
        }
    }

    @Test
    fun `context_plan ON validates UTF-8 boundaries segment counts and protected segments`() {
        // "你好😀世界" = 3 + 3 + 4 + 3 + 3 = 16 UTF-8 bytes; valid boundary = 10 ("你好😀").
        val multi = "你好😀世界"
        assertEquals(16, multi.toByteArray(Charsets.UTF_8).size)
        val req = AgentKernelBinaryCodec.ContextPlanRequest(
            systemPrompt = "SYS",
            userGoal = "goal",
            segments = listOf(
                AgentKernelBinaryCodec.ContextSegmentInput("u1", "user", "keep"),
                AgentKernelBinaryCodec.ContextSegmentInput("t1", "tool_result", multi, invocationId = "i1", callHash = "h1")
            )
        )
        val cfg = AgentKernelConfig(contextPlan = AgentKernelMode.ON, minContextBytesForNative = 0)
        val validRt = mockRuntime(cfg) { _, _ ->
            encodeContextPlanResp(
                listOf(
                    AgentKernelBinaryCodec.ContextSegmentPlan(0, 4, 4, false, true, 3L),
                    AgentKernelBinaryCodec.ContextSegmentPlan(1, 16, 10, true, false, 5L)
                )
            )
        }
        val midUtf8Rt = mockRuntime(cfg) { _, _ ->
            encodeContextPlanResp(
                listOf(
                    AgentKernelBinaryCodec.ContextSegmentPlan(0, 4, 4, false, true, 3L),
                    AgentKernelBinaryCodec.ContextSegmentPlan(1, 16, 7, true, false, 4L) // splits 😀
                )
            )
        }
        val badCountRt = mockRuntime(cfg) { _, _ ->
            encodeContextPlanResp(listOf(AgentKernelBinaryCodec.ContextSegmentPlan(0, 4, 4, false, true, 3L)))
        }
        val unprotectedUserRt = mockRuntime(cfg) { _, _ ->
            encodeContextPlanResp(
                listOf(
                    AgentKernelBinaryCodec.ContextSegmentPlan(0, 4, 4, false, false, 3L),
                    AgentKernelBinaryCodec.ContextSegmentPlan(1, 16, 10, true, false, 5L)
                )
            )
        }
        try {
            val ok = AgentKernelOperators.planContext(req, validRt)
            assertNotNull(ok)
            assertEquals(10, ok!!.segments[1].safeTruncateBytes)
            assertNull(AgentKernelOperators.planContext(req, midUtf8Rt))
            assertNull(AgentKernelOperators.planContext(req, badCountRt))
            assertNull(AgentKernelOperators.planContext(req, unprotectedUserRt))

            val stats = AgentKernelOperators.statsSnapshot().getValue(AgentKernelOp.CONTEXT_PLAN)
            assertEquals(4L, stats.totalCalls)
            assertEquals(1L, stats.rustOnAdopted)
            assertEquals(3L, stats.rustFallback)
        } finally {
            validRt.shutdown()
            midUtf8Rt.shutdown()
            badCountRt.shutdown()
            unprotectedUserRt.shutdown()
        }
    }

    @Test
    fun `protocol_scan ON returns validated pre-scan and KernelOperatorStats tracks all paths`() {
        val raw = "{bad"
        val scanRt = mockRuntime(AgentKernelConfig(protocolScan = AgentKernelMode.ON, minProtocolBytesForNative = 0)) { _, _ ->
            encodeProtocolScanResp(statusRaw = 2, byteLen = raw.toByteArray(Charsets.UTF_8).size, errorCode = "invalid_json")
        }
        val offRt = mockRuntime(AgentKernelConfig.ALL_OFF) { _, _ -> ByteArray(0) }
        val nodes = listOf(node(0, "搜索"), node(1, "搜索", clickable = false))
        val target = ScreenTarget(byText = listOf("搜索"))
        val shadowMatchRt = mockRuntime(AgentKernelConfig(guiCandidates = AgentKernelMode.SHADOW, minGuiNodesForNative = 0)) { _, _ ->
            val needle = "搜索".toByteArray(Charsets.UTF_8)
            val buf = ByteBuffer.allocate(28 + 2 * 24 + needle.size).order(ByteOrder.LITTLE_ENDIAN)
            buf.putLong(7L); buf.putInt(1); buf.putInt(2); buf.putInt(0); buf.putInt(2); buf.putInt(needle.size)
            for ((idx, pos) in listOf(0 to 0, 1 to 1)) {
                buf.putInt(idx); buf.putInt(pos)
                buf.put(ScreenMatchKind.EXACT.ordinal.toByte())
                buf.put(ScreenMatchRoute.TEXT.ordinal.toByte())
                buf.put(0); buf.put(0)
                buf.putInt(0); buf.putInt(needle.size); buf.putInt(0)
            }
            buf.put(needle)
            buf.array()
        }
        val shadowDiffRt = mockRuntime(AgentKernelConfig(guiCandidates = AgentKernelMode.SHADOW, minGuiNodesForNative = 0)) { _, _ ->
            val buf = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN)
            buf.putLong(999L); buf.putInt(0); buf.putInt(0); buf.putInt(0); buf.putInt(0); buf.putInt(0)
            buf.array()
        }
        try {
            val scan = AgentKernelOperators.scanProtocol(raw, ended = true, runtime = scanRt)
            assertNotNull(scan)
            assertEquals("invalid", scan!!.status)
            assertEquals("invalid_json", scan.errorCode)

            AgentKernelOperators.resolveGuiCandidates(7L, target, nodes, offRt)
            AgentKernelOperators.resolveGuiCandidates(7L, target, nodes, shadowMatchRt)
            AgentKernelOperators.resolveGuiCandidates(7L, target, nodes, shadowDiffRt)

            val guiStats = AgentKernelOperators.statsSnapshot().getValue(AgentKernelOp.GUI_CANDIDATES)
            assertEquals(3L, guiStats.totalCalls)
            assertEquals(1L, guiStats.kotlinOnly)
            assertEquals(1L, guiStats.rustShadowMatch)
            assertEquals(1L, guiStats.rustShadowDiff)

            AgentKernelOperators.resetStats()
            val cleared = AgentKernelOperators.statsSnapshot().getValue(AgentKernelOp.GUI_CANDIDATES)
            assertEquals(0L, cleared.totalCalls)
            assertEquals(0L, cleared.kotlinOnly)
            assertEquals(0L, cleared.rustShadowMatch)
            assertEquals(0L, cleared.rustShadowDiff)
        } finally {
            scanRt.shutdown()
            offRt.shutdown()
            shadowMatchRt.shutdown()
            shadowDiffRt.shutdown()
        }
    }
}
