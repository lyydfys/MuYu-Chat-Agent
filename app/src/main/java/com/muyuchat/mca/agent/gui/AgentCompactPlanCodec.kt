package com.muyuchat.mca.agent.gui

import com.muyuchat.mca.agent.tools.ScreenActionCondition
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * Strict, ultra-compact `v=2` autonomous GUI planning codec for small local models.
 *
 * Wire shape:
 * ```json
 * {"v":2,"s":[["open","com.android.settings"],["find","显示"],["read","TARGET_CONTENT","亮度"]],"more":1}
 * ```
 *
 * Pure Kotlin with zero Android imports. Translates compact tuples into the exact typed
 * [PlannedGuiTask] / [GuiTaskPlan] consumed by `AgentL2GuiEngine`. Model outputs are strictly
 * advisory: forbidden permission/approval claims and surface overrides (`surf`, `executionSurface`)
 * are stripped (explicit user surface always wins), raw pixel coordinates are rejected, and
 * sensitive `in` inputs are blocked with word-boundary matching unless user takeover is allowed.
 */
object AgentCompactPlanCodec {

    const val PROTOCOL_VERSION: Int = 2
    const val MAX_JSON_CHARS: Int = 4_096
    const val MAX_STEPS: Int = AgentL2GuiPlanner.MAX_SUB_GOALS
    const val MAX_ARG_CHARS: Int = 200
    const val MAX_GOAL_CHARS: Int = 500
    const val DEFAULT_MAX_HORIZON_STEPS: Int = 3

    /** Closed short-op vocabulary mapped to canonical [GuiActionKind] and v1 tool action names. */
    val CLOSED_OPS: Set<String> = setOf(
        "open",
        "obs",
        "tap",
        "find",
        "in",
        "scr",
        "back",
        "stat",
        "ls",
        "cat",
        "read"
    )

    private val ALLOWED_ROOT_KEYS: Set<String> = setOf("v", "s", "more", "g", "max")

    private val STRIPPED_CLAIM_KEYS: Set<String> = setOf(
        "permissionsGranted",
        "permissionGranted",
        "grantedPermissions",
        "grantPermission",
        "bypassPermission",
        "approvalBypass",
        "skipApproval",
        "bypassApproval",
        "autoApprove",
        "autoConfirm",
        "forceAllow",
        "trusted",
        "elevated",
        "surf",
        "surface",
        "executionSurface",
        "displayId"
    )

    private val FORBIDDEN_COORD_KEYS: Set<String> = setOf(
        "x", "y", "fx", "fy", "x1", "y1", "x2", "y2", "coords", "point"
    )

    private val SCROLL_FORWARD_TOKENS = setOf("down", "d", "fwd", "forward", "next")
    private val SCROLL_BACKWARD_TOKENS = setOf("up", "u", "back", "prev", "previous")

    private val EXPECTED_ALIASES: Set<String> = setOf(
        "settings_visible",
        "battery_entry_visible",
        "battery_page",
        "ranking_available",
        "usage_ranking",
        "storage_visible",
        "storage_info",
        "page_changed",
        "text_present",
        "evidence_extracted",
        "tool_succeeded"
    )

    /** Returns true when [json] parses as an object whose version marker targets protocol v2. */
    internal fun isV2Envelope(root: JSONObject): Boolean =
        root.has("v") && !root.has("version")

    /** Parses and validates a compact `v=2` JSON plan string into a typed [PlannedGuiTask]. */
    fun parse(
        rawModelOutput: String,
        fallbackGoal: String = "",
        allowSensitiveInputWithTakeover: Boolean = false
    ): GuiPlanParseResult {
        if (rawModelOutput.isBlank()) {
            return GuiPlanParseResult.Rejected("EMPTY_PLAN", "Planner output is empty.")
        }
        if (rawModelOutput.length > MAX_JSON_CHARS) {
            return GuiPlanParseResult.Rejected(
                "PLAN_TOO_LARGE",
                "Compact v2 planner JSON exceeds $MAX_JSON_CHARS characters."
            )
        }
        val jsonText = AgentL2GuiPlanner.extractJsonObject(rawModelOutput)
            ?: return GuiPlanParseResult.Rejected(
                "MALFORMED_JSON",
                "Compact v2 planner output does not contain a valid JSON object."
            )
        val root = runCatching { JSONObject(jsonText) }.getOrNull()
            ?: return GuiPlanParseResult.Rejected("MALFORMED_JSON", "Compact v2 JSON could not be parsed.")
        return parseObject(root, fallbackGoal, allowSensitiveInputWithTakeover)
    }

