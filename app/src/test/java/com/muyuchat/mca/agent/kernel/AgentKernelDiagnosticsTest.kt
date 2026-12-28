package com.muyuchat.mca.agent.kernel

import com.muyuchat.core.dsh.a11y.policy.A11yNode
import com.muyuchat.core.dsh.a11y.policy.A11yNodeRef
import com.muyuchat.core.dsh.a11y.policy.A11yRect
import com.muyuchat.mca.agent.tools.ScreenTarget
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Unit tests for [AgentKernelDiagnosticsStore], [AgentKernelTelemetry], independent `PAGE_DIFF` vs
 * `ACTION_VERIFY` configuration, `STATE_REPLAY` shadow-only capping, and zero-PII telemetry wiring.
 */
class AgentKernelDiagnosticsTest {

    private class FakeStorage : AgentKernelModeStorage {
        val data = LinkedHashMap<String, String>()
        override fun readString(key: String): String? = data[key]
        override fun writeString(key: String, value: String) {
            data[key] = value
        }
        override fun remove(key: String) {
            data.remove(key)
        }
    }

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
        telemetry: AgentKernelTelemetry = AgentKernelTelemetry(32),
        respond: (AgentKernelOp, ByteBuffer) -> ByteArray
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
        config = config,
        telemetry = telemetry
    )

    @Before
    fun setUp() {
        AgentKernelOperators.resetStats()
    }

    @Test
    fun `store defaults to ALL_OFF and toggles all 7 ops independently`() {
        val storage = FakeStorage()
        var notified = 0
        val store = AgentKernelDiagnosticsStore(
            storage = storage,
            onConfigChanged = { notified++ }
        )
        assertTrue(store.isAllOff)
        assertEquals(AgentKernelConfig.ALL_OFF, store.currentConfig())
        for (op in AgentKernelOp.entries) {
            assertEquals(AgentKernelMode.OFF, store.modeFor(op))
        }

        // Toggle PAGE_DIFF and ACTION_VERIFY independently.
        store.setMode(AgentKernelOp.PAGE_DIFF, AgentKernelMode.ON)
        assertEquals(AgentKernelMode.ON, store.modeFor(AgentKernelOp.PAGE_DIFF))
        assertEquals(AgentKernelMode.OFF, store.modeFor(AgentKernelOp.ACTION_VERIFY))

        store.setMode(AgentKernelOp.ACTION_VERIFY, AgentKernelMode.SHADOW)
        assertEquals(AgentKernelMode.ON, store.modeFor(AgentKernelOp.PAGE_DIFF))
        assertEquals(AgentKernelMode.SHADOW, store.modeFor(AgentKernelOp.ACTION_VERIFY))

        store.setMode(AgentKernelOp.GUI_CANDIDATES, AgentKernelMode.ON)
        store.setMode(AgentKernelOp.CONTEXT_PLAN, AgentKernelMode.SHADOW)
        store.setMode(AgentKernelOp.ROUTE_SUGGEST, AgentKernelMode.ON)
        store.setMode(AgentKernelOp.PROTOCOL_SCAN, AgentKernelMode.ON)
        store.setMode(AgentKernelOp.RETRIEVAL_RANK, AgentKernelMode.SHADOW)
        assertFalse(store.isAllOff)

        // Reload from storage into a fresh store instance.
        val reloaded = AgentKernelDiagnosticsStore(storage = storage)
        assertEquals(AgentKernelMode.ON, reloaded.modeFor(AgentKernelOp.PAGE_DIFF))
        assertEquals(AgentKernelMode.SHADOW, reloaded.modeFor(AgentKernelOp.ACTION_VERIFY))
        assertEquals(AgentKernelMode.ON, reloaded.modeFor(AgentKernelOp.GUI_CANDIDATES))
        assertEquals(AgentKernelMode.SHADOW, reloaded.modeFor(AgentKernelOp.CONTEXT_PLAN))
        assertEquals(AgentKernelMode.ON, reloaded.modeFor(AgentKernelOp.ROUTE_SUGGEST))
        assertEquals(AgentKernelMode.ON, reloaded.modeFor(AgentKernelOp.PROTOCOL_SCAN))
        assertEquals(AgentKernelMode.SHADOW, reloaded.modeFor(AgentKernelOp.RETRIEVAL_RANK))

        reloaded.resetAll()
        assertTrue(reloaded.isAllOff)
        assertTrue(storage.data.isEmpty())
        assertTrue(notified >= 7)
    }

    @Test
    fun `legacy pageDiffAndVerify config parameter stays compatible`() {
        val legacyOn = AgentKernelConfig(pageDiffAndVerify = AgentKernelMode.ON)
        assertEquals(AgentKernelMode.ON, legacyOn.modeFor(AgentKernelOp.PAGE_DIFF))
        assertEquals(AgentKernelMode.ON, legacyOn.modeFor(AgentKernelOp.ACTION_VERIFY))

        val split = AgentKernelConfig(
            pageDiffAndVerify = AgentKernelMode.OFF,
            pageDiff = AgentKernelMode.ON,
            actionVerify = AgentKernelMode.SHADOW
        )
        assertEquals(AgentKernelMode.ON, split.modeFor(AgentKernelOp.PAGE_DIFF))
        assertEquals(AgentKernelMode.SHADOW, split.modeFor(AgentKernelOp.ACTION_VERIFY))
    }

    @Test
    fun `state replay is strictly capped at OFF or SHADOW everywhere`() {
        val cfg = AgentKernelConfig(stateReplay = AgentKernelMode.ON)
        assertEquals(AgentKernelMode.SHADOW, cfg.modeFor(AgentKernelOp.STATE_REPLAY))

        val storage = FakeStorage()
        storage.data["op_mode_state_replay"] = "ON"
        storage.data["op_mode_gui_candidates"] = "CORRUPT_VALUE"
        val store = AgentKernelDiagnosticsStore(storage = storage)
        assertEquals(AgentKernelMode.SHADOW, store.modeFor(AgentKernelOp.STATE_REPLAY))
        assertEquals(AgentKernelMode.OFF, store.modeFor(AgentKernelOp.GUI_CANDIDATES))

        store.setMode(AgentKernelOp.STATE_REPLAY, AgentKernelMode.ON)
        assertEquals(AgentKernelMode.SHADOW, store.modeFor(AgentKernelOp.STATE_REPLAY))
        assertEquals("SHADOW", storage.data["op_mode_state_replay"])

        val telemetry = AgentKernelTelemetry(16)
        val rt = mockRuntime(cfg, telemetry) { _, _ ->
            byteArrayOf(1, 0, 0b111, 0) // allowed, hasMatchesActual, matchesActual=true
        }
        val traces = mutableListOf<AgentKernelOperators.KernelExecutionTrace>()
        val prev = AgentKernelOperators.lastTraceListener
        AgentKernelOperators.lastTraceListener = { traces += it }
        try {
            val resp = AgentKernelOperators.replayTransition(0, 0, 0, 1, rt)
            assertNotNull(resp)
            assertEquals(AgentKernelOperators.PATH_RUST_SHADOW_MATCH, traces.last().path)
            val rec = telemetry.snapshot().single()
            assertEquals(AgentKernelMode.SHADOW, rec.mode)
            assertFalse(rec.adopted)
            assertEquals(true, rec.parityMatch)
        } finally {
            AgentKernelOperators.lastTraceListener = prev
            rt.shutdown()
        }
    }

    @Test
    fun `telemetry ring buffer is bounded, FIFO, thread-safe, and sanitizes reasons`() {
        val tel = AgentKernelTelemetry(capacity = 4)
        for (i in 1..6) {
            tel.record(
                AgentKernelTelemetryRecord(
                    op = AgentKernelOp.GUI_CANDIDATES,
                    mode = AgentKernelMode.SHADOW,
                    wireVersion = AgentKernelWireVersion.V2_BINARY,
                    transportMode = AgentKernelTransportMode.DIRECT_BUFFER,
                    inputSize = i * 10,
                    adopted = false,
                    computeMicros = i.toLong(),
                    jniMicros = i.toLong() + 1L,
                    totalMicros = i.toLong() + 2L,
                    fallbackReason = "bad https://secret.example/token?a=b\nprompt",
                    parityMatch = i % 2 == 0,
                    timestampMillis = i.toLong()
                )
            )
        }
        val snap = tel.snapshot()
        assertEquals(4, snap.size)
        assertEquals(listOf(30, 40, 50, 60), snap.map { it.inputSize })
        assertTrue(snap.all { it.fallbackReason!!.none { ch -> ch == ' ' || ch == '\n' || ch == '/' || ch == '?' } })
        assertTrue(snap.all { it.fallbackReason!!.length <= AgentKernelTelemetry.MAX_REASON_LEN })

        val concurrent = AgentKernelTelemetry(capacity = 64)
        val threads = 4
        val perThread = 50
        val pool = Executors.newFixedThreadPool(threads)
        val latch = CountDownLatch(threads)
        repeat(threads) { t ->
            pool.execute {
                repeat(perThread) { i ->
                    concurrent.record(
                        AgentKernelTelemetryRecord(
                            op = AgentKernelOp.entries[(t + i) % AgentKernelOp.entries.size],
                            mode = AgentKernelMode.ON,
                            wireVersion = AgentKernelWireVersion.V2_BINARY,
                            transportMode = AgentKernelTransportMode.DIRECT_BUFFER,
                            inputSize = 1,
                            adopted = true,
                            computeMicros = 1L,
                            jniMicros = 2L,
                            totalMicros = 3L,
                            fallbackReason = null,
                            parityMatch = null,
                            timestampMillis = 1L
                        )
                    )
                }
                latch.countDown()
            }
        }
        assertTrue(latch.await(5, TimeUnit.SECONDS))
        pool.shutdown()
        assertEquals(64, concurrent.size())
        concurrent.clear()
        assertEquals(0, concurrent.size())
    }

    @Test
    fun `OFF operators record zero telemetry and direct invokeBytes records telemetry`() {
        val telemetry = AgentKernelTelemetry(16)
        val offRt = mockRuntime(AgentKernelConfig.ALL_OFF, telemetry) { _, _ -> ByteArray(0) }
        val onRt = mockRuntime(
            AgentKernelConfig(guiCandidates = AgentKernelMode.ON, minGuiNodesForNative = 0),
            telemetry
        ) { _, _ -> byteArrayOf(1, 0, 0b111, 0) }
        try {
            val node = A11yNode(
                0, 1, "搜索", "", "android.widget.TextView",
                A11yRect(0, 0, 100, 40), true, false, false, false, false, false, false, A11yNodeRef(1L, 0)
            )
            AgentKernelOperators.resolveGuiCandidates(1L, ScreenTarget(byText = listOf("搜索")), listOf(node), offRt)
            assertEquals(0, telemetry.size())

            val payload = AgentKernelBinaryCodec.encodeStateReplayRequest(0, 0, 0, 1)
            val res = onRt.invokeBytes(AgentKernelOp.STATE_REPLAY, payload)
            assertTrue(res is AgentKernelRuntime.KernelCallResult.Ok)
            assertEquals(1, telemetry.size())
            val rec = telemetry.snapshot().single()
            assertEquals(AgentKernelOp.STATE_REPLAY, rec.op)
            assertEquals(payload.size, rec.inputSize)
            assertFalse(rec.adopted)
            assertNull(rec.parityMatch)
        } finally {
            offRt.shutdown()
            onRt.shutdown()
        }
    }

    @Test
    fun `context operator uses UTF-8 byte length rather than UTF-16 char length`() {
        // 1500 CJK chars = 1500 UTF-16 chars (< 4096) but 4500 UTF-8 bytes (>= 4096).
        val cjkText = "你".repeat(1500)
        assertEquals(4500, AgentKernelContextOperators.utf8ByteLength(cjkText))
        val telemetry = AgentKernelTelemetry(8)
        val rt = mockRuntime(
            AgentKernelConfig(contextPlan = AgentKernelMode.ON, minContextBytesForNative = 4096),
            telemetry
        ) { _, _ ->
            val buf = ByteBuffer.allocate(88 + 24).order(ByteOrder.LITTLE_ENDIAN)
            buf.put(0); buf.put(1); buf.putShort(0)
            buf.putLong(10L); buf.putLong(10L); buf.putLong(4500L); buf.putLong(4500L)
            buf.putInt(0); buf.putInt(0); buf.putLong(0L); buf.putLong(0L)
            buf.putInt(1); buf.putInt(0)
            buf.putInt(0); buf.putInt(0); buf.putInt(0); buf.putInt(0); buf.putInt(0)
            buf.putInt(0); buf.putInt(4500); buf.putInt(4500); buf.putInt(2); buf.putLong(1501L)
            buf.array()
        }
        try {
            val req = AgentKernelBinaryCodec.ContextPlanRequest(
                systemPrompt = "",
                userGoal = "",
                segments = listOf(AgentKernelBinaryCodec.ContextSegmentInput("u1", "user", cjkText))
            )
            val resp = AgentKernelOperators.planContext(req, rt)
            assertNotNull(resp)
            val rec = telemetry.snapshot().single()
            assertTrue(rec.adopted)
            assertNull(rec.parityMatch)
        } finally {
            rt.shutdown()
        }
    }
}
