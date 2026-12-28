package com.muyuchat.mca.agent.kernel

import com.muyuchat.mca.agent.routing.AgentRouteInput
import com.muyuchat.mca.agent.routing.RouteDecision
import com.muyuchat.mca.agent.tools.ActionVerification
import com.muyuchat.mca.agent.tools.AgentScreenTargetResolver
import com.muyuchat.mca.agent.tools.ScreenActionCondition
import com.muyuchat.mca.agent.tools.ScreenCandidate
import com.muyuchat.mca.agent.tools.ScreenPageDiffResult
import com.muyuchat.mca.agent.tools.ScreenPageSnapshot
import com.muyuchat.mca.agent.tools.ScreenTarget
import com.muyuchat.core.dsh.a11y.policy.A11yNode
import java.util.concurrent.atomic.AtomicLong

/**
 * Lean facade connecting Kotlin authoritative implementations to the optional Rust Agent Kernel V2.
 *
 * Defaults stay `AgentKernelMode.OFF` (`AgentKernelConfig.ALL_OFF`) until Android ARM64 device gates
 * pass. In `SHADOW` mode Rust outputs are strictly compared and Kotlin remains returned; in `ON`
 * mode validated Rust outputs are adopted directly without first running the full Kotlin pass.
 *
 * Cross-language guarantees across all `agent/kernel` Kotlin files:
 * - Zero `String.contains` or `Regex` extraction anywhere.
 * - Strict frame + binary v2 decoding with echoed sequence, opcode, version, and exact byte length.
 * - Pure computation only: zero state writes, zero permission grants, zero side effects.
 */
internal object AgentKernelOperators {

    data class KernelExecutionTrace(
        val op: AgentKernelOp,
        val path: String, // "kotlin" | "rust_shadow_match" | "rust_shadow_diff" | "rust_on" | "rust_fallback"
        val fallbackReason: String? = null,
        val diffReason: String? = null,
        val wireVersion: AgentKernelWireVersion? = null,
        val transportMode: AgentKernelTransportMode? = null,
        val encodeMicros: Long = 0L,
        val computeMicros: Long = 0L,
        val decodeMicros: Long = 0L
    )

    /** Immutable per-operator adoption and latency snapshot. */
    data class KernelOperatorStats(
        val op: AgentKernelOp,
        val totalCalls: Long,
        val kotlinOnly: Long,
        val rustOnAdopted: Long,
        val rustShadowMatch: Long,
        val rustShadowDiff: Long,
        val rustFallback: Long,
        val totalEncodeMicros: Long,
        val totalComputeMicros: Long,
        val totalDecodeMicros: Long
    )

    private class OpAtomicCounters {
        val totalCalls = AtomicLong(0L)
        val kotlinOnly = AtomicLong(0L)
        val rustOnAdopted = AtomicLong(0L)
        val rustShadowMatch = AtomicLong(0L)
        val rustShadowDiff = AtomicLong(0L)
        val rustFallback = AtomicLong(0L)
        val totalEncodeMicros = AtomicLong(0L)
        val totalComputeMicros = AtomicLong(0L)
        val totalDecodeMicros = AtomicLong(0L)

        fun record(trace: KernelExecutionTrace) {
            totalCalls.incrementAndGet()
            when (trace.path) {
                PATH_KOTLIN -> kotlinOnly.incrementAndGet()
                PATH_RUST_ON -> rustOnAdopted.incrementAndGet()
                PATH_RUST_SHADOW_MATCH -> rustShadowMatch.incrementAndGet()
                PATH_RUST_SHADOW_DIFF -> rustShadowDiff.incrementAndGet()
                PATH_RUST_FALLBACK -> rustFallback.incrementAndGet()
            }
            if (trace.encodeMicros > 0L) totalEncodeMicros.addAndGet(trace.encodeMicros)
            if (trace.computeMicros > 0L) totalComputeMicros.addAndGet(trace.computeMicros)
            if (trace.decodeMicros > 0L) totalDecodeMicros.addAndGet(trace.decodeMicros)
        }

