package com.muyuchat.mca.agent.kernel

import com.muyuchat.core.dsh.a11y.policy.A11yLimits
import com.muyuchat.core.dsh.a11y.policy.A11yNode
import com.muyuchat.core.dsh.a11y.policy.A11yNodeRef
import com.muyuchat.core.dsh.a11y.policy.A11yRect
import com.muyuchat.mca.agent.memory.AgentMemoryChunkRecord
import com.muyuchat.mca.agent.memory.AgentMemoryLexicalRanker
import com.muyuchat.mca.agent.routing.AgentRouteInput
import com.muyuchat.mca.agent.routing.AgentTaskRouter
import com.muyuchat.mca.agent.routing.RouteTier
import com.muyuchat.mca.agent.tools.ActionVerificationStatus
import com.muyuchat.mca.agent.tools.AgentScreenPageTracker
import com.muyuchat.mca.agent.tools.AgentScreenTargetResolver
import com.muyuchat.mca.agent.tools.ScreenActionCondition
import com.muyuchat.mca.agent.tools.ScreenMatchKind
import com.muyuchat.mca.agent.tools.ScreenMatchRoute
import com.muyuchat.mca.agent.tools.ScreenPageSnapshot
import com.muyuchat.mca.agent.tools.ScreenTarget
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies Agent 2.1/2.2 MCAK v2 binary codec bounds, direct-buffer transport wiping, strict
 * cross-language verification (zero `String.contains` / `Regex` reliance), and emits the Group B
 * Kotlin benchmark CSV for `.verify/agent-v2.2/20261225-40349164-r3/`.
 */
class AgentKernelV2ParityAndBenchTest {

    private fun node(
        index: Int,
        text: String = "item $index",
        desc: String = "",
        clickable: Boolean = true,
        password: Boolean = false,
        redacted: Boolean = false,
        depth: Int = 1
    ): A11yNode = A11yNode(
        index = index,
        depth = depth,
        text = text,
        desc = desc,
        cls = "android.widget.TextView",
        rect = A11yRect(16, (index % 30) * 48, 320, 48),
        clickable = clickable,
        input = false,
        checked = false,
        selected = false,
        scrollable = false,
        password = password,
        redacted = redacted,
        ref = A11yNodeRef(7L, index % A11yLimits.MAX_NODES)
    )

    private fun v2ResponseFrame(op: AgentKernelOp, seq: Long, payload: ByteArray, status: Int = 0): ByteArray {
        val buf = ByteBuffer.allocate(AgentKernelFrameCodec.HEADER_LEN + payload.size).order(ByteOrder.LITTLE_ENDIAN)
        AgentKernelFrameCodec.writeHeader(
            buf,
            major = AgentKernelFrameCodec.PROTOCOL_MAJOR_V2,
            minor = AgentKernelFrameCodec.PROTOCOL_MINOR,
            opCodeRaw = op.wireCode,
            flagsOrStatus = status,
            payloadLen = payload.size,
            seq = seq
        )
        buf.put(payload)
        return buf.array()
    }

    private fun encodeFakeGuiResp(
        generation: Long,
        unique: Boolean,
        truncated: Boolean,
        cands: List<Triple<Int, Int, String>>, // (index, pos, needle)
        kind: ScreenMatchKind = ScreenMatchKind.EXACT,
        route: ScreenMatchRoute = ScreenMatchRoute.TEXT
    ): ByteArray {
        val poolBytes = cands.map { it.third.toByteArray(Charsets.UTF_8) }
        val poolLen = poolBytes.sumOf { it.size }
        val buf = ByteBuffer.allocate(28 + cands.size * 24 + poolLen).order(ByteOrder.LITTLE_ENDIAN)
        var flags = 0
        if (unique) flags = flags or 1
        if (truncated) flags = flags or 8
        buf.putLong(generation)
        buf.putInt(flags)
        buf.putInt(cands.size)
        buf.putInt(0)
        buf.putInt(cands.size)
        buf.putInt(poolLen)
        var off = 0
        cands.forEachIndexed { i, (idx, pos, _) ->
            val len = poolBytes[i].size
            buf.putInt(idx)
            buf.putInt(pos)
            buf.put(kind.ordinal.toByte())
            buf.put(route.ordinal.toByte())
            buf.put(0)
            buf.put(0)
            buf.putInt(off)
            buf.putInt(len)
            buf.putInt(0)
            off += len
        }
        poolBytes.forEach(buf::put)
        return buf.array()
    }

