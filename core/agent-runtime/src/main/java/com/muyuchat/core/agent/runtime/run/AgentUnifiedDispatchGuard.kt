package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentError
import com.muyuchat.core.agent.contract.AgentErrorCategory
import com.muyuchat.core.agent.contract.AgentErrorCodes
import com.muyuchat.core.agent.contract.AgentRetryability
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.core.agent.contract.AgentToolResult
import com.muyuchat.core.agent.contract.AgentToolResultStatus
import com.muyuchat.core.agent.runtime.AgentJsonValue
import com.muyuchat.core.agent.runtime.StrictJsonCodec
import com.muyuchat.core.agent.runtime.protocol.AgentJsonValues
import com.muyuchat.core.agent.runtime.protocol.StrictAgentJsonCodec
import kotlinx.coroutines.CancellationException

/** Parameters checked uniformly before dispatching any tool call across L1, L2, and L3 paths. */
data class UnifiedPreDispatchRequest(
    val runId: String,
    val taskId: String,
    val expectedRevision: Long,
    val toolKey: String,
    val normalizedArgumentsJson: String,
    val sideEffecting: Boolean = false,
    val chatSessionId: String? = null,
    val expectedRunChatSessionId: String? = null,
    val expectedEpoch: Long? = null,
    val allowBenignRevisionAdvance: Boolean = true
)

/**
 * Classification of a live run revision relative to an expected revision at dispatch time.
 *
 * Journal events (`appendEvent`) strictly increment `revision` monotonically:
 * - [EXACT]: live revision equals expected revision -> ALLOW.
 * - [BENIGN_ADVANCE]: live revision moved forward while `runId`, `taskId`, `epoch`, and
 *   `state == RUNNING` still match (e.g. an audit/telemetry/interjection-ack event appended
 *   between prepare and dispatch) -> ALLOW unless [UnifiedPreDispatchRequest.allowBenignRevisionAdvance]
 *   is false or an interjection/state/epoch guard blocks dispatch.
 * - [REGRESSED_BLOCK]: live revision moved backward behind expected revision (stale replica,
 *   journal regression, or corrupted read) -> BLOCK with `RUN_STALE_REVISION`.
 */
enum class UnifiedRevisionCheckStatus {
    EXACT,
    BENIGN_ADVANCE,
    REGRESSED_BLOCK
}

/** Explicit reason a dispatch was blocked by [AgentUnifiedDispatchGuard]. */
enum class UnifiedDispatchBlockReason {
    RUN_NOT_FOUND,
    RUN_IDENTITY_MISMATCH,
    RUN_STALE_REVISION,
    RUN_NOT_DISPATCHABLE,
    INTERJECTED_BEFORE_DISPATCH,
    GUI_REPEAT_BLOCKED,
    GUI_STALE_SCREEN_BLOCKED,
    DUPLICATE_SIDE_EFFECT
}

/** Pre-dispatch gate outcome shared across single-tool, batch, and direct-execution paths. */
sealed interface UnifiedPreDispatchDecision {
    data object Allow : UnifiedPreDispatchDecision

    data class Block(
        val reason: UnifiedDispatchBlockReason,
        val errorCode: String,
        val safeMessage: String
    ) : UnifiedPreDispatchDecision
}

/** Post-dispatch outcome carrying GUI directive, parsed GUI outcome, and strict verification report. */
data class UnifiedPostDispatchOutcome(
    val directive: GuiControlDirective,
    val parsedGuiOutcome: ParsedGuiOutcome?,
    val verificationReport: AgentTaskVerificationReport,
    val directiveHint: String? = null,
    val requiresFreshObserve: Boolean = false
)

/**
 * Single non-bypassable pre- and post-dispatch guard reused by:
 * - L3 single tool execution (`AgentToolCallHandling`),
 * - L3 bounded batch execution (`AgentToolBatchExecution`), and
 * - L1/L2 direct execution (`AgentDirectExecutionRunner` via `AgentDirectExecutionContext`).
 *
 * Unifies live run identity/revision/state validation, pending interjection checks, GUI stale-screen
 * and repeat blocking, per-run side-effect idempotency protection, and post-dispatch verification.
 */