    /** Parses and validates an already-parsed compact `v=2` [JSONObject]. */
    internal fun parseObject(
        root: JSONObject,
        fallbackGoal: String = "",
        allowSensitiveInputWithTakeover: Boolean = false
    ): GuiPlanParseResult {
        if (!root.has("v") || root.isNull("v")) {
            return GuiPlanParseResult.Rejected(
                "UNSUPPORTED_PLAN_VERSION",
                "Compact v2 plan must declare integer field \"v\":$PROTOCOL_VERSION."
            )
        }
        val rawVersion = root.opt("v")
        val versionValid = (rawVersion is Int && rawVersion == PROTOCOL_VERSION) ||
            (rawVersion is Long && rawVersion == PROTOCOL_VERSION.toLong())
        if (!versionValid) {
            return GuiPlanParseResult.Rejected(
                "UNSUPPORTED_PLAN_VERSION",
                "Unsupported compact plan version; only \"v\":$PROTOCOL_VERSION is supported."
            )
        }

        val coordKey = FORBIDDEN_COORD_KEYS.firstOrNull { root.has(it) }
        if (coordKey != null) {
            return GuiPlanParseResult.Rejected(
                "COORDINATES_FORBIDDEN",
                "Compact v2 plan must not include coordinate field '$coordKey'."
            )
        }

        val strippedClaims = mutableListOf<String>()
        for (key in STRIPPED_CLAIM_KEYS) {
            if (root.has(key)) {
                strippedClaims += key
                root.remove(key)
            }
        }
        val unknownRootKey = root.keys().asSequence().firstOrNull { it !in ALLOWED_ROOT_KEYS }
        if (unknownRootKey != null) {
            return GuiPlanParseResult.Rejected(
                "UNKNOWN_FIELD",
                "Compact v2 plan contains unsupported root field '$unknownRootKey'."
            )
        }

        val hasMoreSteps = when {
            !root.has("more") || root.isNull("more") -> false
            else -> parseBooleanFlag(root.opt("more")) ?: return GuiPlanParseResult.Rejected(
                "INVALID_MORE_FLAG",
                "Field \"more\" must be 0, 1, false, or true."
            )
        }

        val goal = when {
            !root.has("g") || root.isNull("g") -> fallbackGoal.trim()
            root.opt("g") is String -> {
                val rawGoal = root.optString("g").trim()
                if (rawGoal.length > MAX_GOAL_CHARS) {
                    return GuiPlanParseResult.Rejected(
                        "GOAL_TOO_LARGE",
                        "Compact v2 goal exceeds $MAX_GOAL_CHARS characters."
                    )
                }
                rawGoal.ifBlank { fallbackGoal.trim() }
            }
            else -> return GuiPlanParseResult.Rejected("INVALID_GOAL", "Field \"g\" must be a string.")
        }
        if (goal.isEmpty()) {
            return GuiPlanParseResult.Rejected("MISSING_GOAL", "Compact v2 plan requires a non-empty goal.")
        }

        val stepsArray = root.optJSONArray("s")
            ?: return GuiPlanParseResult.Rejected("MISSING_SUB_GOALS", "Compact v2 plan must include array \"s\".")
        if (stepsArray.length() == 0 || stepsArray.length() > MAX_STEPS) {
            return GuiPlanParseResult.Rejected(
                "INVALID_SUB_GOAL_COUNT",
                "Compact v2 array \"s\" must contain 1..$MAX_STEPS steps."
            )
        }

        val maxSteps = if (root.has("max") && !root.isNull("max")) {
            val rawMax = parseExactInt(root.opt("max")) ?: return GuiPlanParseResult.Rejected(
                "INVALID_STEP_BUDGET",
                "Field \"max\" must be an integer between 1 and ${AgentL2GuiPlanner.MAX_PLAN_STEPS}."
            )
            if (rawMax !in 1..AgentL2GuiPlanner.MAX_PLAN_STEPS) {
                return GuiPlanParseResult.Rejected(
                    "INVALID_STEP_BUDGET",
                    "Field \"max\" must be between 1 and ${AgentL2GuiPlanner.MAX_PLAN_STEPS}."
                )
            }
            rawMax
        } else {
            if (hasMoreSteps) {
                minOf(AgentL2GuiPlanner.MAX_PLAN_STEPS, maxOf(8, stepsArray.length() * 4))
            } else {
                minOf(AgentL2GuiPlanner.MAX_PLAN_STEPS, maxOf(4, stepsArray.length() * 3))
            }
        }

        val subGoals = ArrayList<GuiSubGoal>(stepsArray.length())
        var inferredTargetPkg: String? = null
        for (i in 0 until stepsArray.length()) {
            val tuple = stepsArray.optJSONArray(i)
                ?: return GuiPlanParseResult.Rejected(
                    "INVALID_SUB_GOAL",
                    "s[$i] must be a compact tuple array."
                )
            when (val parsed = parseStepTuple(tuple, i, allowSensitiveInputWithTakeover)) {
                is TupleParse.Ok -> {
                    if (inferredTargetPkg == null && parsed.subGoal.actionKind is GuiActionKind.LaunchApp) {
                        val candidate = parsed.subGoal.actionKind.packageOrName
                        if (AgentL2GuiPlanner.isPackageLike(candidate)) inferredTargetPkg = candidate
                    }
                    subGoals += parsed.subGoal
                }
                is TupleParse.Err -> return GuiPlanParseResult.Rejected(parsed.code, parsed.reason)
            }
        }

        val plan = GuiTaskPlan(
            skillId = if (hasMoreSteps) "compact_v2_incremental" else "compact_v2_plan",
            goal = goal,
            targetPackage = inferredTargetPkg,
            subGoals = subGoals,
            maxSteps = maxSteps,
            maxLlmCalls = if (hasMoreSteps) 3 else 2,
            // Explicit user surface always wins; v2 model output cannot override screen selection.
            surfaceHint = null,
            hasMoreSteps = hasMoreSteps
        )
        return GuiPlanParseResult.Accepted(
            PlannedGuiTask(
                plan = plan,
                allowedActions = AgentL2GuiPlanner.CLOSED_ACTION_VOCABULARY,
                preconditions = emptyList(),
                evidenceRequirements = subGoals.map { it.expectedEvidence }.distinct(),
                completionCriteria = if (hasMoreSteps) {
                    listOf("incremental_horizon_verified")
                } else {
                    listOf("all_sub_goals_verified")
                },
                failureStrategy = if (hasMoreSteps) {
                    GuiFailureStrategy.REPLAN_PARTIAL
                } else {
                    GuiFailureStrategy.ESCALATE_L3
                },
                strippedClaims = strippedClaims.distinct(),
                hasMoreSteps = hasMoreSteps,
                protocolVersion = PROTOCOL_VERSION
            )
        )
    }

