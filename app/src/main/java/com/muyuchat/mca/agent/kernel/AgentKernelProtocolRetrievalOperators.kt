package com.muyuchat.mca.agent.kernel

import com.muyuchat.mca.agent.kernel.AgentKernelOperators.KernelExecutionTrace
import com.muyuchat.mca.agent.kernel.AgentKernelOperators.PATH_KOTLIN
import com.muyuchat.mca.agent.kernel.AgentKernelOperators.PATH_RUST_FALLBACK
import com.muyuchat.mca.agent.kernel.AgentKernelOperators.PATH_RUST_ON
import com.muyuchat.mca.agent.kernel.AgentKernelOperators.PATH_RUST_SHADOW_DIFF
import com.muyuchat.mca.agent.kernel.AgentKernelOperators.PATH_RUST_SHADOW_MATCH
import com.muyuchat.mca.agent.kernel.AgentKernelOperators.emit

/**
 * Protocol scan (Op 5), authorized retrieval rank (Op 6), and state replay (Op 8) operators.
 *
 * `scanProtocol` returns validated pre-scan verdicts so strict decoders can short-circuit
 * definitively invalid payloads. `rankRetrieval` validates authorization, scope, deletion,
 * revocation, uniqueness, top-K bounds, and monotonic score ordering before adopting Rust results.
 */
internal object AgentKernelProtocolRetrievalOperators {

    private val VALID_SCAN_STATUSES = setOf("complete", "incomplete", "invalid")

    fun scanProtocol(
        rawText: String,
        ended: Boolean,
        runtime: AgentKernelRuntime
    ): AgentKernelBinaryCodec.ProtocolScanResponse? {
        val mode = runtime.modeFor(AgentKernelOp.PROTOCOL_SCAN)
        if (mode == AgentKernelMode.OFF) {
            emit(KernelExecutionTrace(AgentKernelOp.PROTOCOL_SCAN, PATH_KOTLIN))
            return null
        }
        val minBytes = runtime.config.minProtocolBytesForNative.toLong()
        // Each UTF-16 code unit encodes to at most 3 UTF-8 bytes (surrogate pairs: 2 units -> 4 bytes).
        if (rawText.length.toLong() * 3L < minBytes) {
            emit(KernelExecutionTrace(AgentKernelOp.PROTOCOL_SCAN, PATH_KOTLIN))
            return null
        }
        val rawBytes = rawText.toByteArray(Charsets.UTF_8)
        if (rawBytes.size.toLong() < minBytes) {
            emit(KernelExecutionTrace(AgentKernelOp.PROTOCOL_SCAN, PATH_KOTLIN))
            return null
        }
        val tCall0 = System.nanoTime()
        val payload = AgentKernelBinaryCodec.encodeProtocolScanRequest(rawBytes, ended)
        val encMicros = (System.nanoTime() - tCall0) / 1_000L
        if (payload == null) {
            emit(KernelExecutionTrace(AgentKernelOp.PROTOCOL_SCAN, PATH_RUST_FALLBACK, "encode_limit"))
            return null
        }
        return when (
            val resp = runtime.invokeBytes(
                op = AgentKernelOp.PROTOCOL_SCAN,
                payloadBytes = payload,
                wireVersion = AgentKernelWireVersion.V2_BINARY,
                transportMode = runtime.config.transportMode,
                encodeMicrosOverride = encMicros,
                recordTelemetry = false
            )
        ) {
            is AgentKernelRuntime.KernelCallResult.Ok -> {
                val tDec0 = System.nanoTime()
                val decoded = AgentKernelBinaryCodec.decodeProtocolScanResponse(resp.payloadBytes)
                val decMicros = resp.decodeMicros + (System.nanoTime() - tDec0) / 1_000L
                val valid = decoded != null && isValidProtocolScan(rawBytes.size, decoded)
                val reason = if (!valid) {
                    if (decoded == null) "binary_decode_failed" else "invalid_protocol_scan"
                } else {
                    null
                }
                emit(
                    KernelExecutionTrace(
                        op = AgentKernelOp.PROTOCOL_SCAN,
                        path = if (!valid) {
                            PATH_RUST_FALLBACK
                        } else if (mode == AgentKernelMode.ON) {
                            PATH_RUST_ON
                        } else {
                            PATH_RUST_SHADOW_MATCH
                        },
                        fallbackReason = reason,
                        wireVersion = resp.wireVersion,
                        transportMode = resp.transportMode,
                        encodeMicros = resp.encodeMicros,
                        computeMicros = resp.computeMicros,
                        decodeMicros = decMicros
                    )
                )
                AgentKernelOperators.recordTelemetry(
                    runtime, AgentKernelOp.PROTOCOL_SCAN, mode, resp.wireVersion,
                    resp.transportMode, payload.size, valid && mode == AgentKernelMode.ON,
                    resp.computeMicros, AgentKernelOperators.jniMicrosOf(resp, encMicros),
                    (System.nanoTime() - tCall0) / 1_000L, reason, null
                )
                if (valid) decoded else null
            }
            is AgentKernelRuntime.KernelCallResult.Fallback -> {
                emit(KernelExecutionTrace(AgentKernelOp.PROTOCOL_SCAN, PATH_RUST_FALLBACK, resp.reason))
                AgentKernelOperators.recordTelemetry(
                    runtime, AgentKernelOp.PROTOCOL_SCAN, mode, AgentKernelWireVersion.V2_BINARY,
                    runtime.config.transportMode, payload.size, false, 0L, 0L,
                    (System.nanoTime() - tCall0) / 1_000L, resp.reason, null
                )
                null
            }
        }
    }

