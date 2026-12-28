package com.muyuchat.mca.agent.gui

import com.muyuchat.core.dsh.a11y.policy.A11yNode
import com.muyuchat.mca.agent.tools.ActionVerification
import com.muyuchat.mca.agent.tools.ActionVerificationStatus
import com.muyuchat.mca.agent.tools.AgentScreenPageTracker
import com.muyuchat.mca.agent.tools.AgentScreenTargetResolver
import com.muyuchat.mca.agent.tools.ScreenPageSnapshot
import com.muyuchat.mca.agent.tools.normalize
import java.util.Locale

/** Parsed app power-usage row extracted from visible non-sensitive accessibility nodes. */
data class BatteryUsageEntry(
    val appName: String,
    val metricText: String,
    val numericValue: Double?,
    val unit: String,
    val rowY: Int = -1
)

/** Structured result of inspecting a battery usage ranking screen. */
data class ExtractedBatteryRanking(
    val entries: List<BatteryUsageEntry>,
    val restrictedNotice: String? = null
)

/**
 * Kotlin-side semantic postcondition verifier and data extractor.
 *
 * Keeps [com.muyuchat.mca.agent.tools.ScreenActionCondition] at its exact 5 wire-compatible
 * variants for Rust `AgentKernelBinaryCodec` parity while supporting richer L2 GUI semantics:
 * battery pages, usage ranking lists, storage readouts, scroll progression, expected back pages,
 * and input field state checks without ever logging sensitive text.
 */
object AgentSemanticPostconditionVerifier {

    fun verify(
        before: GuiObservationSnapshot,
        after: GuiObservationSnapshot,
        postcondition: GuiPostcondition,
        preserveTimeAndNumbers: Boolean = false
    ): ActionVerification {
        val beforePage = before.toPageSnapshot()
        val afterPage = after.toPageSnapshot()
        val pageChanged = if (before.displayId == after.displayId && before.sessionKey == after.sessionKey) {
            AgentScreenPageTracker.pageSignature(beforePage, preserveTimeAndNumbers) !=
                AgentScreenPageTracker.pageSignature(afterPage, preserveTimeAndNumbers)
        } else {
            return ActionVerification(
                status = ActionVerificationStatus.UNKNOWN,
                evidenceIndices = emptyList(),
                reason = "session_mismatch",
                pageChanged = false
            )
        }
        return when (postcondition) {
            is GuiPostcondition.ScreenCondition ->
                AgentScreenPageTracker.verifyAction(beforePage, afterPage, postcondition.condition, preserveTimeAndNumbers)

            is GuiPostcondition.AnyTextPresent -> {
                if (after.nodes.isEmpty()) {
                    ActionVerification(ActionVerificationStatus.UNKNOWN, emptyList(), "empty_after_snapshot", pageChanged)
                } else if (postcondition.requirePageChange && !pageChanged) {
                    ActionVerification(ActionVerificationStatus.NOT_SATISFIED, emptyList(), "page_unchanged", false)
                } else {
                    val matches = matchHintIndices(after.nodes, postcondition.alternatives)
                    if (matches.isNotEmpty()) {
                        ActionVerification(ActionVerificationStatus.SATISFIED, matches, "semantic_text_present", pageChanged)
                    } else {
                        ActionVerification(ActionVerificationStatus.NOT_SATISFIED, emptyList(), "semantic_text_missing", pageChanged)
                    }
                }
            }

            is GuiPostcondition.BatteryPageReached -> verifyBatteryPage(before, after, postcondition.alternatives, pageChanged)

            is GuiPostcondition.UsageRankingVisible -> verifyUsageRanking(after, postcondition.alternatives, pageChanged)

            is GuiPostcondition.StorageInfoVisible -> verifyStoragePage(after, postcondition.alternatives, pageChanged)

            is GuiPostcondition.InputFieldStateChanged -> verifyInputFieldState(before, after, postcondition.expectNonEmpty, pageChanged)

            is GuiPostcondition.ExpectedBackPage -> {
                if (after.packageName.isBlank()) {
                    ActionVerification(ActionVerificationStatus.UNKNOWN, emptyList(), "missing_package_name", pageChanged)
                } else if (!pageChanged) {
                    ActionVerification(ActionVerificationStatus.NOT_SATISFIED, emptyList(), "back_no_page_change", false)
                } else if (postcondition.expectedHints.isNotEmpty()) {
                    val matches = matchHintIndices(after.nodes, postcondition.expectedHints)
                    if (matches.isNotEmpty()) {
                        ActionVerification(ActionVerificationStatus.SATISFIED, matches, "back_page_matched", true)
                    } else {
                        ActionVerification(ActionVerificationStatus.NOT_SATISFIED, emptyList(), "back_page_unexpected", true)
                    }
                } else if (after.packageName == postcondition.previousPackage) {
                    ActionVerification(ActionVerificationStatus.SATISFIED, emptyList(), "back_same_package_changed", true)
                } else {
                    ActionVerification(ActionVerificationStatus.NOT_SATISFIED, emptyList(), "back_wrong_package", true)
                }
            }

            is GuiPostcondition.ScrollProgressedOrFound -> {
                val targetHits = matchHintIndices(after.nodes, postcondition.targetHints)
                when {
                    targetHits.isNotEmpty() ->
                        ActionVerification(ActionVerificationStatus.SATISFIED, targetHits, "scroll_target_found", pageChanged)
                    hasScrollDisplacement(before.nodes, after.nodes) || pageChanged ->
                        ActionVerification(ActionVerificationStatus.SATISFIED, emptyList(), "scroll_progressed", true)
                    after.nodes.isEmpty() ->
                        ActionVerification(ActionVerificationStatus.UNKNOWN, emptyList(), "empty_after_snapshot", false)
                    else ->
                        ActionVerification(ActionVerificationStatus.NOT_SATISFIED, emptyList(), "scroll_no_progress", false)
                }
            }

            GuiPostcondition.ToolSucceeded,
            GuiPostcondition.EvidenceExtracted ->
                ActionVerification(ActionVerificationStatus.SATISFIED, emptyList(), "tool_postcondition_delegated", pageChanged)
        }
    }

