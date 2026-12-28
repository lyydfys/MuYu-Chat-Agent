package com.muyuchat.mca.agent.kernel

import com.muyuchat.core.dsh.a11y.policy.A11yLimits
import com.muyuchat.core.dsh.a11y.policy.A11yNode
import com.muyuchat.core.dsh.a11y.policy.A11yNodeRef
import com.muyuchat.core.dsh.a11y.policy.A11yRect
import com.muyuchat.mca.agent.memory.AgentMemoryChunkRecord
import com.muyuchat.mca.agent.memory.AgentMemoryLexicalRanker
import com.muyuchat.mca.agent.routing.AgentRouteInput
import com.muyuchat.mca.agent.tools.AgentScreenPageTracker
import com.muyuchat.mca.agent.tools.AgentScreenTargetResolver
import com.muyuchat.mca.agent.tools.ScreenActionCondition
import com.muyuchat.mca.agent.tools.ScreenPageDiffResult
import com.muyuchat.mca.agent.tools.ScreenPageSnapshot
import com.muyuchat.mca.agent.tools.ScreenTarget
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * JVM unit tests verifying adaptive input-size threshold routing, `ALL_OFF` production defaults,
 * fallback safety when native is unavailable/corrupt, non-winning operator exclusion, and
 * zero-PII diagnostic counters for the 4 winning MCA Agent 2.6 Rust Kernel V2 operators.
 */
class AgentKernelThresholdPolicyTest {

    private val winningFourOps = setOf(
        AgentKernelOp.GUI_CANDIDATES,
        AgentKernelOp.PAGE_DIFF,
        AgentKernelOp.ACTION_VERIFY,
        AgentKernelOp.RETRIEVAL_RANK
    )

    private val nonWinningOps = setOf(
        AgentKernelOp.CONTEXT_PLAN,
        AgentKernelOp.ROUTE_SUGGEST,
        AgentKernelOp.PROTOCOL_SCAN,
        AgentKernelOp.STATE_REPLAY
    )

    /**
     * Proposed Group F (measured adaptive optimal) config derived from v2.5 ARM64 CSV:
     * - `GUI_CANDIDATES`: >= 128 nodes (64 warm Kotlin 418us beats D 520us; 128 wins 1.92x)
     * - `PAGE_DIFF`: >= 128 combined `before + after` (>= 64/page; 64/page wins 3.0-4.1x, P95 -78.6%)
     * - `ACTION_VERIFY`: >= 128 combined `before + after` (>= 64/page; 64/page wins 1.82x, P95 -40.0%)
     * - `RETRIEVAL_RANK`: >= 48 candidates (16 regresses P95 +15.9% vs warm Kotlin; 64 wins 1.29x)
     * - All non-winning operators strictly `OFF`.
     */
    private val proposedGroupFConfig = AgentKernelConfig.FAST_FOUR_CANDIDATE.copy(
        minGuiNodesForNative = 128,
        minPageDiffNodesForNative = 128,
        minActionVerifyNodesForNative = 128,
        minRetrievalCandidatesForNative = 48,
        minProtocolBytesForNative = 16_384,
        minContextBytesForNative = 65_536
    )

    @Before
    fun setUp() {
        AgentKernelOperators.resetStats()
    }

