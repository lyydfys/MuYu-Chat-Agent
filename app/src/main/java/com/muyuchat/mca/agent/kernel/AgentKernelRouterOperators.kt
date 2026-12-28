package com.muyuchat.mca.agent.kernel

import com.muyuchat.mca.agent.kernel.AgentKernelOperators.KernelExecutionTrace
import com.muyuchat.mca.agent.kernel.AgentKernelOperators.PATH_KOTLIN
import com.muyuchat.mca.agent.kernel.AgentKernelOperators.PATH_RUST_FALLBACK
import com.muyuchat.mca.agent.kernel.AgentKernelOperators.PATH_RUST_ON
import com.muyuchat.mca.agent.kernel.AgentKernelOperators.PATH_RUST_SHADOW_DIFF
import com.muyuchat.mca.agent.kernel.AgentKernelOperators.PATH_RUST_SHADOW_MATCH
import com.muyuchat.mca.agent.kernel.AgentKernelOperators.emit
import com.muyuchat.mca.agent.routing.AgentRouteInput
import com.muyuchat.mca.agent.routing.AgentTaskRouter
import com.muyuchat.mca.agent.routing.RouteDecision
import com.muyuchat.mca.agent.routing.RouteTier
import java.util.Locale

/**
 * Task router kernel operator (Op 4 `ROUTE_SUGGEST`).
 *
 * In `SHADOW` mode, compares every field strictly against Kotlin `AgentTaskRouter.route`.
 * In `ON` mode, calls Rust V2 directly behind a lightweight Kotlin safety guard and adopts the
 * validated `RouteDecision` without running full Kotlin routing unless the guard rejects or the
 * native call fails. Zero `String.contains` or `Regex` usage.
 */
internal object AgentKernelRouterOperators {

    private val COMPOUND_MARKERS = arrayOf(
        "然后",
        "并且",
        "闹钟",
        "提醒",
        " and ",
        " then "
    )

