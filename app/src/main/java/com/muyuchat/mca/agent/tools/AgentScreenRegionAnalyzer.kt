package com.muyuchat.mca.agent.tools

import com.muyuchat.core.dsh.a11y.policy.A11yNode
import com.muyuchat.core.dsh.a11y.policy.A11yPoint
import com.muyuchat.core.dsh.a11y.policy.A11yRect
import java.util.Locale

/** Coarse semantic region classification derived strictly from geometry, class, and flags. */
enum class ScreenRegionKind {
    HEADER,
    SIDEBAR,
    MAIN_CONTENT,
    BOTTOM_NAV,
    DIALOG,
    OVERLAY,
    INPUT,
    SCROLL_REGION
}

/** One classified screen region or scrollable container. */
data class AnalyzedScreenRegion(
    val node: A11yNode,
    val kind: ScreenRegionKind,
    val visibleBounds: A11yRect,
    val score: Double,
    val isPickerOrControl: Boolean,
    val containsTargetHints: Boolean,
    val matchedHintCount: Int,
    val labelPreview: String
)

/** Result of choosing a scroll container and safe in-container gesture swipe endpoints. */
data class ScreenScrollTargetPlan(
    val selected: AnalyzedScreenRegion?,
    val candidates: List<AnalyzedScreenRegion>,
    val swipeStart: A11yPoint?,
    val swipeEnd: A11yPoint?,
    val reason: String
)

/** Full region breakdown of one accessibility snapshot. */
data class ScreenRegionAnalysis(
    val screenWidth: Int,
    val screenHeight: Int,
    val isTwoPane: Boolean,
    val regions: List<AnalyzedScreenRegion>,
    val scrollableCandidates: List<AnalyzedScreenRegion>,
    val twoPaneDividerX: Int? = null
)

/**
 * Pure, device-agnostic page region classifier and scroll-container scorer.
 *
 * Uses zero Android imports, zero hardcoded coordinates, and zero device-model or OEM whitelists.
 * Distinguishes two-pane tablet/split layouts (left navigation sidebar vs right detail pane),
 * modal dialogs, headers, bottom navigation, inputs, and tiny inline pickers (`Spinner`, `SeekBar`)
 * so scrolling moves the intended list container instead of the first or last DFS scrollable node.
 */
object AgentScreenRegionAnalyzer {

    /** Classifies visible nodes and scores all scrollable containers for the current screen. */
    fun analyze(
        nodes: List<A11yNode>,
        screenWidth: Int = 0,
        screenHeight: Int = 0,
        targetHints: List<String> = emptyList(),
        regionHint: String? = null
    ): ScreenRegionAnalysis {
        if (nodes.isEmpty()) {
            return ScreenRegionAnalysis(
                screenWidth = screenWidth.coerceAtLeast(0),
                screenHeight = screenHeight.coerceAtLeast(0),
                isTwoPane = false,
                regions = emptyList(),
                scrollableCandidates = emptyList()
            )
        }
        val inferredW = if (screenWidth > 0) screenWidth else nodes.maxOfOrNull { it.rect.x + it.rect.w } ?: 0
        val inferredH = if (screenHeight > 0) screenHeight else nodes.maxOfOrNull { it.rect.y + it.rect.h } ?: 0
        val width = inferredW.coerceAtLeast(1)
        val height = inferredH.coerceAtLeast(1)
        val screenRect = A11yRect(0, 0, width, height)
        val screenArea = screenRect.area.toDouble().coerceAtLeast(1.0)
        val normalizedHints = targetHints.map { it.normalize() }.filter { it.length >= 2 }.distinct()
        val normalizedRegionHint = normalizeRegionHint(regionHint)

        val visibleNodes = nodes.mapNotNull { node ->
            val clipped = intersectRect(node.rect, screenRect) ?: return@mapNotNull null
            if (clipped.w <= 0 || clipped.h <= 0) return@mapNotNull null
            node to clipped
        }

        val largePanes = visibleNodes.filter { (node, rect) ->
            !isPickerControlClass(node.cls) &&
                rect.h >= height * PANE_MIN_HEIGHT_RATIO &&
                rect.w >= width * PANE_MIN_WIDTH_RATIO &&
                (node.scrollable || isPreferredScrollContainerClass(node.cls))
        }
        val twoPaneDividerX = detectTwoPaneDivider(largePanes.map { it.second }, width, height)
            ?: detectLeftColumnPlusRightNodes(largePanes, visibleNodes, width, height)
            ?: detectClusteredTwoPane(visibleNodes, width, height)
        val isTwoPane = twoPaneDividerX != null
        val nonPickerScrollableCount = visibleNodes.count { (node, _) ->
            node.scrollable && !isPickerControlClass(node.cls)
        }
        val hasDialogOverlay = visibleNodes.any { (node, rect) ->
            isDialogLike(node, rect, width, height, isTwoPane)
        }

        val regions = visibleNodes.map { (node, rect) ->
            val isPicker = isPickerControlClass(node.cls)
            val kind = classifyNode(node, rect, width, height, isTwoPane)
            val hintMatches = if (normalizedHints.isNotEmpty() && (node.scrollable || kind == ScreenRegionKind.DIALOG || kind == ScreenRegionKind.SIDEBAR || kind == ScreenRegionKind.MAIN_CONTENT)) {
                countHintsInside(visibleNodes, node, rect, normalizedHints)
            } else {
                0
            }
            val score = if (node.scrollable) {
                scoreScrollable(
                    node = node,
                    rect = rect,
                    kind = kind,
                    isPicker = isPicker,
                    hasNonPicker = nonPickerScrollableCount > 0,
                    screenArea = screenArea,
                    isTwoPane = isTwoPane,
                    hasDialogOverlay = hasDialogOverlay,
                    matchedHintCount = hintMatches,
                    requestedRegion = normalizedRegionHint
                )
            } else {
                0.0
            }
            val label = node.text.ifBlank { node.desc }.trim().take(MAX_LABEL_PREVIEW_CHARS)
            AnalyzedScreenRegion(
                node = node,
                kind = kind,
                visibleBounds = rect,
                score = score,
                isPickerOrControl = isPicker,
                containsTargetHints = hintMatches > 0,
                matchedHintCount = hintMatches,
                labelPreview = if (node.password || node.redacted) "" else label
            )
        }

        val scrollableCandidates = regions
            .filter { it.node.scrollable }
            .sortedWith(
                compareByDescending<AnalyzedScreenRegion> { it.score }
                    .thenByDescending { it.matchedHintCount }
                    .thenByDescending { it.visibleBounds.area }
                    .thenBy { it.node.depth }
            )

        return ScreenRegionAnalysis(
            screenWidth = width,
            screenHeight = height,
            isTwoPane = isTwoPane,
            regions = regions,
            scrollableCandidates = scrollableCandidates,
            twoPaneDividerX = twoPaneDividerX
        )
    }

