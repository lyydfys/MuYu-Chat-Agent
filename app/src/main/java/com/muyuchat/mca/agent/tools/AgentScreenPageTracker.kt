package com.muyuchat.mca.agent.tools

import com.muyuchat.core.dsh.a11y.policy.A11yNode
import com.muyuchat.core.dsh.a11y.policy.A11yRect

/** Snapshot scoped to a single task display session for S07/R03 page diff and verification. */
data class ScreenPageSnapshot(
    val displayId: Int,
    val sessionKey: String,
    val packageName: String,
    val generation: Long,
    val nodes: List<A11yNode>,
    val windowId: Int = 0
)

/** Result of diffing two snapshots on the same display session. */
sealed interface ScreenPageDiffResult {
    data class Diff(
        val pageChanged: Boolean,
        val packageChanged: Boolean,
        val layoutChanged: Boolean,
        val beforeSignature: String,
        val afterSignature: String,
        val addedIndices: List<Int>,
        val removedIndices: List<Int>,
        val changedIndices: List<Int>,
        val summary: String
    ) : ScreenPageDiffResult

    data class SessionMismatch(val reason: String) : ScreenPageDiffResult
}

/** Post-action verification condition. */
sealed interface ScreenActionCondition {
    data class AppForeground(val packageName: String) : ScreenActionCondition
    data class TextPresent(val text: String) : ScreenActionCondition
    data class TextAbsent(val text: String) : ScreenActionCondition
    data class CheckedState(val targetText: String, val expectedChecked: Boolean) : ScreenActionCondition
    data class PageChanged(val targetText: String? = null) : ScreenActionCondition
}

enum class ActionVerificationStatus {
    SATISFIED,
    NOT_SATISFIED,
    UNKNOWN
}

data class ActionVerification(
    val status: ActionVerificationStatus,
    val evidenceIndices: List<Int>,
    val reason: String,
    val pageChanged: Boolean
)

enum class RecoveryDirective {
    CONTINUE,
    SWITCH_STRATEGY,
    USER_TAKEOVER,
    HALT_VERIFY_SIDE_EFFECT
}

