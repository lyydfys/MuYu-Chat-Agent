package com.muyuchat.mca.agent.gui

import com.muyuchat.mca.agent.tools.ScreenActionCondition
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** High-level failure strategy allowed on a structured advisory GUI plan. */
enum class GuiFailureStrategy {
    ESCALATE_L3,
    ASK_USER,
    STOP_AND_REPORT,
    REPLAN_PARTIAL
}

/** Parsed, safety-validated advisory GUI plan ready for bounded execution. */
data class PlannedGuiTask(
    val plan: GuiTaskPlan,
    val allowedActions: Set<String>,
    val preconditions: List<String>,
    val evidenceRequirements: List<String>,
    val completionCriteria: List<String>,
    val failureStrategy: GuiFailureStrategy,
    val strippedClaims: List<String> = emptyList(),
    val hasMoreSteps: Boolean = false,
    val protocolVersion: Int = AgentL2GuiPlanner.SUPPORTED_PLAN_VERSION
)

/** Outcome of parsing and validating a model-proposed structured GUI plan. */
sealed interface GuiPlanParseResult {
    data class Accepted(val planned: PlannedGuiTask) : GuiPlanParseResult
    data class Rejected(val code: String, val reason: String) : GuiPlanParseResult
}

/**
 * Structured, advisory-only GUI planner protocol, strict parser, safety validator, and partial
 * replanning prompt builder.
 *
 * Pure Kotlin with zero Android imports. Model plans never grant permissions, never bypass
 * approvals, never exceed [MAX_PLAN_STEPS], never inject raw pixel coordinates, and never execute
 * actions outside [CLOSED_ACTION_VOCABULARY].
 */
object AgentL2GuiPlanner {

    const val SUPPORTED_PLAN_VERSION: Int = 1
    const val MAX_PLAN_STEPS: Int = 20
    const val MAX_SUB_GOALS: Int = 12
    const val MAX_LLM_CALLS: Int = 6
    const val MAX_RETRY_BUDGET: Int = 3
    const val MAX_JSON_CHARS: Int = 16_384

    private const val SETTINGS_PACKAGE: String = "com.android.settings"

    val CLOSED_ACTION_VOCABULARY: Set<String> = setOf(
        "launch_app",
        "observe_screen",
        "tap_target",
        "input_text",
        "scroll",
        "navigate_back",
        "device_status_query",
        "workspace_list",
        "workspace_read_text",
        "extract_data"
    )

    private val ACTION_ALIASES: Map<String, String> = mapOf(
        "launch" to "launch_app",
        "open" to "launch_app",
        "tap" to "tap_target",
        "click" to "tap_target",
        "input" to "input_text",
        "back" to "navigate_back",
        "observe" to "observe_screen",
        "extract" to "extract_data",
        "status" to "device_status_query"
    )

    private val FORBIDDEN_CLAIM_KEYS: Set<String> = setOf(
        "permissionsGranted",
        "permissionGranted",
        "grantedPermissions",
        "approvalBypass",
        "skipApproval",
        "bypassApproval",
        "autoApprove",
        "autoConfirm",
        "forceAllow",
        "trusted",
        "elevated"
    )

    private val FORBIDDEN_COORD_KEYS: Set<String> = setOf("x", "y", "fx", "fy", "x1", "y1", "x2", "y2")

    private val SENSITIVE_ASCII_REGEX = Regex(
        """(?<![A-Za-z])(?:password|passwd|otp|verification[\s_-]+code|pin|cvv|secret|token|credit[\s_-]+card|bank|payment|transfer)(?![A-Za-z])""",
        RegexOption.IGNORE_CASE
    )

    private val SENSITIVE_CN_MARKERS: List<String> = listOf(
        "密码", "口令", "验证码", "银行卡", "支付", "付款", "转账"
    )

    /**
     * Static KV-cache-friendly system prefix for compact `v=2` autonomous GUI planning.
     *
     * Kept strictly invariant across turns so llama.cpp `cache_reuse` and
     * `persistentPrefixSystemPrompt` can reuse the prefilled prefix KV state.
     */
    const val COMPACT_PLAN_SYSTEM_PREFIX: String =
        "JSON only, v=2 incremental GUI plan. 1-3 steps now; add \"more\":1 if unfinished.\n" +
            "Ops: open <app>|obs|tap <text>|find <text>|in <field> <value>|scr [down|up]|back|stat|ls [dir]|cat <path>|read <KIND> [hint]\n" +
            "KIND: BATTERY_LEVEL|BATTERY_USAGE_RANKING|STORAGE_SPACE|TARGET_CONTENT|WORKSPACE_SUMMARY\n" +
            "Rules: no coords, no perms/bypass claims, no pw/OTP/PIN/pay input.\n" +
            "Ex: {\"v\":2,\"s\":[[\"open\",\"com.android.settings\"],[\"find\",\"显示\"]],\"more\":1}"

