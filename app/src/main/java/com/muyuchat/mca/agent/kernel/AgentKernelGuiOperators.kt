package com.muyuchat.mca.agent.kernel

import com.muyuchat.core.dsh.a11y.policy.A11yNode
import com.muyuchat.mca.agent.kernel.AgentKernelOperators.KernelExecutionTrace
import com.muyuchat.mca.agent.kernel.AgentKernelOperators.PATH_KOTLIN
import com.muyuchat.mca.agent.kernel.AgentKernelOperators.PATH_RUST_FALLBACK
import com.muyuchat.mca.agent.kernel.AgentKernelOperators.PATH_RUST_ON
import com.muyuchat.mca.agent.kernel.AgentKernelOperators.PATH_RUST_SHADOW_DIFF
import com.muyuchat.mca.agent.kernel.AgentKernelOperators.PATH_RUST_SHADOW_MATCH
import com.muyuchat.mca.agent.kernel.AgentKernelOperators.emit
import com.muyuchat.mca.agent.tools.ActionVerification
import com.muyuchat.mca.agent.tools.ActionVerificationStatus
import com.muyuchat.mca.agent.tools.AgentScreenPageTracker
import com.muyuchat.mca.agent.tools.AgentScreenTargetResolver
import com.muyuchat.mca.agent.tools.ScreenActionCondition
import com.muyuchat.mca.agent.tools.ScreenCandidate
import com.muyuchat.mca.agent.tools.ScreenPageDiffResult
import com.muyuchat.mca.agent.tools.ScreenPageSnapshot
import com.muyuchat.mca.agent.tools.ScreenTarget

/**
 * GUI kernel operators (Op 1 `GUI_CANDIDATES`, Op 2 `PAGE_DIFF`, Op 7 `ACTION_VERIFY`).
 *
 * In `ON` mode, each operator invokes Rust V2 directly, validates structural and sensitivity
 * invariants, and returns the Rust-derived result without running the full Kotlin pass first.
 * Any decode failure, invariant violation, or runtime error falls back cleanly to Kotlin.
 */
internal object AgentKernelGuiOperators {