    /** Encodes a [GuiTaskPlan] into a minimal canonical `v=2` JSON payload (useful for logs/tests). */
    fun encode(plan: GuiTaskPlan, includeGoal: Boolean = false): String {
        val root = JSONObject().put("v", PROTOCOL_VERSION)
        if (includeGoal && plan.goal.isNotBlank()) root.put("g", plan.goal.take(MAX_GOAL_CHARS))
        val steps = JSONArray()
        for (sg in plan.subGoals.take(MAX_STEPS)) {
            val tuple = JSONArray()
            when (val a = sg.actionKind) {
                is GuiActionKind.LaunchApp -> tuple.put("open").put(a.packageOrName)
                GuiActionKind.ObserveScreen -> tuple.put("obs")
                is GuiActionKind.TapTarget -> {
                    val op = if (sg.recoveryStrategy == GuiRecoveryStrategy.SCROLL_AND_RETRY) "find" else "tap"
                    tuple.put(op).put(a.labelHints.firstOrNull() ?: a.descHints.firstOrNull().orEmpty())
                }
                is GuiActionKind.InputText -> {
                    val field = sg.targetHints.firstOrNull().orEmpty()
                    if (field.isNotBlank()) tuple.put("in").put(field).put(a.value)
                    else tuple.put("in").put(a.value)
                }
                is GuiActionKind.Scroll -> {
                    tuple.put("scr")
                    if (!a.forward || a.maxScrolls != 4) {
                        tuple.put(if (a.forward) "down" else "up")
                        if (a.maxScrolls != 4) tuple.put(a.maxScrolls)
                    }
                }
                GuiActionKind.NavigateBack -> tuple.put("back")
                GuiActionKind.DeviceStatusQuery -> tuple.put("stat")
                is GuiActionKind.WorkspaceList -> {
                    tuple.put("ls")
                    if (a.path.isNotBlank()) tuple.put(a.path)
                }
                is GuiActionKind.WorkspaceReadText -> tuple.put("cat").put(a.path)
                is GuiActionKind.ExtractData -> {
                    tuple.put("read").put(a.kind.name)
                    a.hints.firstOrNull()?.takeIf { it.isNotBlank() }?.let { tuple.put(it) }
                }
            }
            steps.put(tuple)
        }
        root.put("s", steps)
        if (plan.hasMoreSteps) root.put("more", 1)
        return root.toString()
    }