    /**
     * Selects the best scrollable container for a scroll action and computes safe gesture swipe
     * endpoints strictly inside the selected container bounds.
     */
    fun selectScrollTarget(
        nodes: List<A11yNode>,
        forward: Boolean = true,
        horizontal: Boolean = false,
        screenWidth: Int = 0,
        screenHeight: Int = 0,
        targetHints: List<String> = emptyList(),
        regionHint: String? = null,
        containerIndex: Int? = null,
        targetBounds: A11yRect? = null
    ): ScreenScrollTargetPlan {
        val analysis = analyze(nodes, screenWidth, screenHeight, targetHints, regionHint)
        val screenRect = A11yRect(0, 0, analysis.screenWidth.coerceAtLeast(1), analysis.screenHeight.coerceAtLeast(1))
        val clippedTarget = targetBounds?.takeIf { it.w > 0 && it.h > 0 }
            ?.let { intersectRect(it, screenRect) }

        if (clippedTarget != null) {
            val bestOverlap = analysis.scrollableCandidates
                .mapNotNull { candidate ->
                    val overlap = intersectionArea(candidate.visibleBounds, clippedTarget)
                    if (overlap > 0L) candidate to overlap else null
                }
                .maxWithOrNull(
                    compareBy<Pair<AnalyzedScreenRegion, Long>> { !it.first.isPickerOrControl }
                        .thenBy { it.second }
                        .thenBy { it.first.score }
                )?.first
            val swipeRect = bestOverlap?.visibleBounds?.let { intersectRect(it, clippedTarget) ?: clippedTarget }
                ?: clippedTarget
            val swipe = computeSwipePoints(swipeRect, forward, horizontal, analysis.screenWidth, analysis.screenHeight)
            return ScreenScrollTargetPlan(
                selected = bestOverlap,
                candidates = analysis.scrollableCandidates,
                swipeStart = swipe?.first,
                swipeEnd = swipe?.second,
                reason = if (bestOverlap != null) "matched_target_bounds" else "explicit_target_bounds"
            )
        }

        if (containerIndex != null) {
            val indexed = analysis.scrollableCandidates.getOrNull(containerIndex)
            return if (indexed != null) {
                val swipe = computeSwipePoints(indexed.visibleBounds, forward, horizontal, analysis.screenWidth, analysis.screenHeight)
                ScreenScrollTargetPlan(
                    selected = indexed,
                    candidates = analysis.scrollableCandidates,
                    swipeStart = swipe?.first,
                    swipeEnd = swipe?.second,
                    reason = "explicit_container_index"
                )
            } else {
                ScreenScrollTargetPlan(
                    selected = null,
                    candidates = analysis.scrollableCandidates,
                    swipeStart = null,
                    swipeEnd = null,
                    reason = "container_index_out_of_range"
                )
            }
        }

        val chosen = analysis.scrollableCandidates.firstOrNull()
            ?: return ScreenScrollTargetPlan(
                selected = null,
                candidates = emptyList(),
                swipeStart = null,
                swipeEnd = null,
                reason = "no_scrollable_container"
            )
        val swipe = if (!chosen.isPickerOrControl) {
            computeSwipePoints(chosen.visibleBounds, forward, horizontal, analysis.screenWidth, analysis.screenHeight)
        } else {
            null
        }
        val reason = when {
            normalizeRegionHint(regionHint) != null && chosen.kind == normalizeRegionHint(regionHint) ->
                "matched_region_hint:${chosen.kind.name.lowercase(Locale.ROOT)}"
            chosen.containsTargetHints ->
                "matched_target_hints:${chosen.kind.name.lowercase(Locale.ROOT)}"
            chosen.kind == ScreenRegionKind.DIALOG -> "dialog_precedence"
            analysis.isTwoPane && chosen.kind == ScreenRegionKind.MAIN_CONTENT -> "two_pane_main_content"
            else -> "highest_score:${chosen.kind.name.lowercase(Locale.ROOT)}"
        }
        return ScreenScrollTargetPlan(
            selected = chosen,
            candidates = analysis.scrollableCandidates,
            swipeStart = swipe?.first,
            swipeEnd = swipe?.second,
            reason = reason
        )
    }