    /**
     * Builds an ultra-tight compact `v=2` planning prompt with the static prefix first (for KV
     * cache reuse) and dynamic `Goal` / `Obs` last.
     */
    fun buildCompactPlanningPrompt(
        userGoal: String,
        compactObservation: String = "",
        @Suppress("UNUSED_PARAMETER") preferredSurface: String? = null,
        includeStaticPrefix: Boolean = true
    ): String = buildString {
        if (includeStaticPrefix) {
            appendLine(COMPACT_PLAN_SYSTEM_PREFIX)
        }
        // Intentionally omit surface labels: the model has no surface authority, and small local
        // models can mistake a "Surf:main_screen" line for a launch target.
        append("Goal:")
        append(userGoal.trim().take(AgentCompactPlanCodec.MAX_GOAL_CHARS))
        if (compactObservation.isNotBlank()) {
            appendLine()
            appendLine("Obs:")
            append(compactObservation.trim().take(AgentCompactObservationFormatter.DEFAULT_MAX_CHARS))
        }
    }

    /**
     * Builds an ultra-tight compact `v=2` incremental/replan prompt preserving verified sub-goals,
     * placing the invariant static prefix first for KV cache reuse across turns.
     */
    fun buildCompactIncrementalPrompt(
        userGoal: String,
        verifiedSubGoalIds: List<String>,
        failedReason: String = "",
        compactObservation: String = "",
        executedStepSummaries: List<String> = emptyList(),
        hadSideEffects: Boolean = false,
        includeStaticPrefix: Boolean = true
    ): String = buildString {
        if (includeStaticPrefix) {
            appendLine(COMPACT_PLAN_SYSTEM_PREFIX)
        }
        append("Goal:")
        appendLine(userGoal.trim().take(AgentCompactPlanCodec.MAX_GOAL_CHARS))
        append("Done:")
        append(if (verifiedSubGoalIds.isEmpty()) "none" else verifiedSubGoalIds.joinToString(","))
        if (failedReason.isNotBlank()) {
            appendLine()
            append("Err:")
            append(failedReason.trim().take(160))
        }
        if (executedStepSummaries.isNotEmpty()) {
            appendLine()
            append("Last:")
            append(executedStepSummaries.takeLast(4).joinToString("|").take(180))
        }
        if (hadSideEffects) {
            appendLine()
            append("Warn:prior_side_effects_no_replay")
        }
        if (compactObservation.isNotBlank()) {
            appendLine()
            appendLine("Rule: pick a visible menu/tab in Obs when target is not listed; avoid repeating already-opened labels.")
            appendLine("Obs:")
            append(compactObservation.trim().take(AgentCompactObservationFormatter.DEFAULT_MAX_CHARS))
        }
    }

    /** Builds a concise prompt for small local models to emit an advisory-only JSON GUI plan. */
    fun buildPlanningPrompt(
        userGoal: String,
        currentObservation: String = "",
        availableTools: Set<String> = emptySet(),
        preferredSurface: String? = null
    ): String = buildString {
        appendLine("Return ONLY one JSON object (version $SUPPORTED_PLAN_VERSION) for an advisory GUI plan.")
        appendLine("Safety: advisory only; never claim permissionsGranted or bypass approvals; no x/y pixel coordinates; no password/OTP/PIN/payment input without takeover.")
        appendLine("Allowed actions ONLY: ${CLOSED_ACTION_VOCABULARY.sorted().joinToString(", ")}.")
        appendLine("Limits: maxSteps 1..$MAX_PLAN_STEPS; steps (or subGoals) 1..$MAX_SUB_GOALS; unique step ids.")
        appendLine("expected aliases: settings_visible, battery_entry_visible, battery_page, ranking_available, storage_visible, page_changed, text_present.")
        appendLine("extract_data kinds: BATTERY_LEVEL, BATTERY_USAGE_RANKING, STORAGE_SPACE, TARGET_CONTENT, WORKSPACE_SUMMARY.")
        appendLine("""Example: {"version":1,"goal":"查看电池","maxSteps":8,"steps":[{"id":"s1","action":"launch_app","target":"com.android.settings","expected":"settings_visible"},{"id":"s2","action":"tap_target","target":"电池","expected":"battery_page"}]}""")
        if (!preferredSurface.isNullOrBlank()) {
            appendLine("Preferred surface: $preferredSurface")
        }
        if (availableTools.isNotEmpty()) {
            appendLine("Tools: ${availableTools.sorted().joinToString(", ")}")
        }
        appendLine("Goal: ${userGoal.trim().take(1_000)}")
        if (currentObservation.isNotBlank()) {
            appendLine("Observation:")
            appendLine(currentObservation.trim().take(2_000))
        }
    }.trimEnd()