    fun rankRetrieval(
        scopeToken: String,
        query: String,
        topK: Int,
        revokedIds: List<String>,
        candidates: List<AgentKernelBinaryCodec.RetrievalCandidateInput>,
        queryVector: FloatArray?,
        runtime: AgentKernelRuntime
    ): AgentKernelBinaryCodec.RetrievalRankResponse? {
        val mode = runtime.modeFor(AgentKernelOp.RETRIEVAL_RANK)
        if (mode == AgentKernelMode.OFF || candidates.size < runtime.config.minRetrievalCandidatesForNative) {
            emit(KernelExecutionTrace(AgentKernelOp.RETRIEVAL_RANK, PATH_KOTLIN))
            return null
        }
        val tCall0 = System.nanoTime()
        val payload = AgentKernelBinaryCodec.encodeRetrievalRankRequest(
            scopeToken, query, topK, revokedIds, candidates, queryVector
        )
        val encMicros = (System.nanoTime() - tCall0) / 1_000L
        if (payload == null) {
            emit(KernelExecutionTrace(AgentKernelOp.RETRIEVAL_RANK, PATH_RUST_FALLBACK, "encode_limit"))
            return null
        }

        return when (
            val resp = runtime.invokeBytes(
                op = AgentKernelOp.RETRIEVAL_RANK,
                payloadBytes = payload,
                wireVersion = AgentKernelWireVersion.V2_BINARY,
                transportMode = runtime.config.transportMode,
                encodeMicrosOverride = encMicros,
                recordTelemetry = false
            )
        ) {
            is AgentKernelRuntime.KernelCallResult.Ok -> {
                val tDec0 = System.nanoTime()
                val decoded = AgentKernelBinaryCodec.decodeRetrievalRankResponse(resp.payloadBytes)
                val securityOk = if (decoded != null) {
                    val revokedSet = if (revokedIds.isEmpty()) emptySet() else revokedIds.toHashSet()
                    val authorizedIds = HashSet<String>(candidates.size)
                    for (candidate in candidates) {
                        if (candidate.authorized &&
                            candidate.scopeToken == scopeToken &&
                            !candidate.deleted &&
                            candidate.id.isNotEmpty() &&
                            candidate.id !in revokedSet
                        ) {
                            authorizedIds.add(candidate.id)
                        }
                    }
                    isValidRetrievalResponse(topK, authorizedIds, decoded)
                } else {
                    false
                }
                val decMicros = resp.decodeMicros + (System.nanoTime() - tDec0) / 1_000L
                val reason = if (!securityOk) "retrieval_security_or_decode_reject" else null
                emit(
                    KernelExecutionTrace(
                        op = AgentKernelOp.RETRIEVAL_RANK,
                        path = if (!securityOk) {
                            PATH_RUST_FALLBACK
                        } else if (mode == AgentKernelMode.ON) {
                            PATH_RUST_ON
                        } else {
                            PATH_RUST_SHADOW_MATCH
                        },
                        fallbackReason = reason,
                        wireVersion = resp.wireVersion,
                        transportMode = resp.transportMode,
                        encodeMicros = resp.encodeMicros,
                        computeMicros = resp.computeMicros,
                        decodeMicros = decMicros
                    )
                )
                AgentKernelOperators.recordTelemetry(
                    runtime, AgentKernelOp.RETRIEVAL_RANK, mode, resp.wireVersion,
                    resp.transportMode, payload.size, securityOk && mode == AgentKernelMode.ON,
                    resp.computeMicros, AgentKernelOperators.jniMicrosOf(resp, encMicros),
                    (System.nanoTime() - tCall0) / 1_000L, reason, null
                )
                if (securityOk) decoded else null
            }
            is AgentKernelRuntime.KernelCallResult.Fallback -> {
                emit(KernelExecutionTrace(AgentKernelOp.RETRIEVAL_RANK, PATH_RUST_FALLBACK, resp.reason))
                AgentKernelOperators.recordTelemetry(
                    runtime, AgentKernelOp.RETRIEVAL_RANK, mode, AgentKernelWireVersion.V2_BINARY,
                    runtime.config.transportMode, payload.size, false, 0L, 0L,
                    (System.nanoTime() - tCall0) / 1_000L, resp.reason, null
                )
                null
            }
        }
    }