    @Test
    fun `ALL_OFF stays default and routes 100 percent of calls to Kotlin even for large inputs`() {
        assertEquals(AgentKernelConfig.ALL_OFF, AgentKernelConfig())
        val nativeCalls = AtomicInteger(0)
        val runtime = AgentKernelRuntime(
            transport = countingTransport(nativeCalls, loaded = true),
            config = AgentKernelConfig.ALL_OFF,
            telemetry = AgentKernelTelemetry(16)
        )
        val traces = mutableListOf<AgentKernelOperators.KernelExecutionTrace>()
        val prevListener = AgentKernelOperators.lastTraceListener
        AgentKernelOperators.lastTraceListener = { traces += it }
        try {
            for (op in AgentKernelOp.entries) {
                assertEquals("op=$op must default OFF", AgentKernelMode.OFF, runtime.modeFor(op))
            }
            val guiNodes = makeGuiNodes(1024)
            val before = ScreenPageSnapshot(0, "s1", "pkg.a", 1L, makeGuiNodes(512))
            val after = ScreenPageSnapshot(0, "s1", "pkg.a", 2L, makeGuiNodes(512, tail = "已保存"))
            val retrInputs = makeRetrievalInputs(1024)

            AgentKernelOperators.resolveGuiCandidates(1L, ScreenTarget(byText = listOf("搜索")), guiNodes, runtime)
            AgentKernelOperators.diffPages(before, after, false, runtime)
            AgentKernelOperators.verifyAction(before, after, ScreenActionCondition.TextPresent("已保存"), false, runtime)
            assertNull(AgentKernelOperators.rankRetrieval("scope-main", "微信 搜索", 5, emptyList(), retrInputs, runtime = runtime))
            assertNull(AgentKernelOperators.scanProtocol("{\"kind\":\"final\",\"text\":\"${"x".repeat(4096)}\"}", true, runtime))
            assertNull(
                AgentKernelOperators.planContext(
                    AgentKernelBinaryCodec.ContextPlanRequest(
                        systemPrompt = "sys",
                        userGoal = "goal",
                        segments = listOf(AgentKernelBinaryCodec.ContextSegmentInput("u1", "user", "a".repeat(8192)))
                    ),
                    runtime
                )
            )
            AgentKernelOperators.routeTask(AgentRouteInput(goal = "现在几点了"), runtime)
            assertNull(AgentKernelOperators.replayTransition(0, 0, 0, 1, runtime))

            assertEquals("ALL_OFF must trigger zero JNI calls", 0, nativeCalls.get())
            assertEquals("ALL_OFF must record zero telemetry", 0, runtime.telemetry.size())
            assertTrue(traces.all { it.path == AgentKernelOperators.PATH_KOTLIN })
        } finally {
            AgentKernelOperators.lastTraceListener = prevListener
            runtime.shutdown()
        }
    }

    @Test
    fun `non winning operators stay OFF in ALL_OFF, FAST_FOUR_CANDIDATE, ADAPTIVE_CANDIDATE, and proposed Group F`() {
        val configs = listOf(
            "ALL_OFF" to AgentKernelConfig.ALL_OFF,
            "FAST_FOUR_CANDIDATE" to AgentKernelConfig.FAST_FOUR_CANDIDATE,
            "ADAPTIVE_CANDIDATE" to AgentKernelConfig.ADAPTIVE_CANDIDATE,
            "PROPOSED_GROUP_F" to proposedGroupFConfig
        )
        for ((name, cfg) in configs) {
            for (op in nonWinningOps) {
                assertEquals("$name must keep non-winning op $op OFF", AgentKernelMode.OFF, cfg.modeFor(op))
            }
            if (name != "ALL_OFF") {
                for (op in winningFourOps) {
                    assertEquals("$name must enable winning op $op ON", AgentKernelMode.ON, cfg.modeFor(op))
                }
            }
        }
    }

