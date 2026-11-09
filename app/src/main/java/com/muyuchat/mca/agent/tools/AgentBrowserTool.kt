package com.muyuchat.mca.agent.tools

import com.muyuchat.core.agent.contract.AgentDataClass
import com.muyuchat.core.agent.contract.AgentEffectKind
import com.muyuchat.core.agent.contract.AgentResourceScope
import com.muyuchat.core.agent.contract.AgentScopePrecondition
import com.muyuchat.core.agent.contract.AgentToolContext
import com.muyuchat.core.agent.contract.AgentToolDescriptor
import com.muyuchat.core.agent.contract.AgentToolExecutor
import com.muyuchat.core.agent.contract.AgentToolResult
import com.muyuchat.core.agent.contract.AgentToolSideEffect
import com.muyuchat.core.agent.contract.FrozenToolCommand
import com.muyuchat.core.agent.runtime.run.AgentTypedScopeSource
import com.muyuchat.core.dsh.browser.DshBrowserCall
import com.muyuchat.core.dsh.browser.DshBrowserCallParser
import com.muyuchat.core.dsh.browser.DshBrowserCallResult
import com.muyuchat.core.dsh.browser.DshBrowserFailure
import com.muyuchat.core.dsh.browser.DshBrowserFailureReason
import com.muyuchat.core.dsh.browser.DshBrowserJson
import com.muyuchat.core.dsh.browser.DshBrowserOp
import com.muyuchat.core.dsh.browser.DshBrowserOutcome
import com.muyuchat.core.dsh.browser.DshBrowserUrlDecision
import com.muyuchat.core.dsh.browser.DshBrowserUrlPolicy
import com.muyuchat.core.dsh.browser.FailureOutcome
import com.muyuchat.core.dsh.browser.OpenOutcome
import com.muyuchat.core.dsh.browser.ReadOutcome
import com.muyuchat.core.dsh.browser.ScrollOutcome
import com.muyuchat.core.dsh.browser.SnapshotOutcome
import com.muyuchat.core.dsh.browser.FindOutcome
import com.muyuchat.core.dsh.browser.TypeOutcome
import com.muyuchat.core.dsh.browser.ClickOutcome
import com.muyuchat.core.dsh.browser.NavOutcome
import com.muyuchat.core.dsh.browser.TabsListOutcome
import com.muyuchat.core.dsh.browser.TabsNewOutcome
import com.muyuchat.core.dsh.browser.TabsSwitchOutcome
import com.muyuchat.core.dsh.browser.TabsCloseOutcome
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/**
 * `browser`: drive the real DSH browser session from inside an Agent run.
 *
 * ## Why one tool with an `action` discriminator
 *
 * The frozen-argument parser only accepts a flat object of string/integer/boolean/null values
 * (`AgentCanonicalJson` rejects nested JSON before the call is frozen), so the model cannot send the
 * browser protocol's own `{op, args:{…}}` envelope. One flat tool with an `action` field and that
 * action's own scalar fields is the only shape that survives freeze. This executor then rebuilds the
 * canonical envelope and hands it to [DshBrowserCallParser], so **argument validation stays in the
 * browser module** instead of being re-derived here.
 *
 * ## Why it declares a typed scope
 *
 * A browser call touches no workspace path, so without `scopePrecondition()` the freeze path rejects
 * it as "not canonical" — the exact defect already fixed for `device.screen` and (still open for)
 * `terminal.exec`. The scope names what the call can reach:
 *  - [AgentResourceScope.Network] over the origins this run already had approved (plus the origin of
 *    an `open`/`tabs_new` about to run), and
 *  - [AgentResourceScope.Device] for the browser surface itself,
 * wrapped in a [AgentResourceScope.Composite] with `NETWORK_READ | NETWORK_WRITE | DEVICE_ACTION`.
 *
 * ## Failure codes
 *
 * Codes are stable literals the model can act on. They are deliberately *browser-level*, not the
 * transport's `reason` token: `BROWSER_URL_REFUSED` tells the model "pick a different URL", while
 * `BROWSER_NO_PAGE` tells it "open something first".
 */
