package com.muyuchat.mca.agent.tools

import com.muyuchat.core.agent.contract.AgentDataClass
import com.muyuchat.core.agent.contract.AgentToolContext
import com.muyuchat.core.agent.contract.AgentToolDescriptor
import com.muyuchat.core.agent.contract.AgentToolExecutor
import com.muyuchat.core.agent.contract.AgentToolResult
import com.muyuchat.core.agent.contract.AgentToolSideEffect
import com.muyuchat.core.agent.contract.FrozenToolCommand
import com.muyuchat.mca.agent.live.AgentFastGuiPolicy
import com.muyuchat.mca.agent.live.AgentLiveController
import com.muyuchat.mca.agent.live.AgentTaskExecutionPolicy
import org.json.JSONArray
import org.json.JSONObject

/**
 * Model-facing screen tools backed by the accessibility lane.
 *
 * The app already ships a complete accessibility engine — `DshA11yController` drives real
 * `ACTION_CLICK`, `ACTION_SET_TEXT`, `dispatchGesture` and global actions through the user-granted
 * service, and its twelve routes are mounted in the DSH capability bridge. The agent side simply
 * had no tool that reached it, so an agent could read and write files but could not look at, or act
 * on, the phone it runs on. This tool closes that gap without a second implementation: every call
 * goes through [AgentScreenPort], whose production adapter forwards to the same engine the DSH lane
 * uses.
 *
 * Why a port instead of calling the controller directly: the tool layer must stay testable on the
 * JVM, and the controller is an Android-service singleton. The port also states the contract that
 * matters here — a tool reports *unavailable* rather than claiming success when the service is not
 * enabled.
 *
 * One tool with an `action` discriminator instead of six tools: the model chooses an operation over
 * the same subject (the screen), and a single schema keeps the approval story identical for every
 * action the user is asked about.
 */
