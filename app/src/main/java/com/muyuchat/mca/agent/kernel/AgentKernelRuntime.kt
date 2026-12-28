package com.muyuchat.mca.agent.kernel

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Process-safe facade around [AgentKernelNativeTransport].
 *
 * Supports both MCAK v1 JSON (`ByteArray`) and MCAK v2 compact binary (`ByteArray` or bounded
 * direct-buffer pool via `NativeKernelBridge.computeBuffer`).
 *
 * Guarantees:
 * - Every call carries a unique monotonic sequence ID echoed by native code.
 * - Bounded concurrency via a fixed executor + [Semaphore]; a permit is held until the synchronous
 *   JNI call actually returns, even if the caller times out (K07).
 * - Direct buffers are bounded in size and zeroed after each call so cross-task sensitive bytes are
 *   never retained or visible to later tasks.
 * - Per-operator circuit breaker trips to Kotlin after consecutive infrastructure failures.
 * - Pure computation only: never mutates run state or dispatches side effects.
 */
internal class AgentKernelRuntime(
    private val transport: AgentKernelNativeTransport = JniAgentKernelTransport,
    @Volatile var config: AgentKernelConfig = AgentKernelConfig.ALL_OFF,
    private val maxConcurrentCalls: Int = 2,
    private val defaultTimeoutMillis: Long = 250L,
    internal val telemetry: AgentKernelTelemetry = AgentKernelTelemetry.shared
) {
    init {
        require(maxConcurrentCalls >= 1) { "maxConcurrentCalls must be >= 1" }
        require(defaultTimeoutMillis >= 1L) { "defaultTimeoutMillis must be >= 1" }
    }

    private class BufferPair(
        val input: ByteBuffer,
        val output: ByteBuffer
    ) {
        fun clearSensitive(inputLen: Int, outputLen: Int) {
            wipe(input, inputLen)
            wipe(output, outputLen)
        }

        private fun wipe(buf: ByteBuffer, length: Int) {
            val bound = length.coerceIn(0, buf.capacity())
            if (bound == 0) return
            val dup = buf.duplicate()
            dup.clear()
            var offset = 0
            while (offset < bound) {
                val chunk = minOf(WIPE_ZEROS.size, bound - offset)
                dup.put(WIPE_ZEROS, 0, chunk)
                offset += chunk
            }
            buf.clear()
        }
    }

    private val configLock = Any()
    private val seq = AtomicLong(1L)
    private val permits = Semaphore(maxConcurrentCalls, true)
    private val bufferPool = ArrayBlockingQueue<BufferPair>(maxConcurrentCalls)
    private val executor = Executors.newFixedThreadPool(maxConcurrentCalls) { runnable ->
        Thread(runnable, "mca-agent-kernel").apply { isDaemon = true }
    }
    private val failureCounts = ConcurrentHashMap<AgentKernelOp, AtomicInteger>()
    private val trippedOps = ConcurrentHashMap.newKeySet<AgentKernelOp>()

    sealed interface KernelCallResult {
        data class Ok(
            val payloadBytes: ByteArray,
            val major: Int,
            val wireVersion: AgentKernelWireVersion,
            val transportMode: AgentKernelTransportMode,
            val encodeMicros: Long,
            val computeMicros: Long,
            val decodeMicros: Long
        ) : KernelCallResult {
            val payloadUtf8: String
                get() = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(payloadBytes)).toString()

            override fun equals(other: Any?): Boolean {
                if (this === other) return true
                if (other !is Ok) return false
                return major == other.major &&
                    wireVersion == other.wireVersion &&
                    transportMode == other.transportMode &&
                    encodeMicros == other.encodeMicros &&
                    computeMicros == other.computeMicros &&
                    decodeMicros == other.decodeMicros &&
                    payloadBytes.contentEquals(other.payloadBytes)
            }

            override fun hashCode(): Int {
                var result = payloadBytes.contentHashCode()
                result = 31 * result + major
                result = 31 * result + wireVersion.hashCode()
                result = 31 * result + transportMode.hashCode()
                result = 31 * result + encodeMicros.hashCode()
                result = 31 * result + computeMicros.hashCode()
                result = 31 * result + decodeMicros.hashCode()
                return result
            }
        }

        data class Fallback(val reason: String, val status: AgentKernelStatus? = null) : KernelCallResult
    }

    data class Diagnostics(
        val loaded: Boolean,
        val activePermitsInUse: Int,
        val trippedOperators: Set<AgentKernelOp>,
        val lastApiVersion: Int?
    )

    fun modeFor(op: AgentKernelOp): AgentKernelMode {
        if (op in trippedOps) return AgentKernelMode.OFF
        return config.modeFor(op)
    }

    /**
     * Thread-safely swaps [config], normalizing shadow-only operators (`STATE_REPLAY`).
     *
     * When [resetStats] is `true`, resets per-operator counters in [AgentKernelOperators] and
     * clears this runtime's [telemetry] ring buffer for clean A–F benchmark group runs.
     * [resetCircuitBreakers] defaults to [resetStats] so a fresh group does not inherit stale trips.
     */
    fun applyConfig(
        next: AgentKernelConfig,
        resetStats: Boolean = false,
        resetCircuitBreakers: Boolean = resetStats
    ): AgentKernelConfig {
        val normalized = next.copy(
            stateReplay = AgentKernelConfig.capMode(AgentKernelOp.STATE_REPLAY, next.stateReplay)
        )
        synchronized(configLock) {
            config = normalized
            if (resetCircuitBreakers) {
                resetCircuitBreaker()
            }
            if (resetStats) {
                AgentKernelOperators.resetStats()
                telemetry.clear()
            }
        }
        return normalized
    }

    /** Legacy v1 JSON invocation (kept for backward compatibility and A/B profiling). */
    fun invoke(
        op: AgentKernelOp,
        payloadUtf8: String,
        timeoutMillis: Long = defaultTimeoutMillis
    ): KernelCallResult = invokeBytes(
        op = op,
        payloadBytes = payloadUtf8.toByteArray(Charsets.UTF_8),
        wireVersion = AgentKernelWireVersion.V1_JSON,
        transportMode = AgentKernelTransportMode.BYTE_ARRAY,
        encodeMicrosOverride = 0L,
        timeoutMillis = timeoutMillis
    )

    /** Binary v2 (or explicit v1) invocation using configured transport mode. */
    fun invokeBytes(
        op: AgentKernelOp,
        payloadBytes: ByteArray,
        wireVersion: AgentKernelWireVersion = config.wireVersion,
        transportMode: AgentKernelTransportMode = config.transportMode,
        encodeMicrosOverride: Long = 0L,
        timeoutMillis: Long = defaultTimeoutMillis,
        recordTelemetry: Boolean = true
    ): KernelCallResult {
        val tCallStart = if (recordTelemetry) System.nanoTime() else 0L
        val activeMode = modeFor(op)
        fun finish(
            result: KernelCallResult,
            actualTransport: AgentKernelTransportMode = transportMode
        ): KernelCallResult {
            if (recordTelemetry) {
                val totalUs = (System.nanoTime() - tCallStart) / 1_000L
                when (result) {
                    is KernelCallResult.Ok -> {
                        val jniUs = (result.encodeMicros - encodeMicrosOverride).coerceAtLeast(0L) +
                            result.computeMicros + result.decodeMicros
                        telemetry.record(
                            AgentKernelTelemetryRecord(
                                op = op,
                                mode = activeMode,
                                wireVersion = result.wireVersion,
                                transportMode = result.transportMode,
                                inputSize = payloadBytes.size,
                                adopted = false,
                                computeMicros = result.computeMicros,
                                jniMicros = jniUs,
                                totalMicros = totalUs,
                                fallbackReason = null,
                                parityMatch = null,
                                timestampMillis = System.currentTimeMillis()
                            )
                        )
                    }
                    is KernelCallResult.Fallback -> telemetry.record(
                        AgentKernelTelemetryRecord(
                            op = op,
                            mode = activeMode,
                            wireVersion = wireVersion,
                            transportMode = actualTransport,
                            inputSize = payloadBytes.size,
                            adopted = false,
                            computeMicros = 0L,
                            jniMicros = 0L,
                            totalMicros = totalUs,
                            fallbackReason = result.reason,
                            parityMatch = null,
                            timestampMillis = System.currentTimeMillis()
                        )
                    )
                }
            }
            return result
        }

        if (op in trippedOps) return finish(KernelCallResult.Fallback("circuit_open"))
        if (!transport.ensureLoaded()) {
            tripAllLoadedFailure()
            return finish(KernelCallResult.Fallback("library_unavailable"))
        }
        val ver = try {
            transport.apiVersion()
        } catch (_: Throwable) {
            return finish(KernelCallResult.Fallback("api_version_error"))
        }
        if (ver != NativeKernelBridge.EXPECTED_API_VERSION) {
            return finish(KernelCallResult.Fallback("api_version_mismatch:$ver"))
        }
        if (payloadBytes.size > AgentKernelFrameCodec.MAX_PAYLOAD_BYTES) {
            return finish(KernelCallResult.Fallback("limit_exceeded_input", AgentKernelStatus.LIMIT_EXCEEDED))
        }
        if (!permits.tryAcquire()) {
            return finish(KernelCallResult.Fallback("concurrency_busy"))
        }

        val callSeq = seq.getAndIncrement()
        val frameLen = AgentKernelFrameCodec.HEADER_LEN + payloadBytes.size
        val canUseDirect = transportMode == AgentKernelTransportMode.DIRECT_BUFFER &&
            frameLen <= DIRECT_BUFFER_MAX_BYTES

        if (canUseDirect) {
            val pair = borrowBufferPair(frameLen)
            if (pair != null) {
                return finish(
                    runDirectCall(op, callSeq, wireVersion, payloadBytes, pair, encodeMicrosOverride, timeoutMillis),
                    AgentKernelTransportMode.DIRECT_BUFFER
                )
            }
        }
        return finish(
            runByteArrayCall(op, callSeq, wireVersion, payloadBytes, encodeMicrosOverride, timeoutMillis),
            AgentKernelTransportMode.BYTE_ARRAY
        )
    }

    private fun runDirectCall(
        op: AgentKernelOp,
        callSeq: Long,
        wireVersion: AgentKernelWireVersion,
        payloadBytes: ByteArray,
        pair: BufferPair,
        encodeMicrosOverride: Long,
        timeoutMillis: Long
    ): KernelCallResult {
        val t0 = System.nanoTime()
        pair.input.clear()
        AgentKernelFrameCodec.writeHeader(
            buf = pair.input,
            major = wireVersion.major,
            minor = wireVersion.minor,
            opCodeRaw = op.wireCode,
            flagsOrStatus = 0,
            payloadLen = payloadBytes.size,
            seq = callSeq
        )
        pair.input.put(payloadBytes)
        pair.input.flip()
        val inputLen = AgentKernelFrameCodec.HEADER_LEN + payloadBytes.size
        pair.output.clear()
        val tEncode = System.nanoTime()

        val future = try {
            executor.submit<Int> {
                try {
                    transport.computeBuffer(pair.input, inputLen, pair.output)
                } finally {
                    permits.release()
                }
            }
        } catch (_: Throwable) {
            pair.clearSensitive(inputLen, 0)
            returnBufferPair(pair)
            permits.release()
            recordFailure(op)
            return KernelCallResult.Fallback("executor_rejected")
        }

        val written = try {
            future.get(timeoutMillis, TimeUnit.MILLISECONDS)
        } catch (_: java.util.concurrent.TimeoutException) {
            // Do NOT touch or return pair while native worker may still read/write it; worker owns permit.
            recordFailure(op)
            return KernelCallResult.Fallback("timeout_native_busy")
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return KernelCallResult.Fallback("interrupted")
        } catch (ce: java.util.concurrent.CancellationException) {
            throw ce
        } catch (_: Throwable) {
            recordFailure(op)
            return KernelCallResult.Fallback("native_exception")
        }

        val tCompute = System.nanoTime()
        if (written == NativeKernelBridge.BUFFER_ERR_OUTPUT_TOO_SMALL) {
            pair.clearSensitive(inputLen, pair.output.capacity())
            returnBufferPair(pair)
            // Safe bounded fallback to heap ByteArray for unusually large outputs.
            return invokeBytes(
                op = op,
                payloadBytes = payloadBytes,
                wireVersion = wireVersion,
                transportMode = AgentKernelTransportMode.BYTE_ARRAY,
                encodeMicrosOverride = encodeMicrosOverride,
                timeoutMillis = timeoutMillis,
                recordTelemetry = false
            )
        }
        if (written <= 0) {
            pair.clearSensitive(inputLen, if (written < 0) pair.output.capacity() else 0)
            returnBufferPair(pair)
            recordFailure(op)
            return KernelCallResult.Fallback("direct_buffer_error:$written")
        }
        val decoded = try {
            AgentKernelFrameCodec.decodeResponseBuffer(
                buffer = pair.output,
                length = written,
                expectedOp = op,
                expectedSeq = callSeq,
                expectedMajor = wireVersion.major
            )
        } finally {
            pair.clearSensitive(inputLen, written)
            returnBufferPair(pair)
        }
        val tDecode = System.nanoTime()
        return finalizeOutcome(
            op = op,
            decoded = decoded,
            wireVersion = wireVersion,
            transportMode = AgentKernelTransportMode.DIRECT_BUFFER,
            encodeMicros = encodeMicrosOverride + (tEncode - t0) / 1_000L,
            computeMicros = (tCompute - tEncode) / 1_000L,
            decodeMicros = (tDecode - tCompute) / 1_000L
        )
    }

    private fun runByteArrayCall(
        op: AgentKernelOp,
        callSeq: Long,
        wireVersion: AgentKernelWireVersion,
        payloadBytes: ByteArray,
        encodeMicrosOverride: Long,
        timeoutMillis: Long
    ): KernelCallResult {
        val t0 = System.nanoTime()
        val requestBytes = AgentKernelFrameCodec.encodeRequestBytes(
            major = wireVersion.major,
            minor = wireVersion.minor,
            op = op,
            seq = callSeq,
            payload = payloadBytes
        )
        if (requestBytes == null) {
            permits.release()
            return KernelCallResult.Fallback("limit_exceeded_input", AgentKernelStatus.LIMIT_EXCEEDED)
        }
        val tEncode = System.nanoTime()

        val future = try {
            executor.submit<ByteArray?> {
                try {
                    transport.compute(requestBytes)
                } finally {
                    permits.release()
                }
            }
        } catch (_: Throwable) {
            permits.release()
            recordFailure(op)
            return KernelCallResult.Fallback("executor_rejected")
        }

        val responseBytes = try {
            future.get(timeoutMillis, TimeUnit.MILLISECONDS)
        } catch (_: java.util.concurrent.TimeoutException) {
            recordFailure(op)
            return KernelCallResult.Fallback("timeout_native_busy")
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return KernelCallResult.Fallback("interrupted")
        } catch (ce: java.util.concurrent.CancellationException) {
            throw ce
        } catch (_: Throwable) {
            recordFailure(op)
            return KernelCallResult.Fallback("native_exception")
        }

        val tCompute = System.nanoTime()
        if (responseBytes == null) {
            recordFailure(op)
            return KernelCallResult.Fallback("null_response")
        }
        val decoded = AgentKernelFrameCodec.decodeResponse(
            frame = responseBytes,
            expectedOp = op,
            expectedSeq = callSeq,
            expectedMajor = wireVersion.major
        )
        val tDecode = System.nanoTime()
        return finalizeOutcome(
            op = op,
            decoded = decoded,
            wireVersion = wireVersion,
            transportMode = AgentKernelTransportMode.BYTE_ARRAY,
            encodeMicros = encodeMicrosOverride + (tEncode - t0) / 1_000L,
            computeMicros = (tCompute - tEncode) / 1_000L,
            decodeMicros = (tDecode - tCompute) / 1_000L
        )
    }

    private fun finalizeOutcome(
        op: AgentKernelOp,
        decoded: AgentKernelFrameCodec.DecodeOutcome,
        wireVersion: AgentKernelWireVersion,
        transportMode: AgentKernelTransportMode,
        encodeMicros: Long,
        computeMicros: Long,
        decodeMicros: Long
    ): KernelCallResult = when (decoded) {
        is AgentKernelFrameCodec.DecodeOutcome.Invalid -> {
            recordFailure(op)
            KernelCallResult.Fallback("frame_invalid:${decoded.reason}", AgentKernelStatus.FRAME_ERROR)
        }
        is AgentKernelFrameCodec.DecodeOutcome.Ok -> {
            val resp = decoded.response
            when (resp.status) {
                AgentKernelStatus.OK -> {
                    failureCounts[op]?.set(0)
                    KernelCallResult.Ok(
                        payloadBytes = resp.payloadBytes,
                        major = resp.major,
                        wireVersion = wireVersion,
                        transportMode = transportMode,
                        encodeMicros = encodeMicros,
                        computeMicros = computeMicros,
                        decodeMicros = decodeMicros
                    )
                }
                AgentKernelStatus.LIMIT_EXCEEDED ->
                    KernelCallResult.Fallback("limit_exceeded", resp.status)
                AgentKernelStatus.UNCERTAIN ->
                    KernelCallResult.Fallback("uncertain", resp.status)
                AgentKernelStatus.UNIMPLEMENTED_OP ->
                    KernelCallResult.Fallback("unimplemented", resp.status)
                AgentKernelStatus.UNSUPPORTED_VERSION,
                AgentKernelStatus.FRAME_ERROR,
                AgentKernelStatus.INTERNAL_ERROR -> {
                    recordFailure(op)
                    KernelCallResult.Fallback("status_${resp.status.name.lowercase()}", resp.status)
                }
            }
        }
    }

    private fun borrowBufferPair(minInputBytes: Int): BufferPair? {
        val pooled = bufferPool.poll()
        if (pooled != null && pooled.input.capacity() >= minInputBytes) {
            return pooled
        }
        val cap = maxOf(DIRECT_BUFFER_DEFAULT_BYTES, minInputBytes).coerceAtMost(DIRECT_BUFFER_MAX_BYTES)
        return runCatching {
            BufferPair(
                input = ByteBuffer.allocateDirect(cap).order(ByteOrder.LITTLE_ENDIAN),
                output = ByteBuffer.allocateDirect(cap).order(ByteOrder.LITTLE_ENDIAN)
            )
        }.getOrNull()
    }

    private fun returnBufferPair(pair: BufferPair) {
        if (pair.input.capacity() <= DIRECT_BUFFER_MAX_BYTES &&
            pair.output.capacity() <= DIRECT_BUFFER_MAX_BYTES
        ) {
            bufferPool.offer(pair)
        }
    }

    fun resetCircuitBreaker(op: AgentKernelOp? = null) {
        if (op == null) {
            trippedOps.clear()
            failureCounts.clear()
        } else {
            trippedOps.remove(op)
            failureCounts.remove(op)
        }
    }

    fun diagnostics(maxPermits: Int = maxConcurrentCalls): Diagnostics {
        val loaded = transport.ensureLoaded()
        val ver = if (loaded) runCatching { transport.apiVersion() }.getOrNull() else null
        return Diagnostics(
            loaded = loaded,
            activePermitsInUse = (maxPermits - permits.availablePermits()).coerceAtLeast(0),
            trippedOperators = trippedOps.toSet(),
            lastApiVersion = ver
        )
    }

    fun shutdown() {
        executor.shutdown()
        bufferPool.clear()
    }

    private fun recordFailure(op: AgentKernelOp) {
        val count = failureCounts.computeIfAbsent(op) { AtomicInteger(0) }.incrementAndGet()
        if (count >= config.circuitBreakerThreshold.coerceAtLeast(1)) {
            trippedOps.add(op)
        }
    }

    private fun tripAllLoadedFailure() {
        AgentKernelOp.entries.forEach { trippedOps.add(it) }
    }

    companion object {
        const val DIRECT_BUFFER_DEFAULT_BYTES: Int = 64 * 1024
        const val DIRECT_BUFFER_MAX_BYTES: Int = 512 * 1024
        private val WIPE_ZEROS = ByteArray(4096)

        val shared: AgentKernelRuntime by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
            AgentKernelRuntime()
        }
    }
}