    /** Extracts real app power-usage rows and detects explicit OS restriction notices. */
    fun extractBatteryUsageRanking(nodes: List<A11yNode>, rawText: String = ""): ExtractedBatteryRanking {
        val visible = nodes.filterNot { it.password || it.redacted }
        val lines = if (visible.isNotEmpty()) {
            visible.flatMap { node ->
                listOf(node.text.trim(), node.desc.trim()).filter { it.isNotBlank() }
            }
        } else {
            rawText.lineSequence().map { it.trim() }.filter { it.isNotBlank() }.toList()
        }
        val restricted = lines.firstOrNull { line ->
            val lower = line.lowercase(Locale.ROOT)
            RESTRICTION_MARKERS.any { lower.contains(it) }
        }
        val found = ArrayList<BatteryUsageEntry>()
        val candidates = visible.filter { labelOf(it).isNotBlank() || it.desc.isNotBlank() }
        var i = 0
        while (i < candidates.size) {
            val node = candidates[i]
            val descInline = node.desc.trim().takeIf { it.isNotEmpty() }?.let(::parseInlineUsage)
            val textInline = node.text.trim().takeIf { it.isNotEmpty() }?.let(::parseInlineUsage)
            val inline = descInline ?: textInline
            if (inline != null && !isNoiseAppLabel(inline.appName) && node.rect.y >= STATUS_BAR_GUARD_Y) {
                addRowIfDistinctInFrame(found, inline.copy(rowY = node.rect.y))
                i += 1
                continue
            }
            val label = labelOf(node)
            val next = candidates.getOrNull(i + 1)
            val nextLabel = next?.let(::labelOf).orEmpty()
            val metric = parseStandaloneMetric(nextLabel)
            if (metric != null &&
                next != null &&
                label.isNotBlank() &&
                node.rect.y >= STATUS_BAR_GUARD_Y &&
                !isNoiseAppLabel(label) &&
                parseStandaloneMetric(label) == null &&
                kotlin.math.abs(next.rect.y - node.rect.y) <= SAME_ROW_TOLERANCE_PX
            ) {
                addRowIfDistinctInFrame(
                    found,
                    BatteryUsageEntry(
                        appName = label,
                        metricText = metric.first,
                        numericValue = metric.second,
                        unit = metric.third,
                        rowY = node.rect.y
                    )
                )
                i += 2
                continue
            }
            i += 1
        }
        if (found.isEmpty() && visible.isEmpty() && rawText.isNotBlank()) {
            for (line in rawText.lineSequence()) {
                val inline = parseInlineUsage(line.trim()) ?: continue
                if (!isNoiseAppLabel(inline.appName)) {
                    addRowIfDistinctInFrame(found, inline)
                }
            }
        }
        val sorted = sortBatteryEntries(found)
        return ExtractedBatteryRanking(entries = sorted, restrictedNotice = restricted)
    }