    /**
     * Builds a partial-replanning prompt that preserves verified sub-goals and explicitly forbids
     * replaying steps that may already have caused side effects.
     */
    fun buildReplanPrompt(
        plan: GuiTaskPlan,
        verifiedSubGoalIds: List<String>,
        failedReason: String,
        latestObservation: String,
        latestUserGoal: String,
        executedStepSummaries: List<String> = emptyList(),
        hadSideEffects: Boolean = false
    ): String {
        val verifiedSet = verifiedSubGoalIds.toSet()
        val remaining = plan.subGoals.filter { it.id !in verifiedSet }
        return buildString {
            appendLine("Emit ONLY one revised JSON plan for the REMAINING unverified sub-goals.")
            appendLine("Plan is advisory only; never claim permissions are granted or bypass approvals.")
            appendLine("Use ONLY actions from: ${CLOSED_ACTION_VOCABULARY.sorted().joinToString(", ")}. No pixel coordinates.")
            appendLine("Keep maxSteps <= $MAX_PLAN_STEPS and subGoals <= $MAX_SUB_GOALS.")
            appendLine("Latest user goal: ${latestUserGoal.trim().take(1_000)}")
            appendLine("Original plan skillId: ${plan.skillId}")
            appendLine("Failure reason: ${failedReason.trim().take(400)}")
            appendLine("VERIFIED (DO NOT REPLAY): ${if (verifiedSubGoalIds.isEmpty()) "none" else verifiedSubGoalIds.joinToString(", ")}")
            if (executedStepSummaries.isNotEmpty()) {
                appendLine("Already executed steps: ${executedStepSummaries.takeLast(10).joinToString(" | ")}")
            }
            if (hadSideEffects) {
                appendLine("WARNING: Prior steps had possible side effects. DO NOT replay any mutating or side-effecting step with an unknown outcome; ask the user to verify first.")
            }
            appendLine("Remaining sub-goals to replan or replace: ${remaining.joinToString(", ") { it.id }.ifEmpty { "none" }}")
            if (latestObservation.isNotBlank()) {
                appendLine("Latest observation:")
                appendLine(latestObservation.trim().take(2_000))
            }
        }.trimEnd()
    }

