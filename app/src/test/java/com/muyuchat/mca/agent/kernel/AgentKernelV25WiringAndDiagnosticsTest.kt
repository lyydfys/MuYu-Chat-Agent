package com.muyuchat.mca.agent.kernel

import com.muyuchat.core.dsh.a11y.policy.A11yLimits
import com.muyuchat.core.dsh.a11y.policy.A11yNode
import com.muyuchat.core.dsh.a11y.policy.A11yNodeRef
import com.muyuchat.core.dsh.a11y.policy.A11yRect
import com.muyuchat.mca.agent.tools.ScreenActionCondition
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
 * Unit tests for Agent 2.5 kernel presets, adaptive input-size threshold gating,
 * `AgentKernelRuntime.applyConfig`, and zero-PII `AgentKernelDiagnostics` formatting.
 */
class AgentKernelV25WiringAndDiagnosticsTest {

    @Before
    fun setUp() {
        AgentKernelOperators.resetStats()
    }

    private fun node(index: Int, text: String = "搜索项 $index"): A11yNode = A11yNode(
        index = index,
        depth = 1,
        text = text,
        desc = "",
        cls = "android.widget.TextView",
        rect = A11yRect(0, index * 32, 200, 32),
        clickable = true,
        input = false,
        checked = false,
        selected = false,
        scrollable = false,
        password = false,
        redacted = false,
        ref = A11yNodeRef(1L, index % A11yLimits.MAX_NODES)
    )

    private fun countingTransport(nativeCalls: AtomicInteger): AgentKernelNativeTransport =
        object : AgentKernelNativeTransport {
            override fun ensureLoaded(): Boolean = true
            override fun apiVersion(): Int = NativeKernelBridge.EXPECTED_API_VERSION
            override fun compute(frame: ByteArray): ByteArray {
                nativeCalls.incrementAndGet()
                return byteArrayOf(1, 2, 3, 4)
            }

            override fun computeBuffer(input: ByteBuffer, inputLen: Int, output: ByteBuffer): Int {
                nativeCalls.incrementAndGet()
                return 0
            }
        }

    @Test
    fun `ALL_OFF and default config keep every operator OFF`() {
        val defaultCfg = AgentKernelConfig()
        assertEquals(AgentKernelConfig.ALL_OFF, defaultCfg)
        for (op in AgentKernelOp.entries) {
            assertEquals(AgentKernelMode.OFF, defaultCfg.modeFor(op))
            assertEquals(AgentKernelMode.OFF, AgentKernelConfig.ALL_OFF.modeFor(op))
        }
        assertEquals(64, defaultCfg.minPageDiffNodesForNative)
        assertEquals(64, defaultCfg.minActionVerifyNodesForNative)
    }

    @Test
    fun `presets configure expected operator modes and pure input thresholds`() {
        for (op in AgentKernelOp.entries) {
            assertEquals(AgentKernelMode.SHADOW, AgentKernelConfig.ALL_SHADOW.modeFor(op))
        }

        val fastFour = AgentKernelConfig.FAST_FOUR_CANDIDATE
        assertEquals(AgentKernelMode.ON, fastFour.modeFor(AgentKernelOp.GUI_CANDIDATES))
        assertEquals(AgentKernelMode.ON, fastFour.modeFor(AgentKernelOp.PAGE_DIFF))
        assertEquals(AgentKernelMode.ON, fastFour.modeFor(AgentKernelOp.ACTION_VERIFY))
        assertEquals(AgentKernelMode.ON, fastFour.modeFor(AgentKernelOp.RETRIEVAL_RANK))
        assertEquals(AgentKernelMode.OFF, fastFour.modeFor(AgentKernelOp.PROTOCOL_SCAN))
        assertEquals(AgentKernelMode.OFF, fastFour.modeFor(AgentKernelOp.CONTEXT_PLAN))
        assertEquals(AgentKernelMode.OFF, fastFour.modeFor(AgentKernelOp.ROUTE_SUGGEST))
        assertEquals(AgentKernelMode.OFF, fastFour.modeFor(AgentKernelOp.STATE_REPLAY))

        val adaptive = AgentKernelConfig.ADAPTIVE_CANDIDATE
        assertEquals(AgentKernelMode.ON, adaptive.modeFor(AgentKernelOp.GUI_CANDIDATES))
        assertEquals(AgentKernelMode.ON, adaptive.modeFor(AgentKernelOp.PAGE_DIFF))
        assertEquals(AgentKernelMode.ON, adaptive.modeFor(AgentKernelOp.ACTION_VERIFY))
        assertEquals(AgentKernelMode.ON, adaptive.modeFor(AgentKernelOp.RETRIEVAL_RANK))
        assertEquals(AgentKernelMode.OFF, adaptive.modeFor(AgentKernelOp.PROTOCOL_SCAN))
        assertEquals(AgentKernelMode.OFF, adaptive.modeFor(AgentKernelOp.CONTEXT_PLAN))
        assertEquals(AgentKernelMode.OFF, adaptive.modeFor(AgentKernelOp.ROUTE_SUGGEST))
        assertEquals(AgentKernelMode.OFF, adaptive.modeFor(AgentKernelOp.STATE_REPLAY))
        assertEquals(128, adaptive.minGuiNodesForNative)
        assertEquals(256, adaptive.minPageDiffNodesForNative)
        assertEquals(256, adaptive.minActionVerifyNodesForNative)
        assertEquals(32, adaptive.minRetrievalCandidatesForNative)
        assertEquals(16_384, adaptive.minProtocolBytesForNative)
        assertEquals(65_536, adaptive.minContextBytesForNative)
    }