    /**
     * Merges a single frame's extracted rows into a cross-scroll map without dropping distinct rows
     * that share the same app name (e.g. `MCA 43.66%` and `MCA 18.25%`) and without doubling the
     * exact same row seen across overlapping scroll frames.
     */
    fun mergeBatteryUsageFrame(
        accumulated: LinkedHashMap<String, BatteryUsageEntry>,
        frameEntries: List<BatteryUsageEntry>
    ) {
        val seenInFrame = HashMap<String, Int>()
        for (entry in frameEntries) {
            val baseKey = "${entry.appName.normalize()}|${entry.metricText.normalize()}"
            if (entry.unit == "%") {
                // One app cannot appear twice with the exact same percentage share; HyperOS dual-node
                // headers/details often sit >180px apart and would otherwise duplicate the top row.
                accumulated.putIfAbsent("$baseKey#0", entry)
                continue
            }
            val occurrence = seenInFrame[baseKey] ?: 0
            seenInFrame[baseKey] = occurrence + 1
            val key = "$baseKey#$occurrence"
            accumulated.putIfAbsent(key, entry)
        }
    }

    /** Sorts extracted battery usage rows by unit priority (`%`, `mAh`, `h`, `min`) descending. */
    fun sortBatteryEntries(entries: Collection<BatteryUsageEntry>): List<BatteryUsageEntry> =
        entries.sortedWith(
            compareBy<BatteryUsageEntry> { unitSortRank(it.unit) }
                .thenByDescending { it.numericValue ?: -1.0 }
        )

    /**
     * Parses an optional requested top-N count from the user's goal (e.g. "第一名" -> 1,
     * "前三个" -> 3, "前五个" -> 5). Defaults to [defaultWhenUnspecified] (3) when unspecified.
     */
    fun parseRequestedTopN(goal: String, defaultWhenUnspecified: Int = 3): Int {
        val clean = goal.trim().lowercase(Locale.ROOT)
        if (clean.isEmpty()) return defaultWhenUnspecified.coerceIn(1, 10)
        TOP_ONE_REGEX.find(clean)?.let { return 1 }
        TOP_DIGIT_REGEX.find(clean)?.let { match ->
            val rawNum = match.groupValues[1].ifEmpty { match.groupValues[2] }
            return (rawNum.toIntOrNull() ?: defaultWhenUnspecified).coerceIn(1, 10)
        }
        TOP_CN_REGEX.find(clean)?.let { match ->
            val rawNum = match.groupValues[1].ifEmpty { match.groupValues[2] }
            val value = parseChineseNumeral(rawNum) ?: defaultWhenUnspecified
            return value.coerceIn(1, 10)
        }
        return defaultWhenUnspecified.coerceIn(1, 10)
    }

    /** Extracts real non-sensitive storage readout lines (sizes / free / used). */
    fun extractStorageDetails(nodes: List<A11yNode>): List<String> =
        nodes.asSequence()
            .filterNot { it.password || it.redacted }
            .map(::labelOf)
            .filter { label ->
                label.isNotBlank() && (STORAGE_SIZE_REGEX.containsMatchIn(label) ||
                    STORAGE_SUMMARY_MARKERS.any { label.lowercase(Locale.ROOT).contains(it) })
            }
            .distinct()
            .take(12)
            .toList()

