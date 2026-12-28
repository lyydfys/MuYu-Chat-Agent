package com.muyuchat.mca.composition

import android.content.Context
import android.util.Log
import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.core.agent.runtime.context.AgentContextPlanAdvice
import com.muyuchat.core.agent.runtime.context.AgentContextPlanInput
import com.muyuchat.core.agent.runtime.context.AgentContextSegmentAdvice
import com.muyuchat.core.agent.runtime.protocol.ProtocolPreScanAction
import com.muyuchat.core.agent.runtime.protocol.ProtocolPreScanDecision
import com.muyuchat.core.dsh.a11y.policy.A11yNode
import com.muyuchat.mca.agent.kernel.AgentKernelBinaryCodec
import com.muyuchat.mca.agent.kernel.AgentKernelConfig
import com.muyuchat.mca.agent.kernel.AgentKernelDiagnosticsStore
import com.muyuchat.mca.agent.kernel.AgentKernelMode
import com.muyuchat.mca.agent.kernel.AgentKernelOp
import com.muyuchat.mca.agent.kernel.AgentKernelOperators
import com.muyuchat.mca.agent.kernel.AgentKernelRuntime
import com.muyuchat.mca.agent.kernel.AgentKernelTelemetryRecord
import com.muyuchat.mca.agent.tools.ActionVerification
import com.muyuchat.mca.agent.tools.ScreenActionCondition
import com.muyuchat.mca.agent.tools.ScreenCandidate
import com.muyuchat.mca.agent.tools.ScreenPageDiffResult
import com.muyuchat.mca.agent.tools.ScreenPageSnapshot
import com.muyuchat.mca.agent.tools.ScreenTarget

/**
 * Host-side wiring for all optional Rust Agent Kernel V2 operators.
 *
 * Every operator stays `OFF` by default (`AgentKernelConfig.ALL_OFF`). In `SHADOW` mode Rust is
 * invoked strictly for comparison and Kotlin remains authoritative; in `ON` mode validated Rust
 * results are returned directly to the caller without wasted full Kotlin passes.
 */
internal object AgentKernelHostWiring {

    @Volatile
    private var diagnosticsStore: AgentKernelDiagnosticsStore? = null

    /**
     * Loads developer-diagnostic per-operator overrides (`OFF` / `SHADOW` / `ON`, default `ALL_OFF`)
     * into [AgentKernelRuntime.shared]. Never retains an Activity or View context.
     */
    fun initializeDiagnostics(context: Context): AgentKernelDiagnosticsStore {
        diagnosticsStore?.let { return it }
        return synchronized(this) {
            diagnosticsStore ?: AgentKernelDiagnosticsStore.fromContext(context) { cfg ->
                AgentKernelRuntime.shared.config = cfg
            }.also { store ->
                store.applyTo(AgentKernelRuntime.shared)
                if (AgentKernelOperators.lastTraceListener == null) {
                    AgentKernelOperators.lastTraceListener = { trace ->
                        val mode = AgentKernelRuntime.shared.modeFor(trace.op)
                        if (mode != AgentKernelMode.OFF) {
                            Log.i(
                                "MCA-KERNEL",
                                "op=${trace.op.name} mode=${mode.name} path=${trace.path} " +
                                    "encUs=${trace.encodeMicros} cmpUs=${trace.computeMicros} decUs=${trace.decodeMicros} " +
                                    "fb=${trace.fallbackReason.orEmpty()} diff=${trace.diffReason.orEmpty()}"
                            )
                        }
                    }
                }
                diagnosticsStore = store
            }
        }
    }

    /** Current diagnostic store, or null if [initializeDiagnostics] has not run yet. */
    fun diagnosticsStoreOrNull(): AgentKernelDiagnosticsStore? = diagnosticsStore

    /** Zero-PII bounded telemetry snapshot of actual native kernel calls. */
    fun telemetrySnapshot(): List<AgentKernelTelemetryRecord> =
        AgentKernelOperators.telemetrySnapshot(AgentKernelRuntime.shared)

    /** Effective config currently loaded into [AgentKernelRuntime.shared]. */
    fun currentConfig(): AgentKernelConfig = AgentKernelRuntime.shared.config

    fun guiCandidates(
        generation: Long,
        target: ScreenTarget,
        nodes: List<A11yNode>
    ): List<ScreenCandidate> = AgentKernelOperators.resolveGuiCandidates(
        generation = generation,
        target = target,
        nodes = nodes
    )

    fun diffPages(
        before: ScreenPageSnapshot,
        after: ScreenPageSnapshot,
        preserveTimeAndNumbers: Boolean
    ): ScreenPageDiffResult = AgentKernelOperators.diffPages(
        before = before,
        after = after,
        preserveTimeAndNumbers = preserveTimeAndNumbers
    )

    fun verifyAction(
        before: ScreenPageSnapshot,
        after: ScreenPageSnapshot,
        condition: ScreenActionCondition,
        preserveTimeAndNumbers: Boolean
    ): ActionVerification = AgentKernelOperators.verifyAction(
        before = before,
        after = after,
        condition = condition,
        preserveTimeAndNumbers = preserveTimeAndNumbers
    )

