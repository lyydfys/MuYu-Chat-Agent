package com.muyuchat.mca.agent.kernel

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentKernelRuntimeTest {

    private fun makeResponse(
        op: Int,
        status: Int,
        seq: Long,
        payload: String,
        major: Int = 1,
        minor: Int = 0
    ): ByteArray {
        val body = payload.toByteArray(Charsets.UTF_8)
        val buf = ByteBuffer.allocate(AgentKernelFrameCodec.HEADER_LEN + body.size)
            .order(ByteOrder.LITTLE_ENDIAN)
        buf.put(AgentKernelFrameCodec.MAGIC)
        buf.putShort(major.toShort())
        buf.putShort(minor.toShort())
        buf.putShort(op.toShort())
        buf.putShort(status.toShort())
        buf.putInt(body.size)
        buf.putLong(seq)
        buf.put(body)
        return buf.array()
    }

    @Test
    fun `frame codec encodes and validates exact sequence version and length`() {
        val req = AgentKernelFrameCodec.encodeRequest(AgentKernelOp.GUI_CANDIDATES, 99L, """{"ok":true}""")
        assertNotNull(req)
        val ok = AgentKernelFrameCodec.decodeResponse(
            makeResponse(AgentKernelOp.GUI_CANDIDATES.wireCode, 0, 99L, """{"hits":1}"""),
            AgentKernelOp.GUI_CANDIDATES,
            99L
        )
        assertTrue(ok is AgentKernelFrameCodec.DecodeOutcome.Ok)
        assertEquals("""{"hits":1}""", (ok as AgentKernelFrameCodec.DecodeOutcome.Ok).response.payloadUtf8)

        val badSeq = AgentKernelFrameCodec.decodeResponse(
            makeResponse(AgentKernelOp.GUI_CANDIDATES.wireCode, 0, 100L, "{}"),
            AgentKernelOp.GUI_CANDIDATES,
            99L
        )
        assertTrue(badSeq is AgentKernelFrameCodec.DecodeOutcome.Invalid)

        val badVersion = AgentKernelFrameCodec.decodeResponse(
            makeResponse(AgentKernelOp.GUI_CANDIDATES.wireCode, 0, 99L, "{}", major = 2),
            AgentKernelOp.GUI_CANDIDATES,
            99L
        )
        assertTrue(badVersion is AgentKernelFrameCodec.DecodeOutcome.Invalid)

        val truncated = req!!.copyOf(10)
        assertTrue(
            AgentKernelFrameCodec.decodeResponse(truncated, AgentKernelOp.GUI_CANDIDATES, 99L)
                is AgentKernelFrameCodec.DecodeOutcome.Invalid
        )
    }

    @Test
    fun `oversized payload is rejected without calling native`() {
        var called = false
        val runtime = AgentKernelRuntime(
            transport = object : AgentKernelNativeTransport {
                override fun ensureLoaded() = true
                override fun apiVersion() = 1
                override fun compute(frame: ByteArray): ByteArray {
                    called = true
                    return ByteArray(0)
                }
            }
        )
        try {
            val huge = "a".repeat(AgentKernelFrameCodec.MAX_PAYLOAD_BYTES + 1)
            val result = runtime.invoke(AgentKernelOp.CONTEXT_PLAN, huge)
            assertTrue(result is AgentKernelRuntime.KernelCallResult.Fallback)
            assertEquals("limit_exceeded_input", (result as AgentKernelRuntime.KernelCallResult.Fallback).reason)
            assertEquals(false, called)
        } finally {
            runtime.shutdown()
        }
    }

    @Test
    fun `timeout does not release native permit until worker exits`() {
        val started = CountDownLatch(1)
        val releaseWorker = CountDownLatch(1)
        val runtime = AgentKernelRuntime(
            transport = object : AgentKernelNativeTransport {
                override fun ensureLoaded() = true
                override fun apiVersion() = 1
                override fun compute(frame: ByteArray): ByteArray {
                    started.countDown()
                    releaseWorker.await(5, TimeUnit.SECONDS)
                    val seq = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN).getLong(16)
                    return makeResponse(AgentKernelOp.GUI_CANDIDATES.wireCode, 0, seq, "{}")
                }
            },
            maxConcurrentCalls = 1,
            defaultTimeoutMillis = 40L
        )
        try {
            val first = runtime.invoke(AgentKernelOp.GUI_CANDIDATES, "{}")
            assertTrue(started.await(1, TimeUnit.SECONDS))
            assertTrue(first is AgentKernelRuntime.KernelCallResult.Fallback)
            assertEquals("timeout_native_busy", (first as AgentKernelRuntime.KernelCallResult.Fallback).reason)

            // Permit must still be held while the first native call is running (K07).
            val second = runtime.invoke(AgentKernelOp.GUI_CANDIDATES, "{}")
            assertTrue(second is AgentKernelRuntime.KernelCallResult.Fallback)
            assertEquals("concurrency_busy", (second as AgentKernelRuntime.KernelCallResult.Fallback).reason)

            releaseWorker.countDown()
            Thread.sleep(100)
            val third = runtime.invoke(AgentKernelOp.GUI_CANDIDATES, "{}")
            assertTrue(third is AgentKernelRuntime.KernelCallResult.Ok)
        } finally {
            releaseWorker.countDown()
            runtime.shutdown()
        }
    }

    @Test
    fun `missing library and circuit breaker fall back cleanly`() {
        val missingRuntime = AgentKernelRuntime(
            transport = object : AgentKernelNativeTransport {
                override fun ensureLoaded() = false
                override fun apiVersion() = -1
                override fun compute(frame: ByteArray): ByteArray = ByteArray(0)
            }
        )
        try {
            val res = missingRuntime.invoke(AgentKernelOp.GUI_CANDIDATES, "{}")
            assertTrue(res is AgentKernelRuntime.KernelCallResult.Fallback)
            assertEquals(AgentKernelMode.OFF, missingRuntime.modeFor(AgentKernelOp.GUI_CANDIDATES))
        } finally {
            missingRuntime.shutdown()
        }

        val flakyRuntime = AgentKernelRuntime(
            transport = object : AgentKernelNativeTransport {
                override fun ensureLoaded() = true
                override fun apiVersion() = 1
                override fun compute(frame: ByteArray): ByteArray = byteArrayOf(1, 2, 3)
            },
            config = AgentKernelConfig(guiCandidates = AgentKernelMode.ON, circuitBreakerThreshold = 2)
        )
        try {
            flakyRuntime.invoke(AgentKernelOp.GUI_CANDIDATES, "{}")
            assertEquals(AgentKernelMode.ON, flakyRuntime.modeFor(AgentKernelOp.GUI_CANDIDATES))
            flakyRuntime.invoke(AgentKernelOp.GUI_CANDIDATES, "{}")
            assertEquals(AgentKernelMode.OFF, flakyRuntime.modeFor(AgentKernelOp.GUI_CANDIDATES))
            flakyRuntime.resetCircuitBreaker(AgentKernelOp.GUI_CANDIDATES)
            assertEquals(AgentKernelMode.ON, flakyRuntime.modeFor(AgentKernelOp.GUI_CANDIDATES))
        } finally {
            flakyRuntime.shutdown()
        }
    }
}
