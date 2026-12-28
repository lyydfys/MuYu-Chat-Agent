package com.muyuchat.core.dsh.a11y.android

import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import com.muyuchat.core.dsh.a11y.policy.A11yCoord
import com.muyuchat.core.dsh.a11y.policy.A11yLimits
import com.muyuchat.core.dsh.a11y.policy.A11yOutcome
import com.muyuchat.core.dsh.a11y.policy.A11yRect
import com.muyuchat.core.dsh.a11y.policy.A11yRejection
import com.muyuchat.core.dsh.a11y.policy.A11yScreenGeometry
import com.muyuchat.core.dsh.a11y.policy.A11yScrollDirection
import com.muyuchat.core.dsh.a11y.policy.A11yScrollResult
import com.muyuchat.core.dsh.a11y.policy.A11yStrokeOp
import com.muyuchat.core.dsh.contract.capability.DshCapabilityErrorCode
import kotlin.math.abs

/**
 * Cohesive scroll-container scoring, region-targeted scrolling, bounded transition-retry, and
 * clickable-ancestor traversal helpers extracted from [DshA11yController].
 *
 * [DshA11yController] remains the sole accessibility service, touch-tracker, and gesture owner;
 * this helper owns zero long-lived state and uses only public Android accessibility APIs.
 */
internal object DshA11yScrollHelper {

    const val MAX_CLICKABLE_ANCESTOR_HOPS = 6
    const val MAX_SCROLL_SEARCH_NODES = 4_000
    const val MAX_SCROLL_ATTEMPTS = 6
    const val MIN_SWIPE_CONTAINER_PX = 80
    const val MIN_SWIPE_DISTANCE_PX = 48
    const val MAX_TRANSITION_RETRIES = 2
    const val TRANSITION_WAIT_TIMEOUT_MILLIS = 280L
    const val TRANSITION_SETTLE_QUIET_MILLIS = 80L
    const val TRANSITION_POLL_FALLBACK_MILLIS = 120L

    data class ScrollCandidate(
        val node: AccessibilityNodeInfo,
        val rect: A11yRect,
        val className: String,
        val depth: Int,
        val isPicker: Boolean,
        val isPreferredContainer: Boolean,
        val supportsAction: Boolean,
        val score: Double
    )