class AgentBrowserTool(
    private val session: BrowserSessionHandle
) : AgentToolExecutor, AgentTypedScopeSource {

    override val descriptor: AgentToolDescriptor = DESCRIPTOR

    /**
     * The scope of one browser call.
     *
     * Built from host facts only: the approved-origin set the handle tracks (grown exclusively by
     * approved `open` calls) plus, for an `open`/`tabs_new`, the origin that call would add. When the
     * run has no approved origin and this is not an opening call, the result is a **browser-only**
     * scope: the call is still approvable, and `execute` answers `BROWSER_NO_PAGE` because there is
     * nothing loaded to act on.
     */
    override fun scopePrecondition(): AgentScopePrecondition {
        val granted = session.grantedOrigins()
        val scopes = ArrayList<AgentResourceScope>(2)
        if (granted.isNotEmpty()) {
            scopes += AgentResourceScope.Network(
                origins = granted,
                methods = NETWORK_METHODS,
                dataClass = AgentDataClass.PRIVATE
            )
        }
        scopes += AgentResourceScope.Device(
            operation = DEVICE_OPERATION,
            targetPackage = null,
            selectorHash = null,
            userVisibleSummary = DEVICE_SCOPE_SUMMARY
        )
        val effects = if (granted.isEmpty()) {
            // Nothing approved yet: this call can only be an `open`, which is still a network read.
            setOf(AgentEffectKind.NETWORK_READ, AgentEffectKind.DEVICE_ACTION)
        } else {
            setOf(
                AgentEffectKind.NETWORK_READ,
                AgentEffectKind.NETWORK_WRITE,
                AgentEffectKind.DEVICE_ACTION
            )
        }
        return AgentScopePrecondition(
            scopes = if (scopes.size == 1) scopes else listOf(AgentResourceScope.Composite(scopes)),
            effects = effects
        )
    }

    override suspend fun execute(
        command: FrozenToolCommand,
        context: AgentToolContext
    ): AgentToolResult = runBuiltInTool(command, descriptor, context, requiresReadGrant = false) {
        val call = parseAction(command.normalizedArgumentsJson)
            ?: return@runBuiltInTool AgentToolResults.failure(
                command,
                descriptor,
                ERROR_ARGUMENTS_INVALID,
                "The browser tool needs a supported action and only that action's own fields. " +
                    "Valid actions: ${VALID_ACTIONS.joinToString(", ")}."
            )
        val destination = destinationUrlOf(call)
        if (destination != null) {
            when (val decision = DshBrowserUrlPolicy.evaluate(destination)) {
                is DshBrowserUrlDecision.Block -> return@runBuiltInTool AgentToolResults.failure(
                    command,
                    descriptor,
                    ERROR_URL_REFUSED,
                    "That destination is not allowed by the browser URL policy (" +
                        decision.reason.name.lowercase() + "). Use a public http/https page."
                )
                is DshBrowserUrlDecision.Allow -> Unit
            }
        } else if (call.op != DshBrowserOp.OPEN && session.grantedOrigins().isEmpty()) {
            // No page has ever been approved for this run, so there is nothing to act on.
            return@runBuiltInTool AgentToolResults.failure(
                command,
                descriptor,
                ERROR_NO_PAGE,
                "No page is open for this task yet. Run action 'open' first with a public URL."
            )
        } else if (call.op == DshBrowserOp.NAV) {
            // `nav` acts on the live page without naming a URL; the origin was fixed at `open`.
            Unit
        }
        val outcome = try {
            session.execute(call)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            return@runBuiltInTool AgentToolResults.failure(
                command,
                descriptor,
                ERROR_ENGINE_FAILED,
                "The browser session failed without a safe detail; the page state is unknown."
            )
        }
        when (outcome) {
            is FailureOutcome -> failureResult(command, outcome.failure)
            else -> {
                // An approved `open` is the only way the run's origin set grows, so it is recorded
                // only after the page actually loaded.
                if (outcome is OpenOutcome && outcome.ready) {
                    session.registerApprovedOpen(outcome.url)
                }
                AgentToolResults.success(
                    command = command,
                    descriptor = descriptor,
                    summary = summaryOf(outcome),
                    data = JSONObject(DshBrowserJson.encode(outcome))
                )
            }
        }
    }

    /** Typed failure, with a code the model can branch on. */
    private fun failureResult(
        command: FrozenToolCommand,
        failure: DshBrowserFailure
    ): AgentToolResult = AgentToolResults.failure(
        command = command,
        descriptor = descriptor,
        errorCode = errorCodeOf(failure.reason),
        summary = listOfNotNull(failure.message, failure.hint)
            .joinToString(" ")
            .ifBlank { "The browser call failed." },
        // A page action may have reached the network before it failed.
        possibleSideEffects = true
    )

    private fun errorCodeOf(reason: DshBrowserFailureReason): String = when (reason) {
        DshBrowserFailureReason.BLOCKED_URL -> ERROR_URL_REFUSED
        DshBrowserFailureReason.BAD_OP,
        DshBrowserFailureReason.BAD_ARGS -> ERROR_ARGUMENTS_INVALID
        DshBrowserFailureReason.ENGINE_UNAVAILABLE,
        DshBrowserFailureReason.BROWSER_CLOSED -> ERROR_ENGINE_FAILED
        DshBrowserFailureReason.SNAPSHOT_REQUIRED,
        DshBrowserFailureReason.NOT_LOADED,
        DshBrowserFailureReason.NO_SUCH_TAB,
        DshBrowserFailureReason.STALE_TAB -> ERROR_NO_PAGE
        DshBrowserFailureReason.TIMEOUT -> ERROR_TIMEOUT
        else -> ERROR_BROWSER_FAILED
    }

    /** One short sentence; the full outcome is in `data`. */
    private fun summaryOf(outcome: DshBrowserOutcome): String = when (outcome) {
        is OpenOutcome -> "Opened ${outcome.url}${if (outcome.title.isBlank()) "" else " · ${outcome.title}"}."
        is SnapshotOutcome ->
            if (outcome.unchanged) {
                "Page unchanged since the previous snapshot."
            } else {
                "Snapshot of ${outcome.nodeCount} nodes (${outcome.added.size} added, " +
                    "${outcome.removed.size} removed)."
            }
        is FindOutcome -> "Found ${outcome.matched} match(es) for '${outcome.query}'."
        is ClickOutcome ->
            "Clicked ${outcome.ref}${if (outcome.changed) "; the page changed." else "."}"
        is TypeOutcome ->
            "Typed into ${outcome.ref}${if (outcome.dispatched) "." else "; input was not dispatched."}"
        is ReadOutcome ->
            "Read ${outcome.chars} character(s) from ${outcome.ref}" +
                if (outcome.truncated) " (truncated)." else "."
        is ScrollOutcome ->
            "Scrolled to ${outcome.scrollY} of ${outcome.docHeight}."
        is NavOutcome ->
            "Navigation ${outcome.navOp.wire}: ${outcome.url}"
        is TabsListOutcome -> "Listing ${outcome.count} tab(s)."
        is TabsNewOutcome -> "Opened tab ${outcome.tabId} (${outcome.count} total)."
        is TabsSwitchOutcome -> "Switched to tab ${outcome.activeTabId}."
        is TabsCloseOutcome -> "Closed tab ${outcome.closedTabId} (${outcome.count} left)."
        else -> "Browser action completed."
    }

    /** The page a call would navigate to, or null when the call names no destination. */
    private fun destinationUrlOf(call: DshBrowserCall): String? = when (val args = call.args) {
        is com.muyuchat.core.dsh.browser.DshBrowserArgs.Open -> args.url
        is com.muyuchat.core.dsh.browser.DshBrowserArgs.TabsNew -> args.url
        else -> null
    }

    /**
     * Turn the flat frozen arguments into the browser protocol's own envelope.
     *
     * The envelope is rebuilt here rather than trusted, so the parser (the single owner of browser
     * argument validation) still decides what is legal. `action` must map onto a known op.
     */
    private fun parseAction(normalizedArgumentsJson: String): DshBrowserCall? {
        val flat = runCatching { JSONObject(normalizedArgumentsJson) }.getOrNull() ?: return null
        val action = flat.optString(ACTION).trim().lowercase()
        val op = browserOpOf(action) ?: return null
        val args = JSONObject()
        flat.keys().forEach { key ->
            if (key == ACTION) return@forEach
            // `timeout_ms` is the envelope's own field, never an op argument.
            if (key == TIMEOUT_MILLIS) return@forEach
            // The model writes `navOp` so the flat schema never collides with the envelope's `op`;
            // the browser protocol calls the same thing `args.op`.
            args.put(if (key == NAV_OP) ARGS_OP else key, flat.get(key))
        }
        val envelope = JSONObject().put("op", op.wire).put("args", args)
        flat.optLong(TIMEOUT_MILLIS, -1L).takeIf { it > 0L }?.let { envelope.put("timeout_ms", it) }
        return when (val parsed = DshBrowserCallParser.parse(envelope.toString())) {
            is DshBrowserCallResult.Parsed -> parsed.call
            is DshBrowserCallResult.Invalid -> null
        }
    }

    private companion object {
        const val ACTION = "action"
        const val TIMEOUT_MILLIS = "timeoutMillis"

        /** The model writes `navOp`; the browser protocol's `args` field is named `op`. */
        const val NAV_OP = "navOp"
        const val ARGS_OP = "op"

        const val DEVICE_OPERATION = "browser"
        const val DEVICE_SCOPE_SUMMARY = "使用内置浏览器打开网页、点击、输入与滚动"
        val NETWORK_METHODS: Set<String> = setOf("GET", "POST")
        val VALID_ACTIONS: List<String> = listOf(
            "open", "snapshot", "find", "click", "type", "read", "scroll", "nav",
            "tabs_list", "tabs_new", "tabs_switch", "tabs_close"
        )

        /** Stable, model-actionable codes. */
        const val ERROR_ARGUMENTS_INVALID = "BROWSER_ARGUMENTS_INVALID"
        const val ERROR_URL_REFUSED = "BROWSER_URL_REFUSED"
        const val ERROR_NO_PAGE = "BROWSER_NO_PAGE"
        const val ERROR_ORIGIN_NOT_APPROVED = "BROWSER_ORIGIN_NOT_APPROVED"
        const val ERROR_TIMEOUT = "BROWSER_TIMEOUT"
        const val ERROR_ENGINE_FAILED = "BROWSER_ENGINE_FAILED"
        const val ERROR_BROWSER_FAILED = "BROWSER_FAILED"

        val DESCRIPTOR: AgentToolDescriptor = AgentBrowserSchemas.descriptor()
    }
}

