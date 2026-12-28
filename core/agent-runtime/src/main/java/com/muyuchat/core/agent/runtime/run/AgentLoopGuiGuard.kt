package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentError
import com.muyuchat.core.agent.contract.AgentErrorCategory
import com.muyuchat.core.agent.contract.AgentErrorCodes
import com.muyuchat.core.agent.contract.AgentRetryability
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentToolResult
import com.muyuchat.core.agent.contract.AgentToolResultStatus
import com.muyuchat.core.agent.runtime.AgentJsonParseResult
import com.muyuchat.core.agent.runtime.AgentJsonValue
import com.muyuchat.core.agent.runtime.StrictJsonCodec
import com.muyuchat.core.agent.runtime.protocol.AgentJsonValues

/** Structured GUI action outcome recognized from flat or enveloped `data.guiOutcome`. */
enum class GuiOutcomeKind {
    SATISFIED,
    UNSATISFIED,
    NO_PROGRESS,
    TARGET_AMBIGUOUS,
    STALE_SCREEN,
    LOOP_DETECTED,
    UNKNOWN_SIDE_EFFECT,
    REPLAN_REQUIRED,
    TAKEOVER_REQUIRED
}

/** Strict-JSON parse result for optional `guiOutcome` and `pageSignature` fields. */
data class ParsedGuiOutcome(
    val outcome: GuiOutcomeKind,
    val pageSignature: String?
)

/** Blocking decision returned before dispatching a tool call. */
sealed interface GuiDispatchBlock {
    val errorCode: String
    val safeMessage: String

    data object RepeatBlocked : GuiDispatchBlock {
        override val errorCode: String = GUI_REPEAT_BLOCKED_ERROR_CODE
        override val safeMessage: String =
            "Repeated GUI action blocked on the same screen state after no progress or loop detection."
    }

    data object StaleScreen : GuiDispatchBlock {
        override val errorCode: String = GUI_STALE_SCREEN_BLOCKED_ERROR_CODE
        override val safeMessage: String =
            "Screen state is stale; observe the screen again before performing mutating GUI actions."
    }
}

/** Post-execution control directive derived from a tool result's `guiOutcome`. */
enum class GuiControlDirective {
    NONE,
    UNSATISFIED_RETRY_REQUIRED,
    REPLAN_REQUIRED,
    NEEDS_USER_DISAMBIGUATION,
    NEEDS_REVIEW,
    PAUSE_TAKEOVER
}

/**
 * Per-run engine guard enforcing active control for all 9 [GuiOutcomeKind] values:
 * - `SATISFIED`: clears repeat blocks and stale-screen state, returning `NONE`;
 * - `UNSATISFIED`: tracks consecutive failures per `(toolKey, pageSignature)` and escalates
 *   `1 -> UNSATISFIED_RETRY_REQUIRED`, `2 -> REPLAN_REQUIRED` (blocks repeat), `3+ -> PAUSE_TAKEOVER`;
 * - `TARGET_AMBIGUOUS`: returns `NEEDS_USER_DISAMBIGUATION` (never blind-clicks);
 * - `REPLAN_REQUIRED`: clears stale repeat assumptions from prior pages and returns `REPLAN_REQUIRED`;
 * - `NO_PROGRESS` / `LOOP_DETECTED`: blocks exact repeat on same page and returns `REPLAN_REQUIRED`;
 * - `STALE_SCREEN`: requires fresh observe and returns `REPLAN_REQUIRED`;
 * - `UNKNOWN_SIDE_EFFECT`: returns `NEEDS_REVIEW` (never auto-retries);
 * - `TAKEOVER_REQUIRED`: returns `PAUSE_TAKEOVER`.
 *
 * Uses [StrictJsonCodec] exclusively (no regex or substring sniffing) and accepts both enveloped
 * (`data.guiOutcome`) and flat (`guiOutcome`) tool result payloads.
 */