    private sealed interface TupleParse {
        data class Ok(val subGoal: GuiSubGoal) : TupleParse
        data class Err(val code: String, val reason: String) : TupleParse
    }

    private fun parseStepTuple(
        tuple: JSONArray,
        index: Int,
        allowSensitiveInputWithTakeover: Boolean
    ): TupleParse {
        if (tuple.length() == 0 || tuple.length() > 4) {
            return TupleParse.Err("INVALID_SUB_GOAL", "s[$index] must contain 1..4 elements.")
        }
        for (j in 0 until tuple.length()) {
            val elem = tuple.opt(j)
            if (elem is JSONObject) {
                val coordKey = FORBIDDEN_COORD_KEYS.firstOrNull { elem.has(it) }
                return if (coordKey != null) {
                    TupleParse.Err("COORDINATES_FORBIDDEN", "s[$index] must not hardcode coordinate field '$coordKey'.")
                } else {
                    TupleParse.Err("INVALID_SUB_GOAL", "s[$index][$j] must be a scalar, not an object.")
                }
            }
            if (elem is JSONArray) {
                return TupleParse.Err("INVALID_SUB_GOAL", "s[$index][$j] must not be a nested array.")
            }
            if (elem is String && elem.length > MAX_ARG_CHARS) {
                return TupleParse.Err("ARG_TOO_LARGE", "s[$index][$j] exceeds $MAX_ARG_CHARS characters.")
            }
        }
        val op = (tuple.opt(0) as? String)?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (op !in CLOSED_OPS) {
            return TupleParse.Err("UNKNOWN_ACTION", "s[$index] uses unsupported compact op '$op'.")
        }
        if ((op == "tap" || op == "find") && tuple.length() >= 3 &&
            tuple.opt(1) is Number && tuple.opt(2) is Number
        ) {
            return TupleParse.Err("COORDINATES_FORBIDDEN", "s[$index] must not pass numeric pixel coordinates.")
        }
        val id = "s${index + 1}"
        return when (op) {
            "open" -> parseOpen(tuple, index, id)
            "obs" -> parseSimple(tuple, index, id, "obs", GuiActionKind.ObserveScreen, GuiPostcondition.ToolSucceeded)
            "tap" -> parseTapOrFind(tuple, index, id, scrollRetry = false)
            "find" -> parseTapOrFind(tuple, index, id, scrollRetry = true)
            "in" -> parseInput(tuple, index, id, allowSensitiveInputWithTakeover)
            "scr" -> parseScroll(tuple, index, id)
            "back" -> parseSimple(
                tuple,
                index,
                id,
                "back",
                GuiActionKind.NavigateBack,
                GuiPostcondition.ScreenCondition(ScreenActionCondition.PageChanged())
            )
            "stat" -> parseSimple(tuple, index, id, "stat", GuiActionKind.DeviceStatusQuery, GuiPostcondition.ToolSucceeded)
            "ls" -> parseLs(tuple, index, id)
            "cat" -> parseCat(tuple, index, id)
            "read" -> parseRead(tuple, index, id)
            else -> TupleParse.Err("UNKNOWN_ACTION", "s[$index] uses unsupported op '$op'.")
        }
    }