    fun replayTransition(
        currentStateCode: Int,
        eventCode: Int,
        pauseReasonCode: Int,
        actualNextStateCode: Int?,
        runtime: AgentKernelRuntime
    ): AgentKernelBinaryCodec.StateReplayResponse? {
        // STATE_REPLAY is strictly shadow-only; never execute or report it as authoritative ON.
        val mode = AgentKernelConfig.capMode(AgentKernelOp.STATE_REPLAY, runtime.modeFor(AgentKernelOp.STATE_REPLAY))
        if (mode == AgentKernelMode.OFF) {
            emit(KernelExecutionTrace(AgentKernelOp.STATE_REPLAY, PATH_KOTLIN))
            return null
        }
        val tCall0 = System.nanoTime()
        val payload = AgentKernelBinaryCodec.encodeStateReplayRequest(
            currentStateCode, eventCode, pauseReasonCode, actualNextStateCode
        )
        return when (
            val resp = runtime.invokeBytes(
                op = AgentKernelOp.STATE_REPLAY,
                payloadBytes = payload,
                wireVersion = AgentKernelWireVersion.V2_BINARY,
                transportMode = runtime.config.transportMode,
                recordTelemetry = false
            )
        ) {
            is AgentKernelRuntime.KernelCallResult.Ok -> {
                val decoded = AgentKernelBinaryCodec.decodeStateReplayResponse(resp.payloadBytes)
                val diff = when {
                    decoded == null -> "decode_failed"
                    decoded.matchesActual == false -> "state_mismatch"
                    else -> null
                }
                emit(
                    KernelExecutionTrace(
                        op = AgentKernelOp.STATE_REPLAY,
                        path = if (decoded == null) {
                            PATH_RUST_FALLBACK
                        } else if (diff == null) {
                            PATH_RUST_SHADOW_MATCH
                        } else {
                            PATH_RUST_SHADOW_DIFF
                        },
                        diffReason = diff,
                        wireVersion = resp.wireVersion,
                        transportMode = resp.transportMode,
                        encodeMicros = resp.encodeMicros,
                        computeMicros = resp.computeMicros,
                        decodeMicros = resp.decodeMicros
                    )
                )
                AgentKernelOperators.recordTelemetry(
                    runtime, AgentKernelOp.STATE_REPLAY, AgentKernelMode.SHADOW, resp.wireVersion,
                    resp.transportMode, payload.size, false, resp.computeMicros,
                    AgentKernelOperators.jniMicrosOf(resp, 0L),
                    (System.nanoTime() - tCall0) / 1_000L, diff, decoded?.matchesActual
                )
                decoded
            }
            is AgentKernelRuntime.KernelCallResult.Fallback -> {
                emit(KernelExecutionTrace(AgentKernelOp.STATE_REPLAY, PATH_RUST_FALLBACK, resp.reason))
                AgentKernelOperators.recordTelemetry(
                    runtime, AgentKernelOp.STATE_REPLAY, AgentKernelMode.SHADOW, AgentKernelWireVersion.V2_BINARY,
                    runtime.config.transportMode, payload.size, false, 0L, 0L,
                    (System.nanoTime() - tCall0) / 1_000L, resp.reason, null
                )
                null
            }
        }
    }

    private fun isValidProtocolScan(
        expectedByteLen: Int,
        decoded: AgentKernelBinaryCodec.ProtocolScanResponse
    ): Boolean {
        if (decoded.byteLength != expectedByteLen) return false
        if (decoded.status !in VALID_SCAN_STATUSES) return false
        val start = decoded.candidateStart
        val end = decoded.candidateEnd
        if (start != null || end != null) {
            if (start == null || end == null) return false
            if (start < 0 || end < start || end > expectedByteLen) return false
        }
        return true
    }

    private fun isValidRetrievalResponse(
        topK: Int,
        authorizedIds: Set<String>,
        decoded: AgentKernelBinaryCodec.RetrievalRankResponse
    ): Boolean {
        val cap = topK.coerceAtLeast(0).coerceAtMost(AgentKernelFrameCodec.MAX_CANDIDATES)
        if (decoded.results.size > cap) return false
        val seenIds = HashSet<String>(decoded.results.size)
        var prevScore = Long.MAX_VALUE
        for (hit in decoded.results) {
            if (hit.scoreMicros <= 0L) return false
            if (hit.id !in authorizedIds) return false
            if (!seenIds.add(hit.id)) return false
            if (hit.scoreMicros > prevScore) return false
            prevScore = hit.scoreMicros
        }
        return true
    }
}