        fun snapshot(op: AgentKernelOp): KernelOperatorStats = KernelOperatorStats(
            op = op,
            totalCalls = totalCalls.get(),
            kotlinOnly = kotlinOnly.get(),
            rustOnAdopted = rustOnAdopted.get(),
            rustShadowMatch = rustShadowMatch.get(),
            rustShadowDiff = rustShadowDiff.get(),
            rustFallback = rustFallback.get(),
            totalEncodeMicros = totalEncodeMicros.get(),
            totalComputeMicros = totalComputeMicros.get(),
            totalDecodeMicros = totalDecodeMicros.get()
        )

        fun reset() {
            totalCalls.set(0L)
            kotlinOnly.set(0L)
            rustOnAdopted.set(0L)
            rustShadowMatch.set(0L)
            rustShadowDiff.set(0L)
            rustFallback.set(0L)
            totalEncodeMicros.set(0L)
            totalComputeMicros.set(0L)
            totalDecodeMicros.set(0L)
        }
    }

    internal const val PATH_KOTLIN = "kotlin"
    internal const val PATH_RUST_ON = "rust_on"
    internal const val PATH_RUST_SHADOW_MATCH = "rust_shadow_match"
    internal const val PATH_RUST_SHADOW_DIFF = "rust_shadow_diff"
    internal const val PATH_RUST_FALLBACK = "rust_fallback"

    private val countersByOp: Map<AgentKernelOp, OpAtomicCounters> =
        AgentKernelOp.entries.associateWith { OpAtomicCounters() }

    @Volatile
    var lastTraceListener: ((KernelExecutionTrace) -> Unit)? = null

    /** Returns an immutable per-operator snapshot of real adoption and timing counters. */
    fun statsSnapshot(): Map<AgentKernelOp, KernelOperatorStats> {
        val out = LinkedHashMap<AgentKernelOp, KernelOperatorStats>(AgentKernelOp.entries.size)
        for (op in AgentKernelOp.entries) {
            out[op] = countersByOp.getValue(op).snapshot(op)
        }
        return out
    }

    /** Resets all per-operator atomic adoption and latency counters to zero. */
    fun resetStats() {
        for (bucket in countersByOp.values) {
            bucket.reset()
        }
    }

    /** Op 1: GUI candidate ranking and strict cross-language verification. */
    fun resolveGuiCandidates(
        generation: Long,
        target: ScreenTarget,
        nodes: List<A11yNode>,
        runtime: AgentKernelRuntime = AgentKernelRuntime.shared,
        taskValid: Boolean = true,
        maxCandidates: Int = AgentScreenTargetResolver.MAX_CANDIDATES
    ): List<ScreenCandidate> = AgentKernelGuiOperators.resolveGuiCandidates(
        generation = generation,
        target = target,
        nodes = nodes,
        runtime = runtime,
        taskValid = taskValid,
        maxCandidates = maxCandidates
    )

    /** Op 2: Page diff with real ON-mode adoption and strict session/index validation. */
    fun diffPages(
        before: ScreenPageSnapshot,
        after: ScreenPageSnapshot,
        preserveTimeAndNumbers: Boolean = false,
        runtime: AgentKernelRuntime = AgentKernelRuntime.shared
    ): ScreenPageDiffResult = AgentKernelGuiOperators.diffPages(
        before = before,
        after = after,
        preserveTimeAndNumbers = preserveTimeAndNumbers,
        runtime = runtime
    )

    /** Op 7: Post-action verification with real ON-mode adoption and sensitivity checks. */
    fun verifyAction(
        before: ScreenPageSnapshot,
        after: ScreenPageSnapshot,
        condition: ScreenActionCondition,
        preserveTimeAndNumbers: Boolean = false,
        runtime: AgentKernelRuntime = AgentKernelRuntime.shared
    ): ActionVerification = AgentKernelGuiOperators.verifyAction(
        before = before,
        after = after,
        condition = condition,
        preserveTimeAndNumbers = preserveTimeAndNumbers,
        runtime = runtime
    )