    /** Extracts non-sensitive visible lines matching any supplied semantic hint. */
    fun extractMatchingLines(nodes: List<A11yNode>, hints: List<String>): List<String> {
        val needles = hints.map { it.normalize() }.filter { it.length >= 2 }
        if (needles.isEmpty()) return emptyList()
        return nodes.asSequence()
            .filterNot { it.password || it.redacted }
            .map(::labelOf)
            .filter { label ->
                val norm = label.normalize()
                norm.isNotEmpty() && needles.any { norm.contains(it) }
            }
            .distinct()
            .take(10)
            .toList()
    }

    /** Detects whether list items shifted position or changed text after a scroll gesture. */
    fun hasScrollDisplacement(before: List<A11yNode>, after: List<A11yNode>): Boolean {
        if (before.isEmpty() || after.isEmpty()) return false
        val beforeLabels = before.asSequence()
            .filterNot { it.password || it.redacted }
            .map { labelOf(it).normalize() }
            .filter { it.isNotEmpty() }
            .toList()
        val afterLabels = after.asSequence()
            .filterNot { it.password || it.redacted }
            .map { labelOf(it).normalize() }
            .filter { it.isNotEmpty() }
            .toList()
        if (beforeLabels.isEmpty() || afterLabels.isEmpty()) return false
        if (afterLabels.any { it !in beforeLabels } || beforeLabels.any { it !in afterLabels }) {
            return true
        }
        val beforePositions = before.filterNot { it.password || it.redacted }
            .associate { labelOf(it).normalize() to it.rect.y }
        return after.any { node ->
            if (node.password || node.redacted) return@any false
            val key = labelOf(node).normalize()
            val prevY = beforePositions[key]
            key.isNotEmpty() && prevY != null && kotlin.math.abs(prevY - node.rect.y) >= SCROLL_DELTA_MIN_PX
        }
    }

    /**
     * Returns true when [obs] already displays an actual battery detail page containing a live
     * readout (percentage/charging/remaining/ranking) rather than ambiguous settings rows like
     * "电池健康" / "电池优化".
     */
    fun isAlreadyOnBatteryPage(
        obs: GuiObservationSnapshot,
        alternatives: List<String> = AgentL2GuiIntentParser.BATTERY_ENTRY_HINTS
    ): Boolean = obs.nodes.isNotEmpty() &&
        matchHintIndices(obs.nodes, alternatives).isNotEmpty() &&
        (hasBatteryReadoutCue(obs.nodes) || extractBatteryUsageRanking(obs.nodes, obs.rawText).entries.isNotEmpty())

    private fun verifyBatteryPage(
        before: GuiObservationSnapshot,
        after: GuiObservationSnapshot,
        alternatives: List<String>,
        pageChanged: Boolean
    ): ActionVerification {
        if (after.nodes.isEmpty()) {
            return ActionVerification(ActionVerificationStatus.UNKNOWN, emptyList(), "empty_after_snapshot", pageChanged)
        }
        val matched = matchHintIndices(after.nodes, alternatives)
        val distinctCueCount = countDistinctHintsMatched(after.nodes, alternatives)
        val hasTopSettingsNoise = before.nodes.isNotEmpty() && !pageChanged
        val hasDetail = hasBatteryDetailCue(after.nodes)
        val isBatteryPage = !hasTopSettingsNoise &&
            matched.isNotEmpty() &&
            hasDetail &&
            (distinctCueCount >= 2 || pageChanged)
        return if (isBatteryPage) {
            ActionVerification(ActionVerificationStatus.SATISFIED, matched, "battery_page_reached", pageChanged)
        } else {
            val reason = if (!pageChanged) "page_unchanged" else "battery_page_not_confirmed"
            ActionVerification(ActionVerificationStatus.NOT_SATISFIED, emptyList(), reason, pageChanged)
        }
    }