    /**
     * Full-body context-planning seam passed into `AgentContextAssembler.contextPlanner`.
     * Sends real `systemPrompt`, `userGoal`, and per-segment metadata/text (never empty strings).
     * Returns non-null advice ONLY when `CONTEXT_PLAN` is in `ON` mode and validation succeeds.
     */
    fun planContextAdvice(input: AgentContextPlanInput): AgentContextPlanAdvice? {
        val mode = AgentKernelRuntime.shared.modeFor(AgentKernelOp.CONTEXT_PLAN)
        if (mode == AgentKernelMode.OFF) return null
        val response = AgentKernelOperators.planContext(
            AgentKernelBinaryCodec.ContextPlanRequest(
                systemPrompt = input.systemPrompt,
                userGoal = input.userGoal,
                modelId = input.modelId,
                tokenizerId = input.tokenizerId,
                scope = input.scope,
                generation = input.generation,
                contextWindowTokens = input.contextWindowTokens?.toLong(),
                reservedOutputTokens = input.reservedOutputTokens.toLong(),
                toolResultToModelBytes = input.toolResultToModelBytes.toLong(),
                segments = input.segments.map { seg ->
                    AgentKernelBinaryCodec.ContextSegmentInput(
                        id = seg.id,
                        role = seg.role,
                        text = seg.text,
                        invocationId = seg.invocationId,
                        callHash = seg.callHash,
                        questionId = seg.questionId,
                        errorCode = seg.errorCode,
                        explicitProtected = seg.explicitProtected,
                        maxBytes = seg.maxBytes
                    )
                },
                previousSystemPrompt = input.previousSystemPrompt,
                previousModelId = input.previousModelId,
                previousTokenizerId = input.previousTokenizerId,
                previousScope = input.previousScope,
                previousGeneration = input.previousGeneration,
                previousSegments = input.previousSegments?.map { seg ->
                    AgentKernelBinaryCodec.PreviousSegmentInput(
                        role = seg.role,
                        text = seg.text
                    )
                }
            )
        ) ?: return null
        if (mode != AgentKernelMode.ON) return null
        return AgentContextPlanAdvice(
            status = response.status,
            paired = response.paired,
            overflow = response.overflow,
            estimatedTokens = response.estimatedTokens,
            truncatedCount = response.truncatedCount,
            segments = response.segments.map { seg ->
                AgentContextSegmentAdvice(
                    index = seg.index,
                    safeTruncateBytes = seg.safeTruncateBytes,
                    truncated = seg.truncated,
                    isProtected = seg.isProtected,
                    estimatedTokens = seg.estimatedTokens
                )
            },
            authoritative = true,
            prefixInvalidated = response.prefixInvalidated,
            prefixInvalidationReason = response.prefixInvalidationReason,
            sharedPrefixSegments = response.sharedPrefixSegments,
            sharedPrefixBytes = response.sharedPrefixBytes
        )
    }

    /**
     * Protocol pre-scanner seam passed into `PromptedV1Decoder.protocolPreScanner`.
     * Can only fast-reject recognized hard syntax/limit failures in `ON` mode; never accepts.
     */
    fun preScanProtocol(rawText: String, ended: Boolean): ProtocolPreScanDecision {
        val mode = AgentKernelRuntime.shared.modeFor(AgentKernelOp.PROTOCOL_SCAN)
        if (mode == AgentKernelMode.OFF) return ProtocolPreScanDecision(ProtocolPreScanAction.PROCEED)
        val scanned = AgentKernelOperators.scanProtocol(rawText = rawText, ended = ended)
            ?: return ProtocolPreScanDecision(ProtocolPreScanAction.PROCEED)
        if (mode != AgentKernelMode.ON) return ProtocolPreScanDecision(ProtocolPreScanAction.PROCEED)
        return when (scanned.status) {
            "incomplete" -> ProtocolPreScanDecision(ProtocolPreScanAction.WAIT_INCOMPLETE, scanned.errorCode)
            "invalid" -> ProtocolPreScanDecision(ProtocolPreScanAction.REJECT_INVALID, scanned.errorCode)
            else -> ProtocolPreScanDecision(ProtocolPreScanAction.PROCEED)
        }
    }

    fun replayTransitionIfChanged(prevState: AgentRunState?, nextState: AgentRunState) {
        if (prevState == null || prevState == nextState) return
        val eventCode = when (nextState) {
            AgentRunState.RUNNING -> 0
            AgentRunState.WAITING_RESOURCE -> 1
            AgentRunState.WAITING_APPROVAL -> 4
            AgentRunState.WAITING_USER -> 7
            else -> null
        } ?: return
        AgentKernelOperators.replayTransition(
            currentStateCode = prevState.ordinal,
            eventCode = eventCode,
            pauseReasonCode = 0,
            actualNextStateCode = nextState.ordinal
        )
    }
}
