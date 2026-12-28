package com.muyuchat.mca.agent.kernel

import com.muyuchat.mca.agent.kernel.AgentKernelOperators.KernelExecutionTrace
import com.muyuchat.mca.agent.kernel.AgentKernelOperators.PATH_KOTLIN
import com.muyuchat.mca.agent.kernel.AgentKernelOperators.PATH_RUST_FALLBACK
import com.muyuchat.mca.agent.kernel.AgentKernelOperators.PATH_RUST_ON
import com.muyuchat.mca.agent.kernel.AgentKernelOperators.PATH_RUST_SHADOW_MATCH
import com.muyuchat.mca.agent.kernel.AgentKernelOperators.emit

/**
 * Context planning kernel operator (Op 3 `CONTEXT_PLAN`).
 *
 * Enforces exact segment counts, valid UTF-8 character boundaries on `safeTruncateBytes`, valid
 * duplicate index references, and protection of user/interjection/approval/envelope/error segments
 * before returning any Rust plan.
 */
internal object AgentKernelContextOperators {

    private val PROTECTED_ROLES = setOf(
        "system",
        "user",
        "user_goal",
        "user_answer",
        "UserAnswer",
        "user_interjection",
        "UserInterjection",
        "protocol_error",
        "ProtocolError",
        "approval",
        "assistant_envelope",
        "AssistantEnvelope"
    )

    fun planContext(
        request: AgentKernelBinaryCodec.ContextPlanRequest,
        runtime: AgentKernelRuntime
    ): AgentKernelBinaryCodec.ContextPlanResponse? {
        val mode = runtime.modeFor(AgentKernelOp.CONTEXT_PLAN)
        if (mode == AgentKernelMode.OFF) {
            emit(KernelExecutionTrace(AgentKernelOp.CONTEXT_PLAN, PATH_KOTLIN))
            return null
        }
        val estimatedBytes = utf8ByteLength(request.systemPrompt) +
            utf8ByteLength(request.userGoal) +
            request.segments.sumOf { utf8ByteLength(it.text) }
        if (estimatedBytes < runtime.config.minContextBytesForNative) {
            emit(KernelExecutionTrace(AgentKernelOp.CONTEXT_PLAN, PATH_KOTLIN))
            return null
        }
        val tCall0 = System.nanoTime()
        val payload = AgentKernelBinaryCodec.encodeContextPlanRequest(request)
        val encMicros = (System.nanoTime() - tCall0) / 1_000L
        if (payload == null) {
            emit(KernelExecutionTrace(AgentKernelOp.CONTEXT_PLAN, PATH_RUST_FALLBACK, "encode_limit"))
            return null
        }
        val rustResp = runtime.invokeBytes(
            op = AgentKernelOp.CONTEXT_PLAN,
            payloadBytes = payload,
            wireVersion = AgentKernelWireVersion.V2_BINARY,
            transportMode = runtime.config.transportMode,
            encodeMicrosOverride = encMicros,
            recordTelemetry = false
        )
        return when (rustResp) {
            is AgentKernelRuntime.KernelCallResult.Ok -> {
                val tDec0 = System.nanoTime()
                val decoded = AgentKernelBinaryCodec.decodeContextPlanResponse(rustResp.payloadBytes)
                val decMicros = rustResp.decodeMicros + (System.nanoTime() - tDec0) / 1_000L
                val valid = decoded != null && isValidContextPlan(request, decoded)
                val reason = if (!valid) {
                    if (decoded == null) "binary_decode_failed" else "invalid_context_plan"
                } else {
                    null
                }
                emit(
                    KernelExecutionTrace(
                        op = AgentKernelOp.CONTEXT_PLAN,
                        path = if (!valid) {
                            PATH_RUST_FALLBACK
                        } else if (mode == AgentKernelMode.ON) {
                            PATH_RUST_ON
                        } else {
                            PATH_RUST_SHADOW_MATCH
                        },
                        fallbackReason = reason,
                        wireVersion = rustResp.wireVersion,
                        transportMode = rustResp.transportMode,
                        encodeMicros = rustResp.encodeMicros,
                        computeMicros = rustResp.computeMicros,
                        decodeMicros = decMicros
                    )
                )
                // Structural validation only (no Kotlin context-plan comparison here), so parityMatch is null.
                AgentKernelOperators.recordTelemetry(
                    runtime, AgentKernelOp.CONTEXT_PLAN, mode, rustResp.wireVersion,
                    rustResp.transportMode, payload.size, valid && mode == AgentKernelMode.ON,
                    rustResp.computeMicros, AgentKernelOperators.jniMicrosOf(rustResp, encMicros),
                    (System.nanoTime() - tCall0) / 1_000L, reason, null
                )
                if (valid) decoded else null
            }
            is AgentKernelRuntime.KernelCallResult.Fallback -> {
                emit(KernelExecutionTrace(AgentKernelOp.CONTEXT_PLAN, PATH_RUST_FALLBACK, rustResp.reason))
                AgentKernelOperators.recordTelemetry(
                    runtime, AgentKernelOp.CONTEXT_PLAN, mode, AgentKernelWireVersion.V2_BINARY,
                    runtime.config.transportMode, payload.size, false, 0L, 0L,
                    (System.nanoTime() - tCall0) / 1_000L, rustResp.reason, null
                )
                null
            }
        }
    }