class AgentUnifiedDispatchGuard(
    val interjectionQueues: AgentInterjectionQueues,
    val guiGuard: AgentLoopGuiGuard,
    val codec: StrictJsonCodec = StrictAgentJsonCodec(),
    private val onRevisionCheck: (
        (runId: String, status: UnifiedRevisionCheckStatus, liveRevision: Long, expectedRevision: Long) -> Unit
    )? = null
) {
    private val lock = Any()
    private val dispatchedSideEffects = LinkedHashMap<String, MutableSet<SideEffectKey>>()

    /**
     * Classifies [liveRevision] relative to [expectedRevision].
     *
     * Because journal events (`appendEvent`) increment `revision` monotonically, `liveRevision >
     * expectedRevision` can represent a benign forward advance when run identity, epoch, and
     * `RUNNING` state still match, whereas `liveRevision < expectedRevision` indicates a journal
     * regression, stale replica, or corrupted read and must always block.
     */
    fun classifyRevision(liveRevision: Long, expectedRevision: Long): UnifiedRevisionCheckStatus = when {
        liveRevision == expectedRevision -> UnifiedRevisionCheckStatus.EXACT
        liveRevision > expectedRevision -> UnifiedRevisionCheckStatus.BENIGN_ADVANCE
        else -> UnifiedRevisionCheckStatus.REGRESSED_BLOCK
    }

    /** Returns true when [live]'s revision is accepted relative to [expectedRevision]. */
    fun isRevisionValid(
        live: AgentRun,
        expectedRevision: Long,
        allowBenignRevisionAdvance: Boolean = true
    ): Boolean = when (classifyRevision(live.revision, expectedRevision)) {
        UnifiedRevisionCheckStatus.EXACT -> true
        UnifiedRevisionCheckStatus.BENIGN_ADVANCE -> allowBenignRevisionAdvance
        UnifiedRevisionCheckStatus.REGRESSED_BLOCK -> false
    }

    /** Checks live run identity/state/revision and pending interjections (also usable before prepare). */
    suspend fun checkRunAndInterjection(
        runId: String,
        taskId: String,
        expectedRevision: Long,
        chatSessionId: String? = null,
        expectedRunChatSessionId: String? = null,
        expectedEpoch: Long? = null,
        readRun: (suspend (String) -> AgentRun?)? = null,
        allowBenignRevisionAdvance: Boolean = true
    ): UnifiedPreDispatchDecision {
        if (chatSessionId != null &&
            expectedRunChatSessionId != null &&
            chatSessionId != expectedRunChatSessionId
        ) {
            return UnifiedPreDispatchDecision.Block(
                reason = UnifiedDispatchBlockReason.RUN_IDENTITY_MISMATCH,
                errorCode = AgentErrorCodes.INTERNAL_INVARIANT,
                safeMessage = "Dispatch target does not match the owning chat session."
            )
        }
        if (readRun != null) {
            val live = readRun(runId) ?: return UnifiedPreDispatchDecision.Block(
                reason = UnifiedDispatchBlockReason.RUN_NOT_FOUND,
                errorCode = AgentErrorCodes.COMMAND_NOT_FOUND,
                safeMessage = "Run '$runId' is no longer present and cannot dispatch tools."
            )
            if (live.runId != runId || live.taskId != taskId) {
                return UnifiedPreDispatchDecision.Block(
                    reason = UnifiedDispatchBlockReason.RUN_IDENTITY_MISMATCH,
                    errorCode = AgentErrorCodes.INTERNAL_INVARIANT,
                    safeMessage = "Dispatch target does not match the live run identity."
                )
            }
            if (expectedEpoch != null && live.epoch != expectedEpoch) {
                return UnifiedPreDispatchDecision.Block(
                    reason = UnifiedDispatchBlockReason.RUN_IDENTITY_MISMATCH,
                    errorCode = AgentErrorCodes.INTERNAL_INVARIANT,
                    safeMessage = "Dispatch target epoch ${live.epoch} does not match expected epoch $expectedEpoch."
                )
            }
            val revStatus = classifyRevision(live.revision, expectedRevision)
            if (revStatus == UnifiedRevisionCheckStatus.REGRESSED_BLOCK) {
                notifyRevisionCheck(runId, revStatus, live.revision, expectedRevision)
                return UnifiedPreDispatchDecision.Block(
                    reason = UnifiedDispatchBlockReason.RUN_STALE_REVISION,
                    errorCode = AgentErrorCodes.COMMAND_REVISION_CONFLICT,
                    safeMessage = "Run revision ${live.revision} regressed behind expected revision $expectedRevision."
                )
            }
            if (live.state != AgentRunState.RUNNING) {
                return UnifiedPreDispatchDecision.Block(
                    reason = UnifiedDispatchBlockReason.RUN_NOT_DISPATCHABLE,
                    errorCode = AgentErrorCodes.COMMAND_INVALID_STATE,
                    safeMessage = "Run is in state ${live.state.name} and cannot dispatch tools."
                )
            }
            notifyRevisionCheck(runId, revStatus, live.revision, expectedRevision)
            if (!isRevisionValid(live, expectedRevision, allowBenignRevisionAdvance)) {
                return UnifiedPreDispatchDecision.Block(
                    reason = UnifiedDispatchBlockReason.RUN_STALE_REVISION,
                    errorCode = AgentErrorCodes.COMMAND_REVISION_CONFLICT,
                    safeMessage = "Run revision ${live.revision} advanced beyond expected revision $expectedRevision."
                )
            }
        }
        if (interjectionQueues.pendingCount(runId) > 0) {
            return UnifiedPreDispatchDecision.Block(
                reason = UnifiedDispatchBlockReason.INTERJECTED_BEFORE_DISPATCH,
                errorCode = INTERJECTED_BEFORE_DISPATCH_ERROR_CODE,
                safeMessage = "Skipped before dispatch because a new user interjection arrived."
            )
        }
        return UnifiedPreDispatchDecision.Allow
    }

    /** Full pre-dispatch check: live run + interjection + GUI guard + side-effect idempotency. */
    suspend fun checkPreDispatch(
        request: UnifiedPreDispatchRequest,
        readRun: (suspend (String) -> AgentRun?)? = null
    ): UnifiedPreDispatchDecision {
        val gate = checkRunAndInterjection(
            runId = request.runId,
            taskId = request.taskId,
            expectedRevision = request.expectedRevision,
            chatSessionId = request.chatSessionId,
            expectedRunChatSessionId = request.expectedRunChatSessionId,
            expectedEpoch = request.expectedEpoch,
            readRun = readRun,
            allowBenignRevisionAdvance = request.allowBenignRevisionAdvance
        )
        if (gate is UnifiedPreDispatchDecision.Block) return gate

        guiGuard.checkBeforeDispatch(
            runId = request.runId,
            toolKey = request.toolKey,
            normalizedArgumentsJson = request.normalizedArgumentsJson
        )?.let { blocked ->
            val reason = when (blocked) {
                GuiDispatchBlock.RepeatBlocked -> UnifiedDispatchBlockReason.GUI_REPEAT_BLOCKED
                GuiDispatchBlock.StaleScreen -> UnifiedDispatchBlockReason.GUI_STALE_SCREEN_BLOCKED
            }
            return UnifiedPreDispatchDecision.Block(
                reason = reason,
                errorCode = blocked.errorCode,
                safeMessage = blocked.safeMessage
            )
        }

        if (request.sideEffecting &&
            !isReadOnlyOrNavScreenAction(request.toolKey, request.normalizedArgumentsJson)
        ) {
            val currentSig = guiGuard.currentPageSignature(request.runId)
            val key = SideEffectKey(
                toolKey = request.toolKey,
                canonicalArgs = guiGuard.canonicalArguments(request.normalizedArgumentsJson),
                pageSignature = currentSig
            )
            synchronized(lock) {
                val recorded = dispatchedSideEffects[request.runId]
                val blocked = recorded != null && (
                    recorded.contains(key) ||
                        (currentSig.isNullOrEmpty() && recorded.any {
                            it.toolKey == key.toolKey && it.canonicalArgs == key.canonicalArgs
                        })
                    )
                if (blocked) {
                    return UnifiedPreDispatchDecision.Block(
                        reason = UnifiedDispatchBlockReason.DUPLICATE_SIDE_EFFECT,
                        errorCode = GUI_DUPLICATE_SIDE_EFFECT_BLOCKED_ERROR_CODE,
                        safeMessage =
                            "Duplicate side-effecting action blocked on the same screen state within this run."
                    )
                }
            }
        }
        return UnifiedPreDispatchDecision.Allow
    }

    /**
     * Records post-dispatch GUI outcome, updates side-effect idempotency keys, and returns the
     * unified control directive plus strict verification report.
     */
    fun recordPostDispatch(
        runId: String,
        toolKey: String,
        normalizedArgumentsJson: String,
        result: AgentToolResult,
        sideEffecting: Boolean = false,
        expectedOutcome: String? = null,
        requireForegroundMatch: Boolean = false,
        preDispatchPageSignature: String? = null
    ): UnifiedPostDispatchOutcome {
        val signatureBefore = preDispatchPageSignature ?: guiGuard.currentPageSignature(runId)
        val parsed = parseGuiOutcome(result.dataJson, codec)
        val directive = guiGuard.recordOutcome(runId, toolKey, normalizedArgumentsJson, result)
        val report = AgentTaskVerificationEvaluator.report(
            toolKey = toolKey,
            result = result,
            expectedOutcome = expectedOutcome,
            requireForegroundMatch = requireForegroundMatch,
            codec = codec
        )
        if (sideEffecting &&
            !isReadOnlyOrNavScreenAction(toolKey, normalizedArgumentsJson) &&
            shouldRememberSideEffect(result, parsed, report)
        ) {
            val key = SideEffectKey(
                toolKey = toolKey,
                canonicalArgs = guiGuard.canonicalArguments(normalizedArgumentsJson),
                pageSignature = signatureBefore
            )
            synchronized(lock) {
                sideEffectSetLocked(runId).add(key)
            }
        }
        val requiresFreshObserve = parsed?.outcome == GuiOutcomeKind.STALE_SCREEN ||
            report.evidence.reasonCode == "requires_observation"
        return UnifiedPostDispatchOutcome(
            directive = directive,
            parsedGuiOutcome = parsed,
            verificationReport = report,
            directiveHint = buildDirectiveHint(directive, parsed, report),
            requiresFreshObserve = requiresFreshObserve
        )
    }

    fun currentPageSignature(runId: String): String? = guiGuard.currentPageSignature(runId)

    /** Clears only the side-effect idempotency set for [runId] (e.g., on explicit user reset). */
    fun clearSideEffectKeys(runId: String) {
        synchronized(lock) {
            dispatchedSideEffects.remove(runId)
        }
    }

    /** Clears both side-effect idempotency keys and GUI guard state when [runId] ends. */
    fun clear(runId: String) {
        clearSideEffectKeys(runId)
        guiGuard.clear(runId)
    }

    private fun notifyRevisionCheck(
        runId: String,
        status: UnifiedRevisionCheckStatus,
        liveRevision: Long,
        expectedRevision: Long
    ) {
        val listener = onRevisionCheck ?: return
        try {
            listener(runId, status, liveRevision, expectedRevision)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            // Revision telemetry must never alter or break dispatch safety checks.
        }
    }

    private fun shouldRememberSideEffect(
        result: AgentToolResult,
        parsed: ParsedGuiOutcome?,
        report: AgentTaskVerificationReport
    ): Boolean {
        if (result.status == AgentToolResultStatus.UNKNOWN || report.evidence.possibleSideEffects) {
            return true
        }
        if (result.status != AgentToolResultStatus.SUCCEEDED) return false
        return parsed?.outcome != GuiOutcomeKind.UNSATISFIED &&
            parsed?.outcome != GuiOutcomeKind.STALE_SCREEN
    }

    private fun sideEffectSetLocked(runId: String): MutableSet<SideEffectKey> {
        val existing = dispatchedSideEffects[runId]
        if (existing != null) return existing
        while (dispatchedSideEffects.size >= MAX_TRACKED_RUNS) {
            val iterator = dispatchedSideEffects.entries.iterator()
            if (iterator.hasNext()) {
                iterator.next()
                iterator.remove()
            } else {
                break
            }
        }
        return HashSet<SideEffectKey>().also { dispatchedSideEffects[runId] = it }
    }

    private fun buildDirectiveHint(
        directive: GuiControlDirective,
        parsed: ParsedGuiOutcome?,
        report: AgentTaskVerificationReport
    ): String? = when (directive) {
        GuiControlDirective.UNSATISFIED_RETRY_REQUIRED ->
            "Sub-goal is not verified yet; do not claim completion. Re-check the screen and try a corrected action."
        GuiControlDirective.REPLAN_REQUIRED -> when (parsed?.outcome) {
            GuiOutcomeKind.STALE_SCREEN ->
                "Screen state is stale; observe the screen again before any mutating action and preserve verified steps."
            GuiOutcomeKind.NO_PROGRESS,
            GuiOutcomeKind.LOOP_DETECTED ->
                "Repeated action made no progress; preserve verified steps and rebuild the remaining plan with a different approach."
            else ->
                "Preserve verified steps and rebuild the remaining plan before attempting the next action."
        }
        GuiControlDirective.NEEDS_USER_DISAMBIGUATION ->
            "Target is ambiguous; ask the user which candidate to act on instead of clicking blindly."
        GuiControlDirective.PAUSE_TAKEOVER ->
            "User takeover is required before continuing."
        GuiControlDirective.NEEDS_REVIEW ->
            "Side effects are unknown; stop and review before retrying."
        GuiControlDirective.NONE -> when {
            report.evidence.hostsTasks == false ->
                "Virtual screen cannot host application tasks; do not treat the launch as completed."
            report.evidence.reasonCode == "requires_observation" ->
                "Action dispatched without verification; observe the screen before claiming completion."
            else -> null
        }
    }

    /**
     * Screen observation and navigation actions share the `device.screen` / `device.virtual_screen`
     * descriptor (`EXTERNAL_SIDE_EFFECT`) with mutating actions. They must NEVER be treated as
     * irreversible side effects that block legitimate repeat observations (`read`/`see`/`status`)
     * or scrolling/navigation keys; mutating actions (`input`, `tap`, `launch`/`open`/`close`, and
     * non-navigation keys such as `ENTER`/`DPAD_CENTER` or missing/unknown keys) stay tracked as
     * side-effecting.
     */
    fun isReadOnlyOrNavScreenAction(
        toolKey: String,
        normalizedArgumentsJson: String
    ): Boolean {
        if (toolKey != "device.screen" && toolKey != "device.virtual_screen") return false
        val parsed = codec.parse(normalizedArgumentsJson)
        val obj = (parsed as? com.muyuchat.core.agent.runtime.AgentJsonParseResult.Parsed)?.value
            as? AgentJsonValue.Obj ?: return false
        val action = (obj.fields.firstOrNull { it.first == "action" }?.second as? AgentJsonValue.Str)
            ?.value?.trim()?.lowercase(java.util.Locale.ROOT) ?: return false
        return when (action) {
            "status" -> toolKey == "device.virtual_screen"
            "read", "see", "screenshot", "scroll", "swipe", "back", "home" -> true
            "key" -> {
                val keyName = (obj.fields.firstOrNull { it.first == "key" }?.second as? AgentJsonValue.Str)
                    ?.value?.trim()?.uppercase(java.util.Locale.ROOT) ?: return false
                keyName in NAV_KEY_NAMES
            }
            else -> false
        }
    }

    /**
     * Classifies explicitly mutating screen actions: `input`, `launch`/`open`/`close`, non-nav or
     * missing/unknown `key` presses (e.g. `ENTER`/`DPAD_CENTER`), and `tap` targeting commit or
     * destructive labels. Non-labelled coordinate taps are still treated as side-effecting by
     * callers because [isReadOnlyOrNavScreenAction] returns `false` for all `tap` actions.
     */
    fun isMutatingScreenAction(
        toolKey: String,
        normalizedArgumentsJson: String
    ): Boolean {
        if (toolKey != "device.screen" && toolKey != "device.virtual_screen") return false
        val parsed = codec.parse(normalizedArgumentsJson)
        val obj = (parsed as? com.muyuchat.core.agent.runtime.AgentJsonParseResult.Parsed)?.value
            as? AgentJsonValue.Obj ?: return false
        val action = (obj.fields.firstOrNull { it.first == "action" }?.second as? AgentJsonValue.Str)
            ?.value?.trim()?.lowercase(java.util.Locale.ROOT) ?: return false
        return when (action) {
            "input", "launch", "open", "close" -> true
            "key" -> {
                val keyName = (obj.fields.firstOrNull { it.first == "key" }?.second as? AgentJsonValue.Str)
                    ?.value?.trim()?.uppercase(java.util.Locale.ROOT) ?: return true
                keyName !in NAV_KEY_NAMES
            }
            "tap" -> {
                val targetText = obj.fields
                    .filter { it.first == "text" || it.first == "target" || it.first == "label" }
                    .mapNotNull { (it.second as? AgentJsonValue.Str)?.value }
                    .joinToString(" ")
                containsMutatingKeyword(targetText)
            }
            else -> false
        }
    }

    private data class SideEffectKey(
        val toolKey: String,
        val canonicalArgs: String,
        val pageSignature: String?
    )

    companion object {
        private val NAV_KEY_NAMES = setOf(
            "BACK", "HOME", "RECENTS", "APP_SWITCH", "VOLUME_UP", "VOLUME_DOWN"
        )
        private val MUTATING_CJK_KEYWORDS = listOf(
            "发送", "提交", "删除", "确认", "购买", "支付", "付款", "转账", "卸载", "清除"
        )
        private val MUTATING_LATIN_KEYWORD_REGEX = Regex(
            """\b(send|submit|delete|confirm|pay|buy|purchase|transfer|uninstall|clear|remove|ok)\b"""
        )

        private fun containsMutatingKeyword(raw: String): Boolean {
            if (raw.isBlank()) return false
            val lower = raw.lowercase(java.util.Locale.ROOT)
            return MUTATING_CJK_KEYWORDS.any { lower.contains(it) } ||
                MUTATING_LATIN_KEYWORD_REGEX.containsMatchIn(lower)
        }

        private const val MAX_TRACKED_RUNS: Int = 256
    }
}