class AgentScreenTool(
    private val port: AgentScreenPort,
    private val preferVirtual: () -> Boolean? = { null },
    private val taskPolicy: () -> AgentTaskExecutionPolicy? = { null },
    /**
     * Per-run policy resolver so concurrent runs on one shared catalog never clobber each other's
     * frozen execution surface. Takes strict precedence over [taskPolicy] and [preferVirtual].
     */
    private val taskPolicyForRun: ((String) -> AgentTaskExecutionPolicy?)? = null,
    /** Classifies mutating actions whose UNKNOWN post-action verification must halt immediately. */
    private val sideEffectClassifier: (AgentScreenAction) -> Boolean = ::defaultIsSideEffectingAction,
    /**
     * Optional callback invoked whenever a call fails with `EXECUTION_SURFACE_MISMATCH`, allowing
     * the host to publish the explicit 3-button confirmation prompt.
     */
    private val onSurfaceMismatch: ((
        runId: String,
        requestedSurface: String,
        reason: String,
        canOfferMainScreenSwitch: Boolean
    ) -> Unit)? = null
) : AgentToolExecutor,
    com.muyuchat.core.agent.runtime.run.AgentTypedScopeSource {

    override val descriptor: AgentToolDescriptor = DESCRIPTOR

    /**
     * The screen is not a workspace file, so this tool has no `logicalPaths`.
     *
     * Without a typed scope the freeze path rejects the call before it can run: a frozen command
     * must name at least one resource, and a screen operation names none. [AgentResourceScope.Device]
     * is the contract's own shape for exactly this case, so the tool declares the device operation it
     * is about to perform and the human-readable sentence the approval prompt shows.
     *
     * Read actions are declared as reads; taps/input/scroll are writes. Keeping that distinction here
     * means an approval prompt says "read the screen" or "tap on the screen" rather than a generic
     * "device operation", which is the whole point of carrying a summary.
     */
    override fun scopePrecondition(): com.muyuchat.core.agent.contract.AgentScopePrecondition {
        return com.muyuchat.core.agent.contract.AgentScopePrecondition(
            scopes = listOf(
                com.muyuchat.core.agent.contract.AgentResourceScope.Device(
                    operation = DEVICE_OPERATION,
                    // No target package: the tool acts on whichever surface is in front. Naming one
                    // would be a false statement about what the approval covers.
                    targetPackage = null,
                    selectorHash = null,
                    userVisibleSummary = DEVICE_SCOPE_SUMMARY
                )
            ),
            // The tool's maximum reach: it can read the screen and also tap/type on it. Declaring
            // both is the conservative choice — the approval prompt covers what the tool could do,
            // not what one particular call happens to ask for.
            effects = setOf(
                com.muyuchat.core.agent.contract.AgentEffectKind.DEVICE_ACTION
            )
        )
    }

    override suspend fun execute(
        command: FrozenToolCommand,
        context: AgentToolContext
    ): AgentToolResult =
        runBuiltInTool(command, descriptor, context, requiresReadGrant = false) {
            val action = parseAction(command.normalizedArgumentsJson)
                ?: return@runBuiltInTool AgentToolResults.failure(
                    command,
                    descriptor,
                    "SCREEN_ARGUMENTS_INVALID",
                    "The screen tool needs a supported action and its matching fields."
                )
            val frozenPolicy = taskPolicyForRun?.invoke(context.runId) ?: taskPolicy()
            val isVirtualPreferred = frozenPolicy?.preferVirtualScreen ?: preferVirtual()
            if (isVirtualPreferred == true) {
                val reason = "Background virtual screen selected for this task; " +
                    "use device.virtual_screen or ask the user to switch to the main screen."
                onSurfaceMismatch?.invoke(context.runId, "virtual_screen", reason, true)
                return@runBuiltInTool surfaceMismatchFailure(
                    command = command,
                    descriptor = descriptor,
                    requestedSurface = "virtual_screen",
                    canOfferMainScreenSwitch = true,
                    reason = reason,
                    guiOutcome = GuiActionOutcome.TAKEOVER_REQUIRED.name
                )
            }
            emitLiveScreenFeedback(context.runId, action)
            val outcome = port.actInSession(
                sessionKey = context.runId,
                action = action,
                expectedCondition = derivePostcondition(action),
                isSideEffecting = sideEffectClassifier(action),
                goal = deriveGoal(action)
            )
            when (outcome) {
                is AgentScreenOutcome.Observed -> {
                    val skipImageForFastGui = action is AgentScreenAction.ReadScreen &&
                        if (frozenPolicy != null) {
                            AgentFastGuiPolicy.shouldSkipFallbackScreenshot(outcome.text, frozenPolicy)
                        } else {
                            AgentFastGuiPolicy.shouldSkipFallbackScreenshot(outcome.text)
                        }
                    val image = if (skipImageForFastGui) {
                        null
                    } else {
                        outcome.imageDataUrl?.takeIf { candidate ->
                            // Decide here, not in the envelope builder: a screenshot over the budget would
                            // push the whole observation into MODEL_CAP truncation, which drops the text
                            // too. Dropping just the image keeps the observation readable.
                            AgentToolJson.utf8Size(candidate) <= MAX_IMAGE_DATA_URL_BYTES
                        }
                    }
                    AgentToolResults.success(
                        command = command,
                        descriptor = descriptor,
                        summary = if (image == null) {
                            "Screen captured."
                        } else {
                            "Screen captured with a screenshot."
                        },
                        data = JSONObject().put("text", outcome.text).also { data ->
                            if (image != null) {
                                data.put("imageDataUrl", image)
                            } else if (skipImageForFastGui && outcome.imageDataUrl != null) {
                                data.put("fastGuiTextOnly", true)
                            } else if (outcome.imageDataUrl != null) {
                                data.put("imageDropped", true)
                            }
                            outcome.guiMeta?.let { meta ->
                                data.put("guiOutcome", meta.outcome.name)
                                    .put("guiDirective", meta.directive.name)
                                    .put("noProgressCount", meta.noProgressCount)
                                    .put("cycleDetected", meta.cycleDetected)
                                    .put("pageChanged", meta.pageChanged)
                                    .put("pageSignature", meta.pageSignature)
                                    .put(
                                        "evidenceIndices",
                                        JSONArray().apply { meta.evidenceIndices.forEach(::put) }
                                    )
                            }
                        },
                        // Second safety net: if the persisted envelope is still over its own cap,
                        // the image is the first thing to go.
                        shrink = { data ->
                            if (data.has("imageDataUrl")) {
                                data.remove("imageDataUrl")
                                data.put("imageDropped", true)
                                true
                            } else {
                                false
                            }
                        }
                    )
                }

                AgentScreenOutcome.ServiceDisabled -> AgentToolResults.failure(
                    command,
                    descriptor,
                    AgentScreenErrors.SERVICE_DISABLED,
                    "The accessibility service is not enabled, so the screen cannot be read or " +
                        "operated. Ask the user to enable the MCA accessibility service in settings."
                )

                is AgentScreenOutcome.Failed -> AgentToolResults.failure(
                    command,
                    descriptor,
                    AgentScreenErrors.codeForFailure(outcome.reason),
                    outcome.reason
                )
            }
        }

    private fun emitLiveScreenFeedback(runId: String, action: AgentScreenAction) {
        when (action) {
            is AgentScreenAction.ReadScreen ->
                AgentLiveController.notifyAgentAction(runId, "正在读取屏幕语义树…")
            is AgentScreenAction.ReadScreenshot ->
                AgentLiveController.notifyAgentAction(runId, "正在截取当前屏幕…")
            is AgentScreenAction.Tap -> {
                val label = action.text.takeIf { it.isNotBlank() } ?: "(${action.x}, ${action.y})"
                AgentLiveController.notifyAgentAction(runId, "点击 $label")
                if (action.x >= 0 && action.y >= 0) {
                    AgentLiveController.emitScreenTapHighlight(action.x, action.y, action.text)
                }
            }
            is AgentScreenAction.InputText ->
                AgentLiveController.notifyAgentAction(runId, "正在输入文本…")
            is AgentScreenAction.Scroll -> {
                val dir = if (action.forward) "向下滚动页面" else "向上滚动页面"
                val suffix = action.regionHint?.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()
                AgentLiveController.notifyAgentAction(runId, dir + suffix)
                AgentLiveController.highlightScroll(action.forward)
            }
            is AgentScreenAction.GlobalBack ->
                AgentLiveController.notifyAgentAction(runId, "执行系统返回")
            is AgentScreenAction.GlobalHome ->
                AgentLiveController.notifyAgentAction(runId, "返回手机桌面")
            is AgentScreenAction.LaunchApp ->
                AgentLiveController.notifyAgentAction(runId, "启动应用 ${action.target}")
            is AgentScreenAction.Rejected -> Unit
        }
    }

    private fun parseAction(normalizedArgumentsJson: String): AgentScreenAction? {
        val root = runCatching { JSONObject(normalizedArgumentsJson) }.getOrNull() ?: return null
        return when (val action = root.optString("action").trim().lowercase()) {
            "read" -> AgentScreenAction.ReadScreen
            "screenshot" -> AgentScreenAction.ReadScreenshot
            "tap" -> AgentScreenAction.Tap(
                x = root.optInt("x", -1),
                y = root.optInt("y", -1),
                text = root.optString("text").trim()
            )

            "input" -> AgentScreenAction.InputText(root.optString("text"))
            "scroll" -> parseScroll(root)

            "back" -> AgentScreenAction.GlobalBack
            "home" -> AgentScreenAction.GlobalHome
            // Starting an app is not an accessibility problem: every app publishes a launch intent,
            // so the model names the app instead of hunting for its icon on a home page.
            "launch" -> AgentScreenAction.LaunchApp(root.optString("text").trim())
            else -> {
                if (action.isEmpty()) null else AgentScreenAction.Rejected("unknown action '$action'")
            }
        }.takeIf { it !is AgentScreenAction.Rejected }
    }

    private fun parseScroll(root: JSONObject): AgentScreenAction.Scroll {
        val targetBounds = root.optJSONObject("targetBounds")?.let { obj ->
            val x = obj.optInt("x", -1)
            val y = obj.optInt("y", -1)
            val w = obj.optInt("w", 0)
            val h = obj.optInt("h", 0)
            if (x >= 0 && y >= 0 && w > 0 && h > 0) {
                com.muyuchat.core.dsh.a11y.policy.A11yRect(x, y, w, h)
            } else {
                null
            }
        }
        val regionHint = root.optString("regionHint")
            .ifBlank { root.optString("region") }
            .trim()
            .lowercase()
            .takeIf { it.isNotEmpty() && it.length <= MAX_REGION_HINT_CHARS }
        val containerIndex = if (root.has("containerIndex") && !root.isNull("containerIndex")) {
            root.optInt("containerIndex", -1).takeIf { it >= 0 }
        } else {
            null
        }
        val hintsArray = root.optJSONArray("hints")
        val targetHints = if (hintsArray != null) {
            (0 until minOf(hintsArray.length(), MAX_SCROLL_HINTS)).mapNotNull { idx ->
                hintsArray.optString(idx).trim().takeIf { it.isNotEmpty() && it.length <= MAX_SCROLL_HINT_CHARS }
            }
        } else {
            emptyList()
        }
        return AgentScreenAction.Scroll(
            forward = root.optBoolean("forward", true),
            distance = root.optInt("distance", 0),
            targetBounds = targetBounds,
            regionHint = regionHint,
            containerIndex = containerIndex,
            targetHints = targetHints
        )
    }

    companion object {
        const val TOOL_KEY: String = "device.screen"
        const val MAX_TEXT_CHARS: Int = 4_096

        /**
         * One device-operation token for the whole tool.
         *
         * The per-action detail lives in the frozen arguments the approval binds to, so a second
         * token per action would only add scope versions to migrate; [DEVICE_SCOPE_SUMMARY] is what
         * the user actually reads.
         */
        internal const val DEVICE_OPERATION: String = "screen"

        /** What the approval prompt shows. Deliberately covers the tool's whole reach. */
        internal const val DEVICE_SCOPE_SUMMARY: String =
            "读取或操作当前屏幕（点击、输入、滚动、返回、回到桌面、截图、启动应用）"

        /**
         * Largest screenshot `data:` URL this tool will put in a result.
         *
         * Deliberately well under the 16 KiB model budget: the text half must still fit beside it,
         * and the envelope adds its own keys, so a value near the cap would truncate the whole
         * observation instead of just the image.
         */
        const val MAX_IMAGE_DATA_URL_BYTES: Int = 56_000

        private val SCHEMA_JSON: String = AgentToolJson.canonical(JSONObject()
            .put("type", "object")
            .put("additionalProperties", false)
            .put("required", JSONArray().put("action"))
            .put(
                "properties",
                JSONObject()
                    .put(
                        "action",
                        JSONObject().put("type", "string").put(
                            "enum",
                            JSONArray()
                                .put("read")
                                .put("screenshot")
                                .put("tap")
                                .put("input")
                                .put("scroll")
                                .put("back")
                                .put("home")
                                .put("launch")
                        )
                    )
                    .put("x", JSONObject().put("type", "integer").put("minimum", 0))
                    .put("y", JSONObject().put("type", "integer").put("minimum", 0))
                    .put("text", JSONObject().put("type", "string").put("maxLength", MAX_TEXT_CHARS))
                    .put("forward", JSONObject().put("type", "boolean"))
                    .put("distance", JSONObject().put("type", "integer").put("minimum", 0))
                    .put(
                        "targetBounds",
                        JSONObject()
                            .put("type", "object")
                            .put("additionalProperties", false)
                            .put("required", JSONArray().put("x").put("y").put("w").put("h"))
                            .put(
                                "properties",
                                JSONObject()
                                    .put("x", JSONObject().put("type", "integer").put("minimum", 0))
                                    .put("y", JSONObject().put("type", "integer").put("minimum", 0))
                                    .put("w", JSONObject().put("type", "integer").put("minimum", 1))
                                    .put("h", JSONObject().put("type", "integer").put("minimum", 1))
                            )
                    )
                    .put("regionHint", JSONObject().put("type", "string").put("maxLength", MAX_REGION_HINT_CHARS))
                    .put("containerIndex", JSONObject().put("type", "integer").put("minimum", 0))
                    .put(
                        "hints",
                        JSONObject()
                            .put("type", "array")
                            .put("maxItems", MAX_SCROLL_HINTS)
                            .put(
                                "items",
                                JSONObject().put("type", "string").put("maxLength", MAX_SCROLL_HINT_CHARS)
                            )
                    )
            )
        )

        private const val MAX_REGION_HINT_CHARS: Int = 32
        private const val MAX_SCROLL_HINTS: Int = 12
        private const val MAX_SCROLL_HINT_CHARS: Int = 64

        val DESCRIPTOR: AgentToolDescriptor = AgentToolDescriptor(
            toolKey = TOOL_KEY,
            version = "1",
            displayName = "Phone Screen",
            description = "Read what is on the phone screen and act on it. read returns the visible " +
                "text and controls; screenshot also returns the pixels as a data:image/jpeg;base64 " +
                "URL, for screens with no readable controls (games, self-drawn UI) — it falls back " +
                "to the text when the image is unavailable. tap presses a point (x,y) or a " +
                "control by its text; input types into the focused field; scroll moves a scrollable " +
                "area; back and home press the system actions; launch starts an app by name or " +
                "package id via its launch intent (use this instead of looking for a desktop icon). " +
                "read/tap/input/scroll/back/home need the MCA accessibility service; launch does not. " +
                "Every action is a real interaction with the phone.",
            schemaJson = SCHEMA_JSON,
            schemaHash = AgentToolJson.sha256Hex(SCHEMA_JSON),
            sideEffect = AgentToolSideEffect.EXTERNAL_SIDE_EFFECT,
            dataClass = AgentDataClass.PRIVATE
        )
    }
}