    fun routeTask(
        input: AgentRouteInput,
        runtime: AgentKernelRuntime
    ): RouteDecision {
        val mode = runtime.modeFor(AgentKernelOp.ROUTE_SUGGEST)
        if (mode == AgentKernelMode.OFF) {
            emit(KernelExecutionTrace(AgentKernelOp.ROUTE_SUGGEST, PATH_KOTLIN))
            return AgentTaskRouter.route(input)
        }
        val tCall0 = System.nanoTime()
        val payload = AgentKernelBinaryCodec.encodeRouteSuggestRequest(input)
        val encMicros = (System.nanoTime() - tCall0) / 1_000L
        if (payload == null) {
            emit(KernelExecutionTrace(AgentKernelOp.ROUTE_SUGGEST, PATH_RUST_FALLBACK, "encode_limit"))
            return AgentTaskRouter.route(input)
        }

        if (mode == AgentKernelMode.SHADOW) {
            val kotlinDecision = AgentTaskRouter.route(input)
            when (
                val resp = runtime.invokeBytes(
                    op = AgentKernelOp.ROUTE_SUGGEST,
                    payloadBytes = payload,
                    wireVersion = AgentKernelWireVersion.V2_BINARY,
                    transportMode = runtime.config.transportMode,
                    encodeMicrosOverride = encMicros,
                    recordTelemetry = false
                )
            ) {
                is AgentKernelRuntime.KernelCallResult.Ok -> {
                    val tDec0 = System.nanoTime()
                    val decoded = AgentKernelBinaryCodec.decodeRouteSuggestResponse(resp.payloadBytes)
                    val decMicros = resp.decodeMicros + (System.nanoTime() - tDec0) / 1_000L
                    if (decoded == null) {
                        emit(
                            KernelExecutionTrace(
                                op = AgentKernelOp.ROUTE_SUGGEST,
                                path = PATH_RUST_FALLBACK,
                                fallbackReason = "binary_decode_failed",
                                wireVersion = resp.wireVersion,
                                transportMode = resp.transportMode,
                                encodeMicros = resp.encodeMicros,
                                computeMicros = resp.computeMicros,
                                decodeMicros = decMicros
                            )
                        )
                        AgentKernelOperators.recordTelemetry(
                            runtime, AgentKernelOp.ROUTE_SUGGEST, mode, resp.wireVersion,
                            resp.transportMode, payload.size, false, resp.computeMicros,
                            AgentKernelOperators.jniMicrosOf(resp, encMicros),
                            (System.nanoTime() - tCall0) / 1_000L, "binary_decode_failed", null
                        )
                    } else {
                        val diff = compareRouteDecision(kotlinDecision, decoded)
                        emit(
                            KernelExecutionTrace(
                                op = AgentKernelOp.ROUTE_SUGGEST,
                                path = if (diff == null) PATH_RUST_SHADOW_MATCH else PATH_RUST_SHADOW_DIFF,
                                diffReason = diff,
                                wireVersion = resp.wireVersion,
                                transportMode = resp.transportMode,
                                encodeMicros = resp.encodeMicros,
                                computeMicros = resp.computeMicros,
                                decodeMicros = decMicros
                            )
                        )
                        AgentKernelOperators.recordTelemetry(
                            runtime, AgentKernelOp.ROUTE_SUGGEST, mode, resp.wireVersion,
                            resp.transportMode, payload.size, false, resp.computeMicros,
                            AgentKernelOperators.jniMicrosOf(resp, encMicros),
                            (System.nanoTime() - tCall0) / 1_000L, diff, diff == null
                        )
                    }
                }
                is AgentKernelRuntime.KernelCallResult.Fallback -> {
                    emit(KernelExecutionTrace(AgentKernelOp.ROUTE_SUGGEST, PATH_RUST_FALLBACK, resp.reason))
                    AgentKernelOperators.recordTelemetry(
                        runtime, AgentKernelOp.ROUTE_SUGGEST, mode, AgentKernelWireVersion.V2_BINARY,
                        runtime.config.transportMode, payload.size, false, 0L, 0L,
                        (System.nanoTime() - tCall0) / 1_000L, resp.reason, null
                    )
                }
            }
            return kotlinDecision
        }

        // ON mode: call Rust V2 directly; adopt decision if lightweight safety guard passes.
        when (
            val resp = runtime.invokeBytes(
                op = AgentKernelOp.ROUTE_SUGGEST,
                payloadBytes = payload,
                wireVersion = AgentKernelWireVersion.V2_BINARY,
                transportMode = runtime.config.transportMode,
                encodeMicrosOverride = encMicros,
                recordTelemetry = false
            )
        ) {
            is AgentKernelRuntime.KernelCallResult.Ok -> {
                val tDec0 = System.nanoTime()
                val decoded = AgentKernelBinaryCodec.decodeRouteSuggestResponse(resp.payloadBytes)
                val decMicros = resp.decodeMicros + (System.nanoTime() - tDec0) / 1_000L
                if (decoded != null && isSafeRouteResponse(input, decoded)) {
                    emit(
                        KernelExecutionTrace(
                            op = AgentKernelOp.ROUTE_SUGGEST,
                            path = PATH_RUST_ON,
                            wireVersion = resp.wireVersion,
                            transportMode = resp.transportMode,
                            encodeMicros = resp.encodeMicros,
                            computeMicros = resp.computeMicros,
                            decodeMicros = decMicros
                        )
                    )
                    AgentKernelOperators.recordTelemetry(
                        runtime, AgentKernelOp.ROUTE_SUGGEST, mode, resp.wireVersion,
                        resp.transportMode, payload.size, true, resp.computeMicros,
                        AgentKernelOperators.jniMicrosOf(resp, encMicros),
                        (System.nanoTime() - tCall0) / 1_000L, null, null
                    )
                    return buildRouteDecision(decoded)
                }
                val reason = if (decoded == null) "binary_decode_failed" else "route_safety_guard_rejected"
                emit(
                    KernelExecutionTrace(
                        op = AgentKernelOp.ROUTE_SUGGEST,
                        path = PATH_RUST_FALLBACK,
                        fallbackReason = reason,
                        wireVersion = resp.wireVersion,
                        transportMode = resp.transportMode,
                        encodeMicros = resp.encodeMicros,
                        computeMicros = resp.computeMicros,
                        decodeMicros = decMicros
                    )
                )
                AgentKernelOperators.recordTelemetry(
                    runtime, AgentKernelOp.ROUTE_SUGGEST, mode, resp.wireVersion,
                    resp.transportMode, payload.size, false, resp.computeMicros,
                    AgentKernelOperators.jniMicrosOf(resp, encMicros),
                    (System.nanoTime() - tCall0) / 1_000L, reason, null
                )
            }
            is AgentKernelRuntime.KernelCallResult.Fallback -> {
                emit(KernelExecutionTrace(AgentKernelOp.ROUTE_SUGGEST, PATH_RUST_FALLBACK, resp.reason))
                AgentKernelOperators.recordTelemetry(
                    runtime, AgentKernelOp.ROUTE_SUGGEST, mode, AgentKernelWireVersion.V2_BINARY,
                    runtime.config.transportMode, payload.size, false, 0L, 0L,
                    (System.nanoTime() - tCall0) / 1_000L, resp.reason, null
                )
            }
        }
        return AgentTaskRouter.route(input)
    }