    fun resolveGuiCandidates(
        generation: Long,
        target: ScreenTarget,
        nodes: List<A11yNode>,
        runtime: AgentKernelRuntime,
        taskValid: Boolean,
        maxCandidates: Int
    ): List<ScreenCandidate> {
        val mode = runtime.modeFor(AgentKernelOp.GUI_CANDIDATES)
        if (!taskValid || mode == AgentKernelMode.OFF ||
            nodes.size < runtime.config.minGuiNodesForNative ||
            nodes.size > AgentKernelFrameCodec.MAX_GUI_NODES
        ) {
            emit(KernelExecutionTrace(AgentKernelOp.GUI_CANDIDATES, PATH_KOTLIN))
            return AgentScreenTargetResolver.candidates(target, nodes)
        }
        val tCall0 = System.nanoTime()
        val tEnc0 = tCall0
        val reqPayload = AgentKernelBinaryCodec.encodeGuiCandidatesRequest(
            generation = generation,
            maxCandidates = maxCandidates,
            target = target,
            nodes = nodes
        )
        val encMicros = (System.nanoTime() - tEnc0) / 1_000L
        if (reqPayload == null) {
            emit(KernelExecutionTrace(AgentKernelOp.GUI_CANDIDATES, PATH_RUST_FALLBACK, "encode_limit"))
            return AgentScreenTargetResolver.candidates(target, nodes)
        }

        if (mode == AgentKernelMode.SHADOW) {
            val kotlinResult = AgentScreenTargetResolver.candidates(target, nodes)
            val rustResp = runtime.invokeBytes(
                op = AgentKernelOp.GUI_CANDIDATES,
                payloadBytes = reqPayload,
                wireVersion = AgentKernelWireVersion.V2_BINARY,
                transportMode = runtime.config.transportMode,
                encodeMicrosOverride = encMicros,
                recordTelemetry = false
            )
            when (rustResp) {
                is AgentKernelRuntime.KernelCallResult.Ok -> {
                    val tDec0 = System.nanoTime()
                    val decoded = AgentKernelBinaryCodec.decodeGuiCandidatesResponse(rustResp.payloadBytes)
                    val decMicros = rustResp.decodeMicros + (System.nanoTime() - tDec0) / 1_000L
                    if (decoded == null) {
                        emit(
                            KernelExecutionTrace(
                                op = AgentKernelOp.GUI_CANDIDATES,
                                path = PATH_RUST_FALLBACK,
                                fallbackReason = "binary_decode_failed",
                                wireVersion = rustResp.wireVersion,
                                transportMode = rustResp.transportMode,
                                encodeMicros = rustResp.encodeMicros,
                                computeMicros = rustResp.computeMicros,
                                decodeMicros = decMicros
                            )
                        )
                        AgentKernelOperators.recordTelemetry(
                            runtime, AgentKernelOp.GUI_CANDIDATES, mode, rustResp.wireVersion,
                            rustResp.transportMode, reqPayload.size, false, rustResp.computeMicros,
                            AgentKernelOperators.jniMicrosOf(rustResp, encMicros),
                            (System.nanoTime() - tCall0) / 1_000L, "binary_decode_failed", null
                        )
                    } else {
                        val diff = compareGuiCandidates(generation, maxCandidates, nodes, kotlinResult, decoded)
                        emit(
                            KernelExecutionTrace(
                                op = AgentKernelOp.GUI_CANDIDATES,
                                path = if (diff == null) PATH_RUST_SHADOW_MATCH else PATH_RUST_SHADOW_DIFF,
                                diffReason = diff,
                                wireVersion = rustResp.wireVersion,
                                transportMode = rustResp.transportMode,
                                encodeMicros = rustResp.encodeMicros,
                                computeMicros = rustResp.computeMicros,
                                decodeMicros = decMicros
                            )
                        )
                        AgentKernelOperators.recordTelemetry(
                            runtime, AgentKernelOp.GUI_CANDIDATES, mode, rustResp.wireVersion,
                            rustResp.transportMode, reqPayload.size, false, rustResp.computeMicros,
                            AgentKernelOperators.jniMicrosOf(rustResp, encMicros),
                            (System.nanoTime() - tCall0) / 1_000L, diff, diff == null
                        )
                    }
                }
                is AgentKernelRuntime.KernelCallResult.Fallback -> {
                    emit(KernelExecutionTrace(AgentKernelOp.GUI_CANDIDATES, PATH_RUST_FALLBACK, rustResp.reason))
                    AgentKernelOperators.recordTelemetry(
                        runtime, AgentKernelOp.GUI_CANDIDATES, mode, AgentKernelWireVersion.V2_BINARY,
                        runtime.config.transportMode, reqPayload.size, false, 0L, 0L,
                        (System.nanoTime() - tCall0) / 1_000L, rustResp.reason, null
                    )
                }
            }
            return kotlinResult
        }

        // ON mode: strict decode + node index / sensitivity / generation / bounds re-validation.
        val rustResp = runtime.invokeBytes(
            op = AgentKernelOp.GUI_CANDIDATES,
            payloadBytes = reqPayload,
            wireVersion = AgentKernelWireVersion.V2_BINARY,
            transportMode = runtime.config.transportMode,
            encodeMicrosOverride = encMicros,
            recordTelemetry = false
        )
        if (rustResp is AgentKernelRuntime.KernelCallResult.Ok) {
            val tDec0 = System.nanoTime()
            val decoded = AgentKernelBinaryCodec.decodeGuiCandidatesResponse(rustResp.payloadBytes)
            val decMicros = rustResp.decodeMicros + (System.nanoTime() - tDec0) / 1_000L
            if (decoded != null &&
                decoded.generation == generation &&
                decoded.candidates.size <= maxCandidates &&
                !(decoded.truncated && decoded.unique)
            ) {
                val rebuilt = rebuildValidatedCandidates(nodes, decoded)
                if (rebuilt != null) {
                    emit(
                        KernelExecutionTrace(
                            op = AgentKernelOp.GUI_CANDIDATES,
                            path = PATH_RUST_ON,
                            wireVersion = rustResp.wireVersion,
                            transportMode = rustResp.transportMode,
                            encodeMicros = rustResp.encodeMicros,
                            computeMicros = rustResp.computeMicros,
                            decodeMicros = decMicros
                        )
                    )
                    AgentKernelOperators.recordTelemetry(
                        runtime, AgentKernelOp.GUI_CANDIDATES, mode, rustResp.wireVersion,
                        rustResp.transportMode, reqPayload.size, true, rustResp.computeMicros,
                        AgentKernelOperators.jniMicrosOf(rustResp, encMicros),
                        (System.nanoTime() - tCall0) / 1_000L, null, null
                    )
                    return rebuilt
                }
            }
            emit(
                KernelExecutionTrace(
                    op = AgentKernelOp.GUI_CANDIDATES,
                    path = PATH_RUST_FALLBACK,
                    fallbackReason = "invalid_or_rejected_gui_response",
                    wireVersion = rustResp.wireVersion,
                    transportMode = rustResp.transportMode,
                    encodeMicros = rustResp.encodeMicros,
                    computeMicros = rustResp.computeMicros,
                    decodeMicros = decMicros
                )
            )
            AgentKernelOperators.recordTelemetry(
                runtime, AgentKernelOp.GUI_CANDIDATES, mode, rustResp.wireVersion,
                rustResp.transportMode, reqPayload.size, false, rustResp.computeMicros,
                AgentKernelOperators.jniMicrosOf(rustResp, encMicros),
                (System.nanoTime() - tCall0) / 1_000L, "invalid_or_rejected_gui_response", null
            )
        } else if (rustResp is AgentKernelRuntime.KernelCallResult.Fallback) {
            emit(KernelExecutionTrace(AgentKernelOp.GUI_CANDIDATES, PATH_RUST_FALLBACK, rustResp.reason))
            AgentKernelOperators.recordTelemetry(
                runtime, AgentKernelOp.GUI_CANDIDATES, mode, AgentKernelWireVersion.V2_BINARY,
                runtime.config.transportMode, reqPayload.size, false, 0L, 0L,
                (System.nanoTime() - tCall0) / 1_000L, rustResp.reason, null
            )
        }
        return AgentScreenTargetResolver.candidates(target, nodes)
    }