    private fun verifyUsageRanking(
        after: GuiObservationSnapshot,
        alternatives: List<String>,
        pageChanged: Boolean
    ): ActionVerification {
        if (after.nodes.isEmpty()) {
            return ActionVerification(ActionVerificationStatus.UNKNOWN, emptyList(), "empty_after_snapshot", pageChanged)
        }
        val ranking = extractBatteryUsageRanking(after.nodes, after.rawText)
        val headerHits = matchHintIndices(after.nodes, alternatives)
        return when {
            ranking.entries.isNotEmpty() ->
                ActionVerification(ActionVerificationStatus.SATISFIED, headerHits, "usage_ranking_entries_visible", pageChanged)
            ranking.restrictedNotice != null ->
                ActionVerification(ActionVerificationStatus.SATISFIED, headerHits, "usage_ranking_os_restricted", pageChanged)
            else ->
                ActionVerification(ActionVerificationStatus.NOT_SATISFIED, emptyList(), "usage_ranking_not_visible", pageChanged)
        }
    }

    private fun verifyStoragePage(
        after: GuiObservationSnapshot,
        alternatives: List<String>,
        pageChanged: Boolean
    ): ActionVerification {
        if (after.nodes.isEmpty()) {
            return ActionVerification(ActionVerificationStatus.UNKNOWN, emptyList(), "empty_after_snapshot", pageChanged)
        }
        val details = extractStorageDetails(after.nodes)
        val hintHits = matchHintIndices(after.nodes, alternatives)
        return if (details.isNotEmpty() && (hintHits.isNotEmpty() || STORAGE_SIZE_REGEX.containsMatchIn(details.joinToString(" ")))) {
            ActionVerification(ActionVerificationStatus.SATISFIED, hintHits, "storage_info_visible", pageChanged)
        } else {
            ActionVerification(ActionVerificationStatus.NOT_SATISFIED, emptyList(), "storage_info_missing", pageChanged)
        }
    }

    /** Safe input verification: checks input node state without reading or logging secret values. */
    private fun verifyInputFieldState(
        before: GuiObservationSnapshot,
        after: GuiObservationSnapshot,
        expectNonEmpty: Boolean,
        pageChanged: Boolean
    ): ActionVerification {
        val afterInputs = after.nodes.filter { it.input }
        if (afterInputs.isEmpty()) {
            return if (pageChanged) {
                ActionVerification(ActionVerificationStatus.UNKNOWN, emptyList(), "input_field_not_visible_after", true)
            } else {
                ActionVerification(ActionVerificationStatus.NOT_SATISFIED, emptyList(), "no_input_field", false)
            }
        }
        val anySensitive = afterInputs.any { it.password || it.redacted }
        if (anySensitive) {
            // Never inspect or echo password field contents; verify only structural change.
            return if (pageChanged) {
                ActionVerification(ActionVerificationStatus.SATISFIED, afterInputs.map { it.index }.take(3), "sensitive_input_state_changed", true)
            } else {
                ActionVerification(ActionVerificationStatus.UNKNOWN, emptyList(), "sensitive_input_unverifiable", false)
            }
        }
        val beforeLengths = before.nodes.filter { it.input }.map { it.text.length }
        val afterLengths = afterInputs.map { it.text.length }
        val stateOk = if (expectNonEmpty) afterLengths.any { it > 0 } else afterLengths.all { it == 0 }
        return if (stateOk && (pageChanged || beforeLengths != afterLengths)) {
            ActionVerification(ActionVerificationStatus.SATISFIED, afterInputs.map { it.index }.take(3), "input_state_verified", pageChanged)
        } else if (stateOk) {
            ActionVerification(ActionVerificationStatus.SATISFIED, afterInputs.map { it.index }.take(3), "input_non_empty", pageChanged)
        } else {
            ActionVerification(ActionVerificationStatus.NOT_SATISFIED, emptyList(), "input_state_not_matched", pageChanged)
        }
    }

    private fun addRowIfDistinctInFrame(target: MutableList<BatteryUsageEntry>, entry: BatteryUsageEntry) {
        val normApp = entry.appName.normalize()
        val normMetric = entry.metricText.normalize()
        val duplicateSamePhysicalRow = target.any { existing ->
            existing.appName.normalize() == normApp &&
                existing.metricText.normalize() == normMetric &&
                (entry.unit == "%" ||
                    existing.rowY < 0 || entry.rowY < 0 ||
                    kotlin.math.abs(existing.rowY - entry.rowY) <= SAME_ROW_CONTAINER_TOLERANCE_PX)
        }
        if (!duplicateSamePhysicalRow) {
            target += entry
        }
    }