    /**
     * Computes gesture swipe endpoints strictly inside [bounds], never using hardcoded screen
     * coordinates. Returns `null` when [bounds] is too small for a safe drag.
     */
    fun computeSwipePoints(
        bounds: A11yRect,
        forward: Boolean = true,
        horizontal: Boolean = false,
        screenWidth: Int = 0,
        screenHeight: Int = 0
    ): Pair<A11yPoint, A11yPoint>? {
        val clipped = if (screenWidth > 0 && screenHeight > 0) {
            intersectRect(bounds, A11yRect(0, 0, screenWidth, screenHeight)) ?: return null
        } else {
            bounds.takeIf { it.w > 0 && it.h > 0 } ?: return null
        }
        val marginX = minOf(SWIPE_EDGE_MARGIN_PX, (clipped.w / 8).coerceAtLeast(1))
        val marginY = minOf(SWIPE_EDGE_MARGIN_PX, (clipped.h / 8).coerceAtLeast(1))
        val minX = clipped.x + marginX
        val maxX = clipped.x + clipped.w - marginX
        val minY = clipped.y + marginY
        val maxY = clipped.y + clipped.h - marginY
        if (maxX <= minX || maxY <= minY) return null

        return if (!horizontal) {
            val span = maxY - minY
            if (span < MIN_SWIPE_DISTANCE_PX) return null
            val midX = (minX + maxX) / 2
            val lowY = minY + (span * SWIPE_END_FRACTION).toInt().coerceIn(0, span)
            val highY = minY + (span * SWIPE_START_FRACTION).toInt().coerceIn(0, span)
            if (kotlin.math.abs(lowY - highY) < MIN_SWIPE_DISTANCE_PX) return null
            if (forward) A11yPoint(midX, lowY) to A11yPoint(midX, highY)
            else A11yPoint(midX, highY) to A11yPoint(midX, lowY)
        } else {
            val span = maxX - minX
            if (span < MIN_SWIPE_DISTANCE_PX) return null
            val midY = (minY + maxY) / 2
            val rightX = minX + (span * SWIPE_END_FRACTION).toInt().coerceIn(0, span)
            val leftX = minX + (span * SWIPE_START_FRACTION).toInt().coerceIn(0, span)
            if (kotlin.math.abs(rightX - leftX) < MIN_SWIPE_DISTANCE_PX) return null
            if (forward) A11yPoint(rightX, midY) to A11yPoint(leftX, midY)
            else A11yPoint(leftX, midY) to A11yPoint(rightX, midY)
        }
    }

    /** True for inline picker/slider controls that should not beat list/scroll containers. */
    fun isPickerControlClass(cls: String): Boolean {
        val lower = cls.lowercase(Locale.ROOT)
        return PICKER_CLASS_MARKERS.any { lower.contains(it) }
    }