class AgentLoopGuiGuard(
    private val codec: StrictJsonCodec
) {
    private val lock = Any()
    private val states = LinkedHashMap<String, RunGuiState>()

    fun currentPageSignature(runId: String): String? = synchronized(lock) {
        states[runId]?.lastPageSignature
    }

    fun consecutiveUnsatisfiedCount(
        runId: String,
        toolKey: String,
        pageSignature: String? = currentPageSignature(runId)
    ): Int = synchronized(lock) {
        states[runId]?.unsatisfiedCounts?.get(UnsatisfiedKey(toolKey, pageSignature)) ?: 0
    }

    fun checkBeforeDispatch(
        runId: String,
        toolKey: String,
        normalizedArgumentsJson: String
    ): GuiDispatchBlock? {
        val canonicalArgs = canonicalArguments(normalizedArgumentsJson)
        val mutating = isMutatingScreenCall(toolKey, normalizedArgumentsJson)
        synchronized(lock) {
            val state = states[runId] ?: return null
            if (state.requiresFreshObserve && mutating) {
                return GuiDispatchBlock.StaleScreen
            }
            val key = BlockedRepeat(
                toolKey = toolKey,
                canonicalArgs = canonicalArgs,
                pageSignature = state.lastPageSignature
            )
            if (key in state.blockedRepeats) {
                return GuiDispatchBlock.RepeatBlocked
            }
            return null
        }
    }

    fun recordOutcome(
        runId: String,
        toolKey: String,
        normalizedArgumentsJson: String,
        result: AgentToolResult
    ): GuiControlDirective {
        val parsed = parseGuiOutcome(result.dataJson, codec)
        val canonicalArgs = canonicalArguments(normalizedArgumentsJson)
        val freshObserve = isFreshObserveCall(toolKey, normalizedArgumentsJson)
        synchronized(lock) {
            val state = stateLocked(runId)
            val effectiveSignature = parsed?.pageSignature ?: state.lastPageSignature
            if (parsed?.pageSignature != null) {
                state.lastPageSignature = parsed.pageSignature
            }
            when (parsed?.outcome) {
                GuiOutcomeKind.UNKNOWN_SIDE_EFFECT -> return GuiControlDirective.NEEDS_REVIEW
                GuiOutcomeKind.TAKEOVER_REQUIRED -> return GuiControlDirective.PAUSE_TAKEOVER
                GuiOutcomeKind.TARGET_AMBIGUOUS -> return GuiControlDirective.NEEDS_USER_DISAMBIGUATION
                GuiOutcomeKind.UNSATISFIED -> {
                    val unsatisfiedKey = UnsatisfiedKey(toolKey, effectiveSignature)
                    val count = (state.unsatisfiedCounts[unsatisfiedKey] ?: 0) + 1
                    state.unsatisfiedCounts[unsatisfiedKey] = count
                    return when {
                        count >= UNSATISFIED_TAKEOVER_THRESHOLD -> GuiControlDirective.PAUSE_TAKEOVER
                        count >= UNSATISFIED_REPLAN_THRESHOLD -> {
                            state.blockedRepeats.add(
                                BlockedRepeat(
                                    toolKey = toolKey,
                                    canonicalArgs = canonicalArgs,
                                    pageSignature = effectiveSignature
                                )
                            )
                            GuiControlDirective.REPLAN_REQUIRED
                        }
                        else -> GuiControlDirective.UNSATISFIED_RETRY_REQUIRED
                    }
                }
                GuiOutcomeKind.REPLAN_REQUIRED -> {
                    if (effectiveSignature != null) {
                        state.blockedRepeats.removeAll {
                            it.toolKey == toolKey &&
                                it.canonicalArgs == canonicalArgs &&
                                it.pageSignature != effectiveSignature
                        }
                    }
                    return GuiControlDirective.REPLAN_REQUIRED
                }
                GuiOutcomeKind.NO_PROGRESS,
                GuiOutcomeKind.LOOP_DETECTED -> {
                    state.blockedRepeats.add(
                        BlockedRepeat(
                            toolKey = toolKey,
                            canonicalArgs = canonicalArgs,
                            pageSignature = effectiveSignature
                        )
                    )
                    return GuiControlDirective.REPLAN_REQUIRED
                }
                GuiOutcomeKind.STALE_SCREEN -> {
                    state.requiresFreshObserve = true
                    return GuiControlDirective.REPLAN_REQUIRED
                }
                GuiOutcomeKind.SATISFIED -> {
                    state.blockedRepeats.removeAll {
                        it.toolKey == toolKey && it.canonicalArgs == canonicalArgs
                    }
                    state.unsatisfiedCounts.remove(UnsatisfiedKey(toolKey, effectiveSignature))
                    state.requiresFreshObserve = false
                    return GuiControlDirective.NONE
                }
                null -> {
                    if (freshObserve && result.status == AgentToolResultStatus.SUCCEEDED) {
                        state.requiresFreshObserve = false
                    }
                    return GuiControlDirective.NONE
                }
            }
        }
    }

    fun clear(runId: String) {
        synchronized(lock) {
            states.remove(runId)
        }
    }

    internal fun canonicalArguments(argumentsJson: String): String {
        val parsed = codec.parse(argumentsJson)
        return if (parsed is AgentJsonParseResult.Parsed) {
            codec.write(AgentJsonValues.canonical(parsed.value))
        } else {
            argumentsJson.trim()
        }
    }

    private fun stateLocked(runId: String): RunGuiState {
        val existing = states[runId]
        if (existing != null) return existing
        while (states.size >= MAX_TRACKED_RUNS) {
            val iterator = states.entries.iterator()
            if (iterator.hasNext()) {
                iterator.next()
                iterator.remove()
            } else {
                break
            }
        }
        return RunGuiState().also { states[runId] = it }
    }

    private fun isMutatingScreenCall(toolKey: String, argumentsJson: String): Boolean {
        val normalizedKey = toolKey.lowercase()
        if (isNonGuiNamespace(normalizedKey)) return false
        val action = extractAction(argumentsJson)
        if (action != null && action in MUTATING_ACTIONS) return true
        return toolKeyTokens(normalizedKey).any { it in MUTATING_ACTIONS }
    }

    private fun isFreshObserveCall(toolKey: String, argumentsJson: String): Boolean {
        val normalizedKey = toolKey.lowercase()
        if (isNonGuiNamespace(normalizedKey)) return false
        val action = extractAction(argumentsJson)
        if (action != null && action in OBSERVE_ACTIONS) return true
        return toolKeyTokens(normalizedKey).any { it in OBSERVE_ACTIONS }
    }

    private fun extractAction(argumentsJson: String): String? {
        val parsed = codec.parse(argumentsJson) as? AgentJsonParseResult.Parsed ?: return null
        val root = parsed.value as? AgentJsonValue.Obj ?: return null
        val value = root.fields.firstOrNull { it.first == "action" }?.second as? AgentJsonValue.Str
        return value?.value?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
    }

    private fun isNonGuiNamespace(normalizedKey: String): Boolean =
        normalizedKey.startsWith("workspace.") || normalizedKey.startsWith("artifact.")

    private fun toolKeyTokens(normalizedKey: String): List<String> =
        normalizedKey.split('.', '_', '-', ':').filter { it.isNotEmpty() }

    private data class BlockedRepeat(
        val toolKey: String,
        val canonicalArgs: String,
        val pageSignature: String?
    )

    private data class UnsatisfiedKey(
        val toolKey: String,
        val pageSignature: String?
    )

    private class RunGuiState {
        var lastPageSignature: String? = null
        var requiresFreshObserve: Boolean = false
        val blockedRepeats: MutableSet<BlockedRepeat> = HashSet()
        val unsatisfiedCounts: MutableMap<UnsatisfiedKey, Int> = HashMap()
    }

    companion object {
        private const val MAX_TRACKED_RUNS: Int = 256
        const val UNSATISFIED_REPLAN_THRESHOLD: Int = 2
        const val UNSATISFIED_TAKEOVER_THRESHOLD: Int = 3
        private val MUTATING_ACTIONS = setOf(
            "tap", "click", "input", "type", "text", "scroll", "swipe", "key", "press", "drag"
        )
        private val OBSERVE_ACTIONS = setOf(
            "read", "see", "screenshot", "observe", "dump", "snapshot", "capture", "inspect"
        )
    }
}