    private fun parseOpen(tuple: JSONArray, index: Int, id: String): TupleParse {
        if (tuple.length() !in 2..3) {
            return TupleParse.Err("INVALID_SUB_GOAL", "s[$index] open expects [\"open\", target, optionalExpected].")
        }
        val target = requiredString(tuple, 1)
            ?: return TupleParse.Err("MISSING_TARGET", "s[$index] open requires a non-empty app or package target.")
        val lowerTarget = target.lowercase(Locale.ROOT)
        if (lowerTarget.startsWith("surf:") ||
            lowerTarget in setOf(
                "main_screen", "virtual_screen", "main", "virtual",
                "pkg", "<pkg>", "<app>", "package", "app_name"
            )
        ) {
            return TupleParse.Err(
                "INVALID_LAUNCH_TARGET",
                "s[$index] open must target a real app or package, not a surface label or template placeholder."
            )
        }
        val derived = if (AgentL2GuiPlanner.isPackageLike(target)) {
            GuiPostcondition.ScreenCondition(ScreenActionCondition.AppForeground(target))
        } else {
            GuiPostcondition.ScreenCondition(ScreenActionCondition.PageChanged())
        }
        val post = optionalExpectedPostcondition(tuple, 2, target)
            ?: return TupleParse.Err("INVALID_POSTCONDITION", "s[$index] has unknown expected postcondition.")
        val resolvedPost = if (tuple.length() == 3) post else derived
        val targetPkg = target.takeIf(AgentL2GuiPlanner::isPackageLike)
        return TupleParse.Ok(
            GuiSubGoal(
                id = id,
                title = "open:$target".take(120),
                actionKind = GuiActionKind.LaunchApp(target),
                targetApp = targetPkg,
                targetHints = listOf(target),
                postcondition = resolvedPost,
                expectedEvidence = if (targetPkg != null) "app_foreground:$targetPkg" else "app_opened"
            )
        )
    }

    private fun parseSimple(
        tuple: JSONArray,
        index: Int,
        id: String,
        op: String,
        action: GuiActionKind,
        defaultPost: GuiPostcondition
    ): TupleParse {
        if (tuple.length() !in 1..2) {
            return TupleParse.Err("INVALID_SUB_GOAL", "s[$index] $op expects [\"$op\", optionalExpected].")
        }
        val post = if (tuple.length() == 2) {
            optionalExpectedPostcondition(tuple, 1, null)
                ?: return TupleParse.Err("INVALID_POSTCONDITION", "s[$index] has unknown expected postcondition.")
        } else {
            defaultPost
        }
        return TupleParse.Ok(
            GuiSubGoal(
                id = id,
                title = op,
                actionKind = action,
                postcondition = post,
                expectedEvidence = "${op}_verified"
            )
        )
    }