    /** True for primary vertical/horizontal content scrolling containers. */
    fun isPreferredScrollContainerClass(cls: String): Boolean {
        val lower = cls.lowercase(Locale.ROOT)
        return PREFERRED_CONTAINER_MARKERS.any { lower.contains(it) }
    }

    /** Returns the primary left-navigation sidebar bounds when [analysis] is two-pane. */
    fun sidebarPaneBounds(analysis: ScreenRegionAnalysis): A11yRect? {
        if (!analysis.isTwoPane) return null
        return analysis.regions
            .filter { it.kind == ScreenRegionKind.SIDEBAR && !it.isPickerOrControl }
            .maxByOrNull { it.visibleBounds.area }
            ?.visibleBounds
    }

    /** Returns the primary right/detail content bounds when [analysis] is two-pane. */
    fun mainContentPaneBounds(analysis: ScreenRegionAnalysis): A11yRect? {
        if (!analysis.isTwoPane) return null
        return analysis.regions
            .filter { it.kind == ScreenRegionKind.MAIN_CONTENT && !it.isPickerOrControl }
            .maxByOrNull { it.visibleBounds.area }
            ?.visibleBounds
    }

    /**
     * Returns the effective vertical divider X coordinate for a two-pane [analysis], preferring
     * the geometry-inferred divider captured during [analyze] and falling back to pane bounds.
     */
    fun effectiveTwoPaneDividerX(analysis: ScreenRegionAnalysis): Int? {
        if (!analysis.isTwoPane) return null
        analysis.twoPaneDividerX?.takeIf { it > 0 && it < analysis.screenWidth }?.let { return it }
        val sidebar = sidebarPaneBounds(analysis)
        val main = mainContentPaneBounds(analysis)
        val fallback = when {
            sidebar != null && main != null -> minOf(sidebar.x + sidebar.w, main.x)
            sidebar != null -> sidebar.x + sidebar.w
            main != null -> main.x
            else -> null
        }
        return fallback?.takeIf { it > 0 && it < analysis.screenWidth }
    }

    /**
     * Classifies [node] into [ScreenRegionKind.SIDEBAR], [ScreenRegionKind.MAIN_CONTENT], or
     * `null` on a two-pane layout using the effective vertical divider so top-of-detail controls
     * above the scrollable list (e.g. action-bar switches) remain in [ScreenRegionKind.MAIN_CONTENT]
     * while bridging full-width chrome returns `null`.
     */
    fun paneKindForNode(node: A11yNode, analysis: ScreenRegionAnalysis): ScreenRegionKind? {
        if (!analysis.isTwoPane || node.rect.w <= 0 || node.rect.h <= 0) return null
        val dividerX = effectiveTwoPaneDividerX(analysis) ?: return null
        val left = node.rect.x
        val right = node.rect.x + node.rect.w
        val centerX = left + node.rect.w / 2
        val crossesDivider = left < dividerX - PANE_OVERLAP_TOLERANCE_PX &&
            right > dividerX + PANE_OVERLAP_TOLERANCE_PX
        if (crossesDivider) return null
        return when {
            left >= dividerX - PANE_OVERLAP_TOLERANCE_PX && centerX >= dividerX ->
                ScreenRegionKind.MAIN_CONTENT
            right <= dividerX + PANE_OVERLAP_TOLERANCE_PX && centerX < dividerX ->
                ScreenRegionKind.SIDEBAR
            else -> null
        }
    }

    /** Normalizes optional user/planner region hint text into a [ScreenRegionKind]. */
    fun normalizeRegionHint(raw: String?): ScreenRegionKind? = when (raw?.trim()?.lowercase(Locale.ROOT)) {
        null, "" -> null
        "sidebar", "left", "left_pane", "nav", "navigation", "menu", "headers", "drawer" ->
            ScreenRegionKind.SIDEBAR
        "main", "main_content", "content", "detail", "right", "right_pane", "body", "list" ->
            ScreenRegionKind.MAIN_CONTENT
        "dialog", "modal", "popup", "sheet", "alert" ->
            ScreenRegionKind.DIALOG
        "overlay", "floating" ->
            ScreenRegionKind.OVERLAY
        "header", "top", "toolbar" ->
            ScreenRegionKind.HEADER
        "bottom_nav", "bottom", "tab_bar" ->
            ScreenRegionKind.BOTTOM_NAV
        "input", "editor" ->
            ScreenRegionKind.INPUT
        "scroll", "scroll_region" ->
            ScreenRegionKind.SCROLL_REGION
        else -> null
    }