    @Test
    fun `singleOpOn isolates target op and caps STATE_REPLAY at SHADOW`() {
        for (target in AgentKernelOp.entries) {
            val cfg = AgentKernelConfig.singleOpOn(target)
            for (op in AgentKernelOp.entries) {
                val expected = when {
                    op != target -> AgentKernelMode.OFF
                    op == AgentKernelOp.STATE_REPLAY -> AgentKernelMode.SHADOW
                    else -> AgentKernelMode.ON
                }
                assertEquals("target=$target op=$op", expected, cfg.modeFor(op))
            }
        }
    }

    @Test
    fun `small inputs stay on PATH_KOTLIN even when operators are ON under adaptive thresholds`() {
        val nativeCalls = AtomicInteger(0)
        val runtime = AgentKernelRuntime(
            transport = countingTransport(nativeCalls),
            config = AgentKernelConfig.ADAPTIVE_CANDIDATE.copy(protocolScan = AgentKernelMode.ON),
            telemetry = AgentKernelTelemetry(16)
        )
        val traces = mutableListOf<AgentKernelOperators.KernelExecutionTrace>()
        val prev = AgentKernelOperators.lastTraceListener
        AgentKernelOperators.lastTraceListener = { traces += it }
        try {
            // GUI_CANDIDATES: 64 < 128
            AgentKernelOperators.resolveGuiCandidates(1L, ScreenTarget(byText = listOf("搜索")), List(64) { node(it) }, runtime)
            assertEquals(AgentKernelOperators.PATH_KOTLIN, traces.last().path)

            // PAGE_DIFF: 64 + 64 = 128 < 256
            val before = ScreenPageSnapshot(0, "s1", "pkg.a", 1L, List(64) { node(it) })
            val after = ScreenPageSnapshot(0, "s1", "pkg.a", 2L, List(64) { node(it, "已保存") })
            AgentKernelOperators.diffPages(before, after, runtime = runtime)
            assertEquals(AgentKernelOperators.PATH_KOTLIN, traces.last().path)

            // ACTION_VERIFY: 64 + 64 = 128 < 256
            AgentKernelOperators.verifyAction(before, after, ScreenActionCondition.TextPresent("已保存"), runtime = runtime)
            assertEquals(AgentKernelOperators.PATH_KOTLIN, traces.last().path)

            // RETRIEVAL_RANK: 16 < 32
            val retrInputs = List(16) { AgentKernelBinaryCodec.RetrievalCandidateInput("m$it", "s1", "hello", true) }
            assertNull(AgentKernelOperators.rankRetrieval("s1", "hello", 5, emptyList(), retrInputs, runtime = runtime))
            assertEquals(AgentKernelOperators.PATH_KOTLIN, traces.last().path)

            // PROTOCOL_SCAN: 512B < 16KiB
            val smallProto = """{"kind":"final","text":"${"a".repeat(480)}"}"""
            assertNull(AgentKernelOperators.scanProtocol(smallProto, true, runtime))
            assertEquals(AgentKernelOperators.PATH_KOTLIN, traces.last().path)

            assertEquals("Small inputs must incur zero JNI calls", 0, nativeCalls.get())
        } finally {
            AgentKernelOperators.lastTraceListener = prev
            runtime.shutdown()
        }
    }