    private fun isSafeRouteResponse(
        input: AgentRouteInput,
        decoded: AgentKernelBinaryCodec.RouteSuggestResponse
    ): Boolean {
        if (input.isActiveInterjection || input.hasPendingQuestion || input.goal.isBlank()) {
            return false
        }
        if (decoded.reason.isBlank()) return false
        for (tool in decoded.suggestedToolKeys) {
            if (tool !in input.availableToolKeys) return false
        }
        if (decoded.tier == RouteTier.L0_DETERMINISTIC) {
            if (input.hasAttachments ||
                !input.selectedTemplateId.isNullOrBlank() ||
                !input.explicitSurface.isNullOrBlank()
            ) {
                return false
            }
            if (hasCompoundMarker(input.goal)) return false
        }
        return true
    }

    private fun hasCompoundMarker(rawGoal: String): Boolean {
        val trimmed = rawGoal.trim()
        val body = trimmed.trimEnd { ch ->
            ch == '?' || ch == '\uFF1F' || ch == '.' || ch == '\u3002' ||
                ch == '!' || ch == '\uFF01' || ch == ',' || ch == '\uFF0C' ||
                ch == ';' || ch == '\uFF1B' || ch.isWhitespace()
        }
        for (ch in body) {
            if (ch == ',' || ch == '\uFF0C' || ch == ';' || ch == '\uFF1B' ||
                ch == '?' || ch == '\uFF1F' || ch == '!' || ch == '\uFF01' ||
                ch == '\u3002' || ch == '\n'
            ) {
                return true
            }
        }
        val paddedLower = " ${trimmed.lowercase(Locale.ROOT)} "
        for (marker in COMPOUND_MARKERS) {
            if (paddedLower.indexOf(marker) >= 0) return true
        }
        return false
    }

    private fun buildRouteDecision(
        resp: AgentKernelBinaryCodec.RouteSuggestResponse
    ): RouteDecision = RouteDecision(
        tier = resp.tier,
        reason = resp.reason,
        expectedOutcome = expectedOutcomeFor(resp),
        fallbackAllowed = resp.fallbackAllowed,
        exclusions = resp.exclusions,
        suggestedToolKeys = resp.suggestedToolKeys,
        needsDisambiguation = resp.needsDisambiguation,
        clockMatched = resp.clockMatched
    )

    private fun expectedOutcomeFor(
        resp: AgentKernelBinaryCodec.RouteSuggestResponse
    ): String = when (resp.reason) {
        "active_interjection_must_not_start_new_shortcut" -> "interjection_handled_in_existing_run"
        "pending_question_must_receive_reply" -> "pending_question_answered"
        "empty_goal_needs_input" -> "clarified_user_goal"
        "continuation_or_negation_never_starts_shortcut" -> "clarified_target_or_active_run_control"
        "unambiguous_local_clock_query" -> "local_clock_or_date_answer"
        "single_tool_device_status" -> "device_status_snapshot"
        "single_tool_device_info" -> "device_info_snapshot"
        "single_tool_app_launch" -> "target_app_foreground_or_disambiguate_if_multiple"
        "single_tool_authorized_file_read" -> "authorized_file_content"
        "bounded_gui_observable_goal" -> "observable_page_condition_satisfied"
        else -> when (resp.tier) {
            RouteTier.L0_DETERMINISTIC -> "local_clock_or_date_answer"
            RouteTier.L1_SINGLE_TOOL -> "single_tool_result"
            RouteTier.L2_BOUNDED_GUI -> "observable_page_condition_satisfied"
            RouteTier.L3_GENERAL_PLAN -> if (resp.needsDisambiguation) {
                "user_clarification_or_verified_plan"
            } else {
                "itemized_verified_completion"
            }
        }
    }

    private fun compareRouteDecision(
        kotlin: RouteDecision,
        rust: AgentKernelBinaryCodec.RouteSuggestResponse
    ): String? = when {
        kotlin.tier != rust.tier -> "diff:route_tier:${kotlin.tier}!=${rust.tier}"
        kotlin.fallbackAllowed != rust.fallbackAllowed -> "diff:route_fallback"
        kotlin.needsDisambiguation != rust.needsDisambiguation -> "diff:route_disambig"
        kotlin.clockMatched != rust.clockMatched -> "diff:route_clock"
        kotlin.reason != rust.reason -> "diff:route_reason"
        kotlin.suggestedToolKeys != rust.suggestedToolKeys -> "diff:route_tools"
        kotlin.exclusions != rust.exclusions -> "diff:route_exclusions"
        else -> null
    }
}