    private fun detectTwoPaneDivider(paneRects: List<A11yRect>, width: Int, height: Int): Int? {
        if (paneRects.size < 2) return null
        for (i in paneRects.indices) {
            val a = paneRects[i]
            for (j in i + 1 until paneRects.size) {
                val b = paneRects[j]
                val left = if (a.x <= b.x) a else b
                val right = if (a.x <= b.x) b else a
                val leftIsSidebarSized = left.x <= width * SIDEBAR_MAX_LEFT_RATIO &&
                    left.w >= width * SIDEBAR_MIN_WIDTH_RATIO &&
                    left.w <= width * SIDEBAR_MAX_WIDTH_RATIO &&
                    left.h >= height * PANE_MIN_HEIGHT_RATIO
                val rightIsMainSized = right.x >= left.x + left.w - PANE_OVERLAP_TOLERANCE_PX &&
                    right.w >= width * MAIN_PANE_MIN_WIDTH_RATIO &&
                    right.h >= height * PANE_MIN_HEIGHT_RATIO
                if (leftIsSidebarSized && rightIsMainSized) {
                    return minOf(left.x + left.w, right.x)
                }
            }
        }
        return null
    }

    private fun detectLeftColumnPlusRightNodes(
        largePanes: List<Pair<A11yNode, A11yRect>>,
        visibleNodes: List<Pair<A11yNode, A11yRect>>,
        width: Int,
        height: Int
    ): Int? {
        val leftSidebars = largePanes
            .map { it.second }
            .filter { rect ->
                rect.x <= width * SIDEBAR_MAX_LEFT_RATIO &&
                    rect.w >= width * SIDEBAR_MIN_WIDTH_RATIO &&
                    rect.w <= width * SIDEBAR_MAX_WIDTH_RATIO &&
                    rect.h >= height * PANE_MIN_HEIGHT_RATIO
            }
            .sortedByDescending { it.area }
        for (sidebar in leftSidebars) {
            val dividerX = sidebar.x + sidebar.w
            if (dividerX <= 0 || dividerX >= width) continue
            if (hasBridgingContentRowOrScrollContainer(visibleNodes, dividerX, width, height)) continue
            val rightNodes = visibleNodes.filter { (node, rect) ->
                isMeaningfulNonChromeNode(node, rect, width, height) &&
                    rect.x >= dividerX - PANE_OVERLAP_TOLERANCE_PX &&
                    rect.x + rect.w / 2 >= dividerX
            }
            if (rightNodes.size >= 2) return dividerX
        }
        return null
    }

    private fun detectClusteredTwoPane(
        visibleNodes: List<Pair<A11yNode, A11yRect>>,
        width: Int,
        height: Int
    ): Int? {
        val candidates = visibleNodes.filter { (node, rect) ->
            isMeaningfulNonChromeNode(node, rect, width, height) &&
                !(rect.w >= width * FULL_SCREEN_MIN_WIDTH_RATIO && rect.h >= height * FULL_SCREEN_MIN_HEIGHT_RATIO)
        }
        if (candidates.size < 5) return null
        val splitEdges = candidates
            .map { it.second.x + it.second.w }
            .filter { it >= width * SIDEBAR_MIN_WIDTH_RATIO && it <= width * SIDEBAR_MAX_WIDTH_RATIO }
            .distinct()
            .sortedDescending()
        for (leftMaxRight in splitEdges) {
            val leftItems = candidates.filter { (_, rect) ->
                rect.x + rect.w <= leftMaxRight && rect.x <= width * SIDEBAR_MAX_LEFT_RATIO
            }
            if (leftItems.size < 3 || distinctVerticalRowCount(leftItems) < 3) continue
            val leftTop = leftItems.minOf { it.second.y }
            val leftBottom = leftItems.maxOf { it.second.y + it.second.h }
            if (leftBottom - leftTop < height * PANE_MIN_HEIGHT_RATIO) continue

            val rightItems = candidates.filter { (_, rect) ->
                rect.x >= leftMaxRight - PANE_OVERLAP_TOLERANCE_PX
            }
            if (rightItems.size < 2 || distinctVerticalRowCount(rightItems) < 2) continue
            val rightMinLeft = rightItems.minOf { it.second.x }
            val rightMaxRight = rightItems.maxOf { it.second.x + it.second.w }
            if (rightMaxRight - rightMinLeft < width * CLUSTER_RIGHT_MIN_SPAN_RATIO) continue
            if (rightMinLeft - leftMaxRight > width * CLUSTER_MAX_GAP_RATIO) continue

            val dividerX = if (rightMinLeft > leftMaxRight) {
                (leftMaxRight + rightMinLeft) / 2
            } else {
                minOf(leftMaxRight, rightMinLeft)
            }
            if (dividerX <= 0 || dividerX >= width) continue
            if (hasBridgingContentRowOrScrollContainer(visibleNodes, dividerX, width, height)) continue
            if (hasSharedParentOverlappingRows(leftItems, rightItems)) continue
            val hasStraddler = candidates.any { (_, rect) ->
                rect.x < dividerX - PANE_OVERLAP_TOLERANCE_PX &&
                    rect.x + rect.w > dividerX + PANE_OVERLAP_TOLERANCE_PX
            }
            if (!hasStraddler) return dividerX
        }
        return null
    }