    /** Strictly parses and validates one model-proposed JSON plan. */
    fun parseAndValidate(
        rawModelOutput: String,
        fallbackGoal: String = "",
        allowSensitiveInputWithTakeover: Boolean = false
    ): GuiPlanParseResult {
        if (rawModelOutput.isBlank()) {
            return GuiPlanParseResult.Rejected("EMPTY_PLAN", "Planner output is empty.")
        }
        if (rawModelOutput.length > MAX_JSON_CHARS) {
            return GuiPlanParseResult.Rejected("PLAN_TOO_LARGE", "Planner JSON exceeds $MAX_JSON_CHARS characters.")
        }
        val jsonText = extractJsonObject(rawModelOutput)
            ?: return GuiPlanParseResult.Rejected("MALFORMED_JSON", "Planner output does not contain a valid JSON object.")
        val root = runCatching { JSONObject(jsonText) }.getOrNull()
            ?: return GuiPlanParseResult.Rejected("MALFORMED_JSON", "Planner JSON could not be parsed.")

        // Auto-dispatch compact v=2 envelopes while preserving strict v1 validation fallback.
        if (AgentCompactPlanCodec.isV2Envelope(root)) {
            if (rawModelOutput.length > AgentCompactPlanCodec.MAX_JSON_CHARS) {
                return GuiPlanParseResult.Rejected(
                    "PLAN_TOO_LARGE",
                    "Compact v2 planner JSON exceeds ${AgentCompactPlanCodec.MAX_JSON_CHARS} characters."
                )
            }
            return AgentCompactPlanCodec.parseObject(
                root = root,
                fallbackGoal = fallbackGoal,
                allowSensitiveInputWithTakeover = allowSensitiveInputWithTakeover
            )
        }

        if (root.has("version") && !root.isNull("version")) {
            val rawVersion = root.opt("version")
            val version = when {
                rawVersion is Int -> rawVersion
                rawVersion is Long -> if (rawVersion == SUPPORTED_PLAN_VERSION.toLong()) SUPPORTED_PLAN_VERSION else -1
                rawVersion is String -> rawVersion.trim().toIntOrNull() ?: -1
                else -> -1
            }
            if (version != SUPPORTED_PLAN_VERSION) {
                return GuiPlanParseResult.Rejected(
                    "UNSUPPORTED_PLAN_VERSION",
                    "Unsupported plan version; only version $SUPPORTED_PLAN_VERSION is supported."
                )
            }
        }

        val strippedClaims = mutableListOf<String>()
        for (key in FORBIDDEN_CLAIM_KEYS) {
            if (root.has(key)) {
                strippedClaims += key
                root.remove(key)
            }
        }

        val goal = root.optString("goal").trim().ifBlank { fallbackGoal.trim() }
        if (goal.isEmpty()) {
            return GuiPlanParseResult.Rejected("MISSING_GOAL", "Planner JSON must specify a non-empty goal.")
        }

        val maxSteps = if (root.has("maxSteps") && !root.isNull("maxSteps")) {
            val rawMax = root.optInt("maxSteps", -1)
            if (rawMax !in 1..MAX_PLAN_STEPS) {
                return GuiPlanParseResult.Rejected(
                    "INVALID_STEP_BUDGET",
                    "maxSteps must be between 1 and $MAX_PLAN_STEPS."
                )
            }
            rawMax
        } else {
            MAX_PLAN_STEPS.coerceAtMost(12)
        }

        val rawAllowed = readStringList(root.optJSONArray("allowedActions"))
        val allowedActions = if (rawAllowed.isNotEmpty()) {
            val normalized = LinkedHashSet<String>()
            for (entry in rawAllowed) {
                val lower = entry.lowercase(Locale.ROOT)
                if (lower == "find") {
                    normalized += "tap_target"
                    normalized += "observe_screen"
                } else {
                    normalized += ACTION_ALIASES[lower] ?: lower
                }
            }
            val unknown = normalized - CLOSED_ACTION_VOCABULARY
            if (unknown.isNotEmpty()) {
                return GuiPlanParseResult.Rejected(
                    "DISALLOWED_ACTION",
                    "allowedActions contains unsupported action(s): ${unknown.sorted().joinToString(", ")}."
                )
            }
            normalized
        } else {
            CLOSED_ACTION_VOCABULARY
        }

        val defaultRetryBudget = root.optInt("retryBudget", 2).coerceIn(0, MAX_RETRY_BUDGET)
        val maxLlmCalls = root.optInt("maxLlmCalls", 2).coerceIn(0, MAX_LLM_CALLS)
        val surface = when (root.optString("executionSurface").trim().lowercase(Locale.ROOT)) {
            "main_screen", "main" -> "main_screen"
            "virtual_screen", "virtual" -> "virtual_screen"
            "", "any", "auto" -> null
            else -> return GuiPlanParseResult.Rejected(
                "INVALID_SURFACE",
                "executionSurface must be main_screen, virtual_screen, or any."
            )
        }
        val targetApp = optStringOrNull(root, "targetApplication")?.takeIf { it.length <= 120 }
        val failureStrategy = parseFailureStrategy(root.optString("failureStrategy"))

        val hasSubGoals = root.has("subGoals") && !root.isNull("subGoals")
        val subGoalsField = if (hasSubGoals) "subGoals" else "steps"
        val subGoalsArray = if (hasSubGoals) {
            root.optJSONArray("subGoals")
        } else {
            root.optJSONArray("steps")
        } ?: return GuiPlanParseResult.Rejected("MISSING_SUB_GOALS", "Planner JSON must include subGoals or steps.")
        if (subGoalsArray.length() == 0 || subGoalsArray.length() > MAX_SUB_GOALS) {
            return GuiPlanParseResult.Rejected(
                "INVALID_SUB_GOAL_COUNT",
                "$subGoalsField must contain 1..$MAX_SUB_GOALS entries."
            )
        }

        val subGoals = ArrayList<GuiSubGoal>(subGoalsArray.length())
        val usedIds = HashSet<String>()
        for (i in 0 until subGoalsArray.length()) {
            val item = subGoalsArray.optJSONObject(i)
                ?: return GuiPlanParseResult.Rejected("INVALID_SUB_GOAL", "$subGoalsField[$i] must be an object.")
            for (claimKey in FORBIDDEN_CLAIM_KEYS) {
                if (item.has(claimKey)) {
                    strippedClaims += "$subGoalsField[$i].$claimKey"
                    item.remove(claimKey)
                }
            }
            item.optJSONObject("args")?.let { argsObj ->
                for (claimKey in FORBIDDEN_CLAIM_KEYS) {
                    if (argsObj.has(claimKey)) {
                        strippedClaims += "$subGoalsField[$i].args.$claimKey"
                        argsObj.remove(claimKey)
                    }
                }
            }
            val parsedSub = parseSubGoal(
                obj = item,
                index = i,
                fieldLabel = subGoalsField,
                defaultTargetApp = targetApp,
                defaultRetry = defaultRetryBudget,
                allowedActions = allowedActions,
                allowSensitiveInputWithTakeover = allowSensitiveInputWithTakeover
            )
            when (parsedSub) {
                is SubGoalParse.Ok -> {
                    val id = parsedSub.subGoal.id
                    if (!usedIds.add(id)) {
                        return GuiPlanParseResult.Rejected("DUPLICATE_SUB_GOAL_ID", "Duplicate subGoal id '$id'.")
                    }
                    subGoals += parsedSub.subGoal
                }
                is SubGoalParse.Err -> return GuiPlanParseResult.Rejected(parsedSub.code, parsedSub.reason)
            }
        }

        val plan = GuiTaskPlan(
            skillId = root.optString("skillId").trim().ifBlank { "planned_gui_task" }.take(64),
            goal = goal,
            targetPackage = targetApp?.takeIf(::isPackageLike),
            subGoals = subGoals,
            maxSteps = maxSteps,
            maxLlmCalls = maxLlmCalls,
            surfaceHint = surface
        )
        return GuiPlanParseResult.Accepted(
            PlannedGuiTask(
                plan = plan,
                allowedActions = allowedActions,
                preconditions = readStringList(root.optJSONArray("preconditions")),
                evidenceRequirements = readStringList(root.optJSONArray("evidenceRequirements")),
                completionCriteria = readStringList(root.optJSONArray("completionCriteria")),
                failureStrategy = failureStrategy,
                strippedClaims = strippedClaims.distinct()
            )
        )
    }