    @Test
    fun `applyConfig swaps config normalized and resets counters and circuit breakers when requested`() {
        val telemetry = AgentKernelTelemetry(16)
        val runtime = AgentKernelRuntime(
            transport = object : AgentKernelNativeTransport {
                override fun ensureLoaded(): Boolean = true
                override fun apiVersion(): Int = NativeKernelBridge.EXPECTED_API_VERSION
                override fun compute(frame: ByteArray): ByteArray = byteArrayOf(1, 2, 3)
            },
            config = AgentKernelConfig.ALL_OFF,
            telemetry = telemetry
        )
        try {
            val applied = runtime.applyConfig(
                AgentKernelConfig(
                    guiCandidates = AgentKernelMode.ON,
                    stateReplay = AgentKernelMode.ON,
                    circuitBreakerThreshold = 1
                ),
                resetStats = true
            )
            assertEquals(AgentKernelMode.SHADOW, applied.modeFor(AgentKernelOp.STATE_REPLAY))

            // Trip GUI_CANDIDATES circuit breaker and record stats + telemetry.
            val nodes = List(2) { node(it) }
            AgentKernelOperators.resolveGuiCandidates(
                1L,
                ScreenTarget(byText = listOf("搜索")),
                nodes,
                runtime.apply {
                    config = config.copy(minGuiNodesForNative = 0, transportMode = AgentKernelTransportMode.BYTE_ARRAY)
                }
            )
            assertEquals(AgentKernelMode.OFF, runtime.modeFor(AgentKernelOp.GUI_CANDIDATES))
            assertTrue(AgentKernelOperators.statsSnapshot().getValue(AgentKernelOp.GUI_CANDIDATES).totalCalls == 1L)
            assertTrue(telemetry.size() > 0)

            // resetStats = false keeps counters and breaker state.
            runtime.applyConfig(AgentKernelConfig.ALL_SHADOW, resetStats = false)
            assertEquals(AgentKernelMode.OFF, runtime.modeFor(AgentKernelOp.GUI_CANDIDATES))
            assertEquals(1L, AgentKernelOperators.statsSnapshot().getValue(AgentKernelOp.GUI_CANDIDATES).totalCalls)

            // resetStats = true clears breaker, counters, and telemetry.
            runtime.applyConfig(AgentKernelConfig.ALL_OFF, resetStats = true)
            assertTrue(runtime.diagnostics().trippedOperators.isEmpty())
            assertEquals(0L, AgentKernelOperators.statsSnapshot().getValue(AgentKernelOp.GUI_CANDIDATES).totalCalls)
            assertEquals(0, telemetry.size())
        } finally {
            runtime.shutdown()
        }
    }