/** Structured outcome classification emitted with Fast GUI 3.0 tool results. */
enum class GuiActionOutcome {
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

/** Explicit specification for a single GUI action and its postcondition. */
data class GuiActionSpec(
    val sessionKey: String,
    val stepId: String = "",
    val actionType: String,
    val targetApp: String? = null,
    val targetControl: String? = null,
    val expectedCondition: ScreenActionCondition? = null,
    val isSideEffecting: Boolean = false,
    val goal: String = ""
)

data class RecordedStepOutcome(
    val beforeSignature: String,
    val afterSignature: String,
    val verification: ActionVerification,
    val cycleDetected: Boolean,
    val noProgressCount: Int,
    val directive: RecoveryDirective
)

/** Maps a tracked screen transition outcome into a structured [GuiActionOutcome]. */
fun classifyOutcome(outcome: RecordedStepOutcome, isSideEffecting: Boolean): GuiActionOutcome = when {
    outcome.directive == RecoveryDirective.HALT_VERIFY_SIDE_EFFECT -> GuiActionOutcome.UNKNOWN_SIDE_EFFECT
    outcome.directive == RecoveryDirective.USER_TAKEOVER -> GuiActionOutcome.TAKEOVER_REQUIRED
    outcome.cycleDetected -> GuiActionOutcome.LOOP_DETECTED
    outcome.verification.status == ActionVerificationStatus.SATISFIED -> GuiActionOutcome.SATISFIED
    outcome.noProgressCount >= AgentScreenPageTracker.SWITCH_STRATEGY_AFTER_FAILURES -> GuiActionOutcome.NO_PROGRESS
    outcome.directive == RecoveryDirective.SWITCH_STRATEGY -> GuiActionOutcome.REPLAN_REQUIRED
    outcome.verification.status == ActionVerificationStatus.UNKNOWN ->
        if (isSideEffecting) GuiActionOutcome.UNKNOWN_SIDE_EFFECT else GuiActionOutcome.STALE_SCREEN
    else -> GuiActionOutcome.UNSATISFIED
}

/**
 * Per-task screen state tracker (S07).
 *
 * Holds NO global cache and must be instantiated once per task/run. Computes noise-filtered FNV-1a
 * 64-bit page signatures matching Rust `gui::page_diff` / `gui::verify_action`, detects A->B->A
 * cycles, tracks repeated `(target, action, pageSig)` no-progress streaks (switch strategy after 2
 * failures, user takeover on the next failure), and immediately halts on side-effecting actions
 * whose verification status is [ActionVerificationStatus.UNKNOWN].
 */
class AgentScreenPageTracker(
    private val maxHistorySize: Int = DEFAULT_MAX_HISTORY_SIZE
) {
    private val recentSignatures = ArrayDeque<String>()
    private val noProgressCounts = LinkedHashMap<StepAttemptKey, Int>()
    private var cycleSwitchUsed = false

    init {
        require(maxHistorySize >= 4) { "maxHistorySize must be at least 4" }
    }

    fun recordStep(
        targetKey: String,
        actionKey: String,
        before: ScreenPageSnapshot,
        after: ScreenPageSnapshot,
        condition: ScreenActionCondition,
        goal: String = "",
        isSideEffecting: Boolean = false,
        verifyActionFn: ((
            before: ScreenPageSnapshot,
            after: ScreenPageSnapshot,
            condition: ScreenActionCondition,
            preserveTimeAndNumbers: Boolean
        ) -> ActionVerification)? = null
    ): RecordedStepOutcome {
        val preserve = goalReferencesTimeOrNumber(goal)
        val beforeSig = pageSignature(before, preserve)
        val afterSig = pageSignature(after, preserve)
        val verification = verifyActionFn?.invoke(before, after, condition, preserve)
            ?: verifyAction(before, after, condition, preserve)

        if (recentSignatures.isEmpty()) {
            pushSignature(beforeSig)
        }
        val cycleDetected = detectCycle(beforeSig, afterSig)
        pushSignature(afterSig)

        val attemptKey = StepAttemptKey(
            target = targetKey.normalize(),
            action = actionKey.normalize(),
            pageSignature = beforeSig
        )

        if (isSideEffecting && verification.status == ActionVerificationStatus.UNKNOWN) {
            return RecordedStepOutcome(
                beforeSignature = beforeSig,
                afterSignature = afterSig,
                verification = verification,
                cycleDetected = cycleDetected,
                noProgressCount = noProgressCounts[attemptKey] ?: 1,
                directive = RecoveryDirective.HALT_VERIFY_SIDE_EFFECT
            )
        }

        if (verification.status == ActionVerificationStatus.SATISFIED) {
            noProgressCounts.remove(attemptKey)
            if (!cycleDetected) {
                cycleSwitchUsed = false
            }
            return RecordedStepOutcome(
                beforeSignature = beforeSig,
                afterSignature = afterSig,
                verification = verification,
                cycleDetected = cycleDetected,
                noProgressCount = 0,
                directive = RecoveryDirective.CONTINUE
            )
        }

        val count = (noProgressCounts[attemptKey] ?: 0) + 1
        noProgressCounts[attemptKey] = count
        trimAttemptCounts()

        val directive = when {
            count >= TAKEOVER_AFTER_FAILURES -> RecoveryDirective.USER_TAKEOVER
            count >= SWITCH_STRATEGY_AFTER_FAILURES -> RecoveryDirective.SWITCH_STRATEGY
            cycleDetected && !cycleSwitchUsed -> {
                cycleSwitchUsed = true
                RecoveryDirective.SWITCH_STRATEGY
            }
            cycleDetected -> RecoveryDirective.USER_TAKEOVER
            else -> RecoveryDirective.CONTINUE
        }

        return RecordedStepOutcome(
            beforeSignature = beforeSig,
            afterSignature = afterSig,
            verification = verification,
            cycleDetected = cycleDetected,
            noProgressCount = count,
            directive = directive
        )
    }

    fun clear() {
        recentSignatures.clear()
        noProgressCounts.clear()
        cycleSwitchUsed = false
    }

    private fun pushSignature(sig: String) {
        if (recentSignatures.size >= maxHistorySize) {
            recentSignatures.removeFirst()
        }
        recentSignatures.addLast(sig)
    }

    private fun detectCycle(beforeSig: String, afterSig: String): Boolean {
        if (beforeSig == afterSig) return false
        val previous = recentSignatures.lastOrNull() ?: return false
        if (afterSig == previous) return false
        // Detect A -> B -> A (or A -> B -> C -> A within recent window).
        val dropLast = recentSignatures.size - 1
        for (i in 0 until dropLast) {
            if (recentSignatures[i] == afterSig) return true
        }
        return false
    }

    private fun trimAttemptCounts() {
        while (noProgressCounts.size > maxHistorySize) {
            val firstKey = noProgressCounts.keys.firstOrNull() ?: break
            noProgressCounts.remove(firstKey)
        }
    }

    private data class StepAttemptKey(
        val target: String,
        val action: String,
        val pageSignature: String
    )

    companion object {
        const val DEFAULT_MAX_HISTORY_SIZE: Int = 64
        const val SWITCH_STRATEGY_AFTER_FAILURES: Int = 2
        const val TAKEOVER_AFTER_FAILURES: Int = 3
        private const val FNV_OFFSET_BASIS: Long = -3750763034362895579L // 0xcbf29ce484222325uL
        private const val FNV_PRIME: Long = 1099511628211L // 0x100000001b3uL

        private val CURSOR_CHARS = setOf('|', '\uFF5C', '\u258F', '\u258E', '\u258C', '\u2588')

        private val TIME_OR_NUMBER_HINTS = listOf(
            "时间", "几点", "钟", "秒", "分", "小时", "日期", "几号", "电量", "%",
            "数字", "数量", "余额", "价格", "温度", "进度",
            "time", "clock", "date", "minute", "second", "hour",
            "number", "count", "percent", "battery", "price", "amount", "temp"
        )

        fun goalReferencesTimeOrNumber(goal: String): Boolean {
            if (goal.isBlank()) return false
            if (goal.any(Char::isDigit)) return true
            val lower = goal.lowercase()
            return TIME_OR_NUMBER_HINTS.any { lower.contains(it) }
        }

        fun pageSignature(snapshot: ScreenPageSnapshot, preserveTimeAndNumbers: Boolean): String {
            var hash = FNV_OFFSET_BASIS
            fun feed(value: String) {
                for (b in value.toByteArray(Charsets.UTF_8)) {
                    hash = hash xor (b.toLong() and 0xFFL)
                    hash *= FNV_PRIME
                }
                hash = hash xor 0x1FL
                hash *= FNV_PRIME
            }
            feed(snapshot.displayId.toString())
            feed(snapshot.sessionKey)
            feed(snapshot.packageName)
            for (node in snapshot.nodes) {
                val safeText = sanitizeNodeField(node, node.text, preserveTimeAndNumbers)
                val safeDesc = sanitizeNodeField(node, node.desc, preserveTimeAndNumbers)
                feed(node.depth.toString())
                feed(node.cls)
                feed(safeText)
                feed(safeDesc)
                feed(if (node.clickable) "1" else "0")
                feed(if (node.input) "1" else "0")
                feed(if (node.checked) "1" else "0")
                feed(if (node.selected) "1" else "0")
                feed(if (node.scrollable) "1" else "0")
                feed(if (node.password || node.redacted) "1" else "0")
                feed("${node.rect.x},${node.rect.y},${node.rect.w},${node.rect.h}")
            }
            return java.lang.Long.toUnsignedString(hash, 16).padStart(16, '0')
        }

        fun diff(
            before: ScreenPageSnapshot,
            after: ScreenPageSnapshot,
            preserveTimeAndNumbers: Boolean = false
        ): ScreenPageDiffResult {
            if (before.displayId != after.displayId || before.sessionKey != after.sessionKey) {
                return ScreenPageDiffResult.SessionMismatch(
                    "Snapshot display/session mismatch: before=(${before.displayId},${before.sessionKey}), " +
                        "after=(${after.displayId},${after.sessionKey})"
                )
            }
            val beforeSig = pageSignature(before, preserveTimeAndNumbers)
            val afterSig = pageSignature(after, preserveTimeAndNumbers)
            val beforeMap = before.nodes.associateBy { it.index }
            val afterMap = after.nodes.associateBy { it.index }

            val added = afterMap.keys.filter { it !in beforeMap }.sorted()
            val removed = beforeMap.keys.filter { it !in afterMap }.sorted()
            val changed = ArrayList<Int>()
            var layoutChanged = added.isNotEmpty() || removed.isNotEmpty()

            for (idx in beforeMap.keys.sorted()) {
                val b = beforeMap[idx] ?: continue
                val a = afterMap[idx] ?: continue
                val bNorm = nodeDigest(b, preserveTimeAndNumbers)
                val aNorm = nodeDigest(a, preserveTimeAndNumbers)
                if (bNorm != aNorm) {
                    changed += idx
                    if (b.rect != a.rect) layoutChanged = true
                }
            }

            val packageChanged = before.packageName != after.packageName
            val pageChanged = beforeSig != afterSig
            val summary = when {
                !pageChanged -> "no_meaningful_change"
                packageChanged -> "package_changed added=${added.size} removed=${removed.size} changed=${changed.size} layoutChanged=$layoutChanged"
                else -> "added=${added.size} removed=${removed.size} changed=${changed.size} layoutChanged=$layoutChanged"
            }

            return ScreenPageDiffResult.Diff(
                pageChanged = pageChanged,
                packageChanged = packageChanged,
                layoutChanged = layoutChanged,
                beforeSignature = beforeSig,
                afterSignature = afterSig,
                addedIndices = added,
                removedIndices = removed,
                changedIndices = changed,
                summary = summary
            )
        }

        fun verifyAction(
            before: ScreenPageSnapshot,
            after: ScreenPageSnapshot,
            condition: ScreenActionCondition,
            preserveTimeAndNumbers: Boolean = false
        ): ActionVerification {
            val diffResult = diff(before, after, preserveTimeAndNumbers)
            if (diffResult is ScreenPageDiffResult.SessionMismatch) {
                return ActionVerification(
                    status = ActionVerificationStatus.UNKNOWN,
                    evidenceIndices = emptyList(),
                    reason = "session_mismatch",
                    pageChanged = false
                )
            }
            val d = diffResult as ScreenPageDiffResult.Diff
            return when (condition) {
                is ScreenActionCondition.AppForeground -> {
                    if (after.packageName.isBlank()) {
                        ActionVerification(ActionVerificationStatus.UNKNOWN, emptyList(), "missing_package_name", d.pageChanged)
                    } else if (after.packageName == condition.packageName.trim()) {
                        val evidence = after.nodes.firstOrNull()?.let { listOf(it.index) } ?: emptyList()
                        ActionVerification(ActionVerificationStatus.SATISFIED, evidence, "app_foreground", d.pageChanged)
                    } else {
                        ActionVerification(ActionVerificationStatus.NOT_SATISFIED, emptyList(), "wrong_foreground_app", d.pageChanged)
                    }
                }

                is ScreenActionCondition.TextPresent -> {
                    if (after.nodes.isEmpty()) {
                        ActionVerification(ActionVerificationStatus.UNKNOWN, emptyList(), "empty_after_snapshot", d.pageChanged)
                    } else {
                        val matches = matchingNodeIndices(after.nodes, condition.text)
                        if (matches.isNotEmpty()) {
                            ActionVerification(ActionVerificationStatus.SATISFIED, matches, "text_present", d.pageChanged)
                        } else {
                            val reason = if (d.pageChanged) "page_changed_without_target" else "text_not_found"
                            ActionVerification(ActionVerificationStatus.NOT_SATISFIED, emptyList(), reason, d.pageChanged)
                        }
                    }
                }

                is ScreenActionCondition.TextAbsent -> {
                    if (after.nodes.isEmpty()) {
                        ActionVerification(ActionVerificationStatus.UNKNOWN, emptyList(), "empty_after_snapshot", d.pageChanged)
                    } else {
                        val matches = matchingNodeIndices(after.nodes, condition.text)
                        if (matches.isEmpty()) {
                            val allSensitive = after.nodes.all { it.password || it.redacted }
                            if (allSensitive) {
                                ActionVerification(ActionVerificationStatus.UNKNOWN, emptyList(), "all_nodes_redacted", d.pageChanged)
                            } else {
                                ActionVerification(ActionVerificationStatus.SATISFIED, emptyList(), "text_absent", d.pageChanged)
                            }
                        } else {
                            ActionVerification(ActionVerificationStatus.NOT_SATISFIED, matches, "text_still_present", d.pageChanged)
                        }
                    }
                }

                is ScreenActionCondition.CheckedState -> {
                    val matchedNodes = matchingNodes(after.nodes, condition.targetText)
                    when {
                        matchedNodes.isEmpty() ->
                            ActionVerification(ActionVerificationStatus.UNKNOWN, emptyList(), "target_control_not_found", d.pageChanged)
                        matchedNodes.map { it.checked }.distinct().size > 1 ->
                            ActionVerification(
                                ActionVerificationStatus.UNKNOWN,
                                matchedNodes.map { it.index }.take(AgentScreenTargetResolver.MAX_CANDIDATES),
                                "ambiguous_checked_state",
                                d.pageChanged
                            )
                        matchedNodes.first().checked == condition.expectedChecked ->
                            ActionVerification(
                                ActionVerificationStatus.SATISFIED,
                                matchedNodes.map { it.index }.take(AgentScreenTargetResolver.MAX_CANDIDATES),
                                "checked_state_matched",
                                d.pageChanged
                            )
                        else ->
                            ActionVerification(
                                ActionVerificationStatus.NOT_SATISFIED,
                                matchedNodes.map { it.index }.take(AgentScreenTargetResolver.MAX_CANDIDATES),
                                "checked_state_mismatch",
                                d.pageChanged
                            )
                    }
                }

                is ScreenActionCondition.PageChanged -> {
                    val target = condition.targetText?.takeIf { it.isNotBlank() }
                    if (target != null) {
                        if (!d.pageChanged) {
                            ActionVerification(ActionVerificationStatus.NOT_SATISFIED, emptyList(), "page_unchanged", false)
                        } else {
                            val matches = matchingNodeIndices(after.nodes, target)
                            if (matches.isNotEmpty()) {
                                ActionVerification(ActionVerificationStatus.SATISFIED, matches, "page_changed_and_target_present", true)
                            } else {
                                ActionVerification(ActionVerificationStatus.NOT_SATISFIED, emptyList(), "page_changed_without_target", true)
                            }
                        }
                    } else if (after.nodes.isEmpty()) {
                        ActionVerification(ActionVerificationStatus.UNKNOWN, emptyList(), "empty_after_snapshot", d.pageChanged)
                    } else if (d.pageChanged) {
                        val evidence = (d.changedIndices + d.addedIndices).distinct().sorted().take(AgentScreenTargetResolver.MAX_CANDIDATES)
                        ActionVerification(ActionVerificationStatus.SATISFIED, evidence, "page_changed", true)
                    } else {
                        ActionVerification(ActionVerificationStatus.NOT_SATISFIED, emptyList(), "page_unchanged", false)
                    }
                }
            }
        }

        private fun sanitizeNodeField(
            node: A11yNode,
            raw: String,
            preserveTimeAndNumbers: Boolean
        ): String {
            if (node.password || node.redacted) return "<REDACTED>"
            if (raw.isEmpty()) return ""
            if (preserveTimeAndNumbers) return raw.normalize()
            val withoutCursor = raw.filterNot { it in CURSOR_CHARS }
            val withoutClock = replaceClockTokens(withoutCursor)
            return withoutClock.normalize()
        }

        /**
         * Pure character-by-character clock token scrubber matching Rust `gui::verify::replace_clock_tokens`.
         * Replaces standalone `HH:mm`, `H:mm`, `HH:mm:ss` (with optional `上午`/`下午` prefix or
         * `AM`/`PM` suffix) with `<TIME>` without stripping substrings inside identifiers like `id123:45`.
         */
        internal fun replaceClockTokens(input: String): String {
            val chars = input.toCharArray()
            val out = StringBuilder(chars.size)
            var i = 0
            while (i < chars.size) {
                val matchedEnd = matchClockTokenAt(chars, i)
                if (matchedEnd > i) {
                    out.append("<TIME>")
                    i = matchedEnd
                } else {
                    out.append(chars[i])
                    i += 1
                }
            }
            return out.toString()
        }

        private fun isAsciiDigit(c: Char): Boolean = c in '0'..'9'
        private fun isAsciiAlphaNum(c: Char): Boolean =
            (c in '0'..'9') || (c in 'a'..'z') || (c in 'A'..'Z')

        private fun matchClockTokenAt(chars: CharArray, start: Int): Int {
            // Left boundary: must not immediately follow an ASCII alphanumeric character.
            if (start > 0 && isAsciiAlphaNum(chars[start - 1])) return -1
            var pos = start
            // Optional Chinese meridiem prefix: 上午 / 下午.
            if (pos + 1 < chars.size &&
                ((chars[pos] == '上' && chars[pos + 1] == '午') ||
                    (chars[pos] == '下' && chars[pos + 1] == '午'))
            ) {
                pos += 2
                if (pos < chars.size && chars[pos] == ' ') pos += 1
            }
            // Hour: 1 or 2 digits, value 0..23.
            val hourStart = pos
            if (pos >= chars.size || !isAsciiDigit(chars[pos])) return -1
            pos += 1
            if (pos < chars.size && isAsciiDigit(chars[pos])) pos += 1
            val hour = when (pos - hourStart) {
                1 -> chars[hourStart] - '0'
                2 -> (chars[hourStart] - '0') * 10 + (chars[hourStart + 1] - '0')
                else -> return -1
            }
            if (hour > 23) return -1
            // Colon + 2-digit minute (00..59).
            if (pos + 2 >= chars.size || chars[pos] != ':' ||
                !isAsciiDigit(chars[pos + 1]) || !isAsciiDigit(chars[pos + 2])
            ) {
                return -1
            }
            val minute = (chars[pos + 1] - '0') * 10 + (chars[pos + 2] - '0')
            if (minute > 59) return -1
            pos += 3
            // Optional :ss (00..59).
            if (pos + 2 < chars.size && chars[pos] == ':' &&
                isAsciiDigit(chars[pos + 1]) && isAsciiDigit(chars[pos + 2])
            ) {
                val second = (chars[pos + 1] - '0') * 10 + (chars[pos + 2] - '0')
                if (second <= 59) {
                    pos += 3
                }
            }
            // Optional trailing AM/PM (with optional single space).
            val savePos = pos
            if (pos < chars.size && chars[pos] == ' ') pos += 1
            if (pos + 1 < chars.size) {
                val c1 = chars[pos].lowercaseChar()
                val c2 = chars[pos + 1].lowercaseChar()
                if ((c1 == 'a' || c1 == 'p') && c2 == 'm') {
                    val afterMeridiem = pos + 2
                    if (afterMeridiem == chars.size || !isAsciiAlphaNum(chars[afterMeridiem])) {
                        return afterMeridiem
                    }
                }
            }
            pos = savePos
            // Right boundary: must not be immediately followed by an ASCII alphanumeric character.
            if (pos < chars.size && isAsciiAlphaNum(chars[pos])) return -1
            return pos
        }

        private data class NodeDigest(
            val depth: Int,
            val cls: String,
            val text: String,
            val desc: String,
            val clickable: Boolean,
            val input: Boolean,
            val checked: Boolean,
            val selected: Boolean,
            val scrollable: Boolean,
            val sensitive: Boolean,
            val rect: A11yRect
        )

        private fun nodeDigest(node: A11yNode, preserveTimeAndNumbers: Boolean): NodeDigest = NodeDigest(
            depth = node.depth,
            cls = node.cls,
            text = sanitizeNodeField(node, node.text, preserveTimeAndNumbers),
            desc = sanitizeNodeField(node, node.desc, preserveTimeAndNumbers),
            clickable = node.clickable,
            input = node.input,
            checked = node.checked,
            selected = node.selected,
            scrollable = node.scrollable,
            sensitive = node.password || node.redacted,
            rect = node.rect
        )

        internal fun containsTargetText(nodes: List<A11yNode>, rawTarget: String): Boolean =
            matchingNodeIndices(nodes, rawTarget).isNotEmpty()

        private fun matchingNodes(nodes: List<A11yNode>, rawTarget: String): List<A11yNode> {
            val needle = rawTarget.normalize()
            if (needle.isEmpty()) return emptyList()
            return nodes.filter { node ->
                if (node.password || node.redacted) return@filter false
                matchesField(node.text, needle) || matchesField(node.desc, needle)
            }
        }

        private fun matchingNodeIndices(nodes: List<A11yNode>, rawTarget: String): List<Int> =
            matchingNodes(nodes, rawTarget).map { it.index }.take(AgentScreenTargetResolver.MAX_CANDIDATES)

        private fun matchesField(rawHaystack: String, needle: String): Boolean {
            val haystack = rawHaystack.normalize()
            if (haystack.isEmpty()) return false
            if (haystack == needle) return true
            // Verification must be one-way: screen text contains expected target text.
            // Bidirectional containment would falsely verify "已保存" when only "保存" is on screen.
            return needle.length >= AgentScreenTargetResolver.MIN_CONTAINMENT_CHARS &&
                haystack.contains(needle)
        }
    }
}