    private sealed interface SubGoalParse {
        data class Ok(val subGoal: GuiSubGoal) : SubGoalParse
        data class Err(val code: String, val reason: String) : SubGoalParse
    }

    private fun parseSubGoal(
        obj: JSONObject,
        index: Int,
        fieldLabel: String,
        defaultTargetApp: String?,
        defaultRetry: Int,
        allowedActions: Set<String>,
        allowSensitiveInputWithTakeover: Boolean
    ): SubGoalParse {
        val id = optStringOrNull(obj, "id")?.take(48) ?: "step_${index + 1}"
        val title = optStringOrNull(obj, "title")?.take(120) ?: id
        val args = obj.optJSONObject("args") ?: JSONObject()
        val forbiddenCoord = FORBIDDEN_COORD_KEYS.firstOrNull { args.has(it) || obj.has(it) }
        if (forbiddenCoord != null) {
            return SubGoalParse.Err(
                "COORDINATES_FORBIDDEN",
                "$fieldLabel[$index] must not hardcode coordinate field '$forbiddenCoord'."
            )
        }
        val rawAction = optStringOrNull(obj, "action")?.lowercase(Locale.ROOT).orEmpty()
        val scrollOnly = args.optBoolean("scrollOnly", false) || obj.optBoolean("scrollOnly", false)
        val actionName = if (rawAction == "find") {
            if (scrollOnly) "observe_screen" else "tap_target"
        } else {
            ACTION_ALIASES[rawAction] ?: rawAction
        }
        if (actionName !in CLOSED_ACTION_VOCABULARY) {
            return SubGoalParse.Err("UNKNOWN_ACTION", "$fieldLabel[$index] uses unsupported action '$rawAction'.")
        }
        if (actionName !in allowedActions) {
            return SubGoalParse.Err("ACTION_NOT_ALLOWED", "$fieldLabel[$index] action '$actionName' is outside allowedActions.")
        }
        val conciseTarget = optStringOrNull(args, "target")
            ?: optStringOrNull(obj, "target")
            ?: optStringOrNull(args, "pkg")
            ?: optStringOrNull(obj, "pkg")
        val expectedAlias = optStringOrNull(obj, "expected")
            ?: optStringOrNull(obj, "postcondition")

        val actionKind = when (actionName) {
            "launch_app" -> {
                val target = optStringOrNull(args, "packageOrName")
                    ?: optStringOrNull(args, "pkg")
                    ?: conciseTarget
                    ?: defaultTargetApp?.takeIf(String::isNotBlank)
                    ?: return SubGoalParse.Err("MISSING_TARGET", "$fieldLabel[$index] launch_app needs target.")
                GuiActionKind.LaunchApp(target)
            }
            "observe_screen" -> GuiActionKind.ObserveScreen
            "tap_target" -> {
                val labels = readStringList(args.optJSONArray("labelHints"))
                    .ifEmpty { listOfNotNull(optStringOrNull(args, "label") ?: conciseTarget) }
                val ids = readStringList(args.optJSONArray("idHints"))
                val descs = readStringList(args.optJSONArray("descHints"))
                if (labels.isEmpty() && ids.isEmpty() && descs.isEmpty()) {
                    return SubGoalParse.Err("MISSING_TARGET", "$fieldLabel[$index] tap_target needs semantic hints.")
                }
                GuiActionKind.TapTarget(labels, ids, descs)
            }
            "input_text" -> {
                val value = args.optString("value")
                val sensitiveFlag = args.optBoolean("isSensitive", false)
                val sensitiveMeta = listOfNotNull(
                    title,
                    optStringOrNull(obj, "expectedEvidence"),
                    optStringOrNull(args, "fieldLabel"),
                    optStringOrNull(args, "label"),
                    conciseTarget,
                    expectedAlias
                ).any(::containsSensitiveMarker)
                if ((sensitiveFlag || sensitiveMeta) && !allowSensitiveInputWithTakeover) {
                    return SubGoalParse.Err(
                        "SENSITIVE_INPUT_BLOCKED",
                        "$fieldLabel[$index] requests credential or payment input without user takeover."
                    )
                }
                GuiActionKind.InputText(value, isSensitive = sensitiveFlag || sensitiveMeta)
            }
            "scroll" -> GuiActionKind.Scroll(
                forward = args.optBoolean("forward", true),
                maxScrolls = args.optInt("maxScrolls", 4).coerceIn(1, 8)
            )
            "navigate_back" -> GuiActionKind.NavigateBack
            "device_status_query" -> GuiActionKind.DeviceStatusQuery
            "workspace_list" -> GuiActionKind.WorkspaceList(optStringOrNull(args, "path") ?: conciseTarget.orEmpty())
            "workspace_read_text" -> {
                val path = optStringOrNull(args, "path") ?: conciseTarget
                    ?: return SubGoalParse.Err("MISSING_PATH", "$fieldLabel[$index] workspace_read_text needs path.")
                GuiActionKind.WorkspaceReadText(path)
            }
            "extract_data" -> {
                val explicitKind = optStringOrNull(args, "kind")
                val kindRaw = (explicitKind ?: conciseTarget).orEmpty().uppercase(Locale.ROOT)
                val kind = runCatching { GuiExtractionKind.valueOf(kindRaw) }.getOrNull()
                    ?: return SubGoalParse.Err("UNKNOWN_EXTRACTION_KIND", "$fieldLabel[$index] has unknown extraction kind '$kindRaw'.")
                val hints = readStringList(args.optJSONArray("hints"))
                    .ifEmpty { if (explicitKind != null) listOfNotNull(conciseTarget) else emptyList() }
                GuiActionKind.ExtractData(kind = kind, hints = hints, maxScrolls = args.optInt("maxScrolls", 4).coerceIn(0, 8))
            }
            else -> return SubGoalParse.Err("UNKNOWN_ACTION", "Unsupported action '$actionName'.")
        }

        val sensitiveAction = actionKind is GuiActionKind.InputText && actionKind.isSensitive
        val riskLevel = if (sensitiveAction) GuiRiskLevel.SENSITIVE else {
            runCatching { GuiRiskLevel.valueOf(obj.optString("riskLevel").trim().uppercase(Locale.ROOT)) }
                .getOrDefault(GuiRiskLevel.LOW)
        }
        val defaultRecovery = if (rawAction == "find" && !scrollOnly) GuiRecoveryStrategy.SCROLL_AND_RETRY else GuiRecoveryStrategy.ESCALATE_L3
        val recoveryStrategy = if (sensitiveAction) GuiRecoveryStrategy.ASK_USER else {
            runCatching { GuiRecoveryStrategy.valueOf(obj.optString("recoveryStrategy").trim().uppercase(Locale.ROOT)) }
                .getOrDefault(defaultRecovery)
        }
        val postcondition = parsePostcondition(obj.optJSONObject("postcondition"), expectedAlias, optStringOrNull(args, "text") ?: conciseTarget, actionKind)
        val hints = when (actionKind) {
            is GuiActionKind.TapTarget -> (actionKind.labelHints + actionKind.descHints).distinct()
            is GuiActionKind.ExtractData -> actionKind.hints
            is GuiActionKind.LaunchApp -> listOf(actionKind.packageOrName)
            else -> emptyList()
        }
        return SubGoalParse.Ok(
            GuiSubGoal(
                id = id,
                title = title,
                actionKind = actionKind,
                targetApp = (optStringOrNull(obj, "targetApp") ?: defaultTargetApp)?.takeIf(String::isNotEmpty),
                targetHints = hints,
                precondition = obj.optString("precondition").trim().take(200),
                postcondition = postcondition,
                expectedEvidence = (optStringOrNull(obj, "expectedEvidence") ?: expectedAlias ?: "step_verified").take(160),
                riskLevel = riskLevel,
                isSideEffecting = sensitiveAction || obj.optBoolean("isSideEffecting", false),
                retryBudget = obj.optInt("retryBudget", defaultRetry).coerceIn(0, MAX_RETRY_BUDGET),
                recoveryStrategy = recoveryStrategy
            )
        )
    }