fun UnifiedPreDispatchDecision.Block.toAgentError(runId: String): AgentError = AgentError(
    code = errorCode,
    category = AgentErrorCategory.POLICY,
    retryability = AgentRetryability.AFTER_USER_ACTION,
    safeMessage = safeMessage,
    correlationId = runId,
    possibleSideEffects = false
)

fun UnifiedPostDispatchOutcome.shouldEmitDirectiveEvent(): Boolean =
    directive == GuiControlDirective.UNSATISFIED_RETRY_REQUIRED ||
        directive == GuiControlDirective.REPLAN_REQUIRED ||
        verificationReport.evidence.hostsTasks == false

fun UnifiedPostDispatchOutcome.shouldEnrichObservation(): Boolean =
    directive != GuiControlDirective.NONE ||
        verificationReport.evidence.hostsTasks == false ||
        verificationReport.evidence.reasonCode == "requires_observation"

fun directiveEventSummary(
    codec: StrictJsonCodec,
    toolKey: String,
    post: UnifiedPostDispatchOutcome
): String {
    val fields = ArrayList<Pair<String, AgentJsonValue>>(6)
    fields += "tool" to AgentJsonValue.Str(toolKey.take(200))
    fields += "directive" to AgentJsonValue.Str(post.directive.name)
    fields += "verificationStatus" to AgentJsonValue.Str(post.verificationReport.status.name)
    fields += "reason" to AgentJsonValue.Str(post.verificationReport.evidence.reasonCode.take(80))
    post.parsedGuiOutcome?.let { fields += "guiOutcome" to AgentJsonValue.Str(it.outcome.name) }
    post.requiresFreshObserve.takeIf { it }?.let {
        fields += "requiresFreshObserve" to AgentJsonValue.Bool(true)
    }
    post.directiveHint?.let { fields += "hint" to AgentJsonValue.Str(it.take(240)) }
    return codec.write(AgentJsonValues.canonical(AgentJsonValue.Obj(fields)))
}

internal fun enrichObservationWithDirective(
    observation: AgentJsonValue,
    post: UnifiedPostDispatchOutcome
): AgentJsonValue {
    if (!post.shouldEnrichObservation()) return observation
    val obj = observation as? AgentJsonValue.Obj ?: return observation
    val fields = ArrayList<Pair<String, AgentJsonValue>>(obj.fields.size + 5)
    fields.addAll(obj.fields)
    fields += "guiDirective" to AgentJsonValue.Str(post.directive.name)
    fields += "verificationStatus" to AgentJsonValue.Str(post.verificationReport.status.name)
    fields += "verificationReason" to AgentJsonValue.Str(post.verificationReport.evidence.reasonCode)
    if (post.requiresFreshObserve) {
        fields += "requiresFreshObserve" to AgentJsonValue.Bool(true)
    }
    post.directiveHint?.let { fields += "directiveHint" to AgentJsonValue.Str(it) }
    return AgentJsonValue.Obj(fields)
}