    @Test
    fun `current ADAPTIVE_CANDIDATE routes below threshold to Kotlin and at or above threshold to eligible Rust path`() {
        val cfg = AgentKernelConfig.ADAPTIVE_CANDIDATE
        assertEquals(128, cfg.minGuiNodesForNative)
        assertEquals(256, cfg.minPageDiffNodesForNative)
        assertEquals(256, cfg.minActionVerifyNodesForNative)
        assertEquals(32, cfg.minRetrievalCandidatesForNative)

        val nativeCalls = AtomicInteger(0)
        val runtime = AgentKernelRuntime(
            transport = countingTransport(nativeCalls, loaded = true),
            config = cfg,
            telemetry = AgentKernelTelemetry(32)
        )
        val traces = mutableListOf<AgentKernelOperators.KernelExecutionTrace>()
        val prevListener = AgentKernelOperators.lastTraceListener
        AgentKernelOperators.lastTraceListener = { traces += it }
        try {
            // Below threshold -> strictly Kotlin, zero JNI calls.
            AgentKernelOperators.resolveGuiCandidates(1L, ScreenTarget(byText = listOf("搜索")), makeGuiNodes(127), runtime)
            assertEquals(AgentKernelOperators.PATH_KOTLIN, traces.last().path)

            // Asymmetric combined node count: 200 + 55 = 255 < 256 -> Kotlin.
            val b200 = ScreenPageSnapshot(0, "s1", "pkg.a", 1L, makeGuiNodes(200))
            val a55 = ScreenPageSnapshot(0, "s1", "pkg.a", 2L, makeGuiNodes(55, tail = "已保存"))
            AgentKernelOperators.diffPages(b200, a55, false, runtime)
            assertEquals(AgentKernelOperators.PATH_KOTLIN, traces.last().path)
            AgentKernelOperators.verifyAction(b200, a55, ScreenActionCondition.TextPresent("已保存"), false, runtime)
            assertEquals(AgentKernelOperators.PATH_KOTLIN, traces.last().path)

            assertNull(
                AgentKernelOperators.rankRetrieval(
                    "scope-main", "微信", 5, emptyList(), makeRetrievalInputs(31), runtime = runtime
                )
            )
            assertEquals(AgentKernelOperators.PATH_KOTLIN, traces.last().path)
            assertEquals(0, nativeCalls.get())

            // Exactly at threshold -> eligible Rust path attempted (counts JNI call).
            val beforeCalls = nativeCalls.get()
            AgentKernelOperators.resolveGuiCandidates(1L, ScreenTarget(byText = listOf("搜索")), makeGuiNodes(128), runtime)
            assertEquals(beforeCalls + 1, nativeCalls.get())

            val a56 = ScreenPageSnapshot(0, "s1", "pkg.a", 2L, makeGuiNodes(56, tail = "已保存"))
            AgentKernelOperators.diffPages(b200, a56, false, runtime)
            assertEquals(beforeCalls + 2, nativeCalls.get())
            AgentKernelOperators.verifyAction(b200, a56, ScreenActionCondition.TextPresent("已保存"), false, runtime)
            assertEquals(beforeCalls + 3, nativeCalls.get())

            AgentKernelOperators.rankRetrieval(
                "scope-main", "微信", 5, emptyList(), makeRetrievalInputs(32), runtime = runtime
            )
            assertEquals(beforeCalls + 4, nativeCalls.get())
        } finally {
            AgentKernelOperators.lastTraceListener = prevListener
            runtime.shutdown()
        }
    }

    @Test
    fun `proposed Group F thresholds route small inputs to Kotlin and proven winning sizes to Rust`() {
        val nativeCalls = AtomicInteger(0)
        val runtime = AgentKernelRuntime(
            transport = countingTransport(nativeCalls, loaded = true),
            config = proposedGroupFConfig.copy(circuitBreakerThreshold = 100),
            telemetry = AgentKernelTelemetry(32)
        )
        val traces = mutableListOf<AgentKernelOperators.KernelExecutionTrace>()
        val prevListener = AgentKernelOperators.lastTraceListener
        AgentKernelOperators.lastTraceListener = { traces += it }
        try {
            // Small inputs (below Group F thresholds) -> 100% Kotlin, 0 native calls.
            AgentKernelOperators.resolveGuiCandidates(1L, ScreenTarget(byText = listOf("搜索")), makeGuiNodes(64), runtime)
            AgentKernelOperators.resolveGuiCandidates(1L, ScreenTarget(byText = listOf("搜索")), makeGuiNodes(127), runtime)

            val b32 = ScreenPageSnapshot(0, "s1", "pkg.a", 1L, makeGuiNodes(32))
            val a32 = ScreenPageSnapshot(0, "s1", "pkg.a", 2L, makeGuiNodes(32, tail = "已保存"))
            AgentKernelOperators.diffPages(b32, a32, false, runtime)
            AgentKernelOperators.verifyAction(b32, a32, ScreenActionCondition.TextPresent("已保存"), false, runtime)

            val b63 = ScreenPageSnapshot(0, "s1", "pkg.a", 1L, makeGuiNodes(63))
            val a64 = ScreenPageSnapshot(0, "s1", "pkg.a", 2L, makeGuiNodes(64, tail = "已保存"))
            AgentKernelOperators.diffPages(b63, a64, false, runtime)
            AgentKernelOperators.verifyAction(b63, a64, ScreenActionCondition.TextPresent("已保存"), false, runtime)

            assertNull(
                AgentKernelOperators.rankRetrieval(
                    "scope-main", "微信", 5, emptyList(), makeRetrievalInputs(16), runtime = runtime
                )
            )
            assertNull(
                AgentKernelOperators.rankRetrieval(
                    "scope-main", "微信", 5, emptyList(), makeRetrievalInputs(47), runtime = runtime
                )
            )
            assertEquals("Below Group F thresholds must incur 0 JNI calls", 0, nativeCalls.get())
            assertTrue(traces.all { it.path == AgentKernelOperators.PATH_KOTLIN })

            // Exact Group F crossover sizes -> enter Rust path.
            AgentKernelOperators.resolveGuiCandidates(1L, ScreenTarget(byText = listOf("搜索")), makeGuiNodes(128), runtime)
            val b64 = ScreenPageSnapshot(0, "s1", "pkg.a", 1L, makeGuiNodes(64))
            AgentKernelOperators.diffPages(b64, a64, false, runtime)
            AgentKernelOperators.verifyAction(b64, a64, ScreenActionCondition.TextPresent("已保存"), false, runtime)
            AgentKernelOperators.rankRetrieval(
                "scope-main", "微信", 5, emptyList(), makeRetrievalInputs(48), runtime = runtime
            )
            assertEquals(4, nativeCalls.get())
        } finally {
            AgentKernelOperators.lastTraceListener = prevListener
            runtime.shutdown()
        }
    }