    fun diffPages(
        before: ScreenPageSnapshot,
        after: ScreenPageSnapshot,
        preserveTimeAndNumbers: Boolean,
        runtime: AgentKernelRuntime
    ): ScreenPageDiffResult {
        val mode = runtime.modeFor(AgentKernelOp.PAGE_DIFF)
        if (mode == AgentKernelMode.OFF ||
            (before.nodes.size.toLong() + after.nodes.size.toLong()) < runtime.config.minPageDiffNodesForNative.toLong()
        ) {
            emit(KernelExecutionTrace(AgentKernelOp.PAGE_DIFF, PATH_KOTLIN))
            return AgentScreenPageTracker.diff(before, after, preserveTimeAndNumbers)
        }
        val tCall0 = System.nanoTime()
        val payload = AgentKernelBinaryCodec.encodePageDiffRequest(before, after, preserveTimeAndNumbers)
        val encMicros = (System.nanoTime() - tCall0) / 1_000L
        if (payload == null) {
            emit(KernelExecutionTrace(AgentKernelOp.PAGE_DIFF, PATH_RUST_FALLBACK, "encode_limit"))
            return AgentScreenPageTracker.diff(before, after, preserveTimeAndNumbers)
        }

        if (mode == AgentKernelMode.SHADOW) {
            val kotlinResult = AgentScreenPageTracker.diff(before, after, preserveTimeAndNumbers)
            val rustResp = runtime.invokeBytes(
                op = AgentKernelOp.PAGE_DIFF,
                payloadBytes = payload,
                wireVersion = AgentKernelWireVersion.V2_BINARY,
                transportMode = runtime.config.transportMode,
                encodeMicrosOverride = encMicros,
                recordTelemetry = false
            )
            when (rustResp) {
                is AgentKernelRuntime.KernelCallResult.Ok -> {
                    val tDec0 = System.nanoTime()
                    val decoded = AgentKernelBinaryCodec.decodePageDiffResponse(rustResp.payloadBytes)
                    val decMicros = rustResp.decodeMicros + (System.nanoTime() - tDec0) / 1_000L
                    if (decoded == null) {
                        emit(
                            KernelExecutionTrace(
                                op = AgentKernelOp.PAGE_DIFF,
                                path = PATH_RUST_FALLBACK,
                                fallbackReason = "binary_decode_failed",
                                wireVersion = rustResp.wireVersion,
                                transportMode = rustResp.transportMode,
                                encodeMicros = rustResp.encodeMicros,
                                computeMicros = rustResp.computeMicros,
                                decodeMicros = decMicros
                            )
                        )
                        AgentKernelOperators.recordTelemetry(
                            runtime, AgentKernelOp.PAGE_DIFF, mode, rustResp.wireVersion,
                            rustResp.transportMode, payload.size, false, rustResp.computeMicros,
                            AgentKernelOperators.jniMicrosOf(rustResp, encMicros),
                            (System.nanoTime() - tCall0) / 1_000L, "binary_decode_failed", null
                        )
                    } else {
                        val diff = comparePageDiff(kotlinResult, decoded)
                        emit(
                            KernelExecutionTrace(
                                op = AgentKernelOp.PAGE_DIFF,
                                path = if (diff == null) PATH_RUST_SHADOW_MATCH else PATH_RUST_SHADOW_DIFF,
                                diffReason = diff,
                                wireVersion = rustResp.wireVersion,
                                transportMode = rustResp.transportMode,
                                encodeMicros = rustResp.encodeMicros,
                                computeMicros = rustResp.computeMicros,
                                decodeMicros = decMicros
                            )
                        )
                        AgentKernelOperators.recordTelemetry(
                            runtime, AgentKernelOp.PAGE_DIFF, mode, rustResp.wireVersion,
                            rustResp.transportMode, payload.size, false, rustResp.computeMicros,
                            AgentKernelOperators.jniMicrosOf(rustResp, encMicros),
                            (System.nanoTime() - tCall0) / 1_000L, diff, diff == null
                        )
                    }
                }
                is AgentKernelRuntime.KernelCallResult.Fallback -> {
                    emit(KernelExecutionTrace(AgentKernelOp.PAGE_DIFF, PATH_RUST_FALLBACK, rustResp.reason))
                    AgentKernelOperators.recordTelemetry(
                        runtime, AgentKernelOp.PAGE_DIFF, mode, AgentKernelWireVersion.V2_BINARY,
                        runtime.config.transportMode, payload.size, false, 0L, 0L,
                        (System.nanoTime() - tCall0) / 1_000L, rustResp.reason, null
                    )
                }
            }
            return kotlinResult
        }

        // ON mode: call Rust V2 directly and skip Kotlin diff unless validation/runtime fails.
        val rustResp = runtime.invokeBytes(
            op = AgentKernelOp.PAGE_DIFF,
            payloadBytes = payload,
            wireVersion = AgentKernelWireVersion.V2_BINARY,
            transportMode = runtime.config.transportMode,
            encodeMicrosOverride = encMicros,
            recordTelemetry = false
        )
        if (rustResp is AgentKernelRuntime.KernelCallResult.Ok) {
            val tDec0 = System.nanoTime()
            val decoded = AgentKernelBinaryCodec.decodePageDiffResponse(rustResp.payloadBytes)
            val decMicros = rustResp.decodeMicros + (System.nanoTime() - tDec0) / 1_000L
            val adopted = decoded?.let { buildValidatedPageDiff(before, after, it) }
            if (adopted != null) {
                emit(
                    KernelExecutionTrace(
                        op = AgentKernelOp.PAGE_DIFF,
                        path = PATH_RUST_ON,
                        wireVersion = rustResp.wireVersion,
                        transportMode = rustResp.transportMode,
                        encodeMicros = rustResp.encodeMicros,
                        computeMicros = rustResp.computeMicros,
                        decodeMicros = decMicros
                    )
                )
                AgentKernelOperators.recordTelemetry(
                    runtime, AgentKernelOp.PAGE_DIFF, mode, rustResp.wireVersion,
                    rustResp.transportMode, payload.size, true, rustResp.computeMicros,
                    AgentKernelOperators.jniMicrosOf(rustResp, encMicros),
                    (System.nanoTime() - tCall0) / 1_000L, null, null
                )
                return adopted
            }
            val reason = if (decoded == null) "binary_decode_failed" else "invalid_or_rejected_page_diff"
            emit(
                KernelExecutionTrace(
                    op = AgentKernelOp.PAGE_DIFF,
                    path = PATH_RUST_FALLBACK,
                    fallbackReason = reason,
                    wireVersion = rustResp.wireVersion,
                    transportMode = rustResp.transportMode,
                    encodeMicros = rustResp.encodeMicros,
                    computeMicros = rustResp.computeMicros,
                    decodeMicros = decMicros
                )
            )
            AgentKernelOperators.recordTelemetry(
                runtime, AgentKernelOp.PAGE_DIFF, mode, rustResp.wireVersion,
                rustResp.transportMode, payload.size, false, rustResp.computeMicros,
                AgentKernelOperators.jniMicrosOf(rustResp, encMicros),
                (System.nanoTime() - tCall0) / 1_000L, reason, null
            )
        } else if (rustResp is AgentKernelRuntime.KernelCallResult.Fallback) {
            emit(KernelExecutionTrace(AgentKernelOp.PAGE_DIFF, PATH_RUST_FALLBACK, rustResp.reason))
            AgentKernelOperators.recordTelemetry(
                runtime, AgentKernelOp.PAGE_DIFF, mode, AgentKernelWireVersion.V2_BINARY,
                runtime.config.transportMode, payload.size, false, 0L, 0L,
                (System.nanoTime() - tCall0) / 1_000L, rustResp.reason, null
            )
        }
        return AgentScreenPageTracker.diff(before, after, preserveTimeAndNumbers)
    }