/** Structured Fast GUI 3.0 metadata attached to [AgentScreenOutcome.Observed]. */
data class GuiOutcomeMeta(
    val outcome: GuiActionOutcome,
    val directive: RecoveryDirective,
    val noProgressCount: Int,
    val cycleDetected: Boolean,
    val pageChanged: Boolean,
    val pageSignature: String,
    val evidenceIndices: List<Int>,
    val reason: String
)

/** Outcomes the screen port may report; [Observed] carries the model-facing text. */
sealed interface AgentScreenOutcome {
    /**
     * A successful observation or action.
     *
     * @param text what the model reads. Never blank.
     * @param imageDataUrl a `data:image/jpeg;base64,...` screenshot, when the port could produce one.
     *   Null is normal: the visual half is a best-effort extra, and its absence never turns a
     *   readable screen into a failure.
     */
    data class Observed(
        val text: String,
        val imageDataUrl: String? = null,
        val skipTransitionTracking: Boolean = false,
        val guiMeta: GuiOutcomeMeta? = null
    ) : AgentScreenOutcome
    data object ServiceDisabled : AgentScreenOutcome
    data class Failed(val reason: String) : AgentScreenOutcome
}

/** The one operation set the screen tool can request. */
sealed interface AgentScreenAction {
    /** Text-only observation: the accessibility tree, no pixels. */
    data object ReadScreen : AgentScreenAction