    @Test
    fun `GUI_CANDIDATES upper bound MAX_GUI_NODES routes oversize snapshots cleanly to Kotlin`() {
        val nativeCalls = AtomicInteger(0)
        val runtime = AgentKernelRuntime(
            transport = countingTransport(nativeCalls, loaded = true),
            config = proposedGroupFConfig,
            telemetry = AgentKernelTelemetry(16)
        )
        try {
            val oversize = makeGuiNodes(AgentKernelFrameCodec.MAX_GUI_NODES + 1)
            val expected = AgentScreenTargetResolver.candidates(ScreenTarget(byText = listOf("搜索")), oversize)
                .map { it.node.index }
            val got = AgentKernelOperators.resolveGuiCandidates(
                1L, ScreenTarget(byText = listOf("搜索")), oversize, runtime
            ).map { it.node.index }
            assertEquals(expected, got)
            assertEquals(0, nativeCalls.get())
        } finally {
            runtime.shutdown()
        }
    }

    @Test
    fun `unavailable native library falls back cleanly to Kotlin for all four operators`() {
        val runtime = AgentKernelRuntime(
            transport = countingTransport(AtomicInteger(0), loaded = false),
            config = proposedGroupFConfig.copy(
                minGuiNodesForNative = 0,
                minPageDiffNodesForNative = 0,
                minActionVerifyNodesForNative = 0,
                minRetrievalCandidatesForNative = 0
            ),
            telemetry = AgentKernelTelemetry(32)
        )
        try {
            val guiNodes = makeGuiNodes(128)
            val target = ScreenTarget(byText = listOf("搜索"))
            val expectedGui = AgentScreenTargetResolver.candidates(target, guiNodes).map { it.node.index }
            val before = ScreenPageSnapshot(0, "s1", "pkg.a", 1L, makeGuiNodes(64))
            val after = ScreenPageSnapshot(0, "s1", "pkg.a", 2L, makeGuiNodes(64, tail = "已保存"))
            val expectedDiff = AgentScreenPageTracker.diff(before, after, false) as ScreenPageDiffResult.Diff
            val expectedVerify = AgentScreenPageTracker.verifyAction(
                before, after, ScreenActionCondition.TextPresent("已保存"), false
            )
            val retrInputs = makeRetrievalInputs(64)
            val chunks = retrInputs.mapIndexed { i, it ->
                AgentMemoryChunkRecord("c-$i", it.id, it.scopeToken, 0, it.text, "h-$i", 8, "s-$i")
            }
            val expectedIds = AgentMemoryLexicalRanker.rank("微信", chunks).take(5).map { it.chunk.memoryId }

            assertEquals(
                expectedGui,
                AgentKernelOperators.resolveGuiCandidates(1L, target, guiNodes, runtime).map { it.node.index }
            )
            val gotDiff = AgentKernelOperators.diffPages(before, after, false, runtime) as ScreenPageDiffResult.Diff
            assertEquals(expectedDiff.afterSignature, gotDiff.afterSignature)
            val gotVerify = AgentKernelOperators.verifyAction(
                before, after, ScreenActionCondition.TextPresent("已保存"), false, runtime
            )
            assertEquals(expectedVerify.status, gotVerify.status)
            assertNull(AgentKernelOperators.rankRetrieval("scope-main", "微信", 5, emptyList(), retrInputs, runtime = runtime))
            assertEquals(expectedIds, AgentMemoryLexicalRanker.rank("微信", chunks).take(5).map { it.chunk.memoryId })

            // After library_unavailable, operators trip OFF and no unhandled error occurs.
            val diag = AgentKernelDiagnostics.snapshot(runtime)
            assertFalse(diag.loaded)
            assertEquals(AgentKernelOp.entries.size, diag.trippedOperators.size)
        } finally {
            runtime.shutdown()
        }
    }