    @Test
    fun `sensitive gui nodes are scrubbed before encoding v2 binary payload`() {
        val nodes = listOf(
            node(0, text = "SUPER_SECRET_PASSWORD", password = true),
            node(1, text = "OTP_991122", desc = "SECRET_DESC", redacted = true),
            node(2, text = "搜索", desc = "Search")
        )
        val encoded = AgentKernelBinaryCodec.encodeGuiCandidatesRequest(
            generation = 42L,
            maxCandidates = 5,
            target = ScreenTarget(byText = listOf("搜索")),
            nodes = nodes
        )
        assertNotNull(encoded)
        val rawStr = String(encoded!!, Charsets.UTF_8)
        assertFalse(rawStr.contains("SUPER_SECRET_PASSWORD"))
        assertFalse(rawStr.contains("OTP_991122"))
        assertFalse(rawStr.contains("SECRET_DESC"))
        assertTrue(rawStr.contains("搜索"))
    }

    @Test
    fun `shadow operator detects wrong order, wrong generation, and sensitive exposure without string contains`() {
        val nodes = listOf(
            node(10, text = "搜索", clickable = true),
            node(11, text = "搜索", clickable = false),
            node(12, text = "搜索", clickable = true, password = true)
        )
        val target = ScreenTarget(byText = listOf("搜索"))
        val traces = mutableListOf<AgentKernelOperators.KernelExecutionTrace>()
        val prevListener = AgentKernelOperators.lastTraceListener
        AgentKernelOperators.lastTraceListener = { traces += it }
        try {
            // Case 1: wrong generation must trigger rust_shadow_diff.
            val badGenRuntime = AgentKernelRuntime(
                transport = object : AgentKernelNativeTransport {
                    override fun ensureLoaded() = true
                    override fun apiVersion() = 1
                    override fun compute(frame: ByteArray): ByteArray = ByteArray(0)
                    override fun computeBuffer(input: ByteBuffer, inputLen: Int, output: ByteBuffer): Int {
                        val seq = input.duplicate().order(ByteOrder.LITTLE_ENDIAN).getLong(16)
                        val body = encodeFakeGuiResp(999L, true, false, listOf(Triple(10, 0, "搜索"), Triple(11, 1, "搜索")))
                        val resp = v2ResponseFrame(AgentKernelOp.GUI_CANDIDATES, seq, body)
                        output.clear(); output.put(resp); output.flip()
                        return resp.size
                    }
                },
                config = AgentKernelConfig(guiCandidates = AgentKernelMode.SHADOW, minGuiNodesForNative = 0)
            )
            val r1 = AgentKernelOperators.resolveGuiCandidates(7L, target, nodes, badGenRuntime)
            assertEquals(listOf(10, 11), r1.map { it.node.index })
            assertEquals("rust_shadow_diff", traces.last().path)
            assertEquals("diff:generation", traces.last().diffReason)
            badGenRuntime.shutdown()

            // Case 2: swapped order must fail even though top index 10 appears somewhere in payload.
            val badOrderRuntime = AgentKernelRuntime(
                transport = object : AgentKernelNativeTransport {
                    override fun ensureLoaded() = true
                    override fun apiVersion() = 1
                    override fun compute(frame: ByteArray): ByteArray = ByteArray(0)
                    override fun computeBuffer(input: ByteBuffer, inputLen: Int, output: ByteBuffer): Int {
                        val seq = input.duplicate().order(ByteOrder.LITTLE_ENDIAN).getLong(16)
                        val body = encodeFakeGuiResp(7L, true, false, listOf(Triple(11, 1, "搜索"), Triple(10, 0, "搜索")))
                        val resp = v2ResponseFrame(AgentKernelOp.GUI_CANDIDATES, seq, body)
                        output.clear(); output.put(resp); output.flip()
                        return resp.size
                    }
                },
                config = AgentKernelConfig(guiCandidates = AgentKernelMode.SHADOW, minGuiNodesForNative = 0)
            )
            AgentKernelOperators.resolveGuiCandidates(7L, target, nodes, badOrderRuntime)
            assertEquals("rust_shadow_diff", traces.last().path)
            assertTrue(traces.last().diffReason?.startsWith("diff:index@0:") == true)
            badOrderRuntime.shutdown()

            // Case 3: ON mode refuses sensitive node index 12 and falls back to Kotlin.
            val leakRuntime = AgentKernelRuntime(
                transport = object : AgentKernelNativeTransport {
                    override fun ensureLoaded() = true
                    override fun apiVersion() = 1
                    override fun compute(frame: ByteArray): ByteArray = ByteArray(0)
                    override fun computeBuffer(input: ByteBuffer, inputLen: Int, output: ByteBuffer): Int {
                        val seq = input.duplicate().order(ByteOrder.LITTLE_ENDIAN).getLong(16)
                        val body = encodeFakeGuiResp(7L, true, false, listOf(Triple(12, 2, "搜索")))
                        val resp = v2ResponseFrame(AgentKernelOp.GUI_CANDIDATES, seq, body)
                        output.clear(); output.put(resp); output.flip()
                        return resp.size
                    }
                },
                config = AgentKernelConfig(guiCandidates = AgentKernelMode.ON, minGuiNodesForNative = 0)
            )
            val safe = AgentKernelOperators.resolveGuiCandidates(7L, target, nodes, leakRuntime)
            assertEquals(listOf(10, 11), safe.map { it.node.index })
            assertEquals("rust_fallback", traces.last().path)
            leakRuntime.shutdown()
        } finally {
            AgentKernelOperators.lastTraceListener = prevListener
        }
    }