    fun verifyAction(
        before: ScreenPageSnapshot,
        after: ScreenPageSnapshot,
        condition: ScreenActionCondition,
        preserveTimeAndNumbers: Boolean,
        runtime: AgentKernelRuntime
    ): ActionVerification {
        val mode = runtime.modeFor(AgentKernelOp.ACTION_VERIFY)
        if (before.displayId != after.displayId || before.sessionKey != after.sessionKey) {
            emit(KernelExecutionTrace(AgentKernelOp.ACTION_VERIFY, PATH_KOTLIN))
            return ActionVerification(
                status = ActionVerificationStatus.UNKNOWN,
                evidenceIndices = emptyList(),
                reason = "session_mismatch",
                pageChanged = false
            )
        }
        if (mode == AgentKernelMode.OFF ||
            (before.nodes.size.toLong() + after.nodes.size.toLong()) < runtime.config.minActionVerifyNodesForNative.toLong()
        ) {
            emit(KernelExecutionTrace(AgentKernelOp.ACTION_VERIFY, PATH_KOTLIN))
            return AgentScreenPageTracker.verifyAction(before, after, condition, preserveTimeAndNumbers)
        }
        val tCall0 = System.nanoTime()
        val payload = AgentKernelBinaryCodec.encodeActionVerifyRequest(
            before, after, condition, preserveTimeAndNumbers
        )
        val encMicros = (System.nanoTime() - tCall0) / 1_000L
        if (payload == null) {
            emit(KernelExecutionTrace(AgentKernelOp.ACTION_VERIFY, PATH_RUST_FALLBACK, "encode_limit"))
            return AgentScreenPageTracker.verifyAction(before, after, condition, preserveTimeAndNumbers)
        }

        if (mode == AgentKernelMode.SHADOW) {
            val kotlinResult = AgentScreenPageTracker.verifyAction(before, after, condition, preserveTimeAndNumbers)
            val rustResp = runtime.invokeBytes(
                op = AgentKernelOp.ACTION_VERIFY,
                payloadBytes = payload,
                wireVersion = AgentKernelWireVersion.V2_BINARY,
                transportMode = runtime.config.transportMode,
                encodeMicrosOverride = encMicros,
                recordTelemetry = false
            )
            when (rustResp) {
                is AgentKernelRuntime.KernelCallResult.Ok -> {
                    val tDec0 = System.nanoTime()
                    val decoded = AgentKernelBinaryCodec.decodeActionVerifyResponse(rustResp.payloadBytes)
                    val decMicros = rustResp.decodeMicros + (System.nanoTime() - tDec0) / 1_000L
                    if (decoded == null) {
                        emit(
                            KernelExecutionTrace(
                                op = AgentKernelOp.ACTION_VERIFY,
                                path = PATH_RUST_FALLBACK,
                                fallbackReason = "binary_decode_failed",
                                wireVersion = rustResp.wireVersion,
                                transportMode = rustResp.transportMode,
                                encodeMicros = rustResp.encodeMicros,
                                computeMicros = rustResp.computeMicros,
                                decodeMicros = decMicros
                            )
                        )
                        AgentKernelOperators.recordTelemetry(
                            runtime, AgentKernelOp.ACTION_VERIFY, mode, rustResp.wireVersion,
                            rustResp.transportMode, payload.size, false, rustResp.computeMicros,
                            AgentKernelOperators.jniMicrosOf(rustResp, encMicros),
                            (System.nanoTime() - tCall0) / 1_000L, "binary_decode_failed", null
                        )
                    } else {
                        val diff = compareActionVerify(kotlinResult, decoded)
                        emit(
                            KernelExecutionTrace(
                                op = AgentKernelOp.ACTION_VERIFY,
                                path = if (diff == null) PATH_RUST_SHADOW_MATCH else PATH_RUST_SHADOW_DIFF,
                                diffReason = diff,
                                wireVersion = rustResp.wireVersion,
                                transportMode = rustResp.transportMode,
                                encodeMicros = rustResp.encodeMicros,
                                computeMicros = rustResp.computeMicros,
                                decodeMicros = decMicros
                            )
                        )
                        AgentKernelOperators.recordTelemetry(
                            runtime, AgentKernelOp.ACTION_VERIFY, mode, rustResp.wireVersion,
                            rustResp.transportMode, payload.size, false, rustResp.computeMicros,
                            AgentKernelOperators.jniMicrosOf(rustResp, encMicros),
                            (System.nanoTime() - tCall0) / 1_000L, diff, diff == null
                        )
                    }
                }
                is AgentKernelRuntime.KernelCallResult.Fallback -> {
                    emit(KernelExecutionTrace(AgentKernelOp.ACTION_VERIFY, PATH_RUST_FALLBACK, rustResp.reason))
                    AgentKernelOperators.recordTelemetry(
                        runtime, AgentKernelOp.ACTION_VERIFY, mode, AgentKernelWireVersion.V2_BINARY,
                        runtime.config.transportMode, payload.size, false, 0L, 0L,
                        (System.nanoTime() - tCall0) / 1_000L, rustResp.reason, null
                    )
                }
            }
            return kotlinResult
        }

        // ON mode: call Rust V2 directly; validate evidence existence and sensitivity before adopting.
        val rustResp = runtime.invokeBytes(
            op = AgentKernelOp.ACTION_VERIFY,
            payloadBytes = payload,
            wireVersion = AgentKernelWireVersion.V2_BINARY,
            transportMode = runtime.config.transportMode,
            encodeMicrosOverride = encMicros,
            recordTelemetry = false
        )
        if (rustResp is AgentKernelRuntime.KernelCallResult.Ok) {
            val tDec0 = System.nanoTime()
            val decoded = AgentKernelBinaryCodec.decodeActionVerifyResponse(rustResp.payloadBytes)
            val decMicros = rustResp.decodeMicros + (System.nanoTime() - tDec0) / 1_000L
            val adopted = decoded?.let { buildValidatedActionVerification(after, condition, it) }
            if (adopted != null) {
                emit(
                    KernelExecutionTrace(
                        op = AgentKernelOp.ACTION_VERIFY,
                        path = PATH_RUST_ON,
                        wireVersion = rustResp.wireVersion,
                        transportMode = rustResp.transportMode,
                        encodeMicros = rustResp.encodeMicros,
                        computeMicros = rustResp.computeMicros,
                        decodeMicros = decMicros
                    )
                )
                AgentKernelOperators.recordTelemetry(
                    runtime, AgentKernelOp.ACTION_VERIFY, mode, rustResp.wireVersion,
                    rustResp.transportMode, payload.size, true, rustResp.computeMicros,
                    AgentKernelOperators.jniMicrosOf(rustResp, encMicros),
                    (System.nanoTime() - tCall0) / 1_000L, null, null
                )
                return adopted
            }
            val reason = if (decoded == null) "binary_decode_failed" else "invalid_or_rejected_action_verify"
            emit(
                KernelExecutionTrace(
                    op = AgentKernelOp.ACTION_VERIFY,
                    path = PATH_RUST_FALLBACK,
                    fallbackReason = reason,
                    wireVersion = rustResp.wireVersion,
                    transportMode = rustResp.transportMode,
                    encodeMicros = rustResp.encodeMicros,
                    computeMicros = rustResp.computeMicros,
                    decodeMicros = decMicros
                )
            )
            AgentKernelOperators.recordTelemetry(
                runtime, AgentKernelOp.ACTION_VERIFY, mode, rustResp.wireVersion,
                rustResp.transportMode, payload.size, false, rustResp.computeMicros,
                AgentKernelOperators.jniMicrosOf(rustResp, encMicros),
                (System.nanoTime() - tCall0) / 1_000L, reason, null
            )
        } else if (rustResp is AgentKernelRuntime.KernelCallResult.Fallback) {
            emit(KernelExecutionTrace(AgentKernelOp.ACTION_VERIFY, PATH_RUST_FALLBACK, rustResp.reason))
            AgentKernelOperators.recordTelemetry(
                runtime, AgentKernelOp.ACTION_VERIFY, mode, AgentKernelWireVersion.V2_BINARY,
                runtime.config.transportMode, payload.size, false, 0L, 0L,
                (System.nanoTime() - tCall0) / 1_000L, rustResp.reason, null
            )
        }
        return AgentScreenPageTracker.verifyAction(before, after, condition, preserveTimeAndNumbers)
    }