    /** Allocation-free exact UTF-8 byte length (handles CJK 3-byte and surrogate-pair 4-byte chars). */
    internal fun utf8ByteLength(text: String): Int {
        var bytes = 0
        var i = 0
        val len = text.length
        while (i < len) {
            val ch = text[i]
            when {
                ch.code < 0x80 -> {
                    bytes += 1
                    i += 1
                }
                ch.code < 0x800 -> {
                    bytes += 2
                    i += 1
                }
                ch.isHighSurrogate() && i + 1 < len && text[i + 1].isLowSurrogate() -> {
                    bytes += 4
                    i += 2
                }
                else -> {
                    bytes += 3
                    i += 1
                }
            }
        }
        return bytes
    }

    private fun isValidContextPlan(
        request: AgentKernelBinaryCodec.ContextPlanRequest,
        decoded: AgentKernelBinaryCodec.ContextPlanResponse
    ): Boolean {
        val segCount = request.segments.size
        if (decoded.segments.size != segCount) return false

        val duplicateIndices = HashSet<Int>(decoded.duplicates.size)
        for (dup in decoded.duplicates) {
            if (dup.index !in 0 until segCount) return false
            if (dup.firstIndex !in 0 until segCount) return false
            if (dup.firstIndex >= dup.index) return false
            if (!duplicateIndices.add(dup.index)) return false
        }

        for (i in 0 until segCount) {
            val segPlan = decoded.segments[i]
            if (segPlan.index != i) return false
            val inputSeg = request.segments[i]
            val utf8Bytes = inputSeg.text.toByteArray(Charsets.UTF_8)
            if (segPlan.utf8Bytes != utf8Bytes.size) return false
            if (segPlan.safeTruncateBytes !in 0..utf8Bytes.size) return false
            if (!isUtf8CharBoundary(utf8Bytes, segPlan.safeTruncateBytes)) return false

            val mustBeProtected = inputSeg.explicitProtected || inputSeg.role in PROTECTED_ROLES
            if (mustBeProtected && !segPlan.isProtected) return false
            if (segPlan.isProtected && i in duplicateIndices) return false
        }
        return true
    }

    /** Valid UTF-8 boundary iff offset is start/end or byte at offset is not a continuation (`10xxxxxx`). */
    private fun isUtf8CharBoundary(utf8Bytes: ByteArray, offset: Int): Boolean {
        if (offset == 0 || offset == utf8Bytes.size) return true
        return (utf8Bytes[offset].toInt() and 0xC0) != 0x80
    }
}