    @Test
    fun `corrupt retrieval response falls back cleanly and diagnostics tracks zero PII counters`() {
        val secretQuery = "SECRET_PRIVATE_MEMORY_TOKEN"
        val runtime = AgentKernelRuntime(
            transport = v2RespondingTransport { _, _ ->
                // Return unauthorized/corrupt retrieval response payload (empty invalid bytes).
                byteArrayOf(0x01, 0x02, 0x03)
            },
            config = AgentKernelConfig.ALL_OFF.copy(
                retrievalRank = AgentKernelMode.ON,
                minRetrievalCandidatesForNative = 0,
                circuitBreakerThreshold = 3
            ),
            telemetry = AgentKernelTelemetry(16)
        )
        try {
            val got = AgentKernelOperators.rankRetrieval(
                "scope-main", secretQuery, 5, emptyList(), makeRetrievalInputs(64), runtime = runtime
            )
            assertNull(got)
            val diag = AgentKernelDiagnostics.snapshot(runtime)
            val retr = diag.operators.first { it.op == AgentKernelOp.RETRIEVAL_RANK }
            assertEquals(1L, retr.totalCalls)
            assertEquals(1L, retr.rustFallback)
            assertEquals(0L, retr.rustOnAdopted)
            val json = AgentKernelDiagnostics.formatJson(diag)
            assertFalse(json.contains(secretQuery))
            assertFalse(json.contains("微信"))
        } finally {
            runtime.shutdown()
        }
    }

    @Test
    fun `STATE_REPLAY remains shadow only and independent pageDiff actionVerify flags do not leak`() {
        val cfg = AgentKernelConfig(
            pageDiffAndVerify = AgentKernelMode.OFF,
            pageDiff = AgentKernelMode.ON,
            actionVerify = AgentKernelMode.OFF,
            stateReplay = AgentKernelMode.ON
        )
        assertEquals(AgentKernelMode.ON, cfg.modeFor(AgentKernelOp.PAGE_DIFF))
        assertEquals(AgentKernelMode.OFF, cfg.modeFor(AgentKernelOp.ACTION_VERIFY))
        assertEquals(AgentKernelMode.SHADOW, cfg.modeFor(AgentKernelOp.STATE_REPLAY))

        val singleVerify = AgentKernelConfig.singleOpOn(AgentKernelOp.ACTION_VERIFY)
        assertEquals(AgentKernelMode.OFF, singleVerify.modeFor(AgentKernelOp.PAGE_DIFF))
        assertEquals(AgentKernelMode.ON, singleVerify.modeFor(AgentKernelOp.ACTION_VERIFY))
    }