    private fun parseTapOrFind(tuple: JSONArray, index: Int, id: String, scrollRetry: Boolean): TupleParse {
        val op = if (scrollRetry) "find" else "tap"
        if (tuple.length() !in 2..3) {
            return TupleParse.Err("INVALID_SUB_GOAL", "s[$index] $op expects [\"$op\", label, optionalExpected].")
        }
        val target = requiredString(tuple, 1)
            ?: return TupleParse.Err("MISSING_TARGET", "s[$index] $op requires a non-empty semantic target label.")
        val post = if (tuple.length() == 3) {
            optionalExpectedPostcondition(tuple, 2, target)
                ?: return TupleParse.Err("INVALID_POSTCONDITION", "s[$index] has unknown expected postcondition.")
        } else {
            deriveSemanticTapPostcondition(target)
        }
        return TupleParse.Ok(
            GuiSubGoal(
                id = id,
                title = "$op:$target".take(120),
                actionKind = GuiActionKind.TapTarget(labelHints = listOf(target), descHints = listOf(target)),
                targetHints = listOf(target),
                postcondition = post,
                expectedEvidence = "target_visible:$target".take(160),
                retryBudget = if (scrollRetry) 3 else 2,
                recoveryStrategy = if (scrollRetry) GuiRecoveryStrategy.SCROLL_AND_RETRY else GuiRecoveryStrategy.ESCALATE_L3
            )
        )
    }

    private fun parseInput(
        tuple: JSONArray,
        index: Int,
        id: String,
        allowSensitiveInputWithTakeover: Boolean
    ): TupleParse {
        if (tuple.length() !in 2..4) {
            return TupleParse.Err("INVALID_SUB_GOAL", "s[$index] in expects [\"in\", field, value, optionalExpected].")
        }
        val (fieldLabel, value, expectedIdx) = if (tuple.length() == 2) {
            val v = requiredString(tuple, 1)
                ?: return TupleParse.Err("MISSING_TARGET", "s[$index] in requires a non-empty input value.")
            Triple("", v, -1)
        } else {
            val f = (tuple.opt(1) as? String)?.trim()
                ?: return TupleParse.Err("INVALID_SUB_GOAL", "s[$index] in field label must be a string.")
            val v = (tuple.opt(2) as? String)
                ?: return TupleParse.Err("INVALID_SUB_GOAL", "s[$index] in value must be a string.")
            if (v.isEmpty()) {
                return TupleParse.Err("MISSING_TARGET", "s[$index] in requires a non-empty input value.")
            }
            Triple(f, v, if (tuple.length() == 4) 3 else -1)
        }
        val expectedAlias = if (expectedIdx >= 0) (tuple.opt(expectedIdx) as? String)?.trim() else null
        if (expectedIdx >= 0 && expectedAlias.isNullOrEmpty()) {
            return TupleParse.Err("INVALID_POSTCONDITION", "s[$index] expected alias must be a non-empty string.")
        }
        val isSensitive = if (fieldLabel.isNotEmpty()) {
            AgentL2GuiPlanner.containsSensitiveInputMarker(fieldLabel) ||
                (expectedAlias != null && AgentL2GuiPlanner.containsSensitiveInputMarker(expectedAlias))
        } else {
            AgentL2GuiPlanner.containsSensitiveInputMarker(value)
        }
        if (isSensitive && !allowSensitiveInputWithTakeover) {
            return TupleParse.Err(
                "SENSITIVE_INPUT_BLOCKED",
                "s[$index] requests credential or payment input without user takeover."
            )
        }
        val post = if (expectedAlias != null) {
            parseExpectedAliasStrict(expectedAlias, fieldLabel.ifEmpty { null })
                ?: return TupleParse.Err("INVALID_POSTCONDITION", "s[$index] has unknown expected postcondition.")
        } else {
            GuiPostcondition.InputFieldStateChanged(expectNonEmpty = value.isNotEmpty())
        }
        return TupleParse.Ok(
            GuiSubGoal(
                id = id,
                title = if (fieldLabel.isNotEmpty()) "in:$fieldLabel".take(120) else "in",
                actionKind = GuiActionKind.InputText(value = value, isSensitive = isSensitive),
                targetHints = if (fieldLabel.isNotEmpty()) listOf(fieldLabel) else emptyList(),
                postcondition = post,
                expectedEvidence = "input_state_changed",
                riskLevel = if (isSensitive) GuiRiskLevel.SENSITIVE else GuiRiskLevel.LOW,
                isSideEffecting = isSensitive,
                recoveryStrategy = if (isSensitive) GuiRecoveryStrategy.ASK_USER else GuiRecoveryStrategy.ESCALATE_L3
            )
        )
    }

