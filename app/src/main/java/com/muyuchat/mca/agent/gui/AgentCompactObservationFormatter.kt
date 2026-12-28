package com.muyuchat.mca.agent.gui

import com.muyuchat.core.dsh.a11y.policy.A11yNode
import com.muyuchat.core.dsh.a11y.policy.A11yNodeRef
import com.muyuchat.mca.agent.tools.AgentScreenRegionAnalyzer
import com.muyuchat.mca.agent.tools.AgentScreenTargetResolver
import com.muyuchat.mca.agent.tools.ScreenRegionAnalysis
import com.muyuchat.mca.agent.tools.ScreenRegionKind
import java.util.Locale

/** One numbered row emitted by [AgentCompactObservationFormatter], bound to one snapshot. */
data class CompactObservationRow(
    val rowNumber: Int,
    val nodeIndex: Int,
    val label: String,
    val clickable: Boolean,
    val input: Boolean,
    val checked: Boolean?,
    val scrollable: Boolean,
    val ref: A11yNodeRef
)

/**
 * Snapshot-bound compact page observation for small local planning models.
 *
 * Numbered rows are only valid for the exact `(windowId, generation)` captured when formatted;
 * callers must reject or re-observe if the live screen snapshot advances.
 */
data class CompactObservation(
    val text: String,
    val windowId: Int,
    val generation: Long,
    val packageName: String,
    val region: String,
    val scrollHint: String,
    val rows: List<CompactObservationRow>,
    val truncated: Boolean
) {
    /** Returns true only when [snapshot] matches the exact `(windowId, generation)` binding. */
    fun isFreshFor(snapshot: GuiObservationSnapshot): Boolean =
        snapshot.windowId == windowId && snapshot.generation == generation

    /** Resolves a 1-based row number only when the caller confirms the snapshot has not changed. */
    fun resolveRow(
        rowNumber: Int,
        currentWindowId: Int,
        currentGeneration: Long
    ): CompactObservationRow? {
        if (currentWindowId != windowId || currentGeneration != generation) return null
        return rows.firstOrNull { it.rowNumber == rowNumber }
    }
}

/**
 * Pure, device-agnostic formatter turning verbose accessibility trees into tiny, bounded,
 * snapshot-bound observations while preserving Chinese labels, numbers, units, and toggle states.
 *
 * Strictly excludes `password` and `redacted` nodes so credentials never enter model prompts.
 */
object AgentCompactObservationFormatter {

    const val DEFAULT_MAX_ROWS: Int = 32
    const val DEFAULT_MAX_CHARS: Int = 800
    const val DEFAULT_MAX_ROW_CHARS: Int = 48
    const val DEFAULT_MAX_LAST_CHARS: Int = 80