    @Test
    fun `valid mocked Rust response adopts ON result and skips Kotlin fallback`() {
        val runtime = AgentKernelRuntime(
            transport = v2RespondingTransport { op, _ ->
                if (op == AgentKernelOp.PAGE_DIFF) {
                    val buf = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
                    buf.putInt(1) // pageChanged only
                    buf.putLong(0x0000_0000_0000_0011L)
                    buf.putLong(0x0000_0000_0000_0022L)
                    buf.putInt(0); buf.putInt(0); buf.putInt(0)
                    buf.array()
                } else {
                    ByteArray(0)
                }
            },
            config = proposedGroupFConfig
        )
        try {
            val b = ScreenPageSnapshot(0, "s1", "pkg.a", 1L, makeGuiNodes(64))
            val a = ScreenPageSnapshot(0, "s1", "pkg.a", 2L, makeGuiNodes(64, tail = "新行"))
            val res = AgentKernelOperators.diffPages(b, a, false, runtime) as ScreenPageDiffResult.Diff
            assertEquals("0000000000000011", res.beforeSignature)
            assertEquals("0000000000000022", res.afterSignature)
            val stats = AgentKernelOperators.statsSnapshot().getValue(AgentKernelOp.PAGE_DIFF)
            assertEquals(1L, stats.rustOnAdopted)
            assertEquals(0L, stats.kotlinOnly)
            assertEquals(0L, stats.rustFallback)
        } finally {
            runtime.shutdown()
        }
    }

    private fun countingTransport(
        calls: AtomicInteger,
        loaded: Boolean
    ): AgentKernelNativeTransport = object : AgentKernelNativeTransport {
        override fun ensureLoaded(): Boolean = loaded
        override fun apiVersion(): Int = NativeKernelBridge.EXPECTED_API_VERSION
        override fun compute(frame: ByteArray): ByteArray {
            calls.incrementAndGet()
            return byteArrayOf(1, 2, 3, 4)
        }

        override fun computeBuffer(input: ByteBuffer, inputLen: Int, output: ByteBuffer): Int {
            calls.incrementAndGet()
            return 0
        }
    }

    private fun v2RespondingTransport(
        respond: (AgentKernelOp, ByteBuffer) -> ByteArray
    ): AgentKernelNativeTransport = object : AgentKernelNativeTransport {
        override fun ensureLoaded(): Boolean = true
        override fun apiVersion(): Int = NativeKernelBridge.EXPECTED_API_VERSION
        override fun compute(frame: ByteArray): ByteArray = wrap(ByteBuffer.wrap(frame))
        override fun computeBuffer(input: ByteBuffer, inputLen: Int, output: ByteBuffer): Int {
            val frame = wrap(input.duplicate())
            output.clear()
            output.put(frame)
            output.flip()
            return frame.size
        }

        private fun wrap(dup: ByteBuffer): ByteArray {
            dup.order(ByteOrder.LITTLE_ENDIAN)
            val op = AgentKernelOp.fromWireCode(dup.getShort(8).toInt() and 0xFFFF)!!
            val seq = dup.getLong(16)
            val payload = respond(op, dup)
            val out = ByteBuffer.allocate(AgentKernelFrameCodec.HEADER_LEN + payload.size)
                .order(ByteOrder.LITTLE_ENDIAN)
            AgentKernelFrameCodec.writeHeader(
                buf = out,
                major = AgentKernelFrameCodec.PROTOCOL_MAJOR_V2,
                minor = AgentKernelFrameCodec.PROTOCOL_MINOR,
                opCodeRaw = op.wireCode,
                flagsOrStatus = 0,
                payloadLen = payload.size,
                seq = seq
            )
            out.put(payload)
            return out.array()
        }
    }

    private fun makeGuiNodes(n: Int, tail: String = "搜索"): List<A11yNode> = (0 until n).map { i ->
        A11yNode(
            index = i,
            depth = (i % 6) + 1,
            text = if (i == n - 1) tail else "常规文本 $i",
            desc = "",
            cls = "android.widget.TextView",
            rect = A11yRect(0, (i % 30) * 32, 200, 32),
            clickable = i % 2 == 0,
            input = false,
            checked = false,
            selected = false,
            scrollable = false,
            password = false,
            redacted = false,
            ref = A11yNodeRef(1L, i % A11yLimits.MAX_NODES)
        )
    }

    private fun makeRetrievalInputs(n: Int): List<AgentKernelBinaryCodec.RetrievalCandidateInput> =
        (0 until n).map { i ->
            AgentKernelBinaryCodec.RetrievalCandidateInput(
                id = "mem-${i.toString().padStart(4, '0')}",
                scopeToken = "scope-main",
                text = if (i % 4 == 0) "打开微信搜索联系人" else "电池续航管理",
                authorized = true
            )
        }
}