    private fun parseInlineUsage(raw: String): BatteryUsageEntry? {
        val trimmed = raw.trim()
        val match = INLINE_CN_USAGE_REGEX.matchEntire(trimmed)
            ?: INLINE_USAGE_REGEX.matchEntire(trimmed)
            ?: return null
        val app = match.groupValues[1].trim(' ', '-', ':', '：', '·', '|', ',')
        val numberStr = match.groupValues[2]
        val number = numberStr.toDoubleOrNull()
        val unit = normalizeUnit(match.groupValues[3])
        if (app.isEmpty() || app.length > 48 || app.all { it.isDigit() || it == '.' }) return null
        if (unit == "%" && (number == null || number !in 0.0..100.0)) return null
        return BatteryUsageEntry(app, "$numberStr${match.groupValues[3]}", number, unit)
    }

    private fun parseStandaloneMetric(raw: String): Triple<String, Double?, String>? {
        val trimmed = raw.trim()
        val match = STANDALONE_METRIC_REGEX.matchEntire(trimmed) ?: return null
        val number = match.groupValues[1].toDoubleOrNull()
        val unit = normalizeUnit(match.groupValues[2])
        if (unit == "%" && (number == null || number !in 0.0..100.0)) return null
        return Triple(trimmed, number, unit)
    }

    private fun normalizeUnit(raw: String): String = when {
        raw.equals("mah", ignoreCase = true) || raw == "毫安时" -> "mAh"
        raw.equals("h", ignoreCase = true) || raw == "小时" -> "h"
        raw.equals("min", ignoreCase = true) || raw == "分钟" -> "min"
        else -> "%"
    }

    private fun unitSortRank(unit: String): Int = when (unit) {
        "%" -> 0
        "mAh" -> 1
        "h" -> 2
        "min" -> 3
        else -> 4
    }

    private fun parseChineseNumeral(raw: String): Int? = when (raw) {
        "一" -> 1
        "二", "两" -> 2
        "三" -> 3
        "四" -> 4
        "五" -> 5
        "六" -> 6
        "七" -> 7
        "八" -> 8
        "九" -> 9
        "十" -> 10
        else -> null
    }

    private fun isNoiseAppLabel(label: String): Boolean {
        val norm = label.normalize()
        return norm.isEmpty() || NOISE_LABELS.any { norm == it || norm.startsWith("剩余") || norm.startsWith("预计") }
    }

    private fun hasBatteryReadoutCue(nodes: List<A11yNode>): Boolean =
        nodes.any { node ->
            if (node.password || node.redacted) return@any false
            val lower = labelOf(node).lowercase(Locale.ROOT)
            lower.contains("%") || BATTERY_READOUT_CUES.any { lower.contains(it) }
        }

    private fun hasBatteryDetailCue(nodes: List<A11yNode>): Boolean =
        nodes.any { node ->
            if (node.password || node.redacted) return@any false
            val lower = labelOf(node).lowercase(Locale.ROOT)
            lower.contains("%") || BATTERY_DETAIL_CUES.any { lower.contains(it) }
        }

    private fun matchHintIndices(nodes: List<A11yNode>, hints: List<String>): List<Int> {
        val needles = hints.map { it.normalize() }.filter { it.length >= 2 }
        if (needles.isEmpty()) return emptyList()
        return nodes.asSequence()
            .filterNot { it.password || it.redacted }
            .filter { node ->
                val text = node.text.normalize()
                val desc = node.desc.normalize()
                needles.any { needle ->
                    text == needle || desc == needle || text.contains(needle) || desc.contains(needle)
                }
            }
            .map { it.index }
            .take(AgentScreenTargetResolver.MAX_CANDIDATES)
            .toList()
    }