    /**
     * Observation that also needs the pixels.
     *
     * A separate action instead of a `ReadScreen(includeImage)` parameter, because the two requests
     * have different costs and different failure modes: `read` never touches the screenshot path
     * (cheap, always available while the service is bound), while `screenshot` spends a real capture,
     * a PNG write and a JPEG re-encode, and may legitimately fail while the text half still works.
     * Modelling that as its own action keeps the schema enum self-describing (`"action":"screenshot"`),
     * keeps the retry story honest for the model, and leaves `read` byte-identical to before, so no
     * older caller or prompt changes behaviour. The port may still fall back to the text dump — that
     * is a degradation *inside* the action, not a shape change of it.
     */
    data object ReadScreenshot : AgentScreenAction
    data class Tap(val x: Int, val y: Int, val text: String) : AgentScreenAction
    data class InputText(val text: String) : AgentScreenAction
    data class Scroll(
        val forward: Boolean,
        val distance: Int = 0,
        val targetBounds: com.muyuchat.core.dsh.a11y.policy.A11yRect? = null,
        val regionHint: String? = null,
        val containerIndex: Int? = null,
        val targetHints: List<String> = emptyList()
    ) : AgentScreenAction
    data object GlobalBack : AgentScreenAction
    data object GlobalHome : AgentScreenAction