    /** Formats [snapshot] into a bounded, snapshot-bound [CompactObservation]. */
    fun format(
        snapshot: GuiObservationSnapshot,
        targetHints: List<String> = emptyList(),
        regionHint: String? = null,
        lastResult: String? = null,
        maxRows: Int = DEFAULT_MAX_ROWS,
        maxChars: Int = DEFAULT_MAX_CHARS,
        maxRowChars: Int = DEFAULT_MAX_ROW_CHARS,
        canScrollUp: Boolean? = null,
        canScrollDown: Boolean? = null
    ): CompactObservation {
        val safeMaxRows = maxRows.coerceIn(1, 64)
        val safeMaxChars = maxChars.coerceIn(160, 4_096)
        val safeMaxRowChars = maxRowChars.coerceIn(16, 120)

        val analysis = AgentScreenRegionAnalyzer.analyze(
            nodes = snapshot.nodes,
            screenWidth = snapshot.widthPx,
            screenHeight = snapshot.heightPx,
            targetHints = targetHints,
            regionHint = regionHint
        )
        val resolvedRegion = resolveRegionLabel(
            regionHint = regionHint,
            isTwoPane = analysis.isTwoPane,
            regions = analysis.regions.map { it.kind },
            preferredKind = analysis.scrollableCandidates.firstOrNull()?.kind
        )
        val hasScrollable = analysis.scrollableCandidates.any { !it.isPickerOrControl } ||
            snapshot.nodes.any { it.scrollable && !AgentScreenRegionAnalyzer.isPickerControlClass(it.cls) }
        val scrollHint = resolveScrollHint(hasScrollable, canScrollUp, canScrollDown)

        val pageLabel = buildPageLabel(snapshot)
        val headerLines = listOf(
            "page=$pageLabel",
            "region=$resolvedRegion",
            "gen=${snapshot.generation} win=${snapshot.windowId}"
        )
        val footerLines = buildList {
            add("scroll=$scrollHint")
            val compactLast = lastResult?.let(::normalizeInline)?.takeIf { it.isNotEmpty() }
                ?.take(DEFAULT_MAX_LAST_CHARS)
            if (compactLast != null) add("last=$compactLast")
        }

        val headerText = headerLines.joinToString("\n")
        val footerText = footerLines.joinToString("\n")
        val reservedChars = headerText.length + footerText.length + 2
        val rowBudgetChars = (safeMaxChars - reservedChars).coerceAtLeast(0)

        val candidates = if (snapshot.nodes.isNotEmpty()) {
            collectNodeCandidates(snapshot, analysis, targetHints, safeMaxRowChars)
        } else {
            collectRawTextCandidates(snapshot.rawText, snapshot.generation, safeMaxRowChars)
        }

        val picked = ArrayList<RowCandidate>(minOf(candidates.size, safeMaxRows))
        var usedChars = 0
        var truncated = false
        for (candidate in candidates) {
            if (picked.size >= safeMaxRows) {
                truncated = true
                break
            }
            val provisionalRowNum = picked.size + 1
            val lineLen = "$provisionalRowNum:${candidate.display}".length
            val extra = if (picked.isEmpty()) lineLen else lineLen + 1
            if (usedChars + extra > rowBudgetChars) {
                truncated = true
                break
            }
            picked += candidate
            usedChars += extra
        }
        // Restore visual order (grouping [header] -> [left-nav] -> [detail] on two-pane screens);
        // numbering 1..N stays compact while section markers stay strictly inside rowBudgetChars.
        if (analysis.isTwoPane) {
            picked.sortWith(compareBy<RowCandidate> { paneSortOrder(it.paneTag) }.thenBy { it.order })
        } else {
            picked.sortBy { it.order }
        }
        val chosenRows = ArrayList<CompactObservationRow>(picked.size)
        val rowLines = ArrayList<String>(picked.size + 4)
        var lastPaneTag = ""
        var markerCharsUsed = 0
        val markerBudget = (rowBudgetChars - usedChars).coerceAtLeast(0)
        picked.forEachIndexed { idx, candidate ->
            val tag = candidate.paneTag
            if (analysis.isTwoPane && tag.isNotEmpty() && tag != lastPaneTag) {
                val markerCost = tag.length + 1
                if (markerCharsUsed + markerCost <= markerBudget) {
                    rowLines += tag
                    markerCharsUsed += markerCost
                    lastPaneTag = tag
                }
            }
            val rowNum = idx + 1
            rowLines += "$rowNum:${candidate.display}"
            chosenRows += CompactObservationRow(
                rowNumber = rowNum,
                nodeIndex = candidate.nodeIndex,
                label = candidate.display,
                clickable = candidate.clickable,
                input = candidate.input,
                checked = candidate.checked,
                scrollable = candidate.scrollable,
                ref = candidate.ref
            )
        }

        val text = buildString {
            append(headerText)
            if (rowLines.isNotEmpty()) {
                append('\n')
                append(rowLines.joinToString("\n"))
            }
            append('\n')
            append(footerText)
        }
        return CompactObservation(
            text = text,
            windowId = snapshot.windowId,
            generation = snapshot.generation,
            packageName = snapshot.packageName,
            region = resolvedRegion,
            scrollHint = scrollHint,
            rows = chosenRows,
            truncated = truncated
        )
    }

    /** Convenience helper returning only the formatted prompt string. */
    fun formatText(
        snapshot: GuiObservationSnapshot,
        targetHints: List<String> = emptyList(),
        regionHint: String? = null,
        lastResult: String? = null,
        maxRows: Int = DEFAULT_MAX_ROWS,
        maxChars: Int = DEFAULT_MAX_CHARS
    ): String = format(
        snapshot = snapshot,
        targetHints = targetHints,
        regionHint = regionHint,
        lastResult = lastResult,
        maxRows = maxRows,
        maxChars = maxChars
    ).text

    private data class RowCandidate(
        val priority: Int,
        val order: Int,
        val nodeIndex: Int,
        val display: String,
        val dedupeKey: String,
        val paneTag: String,
        val clickable: Boolean,
        val input: Boolean,
        val checked: Boolean?,
        val scrollable: Boolean,
        val ref: A11yNodeRef
    )

    private fun paneSortOrder(tag: String): Int = when (tag) {
        "[header]" -> 0
        "[left-nav]" -> 1
        "[detail]" -> 2
        else -> 3
    }