/**
 * Registry key shared by the descriptor, the normalizer route and the argument normalizer.
 *
 * `namespace.verb`, not a bare word: `AgentToolDescriptor` requires a dotted lowercase identifier.
 * `drive` rather than one action name because this single tool covers the whole operation set
 * (open / snapshot / find / click / type / read / scroll / nav / tabs).
 */
internal const val AGENT_BROWSER_TOOL_KEY: String = "browser.drive"

/**
 * Schema + descriptor for the `browser` tool.
 *
 * Kept in its own object so the flat-schema rules (`object` root, `additionalProperties=false`, only
 * the keywords [AgentToolSchemaGuard] supports, no nesting) are enforced by the same guard the other
 * built-in families use.
 */
internal object AgentBrowserSchemas {

    private const val MAX_URL_CHARS = 2_048
    private const val MAX_TEXT_CHARS = 4_000
    private const val MAX_REF_CHARS = 64
    private const val MAX_QUERY_CHARS = 200
    private const val MAX_TAB_ID_CHARS = 64
    private const val MAX_NAV_OP_CHARS = 16
    private const val MAX_DIRECTION_CHARS = 16

    fun descriptor(): AgentToolDescriptor {
        val json = buildSchema()
        return AgentToolDescriptor(
            toolKey = AGENT_BROWSER_TOOL_KEY,
            version = "1",
            displayName = "Drive The Built-in Browser",
            description = "Open a public http/https page and act on it: snapshot the visible " +
                "controls, find an element, click by ref, type into a field, read text, scroll, " +
                "navigate back/forward/reload, and manage tabs. Start with action=open, then " +
                "action=snapshot to obtain refs; ref-based actions need a snapshot first. Loopback, " +
                "private and non-http(s) destinations are refused.",
            schemaJson = json,
            schemaHash = AgentToolJson.sha256Hex(json),
            sideEffect = AgentToolSideEffect.NETWORK,
            dataClass = AgentDataClass.PRIVATE,
            timeoutMillis = 45_000L
        )
    }