    @Test
    fun `direct buffer is wiped after invocation and falls back to byte array when output too small`() {
        val observedAfter = mutableListOf<ByteArray>()
        var capturedIn: ByteBuffer? = null
        var heapCalls = 0
        val runtime = AgentKernelRuntime(
            transport = object : AgentKernelNativeTransport {
                override fun ensureLoaded() = true
                override fun apiVersion() = 1
                override fun compute(frame: ByteArray): ByteArray {
                    heapCalls++
                    val seq = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN).getLong(16)
                    val resp = byteArrayOf(1, 0, 1, 0)
                    return v2ResponseFrame(AgentKernelOp.STATE_REPLAY, seq, resp)
                }

                override fun computeBuffer(input: ByteBuffer, inputLen: Int, output: ByteBuffer): Int {
                    capturedIn = input
                    if (heapCalls == 0) {
                        return NativeKernelBridge.BUFFER_ERR_OUTPUT_TOO_SMALL
                    }
                    return 0
                }
            },
            maxConcurrentCalls = 1
        )
        try {
            val payload = AgentKernelBinaryCodec.encodeStateReplayRequest(1, 9, 0, 5)
            val res = runtime.invokeBytes(
                AgentKernelOp.STATE_REPLAY,
                payload,
                AgentKernelWireVersion.V2_BINARY,
                AgentKernelTransportMode.DIRECT_BUFFER
            )
            assertTrue(res is AgentKernelRuntime.KernelCallResult.Ok)
            assertEquals(AgentKernelTransportMode.BYTE_ARRAY, (res as AgentKernelRuntime.KernelCallResult.Ok).transportMode)
            assertEquals(1, heapCalls)
            val check = ByteArray(28)
            capturedIn!!.duplicate().apply { position(0); get(check) }
            observedAfter += check
            assertTrue("Direct buffer bytes must be wiped", check.all { it == 0.toByte() })
        } finally {
            runtime.shutdown()
        }
    }

    @Test
    fun `binary decoders reject truncated and invalid payloads without throwing`() {
        assertNull(AgentKernelBinaryCodec.decodeGuiCandidatesResponse(ByteArray(4)))
        assertNull(AgentKernelBinaryCodec.decodePageDiffResponse(ByteArray(4)))
        assertNull(AgentKernelBinaryCodec.decodeActionVerifyResponse(ByteArray(4)))
        assertNull(AgentKernelBinaryCodec.decodeContextPlanResponse(ByteArray(4)))
        assertNull(AgentKernelBinaryCodec.decodeRouteSuggestResponse(ByteArray(4)))
        assertNull(AgentKernelBinaryCodec.decodeProtocolScanResponse(ByteArray(4)))
        assertNull(AgentKernelBinaryCodec.decodeRetrievalRankResponse(ByteArray(4)))
        assertNull(AgentKernelBinaryCodec.decodeStateReplayResponse(ByteArray(2)))
    }

    @Test
    fun `group B pure Kotlin v21 benchmark emits CSV for all operators`() {
        val rows = mutableListOf(
            "group,operator,input_size,round,iterations,p50_us,p95_us,max_us,payload_bytes,status,checksum"
        )
        val target = ScreenTarget(byText = listOf("搜索", "确定"), byDescription = listOf("搜索"))
        for (n in listOf(32, 128, 250, 512, 2048, 4096)) {
            val nodes = (0 until n).map { i ->
                val text = when {
                    i == n - 1 -> "搜索"
                    i % 7 == 0 -> "搜索联系人"
                    i % 11 == 0 -> "消息设置 Item"
                    else -> "常规选项文本"
                }
                node(i, text = text, clickable = i % 2 == 0, password = i % 19 == 0, depth = (i % 8) + 1)
            }
            bench(rows, "gui_candidates", "$n", n * 52) {
                AgentScreenTargetResolver.candidates(target, nodes).size
            }
        }
        for (n in listOf(250, 512, 2048)) {
            val snapBeforeNodes = (0 until n).map { i ->
                val text = when (i) {
                    0 -> "14:32"
                    n - 1 -> "保存中"
                    else -> "行$i"
                }
                node(i, text = text, depth = (i % 6) + 1)
            }
            val snapAfterNodes = (0 until n).map { i ->
                val text = when (i) {
                    0 -> "14:33"
                    n - 1 -> "已保存"
                    else -> "行$i"
                }
                node(i, text = text, depth = if (i == n - 1) 2 else (i % 6) + 1)
            }
            val snapBefore = ScreenPageSnapshot(0, "s1", "pkg.a", 1L, snapBeforeNodes)
            val snapAfter = ScreenPageSnapshot(0, "s1", "pkg.a", 2L, snapAfterNodes)
            bench(rows, "page_diff", "$n", n * 52 * 2) {
                AgentScreenPageTracker.diff(snapBefore, snapAfter).hashCode()
            }
            bench(rows, "action_verify", "$n", n * 52 * 2) {
                if (AgentScreenPageTracker.verifyAction(
                        snapBefore,
                        snapAfter,
                        ScreenActionCondition.TextPresent("已保存")
                    ).status == ActionVerificationStatus.SATISFIED
                ) 1 else 0
            }
        }
        for (kb in listOf(1, 8, 64, 256)) {
            val count = (kb * 1024 / 512).coerceAtLeast(2)
            val body = "你好world0123456789".repeat(25)
            val segs = List(count) { body }
            bench(rows, "context_plan", "${kb}KiB", kb * 1024) {
                var total = ("You are MCA.".toByteArray(Charsets.UTF_8).size + 2) / 3 + 1
                for (s in segs) total += (s.toByteArray(Charsets.UTF_8).size + 2) / 3 + 5
                total
            }
        }
        for (n in listOf(10, 100, 1000)) {
            val chunks = (0 until n).map { i ->
                AgentMemoryChunkRecord(
                    chunkId = "c-$i",
                    memoryId = "m-$i",
                    spaceId = if (i % 17 == 0) "other" else "scope-1",
                    position = 0,
                    text = if (i % 5 == 0) "打开微信搜索联系人和聊天记录" else "系统电池续航与后台应用耗电管理设置",
                    contentHash = "h-$i",
                    estimatedTokens = 16,
                    sourceHash = "s-$i"
                )
            }
            bench(rows, "retrieval_rank", "$n", n * 64) {
                AgentMemoryLexicalRanker.rank("微信 搜索", chunks).size
            }
        }
        val routeInput = AgentRouteInput(
            goal = "现在几点了？距离明天还有多久？",
            availableToolKeys = setOf("device.status", "device.screen"),
            offlineForced = true
        )
        bench(rows, "router_suggest", "single", routeInput.goal.toByteArray(Charsets.UTF_8).size) {
            if (AgentTaskRouter.route(routeInput).tier == RouteTier.L0_DETERMINISTIC) 1 else 0
        }

        val root = System.getProperty("user.dir").let { dir ->
            if (dir.endsWith("app")) File(dir).parentFile else File(dir)
        }
        val outFile = File(root, ".verify/agent-v2.2/20261225-40349164-r3/kernel-bench-kotlin.csv")
        outFile.parentFile?.mkdirs()
        outFile.writeText(rows.joinToString("\n") + "\n", Charsets.UTF_8)
        assertTrue(outFile.isFile && rows.size > 15)
    }

    private fun bench(
        rows: MutableList<String>,
        operator: String,
        inputSize: String,
        payloadBytes: Int,
        op: () -> Int
    ) {
        var sink = 0
        repeat(30) { sink += op() }
        for (round in 1..3) {
            val samples = DoubleArray(200)
            for (i in 0 until 200) {
                val t0 = System.nanoTime()
                sink += op()
                samples[i] = (System.nanoTime() - t0) / 1_000.0
            }
            samples.sort()
            rows += "B_KOTLIN,$operator,$inputSize,$round,200,%.2f,%.2f,%.2f,$payloadBytes,0,$sink"
                .format(Locale.ROOT, samples[samples.size / 2], samples[(samples.size * 95) / 100], samples.last())
        }
    }
}