    private fun collectNodeCandidates(
        snapshot: GuiObservationSnapshot,
        analysis: ScreenRegionAnalysis,
        targetHints: List<String>,
        maxRowChars: Int
    ): List<RowCandidate> {
        val needles = targetHints.map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }
        val nodesByIndex = snapshot.nodes.associateBy { it.index }
        val screenHeight = analysis.screenHeight
        val ranked = ArrayList<RowCandidate>(snapshot.nodes.size)
        for ((order, node) in snapshot.nodes.withIndex()) {
            if (node.password || node.redacted) continue
            val rawLabel = node.text.trim().ifEmpty { node.desc.trim() }
            val normalized = normalizeInline(rawLabel)
            if (normalized.isEmpty() && !node.input) continue
            if (isLikelyMaskedValue(normalized)) continue

            val isHeader = AgentScreenTargetResolver.isHeaderOrTitleNode(node, nodesByIndex, screenHeight)
            val paneTag = when {
                isHeader -> "[header]"
                analysis.isTwoPane -> when (AgentScreenRegionAnalyzer.paneKindForNode(node, analysis)) {
                    ScreenRegionKind.SIDEBAR -> "[left-nav]"
                    ScreenRegionKind.MAIN_CONTENT -> "[detail]"
                    else -> ""
                }
                else -> ""
            }
            val scrollMarker = if (node.scrollable && !AgentScreenRegionAnalyzer.isPickerControlClass(node.cls)) {
                "[scroll]"
            } else {
                ""
            }
            val stateTag = listOf(stateTagFor(node), scrollMarker).filter { it.isNotEmpty() }.joinToString(" ")
            val baseLabel = if (normalized.isEmpty()) "[INPUT]" else normalized.take(maxRowChars)
            val display = if (stateTag.isEmpty()) baseLabel else "$baseLabel $stateTag".take(maxRowChars + stateTag.length + 1)
            val lower = normalized.lowercase(Locale.ROOT)
            val matchesHint = needles.isNotEmpty() && needles.any { lower.contains(it) }
            val hasMeasure = UNIT_OR_NUMBER_REGEX.containsMatchIn(normalized)
            val priority = when {
                matchesHint -> 0
                stateTagFor(node).isNotEmpty() || node.input -> 1
                node.clickable -> 2
                hasMeasure -> 3
                else -> 4
            }
            val checkedState = when (node.checkable) {
                true -> node.checked
                false -> null
                null -> if (isToggleLike(node.cls) || node.checked) node.checked else null
            }
            ranked += RowCandidate(
                priority = priority,
                order = order,
                nodeIndex = node.index,
                display = display,
                dedupeKey = "$paneTag:${display.lowercase(Locale.ROOT)}",
                paneTag = paneTag,
                clickable = node.clickable,
                input = node.input,
                checked = checkedState,
                scrollable = node.scrollable,
                ref = node.ref
            )
        }
        // Return in priority order so truncation preserves target-hint and control rows first.
        val seen = HashSet<String>()
        return ranked
            .sortedWith(compareBy<RowCandidate> { it.priority }.thenBy { it.order })
            .filter { seen.add(it.dedupeKey) }
    }

    private fun collectRawTextCandidates(
        rawText: String,
        generation: Long,
        maxRowChars: Int
    ): List<RowCandidate> {
        if (rawText.isBlank()) return emptyList()
        val seen = HashSet<String>()
        val out = ArrayList<RowCandidate>()
        var idx = 0
        for (line in rawText.lineSequence()) {
            val normalized = normalizeInline(line)
            if (normalized.isEmpty() || isLikelyMaskedValue(normalized)) continue
            val redactedLine = redactInlineSensitiveValue(normalized).take(maxRowChars)
            if (!seen.add(redactedLine.lowercase(Locale.ROOT))) continue
            out += RowCandidate(
                priority = 2,
                order = idx,
                nodeIndex = idx,
                display = redactedLine,
                dedupeKey = redactedLine.lowercase(Locale.ROOT),
                paneTag = "",
                clickable = false,
                input = false,
                checked = null,
                scrollable = false,
                ref = A11yNodeRef(generation = generation.coerceAtLeast(0L), index = idx.coerceAtMost(999))
            )
            idx += 1
        }
        return out
    }

    private fun buildPageLabel(snapshot: GuiObservationSnapshot): String {
        val pkg = snapshot.packageName.trim().ifEmpty { "unknown" }
        val title = snapshot.nodes.asSequence()
            .filterNot { it.password || it.redacted }
            .map { normalizeInline(it.text.trim().ifEmpty { it.desc.trim() }) }
            .firstOrNull { it.isNotEmpty() && !it.equals(pkg, ignoreCase = true) && !isLikelyMaskedValue(it) }
            ?.take(24)
        return if (title != null) "$pkg/$title" else pkg
    }

    private fun resolveRegionLabel(
        regionHint: String?,
        isTwoPane: Boolean,
        regions: List<ScreenRegionKind>,
        preferredKind: ScreenRegionKind?
    ): String {
        val hinted = AgentScreenRegionAnalyzer.normalizeRegionHint(regionHint)
        return when (hinted ?: preferredKind) {
            ScreenRegionKind.DIALOG -> "dialog"
            ScreenRegionKind.SIDEBAR -> "sidebar"
            ScreenRegionKind.MAIN_CONTENT -> if (isTwoPane) "right" else "main"
            else -> when {
                ScreenRegionKind.DIALOG in regions -> "dialog"
                isTwoPane -> "all"
                regions.isEmpty() -> "all"
                else -> "main"
            }
        }
    }

    private fun resolveScrollHint(
        hasScrollable: Boolean,
        canScrollUp: Boolean?,
        canScrollDown: Boolean?
    ): String = when {
        canScrollUp == true && canScrollDown == true -> "both"
        canScrollDown == true -> "down"
        canScrollUp == true -> "up"
        canScrollUp == false && canScrollDown == false -> "none"
        hasScrollable -> "both"
        else -> "none"
    }

    private fun stateTagFor(node: A11yNode): String {
        val tags = ArrayList<String>(4)
        when (node.checkable) {
            true -> tags += if (node.checked) "[ON]" else "[OFF]"
            false -> if (node.selected) tags += "[sel]"
            null -> when {
                isToggleLike(node.cls) -> tags += if (node.checked) "[ON]" else "[OFF]"
                node.checked -> tags += "[checked]"
                node.selected -> tags += "[sel]"
            }
        }
        if (node.enabled == false) tags += "[disabled]"
        if (!node.password && !node.redacted) {
            node.stateDescription?.trim()?.takeIf { it.isNotEmpty() }?.let { state ->
                if (!isLikelyMaskedValue(state)) {
                    tags += "[state=${normalizeInline(state).take(24)}]"
                }
            }
            val cur = node.rangeCurrent
            val min = node.rangeMin
            val max = node.rangeMax
            if (cur != null && min != null && max != null && cur.isFinite() && min.isFinite() && max.isFinite()) {
                tags += "[val=${formatRangeNum(cur)}/${formatRangeNum(min)}..${formatRangeNum(max)}]"
            } else if (cur != null && cur.isFinite()) {
                tags += "[val=${formatRangeNum(cur)}]"
            }
        }
        return tags.joinToString(" ")
    }

    private fun formatRangeNum(value: Float): String =
        if (value == value.toInt().toFloat()) value.toInt().toString() else String.format(Locale.ROOT, "%.1f", value)

    private fun isToggleLike(cls: String): Boolean {
        val lower = cls.lowercase(Locale.ROOT)
        return TOGGLE_CLASS_MARKERS.any { lower.contains(it) }
    }

    private fun normalizeInline(raw: String): String =
        raw.replace(WHITESPACE_REGEX, " ").trim()

    private fun isLikelyMaskedValue(raw: String): Boolean =
        MASKED_BULLETS_REGEX.containsMatchIn(raw)

    private fun redactInlineSensitiveValue(raw: String): String =
        INLINE_SECRET_KV_REGEX.replace(raw) { match -> "${match.groupValues[1]}=[REDACTED]" }

    private val TOGGLE_CLASS_MARKERS = listOf(
        "switch", "togglebutton", "checkbox", "radiobutton", "checkedtextview"
    )
    private val WHITESPACE_REGEX = Regex("""\s+""")
    private val UNIT_OR_NUMBER_REGEX = Regex("""\d+(?:\.\d+)?\s*(?:%|GB|MB|KB|TB|Hz|dB|mAh|ms|s|℃|°C)?""", RegexOption.IGNORE_CASE)
    private val MASKED_BULLETS_REGEX = Regex("""[•●\*]{4,}""")
    private val INLINE_SECRET_KV_REGEX = Regex(
        """((?<![A-Za-z])(?:password|passwd|otp|pin|cvv|secret|token)(?![A-Za-z])|密码|验证码)\s*[:=：]\s*\S+""",
        RegexOption.IGNORE_CASE
    )
}