    private fun buildValidatedPageDiff(
        before: ScreenPageSnapshot,
        after: ScreenPageSnapshot,
        rust: AgentKernelBinaryCodec.PageDiffResponse
    ): ScreenPageDiffResult? {
        val expectedMismatch = before.displayId != after.displayId || before.sessionKey != after.sessionKey
        if (expectedMismatch) {
            if (!rust.sessionMismatch) return null
            return ScreenPageDiffResult.SessionMismatch(
                "Snapshot display/session mismatch: before=(${before.displayId},${before.sessionKey}), " +
                    "after=(${after.displayId},${after.sessionKey})"
            )
        }
        if (rust.sessionMismatch) return null
        if (rust.packageChanged != (before.packageName != after.packageName)) return null

        val beforeIndices = HashSet<Int>(before.nodes.size)
        for (node in before.nodes) beforeIndices.add(node.index)
        val afterIndices = HashSet<Int>(after.nodes.size)
        for (node in after.nodes) afterIndices.add(node.index)

        val seenAdded = HashSet<Int>(rust.addedIndices.size)
        for (idx in rust.addedIndices) {
            if (idx !in afterIndices || idx in beforeIndices || !seenAdded.add(idx)) return null
        }
        val seenRemoved = HashSet<Int>(rust.removedIndices.size)
        for (idx in rust.removedIndices) {
            if (idx !in beforeIndices || idx in afterIndices || !seenRemoved.add(idx)) return null
        }
        val seenChanged = HashSet<Int>(rust.changedIndices.size)
        for (idx in rust.changedIndices) {
            if (idx !in beforeIndices || idx !in afterIndices || !seenChanged.add(idx)) return null
        }

        val summary = when {
            !rust.pageChanged -> "no_meaningful_change"
            rust.packageChanged ->
                "package_changed added=${rust.addedIndices.size} removed=${rust.removedIndices.size} " +
                    "changed=${rust.changedIndices.size} layoutChanged=${rust.layoutChanged}"
            else ->
                "added=${rust.addedIndices.size} removed=${rust.removedIndices.size} " +
                    "changed=${rust.changedIndices.size} layoutChanged=${rust.layoutChanged}"
        }
        return ScreenPageDiffResult.Diff(
            pageChanged = rust.pageChanged,
            packageChanged = rust.packageChanged,
            layoutChanged = rust.layoutChanged,
            beforeSignature = rust.beforeSignature,
            afterSignature = rust.afterSignature,
            addedIndices = rust.addedIndices,
            removedIndices = rust.removedIndices,
            changedIndices = rust.changedIndices,
            summary = summary
        )
    }