    private fun isMeaningfulNonChromeNode(
        node: A11yNode,
        rect: A11yRect,
        width: Int,
        height: Int
    ): Boolean {
        if (node.password || node.redacted || node.visible == false) return false
        val lowerCls = node.cls.lowercase(Locale.ROOT)
        if (isPickerControlClass(node.cls) || isOverlayClass(lowerCls)) return false
        val isFullWidthBar = rect.w >= width * FULL_WIDTH_BAR_MIN_WIDTH_RATIO &&
            (rect.y + rect.h <= height * HEADER_MAX_BOTTOM_RATIO || rect.y >= height * BOTTOM_NAV_MIN_TOP_RATIO)
        if (isFullWidthBar) return false
        return node.text.isNotBlank() ||
            node.desc.isNotBlank() ||
            node.checkable == true ||
            node.clickable ||
            node.input ||
            node.rangeCurrent != null ||
            !node.stateDescription.isNullOrBlank()
    }

    private fun hasBridgingContentRowOrScrollContainer(
        visibleNodes: List<Pair<A11yNode, A11yRect>>,
        dividerX: Int,
        width: Int,
        height: Int
    ): Boolean = visibleNodes.any { (node, rect) ->
        if (node.password || node.redacted || node.visible == false || isPickerControlClass(node.cls)) return@any false
        if (isOverlayClass(node.cls.lowercase(Locale.ROOT))) return@any false
        if (rect.y + rect.h <= height * HEADER_MAX_BOTTOM_RATIO || rect.y >= height * BOTTOM_NAV_MIN_TOP_RATIO) {
            return@any false
        }
        val crosses = rect.x < dividerX - PANE_OVERLAP_TOLERANCE_PX &&
            rect.x + rect.w > dividerX + PANE_OVERLAP_TOLERANCE_PX
        if (!crosses) return@any false
        val isBridgingRow = rect.w >= width * BRIDGING_ROW_MIN_WIDTH_RATIO &&
            rect.h < height * BRIDGING_ROW_MAX_HEIGHT_RATIO
        val isBridgingScroll = rect.w >= width * BRIDGING_SCROLL_MIN_WIDTH_RATIO &&
            rect.h >= height * PANE_MIN_HEIGHT_RATIO &&
            (node.scrollable || isPreferredScrollContainerClass(node.cls))
        isBridgingRow || isBridgingScroll
    }

    private fun hasSharedParentOverlappingRows(
        leftItems: List<Pair<A11yNode, A11yRect>>,
        rightItems: List<Pair<A11yNode, A11yRect>>
    ): Boolean {
        var overlappingPairs = 0
        for ((lNode, lRect) in leftItems) {
            if (lNode.parentIndex < 0) continue
            for ((rNode, rRect) in rightItems) {
                if (rNode.parentIndex != lNode.parentIndex || rNode.displayId != lNode.displayId) continue
                val overlapY = minOf(lRect.y + lRect.h, rRect.y + rRect.h) - maxOf(lRect.y, rRect.y)
                val minH = minOf(lRect.h, rRect.h).coerceAtLeast(1)
                if (overlapY >= minH * 0.5) {
                    overlappingPairs += 1
                    if (overlappingPairs >= 2) return true
                }
            }
        }
        return false
    }

    private fun distinctVerticalRowCount(items: List<Pair<A11yNode, A11yRect>>): Int {
        val centers = items.map { it.second.y + it.second.h / 2 }.sorted()
        var count = 0
        var lastY = Int.MIN_VALUE
        for (cy in centers) {
            if (count == 0 || cy - lastY >= ROW_CLUSTER_MIN_Y_SEPARATION_PX) {
                count += 1
                lastY = cy
            }
        }
        return count
    }