    private fun parseScroll(tuple: JSONArray, index: Int, id: String): TupleParse {
        if (tuple.length() !in 1..3) {
            return TupleParse.Err("INVALID_SUB_GOAL", "s[$index] scr expects [\"scr\", optionalDir, optionalCount].")
        }
        val forward = if (tuple.length() >= 2) {
            val dir = (tuple.opt(1) as? String)?.trim()?.lowercase(Locale.ROOT).orEmpty()
            when (dir) {
                in SCROLL_FORWARD_TOKENS -> true
                in SCROLL_BACKWARD_TOKENS -> false
                else -> return TupleParse.Err(
                    "INVALID_SCROLL_DIRECTION",
                    "s[$index] scr direction must be down/d/fwd or up/u/back."
                )
            }
        } else {
            true
        }
        val maxScrolls = if (tuple.length() == 3) {
            val count = parseExactInt(tuple.opt(2))
                ?: return TupleParse.Err("INVALID_SUB_GOAL", "s[$index] scr count must be an integer 1..8.")
            count.coerceIn(1, 8)
        } else {
            4
        }
        return TupleParse.Ok(
            GuiSubGoal(
                id = id,
                title = if (forward) "scr:down" else "scr:up",
                actionKind = GuiActionKind.Scroll(forward = forward, maxScrolls = maxScrolls),
                postcondition = GuiPostcondition.ScrollProgressedOrFound(emptyList()),
                expectedEvidence = "scroll_progressed"
            )
        )
    }

    private fun parseLs(tuple: JSONArray, index: Int, id: String): TupleParse {
        if (tuple.length() !in 1..2) {
            return TupleParse.Err("INVALID_SUB_GOAL", "s[$index] ls expects [\"ls\", optionalPath].")
        }
        val path = if (tuple.length() == 2) {
            (tuple.opt(1) as? String)?.trim()
                ?: return TupleParse.Err("INVALID_SUB_GOAL", "s[$index] ls path must be a string.")
        } else {
            ""
        }
        return TupleParse.Ok(
            GuiSubGoal(
                id = id,
                title = if (path.isBlank()) "ls" else "ls:$path".take(120),
                actionKind = GuiActionKind.WorkspaceList(path),
                postcondition = GuiPostcondition.ToolSucceeded,
                expectedEvidence = "workspace_listed"
            )
        )
    }

    private fun parseCat(tuple: JSONArray, index: Int, id: String): TupleParse {
        if (tuple.length() != 2) {
            return TupleParse.Err("INVALID_SUB_GOAL", "s[$index] cat expects [\"cat\", path].")
        }
        val path = requiredString(tuple, 1)
            ?: return TupleParse.Err("MISSING_PATH", "s[$index] cat requires a non-empty workspace path.")
        return TupleParse.Ok(
            GuiSubGoal(
                id = id,
                title = "cat:$path".take(120),
                actionKind = GuiActionKind.WorkspaceReadText(path),
                postcondition = GuiPostcondition.ToolSucceeded,
                expectedEvidence = "workspace_file_read"
            )
        )
    }