    private fun buildSchema(): String {
        val schema = JSONObject()
            .put("type", "object")
            .put("additionalProperties", false)
            .put("required", org.json.JSONArray().put("action"))
            .put(
                "properties",
                JSONObject()
                    .put(
                        "action",
                        JSONObject()
                            .put("type", "string")
                            .put("minLength", 1)
                            .put("maxLength", 32)
                            .put(
                                "enum",
                                org.json.JSONArray().also { array ->
                                    listOf(
                                        "open", "snapshot", "find", "click", "type", "read",
                                        "scroll", "nav", "tabs_list", "tabs_new",
                                        "tabs_switch", "tabs_close"
                                    ).forEach(array::put)
                                }
                            )
                    )
                    .put("url", string(1, MAX_URL_CHARS))
                    .put("newTab", bool())
                    .put("front", bool())
                    .put("tabId", string(1, MAX_TAB_ID_CHARS))
                    .put("ref", string(1, MAX_REF_CHARS))
                    .put("text", string(0, MAX_TEXT_CHARS))
                    .put("replace", bool())
                    .put("query", string(1, MAX_QUERY_CHARS))
                    .put("role", string(1, 64))
                    .put("limit", integer(1, 200))
                    .put("includeText", bool())
                    .put("since", integer(0, Long.MAX_VALUE))
                    .put("navOp", string(1, MAX_NAV_OP_CHARS))
                    .put("direction", string(1, MAX_DIRECTION_CHARS))
                    .put("amount", integer(0, 100_000))
                    .put("timeoutMillis", integer(1_000, 60_000))
            )
        val json = AgentToolJson.canonical(schema)
        AgentToolSchemaGuard.requireSupported(json)
        return json
    }

    private fun string(minimum: Int, maximum: Int): JSONObject = JSONObject()
        .put("type", "string")
        .put("minLength", minimum)
        .put("maxLength", maximum)

    private fun integer(minimum: Long, maximum: Long): JSONObject = JSONObject()
        .put("type", "integer")
        .put("minimum", minimum)
        .put("maximum", maximum)

    private fun bool(): JSONObject = JSONObject().put("type", "boolean")
}