    private fun classifyNode(
        node: A11yNode,
        rect: A11yRect,
        width: Int,
        height: Int,
        isTwoPane: Boolean
    ): ScreenRegionKind {
        val lowerCls = node.cls.lowercase(Locale.ROOT)
        if (isDialogLike(node, rect, width, height, isTwoPane)) return ScreenRegionKind.DIALOG
        if (isOverlayClass(lowerCls)) return ScreenRegionKind.OVERLAY
        if (node.input || lowerCls.contains("edittext") || lowerCls.contains("searchview")) {
            return ScreenRegionKind.INPUT
        }
        val bottom = rect.y + rect.h
        if (bottom <= height * HEADER_MAX_BOTTOM_RATIO && rect.h <= height * BAR_MAX_HEIGHT_RATIO && rect.w >= width * BAR_MIN_WIDTH_RATIO) {
            return ScreenRegionKind.HEADER
        }
        if (rect.y >= height * BOTTOM_NAV_MIN_TOP_RATIO && rect.h <= height * BAR_MAX_HEIGHT_RATIO && rect.w >= width * BAR_MIN_WIDTH_RATIO) {
            return ScreenRegionKind.BOTTOM_NAV
        }
        if (isTwoPane && rect.h >= height * PANE_MIN_HEIGHT_RATIO) {
            val leftEdgeRatio = rect.x.toDouble() / width.toDouble()
            val widthRatio = rect.w.toDouble() / width.toDouble()
            if (leftEdgeRatio <= SIDEBAR_MAX_LEFT_RATIO && widthRatio in SIDEBAR_MIN_WIDTH_RATIO..SIDEBAR_MAX_WIDTH_RATIO) {
                return ScreenRegionKind.SIDEBAR
            }
            if (leftEdgeRatio >= MAIN_PANE_MIN_LEFT_RATIO && widthRatio >= MAIN_PANE_MIN_WIDTH_RATIO) {
                return ScreenRegionKind.MAIN_CONTENT
            }
        }
        if (!isPickerControlClass(node.cls) && rect.w >= width * MAIN_PANE_MIN_WIDTH_RATIO && rect.h >= height * MAIN_PANE_MIN_HEIGHT_RATIO) {
            return ScreenRegionKind.MAIN_CONTENT
        }
        return ScreenRegionKind.SCROLL_REGION
    }

    private fun isDialogLike(
        node: A11yNode,
        rect: A11yRect,
        width: Int,
        height: Int,
        isTwoPane: Boolean
    ): Boolean {
        val lowerCls = node.cls.lowercase(Locale.ROOT)
        if (lowerCls.contains("alertdialog") || lowerCls.contains("bottomsheet") || lowerCls.contains("dialog")) {
            return true
        }
        if (isTwoPane || isPickerControlClass(node.cls) || !node.scrollable) return false
        val leftMargin = rect.x.toDouble() / width.toDouble()
        val rightMargin = (width - (rect.x + rect.w)).toDouble() / width.toDouble()
        val topMargin = rect.y.toDouble() / height.toDouble()
        val bottomMargin = (height - (rect.y + rect.h)).toDouble() / height.toDouble()
        return leftMargin >= DIALOG_MIN_MARGIN_RATIO &&
            rightMargin >= DIALOG_MIN_MARGIN_RATIO &&
            topMargin >= DIALOG_MIN_VERTICAL_MARGIN_RATIO &&
            bottomMargin >= DIALOG_MIN_VERTICAL_MARGIN_RATIO &&
            rect.w <= width * DIALOG_MAX_WIDTH_RATIO &&
            rect.h <= height * DIALOG_MAX_HEIGHT_RATIO
    }

    private fun isOverlayClass(lowerCls: String): Boolean =
        lowerCls.contains("popupwindow") || lowerCls.contains("toast") ||
            lowerCls.contains("snackbar") || lowerCls.contains("floatingactionbutton")

    private fun countHintsInside(
        visibleNodes: List<Pair<A11yNode, A11yRect>>,
        containerNode: A11yNode,
        containerRect: A11yRect,
        needles: List<String>
    ): Int {
        val matched = HashSet<String>()
        for ((candidate, rect) in visibleNodes) {
            if (candidate.index == containerNode.index) continue
            if (candidate.password || candidate.redacted) continue
            val center = A11yPoint(rect.x + rect.w / 2, rect.y + rect.h / 2)
            if (!containerRect.contains(center)) continue
            val text = candidate.text.normalize()
            val desc = candidate.desc.normalize()
            for (needle in needles) {
                if (needle !in matched && (text.contains(needle) || desc.contains(needle))) {
                    matched += needle
                }
            }
        }
        return matched.size
    }