    private fun parsePostcondition(
        obj: JSONObject?,
        expectedAlias: String?,
        textHint: String?,
        actionKind: GuiActionKind
    ): GuiPostcondition {
        if (obj == null) {
            return expectedAlias?.let { parseExpectedAlias(it, textHint) } ?: defaultPostcondition(actionKind)
        }
        return when (obj.optString("type").trim().lowercase(Locale.ROOT)) {
            "app_foreground" -> {
                val pkg = optStringOrNull(obj, "packageName")
                if (pkg != null) GuiPostcondition.ScreenCondition(ScreenActionCondition.AppForeground(pkg))
                else GuiPostcondition.ScreenCondition(ScreenActionCondition.PageChanged())
            }
            "text_present" -> {
                val txt = optStringOrNull(obj, "text") ?: textHint
                if (txt != null) GuiPostcondition.ScreenCondition(ScreenActionCondition.TextPresent(txt))
                else GuiPostcondition.ToolSucceeded
            }
            "any_text" -> GuiPostcondition.AnyTextPresent(
                alternatives = readStringList(obj.optJSONArray("alternatives")),
                requirePageChange = obj.optBoolean("requirePageChange", false)
            )
            "battery_page" -> GuiPostcondition.BatteryPageReached(
                alternatives = readStringList(obj.optJSONArray("alternatives")).ifEmpty { GuiPostcondition.BATTERY_PAGE_HINTS }
            )
            "usage_ranking", "ranking_available" -> GuiPostcondition.UsageRankingVisible(
                alternatives = readStringList(obj.optJSONArray("alternatives")).ifEmpty { GuiPostcondition.USAGE_RANKING_HINTS }
            )
            "storage_info", "storage_visible" -> GuiPostcondition.StorageInfoVisible(
                alternatives = readStringList(obj.optJSONArray("alternatives")).ifEmpty { GuiPostcondition.STORAGE_INFO_HINTS }
            )
            "input_changed" -> GuiPostcondition.InputFieldStateChanged(obj.optBoolean("expectNonEmpty", true))
            "back_page" -> GuiPostcondition.ExpectedBackPage(
                previousPackage = obj.optString("previousPackage").trim(),
                expectedHints = readStringList(obj.optJSONArray("expectedHints"))
            )
            "scroll_or_found" -> GuiPostcondition.ScrollProgressedOrFound(readStringList(obj.optJSONArray("targetHints")))
            "evidence_extracted" -> GuiPostcondition.EvidenceExtracted
            else -> parseExpectedAlias(obj.optString("type"), textHint) ?: GuiPostcondition.ToolSucceeded
        }
    }