/** Observation error code emitted when an interjection arrives between prepare and execute. */
const val INTERJECTED_BEFORE_DISPATCH_ERROR_CODE: String = "INTERJECTED_BEFORE_DISPATCH"

/** Observation error code emitted when a repeated blocked GUI action is refused before dispatch. */
const val GUI_REPEAT_BLOCKED_ERROR_CODE: String = "GUI_REPEAT_BLOCKED"

/** Observation error code emitted when a mutating GUI action runs while the screen is stale. */
const val GUI_STALE_SCREEN_BLOCKED_ERROR_CODE: String = "GUI_STALE_SCREEN_BLOCKED"

/** Observation error code emitted when a duplicate side-effecting action is blocked in the same run. */
const val GUI_DUPLICATE_SIDE_EFFECT_BLOCKED_ERROR_CODE: String = "GUI_DUPLICATE_SIDE_EFFECT_BLOCKED"

/** Audit event type emitted for non-terminal GUI control directives (retry/replan guidance). */
const val GUI_CONTROL_DIRECTIVE_EVENT_TYPE: String = "gui.control_directive"

/** Parses `guiOutcome` and optional `pageSignature` from either `data.*` or flat `dataJson`. */
fun parseGuiOutcome(dataJson: String?, codec: StrictJsonCodec): ParsedGuiOutcome? {
    val envelope = parseToolDataEnvelope(dataJson, codec) ?: return null
    val outcome = envelope.guiOutcome ?: return null
    return ParsedGuiOutcome(outcome = outcome, pageSignature = envelope.pageSignature)
}

internal fun takeoverRequiredError(run: AgentRun, result: AgentToolResult): AgentError = AgentError(
    code = AgentErrorCodes.TOOL_FAILED,
    category = AgentErrorCategory.TOOL,
    retryability = AgentRetryability.AFTER_USER_ACTION,
    safeMessage = result.summary.take(400).ifBlank {
        "需要用户接管当前屏幕操作后继续。"
    },
    correlationId = run.runId,
    causeRef = GuiOutcomeKind.TAKEOVER_REQUIRED.name,
    possibleSideEffects = result.possibleSideEffects
)

internal fun targetAmbiguousError(run: AgentRun, result: AgentToolResult): AgentError = AgentError(
    code = AgentErrorCodes.TOOL_FAILED,
    category = AgentErrorCategory.TOOL,
    retryability = AgentRetryability.AFTER_USER_ACTION,
    safeMessage = result.summary.take(400).ifBlank {
        "目标控件存在多个候选，请用户明确选择后再继续，不会盲目点击。"
    },
    correlationId = run.runId,
    causeRef = GuiOutcomeKind.TARGET_AMBIGUOUS.name,
    possibleSideEffects = result.possibleSideEffects
)