    /**
     * Starts another app by visible name or package id.
     *
     * Resolved through `PackageManager` rather than by finding an icon: on a real device the agent
     * spent its whole turn budget scrolling home-screen pages for an icon that lived in the app
     * drawer, and never started the app at all.
     */
    data class LaunchApp(val target: String) : AgentScreenAction
    data class Rejected(val reason: String) : AgentScreenAction
}

/** Error tokens the tool reports; stable so the model can branch on them. */
object AgentScreenErrors {
    const val SERVICE_DISABLED: String = "SCREEN_SERVICE_DISABLED"
    const val SCREEN_UNAVAILABLE: String = "SCREEN_UNAVAILABLE"

    /** Preserves explicit structured failure reasons without collapsing every error into unavailable. */
    fun codeForFailure(reason: String): String {
        val clean = reason.trim()
        val lower = clean.lowercase()
        return when {
            lower.contains("launch_did_not_change_foreground") -> "LAUNCH_DID_NOT_CHANGE_FOREGROUND"
            lower.contains("invalid_launch_target") -> "INVALID_LAUNCH_TARGET"
            lower.contains("app_not_found") || lower.contains("no launchable") || lower.contains("not installed") ||
                lower.contains("找不到应用") || lower.contains("没有可启动") || lower.contains("未安装") ->
                "APP_NOT_FOUND"
            lower.contains("nothing on this screen can scroll") || lower.contains("no scrollable") ||
                lower.contains("cannot scroll") ->
                "SCROLL_NOT_AVAILABLE"
            lower.contains("permission") || lower.contains("denied") -> "SCREEN_PERMISSION_DENIED"
            lower.contains("timeout") || lower.contains("timed out") -> "SCREEN_TIMEOUT"
            lower.contains("stale") -> "SCREEN_STALE"
            else -> SCREEN_UNAVAILABLE
        }
    }
}