    /** Op 3: Context planning with strict UTF-8 boundary and protected-segment validation. */
    fun planContext(
        request: AgentKernelBinaryCodec.ContextPlanRequest,
        runtime: AgentKernelRuntime = AgentKernelRuntime.shared
    ): AgentKernelBinaryCodec.ContextPlanResponse? =
        AgentKernelContextOperators.planContext(request, runtime)

    /** Op 4: Task route suggestion with real ON-mode adoption behind a fast safety guard. */
    fun routeTask(
        input: AgentRouteInput,
        runtime: AgentKernelRuntime = AgentKernelRuntime.shared
    ): RouteDecision = AgentKernelRouterOperators.routeTask(input, runtime)

    /** Op 5: Incremental strict protocol scanner (fast-reject pre-scan). */
    fun scanProtocol(
        rawText: String,
        ended: Boolean,
        runtime: AgentKernelRuntime = AgentKernelRuntime.shared
    ): AgentKernelBinaryCodec.ProtocolScanResponse? =
        AgentKernelProtocolRetrievalOperators.scanProtocol(rawText, ended, runtime)

    /** Op 6: Authorized retrieval candidate ranking with real ON-mode adoption and security checks. */
    fun rankRetrieval(
        scopeToken: String,
        query: String,
        topK: Int,
        revokedIds: List<String>,
        candidates: List<AgentKernelBinaryCodec.RetrievalCandidateInput>,
        queryVector: FloatArray? = null,
        runtime: AgentKernelRuntime = AgentKernelRuntime.shared
    ): AgentKernelBinaryCodec.RetrievalRankResponse? =
        AgentKernelProtocolRetrievalOperators.rankRetrieval(
            scopeToken = scopeToken,
            query = query,
            topK = topK,
            revokedIds = revokedIds,
            candidates = candidates,
            queryVector = queryVector,
            runtime = runtime
        )

    /** Op 8: Pure state transition replay shadow validator. */
    fun replayTransition(
        currentStateCode: Int,
        eventCode: Int,
        pauseReasonCode: Int,
        actualNextStateCode: Int?,
        runtime: AgentKernelRuntime = AgentKernelRuntime.shared
    ): AgentKernelBinaryCodec.StateReplayResponse? =
        AgentKernelProtocolRetrievalOperators.replayTransition(
            currentStateCode = currentStateCode,
            eventCode = eventCode,
            pauseReasonCode = pauseReasonCode,
            actualNextStateCode = actualNextStateCode,
            runtime = runtime
        )

    /** Returns a chronological snapshot of zero-PII kernel telemetry records. */
    fun telemetrySnapshot(
        runtime: AgentKernelRuntime = AgentKernelRuntime.shared
    ): List<AgentKernelTelemetryRecord> = runtime.telemetry.snapshot()

    internal fun emit(trace: KernelExecutionTrace) {
        countersByOp.getValue(trace.op).record(trace)
        lastTraceListener?.invoke(trace)
    }

    internal fun jniMicrosOf(
        ok: AgentKernelRuntime.KernelCallResult.Ok,
        payloadEncodeMicros: Long
    ): Long = (ok.encodeMicros - payloadEncodeMicros).coerceAtLeast(0L) +
        ok.computeMicros + ok.decodeMicros

    internal fun recordTelemetry(
        runtime: AgentKernelRuntime,
        op: AgentKernelOp,
        mode: AgentKernelMode,
        wireVersion: AgentKernelWireVersion?,
        transportMode: AgentKernelTransportMode?,
        inputSize: Int,
        adopted: Boolean,
        computeMicros: Long,
        jniMicros: Long,
        totalMicros: Long,
        fallbackReason: String?,
        parityMatch: Boolean?
    ) {
        runtime.telemetry.record(
            AgentKernelTelemetryRecord(
                op = op,
                mode = mode,
                wireVersion = wireVersion,
                transportMode = transportMode,
                inputSize = inputSize,
                adopted = adopted,
                computeMicros = computeMicros,
                jniMicros = jniMicros,
                totalMicros = totalMicros,
                fallbackReason = fallbackReason,
                parityMatch = parityMatch,
                timestampMillis = System.currentTimeMillis()
            )
        )
    }
}