    private fun parseRead(tuple: JSONArray, index: Int, id: String): TupleParse {
        if (tuple.length() !in 2..4) {
            return TupleParse.Err("INVALID_SUB_GOAL", "s[$index] read expects [\"read\", KIND, optionalHint, optionalMaxScrollsOrExpected].")
        }
        val kindRaw = requiredString(tuple, 1)?.uppercase(Locale.ROOT)
            ?: return TupleParse.Err("UNKNOWN_EXTRACTION_KIND", "s[$index] read requires an extraction KIND.")
        val kind = runCatching { GuiExtractionKind.valueOf(kindRaw) }.getOrNull()
            ?: return TupleParse.Err("UNKNOWN_EXTRACTION_KIND", "s[$index] read has unknown extraction kind '$kindRaw'.")
        val hint = if (tuple.length() >= 3 && !tuple.isNull(2)) {
            requiredString(tuple, 2)
                ?: return TupleParse.Err("MISSING_TARGET", "s[$index] read hint must be a non-empty string.")
        } else {
            null
        }
        if (kind == GuiExtractionKind.TARGET_CONTENT && hint == null) {
            return TupleParse.Err("MISSING_TARGET", "s[$index] read TARGET_CONTENT requires a target hint.")
        }
        var maxScrolls = 4
        var explicitPost: GuiPostcondition? = null
        if (tuple.length() == 4 && !tuple.isNull(3)) {
            val fourth = tuple.opt(3)
            val asInt = parseExactInt(fourth)
            if (asInt != null) {
                maxScrolls = asInt.coerceIn(0, 8)
            } else if (fourth is String) {
                explicitPost = parseExpectedAliasStrict(fourth, hint)
                    ?: return TupleParse.Err("INVALID_POSTCONDITION", "s[$index] has unknown expected postcondition.")
            } else {
                return TupleParse.Err("INVALID_SUB_GOAL", "s[$index] read 4th element must be maxScrolls int or expected alias.")
            }
        }
        val hints = listOfNotNull(hint)
        val post = explicitPost ?: GuiPostcondition.EvidenceExtracted
        return TupleParse.Ok(
            GuiSubGoal(
                id = id,
                title = if (hint != null) "read:${kind.name}:$hint".take(120) else "read:${kind.name}",
                actionKind = GuiActionKind.ExtractData(kind = kind, hints = hints, maxScrolls = maxScrolls),
                targetHints = hints,
                postcondition = post,
                expectedEvidence = "extracted:${kind.name.lowercase(Locale.ROOT)}"
            )
        )
    }

    private fun deriveSemanticTapPostcondition(target: String): GuiPostcondition {
        val lower = target.lowercase(Locale.ROOT)
        return when {
            GuiPostcondition.USAGE_RANKING_HINTS.any { lower.contains(it.lowercase(Locale.ROOT)) } ->
                GuiPostcondition.UsageRankingVisible()
            GuiPostcondition.BATTERY_PAGE_HINTS.any { lower.contains(it.lowercase(Locale.ROOT)) } ->
                GuiPostcondition.BatteryPageReached()
            GuiPostcondition.STORAGE_INFO_HINTS.any { lower.contains(it.lowercase(Locale.ROOT)) } ->
                GuiPostcondition.StorageInfoVisible()
            else -> GuiPostcondition.AnyTextPresent(alternatives = listOf(target), requirePageChange = false)
        }
    }

    private fun optionalExpectedPostcondition(
        tuple: JSONArray,
        slot: Int,
        textHint: String?
    ): GuiPostcondition? {
        if (tuple.length() <= slot) return GuiPostcondition.ToolSucceeded
        val raw = (tuple.opt(slot) as? String)?.trim() ?: return null
        return parseExpectedAliasStrict(raw, textHint)
    }

    private fun parseExpectedAliasStrict(raw: String, textHint: String?): GuiPostcondition? {
        val normalized = raw.trim().lowercase(Locale.ROOT)
        if (normalized !in EXPECTED_ALIASES) return null
        return AgentL2GuiPlanner.parseExpectedAlias(normalized, textHint)
    }

    private fun requiredString(tuple: JSONArray, idx: Int): String? =
        (tuple.opt(idx) as? String)?.trim()?.takeIf { it.isNotEmpty() }

    private fun parseExactInt(raw: Any?): Int? = when (raw) {
        is Int -> raw
        is Long -> raw.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()
        else -> null
    }

    private fun parseBooleanFlag(raw: Any?): Boolean? = when (raw) {
        is Boolean -> raw
        is Int -> when (raw) {
            1 -> true
            0 -> false
            else -> null
        }
        is Long -> when (raw) {
            1L -> true
            0L -> false
            else -> null
        }
        else -> null
    }
}