/**
 * Seam between the tool and the accessibility engine.
 *
 * Production forwards to `DshA11yController` through its route table, so there is exactly one
 * implementation of tapping and typing in the app. A JVM test supplies a fake.
 */
fun interface AgentScreenPort {
    suspend fun act(action: AgentScreenAction): AgentScreenOutcome

    suspend fun actInSession(
        sessionKey: String,
        action: AgentScreenAction,
        expectedCondition: ScreenActionCondition?,
        isSideEffecting: Boolean,
        goal: String
    ): AgentScreenOutcome = act(action)

    fun closeSession(sessionKey: String) {}
}

internal fun surfaceMismatchFailure(
    command: FrozenToolCommand,
    descriptor: AgentToolDescriptor,
    requestedSurface: String,
    canOfferMainScreenSwitch: Boolean,
    reason: String,
    guiOutcome: String? = null
): AgentToolResult {
    val data = JSONObject()
        .put("requestedSurface", requestedSurface)
        .put("canOfferMainScreenSwitch", canOfferMainScreenSwitch)
        .put("reason", reason)
        .also { if (guiOutcome != null) it.put("guiOutcome", guiOutcome) }
    val envelope = JSONObject()
        .put("schemaVersion", AgentToolResults.TOOL_RESULT_SCHEMA_VERSION)
        .put("invocationId", command.invocationId)
        .put("toolKey", descriptor.toolKey)
        .put("toolVersion", descriptor.version)
        .put("ok", false)
        .put("status", com.muyuchat.core.agent.contract.AgentToolResultStatus.FAILED.name)
        .put("summary", reason)
        .put("data", data)
        .put("artifactRefs", JSONArray())
        .put("truncated", false)
        .put("errorCode", "EXECUTION_SURFACE_MISMATCH")
        .put("possibleSideEffects", false)
        .put("fullResultRef", JSONObject.NULL)
    return AgentToolResult(
        status = com.muyuchat.core.agent.contract.AgentToolResultStatus.FAILED,
        summary = reason,
        dataJson = AgentToolJson.canonical(envelope),
        artifactIds = emptyList(),
        truncated = false,
        errorCode = "EXECUTION_SURFACE_MISMATCH",
        possibleSideEffects = false,
        fullResultRef = null
    )
}