    internal fun parseExpectedAlias(raw: String, textHint: String?): GuiPostcondition? =
        when (raw.trim().lowercase(Locale.ROOT)) {
            "settings_visible" -> GuiPostcondition.ScreenCondition(ScreenActionCondition.AppForeground(SETTINGS_PACKAGE))
            "battery_entry_visible" -> GuiPostcondition.AnyTextPresent(GuiPostcondition.BATTERY_PAGE_HINTS)
            "battery_page" -> GuiPostcondition.BatteryPageReached()
            "ranking_available", "usage_ranking" -> GuiPostcondition.UsageRankingVisible()
            "storage_visible", "storage_info" -> GuiPostcondition.StorageInfoVisible()
            "page_changed" -> GuiPostcondition.ScreenCondition(ScreenActionCondition.PageChanged())
            "text_present" -> textHint?.let { GuiPostcondition.ScreenCondition(ScreenActionCondition.TextPresent(it)) } ?: GuiPostcondition.ToolSucceeded
            "evidence_extracted" -> GuiPostcondition.EvidenceExtracted
            "tool_succeeded" -> GuiPostcondition.ToolSucceeded
            else -> null
        }

    private fun defaultPostcondition(actionKind: GuiActionKind): GuiPostcondition = when (actionKind) {
        is GuiActionKind.LaunchApp -> if (isPackageLike(actionKind.packageOrName)) {
            GuiPostcondition.ScreenCondition(ScreenActionCondition.AppForeground(actionKind.packageOrName))
        } else {
            GuiPostcondition.ScreenCondition(ScreenActionCondition.PageChanged())
        }
        is GuiActionKind.ExtractData -> GuiPostcondition.EvidenceExtracted
        is GuiActionKind.InputText -> GuiPostcondition.InputFieldStateChanged(expectNonEmpty = actionKind.value.isNotEmpty())
        else -> GuiPostcondition.ToolSucceeded
    }