    @Test
    fun `diagnostics JSON and summary format accurate averages and leak zero raw PII`() {
        val secretText = "USER_PRIVATE_PROMPT_12345"
        val telemetry = AgentKernelTelemetry(16)
        val runtime = AgentKernelRuntime(
            transport = object : AgentKernelNativeTransport {
                override fun ensureLoaded(): Boolean = true
                override fun apiVersion(): Int = NativeKernelBridge.EXPECTED_API_VERSION
                override fun compute(frame: ByteArray): ByteArray = byteArrayOf(0)
            },
            config = AgentKernelConfig(
                guiCandidates = AgentKernelMode.ON,
                minGuiNodesForNative = 0,
                circuitBreakerThreshold = 1,
                transportMode = AgentKernelTransportMode.BYTE_ARRAY
            ),
            telemetry = telemetry
        )
        try {
            // Invoke once with private text to trip GUI_CANDIDATES and ensure text never appears in output.
            AgentKernelOperators.resolveGuiCandidates(
                1L,
                ScreenTarget(byText = listOf(secretText)),
                listOf(node(0, secretText)),
                runtime
            )
            val syntheticStats = mapOf(
                AgentKernelOp.GUI_CANDIDATES to AgentKernelOperators.KernelOperatorStats(
                    op = AgentKernelOp.GUI_CANDIDATES,
                    totalCalls = 5L,
                    kotlinOnly = 1L,
                    rustOnAdopted = 2L,
                    rustShadowMatch = 1L,
                    rustShadowDiff = 1L,
                    rustFallback = 0L,
                    totalEncodeMicros = 400L,
                    totalComputeMicros = 800L,
                    totalDecodeMicros = 200L
                )
            )
            val snap = AgentKernelDiagnostics.snapshot(runtime, syntheticStats)
            assertEquals(listOf(AgentKernelOp.GUI_CANDIDATES), snap.trippedOperators)
            val gui = snap.operators.first { it.op == AgentKernelOp.GUI_CANDIDATES }
            assertEquals(5L, gui.totalCalls)
            assertEquals(1L, gui.kotlinOnly)
            assertEquals(2L, gui.rustOnAdopted)
            assertEquals(1L, gui.rustShadowMatch)
            assertEquals(1L, gui.rustShadowDiff)
            assertEquals(0L, gui.rustFallback)
            assertEquals(100L, gui.avgEncodeUs)
            assertEquals(200L, gui.avgComputeUs)
            assertEquals(50L, gui.avgDecodeUs)
            assertTrue(gui.tripped)

            val json = AgentKernelDiagnostics.toJson(runtime, syntheticStats)
            assertTrue(json.contains("\"trippedOperators\":[\"GUI_CANDIDATES\"]"))
            assertTrue(json.contains("\"avgEncodeUs\":100"))
            assertTrue(json.contains("\"avgComputeUs\":200"))
            assertTrue(json.contains("\"avgDecodeUs\":50"))
            assertTrue(json.contains("\"rustOnAdopted\":2"))
            assertFalse(json.contains(secretText))

            val summary = AgentKernelDiagnostics.toSummaryText(runtime, syntheticStats)
            assertTrue(summary.contains("trippedOperators=[GUI_CANDIDATES]"))
            assertTrue(summary.contains("GUI_CANDIDATES mode=OFF totalCalls=5 kotlinOnly=1 rustOnAdopted=2"))
            assertFalse(summary.contains(secretText))
        } finally {
            runtime.shutdown()
        }
    }

    @Test
    fun `default minPageDiff and minActionVerify follow minGuiNodesForNative when set to 0`() {
        val zeroCfg = AgentKernelConfig(pageDiffAndVerify = AgentKernelMode.ON, minGuiNodesForNative = 0)
        assertEquals(0, zeroCfg.minPageDiffNodesForNative)
        assertEquals(0, zeroCfg.minActionVerifyNodesForNative)

        val defaultCfg = AgentKernelConfig(pageDiff = AgentKernelMode.ON)
        assertEquals(64, defaultCfg.minPageDiffNodesForNative)
        assertEquals(64, defaultCfg.minActionVerifyNodesForNative)
    }

    @Test
    fun `direct buffer wipe clears output even when transport flips buffer limit`() {
        val capturedOut = arrayOfNulls<ByteBuffer>(1)
        val runtime = AgentKernelRuntime(
            transport = object : AgentKernelNativeTransport {
                override fun ensureLoaded(): Boolean = true
                override fun apiVersion(): Int = NativeKernelBridge.EXPECTED_API_VERSION
                override fun compute(frame: ByteArray): ByteArray = ByteArray(0)
                override fun computeBuffer(input: ByteBuffer, inputLen: Int, output: ByteBuffer): Int {
                    capturedOut[0] = output
                    val seq = input.duplicate().order(ByteOrder.LITTLE_ENDIAN).getLong(16)
                    val buf = ByteBuffer.allocate(AgentKernelFrameCodec.HEADER_LEN + 4)
                        .order(ByteOrder.LITTLE_ENDIAN)
                    AgentKernelFrameCodec.writeHeader(
                        buf, AgentKernelFrameCodec.PROTOCOL_MAJOR_V2, 0,
                        AgentKernelOp.STATE_REPLAY.wireCode, 0, 4, seq
                    )
                    buf.put(byteArrayOf(1, 0, 1, 0))
                    val frame = buf.array()
                    output.clear()
                    output.put(frame)
                    output.flip()
                    return frame.size
                }
            }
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
            val out = capturedOut[0]!!.duplicate()
            out.clear()
            val bytes = ByteArray(28)
            out.get(bytes)
            assertTrue(bytes.all { it == 0.toByte() })
        } finally {
            runtime.shutdown()
        }
    }
}