internal fun derivePostcondition(action: AgentScreenAction): ScreenActionCondition? = when (action) {
    is AgentScreenAction.LaunchApp -> {
        val target = action.target.trim()
        if (target.contains('.') && PACKAGE_NAME_REGEX.matches(target)) {
            ScreenActionCondition.AppForeground(target)
        } else {
            ScreenActionCondition.PageChanged(targetText = null)
        }
    }
    is AgentScreenAction.InputText -> {
        // Privacy: never copy arbitrary user-entered text (secrets, OTPs, passwords) into
        // postcondition objects or logs. Callers needing non-sensitive content checks pass an
        // explicit semantic condition.
        ScreenActionCondition.PageChanged(targetText = null)
    }
    is AgentScreenAction.Tap -> ScreenActionCondition.PageChanged(targetText = null)
    is AgentScreenAction.Scroll -> ScreenActionCondition.PageChanged(targetText = null)
    AgentScreenAction.GlobalBack -> ScreenActionCondition.PageChanged(targetText = null)
    AgentScreenAction.GlobalHome -> ScreenActionCondition.PageChanged(targetText = null)
    AgentScreenAction.ReadScreen,
    AgentScreenAction.ReadScreenshot,
    is AgentScreenAction.Rejected -> null
}

internal fun deriveGoal(action: AgentScreenAction): String = when (action) {
    is AgentScreenAction.LaunchApp -> {
        val target = action.target.trim()
        if (target.isNotEmpty()) "launch app $target" else "launch app"
    }
    is AgentScreenAction.InputText -> {
        if (action.text.isNotEmpty()) "input text (len=${action.text.length})" else "input text"
    }
    is AgentScreenAction.Tap -> {
        val label = action.text.trim().take(MAX_POSTCONDITION_TEXT_CHARS)
        if (label.isNotEmpty()) "tap control: $label" else "tap coordinates (${action.x}, ${action.y})"
    }
    is AgentScreenAction.Scroll -> buildString {
        append(if (action.forward) "scroll down" else "scroll up")
        action.regionHint?.takeIf { it.isNotBlank() }?.let { append(" (").append(it.take(24)).append(')') }
    }
    AgentScreenAction.GlobalBack -> "navigate back"
    AgentScreenAction.GlobalHome -> "navigate home"
    AgentScreenAction.ReadScreen -> "observe screen"
    AgentScreenAction.ReadScreenshot -> "capture screenshot"
    is AgentScreenAction.Rejected -> ""
}

private const val MAX_POSTCONDITION_TEXT_CHARS: Int = 40
private val PACKAGE_NAME_REGEX = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")

internal fun defaultIsSideEffectingAction(action: AgentScreenAction): Boolean = when (action) {
    is AgentScreenAction.Tap -> {
        val lower = action.text.lowercase()
        lower.isNotEmpty() && SIDE_EFFECT_TAP_MARKERS.any { lower.contains(it) }
    }
    else -> false
}

private val SIDE_EFFECT_TAP_MARKERS = listOf(
    "send", "pay", "transfer", "delete", "submit", "confirm", "purchase", "buy",
    "发送", "付款", "支付", "转账", "删除", "提交", "确认", "购买"
)