    private fun scoreScrollable(
        node: A11yNode,
        rect: A11yRect,
        kind: ScreenRegionKind,
        isPicker: Boolean,
        hasNonPicker: Boolean,
        screenArea: Double,
        isTwoPane: Boolean,
        hasDialogOverlay: Boolean,
        matchedHintCount: Int,
        requestedRegion: ScreenRegionKind?
    ): Double {
        var score = (rect.area.toDouble() / screenArea) * 100.0
        if (isPreferredScrollContainerClass(node.cls)) score += 30.0
        if (isPicker) {
            score -= if (hasNonPicker) 250.0 else 50.0
        }
        score += when (kind) {
            ScreenRegionKind.DIALOG -> if (hasDialogOverlay) 260.0 else 80.0
            ScreenRegionKind.MAIN_CONTENT -> if (isTwoPane) 70.0 else 45.0
            ScreenRegionKind.SCROLL_REGION -> 10.0
            ScreenRegionKind.SIDEBAR -> if (isTwoPane) -15.0 else 5.0
            ScreenRegionKind.OVERLAY -> 20.0
            ScreenRegionKind.HEADER, ScreenRegionKind.BOTTOM_NAV -> -60.0
            ScreenRegionKind.INPUT -> -80.0
        }
        if (hasDialogOverlay && kind != ScreenRegionKind.DIALOG && requestedRegion == null) {
            score -= 120.0
        }
        if (requestedRegion != null) {
            score += if (kind == requestedRegion) 400.0 else -100.0
        }
        if (matchedHintCount > 0 && !isPicker) {
            score += 180.0 + matchedHintCount * 40.0
        }
        return score
    }

    private fun intersectRect(a: A11yRect, b: A11yRect): A11yRect? {
        val left = maxOf(a.x, b.x)
        val top = maxOf(a.y, b.y)
        val right = minOf(a.x + a.w, b.x + b.w)
        val bottom = minOf(a.y + a.h, b.y + b.h)
        return if (right > left && bottom > top) {
            A11yRect(left, top, right - left, bottom - top)
        } else {
            null
        }
    }

    private fun intersectionArea(a: A11yRect, b: A11yRect): Long = intersectRect(a, b)?.area ?: 0L

    private const val PANE_MIN_HEIGHT_RATIO = 0.40
    private const val PANE_MIN_WIDTH_RATIO = 0.18
    private const val SIDEBAR_MAX_LEFT_RATIO = 0.08
    private const val SIDEBAR_MIN_WIDTH_RATIO = 0.18
    private const val SIDEBAR_MAX_WIDTH_RATIO = 0.46
    private const val MAIN_PANE_MIN_LEFT_RATIO = 0.25
    private const val MAIN_PANE_MIN_WIDTH_RATIO = 0.42
    private const val MAIN_PANE_MIN_HEIGHT_RATIO = 0.35
    private const val PANE_OVERLAP_TOLERANCE_PX = 40
    private const val FULL_WIDTH_BAR_MIN_WIDTH_RATIO = 0.70
    private const val FULL_SCREEN_MIN_WIDTH_RATIO = 0.90
    private const val FULL_SCREEN_MIN_HEIGHT_RATIO = 0.85
    private const val BRIDGING_ROW_MIN_WIDTH_RATIO = 0.55
    private const val BRIDGING_ROW_MAX_HEIGHT_RATIO = 0.25
    private const val BRIDGING_SCROLL_MIN_WIDTH_RATIO = 0.65
    private const val CLUSTER_RIGHT_MIN_SPAN_RATIO = 0.30
    private const val CLUSTER_MAX_GAP_RATIO = 0.25
    private const val ROW_CLUSTER_MIN_Y_SEPARATION_PX = 24
    private const val HEADER_MAX_BOTTOM_RATIO = 0.14
    private const val BOTTOM_NAV_MIN_TOP_RATIO = 0.86
    private const val BAR_MAX_HEIGHT_RATIO = 0.16
    private const val BAR_MIN_WIDTH_RATIO = 0.40
    private const val DIALOG_MIN_MARGIN_RATIO = 0.05
    private const val DIALOG_MIN_VERTICAL_MARGIN_RATIO = 0.10
    private const val DIALOG_MAX_WIDTH_RATIO = 0.90
    private const val DIALOG_MAX_HEIGHT_RATIO = 0.82
    private const val SWIPE_EDGE_MARGIN_PX = 24
    private const val MIN_SWIPE_DISTANCE_PX = 48
    private const val SWIPE_START_FRACTION = 0.22
    private const val SWIPE_END_FRACTION = 0.78
    private const val MAX_LABEL_PREVIEW_CHARS = 48

    private val PICKER_CLASS_MARKERS = listOf(
        "spinner", "seekbar", "numberpicker", "datepicker", "timepicker", "ratingbar", "progressbar"
    )
    private val PREFERRED_CONTAINER_MARKERS = listOf(
        "recyclerview", "scrollview", "listview", "gridview", "webview", "viewpager", "lazycolumn"
    )
}