    private fun buildValidatedActionVerification(
        after: ScreenPageSnapshot,
        condition: ScreenActionCondition,
        rust: AgentKernelBinaryCodec.ActionVerifyResponse
    ): ActionVerification? {
        if (rust.reason.isBlank()) return null
        if (rust.evidenceIndices.size > AgentScreenTargetResolver.MAX_CANDIDATES) return null
        val forbidSensitive = condition is ScreenActionCondition.TextPresent ||
            condition is ScreenActionCondition.CheckedState ||
            condition is ScreenActionCondition.TextAbsent
        val afterByIndex = HashMap<Int, A11yNode>(after.nodes.size)
        for (node in after.nodes) {
            afterByIndex[node.index] = node
        }
        val seen = HashSet<Int>(rust.evidenceIndices.size)
        for (idx in rust.evidenceIndices) {
            val node = afterByIndex[idx] ?: return null
            if (!seen.add(idx)) return null
            if (forbidSensitive && (node.password || node.redacted)) return null
        }
        return ActionVerification(
            status = rust.status,
            evidenceIndices = rust.evidenceIndices,
            reason = rust.reason,
            pageChanged = rust.pageChanged
        )
    }

    private fun compareGuiCandidates(
        expectedGeneration: Long,
        maxCandidates: Int,
        nodes: List<A11yNode>,
        kotlin: List<ScreenCandidate>,
        rust: AgentKernelBinaryCodec.GuiCandidatesResponse
    ): String? {
        if (rust.generation != expectedGeneration) return "diff:generation"
        if (rust.candidates.size != kotlin.size) return "diff:count:${kotlin.size}!=${rust.candidates.size}"
        if (rust.candidates.size > maxCandidates) return "diff:max_candidates"
        if (rust.truncated && rust.unique) return "diff:truncated_marked_unique"
        val expectedUnique = when {
            kotlin.size == 1 && !rust.truncated -> true
            kotlin.size >= 2 && !rust.truncated -> {
                val a = kotlin[0]
                val b = kotlin[1]
                a.kind.ordinal > b.kind.ordinal ||
                    ((a.node.clickable || a.node.input) && !(b.node.clickable || b.node.input))
            }
            else -> false
        }
        if (rust.unique != expectedUnique) return "diff:flag:unique"
        for (i in kotlin.indices) {
            val k = kotlin[i]
            val r = rust.candidates[i]
            if (r.pos !in nodes.indices) return "diff:missing_pos@$i"
            val sourceNode = nodes[r.pos]
            if (sourceNode.index != r.index) return "diff:missing_index@$i"
            if (sourceNode.password || sourceNode.redacted) return "diff:sensitive_exposed@$i"
            if (k.node.index != r.index) return "diff:index@$i:${k.node.index}!=${r.index}"
            if (k.kind != r.kind) return "diff:kind@$i:${k.kind}!=${r.kind}"
            if (k.route != r.route) return "diff:route@$i:${k.route}!=${r.route}"
            if (k.needle != r.needle) return "diff:needle@$i"
        }
        return null
    }