    private fun countDistinctHintsMatched(nodes: List<A11yNode>, hints: List<String>): Int {
        val needles = hints.map { it.normalize() }.filter { it.length >= 2 }.distinct()
        val corpus = nodes.asSequence()
            .filterNot { it.password || it.redacted }
            .map { "${it.text.normalize()} ${it.desc.normalize()}" }
            .toList()
        return needles.count { needle -> corpus.any { it.contains(needle) } }
    }

    private fun labelOf(node: A11yNode): String = node.text.trim().ifEmpty { node.desc.trim() }

    private fun GuiObservationSnapshot.toPageSnapshot(): ScreenPageSnapshot = ScreenPageSnapshot(
        displayId = displayId,
        sessionKey = sessionKey,
        packageName = packageName,
        generation = generation,
        nodes = nodes,
        windowId = windowId
    )

    private const val STATUS_BAR_GUARD_Y = 80
    private const val SAME_ROW_TOLERANCE_PX = 90
    private const val SAME_ROW_CONTAINER_TOLERANCE_PX = 180
    private const val SCROLL_DELTA_MIN_PX = 24

    private val INLINE_CN_USAGE_REGEX = Regex(
        """^(.{1,48}?)(?:应用耗电占比为|耗电占比为|耗电量为|使用占比为|耗电|占比|使用)(?:为|约|达)?\s*(\d{1,5}(?:\.\d+)?)\s*(%|mAh|mah|毫安时|小时|分钟|h|min)$""",
        RegexOption.IGNORE_CASE
    )
    private val INLINE_USAGE_REGEX = Regex(
        """^(.{1,48}?)[\s·:：|\-]+(\d{1,5}(?:\.\d+)?)\s*(%|mAh|mah|毫安时|小时|分钟|h|min)$""",
        RegexOption.IGNORE_CASE
    )
    private val STANDALONE_METRIC_REGEX = Regex(
        """^(\d{1,5}(?:\.\d+)?)\s*(%|mAh|mah|毫安时|小时|分钟|h|min)$""",
        RegexOption.IGNORE_CASE
    )
    private val TOP_ONE_REGEX = Regex(
        """(?:耗电|排)?第\s*(?:1|一)\s*(?:名|个|款|的应用)?|top\s*1\b|\btop\s+one\b|\bsingle\s+most\b|\bmost\s+battery[- ]draining\s+app\b|\bwhich\s+app\s+(?:uses|drains)\s+the\s+most\b"""
    )
    private val TOP_DIGIT_REGEX = Regex("""(?:前|top\s*)\s*(\d{1,2})\s*(?:名|个|款|项)?|(\d{1,2})\s*(?:个|名|款)最耗电""")
    private val TOP_CN_REGEX = Regex("""(?:前|最耗电的)\s*([一二两三四五六七八九十])\s*(?:名|个|款|项)?|([一二两三四五六七八九十])\s*(?:个|名|款)最耗电""")
    private val STORAGE_SIZE_REGEX = Regex("""\d+(?:\.\d+)?\s*(?:TB|GB|MB|KB)""", RegexOption.IGNORE_CASE)

    private val BATTERY_READOUT_CUES = listOf(
        "当前电量", "剩余电量", "耗电检测", "预计", "续航", "充电",
        "battery level", "battery usage", "charging", "remaining"
    )
    private val BATTERY_DETAIL_CUES = listOf(
        "耗电", "充电", "预计", "续航", "当前电量", "剩余电量", "省电模式", "超级省电",
        "电池保护", "电池健康", "battery usage", "battery level", "battery health",
        "power mode", "power usage", "battery saver", "charging", "remaining"
    )
    private val STORAGE_SUMMARY_MARKERS = listOf(
        "可用", "已用", "总计", "剩余", "available", "used", "total", "free", "storage"
    )
    private val RESTRICTION_MARKERS = listOf(
        "暂无耗电", "无耗电数据", "暂无数据", "受系统限制", "无法获取", "没有权限",
        "no usage data", "not available", "restricted", "permission denied", "no battery usage"
    )
    private val NOISE_LABELS = setOf(
        "电池", "电量", "耗电排行", "应用耗电", "耗电详情", "耗电占比", "电池用量", "省电模式", "超级省电",
        "当前电量", "battery", "battery usage", "power usage", "apps", "app usage", "charging"
    )
}