    /**
     * Clicks [handle] if it is clickable, or walks up to the nearest clickable ancestor (up to
     * [MAX_CLICKABLE_ANCESTOR_HOPS] hops) so preference/list row labels (`TextView` with
     * `clickable=false`) trigger their row listener instead of silently returning `true` on a
     * non-clickable child.
     */
    fun performClickWithClickableAncestor(handle: AccessibilityNodeInfo): Boolean {
        val isClickable = runCatching { handle.isClickable }.getOrDefault(false)
        if (isClickable) {
            if (runCatching { handle.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)) {
                return true
            }
        }
        var current: AccessibilityNodeInfo? = runCatching { handle.parent }.getOrNull()
        var hops = 0
        while (current != null && hops < MAX_CLICKABLE_ANCESTOR_HOPS) {
            val nextParent = runCatching { current.parent }.getOrNull()
            val candidateClickable = runCatching { current.isClickable }.getOrDefault(false)
            val clicked = if (candidateClickable) {
                runCatching { current.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
            } else {
                false
            }
            if (Build.VERSION.SDK_INT < 33) runCatching { current.recycle() }
            if (clicked) {
                if (Build.VERSION.SDK_INT < 33 && nextParent != null) runCatching { nextParent.recycle() }
                return true
            }
            current = nextParent
            hops++
        }
        if (Build.VERSION.SDK_INT < 33 && current != null) runCatching { current.recycle() }
        return if (!isClickable) {
            runCatching { handle.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
        } else {
            false
        }
    }

    /**
     * Executes a region-targeted scroll with bounded event-driven retries for transient pane or
     * Activity transitions where roots, target-pane containers, or scrollable trees momentarily
     * vanish before settling. Never loops indefinitely and never swallows cancellation.
     */
    suspend fun executeScroll(
        direction: A11yScrollDirection,
        targetBounds: A11yRect?,
        geometry: A11yScreenGeometry,
        readRoots: () -> List<AccessibilityNodeInfo>,
        waitForTransition: suspend () -> Boolean,
        dispatchSwipe: suspend (List<A11yStrokeOp>) -> A11yOutcome
    ): A11yOutcome {
        val action = when (direction) {
            A11yScrollDirection.UP, A11yScrollDirection.LEFT ->
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD

            A11yScrollDirection.DOWN, A11yScrollDirection.RIGHT ->
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        }
        val validTarget = targetBounds?.takeIf { it.w > 0 && it.h > 0 }

        for (attempt in 0..MAX_TRANSITION_RETRIES) {
            val roots = readRoots()
            if (roots.isEmpty()) {
                if (attempt < MAX_TRANSITION_RETRIES && waitForTransition()) continue
                return A11yOutcome.Rejected(
                    A11yRejection(
                        DshCapabilityErrorCode.CAPABILITY_UNAVAILABLE,
                        "no active window to scroll"
                    )
                )
            }
            val candidates = collectScrollableCandidates(roots, geometry, action, validTarget)
            val actionableCandidates = filterCandidatesForTarget(candidates, validTarget)

            // When an explicit pane targetBounds has no overlapping scrollable node yet (e.g.,
            // a split-pane detail Activity is mid-transition), wait briefly instead of scrolling
            // an unrelated sibling pane.
            if (validTarget != null && actionableCandidates.isEmpty() && attempt < MAX_TRANSITION_RETRIES) {
                if (waitForTransition()) continue
            }

            for (candidate in actionableCandidates.take(MAX_SCROLL_ATTEMPTS)) {
                val accepted = runCatching { candidate.node.performAction(action) }.getOrDefault(false)
                if (accepted) {
                    return A11yOutcome.Scroll(A11yScrollResult(direction, "node", null))
                }
            }

            val swipeRect = selectGestureFallbackRect(candidates, validTarget, geometry)
            if (candidates.isEmpty() && swipeRect == null) {
                if (attempt < MAX_TRANSITION_RETRIES && waitForTransition()) continue
                return A11yOutcome.Scroll(
                    A11yScrollResult(direction, "none", "no scrollable region on this screen")
                )
            }
            if (swipeRect != null) {
                val swipeOps = buildScrollSwipeOps(swipeRect, direction, geometry)
                if (swipeOps != null) {
                    when (val gestureOutcome = dispatchSwipe(swipeOps)) {
                        is A11yOutcome.Touch ->
                            return A11yOutcome.Scroll(A11yScrollResult(direction, "gesture", null))
                        is A11yOutcome.Rejected -> {
                            val code = gestureOutcome.rejection.code
                            if (code == DshCapabilityErrorCode.NOT_ENABLED ||
                                code == DshCapabilityErrorCode.TARGET_CHANGED
                            ) {
                                return gestureOutcome
                            }
                        }
                        else -> Unit
                    }
                }
            }
            if (candidates.isEmpty() && attempt < MAX_TRANSITION_RETRIES && waitForTransition()) {
                continue
            }
            return if (candidates.isEmpty() && swipeRect == null) {
                A11yOutcome.Scroll(
                    A11yScrollResult(direction, "none", "no scrollable region on this screen")
                )
            } else {
                A11yOutcome.Scroll(
                    A11yScrollResult(direction, "none", "the scrollable region rejected the action")
                )
            }
        }
        return A11yOutcome.Rejected(
            A11yRejection(
                DshCapabilityErrorCode.CAPABILITY_UNAVAILABLE,
                "no active window to scroll"
            )
        )
    }

    /**
     * When [validTarget] is supplied, prevents node `performAction` from falling through onto an
     * unrelated non-overlapping pane (such as a sidebar when the right detail pane was targeted).
     */
    fun filterCandidatesForTarget(
        candidates: List<ScrollCandidate>,
        validTarget: A11yRect?
    ): List<ScrollCandidate> = if (validTarget == null) {
        candidates
    } else {
        candidates.filter { intersectionArea(it.rect, validTarget) > 0L }
    }

    fun collectScrollableCandidates(
        roots: List<AccessibilityNodeInfo>,
        geometry: A11yScreenGeometry,
        action: Int,
        targetBounds: A11yRect?
    ): List<ScrollCandidate> {
        val raw = ArrayList<ScrollCandidate>()
        val stack = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        for (root in roots) {
            stack.addLast(root to 0)
        }
        var visited = 0
        val screenRect = if (geometry.isUsable) {
            A11yRect(0, 0, geometry.widthPx, geometry.heightPx)
        } else {
            null
        }
        while (stack.isNotEmpty() && visited < MAX_SCROLL_SEARCH_NODES) {
            visited++
            val (node, depth) = stack.removeLast()
            val scrollable = runCatching { node.isScrollable }.getOrDefault(false)
            if (scrollable) {
                val bounds = Rect()
                runCatching { node.getBoundsInScreen(bounds) }
                val rawRect = A11yRect(
                    bounds.left,
                    bounds.top,
                    bounds.width().coerceAtLeast(0),
                    bounds.height().coerceAtLeast(0)
                )
                val clipped = if (screenRect != null) intersectRect(rawRect, screenRect) else rawRect
                if (clipped != null && clipped.w > 0 && clipped.h > 0) {
                    val cls = runCatching { node.className?.toString().orEmpty() }.getOrDefault("")
                    val isPicker = isPickerScrollClass(cls)
                    val isPreferred = isPreferredScrollClass(cls)
                    val supportsAction = runCatching {
                        node.actionList.any { it.id == action }
                    }.getOrDefault(false)
                    raw += ScrollCandidate(
                        node = node,
                        rect = clipped,
                        className = cls,
                        depth = depth,
                        isPicker = isPicker,
                        isPreferredContainer = isPreferred,
                        supportsAction = supportsAction,
                        score = 0.0
                    )
                }
            }
            val childCount = runCatching { node.childCount }.getOrDefault(0)
            for (index in childCount - 1 downTo 0) {
                runCatching { node.getChild(index) }.getOrNull()?.let { stack.addLast(it to depth + 1) }
            }
        }
        return scoreAndSortCandidates(raw, geometry, targetBounds, screenRect)
    }

    fun scoreAndSortCandidates(
        raw: List<ScrollCandidate>,
        geometry: A11yScreenGeometry,
        targetBounds: A11yRect?,
        screenRect: A11yRect?
    ): List<ScrollCandidate> {
        val screenArea = screenRect?.area?.toDouble()?.coerceAtLeast(1.0)
            ?: raw.maxOfOrNull { it.rect.area.toDouble() }?.coerceAtLeast(1.0)
            ?: 1.0
        val screenW = geometry.widthPx.takeIf { it > 0 } ?: 1
        val screenH = geometry.heightPx.takeIf { it > 0 } ?: 1
        val validTarget = targetBounds?.takeIf { it.w > 0 && it.h > 0 }
        val hasNonPicker = raw.any { !it.isPicker }
        return raw.map { candidate ->
            var score = (candidate.rect.area.toDouble() / screenArea) * 100.0
            if (candidate.supportsAction) score += 25.0
            if (candidate.isPreferredContainer) score += 20.0
            if (candidate.isPicker) score -= if (hasNonPicker) 200.0 else 40.0
            if (validTarget != null) {
                val overlap = intersectionArea(candidate.rect, validTarget).toDouble()
                if (overlap > 0.0) {
                    val union = (candidate.rect.area + validTarget.area).toDouble() - overlap
                    val iou = if (union > 0.0) overlap / union else 0.0
                    val targetCoverage = overlap / validTarget.area.toDouble().coerceAtLeast(1.0)
                    score += 500.0 + iou * 300.0 + targetCoverage * 150.0
                } else {
                    score -= 300.0
                }
            } else if (!candidate.isPicker && candidate.rect.h >= screenH * 0.4) {
                val leftEdgeRatio = candidate.rect.x.toDouble() / screenW.toDouble()
                val widthRatio = candidate.rect.w.toDouble() / screenW.toDouble()
                if (leftEdgeRatio >= 0.25 && widthRatio >= 0.40) {
                    score += 35.0
                } else if (leftEdgeRatio <= 0.08 && widthRatio <= 0.45 && raw.any {
                        !it.isPicker && it.rect.x >= candidate.rect.x + candidate.rect.w - 40 &&
                            it.rect.w >= screenW * 0.35
                    }
                ) {
                    score -= 25.0
                }
            }
            candidate.copy(score = score)
        }.sortedWith(
            compareByDescending<ScrollCandidate> { it.score }
                .thenByDescending { it.supportsAction }
                .thenByDescending { it.rect.area }
                .thenBy { it.depth }
        )
    }

    fun selectGestureFallbackRect(
        candidates: List<ScrollCandidate>,
        targetBounds: A11yRect?,
        geometry: A11yScreenGeometry
    ): A11yRect? {
        val screenRect = if (geometry.isUsable) {
            A11yRect(0, 0, geometry.widthPx, geometry.heightPx)
        } else {
            null
        }
        val clippedTarget = targetBounds
            ?.takeIf { it.w > 0 && it.h > 0 }
            ?.let { if (screenRect != null) intersectRect(it, screenRect) else it }
        if (clippedTarget != null && clippedTarget.w >= MIN_SWIPE_CONTAINER_PX && clippedTarget.h >= MIN_SWIPE_CONTAINER_PX) {
            val matching = candidates.firstOrNull { !it.isPicker && intersectionArea(it.rect, clippedTarget) > 0L }
            return matching?.rect?.let { intersectRect(it, clippedTarget) ?: clippedTarget } ?: clippedTarget
        }
        return candidates.firstOrNull {
            !it.isPicker && it.rect.w >= MIN_SWIPE_CONTAINER_PX && it.rect.h >= MIN_SWIPE_CONTAINER_PX
        }?.rect
    }

    fun buildScrollSwipeOps(
        rect: A11yRect,
        direction: A11yScrollDirection,
        geometry: A11yScreenGeometry
    ): List<A11yStrokeOp>? {
        val isVertical = direction == A11yScrollDirection.UP || direction == A11yScrollDirection.DOWN
        val minMarginX = minOf(24, (rect.w / 8).coerceAtLeast(1))
        val minMarginY = minOf(24, (rect.h / 8).coerceAtLeast(1))
        val left = (rect.x + minMarginX).coerceIn(0, (geometry.widthPx - 1).coerceAtLeast(0))
        val right = (rect.x + rect.w - minMarginX).coerceIn(left, (geometry.widthPx - 1).coerceAtLeast(left))
        val top = (rect.y + minMarginY).coerceIn(0, (geometry.heightPx - 1).coerceAtLeast(0))
        val bottom = (rect.y + rect.h - minMarginY).coerceIn(top, (geometry.heightPx - 1).coerceAtLeast(top))
        val (from, to) = if (isVertical) {
            val span = bottom - top
            if (span < MIN_SWIPE_DISTANCE_PX) return null
            val midX = (left + right) / 2
            val lowY = top + (span * 0.78).toInt().coerceIn(0, span)
            val highY = top + (span * 0.22).toInt().coerceIn(0, span)
            if (abs(lowY - highY) < MIN_SWIPE_DISTANCE_PX) return null
            if (direction == A11yScrollDirection.DOWN) {
                A11yCoord.Pixels(midX, lowY) to A11yCoord.Pixels(midX, highY)
            } else {
                A11yCoord.Pixels(midX, highY) to A11yCoord.Pixels(midX, lowY)
            }
        } else {
            val span = right - left
            if (span < MIN_SWIPE_DISTANCE_PX) return null
            val midY = (top + bottom) / 2
            val startX = left + (span * 0.78).toInt().coerceIn(0, span)
            val endX = left + (span * 0.22).toInt().coerceIn(0, span)
            if (abs(startX - endX) < MIN_SWIPE_DISTANCE_PX) return null
            if (direction == A11yScrollDirection.RIGHT) {
                A11yCoord.Pixels(startX, midY) to A11yCoord.Pixels(endX, midY)
            } else {
                A11yCoord.Pixels(endX, midY) to A11yCoord.Pixels(startX, midY)
            }
        }
        return listOf(
            A11yStrokeOp.Swipe(
                finger = -1,
                from = from,
                to = to,
                durationMs = A11yLimits.DEFAULT_SWIPE_MILLIS
            )
        )
    }

    fun intersectRect(a: A11yRect, b: A11yRect): A11yRect? {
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

    fun intersectionArea(a: A11yRect, b: A11yRect): Long = intersectRect(a, b)?.area ?: 0L

    fun isPickerScrollClass(cls: String): Boolean {
        val lower = cls.lowercase()
        return lower.contains("spinner") || lower.contains("seekbar") ||
            lower.contains("numberpicker") || lower.contains("datepicker") ||
            lower.contains("timepicker") || lower.contains("ratingbar") ||
            lower.contains("progressbar")
    }

    fun isPreferredScrollClass(cls: String): Boolean {
        val lower = cls.lowercase()
        return lower.contains("recyclerview") || lower.contains("scrollview") ||
            lower.contains("listview") || lower.contains("gridview") ||
            lower.contains("webview") || lower.contains("viewpager") ||
            lower.contains("lazycolumn")
    }
}