    private fun rebuildValidatedCandidates(
        nodes: List<A11yNode>,
        rust: AgentKernelBinaryCodec.GuiCandidatesResponse
    ): List<ScreenCandidate>? {
        val seen = HashSet<Int>(rust.candidates.size)
        val rebuilt = ArrayList<ScreenCandidate>(rust.candidates.size)
        for (cand in rust.candidates) {
            if (cand.pos !in nodes.indices) return null
            val node = nodes[cand.pos]
            if (node.index != cand.index) return null
            if (node.password || node.redacted) return null
            if (!seen.add(cand.index)) return null
            rebuilt += ScreenCandidate(node = node, kind = cand.kind, route = cand.route, needle = cand.needle)
        }
        return rebuilt
    }

    private fun comparePageDiff(
        kotlin: ScreenPageDiffResult,
        rust: AgentKernelBinaryCodec.PageDiffResponse
    ): String? = when (kotlin) {
        is ScreenPageDiffResult.SessionMismatch ->
            if (rust.sessionMismatch) null else "diff:session_mismatch_flag"
        is ScreenPageDiffResult.Diff -> when {
            rust.sessionMismatch -> "diff:unexpected_session_mismatch"
            kotlin.pageChanged != rust.pageChanged -> "diff:page_changed"
            kotlin.packageChanged != rust.packageChanged -> "diff:package_changed"
            kotlin.layoutChanged != rust.layoutChanged -> "diff:layout_changed"
            kotlin.beforeSignature != rust.beforeSignature -> "diff:before_sig"
            kotlin.afterSignature != rust.afterSignature -> "diff:after_sig"
            kotlin.addedIndices != rust.addedIndices -> "diff:added_indices"
            kotlin.removedIndices != rust.removedIndices -> "diff:removed_indices"
            kotlin.changedIndices != rust.changedIndices -> "diff:changed_indices"
            else -> null
        }
    }

    private fun compareActionVerify(
        kotlin: ActionVerification,
        rust: AgentKernelBinaryCodec.ActionVerifyResponse
    ): String? = when {
        kotlin.status != rust.status -> "diff:verify_status:${kotlin.status}!=${rust.status}"
        kotlin.pageChanged != rust.pageChanged -> "diff:verify_page_changed"
        kotlin.evidenceIndices != rust.evidenceIndices -> "diff:verify_evidence"
        kotlin.reason != rust.reason -> "diff:verify_reason"
        else -> null
    }
}