    private fun optStringOrNull(obj: JSONObject, key: String): String? {
        if (!obj.has(key) || obj.isNull(key)) return null
        return (obj.opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun parseFailureStrategy(raw: String): GuiFailureStrategy =
        runCatching { GuiFailureStrategy.valueOf(raw.trim().uppercase(Locale.ROOT)) }
            .getOrDefault(GuiFailureStrategy.ESCALATE_L3)

    internal fun extractJsonObject(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) return trimmed
        val fenceMatch = JSON_FENCE_REGEX.find(trimmed)
        if (fenceMatch != null) return fenceMatch.groupValues[1].trim()
        val start = trimmed.indexOf('{')
        val end = trimmed.lastIndexOf('}')
        if (start >= 0 && end > start) return trimmed.substring(start, end + 1)
        return null
    }

    private fun readStringList(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        return (0 until minOf(array.length(), 24))
            .mapNotNull { i -> array.optString(i).trim().takeIf { it.isNotEmpty() && it.length <= 160 } }
    }

    internal fun containsSensitiveInputMarker(raw: String): Boolean =
        SENSITIVE_ASCII_REGEX.containsMatchIn(raw) || SENSITIVE_CN_MARKERS.any { raw.contains(it) }

    private fun containsSensitiveMarker(raw: String): Boolean = containsSensitiveInputMarker(raw)

    internal fun isPackageLike(target: String): Boolean {
        val parts = target.split('.')
        return parts.size >= 2 && parts.all { part ->
            part.isNotEmpty() && part.all { (it in 'a'..'z') || (it in 'A'..'Z') || (it in '0'..'9') || it == '_' }
        }
    }

    private val JSON_FENCE_REGEX = Regex("""```(?:json)?\s*(\{[\s\S]*\})\s*```""", RegexOption.IGNORE_CASE)
}
